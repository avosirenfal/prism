package prism.browser

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.KeyGroup
import prime.keys.KeyLayer
import prime.keys.Keyboard
import prime.keys.KeyboardPlace
import prime.keys.Layered
import prime.keys.Scope
import prime.keys.defaultChords
import prism.preferences.Preferences
import prism.preferences.Role

/*
 * What every key and mouse button does, as the user has bound them. Each thing the browser does from the keyboard is
 * an [Action], with chords that do it by default; the user's preferences say which differ (by the action's name, and
 * the chords written as they are shown: `Ctrl+Shift+F`). The view looks a chord up rather than naming keys itself, so
 * every one can be bound again, in the explorer's bindings window.
 *
 * Where an action acts depends on what it acts on. Some act on the window (back, a search, a view); some on the rows of
 * the listing (copy, rename, the trash), and only from the listing, since in a text field the same keys type or edit
 * text; some move the listing's cursor, with Shift extending what is chosen and Ctrl moving without choosing, whatever
 * key moves it; and some are left to whatever has the keyboard first (Escape, which a field uses to stop what it is
 * doing, and undo, which a field uses for its own typing). A window's action acts from anywhere only for a chord no
 * text field types (one with Ctrl, Alt or Meta, a function key, Escape, or a mouse button); bound to a plain key, it
 * acts from the listing alone.
 */

/**
 * The listing's rows, which the browser's content is: what is bound here is heard only from the listing, since in a
 * text field the same keys type or edit text. Its cursor's moves are bound here too ([Bindable.moves]), with Shift
 * and Ctrl changing what moving it chooses.
 */
val LISTING = Scope.Content("file list")

/**
 * The search's window, which has the keyboard while it is open: what is bound here is heard nowhere else, and nothing
 * bound elsewhere is heard here, so a chord can be one thing here and another in the window behind.
 */
val SEARCH = Scope.Modal("search window")

/**
 * Where one of the browser's own actions acts: in one of the places the bindings know ([Scope]), and, in the listing,
 * whether as a move of its cursor.
 */
enum class Acts(
	val scope: Scope,
	val moves: Boolean = false,
) {
	/** The window: anywhere, for a chord no text field types; from the listing, for any. */
	Window(Scope.Window),

	/** The listing's rows: only from the listing. */
	Listing(LISTING),

	/** The listing's cursor: from the listing, Shift and Ctrl changing what moving it chooses. */
	Movement(LISTING, moves = true),

	/** Whatever has the keyboard first, and the window where it does not use the key. */
	Leftover(Scope.Leftover),

	/** The search's window, while it is open. */
	Search(SEARCH),
}

/** The groups the browser's own actions are in, in the order they are listed. */
object KeyGroups {
	val Places = KeyGroup("Navigation")
	val Finding = KeyGroup("Search")
	val View = KeyGroup("View")
	val Cursor =
		KeyGroup(
			"Cursor",
			"Hold Shift to extend the selection, or ${Keyboard.current.nameOf(
				Keyboard.current.aside,
			)} to move " +
				"without selecting.",
		)
	val Choosing = KeyGroup("Selection")
	val Files = KeyGroup("Files")
	val History = KeyGroup("History")
	val Windows = KeyGroup("Windows")
	val Sidebar = KeyGroup("Sidebar")
	val Own = KeyGroup("Custom actions", "Run on the selected items.")
}

/**
 * One of the user's own actions, as something bound: done from the listing, to the rows chosen (or, where none is, to
 * the folder shown), by the chord its action names until the user binds another.
 */
@Immutable
data class Custom(
	val id: String,
	override val label: String,
	val default: Chord?,
) : Bindable {
	/**
	 * [action], as something bound. It is known by its id, and not by what it runs: the same action is read with one
	 * program's command on one machine and another's on another, and is the same action to bind.
	 */
	constructor(action: UserAction) : this(action.id, action.label, action.key)

	override val key: String get() = "action:$id"
	override val scope: Scope get() = LISTING
	override val group: KeyGroup get() = KeyGroups.Own
	override val defaults: List<Chord> get() = listOfNotNull(default)

	// What the group says of them all.
	override val where: String? get() = null
}

