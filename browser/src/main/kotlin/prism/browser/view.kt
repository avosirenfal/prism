package prism.browser

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.name
import kotlin.math.roundToInt
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.Keyboard
import prime.keys.isPrimaryPressed
import prime.ui.Act
import prime.ui.ButtonRow
import prime.ui.CellText
import prime.ui.Chip
import prime.ui.ComboBox
import prime.ui.ContextMenuHost
import prime.ui.ContextMenus
import prime.ui.Dims
import prime.ui.EmptyState
import prime.ui.Field
import prime.ui.Glyph
import prime.ui.GlyphIcon
import prime.ui.Held
import prime.ui.InWindow
import prime.ui.KeyboardUse
import prime.ui.LocalKeyboardUse
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.LocalTypes
import prime.ui.Menu
import prime.ui.MenuButton
import prime.ui.Modal
import prime.ui.ModalWidth
import prime.ui.Moving
import prime.ui.OptionGroup
import prime.ui.ProgressBar
import prime.ui.Radius
import prime.ui.ReorderableColumn
import prime.ui.Run
import prime.ui.Scaled
import prime.ui.ScrollArea
import prime.ui.ScrollbarBelow
import prime.ui.ScrollbarBeside
import prime.ui.Segmented
import prime.ui.Space
import prime.ui.Spinner
import prime.ui.Tip
import prime.ui.ToolButton
import prime.ui.contextMenu
import prime.ui.felt
import prime.ui.figuresOf
import prime.ui.menu
import prime.ui.rememberContextMenus
import prime.ui.ring
import prime.ui.tabular
import prime.ui.wheelScrolled
import prime.window.WindowLocals
import prism.desktop.DriveAct
import prism.desktop.Offer
import prism.desktop.Place
import prism.desktop.Volume
import prism.index.query.AliasProblem
import prism.preferences.Align
import prism.preferences.Builtin
import prism.preferences.ClipMarks
import prism.preferences.ColumnId
import prism.preferences.ColumnSetting
import prism.preferences.Columns
import prism.preferences.DateFormat
import prism.preferences.DatePart
import prism.preferences.Fold
import prism.preferences.JumpPause
import prism.preferences.Kind
import prism.preferences.Layout
import prism.preferences.RecentSection
import prism.preferences.Sort
import prism.preferences.Width

/*
 * The picker, drawn: a pure function of a [BrowserState], made of the controls in elements.kt. It shows what the state
 * says and reports what the user does as a [BrowserEvent]; it changes nothing itself.
 *
 * Laid out as a desktop's own file dialogs are: the way back and up and the path across the top, with a search
 * field; the places down the left; the folder's entries in columns; and the name, the type filter and the buttons
 * across the bottom. The keyboard goes through it in that order with Tab, stopping once at the places and once at
 * the listing, inside which the arrows move; the toolbar's buttons have keys of their own instead.
 *
 * | keys | where | what |
 * |---|---|---|
 * | arrows, Page Up and Down, Home, End | listing | the cursor; with Shift, choosing a run; with Ctrl, not choosing |
 * | Space | listing | the row at the cursor chosen, or no longer |
 * | Enter | listing, name | accept (a chosen folder is opened) |
 * | letters | listing | the row they name: the next whose name starts with them, or has them in it |
 * | Backspace, Alt+Up | listing; anywhere | the folder above |
 * | Alt+Left, Alt+Right | anywhere | back, forward |
 * | Ctrl+L, Alt+D | anywhere | type a path |
 * | Ctrl+F, F3 | anywhere | search the folder shown |
 * | Ctrl+Shift+F | anywhere | search the index: the first matches as it is typed, every one in the listing on Enter |
 * | Ctrl+H | anywhere | hidden files shown, or not |
 * | F5, Ctrl+R | anywhere | the folder read again |
 * | Ctrl+A | listing | every row chosen |
 * | Escape | anywhere | cancel (in a field: leave what it is doing first) |
 */

/** Which pane is drawn in the listing's place: the folder's rows (or a search's, or a page's), or the System page. */
private enum class Pane {
	Listing,
	System,
}

/**
 * Whether the keyboard is in the pane in the listing's place: told as it moves, and read as the pane is drawn anew, not
 * watched, so that the window is not composed again for every move of the keyboard.
 */
private class PaneKeys {
	var inPane: Boolean = false
}

/** Where the keyboard can be sent: the controls that a key, or the picker's own changes, move it to. */
@Stable
internal class Stops {
	val listing = FocusRequester()
	val places = FocusRequester()
	val name = FocusRequester()
	val search = FocusRequester()
	val address = FocusRequester()

	/** What looks in the file shown beside what a text search found. */
	val find = FocusRequester()

	/**
	 * How many times the field that narrows the folder was called for (its key): counted, because a window too
	 * narrow to show it keeps it away until then, and it cannot be given the keyboard before it is there.
	 */
	var searchCalls by mutableIntStateOf(0)
		private set

	/** The field that narrows the folder called for: shown, where it was put away, and given the keyboard. */
	fun callSearch() {
		searchCalls++
	}
}

/**
 * What a window's toolbar has room for, by how wide the window is. The path is what the toolbar is for, so as the
 * window is made narrower the rest gives way to it, a part at a time: the buttons at its end go under one, in a menu
 * ([actions] false); the field that narrows the folder is narrower with the window ([search]), and then put away
 * until it is called for (null); and last the way back, forward and up goes into that menu too ([steps] false).
 */
@Immutable
private data class Fit(
	val actions: Boolean,
	val search: Dp?,
	val steps: Boolean,
) {
	companion object {
		/** Narrower than this, the buttons at the toolbar's end are under one. */
		val ACTIONS_BELOW = 960.dp

		/** Narrower than this, the field that narrows the folder is put away. */
		val SEARCH_BELOW = 480.dp

		/** Narrower than this, the way back, forward and up is in the menu. */
		val STEPS_BELOW = 380.dp

		/** The window's width at which the field is as wide as it gets. */
		private val SEARCH_WIDEST_AT = 1100.dp

		/**
		 * How wide the field is in a window [wide] across: from its least, just before it is put away, evenly to
		 * its most, so that it and the path beside it give up room together.
		 */
		private fun searchIn(wide: Dp): Dp =
			SEARCH_LEAST +
				(SEARCH_WIDE - SEARCH_LEAST) *
				((wide - SEARCH_BELOW) / (SEARCH_WIDEST_AT - SEARCH_BELOW)).coerceIn(0f, 1f)

		/**
		 * How a window [wide] across fits its toolbar (everything, until it is laid out and its width is known), the
		 * user having asked for the one button [always], or not.
		 */
		fun of(wide: Dp?, always: Boolean): Fit =
			if (wide == null)
				Fit(actions = !always, search = SEARCH_WIDE, steps = true)
			else
				Fit(
					actions = !always && wide >= ACTIONS_BELOW,
					search = searchIn(wide).takeIf { wide >= SEARCH_BELOW },
					steps = wide >= STEPS_BELOW,
				)
	}
}

/** The picker for [state]: what it shows, and [onEvent] for what the user does. */
@Composable
fun FileBrowser(
	state: BrowserState,
	modifier: Modifier = Modifier,
	mouseChords: Flow<Chord> = emptyFlow(),
	onEvent: (BrowserEvent) -> Unit = {},
) {
	val palette = LocalPalette.current
	val stops = remember { Stops() }
	val saving = state.choosing is Choosing.SaveAs
	val keyboard = remember { KeyboardUse() }
	val hint = remember { DropHint() }
	val latest by rememberUpdatedState(onEvent)
	val bindings = LocalBindings.current
	val current by rememberUpdatedState(state)
	val density = LocalDensity.current
	// How wide the window is, once it is laid out: what its toolbar is fitted to, and whether its sidebar has room.
	var wide by remember { mutableStateOf<Dp?>(null) }
	val fit = Fit.of(wide, LocalCompactActions.current)
	val collapse = LocalSidebarCollapse.current
	val sidebarWide = Dims.sidebar * LocalSidebarScale.current
	val narrow = wide?.let { collapse.collapses(it.value, sidebarWide.value) }

	// Told as it changes, and no oftener: a window dragged wider or narrower says so once as it crosses the line.
	LaunchedEffect(narrow) {
		if (narrow != null && narrow != current.narrow)
			latest(BrowserEvent.Fitted(narrow))
	}

	/** What a window's action (or one left to the window) does. */
	fun act(action: Action): Boolean = windowAction(action, current, stops, latest)

	/** A place of the sidebar opened by its key: where the window has a sidebar to open it from. */
	fun open(place: OpenPlace): Boolean =
		current.sidebared.also { sidebared ->
			if (sidebared)
				latest(openingOf(place.item))
		}

	// The mouse's buttons, read from AWT by whoever runs the browser, bound as the keys are.
	LaunchedEffect(mouseChords, bindings) {
		mouseChords.collect { chord ->
			bindings.window(chord)?.let(::act)
				?: bindings.opened(chord)?.let(::open)
		}
	}

	/** The text search [key] opens, opened on everything shown: whether it opens one. */
	fun searched(key: KeyEvent): Boolean {
		val search =
			Chord
				.of(key)
				?.takeIf {
					key.type == KeyEventType.KeyDown && current.choosing is Choosing.Exploring
				}?.let(bindings::searching)
				?.let { current.actions.search(it.id) }

		// Opened beside what a text search found, it is a step more of that search, and what is typed is for it.
		search?.let {
			latest(BrowserEvent.SearchedText(it))
			if (current.text != null)
				stops.search.requestFocus()
		}

		return search != null
	}

	// The keyboard starts where a desktop's dialogs start it: at the name to save under, or at the listing.
	LaunchedEffect(Unit) {
		if (saving)
			stops.name.requestFocus()
		else
			stops.listing.requestFocus()
	}

	// The pane in the listing's place drawn anew (the System page for a folder's rows, and back), where the one it
	// replaces had the keyboard: the keyboard goes to the new one, which would otherwise be on nothing, so that no key
	// reaches the window until something is clicked. Whether the old one had it is read as the new one is composed,
	// before the old one is gone. What a text search found takes the keyboard its own way.
	val held = remember { PaneKeys() }
	val pane =
		if (state.system != null)
			Pane.System
		else
			Pane.Listing
	val handedOver = remember(pane) { held.inPane }

	LaunchedEffect(pane) {
		if (handedOver && state.text == null)
			stops.listing.requestFocus()
	}

	// And it goes back to the listing when what a text search found, which had it, is left for one.
	val texting = state.text != null
	var texted by remember { mutableStateOf(false) }

	LaunchedEffect(texting) {
		if (texted && !texting)
			stops.listing.requestFocus()
		texted = texting
	}

	CompositionLocalProvider(
		LocalKeyboardUse provides keyboard,
		LocalDropHint provides hint,
		LocalPictured provides state.thumbnails,
	) {
		Box(
			modifier
				.fillMaxSize()
				.onSizeChanged { wide = with(density) { it.width.toDp() } }
				.background(palette.window)
				.usedBy(keyboard)
				.zoomedByWheel { latest(BrowserEvent.Zoomed(it)) }
				.onPreviewKeyEvent { shortcut(it, bindings, ::act) || searched(it) }
				.onKeyEvent { afterwards(it, bindings, ::act, ::open) },
		) {
			Column(Modifier.fillMaxSize()) {
				Toolbar(state, stops, fit, onEvent)
				Line(palette.border)
				Row(Modifier.weight(1f).fillMaxWidth()) {
					// A place that is a tool of its own (an archive's window) has no places on disk beside it; and a
					// window whose kind has the sidebar closed has the listing across all of it.
					if (state.sidebared && state.sidebarOpen) {
						SidebarPane(state, stops, onEvent)
						Box(Modifier.width(1.dp).fillMaxHeight().background(palette.border))
					}
					// The listing in its own type: its own size and font, where the user chose them. The System page
					// lists no files: its drives are drawn in their place. Nor does what a text search found.
					CompositionLocalProvider(LocalType provides LocalTypes.current.content) {
						val system = state.system
						val text = state.text
						val pane =
							Modifier
								.weight(1f)
								.onFocusChanged { held.inPane = it.hasFocus }

						when {
							text != null -> TextPane(state, text, stops, pane, onEvent)
							system != null -> SystemPane(state, system, stops, pane, onEvent)
							else -> ListingPane(state, stops, pane, ::act, onEvent)
						}
					}
				}
				Line(palette.border)
				// A picker's name and buttons; an explorer, which chooses nothing for anyone, has only a status line.
				if (state.choosing is Choosing.Exploring)
					StatusBar(state)
				else
					Footer(state, stops, onEvent)
			}
			state.search.takeIf { it.open }?.let {
				SearchLayer(
					it,
					state.home,
					state.role,
					onEvent,
				)
			}
			if (state.arrangingQuick)
				QuickAccessLayer(state.sidebar, state.context, state.asker?.name, state.home, onEvent)
			state.binding?.let { bound ->
				val keymap = LocalKeymap.current
				val asker = state.asker

				BindLayer(bound, keymap, program = { key ->
					asker?.takeIf { it.key == key }?.name
						?: key.id
				}) { made ->
					latest(made?.let { BrowserEvent.Rebound(keymap, it) } ?: BrowserEvent.Binding(null))
				}
			}
			state.driving?.let { DriveLayer(it, state.sidebar.volumes, onEvent) }
			state.leaving?.let { LeaveLayer(it, state.sidebar.volumes, onEvent) }
			state.notice?.let { NoticeLayer(it, onEvent) }
			// What is waited on, over everything, where nothing is asking: a notice is answered first.
			if (state.notice == null)
				state.running.firstOrNull()?.let { WorkLayer(it, onEvent) }
		}
	}
}

/**
 * [keyboard] told which was used last: the keyboard, as a key goes down anywhere in the picker, or the pointer, as a
 * button goes down. Seen before anything inside sees either, and left for it.
 */
private fun Modifier.usedBy(keyboard: KeyboardUse): Modifier =
	onPreviewKeyEvent {
		if (it.type == KeyEventType.KeyDown)
			keyboard.lately = true

		false
	}.pointerInput(keyboard) {
		awaitPointerEventScope {
			while (true) {
				if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press)
					keyboard.lately = false
			}
		}
	}

/**
 * The window's actions bound to chords no text field types, seen before the control the keyboard is on sees them
 * (docs/picker.md, "Bindings"), so they work wherever the keyboard is.
 */
private fun shortcut(
	key: KeyEvent,
	bindings: Bindings,
	act: (Action) -> Boolean,
): Boolean {
	// A chord with Ctrl (or Command) types its character as well, after it (Ctrl+2 types a "2"), which a text field
	// would take as typing: it is the chord's, and goes nowhere. Ctrl with Alt is AltGr on many keyboards, which types
	// for real.
	if (key.type == KeyEventType.Unknown)
		return (key.isCtrlPressed || key.isPrimaryPressed) && !key.isAltPressed &&
			key.utf16CodePoint >= ' '.code

	if (key.type != KeyEventType.KeyDown)
		return false

	return Chord.of(key)?.let(bindings::window)?.let(act) ?: false
}

/**
 * The actions left to the window by whatever has the keyboard, which sees them first: Escape (a field leaves what it is
 * doing first), and undo and redo of the browser's changes to the disk, except in a text field, whose own typing they
 * undo.
 */
private fun afterwards(
	key: KeyEvent,
	bindings: Bindings,
	act: (Action) -> Boolean,
	open: (OpenPlace) -> Boolean,
): Boolean {
	if (key.type != KeyEventType.KeyDown)
		return false

	val chord = Chord.of(key) ?: return false

	return bindings.leftover(chord)?.let(act) ?: bindings.opened(chord)?.let(open) ?: false
}

/**
 * What a window's action does in [state]: the event it is, or the keyboard taken where it goes. False for an action
 * that is not a window's (a row's, or a move of the cursor, which the listing does), or that this browser does not do.
 */
private fun windowAction(
	action: Action,
	state: BrowserState,
	stops: Stops,
	onEvent: (BrowserEvent) -> Unit,
): Boolean {
	val exploring = state.choosing is Choosing.Exploring

	val event =
		when (action) {
			Action.Back -> BrowserEvent.Back
			Action.Forward -> BrowserEvent.Forward
			Action.Up -> BrowserEvent.Up
			// What a text search found is on no path: where it is, is what it looks for, and that is typed in its field.
			Action.EditAddress ->
				if (state.text != null) {
					stops.search.requestFocus()

					return true
				} else {
					BrowserEvent.EditedAddress
				}
			Action.SearchIndex -> BrowserEvent.OpenedSearch
			Action.GoTo -> BrowserEvent.OpenedGoTo
			Action.ToggleThumbnails -> BrowserEvent.ToggledThumbnails
			// Whichever the results shown are not: where no results are shown, there is nothing to pin.
			Action.PinSearch ->
				(state.at as? Location.Results)?.let { BrowserEvent.PinnedSearch(!it.pinned) }
			Action.Refresh -> BrowserEvent.Refreshed
			Action.ToggleHidden -> BrowserEvent.ToggledEveryHidden
			Action.NewFolder -> BrowserEvent.MadeFolder
			Action.NewFile -> BrowserEvent.MadeFile.takeIf { exploring }
			Action.ViewList -> BrowserEvent.Viewed(Layout.List)
			Action.ViewGallery -> BrowserEvent.Viewed(Layout.Gallery)
			Action.ToggleSidebar -> BrowserEvent.ToggledSidebar
			// A row of the sidebar as it is shown, where this window has one and the row is there.
			in Action.SIDEBAR ->
				state.sidebarRows
					.takeIf { state.sidebared }
					?.getOrNull(Action.SIDEBAR.indexOf(action))
					?.let(::openingOf)
			Action.ZoomIn -> BrowserEvent.Zoomed(1)
			Action.ZoomOut -> BrowserEvent.Zoomed(-1)
			Action.ZoomReset -> BrowserEvent.Unzoomed
			Action.OpenTerminal -> BrowserEvent.OpenedTerminal().takeIf { exploring }
			Action.NewWindow ->
				BrowserEvent
					.Requested(
						Request.NewWindow(state.folder ?: state.home),
					).takeIf { exploring }
			Action.Preferences -> BrowserEvent.Requested(Request.Preferences).takeIf { exploring }
			// Into the folder shown, from wherever in the window the keyboard is but a text field, which pastes into
			// itself and never lets the key come this far.
			Action.Paste -> BrowserEvent.Pasted().takeIf { exploring }
			Action.PasteAsFile -> BrowserEvent.PastedAsFile().takeIf { exploring }
			// Exploring, there is nothing to cancel: Escape lets go of what is chosen. A picker is cancelled.
			Action.Cancel ->
				if (exploring)
					BrowserEvent.ClickedNowhere
				else
					BrowserEvent.Cancelled
			Action.Undo -> BrowserEvent.Undone
			Action.Redo -> BrowserEvent.Redone
			// An explorer's window ends as a picker does, and whoever opened it closes it.
			Action.CloseWindow -> BrowserEvent.Cancelled
			// In a folder, what narrows it. Beside what a text search found, what looks in the file shown: opened, or,
			// open already, given the keyboard again. What the search itself looks for has the search's own key.
			Action.SearchFolder -> {
				val text = state.text

				when {
					text == null -> stops.callSearch()
					text.previewed == null -> Unit
					text.find == null -> onEvent(BrowserEvent.PreviewFinding(true))
					else -> stops.find.requestFocus()
				}

				return true
			}
			else -> null
		}

	event?.let(onEvent)

	return event != null
}

