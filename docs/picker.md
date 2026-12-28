# The picker

The picker is the dialog itself: the window an application's "Open" or "Save as" shows. This page explains how it
works, starting with one example followed from start to finish, and then each part of it in turn.

![Saving over a file asks first](picker-replace.png)

## One example, followed through

Say the picker opens on your home folder to choose one file, and you press the Down arrow once and then Enter.
Here is everything that happens, in order.

**It opens.** `prism pick` calls `opened`, which makes the picker's first state and says what it needs:

```kotlin
val first: Step = opened(Choosing.OneFile(), folder = home, home = home, sidebar = sidebarOf(home))

first.state.listing   // Listing.Reading(Landing.Top): the folder is not read yet
first.effects         // [Effect.Read(/home/avery)]: please read it
```

A `Step` is a state and a list of **effects**: things the picker wants done that it cannot do itself, because the
code that decides what the picker does never touches the disk. Here it wants the home folder read.

**The folder is read.** A `Session` holds the running picker. It sees `Effect.Read`, reads the folder on a background
thread through a `Disk` (the file system, through the JVM), and sends the answer back in:

```kotlin
Answer.Arrived(folder = /home/avery, read = Listing.Shown(entries))
```

The same function that made the first state now makes the next one from it and this answer. That function is
`step(state, input)`, the **reducer**. It puts the rows in the state, and the window draws them.

**You press Down.** The listing has the keyboard (a picker that opens files starts there), so the view turns the key
into an event and sends it to the session:

```kotlin
BrowserEvent.Moved(Move.By(1), Carry.Choose)
```

The reducer moves the cursor to the first row (with no cursor yet, the first move lands on the first row) and
chooses it. The view draws the row highlighted, and the name field shows its name, because the name field shows what
is chosen.

**You press Enter.** That is `BrowserEvent.Accepted`. If the row is a folder, accepting goes into it: the reducer
answers with a new state reading that folder, and an `Effect.Read` for it. If it is a file, the reducer answers with
`Effect.Finish(Outcome.Chosen([that file]))`. The session completes its outcome with that, the window closes, and
`prism pick` prints the path.

That is the whole loop: **the view reports what the user did, the reducer decides the next state and what to ask
for, the session carries out what was asked and sends the answers back.** Everything below is a closer look at one
part of it.

## The parts, and where they are

