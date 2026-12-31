package prism.browser

import androidx.compose.runtime.Immutable
import java.nio.file.Path
import java.time.Instant
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.Launched
import prism.desktop.Opening
import prism.desktop.Pressing
import prism.desktop.Storage
import prism.desktop.StoreKind
import prism.desktop.TerminalChoice
import prism.desktop.Trashed
import prism.desktop.VolumeKey
import prism.index.query.Aliases
import prism.index.query.Query
import prism.preferences.Align
import prism.preferences.AppKey
import prism.preferences.ColumnId
import prism.preferences.DriveList
import prism.preferences.Fold
import prism.preferences.JumpPause
import prism.preferences.Kind
import prism.preferences.Layout
import prism.preferences.Listings
import prism.preferences.MenuSpec
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.RecentSection
import prism.preferences.RecentsView
import prism.preferences.Relevance
import prism.preferences.Role
import prism.preferences.Sort

/*
 * What changes the picker, and what the picker asks for. Two things change it: what the user does ([BrowserEvent],
 * which is all the view can report) and what a folder read or a name looked up turned out to be ([Answer], which
 * only whoever carries out an [Effect] can report). The reducer (step.kt) takes either and gives the next state with
 * the effects it wants, as a [Step].
 */

/** Anything the reducer takes. */
sealed interface Input

/** What the user did, as the view reports it. The view changes nothing itself. */
sealed interface BrowserEvent : Input {
	// ---- going places ----

	/** A folder opened from the path across the top or from the sidebar. */
	data class Opened(
		val path: Path,
	) : BrowserEvent

	/** A row's folder gone to, the row chosen in it: "Show in folder", of a row that is not in the folder shown. */
	data class Revealed(
		val row: RowId,
	) : BrowserEvent

	/** Back: the toolbar's button, Alt+Left, or the mouse's back button. */
	data object Back : BrowserEvent

	/** Forward: the toolbar's button, Alt+Right, or the mouse's forward button. */
	data object Forward : BrowserEvent

	data object Up : BrowserEvent

	/** The folder shown, read again. */
	data object Refreshed : BrowserEvent

	// ---- a text search ----

	/**
	 * [search] opened on [target]: what was chosen, or a folder of the sidebar; on everything the window shows, where
	 * null.
	 */
	data class SearchedText(
		val search: TextSearch,
		val target: Target? = null,
	) : BrowserEvent

	/** What a text search looks for typed, to be [text]. */
	data class TextTyped(
		val text: String,
	) : BrowserEvent

	/** The option [name] of the text search shown turned on, or off, whichever it was not. */
	data class TextOptioned(
		val name: String,
	) : BrowserEvent

	/** The cursor of a text search's list moved. */
	data class TextMoved(
		val move: Move,
	) : BrowserEvent

	/** A row of a text search's list pressed: the cursor goes to it. */
	data class TextPointed(
		val row: TextRowId,
	) : BrowserEvent

	/** The lines found in [path] put away under it, or shown again: as [folded] says, or whichever they were not. */
	data class TextFolded(
		val path: Path,
		val folded: Boolean? = null,
	) : BrowserEvent

	/** Every file's lines put away under it, or shown again. */
	data class TextFoldedAll(
		val folded: Boolean,
	) : BrowserEvent

	/**
	 * [row] opened in the editor, at its line: the row under the cursor, where null. At line [at] of its file, where
	 * that is said: a line of the file shown beside the list, which need be no line found.
	 */
	data class TextOpened(
		val row: TextRowId? = null,
		val at: Long? = null,
	) : BrowserEvent

	/** The text search's command, under way, stopped. */
	data object TextStopped : BrowserEvent

	/**
	 * A step added after those the text search shown has, and made the one typed for: [search], looking in what the
	 * last gave; or, where null, a query of the files' names.
	 */
	data class TextStepAdded(
		val search: TextSearch?,
	) : BrowserEvent

	/** The step at [index] made the one what is typed is for. */
	data class TextStepChosen(
		val index: Int,
	) : BrowserEvent

	/** The step at [index] taken out: those after it are given what the one before it gives. */
	data class TextStepRemoved(
		val index: Int,
	) : BrowserEvent

	/** The step typed for turned about, or back: giving what it finds nothing in, or what it finds. */
	data object TextWithout : BrowserEvent

	/** The files the text search shown lists, shown as a listing of files: what any folder's rows are. */
	data object TextListed : BrowserEvent

	/** What looks in the file shown beside the list opened (Ctrl+F), or put away. */
	data class PreviewFinding(
		val open: Boolean,
	) : BrowserEvent

	/** What is looked for in the file shown typed, to be [text]. */
	data class PreviewFindTyped(
		val text: String,
	) : BrowserEvent

	/** The next place what is looked for in the file shown is at gone to, or, where [by] is negative, the one before. */
	data class PreviewFindStepped(
		val by: Int,
	) : BrowserEvent

	// ---- the listing ----

	/** A row pressed with the pointer, with [click] saying what the keys held made of it. */
	data class Clicked(
		val row: RowId,
		val click: Click,
	) : BrowserEvent

	/** A row chosen and accepted at once, from its menu: a file opened, a folder given by a folder picker. */
	data class Picked(
		val row: RowId,
	) : BrowserEvent

	/** The listing pressed where there is no row: nothing chosen. */
	data object ClickedNowhere : BrowserEvent

	/** A row double-clicked: a folder opened, a file accepted. */
	data class Activated(
		val row: RowId,
	) : BrowserEvent

	/** The keyboard's cursor moved, choosing on its way as [carry] says. */
	data class Moved(
		val move: Move,
		val carry: Carry,
	) : BrowserEvent

	/** The row at the cursor chosen, or no longer chosen where several can be (Space). */
	data object Toggled : BrowserEvent

	/** Every row shown chosen, where several can be (Ctrl+A). */
	data object ChoseAll : BrowserEvent

	/**
	 * A character typed in the listing, at [at] (milliseconds), where the user's pause is [pause]: one more of the
	 * letters that name a row ([Jump]), where the pause after the one before it had not run out, and the first of
	 * them otherwise; the cursor goes to the row they name.
	 */
	data class Jumped(
		val typed: Char,
		val at: Long,
		val pause: JumpPause,
	) : BrowserEvent

	/**
	 * The last of the letters that name a row taken back (Backspace while they are being typed), at [at], where the
	 * user's pause is [pause].
	 */
	data class JumpErased(
		val at: Long,
		val pause: JumpPause,
	) : BrowserEvent

	/**
	 * The cursor to the next row the letters being typed name, going [onward] (Down) or back (Up), at [at], where the
	 * user's pause is [pause]: the letters go on for that long again.
	 */
	data class JumpStepped(
		val onward: Boolean,
		val at: Long,
		val pause: JumpPause,
	) : BrowserEvent

	/**
	 * The letters that name a row are done with: the pause that ran out at [until] ended them, which ends them only
	 * where nothing was typed since (it is still their pause); or, with no [until], they were let go (Escape).
	 */
	data class JumpEnded(
		val until: Long? = null,
	) : BrowserEvent

	data class Sorted(
		val by: ColumnId,
	) : BrowserEvent

	/** Hidden files shown, or hidden again. */
	data object ToggledHiddenFiles : BrowserEvent

	/** Hidden folders shown, or hidden again. */
	data object ToggledHiddenFolders : BrowserEvent