/** Enter, on either side of the keyboard. */
private val KeyEvent.isEnter: Boolean get() = key == Key.Enter || key == Key.NumPadEnter

@Composable
private fun Line(color: Color) =
	Box(Modifier.fillMaxWidth().height(1.dp).background(color))

// ---- the toolbar: the way back and up, the path, the search ----------------------------------------------------

/**
 * The toolbar, in groups a little apart: the window's menu; the way back, forward and up; the path, and the search of
 * the folder; and how the listing is filtered and drawn.
 */
@Composable
private fun Toolbar(
	state: BrowserState,
	stops: Stops,
	fit: Fit,
	onEvent: (BrowserEvent) -> Unit,
) {
	// The menus read the state as they open, so that their buttons are not composed again with every change to it.
	val now by rememberUpdatedState(state)
	val steps by rememberUpdatedState(fit.steps)
	val bindings = LocalBindings.current
	val menus = rememberContextMenus<BrowserEvent>()

	/** What [label] does, and the key that does it too, where there is one. */
	fun tip(label: String, action: Action): String =
		bindings.of(action).firstOrNull()?.let { "$label ($it)" } ?: label

	Row(
		Modifier
			.fillMaxWidth()
			.background(LocalPalette.current.window)
			.padding(horizontal = Space.s, vertical = Space.s),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.xs),
	) {
		// The window's own menu first, where a window's menu is on every desktop.
		if (state.choosing is Choosing.Exploring) {
			MenuButton(Glyph.Menu, "Menu", {
				appMenuOf(now, bindings)
			}, onEvent, Modifier.testTag("menu-button"))
		}
		// Then what closes the sidebar under it and opens it again: not where there is none. Its own menu pins it.
		if (state.sidebared) {
			val open = state.sidebarOpen
			// Held alone, and not the state it is read from: the button is not composed again with every change to that.
			val pinned = state.sidebarPinned

			// Its menu is heard around the button and not on it: what hears one is never the same twice to Compose,
			// and the button would be composed again with every change to the window.
			Box(Modifier.contextMenu(menus) { sidebarMenuOf(now) }) {
				ToolButton(
					Glyph.Sidebar,
					tip(if (open) "Hide sidebar" else "Show sidebar", Action.ToggleSidebar),
					enabled = true,
					Modifier.testTag("toggle-sidebar").semantics { selected = pinned },
					selected = pinned,
				) {
					onEvent(BrowserEvent.ToggledSidebar)
				}
			}
		}
		if (fit.steps) {
			Spacer(Modifier.width(Space.xs))
			ToolButton(
				Glyph.Back,
				tip("Back", Action.Back),
				state.canGoBack,
				Modifier.testTag("back"),
			) {
				onEvent(BrowserEvent.Back)
			}
			ToolButton(
				Glyph.Forward,
				tip("Forward", Action.Forward),
				state.canGoForward,
				Modifier.testTag("forward"),
			) {
				onEvent(BrowserEvent.Forward)
			}
			ToolButton(
				Glyph.Up,
				tip("Parent folder", Action.Up),
				state.canGoUp,
				Modifier.testTag("up"),
			) {
				onEvent(BrowserEvent.Up)
			}
		}
		Spacer(Modifier.width(Space.s))
		AddressBar(state, stops, Modifier.weight(1f), onEvent)
		// What a text search found has its own field, over what it found: there is no folder to narrow.
		if (state.text == null)
			FolderSearch(state.arrangement.query, state.placeName, stops, fit, onEvent)
		Spacer(Modifier.width(Space.s))
		// The Recents page's own, and no other listing's: how its most relevant folders are found. Every window's,
		// and kept.
		if (state.at == Location.Recents)
			RelevanceButton(
				state.recentsView.relevance,
			) { onEvent(BrowserEvent.RelevanceTuned(it)) }
		if (fit.actions)
			ViewButtons(state, now = { now }, onEvent)
		else
			MenuButton(
				Glyph.More,
				if (fit.steps)
					"View options"
				else
					"Go and view options",
				{ viewMenuOf(now, steps = !steps) },
				onEvent,
				Modifier.testTag("view-options"),
				selected = state.entryFilters.kinds.isNotEmpty(),
				enabled = !fit.steps || state.listsFiles || state.at == Location.Recents,
			)
	}
	ContextMenuHost(menus, onEvent)
}

/**
 * The buttons at the end of the toolbar, where the window has room for them: on the Recents page, whether its
 * sections are tabs or groups; whether files are shown by pictures of themselves; the filters; and a list or a
 * gallery. A window without the room has them under one button, in a menu ([viewMenuOf]).
 */
@Composable
private fun ViewButtons(
	state: BrowserState,
	now: () -> BrowserState,
	onEvent: (BrowserEvent) -> Unit,
) {
	if (state.at == Location.Recents) {
		val tabbed = state.recentsView.tabbed

		ToolButton(
			if (tabbed)
				Glyph.Tabs
			else
				Glyph.Groups,
			"Sections as tabs",
			enabled = true,
			modifier = Modifier.testTag("recent-tabbed").semantics { selected = tabbed },
		) { onEvent(BrowserEvent.RecentsTabbed(!tabbed)) }
	}

	// Every window's, and kept: so it is here in a list too, where no picture is drawn to be seen going. Said to be
	// on by what is held of it alone, not the state it is read from, so that the button is not composed again with
	// every change to that.
	val thumbnails = state.thumbnails

	ToolButton(
		if (thumbnails)
			Glyph.Pictures
		else
			Glyph.PicturesOff,
		"Thumbnails",
		enabled = state.listsFiles,
		modifier = Modifier.testTag("thumbnails").semantics { selected = thumbnails },
	) { onEvent(BrowserEvent.ToggledThumbnails) }
	MenuButton(
		Glyph.Filter,
		"Filters",
		{ filterMenuOf(now()) },
		onEvent,
		Modifier.testTag("filters"),
		selected = state.entryFilters.kinds.isNotEmpty(),
		// The System page lists no files to filter, or to show as a list or a gallery; nor does a text search.
		enabled = state.listsFiles,
	)
	Segmented(
		Layout.entries.toPersistentList(),
		state.layout,
		{ it.name },
		tag = "layout",
		enabled = state.listsFiles,
		focusable = false,
		glyph = {
			when (it) {
				Layout.List -> Glyph.ViewList
				Layout.Gallery -> Glyph.ViewGrid
			}
		},
	) { onEvent(BrowserEvent.Viewed(it)) }
}

/**
 * The field that narrows the folder shown to the names that have what is typed ([query]), as wide as the window
 * leaves it ([Fit.search]). Where the window leaves it nothing it is put away, a button in its place, until it is
 * called for (its key, or the button): then it is
 * there for as long as it has the keyboard. With something typed it stays, whatever has the keyboard, since what
 * is typed is why the listing is short: as wide as what is typed while the keyboard is elsewhere, and cut short
 * where that is long.
 */
@Composable
private fun RowScope.FolderSearch(
	query: String,
	place: String,
	stops: Stops,
	fit: Fit,
	onEvent: (BrowserEvent) -> Unit,
) {
	val type = LocalType.current
	val tight = fit.search == null
	var focused by remember { mutableStateOf(false) }
	// Called for, and not yet left: what keeps it there between its key and the keyboard reaching it.
	var called by remember { mutableStateOf(false) }
	val shown = !tight || called || focused || query.isNotBlank()
	val calls = stops.searchCalls
	val measurer = rememberTextMeasurer()
	val density = LocalDensity.current

	// Each call gives it the keyboard: once it is there to take it, where it had been put away.
	LaunchedEffect(calls) {
		if (calls > 0) {
			if (!shown) {
				called = true
				withFrameNanos { }
			}
			stops.search.requestFocus()
		}
	}

	Spacer(Modifier.width(Space.s))
	if (!shown) {
		ToolButton(
			Glyph.Search,
			"Search $place",
			enabled = true,
			Modifier.testTag("search-call"),
		) { stops.callSearch() }

		return
	}

	val width =
		when {
			fit.search != null -> fit.search
			focused || query.isBlank() -> SEARCH_CALLED
			// As wide as what is typed, with the glyph before it and the cross after: within what the bar can spare.
			else ->
				remember(query, type.body, density) {
					with(density) {
						measurer
							.measure(query, type.body, maxLines = 1)
							.size.width
							.toDp()
					}
				}.plus(SEARCH_AROUND).coerceIn(SEARCH_LEAST, SEARCH_RESTING)
		}

	Field(
		query,
		{ onEvent(BrowserEvent.Searched(it)) },
		Modifier
			.width(width)
			.onFocusChanged {
				focused = it.hasFocus
				if (!it.hasFocus)
					called = false
			}.testTag("search"),
		hint = "Search $place",
		leading = Glyph.Search,
		focus = stops.search,
		onKey = { searchKey(it, stops) },
		// Emptied, it has the keyboard: whoever empties it is about to type what to look for next.
		onClear = {
			onEvent(BrowserEvent.Searched(""))
			stops.search.requestFocus()
		},
	)
}

/**
 * How wide the field that narrows the folder is: at most, in a window with all the room it wants, and at least,
 * just before it is put away ([Fit] says how wide between); put away and called for; and, put away with something
 * typed, at most, around what is typed ([SEARCH_AROUND]: its glyph and its cross).
 */
private val SEARCH_WIDE = 260.dp
private val SEARCH_LEAST = 84.dp
private val SEARCH_CALLED = 150.dp
private val SEARCH_RESTING = 150.dp
private val SEARCH_AROUND = 84.dp

/**
 * Escape takes the keyboard back to the listing, as Enter and Down do, and leaves what is typed as it is, and the
 * listing narrowed by it: it empties nothing and cancels nothing from here. The field's cross empties it.
 */
private fun searchKey(key: KeyEvent, stops: Stops): Boolean =
	when {
		key.type != KeyEventType.KeyDown -> false
		key.key == Key.Escape || key.isEnter || key.key == Key.DirectionDown ->
			true.also { stops.listing.requestFocus() }
		else -> false
	}

/** The path to the folder shown: steps to click, or, after Ctrl+L or a click beside them, a path to type. */
@Composable
private fun AddressBar(
	state: BrowserState,
	stops: Stops,
	modifier: Modifier,
	onEvent: (BrowserEvent) -> Unit,
) {
	// Set when Enter goes to the path typed, so that the keyboard follows to the listing when the folder arrives.
	var going by remember { mutableStateOf(false) }

	LaunchedEffect(state.at) {
		if (going) {
			going = false
			stops.listing.requestFocus()
		}
	}

	when (val address = state.address) {
		Address.Crumbs ->
			when (val at = state.at) {
				is Location.Folder -> Crumbs(state.crumbs.toPersistentList(), modifier, onEvent)
				is Location.Results ->
					when (val found = at.found) {
						null -> ResultsBar(at, modifier, onEvent)
						else -> FoundBar(found, modifier)
					}
				is Location.Place -> PlaceBar(at, modifier, onEvent)
				Location.Trash -> TrashBar(modifier)
				is Location.System -> SystemBar(modifier)
				is Location.Text -> TextBar(at, modifier)
				Location.Recents -> RecentsBar(state, modifier, onEvent)
			}
		is Address.Editing -> {
			Field(
				address.text,
				{ onEvent(BrowserEvent.AddressTyped(it)) },
				modifier.testTag("address"),
				focus = stops.address,
				onLeave = { onEvent(BrowserEvent.LeftAddress) },
				onKey = {
					when {
						it.type != KeyEventType.KeyDown -> false
						it.isEnter ->
							true.also {
								going = true
								onEvent(BrowserEvent.Went)
							}
						// Escape leaves the path as it was, and the keyboard goes back to the listing.
						it.key == Key.Escape ->
							true.also {
								stops.listing.requestFocus()
								onEvent(BrowserEvent.LeftAddress)
							}
						else -> false
					}
				},
			)
			LaunchedEffect(Unit) { stops.address.requestFocus() }
		}
	}
}

/**
 * What the path's bar shows, in a field's look: its [glyph], then [content]. Clicked where nothing in it takes the click,
 * it does [onClick] (a path to type, a search to open again), where there is one.
 */
@Composable
private fun Bar(
	glyph: Glyph,
	modifier: Modifier,
	clickLabel: String? = null,
	onClick: (() -> Unit)? = null,
	content: @Composable RowScope.() -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()
	val shape = RoundedCornerShape(Radius.medium)

	Row(
		modifier
			.ring(felt.ringed, palette.focus)
			.height(type.control)
			.background(
				if (felt.hovered &&
					onClick != null
				)
					palette.hover
				else
					palette.field,
				shape,
			).border(
				1.dp,
				if (felt.hovered &&
					onClick != null
				)
					palette.fieldEdgeHover
				else
					palette.fieldEdge,
				shape,
			).then(
				onClick?.let {
					Modifier.clickable(
						source,
						indication = null,
						onClickLabel = clickLabel,
						onClick = it,
					)
				} ?: Modifier,
			).padding(start = Space.m, end = Space.s),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.s),
	) {
		GlyphIcon(glyph, palette.textMuted, type.icon * 0.85f)
		content()
	}
}

/** Steps to click, one after another with a chevron between, the last shown in full where the bar is too short. */
@Composable
private fun RowScope.Steps(
	count: Int,
	step: @Composable (index: Int, last: Boolean) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val scroll = rememberScrollState()

	// A path too long for the bar shows its end, where the folder shown is.
	LaunchedEffect(count) {
		snapshotFlow { scroll.maxValue }.collect { scroll.scrollTo(it) }
	}

	Row(
		Modifier.weight(1f, fill = false).horizontalScroll(scroll),
		verticalAlignment = Alignment.CenterVertically,
	) {
		for (index in 0 until count) {
			val last = index == count - 1

			step(index, last)
			if (!last)
				GlyphIcon(Glyph.Chevron, palette.textFaint, type.icon * 0.6f)
		}
	}
}

@Composable
private fun Crumbs(
	crumbs: PersistentList<Crumb>,
	modifier: Modifier,
	onEvent: (BrowserEvent) -> Unit,
) {
	Bar(Glyph.Folder, modifier.testTag("crumbs"), "Edit location", {
		onEvent(BrowserEvent.EditedAddress)
	}) {
		Steps(crumbs.size) { index, last ->
			val crumb = crumbs[index]

			CrumbStep(
				crumb,
				last,
				Modifier.folderDrop(
					crumb.path,
					{ onEvent(BrowserEvent.Opened(crumb.path)) }.takeIf { !last },
					onEvent,
				),
			) { onEvent(BrowserEvent.Opened(crumb.path)) }
		}
	}
}

/**
 * In place of the path, what a search's results are: the words searched for (after those of each pinned search they
 * were searched for within), which open the search's window again (with them in it) when clicked, as the path's bar
 * opens a path to type. "Search results", right-clicked, pins them or lets them go ([resultsMenuOf]); pinned, it shows
 * a pin.
 */
@Composable
private fun ResultsBar(
	results: Location.Results,
	modifier: Modifier,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val menus = rememberContextMenus<BrowserEvent>()
	val bindings = LocalBindings.current

	Bar(Glyph.Search, modifier.testTag("results"), "Edit search", {
		onEvent(BrowserEvent.EditedSearch(results.finding.text))
	}) {
		Row(
			Modifier.testTag("results-crumb").contextMenu(menus) {
				resultsMenuOf(results, bindings)
			},
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(Space.xs),
		) {
			Text("Search results", style = type.strong, maxLines = 1)
			if (results.pinned)
				Tip(PINNED_SEARCH, Modifier.testTag("results-pinned")) {
					GlyphIcon(Glyph.Pin, palette.accentText, type.icon * 0.9f)
				}
		}
		Text(
			results.searches.joinToString(" › ") { "“$it”" },
			style = type.muted,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.weight(1f, fill = false),
		)
	}

	ContextMenuHost(menus, onEvent)
}

/** In place of the path, that the window shows the trash: every trash's entries, which are on no one path. */
@Composable
private fun TrashBar(modifier: Modifier) {
	Bar(Glyph.Trash, modifier.testTag("trash-bar")) {
		Text("Trash", style = LocalType.current.strong, maxLines = 1)
	}
}

/** In place of the path, that the window shows the System page: the machine's drives, on no one path. */
@Composable
private fun SystemBar(modifier: Modifier) {
	Bar(Glyph.System, modifier.testTag("system-bar")) {
		Text("System", style = LocalType.current.strong, maxLines = 1)
	}
}

