# The explorer

`prism explore` is a file manager made from the picker's own parts. The browser it shows (the listing, the sidebar,
the search, the menus, undo) is the picker's, in a mode that gives nothing back; around it, the explorer adds what a
file manager has and a picker does not: files opened with the desktop's applications, "Open with", the properties of
files, and a preferences window in which every key can be bound again. This document follows one double-click from
the listing to a running application first, since that one action passes through nearly every part; then it takes
the parts one at a time.

```bash
./gradlew :app:run --args="explore"
```

```bash
./gradlew :app:run --args="explore ~/Documents --index"
```

## A double-click, followed through

Say the explorer shows `~/Documents`, and the user double-clicks `report.pdf`.

**The browser decides what a double-click means.** The view sends `BrowserEvent.Activated(row)` to the reducer, the
pure function `step(state, input)` that every picker uses too. A picker would choose the file and finish. An explorer
is `Choosing.Exploring`, which chooses nothing to give back, so for a file the reducer asks for an effect instead:
`Effect.Open([~/Documents/report.pdf])`. A folder would have been gone into, as a picker goes into one. The reducer
does not open anything itself: it only says what should happen, which is what makes it testable without a desktop.

**The session carries the effect out.** `Session` runs every effect the reducer asks for, on a background thread,
against its `Services`: the disk, the index, the clipboard, the preferences, and the `Desktop`. `Effect.Open` is
answered by `desktop.open(paths)`.

**The desktop finds the file's type.** On Linux the desktop is freedesktop.org's (`desktop/freedesktop/`), and a
file's type is shared-mime-info's: `report.pdf` matches the glob `*.pdf` in the `globs2` file under each data folder's
`mime/`, so its type is `application/pdf`. A name that matches nothing is looked into: empty, text, or bytes.

**The desktop finds the application.** Which application opens `application/pdf` is said by the `mimeapps.list`
files, read in the order the specification gives: the user's own (`~/.config/mimeapps.list`, after the desktop's own
variant of it), then the system's, then the data folders'. The first default named for the type that is installed
wins; where none is named, the type's parents are tried (`text/x-kotlin` is a kind of `text/plain`), and then the
applications that say they open it. Say that is `org.gnome.Evince.desktop`.

**The launcher starts it, detached.** The desktop entry's `Exec=evince %U` is split into words as the specification
quotes them, and `%U` is replaced by the file, as a word of its own, so a name with spaces or quotes in it is one
argument and never text a shell reads. The command is then started through `setsid --fork`, which gives it a session
of its own and leaves it a child of init rather than of prism; where the user's systemd is running, it goes through
`systemd-run --user --scope --slice=app.slice` too, as desktops start applications, so it is not in prism's group of
processes either. Closing the window, or stopping the daemon, takes nothing it opened with it.

**On Linux, in a window of its own.** Many programs keep one process: Kate, gedit, a browser. Started a second time,
such a program hands the file to the window it has open, which shows it in a new tab and comes forward. prism asks it
for a new window instead (`freedesktop/newwindow.kt`), where it knows how. The words for that come from the entry's
own action for a new window, where it has one: gedit's `[Desktop Action new-window]` says `Exec=gedit --new-window`,
so `gedit --new-window %U` opens the file in a new window. Failing that, they come from what prism knows of the
program: Kate's `--new`, Geany's `--new-instance`, Mousepad's `--opening-mode=window`. The words go before the field
code, which in a Flatpak's entry is wrapped in `@@u … @@`. A program that has no way to be asked is started as it
always is. KWrite is one: it keeps one process over D-Bus, and has no option for another.

Whether files open this way is a preference, read on Linux alone: `linux.newInstance`, on unless it is turned off,
and `linux.newInstanceByType`, by MIME type, for the types said otherwise. What is said of a type holds for every type
that is a kind of it, unless that type says otherwise itself: `text/plain` said `false` is said of `text/x-kotlin`
too. "Open with" has a box for it, "Open in a new window", which starts as the type has it and sets it for the type
as the files are opened. Where the application chosen can't be asked, the window says so.

The scope is named for the application, as systemd's document for desktops names one:
`app-prism-org.gnome.Evince-1a2b3c4d.scope`, the desktop entry's name (or, for a command no entry starts, its
program) between the launcher's and eight random digits, with a `-` in it written `\x2d` (`AppScope`,
`desktop/freedesktop/scope.kt`). The name is what tells xdg-desktop-portal which application is asking for a file
chooser: it reads the app id it hands the chooser out of the name of the unit the caller is in, and hands an empty
one for a process in no such unit (one started from a terminal). The launcher starts applications the same way.
`systemd-cgls --user-unit app.slice` lists the scopes with what runs in each, and
`systemctl --user list-units 'app-prism-*'` the ones prism started.

**Its window is brought forward.** The launcher gives the command a token of the desktop's in its environment
(`XDG_ACTIVATION_TOKEN`), made from the double-click itself, which tells the compositor that the user asked for what
opens. Evince's new window asks with it to be brought forward; an editor running already, given the file by a new start
of itself, hands it to its window, which comes forward. Without one, a file sent to a window that is open already opens
behind prism's, and nothing says it did. docs/window.md says how the token is made.

**What came of it goes back to the reducer.** `Desktop.open` answers with an `Opening`: what was started (or why not),
and the files nothing opens. The session sends that back as `Answer.Opened`. A failure becomes a notice in the window;
a file nothing opens becomes a request, `Request.OpenWith([file])`, which the reducer asks of the window's owner with
`Effect.Ask`.

**The explorer opens a window for the request.** The session hands every request to the `Explorer` that made it,
which adds an "Open with" window to its list of windows; the list is what is drawn, so the window appears.

So a double-click touches the reducer (what it means), the session (doing it), the desktop (types, applications,
launching), and the explorer (windows). The rest of this document is those parts.

## Windows

The explorer's state is one immutable list of `ExplorerWindow`s, each one of:

| window | made by | what it is |
|---|---|---|
| `Browsing` | `prism explore`, "New window", "Open in new window" | a browser's `Session`, and the coroutine scope its work runs in |
| `Properties` | "Properties" (Alt+Enter) | the properties of some paths |
| `OpenWith` | "Open with…", a file nothing opens, the properties' "Change…" | an application chosen, to open files with or to be a type's default |
| `Settings` | "Preferences…" (Ctrl+P), or `prism settings` and `prism bindings` in a search (Ctrl+Shift+F) | the preferences window; there is only ever one. Asked for at its key bindings, it opens on that page, or goes to it where it is open |
| `Picking` | an action of the user's that asks for a folder ("Extract to…") | prism's folder picker, whose choice is the answer, given to the window that asked |

A `Browsing` window starts in a folder or in a place (`Start`): opening an archive opens one on the
archive's place, which a command lists (docs/menus.md).

`ExplorerWindows(explorer, palette, decorated)` is a composable that draws one window for each entry, keyed by its id.
Nothing else says what is open, so there is nothing to keep in step: a window is opened by adding it to the list and
closed by taking it out. A browser's window also closes when its session ends, which is what Ctrl+W, the app menu's
"Close window", and the window manager's close button all do, the same way a picker is cancelled.

Whatever opens the explorer's windows opens them one way (`Windows`, in `app/host.kt`): `ExplorerWindows` composed
inside an `application {}`, with one `Explorer`, asked for windows by whoever wants one. `prism explore` run where no
prism is running ends when the list is empty. The daemon stays running with none, and opens one when another `prism`
asks through the socket, when an application asks it to show a folder (`org.freedesktop.FileManager1`'s `ShowFolders`
and `ShowItems` are the D-Bus methods desktops use for that), or when the portal asks for a picker (docs/running.md).

A window that fails is taken out of the list like any other, and one more is added in its place:
`ExplorerWindow.Failed`, which says what the window was, what went wrong in a line and in full, and, for a window
that was browsing, where to open a browser again. Each window's work is done in a scope of its own, so a failure in
it is that window's (`Explorer.failed`), whichever of its coroutines it was in, and whether it came from the window's
drawing or from its work.

Each window has the title bar the window manager draws only with `--decorated`; without it, the dialogs show their
title at the top and close with their own buttons or Escape.

## A narrow window

A window made narrow keeps the path readable by giving up what is beside it, a part at a time (`Fit`, in
`browser/view.kt`):