	/** Every hidden entry shown, or none where every one was (Ctrl+H). */
	data object ToggledEveryHidden : BrowserEvent

	/** A kind of entry added to the kinds shown, or taken away: its box in the filter menu ticked, or unticked. */
	data class ToggledKind(
		val kind: Kind,
	) : BrowserEvent

	/** Only one kind of entry shown, whichever were: its box in the filter menu chosen with Ctrl held. */
	data class ShowedOnlyKind(
		val kind: Kind,
	) : BrowserEvent

	/** Every kind shown again, no kind's box ticked: the filter menu's "Clear filters". */
	data object ClearedFilters : BrowserEvent

	/** The listing ordered as [sort] says: chosen from a menu, where the header's click turns the order round. */
	data class SortedBy(
		val sort: Sort,
	) : BrowserEvent

	/** The listing drawn [steps] sizes larger, or smaller where negative (Ctrl and the wheel, Ctrl+= and Ctrl+-). */
	data class Zoomed(
		val steps: Int,
	) : BrowserEvent

	/** The listing drawn at its usual size again (Ctrl+0). */
	data object Unzoomed : BrowserEvent

	/** The gallery's room measured, as the window is made or resized: [whole] is the size a tile fills it at. */
	data class Measured(
		val whole: Float,
	) : BrowserEvent

	/** The latest of the picker's own changes to the disk undone (Ctrl+Z). */
	data object Undone : BrowserEvent

	/** The latest change undone, done again (Ctrl+Shift+Z, Ctrl+Y). */
	data object Redone : BrowserEvent

	/** The listing drawn as rows or as tiles. */
	data class Viewed(
		val layout: Layout,
	) : BrowserEvent

	/** A search's results ordered best first again, as they were found (from the sort menu). */
	data object SortedByRelevance : BrowserEvent

	/** The rows from [first] to [last] (counting from the top) in sight, as the listing is laid out or scrolled. */
	data class Scrolled(
		val first: Int,
		val last: Int,
	) : BrowserEvent

	/** [column] shown in the listing, or left out. */
	data class ShowedColumn(
		val column: ColumnId,
		val shown: Boolean,
	) : BrowserEvent

	/** [column]'s values set as [align] says. */
	data class AlignedColumn(
		val column: ColumnId,
		val align: Align,
	) : BrowserEvent

	/**
	 * [column] dragged to before [before] in this window's listing, or to after every column where that is null.
	 * The window's own order, which the preferences' is under.
	 */
	data class MovedColumn(
		val column: ColumnId,
		val before: ColumnId?,
	) : BrowserEvent

	/**
	 * [column] dragged as wide as [characters] of the listing's text, in this window; given back the width the
	 * listing shares out to it, where null.
	 */
	data class ResizedColumn(
		val column: ColumnId,
		val characters: Float?,
	) : BrowserEvent

	// ---- the search of the index ----

	/** The search's window opened over the picker, with nothing typed into it yet. */
	data object OpenedSearch : BrowserEvent

	/**
	 * The search's window opened to go somewhere ([Aim.Go]), with nothing typed into it yet: what is chosen in it is
	 * gone to, and the first thing it lists is what Enter chooses.
	 */
	data object OpenedGoTo : BrowserEvent

	/** Thumbnails shown where they were not, or icons in their place where they were: in every window, and kept so. */
	data object ToggledThumbnails : BrowserEvent

	/**
	 * The search's window opened with [text] in it, to be searched for again or changed: what the results shown were
	 * searched for (the bar that says so, clicked).
	 */
	data class EditedSearch(
		val text: String,
	) : BrowserEvent

	/**
	 * The results shown pinned, or no longer ([pinned]), where a search's results are shown: a search begun from
	 * results that are pinned is made within them.
	 */
	data class PinnedSearch(
		val pinned: Boolean,
	) : BrowserEvent

	/** The search whose results are shown is to be kept as an alias: its name is asked for ([Notice.NamingAlias]). */
	data object SavingAlias : BrowserEvent

	/** How a query is written shown in place of the search's field and matches (its `?`), or left for them again. */
	data object ToggledSearchHelp : BrowserEvent

	/** The search's window put away (Escape, or a click outside it). */
	data object ClosedSearch : BrowserEvent

	/** The search's field typed into. */
	data class SearchTyped(
		val text: String,
	) : BrowserEvent

	/** The arrows moved through the matches: [by] down, or up where negative; up from the first is back to the field. */
	data class MatchMoved(
		val by: Int,
	) : BrowserEvent

	/** What the search's window lists [at] clicked: a match gone to, as the picker's kind says; one of prism's own done. */
	data class MatchChosen(
		val at: Int,
	) : BrowserEvent

	/**
	 * Enter in the search's window: the match the arrows are on gone to, or, from the field, every match shown; with
	 * a result's menu open, the action the arrows are on done.
	 */
	data object SearchEntered : BrowserEvent

	/**
	 * What can be done to what the search's window lists [at] shown as a menu by it (a right click); with no [at],
	 * to what the arrows are on (the right arrow).
	 */
	data class MatchMenuOpened(
		val at: Int? = null,
	) : BrowserEvent

	/** That menu put away (the left arrow, Escape, a click outside it). */
	data object MatchMenuClosed : BrowserEvent

	/** The menu's action [at] done (a click on it). */
	data class MatchActionChosen(
		val at: Int,
	) : BrowserEvent

	/** The search's button: every match shown in the listing. */
	data object ShowedResults : BrowserEvent

	// ---- changing what is on disk ----

	/** A row's name made into a field to type a new one into (F2). */
	data class StartedRenaming(
		val row: RowId,
	) : BrowserEvent

	data class RenameTyped(
		val text: String,
	) : BrowserEvent

	/** The new name typed, to be given (Enter, or the field left). */
	data object Renamed : BrowserEvent

	/** The name left as it was (Escape). */
	data object RenameCancelled : BrowserEvent

	/**
	 * Rows moved to their trashes (Delete, or their menu): at once, where each is on a drive with a trash; those on a
	 * drive with none are deleted for good once the user says so.
	 */
	data class Trashed(
		val rows: PersistentList<RowId>,
	) : BrowserEvent

	/** Rows deleted for good once the user says so (Shift+Delete, or their menu): in the trash's window, from the trash. */
	data class AskedToErase(
		val rows: PersistentList<RowId>,
	) : BrowserEvent

	/** Entries of the trash put back where they were (the trash's window). */
	data class PutBack(
		val rows: PersistentList<RowId>,
	) : BrowserEvent

	/** Every trash emptied, once the user says so. */
	data object AskedToEmpty : BrowserEvent

	/** The trash shown: every trash's entries together. */
	data object OpenedTrash : BrowserEvent

	/** The Recents page asked for: from the sidebar. Asked for where it is shown, it is read again. */
	data object OpenedRecents : BrowserEvent

	/** A section of the Recents page collapsed to its heading, or opened again: its heading clicked. */
	data class RecentSectionToggled(
		val section: RecentSection,
	) : BrowserEvent

	/**
	 * [paths] left out of the Recents page from now on ([hidden]), in every window, or shown on it again. They are
	 * kept and counted as before: it is only the page that does not list them.
	 */
	data class RecentHid(
		val paths: PersistentList<Path>,
		val hidden: Boolean,
	) : BrowserEvent