/** In place of the path, that the window shows the files a text search found, and what that search looked for. */
@Composable
private fun FoundBar(found: String, modifier: Modifier) {
	val type = LocalType.current

	Bar(Glyph.Search, modifier.testTag("found-bar")) {
		Text("Files found", style = type.strong, maxLines = 1, softWrap = false)
		Text(found, style = type.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
	}
}

/** In place of the path, which text search the window shows what it found by, and where it looked. */
@Composable
private fun TextBar(text: Location.Text, modifier: Modifier) {
	val type = LocalType.current

	Bar(Glyph.Search, modifier.testTag("text-bar")) {
		Text(
			text.search.label.removeSuffix("…"),
			style = type.strong,
			maxLines = 1,
			softWrap = false,
		)
		Text(
			"in ${text.scope.said}",
			style = type.muted,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
	}
}

/** In place of the path, that the window shows the Recents page: files and folders of many places, on no one path. */
@Composable
private fun RecentsBar(
	state: BrowserState,
	modifier: Modifier,
	onEvent: (BrowserEvent) -> Unit,
) {
	Bar(Glyph.Recents, modifier.testTag("recents-bar")) {
		Text("Recents", style = LocalType.current.strong, maxLines = 1)
		// An explorer's page says, at its far end, that things are hidden from it, and shows them where asked: a
		// picker is another application's window, and is not where what is hidden is gone through.
		if (state.recentsHides) {
			Spacer(Modifier.weight(1f))
			Chip(
				if (state.recentsShowHidden)
					"Hide hidden"
				else
					"Show hidden",
				Modifier.testTag("recent-hidden"),
			) { onEvent(BrowserEvent.RecentHiddenShown(!state.recentsShowHidden)) }
		}
	}
}

/**
 * In place of the path, where in a place the window is: what the place is called, then each folder of it gone into, as
 * steps to click, as a path's are.
 */
@Composable
private fun PlaceBar(
	place: Location.Place,
	modifier: Modifier,
	onEvent: (BrowserEvent) -> Unit,
) {
	val steps = listOf(place.placed.title) + place.within

	Bar(Glyph.Folder, modifier.testTag("place")) {
		Steps(steps.size) { index, last ->
			// The steps are only names here: the path each stands for is the place's own, and not one on disk.
			CrumbStep(Crumb(steps[index], Path.of("/")), last, Modifier) {
				onEvent(BrowserEvent.WentWithin(place.within.take(index).toPersistentList()))
			}
		}
	}
}

@Composable
private fun CrumbStep(
	crumb: Crumb,
	last: Boolean,
	modifier: Modifier,
	onClick: () -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()

	Text(
		crumb.label,
		style =
			if (last)
				type.strong
			else
				type.body.copy(color = palette.textMuted),
		maxLines = 1,
		modifier =
			modifier
				.background(
					if (felt.hovered)
						palette.pressed
					else
						Color.Transparent,
					RoundedCornerShape(Radius.small),
				).focusProperties { canFocus = false }
				.clickable(source, indication = null, onClick = onClick)
				.testTag("crumb:${crumb.label}")
				.padding(horizontal = Space.xs + Space.xxs, vertical = Space.xxs),
	)
}

// ---- the sidebar: the places --------------------------------------------------------------------------------

/**
 * The places, as one stop of the keyboard: the arrows move through them, Enter opens one. Which place the arrows are
 * on is the sidebar's own, as a list's highlighted entry is on any desktop: it starts at the place shown. Quick access
 * is drawn as large as the user set it, and a button beside its heading opens the window that arranges it.
 */
@Composable
private fun SidebarPane(
	state: BrowserState,
	stops: Stops,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val sidebar = state.sidebar

	val groups = state.sidebarGroups
	// What the arrows move through, and what the keys that open a row count: what is shown, a group folded away
	// having nothing shown but its heading.
	val items = groups.flatMap { it.shown }
	val menus = rememberContextMenus<BrowserEvent>()
	val bindings = LocalBindings.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()
	// The window as it is when a place's menu opens: read then, so that a place is drawn again only for what is
	// shown of it.
	val now by rememberUpdatedState(state)

	/** Whether [item] is what the window shows. */
	fun isShown(item: SidebarItem): Boolean =
		when (item) {
			SidebarItem.Trash -> state.inTrash
			SidebarItem.System -> state.system != null
			SidebarItem.Recents -> state.at == Location.Recents
			else -> item.path == state.folder
		}

	var at by remember(sidebar) {
		mutableIntStateOf(items.indexOfFirst(::isShown).coerceAtLeast(0))
	}

	fun key(key: KeyEvent): Boolean {
		if (key.type != KeyEventType.KeyDown || items.isEmpty())
			return false

		val chord = Chord.of(key) ?: return false

		// The listing's moves and its Open, as the user has bound them, move through the places and open one.
		when (bindings.movement(chord) ?: bindings.listing(chord)) {
			Action.MoveUp, Action.PageUp -> at = (at - 1).coerceAtLeast(0)
			Action.MoveDown, Action.PageDown -> at = (at + 1).coerceAtMost(items.lastIndex)
			Action.First -> at = 0
			Action.Last -> at = items.lastIndex
			Action.Open, Action.Toggle -> onEvent(openingOf(items[at]))
			else -> return false
		}

		return true
	}

	Scaled(LocalSidebarScale.current) {
		ScrollArea(
			Modifier
				.width(Dims.sidebar)
				.fillMaxHeight()
				.background(palette.pane)
				.focusRequester(stops.places)
				.onKeyEvent(::key)
				.focusable(interactionSource = source)
				.testTag("places"),
			padding = PaddingValues(start = Space.s, top = Space.xs, bottom = Space.s),
		) {
			for (group in groups) {
				val drives = group.fold is Fold.Filesystems

				GroupHeading(
					group,
					menus,
					// The file systems' heading has a menu of its own: what is listed, and in what order.
					({ _: Set<Held> -> drivesMenu(now) }).takeIf { drives },
					onEvent,
				)

				@Composable
				fun Place(item: SidebarItem, modifier: Modifier) {
					val index = items.indexOf(item)

					PlaceRow(
						item,
						modifier,
						faint = sidebar.hides(item),
						// The key that opens it, as a menu says its key beside it: its own, where it has one; else, of
						// the first rows, the one that opens a row where it is.
						(
							bindings.opening(item)
								?: Action.SIDEBAR
									.getOrNull(index)
									?.let(bindings::of)
									?.firstOrNull()
						)?.toString(),
						current = isShown(item),
						keyed = felt.ringed && index == at,
						opensOnDrop = item.path != state.folder,
						menus = menus,
						menuOf = { held ->
							contextMenuOf(now, Target.Sidebar(item), bindings, held = held)
						},
						onEvent = onEvent,
					) {
						// A place clicked takes the keyboard to the places, as a list clicked does on any desktop.
						at = index
						stops.places.requestFocus()
						onEvent(openingOf(item))
					}
				}

				// The file systems are dragged into the order the user wants them in, among themselves alone.
				if (drives)
					ReorderableColumn(
						group.shown.toPersistentList(),
						key = { "${it.sorted?.id}@${it.path ?: it.label}" },
						moving = Moving.One,
						// A row is clicked to open it: pressed and moved, it is dragged all the same.
						pressed = true,
						onMove = { move ->
							val shown = group.shown
							val one = shown[move.from.single()]

							one.sorted?.let { sorted ->
								onEvent(
									BrowserEvent.DriveMoved(sorted.id, (shown - one).getOrNull(move.to)?.sorted?.id),
								)
							}
						},
					) { item, grip -> Place(item, grip.entry) }
				else
					for (item in group.shown)
						Place(item, Modifier)
			}
			ContextMenuHost(menus, onEvent)
		}
	}
}

/**
 * A group's heading: clicked, the group folds away, its heading alone shown, or opens again; whose it is, where the
 * heading does not say, said when the pointer rests on it. Quick access's first group has the button that opens the
 * window arranging it.
 */
@Composable
private fun GroupHeading(
	group: Sidebar.Group,
	menus: ContextMenus<BrowserEvent>,
	menuOf: ((Set<Held>) -> Menu<BrowserEvent>?)?,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()

	Row(
		Modifier.fillMaxWidth().padding(top = Space.m, bottom = Space.xs),
		verticalAlignment = Alignment.CenterVertically,
	) {
		@Composable
		fun Heading() =
			Row(
				Modifier
					.clip(RoundedCornerShape(Radius.medium))
					.then(menuOf?.let { Modifier.contextMenu(menus, menu = it) } ?: Modifier)
					.focusProperties { canFocus = false }
					.clickable(source, indication = null) {
						onEvent(BrowserEvent.Folded(group.fold, !group.folded))
					}.testTag("group:${group.heading}")
					.padding(start = Space.s, end = Space.xs, top = Space.xxs, bottom = Space.xxs),
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(Space.xs),
			) {
				Text(
					group.heading,
					style =
						type.heading.copy(
							color =
								if (felt.hovered)
									palette.text
								else
									type.heading.color,
						),
					maxLines = 1,
					overflow = TextOverflow.Ellipsis,
					modifier = Modifier.weight(1f, fill = false),
				)
				GlyphIcon(
					if (group.folded)
						Glyph.Chevron
					else
						Glyph.ChevronDown,
					if (felt.hovered)
						palette.textMuted
					else
						palette.textFaint,
					type.icon * 0.6f,
				)
			}

		Box(Modifier.weight(1f)) {
			group.tip?.let { Tip(it) { Heading() } } ?: Heading()
		}
		if (group.arranged)
			ToolButton(
				Glyph.Settings,
				"Edit quick access",
				enabled = true,
				Modifier.testTag("arrange-quick-access"),
				size = type.line + Space.xs,
				icon = type.icon * 0.8f,
			) { onEvent(BrowserEvent.ArrangingQuickAccess(true)) }
	}
}

@Composable
private fun PlaceRow(
	item: SidebarItem,
	modifier: Modifier,
	/** Whether it is drawn as what is not usually there: a file system left out, in a window that lists them all. */
	faint: Boolean,
	keys: String?,
	current: Boolean,
	keyed: Boolean,
	opensOnDrop: Boolean,
	menus: ContextMenus<BrowserEvent>,
	menuOf: (Set<Held>) -> Menu<BrowserEvent>?,
	onEvent: (BrowserEvent) -> Unit,
	onOpen: () -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()
	val background =
		when {
			current -> palette.chosen
			felt.pressed -> palette.pressed
			felt.hovered -> palette.hover
			else -> Color.Transparent
		}

	val path = item.path

	Row(
		modifier
			// A place on disk takes what is dropped on it, and opens, held there, where it is not the folder shown.
			.then(
				path?.let {
					Modifier.folderDrop(
						it,
						{
							onEvent(BrowserEvent.Opened(it))
						}.takeIf { opensOnDrop },
						onEvent,
					)
				} ?: Modifier,
			).contextMenu(menus, menu = menuOf)
			.fillMaxWidth()
			.height(type.row)
			.ring(keyed, palette.focus, outset = 0.dp, width = 1.5.dp)
			.background(background, RoundedCornerShape(Radius.medium))
			.focusProperties { canFocus = false }
			.clickable(source, indication = null, onClick = onOpen)
			.testTag("place:${item.label}")
			.padding(horizontal = Space.s),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.s + Space.xxs),
	) {
		GlyphIcon(
			glyphOf(item),
			if (current)
				palette.accentText
			else
				palette.textMuted,
			type.icon,
		)
		Text(
			item.label,
			// What is not mounted is somewhere to go only once it is, and is drawn so.
			style =
				when {
					current -> type.strong
					item is SidebarItem.Unmounted -> type.body.copy(color = palette.textMuted)
					faint -> type.body.copy(color = palette.textFaint)
					else -> type.body
				},
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.weight(1f),
		)
		keys?.let {
			Text(
				it,
				style = type.muted.copy(color = palette.textFaint),
				maxLines = 1,
				modifier = Modifier.testTag("place-keys:${item.label}"),
			)
		}
		// While something is being done to a drive its row says so; taking it away is in its menu.
		item.known?.takeIf { it.doing != null }?.let {
			Box(Modifier.testTag("drive-busy:${item.label}")) {
				Spinner(palette.textMuted, type.icon * 0.8f, 2.dp)
			}
		}
	}
}

/** What going to [item], something the sidebar shows, is: one of prism's pages, or a folder. */
internal fun openingOf(item: SidebarItem): BrowserEvent =
	when (item) {
		SidebarItem.Trash -> BrowserEvent.OpenedTrash
		SidebarItem.System -> BrowserEvent.OpenedSystem
		SidebarItem.Recents -> BrowserEvent.OpenedRecents
		is SidebarItem.Own -> BrowserEvent.Opened(item.path)
		is SidebarItem.Pinned -> BrowserEvent.Opened(item.path)
		is SidebarItem.Drive -> BrowserEvent.Opened(item.path)
		// Nowhere to go yet: mounted first, and gone to once it is; or unlocked, or formatted, by the window that asks.
		is SidebarItem.Unmounted ->
			when (item.volume.state) {
				Volume.State.Locked -> BrowserEvent.AskingDrive(Driving(item.volume, Offer.Unlock))
				Volume.State.Blank -> BrowserEvent.AskingDrive(Driving(item.volume, Offer.Format))
				// (A device with nowhere to go is not the sidebar's; asked for all the same, why not is said.)
				Volume.State.Unmounted, is Volume.State.Mounted, is Volume.State.Foreign ->
					BrowserEvent.Drive(DriveAct.Mount(item.volume.key), open = true)
			}
	}

/** The icon of what the sidebar shows. */
internal fun glyphOf(item: SidebarItem): Glyph =
	when (item) {
		SidebarItem.Trash -> Glyph.Trash
		SidebarItem.System -> Glyph.System
		SidebarItem.Recents -> Glyph.Recents
		is SidebarItem.Own -> glyphOf(item.place.kind)
		is SidebarItem.Pinned -> glyphOf(item.place.kind)
		is SidebarItem.Drive -> item.volume?.kind?.let(::glyphOf) ?: glyphOf(item.place.kind)
		is SidebarItem.Unmounted -> glyphOf(item.volume.kind)
	}

/** The icon of a drive the sidebar shows, as the System page draws its kind: what is plugged in, a share, a drive. */
internal fun glyphOf(kind: Volume.Kind): Glyph =
	when (kind) {
		Volume.Kind.Removable -> Glyph.Removable
		Volume.Kind.Network -> Glyph.Network
		Volume.Kind.System, Volume.Kind.Internal -> Glyph.Drive
	}

/** The icon of one of prism's own places. */
internal fun glyphOf(builtin: Builtin): Glyph =
	when (builtin) {
		Builtin.Home -> Glyph.Home
		Builtin.Desktop -> Glyph.Desktop
		Builtin.Documents -> Glyph.Documents
		Builtin.Downloads -> Glyph.Downloads
		Builtin.Pictures -> Glyph.Pictures
		Builtin.Music -> Glyph.Music
		Builtin.Videos -> Glyph.Videos
		Builtin.Trash -> Glyph.Trash
		Builtin.System -> Glyph.System
		Builtin.Recents -> Glyph.Recents
	}

private fun glyphOf(kind: Place.Kind): Glyph =
	when (kind) {
		Place.Kind.Home -> Glyph.Home
		Place.Kind.Desktop -> Glyph.Desktop
		Place.Kind.Documents -> Glyph.Documents
		Place.Kind.Downloads -> Glyph.Downloads
		Place.Kind.Pictures -> Glyph.Pictures
		Place.Kind.Music -> Glyph.Music
		Place.Kind.Videos -> Glyph.Videos
		Place.Kind.Drive -> Glyph.Drive
		Place.Kind.Folder -> Glyph.Folder
	}

// ---- the listing: the folder's entries in columns ------------------------------------------------------------

/**
 * The listing, as one stop of the keyboard: what it shows is [BrowserState.rows], as rows in columns or as tiles in a
 * gallery, with the cursor's row ringed while the keyboard is here, and kept in sight as it moves. Each folder starts
 * at its top. In a gallery, Left and Right move along a line of tiles, and Up and Down from one line to the next.
 *
 * Ctrl and the mouse's wheel draw it larger or smaller. The right button opens a menu: of a row, over a row (of every
 * row chosen, if it is one of them; otherwise it is chosen first, alone), and of the folder over the rest; Shift+F10
 * or the menu key opens the same from the keyboard, at the cursor's row.
 */
@Composable
private fun ListingPane(
	state: BrowserState,
	stops: Stops,
	modifier: Modifier,
	act: (Action) -> Boolean,
	onEvent: (BrowserEvent) -> Unit,
) {
	val bindings = LocalBindings.current
	val palette = LocalPalette.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()
	// How far it is scrolled is the listing's, which results pinned are still.
	val list = remember(state.at.listed) { LazyListState() }
	val grid = remember(state.at.listed) { LazyGridState() }
	val menus = rememberContextMenus<BrowserEvent>()
	// The state as it is now, for a menu opened from the keyboard, which is asked for again while it is open.
	val now by rememberUpdatedState(state)
	val area = remember { InWindow() }
	val rows = state.rows
	val cursor = state.cursor?.at
	val cursorAt = cursor?.let(rows::indexOf)
	val query = state.arrangement.query
	// The Recents page, where that is what is shown: its rows under their sections' headings, or a tab's alone.
	val recent = (state.listing as? Listing.Recent)?.page

	// Its sections' headings, each over the row it is drawn before; those of sections collapsed after the last row,
	// past the rows. Or its tabs, where it is shown as tabs, which have no headings.
	val pageShown = (state.listing as? Listing.Recent)?.shown(state.arrangement)
	val headings = pageShown?.over.orEmpty()
	val tabs = pageShown?.grouping as? RecentPage.Grouping.Tabs
	// What it says of each row: its section, when, and whether that is long before the rest.
	val marks = pageShown?.marks.orEmpty()
	// Its rows that are hidden from it, and shown all the same: drawn faint.
	val dimmed = pageShown?.dimmed.orEmpty()

	val paged = state.at == Location.Recents
	val gallery = state.layout == Layout.Gallery
	// Where the gallery lays out the rows: a place each, or, under the Recents page's headings, a place each after
	// the places of the headings over them.
	val places =
		remember(rows, headings) {
			if (headings.isEmpty())
				GalleryPlaces.Plain(rows.size)
			else
				GalleryPlaces.Headed(headings, rows.size)
		}
	// The rows as large as the listing's type makes them, and Ctrl and the wheel zooming from there.
	val zoom = state.scale
	val rowHeight = rowHeightOf(LocalRows.current, LocalType.current) * zoom
	val chosen = state.choosing.rows
	val renaming = state.renaming
	val clip = state.clip
	// Whether the last key pressed was dealt with as it was pressed: what it then types, told of apart from the
	// press by prism's own window, is no letter of a row's name.
	var spent by remember { mutableStateOf(false) }
	// How long a pause ends the letters typed to go to a row by its name: the user's.
	val pause = LocalJumpPause.current
	var pressed by remember { mutableStateOf<Pressed?>(null) }
	// A row of several chosen, pressed with no key held: they all stay chosen until the press ends without a drag, as
	// it would drag them all, and it alone is chosen then.
	var deferred by remember { mutableStateOf<RowId?>(null) }
	val hint = LocalDropHint.current
	val exploring = state.choosing is Choosing.Exploring
	val saving = state.choosing is Choosing.SaveAs
	val world = LocalWorld.current
	val columns = state.columns.shown
	// Each part of a date as wide as its widest, and a character of the rows' text, at the size the rows are drawn.
	val dates = rememberDateWidths(LocalDateFormat.current, LocalType.current.muted) * zoom
	val character = rememberCharacterWidth(LocalType.current.body) * zoom
	// The space before a row's name: its icon, and the room after it.
	val beforeName =
		(rowIconOf(LocalRows.current, LocalType.current) + Space.s + Space.xxs) * zoom
	// How far across the rows are scrolled, where they are wider than the listing.
	val across = remember(state.at.listed) { ScrollState(0) }

	/** What the user's action bound to a chord, or done by a double click, is done to: the rows, or the folder shown. */
	fun subjectOf(rows: List<Row>): Subject =
		state.subjectOf(
			if (rows.isEmpty())
				Target.Folder
			else
				Target.Rows(rows.toPersistentList()),
		)

	/** [row] opened by a double click: by the user's action for that, where one is offered for it; or as ever. */
	fun activate(row: RowId) {
		val subject = rows[row]?.let { subjectOf(listOf(it)) }
		val own =
			subject
				?.takeIf { exploring }
				?.let { state.actions.offered(it, world).firstOrNull { action -> action.default } }

		onEvent(
			if (own != null)
				BrowserEvent.Did(own, subject)
			else
				BrowserEvent.Activated(row),
		)
	}

	/** A section of the Recents page collapsed, or opened, by its heading: the keyboard is the listing's after. */
	fun fold(section: RecentSection) {
		stops.listing.requestFocus()
		onEvent(BrowserEvent.RecentSectionToggled(section))
	}

	// Gone elsewhere, nothing dragged here is over anything of it any more.
	LaunchedEffect(state.at.listed) { hint.clear() }

	LaunchedEffect(cursorAt, state.layout) {
		cursorAt?.let {
			if (gallery)
				grid.reveal(places.placeOf(it))
			else
				list.reveal(it)
		}
	}

	// A search's results are read on disk as they come into sight: which rows are in sight is said as it changes.
	val found = state.listing is Listing.Found
	val latest by rememberUpdatedState(onEvent)

	LaunchedEffect(found, list, grid, gallery) {
		if (found)
			snapshotFlow {
				val shown =
					if (gallery)
						grid.layoutInfo.visibleItemsInfo.map { it.index }
					else
						list.layoutInfo.visibleItemsInfo.map { it.index }

				shown.minOrNull()?.let { it to shown.max() }
			}.filterNotNull()
				.distinctUntilChanged()
				.collect { (first, last) -> latest(BrowserEvent.Scrolled(first, last)) }
	}

	// A second plain press of the row pressed last, soon enough, is a double click; a third starts again.
	fun press(row: RowId, press: Press) {
		stops.listing.requestFocus()

		if (pressed?.doubledBy(row, press) == true) {
			pressed = null
			deferred = null
			activate(row)
		} else {
			pressed = Pressed(row, press)
			deferred = row.takeIf { press.click == Click.Only && it in chosen && chosen.size > 1 }
			if (deferred == null)
				onEvent(BrowserEvent.Clicked(row, press.click))
		}
	}

	/** A press of [row] ended without a drag: the row it chose alone, if its choosing waited for that. */
	fun release(row: RowId) {
		if (deferred == row)
			onEvent(BrowserEvent.Clicked(row, Click.Only))
		deferred = null
	}

	/**
	 * The rows dragging [row] drags: every row chosen, where it is one; or it alone. None, where one of them is having
	 * its name typed over: what it is called, and so where it is, is about to change.
	 */
	fun draggedWith(row: Row): List<Row> =
		(
			if (row.id in chosen)
				state.chosenRows
			else
				listOf(row)
		).takeIf { rows -> rows.none { it.id == renaming?.row } }.orEmpty()

	/** What dragging [row] drags, as files: none where any of it is not one on disk. */
	fun dragged(row: Row): List<java.nio.file.Path> =
		draggedWith(row).let { all ->
			all.mapNotNull { it.path }.takeIf { it.size == all.size }.orEmpty()
		}

	/** The rows a key acts on: those chosen, or the cursor's where none is. */
	fun targets(): List<Row> =
		state.chosenRows.ifEmpty {
			listOfNotNull(cursor?.let(rows::get))
		}

	/**
	 * The menu of [row], pressed with the right button with [held] held: of the rows chosen if it is one, of it alone
	 * otherwise.
	 */
	fun menuOf(row: Row, held: Set<Held>): Menu<BrowserEvent> =
		contextMenuOf(
			state,
			Target.Rows(
				(
					if (row.id in chosen)
						state.chosenRows
					else
						listOf(row)
				).toPersistentList(),
			),
			bindings,
			world,
			held,
		)

	/**
	 * What the right button pressed on [row] does besides opening its menu: the keyboard is the listing's, and the
	 * row is chosen alone where it was not among those chosen (after which it is, and its menu is of it still).
	 */
	fun menuOpening(row: Row) {
		stops.listing.requestFocus()

		if (row.id !in chosen)
			onEvent(BrowserEvent.Clicked(row.id, Click.Only))
	}

	fun folderMenu(held: Set<Held>): Menu<BrowserEvent> =
		contextMenuOf(state, Target.Folder, bindings, world, held)

	/** The menu of what is chosen (or of the folder, where nothing is), opened from the keyboard at the cursor's row. */
	fun openMenuByKey() {
		val inside =
			cursorAt
				?.let { at ->
					if (gallery)
						grid.layoutInfo.visibleItemsInfo
							.firstOrNull { it.index == places.placeOf(at) }
							?.let {
								Offset(
									it.offset.x + it.size.width / 2f,
									it.offset.y + it.size.height / 2f,
								)
							}
					else
						list.layoutInfo.visibleItemsInfo
							.firstOrNull { it.index == at }
							?.let { Offset(48f, it.offset + it.size / 2f) }
				} ?: Offset(48f, 24f)

		area.coordinates?.localToWindow(inside)?.let {
			menus.open(IntOffset(it.x.roundToInt(), it.y.roundToInt())) {
				val shown = now.chosenRows

				contextMenuOf(
					now,
					if (shown.isEmpty())
						Target.Folder
					else
						Target.Rows(shown.toPersistentList()),
					bindings,
					world,
				)
			}
		}
	}

	/** What a row's action does, on the rows chosen (or the cursor's); false where there are none to act on. */
	fun rowAction(action: Action): Boolean {
		val exploring = state.choosing is Choosing.Exploring
		// What the browser does itself to rows, it does to files on disk: entries of a place are not its to rename or
		// trash, so their keys are left for an action of the place's.
		val real = targets().all { it.path != null }
		val ids = targets().map { it.id }.takeIf { real }.orEmpty()
		val copied = targets().map { it.id }
		// What is in the trash is deleted for good from it, by either key, once asked.
		val trashed = targets().filter { it.item is Item.InTrash }.map { it.id }

		val event =
			when (action) {
				Action.Open -> BrowserEvent.Accepted
				Action.Toggle -> BrowserEvent.Toggled
				Action.SelectAll -> BrowserEvent.ChoseAll
				Action.Rename -> ids.singleOrNull()?.let { BrowserEvent.StartedRenaming(it) }
				// Delete moves to the trash, at once, where there is one; Shift+Delete deletes for good, once asked.
				Action.Trash ->
					(
						ids.takeIf {
							it.isNotEmpty()
						} ?: trashed.takeIf { it.isNotEmpty() }
					)?.let { BrowserEvent.Trashed(it.toPersistentList()) }
				Action.Erase ->
					(
						ids.takeIf {
							it.isNotEmpty()
						} ?: trashed.takeIf { it.isNotEmpty() }
					)?.let { BrowserEvent.AskedToErase(it.toPersistentList()) }
				Action.CopyPaths ->
					BrowserEvent.CopiedPaths(
						targets()
							.mapNotNull {
								it.path
							}.ifEmpty { listOfNotNull(state.folder) }
							.toPersistentList(),
					)
				Action.CopyFiles ->
					copied
						.takeIf {
							it.isNotEmpty() && exploring && (real || state.carrying(targets()) != null)
						}?.let { BrowserEvent.CopiedFiles(it.toPersistentList()) }
				Action.CutFiles ->
					ids
						.takeIf {
							it.isNotEmpty() && exploring
						}?.let { BrowserEvent.CutFiles(it.toPersistentList()) }
				Action.Paste -> BrowserEvent.Pasted().takeIf { exploring }
				Action.PasteAsFile -> BrowserEvent.PastedAsFile().takeIf { exploring }
				Action.Properties ->
					targets()
						.mapNotNull { it.path }
						.ifEmpty { listOfNotNull(state.folder) }
						.takeIf { it.isNotEmpty() && exploring }
						?.let { BrowserEvent.Requested(Request.Properties(it.toPersistentList())) }
				Action.ContextMenu -> {
					openMenuByKey()

					return true
				}
				else -> null
			}

		event?.let(onEvent)

		return event != null
	}

	/** What [chord] is bound to do here done, or the cursor moved by it: whether it did anything. */
	fun done(chord: Chord): Boolean {
		for (action in bindings.listings(chord))
			when (action) {
				is Action ->
					// Enter on one row is a double click of it, which an action of the user's may be the doing of; and
					// saving, it is the file to save over, or the folder to go into, and never the name typed.
					if (action == Action.Open && (exploring || saving) && targets().size == 1) {
						activate(targets().single().id)

						return true
					} else if (rowAction(action) || act(action))
						return true
				// A text search, bound to a key a field would type: opened from the listing, on everything shown.
				is Searching -> {
					val own = state.actions.search(action.id)

					if (exploring && own != null) {
						onEvent(BrowserEvent.SearchedText(own))

						return true
					}
				}
				// A place of the sidebar, opened by its own key.
				is OpenPlace ->
					if (state.sidebared) {
						onEvent(openingOf(action.item))

						return true
					}
				// One of the user's own, done to the rows chosen (or the folder shown), where it is offered for them.
				is Custom -> {
					val subject = subjectOf(targets())
					// The action as this window has it: read for the programs this machine has.
					val own = state.actions[action.id]

					if (exploring && own != null && own.offered(subject, world)) {
						onEvent(BrowserEvent.Did(own, subject))

						return true
					}
				}
			}

		// A line is a row in the list, and as many tiles as fit across in the gallery.
		val line =
			if (gallery)
				grid.layoutInfo.maxSpan.coerceAtLeast(1)
			else
				1

		val lines =
			if (gallery)
				grid.layoutInfo.visibleItemsInfo
					.map { it.row }
					.distinct()
					.size
			else
				list.layoutInfo.visibleItemsInfo.size
		val page = line * (lines - 1).coerceAtLeast(1)

		// A line up or down: in a gallery under headings, the tile over or under, the rows under each heading laid out
		// apart from the next's.
		fun lined(by: Int): Move =
			if (gallery && cursorAt != null)
				Move.By(places.down(cursorAt, by, line) - cursorAt)
			else
				Move.By(by * line)

		// Shift extends what is chosen as the cursor moves, and Ctrl (Option, on a Mac) moves it without choosing,
		// whatever key moves it.
		val carry =
			when {
				chord.shift -> Carry.Extend
				chord.has(Keyboard.current.aside) || chord.meta -> Carry.Stay
				else -> Carry.Choose
			}

		val move =
			when (bindings.movement(chord)) {
				Action.MoveUp -> lined(-1)
				Action.MoveDown -> lined(1)
				Action.MoveLeft -> Move.By(-1).takeIf { gallery }
				Action.MoveRight -> Move.By(1).takeIf { gallery }
				Action.PageUp -> Move.By(-page)
				Action.PageDown -> Move.By(page)
				Action.First -> Move.First
				Action.Last -> Move.Last
				else -> null
			}

		if (move != null) {
			onEvent(BrowserEvent.Moved(move, carry))

			return true
		}

		return false
	}

	/**
	 * A key in the listing: what it is bound to, the cursor moved, or a letter of a row's name ([Jump]), which goes
	 * to the row. A letter is told of in one of two ways, and is taken once: with the key's press, as Compose's own
	 * windows and its tests tell of it; or after the press and apart from it, as prism's own window does (a press
	 * there says no character). While a name is being typed, Space is one of its letters, Backspace takes the last
	 * back, Up and Down (as they are bound) go to the rows before and after that it names too, and Escape lets it go;
	 * otherwise they are what they are bound to.
	 */
	fun key(key: KeyEvent): Boolean {
		// A name being typed over has the keys; what it leaves is not the listing's.
		if (renaming != null)
			return false

		val now = System.currentTimeMillis()
		val jumping = state.jump != null

		// A character typed, told of after the press that typed it: a letter, unless the press was dealt with.
		key.typed?.let { typed ->
			val names = !spent && (typed > ' ' || (typed == ' ' && jumping))

			if (names)
				onEvent(BrowserEvent.Jumped(typed, now, pause))

			return names
		}

		if (key.type != KeyEventType.KeyDown)
			return false

		val chord = Chord.of(key) ?: return false
		// The character the press itself says it types, where it says one.
		val carried = key.carried.takeIf { !chord.ctrl && !chord.alt && !chord.meta }

		if (jumping && !chord.ctrl && !chord.alt && !chord.meta) {
			val named =
				when (key.key) {
					Key.Spacebar -> carried?.let { BrowserEvent.Jumped(it, now, pause) }
					Key.Backspace -> BrowserEvent.JumpErased(now, pause)
					Key.Escape -> BrowserEvent.JumpEnded()
					else ->
						when (bindings.movement(chord).takeIf { !chord.shift }) {
							Action.MoveUp -> BrowserEvent.JumpStepped(onward = false, now, pause)
							Action.MoveDown -> BrowserEvent.JumpStepped(onward = true, now, pause)
							else -> null
						}
				}

			// Space with no character said is typed after: that is the letter, and the press is only kept from
			// what Space is bound to.
			if (named != null || key.key == Key.Spacebar) {
				spent = named != null
				named?.let(onEvent)

				return true
			}
		}

		// In tabs, Ctrl+Page Up and Ctrl+Page Down go to the tab before and the tab after, round.
		if (tabs != null && chord.ctrl && !chord.shift && !chord.alt && !chord.meta &&
			(key.key == Key.PageUp || key.key == Key.PageDown)
		) {
			tabAfter(tabs.tabs, tabs.chosen, onward = key.key == Key.PageDown)?.let {
				onEvent(BrowserEvent.RecentTabChosen(it.kind.section))
			}
			spent = true

			return true
		}

		spent = done(chord)
		if (spent)
			return true

		val letter = carried?.takeIf { it > ' ' } ?: return false

		spent = true
		onEvent(BrowserEvent.Jumped(letter, now, pause))

		return true
	}

	// A rectangle dragged out from where no row is, in the listing's own space, while it is being dragged; and what
	// was chosen as it began, which a rectangle dragged with Ctrl held adds to.
	var band by remember { mutableStateOf<Rect?>(null) }
	var banded by remember { mutableStateOf(emptySet<RowId>()) }
	// Where the rows are laid out from: the list's, and the gallery's, room around them.
	val inset = with(LocalDensity.current) { LIST_INSET.toPx() }
	val tileInset = with(LocalDensity.current) { ListingDims.tilePad.toPx() }

	/** The rows [rect] takes in: those in sight that it touches, each where the listing has laid it out. */
	fun within(rect: Rect): Set<RowId> {
		val laid =
			if (gallery)
				grid.layoutInfo.visibleItemsInfo.mapNotNull { laid ->
					places.rowAt(laid.index)?.let { row ->
						row to
							Rect(
								Offset(laid.offset.x + tileInset, laid.offset.y + tileInset),
								Size(laid.size.width.toFloat(), laid.size.height.toFloat()),
							)
					}
				}
			else
				list.layoutInfo.visibleItemsInfo.map {
					it.index to
						Rect(
							Offset(inset, it.offset + inset),
							Size(
								list.layoutInfo.viewportSize.width
									.toFloat(),
								it.size.toFloat(),
							),
						)
				}

		return laid
			.filter { (index, bounds) -> index < rows.size && bounds.overlaps(rect) }
			.mapTo(LinkedHashSet()) { (index, _) -> rows.idAt(index) }
	}

	// What a press where no row is, and a rectangle dragged from it, do, as the listing is by then: the pointer is
	// followed by one thing for as long as the listing is drawn, which asks these each time.
	val pressedNowhere by rememberUpdatedState { adding: Boolean ->
		stops.listing.requestFocus()
		// With Ctrl held, what is chosen stays, for what the rectangle takes in to be added to.
		banded =
			if (adding)
				chosen
			else
				emptySet()
		if (!adding)
			onEvent(BrowserEvent.ClickedNowhere)
	}

	val bandedNowhere by rememberUpdatedState { rect: Rect? ->
		band = rect
		if (rect != null && state.choosing.many)
			onEvent(BrowserEvent.Banded((banded + within(rect)).toPersistentSet()))
	}

	val nowhere =
		Modifier
			.pressedNowhere(
				onPress = { pressedNowhere(it) },
				onBand = { bandedNowhere(it) },
			)
			// The rectangle being dragged out, over the rows, where they are laid out.
			.drawWithContent {
				drawContent()
				band?.takeIf { state.choosing.many }?.let {
					drawRect(palette.accent.copy(alpha = 0.14f), it.topLeft, it.size)
					drawRect(palette.accent, it.topLeft, it.size, style = Stroke(1.dp.toPx()))
				}
			}

	// What a row asks of the listing as it is pressed, dragged, given its menu or its heading pressed: asked of the
	// listing as it is when it is asked, so that a row is drawn again for what is shown of it alone, and not for every
	// change of the window's (a key typed, the cursor moved).
	val hands =
		rememberUpdatedState(
			RowHands(
				press = ::press,
				release = ::release,
				menuOf = ::menuOf,
				menuOpening = ::menuOpening,
				draggedWith = ::draggedWith,
				dragged = ::dragged,
				carrying = { state.carrying(it) },
				dragStarted = { deferred = null },
				fold = ::fold,
			),
		)

	BoxWithConstraints(
		modifier
			.fillMaxHeight()
			.background(palette.surface)
			.focusRequester(stops.listing)
			.onKeyEvent(::key)
			.focusable(interactionSource = source)
			.testTag("listing"),
	) {
		// The columns as wide as the rows' room shares out, or as their least where that is more: the rows are then
		// wider than the listing, and they and their headings scroll across together.
		val room = maxWidth - LIST_INSET * 2 - Dims.scrollbarRoom
		// How wide the Recents page's last column is: what says when, in a few words.
		val ago = character * RECENT_AGO_CHARACTERS + ListingDims.cell * 2

		// And how far in from their headings its rows are: so much less room for their names, which give it up. In
		// tabs, there are no headings to be in from.
		val indent =
			if (tabs == null)
				recentIndent(zoom)
			else
				0.dp

		val layout =
			if (paged)
				layoutOf(RECENT_COLUMNS, room - ago, dates, character, beforeName)
					.narrowed(ColumnId.Name, indent)
			else
				layoutOf(columns, room, dates, character, beforeName, state.columnWidths)

		val wide =
			layout.row + LIST_INSET * 2 + Dims.scrollbarRoom +
				if (paged)
					ago + indent
				else
					0.dp
		val sideways = wide > maxWidth
		// How every row is drawn, the same for each: one value, equal to the last while what it says is the same.
		val look = RowLook(columns.toPersistentList(), state.home, layout, dates, zoom)

		Column(Modifier.fillMaxSize()) {
			// The Recents page's rows are in its own order, under its own headings or tabs: there is none to choose.
			if (!paged) {
				if (gallery)
					SortHeadings(state, menus, onEvent)
				else
					ColumnHeadings(state, layout, wide, character, across, menus, onEvent)
				Line(palette.divider)
			} else if (tabs != null)
				RecentTabs(
					tabs.tabs,
					tabs.chosen,
					start =
						LIST_INSET + ListingDims.edge + ListingDims.cell,
				) {
					stops.listing.requestFocus()
					onEvent(BrowserEvent.RecentTabChosen(it))
				}

			Box(
				Modifier
					.weight(1f)
					.fillMaxWidth()
					.onGloballyPositioned { area.coordinates = it }
					.contextMenu(menus, { stops.listing.requestFocus() }) { held -> folderMenu(held) }
					// Files dropped between the rows: given to the folder shown, or, in a picker, gone to.
					.filesDropped(
						DropSpot.Here,
						state.folder,
						onHover = { hint.over(DropSpot.Here, it) },
						onEntries =
							{ entries: EntriesOut ->
								onEvent(BrowserEvent.DroppedEntries(entries, DropSpot.Here))
							}.takeIf { state.folder != null },
						onDrop = {
							paths,
							transfer,
							->
							onEvent(BrowserEvent.Dropped(paths.toPersistentList(), DropSpot.Here, transfer))
						},
					),
			) {
				when (val listing = state.listing) {
					// A folder that reads quickly would only flash a message, so a folder being read shows nothing yet.
					Listing.Reading -> Box(Modifier.fillMaxSize())
					is Listing.Unreadable ->
						Message(
							Glyph.Warning,
							state.place?.let { "Can't open “${it.placed.title}”" }
								?: "Can't open this folder",
							listing.why,
						)
					is Listing.Unreached ->
						saidOf(listing.why).let { (title, detail) -> Message(Glyph.Warning, title, detail) }
					is Listing.Shown, is Listing.Found, is Listing.Recent ->
						when {
							// Results waiting to be put in order, with none shown before: nothing yet, as a folder
							// being read shows nothing.
							rows.isEmpty() && state.wait != null -> Box(Modifier.fillMaxSize())
							// Every section of the Recents page collapsed is no rows, and still something to show.
							rows.isEmpty() && headings.isEmpty() -> {
								val none = state.entryCount == 0

								Message(
									when {
										query.isNotBlank() || listing is Listing.Found -> Glyph.Search
										none && listing is Listing.Recent -> Glyph.Recents
										none -> Glyph.Folder
										else -> Glyph.Filter
									},
									when {
										query.isNotBlank() -> "No matches for “$query”"
										none && listing is Listing.Found -> "No results for “${listing.finding.text}”"
										none && listing is Listing.Recent -> "No recent files or folders"
										none && state.place != null -> "Nothing here"
										none -> "This folder is empty"
										else -> "No items shown"
									},
									if (none || query.isNotBlank())
										null
									else
										"Everything here is hidden by the filters.",
								)
							}
							gallery ->
								Gallery(
									state,
									grid,
									nowhere,
									places,
									onEvent,
									headings = { over, place ->
										// In from the tiles' edge no further than their own room; and apart from the tiles
										// over them by the gallery's gap alone.
										RecentHeadings(
											over.toPersistentList(),
											first = place == 0,
											1f,
											::fold,
											ground = 0.dp,
											apart = 0.dp,
										)
									},
								) { row, scale ->
									GalleryTile(
										row,
										chosen = row.id in chosen,
										clipped = clip?.of(row.path),
										cursor = felt.ringed && row.id == cursor,
										zoom = scale,
										renamed = renaming?.takeIf { it.row == row.id }?.text,
										stops = stops,
										menus = menus,
										hands = hands,
										onEvent = onEvent,
									)
								}
							else ->
								// A notch of the wheel moves the list three rows, however large they are drawn; with Shift, or a
								// touchpad's sideways, it moves the rows across, where they are wider than the listing.
								Box(Modifier.fillMaxSize().wheelScrolled(list, rowHeight, across = across)) {
									Box(Modifier.fillMaxSize().horizontalScroll(across, enabled = false)) {
										LazyColumn(
											nowhere
												.width(wide)
												.fillMaxHeight()
												.padding(
													start = LIST_INSET,
													top = LIST_INSET,
													bottom = LIST_INSET + if (sideways) Dims.scrollbarRoom else 0.dp,
													end = LIST_INSET + Dims.scrollbarRoom,
												),
											state = list,
											userScrollEnabled = false,
										) {
											items(rows.size, key = rows::idAt, contentType = { "row" }) { index ->
												val row = rows[index]
												// What the Recents page says of the row: its section, and when.
												val mark = marks[row.id]

												ListedRow(
													row,
													look,
													chosen = row.id in chosen,
													clipped = clip?.of(row.path),
													cursor = felt.ringed && row.id == cursor,
													renamed = renaming?.takeIf { it.row == row.id }?.text,
													mark = mark,
													over = headings[index].orEmpty().toPersistentList(),
													before = marks[rows.idAt((index - 1).coerceAtLeast(0))],
													first = index == 0,
													dimmed = row.id in dimmed,
													indented = tabs == null,
													read = recent?.read,
													ago = ago,
													stops = stops,
													menus = menus,
													hands = hands,
													onEvent = onEvent,
												)
											}
											// The headings of the sections collapsed after the last row are over no row: in a place of
											// their own, past every row's, so that a row's place in the list is still its place among
											// the rows.
											headings[rows.size]?.let { last ->
												item(key = "recent-headings", contentType = "headings") {
													RecentHeadings(last.toPersistentList(), first = rows.isEmpty(), zoom, ::fold)
												}
											}
										}
									}
									ScrollbarBeside(
										rememberScrollbarAdapter(list),
										Modifier.matchParentSize(),
										tag = "listing-bar",
									)
									if (sideways)
										ScrollbarBelow(rememberScrollbarAdapter(across), Modifier.matchParentSize())
								}
						}
				}
			}
			// What a drop where files are dragged would make of them.
			hint.shown?.let { DropLine(wordsOf(it, exploring)) }
			ContextMenuHost(menus, onEvent)
		}

		// The letters being typed to name a row, at the listing's foot for as long as they are; the pause after the
		// last of them ends them, so that what is typed next names a row anew.
		state.jump?.let { jump ->
			LaunchedEffect(jump) {
				delay(jump.until - System.currentTimeMillis())
				onEvent(BrowserEvent.JumpEnded(jump.until))
			}
			JumpChip(jump, Modifier.align(Alignment.BottomStart))
		}
	}
}

/** How long a pause in typing ends the letters typed into the listings composed within, as the user has it. */
val LocalJumpPause = compositionLocalOf { JumpPause.USUAL }

/** What is being typed to go to a row by its name: over the listing's foot, tinted where no row is named so. */
@Composable
private fun JumpChip(jump: Jump, modifier: Modifier) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val shape = RoundedCornerShape(Radius.medium)

	val tint =
		if (jump.found)
			palette.text
		else
			palette.dangerText

	Row(
		modifier
			.padding(Space.m)
			.shadow(6.dp, shape, ambientColor = palette.shadow, spotColor = palette.shadow)
			.background(palette.overlay, shape)
			.border(
				1.dp,
				if (jump.found)
					palette.border
				else
					palette.dangerText,
				shape,
			).padding(horizontal = Space.m, vertical = Space.xs)
			.semantics(mergeDescendants = true) {}
			.testTag("jump"),
		horizontalArrangement = Arrangement.spacedBy(Space.s),
		verticalAlignment = Alignment.CenterVertically,
	) {
		GlyphIcon(Glyph.Search, palette.textMuted, type.icon * 0.85f)
		Text(jump.typed, style = type.body.copy(color = tint), maxLines = 1)
	}
}