- **The buttons at the toolbar's end** (thumbnails, filters, list or gallery) go under one button, in a menu
  (`viewMenuOf`), once the window is narrower than 960 dp; always, where the preferences say so ("Always use compact
  action area", on the Display page: `Preferences.compactActions`).
- **The field that searches the folder** is narrower with the window, evenly from 260 dp in a window of 1100 to 84
  in one of 480, so that it and the path give up room together and neither jumps. Below 480 dp it is put away,
  leaving a button: the button, or Ctrl+F, brings the field back, and it stays while the keyboard is in it. With
  something typed it stays as well, as wide as what is typed and no wider, the text cut short where it is too long.
- **Back, forward and up** go last, below 380 dp, into that same menu, at its top.
- **The sidebar** closes on its own once it would take a quarter of the window's width or more, and opens again as the
  window is widened. When is the user's (`SidebarCollapse`, on the Display page): never, a share of the window in
  hundredths, or a window narrower than so many pixels. It is the crossing of that line that closes and opens it,
  not every change of width: opened by its button in a window too narrow for it, the sidebar is open there
  (`BrowserState.sidebarOpened`, that window's alone and kept nowhere) until the window is next made wide enough,
  after which it closes for want of room as before. Its button pressed with the secondary button offers "Pin
  sidebar" (`sidebarPinned`): a pinned window's sidebar is never closed for want of room, and its button still
  closes and opens it.
  The button closes and opens the sidebar of its own window and no other (`BrowserState.sidebarShown`), and nothing
  is kept of it: whether windows start with their sidebar is a preference ("Show sidebar", on the Display page:
  `Preferences.sidebarShown`, the explorer's and the pickers' each their own).

## Themes

Light and dark are each drawn in a theme: prism's own, which are never changed, or one the user made
(`prism.preferences.ThemeStore`). The preferences say which theme is light's and which is dark's (`ToneThemes`), by
name. A theme the user made is a whole palette in a file of its own, `themes/<name>.json` in prism's folder for what
the user sets (`$XDG_CONFIG_HOME/prism/themes` on Linux, `~/Library/Application Support/prism/themes` on a Mac),
named for the theme:

```json
{
	"dark": true,
	"colours": {
		"Window": "#2b2d30",
		"Accent": "#aa5500",
		"Hover": "#ffffff14"
	}
}
```

Each colour is written by its name in primelibs' table of the palette's colours (`PaletteColour`), as `#rrggbb`, or
`#rrggbbaa` where it can be seen through. One the file leaves out is prism's own light or dark theme's, whichever
`dark` says, so a file written by hand, or by an older version, still reads.

The preferences window's Themes page (`explorer/themespage.kt`, `theming.kt`) chooses the two themes in use, makes a
new theme as a copy of whichever is shown, names and deletes those the user made, and lists every colour of the
theme shown. A colour is picked in primelibs' chooser (`ColourChooser`: a square and a strip, and the numbers of HSV,
RGB, OKLCH or OKLab, with how much of the colour there is). While the chooser is open every window, the preferences
window among them, is drawn in the theme being edited with the colour as picked (`ThemeStore.tried`), whichever
theme is in use; Cancel leaves the colour as it was. Nothing of a theme is written, or drawn once the chooser has
closed, until the preferences are applied.

A window of preferences closed with something changed in it and not applied asks first ("Exit without saving
preferences?"): by its Close button, its frame's, or Escape.

## Quick access, and preferences every window shares

The sidebar's quick access is the user's preference, not a window's (`QuickAccess`, in `preferences/quick.kt`). It is
one list of pins, in the user's order, each a place (prism's own: the Recents page, the System page, the home folder,
its well-known folders, the trash; or a folder) pinned for the windows its reach says (`Reach`): every window
(`Everywhere`), an explorer's alone (`Explorer`), every picker (`Pickers`), the pickers one program asks for
(`Program`, by the id the portal knows it by), or the pickers of one kind (`Picker`: those that open files, those that
save them, one or several into a folder, and those that pick a folder; `PickerKind`). Which window is which is a
`Context`: an explorer's, or a picker of a kind, for a program where the portal could tell which.

An explorer's sidebar shows its quick access in one group, "Quick access": what is pinned for every window, and for an
explorer alone. A picker's shows a group for each reach that has something in it, the most particular first: what is
pinned for its kind ("Save pickers"), for the program that asked (headed by the name its desktop entry gives it, and
its id where none does), for every picker ("Picker quick access"), and for every window ("Explorer quick access"); then
the file systems. A place pinned for two of those is shown once, in the first; a picker leaves out the trash, whose
entries it cannot give an application. A group's heading, clicked, folds it away to the heading alone, and that is kept
for every window of its role (`Preferences.sidebarFolded`, of `Fold`s); the first group's heading has the button that
arranges quick access.

A folder's menu pins it: in an explorer, "Pin to sidebar" pins it for every window; in a picker, for every picker, and
"Pin only for this program" (where the portal could tell which program asked) and "Pin only for this picker" pin it
for that program's pickers, or that kind's. The menu of something a window's sidebar shows takes it off the windows of
that role ("Unpin from sidebar"): what every window showed is then the other role's alone, and what only that role's
showed is unpinned; pinned again where it was taken off, it is pinned as it was, where it was, one pin and not two.
Prism's own places are pins as a folder is: moved, pinned for other windows, unpinned; one unpinned from every window
is kept unpinned (`QuickAccess.unpinned`), and one a later version adds is pinned for every window without asking,
where prism's own order puts it among those pinned so. That is kept by construction: a `QuickAccess` is made only by
`QuickAccess.of`, which keeps each place once for each reach (the first of any pinned twice so, opened by the keys of
both) and pins what of prism's own is neither pinned nor unpinned, whatever a file says. An older version's entries
(each shown in the explorer, the pickers, both or neither) read as pins for those windows, prism's own shown in
neither unpinned, a folder shown in neither not pinned.

Under quick access the sidebar lists the file systems ("Filesystems"): the root ("Root"), the drives plugged in,
mounted or not, and the shares mounted from other machines, as the desktop's volume service says them
(`Desktop.volumes`), each change of which makes every window's list again. A drive is mounted by opening it, taken
away with the button on its row, and renamed and formatted from its menu where it is a USB device: docs/drives.md
says what each does and what cannot go wrong, docs/network.md what is so of shares. Where there is no volume service
(no UDisks2, a Mac) the list is what is mounted in the folders desktops mount drives in (`/media`, `/mnt`,
`/run/media/<user>`), read from the kernel's mount table (`XdgPlaces.drives`), and nothing more is offered of it. A
folder there that nothing is mounted at is a folder, not a file system, and is not listed.
Whether a window shows them at all is quick access's to say, for the explorer and for pickers each
(`QuickAccess.filesystems`).

![The window that arranges quick access](quick-access.png)

The button beside the first group's heading opens a window over the browser that arranges quick access
(`quickaccess.kt`). Each group of it the window's sidebar can show is a section, under its heading (an explorer's
arranges the pickers' too, which it never shows), with every pin of it in order. A pin is taken anywhere on it but its
boxes and buttons and dragged to where it goes (the rest making room as it goes, as `ReorderableColumn` draws any list
the pointer reorders), several chosen together (a click chooses one, Shift and a click another) dragged together; let
go under another section's heading, it is pinned for that section's windows. One is moved up or down a place among its
section's by its buttons, or unpinned by its ×; its menu does those, and moves it to another section ("Move to"). In
the explorer's section a box says whether pickers show each pin too (unticked, it is the explorer's alone), and the box
over them all, beside the section's heading, stands for every one: ticked where every one is, barred where some are,
and pressed it ticks them all, or, all ticked already, clears them. Under the sections, apart from them, is the line
for the file systems, with a box for the explorer and one for pickers; then a field that pins a folder by its path,
read as the path across the top reads one (`~/Projects` is in the home folder), for the section the choice beside it
says (at first, where this window's "Pin to sidebar" would pin it); and "Reset", prism's own pinned for every window in
their own order before the folders pinned, which stay as they are pinned, and the file systems shown everywhere. A
section of no pins says "Nothing pinned" under its heading. The sections are as tall as ten pins at most
(`modalList`, measured from a pin as it is drawn, so larger text makes it taller), or as the window has room for where
that is less, and scroll past that, over what is under them, which stays where it is; what is dragged near the top or
the bottom of them scrolls them under it. What is changed is changed in the window's own copy: the sidebar
behind stays as it is, the window says "Unsaved changes", and "Apply" keeps the copy, at which every window shows it,
and leaves the window open; "Close", or Escape, leaves with what was not applied forgotten, as a settings window's is.
A change is undone and done again by the keys for that (Ctrl+Z, Ctrl+Shift+Z) while the window is open: the copy's own
changes, not what the browser undoes of the disk. Quick access changed from elsewhere meanwhile (a folder pinned in
another window) is taken up by a copy nothing was changed in; one that was changed stays as it is, and applied, is what
is kept. The sidebar, and this window, are drawn as large as the preferences' sidebar size says (Display, "Sidebar");
Ctrl and the wheel do not zoom them.

Arranging changes the window's sidebar at once, and asks for `Effect.Arrange(quick)`, which the session writes to the
`PreferenceStore`. Every session collects the store's `StateFlow<Preferences>` and makes its sidebar again whenever it
changes, so every other window follows.

Shift and a digit, one to five ("Sidebar item 1" to "Sidebar item 5", in the Sidebar keys), open the sidebar's rows
as it shows them, counted from the top across its groups: in a picker, what is pinned for its kind first, then for its
program, for every picker, for every window, then the file systems; a group folded away counts none of its rows. Each
of those rows says its key at its end, faint, as a menu says an entry's. They are heard where no field types them
(`Scope.Leftover`), so Shift+1 still types "!" in the address bar or a name.

### Keys, and the windows that hear them

A key is bound to an action as an explorer has it, heard in an explorer, and in every picker too until the action is
set for pickers; to an action as it is set for pickers, heard in every picker; or to a place of the sidebar, heard
wherever the place is shown: a pin's keys are kept with the pin (`Pin.keys`), and go with it when it is unpinned, and a drive's are
kept by where it is mounted (`QuickAccess.drives`), heard wherever the file systems are shown (`keymap.kt`). So one key
can be two things' in two windows, Ctrl+1 one folder in GIMP's pickers and another in Inkscape's, and two things' in
one: there the more particular is the one heard, as quick access's groups are ordered (`Windows.specificity`): a kind of
picker's over a program's, a program's over every picker's, every picker's over an explorer's and every window's. An
action set for pickers is as particular as every picker's; one a picker inherits, as an explorer's. What a window hears
is its role's actions and its sidebar's places laid on one another in that order, each taking its keys
from what is under it (`Keymap.heardIn`), so no window has two things to do for one key. A place's key is heard where
no field types it (`Scope.Leftover`), as Shift and a digit are.

### Binding a key

![The window that binds a key](bind.png)

"Bind shortcut…", in the menu of anything the sidebar shows, opens a window that binds a key to it (`bind.kt`). A key
pressed in its field, or a mouse button pressed over it (the middle, back or forward), is the key offered; Escape
leaves, and Tab goes on to the buttons, so neither is offered. Under it: where it works ("Works in", the windows its
pin is shown in); the keys it has ("Current"), each taken away by its ×; and what else has the key offered, where both
would be heard (`Keymap.clashes`): what is as particular, which loses the key ("Replaces", in red); what is less
particular, which keeps it everywhere this is not heard ("Overrides"); and what is more particular, heard instead of
this where both are ("Overridden by"), each with where. So a key bound for every picker on one of their pins outweighs
"List view" in pickers, which keeps it in the explorer, and is outweighed in save pickers by what is pinned for them
with the same key; and a key on a pin for save pickers is no clash for one on a pin for open pickers, since no window
shows both. "Apply" keeps it, written to the preferences as they are then (`Keymap.applied`): the sets of keys that
changed, and the keys of the pins and drives that did, on quick access as it is, whatever else changed meanwhile.

The sidebar itself is put away and brought back by the button after the window's menu, or "Toggle sidebar" (F9, in
the Sidebar keys): the listing takes its room, and the toolbar stays as it is. That is the one window's, and kept
nowhere; whether windows start with their sidebar is a preference, for the explorer's windows and for pickers each
(`Preferences.sidebarShown`, "Show sidebar" on the Display page), which a window follows until it is closed or
opened there by hand.