/**
 * One of the text searches, as something bound: opened on everything the window shows, from anywhere in it, by the
 * chord the search names until the user binds another.
 */
@Immutable
data class Searching(
	val id: String,
	override val label: String,
	val default: Chord?,
) : Bindable {
	/** [search], as something bound: known by its id, whichever program's command it is read with here. */
	constructor(search: TextSearch) : this(search.id, search.label, search.key)

	override val key: String get() = "search:$id"
	override val scope: Scope get() = Scope.Window
	override val group: KeyGroup get() = KeyGroups.Finding
	override val defaults: List<Chord> get() = listOfNotNull(default)
}

/**
 * Everything the browser does from the keyboard or a mouse button, with the chords that do it by default, in the
 * order the window that binds them lists them: each [group] together.
 */
enum class Action(
	override val label: String,
	private val acts: Acts,
	override val group: KeyGroup,
	private vararg val written: String,
) : Bindable {
	Back("Back", Acts.Window, KeyGroups.Places, "Alt+Left", "Mouse Back"),
	Forward("Forward", Acts.Window, KeyGroups.Places, "Alt+Right", "Mouse Forward"),
	Up("Parent folder", Acts.Window, KeyGroups.Places, "Alt+Up", "Backspace"),
	EditAddress("Edit location", Acts.Window, KeyGroups.Places, "Primary+L", "Alt+D"),
	GoTo("Go to location", Acts.Window, KeyGroups.Places, "Primary+G"),
	SearchFolder("Search in folder", Acts.Window, KeyGroups.Finding, "Primary+F", "F3"),
	SearchIndex("Search everywhere", Acts.Window, KeyGroups.Finding, "Primary+Shift+F"),
	ShowActions("Show actions", Acts.Search, KeyGroups.Finding, "Right"),
	PinSearch("Pin search", Acts.Window, KeyGroups.Finding),
	Refresh("Refresh", Acts.Window, KeyGroups.View, "F5", "Primary+R"),
	ToggleHidden("Show hidden files", Acts.Window, KeyGroups.View, "Primary+H"),
	ViewList("List view", Acts.Window, KeyGroups.View, "Primary+1"),
	ViewGallery("Gallery view", Acts.Window, KeyGroups.View, "Primary+2"),
	ToggleThumbnails("Toggle thumbnails", Acts.Window, KeyGroups.View),
	ZoomIn(
		"Zoom in",
		Acts.Window,
		KeyGroups.View,
		"Primary+Equals",
		"Primary+Plus",
		"Primary+Add",
	),
	ZoomOut("Zoom out", Acts.Window, KeyGroups.View, "Primary+Minus", "Primary+Subtract"),
	ZoomReset("Reset zoom", Acts.Window, KeyGroups.View, "Primary+0", "Primary+NumPad0"),
	ToggleSidebar("Toggle sidebar", Acts.Window, KeyGroups.Sidebar, "F9"),

	// The rows of the sidebar as it is shown, the first of the most particular group first: unless a field types the
	// key, which Shift and a digit are.
	Sidebar1("Sidebar item 1", Acts.Leftover, KeyGroups.Sidebar, "Shift+1"),
	Sidebar2("Sidebar item 2", Acts.Leftover, KeyGroups.Sidebar, "Shift+2"),
	Sidebar3("Sidebar item 3", Acts.Leftover, KeyGroups.Sidebar, "Shift+3"),
	Sidebar4("Sidebar item 4", Acts.Leftover, KeyGroups.Sidebar, "Shift+4"),
	Sidebar5("Sidebar item 5", Acts.Leftover, KeyGroups.Sidebar, "Shift+5"),
	MoveUp("Move up", Acts.Movement, KeyGroups.Cursor, "Up"),
	MoveDown("Move down", Acts.Movement, KeyGroups.Cursor, "Down"),
	MoveLeft("Move left", Acts.Movement, KeyGroups.Cursor, "Left"),
	MoveRight("Move right", Acts.Movement, KeyGroups.Cursor, "Right"),
	PageUp("Page up", Acts.Movement, KeyGroups.Cursor, "PageUp"),
	PageDown("Page down", Acts.Movement, KeyGroups.Cursor, "PageDown"),
	First("Go to first", Acts.Movement, KeyGroups.Cursor, "Home"),
	Last("Go to last", Acts.Movement, KeyGroups.Cursor, "End"),
	Toggle("Toggle selection", Acts.Listing, KeyGroups.Choosing, "Space"),
	SelectAll("Select all", Acts.Listing, KeyGroups.Choosing, "Primary+A"),
	Cancel(
		"Cancel or clear selection",
		Acts.Leftover,
		KeyGroups.Choosing,
		"Escape",
	),
	Open("Open", Acts.Listing, KeyGroups.Files, "Enter"),
	Rename("Rename", Acts.Listing, KeyGroups.Files, "F2"),
	CopyFiles("Copy", Acts.Listing, KeyGroups.Files, "Primary+C"),
	CutFiles("Cut", Acts.Listing, KeyGroups.Files, "Primary+X"),

	// From anywhere in the window but a text field, which pastes into itself: what is pasted goes into the folder
	// shown, whichever part of the window was clicked last (the sidebar, to get to that folder).
	Paste("Paste", Acts.Leftover, KeyGroups.Files, "Primary+V"),

	// Whatever is on the clipboard (a picture, a page's text) saved as a file of the folder shown, under a name asked
	// for: a chord no text field types, so from anywhere in the window.
	PasteAsFile("Paste as file", Acts.Window, KeyGroups.Files, "Primary+Shift+V"),
	CopyPaths("Copy path", Acts.Listing, KeyGroups.Files, "Primary+Shift+C"),
	Trash(
		"Move to trash",
		Acts.Listing,
		KeyGroups.Files,
		"Delete",
	),
	Erase("Delete permanently", Acts.Listing, KeyGroups.Files, "Shift+Delete"),
	NewFolder("New folder", Acts.Window, KeyGroups.Files, "Primary+Shift+N"),
	NewFile("New file", Acts.Window, KeyGroups.Files),
	Properties("Properties", Acts.Listing, KeyGroups.Files, "Alt+Enter"),
	ContextMenu(
		"Context menu",
		Acts.Listing,
		KeyGroups.Files,
		"Shift+F10",
		"ContextMenu",
	),
	OpenTerminal("Open terminal here", Acts.Window, KeyGroups.Files, "Shift+F4"),
	Undo("Undo", Acts.Leftover, KeyGroups.History, "Primary+Z"),
	Redo("Redo", Acts.Leftover, KeyGroups.History, "Primary+Shift+Z", "Primary+Y"),
	NewWindow("New window", Acts.Window, KeyGroups.Windows, "Primary+N"),
	Preferences("Preferences", Acts.Window, KeyGroups.Windows, "Primary+P"),
	CloseWindow(
		"Close window",
		Acts.Window,
		KeyGroups.Windows,
		"Primary+W",
	),
	;

	override val key: String get() = name
	override val scope: Scope get() = acts.scope
	override val moves: Boolean get() = acts.moves

	// Of the cursor's moves, their group says what Shift and Ctrl do; nothing more is said beside each.
	override val where: String? get() = scope.said.takeUnless { moves }

	/** The chords that do it by default on [keyboard]: a Mac's own where it has them ([MAC]), and these otherwise. */
	override fun defaultsOn(keyboard: Keyboard): List<Chord> {
		val chosen = MAC[this].takeIf { keyboard == Keyboard.Mac } ?: written.toList()

		return defaultChords(name, chosen, keyboard)
	}

	override val defaults: List<Chord> by lazy { defaultsOn(Keyboard.current) }

	companion object {
		/**
		 * Where a Mac's chords are not the others' with Command for Ctrl: Finder's, for what Finder does too (⌘[ back,
		 * ⌘↑ the folder above, ⌘⇧. hidden files, ⌘I information, ⌘⌫ the trash), and ⌘, for the preferences, as every
		 * Mac application has them. ⌘H is the system's (it hides the application), so hidden files cannot be it.
		 */
		private val MAC: Map<Action, List<String>> by lazy {
			mapOf(
				Back to listOf("Primary+OpenBracket", "Mouse Back"),
				Forward to listOf("Primary+CloseBracket", "Mouse Forward"),
				Up to listOf("Primary+Up"),
				GoTo to listOf("Primary+Shift+G"),
				ToggleHidden to listOf("Primary+Shift+Period"),
				ToggleSidebar to listOf("Ctrl+Primary+S"),
				Open to listOf("Enter", "Primary+Down"),
				CopyPaths to listOf("Alt+Primary+C"),
				Trash to listOf("Primary+Backspace", "Delete"),
				Erase to listOf("Alt+Primary+Backspace", "Shift+Delete"),
				Properties to listOf("Primary+I"),
				Redo to listOf("Primary+Shift+Z"),
				Preferences to listOf("Primary+Comma"),
			)
		}

		/** What only an explorer does: a picker has no key for these, since it would do nothing with one. */
		val EXPLORING: Set<Action> =
			setOf(NewFile, PasteAsFile, OpenTerminal, NewWindow, Preferences, Properties)

		/** What a picker does, in the order it is listed. */
		val PICKING: List<Action> = entries - EXPLORING

		/** What opens each row of the sidebar as it is shown: the first, the first row; the second, the second. */
		val SIDEBAR: List<Action> = listOf(Sidebar1, Sidebar2, Sidebar3, Sidebar4, Sidebar5)
	}
}

