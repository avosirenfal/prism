# Drives that come and go

A USB stick is plugged in, used, and pulled out. This page is how prism handles that, and what it refuses to let go
wrong on the way: on Linux, where it is built and tested, and on macOS and Windows, where the same model is to be
filled in by each system's own service. Shares on other machines are the [network](network.md) page's.

![The format window](drive-format.png)

## A stick, followed through

Say a stick called `STICK` is plugged in. Five things then happen, each of which has a way to go wrong that prism
closes.

1. **It appears in the sidebar**, under Filesystems, with the icon the System page gives what is plugged in (a drive
   in the machine has the drive's, a share the network's), without anything being asked: the desktop's volume service tells
   prism a device came, and every window's sidebar is made again from what is there now. Mounted or not, it is
   listed: a stick not mounted is drawn muted, and clicking it mounts it and goes there.
2. **Files are copied to it.** Before the first byte, prism asks whether they fit: whether the volume has the room,
   and whether any one file is larger than the file system holds (a FAT32 volume holds no file over 4 GB). A copy
   that cannot end well is refused there, with the numbers, and nothing is written. While it runs, the volume is
   *held*: its row and its menu say so, and it cannot be taken away. What is written to a removable volume is made to
   reach it as it is written, so the progress shown is what is on the stick, not what is waiting in memory.
3. **It is taken away**, with "Safely remove" in its menu. Everything on the device is
   unmounted, which is when the system finishes writing to it, and then its port is powered down. Only then does
   it leave the sidebar. A window that was showing a folder on it goes home.
4. **Something has a file open on it**, so the system refuses the unmount. prism says so, names the programs it can
   see holding files there, and leaves the stick exactly as it was. It never forces, and never unmounts lazily: a
   lazy unmount reports success while writes are still on their way, which is the one thing safe removal exists to
   prevent.

   ![A stick a program has a file open on](drive-in-use.png)

5. **Two windows ask at once.** One takes it away; the other is told it is already being removed. Nothing is asked of
   the system twice.

## What cannot happen, and why

Every window of every prism on the machine runs in one daemon, and shares one object that everything asked of a
volume goes through (`GatedVolumes`, in `desktop/volumes.kt`). It decides, under one lock, against what is true at
that moment rather than what a window last drew:

| What is prevented | How |
|---|---|
| Ejecting in the middle of a write | Everything prism writes takes a hold on the volumes it touches for as long as it runs (`Volumes.hold`): a copy, move, delete, rename or new folder; a command run on files (an action, an archive unpacked), for the folders it runs in and the places it is given; and a thumbnail being made, for the file it is made from and the folder it is kept in. A hold is the one way work is attributed to a volume, whichever window or none began it, and carries what the work is called and what stops it, and the one gate every act on a volume passes decides against the holds there are at that moment (`Gate`). A volume asked to unmount or leave while it is held does not: the answer is what is under way (`DriveOutcome.Busy`), and a window opens that waits (below). A lock, rename or format of a held device is refused, saying what prism is still doing there. |
| Starting a write on a stick that is leaving | A hold is refused on a device that is being unmounted, removed or formatted, so the copy fails at once with the reason and writes nothing. |
| Two operations on one device | One act at a time for each device (not each volume: a stick's partitions leave together). A second is refused, saying what is already under way. |
| An act that does not fit the state | What a volume offers is worked out from its state (`Volume.offers`): mounted, not mounted, locked, blank. Mounting what is mounted, or renaming what is locked, is not offered and is refused if asked. |
| A copy that will not fit | Asked before it starts: free space against the bytes to copy, and each file against the file system's largest file. What cannot be known beforehand (a volume's own bookkeeping) can still fail a copy that fits by a hair; that is said when it happens, and the half-copied entry is removed. |
| Formatting or renaming the wrong thing | Offered only for a device that came in by USB, that the system does not mark as its own (`HintSystem`), and that holds nothing the system runs from. Asked of anything else it is refused, whatever asks. |
| A label the file system cannot hold | Checked as it is typed, by the file system's own rule (FAT32: eleven bytes, plain letters; exFAT: eleven characters; NTFS: 32; ext4: 16 bytes). The button that starts is off until it can be. |
| A file system this machine cannot make | Listed with what it would need (`needs mkfs.ntfs`) and not startable. |
| Acting on a stale picture | The state is never patched from events. Each change the system reports makes prism read everything again and work the volumes out afresh, so what it shows cannot drift from what is there. |
| No volume service at all | See below: listed, nothing offered, and the reason said. |