The store is a file, `$XDG_CONFIG_HOME/prism/preferences.json`. A process has one store of it (`preferencesHere`,
`app/search.kt`), which reads the file once, as the process starts, and hands every window what it holds and each
change as it is made: a window never reads the file, and nothing reads it again because it changed. Every window is
the running prism's, so a folder pinned in the explorer is in the next picker's sidebar too, and in any picker
already open. A file changed by hand while prism runs is read the next time prism starts.

The store is a `Stored<Preferences>` (`shared/stored.kt`): a value kept in a file, which is what every file prism
rewrites is (this one, `usage.prism`, `launches`, `recent-folders`, what the index keeps of unmounted file systems;
`mimeapps.list` and what the portal reads are `OnDisk`, the same thing not held; the index's own snapshots are a
`Snapshot`). Such a value has one way to be changed, `update { … }`, given the change as a lambda with the value as
its receiver (`preferences.update { arranging(quick) }`), and that does all of it: it takes the file's lock, reads the
file as it is, makes the change to that, writes the result whole (to another name in the same folder, flushed to the
disk, and renamed over the file), and hands it to every window. So no caller can write without reading, read outside
the lock, leave half a file, or change a setting and not say so; and whenever prism is killed or the power goes, the
file is the old one or the new one. What a file's bytes say is its `Format`'s (`PreferenceFormat`, JSON); a file that
cannot be read is every default meanwhile, and is copied beside itself (`.unreadable`) before anything is written
over it, which is so of every stored file.

A window run as a process of its own (`--isolated`, or with no prism running) has its own store, and is not told what
the running prism changes, nor the running prism what it does; but neither undoes the other's changes, since each
change is made to the file as it is when it is written (under `preferences.json.lock`), not to what the process last
read.

```json
{
    "quickAccess": {
        "pins": [
            { "place": "Home", "reach": "everywhere", "keys": [] },
            { "folder": "/home/avery/Projects", "reach": "explorer", "keys": ["Ctrl+1"] },
            { "folder": "/home/avery/Art", "reach": "program:org.gimp.GIMP", "keys": [] },
            { "folder": "/home/avery/Exports", "reach": "picker:save", "keys": [] },
            { "place": "Trash", "reach": "everywhere", "keys": [] }
        ],
        "unpinned": ["Music"],
        "filesystems": { "explorer": true, "picker": true },
        "drives": { "/media/avery/usb": ["Ctrl+U"] }
    },
    "bindings": {
        "SearchIndex": ["Ctrl+K"],
        "Up": ["Alt+Up", "Backspace", "Mouse Back"]
    },
    "terminal": "ghostty"
}
```

`quickAccess` is null until the user arranges it; until then the sidebar shows prism's own places, each pinned for
every window, in their own order (and those of the list above that it neither pins nor unpins, pinned so). A pin's
`reach` is a word: `everywhere`, `explorer`, `pickers`, `program:` and the program's id, or `picker:` and `open`,
`save` or `folder`; its `keys`, the chords that open it where it is shown, written as the bindings are. An older
version kept a list of paths, `pinned`, in its place: where only that is there, it is read as quick access (the paths
in their order, for every window, prism's own among them, and those of prism's own it left out unpinned, since the user
had unpinned them; the trash, newer than it, pinned), and it is dropped the first time quick access is arranged. `bindings` holds only the actions whose chords differ from their
defaults; an action named with an empty list has no chord at all. `terminal` is null for the desktop's own terminal;
otherwise the terminal chosen, in one of the forms "Choosing the terminal" (below) shows. A file that does not read as
preferences leaves every default in place, and is copied beside itself with `.unreadable` after its name before
anything is written over it, so nothing written by hand is lost.

Every setting is written, defaults too, so that the file shows everything there is to set. The file is written as
prism opens it, where it is not there yet, or where it leaves a setting out (`PreferenceFile.open`,
`PreferenceFormat.lacksAny`): a file an older version wrote gains the settings added since, and one written by hand
gains what it did not say, with what it did say kept. A file that cannot be read is left as it is until something
is changed. Some settings are written even though no window sets them: `linux` (below, "On Linux, in a window of its
own") is changed by hand, or by "Open with".

Recents, first in quick access, is the page docs/picker.md describes ("Recents"). In the explorer it shows the most
relevant folders (among those it shows, and wherever any application was answered from), the newest files the index
saw made, the files and the folders pickers were lately answered with (for every application together), and the
folders gone to most: as tabs or in groups, and as a list or a gallery, as a picker's page is. The explorer records no file or folder as recent, but the
folders it goes to are counted for "Frequently accessed". It is also where what is hidden from the page is gone
through: "Show hidden", at the end of the page's bar, lists it, faint, to be put back from its menu.

## The System page

System, in quick access, shows the machine's drives and how full each is, where a folder's rows would be, as Windows'
This PC does. How full is a fact of the room files share, which is not a fact of where they are mounted: a ZFS pool's
datasets each mount at a folder of their own and all take from the pool; a btrfs's subvolumes all take from one file
system; a drive's partitions each take a part of the drive. So the page groups by what shares room (`Storage`, in
`desktop/storage.kt`):

- **A store** is a drive and everything on it, or drives taken together where something spans them: a ZFS pool
  mirrored over two disks, an LVM volume group, a RAID, a btrfs over several devices. Each is a card: what it is ("2 ×
  WDC WD40EFRX-68N", "Hard disks · sda, sdb · 3.6 TB each"), what can still be written to it of all its room (or that
  it can only be read, or that nothing of it is mounted), and a bar. The arrow at its end folds it to its bar.
  Right-clicked, it offers each drive's devlink to copy: its path in /dev/disk/by-id by its model and serial
  (`/dev/disk/by-id/nvme-Samsung_SSD_980_PRO_2TB_…`), what a pool or a mount table is best given.
- **The store the computer was started from** has its icon in gold, which says so when the pointer rests on it: the one
  with the partition the firmware started it from, as its EFI variables record it; where nothing records that (a BIOS),
  the one the system's root is on, which says that instead.
- **Its bar** is the store's room, one block for each part of it, as wide as the part is large: a file system's used
  part in its colour and its free part in a tint of it; swap the same in grey; a partition with nothing mounted grey
  (what is on it is not known); room no partition takes left empty. So one bar says how full the drive is and which of
  what is on it is large. A block too small to see beside the rest (an EFI partition) is drawn a few pixels wide, in one
  colour: its used and free parts would be too thin to tell apart.
- **Under the bar**, a row for each part, in the bar's colours: a file system by the folder it is mounted at, its
  label, type and device, where else it is reached (a btrfs's other subvolumes, a folder it is mounted at again), and
  what it has free of how much; a pool by its name, then each dataset with what it holds of the pool, the largest first,
  at each folder it is mounted at; swap, with how much is in use;
  a partition not mounted, by what udev says is on it ("Windows · NTFS · sdd1 · not mounted"); room unallocated. A row
  of something mounted opens it, and right-clicked offers what a drive in the sidebar does.
- **Network shares** are a store of their own, last. A share that does not say how full it is within a moment (one
  that is down) is said not to be answering, rather than holding the page up.
- What is nearly full (90%) says so in the danger colour. A file system that can only be read (an image, a squashfs,
  one mounted read-only) is said to be read-only, and is never said to be full.

The page shows one kind of store at a time, chosen by the buttons beside its title: the drives in the machine (where the
system is, the store with the file system mounted at `/`, first), removable ones, and the network's shares. The page is
read as it opens and every few seconds while it is shown, by the session rather than the view, so a drive plugged in
appears without asking; the search field narrows it to the stores and parts whose words have what is typed. Which kind
it shows, and which stores are folded, are the page's own (`Location.System`), kept as it is read again; left for a
folder and come back to with Back, it shows them as they were, read afresh.

How Linux's is read (`desktop/freedesktop/storage.kt`), as any user can, with no root and no D-Bus service:

- drives and partitions from /sys/block (size, removable, whether it spins, its model; the bus from where it sits in
  /sys/devices); what sits under /sys/devices/virtual (a loop device, device-mapper, a RAID) is made of drives, not one;
- what is mounted from /proc/self/mountinfo, grouped by superblock, so a btrfs's subvolumes are one file system; a
  folder of one mounted again (a bind mount) is left out, as is what holds no drive's files (proc, tmpfs, an overlay,
  a squashfs on a loop device);