/*
 * What a chord does, as each part of the browser asks: the listing, of a key pressed in it; the window, of a key before
 * whatever has the keyboard sees it, and of one that was left to it; the search's window, of a key pressed while it is
 * open. Each is the bindings' own answer ([Bindings.before], [Bindings.after], [Bindings.heard]) for where that part
 * is, so what is heard where is said once, there.
 */

/** Where the keyboard is, for a key pressed in the listing. */
private val IN_LISTING = KeyboardPlace.Content(LISTING)

/** The window's action [chord] does from anywhere: one bound to a chord no text field types. */
fun Bindings.window(chord: Chord): Action? =
	before(chord, KeyboardPlace.TextField).filterIsInstance<Action>().firstOrNull()

/** The text search [chord] opens from anywhere: one bound to a chord no text field types. */
fun Bindings.searching(chord: Chord): Searching? =
	before(chord, KeyboardPlace.TextField).filterIsInstance<Searching>().firstOrNull()

/** What [chord] does from the listing: a row's action, or a window's, or one left to whatever has the keyboard. */
fun Bindings.listing(chord: Chord): Bindable? = listings(chord).firstOrNull()

/**
 * Everything [chord] could do from the listing, what is tried first first: the rows' actions (the browser's own,
 * then the user's), then the window's. A chord does one thing wherever it is pressed, but which thing can depend
 * on what it is pressed on: Delete moves files to the trash, and removes entries from an archive, where an action
 * of the user's says so; each is tried in turn until one has something to do. The cursor's moves are not among them:
 * what moving chooses depends on what is held, which the listing reads itself ([movement]).
 */