	/** This window's Recents page showing what is hidden from it all the same ([shown]), or no longer. */
	data class RecentHiddenShown(
		val shown: Boolean,
	) : BrowserEvent

	/** The Recents page shown as tabs, a section at a time ([tabbed]), or as groups under headings: in every window. */
	data class RecentsTabbed(
		val tabbed: Boolean,
	) : BrowserEvent

	/** The tab of the Recents page's [section] chosen, in this window: its entries are the listing's rows. */
	data class RecentTabChosen(
		val section: RecentSection,
	) : BrowserEvent

	/** How the Recents page's most relevant folders are found, tuned to [relevance]: in every window, and kept. */
	data class RelevanceTuned(
		val relevance: Relevance,
	) : BrowserEvent

	/** The System page shown: the machine's drives, and how full each is. */
	data object OpenedSystem : BrowserEvent

	/** The System page's stores of [kind] shown: those in the machine, removable ones, or the network's. */
	data class ShowedStores(
		val kind: StoreKind,
	) : BrowserEvent

	/** The System page's store of [key] folded to its bar, or, folded, unfolded. */
	data class FoldedStore(
		val key: String,
	) : BrowserEvent

	/** A folder made in the folder shown, its name then typed over (Ctrl+Shift+N). */
	data object MadeFolder : BrowserEvent

	/** [text] put on the clipboard: what a notice says, copied from it. */
	data class CopiedText(
		val text: String,
	) : BrowserEvent

	/** Paths put on the clipboard as text, one to a line. */
	data class CopiedPaths(
		val paths: PersistentList<Path>,
	) : BrowserEvent

	/** An empty file made in the folder shown, its name then typed over. */
	data object MadeFile : BrowserEvent

	/** Rows put on the clipboard as files, to be copied where they are pasted (Ctrl+C). */
	data class CopiedFiles(
		val rows: PersistentList<RowId>,
	) : BrowserEvent

	/** Rows put on the clipboard as files, to be moved where they are pasted (Ctrl+X). */
	data class CutFiles(
		val rows: PersistentList<RowId>,
	) : BrowserEvent

	/** The files on the clipboard copied, or moved where they were cut, into [into]: the folder shown, where null. */
	data class Pasted(
		val into: Path? = null,
	) : BrowserEvent

	/**
	 * Whatever is on the clipboard to be saved as a file of [into] (the folder shown, where null): its name and its
	 * format asked for first ([Notice.PastingFile]).
	 */
	data class PastedAsFile(
		val into: Path? = null,
	) : BrowserEvent

	/** Another of the formats the clipboard can be saved as chosen, in the notice that asks ([Notice.PastingFile]). */
	data class PasteFormatChosen(
		val format: PasteFormat,
	) : BrowserEvent

	/**
	 * Files dropped on [spot], to be copied, moved or linked there as [transfer] says; the spot says where. The files
	 * may be the browser's own, dragged from its listing, or another application's.
	 */
	data class Dropped(
		val paths: PersistentList<Path>,
		val spot: DropSpot,
		val transfer: Transfer,
	) : BrowserEvent

	// ---- the desktop, and the application around the browser ----

	/**
	 * [path] pinned to the sidebar of the windows [reach] says, after the places pinned already: as one of prism's own,
	 * where it is that.
	 */
	data class Pinned(
		val path: Path,
		val reach: Reach,
	) : BrowserEvent

	/**
	 * [item] taken off the sidebar of the windows of this one's role: what every window shows is then the other role's
	 * alone, and what only this role's show is unpinned.
	 */
	data class Unpinned(
		val item: SidebarItem,
	) : BrowserEvent

	/** [fold] of the sidebar folded away, its heading alone shown, or opened: in every window of this one's role. */
	data class Folded(
		val fold: Fold,
		val folded: Boolean,
	) : BrowserEvent

	/**
	 * The file system known by [id] dragged, among those the sidebar lists, to before the one known by [before]; to
	 * the end, where that is null.
	 */
	data class DriveMoved(
		val id: String,
		val before: String?,
	) : BrowserEvent

	/** The file system known by [id] left out of the sidebar's list ([hide]), or listed again. */
	data class DriveHidden(
		val id: String,
		val hide: Boolean,
	) : BrowserEvent

	/** This window lists the file systems left out too ([all]), or no longer does. */
	data class DrivesShown(
		val all: Boolean,
	) : BrowserEvent

	/** The file systems listed in prism's order again: the user's is forgotten. */
	data object DrivesReset : BrowserEvent

	/** Quick access arranged anew, as its window arranges it. */
	data class Arranged(
		val quick: QuickAccess,
	) : BrowserEvent

	/**
	 * The sidebar closed, where it is open, and opened where it is closed, in this window alone: whether windows
	 * start with theirs open is the preferences' to say. In a window whose sidebar is closed for want of room, it
	 * lasts until the window's width next says otherwise.
	 */
	data object ToggledSidebar : BrowserEvent

	/** This window's sidebar pinned, so that it is never closed for want of room; or no longer pinned. */
	data object PinnedSidebar : BrowserEvent

	/** The window become too [narrow] for its sidebar, as the preferences count that, or wide enough again. */
	data class Fitted(
		val narrow: Boolean,
	) : BrowserEvent

	/** The window that arranges quick access opened, or closed. */
	data class ArrangingQuickAccess(
		val open: Boolean,
	) : BrowserEvent

	/** The window that binds a key opened for [bound], or closed, where it is none. */
	data class Binding(
		val bound: Bound?,
	) : BrowserEvent

	/**
	 * [act] asked of a volume: mounted, taken away, renamed, formatted. With [open], where it ends mounted is gone
	 * to: a volume opened from the sidebar that was not mounted. A volume prism is at work on leaves as [pressing]
	 * says: asked first, which is what a menu asks, or from under the work, which the window that then opens asks.
	 */
	data class Drive(
		val act: DriveAct,
		val open: Boolean = false,
		val pressing: Pressing = Pressing.Ask,
	) : BrowserEvent

	/** The window that waits for a volume to be free to leave closed: it stays, where it has not left already. */
	data object Stayed : BrowserEvent

	/** The window that formats, renames or unlocks a volume opened ([driving]), or closed, where it is none. */
	data class AskingDrive(
		val driving: Driving?,
	) : BrowserEvent

	/**
	 * Keys bound as [to] has them, where they were as [from] had them: a preference, so every window hears them; and
	 * the window that binds them closed.
	 */
	data class Rebound(
		val from: Keymap,
		val to: Keymap,
	) : BrowserEvent

	/** A terminal opened in [folder]: the folder shown, where null. */
	data class OpenedTerminal(
		val folder: Path? = null,
	) : BrowserEvent

	/** Something only the application around the browser can do: a window of its own. */
	data class Requested(
		val request: Request,
	) : BrowserEvent

	// ---- the user's own actions, and places ----

	/**
	 * [action] chosen for [subject]: from a menu, by its key, or, with [answers] to some of what it asks, by something
	 * dropped or pasted, which answers where to.
	 */
	data class Did(
		val action: UserAction,
		val subject: Subject,
		val answers: PersistentMap<String, String> = persistentMapOf(),
	) : BrowserEvent

	/** The line an action asked for typed into. */
	data class AnswerTyped(
		val text: String,
	) : BrowserEvent