/**
 * The character an event is the typing of, where it is told of apart from the key's press, as prism's own window
 * tells of one (AWT's `KEY_TYPED`); none for a press, a release, and what is no character.
 */
private val KeyEvent.typed: Char?
	get() =
		awtEventOrNull
			?.takeIf {
				it.id == java.awt.event.KeyEvent.KEY_TYPED && !it.isControlDown &&
					!it.isMetaDown
			}?.keyChar
			?.takeIf { it != java.awt.event.KeyEvent.CHAR_UNDEFINED && !it.isISOControl() }

/** The character a key's press says it types, where it says one: prism's own window's presses say none. */
private val KeyEvent.carried: Char?
	get() =
		utf16CodePoint
			.takeIf {
				type == KeyEventType.KeyDown &&
					it != 0 &&
					it != java.awt.event.KeyEvent.CHAR_UNDEFINED.code
			}?.toChar()
			?.takeIf { !it.isISOControl() }

/** A line under the listing saying what files dragged over the browser would be made, dropped where they are. */
@Composable
private fun DropLine(words: String) {
	val palette = LocalPalette.current

	Text(
		words,
		style = LocalType.current.body.copy(color = palette.onAccent),
		modifier =
			Modifier
				.fillMaxWidth()
				.background(palette.accent)
				.padding(horizontal = Space.l, vertical = Space.s)
				.testTag("drop-hint"),
	)
}