- which drives a file system is on by following its device in /sys down through what it is made of (`slaves`: LUKS,
  LVM, RAID); a btrfs's devices by /sys/fs/btrfs; a ZFS pool's members by udev's record of each partition
  (`ID_FS_TYPE=zfs_member`, labelled with the pool's name), or by `zpool list -vHPL` where udev has none;
- how full by statvfs, each on a thread of its own and given a moment, as a dead network share would hang whoever
  asked; a pool by `zfs list`, which says what each dataset holds of its own (used, less its children's), or, without
  it, by statvfs of each dataset mounted. `zfs list` is asked for JSON (`-j`, OpenZFS 2.3 and later), read as a tree
  by the names it needs, so what it does not know (its version, each dataset's type and source, and whatever a later
  version adds) is passed over; where `-j` is not known, for its scripted lines (`-H -p`). Where each dataset is
  mounted is not asked of ZFS (its `mountpoint` says `legacy` for one the system's mount table or systemd mounts):
  mountinfo says, whatever mounted it, at every folder;
- what is not mounted by udev's records, and swap by /proc/swaps, followed down to the partition under it where it is
  on another device (swap encrypted with a key of the moment, as NixOS's disko makes it);
- the drive the computer was started from by the EFI variables (as any user can read them): the boot loader's record
  of the partition (`LoaderDevicePartUUID`, which systemd-boot keeps), or else the firmware's boot entry it started
  (`BootCurrent`, then that `Boot####`'s device path, whose hard drive node names the partition by its GUID), matched
  to udev's record of each partition's GUID;
- each drive's devlink by udev's record of its links (`S:disk/by-id/…`), or the links in /dev/disk/by-id that lead to
  it.

## Properties

The properties window shows what Explorer's and Thunar's do, worked out from the file's `Facts` (`desktop/facts.kt`)
by plain functions (`generalOf`, `tallyOf`) that the tests call directly:

- the name, the type as the desktop names it ("PDF document (application/pdf)"), and the folder it is in;
- what opens it, with "Change…", which opens the application chooser to set the type's default;
- the size: for a folder, what it holds is added up on a background thread while the rest is shown ("Calculating…",
  then "4.2 MB (4,400,000 bytes)" and "120 files and 8 folders");
- when it was made (statx's birth time, where the file system keeps one), modified, and last read;
- where a link leads.

Several files are counted together ("3 items, 2 files and 1 folder"), with one type and one location where they share
them.

For one file, the Permissions tab shows its owner and group and a box for each of read, write and run (for a folder,
"go into") for the owner, the group, and everyone else. A box ticked changes the file at once, as Thunar's does, and
the file is read again, so what is shown is what is on disk. Someone other than the owner (or root) sees the boxes but
cannot tick them.

## Open with, and defaults

The chooser lists first the applications that open every type among the files ("Recommended"), then every other
application, by name. Typing narrows both; the arrows move through what is shown, and Enter or a double-click
confirms. For files that are all of one type, a box offers to make the one chosen that type's default as well. On
Linux, another box says whether they open in a new window of the application's ("On Linux, in a window of its own",
above): what it is set to is kept for their type, where the files are all of one.

A default is set as every desktop's settings set it: in the user's `mimeapps.list`, as the `[Default Applications]`
entry for the type, with the application added to `[Added Associations]` too, so other file managers and `xdg-open`
see the same choice. The explorer counts the defaults it has set, and the properties window reads "Open with" again
when that count changes.

## Applications, as they are listed, and their icons

"Open with" lists applications; so does anything that starts them by name. What an application is comes from its
desktop entry (`desktop/freedesktop/entries.kt`), read as the Desktop Entry specification says:

- **Whose entry counts.** Say `/usr/share/applications/firefox.desktop` is installed, and you write
  `~/.local/share/applications/firefox.desktop`. Yours is the one, wholly: the data folders are read the user's
  first, and an id's first entry is the only one looked at. If yours says `Hidden=true`, there is no Firefox, as
  far as prism is concerned, which is how the specification has a user take an application away. The same goes for
  an entry there that is not an application, or cannot be run.
- **Whether it is shown.** `NoDisplay=true` keeps an entry out of what a person chooses from (`Applications.all()`),
  and so does `OnlyShowIn` or `NotShowIn`, where they say the entry is for other desktops than this one
  (`XDG_CURRENT_DESKTOP`, whatever case either is written in). It is installed all the same, and still opens the
  types it says it opens.
- **Whether it is there.** An entry whose `TryExec` names a program that is not on the `PATH` (or a path that is not
  a program) is not installed.
- **What it says, in your language.** `Name`, `GenericName`, `Comment` and `Keywords` are read as `Name[de]` and the
  like where the entry has them for the language messages are in (`LC_ALL`, else `LC_MESSAGES`, else `LANG`), the most
  particular first: for `sr_YU@Latn`, that, then `sr_YU`, `sr@Latn`, `sr`, and then the key with no language.
- **What else it does.** `Actions=new-window;new-private-window;` names groups (`[Desktop Action new-window]`), each
  with a name and a command of its own: an `ApplicationAction`. `application.doing(action)` is the application
  started to do that, and is launched as any application is, its `Exec` filled in the same way.

An entry with no `Exec` has nothing to run, and is not installed. One that says `DBusActivatable=true` and gives no
`Exec` is started by a message on the session bus, which prism does not send yet.

An application names its icon (`Icon=firefox`), and `Desktop.icons` finds the file
(`desktop/freedesktop/icons.kt`), as the Icon Theme specification says. Asked for `firefox` at 32 pixels on a
display of twice the density:

1. A path (`Icon=/opt/app/logo.png`) is the picture itself. A name written with its kind (`firefox.png`) is the name.
2. The user's theme is looked in: its `index.theme` lists its directories and says of each what size its pictures
   are, for what scale, and how they may be used at other sizes (at that size alone, between a least and a most, or
   within a few pixels). A directory that says it is for 32 pixels at scale 2 is looked in first; failing those, the
   directories are tried nearest first, by how far their pictures are from 64 real pixels. A theme's pictures are in
   its folder under every folder of themes (`~/.icons`, then each data folder's `icons`), since an application adds
   its icon to `hicolor` in a folder of its own, though one `index.theme` describes them all.
3. Then each theme that one inherits from, each once; then `hicolor`; then a file of that name lying in a folder of
   themes, or in `pixmaps`.
4. Only if the whole name is nowhere is it tried with less of it: `folder-music-symbolic`, then `folder-music`, then
   `folder`.

PNG and SVG are found (an SVG first in a directory that scales); XPM is not. Which theme is the user's is the first
of these that names one that is installed: `PRISM_ICON_THEME`; `gtk-icon-theme-name` in GTK 4's `settings.ini`, then
GTK 3's; `[Icons] Theme` in `kdeglobals`; GNOME's setting, asked of `gsettings` if it is installed; then Adwaita,
breeze or Papirus; then `hicolor`. A theme is read once, and every answer kept, so asking for a few hundred icons each
time a window opens costs a few hundred lookups in a map; `icons.reread()` forgets both, as
`applications.reread()` reads the entries again.

## The bindings window

Every key the browser answers is an `Action` (`browser/bindings.kt`) with default chords: "Search everywhere" is
Ctrl+Shift+F, "Back" is Alt+Left and the mouse's back button. The view never names a key; it looks up the chord it
was given. So any action can be bound to any chord, and the preferences window's "Key bindings" page is where that is
done, the way a game's controls are set.

![The key bindings page](explorer-keys.png)

The actions are listed in the groups they belong to, each group together under its name: Navigation, Search, View,
Cursor, Selection, Files, History, Windows, and the user's own Custom actions
(docs/menus.md), each with the chord it names as its default. A group is a `KeyGroup` every action names
(`Action.group`), and the page lists the groups in the order the actions are in, so an action added to the enum is on
the page, under its group, with nothing else to change. Where an action does not act from anywhere, the row says
where under its name ("in the file list").

The filter narrows the list by what is typed (an action's name, a group's name, or a chord), keeping each action
under its group and leaving out any group with nothing in it; "Find by shortcut" narrows it to what a chord pressed does;
and once any key is not as it came, a chip says how many are ("2 changed") and narrows it to those. A row whose keys
are changed has a dot before its name and a "Reset" at its end.

**A picker's keys.** The page has three tabs, "Explorer", "Pickers" and "Sidebar items". The actions' keys are kept in
two layers (`KeyLayer`, `Layered`, primelibs' `prime.keys`; `EXPLORER_KEYS` and `PICKER_KEYS`, `browser/bindings.kt`):
an explorer's, and a picker's, which inherits the explorer's. On the pickers' tab everything a picker does is listed
(it has no "New window", no "Preferences") with the keys it has there; a row that is the explorer's says "Explorer"
where an explorer's row would have nothing. A key given on that tab is set for pickers, for that action alone: the row
is marked, counted ("1 set for Pickers"), and "Inherit" makes it the explorer's again. Everything not set for pickers
goes on following the explorer's tab. Where an action set for pickers and one a picker inherits have the same key, the
one set has it in a picker, and the other's key is marked on both tabs, saying so.

![The pickers' keys, one set for pickers](explorer-keys-pickers.png)

The preferences keep each layer as what is set in it: `bindings`, what an explorer's differ in from the defaults, and
`pickerKeys`, what pickers' differ in from the explorer's. Preferences written before the layers, when pickers had
either the explorer's keys or a whole set of their own (`pickerBindings`), are read as the layers that come to the same
keys (`Preferences.keys`), and written as layers the next time the keys change (`Preferences.keyed`).

**The sidebar's places' keys.** The "Sidebar items" tab (`SidebarKeys`, `explorer/sidebarkeys.kt`) lists every pin in the
group the sidebars show it in (the explorer's quick access, the pickers', each program's, each kind of picker's: every
one, which no one window's sidebar shows together) and each drive, with the keys that open it; a key clicked, or the +
after them, opens the window that binds a key ("Binding a key", above), and a key's × takes it away. Keys are heard as
"Keys, and the windows that hear them" says, so the other tabs say so too: a key given an action is taken from the
places as particular as the action, heard where it is, and the line that says what it was taken from names them; and a
key something more particular has somewhere is drawn in red (`marksOf`, `explorer/sidebarkeys.kt`, given to the page
as its `BindingMarks`), saying where, and by what, when the pointer rests on
it. What is bound to the places is written on quick access as it is when the window applies, whatever else changed in
it meanwhile (`QuickAccess.keyedAs`).

**Every window's keys are bound on this page.** It is one composable (`BindingsPage`, primelibs' `prime.settings`)
over one value (`Rebinding`), and what is bound is anything that is a `Bindable`: the browser's actions, the user's,
and the launcher's, whose window of settings has the same page (docs/launcher.md). A set of bindings says which chords
it takes: the launcher's take none that types a character, since its keyboard is always in its field, and the page
says so where one is pressed.

Each action is a row, with a chip for each of its chords and a "+" for another. Clicking a chip makes it wait ("Press a
key…"). The next chord pressed is taken: a key with whatever of Ctrl, Alt, Shift and Meta are held, or a mouse button
(the middle, back or forward; the left and right buttons are what clicking is). Escape stops waiting instead. A chip's
× removes the chord, and "Reset" puts an action's defaults back ("Inherit", in a layer that inherits: what it inherits).

A chord does one thing, so a chord given to one action is taken from any other that had it, and the page says so
("Mouse Back was removed from “Back”."). For the actions that move the cursor through the list, Shift and Ctrl are part of
the move (Shift extends what is chosen, Ctrl moves without choosing), so a move is bound to its key alone and claims
that key with any modifiers. This rule lives in one place (`Bindings.bound`, using the same test as `Bindings.clashes`),
and the page only shows its result.

Where an action acts depends on its scope:

| scope | acts | examples |
|---|---|---|
| Window | anywhere, for a chord no text field types (one with Ctrl, Alt or Meta, a function key, a mouse button); from the listing, for any chord | Back, Search everywhere, Refresh, New window |
| Listing | from the listing only, since a text field uses the same keys for its own text | Copy (Ctrl+C), Rename, Move to trash |
| Movement | from the listing | the arrows, Page Up, Home |
| Leftover | wherever the focused control does not use the key itself | Escape, Undo |

So binding "Parent folder" to plain Backspace makes it act from the listing alone, since in the address field
Backspace must delete a character.

Nothing is written while the window is open. Saving writes only what was changed there, over the preferences as they
are by then: a folder pinned in another window while the bindings were being changed stays pinned. The window holds
its edits as one immutable value, `Settings`: the preferences as they were when it opened (`base`), the preferences as
the window has made them (`edited`), and beside those what a page holds that is not yet a preference (a command line
half typed, an alias with something wrong in it, the bindings being rebound). A page that sets preferences as they
are held, as Display and Input do, is given the preferences and what changes them, and knows nothing of the window.
`over(current)` does the merge, by the one function that says how one `Preferences` is written over another
(`explorer/written.kt`), which the launcher's settings write by too; `writtentest.kt` holds it to every setting
there is, so one added later cannot be left out of it.

The window itself (its pages down the left, the one chosen beside them, Apply and Close along the bottom, and a
chord awaited taking every key) is primelibs' `SettingsFrame` (`settings`), which the launcher's settings are drawn
in too. What it listens for while a key is rebound is primelibs' `Rebinding` (`keys`).

**Aliases.** The "Aliases" page sets the names a search can use for queries written often (`projects@`; docs/search.md,
"Aliases"): a row for each, its name and its query typed where they are shown, the query coloured as a search's field
colours one. What is wrong with a row is said under it as it is typed, and while anything is, the window says so
where it says "Unsaved changes" and does not apply. The launcher's settings have the same page (`AliasesPage`,
`explorer/aliasespage.kt`), and either window writes the aliases only where it changed them.

**Indexing.** The "Indexing" page sets what the index leaves out (docs/daemon.md, "What is left out, and what is
hidden"). The user's own rules come first, with the field that adds one: a folder's path (`~/Games`) or a search
(`build/`), read as it is typed and said to be which; what is no rule says why and cannot be added, so nothing on the
page is ever wrong. Under them are prism's own, each with a switch. Every rule says what it does, Ignored (not
indexed) or Hidden (indexed, and found only by a search that includes its path), and is changed where it says so;
Reset puts prism's own back as they come. Applied, the running prism's index is made to agree at once. The launcher's
settings have the same page (`ExcludingPage`, `explorer/excludingpage.kt`), without what is above the rules.

Above them, in the preferences' own window, is the index itself. Its card says how the index is kept, as the
Renderer page says how windows are drawn: a tick and "Live monitoring via eBPF" (or FSEvents), with where the probe
is; a tick and "Periodic rescan, next in 12 minutes" where live monitoring is off, or a warning where it is on and
unavailable, with why; or a red cross and "Indexing disabled" where nothing updates it. While it is being read, it
says how far that has got instead. These come from what the daemon says of itself (`Keeping`). A prism with no daemon
says so instead: "Isolated instance" (`--isolated`) or "Daemon not running", and when it loaded the index from its
file and how many entries it has, or why it has none; it offers no Rebuild index, since what it read stays as it was
read. Every one of them names the index's file, which a click shows chosen in a window of its folder, or says that the
daemon keeps its index in memory only (`--in-memory`). Where the index comes from is an `IndexSource`, which the
command that started the prism sets. Beside them, for the daemon's index, are Monitor and Rebuild index.

Under it, "Index updates" has four switches, all on unless turned off (`"indexing"`, `IndexUpkeep`): Rescan on
startup (`scanOnStart`), Live monitoring (`watch`: eBPF on Linux, FSEvents on a Mac), Periodic rescan
(`fallbackScans`: every 30 minutes while live monitoring is off or unavailable) and Event log (`monitor`: the last 60
seconds of file system events, for the index monitor). Applied, the running daemon does as they say at once
(docs/daemon.md, "What the daemon does on its own"); with the first three off, the index changes only when it is
rebuilt, and searches use it all the same.

**The index monitor** (`explorer/indexmonitor.kt`) shows the file system events of the last 60 seconds
(docs/daemon.md, "The index monitor"), grouped by process in 5-second windows. It opens on a table of the groups,
latest first: when each began, the process's name and PID, and how many events it has ("1,523 (200 kept)" where it
kept the first 200), with a button to copy the PID on the row under the pointer. A group's row opens its events in
its place: when each was heard, to the millisecond, what was done (created, deleted, moved, with a glyph of its
colour) and its path, its folder faint; Back, or Escape, goes back. Times are written as the Display page's date
format writes them, to the second or the millisecond (`DateFormat.writeTime`).

Both tables are read again twice a second, unless Pause is pressed: then the groups are a copy of the log as it was,
held until Resume or until the monitor is closed, while the log goes on recording. Both are narrowed by the chips
Created, Deleted and Moved (none picked shows every kind) and by the field Ctrl+F (Cmd+F) goes to: the groups by their
process's name first, then by their events' paths; a group's events by their paths. A row's path, or a group's PID,
is copied by the button on the row under the pointer, and Copy list copies the table as it is narrowed, a line a row,
tab-separated. The monitor's state is a small value (`Monitoring`: closed, the groups, or one group's events over
them, each with its search and its filter of kinds), and what each shows is worked out from it and the log alone.

![The Indexing page](indexing.png)

## Across platforms

Everything above the `Desktop` interfaces (`desktop/desktop.kt`) is the same on every platform: the browser, the
explorer's windows, the properties, the chooser, the bindings. What differs is behind the interfaces:

| interface | Linux (written) | macOS (to write) | Windows (to write) |
|---|---|---|---|
| `FileTypes` | shared-mime-info's globs | uniform type identifiers, mapped to MIME types where they have one | the registry's extensions and their content types |
| `Applications` | desktop entries and `mimeapps.list` | Launch Services (`LSCopyApplicationURLsForURL`, `LSSetDefaultRoleHandlerForContentType`) | the registry's `OpenWithProgids` and the user's choice |
| `Icons` | the Icon Theme specification's themes | the application bundle's `.icns` (`NSWorkspace iconForFile`) | the executable's own (`SHGetFileInfo`) |
| `Launcher` | `setsid --fork`, in a systemd scope where there is one | `open -a`, which Launch Services starts outside prism already | `ShellExecuteEx`, likewise |
| `Places` | the XDG user directories, and `/media`, `/mnt` | `~/Library`'s well-known folders, and `/Volumes` | the known folders, and the drives |
| `FileFacts` | the JVM's POSIX views, statx for when a file was made | the JVM's POSIX views give all of it | the JVM's DOS and ACL views |

`currentDesktop()` picks the implementation, and says plainly that there is none yet elsewhere. The two X11 helpers
the windows use (the focus watch and the title bar's tone) do nothing where the window is not on X11. The index and
its watcher are Linux's alone (eBPF), and are the larger part of a port: on macOS, FSEvents would take the watcher's
place; on Windows, the USN journal.

## A folder shown is kept as it is on disk

A window shows what its folder holds as that changes, whoever changed it: a file extracted beside an archive, a
download finishing, something made in a terminal. What says so is a `FolderWatcher` (`browser/source.kt`), which a
browser's services are given: the JVM's watch service here (inotify on Linux), and whatever another platform has
behind the same interface. It says which entries changed (`Touch.Entries`: made, removed, written to, their
permissions or dates changed), or, where it cannot (it lost count, or the folder itself went), only that something
did (`Touch.Everything`). The pickers are given the same watcher.

A change is applied as a change, a moment after it is made, so that many made together (a build writing a thousand
files) are one:

- **Only the entries that changed are read** (`Effect.ReadEntries`, one statx(2) each), however many the folder
  holds. The whole folder is read again only where the watcher could not say which.
- **The listing is what it was but for those** (`Listing.Shown.with`): the rows that came are put in their places
  among the rest, which are not put in order again.
- **What is not seen changes nothing that is drawn.** Where no row shown differs (a hidden file written to while
  hidden files are not shown, a file made while only folders are), the listing shows the very rows it showed, and
  nothing of it is composed again; where nothing at all differs (a file written with what it held), the window's
  state is the very state. So a home folder whose history and log files are written all day is drawn once.
- **What is chosen and where the cursor is stay as they were.**

Reading a folder, which is all showing it does, changes nothing in it and is told of by no watcher: a folder shown is
never read again for having been read.

## Choosing with a rectangle

A press where no row is, held and dragged, draws out a rectangle, and the rows it touches are chosen, in the list and
in the gallery, in a folder, a search's results, or a place. With Ctrl held it adds to what was chosen. It takes in
the rows in sight: it does not scroll the listing as it is dragged.

## Drag and drop

Rows and tiles drag as files, into other applications and onto folders in prism; the folder rows, the listing between
them, the places in the sidebar and the steps of the path take files dropped on them. Pressing one of several chosen
rows keeps them all chosen until the press ends, so that a drag of it drags them all; let go without dragging, it alone
is chosen, as a click of it chooses it. A folder a drag waits over for a moment opens, for the files to go further in,
and a line under the listing says what a drop where the pointer is would make ("Move 2 items into “Documents”").

A drag starts when the first button is held and the pointer has moved eight pixels, as desktops have it, so a click
with an unsteady hand is a click; the other buttons drag nothing. (Compose's own drag source starts one after a pixel
or two, with any button.)

A drag of prism's own carries what it drags as itself to any of prism's windows. On Wayland it is Wayland's own drag,
which goes to other programs too, as files (a URI list), or a place's entries' names as text; on X11, Windows and
macOS, it goes between prism's windows by where the pointer is on the screen, and not yet out to other programs
(docs/window.md).

As it goes, a drag on Wayland shows the icon of the row taken under the pointer, with a badge counting the rows that go
with it where there are several (`rememberDragPictures`), and the pointer says what letting go would do: a copy, a
move, a link, or that nothing there takes it. Over prism's own windows that is what the place under the pointer would
make of the drop, the same as the line under the listing says.

A drop is made by the reducer, as a paste is: `BrowserEvent.Dropped`, the files, where (a folder, or the listing
itself), and copy, move or link. Which of those is the platform's convention for the keys held, and, for a drag of
prism's own with no key held, a move within a volume and a copy across one. A move into another application is that
application's to make; prism reads its folder again afterwards, and deletes nothing itself. docs/platform.md follows a
drag through, and says what each platform does with it.

## Moving and copying, to another volume too

A folder is cut on one partition (Ctrl+X) and pasted on another (Ctrl+V). It goes as `mv` would take it: the folder
and all it holds are copied to where they were pasted, and then removed from where they were. While that goes on, a
modal over the window says what is moved ("Moving “Album”…"), how much of it is across ("1.2 GB of 3.4 GB", over a
bar), and which file is being carried now; it goes when the move ends. A move that is done at once (within a volume,
which is a rename) shows nothing, since the modal waits a moment before it is drawn, as it does for a command.

What the disk does (`Hauling`, browser/source.kt), for a move, a move undone, and a copy:

- **A move is tried as a rename first.** Where the system says the two are on different volumes, and only then, the
  entry is carried: copied whole, then removed. Nothing is decided from the paths.
- **What is carried is counted first** ("Counting…"), every source of the change together, so that what is said is a
  share of all of it and not of one entry.
- **A copy keeps what the file had:** its owner and group where prism may give them, its permissions, its extended
  attributes, its dates (a folder's too, set once it is full); a link is copied as the link it is. On macOS the
  extended attributes are where a file's resource fork, its tags and what Finder keeps of it are, and when it was made
  is kept too. Its access control list and its flags (locked, hidden) are not: not done yet.
- **Whether it fits is asked first.** What is to be copied to another volume is counted against the room there,
  and each file against the largest the file system there holds (FAT32: 4 GB). A copy that cannot fit is not begun,
  and says how much there is and how much it needs (`Hauling.fitting`).
- **The volumes it touches are held** for as long as it runs, as they are for every change prism makes to the disk
  (`Services.held`): a drive being written to cannot be taken away, and nothing is begun on one that is being
  (docs/drives.md).
- **What goes to a drive that may be pulled out is flushed as it goes**, a piece at a time, so that what the bar
  says is across is on the drive, and taking the drive away afterwards has nothing to wait for.
- **Each entry is either where it was or where it was going.** One whose copy fails, or is stopped, has what was
  copied of it removed again, and stays where it was; one already across stays across.

Cancel (or Escape) stops it between one piece of a file and the next (eight megabytes at most). Nothing is then said
to have failed; what had gone across before is taken back by an undo, as the whole move would have been
(`ChangeResult.Partly`). The same is so of a move that fails part of the way (a full disk), and why is said.

Counting is a walk of what is carried that reads each entry's size and no file: about half a million entries a second
once the system has them in memory, and as fast as the drive gives up its folders where it has not (a fifth of that
on the first read of an SSD's; a disk that spins, far less).

What takes a move back says how much was copied to make it (`Change.Relocate.carried`; nothing, for a rename). Undone
(Ctrl+Z), or made again once undone, a move that copied more than 100 MB to another volume is asked about first
("Undo moving “Album”?", `Notice.ConfirmRevert`, `CONFIRMED_OVER`): it copies as much back, and takes as long. Until
it is answered nothing is done, and the move is still there to undo. A rename, a small move and a copy (which is
undone by the trash) are taken back at once.

Trashing, putting back and deleting for good are shown the same way, by the same modal after the same moment
("Moving 12 items to the trash…", "Deleting “Album”…", "Emptying the trash…"), with how many entries are done of how
many (deleting counts what the folders hold first) and which is next, and are stopped the same way: between one entry
and the next. Stopped, what went to the trash is put back by an undo; what was deleted is gone, and the rest is as it
was.

All of it is stopped in one way, which is not being cancelled (docs/work.md, "Stopped, and cancelled"). A stop is
looked at between entries and between pieces of a file, and interrupts the thread that is waiting on a read or a
write, which ends one that is waiting on a slow drive or a server that has gone quiet: Cancel does not wait for what
may never come. What must not be left half done is not interrupted: the half of a file that was copied being removed
after a stop, what was copied whole having its source removed, and one entry going to the trash or coming back with
its record. What the system does in one call that cannot be interrupted (a rename, one file's removal) is finished
first, which is a moment.

How much there is to delete is had at once where an index is kept as the disk changes (the daemon's, following the
kernel) and is not being read: it is asked how many entries are under each thing deleted. Otherwise they are counted
from the disk first ("Counting…"). The count is only ever shown: what is deleted is what the disk holds, entry by
entry, so an index that is behind makes the bar a little wrong and nothing else, and no more is ever said done than
there is. What is copied is measured in bytes from the disk, since whether it fits where it goes is decided by that,
and the index holds no sizes.

The work is its window's. Closing the window is pressing Cancel: every move, copy, trashing and deletion begun from
it is stopped, each entry left where it was or where it was going. What a window has under way is one value
(`Runs`, primelibs' `coroutines`): each piece of work with a stop of its own, by which its button stops it, and all
of them stopped when the window closes. Work that begins as the window closes is stopped as it begins: there is no
moment between at which one goes on. A file being written by a paste is still written whole.

prism, its last window closed, waits for that work to end before it ends itself (`Unfinished`), for half a minute at
most. However prism comes to end (its last window closed, the daemon stopped, macOS asking it to quit), what is still
being done is cancelled first and given as long again to leave each entry whole. What is stopped ends in moments,
unless the system has it waiting on a drive or a server that does not answer, which nothing in a process can call
back; then prism says so on standard error and ends.

What is renamed, moved within a volume, or put back from the trash is moved by a call that the kernel refuses where
something is already there (`renameat2` with `RENAME_NOREPLACE`), so a file made at that name between prism's look
and its move is never written over; and a folder is deleted by its own descriptor, never through a link put in its
place meanwhile (docs/work.md).

## Paste as file

A screenshot is taken, and Ctrl+Shift+V is pressed in a folder. A notice asks for a name: "Pasted image.jpg", with
"Pasted image" chosen, so that what is typed replaces it and keeps the extension; under it the format, "JPEG image
(.jpg)", with "PNG image (.png)" next in its list; and under that the picture. A picture with anything see-through in
it is a PNG first instead, which keeps that. Enter saves it, the new file is chosen in the listing, and Ctrl+Z puts it in the
trash. A picture copied from a page ("Copy image") is named as its file was there (`<img src=".../Sunset%20beach.jpg">`
suggests "Sunset beach.jpg": the extension is the format's, not the page's). A page's text copied is saved as Markdown,
named by the heading it starts with, and the format's list offers its plain text, and the HTML as it was; choosing
another format changes the extension of the name (and, while nothing has been typed into the name, suggests a name for
that format). A name already in the folder, or none, is said under the field, and nothing is saved until it is another.

What is on the clipboard is offered in several types at once, and which of them is "what was copied" is not said, so
the types are read as the files they could be (`PasteFormat`: the bytes of a type as they are, a picture written again
as a JPEG, HTML written as Markdown or as plain text, or the clipboard's text, as text or as JSON) and put in the order a person most likely wants
(`PasteFormats.of`, browser/pasting.kt):

- A picture first, unless an office suite put it there (as its own types say, or RTF does): an office suite offers a
  picture of what was copied beside its text, while a picture copied, or a screenshot, is the picture. Of pictures: SVG,
  then GIF (which may move, and which nothing makes from another picture's pixels), then JPEG, then PNG, which loses
  nothing, then WebP, AVIF, TIFF, BMP and icons, as offered. GTK offers a picture copied in every type it can write,
  each made from the same pixels, so the order is prism's, not the program's.
- JPEG is first because a picture copied is most often wanted as a file a fraction of a PNG's size. It is the
  clipboard's own JPEG where one is offered; where none is (a browser's "Copy image" and a screenshot offer PNG alone),
  it is made from the picture that is (`PasteFormat.AsJpeg`, at a quality of 90 of 100). A JPEG has nothing
  see-through, so a picture that has (looked for in its pixels as the notice opens: `ClipContents.opaque`) is PNG
  first, and JPEG is the last of its pictures; chosen all the same, what is see-through is put on white.
- Of text: Markdown, where what was copied says more than its text (a heading, a list, a link, emphasis, a table:
  `Document.rich`), or where Markdown itself is offered; JSON, where the text is a JSON object or array; plain text;
  Markdown where it would say nothing more (an editor's code, copied as one coloured block, is plain text first); then
  the HTML itself, RTF, CSV and PDF, as offered.

The clipboard is read once, as the notice opens: its types, its text, and everything a format could be made from (one
type of each kind of file offered: `ClipContents.of`). That is held while the notice is shown. The format and the name
are chosen from it, what would be written is shown from it, and the file is made from it (`Change.Pasted`, which carries
what the format chosen is made from, and is made by `Services`, not the disk). So what is saved is what was shown,
whatever is copied while the notice is open, and the notice let go lets go of what was held. A program that offers a
picture in every type it can write (GTK) has each of them read, which is the cost of that. Once the file is written,
the undo history keeps the paste without its bytes. The file
is made new, never over what is there. It is written beside under a hidden name and given its own name once whole, so nothing
that watches the folder (a thumbnailer, a sync) reads half of it. Begun, a paste is finished though its window is
closed meanwhile, as a copy, a move or a deletion is: a prism with no window left stays until they are done. Text offered as UTF-16 (as Firefox has offered HTML) is read as such, by its
byte-order mark or by every other byte being zero.

**Read whole, or not at all.** A program that copies writes what it holds into a pipe the reader gives it. On Wayland
SDL gives it a pipe that does not block, so a write to it fails once the pipe is full (64 KiB) where it would otherwise
wait; a program that writes until a write fails (Chromium's, and what is built on it; the clipboard manager cursor-clip
before 1.0.3, which re-offers whatever is copied, a compositor's screenshot too) stops there, and SDL returns
what it had: a picture of which only the top is there. So on Wayland prism reads the clipboard itself
(window/waylandselection.kt): a data device of its own on the seat, a pipe that blocks its writer as GTK's and Qt's
do, read on the thread that asked until the writer closes it. What stops before that (nothing written for five
seconds) is nothing, never the part that came, and the notice says the clipboard no longer holds it. Text is read the
same way. A PNG is checked besides, chunk by chunk down to the one that ends it: one that stops short, though its
writer closed the pipe as if done (a clipboard manager that gave up on the program it was reading from), is not saved
either, nor made a JPEG of. SDL still says which types there are, and reads where prism was told of no selection, and on X11.

Rich text is written as Markdown by the `markup` module: HTML read leniently into a tree, as a browser would mostly read
it; what that means made into Markdown's blocks and inlines (`Document`); and that written as Markdown (CommonMark, with
GitHub's tables, strikethrough and task lists) or as plain text. How text is set is worked out from elements and styles
alike, so Google Docs' `<span style="font-weight:700">` is bold, and the `<b style="font-weight:normal">` it wraps every
document in is not; a block in a font of one width that keeps its spaces (an editor's code) is a code block, in the
language its class names (`language-kotlin`). Only what Markdown would read as markup where it is, is escaped: an `_`
inside a word is not, a `#` at the start of a line is.

On a Mac, SDL may not list the clipboard's types; there, prism asks for each type it knows by name (`SystemClipReader`).
That, and the clipboards of real programs on X11, have not yet been tried by hand. On Wayland it has been tried under
sway, against `wl-copy` and against a source that writes as Chromium does, with five megabytes: SDL read 65536 bytes of
the second, and prism all of both.

## The listing's columns, order, filters and text

A row's menu opens over its name, and over the space after it in the name's column; the other columns are the
listing's, whose menu is the folder's.

**The columns** are a catalogue (`ColumnId`, in `preferences/listing.kt`): the name, where an entry is, when it was
modified, made and trashed, its type, its size and its extension. Each kind of listing offers some of them
(`ListingKind`): a folder's listing every one but where an entry is and when it was trashed; a search's results where
each is, and not when it was made, which is not read of results; the trash where each was ("Original location") and
when it was trashed; and a place (an archive, by its type, `place:archive.zip`) what its command lists of an entry.
Each listing's columns (`Columns`) are each that its kind offers, exactly once, in the user's order, each shown or not
and aligned left, centre or right; the name's among them as any other, though shown where nothing else would be. That is kept by construction:
`Columns` are made only by `ListingKind.columnsOf`, which drops what a kind does not offer, and adds what it offers and
is left out (hidden, at the end, where the user has arranged the rest), so a column added to the catalogue reaches
every listing that offers it without a word in anyone's preferences.

A window keeps a look for each kind of listing (`Looks`): its order and its columns, as the preferences gave them as it
opened, and as the user has made them since, through the column headings (clicked to order by one, the other way round
when clicked again) and the headings' menu (a column shown or hidden; the heading pressed aligned). Going from folder
to folder keeps a folder's look; a search's results, the trash and each type of place have their own. What the window
shows is worked out from its looks for what it shows (`BrowserState.arrangement`), never kept beside them.

**Dragged in a window.** A heading dragged along the row moves its column to where it is let go (the name's as any
other: it is a column like the rest, moved and hidden as they are, and shown only where nothing else would be), and the edge after
a heading dragged makes its column wider or narrower (double-clicked, as wide as it is by itself again), as a file
manager's headings do. Both are that window's alone and are kept nowhere (`ColumnsDragged`, laid over the look as
`Looks.columns` and `Looks.widths` read it): the order set on the preferences' Layout page is every other window's,
and a new window's, and a window whose columns were dragged keeps its own order when that one is changed.

When a file was made is its birth time, which statx(2) gives where the file system keeps it (ext4, btrfs, XFS, tmpfs
do; FAT and NFS do not, and those show "—"); it is not Unix's "ctime", which is when the file's inode last changed. It
is read with the rest of what a row shows, in the one call that reads the entry's size and date (`browser/entries.kt`:
the folder is opened once, and each name asked about relative to it), so a row is whole as soon as there is one, and a
folder ordered by it is in that order from the first moment it is shown. Ordered by it, those whose file system keeps
none are last, by name.

**Never in an order made of half of what it is by.** A folder's rows have everything every column orders by as they
arrive. A search's results do not: their sizes and dates are read after they are found, and their order by name is
worked out behind where there are many. While the order asked for cannot be had yet (`Listing.Found.awaited`), they
are shown as they were, and put in it once, when it can; results found already in such an order show nothing until
they can be shown in it. What is waited for (`BrowserState.wait`: a folder being read, results being ordered) is said
in the status line, with a spinner, only once it has lasted a tenth of a second (`Wait.GRACE_MILLIS`): a folder read
sooner than that, as nearly all are, shows nothing of the wait.

**The status line** says how many items are shown (of how many, where a filter leaves some out) and how many are
selected, and with them what the selected files take, their sizes summed: `18 items  ·  3 selected (8.5 KB)`. A folder
selected is counted and not gone into, so it adds nothing; folders alone say only how many. A search's results have
their sizes read once they are in sight, so where some of those selected are not read yet it says the least they take
(`at least 1.2 GB`). The sum is worked out again only as what is selected, or the rows, change (`Rows.chosenSize`).

**The filters** (which hidden entries are shown, and which kinds of file) are kept the same way, for each kind of
listing and each layout: a gallery can leave out hidden files that a list of the same folder shows. The filter menu
(a box for each kind, ticked or not, under "Clear filters": docs/picker.md) changes the window's own, for what it
shows and how.

**As a window opens**, its looks and filters are the preferences' (`Listings`): for each kind of listing in an explorer
and in a file picker, and the filters for each layout too. What they do not say for a picker is the explorer's; what
they do not say for the explorer is prism's own. When they change (the preferences window applied, or the file
edited), every open window takes them too, for the kinds whose defaults changed; a window whose look or filters were
changed from its own menus keeps them until then.

```json
{
    "listings": {
        "looks": {
            "explorer/folder": {
                "order": { "type": "by", "sort": { "by": "Modified", "ascending": false } },
                "columns": [ { "id": "Name" }, { "id": "Extension" }, { "id": "Modified" }, { "id": "Size", "align": "End" } ]
            },
            "picker/place:archive.zip": { "order": { "type": "relevance" } }
        },
        "filters": { "explorer/folder/gallery": { "hidden": { "files": false }, "kinds": [ "Images" ] } }
    },
    "typography": { "menus": { "points": 12.5 }, "listing": { "family": "Inter", "points": null }, "general": {} },
    "rows": "Larger",
    "scales": { "explorer": 1.25, "picker": 1.0, "sidebar": 1.0, "windows": { "Preferences": 1.1 } },
    "dates": "Iso"
}
```

**How it is drawn.** The list's rows are larger, with icons as large as Thunar draws them, or compact (`rows`); either
is as tall as its text and its icon need, so text made larger never outgrows its row. Each column has room either side
of what it shows, and the list room at its edges.

A date column is a table of its dates' parts. `Nov 2, 2026, 9:05 AM` is read from its format's pattern (`MMM d, yyyy`
and `h:mm a`, `DateFormat`) into fields and the words between them (`DatePart`): the month's name, a space, the day, a
comma, the year; the hour, a colon, the minutes, a space, AM or PM. Each field is drawn in a width the widest it ever
writes fits (measured once, of a day of each month at hours that write widest), a number at the end of its width and a
word at its start, its digits each as wide as the next (tabular figures). So down a column every month's name starts
in one place, every day ends in one place, and every year and every time line up, whatever the font, though "May" is
narrower than "Nov" and the 2nd than the 12th. The system's own format is read the same way, from the pattern its
language and country write.

A date column is exactly as wide as that (`Width.Date`). The other columns each have a least width, in characters of
the listing's text (`Width.Share`: the name's sixteen, and its icon), and share what room is left by their shares, so a
listing drawn larger takes its room from them, the name's first. Where even their least is more than the listing has,
nothing is cut down further: the rows are as wide as their columns need, and they and their headings scroll across
together, with a bar under them, by the wheel with Shift held or a touchpad's sideways scroll. Every column's width is
worked out in one place (`layoutOf`), which the headings and the rows both draw from, so a heading is always over its
column.

A gallery's tiles have room between them, and around them, for a rectangle to be started or the folder's menu opened.

`typography` names the font of the menus, the listing and the rest (a family the system has, by name), and its size in
points, as desktops measure type (11 points by default, 12 for the menus: GNOME's and KDE's body text is 10 to 11).
Either left null is the default's, so a later default reaches whoever never chose one. An older version's `text` and
`fonts` are no longer read: they wrote the defaults of the day as though the user had chosen them.

**Typing to a name.** Letters typed into a listing go to the row they name (docs/picker.md, "Letters typed in the
listing"), for as long as each comes before the pause after the one before it runs out. "Type to jump", on the
Display page (`"jumpPause": 2.5`), says how long that pause is, in seconds: from half a second to four, in steps of a
quarter (`JumpPause`), and a second and a half by default. A file that says some other number is read as the nearest
step.

**What a paste made.** Once files are pasted, every one of them that is in the folder shown is chosen, the cursor on
the first: what was brought is what is acted on next. An undo that puts several back chooses them the same way.

**What is on the clipboard.** A file cut (Ctrl+X) is drawn faded until it is pasted, as Windows Explorer, Dolphin and
Thunar draw one: its icon and its text, never its row's fill or ring, so a row cut and chosen still looks
chosen. "Fade cut files", on the Display page, turns that off. Two more, off by default, put an icon on the corner of
each file's icon, or its tile's picture: grey scissors on a file cut ("Scissors on cut files"), and a quiet blue copy on a
file copied ("Icon on copied files"), so that a copy is seen to have been taken, and of which files. Each is said apart
(`"clipMarks": {"cutFades": true, "cutIcon": false, "copyIcon": false}`, `ClipMarks`). What is marked is what the
desktop's clipboard holds, not what a window did: a file cut in one window is faded in every window showing it, a file
cut in another file manager is faded here, and the marks go as soon as anything else is copied, in any program. SDL
says when the clipboard changes (`SDL_EVENT_CLIPBOARD_UPDATE`, counted by `SystemClipboard.changed`); the files on it are
read again then, once for every window (`FileClipboard.clips`), and each window is told (`Answer.Clipboard`). Entries of
a place (an archive's), which are copied as what brings them out of it rather than as files, are not marked.

**Scrolling.** The wheel scrolls a list by its own rows, three a notch (a gallery by a line of tiles), however large it
is drawn: a notch moves as far through the folder at 300 % as at 100 %. A touchpad's small scrolls move it as much
less as they are smaller. Every list and page that scrolls has its bar beside it whenever there is more than fits.
Which way is the system's: what the wheel and a touchpad give is taken as it comes, which on a Mac is as natural
scrolling is set, as in every other application. "Reverse scroll direction", on the Input page
(`"scrolling": "Reversed"`), turns it the other way in every window. "Scroll sensitivity", beside it
(`"scrollSpeed": 1.5`), makes every list's wheel and touchpad go so many times as far, from a quarter to three times
in steps of a quarter (`ScrollSpeed`): at 1, the default, a notch moves three rows, at 2 six, and a gallery two lines
of tiles. A file that says some other number is read as the nearest step. Ctrl and the wheel still zoom a step a
notch, whatever the speed.

`scales` says how large things are drawn, as many times their usual size: the listing of a new explorer's window and
of a new picker's (the nearest of the steps Ctrl and the wheel zoom the listing through), the sidebar's quick access
and the window that arranges it, and each of the other windows (the preferences, a file's properties, "Open with"), as
Ctrl and the wheel last left one of its kind. In those windows Ctrl and the wheel zoom as a web browser zooms a page,
through 50 % to 500 %: text, and everything measured in dp, laid out again at that size; Ctrl with + and -, and
Ctrl+0, do too. `dates` is how the listing writes a date: day, month, year (`12 Nov 2026, 14:03`, the default); month,
day, year; ISO's year-month-day; day/month/year; month/day/year; day.month.year; or as the system's language writes
it. A file's properties write dates in full, to the second, whatever it says.

**The preferences window** sets all of these, and Apply makes them so without closing it. Its changes not yet applied
are undone and done again by the keys for that (Ctrl+Z, Ctrl+Shift+Z), each as it was made, the window going back to
where it was made; a move about the window (another page, another menu shown) is no change to undo, and a field
undoes its own typing first. Applied, or closed, they are forgotten; no other window's are touched. Display: the theme (light, dark, or auto, which follows the desktop's colour scheme
and is offered where prism can ask it: Linux and a Mac; the launcher's settings have the same choice), each part's font
and size, the rows and how long the letters typed into them last, the sizes, the dates. Renderer: whether prism's windows are drawn on the GPU or the CPU, and why,
first, in a sentence and what to do about it (a window that OpenGL could not draw, though it runs, says so, with the
reason it was given); then each graphics device the computer has, with its driver, its nodes and
the library OpenGL reaches its driver through, and why it is used or not (docs/window.md, "Why a window is drawn as it
is"). Copy report copies all of it as text, to paste where someone can help. Layout: every kind of listing down the
page's side (prism's own, then each type of place), narrowed by a field over them so that any of however many places
is found, each marked where it has anything of its own; and beside them the one chosen, in an explorer or a file
picker: its order, its columns, dragged into order (several chosen together: a click, and Shift and a click),
ticked shown or not, and aligned; and its filters,
for a list and for a gallery. A picker's are the explorer's until its switch gives it its own (changing anything does
too). Context menus: the same list down the side, and the sidebar after it; beside it, the menu chosen, opened on a
file, a folder, several, or the empty space around them, drawn as a menu is, with every entry it can hold, prism's, the
actions' and the text searches' (prism's own, "Search in files…" among them, and the user's, each said to be a text
search), where that menu would offer them; a submenu's items are drawn in under it, and its arrow folds them away and back. Each entry is dragged by
anywhere on it but its controls into order, or several chosen together (a click chooses one, Shift and a click
another), a submenu's items among themselves; its keys
(Shift, Ctrl, Alt) lit keep it for a menu opened with them held; switched off, it never shows. A right-click on an entry
puts a line before or after it, where that sets something apart; on a line, takes it away, as its × does. What differs
from prism's own arrangement is tinted, with a mark at its start, and said: moved, added, shown differently. The menu
is seen for all files, where what is only for some (an action for a .zip, or for images) is left out, and the page says
how many entries that is; or for a file of each group of extensions, names or types the same actions are written for
(".zip, .jar, .war and 12 more", which the zip actions open; ".epub", which an action of the user's is for too), where
what is not offered for it is left out. What is left out stays where it is, whatever is moved around it; a line
with only that between it and the one before sets nothing apart, and is left out too. And it is seen with keys held:
what the menu would not show then is faint. A listing's menus other than a folder's are arranged as a folder's until
one is given its own (its switch, or any change to it). Beside the menu's name, "Discard changes" takes back every change to the
context menus not yet applied, "Reset menu" forgets the menu's own arrangement, and "Reset all menus" every menu's and
every entry hidden; each says so as the pointer rests on it, none is kept until applied, and each is undone as any
change is. Of two entries that changed places, the one dragged is the one said to have moved. Key bindings: a filter (Ctrl+F goes to it) that finds an action by its name, as shown or as the file
writes it, or by its chords; and, as JetBrains' keymap has it, a button that opens "Find by shortcut", which takes the
next shortcut pressed (a key with its modifiers, or the mouse's middle, back or forward button over its lower part) for
as long as it is open, and shows what it does, binding nothing. Closed, the keys are the page's again, and what it
found stays shown, beside the filter, until its × or the button again. The list's scrollbar is drawn while there is
more than fits. Input: which way the wheel and a touchpad scroll, and how far, by a slider. File actions and Text searches: every action and text search there is, prism's and the
user's, each turned off by a switch, changed, copied, moved and tested (docs/menus.md and docs/text.md, "Changing them
in the preferences").

## Open terminal here

A terminal has to be told the folder to start in: starting it in the folder is not enough for every one. Ghostty runs
one process for all its windows, and a launch given no options only asks that process for a window, which opens where
it likes (the home folder); told the folder (`--working-directory=`), it opens there. Every terminal takes the folder,
and a command to run, by an option of its own (`--working-directory=`, `--directory=`, `--workdir`, `--cwd=`, or
none). So a terminal is described by what its command line takes (`Terminal`, `desktop/terminals.kt`), and opened by a
function of that description.

Which terminal is the user's is not standardized on Linux. prism asks, the most deliberate first: its own preference;
`$TERMINAL`; `xdg-terminals.list`, the proposed standard's list of desktop entries (xdg-terminal-exec's), the user's,
then the system's, each folder's file for the session's desktop first; KDE's own setting; Debian's
`x-terminal-emulator`; the installed desktop entries of the category `TerminalEmulator`; and the terminals prism knows,
on the `PATH` (`desktop/freedesktop/terminals.kt`). A terminal named by a desktop entry is told the folder and a command
as the entry says (`X-TerminalArgDir=`, `X-TerminalArgExec=`), or else as prism knows it (`KnownTerminals`, about twenty),
or else is started in the folder and given `-e`. On macOS (Ghostty, iTerm, Terminal) and Windows (Windows Terminal,
PowerShell) the forms are described the same way. A Mac's are each known by its application's bundle identifier
(`com.mitchellh.ghostty`, `MacTerminal`): one is installed where Launch Services knows an application of it, wherever
it is (nix-darwin's `/Applications/Nix Apps`, Home Manager's `~/Applications/Home Manager Apps`, as well as
`/Applications`), and it is opened by the same identifier (`open -b`), so that what is found is what is opened.

### Choosing the terminal

Where prism finds the wrong terminal, or none, or knows one wrong, or the user wants options of their own, the
preferences say which. The preferences window's Programs page, on its Terminal tab, chooses it from a combo box, which is clicked to list
every choice, or typed into to narrow them:

1. Automatic, the desktop's own as found, and every terminal installed: each prism knows on the `PATH`, and each
   desktop entry of the category `TerminalEmulator` whose program it doesn't know (`Launcher.terminals`).
2. Custom, under them; or alone, where the desktop names none and none is installed.
3. Set apart and faint, but still choosable, the terminals prism knows that are not on the `PATH`. One chosen is said
   in red, under the box, not to be.

Custom shows its two command lines, kept as typed while another is chosen. What would run in the home folder is
always shown, as it is chosen and typed. In the file, the choice is one of these:

```json
"terminal": null
```

The desktop's own, as found.

```json
"terminal": "ghostty"
```

A terminal by its name, or its desktop entry's (`"com.mitchellh.ghostty.desktop"`): told the folder and given a command
as its desktop entry says, or as prism knows it to take them. A name neither says anything of is not guessed at: prism
says to write its command line.

```json
"terminal": {
    "open": ["ghostty", "--font-size=14", "--working-directory={folder}"],
    "run": ["ghostty", "--font-size=14", "--working-directory={folder}", "-e", "{command}"]
}
```

Its command lines, each written out in full for what it is used for: `open`, a terminal opened in a folder ("Open
terminal here"); and `run`, a terminal opened in a folder running a command there (the actions and applications that
run in a terminal; an application runs in the home folder). `{folder}` is the folder, once in each line, a word of its
own or joined to an option; `{command}`, once in `run` and a word of its own, is a command's words. A line is only
filled in: nothing is taken out of it, and neither is made from the other. A line left out is not used, and what it is
for is off ("Open terminal here" in every menu, or the actions that run in a terminal), with nothing else run in its
place. prism never opens a terminal in no folder, so there is no line for that.

A choice that cannot be read (a line without `{folder}`, an `open` line with `{command}`, a `run` line without it, or
either said twice) is kept as it was written, and "Open
terminal here" says why it cannot open it, rather than losing the rest of the preferences, or guessing.

## Not done yet

- **The System page on macOS and Windows**: a `StorageReader` of each's own (`getfsstat` and IOKit's disks; the volume
  management API), and an APFS container's volumes, which share its room as a pool's datasets do.
- **The System page's LVM free room**: a volume group's room no logical volume takes is not read (it needs LVM's own
  tools), so a drive given to LVM shows its file systems and nothing for the rest.

- **The rest of the context menus the user configures**: docs/menus.md says what is built (actions, places, the
  archive tool made of them) and what is not (the menu's order, items made as it opens, an editor).
- **Renaming from the properties window** (rename from the listing, with F2, as before), and the properties of several
  files' permissions together.
- **Icons**: applications and files are drawn with prism's own glyphs, not the desktop's icon theme.
- **Content sniffing** with shared-mime-info's magic, for files whose names say nothing.
- **Dragging out to other applications on X11, Windows and macOS**: on Wayland prism speaks the platform's drag
  protocol itself; the others' are to be spoken the same way (docs/window.md). Copy and paste is the way meanwhile.