fun Bindings.listings(chord: Chord): List<Bindable> =
	heard(chord, IN_LISTING).filterNot { it.moves }

/** What [chord] does in the search's window, which has the keyboard while it is open. */
fun Bindings.search(chord: Chord): Action? =
	before(chord, KeyboardPlace.Elsewhere, SEARCH).filterIsInstance<Action>().firstOrNull()

/** The cursor's move [chord] makes, Shift and Ctrl aside. */
fun Bindings.movement(chord: Chord): Action? =
	heard(chord, IN_LISTING).firstOrNull { it.moves } as? Action

/** What is left to whatever has the keyboard, that [chord] does where that did not use it. */
private fun Bindings.left(chord: Chord): List<Bindable> =
	after(chord, KeyboardPlace.Elsewhere).filter { it.scope == Scope.Leftover }

/** What [chord] does where whatever had the keyboard did not use it. */
fun Bindings.leftover(chord: Chord): Action? =
	left(chord).filterIsInstance<Action>().firstOrNull()

/** The place of the sidebar [chord] opens, where whatever had the keyboard did not use it. */
fun Bindings.opened(chord: Chord): OpenPlace? =
	left(chord).filterIsInstance<OpenPlace>().firstOrNull()

/** The first key that opens [item], a row of the sidebar, where any does. */
fun Bindings.opening(item: SidebarItem): Chord? =
	chords.entries
		.firstOrNull { (bound, its) ->
			bound is OpenPlace && bound.item == item &&
				its.isNotEmpty()
		}?.value
		?.first()