/**
 * The gallery: its room measured as it is laid out, and the size at which a tile would fill it reported, for the zoom to
 * go no further ([BrowserEvent.Measured]); its tiles drawn at the zoom chosen, but never larger than fits, so a window
 * made smaller makes them smaller at once. At its largest, one tile at a time, as wide as the gallery.
 */
@Composable
private fun Gallery(
	state: BrowserState,
	grid: LazyGridState,
	nowhere: Modifier,
	places: GalleryPlaces,
	onEvent: (BrowserEvent) -> Unit,
	headings: @Composable (List<RecentPage.Heading>, Int) -> Unit = { _, _ -> },
	tile: @Composable (Row, Float) -> Unit,
) {
	BoxWithConstraints(Modifier.fillMaxSize()) {
		val wide = (maxWidth - ListingDims.tilePad * 2) / ListingDims.tile
		val high = (maxHeight - ListingDims.tilePad * 2) / ListingDims.tileHeight
		val whole = minOf(wide, high).coerceAtLeast(0.1f)
		val scale = scaleOf(state.zoom, whole)

		LaunchedEffect(whole) { onEvent(BrowserEvent.Measured(whole)) }
		NearPictures(state.rows, grid, places)

		// A notch of the wheel moves the gallery a line of tiles, however large they are drawn.
		Box(
			Modifier.fillMaxSize().wheelScrolled(
				grid,
				ListingDims.tileHeight * scale + ListingDims.tileGap,
				lines = 1f,
			),
		) {
			LazyVerticalGrid(
				if (state.zoom == Zoom.Whole || scale >= whole)
					GridCells.Fixed(1)
				else
					GridCells.Adaptive(ListingDims.tile * scale),
				nowhere.fillMaxSize().padding(ListingDims.tilePad),
				state = grid,
				horizontalArrangement = Arrangement.spacedBy(ListingDims.tileGap),
				verticalArrangement = Arrangement.spacedBy(ListingDims.tileGap),
				userScrollEnabled = false,
			) {
				val rows = state.rows

				when (places) {
					is GalleryPlaces.Plain ->
						items(
							rows.size,
							key = rows::idAt,
							contentType = { "tile" },
						) { tile(rows[it], scale) }
					// Headings across the whole of a line, before the tiles they are over.
					is GalleryPlaces.Headed ->
						items(
							places.size,
							key = { place -> places.rowAt(place)?.let(rows::idAt) ?: "headings:$place" },
							span = { place ->
								GridItemSpan(
									if (places.rowAt(place) == null)
										maxLineSpan
									else
										1,
								)
							},
							contentType = { place ->
								if (places.rowAt(place) == null)
									"headings"
								else
									"tile"
							},
						) { place ->
							when (val row = places.rowAt(place)) {
								null -> headings(places.headingsAt(place).orEmpty(), place)
								else -> tile(rows[row], scale)
							}
						}
				}
			}
			ScrollbarBeside(rememberScrollbarAdapter(grid), Modifier.matchParentSize())
		}
	}
}

/**
 * The thumbnails of the files near what the gallery shows asked for, as it is scrolled: so many after the tiles in
 * sight and as many before (the preferences say how many), the nearest first, which are made once those in sight have
 * theirs. A gallery jumped far down a long folder asks for those around where it landed, and no longer for those
 * where it was. Shown another folder, it asks for that folder's; gone, or with pictures turned off, for none.
 */
@Composable
private fun NearPictures(rows: Rows, grid: LazyGridState, places: GalleryPlaces) {
	val thumbnails = LocalThumbnails.current
	val pictured = LocalPictured.current
	val owner = remember { Any() }
	val listed by rememberUpdatedState(rows)
	// The rows' places among the gallery's: past headings, where there are any.
	val placed by rememberUpdatedState(places)
	// A tile's picture is drawn in the tile's room, less the room it keeps about itself.
	val inset = with(LocalDensity.current) { (Space.s * 2).roundToPx() }

	DisposableEffect(thumbnails, owner) { onDispose { thumbnails.forget(owner) } }
	LaunchedEffect(thumbnails, grid, pictured, inset) {
		if (!pictured || thumbnails.ahead == 0)
			thumbnails.forget(owner)
		else
			snapshotFlow {
				val shown =
					grid.layoutInfo.visibleItemsInfo.mapNotNull { laid ->
						placed.rowAt(laid.index)?.let { it to laid.size.width }
					}

				shown.firstOrNull()?.let { (first, width) ->
					Triple(listed, first..shown.last().first, width - inset)
				}
			}.filterNotNull()
				.distinctUntilChanged()
				.collect { (rows, shown, side) ->
					thumbnails.near(
						owner,
						Thumbnails.around(rows, shown.first, shown.last, thumbnails.ahead),
						side,
					)
				}
	}
}

/**
 * Ctrl and the mouse's wheel reported as steps of zoom: up larger, down smaller, a step a notch. A touchpad's small
 * scrolls are added up until they make a notch. Seen before the list inside sees it, which then does not scroll.
 */
fun Modifier.zoomedByWheel(onZoom: (Int) -> Unit): Modifier =
	pointerInput(Unit) {
		awaitPointerEventScope {
			var turned = 0f

			while (true) {
				val event = awaitPointerEvent(PointerEventPass.Initial)

				if (event.type == PointerEventType.Scroll &&
					event.keyboardModifiers.isPrimaryPressed
				) {
					turned += event.changes.fold(0f) { sum, change -> sum + change.scrollDelta.y }
					event.changes.forEach { it.consume() }

					val notches = turned.toInt()

					if (notches != 0) {
						turned -= notches
						onZoom(-notches)
					}
				}
			}
		}
	}

/** [this] style drawn [factor] times as large. */
fun TextStyle.times(factor: Float): TextStyle =
	copy(
		fontSize = fontSize * factor,
		lineHeight =
			lineHeight * factor,
	)

/**
 * A row's name, or, while it is being renamed, a field with the new name as typed: its name's stem selected, Enter
 * giving the name and Escape leaving it as it was, the keyboard then going back to the listing. Leaving the field
 * gives the name too, as clicking away does in a file manager.
 */
@Composable
private fun NameOf(
	row: Row,
	renamed: String?,
	style: TextStyle,
	stops: Stops,
	onEvent: (BrowserEvent) -> Unit,
	modifier: Modifier = Modifier,
	maxLines: Int = 1,
	textAlign: TextAlign? = null,
) {
	if (renamed == null) {
		// A row's name, from the cells' cache, so a row scrolled back into sight is not laid out again; a tile's, on
		// two lines, as text.
		if (maxLines == 1)
			CellText(row.name, style, modifier, textAlign ?: TextAlign.Start)
		else
			Text(
				row.name,
				modifier,
				style = style,
				maxLines = maxLines,
				overflow = TextOverflow.Ellipsis,
				textAlign = textAlign,
			)

		return
	}

	val focus = remember { FocusRequester() }
	// What is typed is the field's own until the name is given: a key is no change of the window's, which would draw
	// the whole window again for each, and only the name given is.
	var typed by remember(row.id) { mutableStateOf(renamed) }

	/** The name typed given, and taken: the keyboard's leaving gives nothing new after. */
	fun given() {
		onEvent(BrowserEvent.RenameTyped(typed))
		onEvent(BrowserEvent.Renamed)
	}

	Field(
		typed,
		{ typed = it },
		modifier.testTag("rename"),
		height = with(LocalDensity.current) { (style.lineHeight * 1.5f).toDp() },
		focus = focus,
		selecting = {
			val dot = it.lastIndexOf('.').takeIf { dot -> dot > 0 && !row.isFolder }

			TextRange(0, dot ?: it.length)
		},
		onLeave = ::given,
		onKey = {
			when {
				it.type != KeyEventType.KeyDown -> false
				// What the field says first, then the keyboard back: leaving the field then gives nothing new.
				it.isEnter ->
					true.also {
						given()
						stops.listing.requestFocus()
					}
				it.key == Key.Escape ->
					true.also {
						onEvent(BrowserEvent.RenameCancelled)
						stops.listing.requestFocus()
					}
				else -> false
			}
		},
	)
	LaunchedEffect(Unit) { focus.requestFocus() }
}

/**
 * The tile at [index] scrolled into sight, as [LazyListState.reveal] does for a row: its line moved in by what is cut
 * off, or scrolled to directly, at the top from above and at the bottom from below. Every tile is as tall as every
 * other.
 */
