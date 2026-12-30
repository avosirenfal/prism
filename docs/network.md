# Shares on other machines

A folder on a NAS, a server reached over SSH, a Windows share. This page is how prism lists them and lets go of
them, what it deliberately leaves to other programs today, and the plan for connecting to one from inside prism, on
Linux, macOS and Windows. Drives that are plugged in are the [drives](drives.md) page's; the two share one model.

## A share, followed through

Say `nas:/export/films` is mounted at `/mnt/films` by a line in `/etc/fstab`, and `sshfs build:/srv ~/build` was run
in a terminal.

1. **Both appear in the sidebar**, named for what they are and where they come from ("films on nas", "srv on
   build"), with the network glyph. A share is somewhere a person goes whichever folder holds it, so unlike a local
   disk it is listed wherever it is mounted, unless it is under a hidden folder or its fstab line says `x-gvfs-hide`.
2. **prism never asks a share how it is doing in order to list it.** The list is read from the kernel's mount table,
   which answers at once whether or not the server does. A server that has gone away makes its own folder slow to
   open, as it must; it does not freeze the sidebar, the other volumes, or the System page (whose space readings are
   made with a time limit for the same reason).
3. **"Disconnect" is in its menu.** What that does depends on whose mount it is:

| The mount | Disconnect |
|---|---|
| A FUSE file system the user mounted (sshfs, rclone) | `fusermount3 -u` (or `fusermount -u`): the user's to take away, no privilege needed |
| A share GVfs mounted (see below) | `gio mount -u` |
| A kernel mount (NFS, CIFS) made by root or by fstab | `umount`, which succeeds where the fstab line says `user` or `users`; otherwise prism says it was mounted by the system and needs an administrator, and leaves it |

Like a drive, a share prism is copying to or from is held and is not disconnected until the copy ends, and nothing new
starts on one that is being disconnected.

## What exists today, and what does not

**Built:** listing what is mounted, by the rules above; the names; Disconnect, by the three routes in the table; the
holds; fstab's `x-gvfs-show` and `x-gvfs-hide`. Listing is covered by tests; the three Disconnect commands are not
run by any test, since there is no server to mount from in one.

**Not built:** connecting. There is no "Connect to server" in prism yet. A share is mounted by fstab, by `mount`, by
sshfs, or by another file manager, and prism then shows it.

## The plan for connecting

"Connect to server" takes an address (`smb://nas/films`, `sftp://build/srv`, `nfs://nas/export`), asks for a name
and password where the server wants one, and leaves a mount that every program on the machine can open as a folder.
That last part is what decides how it is done on each platform.

| | Linux | macOS | Windows |
|---|---|---|---|
| Who mounts | GVfs (`org.gtk.vfs.Daemon` on the session bus), which mounts in user space with no privilege and shows each share under `/run/user/<uid>/gvfs` | NetFS (`NetFSMountURLAsync`), which mounts under `/Volumes` | `WNetAddConnection2W`, to a drive letter or a UNC path |
| Asking for the password | GVfs calls back for one (its mount operation); prism shows the window | NetFS shows the system's own | `CredUIPromptForWindowsCredentialsW` |
| Remembering it | The Secret Service (GNOME Keyring, KWallet) | The keychain | Credential Manager |
| Finding servers | Avahi (mDNS/DNS-SD) on the system bus; `smb://` browsing through GVfs | Bonjour (`NSNetServiceBrowser`) | `WNetEnumResourceW`, WS-Discovery |
| Disconnecting | As above | `unmount(2)`, or DiskArbitration | `WNetCancelConnection2W` |

On Linux GVfs is the route because it is what makes a share usable without root, which the kernel's own NFS and CIFS
mounts are not, and because it is what the other file managers use, so a share connected in one is there in the
other. Two things about it are worth knowing before it is built. Its D-Bus interface for mounting is not a documented,
stable API: GLib's own client library is the supported way in, and prism does not link GLib, so the choice is between
speaking that interface directly (and following it as it changes) and running `gio mount`, which is stable but
cannot hand a password prompt back to prism cleanly. And a share GVfs mounts is reached by other programs through a
FUSE folder, which is slower than a kernel mount and does not support everything a local folder does.

Where GVfs is not installed, the honest alternative is to say so, and to offer what needs nothing: `sshfs`, where it
is installed, for `sftp://` addresses.

**Bookmarks.** A server connected to once should be offered again. They would be kept in prism's preferences, beside
quick access, as addresses and never as passwords.

## Across platforms

The model is the drives' (`desktop/volumes.kt`): a share is a volume of kind `Network`, whose way of leaving is
`Disconnect`. Everything the gate does for a stick it does for a share. What a platform adds for shares is one more
act, connecting, and the stream of servers found on the network.

## Not done yet

- Connecting to a server, discovering servers, and bookmarks: all of the plan above.
- GVfs shares already mounted by another program are listed and disconnected, but that path has not been run against
  a real GVfs.
- A share whose server has gone away is still listed in the sidebar (the kernel still has it mounted), with nothing
  there to mark it. Gone into, it says that it is not answering where its files would be, and is shown when it
  answers again (docs/work.md, "A share that does not answer").
- macOS and Windows: nothing beyond what the system's own mounts show under `/Volumes`.