	/** The folder an action asked for, chosen in a picker; null where the picker was cancelled. */
	data class Answered(
		val folder: Path?,
	) : BrowserEvent

	/** The folder of the place shown at [within] gone to: a step of its path, clicked. */
	data class WentWithin(
		val within: PersistentList<String>,
	) : BrowserEvent

	/** The rows a rectangle dragged out over the listing, from where no row is, takes in: chosen, in place of what was. */
	data class Banded(
		val rows: PersistentSet<RowId>,
	) : BrowserEvent

	/** [task], under way, to be stopped: the button of what shows it running, or Escape. */
	data class Stopped(
		val task: Task,
	) : BrowserEvent

	/**
	 * Entries of a place dragged out of it, as the drag describes them ([entries]), dropped on [spot]: brought out into
	 * the folder there, by this window's own actions, whichever window of prism (in whichever process) they came from.
	 */
	data class DroppedEntries(
		val entries: EntriesOut,
		val spot: DropSpot,
	) : BrowserEvent

	/** Entries of a place, [carried] from it, dropped on [spot]: brought out into the folder there. */
	data class DroppedCarried(
		val carried: Carried,
		val spot: DropSpot,
	) : BrowserEvent

	// ---- the fields ----

	data class Searched(
		val query: String,
	) : BrowserEvent

	/** The name field typed into. */
	data class Named(
		val text: String,
	) : BrowserEvent

	data class Filtered(
		val filter: TypeFilter,
	) : BrowserEvent

	/** The path across the top made into a field to type a path into (Ctrl+L). */
	data object EditedAddress : BrowserEvent

	data class AddressTyped(
		val text: String,
	) : BrowserEvent

	/** The typed path gone to (Enter). */
	data object Went : BrowserEvent

	/** The typed path left, the steps shown again (Escape). */
	data object LeftAddress : BrowserEvent

	// ---- the end ----

	data object Accepted : BrowserEvent

	data object Cancelled : BrowserEvent

	/** The notice shown answered yes: replace the file. */
	data object Confirmed : BrowserEvent

	/** The notice shown put away. */
	data object Dismissed : BrowserEvent
}

/** What a click does to what is chosen, by the keys held as it was made. */
enum class Click {
	/** Chooses that row alone. */
	Only,

	/** Chooses that row as well, or no longer (Ctrl). */
	Toggle,

	/** Chooses the rows from the cursor's anchor to that row (Shift). */
	Range,
}

/** Where a key moves the keyboard's cursor. */
sealed interface Move {
	/** [rows] down, or up where negative: the arrows, and Page Up and Down by a listing's height. */
	data class By(
		val rows: Int,
	) : Move

	data object First : Move

	data object Last : Move
}

/** What moving the cursor does to what is chosen, by the keys held. */
enum class Carry {
	/** The row it lands on is chosen, alone. */
	Choose,

	/** The rows from the anchor to where it lands are chosen (Shift). */
	Extend,

	/** Nothing chosen changes; only the cursor moves (Ctrl), where several can be chosen. */
	Stay,
}

/** What a folder read or a name looked up turned out to be, as whoever carried out an [Effect] reports it. */
sealed interface Answer : Input {
	/**
	 * What a folder was not read for want of ([was]) is now otherwise: as [now] says, or over, where that is
	 * nothing, and the folder is worth reading again.
	 */
	data class Stood(
		val was: Unreached,
		val now: Unreached?,
	) : Answer

	data class Arrived(
		val folder: Path,
		val read: Listing.Read,
	) : Answer

	data class Looked(
		val lookup: Lookup,
		val found: PersistentMap<Path, Found>,
	) : Answer

	/** What is at [path], which is what [text], typed where a place to go to is asked for, says as a path. */
	data class Located(
		val text: String,
		val path: Path,
		val found: Found,
	) : Answer

	data class Changed(
		val change: Change,
		val result: ChangeResult,
		val doing: Doing = Doing.New,
	) : Answer

	/** What [erasing] deleted for good: all of it, or, where [failed] says why, what came before it. */
	data class Erased(
		val erasing: Erasing,
		val failed: String?,
	) : Answer

	/** Every trash's entries, read for the trash's window. */
	data class TrashRead(
		val read: Listing.Read,
	) : Answer

	/** What the Recents page shows, as it was read. */
	data class RecentsRead(
		val page: RecentPage,
	) : Answer

	/** The machine's storage, read for the System page. */
	data class StorageRead(
		val storage: Storage,
	) : Answer

	/** What a search asked for [purpose] found. */
	data class Searched(
		val finding: Finding,
		val purpose: Purpose,
	) : Answer

	/**
	 * The entries of [folder] named, as they are on disk now ([Effect.ReadEntries]): each one's row, or none where it is no
	 * longer there.
	 */
	data class EntriesRead(
		val folder: Path,
		val rows: PersistentMap<String, Row?>,
	) : Answer

	/** What reading the results at [ranks] among [matches] on disk said of each, one for one ([Stats.read]). */
	data class Stated(
		val matches: Matches,
		val ranks: Ranks,
		val stats: PersistentList<Stat>,
	) : Answer

	/** [matches] in order by [column], from the least, as [Matches.orderedBy] works it out. */
	data class Ordered(
		val matches: Matches,
		val column: ColumnId,
		val order: Permutation,
	) : Answer

	/** What opening files with their applications came to. */
	data class Opened(
		val opening: Opening,
	) : Answer

	/** What starting a program (a terminal) came to. */
	data class Started(
		val launched: Launched,
	) : Answer

	/**
	 * What was copied, read to be pasted into [into] (the place shown, where null): the files on the clipboard, or the
	 * entries of a place copied in this process since, which are what a paste then means.
	 */
	data class Clipped(
		val into: Path?,
		val clip: FileClip?,
		val carried: Carried? = null,
	) : Answer

	/** What listing [placed] gave. */
	data class Listed(
		val placed: prism.browser.Placed,
		val listing: PlaceListing,
	) : Answer

	/** What the clipboard held, read to be saved as a file of [into]. */
	data class PasteRead(
		val into: Path,
		val contents: ClipContents,
	) : Answer

	/** What [job]'s commands came to: nothing where they all worked, or why the first that did not, did not. */
	data class Ran(
		val job: Job,
		val failure: String?,
	) : Answer

	/** Lines [run] found, as its command printed them. */
	data class TextFound(
		val run: TextRun,
		val hits: PersistentList<FileHit>,
	) : Answer

	/** [run]'s command ended, as [ending] says. */
	data class TextEnded(
		val run: TextRun,
		val ending: TextEnding,
	) : Answer

	/** The file [ask] asked for, as it is shown. */
	data class Previewed(
		val ask: PreviewAsk,
		val preview: Preview,
	) : Answer

	/** Which files [ask]'s query finds among those it asked of; or why it could not be run. */
	data class TextFiltered(
		val ask: FilterAsk,
		val admitted: Reading<Set<Path>>,
	) : Answer

	/** [ask]'s files as a place of them ([tree]), and every file of it as a search of that place finds them. */
	data class FoundListed(
		val ask: FoundAsk,
		val tree: PlaceTree,
		val finding: Finding,
	) : Answer