private suspend fun LazyGridState.reveal(index: Int) {
	snapshotFlow { layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
	// What is in sight can be learnt while the window is being laid out (its scrollbar reads it then), which is no time
	// to scroll: the scroll waits for the next frame, and goes by what is in sight by then.
	withFrameNanos {}

	val info = layoutInfo
	val shown = info.visibleItemsInfo
	val first = shown.first()
	val last = shown.last()
	val across = info.maxSpan.coerceAtLeast(1)
	val line = first.size.height + info.mainAxisItemSpacing
	val height = info.viewportEndOffset - info.viewportStartOffset

	when {
		index < first.index -> scrollToItem(index)
		index > last.index -> {
			val target = index / across
			// The lines above it, once it is at the bottom: as many as fill the rest of the height, the top one cut.
			val above = (height - line + line - 1) / line
			val top = (target - above).coerceAtLeast(0)

			scrollToItem(top * across, ((target - top + 1) * line - height).coerceAtLeast(0))
		}
		else -> {
			val tile = shown.first { it.index == index }
			val cutAbove = info.viewportStartOffset - tile.offset.y
			val cutBelow = tile.offset.y + tile.size.height - info.viewportEndOffset

			when {
				cutAbove > 0 -> scrollBy(-cutAbove.toFloat())
				cutBelow > 0 -> scrollBy(cutBelow.toFloat())
			}
		}
	}
}

/**
 * The row at [index] scrolled into sight, by as little as it takes: a row partly cut off at an edge is moved in by
 * what is cut off; one out of sight is scrolled to directly (never by scrolling through every row between, which
 * in a folder of a hundred thousand would lay each of them out), arriving at the top when it was above and at the
 * bottom when it was below, as a list moved by its arrows does. Every row is as tall as every other.
 */
private suspend fun LazyListState.reveal(index: Int) {
	// A folder's rows and the cursor landing in them arrive together, before the list has laid anything out; what is
	// in sight is known only once it has.
	snapshotFlow { layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
	// What is in sight can be learnt while the window is being laid out (its scrollbar reads it then), which is no time
	// to scroll: the scroll waits for the next frame, and goes by what is in sight by then.
	withFrameNanos {}

	val info = layoutInfo
	val shown = info.visibleItemsInfo
	val first = shown.first()
	val last = shown.last()
	val size = first.size
	val height = info.viewportEndOffset - info.viewportStartOffset

	when {
		index < first.index -> scrollToItem(index)
		index > last.index -> {
			// The rows above it, once it is at the bottom: as many as fill the rest of the height, the top one cut.
			val above = (height - size + size - 1) / size
			val top = (index - above).coerceAtLeast(0)

			scrollToItem(top, ((index - top + 1) * size - height).coerceAtLeast(0))
		}
		else -> {
			val row = shown.first { it.index == index }
			val cutAbove = info.viewportStartOffset - row.offset
			val cutBelow = row.offset + row.size - info.viewportEndOffset

			when {
				cutAbove > 0 -> scrollBy(-cutAbove.toFloat())
				cutBelow > 0 -> scrollBy(cutBelow.toFloat())
			}
		}
	}
}

/** A press that no row inside took. */
private fun Modifier.pressedNowhere(
	onPress: (adding: Boolean) -> Unit,
	onBand: (Rect?) -> Unit,
): Modifier =
	pointerInput(Unit) {
		awaitPointerEventScope {
			while (true) {
				val event = awaitPointerEvent(PointerEventPass.Main)
				val pressed =
					event.changes.firstOrNull {
						it.pressed && !it.previousPressed && !it.isConsumed
					}

				if (pressed == null || !event.buttons.isPrimaryPressed)
					continue

				onPress(
					event.keyboardModifiers.isCtrlPressed || event.keyboardModifiers.isMetaPressed,
				)

				// Held and dragged from there, it draws out a rectangle, which chooses the rows it takes in, until
				// the button is let go. Not before it has moved a little way: a click is not a rectangle.
				val from = pressed.position
				var drawn = false

				while (true) {
					val moved =
						awaitPointerEvent(PointerEventPass.Main).changes.firstOrNull { it.id == pressed.id }
							?: break

					if (!moved.pressed)
						break

					if (drawn ||
						(moved.position - from).getDistance() >= viewConfiguration.touchSlop / 2
					) {
						drawn = true
						moved.consume()
						onBand(Rect(from, moved.position).normalized())
					}
				}

				if (drawn)
					onBand(null)
			}
		}
	}

/** [this] with its corners the right way round, whichever way it was dragged out. */
private fun Rect.normalized(): Rect =
	Rect(minOf(left, right), minOf(top, bottom), maxOf(left, right), maxOf(top, bottom))

/** A press of a row: which keys were held, and when, by the pointer's own clock. */
@Immutable
private data class Press(
	val click: Click,
	val at: Long,
	/** How soon a second press must follow for the two to be a double click, as the platform sets it. */
	val within: Long,
)

/**
 * Presses of a row, each reported as it happens, so a row is chosen as it is pressed and not a double click's wait
 * later. Whether two presses are a double click is the listing's to say, since only it sees presses of other rows.
 */
private fun Modifier.pressing(onPress: (Press) -> Unit, onRelease: () -> Unit): Modifier =
	pointerInput(Unit) {
		awaitEachGesture {
			val down = awaitFirstDown()

			if (currentEvent.buttons.isPrimaryPressed) {
				down.consume()
				onPress(
					Press(
						clickOf(currentEvent.keyboardModifiers),
						down.uptimeMillis,
						viewConfiguration.doubleTapTimeoutMillis,
					),
				)
				waitForUpOrCancellation()?.let {
					it.consume()
					onRelease()
				}
			}
		}
	}

/** The last press of a row, for the next press to be seen as a double click of it or not. */
@Immutable
private data class Pressed(
	val row: RowId,
	val press: Press,
) {
	/** Whether [press] of [row] makes a double click with this one: the same row, no keys held, soon enough. */
	fun doubledBy(row: RowId, press: Press): Boolean =
		row == this.row && press.click == Click.Only && this.press.click == Click.Only &&
			press.at - this.press.at <= press.within
}

private fun clickOf(keys: PointerKeyboardModifiers): Click =
	when {
		keys.isShiftPressed -> Click.Range
		keys.isCtrlPressed || keys.isMetaPressed -> Click.Toggle
		else -> Click.Only
	}

/**
 * The headings over a list's columns, as the window's look for what it shows has them (which, in what order, aligned
 * how), each as wide as its column ([layout]) and scrolled across with the rows ([across]). Clicked, a heading orders
 * the list by its column, the other way round when clicked again. A search's results are best first until a heading is
 * clicked, and a column they cannot be ordered by (too many to read every one's size or date) is drawn faint and does
 * nothing. The headings' menu shows and hides columns, and aligns the one pressed.
 */
@Composable
private fun ColumnHeadings(
	state: BrowserState,
	layout: ColumnLayout,
	wide: Dp,
	character: Dp,
	across: ScrollState,
	menus: ContextMenus<BrowserEvent>,
	onEvent: (BrowserEvent) -> Unit,
) {
	val type = LocalType.current
	val palette = LocalPalette.current
	val density = LocalDensity.current
	// What a heading's menu offers is read from the state as the menu opens: the headings are not composed again for
	// every change to a state they do not show.
	val now by rememberUpdatedState(state)
	val shown = state.columns.shown
	val widths = shown.map { layout.of(it.id) }
	// Where a heading being dragged would be put, were it let go now: before which of those shown, counted.
	var drop by remember { mutableStateOf<Int?>(null) }

	val placed by rememberUpdatedState(
		with(density) {
			Headings(shown.map { it.id }.toPersistentList(), widths.map { it.toPx() })
		},
	)

	Box(
		Modifier
			.fillMaxWidth()
			.height(type.row)
			.clipToBounds()
			.contextMenu(menus) { headingsMenuOf(state, null) },
	) {
		Row(
			Modifier
				.wrapContentWidth(Alignment.Start, unbounded = true)
				.width(wide)
				.fillMaxHeight()
				// Read as the headings are placed, so scrolling moves them without composing them again.
				.offset { IntOffset(-across.value, 0) }
				// Each heading over its column: as far in as the rows' values are.
				.padding(
					start = LIST_INSET + ListingDims.edge,
					end =
						LIST_INSET + Dims.scrollbarRoom + ListingDims.edge,
				)
				// Where the heading dragged would go: a line between the two it would be put between.
				.drawWithContent {
					drawContent()
					drop?.let { at ->
						val x = placed.edge(at).coerceIn(1.dp.toPx(), size.width - 1.dp.toPx())

						drawLine(
							palette.accent,
							Offset(x, 0f),
							Offset(x, size.height),
							strokeWidth = 2.dp.toPx(),
						)
					}
				},
			verticalAlignment = Alignment.CenterVertically,
		) {
			for (heading in shown)
				// Each heading is its column's wherever it stands, so that one hidden takes only its own with it
				// (and its own menu, where that is the one open).
				key(heading.id) {
					// The column alone in what its menu is made from: the setting is a type of the preferences', which
					// Compose cannot tell is unchanging, and a function holding it would be made anew every time.
					val column = heading.id
					val width = layout.of(column)

					Box(Modifier.width(width).fillMaxHeight()) {
						HeaderCell(
							heading,
							state.kind.labelOf(heading.id),
							state.look.order.sort,
							// Dragged along the headings, it is put where it is let go: the name's as any other.
							Modifier.fillMaxWidth().pointerInput(column) {
								detectDragGestures(
									onDrag = { change, _ ->
										change.consume()
										drop = placed.dropOf(column, change.position.x)
									},
									onDragCancel = { drop = null },
									onDragEnd = {
										drop?.let { at ->
											onEvent(BrowserEvent.MovedColumn(column, placed.ids.getOrNull(at)))
										}
										drop = null
									},
								)
							},
							align = heading.aligned,
							enabled = (state.listing as? Listing.Found)?.orders(heading.id) != false,
							menus,
							menuOf = { headingsMenuOf(now, column) },
							onEvent,
						)
						ColumnEdge(
							column,
							width,
							character,
							Modifier.align(Alignment.CenterEnd),
							onEvent,
						)
					}
				}
		}
	}
}

/** The headings shown, in order ([ids]), and how wide each is, in pixels: where a heading dragged along them goes. */
@Immutable
private data class Headings(
	val ids: PersistentList<ColumnId>,
	val widths: List<Float>,
) {
	/** How far along the headings the [at]th begins; past the last, where they end. */
	fun edge(at: Int): Float = widths.take(at).sum()

	/**
	 * Before which heading [column] would be put, let go [x] along its own: before the first whose middle is past
	 * where the pointer is; null where that is where it already is.
	 */
	fun dropOf(column: ColumnId, x: Float): Int? {
		val own = ids.indexOf(column)
		val along = edge(own) + x
		val at = ids.indices.count { edge(it) + widths[it] / 2 < along }

		return at.takeIf { it != own && it != own + 1 }
	}
}

/**
 * The edge between [column]'s heading and the next: dragged, the column is as wide as it is dragged to, in this
 * window; pressed twice, as wide as the listing gives it again. The pointer over it says it can be dragged.
 */
@Composable
private fun ColumnEdge(
	column: ColumnId,
	width: Dp,
	character: Dp,
	modifier: Modifier,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val source = remember { MutableInteractionSource() }
	val hovered by source.collectIsHoveredAsState()
	val now by rememberUpdatedState(width)
	val unit by rememberUpdatedState(character)
	var dragging by remember { mutableStateOf(false) }
	// Where the edge is in the window: it moves as its column is dragged, and the pointer is said from it.
	var origin by remember { mutableStateOf(0f) }

	Box(
		modifier
			.width(ListingDims.columnEdge)
			.fillMaxHeight()
			.onGloballyPositioned { origin = it.positionInRoot().x }
			.hoverable(source)
			.pointerHoverIcon(PointerIcon(java.awt.Cursor(java.awt.Cursor.E_RESIZE_CURSOR)))
			.pointerInput(column) {
				awaitEachGesture {
					// Whatever else saw the press: the pressing twice that gives the width back sees it first.
					val down = awaitFirstDown(requireUnconsumed = false)
					val from = origin + down.position.x
					val was = now

					dragging = true
					try {
						drag(down.id) { change ->
							change.consume()

							val to = was + (origin + change.position.x - from).toDp()

							onEvent(BrowserEvent.ResizedColumn(column, to / unit))
						}
					} finally {
						dragging = false
					}
				}
			}.pointerInput(column) {
				detectTapGestures(onDoubleTap = { onEvent(BrowserEvent.ResizedColumn(column, null)) })
			}.testTag("column-edge:${column.name}"),
		contentAlignment = Alignment.CenterEnd,
	) {
		Box(
			Modifier
				.width(if (hovered || dragging) 2.dp else 1.dp)
				.fillMaxHeight(if (hovered || dragging) 1f else 0.5f)
				.background(
					if (hovered || dragging)
						palette.accent
					else
						palette.divider,
				),
		)
	}
}

/**
 * Over a gallery's tiles, which have no columns, the same choices of order in a row after "Sort by": every column the
 * listing offers but where an entry is.
 */
@Composable
private fun SortHeadings(
	state: BrowserState,
	menus: ContextMenus<BrowserEvent>,
	onEvent: (BrowserEvent) -> Unit,
) {
	val type = LocalType.current
	val now by rememberUpdatedState(state)

	Row(
		Modifier
			.fillMaxWidth()
			.height(type.row)
			.contextMenu(menus) { headingsMenuOf(state, null) }
			.padding(horizontal = ListingDims.tilePad),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.s),
	) {
		Text("Sort by", style = type.muted, maxLines = 1)
		for (column in state.kind.offered.filter { it != ColumnId.Location })
			HeaderCell(
				ColumnSetting(column),
				state.kind.labelOf(column),
				state.look.order.sort,
				Modifier,
				align = Align.Start,
				enabled = (state.listing as? Listing.Found)?.orders(column) != false,
				menus,
				menuOf = { headingsMenuOf(now, column) },
				onEvent,
			)
	}
}

/**
 * How wide each column shown is, in its heading and in every row ([of]), and how wide the rows are ([row]). Made only by
 * [layoutOf], from the rows' room and what each column needs.
 */
@Immutable
private data class ColumnLayout(
	private val widths: PersistentMap<ColumnId, Dp>,
	val row: Dp,
) {
	fun of(column: ColumnId): Dp = widths.getValue(column)

	/** These, with [column] and the rows narrower [by] so much: room given up to what is drawn beside the rows. */
	fun narrowed(column: ColumnId, by: Dp): ColumnLayout =
		ColumnLayout((widths + (column to of(column) - by)).toPersistentMap(), row - by)
}

/**
 * [columns] laid out in [room]: one the user dragged to a width ([dragged], in [character]s) as wide as that; a
 * date's as wide as its date and time ([DateWidths.whole]); the rest at least their least in [character]s (the name's
 * with what is before it, [beforeName]), and the room left shared out among them by their shares. Where what they
 * need is more than the room, the rows are as wide as that, and scroll across.
 */
private fun layoutOf(
	columns: List<ColumnSetting>,
	room: Dp,
	dates: DateWidths,
	character: Dp,
	beforeName: Dp,
	dragged: Map<ColumnId, Float> = emptyMap(),
): ColumnLayout {
	/** What is in [column]'s cell beside its characters: its own insets, and the name's icon. */
	fun around(column: ColumnId): Dp =
		(if (column == ColumnId.Name) beforeName else 0.dp) + ListingDims.cell * 2

	fun leastOf(column: ColumnId, width: Width.Share): Dp =
		character * width.least + around(column)

	val ids = columns.map { it.id }
	// Dragged, a column is as wide as it was made, and never too narrow to be found and dragged wider again.
	val set =
		ids
			.mapNotNull { id ->
				dragged[id]?.let {
					id to maxOf(character * it, character * ColumnsDragged.NARROWEST + around(id))
				}
			}.toMap()
	val dated = dates.whole + ListingDims.cell * 2
	val fixed = ids.filter { it !in set && it.width == Width.Date }
	val shared =
		ids.filter { it !in set }.mapNotNull { id ->
			(id.width as? Width.Share)?.let {
				id to
					it
			}
		}

	val least =
		shared.fold(
			set.values.fold(dated * fixed.size) { sum, width -> sum + width },
		) { sum, (id, width) ->
			sum +
				leastOf(id, width)
		}

	val left = (room - ListingDims.edge * 2 - least).coerceAtLeast(0.dp)
	val shares =
		shared.sumOf { (_, width) -> width.of.toDouble() }.toFloat().takeIf { it > 0f } ?: 1f

	return ColumnLayout(
		(
			set +
				fixed.associateWith { dated } +
				shared.associate { (id, width) ->
					id to leastOf(id, width) + left * (width.of / shares)
				}
		).toPersistentMap(),
		maxOf(room, least + ListingDims.edge * 2),
	)
}

@Composable
private fun HeaderCell(
	heading: ColumnSetting,
	label: String,
	sort: Sort?,
	modifier: Modifier,
	align: Align,
	enabled: Boolean,
	menus: ContextMenus<BrowserEvent>,
	menuOf: (Set<Held>) -> Menu<BrowserEvent>?,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val source = remember { MutableInteractionSource() }
	val felt = source.felt()
	val sorted = sort != null && sort.by == heading.id

	Row(
		modifier
			.fillMaxHeight()
			.contextMenu(menus, menu = menuOf)
			.background(
				if (felt.hovered && enabled)
					palette.hover
				else
					Color.Transparent,
			).focusProperties { canFocus = false }
			.clickable(source, indication = null, enabled = enabled) {
				onEvent(BrowserEvent.Sorted(heading.id))
			}.testTag("column:$label")
			.padding(horizontal = ListingDims.cell),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = arrangementOf(align),
	) {
		Text(
			label,
			style =
				type.muted.copy(
					fontWeight = FontWeight.Medium,
					color =
						when {
							sorted -> palette.text
							enabled -> palette.textMuted
							else -> palette.textFaint
						},
				),
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
		)
		if (sorted)
			GlyphIcon(
				if (sort.ascending)
					Glyph.SortUp
				else
					Glyph.SortDown,
				palette.textMuted,
				type.icon * 0.75f,
			)
	}
}

/**
 * The menu of the listing's headings: each column it offers, shown or not; and, of the heading pressed
 * ([column]), how its values sit.
 */
private fun headingsMenuOf(state: BrowserState, column: ColumnId?): Menu<BrowserEvent> {
	val columns = state.columns
	val kind = state.kind

	return menu {
		columns.settings
			.forEach { setting ->
				val shown = setting.shown

				check(
					kind.labelOf(setting.id),
					shown,
					BrowserEvent.ShowedColumn(setting.id, !shown),
				)
			}
		columns.settings.firstOrNull { it.id == column }?.let { setting ->
			separator()
			submenu("Align “${kind.labelOf(setting.id)}”") {
				listOf(
					Align.Start to "Left",
					Align.Center to "Centre",
					Align.End to "Right",
				).forEach { (align, label) ->
					radio(label, setting.aligned == align, BrowserEvent.AlignedColumn(setting.id, align))
				}
			}
		}
	}
}

/** Where a row of [align] puts what is in it. */
private fun arrangementOf(align: Align): Arrangement.Horizontal =
	when (align) {
		Align.Start -> Arrangement.Start
		Align.Center -> Arrangement.Center
		Align.End -> Arrangement.End
	}

private fun textAlignOf(align: Align): TextAlign =
	when (align) {
		Align.Start -> TextAlign.Start
		Align.Center -> TextAlign.Center
		Align.End -> TextAlign.End
	}

/**
 * Where [row] is, as the listing's location column says it: a search's result's folder, a trashed entry's folder before
 * it was trashed, from `~` where it is under [home]; an entry of a place, the folders it sits under there.
 */
private fun whereOf(row: Row, home: Path): String =
	when (val item = row.item) {
		is Item.InTrash -> folderOf(item.trashed.original, home)
		is Item.OnDisk -> folderOf(item.path, home)
		is Item.InPlace ->
			Part.Parent
				.of(item.key)
				.trimStart('/')
				.ifEmpty { "/" }
	}

/** The folder [path] is in, from `~` where it is under [home]. */
fun folderOf(path: Path, home: Path): String {
	val folder = path.parent ?: return "/"

	return if (folder.startsWith(home))
		"~" + folder.toString().removePrefix(home.toString())
	else
		folder.toString()
}

/**
 * How wide each part of the listing's dates is drawn, as [DateFormat] writes them: each field (the day, the month's
 * name, the hour) as wide as the widest it writes, of a day of each month at hours that write widest, so that the same
 * field of every row's date lines up; the words between them as wide as they are; and the room between a date and its
 * time ([gap]).
 */
@Immutable
data class DateWidths(
	val date: PersistentList<Dp>,
	val gap: Dp,
	val time: PersistentList<Dp>,
) {
	val whole: Dp get() = (date + gap + time).fold(0.dp) { sum, width -> sum + width }

	/** These, drawn [factor] times as large. */
	operator fun times(factor: Float): DateWidths =
		DateWidths(
			date.map { it * factor }.toPersistentList(),
			gap * factor,
			time.map { it * factor }.toPersistentList(),
		)
}

@Composable
private fun rememberDateWidths(format: DateFormat, style: TextStyle): DateWidths {
	val measurer = rememberTextMeasurer()
	val density = LocalDensity.current

	return remember(format, style, density) {
		val zone = java.time.ZoneId.systemDefault()

		// A day of each month, with one digit and with two, at hours with one and with two, morning and afternoon.
		val samples =
			(1..12).flatMap { month ->
				listOf(1 to 9, 28 to 12, 28 to 22, 1 to 0).map { (day, hour) ->
					java.time.LocalDateTime
						.of(2026, month, day, hour, 58)
						.atZone(zone)
						.toInstant()
				}
			}

		val tabular = style.tabular()

		fun widthOf(text: String): Dp =
			with(density) {
				measurer
					.measure(text, tabular)
					.size.width
					.toDp()
			}

		// Words are measured between two marks, so that a space at either end is counted as the room it is.
		fun widthsOf(parts: List<DatePart>): List<Dp> =
			parts.map { part ->
				when (part) {
					is DatePart.Field -> samples.maxOf { widthOf(format.write(part, it, zone)) } + 1.dp
					is DatePart.Words -> widthOf("|${part.text}|") - widthOf("||")
				}
			}

		DateWidths(
			widthsOf(format.dateParts).toPersistentList(),
			Space.m,
			widthsOf(format.timeParts).toPersistentList(),
		)
	}
}

/** How wide a character of [style]'s text is, on average: what a column's least width is counted in. */
@Composable
private fun rememberCharacterWidth(style: TextStyle): Dp {
	val measurer = rememberTextMeasurer()
	val density = LocalDensity.current

	return remember(style, density) {
		val sample = "abcdefghijklmnopqrstuvwxyz0123456789"

		with(density) {
			measurer
				.measure(sample, style)
				.size.width
				.toDp()
		} / sample.length
	}
}

/**
 * What a row of the listing asks of it, as it is when asked: to be pressed and let go, its menu (and what opening it
 * does first), what dragging it drags, and a section of the Recents page folded. Given to each row as the latest of
 * these ([androidx.compose.runtime.State]), so that the row itself is drawn again only for what is shown of it.
 */
private class RowHands(
	val press: (RowId, Press) -> Unit,
	val release: (RowId) -> Unit,
	val menuOf: (Row, Set<Held>) -> Menu<BrowserEvent>,
	val menuOpening: (Row) -> Unit,
	val draggedWith: (Row) -> List<Row>,
	val dragged: (Row) -> List<Path>,
	val carrying: (List<Row>) -> Carried?,
	val dragStarted: () -> Unit,
	val fold: (RecentSection) -> Unit,
)

/** How every row of a listing is drawn, besides what it is: its columns, as laid out, at the listing's zoom. */
@Immutable
private data class RowLook(
	val columns: PersistentList<ColumnSetting>,
	val home: Path,
	val layout: ColumnLayout,
	val dates: DateWidths,
	val zoom: Float,
)

/**
 * [row] as something dragged (what [hands] says dragging it drags), and, for a folder on disk, as somewhere to drop:
 * a move another application made of what was dragged is the folder changed, read again.
 *
 * A row whose name is being typed over ([renamed]) is neither: the pointer pressed and moved in its field selects
 * what it is moved over, and drags nothing; and nothing is dropped into a folder whose name, and so whose path, is
 * about to change.
 */
@Composable
private fun draggingOf(
	row: Row,
	renamed: String?,
	hands: androidx.compose.runtime.State<RowHands>,
	onEvent: (BrowserEvent) -> Unit,
): Modifier {
	if (renamed != null)
		return Modifier

	val pictures = rememberDragPictures()

	return Modifier
		.filesDragged(
			paths = { hands.value.dragged(row) },
			// The row taken shows, and how many go with it.
			picture = {
				pictures(
					Carrying(
						if (row.isFolder) Glyph.Folder else Glyph.File,
						row.category,
						hands.value.draggedWith(row).size,
					),
				)
			},
			onStart = { hands.value.dragStarted() },
			onEnd = {
				if (it == Transfer.Move)
					onEvent(BrowserEvent.Refreshed)
			},
			// Entries of a place are dragged as what brings them out of it, where its place says what does.
			carried = { hands.value.carrying(hands.value.draggedWith(row)) },
		).then(
			// Only a folder on disk takes what is dropped: a place's own folders are not there to put files in.
			row.path?.takeIf { row.isFolder }?.let {
				Modifier.folderDrop(it, { onEvent(BrowserEvent.Activated(row.id)) }, onEvent)
			} ?: Modifier,
		)
}

/**
 * A row of the list, with what the Recents page puts around it ([RecentSlot]), where it is the page's: given what is
 * shown of it alone, and what it asks of the listing ([hands]) as the listing is when it asks, so that a change of the
 * window's that changes nothing of the row (a key typed, the cursor moved to another row) does not draw it again.
 */
@Composable
private fun ListedRow(
	row: Row,
	look: RowLook,
	chosen: Boolean,
	clipped: Clipped?,
	cursor: Boolean,
	renamed: String?,
	mark: RecentPage.Mark?,
	over: PersistentList<RecentPage.Heading>,
	before: RecentPage.Mark?,
	first: Boolean,
	dimmed: Boolean,
	indented: Boolean,
	read: java.time.Instant?,
	ago: Dp,
	stops: Stops,
	menus: ContextMenus<BrowserEvent>,
	hands: androidx.compose.runtime.State<RowHands>,
	onEvent: (BrowserEvent) -> Unit,
) {
	RecentSlot(
		mark,
		over = over,
		before = before,
		first = first,
		zoom = look.zoom,
		dimmed = dimmed,
		indented = indented,
		onToggle = { hands.value.fold(it) },
	) {
		EntryRow(
			row,
			columns =
				(
					if (mark == null)
						look.columns
					else
						RECENT_COLUMNS
				).toPersistentList(),
			home = look.home,
			layout = look.layout,
			dates = look.dates,
			chosen = chosen,
			clipped = clipped,
			cursor = cursor,
			zoom = look.zoom,
			renamed = renamed,
			stops = stops,
			onPress = { hands.value.press(row.id, it) },
			onRelease = { hands.value.release(row.id) },
			onEvent = onEvent,
			modifier = draggingOf(row, renamed, hands, onEvent),
			// The row's menu over its name, and the space after it in the name's column; the other columns are the
			// listing's, whose menu is the folder's. While the name is typed over, the field's menu is the one there.
			nameMenu =
				if (renamed == null)
					Modifier.contextMenu(menus, { hands.value.menuOpening(row) }) { held ->
						hands.value.menuOf(row, held)
					}
				else
					Modifier,
			quiet = mark?.stale == true,
			trailing =
				read?.takeIf { mark != null }?.let { at ->
					{ RecentAgo(mark!!.at, at, ago, look.zoom) }
				},
		)
	}
}

/** A tile of the gallery, given what is shown of it alone, as a row of the list is ([ListedRow]). */
@Composable
private fun GalleryTile(
	row: Row,
	chosen: Boolean,
	clipped: Clipped?,
	cursor: Boolean,
	zoom: Float,
	renamed: String?,
	stops: Stops,
	menus: ContextMenus<BrowserEvent>,
	hands: androidx.compose.runtime.State<RowHands>,
	onEvent: (BrowserEvent) -> Unit,
) {
	Tile(
		row,
		row.path,
		chosen = chosen,
		clipped = clipped,
		cursor = cursor,
		zoom = zoom,
		renamed = renamed,
		stops = stops,
		onPress = { hands.value.press(row.id, it) },
		onRelease = { hands.value.release(row.id) },
		onEvent = onEvent,
		modifier =
			draggingOf(row, renamed, hands, onEvent).then(
				if (renamed == null)
					Modifier.contextMenu(menus, { hands.value.menuOpening(row) }) { held ->
						hands.value.menuOf(row, held)
					}
				else
					Modifier,
			),
	)
}

@Composable
private fun EntryRow(
	row: Row,
	columns: PersistentList<ColumnSetting>,
	home: Path,
	layout: ColumnLayout,
	dates: DateWidths,
	chosen: Boolean,
	cursor: Boolean,
	zoom: Float,
	renamed: String?,
	stops: Stops,
	onPress: (Press) -> Unit,
	onRelease: () -> Unit,
	onEvent: (BrowserEvent) -> Unit,
	modifier: Modifier = Modifier,
	/** How it is on the clipboard, where it is: what it is marked as, as the user says ([LocalClipMarks]). */
	clipped: Clipped? = null,
	nameMenu: Modifier = Modifier,
	/** Its name drawn as what is said about it is: a row of less account than those above it. */
	quiet: Boolean = false,
	/** What is drawn after its columns, in the row: what a page of its own says of each of its rows. */
	trailing: (@Composable RowScope.() -> Unit)? = null,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val rows = LocalRows.current
	val hover = remember { MutableInteractionSource() }
	val hovered by hover.collectIsHoveredAsState()
	val pressed by rememberUpdatedState(onPress)
	val shape = RoundedCornerShape(Radius.medium)
	val body =
		type.body.times(zoom).let {
			if (quiet)
				it.copy(color = palette.textMuted)
			else
				it
		}
	val muted = type.muted.times(zoom)
	val background =
		when {
			chosen -> palette.chosen
			hovered -> palette.hover
			else -> Color.Transparent
		}

	val marks = LocalClipMarks.current
	val icon = rowIconOf(rows, type) * zoom
	// What it shows faded, where it was cut: its icon and its text, never its fill, its ring or the icon on it that
	// says it was cut, so that a row cut and chosen is as plainly chosen as any.
	val faded = Modifier.alpha(fadeOf(clipped, marks))

	Row(
		modifier
			.alpha(if (row.hidden) 0.6f else 1f)
			.fillMaxWidth()
			.height(rowHeightOf(rows, type) * zoom)
			.background(background, shape)
			.ring(cursor, palette.focus, outset = 0.dp, width = 1.5.dp)
			.hoverable(hover)
			.pressing({ pressed(it) }, onRelease)
			.semantics { selected = chosen }
			.testTag("row:${row.name}")
			.padding(horizontal = ListingDims.edge),
		verticalAlignment = Alignment.CenterVertically,
	) {
		for (column in columns) {
			val cell =
				Modifier
					.width(
						layout.of(column.id),
					).padding(horizontal = ListingDims.cell)
					.then(faded)

			when (column.id) {
				// The row's menu over its name, and the space after it in the name's column.
				ColumnId.Name ->
					Row(
						Modifier
							.width(layout.of(column.id))
							.fillMaxHeight()
							.then(nameMenu)
							.padding(horizontal = ListingDims.cell),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = arrangementOf(column.aligned),
					) {
						Box {
							KindIcon(
								if (row.isFolder) Glyph.Folder else Glyph.File,
								palette.text,
								icon,
								faded,
								category = row.category,
							)
							// Over the icon's corner, and a little out past it, where it hides least of the icon.
							maxOf(icon * 0.6f, type.icon * 0.75f).let { badge ->
								ClipBadge(
									clipped,
									marks,
									badge,
									row.name,
									background.compositeOver(palette.surface),
									Modifier.align(Alignment.BottomEnd).offset(badge * 0.25f, badge * 0.15f),
								)
							}
						}
						Spacer(Modifier.width((Space.s + Space.xxs) * zoom))
						NameOf(
							row,
							renamed,
							body,
							stops,
							onEvent,
							Modifier
								.weight(
									1f,
									fill =
										renamed != null,
								).then(faded),
						)
					}
				ColumnId.Modified ->
					DateCell(
						row.modified,
						null,
						column.aligned,
						dates,
						muted,
						cell,
					)
				ColumnId.Deleted ->
					DateCell(
						row.deleted,
						null,
						column.aligned,
						dates,
						muted,
						cell,
					)
				ColumnId.Created ->
					when (val created = row.created) {
						is Created.At ->
							DateCell(
								created.time,
								null,
								column.aligned,
								dates,
								muted,
								cell,
							)
						// A dash where the file system keeps none; nothing, in a listing that does not say.
						Created.Unsaid -> DateCell(null, null, column.aligned, dates, muted, cell)
						Created.Unkept -> DateCell(null, "—", column.aligned, dates, muted, cell)
					}
				ColumnId.Location -> TextCell(whereOf(row, home), column.aligned, muted, cell)
				ColumnId.Type -> TextCell(row.type, column.aligned, muted, cell)
				// A figure at a time, each from the cells' cache: every size is drawn from the same ten.
				ColumnId.Size ->
					row.size?.text.orEmpty().let { size ->
						CellText(
							figuresOf(size).toPersistentList(),
							muted.tabular(),
							size,
							cell,
							textAlignOf(column.aligned),
						)
					}
				ColumnId.Extension ->
					TextCell(
						extensionOf(row.name).orEmpty(),
						column.aligned,
						muted,
						cell,
					)
			}
		}
		trailing?.invoke(this)
	}
}

@Composable
private fun RowScope.TextCell(
	text: String,
	align: Align,
	style: TextStyle,
	modifier: Modifier,
) {
	CellText(text, style, modifier, textAlignOf(align))
}

/**
 * A date as a row of a table: each of its parts in the width every row's same part fits ([widths]), a number at the end
 * of its width and a word at its start, its digits each as wide as the next, so that every row's day, month, year, hour
 * and minute line up under each other whatever the font; the date, then room, then its time. The whole sits as [align]
 * says. Nothing where there is no date, or [instead] where something stands for one.
 */
@Composable
private fun RowScope.DateCell(
	instant: Instant?,
	instead: String?,
	align: Align,
	widths: DateWidths,
	style: TextStyle,
	modifier: Modifier,
) {
	val format = LocalDateFormat.current
	val tabular = style.tabular()

	fun runsOf(parts: List<DatePart>, widths: List<Dp>, at: Instant): List<Run> =
		parts.mapIndexed { index, part ->
			Run(
				format.write(part, at),
				widths[index],
				if ((part as? DatePart.Field)?.numeric == true)
					TextAlign.End
				else
					TextAlign.Start,
			)
		}

	Row(
		modifier,
		horizontalArrangement = arrangementOf(align),
		verticalAlignment = Alignment.CenterVertically,
	) {
		when {
			// Its parts, the room between date and time, then the time's, drawn by one node from the cells' cache.
			instant != null ->
				CellText(
					(
						runsOf(format.dateParts, widths.date, instant) +
							Run("", widths.gap) +
							runsOf(format.timeParts, widths.time, instant)
					).toPersistentList(),
					tabular,
					format.write(instant),
				)
			instead != null -> CellText(instead, tabular)
		}
	}
}

/** One entry as a tile of the gallery: its picture, or its icon drawn large, and its name under it. */
@Composable
private fun Tile(
	row: Row,
	path: Path?,
	chosen: Boolean,
	clipped: Clipped?,
	cursor: Boolean,
	zoom: Float,
	renamed: String?,
	stops: Stops,
	onPress: (Press) -> Unit,
	onRelease: () -> Unit,
	onEvent: (BrowserEvent) -> Unit,
	modifier: Modifier = Modifier,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val hover = remember { MutableInteractionSource() }
	val hovered by hover.collectIsHoveredAsState()
	val pressed by rememberUpdatedState(onPress)
	val shape = RoundedCornerShape(Radius.large)
	val marks = LocalClipMarks.current
	// Its picture and its name faded, where it was cut; its fill, its ring and the icon on it never ([EntryRow]).
	val faded = Modifier.alpha(fadeOf(clipped, marks))
	val background =
		when {
			chosen -> palette.chosen
			hovered -> palette.hover
			else -> Color.Transparent
		}

	Column(
		modifier
			.alpha(if (row.hidden) 0.6f else 1f)
			.height(ListingDims.tileHeight * zoom)
			.background(background, shape)
			.ring(cursor, palette.focus, corner = Radius.large, outset = 0.dp, width = 1.5.dp)
			.hoverable(hover)
			.pressing({ pressed(it) }, onRelease)
			.semantics { selected = chosen }
			.testTag("row:${row.name}")
			.padding(Space.s),
		horizontalAlignment = Alignment.CenterHorizontally,
	) {
		// The name is drawn larger with the tile only so far, a size people read; the picture has the rest.
		val name = type.body.times(minOf(zoom, 1.5f))

		Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
			Picture(row, path, zoom, faded) { drawn ->
				// Over the corner of the icon or the picture as it is drawn, a little in from it.
				val badge = type.icon * 1.25f * zoom

				ClipBadge(
					clipped,
					marks,
					badge,
					row.name,
					background.compositeOver(palette.surface),
					Modifier
						.align(Alignment.Center)
						.offset(drawn.width / 2 - badge * 0.35f, drawn.height / 2 - badge * 0.35f),
				)
			}
		}
		Spacer(Modifier.height(Space.xs))
		NameOf(
			row,
			renamed,
			name,
			stops,
			onEvent,
			Modifier
				.fillMaxWidth()
				.height(
					with(LocalDensity.current) { name.lineHeight.toDp() * 2 },
				).then(faded),
			maxLines = 2,
			textAlign = TextAlign.Center,
		)
	}
}

