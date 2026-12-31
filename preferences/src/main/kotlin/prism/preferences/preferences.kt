@file:UseSerializers(
	PersistentMapSerializer::class,
	PersistentListSerializer::class,
	PersistentMapSerializer::class,
	PersistentSetSerializer::class,
)

package prism.preferences

import java.nio.file.Path
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.minus
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.plus
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonElement
import prime.appearance.Theme
import prime.ui.ScrollSpeed
import prime.ui.Typography
import prime.values.PersistentListSerializer
import prime.values.PersistentMapSerializer
import prime.values.PersistentSetSerializer
import prime.window.ScrollDirection
import prism.desktop.TerminalChoice
import prism.thumbnails.ThumbnailSettings

/*
 * What the user has set, as one immutable value. Every window reads the same one, and a change to it is a new value
 * every window is given (store.kt). Anything not set is the default, so a file that sets nothing, or names a setting
 * this version does not know, still reads.
 */

/** What the user has set. */
@Serializable
data class Preferences(
	/**
	 * The sidebar's quick access, as the user arranged it; null where they have not, which is prism's own places, in
	 * their own order, unless an older version's [pinned] says otherwise.
	 */
	val quickAccess: QuickAccess? = null,
	/**
	 * What an older version kept in place of [quickAccess]: the places pinned, in order, the desktop's own among them.
	 * Read where [quickAccess] is not, and written no more.
	 */
	@OptIn(ExperimentalSerializationApi::class)
	@EncodeDefault(EncodeDefault.Mode.NEVER)
	val pinned: List<
		@Serializable(with = PathSerializer::class)
		Path,
	>? = null,
	/**
	 * Key and mouse bindings that differ from the defaults: each action's name, and the chords that do it, written as
	 * they are shown (`Ctrl+Shift+F`, `Alt+Left`, `Mouse Back`). An action not named here has its default chords; one
	 * named with none has none.
	 */
	val bindings: PersistentMap<String, PersistentList<String>> = persistentMapOf(),
	/**
	 * What a picker's window binds otherwise than an explorer's: each action whose chords are set for pickers, written
	 * as [bindings] are. An action not named here has in a picker the chords it has in an explorer.
	 */
	val pickerKeys: PersistentMap<String, PersistentList<String>> = persistentMapOf(),
	/**
	 * As pickers' keys were once written: a whole set apart from an explorer's, what differed in it from the
	 * defaults. Only read, and only until the keys are next written, as [pickerKeys] then; null in every file since.
	 */
	val pickerBindings: PersistentMap<String, List<String>>? = null,
	/**
	 * The terminal "Open terminal here" opens, and what runs in a terminal runs in: the desktop's own, as the platform
	 * finds it, unless one is chosen here (terminal.kt).
	 */
	@Serializable(with = TerminalChoiceSerializer::class)
	val terminal: TerminalChoice = TerminalChoice.Found,
	/**
	 * The user's own actions, each as it is written (actions.kt): what the context menus offer beyond prism's own. Each
	 * is read on its own, so that one written wrong does not lose the rest.
	 */
	val actions: PersistentList<JsonElement> = persistentListOf(),
	/** The user's own places: what a window shows that is not a folder, as a command lists it. */
	val places: PersistentList<JsonElement> = persistentListOf(),
	/** The user's own text searches: commands that find lines in the files a window shows (docs/text.md). */
	val textSearches: PersistentList<JsonElement> = persistentListOf(),
	/**
	 * What opens a file at a line, from a text search: the user's editor. Where none is said, the editor the
	 * environment names (`VISUAL`, then `EDITOR`); where it names none, the first installed that prism knows; and
	 * where there is none of those, the file's application (editor.kt).
	 */
	val editor: EditorSpec = EditorSpec.Found,
	/**
	 * The ids of the actions and text searches turned off, prism's own among them: offered in no menu and done by no
	 * key, as though they were not written, and kept as they are written, to be turned on again.
	 */
	val disabled: PersistentSet<String> = persistentSetOf(),
	/** What of the menus is left out. */
	val menu: MenuSpec = MenuSpec(),
	/**
	 * How listings look and what they leave out: each kind's columns and order, and its filters, in an explorer and in a
	 * picker. A window keeps what the user gives it from its own menus, until these change what they say of the same
	 * kind: then it looks as these now say, open or new.
	 */
	val listings: Listings = Listings(),
	/**
	 * The font and size of each part of a window's text, as the user chose them, the default's where they did not. An
	 * older version's `text` and `fonts`, which wrote its defaults as though they were chosen, are no longer read.
	 */
	val typography: Typography = Typography(),
	/** How tall the list's rows are, and how large their icons. */
	val rows: Rows = Rows.Larger,
	/** How large the listing, the sidebar and the other windows are drawn. */
	val scales: Scales = Scales(),
	/** How dates are written. */
	val dates: DateFormat = DateFormat.Written,
	/** Which palette every window is drawn in: light, dark, or as the desktop's colour scheme asks. */
	val theme: Theme = Theme.Auto,
	/** Which theme is drawn where that is light, and which where it is dark: prism's own, or one the user made. */
	val themes: ToneThemes = ToneThemes(),
	/** How the rows of files copied or cut to the clipboard are marked. */
	val clipMarks: ClipMarks = ClipMarks(),
	/**
	 * Whether a window has a title bar, to move it by and close it from. On a Mac it is the system's. On Linux it is
	 * asked of the compositor, which says through xdg-decoration who draws it: itself (KDE, sway), the window
	 * (GNOME, where it is drawn on prism's side), or nobody, where the compositor draws none (niri); on X11, the
	 * window manager's. Off, a window has none, and is closed with its keys.
	 */
	val titlebar: Boolean = true,
	/** Which way the wheel, and a touchpad, scrolls every window: as the system is set, or the other way. */
	val scrolling: ScrollDirection = ScrollDirection.AsTheSystem,
	/** How far the wheel, and a touchpad, scrolls every window's lists: so many times as far as usual. */
	val scrollSpeed: ScrollSpeed = ScrollSpeed.USUAL,
	/** How long a pause in typing into a listing ends the letters that go to a row by its name. */
	val jumpPause: JumpPause = JumpPause.USUAL,
	/** How the launcher looks and what it finds. */
	val launcher: LauncherPreferences = LauncherPreferences(),
	/**
	 * The search aliases: each one's name, and the query it stands for where a search says `name@`, as it was
	 * typed. Whatever searches reads them (the explorer, pickers, the launcher, `prism search`), each on its own, so
	 * that one written wrong does not lose the rest.
	 */
	val aliases: PersistentMap<String, String> = persistentMapOf(),
	/** The sections of the Recents page shown as their headings alone, in every window. */
	val recentsCollapsed: PersistentSet<RecentSection> = persistentSetOf(),
	/** How the Recents page is shown (as tabs, or as groups) and how its most relevant folders are found. */
	val recentsView: RecentsView = RecentsView(),
	/** What is asked of Linux's desktop alone: whether files open in a new window of their application's. */
	val linux: LinuxPreferences = LinuxPreferences(),
	/** Whether files are shown by small pictures of themselves where there are any: icons alone, where not. */
	val thumbnails: Boolean = true,
	/**
	 * The files and folders, by their paths, the Recents page leaves out, in every window: still kept and counted
	 * as any other is, and only not shown.
	 */
	val recentsHidden: PersistentSet<String> = persistentSetOf(),
	/**
	 * Which windows start with their sidebar open: the explorer's, the pickers'. A window's own is closed and opened
	 * by its button, for that window alone.
	 */
	val sidebarShown: ShownIn = ShownIn.EVERYWHERE,
	/**
	 * When a window's sidebar closes on its own for want of room, and opens again as there is some: in each window
	 * until the user closes or opens it there themselves.
	 */
	val sidebarCollapse: SidebarCollapse = SidebarCollapse.DEFAULT,
	/**
	 * Whether the buttons at the end of a window's toolbar (thumbnails, filters, list or gallery) are always under
	 * one button, in a menu: they are put there anyway once the window is too narrow for them.
	 */
	val compactActions: Boolean = false,
	/** The groups of the sidebar folded away, their headings alone shown, in each kind of window. */
	val sidebarFolded: PersistentSet<Fold> = persistentSetOf(),
	/** The file systems the sidebar lists, as the user ordered them and left some out (drivelist.kt). */
	val drives: DriveList = DriveList(),
	/** What the index leaves out, and what it holds that searches leave out. */
	val excluding: Excluding = Excluding(),
	/** What the index does on its own to stay as the disk is, and whether what it hears is kept to be looked at. */
	val indexing: IndexUpkeep = IndexUpkeep(),
	/**
	 * How the small pictures of files are made and kept, where they are shown ([thumbnails]): the folder they are
	 * kept in, how much is kept, how large they are made, and the programs that make them.
	 */
	val thumbnailing: ThumbnailSettings = ThumbnailSettings(),
) {
	/** The actions, places and text searches written here, and the editor. */
	val written: ActionsFile get() = ActionsFile(actions, places, textSearches, editor)

	/** These, with quick access as [quick]: what an older version kept in its place forgotten. */
	fun arranging(quick: QuickAccess): Preferences = copy(quickAccess = quick, pinned = null)

	/** These, with [fold] of the sidebar folded away, or open. */
	fun foldingSidebar(fold: Fold, folded: Boolean): Preferences =
		copy(
			sidebarFolded =
				(
					if (folded)
						sidebarFolded + fold
					else
						sidebarFolded - fold
				).toPersistentSet(),
		)

	/** These, with [section] of the Recents page collapsed, or open. */
	fun folding(section: RecentSection, collapsed: Boolean): Preferences =
		copy(
			recentsCollapsed =
				(
					if (collapsed)
						recentsCollapsed + section
					else
						recentsCollapsed - section
				).toPersistentSet(),
		)

	/** These, with [paths] left out of the Recents page ([hidden]), or shown on it again. */
	fun hidingRecent(paths: Collection<String>, hidden: Boolean): Preferences =
		copy(
			recentsHidden =
				(
					if (hidden)
						recentsHidden + paths
					else
						recentsHidden - paths.toSet()
				).toPersistentSet(),
		)

	/** These, with [action]'s chords set to [chords], or put back to its defaults where [chords] is null. */
	fun binding(action: String, chords: List<String>?): Preferences =
		copy(
			bindings =
				if (chords == null)
					bindings - action
				else
					bindings + (action to chords.toPersistentList()),
		)

	companion object {
		/** Nothing set: every default. */
		val DEFAULT = Preferences()
	}
}

/** A path as the file writes it: as text, absolute as it was given. */
object PathSerializer : KSerializer<Path> {
	override val descriptor = PrimitiveSerialDescriptor("prism.Path", PrimitiveKind.STRING)

	override fun serialize(encoder: Encoder, value: Path) =
		encoder.encodeString(value.toString())

	override fun deserialize(decoder: Decoder): Path = Path.of(decoder.decodeString())
}