| file | what |
|---|---|
| `model.kt` | the state: `BrowserState` and everything it holds |
| `events.kt` | what changes it (`BrowserEvent` from the user, `Answer` from the disk) and what it asks for (`Effect`) |
| `step.kt` | the reducer, `step(state, input): Step`, and every rule of what the picker does |
| `session.kt` | `Session`: the reducer run over every input in turn, the effects carried out |
| `source.kt` | `Disk`, and `JvmDisk`: a folder read into rows, a typed path looked up, a change made, results read for their sizes and dates; the rows' text worked out |
| `found.kt` | the search of the index: `Finder` (what searches) and `StaticFinder`, `Search` (the window's state), `Finding`, `Matches` (results as rows made when asked for), `Stats`, `Order` |
| `searchview.kt` | `SearchLayer`: the search's window, its field coloured as the query is read |
| `trash.kt` | `Trash`: the desktop's own trashes, one for each mount, as the freedesktop.org specification lays them out; `erased`, deleting for good |
| `menu.kt` | `Menu`: menus as data, and `menu { }` to build one |
| `menuview.kt` | `MenuPopup`, `ContextMenus`, `Modifier.contextMenu`, `MenuButton`: any menu drawn and opened |
| `arranged.kt` | the context menus' arrangement: prism's own for each menu, the user's merged over it, and the entries placed by it |
| `menus.kt` | the picker's own menus: each target's context menu, built from its entries as arranged, and the filter menu, from the state |
| primelibs' `ui` (`elements.kt`) | the controls: a button, a tool button, a text field, a drop-down choice, the keyboard's ring |
| `view.kt` | `FileBrowser(state, onEvent)`: the picker drawn from a state, made of those controls |

The reducer is a pure function: it reads nothing and runs nothing. So every rule can be checked as values, by
giving a state and an event and looking at what comes back, and that is what `StepTest` does, forty-odd times.

## What the state holds

`BrowserState` is immutable. Each change makes a new one. It holds:

| field | what |
|---|---|
| `choosing` | what the picker is for, and what is chosen so far (below) |
| `at`, `home` | where the picker is (a folder, or a search's results), and the home folder the path across the top starts from |
| `history` | the places Back and Forward go to |
| `listing` | the folder's entries (being read, read, or unreadable, with why), or a search's results |
| `arrangement` | the order of a folder, and of a search's results; the kinds of entry shown, which hidden entries are shown, the application's filter, the search words |
| `search` | the search of the index: what is typed, what it found, which match the arrows are on; or why there is none |
| `layout`, `zooms`, `whole` | the listing as rows or as a gallery; how large each is drawn; and how large a gallery tile can be before it is larger than the gallery, as last measured |
| `landing` | where the cursor goes when the next read of the folder arrives: the folder just left, a file just renamed |
| `renaming` | a row whose name is being typed over, and the name given: what is typed stays the field's own until Enter, or the field is left, so a key redraws the field alone and not the window |
| `cursor` | the row the keyboard is on, and the row a Shift-range starts from |
| `address` | the path across the top: steps to click, or a path being typed |
| `notice` | a question or a message drawn over the picker ("already exists; replace it?") |
| `waiting` | a typed path being looked up, whose answer is waited for |
| `changes` | the picker's own changes to the disk, each kept as the change that undoes it, and the changes undone |

Some things the view shows are not stored, because they can be worked out from what is: the button's words and
whether it can be pressed (`accept`), what the name field says (`nameField`), the steps of the path (`crumbs`), and
the rows the listing shows (`rows`). Each has one source, so none can disagree with it.

### What is chosen

What the picker is for is a sealed type, and each kind holds only what it can:

| kind | chosen | the button | accepting |
|---|---|---|---|
| `OneFile` | one row or none | Open, once something is chosen or typed | a file is opened; a folder is gone into |
| `Files` | any number of rows | Open, once a file is chosen (or one folder) | the files among them are opened; one folder alone is gone into |
| `SaveAs` | one row or none, and always a name | Save, once the name is not blank, whatever is chosen | saved under the name, asking first if it is a file already |
| `Folder` | one folder or none | Select folder, always | the chosen folder, or the folder shown when none is |

So a picker for one file cannot hold two chosen rows: the type has room for one. And a saving picker always has a
name: there is no `SaveAs` without one.

What the types cannot say is checked once, when a state is made: that every chosen row is a row the listing shows,
that the cursor is on one, and that the type filter is one the picker offers. Since every change makes a new state,
no state that breaks those can exist, and so the view is never given one.

### The name field

Opening, the name field shows what is chosen ("notes.md", or `"a.txt" "b.txt"` for several) until you type into it.
From then on, what you typed is what the picker accepts, until you choose a row again. That is stored as the `typed`
text of the `Choosing`: null while the field follows the rows, the text once you have typed.

Saving, the field is the name to save under and nothing else. A click on a file or a folder, or the arrows moving
to one, only chooses it: the name (the one the application suggested, or what you typed) is left as it is, and Save
saves under it, in the folder shown, whatever is chosen. A file is saved over by opening it: a double click, or Enter
on it in the listing, or "Replace" in its menu, asks whether to replace it, and saves over it once you say so. A
folder opened is gone into, the name kept. With no name there is nothing to save under, and the button is off.

What is typed can be a name, several names in quotes, a path (`Documents/2026`), a path from your home (`~/notes`),
or a path from the root (`/etc/hosts`). Before the picker does anything with it, it is looked up on disk:

```kotlin
step(state with typed = "~/Documents", BrowserEvent.Accepted)
// state.waiting = Lookup.Accepting("~/Documents", [/home/avery/Documents])
// effects       = [Effect.Look(that lookup)]
```

and the answer (`Answer.Looked`, each path a `Found.Folder`, a `Found.File`, or `Found.Nothing`) decides: a folder is
gone into, a file is opened, nothing there is "Can't find". Saving, nothing there is the answer wanted (a new file),
as long as the folder it would be in is there; a file there is the question whether to replace it.

The path across the top works the same way: Ctrl+L makes it a field, Enter looks up what was typed, and a folder is
gone to, while a file has its folder gone to and is chosen there.

### Answers that are too late

Reading a folder takes time, and you can go somewhere else meanwhile. So the reducer takes an answer only if the
picker is still waiting for it: a folder's rows only if it is still the folder shown, a lookup only if it is still
`waiting`. Anything else is dropped. That is what makes clicking quickly through folders safe: whatever order the
reads finish in, only the last one counts.

### Going places

Going to a folder puts the folder left on the history's back list and clears the forward list, as a browser does;
Back and Forward move between the two. Going to the folder shown already reads it again (F5 does the same), keeping
what is chosen where it is still there.

When a folder is gone to, the state says where the cursor lands once its rows arrive (`Landing`). Going up lands it on
the folder you came from, so that going down again is Enter.

### Recents

![The Recents page in a picker Firefox asked for](picker-recents.png)

"Recents", first in quick access, is a page of what was lately made and where pickers were lately used
(`recents.kt`, `recentsview.kt`). It has up to seven sections, in this order, each left out when it has nothing to
show, and in each the newest first:

- **Most relevant folders**: the eight folders this picker is most likely to want, found by how lately and how much
  each is used (below).
- **New files**: the ten newest files the index saw made (the stamps `new:` asks about, `Index.newestFiles`): files
  only, not hidden and not inside a hidden folder, and only those the picker's filter of names admits. A folder
  picker shows none. Nothing of this is stored: each time the page is read (as it opens, on Refresh, when the filter
  changes) the index is asked for its 100 newest, and the first ten of them that still exist on disk are shown, so a
  file a program wrote and deleted again never takes one of the ten places. Where fewer than ten of the hundred are
  left, twice as many are asked for, until there are ten or the index has no more. Without an index (no daemon), the
  section is not there.
- **Recent files for this application**: the ten files this application's file pickers were last answered with, to
  open or to save.
- **Recent files**: the ten any application's were, without those already listed for this one.
- **Recent folders for this application**: the folders this application's folder pickers were last answered with.
- **Recent folders**: the folders any application's were, without those already listed for this one.
- **Frequently accessed**: the ten folders gone to and picked from most, each with when it was last used.

Every section is in the order of time, the newest first, whatever it is chosen by: the frequently accessed are the
ten used most, shown by when each was last used. A section shows ten of what it holds (the most relevant, as many as
the tuning says): the first ten the picker's filter, the search and what is hidden leave, so a filter of PDFs shows the
ten latest PDFs. A folder picker shows no files, so it has the sections of folders alone; a picker that is nobody's,
and the explorer, have no "for this application" sections. A folder can be in several sections (lately picked, often
gone to, most relevant): it is a row in each (`RowId.Recent` is the path and the section).

Each row says where it is and when: when the index saw a file made, when a folder was last used ("5 minutes ago",
"Yesterday", "12 days ago", then a date). Within a section, rows more than ten days older than the newest it shows
(not than today) come after a thin line and are drawn quieter; not of the two sections chosen by use, where an old
row is there for how much it is used. The rows are the listing's own rows: selected, opened, dragged, renamed and
given a menu as a folder's are (the menu adds "Show in folder", which a search's results have too); a folder is gone
into, and a file is opened, chosen, or asked to be replaced, as the picker is for. The page is in its own order, as
a list or as a gallery (the list and gallery buttons); it has no column headings to order it by.

**Tabs or groups.** The page is shown as tabs at first: a row of tabs over the listing, one a section with anything
to show, each with how many it shows ("Relevant 8", "This app's files 10"), and only the chosen tab's rows below. The
button with tabs on it, beside the thumbnails' button, and on the Recents page alone, shows the sections as groups
instead, each under its heading in one list (and pressed again, as tabs). Which it is, is the user's: kept in the
preferences (`recentsView.tabbed`) and taken up by every window. The tab chosen is the window's own, and is the first
tab where none is (or where the one chosen has nothing to show); pressed, a tab is shown and the keyboard is the
listing's, and in the listing Ctrl+Page Down and Ctrl+Page Up go to the next tab and the one before, round. A tab
chosen lets go of what was chosen in another, as a section collapsed does. Too many tabs for the window's width are
scrolled across by the wheel, and fade out at the edge where there are more. In a gallery, a tab's tiles are the
gallery's; in groups, each heading is across the whole of a line, and its tiles are in lines of their own under it,
so the arrow keys keep to a column from one section's lines into the next.

In groups, each section's heading is at the listing's edge, with a small arrow close before its title (down where the
section is open, across where it is collapsed), and its rows are in from it, their icons under its title, so that they
read as the heading's own; a row's ground, lit or chosen, starts in from the heading too, and so does the line before
a section's older entries. Arrow and title are one thing to press, to collapse the section to the heading alone or to
open it again: under the pointer they darken together on a soft ground that holds the two and no more of the row, and
say what a press does ("Hide files", "Show folders"). Collapsed, the heading says how many entries the section holds
("New files 10"), and those entries are not rows of the listing: the cursor, Select all, a name typed and the status
line's count pass them by, and a cursor or a selection that was on them leaves (the cursor to the nearest row left).
Which sections are collapsed is the user's, not a window's: it is kept in the preferences (`recentsCollapsed`, by the
kind of section, so the application's folders are one section whichever application is asking), written as a heading
is pressed and taken up by every open window, the picker's and the explorer's alike. In the list, a heading is drawn
in the place of the row it is over (its section's first row, or, collapsed, the next section's first), and the
headings of sections collapsed after the last row in one place past the rows, so that the list's places are still the
listing's rows, one each (`RecentPage.Shown`). There is no key for it: a collapsed heading is no row for the cursor to
be on, so a key could collapse a section and never open it.

**Which application is asking** is the portal's `app_id` (`AppId`, in `portal/filechooser.kt`). The portal gives none
for a program it cannot identify, and `prism pick` has none: such a picker is nobody's, shows "Recent folders" alone,
and is recorded in that list alone. The heading does not name the application: the picker is that application's,
and its folders are "for this application".

**What is recorded** (`RecentStore.picked`): when a folder picker is accepted, the folder chosen goes to the front
of the recent folders, this application's and everyone's, with the time; when a file picker is (to open one file or
many, or to save), the files chosen go to the front of the recent files, the same two ways, each marked as opened or
as saved. A file picked does not make its folder a recent folder. A picker cancelled records nothing, and the
explorer records neither. Each list keeps the 30 latest of each kind (opened, saved), each once (`RecentList`), so
an application's uploads never put out its saves. They are kept in `$XDG_STATE_HOME/prism/recent-folders` and
`recent-files`, a line a use (the time in milliseconds, the application or nothing, `open` or `save`, and the path,
between tabs; a line an older version wrote has no `open` or `save`, and was to open), each a `Stored` value: every
prism writes the one file, under its lock, whole and renamed over. What no longer exists is not shown, and is dropped
the next time its file is written, except what was just chosen: a file to save is not on disk until the application
that asked writes it, which it does once the picker has answered. (`recent-folders` is the file earlier versions
wrote, when a file's folder was recorded there too: what it holds is kept.)

And each pick is a use of where the application was answered from (`Recents.answered`: the folder of each file
chosen, or the folder chosen itself, by application and by opened or saved), weighed as every use is (below); 1,000
of every application's are kept, in `$XDG_STATE_HOME/prism/answered-from`, a line a folder (its weight, the second it
was last used, the application or nothing, `open` or `save`, and the path, between tabs). This, and not the 30 files
of each list, says where an application opens from and saves into, so a burst of 30 saves into one folder does not
make it forget the rest.

**The most relevant folders** (`Candidate`, in `recents.kt`). The candidates are the folders the page's other
sections show (the application's and everyone's recent folders, and the ten frequently accessed), and every folder
the application was answered from as this picker picks: for a picker to save, the folders it saved into; for one to
open files, the folders it opened files from; for a folder picker, both. (For nobody, and the explorer, every
application's.) Each is scored by three things, each from 0 to 1, each times its weight, added up:

- **recency**: 1 for a folder used just now, by anything (gone to, picked, picked from), halving every 48 hours;
- **frequency**: how much it is gone to and picked from, as "Frequently accessed" counts it: 0.5 for four uses lately,
  0.75 for eight, and nearer 1 the more;
- **this application**: how much this application was answered from it, as this picker picks: 0.5 for one use
  lately, 0.75 for two, and nearer 1 the more.

The eight that score most are shown, the newest first. The weights (recency 1.0, frequency 0.6, this application
0.8), the half-life and how many are shown are the user's, kept in the preferences (`recentsView.relevance`); the
button with sliders on it, on the Recents page alone, opens them over the page, a slider each, and every change is
shown at once and kept, for every window. A slider dragged is kept as it is dragged, one change after another, and a
window takes up what the preferences say of it only once the last it asked is kept (`BrowserState.recentsKeeping`),
so that what was kept on the way does not take it back. "Reset" sets them back as prism has them.

A run of two months of six applications (`RecentSimulationTest`) shows what comes of it: a browser's picker to save
lists where it saves every day and every week; where it saved once is listed that evening, and a week of busy days
later is not; a habit of the last week (uploads from one folder) is listed, and a one-off of weeks ago is not; an
office suite's work moved from one folder to another lists the new one before the old; and an afternoon's walk through
an archive's sixty folders lists none of them.

**How much a folder is used** (`Recents.accesses`, a `prism.shared.Uses`): going to a folder counts as a use of it,
in the explorer and in a picker, by whatever means (a click, a path typed, Back and Forward; not the folder read
again); so does picking a folder, and picking a file from one. Each use adds one to the folder's weight, and the
weight halves every two weeks, as the launcher's count of what it started and the index's count of what was picked
do (the same type). The page shows the ten heaviest; 500 are kept, in `$XDG_STATE_HOME/prism/folder-accesses`, so
that a folder has room to come to be among the ten. Which 500 (`Uses.capped`): a folder used on more than one
occasion is established, and the established are kept by weight in four fifths of the room; the last fifth is for
what is on trial (a folder used once so far), the latest used first. So a folder used for the first time is always
kept, and stays until a hundred others have been used once after it; used again by then, it is established. And a
walk through hundreds of folders takes the trial's places only, and puts out nothing that is used. Nothing waits for it: a session tells the store off the
thread that makes its states, and the store holds what it is told and writes it no oftener than every five seconds,
and when the window closes.

**Hidden from recent**: the menu of any row of the page has "Hide from recent". What is hidden is a set of paths in
the preferences (`recentsHidden`), so it is hidden in every window, the pickers' and the explorer's, and in every
section; it is recorded and counted as anything else is, and only not listed. In the explorer, while something on
the page is hidden, the bar that says "Recents" has "Show hidden" at its end: pressed, the hidden entries are
listed in their places, drawn faint, and their menu has "Show in recent" in place of "Hide from recent"; "Hide
hidden" puts them away again. That is the window's, and is not kept. A picker never offers it.

**Where a picker opens** (`startOf`, in `app/chooser.kt`; `Recents.start`): in the folder the application names,
where it exists. Otherwise, a picker of files opens where a file of the kind it is for was last opened (by an open
picker) or saved (by a save picker): by that program, and failing that by any (`KindFolders`). Its kind is the
`type:` group its files are in (every image is one kind, every video another), or, for an extension in no group, the
extension (`FileKind`): a save picker's, by the name it suggests (`cat.png`, an image), or, where that has no
extension, by its filter; an open picker's, by the filter in use as it opens (`*.png;*.jpg`, images). A filter that
admits every file says no kind. Where no file of that kind was picked, a picker of files opens in the folder of the
file that application was last answered with, of whatever kind, and failing that in the folder it last was; then the
same of any application's. A picker of folders goes by the folders alone. Only a folder that still exists counts; with
none, the home folder. Where each program last picked each kind is kept in `kind-folders`, beside the recent files,
whatever is picked since: a picker of images opens where images were, though a hundred other files were picked in
between.

## What the listing shows: the filters

![The filter menu, images and videos ticked](picker-filters.png)

The funnel button at the top right, beside the search field, opens the **filter menu**: a "Clear filters" button,
then a box for each kind of entry, then boxes for "Show hidden files" and "Show hidden folders". Every line keeps its
place, so ticking one moves nothing.

Click "Images", and its box is ticked and only the images are shown; the menu stays open, so click "Videos" and the
videos are shown as well. A click on a ticked box unticks it. A click with **Ctrl** held leaves that kind the only
one ticked, whichever were: the quick way from "images and videos" to "audio". With no box ticked every kind is
shown. "Clear filters" unticks every kind and closes the menu (it can be pressed only while one is ticked, and it
leaves the two hidden boxes alone: those are how the listing is kept, not a filter of this visit). Escape, or a
click outside, closes the menu. The funnel shows as pressed while any kind is ticked, and the status line says how
much is left out ("2 of 9 items").

A kind is a few of the categories the icons are drawn for, together:

| kind | what it holds |
|---|---|
| Folders | folders, and links to folders |
| Images | PNG, JPEG, GIF, WebP, SVG, AVIF, HEIF, ... |
| Videos | MP4, Matroska, WebM, ... |
| Audio | MP3, FLAC, Ogg, WAV, ... |
| Documents | PDFs, text, Markdown, and office documents, spreadsheets and presentations |
| Archives | zip, tar, gzip, 7z, ... |
| Code | source files of the common languages |

Folders are a kind like any other, so "Images" alone shows images and no folders, which is what a gallery of a
folder's pictures wants. To keep going into folders with a filter on, turn "Folders" on with it. The kinds chosen stay
chosen from folder to folder, so looking through several folders for a picture is one choice, made once. An entry of
no kind (a file of a type the picker does not know, a link to nothing) is shown only while no filter is on.

**Hidden entries** (a name starting with a dot) are apart from the kinds, and come in two: hidden files are shown at
first and hidden folders are not. The folders are kept back because they are where programs keep their own things
(`.config`, `.cache`, `.local`), which are rarely what a person picks from, where a hidden file (a `.env`, a
`.bashrc`) is more often a person's own. Either is turned on or off in the filter menu, or in the listing's own menu,
and they apply whatever kinds are on: with "Folders" chosen and hidden folders shown, `.config` is there. Hidden
entries are drawn dimmed. Ctrl+H shows every hidden entry, or, when every one is shown, none.

The application that asks for a file can also send filters of its own, by name pattern ("PNG images", `*.png`), as
the portal will. Those are the box at the bottom, beside the name, shown only when the application offers more than
one. It is a combo box: clicked, it lists them all; typed into, it lists those whose name or extension has what is
typed in it, the closest first, so that `png` finds "PNG image" (whose extension it is) before "PNG sequence" (whose
name begins with it), and both before anything it is only inside. Enter chooses the first, or the one the arrows have
lit; Escape, or clicking away, leaves the box as it was, so nothing but a filter offered is ever chosen.

Saving, the name follows the filter: chosen, a filter gives the name its extension, where the name is not already one
it admits. `photo.psd`, saved as PNG, is `photo.png`; an extension no filter offered knows is kept, and the filter's put
after it (`notes.v2.png`); every file, or a filter of more than an extension (`frame-*.png`), leaves the name alone.

**What each program saves as is kept.** A painting program's "Save a copy" offers its own format first and in use,
and every picture after it, though what is saved through it is almost always a PNG or a JPEG: its "Save as" is there
for its own format. So for each program, and each set of filters it offers (told apart by a digest of all their
patterns, whatever their names or order: "Save a copy" and "Save as" are two sets), what the save was saved as is
kept, weighed as everything used is (`Uses`, two weeks' half-life). A save that offers that set again opens on what
was last saved as, its name given that filter's extension; and a button beside the box (a clock) offers four at once:
the application's own, then the three it is saved as most. A save that offers one filter keeps nothing, and a picker
to open files opens as the application asks. What is kept is in `$XDG_STATE_HOME/prism/save-types`, a line a filter
saved as: its weight, the second it was last, the program, and the digests of the set and of the filter, between tabs
(`SavedTypes`, browser/savetypes.kt; the picker's start, `offeredOf`, app/chooser.kt).

## The gallery

![The gallery](picker-gallery.png)

The two buttons at the right of the toolbar (or Ctrl+1 and Ctrl+2) show the listing as rows in columns or as a
**gallery** of tiles: each entry's picture, or its icon drawn large, with its name under it. Everything else is the
same: what is chosen, the filters, the double click, the keys. In a gallery, Left and Right move along a line of tiles
and Up and Down move a whole line; the headings that sort become a row of the same choices after "Sort by". The
gallery stays the gallery from folder to folder, until it is switched back.

A file's picture is a **thumbnail** (docs/thumbnails.md). A small image is decoded by Skia, the library Compose
draws with, each time it is shown. Anything else has a thumbnail kept on disk, found there or made: a large image
by Skia, a raw photograph from the preview inside it, a film by ffmpeg. What a window has decoded it keeps in memory
(`Thumbnails`), by the file's path, the time it last changed and the size it is drawn at, up to 16 million pixels
(64 MB), the pictures used most recently. Decoding happens on IO threads, at most four at a time, while the tile shows
the icon; a tile scrolled away before its turn comes is never decoded, because asking for it is cancelled with the
tile.

The picture above is the real window, on a virtual display, over a folder of generated pictures.

### Thumbnails turned off

The button left of the filters' (a picture; struck through while they are off) turns thumbnails off and on, and so
does the action "Toggle thumbnails", which has no key until it is given one. Off, every file is its type's icon and
no picture is decoded or looked for. It is a preference (`thumbnails` in `preferences.json`): changed in one window
it is so in every window at once, and in the next one opened.

### Thumbnails the desktop shares

![A gallery of films and a document, drawn from the shared thumbnail cache](picker-shared-thumbnails.png)

On Linux, thumbnails are kept where the desktop's programs share them, as freedesktop.org's Thumbnail Managing
Standard has it: Nautilus, Thunar and Dolphin write there, and so does prism. A film one of them has shown has its
frame in prism's gallery without being made again, and one prism made is shown by them. docs/thumbnails.md says how a
thumbnail is found and known to be current, what makes one, which are made first, and how many are kept.

That a file has no picture is remembered by the window for ten seconds, so a folder of files with none is not looked
through again each time it is scrolled, and a thumbnail another program makes meanwhile shows up soon after.

### Larger and smaller

Ctrl and the mouse's wheel draw the listing larger or smaller (Ctrl+= and Ctrl+- too, and Ctrl+0 back to its usual
size): in the list, its rows' type and icons, and in the gallery, its tiles and their pictures. The wheel does this
wherever the pointer is over the picker, and whatever has the keyboard, a search being typed included. A notch of the
wheel is a step, and a touchpad's small scrolls are added up until they make a notch. The list and the gallery each
keep their own size, so a gallery made large to look at pictures leaves the list as it was.

The list goes from three quarters of its usual size to twice it. The gallery goes much further, up to one tile at a
time, as large as the gallery has room for. How far that is depends on the window, so the gallery measures itself as
it is laid out. Take a gallery 770 points wide and 600 high, and a tile, at its usual size, 136 wide and 152 high. A
tile would fill the gallery's width at about 5.7 times that size, and its height at about 3.9 times; it fills the
gallery at the smaller of the two, 3.9 times, and that is as far as the wheel goes. The gallery's steps are those of a
fixed scale (¾, ⅞, 1, 1¼, 1½, 2, 2½, 3, 4, 5, 6, 8 and 10 times) that are smaller than that, here up to 3 times,
and then one last step, **one at a time**, which is exactly as large as the gallery, whatever its size.

The window can change size after a size is chosen. A tile is drawn at the size chosen or at the size that fills the
gallery, whichever is smaller. So making the window so small that a tile no longer fits makes the tiles smaller with
it, one to a line; and making it larger again brings back the size chosen, since what was chosen is kept, and only how
it is drawn changed. One at a time stays one at a time at any size.

## Menus

![The folder's menu as Shift opens it, with its boxes, and its "Sort by" submenu's rings](picker-menu.png)

Right-click a file in the listing, and a menu opens at the pointer:

| | |
|---|---|
| Open | Enter |
| — | |
| Rename | F2 |
| Copy path | Ctrl+Shift+C |
| — | |
| Move to trash | Delete |
| Delete permanently | Shift+Delete |

Right-click a folder instead, and "Open" goes into it (and a folder picker adds "Select folder"). Right-click one of
several chosen rows, and the menu is of all of them, with nothing that takes only one ("Copy paths", the trash).
Right-click a row that is not chosen, and it is chosen first, alone. Right-click where there is no row, and the menu is
of the folder: "Sort by" and "View" (each opening a submenu beside it), the two hidden checks, "New folder", "Copy
path", "Refresh". Once the picker has changed something on disk, the folder's menu starts with "Undo" and "Redo",
each saying what it will undo or redo: "Undo rename", "Redo move to trash". Shift+F10, or the keyboard's
menu key, opens the same menu at the cursor's row.

"Move to trash", by the menu or the Delete key, moves at once, where there is a trash; "Delete permanently" asks first
(below, under "Changing what is on disk"). In the trash's own window, a row's menu offers "Restore" and "Delete
permanently", and the folder's menu "Empty trash".

What makes this easy to grow is that **a menu is data**. Here is the file's menu above as the picker writes it
(`menus.kt`):

```kotlin
menu {
    item("Open", BrowserEvent.Picked(row.id), keys = "Enter")
    separator()
    item("Rename", BrowserEvent.StartedRenaming(row.id), keys = "F2")
    item("Copy path", BrowserEvent.CopiedPaths(paths), keys = "Ctrl+Shift+C")
    separator()
    item("Move to trash", BrowserEvent.Trashed(ids), keys = "Delete")
}
```

`menu { }` builds an immutable `Menu`: a list of entries, each an **item** (a label, the action it gives, whether it
can be chosen, a tick or a dot, its keys), a **submenu** (a label and a menu), or a
**separator**. The builder keeps separators only between groups, so a group left out for one target (no "Rename" for
several rows) leaves no stray line, and a submenu with nothing in it is left out.

Each item's action is the event choosing it reports, exactly as if the user had pressed its keys: "Rename" reports
`StartedRenaming`, the same event F2 reports. So choosing from a menu is just another way to do what the picker can
already do, and the reducer decides what comes of it. The menu knows nothing of what its actions mean: a `Menu<A>` is
generic in its action, and the picker's menus are `Menu<BrowserEvent>`.

Which menu opens is a pure function of the state and what was pressed, a `Target`:

```kotlin
fun contextMenuOf(state: BrowserState, target: Target): Menu<BrowserEvent>
```

where a target is some rows, or the folder itself. That is where menus vary by what they are of: a file or a folder,
one row or several, what kind of picker it is. A new kind of target (a place in the sidebar, a step of the path) is a
new case of `Target`, and a new kind of entry with an item of its own is a new branch where its rows' menu is made.
Since the function is pure, what every menu offers is a test of values (`MenuTest`).

One component draws any menu (`menuview.kt`): `MenuPopup` opens it at a point of the window (for a context menu), below
a button, or beside its entry (for a submenu), turned to fit where there is no room. The pointer lights an entry and
opens a submenu by hovering, and chooses by clicking; the keyboard, which a menu takes while it is open, lights entries
with Up and Down, opens and leaves submenus with Right and Left, chooses with Enter or Space, and closes with Escape.

An item is one of three things, and what is drawn before its label says which, the same in every menu (`Mark`):

| an item that | is drawn with | and chosen |
|---|---|---|
| does something ("Rename", "New folder") | nothing before its label | closes the menu |
| is on or off ("Show hidden files", a kind in the filter menu, a column in the headings' menu) | a square box, ticked or empty | stays open, the box showing what it was set to, so several are set in one visit |
| is one of several of which one is chosen (the column sorted by, "Ascending") | a ring, with a dot in it or empty | closes the menu |

The box and the ring are the ones a settings page draws. One thing to do over a menu of boxes ("Clear filters") is
drawn as a button across the menu, so that it is not taken for one more thing to tick. An item can also have an
**alternate**: what it does instead when chosen with Ctrl held (Ctrl+Enter from the keyboard), which is how the
filter menu's Ctrl-click leaves one kind the only one ticked.

Context menus are put on anything with `Modifier.contextMenu(menus) { ... }`, which gives the menu to open as the right
button is pressed there; one `ContextMenuHost` per part of the view draws the menu open, so one is open at a time, and
something inside (a row) takes its own press before what holds it (the listing) does. `MenuButton` is a toolbar button
with its menu under it, as the filter menu is. Either kind of menu is worked out again each time it is drawn while it
is open, which is what lets a box ticked in it show its tick; so what `contextMenu` is given only works a menu out,
and what else a press does (the row under it chosen) is given apart, as `opening`. A context menu whose owner goes
while it is open (a column hidden from its own heading's menu) closes with it.

## Changing what is on disk

A picker is where people find a file is misnamed, or that a folder is needed, so it can change things a little, as
the desktop's own dialogs can:

- **Rename** (F2, or the menu): the row's name becomes a field with the name's stem selected, so typing replaces the
  name but not its extension. Enter, or clicking away, gives the new name; Escape leaves it as it was. The pointer in
  the field is the field's: a click puts the caret there, a drag selects, and neither presses the row, which would take
  the keyboard back and give the name. A row whose name is being typed over is not dragged, nor dropped into, since
  where it is is about to change. A name with a slash in it, or `.` or `..`, is refused before the disk is asked. The
  disk never renames onto something already there.
- **Move to trash** (Delete, or the menu): into the trash of the drive the entry is on, as the freedesktop.org trash
  specification lays them out, so any file manager can put it back. A trash is a folder of two: `files`, the entry,
  and `info`, a record of where it was and when. An entry is moved into a trash, never copied (a move within one mount
  is a rename: instant, and never half done), so each mount has a trash of its own. What is on the home trash's mount
  goes to the home trash (`$XDG_DATA_HOME/Trash`, `~/.local/share/Trash`); what is on another to the trash at its top:
  `$top/.Trash/$uid`, where an administrator made a `.Trash` for every user (used only where it is sticky and not a
  link, so no user can take another's trash away), or else the user's own `$top/.Trash-$uid`, made, readable by the
  user alone, as it is first needed. Its records name paths from the mount's top, so a drive mounted elsewhere next
  time still puts its entries back where they were. What is kept in memory (tmpfs, ramfs, a zram or ram disk) has no
  trash, and nor has what the kernel shows of itself (/proc, /sys). Which mount an entry is on is the one statx says
  its folder was reached through, among those /proc/self/mountinfo lists. Delete does not ask where there is a trash;
  where there is none, it asks whether to delete for good, saying why ("/dev/shm is kept in memory (tmpfs), which has
  no trash"), and nothing is deleted unless the user says so. Of several, those with a trash are trashed, and only
  those without are asked about.
- **Delete permanently** (Shift+Delete, or the menu): deleted for good, with all a folder holds, once the user says so
  (a link is deleted itself, never what it leads to). It was asked for, so the notice starts with the keyboard on its
  Yes, and Enter deletes. Where it was not (Delete, on a drive with no trash), and for "Empty trash", the keyboard
  starts on Cancel, so Enter pressed in passing does nothing. It cannot be undone.
- **The trash** (quick access's "Trash"): every trash's entries together, the home trash's and each mounted drive's,
  with where each was ("Original location") and when it was trashed ("Date deleted"). An entry is put back where it
  was, never over something there now (undone, it is trashed again), or deleted for good, once asked; Delete there
  deletes for good, as Shift+Delete does. "Empty trash" deletes every entry of every trash, once asked.
- **New folder** (Ctrl+Shift+N): "New folder", or "New folder 2" where that is taken, its name then typed over.

Nothing is deleted for good without the user saying so. Whatever is trashed can be put back, by Ctrl+Z, from the
trash's window, or by the desktop's file manager.

Each is an effect the disk carries out (`Change`), and whatever came of it, the folder is read again, since a change
half done is a change; what failed is said, with why. The cursor lands on what the change made: the renamed entry,
chosen, or the new folder, its name being typed.

### Undo and redo

Ctrl+Z undoes the picker's latest change to the disk, and Ctrl+Shift+Z (or Ctrl+Y) does it again; the folder's menu
offers the same. Undoing goes back through every change made since the picker opened, the latest first, and a new
change, once something has been undone, leaves nothing to redo, as in an editor. In a text field, Ctrl+Z undoes the
field's own typing instead, as it does anywhere.

What makes this simple is that the disk, as it makes a change, answers with the change that undoes it:

| the change | the disk's answer: what undoes it |
|---|---|
| rename `notes.md` to `journal.md` | rename `journal.md` to `notes.md` |
| make the folder `New folder` | remove the folder `New folder` |
| move `notes.md` to the trash | put back `notes.md`, which the trash keeps as `notes.md.2` |

The last row is why the answer comes from the disk rather than being worked out beforehand: the name the trash keeps
an entry under (`notes.md.2`, since a `notes.md` was already there) is only known once the entry is in it.

The picker keeps these answers in a list, `changes.undo`. Ctrl+Z takes the latest from that list and asks the disk to
make it, as it would any change, and the disk answers in turn with what undoes *that*: undoing the rename above
answers "rename `notes.md` to `journal.md`", which goes on a second list, `changes.redo`, for Ctrl+Shift+Z. So an undo
and a redo are each just a change, made the same way as the first, and only the two lists know which is which.

An undo never loses anything. A folder is removed only if it is still empty, and an entry is put back from the trash
only if nothing of its name has appeared where it was meanwhile. Otherwise the undo fails, says why ("Couldn't undo
the new folder: “New folder” isn't empty any more"), and leaves the disk as it is.

## The keyboard

A window has the keyboard when the platform gives it, and the control focused in it takes the keys. (AWT, which
prism's windows were before they were SDL's, kept the keyboard in a window of its own inside each window, and lost
it under compositors that focus the window itself, niri among them; docs/window.md says why that is gone.)

A control draws its focus ring only while the window has the keyboard: Compose keeps its focused control while the
window is in the background, which drew the ring of a field that could not be typed into.

## The title bar

The bar with the title and the close button is the compositor's or the window manager's (on Wayland, niri's own,
asked for by xdg-decoration). So `prism pick` opens with none by default: the window asks for
no decorations (`_MOTIF_WM_HINTS`), and Escape or Cancel closes it. `--decorated` asks for the window manager's bar, and
the picker asks for it in its own palette with GTK's way of asking, the window's `_GTK_THEME_VARIANT` property (`dark`
or `light`), set again as the palette follows the desktop's (`TitleBarTone`, `x11title.kt`). A window manager that does
not read that property draws what it draws.

## The mouse's side buttons

Most mice have two buttons at the side, back and forward. They go back and forward in the picker as in a browser,
wherever the pointer is over it.

The window gives Compose each button as the platform names it, so they arrive as Compose's own Back and Forward, and
a sideways scroll (a tilted wheel, a touchpad) as a scroll (`mouseChords`, primelibs' `keys`).

## Searching the index

Searching the folder shown (Ctrl+F) narrows the rows the folder already has: to the names that have the words typed
anywhere in them, or, where what is typed has a `*` or a `?`, to the names the whole of which it is a pattern of, as a
shell reads one (`*.txt`, `report-??.pdf`; `Named`, in `browser/model.kt`). Searching the index looks through every
file the index holds, wherever it is. Its key is Ctrl+Shift+F, from anywhere; what it searches for can say `:here`
for the folder the window shows (docs/search.md). Here is one search, followed through.

![The search's window over the picker](picker-search-index.png)

**The window opens.** Ctrl+Shift+F is `BrowserEvent.OpenedSearch`. The state's `search` is `Search.Ready` when the
picker was given an index, and `Search.Unavailable(why)` when it was not. Opening makes a `Search.Ready` afresh, with
nothing typed, and the view draws a window over the picker: a field with a `?` button beside it, what the field found
under them, and along the bottom how many matches there are and what the keys do now. Without an index, the window
says why instead.

**You click the `?`.** That is `ToggledSearchHelp`: how a query is written takes the place of the field and what it
found, and is not drawn over them: a sentence on how a query is read and a handful of queries, each with what it
finds (`QueryHelp`, in the index's module beside the language, where a test reads every one of them). A query clicked
is typed into the field, and the search is shown again. Its × or Escape leaves it for the search as it was; only the
next Escape puts the search away. The page is `QueryHelpPanel` (`browser/queryview.kt`), which the launcher shows
too.

![How a query is written, in the search's place](picker-search-help.png)

**You type `report -ext:pdf`.** Each key is `BrowserEvent.SearchTyped(text)`. The reducer keeps the text and asks for a
search of it:

```kotlin
Effect.Search("report -ext:pdf", query, Purpose.Preview)
```

The query is the text read in the search language (`QueryText.read`, docs/search.md). A folder picker adds `is:dir` to
it, which the field never shows, so it finds only folders. The session asks the `Finder` on a background thread, and
sends back what it found:

```kotlin
Answer.Searched(Finding.Matched("report -ext:pdf", matches), Purpose.Preview)
```

The reducer keeps it, if it is for what is typed now; an answer for an older text, overtaken as you typed, is dropped.
The window lists the matches, best first, each with the folder it is in: eight in sight at once, and every one of
them reached by scrolling. The field colours the text as it
reads it, each part by what it is (the `-` red, `ext:` blue, `pdf` green), with what is wrong underlined and the reason
written under the field.

The session runs the window's searches one at a time, the latest only. While one runs, the next waits, and a search
asked for meanwhile takes the place of the one waiting. So typing quickly runs a search for the text as it is once you
pause, not one for every letter.

**You press Down twice, then Enter.** Down is `MatchMoved(1)`: from the field to the first match, then to the second.
Up from the first goes back to the field. Down goes on past the eight in sight, through every match, the list
scrolling to keep the one the arrows are on in sight (the wheel scrolls it too), and Page Down and Page Up move eight
at a time. The list is `ResultList` (`browser/results.kt`), which the launcher's results are drawn with as well
(docs/launcher.md). Enter is `SearchEntered`, and with a match highlighted, that match is gone
to, as the picker's kind says:

| the picker | a file chosen | a folder chosen |
|---|---|---|
| opens files | its folder, with the file chosen; Open opens it | into the folder |
| saves | its folder, with the file chosen and the name to save under left as it was; opening the file (a double click, Enter) asks before replacing it | into the folder |
| chooses a folder | (it finds only folders) | into the folder |

Nothing is accepted for you. Going to a match is only going there; the picker's own button still accepts. A click on a
match does the same as Enter on it.

**Or you press Enter in the field.** That is `SearchEntered` with nothing highlighted (the hint along the bottom,
"Explore results", clicked, is `ShowedResults`): every match is shown in the listing. Where the picker is, `at`, becomes `Location.Results` in place
of `Location.Folder`, and the folder left goes into the history, so Back returns to it. The path across the top says
"Search results" and what was searched for; clicking it opens the window again with that in its field
(`EditedSearch`), to be changed. The window closes; the next Ctrl+Shift+F opens it empty, since what was searched for last
is seldom what is wanted next.

**Pressed again while the window is open,** Ctrl+Shift+F (or whatever chord is bound to it that no field types)
empties the field and leaves the keyboard in it, for something else to be searched for at once. The window holds the
keyboard while it is open, so it reads the binding itself.

![A search's results in the listing](picker-results.png)

### Pinning results, to search within them

![A search within pinned results](picker-search-pinned.png)

**You right click "Search results" in the path's bar and choose "Pin search".** That is `PinnedSearch`: the
results shown are pinned, which the bar says with a pin. Nothing is searched again and nothing in the listing
moves; pinning only sets a flag on the view (`Location.Results.pinned`). The same menu's "Unpin search" clears it.
The action "Pin search" does both, and has no key until one is bound to it.

**Ctrl+G asks for a place to go to.** It is the same window, open for another thing (`Aim.Go`, where a search is
`Aim.Find`): the field says "Go to location", the arrows start on the first thing listed, and Enter goes to it (into
a folder; to a file's folder, with the file selected, which in a picker chooses it and accepts nothing). There is no
"Explore results" here, and none of prism's own items. It always searches everything, pinned results or not. What is
typed may be the place itself: for text that begins with `/` or `~`, the disk is asked what is at that path
(`Effect.Locate`), and a folder or file there is listed first, whether or not the index holds it.

**Ctrl+Shift+F from pinned results searches within them.** The field is empty as always, and shows a pin (its tooltip
says "Pinned search"). What you type is found only among the pinned results: with results for `report` pinned,
`-draft` finds the reports that are not drafts, and `.pdf` those that are PDFs. Each search is read on its own
and their terms are searched for together (`Refines`), so a quote left open in one cannot swallow the other.
Prism's own things are not listed there, but for `?`.

**Enter shows what was found as results of their own,** with the pinned results behind them in the history. The
bar names both searches, `“report” › “-draft”`. They are pinned too, as the results they were found within are,
so the next Ctrl+Shift+F searches within them in turn; unpinning them unpins only them.

**The pin goes where the view goes.** Leave pinned results for a folder and come Back, and they are still pinned.
Go Back further, to results that were never pinned, and Ctrl+Shift+F searches everything again. Clicking the bar to change
a search changes that one search: it is searched for within whatever it was found within before.

### What can be done to a match

![A match's actions, in an explorer's search](picker-search-actions.png)

**You press the right arrow on a match** (or right click one). That is `MatchMenuOpened`: a menu by the match's row
of what can be done to it. The first action is always what Enter does to the match, and the hint along the bottom
says the same words. Which actions there are depends on the match and on the window (`actionsOf`,
`browser/matchactions.kt`):

| the window | a file | a folder |
|---|---|---|
| an explorer | Show in folder, Open, Open with…, Copy path, Copy name, Open terminal here, Properties, Move to trash | Open, Show in folder, Copy path, Copy name, Open terminal here, Properties, Move to trash |
| a picker | Go to, Copy path, Copy name | Go to, Show in folder, Copy path, Copy name |

A picker is another application's window for a moment, so it only goes to things and copies what they are called.
One of prism's own things has the one action, "Open". A match inside an archive has no path on disk, so it has only
its first action and "Copy name". "Move to trash" is the same change the listing's Delete makes, and Undo puts the
file back.

While the menu is open (`Search.Ready.menu`, a `Search.Menu` holding the match it is of), Up and Down are
`MatchMoved` as before, and the reducer moves in the menu and not in the matches; Enter does the action the arrows
are on. The left arrow, Escape, or a click elsewhere is `MatchMenuClosed`, which leaves the search as it was. Doing
an action closes the search's window.

The right arrow opens the menu only when the caret is at the end of what is typed, and the arrows are on a match;
otherwise it moves the caret. Once the left arrow has put a menu away, it does not move the caret back from the end
until something is typed, so that the right arrow goes on opening the menu. The key is the action "Show actions" (`Action.ShowActions`), heard only in the
search's window, so it can be the right arrow there while the right arrow still moves the listing's cursor
everywhere else. It is on the key bindings page under Search.

### Prism's own things

A search finds a few things that are not files: prism's settings, its key bindings, the page of the system's drives,
and how a query is written. They are found by their own words:

![What the word prism finds, in an explorer](picker-search-own.png)

| typed | finds first |
|---|---|
| `settings`, `set`, `preferences` | Settings: the preferences window |
| `key bindings`, `keys`, `shortcuts` | Key bindings: the preferences window, at its key bindings |
| `system`, `drives`, `storage` | System: the system's page, in this window, whether or not it is pinned |
| `help`, or `?` alone | Search help: the page the `?` button shows |
| `prism` | all of them |

Each word typed has to begin a word of what it finds, and nothing of prism's is found until three letters are typed,
so a letter or two on the way to a file's name finds none. They are listed before the matches, and the arrows start
on the first of them, so `settings` and Enter opens the settings; Down goes past them to the files, which are
searched for all the same (a file named `settings.json` is found, after), and "Explore results" along the bottom
shows every match in the listing whatever the arrows are on. The word `prism` scopes a search to them: alone it
lists them all, and with it a letter is enough (`prism s`). A bare `?` finds the help.

They are `Own` (`index/query/own.kt`), a sealed type beside the search language: whoever searches says which of them
it offers, and `Own.found(text, offered)` gives back those the text asks for, best first. An explorer offers them all;
a picker, which is another application's window for a moment, offers the system's page and the help; the launcher has
its own (docs/launcher.md). What the window lists is `Search.Ready.listedAt(index)`: one of prism's own
(`Listed.Prisms`) or a match (`Listed.Match`), and what choosing one of prism's own does is the reducer's
(`chosenOwn`): the help is shown in the window; the settings and the key bindings are asked of whoever keeps the
windows (`Request.Preferences`, `Request.KeyBindings`); the system's page is gone to as its place in the sidebar
goes to it.

### Results, as a folder holding them all

The listing shows a search's results as a folder holding them all would show them. Every filter applies: the kinds,
hidden files and folders, the application's filter, and the words typed into Ctrl+F's field. The gallery draws them. A
double click goes into a folder (and Back returns to the results) or opens a file. They are ordered folders first,
then best first; a column's heading orders them by that column instead, and "Relevance" in the folder menu's "Sort
by" puts them back. A column between the name and the date says which folder each is in.

A search can find millions of results, so their rows are not all made at once. `Matches` keeps the index's results (a
few numbers each), and works out once, on the search's thread, what the filters need of every result: its kind of row
and whether its name starts with a dot. A result's row is made when the listing asks for it. It is known by its place
among the results (`RowId.Found(at)`), as a folder's row is known by its name (`RowId.Named`), and every row carries its
path, so opening, renaming and the trash work the same in both.

Sizes and dates are not in the index. They are read on disk (`Effect.Stat`, answered with `Answer.Stated`) and kept in
`Stats`, in chunks of 1,024, so taking in a batch copies only the chunks it touched:

- **Up to 10,000 results** (`FEW_RESULTS`): every one is read as soon as they are shown, best first, 256 at a time, and
  they can be ordered by any column at once, as a folder is.
- **More than that**: the rows in sight are read, with 160 rows ahead and 40 behind, as the view says which are in
  sight (`BrowserEvent.Scrolled`), and rows fill in as their reads arrive. They can be ordered by name or by type, which
  the index knows; the order is worked out behind the picker (`Effect.Order`), and meanwhile the status line says
  "ordering by name…". Size and date cannot order them, since only reading every one would say, and those headings are
  drawn faint.

A result read and found gone (deleted since the index saw it) is not shown. After a rename or the trash among the
results, they are searched for again and shown in their place.

### Where a search comes from

The picker never searches itself. A `Finder` does:

```kotlin
interface Finder {
	fun find(query: Query): Searched
	fun picked(paths: List<Path>, at: Instant)
}
```

The session asks it for each search, and tells it what was picked when the picker finishes, which is what ranks those
higher next time. Run on its own, `prism pick --index` reads an index once from its file, with the usage (kept in
`$XDG_STATE_HOME/prism/usage.prism`), into a `StaticFinder`: searched as it was read and never updated, which is
what developing against a copy of the index wants. What is picked ranks higher for as long as it runs, and is not
written. The daemon will give each picker it opens a finder over its live index (docs/daemon.md); nothing in the
picker changes for that.

`--index` alone reads the usual file, `$XDG_CACHE_HOME/prism/index.prism`; `--index FILE` reads that one. A folder
after `--index` is the folder to open, not the index. Where there is no index, or it cannot be read, the picker says so
on standard error and opens without a search, and Ctrl+Shift+F's window says why.

Which matches are "best" is the index's ranking: docs/search.md, "Which results come first".

## The listing's rows, and keeping them fast

A folder is read once into its **entries**: every one, hidden files included, in no particular order. What the
listing shows is the entries arranged: sorted, then narrowed by the filter, the search words and whether hidden files
are shown. That is `rows`.

Working that out on every key press would be slow for a large folder: moving the cursor through a folder of a hundred
thousand entries would sort it again each time. So the listing keeps what it last worked out: the entries sorted by
the last order asked for, and those narrowed by the last arrangement asked for. Moving the cursor asks for the same
arrangement and gets the same rows back at once; typing a search word narrows the sorted rows again but does not sort
them; clicking a column's header sorts once. The rows also keep where each row is, so finding the cursor's row is a
lookup, not a search. (This is the one place a value changes inside something immutable, and nothing outside can see
it change.)

Names are compared as people read them: without case, and with numbers by value, so `file2` comes before `file10`.
That comparison is made n log n times for every sort, so it walks both names in place rather than splitting them up.

## The session

`Session` is the picker running. It folds the reducer over every input in the order they arrive, starting from the
first step:

```kotlin
inputs.runningFold(first) { last, input -> step(last.state, input) }
```

and for each step, carries out its effects: a read or a lookup runs on a background thread, and its answer joins the
inputs; a finish completes `outcome`. The current state is a `StateFlow` the window collects. A disk that fails
outright (an exception rather than an error it reports) is answered as unreadable or not found, so a failure never
stops the picker.

`Disk` is an interface, so what reads folders can change without anything else changing. Today it is `JvmDisk`. A
search goes to a `Finder` instead ("Where a search comes from", above), and the window's searches are run one at a
time, the latest only.

## The view and its controls

`FileBrowser(state, onEvent)` draws a state and reports events. It changes nothing itself.

It is made of the controls in primelibs' `ui` (`elements.kt`). Each draws its own looks (hovered, pressed, focused, disabled) from the
palette, takes the keys a desktop's controls take, and reports only what it is for:

| control | what it is | keys |
|---|---|---|
| `PushButton` | a button with words: Open, Cancel, Replace, Move to trash | Enter, Space |
| `ToolButton` | a button with a glyph: Back, Forward, Up, the list and the gallery (one of a set shown as selected) | none: they have shortcuts of their own, so Tab passes over them |
| `MenuButton` | a tool button with a menu under it: the filters; a save's usual file types | |
| `Field` | a line of text: the path, the search, the name, a name being renamed | as any text field; it selects all its text when the keyboard arrives (saving and renaming, the name without its extension, so typing replaces only the name); a press anywhere in it, its edge as well as its text, is its own, and goes no further |
| `Select` | a choice from a list: the application's filter | Enter, Space or Alt+Down open it; the arrows choose without opening it |
| `MenuPopup` | a menu, anywhere | as above, under Menus |
| `ring` | the ring around what the keyboard is on | |

A control keeps only what a control keeps on any desktop: whether the pointer is over it, whether its menu is open,
where the caret is in its text. The view adds three things of the same kind: which place the sidebar's arrows are
on, the last row pressed (for a double click), and the context menu open.

### Letters typed in the listing

Typing in the listing goes to a row by its name: `no` goes to `notes.md`. The letters are a `Jump` in the state (what
was typed, when the pause after the last of it runs out, and whether any row is named by it), each one a
`BrowserEvent.Jumped(letter, at, pause)`: before the pause after the letter before it has run out, it is one more of
them; after that, the first of new ones. How long the pause is, is the user's (`JumpPause`, a second and a half unless
they say otherwise), which the view is given as `LocalJumpPause`. The view ends the letters when the pause runs out
(`JumpEnded`), which is what takes what was typed off the listing's foot.

The rows the letters name are those whose names start with them, or, where none does, those that have them anywhere;
case is not told apart. The cursor stays where it is while its row is one of them, so a letter more only narrows what
it is on: in a folder of `llm` and `l0hngpczj11i1.jpeg`, `l` goes to whichever is first, and `ll` and `llm` to `llm`,
which they stay on. Otherwise it goes to the next of them after it, round from the top past the last. A letter typed
again is one more letter of the name, as any other is: `lll` names nothing, and nothing moves, however many more are
typed; the chip at the listing's foot is red to say so. While the letters are being typed, Down and Up (as they are
bound) go to the next and the one before of the rows they name, round past the last and the first
(`JumpStepped`), and keep the letters going for the pause again.

A letter reaches the listing in one of two ways, and is taken once. Compose's own windows, and its tests, say the
character with the key's press. Prism's window (docs/window.md) says a press with no character, and then the
character typed as an event of its own, as SDL tells of text; so the listing takes a letter from the typed event,
unless the press before it was dealt with (bound to something, or a letter already). `InteractionTest` types both
ways.

### Where the keyboard is

The ring that shows where the keyboard is, is drawn only when the keyboard was used last, as a browser draws its
focus ring (`:focus-visible`). The picker notes which was used last as each key or button goes down
(`KeyboardUse`). So a control clicked with the pointer keeps the keyboard, ready for it, but shows no ring once the
pointer has gone on to something else; press a key, and the ring is back where the keyboard is. A text field shows
that it is being typed in whichever was used, since that is where typing goes.

### Double clicks

A row is chosen the moment it is pressed, not after waiting to see whether a second press follows. Whether two presses
are a double click is decided by the listing, not by the row, because only the listing sees every press: a double
click is two plain presses of the same row, soon enough, with nothing between. So clicking a row, Ctrl-clicking
another, and Shift-clicking the first again chooses a run of rows; it does not open the first.

### The keyboard

Tab goes through the picker in this order: the path, the search, the places, the listing, the name, the
application's filters (where it offers a choice), then the buttons. The places and the listing are one stop each,
inside which the arrows move; clicking a place or a row takes the keyboard there too. When the picker opens, the
keyboard is on the listing, or on the name for a picker that saves.

| keys | where | what |
|---|---|---|
| arrows, Page Up and Down, Home, End | listing | the cursor; with Shift, choosing a run; with Ctrl, not choosing (in a gallery, Left and Right along a line, Up and Down a line at a time) |
| Space | listing | the row at the cursor chosen, or no longer |
| Enter | listing, name | accept (a chosen folder is gone into); saving, Enter on a file in the listing asks whether to replace it |
| letters | listing | the row they name: the one at the cursor while its name starts with them, and otherwise the next whose name does, or, where none does, the next that has them in it. What is typed is shown at the listing's foot, and a pause (a second and a half, or as the preferences say) ends it. While it is being typed, Space is one of its letters, Backspace takes the last back, Up and Down go to the rows before and after that it names, and Escape lets it go |
| Backspace | listing | the folder above |
| Ctrl+A | listing | every row chosen |
| F2 | listing | rename the row chosen |
| Delete | listing | the rows chosen to their trashes; asked first only where a drive has none, to delete them for good |
| Shift+Delete | listing | the rows chosen deleted for good, once asked |
| Ctrl+Shift+C | listing | the paths of the rows chosen (or of the folder) copied |
| Shift+F10, the menu key | listing | the menu of the rows chosen, or of the folder |
| Alt+Left, Alt+Right, Alt+Up | anywhere | back, forward, up |
| Ctrl+L, Alt+D | anywhere | type a path |
| Ctrl+G | anywhere | go to a location: the search's window, where Enter goes to the first thing it lists |
| Ctrl+F, F3 | anywhere | search |
| Ctrl+H | anywhere | every hidden entry shown, or none |
| Ctrl+Shift+N | anywhere | a new folder |
| Ctrl+1, Ctrl+2 | anywhere | the list, the gallery |
| Ctrl+=, Ctrl+-, Ctrl+0, Ctrl and the wheel | anywhere | larger, smaller, the usual size |
| Ctrl+Z; Ctrl+Shift+Z, Ctrl+Y | anywhere but a text field | the picker's latest change to the disk undone; done again |
| the mouse's side buttons | anywhere | back, forward |
| F5, Ctrl+R | anywhere | the folder read again |
| Escape | anywhere | cancel; in the path, first leave that; in the folder's search, go back to the listing, what is typed left as it is (its × empties it) |

The keys with Ctrl work while a field is being typed in, as well. That takes one more step than it seems to, because a
key pressed with Ctrl reaches the window twice: once as the key going down, and once as the character it types, so
Ctrl+2 also types a "2". The picker acts on the first and drops the second, so the search does not fill with "2"s. It
drops only a character typed with Ctrl alone, not with Ctrl and Alt, which is AltGr on many keyboards, the way "@" and
"€" are typed.

The listing keeps the cursor's row in sight, scrolling as little as it takes: a row just past the bottom scrolls the
list by one row, not a page, and a row far away is scrolled to directly (never by laying out every row between).

## How it is tested

- **The rules** (`StepTest`): states and events in, states and effects out, with folders read from a small file
  system held in memory. Every rule above has a test there, the filters' among them.
- **The thumbnails** (`ThumbnailTest`): real image files scaled to fit and not up, kept, made again once changed or
  drawn larger, and nothing made of what is not an image; a film's thumbnail taken from a shared cache made for the
  test while it is still the film's picture, an image's only where it is large enough, a file found to have none
  looked at again after a while; and the gallery, headless, showing a film's thumbnail and the icon of one whose
  thumbnail is stale.
- **The shared thumbnail cache** (`ThumbnailCacheTest`, in the thumbnails module): a thumbnail's name by the standard's
  own example; a file's address written as GLib writes it, for awkward names kept in the test and, where GLib is
  installed, for every ASCII character asked of `g_filename_to_uri` itself; a PNG's text read plain, compressed and
  international, before its picture and after it, and from a thumbnail ImageMagick made, where that is installed;
  which thumbnail is found, and when one that is there is no longer the file's.
- **Recents** (`RecentsTest`): the lists' bound, order and one-of-each; both lists written by a use and read back
  from the file, by several writers at once; where a picker opens; the newest files of an index built for the test,
  and ten shown when the newest ninety-five have been deleted; the page's sections, and what is stale in each; the
  page opened, come back to, its rows opened and saved over; a picker's folder recorded when it is accepted and not
  when it is cancelled; a section collapsed and opened, the cursor and what is chosen leaving it, what is collapsed
  kept in the preferences and taken up by another window, a heading pressed in a window; and the page drawn, open
  and collapsed, in both palettes.
- **The menus** (`MenuTest`): what each target's menu offers, what each item does and shows as on, and the builder's
  separators.
- **The disk** (`DiskTest`): renaming never onto something there, and undone by renaming back; a folder made only
  where there is nothing, and removed only while empty; the trash as the desktop's own (its `files` and `info`, a
  second of a name kept beside the first, paths written as a URL's); what is trashed put back where it was, never over
  something there now; and a name the trash holds without its record passed over.
- **The trashes** (`TrashTest`): over mounts made up for the test, what is on the home mount goes to the home trash;
  what is on another to a `.Trash-$uid` made at its top, readable by the user alone, its records from the top, and put
  back from there; a shared `.Trash` used only where it is sticky and not a link; none on a tmpfs, where nothing is
  made; the disk trashing what has a trash and saying what has none; deleting for good with all a folder holds, but
  not what a link in it leads to; every trash's entries listed, deleted, and emptied.
- **The picker as a user meets it** (`InteractionTest`): composed headless around a running `Session` over a real
  temporary folder, then clicked, double-clicked, Ctrl- and Shift-clicked, typed at and tabbed through with
  Compose's own test input, and what it shows and how it ends checked: the filter menu by pointer, by Ctrl-click and
  by keyboard, its boxes ticked with the menu staying open and its filters cleared; a box in a context menu, and
  several columns hidden from the headings' menu in one visit; a row's menu renaming it on disk; F2 and Escape; the trash, without asking, by Delete and by the menu,
  and Ctrl+Z and Ctrl+Shift+Z putting back and trashing again; Shift+Delete asking first, Escape on its notice
  cancelling, and Enter deleting for good; the trash in quick access, an entry put back from it; quick
  access's own window, one of prism's own hidden there and not removable, and moved; the folder's menu sorting
  through a submenu and making a folder, then the rename and the folder undone and redone, by the menu and by keys;
  Shift+F10; Ctrl and the wheel, over the listing and over the places while a search is typed; Ctrl+1, Ctrl+2 and
  Ctrl+= in the search, typing nothing into it; the gallery with a real picture, its keys and its double click; and the
  gallery zoomed to one tile at a time, and drawn smaller as the window is made narrower and larger again as it is
  widened. Compose's test keyboard sends a key going down and up, but not the character a real keyboard types between
  the two, so the search's test sends that character itself, as an AWT event; without it the test would pass even
  with the search filling with "2"s. These are what found that a Shift-click was being read as a double click, and that the
  listing scrolled before it had been laid out.
- **The drawing** (`PickerTest`): every kind of picker drawn headless, in both palettes, with a notice up, a path
  being typed, a search and an unreadable folder; `-Pbrowser.screenshots=DIR` keeps the pictures.
- **The search of the index** (`FindTest`): over a real index of a folder made for each test, as `--index` searches
  one. The window's matches, best first, its field empty each time it opens, its help, an answer for an older text
  dropped, and the arrows;
  a match gone to as each kind of picker goes to it; a folder picker finding only folders; every match in the listing,
  filtered, ordered and read on disk as a folder's would be, a folder among them gone into and Back to them; a name
  saved beside a result, and nowhere without one; a result trashed and gone once searched for again; more than 10,000
  results read as they come into sight, not ordered by size, and ordered by name behind; a pick ranking higher; and
  the window and the results drawn, in both palettes. `InteractionTest` has Ctrl+Shift+F, the `?`,
  typing, Enter and the arrows as a user presses them.

`prism pick` itself has been run in a real window on a virtual X display (Xvfb), driven by xdotool: opening a file
from the keyboard, several with Ctrl-click and the Open button, saving under a typed name, choosing a folder, and
cancelling with Escape, each printing what it should; the gallery over real pictures; the mouse's side buttons,
which only a real window can test, since they come from the platform; and, in the dark palette, no ring left on a control once
the pointer has moved on, the filter menu with Ctrl-click, the folder's menu with a submenu turned to fit, sorting from
it, renaming from a row's menu, Ctrl and the real wheel in the list and the gallery, and a click outside a submenu
closing the whole menu. And since: Ctrl+2 typed in the search with real X key events, the search keeping what was
typed; Ctrl and the wheel over the sidebar; the gallery turned all the way in, one picture at a time, then the window
made smaller (the picture shrinking to fit) and larger again (the size chosen coming back); and Delete's question,
Enter, Ctrl+Z, Ctrl+Shift+Z and Shift+Delete on real files, with the trash in a temporary folder. docs/testing.md
says how to do the same.

The search of the index has been run the same way, over an index `prism index` made of a small home: a missing index
warned of and the picker opening without search; Ctrl+Shift+F with a query typed by real keys; Enter showing every
match in the listing; a folder among them gone into, and Alt+Left back to them; the window opened again with what was
typed, the arrows down to a file, Enter going to its folder with it chosen and named, and Enter again printing its
path. The real keyboard found what the tests could not: typing quickly lost letters (`report` became `rprt`), since a
field drew the picker's state, which comes back a moment after each key, and a key pressed meanwhile typed onto text a
key behind. A field now keeps what it typed while the state is only catching up to it.

## Not yet

- The portal: each request of an application becoming a picker (docs/plan.md, "The portal"), and the daemon handing
  each picker a finder over its live index.
- Reading folders from the index.
- A search of a place the rules leave out (an absolute path in the query) waits for nothing in the picker: the live
  index reads such a place for a search alone and says when it is ready to search again, which the picker does not
  ask yet.
- Filters by MIME type, as the portal can send them; today the application's filter is name patterns (`*.png`), and
  the kinds go by extension.
- Pictures of videos and documents (ffmpeg, poppler), and the pictures the desktop has already made
  (`~/.cache/thumbnails`), before making its own.
- A preview pane, column widths kept, drag and drop out of the picker, and a menu on a row (a new folder, rename).
- **The trash**: entries trashed from a drive mounted after the trash's window opened appear once it is read again
  (F5); a trashed folder is not gone into; the `directorysizes` cache the specification asks for is not written, so
  other file managers add up a trashed folder's size themselves; trashes on network mounts are listed as any other,
  and a mount that does not answer holds the trash's window until it does.