	/**
	 * prism itself went wrong answering [asking]: not what the disk, the desktop or a command refused, which each
	 * answer says in its own way, but a mistake of prism's ([fault]). There is no answer, and none is made up: what
	 * waited for one is told there is none.
	 */
	data class Broke(
		val asking: Effect.Asking,
		val fault: Fault,
	) : Answer

	/**
	 * What [folder] holds changed on disk, as whatever watches it says: made by anything, prism or not. [touch] says
	 * which of its entries, where the watcher can.
	 */
	data class Touched(
		val folder: Path,
		val touch: Touch = Touch.Everything,
	) : Answer

	/** A line [task] wrote as it runs. */
	data class Said(
		val task: Task,
		val line: String,
	) : Answer

	/** How far [task] has come. */
	data class Progressed(
		val task: Task,
		val progress: Progress,
	) : Answer

	/** A folder made for [pending]'s command to work in, which is its `{temp}`. */
	data class ScratchMade(
		val folder: Path,
		val pending: Pending,
	) : Answer

	/** A folder made for [carried]'s entries to be brought out into, to be opened from. */
	data class TempMade(
		val folder: Path,
		val carried: Carried,
	) : Answer

	/**
	 * The actions and places, the terminal chosen, and how the menus are arranged, as the preferences (which another
	 * window may have changed) now make them.
	 */
	data class Configured(
		val actions: Actions,
		val terminal: TerminalChoice = TerminalChoice.Found,
		val menus: MenuSpec = MenuSpec(),
	) : Answer

	/** The search aliases, as the preferences (which a settings window may have changed) now define them. */
	data class Aliased(
		val aliases: Aliases,
	) : Answer

	/** How listings look as the preferences (which the preferences window may have changed) now say. */
	data class Relisted(
		val listings: Listings,
	) : Answer

	/** The sidebar, as the places pinned (which another window may have changed) and the drives now make it. */
	data class Placed(
		val sidebar: Sidebar,
	) : Answer

	/** How [act] ended; with [open], where it left the volume mounted is to be gone to. */
	data class Drove(
		val act: DriveAct,
		val outcome: DriveOutcome,
		val open: Boolean,
	) : Answer

	/** Whether files are shown by their thumbnails, as the preferences now say: changed here, or in another window. */
	data class Thumbnailed(
		val shown: Boolean,
	) : Answer

	/** The files on the clipboard, as it now holds them, put there here or anywhere else; null where it holds none. */
	data class Clipboard(
		val clip: FileClip?,
	) : Answer

	/** The sections of the Recents page the user has collapsed, as the preferences now say: here, or in another window. */
	data class RecentsFolded(
		val collapsed: PersistentSet<RecentSection>,
	) : Answer

	/** What is hidden from the Recents page, as the preferences (which any window may have changed) now say. */
	data class RecentsHid(
		val hidden: PersistentSet<Path>,
	) : Answer

	/**
	 * How the Recents page is shown, as the preferences now say: changed in another window, or on the way to what
	 * this one asked ([BrowserState.recentsKeeping]), which it then waits on instead.
	 */
	data class RecentsViewed(
		val view: RecentsView,
	) : Answer

	/**
	 * What this window asked to keep of how the Recents page is shown, by the count it was asked by ([ask]), kept; and
	 * how the preferences then show it ([view]): as it was asked, or as another window has asked since.
	 */
	data class RecentsViewKept(
		val ask: Int,
		val view: RecentsView,
	) : Answer
}

/** What files given to a folder (dropped, or pasted) become there. */
enum class Transfer {
	Copy,
	Move,
	Link,
	;

	/** [sources] given to [into] this way, as a change of the disk's. */
	fun changeOf(sources: List<Path>, into: Path): Change =
		when (this) {
			Copy -> Change.Copy(sources.toPersistentList(), into)
			Move -> Change.Move(sources.toPersistentList(), into)
			Link -> Change.Link(sources.toPersistentList(), into)
		}
}

/** Where files are dropped. */
@Immutable
sealed interface DropSpot {
	/** On the listing itself, between its rows: the folder shown, or, in a picker, the files to choose. */
	data object Here : DropSpot

	/** On a folder: a folder's row, a place in the sidebar, a step of the path. */
	data class Into(
		val folder: Path,
	) : DropSpot
}

/** Files on the clipboard, and whether they were cut (to be moved) or copied. */
@Immutable
data class FileClip(
	val paths: PersistentList<Path>,
	val cut: Boolean,
) {
	private val held: Set<Path> by lazy { paths.toHashSet() }

	/** How these hold [path]: copied, or cut, where it is one of them. */
	fun of(path: Path?): Clipped? =
		path?.takeIf { it in held }?.let {
			if (cut)
				Clipped.Cut
			else
				Clipped.Copied
		}
}

/** How a file is on the clipboard: copied, to be copied where it is pasted, or cut, to be moved there. */
enum class Clipped { Copied, Cut }

/** What only the application around a browser can do: open a window of its own. */
@Immutable
sealed interface Request {
	/** A window to choose an application to open [paths] with, and to make it the default. */
	data class OpenWith(
		val paths: PersistentList<Path>,
		/** Whether the application chosen can be made the default for their type: not where an action opens them. */
		val settable: Boolean = true,
	) : Request

	/** A window of [paths]' properties. */
	data class Properties(
		val paths: PersistentList<Path>,
	) : Request

	/** Another explorer, on [start]. */
	data class NewWindow(
		val start: Start,
	) : Request {
		constructor(folder: Path) : this(Start.Folder(folder))
	}

	/** A folder chosen in a picker titled [title] that opens on [start]: answered with [BrowserEvent.Answered]. */
	data class PickFolder(
		val title: String,
		val start: Path,
	) : Request

	/** The preferences: pinned places, the terminal, and every binding. */
	data object Preferences : Request

	/** The preferences, at their page of key bindings. */
	data object KeyBindings : Request
}

/** Where a window starts: in a folder, in a place, on the page of the system's drives, or on what a search finds. */
@Immutable
sealed interface Start {
	data class Folder(
		val path: Path,
	) : Start

	data class Place(
		val placed: Placed,
	) : Start

	/** The System page, whether or not it is among the sidebar's places. */
	data object System : Start

	/** What the index finds for [query], as it is typed into a window's search: over the home folder, which Back returns to. */
	data class Results(
		val query: String,
	) : Start
}

/** Something a command is run for, and waited on: what is shown as running, and can be stopped. */
@Immutable
sealed interface Task {
	val label: String

	/** What kind of work it is, as a name that reads before "is in progress": what a drive waiting for it says. */
	val what: String

	/** An action's commands. */
	data class Running(
		val job: Job,
	) : Task {
		override val label: String get() = job.label
		override val what: String get() = job.label
	}

	/** A place being listed. */
	data class Listing(
		val placed: prism.browser.Placed,
	) : Task {
		override val label: String get() = "Loading ${placed.title}"
		override val what: String get() = "Loading"
	}

	/**
	 * Files being moved, copied, trashed or put back, which takes as long as there is of them. Like a command, it is
	 * its window's: stopped where the window is closed, as by its button, each entry left where it was or where it
	 * was going.
	 */
	data class Carrying(
		val change: Change,
		override val label: String,
	) : Task {
		override val what: String get() = whatOf(change)
	}