/** The browser's own actions, each with its defaults. */
val DEFAULT_BINDINGS: Bindings by lazy { Bindings.of(Action.entries) }

/** An explorer's keys: what every window of prism has, where nothing nearer says otherwise. */
val EXPLORER_KEYS = KeyLayer("explorer", "Explorer")

/** A picker's keys: an explorer's, but for what is set for pickers. */
val PICKER_KEYS = KeyLayer("pickers", "Pickers", EXPLORER_KEYS)

/** Everything an explorer binds: the browser's own actions, and [actions], the user's. */
fun explorerActions(actions: Actions): List<Bindable> =
	Action.entries + actions.actions.map(::Custom) + actions.searches.map(::Searching)

/** What the windows that are [layer]'s bind: everything, in an explorer; in a picker, what a picker does. */
fun actionsOf(layer: KeyLayer, actions: Actions): List<Bindable> =
	if (layer == PICKER_KEYS)
		Action.PICKING
	else
		explorerActions(actions)

/**
 * The keys [this] keeps, in their layers: an explorer's, and what is set for pickers. Preferences written while
 * pickers had a whole set of their own or none ([Preferences.pickerBindings]) are read as what that set comes to
 * here: each of a picker's actions set for pickers where its chords were not an explorer's.
 */
val Preferences.keys: Layered
	get() {
		val explorer = Layered().with(EXPLORER_KEYS, bindings)

		return pickerBindings
			?.let { explorer.bound(PICKER_KEYS, Bindings.of(Action.PICKING, it)) }
			?: explorer.with(PICKER_KEYS, pickerKeys)
	}

/** These, keeping [keys]: nothing left of how pickers' keys were once written. */
fun Preferences.keyed(keys: Layered): Preferences =
	copy(
		bindings = keys.of(EXPLORER_KEYS),
		pickerKeys = keys.of(PICKER_KEYS),
		pickerBindings = null,
	)

/**
 * The bindings [preferences] make in [layer]: of the browser's own actions and of [actions], the user's, in an
 * explorer; in a picker, of what a picker does. An action named in the preferences has the chords written there
 * that read as chords. What a picker's window hears is not quite these: where an action set for pickers and one a
 * picker inherits have one key, the one set has it (`Keymap.heardIn`).
 */
fun browserBindings(
	preferences: Preferences,
	layer: KeyLayer = EXPLORER_KEYS,
	actions: Actions = Actions.of(preferences),
): Bindings = preferences.keys.bindings(actionsOf(layer, actions), layer)

/**
 * The bindings the view looks chords up in: the user's, given by whoever runs the browser. Prism's own, and not the
 * libraries' of the same name, which is of no actions until something gives it some: a browser composed with none
 * given hears prism's defaults.
 */
val LocalBindings = staticCompositionLocalOf { DEFAULT_BINDINGS }