/** How opaque an entry is drawn, as it is on the clipboard: faded, where it was cut and cut files are to fade. */
private fun fadeOf(clipped: Clipped?, marks: ClipMarks): Float =
	if (clipped == Clipped.Cut && marks.cutFades)
		CUT_FADE
	else
		1f

/** How opaque a file cut is drawn, where cut files fade: as other file managers draw one, plainly there but on its way. */
private const val CUT_FADE = 0.45f

/**
 * The icon that says an entry is on the clipboard, put where [modifier] says over what it marks (its icon, or its
 * tile's picture), [size] large on a disc of what is behind the entry ([ground]), which sets it off from what it is
 * over: grey scissors where it was cut, a quiet blue copy where it was copied. Nothing, where it is neither, or the
 * user would not have that marked.
 */
@Composable
private fun ClipBadge(
	clipped: Clipped?,
	marks: ClipMarks,
	size: Dp,
	name: String,
	ground: Color,
	modifier: Modifier,
) {
	val palette = LocalPalette.current
	val shown = clipped ?: return
	val glyph =
		when (shown) {
			Clipped.Cut -> Glyph.Cut.takeIf { marks.cutIcon }
			Clipped.Copied -> Glyph.Copy.takeIf { marks.copyIcon }
		} ?: return

	Box(
		modifier
			.size(size)
			.background(ground, CircleShape)
			.testTag("clipped:${shown.name.lowercase()}:$name"),
		contentAlignment = Alignment.Center,
	) {
		GlyphIcon(
			glyph,
			if (shown == Clipped.Cut)
				palette.clipCut
			else
				palette.clipCopy,
			size * 0.8f,
		)
	}
}

/**
 * The picture of [row]: a small picture of the file (LocalThumbnails: an image's own, or the thumbnail the desktop's
 * programs share of anything else), made on an IO thread while its icon is shown, at a size for how large it is
 * drawn; or the icon alone, for a file with neither. The picture or the icon is drawn as [shown] says; then, over it,
 * what [over] draws, told how large the picture or the icon is drawn, in the middle of its room.
 */
@Composable
private fun Picture(
	row: Row,
	path: Path?,
	zoom: Float,
	shown: Modifier = Modifier,
	over: @Composable BoxScope.(DpSize) -> Unit = {},
) {
	val palette = LocalPalette.current
	val thumbnails = LocalThumbnails.current
	val pictured = LocalPictured.current
	// An entry of a place is nowhere on disk to be drawn from: its icon alone. A folder has no picture; and no file
	// has, where pictures are not to be shown.
	val drawable = pictured && path != null && !row.isFolder

	BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
		// Made for the longer side of its room, so that it is as sharp as it is drawn.
		val side = maxOf(constraints.maxWidth, constraints.maxHeight)

		// The picture is its file's: a tile shown for another file (a row of another listing known by the same identity,
		// as a search's first result and the next search's are) starts without one, rather than keeping the last file's.
		// For the same file, the last picture stays while one for a new size or a new version of it is made.
		val picture by key(path) {
			produceState<ImageBitmap?>(null, row.modified, Thumbnails.sideFor(side), drawable) {
				value =
					if (drawable)
						thumbnails.of(path, row.modified, side, row.size?.value)
					else
						null
			}
		}

		val drawn =
			when (val image = picture) {
				null ->
					minOf(64.dp * zoom, minOf(maxWidth, maxHeight) * 0.8f)
						.also { size ->
							KindIcon(
								if (row.isFolder) Glyph.Folder else Glyph.File,
								palette.text,
								size,
								shown,
								category = row.category,
							)
						}.let { DpSize(it, it) }
				else -> {
					Image(
						image,
						contentDescription = row.name,
						modifier = shown.fillMaxSize().testTag("picture:${row.name}"),
						contentScale = ContentScale.Inside,
					)

					// As large as it is, or as fits its room where it is larger: what drawing it inside comes to.
					val fit =
						minOf(
							1f,
							constraints.maxWidth.toFloat() / image.width,
							constraints.maxHeight.toFloat() / image.height,
						)

					with(LocalDensity.current) {
						DpSize((image.width * fit).toDp(), (image.height * fit).toDp())
					}
				}
			}

		over(drawn)
	}
}