	/** Files being deleted for good: its window's too, and stopped with it; what is gone by then is gone. */
	data class Deleting(
		val erasing: Erasing,
	) : Task {
		override val label: String
			get() =
				when (erasing) {
					Erasing.Everything -> "Emptying the trash"
					is Erasing.Files, is Erasing.FromTrash -> "Deleting ${erasedOf(erasing)}"
				}

		override val what: String
			get() =
				when (erasing) {
					Erasing.Everything -> "Emptying the trash"
					is Erasing.Files, is Erasing.FromTrash -> "Delete"
				}
	}

	companion object {
		/** What kind of work making [change] is, whether or not it is long enough to be a task. */
		fun whatOf(change: Change): String =
			when (change) {
				is Change.Move, is Change.Relocate -> "Move"
				is Change.Copy -> "Copy"
				is Change.Trash -> "Move to the trash"
				is Change.PutBack -> "Put back"
				is Change.Rename -> "Rename"
				is Change.Pasted -> "Paste"
				is Change.MakeFolder, is Change.RemoveFolder, is Change.MakeFile, is Change.RemoveFile,
				is Change.Link,
				-> "File change"
			}

		/**
		 * The task answering [asking] is, where it is one: what is shown under way, watched, and stopped. The one
		 * place that says which effects are.
		 */
		fun of(asking: Effect.Asking): Task? =
			when (asking) {
				is Effect.Run -> Running(asking.job)
				is Effect.ListPlace -> Listing(asking.placed)
				is Effect.Make -> carrying(asking.change)
				is Effect.Erase -> Deleting(asking.erasing)
				else -> null
			}

		/**
		 * The task making [change] is, where it is one that may take long, and so is shown and can be stopped: files
		 * moved, copied, trashed or put back. The rest are done at once.
		 */
		fun carrying(change: Change): Carrying? =
			when (change) {
				is Change.Move -> "Moving ${countOf(change.sources)}"
				is Change.Relocate -> "Moving ${countOf(change.moves.map { it.from })}"
				is Change.Copy -> "Copying ${countOf(change.sources)}"
				is Change.Trash -> "Moving ${countOf(change.paths)} to the trash"
				is Change.PutBack -> "Putting back ${countOf(change.originals)}"
				is Change.Rename, is Change.MakeFolder, is Change.RemoveFolder, is Change.MakeFile,
				is Change.RemoveFile, is Change.Pasted, is Change.Link,
				-> null
			}?.let { Carrying(change, it) }
	}
}

/** How far work on files has come. */
@Immutable
sealed interface Progress {
	/** What there is to do is being counted. */
	data object Measuring : Progress

	/** How far along it is, and what it is at now. */
	sealed interface Along : Progress {
		/** What is being carried or deleted now, by its name. */
		val name: String

		/** The share of it done, from none to all. */
		val fraction: Float

		/** How many entries are still to be done, the one it is at among them. */
		val left: Int
	}

	/** [done] of [of] entries are trashed, put back or deleted, and the one called [name] is next. */
	data class Counted(
		val done: Int,
		val of: Int,
		override val name: String,
	) : Along {
		override val left: Int get() = (of - done).coerceAtLeast(0)

		override val fraction: Float
			get() =
				if (of <= 0)
					1f
				else
					(done.toFloat() / of).coerceIn(0f, 1f)
	}

	/**
	 * [done] bytes of [of] are where they are going, the file called [name] is being carried now, and [left] files
	 * are still to arrive.
	 */
	data class Carried(
		val done: Long,
		val of: Long,
		override val name: String,
		override val left: Int,
	) : Along {
		override val fraction: Float
			get() =
				if (of <= 0)
					1f
				else
					(done.toDouble() / of).toFloat().coerceIn(0f, 1f)
	}
}

/**
 * A task under way: what it has written so far (its last lines), how far it has come, where it says, and whether the
 * user has asked for it to stop.
 */
@Immutable
data class Work(
	val task: Task,
	val said: PersistentList<String> = persistentListOf(),
	val stopping: Boolean = false,
	val progress: Progress? = null,
) {
	/** This, having written [line]: the latest lines are kept, which are what a person waiting reads. */
	fun saying(line: String): Work =
		copy(said = (said + line).takeLast(KEPT).toPersistentList())

	companion object {
		const val KEPT = 200
	}
}

/** What follows a job's commands, once they have all worked. */
@Immutable
sealed interface After {
	data object None : After

	/** What is shown read again, the cursor on the entry named [choose] where it is said. */
	data class Reread(
		val choose: String?,
	) : After

	/** [paths] opened with their applications: what a place's entries, brought out, were brought out for. */
	data class Open(
		val paths: PersistentList<Path>,
	) : After
}

/** Commands to run for an action called [label], and what follows them. */
@Immutable
data class Job(
	val label: String,
	val invocations: PersistentList<Invocation>,
	val after: After = After.None,
	/** A folder made for these commands to work in (their `{temp}`): removed, with all in it, when they end. */
	val scratch: Path? = null,
	/** What the commands made, to be brought to where it is wanted once they have all worked. */
	val bring: Delivery? = null,
)

/**
 * What a command put in [from], brought into [into]: each of [entries] (what its command called it, which is where it
 * was put under [from], and its own name, which is what it is called in [into]); or, with no entries, everything in
 * [from]. Nothing already in [into] is written over.
 */
@Immutable
data class Delivery(
	val from: Path,
	val into: Path,
	val entries: PersistentList<Pair<String, String>>?,
)

/**
 * An action begun for [subject] and not yet done: [answers] are what has been answered of what it asks. It is done
 * once every question is answered and, where it asks to be confirmed, the user has said yes ([confirmed]). [after],
 * where it is said, follows its command in place of what the action says does.
 */
@Immutable
data class Pending(
	val action: UserAction,
	val subject: Subject,
	val answers: PersistentMap<String, String> = persistentMapOf(),
	val confirmed: Boolean = false,
	val after: After? = null,
)

/**
 * Entries of a place on their way out of it: the action that brings them out, begun, with only where to still to
 * answer ([question]). Dragged, a drop on a folder answers it; copied, a paste into one does.
 */
@Immutable
data class Carried(
	val pending: Pending,
	val question: String,
) {
	/** These, brought out into [folder]. */
	fun into(folder: Path): Pending =
		pending.copy(
			answers = (pending.answers + (question to folder.toString())).toPersistentMap(),
		)
}

/**
 * Entries of a place as a drag carries them: which place (its type by id, and what it was opened with), the folder of
 * it they were dragged from, and what each is called. It names no action and holds no command: whatever window takes
 * the drop brings them out by its own actions, read from the same preferences, so this is all another process needs
 * to be told, and nothing in it is run.
 */
data class EntriesOut(
	val place: String,
	val values: PersistentMap<String, String>,
	val within: PersistentList<String>,
	val entries: PersistentList<Entry>,
) : java.io.Serializable {
	data class Entry(
		val key: String,
		val name: String,
		val folder: Boolean,
	) : java.io.Serializable

	companion object {
		private const val serialVersionUID = 1L

		/** [carried], described; null where it is not of entries of a place. */
		fun of(carried: Carried): EntriesOut? {
			val subject = carried.pending.subject
			val where = subject.where as? Where.Place ?: return null
			val entries =
				subject.things.map {
					Entry(it.key ?: return null, it.name, it.kind == ThingKind.Folder)
				}

			// Plain collections, which are what is written when this goes to another process.
			return EntriesOut(
				where.placed.type.id,
				HashMap(where.placed.values).toPersistentMap(),
				ArrayList(where.within).toPersistentList(),
				ArrayList(entries).toPersistentList(),
			)
		}
	}
}