An operation begun is finished though its window closes: a stick half taken away is not a state to leave.

## Formatting and renaming

Both are for USB devices only. They are in the drive's context menu, each a window over the browser.

**Format** asks what a tool like Rufus asks, and nothing it does not need: the device (by name, size and bus, so it is
plain what is about to be erased), the partition scheme (MBR, or GPT for devices over 2 TB), the file system, the
volume label, and whether to do a quick format or write zeros over the whole device first. It starts as a stick of
that size is usually formatted: FAT32 up to 32 GB and exFAT above, MBR, the label it has. One button erases, in
the colour of things that cannot be undone, under a line saying everything on the device goes. While it runs the
window stays, shows how far along it is where the system says, and cannot be closed; if it fails it says why and can
be answered again. A device that was formatted and then would not mount (a file system this machine's kernel does not
have) is formatted: the window closes and a notice says what did not follow, rather than offering to format it again.

Format is offered only of a volume that is not mounted, and refused of one that is ("STICK is mounted: unmount it
before formatting it"): what is open is not erased from under whoever has it open, and unmounting it first is asked
for in so many words.

It formats the whole device: a new partition table is written (which is what erases
what was there), one partition is made over all of it and formatted, and that is mounted.

**Rename** sets the volume's label. The volume is unmounted, labelled, and mounted again: a mounted FAT volume's
label cannot be set at all, and a volume is mounted at a folder named for its label, which a new label should change.

prism does not mount disc images and does not burn discs.

## Taking ownership

A drive formatted as ext4 with GParted mounts, and nothing can be put on it: ext4 keeps whose each folder is on the
drive itself, GParted runs as root, and so the drive's top folder is root's. Such a drive's menu has **Take
ownership**, which has UDisks2 (`Filesystem.TakeOwnership`) make that folder the user's. An administrator's password is
asked for, by the desktop's own prompt. It is kept on the drive, so it is done once; and it is of the top folder alone:
what is in it already stays whose it was. UDisks2 also closes the folder to everyone else (0700); prism puts back what
others could do there.

It is offered only where it is what is missing: of a removable volume the system does not run from, mounted, not
read-only, on a file system that keeps owners (ext2 to ext4, XFS, Btrfs, F2FS), whose top folder this user cannot
write in. FAT32, exFAT and NTFS are mounted as the user's. What prism formats as ext4 is the user's from the start.

## Which volumes are listed

The same ones GNOME's and Xfce's file managers list, by the same rules (GVfs's), so a machine set up for those is set
up for prism:

1. A device UDisks2 is told to ignore (`UDISKS_IGNORE` in a udev rule, which it reports as `HintIgnore`) is not a
   volume at all.
2. A mount whose line in `/etc/fstab` has `x-gvfs-show` is listed wherever it is mounted, and one with `x-gvfs-hide`
   is not. A partition not mounted is listed where its fstab line says `x-gvfs-show`.
3. With neither: the root is listed; what is mounted where desktops mount drives is (`/media`, `/mnt`,
   `/run/media/<user>`), and under the home folder; what is mounted where the system lives (`/boot`, `/nix/store`,
   `/var`…) or under a hidden folder is not; a removable volume is listed even when it is not mounted.

The sidebar lists where there is to go, or could be. A USB device with no table and nothing on it is listed, to be
formatted. A USB device none of which prism mounts is not: one that holds only a ZFS pool's member, swap, an LVM or
RAID member, or partitions nothing is recognised on (a stick that reads on another system and not on this one).
There is nowhere of it to go. It is on the System page, as every drive is, and asked of there: its card and its rows
of what is not mounted, right-clicked, offer "Safely remove" and "Format…" (the same entries the sidebar's menu has,
through the same gate, hidden and arranged by the same preferences), beside its device path to copy. Safely remove
of a device with nothing mounted powers its port down, as it does once a mounted one is unmounted, so that it is
pulled out with nothing in flight. A partition nothing is recognised on says so ("Nothing recognized"), with what
the drive's partition table says it was meant for ("MBR partition marked FAT32 (0xc)") and that no file system was
found, in place of a bare "Not mounted". Not so of a device in use (its pool imported, its swap on, something built
on it), of which nothing is offered, nor of one all of whose contents the system says to ignore.
A disk's other partitions, not mounted, stay on the System page.

## Without UDisks2

### The order they are listed in, and those left out

The sidebar lists the drives that stay first, then those that are pulled out, then the network's, each kind as the
system has them. A file system dragged among the others (within its own group; `ReorderableColumn`) is put where it is
let go, and from then on the place of every one of them is kept in the preferences, those not there at the time
among them once they have been: where one goes is said only among the others, which come and go.

```json
"drives": {
  "order": [ { "id": "uuid:1A2B-3C4D", "kind": "removable" }, { "id": "uuid:6f1e…", "kind": "internal" } ],
  "hidden": [ "mount:nas:/export/films" ]
}
```

A file system is known by what it is whenever it is there (`Volume.id`): its file system's own id where it has one, a
share by what it is a share of, and what is only mounted by where. One the kept order does not have goes after the
longest run of its kind in it, the topmost of those as long; with none of its kind, first where it is a drive that
stays and last otherwise (`DriveList.placed`). It is placed so each time until the order is next kept, by a drag.

"Hide filesystem", in a file system's menu with Shift held (as the menus' preferences have it, like any entry:
`builtin.hide-drive`), leaves it out of the list of every window. The menu of the heading "Filesystems" has "Show
all", which lists those left out too, fainter, in that window alone and for as long as it is open, where the same
entry reads "Unhide filesystem"; and "Reset sort order", which forgets the kept order, so that every file system now
and to come is listed in prism's again. All of it is a preference (`drivelist.kt`), which every window, a picker's
among them, is given as it changes.

### A drive prism is at work on

![The window that waits for a copy before a stick is removed](drive-leaving.png)

Asked to unmount or leave while prism is at work on it, a volume waits, and a window says what for and how much is
left of it ("Copy is in progress. 3 items remaining."), as the volume service has it at that moment (`LeaveLayer`,
`browser/drives.kt`): work says how far it is through its hold (`Holding.Held.tell`), a copy by the files still to
arrive and a delete by the entries still there. While the volume waits nothing new is begun on it: a hold asked for
is refused ("STICK is about to be taken away"), so a copy to it fails at once and no more thumbnails are made of what
is on it, though one being made is made to its end. When the last hold ends the volume leaves by itself, and the
window says that it has ("STICK may be safely removed.", "All operations complete."), with one button. Cancel,
Escape, or closing the window that asked, and the volume stays and is worked on again (`Volumes.stay`).

The red button stops the work (`Pressing.Force`): each hold on the volume is given what ends its work early when it
is taken (a copy's or a command's stop), those are asked, the window says what is stopping ("Stopping copy…"),
and the volume leaves once they have ended, as it would have had they finished. Cancelled meanwhile, the volume
stays and work begins on it again, thumbnails among it; what was stopped stays stopped. Nothing is unmounted from under work that is still writing; what cannot be stopped (a
thumbnail's program) is waited for. The button cannot be pressed for its first three seconds, which it counts down in
the room its words will have, and the keyboard starts on Cancel, so that a key pressed in passing leaves the volume
where it is.

What holds cannot see is what prism did not start: another program with a file open, or what a command prism ran
does somewhere prism did not send it. That is the system's to say, as before ("STICK is in use by vlc"), when the
unmount itself is refused. Nothing in an action says where it writes: a command holds the folders it runs in and the
places it is given, and no more is known of it.

UDisks2 is what mounts, ejects and formats on every Linux desktop; prism asks it over the system bus and needs no
privilege of its own. Where it is not installed, or there is no system bus, prism still lists what is mounted (read
from the kernel), offers nothing it cannot do, and says why: the Filesystems heading's tooltip reads "UDisks2 is not
installed, so prism lists what is mounted and cannot mount, eject or format". Nothing is greyed without a reason and
nothing fails silently. If UDisks2 is installed later, the next change of mounts finds it. On NixOS the module turns
it on (`services.udisks2.enable`).

Who may do what is polkit's decision, not prism's. A person at the machine mounts and ejects what they plugged in
without being asked; for what touches the system's own disks the desktop's password prompt appears, and prism's calls
wait for it. A prompt dismissed is not reported as an error.

## Across platforms

What a volume is, the states it can be in, what each state offers, and the gate are one model for every platform
(`desktop/volumes.kt`). A platform supplies two things (`VolumeBackend`): what volumes there are now, and how one
act is carried out.

| | Linux | macOS | Windows |
|---|---|---|---|
| What is there, and when it changes | UDisks2's objects over D-Bus, and the kernel's mount table: **built** | DiskArbitration's disk-appeared, -disappeared and -changed callbacks | `WM_DEVICECHANGE`, and the volume manager |
| Mount, unmount | `Filesystem.Mount` / `Unmount`: **built** | `DADiskMount` / `DADiskUnmount` | Volumes mount themselves; `FSCTL_DISMOUNT_VOLUME` |
| Take away safely | `Drive.PowerOff`, or `Drive.Eject` for media: **built** | `DADiskEject` | `CM_Request_Device_Eject` (the "safely remove" of the tray) |
| Busy | `DeviceBusy`, with who has files open from `/proc`: **built** | The dissenter DiskArbitration returns | The veto name `CM_Request_Device_Eject` returns |
| Format, rename | `Block.Format`, `Filesystem.SetLabel`: **built** | `diskutil eraseDisk` / `renameVolume` | The Virtual Disk Service, `SetVolumeLabelW` |
| Encrypted volumes | LUKS, through `Encrypted.Unlock` / `Lock`: **built, tested only against a stand-in** | APFS encrypted volumes | BitLocker To Go |
| Which are listed | GVfs's rules, above: **built** | What Finder lists (`MNT_DONTBROWSE` hidden): as now | Drive letters and mounted folders |
| Authorisation | polkit: **built** | Authorization Services | UAC |

On macOS today the sidebar lists the volumes under `/Volumes` as before, and offers nothing of the above: it has no
backend yet, and says so in the same way a Linux machine without UDisks2 does.

## Context menu

Each entry is one of prism's own, with an id, in the sidebar's menu. The Context menus page of the preferences lists,
arranges and hides them like any other ([menus](menus.md)):

| Id | Entry | Offered of |
|---|---|---|
| `builtin.mount` | Mount | A volume not mounted |
| `builtin.unlock` | Unlock… | An encrypted volume, locked |
| `builtin.unmount` | Unmount | One volume of a device that stays plugged in |
| `builtin.eject` | Safely remove, Eject, Disconnect or Unmount, as the volume leaves | Anything that can be taken away |
| `builtin.lock` | Lock | An unlocked volume, not mounted |
| `builtin.own-drive` | Take ownership | A removable volume, mounted, whose top folder someone else owns and this user cannot write in |
| `builtin.rename-drive` | Rename… | USB devices only |
| `builtin.format` | Format… | USB devices only, and not while mounted |

They are greyed while something is being done to the device or prism is at work on it. The same menu opens from a
mounted volume's row on the System page.

## Trying it

`tools/drives/check.sh` (as root, on Linux) starts a UDisks2 on a bus of its own, makes a loop device stand for a
stick, and runs prism's volumes against the real daemon and the real kernel: format, mount, hold, busy, rename, two
removals at once. See [testing](testing.md).

## Not done yet

- macOS and Windows backends: the model is ready for them, and neither is written.
- A key bound to a drive is bound to where it is mounted, not to the volume, so it is lost when a label changes.
- Unmounted partitions on the System page have no Mount entry there; they are mounted from the sidebar when the
  mount tables say to show them.
- Encrypted volumes are unlocked and locked through UDisks2 but were tried only against a stand-in service, not a
  real LUKS device.
- Formatting cannot be cancelled once started, and no progress is shown where UDisks2 reports none (a quick format).
- The trash on a removable volume is not emptied or mentioned when it is taken away.