/** What the listing says where it has no rows to show, and why: a [glyph] for what is so, its [title], and [detail]. */
@Composable
private fun Message(glyph: Glyph, title: String, detail: String?) =
	EmptyState(glyph, title, detail, Modifier.fillMaxSize())

// ---- the footer: the name, the filter, the buttons -----------------------------------------------------------

@Composable
private fun Footer(state: BrowserState, stops: Stops, onEvent: (BrowserEvent) -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val saving = state.choosing is Choosing.SaveAs

	Column(
		Modifier
			.fillMaxWidth()
			.background(palette.window)
			.padding(horizontal = Space.l, vertical = Space.m),
		verticalArrangement = Arrangement.spacedBy(Space.m),
	) {
		Row(
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(Space.m),
		) {
			Text(
				if (state.choosing is Choosing.Folder)
					"Folder"
				else
					"Name",
				style = type.body,
			)
			Field(
				state.nameField,
				{ onEvent(BrowserEvent.Named(it)) },
				Modifier.weight(1f).testTag("name"),
				hint = state.nameHint,
				focus = stops.name,
				// Saving, the name is selected without its extension, so that typing replaces only the name.
				selecting = {
					if (saving)
						TextRange(0, it.lastIndexOf('.').takeIf { dot -> dot > 0 } ?: it.length)
					else
						TextRange(0, it.length)
				},
				onKey = {
					val accepting = it.type == KeyEventType.KeyDown && it.isEnter

					if (accepting)
						onEvent(BrowserEvent.Accepted)

					accepting
				},
			)
			// The asking application's filters, where it offers a choice of them; a folder picker shows no files.
			if (state.choosing !is Choosing.Folder && state.filters.size > 1)
				Filters(state.offered, onEvent)
		}
		Row(verticalAlignment = Alignment.CenterVertically) {
			StatusLine(state, Modifier.weight(1f))
			ButtonRow(
				Act(state.accept.label, "accept", state.accept.enabled) {
					onEvent(BrowserEvent.Accepted)
				},
				Modifier.width(IntrinsicSize.Max),
				secondary =
					listOf(
						Act("Cancel", "cancel") {
							onEvent(BrowserEvent.Cancelled)
						},
					).toPersistentList(),
			)
		}
	}
}

/**
 * The filters offered, to choose one from: typed into, by what one is called or an extension of it (`png`); and,
 * where there is more to offer than the application's own, a button that offers it and those usually chosen (as a
 * save is usually saved as a picture, where the application would have it saved as its own document).
 */
@Composable
private fun Filters(offered: Offered, onEvent: (BrowserEvent) -> Unit) {
	Row(
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.xs),
	) {
		ComboBox(
			persistentListOf(OptionGroup(offered.filters)),
			offered.using,
			{ it.label },
			Modifier.width(240.dp),
			tag = "filter",
			hint = "File type",
			terms = { listOf(it.label) + it.extensions },
		) { onEvent(BrowserEvent.Filtered(it)) }
		if (offered.quick.size > 1)
			MenuButton(
				Glyph.Recents,
				"Usual file types",
				{
					menu {
						offered.quick.forEachIndexed { index, filter ->
							radio(filter.label, filter == offered.using, filter)
							// The application's own, then those usually chosen.
							if (index == 0)
								separator()
						}
					}
				},
				{ onEvent(BrowserEvent.Filtered(it)) },
				Modifier.testTag("usual-filters"),
			)
	}
}

/** An explorer's foot: the status line alone, as a file manager's is. */
@Composable
private fun StatusBar(state: BrowserState) {
	val type = LocalType.current

	Row(
		Modifier
			.fillMaxWidth()
			.background(LocalPalette.current.window)
			.height(type.row)
			.padding(horizontal = Space.l),
		verticalAlignment = Alignment.CenterVertically,
	) {
		StatusLine(state, Modifier.weight(1f))
	}
}

/**
 * The status line: what [statusOf] says, and, before it, a spinner while the listing waits for something
 * ([BrowserState.wait]) and has waited a moment ([Wait.GRACE_MILLIS]). A wait shorter than that says nothing.
 */
@Composable
private fun StatusLine(state: BrowserState, modifier: Modifier = Modifier) {
	val type = LocalType.current
	// What a text search's command is still finding is waited for too.
	val waiting = state.wait != null || state.text?.running != null

	val waited by produceState(false, waiting) {
		value = false
		if (waiting) {
			delay(Wait.GRACE_MILLIS)
			value = true
		}
	}

	Row(
		modifier,
		horizontalArrangement = Arrangement.spacedBy(Space.s),
		verticalAlignment = Alignment.CenterVertically,
	) {
		if (waiting && waited)
			Box(Modifier.testTag("waiting")) {
				Spinner(LocalPalette.current.textMuted, STATUS_SPINNER, stroke = 2.dp)
			}

		// What a search finds while the index is being read through is what has been read so far: said beside it,
		// and not said at all while the index is as the disk is.
		val reading = LocalIndexReading.current.takeIf { state.listing is Listing.Found }
		// Worked out again only as what is chosen, or the rows (a result's size read), change: everything chosen of a
		// million results is not summed again at every move of the cursor.
		val chosen = state.choosing.rows
		val size = remember(chosen, state.rows) { state.rows.chosenSize(chosen) }

		Text(
			statusOf(state, waited, size) +
				(reading?.let { "  ·  ${it.said()}; results may be incomplete" } ?: ""),
			style = type.muted,
			maxLines = 1,
			overflow = TextOverflow.Ellipsis,
			modifier = Modifier.weight(1f).testTag("status"),
		)
	}
}

/** How large the status line's spinner is: as its text is tall. */
private val STATUS_SPINNER = 14.dp

/**
 * How many rows are shown (of how many, where some are left out) and how many chosen, with what the files chosen take
 * ([size]), as the status line says it; of a search's results, what they are being put in order by, where they wait
 * for that. What is waited for is said only once it has been [waited] for a moment.
 */
internal fun statusOf(
	state: BrowserState,
	waited: Boolean,
	size: ChosenSize? = state.rows.chosenSize(state.choosing.rows),
): String {
	state.system?.let { return statusOf(it) }
	state.text?.let { return textStatus(it) }

	val shown = state.rows.size
	val chosen = state.choosing.rows.size
	val entries = state.entryCount
	val found = state.listing as? Listing.Found
	val noun =
		if (found == null)
			"item"
		else
			"result"

	val items =
		if (entries == 1)
			"1 $noun"
		else
			"${"%,d".format(entries)} ${noun}s"

	val ordering =
		(state.wait as? Wait.Ordering)
			?.takeIf { waited }
			?.let { "sorting by ${state.kind.labelOf(it.column).lowercase()}…" }

	val counted =
		if (shown == entries)
			items
		else
			"$shown of $items"

	// The watched commands under way, by what each is called: "Extract here…".
	val running =
		state.running
			.takeIf { it.isNotEmpty() }
			?.joinToString(", ", postfix = "…") { it.task.label.removeSuffix("…") }

	return listOfNotNull(
		if (state.listing is Listing.Reading)
			"Loading…".takeIf { waited }
		else
			counted,
		("$chosen selected" + size?.let { " (${it.said})" }.orEmpty()).takeIf {
			chosen > 0 && state.listing !is Listing.Reading
		},
		ordering.takeIf { state.listing !is Listing.Reading },
		running,
	).joinToString("  ·  ")
}

// ---- notices -------------------------------------------------------------------------------------------------

/** What a notice says, and the words on its buttons: [no] for a notice that asks, null for one that only tells. */
@Immutable
private data class Words(
	val title: String,
	val detail: String,
	val yes: String,
	val no: String?,
)

private fun wordsOf(notice: Notice): Words =
	when (notice) {
		is Notice.NotFound ->
			Words(
				"Can't find “${notice.text}”",
				"Check the name and try again.",
				"OK",
				null,
			)
		is Notice.NotAFolder ->
			Words(
				"“${notice.text}” is a file",
				"Select a folder, or enter a folder's path.",
				"OK",
				null,
			)
		is Notice.Replace ->
			Words(
				"“${notice.path.name}” already exists",
				"Do you want to replace it? Its current contents will be lost.",
				"Replace",
				"Cancel",
			)
		is Notice.ConfirmErase ->
			Words(
				"Delete ${erasedOf(notice.erasing)} permanently?",
				listOfNotNull(
					notice.noTrash?.let { "It can't be moved to the trash: $it." },
					"This can't be undone.",
				).joinToString(" "),
				"Delete permanently",
				"Cancel",
			)
		is Notice.Trouble -> Words(notice.doing, notice.detail, "OK", null)
		is Notice.NoFolder ->
			Words(
				"Can't save in search results",
				"To save “${notice.text}”, select a result to save next to, or enter a full path.",
				"OK",
				null,
			)
		is Notice.Asking -> Words(notice.prompt, "", "OK", "Cancel")
		is Notice.NamingAlias -> Words("Save as alias", "", "Save", "Cancel")
		is Notice.ConfirmAction -> Words(notice.label, notice.question, notice.label, "Cancel")
		is Notice.ConfirmRevert -> {
			val what = countOf(notice.moving.moves.map { it.from })
			val size = sizeOf(notice.moving.carried)

			if (notice.again)
				Words(
					"Redo moving $what?",
					"This copies $size to another volume again, which may take a while.",
					"Redo move",
					"Cancel",
				)
			else
				Words(
					"Undo moving $what?",
					"This copies $size back to the volume it came from, which may take a while.",
					"Undo move",
					"Cancel",
				)
		}
		is Notice.PastingFile -> Words("Paste as file", "", "Save", "Cancel")
	}

/** How long a command runs before it is shown as running: one that is done at once shows nothing. */
private const val WORK_SHOWN_AFTER = 350L

/**
 * A command under way, over the browser, once it has run for a moment: what it is, that it is running, the last lines
 * it wrote, and a button that stops it (as Escape does). It goes when the command ends. The browser behind it is not
 * waiting on the command, which runs elsewhere; it is only not to be changed under it.
 */
@Composable
private fun WorkLayer(work: Work, onEvent: (BrowserEvent) -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val button = remember { FocusRequester() }
	var shown by remember(work.task) { mutableStateOf(false) }

	LaunchedEffect(work.task) {
		delay(WORK_SHOWN_AFTER)
		shown = true
	}

	if (!shown)
		return

	Modal(
		work.task.label.removeSuffix("…") + "…",
		onDismiss = { onEvent(BrowserEvent.Stopped(work.task)) },
		outside = false,
		tag = "work",
		focus = button,
		leading = { Spinner(palette.accent, type.icon) },
		buttons = {
			ButtonRow(
				null,
				secondary =
					listOf(
						Act(if (work.stopping) "Stopping…" else "Cancel", "stop", !work.stopping, button) {
							onEvent(BrowserEvent.Stopped(work.task))
						},
					).toPersistentList(),
			)
		},
	) {
		// How far files being carried have come: how much of it all, and which is being carried now.
		when (val progress = work.progress) {
			null -> Unit
			Progress.Measuring ->
				Text("Counting…", style = type.body, modifier = Modifier.testTag("work-progress"))
			is Progress.Along -> {
				Text(
					when (progress) {
						is Progress.Carried -> "${sizeOf(progress.done)} of ${sizeOf(progress.of)}"
						is Progress.Counted -> "${progress.done} of ${progress.of} items"
					},
					style = type.body,
					modifier = Modifier.testTag("work-progress"),
				)
				ProgressBar(progress.fraction, Modifier.testTag("work-bar"))
				Text(
					progress.name,
					style = type.muted,
					maxLines = 1,
					overflow = TextOverflow.MiddleEllipsis,
					modifier = Modifier.testTag("work-on"),
				)
			}
		}
		// The last lines it wrote, the latest last, in the room they are given.
		if (work.said.isNotEmpty())
			Text(
				work.said.takeLast(WORK_LINES).joinToString("\n"),
				style = type.mono,
				maxLines = WORK_LINES,
				overflow = TextOverflow.Ellipsis,
				modifier =
					Modifier
						.fillMaxWidth()
						.background(palette.sunken, RoundedCornerShape(Radius.medium))
						.padding(Space.m)
						.testTag("work-said"),
			)
	}
}

/** How many of a command's last lines are shown while it runs. */
private const val WORK_LINES = 8

/**
 * A notice, over the picker and in front of the keyboard: it takes the keyboard to its first button, Escape puts it
 * away, and nothing behind it can be reached until it is answered.
 */
@Composable
private fun NoticeLayer(notice: Notice, onEvent: (BrowserEvent) -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val words = wordsOf(notice)
	val first = remember { FocusRequester() }
	val asks = words.no != null
	// Deleting for good that was not what was asked for starts with the keyboard on the way out of it, so Enter alone
	// does nothing; what was asked for outright starts on Yes.
	val wary = (notice as? Notice.ConfirmErase)?.wary == true
	// What is answered by typing starts with the keyboard where it is typed.
	val typed =
		notice is Notice.Asking || notice is Notice.NamingAlias || notice is Notice.PastingFile
	val trouble = notice is Notice.Trouble || notice is Notice.ConfirmErase

	Modal(
		words.title,
		onDismiss = { onEvent(BrowserEvent.Dismissed) },
		width =
			when (notice) {
				is Notice.Trouble -> ModalWidth.Large
				// Room for the picture or the text it shows.
				is Notice.PastingFile -> ModalWidth.Medium
				else -> ModalWidth.Small
			},
		tag = "notice",
		focus = first,
		leading =
			trouble.takeIf { it }?.let {
				{
					GlyphIcon(
						Glyph.Warning,
						palette.dangerText,
						type.icon * 1.2f,
					)
				}
			},
		buttons = {
			ButtonRow(
				Act(
					words.yes,
					"yes",
					// An alias is saved only once it can be one, and a file once it has a name it can have.
					enabled =
						when (notice) {
							is Notice.NamingAlias -> notice.problem == null
							is Notice.PastingFile -> notice.problem == null
							else -> true
						},
					focus = first.takeIf { !typed && !wary },
				) {
					onEvent(
						if (asks)
							BrowserEvent.Confirmed
						else
							BrowserEvent.Dismissed,
					)
				},
				secondary =
					listOfNotNull(
						words.no?.let {
							Act(it, "no", focus = first.takeIf { wary }) { onEvent(BrowserEvent.Dismissed) }
						},
					).toPersistentList(),
				// What failed, and why, copied whole, to be pasted where it is wanted.
				aside =
					listOfNotNull(
						(notice as? Notice.Trouble)?.let {
							Act(
								"Copy",
								"copy",
							) { onEvent(BrowserEvent.CopiedText("${it.doing}\n\n${it.detail}")) }
						},
					).toPersistentList(),
				danger = wary,
			)
		},
	) {
		// Why something failed can be all a command wrote: in a box of its own, which scrolls, the end in sight.
		if (notice is Notice.Trouble && words.detail.lines().size > 2) {
			val scroll = rememberScrollState()

			LaunchedEffect(words.detail) { scroll.scrollTo(scroll.maxValue) }
			ScrollArea(
				Modifier
					.fillMaxWidth()
					.heightIn(max = 280.dp)
					.background(palette.sunken, RoundedCornerShape(Radius.medium)),
				state = scroll,
				padding = PaddingValues(Space.m),
			) {
				SelectionContainer {
					Text(
						words.detail,
						style = type.mono,
						modifier = Modifier.fillMaxWidth().testTag("failure"),
					)
				}
			}
		} else if (words.detail.isNotEmpty())
			SelectionContainer {
				Text(words.detail, style = type.body, modifier = Modifier.testTag("notice-detail"))
			}

		/** Enter, pressed where an answer is typed: the answer given, as the button gives it. */
		fun entered(key: KeyEvent): Boolean =
			(key.type == KeyEventType.KeyDown && key.isEnter).also {
				if (it)
					onEvent(BrowserEvent.Confirmed)
			}

		// A line an action asks for: typed here, Enter giving it as the button does.
		if (notice is Notice.Asking)
			Field(
				notice.text,
				{ onEvent(BrowserEvent.AnswerTyped(it)) },
				Modifier.fillMaxWidth().testTag("answer"),
				focus = first,
				onKey = ::entered,
			)
		if (notice is Notice.NamingAlias)
			NamingAlias(notice, first, ::entered) { onEvent(BrowserEvent.AnswerTyped(it)) }
		if (notice is Notice.PastingFile)
			PastingFile(notice, first, ::entered, onEvent)
	}
}

/**
 * What asks for an alias's name: the name, typed before the `@` it is used with, as the aliases' own page shows one;
 * under it the search it would stand for, as a search's field colours it; and, while it cannot be saved, why, in
 * that page's words.
 */
@Composable
private fun NamingAlias(
	notice: Notice.NamingAlias,
	focus: FocusRequester,
	onKey: (KeyEvent) -> Boolean,
	onName: (String) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val problem = notice.problem
	val query =
		remember(notice.query, notice.among, palette) {
			colouredQuery(notice.query, notice.among, palette)
		}

	/** What is wrong, said under what it is wrong with. */
	@Composable
	fun Said(problem: AliasProblem) =
		Text(
			problem.message,
			// A name not yet typed is not a mistake.
			style =
				if (problem == AliasProblem.Unnamed)
					type.muted
				else
					type.muted.copy(color = palette.dangerText),
			modifier = Modifier.testTag("alias-problem"),
		)

	Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
		Field(
			notice.name,
			onName,
			Modifier.fillMaxWidth().testTag("alias-name"),
			hint = "name",
			trailing = Glyph.At,
			focus = focus,
			onKey = onKey,
			style = type.mono,
		)
		problem?.takeIf { it.ofName }?.let { Said(it) }
		Text(
			query,
			style = type.mono,
			maxLines = 3,
			overflow = TextOverflow.Ellipsis,
			modifier =
				Modifier
					.fillMaxWidth()
					.background(palette.sunken, RoundedCornerShape(Radius.medium))
					.padding(Space.m)
					.testTag("alias-query"),
		)
		problem?.takeUnless { it.ofName }?.let { Said(it) }
	}
}

/** The rows the listing is laid out inside of, from its edges. */
private val LIST_INSET = Space.xs