/**
 * Why a change is made: asked for anew, or to undo or redo what the user [did][Undo.done]. It says where what takes the
 * change back is kept, and what a change that fails is called.
 */
sealed interface Doing {
	data object New : Doing

	data class Undo(
		val done: Change,
	) : Doing

	data class Redo(
		val done: Change,
	) : Doing
}

/** A change to what is on disk, asked of the disk; what came of it comes back as [Answer.Changed]. */
sealed interface Change {
	/** [from] renamed to [to], in the same folder; never over something already there. */
	data class Rename(
		val from: Path,
		val to: Path,
	) : Change

	/** [paths] moved to the trash, from where they can be put back. */
	data class Trash(
		val paths: PersistentList<Path>,
	) : Change

	/** Entries put back from the trash where they were: what undoes moving them there. */
	data class PutBack(
		val entries: PersistentList<Trashed>,
	) : Change {
		/** Where they go back to. */
		val originals: List<Path> get() = entries.map { it.original }
	}

	/** An empty folder made at [path]. */
	data class MakeFolder(
		val path: Path,
	) : Change

	/** The empty folder at [path] removed: what undoes making it. Refused if it is not empty. */
	data class RemoveFolder(
		val path: Path,
	) : Change

	/** An empty file made at [path]. */
	data class MakeFile(
		val path: Path,
	) : Change

	/** The empty file at [path] removed: what undoes making it. Refused if anything has been written into it. */
	data class RemoveFile(
		val path: Path,
	) : Change

	/**
	 * What was on the clipboard as it was asked to be pasted ([held]: of it, what [format] is made from) written to a
	 * new file at [path], as [format] makes it; never over something there. The clipboard is not read again: what it
	 * holds as the file is written is not what is written. What undoes it is trashing the file it made.
	 */
	data class Pasted(
		val path: Path,
		val format: PasteFormat,
		val held: ClipContents,
	) : Change

	/** [sources] copied into [into], a name taken by something there given a free one ("a (copy).txt"). */
	data class Copy(
		val sources: PersistentList<Path>,
		val into: Path,
	) : Change

	/** A link to each of [sources] made in [into], under the source's name, or a free one ("Link to a.txt"). */
	data class Link(
		val sources: PersistentList<Path>,
		val into: Path,
	) : Change

	/** [sources] moved into [into], a name taken by something there given a free one. */
	data class Move(
		val sources: PersistentList<Path>,
		val into: Path,
	) : Change

	/**
	 * Each of [moves] moved exactly where it says, never over something there: what undoes a move. Where the move it
	 * undoes copied files to another volume, [carried] is how many bytes of them: what making this copies back, which
	 * is asked about first where it is a great deal.
	 */
	data class Relocate(
		val moves: PersistentList<Moved>,
		val carried: Long = 0,
	) : Change
}

/** An entry moved, from where to where. */
@Immutable
data class Moved(
	val from: Path,
	val to: Path,
)

/** A file the trash could not take, on a drive with none: and why there is none. */
@Immutable
data class Untrashable(
	val path: Path,
	val why: String,
)

/** What is deleted for good. */
@Immutable
sealed interface Erasing {
	/** Files where they are. */
	data class Files(
		val paths: PersistentList<Path>,
	) : Erasing

	/** Entries of the trash. */
	data class FromTrash(
		val entries: PersistentList<Trashed>,
	) : Erasing

	/** Everything in every trash. */
	data object Everything : Erasing
}

/** What came of a [Change]. */
sealed interface ChangeResult {
	/** Done, and [undo] is what undoes it: only the disk knows some of that, such as what the trash named an entry. */
	data class Done(
		val undo: Change,
	) : ChangeResult

	/** Not done, or not all of it: why, as the system said. */
	data class Failed(
		val why: String,
	) : ChangeResult

	/**
	 * Ended before all of it was done: stopped by the user, where [why] is null, or failed, for [why]. Each entry is
	 * either where it was or where it was going, whole, and never part of it in both: [undo] takes back those that
	 * went, where any did.
	 */
	data class Partly(
		val undo: Change?,
		val why: String?,
	) : ChangeResult

	/**
	 * Moved to the trash as far as there were trashes to move to: [undo] puts back what was (none, where nothing was);
	 * [nowhere] were on drives with no trash, and were left as they are; and where a move failed for another reason,
	 * [failed] says why, and what came after it was not tried.
	 */
	data class Trashed(
		val undo: Change.PutBack,
		val nowhere: PersistentList<Untrashable>,
		val failed: String? = null,
	) : ChangeResult
}

/** Paths to look at on disk before the picker knows what to do with them: what the user typed, made into paths. */
sealed interface Lookup {
	val paths: List<Path>

	/** The path typed across the top, to go to. */
	data class Going(
		val text: String,
		val path: Path,
	) : Lookup {
		override val paths: List<Path> get() = listOf(path)
	}

	/** The names typed into the name field, to accept. */
	data class Accepting(
		val text: String,
		override val paths: PersistentList<Path>,
	) : Lookup
}

/** What is at a path. */
sealed interface Found {
	data object Folder : Found

	data object File : Found

	/** Nothing; [inFolder] says whether the folder it would be in is there, so that a file could be saved there. */
	data class Nothing(
		val inFolder: Boolean,
	) : Found
}

/** What the picker asks to be done, by whoever runs it. */
sealed interface Effect {
	/** Something to find out on disk, whose answer comes back as an [Answer]. */
	sealed interface Asking : Effect

	/** Something done to the disk: begun, it is finished, though the window that asked is closed meanwhile. */
	sealed interface Altering : Asking

	/** [folder] read, and the answer sent back as [Answer.Arrived]. */
	data class Read(
		val folder: Path,
	) : Asking

	/** What is at each of [lookup]'s paths, sent back as [Answer.Looked]. */
	data class Look(
		val lookup: Lookup,
	) : Asking

	/** What is at [path], which [text] typed says as a path, sent back as [Answer.Located]. */
	data class Locate(
		val text: String,
		val path: Path,
	) : Asking

	/** [change] made on disk, for [doing], and what came of it sent back as [Answer.Changed]. */
	data class Make(
		val change: Change,
		val doing: Doing = Doing.New,
	) : Altering

	/** [erasing] deleted for good, and what came of it sent back as [Answer.Erased]. */
	data class Erase(
		val erasing: Erasing,
	) : Altering

	/** Every trash's entries read, and sent back as [Answer.TrashRead]. */
	data object ReadTrash : Asking

	/**
	 * The Recents page read, and sent back as [Answer.RecentsRead]: the recent folders, [asker]'s own among them,
	 * and the newest files that [files] admits; no files at all, where it is null (a picker of folders). Its most
	 * relevant folders are found among the folders of the files [asker] was answered with of the kinds [picks] says.
	 */
	data class ReadRecents(
		val asker: AppKey?,
		val files: TypeFilter?,
		val picks: PersistentSet<Picked> = Picked.entries.toPersistentSet(),
	) : Asking

	/** The machine's storage read, and sent back as [Answer.StorageRead]. */
	data object ReadStorage : Asking

	/**
	 * [query] searched for, as [text] was read, and what it found sent back as [Answer.Searched]. A search for the
	 * search's window is overtaken by the next one asked for: only the latest is answered.
	 */
	data class Search(
		val text: String,
		val query: Query,
		val purpose: Purpose,
		/** The place searched, in the index's stead: only what it holds is found. */
		val within: PlaceTree? = null,
	) : Asking

	/**
	 * The entries [names] of [folder] read again, those alone, and sent back as [Answer.EntriesRead]: what a change to a
	 * folder asks for, which is never the whole of it read over.
	 */
	data class ReadEntries(
		val folder: Path,
		val names: PersistentSet<String>,
	) : Asking

	/** The results at [ranks] among [matches] read on disk, and what was read sent back as [Answer.Stated]. */
	data class Stat(
		val matches: Matches,
		val ranks: Ranks,
	) : Asking

	/** [matches] ordered by [column] off the picker's thread, sent back as [Answer.Ordered]. */
	data class Order(
		val matches: Matches,
		val column: ColumnId,
	) : Asking

	/**
	 * [paths] opened with their applications, sent back as [Answer.Opened]; or, where a line of them is to be
	 * edited ([edit]), by what that says, sent back as its own answer.
	 */
	data class Open(
		val paths: PersistentList<Path>,
		val edit: Edit? = null,
	) : Asking

	/**
	 * A line of a file for its application to open it at: what is said of the line ([filling]), for an application
	 * that is an editor prism knows to be told it, started in [folder]; and what opens a file that has no
	 * application ([otherwise]). An application prism does not know opens the file as it opens any, at its top.
	 */
	data class Edit(
		val filling: Filling,
		val folder: Path,
		val otherwise: Launch?,
	)

	/** A terminal started in [folder], sent back as [Answer.Started]. */
	data class Terminal(
		val folder: Path,
	) : Asking

	/** What was copied read, to be pasted into [into] (the place shown, where null), sent back as [Answer.Clipped]. */
	data class ReadClip(
		val into: Path?,
	) : Asking

	/** What the clipboard holds read, to be saved as a file of [into], sent back as [Answer.PasteRead]. */
	data class ReadPaste(
		val into: Path,
	) : Asking

	/** [placed] listed by its command, sent back as [Answer.Listed]. */
	data class ListPlace(
		val placed: Placed,
	) : Asking

	/** [job]'s commands run, each waited for, and what came of them sent back as [Answer.Ran]. */
	data class Run(
		val job: Job,
	) : Asking

	/** [job]'s commands started detached, or in a terminal, and forgotten; a failure to start is sent back. */
	data class Launch(
		val job: Job,
		val terminal: Boolean,
	) : Asking

	/** A folder made for [pending]'s command to work in, sent back as [Answer.ScratchMade]. */
	data class Scratch(
		val pending: Pending,
	) : Asking

	/** A folder made that nothing else uses, for [carried], sent back as [Answer.TempMade]. */
	data class Temp(
		val carried: Carried,
	) : Asking

	/**
	 * [ask]'s file read to be shown, sent back as [Answer.Previewed]. It is overtaken by the next one asked for: only
	 * the latest is answered.
	 */
	data class Preview(
		val ask: PreviewAsk,
	) : Asking

	/**
	 * Which of the files a text search found [ask]'s query finds, sent back as [Answer.TextFiltered]. Overtaken by
	 * the next one asked for, as [Preview] is.
	 */
	data class FilterText(
		val ask: FilterAsk,
	) : Asking

	/** [ask]'s files read, to be shown as a listing of them, sent back as [Answer.FoundListed]. */
	data class ListFound(
		val ask: FoundAsk,
	) : Asking

	/**
	 * [run]'s command run, the lines it finds sent back as it prints them ([Answer.TextFound]) and then how it ended
	 * ([Answer.TextEnded]). It takes the place of the run under way, which is stopped and says no more; with none
	 * (null), that is all it does.
	 */
	data class FindText(
		val run: TextRun?,
	) : Effect

	/** [task], under way, stopped, with whatever its command started. */
	data class Stop(
		val task: Task,
	) : Effect

	/** [carried] kept as what was copied last, for a paste in any window; null lets go of what was. */
	data class Carry(
		val carried: Carried?,
	) : Effect

	/** [clip] put on the clipboard. */
	data class Clip(
		val clip: FileClip,
	) : Effect

	/** The file systems listed as [listing] says: a preference, so every window is given it. */
	data class ListDrives(
		val listing: DriveList,
	) : Effect

	/** Quick access arranged as [quick]: a preference, so every window is given it. */
	data class Arrange(
		val quick: QuickAccess,
	) : Effect

	/** A search alias, [name] for [query], added to those there are: a preference, so every search is given it. */
	data class Alias(
		val name: String,
		val query: String,
	) : Effect

	/** Thumbnails [shown], or icons in their place: a preference, so every window, and the next, has it so. */
	data class Thumbnail(
		val shown: Boolean,
	) : Effect

	/**
	 * [section] of the Recents page kept as [collapsed] or open: a preference, so every window, and the next, has
	 * it so.
	 */
	data class FoldRecents(
		val section: RecentSection,
		val collapsed: Boolean,
	) : Effect

	/** The keys bound as [to] has them, where [from] had them otherwise: a preference, so every window hears them. */
	data class Rekey(
		val from: Keymap,
		val to: Keymap,
	) : Effect

	/** [fold] of the sidebar kept [folded] away, or open: a preference, so every window, and the next, has it so. */
	data class FoldSidebar(
		val fold: Fold,
		val folded: Boolean,
	) : Effect

	/** [paths] kept as [hidden] from the Recents page, or not: a preference, so every window, and the next, has it so. */
	data class HideRecent(
		val paths: PersistentList<Path>,
		val hidden: Boolean,
	) : Effect

	/**
	 * The Recents page kept shown as [view] says: a preference, so every window, and the next, has it so. The window's
	 * [ask]th, which it is told of once it is kept ([Answer.RecentsViewKept]).
	 */
	data class KeepRecentsView(
		val view: RecentsView,
		val ask: Int,
	) : Effect

	/** [request] made of the application around the browser. */
	data class Ask(
		val request: Request,
	) : Effect

	/**
	 * [act] asked of the desktop's volume service, which every window shares and which decides whether it may be
	 * done now: answered with [Answer.Drove].
	 */
	data class Drive(
		val act: DriveAct,
		val open: Boolean,
		val pressing: Pressing = Pressing.Ask,
	) : Effect

	/** What waits for [volume] to be free to leave told to wait no longer: it stays. */
	data class Stay(
		val volume: VolumeKey,
	) : Effect

	/** [text] put on the clipboard. */
	data class Copy(
		val text: String,
	) : Effect

	/** The picker done: what it gives the application that asked. */
	data class Finish(
		val outcome: Outcome,
	) : Effect
}

/** How a picker ended. */
sealed interface Outcome {
	/** The paths chosen: at least one, absolute. */
	data class Chosen(
		val paths: PersistentList<Path>,
	) : Outcome {
		init {
			require(paths.isNotEmpty()) { "a picker that chose nothing was cancelled" }
		}
	}

	data object Cancelled : Outcome
}

/** The reducer's answer: the next state, and what it asks to be done. */
data class Step(
	val state: BrowserState,
	val effects: PersistentList<Effect> = persistentListOf(),
)
