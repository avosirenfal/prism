package prism.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import java.nio.file.Path
import kotlin.math.roundToInt
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import prime.appearance.Theme
import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.Keyboard
import prime.keys.Rebinding
import prime.keys.Scope
import prime.keys.mouseChords
import prime.settings.SettingsFrame
import prime.ui.Act
import prime.ui.ButtonRow
import prime.ui.Card
import prime.ui.CardInsets
import prime.ui.CardItem
import prime.ui.Changer
import prime.ui.CheckBox
import prime.ui.Chip
import prime.ui.ComboBox
import prime.ui.Dims
import prime.ui.Divider
import prime.ui.EmptyState
import prime.ui.Field
import prime.ui.Glyph
import prime.ui.GlyphIcon
import prime.ui.Labelled
import prime.ui.LazyScrollArea
import prime.ui.ListHeading
import prime.ui.ListRow
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.Moving
import prime.ui.OptionGroup
import prime.ui.Radio
import prime.ui.Radius
import prime.ui.ReorderableColumn
import prime.ui.ScrollArea
import prime.ui.ScrollSpeed
import prime.ui.Section
import prime.ui.Segmented
import prime.ui.Select
import prime.ui.SettingRow
import prime.ui.Slider
import prime.ui.Space
import prime.ui.Stepper
import prime.ui.Switch
import prime.ui.Tabs
import prime.ui.TextPart
import prime.ui.Tone
import prime.ui.ToolButton
import prime.ui.Typography
import prime.ui.rememberChanger
import prime.ui.rememberPart
import prime.ui.systemFontFamilies
import prime.ui.tabular
import prime.window.GraphicsReport
import prime.window.ScrollDirection
import prime.window.WindowLocals
import prism.browser.Action
import prism.browser.Actions
import prism.browser.BindLayer
import prism.browser.Bound
import prism.browser.Commands
import prism.browser.Editor
import prism.browser.EditorOption
import prism.browser.Finder
import prism.browser.IndexSource
import prism.browser.Keymap
import prism.browser.Notice
import prism.browser.ProcessCommands
import prism.browser.Sidebar
import prism.browser.World
import prism.browser.browserBindings
import prism.browser.clipCopy
import prism.browser.clipCut
import prism.desktop.SessionEnvironment
import prism.desktop.TerminalChoice
import prism.desktop.TerminalCommand
import prism.desktop.TerminalOption
import prism.desktop.TerminalOptions
import prism.preferences.Align
import prism.preferences.AppKey
import prism.preferences.ClipMarks
import prism.preferences.ColumnId
import prism.preferences.DateFormat
import prism.preferences.Filters
import prism.preferences.JumpPause
import prism.preferences.Kind
import prism.preferences.Layout
import prism.preferences.ListingKind
import prism.preferences.Look
import prism.preferences.Order
import prism.preferences.Role
import prism.preferences.Rows
import prism.preferences.Sort
import prime.ui.Page as PageLayout

/*
 * The preferences window. Its edits are one value ([Settings]) that the window replaces with each change and applies
 * when the user does; the window only draws it and says what was done to it. Its pages are made of the layouts every
 * window of prism is (layout.kt): a page of sections, each a card of rows, each row a setting and its control.
 *
 * On the bindings page, a binding clicked waits for a chord: whatever is pressed next, a key with what modifiers are
 * held, or a mouse button (middle, back or forward), is taken; Escape stops waiting instead.
 */

/**
 * The preferences window over [settings], each change reported to [onChange]: applied by [onApply], and left by
 * [onClose] (the Close button: Escape stops what the window is doing, and never leaves it).
 * The Renderer page shows [graphics] (while it is looked at, null), and copies its report by [onCopy]. The Context
 * menus page decides the user's actions in [world], as the menus it shows would. The keys for undo and redo, wherever
 * nothing that has the keyboard takes them (a field's own typing), are [onUndo] and [onRedo]. An action or a text
 * search tried out from the window that edits it is run by [commands]. The Thumbnails page shows what [thumbnails]
 * says of the thumbnails kept, and changes the folder they are kept in through [onRelocate], at once: what is asked
 * or shown meanwhile is [relocating].
 */
@Composable
fun SettingsView(
	settings: Settings,
	onChange: (Settings) -> Unit,
	onApply: () -> Unit,
	onClose: () -> Unit,
	terminalPreview: (TerminalChoice, List<String>?) -> TerminalCommand = { _, _ ->
		TerminalCommand.Failed("a terminal", "No desktop session is available.")
	},
	terminals: TerminalOptions = TerminalOptions.NONE,
	graphics: GraphicsReport? = null,
	onCopy: (String) -> Unit = {},
	/** What the window's actions are tried in: by default, one that knows nothing, the same one for as long as it is open. */
	world: World = remember { World.Bare(Path.of(System.getProperty("user.home"))) },
	onUndo: () -> Unit = {},
	onRedo: () -> Unit = {},
	commands: Commands = ProcessCommands,
	/** The index searched here, which the Indexing page rebuilds and monitors where it can; null where there is none. */
	index: Finder? = null,
	/** Where the index comes from, as the Indexing page says it; null where nothing says, and the page shows no index. */
	source: IndexSource? = index?.let { IndexSource.Daemon(null) },
	/** What shows a file in a window of its folder: the index's, from the Indexing page. */
	onShowFile: (Path) -> Unit = {},
	/** What the running prism says of its thumbnails, which the Thumbnails page shows. */
	thumbnails: ThumbnailFacts = ThumbnailFacts(),
	/** What is being asked or done about a change of the thumbnails' folder, drawn over the pages. */
	relocating: Relocating? = null,
	/** A change of the thumbnails' folder asked for, which is made at once and not when the window applies. */
	onRelocate: (Relocate) -> Unit = {},
	/** The sidebar the windows show, whose places' keys the bindings page binds: its drives, and its folders' names. */
	sidebar: Sidebar = Keymap.DEFAULT.sidebar,
	/** What a program is called, by its key: as its desktop entry names it. */
	program: (AppKey) -> String = AppKey::id,
	/** The session's environment, where the editor found is looked for (`VISUAL`, `EDITOR`). */
	environment: (String) -> String? = SessionEnvironment::get,
) {
	// The keys as they are applied, not as the bindings page is changing them.
	val bindings = remember(settings.base) { browserBindings(settings.base) }
	val filter = remember { FocusRequester() }
	// What every page changes the settings by, made to them as they are when each change is: the same one for as long
	// as the window is open, so a page is not composed again for every change to settings it does not show.
	val change = rememberChanger(settings, onChange)

	SettingsFrame(
		Page.entries.toPersistentList(),
		settings.page,
		Page::label,
		::glyphOf,
		onPage = { page -> change { it.copy(page = page) } },
		rebinding = settings.rebound.takeIf { settings.page == Page.Bindings },
		onRebinding = { rebinding -> change { it.rebound(rebinding, sidebar) } },
		changed = settings.changed,
		onApply = onApply,
		onClose = onClose,
		undo = bindings.of(Action.Undo).toPersistentList(),
		redo = bindings.of(Action.Redo).toPersistentList(),
		onUndo = onUndo,
		onRedo = onRedo,
		filter = filter,
		blocked = settings.blocked,
		// Leaving is the window's Close: Escape, pressed once too often to stop waiting for a key, loses nothing.
		onEscape = null,
		finds = settings.page in setOf(Page.Bindings, Page.Actions, Page.Searches),
	) { page ->
		when (page) {
			Page.Display -> DisplayPage(settings, change)
			Page.Renderer -> RendererPage(graphics, onCopy)
			Page.Layout -> LayoutPage(settings, change)
			Page.Menus -> MenusPage(settings, world, change)
			Page.Programs ->
				ProgramsPage(settings, change, terminalPreview, terminals, world, environment)
			Page.Input -> InputPage(settings, change)
			Page.Bindings -> ExplorerBindingsPage(settings, filter, change, sidebar, program)
			Page.Aliases ->
				AliasesPage(
					settings.aliasing,
					change.rememberPart(Settings::aliasing) { copy(aliasing = it) },
				)
			Page.Indexing ->
				ExcludingPage(
					settings.excluding,
					settings.indexing,
					{ indexing -> change { it.copy(indexing = indexing) } },
					index,
					source,
					onCopy,
					onShowFile,
					change.rememberPart(Settings::excluding) { copy(excluding = it) },
				)
			Page.Thumbnails ->
				ThumbnailsPage(
					settings.thumbnailing,
					thumbnails,
					onRelocate,
					change.rememberPart(Settings::thumbnailing) { copy(thumbnailing = it) },
				)
			Page.Actions -> ScriptsPage(ScriptKind.Action, settings, world, filter, change)
			Page.Searches -> ScriptsPage(ScriptKind.Search, settings, world, filter, change)
		}
	}
	// Whatever is open over the pages of actions and text searches: one being made, changed or moved.
	ActingModals(settings, world, commands, change)
	RelocatingModal(relocating, onRelocate)
}

/**
 * The explorer's bindings page: an explorer's keys; on its next tab, a picker's, which are an explorer's until pickers
 * are given their own; and on its last, the keys of the sidebar's places ([SidebarKeys]). A key given an action is taken
 * from the places as particular as it, where both are heard; one outweighed somewhere by a place is marked, and says
 * where. A place's key is bound in the window that binds one, over the page.
 */
@Composable
private fun ExplorerBindingsPage(
	settings: Settings,
	filter: FocusRequester,
	change: Changer<Settings>,
	sidebar: Sidebar,
	program: (AppKey) -> String,
) {
	val keymap =
		remember(
			settings.rebinding.bindings,
			settings.picking?.bindings,
			settings.quick,
			sidebar,
		) {
			settings.keymap(sidebar)
		}

	val pickers = settings.keys == KeyTab.Picker
	// What the window that binds a key is open for, over the page.
	var binding by remember { mutableStateOf<Bound?>(null) }

	BindingsPage(
		settings.rebound,
		filter,
		// Rebound only while this page is open, and only on it: there is something to change whenever it is changed.
		change =
			change.rememberPart({
				it.rebound ?: error("keys are rebound only on their page")
			}, { now, rebinding -> now.rebound(rebinding, sidebar) }),
		empty = {
			if (settings.keys == KeyTab.Sidebar)
				SidebarKeys(
					keymap,
					program,
					onBind = { binding = it },
					onRemove = {
						bound,
						chord,
						->
						change { it.keyed(it.keymap(sidebar).unbinding(bound, chord)) }
					},
				)
			else
				EmptyState(
					Glyph.Keyboard,
					"Pickers use the explorer's shortcuts",
					"Turn on separate shortcuts to change them.",
					Modifier.fillMaxSize(),
				)
		},
		overriddenOf = {
			action,
			chord,
			->
			overriddenOf(keymap, Bound.Acting(action, pickers), chord, program)
		},
	) {
		Tabs(
			KeyTab.entries.toPersistentList(),
			settings.keys,
			KeyTab::label,
			Modifier.testTag("key-tabs"),
		) { change { current -> current.copy(keys = it) } }
		if (settings.keys == KeyTab.Picker)
			Card {
				SettingRow(
					"Separate shortcuts for pickers",
					description = "When off, file pickers use the explorer's shortcuts.",
				) {
					Switch(settings.picking != null, Modifier.testTag("picker-keys-own")) { own ->
						change { it.pickersOwn(own) }
					}
				}
			}
	}
	binding?.let { bound ->
		BindLayer(bound, keymap, program) { made ->
			made?.let { change { it.keyed(made) } }
			binding = null
		}
	}
}

/**
 * How the wheel, and a touchpad, scroll every window: which way, as the system is set or the other way; and how far,
 * as so many times the usual three rows a notch, slid along from a quarter to three times.
 */
@Composable
private fun InputPage(settings: Settings, change: Changer<Settings>) {
	PageLayout(
		"Input",
	) {
		Section(
			"Scrolling",
			description =
				"How the mouse wheel and the touchpad scroll lists and pages in every window.",
		) {
			Card {
				SettingRow(
					"Reverse scroll direction",
					description = "Scroll the opposite way to the system's setting.",
				) {
					Switch(
						settings.scrolling == ScrollDirection.Reversed,
						Modifier.testTag("scroll-reversed"),
					) {
						change { current ->
							current.copy(
								scrolling =
									if (it)
										ScrollDirection.Reversed
									else
										ScrollDirection.AsTheSystem,
							)
						}
					}
				}
				SettingRow(
					"Scroll sensitivity",
					description =
						"How far a notch of the wheel, or a swipe, scrolls. 100 % is three rows a notch.",
				) {
					Text(
						percentOf(settings.scrollSpeed),
						style = LocalType.current.body.tabular(),
						modifier = Modifier.testTag("scroll-speed-shown"),
					)
					Slider(
						ScrollSpeed.ALL.toPersistentList(),
						settings.scrollSpeed,
						tag = "scroll-speed",
					) { change { current -> current.copy(scrollSpeed = it) } }
				}
			}
		}
	}
}

/** A pause as the Display page says it: in seconds, "1.5 s". */
private fun secondsOf(pause: JumpPause): String =
	"${pause.seconds.toString().removeSuffix(".0")} s"

/** A speed as the Input page says it: as a percentage of the usual, "150 %". */
private fun percentOf(speed: ScrollSpeed): String =
	"${(speed.times * 100).roundToInt()} %"

/** The glyph a page is listed by. */
private fun glyphOf(page: Page): Glyph =
	when (page) {
		Page.Display -> Glyph.Desktop
		Page.Renderer -> Glyph.Chip
		Page.Layout -> Glyph.ViewList
		Page.Menus -> Glyph.Menu
		Page.Programs -> Glyph.Terminal
		Page.Input -> Glyph.Mouse
		Page.Bindings -> Glyph.Keyboard
		Page.Aliases -> Glyph.At
		Page.Indexing -> Glyph.Filter
		Page.Thumbnails -> Glyph.Pictures
		Page.Actions -> Glyph.Bolt
		Page.Searches -> Glyph.Search
	}

/** What each part's text is, as the Display page says it. */
private fun descriptionOf(part: TextPart): String =
	when (part) {
		TextPart.General -> "Toolbar, sidebar and dialogs"
		TextPart.Content -> "Rows and gallery tiles"
		TextPart.Menus -> "Context menus and the window menu"
	}

/**
 * How things are drawn: each part's font and size; the list's rows, and how long the letters typed into it to jump
 * to a name last; how large a new window's listing is drawn, and the sidebar; and how dates are written.
 */
@Composable
private fun DisplayPage(settings: Settings, change: Changer<Settings>) {
	val type = LocalType.current
	val typography = settings.typography
	val scales = settings.scales
	val families = remember { listOf<String?>(null) + systemFontFamilies() }

	fun typed(typography: Typography) = change { it.copy(typography = typography) }

	PageLayout(
		"Display",
	) {
		Section(
			"Text",
			description = "Font and size for each part of a window.",
		) {
			Card {
				TextPart.entries.forEach { part ->
					val points = typography.pointsOf(part)

					SettingRow(part.label, description = descriptionOf(part)) {
						Select(
							families.toPersistentList(),
							typography[part].family,
							{ it ?: "Default font" },
							Modifier.width(220.dp).testTag("font:${part.label}"),
						) { typed(typography.with(part, typography[part].copy(family = it))) }
						Stepper(
							"${points.toString().removeSuffix(".0")} pt",
							points > Typography.SMALLEST,
							points < Typography.LARGEST,
							tag = "size:${part.name}",
						) { typed(typography.stepped(part, it)) }
					}
				}
			}
		}
		Section("Windows") {
			Card {
				ThemeRow(settings.theme) { theme -> change { it.copy(theme = theme) } }
				SettingRow(
					"Titlebar",
					description = "A bar along the top of each window, to move it by and close it from.",
				) {
					Switch(settings.titlebar, Modifier.testTag("titlebar")) {
						change { current -> current.copy(titlebar = it) }
					}
				}
			}
		}
		Section("File list") {
			Card {
				SettingRow("Row size", description = "Larger rows have larger icons.") {
					Segmented(Rows.entries.toPersistentList(), settings.rows, {
						if (it ==
							Rows.Larger
						) "Large" else "Compact"
					}, tag = "rows") {
						change { current -> current.copy(rows = it) }
					}
				}
				SettingRow(
					"Type to jump",
					description =
						"How long after the last letter typed into the file list it stops " +
							"jumping to the name typed, and starts anew.",
				) {
					Text(
						secondsOf(settings.jumpPause),
						style = LocalType.current.body.tabular(),
						modifier = Modifier.testTag("jump-pause-shown"),
					)
					Slider(
						JumpPause.ALL.toPersistentList(),
						settings.jumpPause,
						tag = "jump-pause",
					) { change { current -> current.copy(jumpPause = it) } }
				}
			}
		}
		Section(
			"Clipboard",
			description = "How files that are copied or cut look until they are pasted.",
		) {
			val marks = settings.clipMarks

			fun marked(marks: ClipMarks) = change { it.copy(clipMarks = marks) }

			Card {
				SettingRow(
					"Fade cut files",
					description =
						"Files cut to be moved are drawn faded, as other file managers draw them.",
				) {
					Switch(marks.cutFades, Modifier.testTag("cut-fades")) {
						marked(marks.copy(cutFades = it))
					}
				}
				SettingRow(
					"Scissors on cut files",
					description = "A grey scissors icon on each file cut.",
				) {
					GlyphIcon(Glyph.Cut, LocalPalette.current.clipCut, type.icon)
					Switch(
						marks.cutIcon,
						Modifier.testTag("cut-icon"),
					) { marked(marks.copy(cutIcon = it)) }
				}
				SettingRow(
					"Icon on copied files",
					description = "A blue copy icon on each file copied.",
				) {
					GlyphIcon(Glyph.Copy, LocalPalette.current.clipCopy, type.icon)
					Switch(marks.copyIcon, Modifier.testTag("copy-icon")) {
						marked(marks.copy(copyIcon = it))
					}
				}
			}
		}
		Section(
			"Zoom",
			description =
				"Default zoom for new windows. ${Keyboard.current.primaryName}+scroll changes it in any window.",
		) {
			Card {
				ZoomRow(
					"Explorer windows",
					"File list in explorer windows",
					scales.explorer,
					LISTING_STEPS.toPersistentList(),
				) {
					change { current -> current.copy(scales = current.scales.copy(explorer = it)) }
				}
				ZoomRow(
					"File pickers",
					"File list in file pickers",
					scales.picker,
					LISTING_STEPS.toPersistentList(),
				) {
					change { current -> current.copy(scales = current.scales.copy(picker = it)) }
				}
				ZoomRow(
					"Sidebar",
					"Quick access and drives",
					scales.sidebar,
					SIDEBAR_STEPS.toPersistentList(),
				) {
					change { current -> current.copy(scales = current.scales.copy(sidebar = it)) }
				}
			}
		}
		Section(
			"Dates",
			description = "Date and time format in the file list.",
		) {
			val now = remember { java.time.Instant.now() }

			Card {
				DateFormat.entries.forEach { format ->
					val source = remember { MutableInteractionSource() }
					val hovered by source.collectIsHoveredAsState()

					Row(
						Modifier
							.fillMaxWidth()
							.background(
								if (hovered)
									LocalPalette.current.hover
								else
									Color.Transparent,
							).clickable(source, indication = null) { change { it.copy(dates = format) } }
							.padding(prime.ui.CardInsets)
							.testTag("dates:${format.name}"),
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(Space.m),
					) {
						Radio(settings.dates == format)
						Text(format.label, style = type.body, modifier = Modifier.weight(1f))
						Text(format.write(now), style = type.muted.tabular())
					}
				}
			}
		}
	}
}

/**
 * The row that chooses the [theme] every window is drawn in, wherever it is offered (Display, and the launcher's
 * settings): one of those this platform has ([Theme.offeredOn]), so following the desktop is offered only where prism
 * can ask it.
 */
@Composable
internal fun ThemeRow(theme: Theme, onChoose: (Theme) -> Unit) {
	val offered = remember { Theme.offeredOn().toPersistentList() }

	SettingRow(
		"Theme",
		description =
			if (Theme.Auto in offered)
				"Colours of every prism window. Auto follows the desktop's light or dark setting."
			else
				"Colours of every prism window.",
	) {
		Segmented(offered, theme.on(), Theme::label, tag = "theme", onChoose = onChoose)
	}
}

/** A size, as a percentage, stepped through [steps]: from the nearest of them, to the next smaller or larger. */
@Composable
private fun ZoomRow(
	title: String,
	description: String,
	scale: Float,
	steps: PersistentList<Float>,
	onScale: (Float) -> Unit,
) {
	val at = steps.indices.minBy { kotlin.math.abs(steps[it] - scale) }

	SettingRow(title, description = description) {
		Stepper(
			"${(steps[at] * 100).roundToInt()} %",
			at > 0,
			at < steps.lastIndex,
			tag = "zoom:$title",
		) {
			onScale(steps[(at + it).coerceIn(0, steps.lastIndex)])
		}
	}
}

/** The sizes a listing starts at: the steps Ctrl and the wheel zoom a list through. */
private val LISTING_STEPS = listOf(0.75f, 0.875f, 1f, 1.25f, 1.5f, 2f)

/** The sizes the sidebar is drawn at: the steps a window is zoomed through. */
private val SIDEBAR_STEPS = WINDOW_STEPS

/** What a listing of [kind] is called. */
internal fun labelOf(kind: ListingKind): String =
	when (kind) {
		ListingKind.Folder -> "Folders"
		ListingKind.Results -> "Search results"
		ListingKind.Trash -> "Trash"
		// A place's type as its declaration names it, "archive.7z": the kind, and which of it.
		is ListingKind.Place ->
			kind.type.split('.', limit = 2).let { parts ->
				parts[0].replaceFirstChar { it.uppercase() } +
					parts.getOrNull(1)?.let { " ($it)" }.orEmpty()
			}
	}

/** The glyph a listing of [kind] is listed by. */
internal fun glyphOf(kind: ListingKind): Glyph =
	when (kind) {
		ListingKind.Folder -> Glyph.Folder
		ListingKind.Results -> Glyph.Search
		ListingKind.Trash -> Glyph.Trash
		is ListingKind.Place -> Glyph.Drive
	}

/**
 * How each kind of listing looks as a window opens, and what it leaves out: a folder, a search's results, the trash,
 * and each type of place there is (an archive, say), in an explorer and in a file picker. The kinds are listed down the
 * page's side, narrowed by what is typed over them, so that however many places there are, each is found; the one
 * chosen is arranged beside them: its order, its columns (dragged by their grips into order, shown or not, and
 * aligned), and its filters, for a list and for a gallery. A picker's are the explorer's until it is given its own.
 */
@Composable
private fun LayoutPage(settings: Settings, change: Changer<Settings>) {
	val type = LocalType.current
	val (role, kind) = settings.looking
	val listings = settings.listings
	val kinds =
		listOf(ListingKind.Folder, ListingKind.Results, ListingKind.Trash) +
			settings.actions.places.keys
				.sorted()
				.map(ListingKind::Place)

	PageLayout(
		"Layout",
		scrolls = false,
	) {
		Row(
			Modifier.weight(1f).fillMaxWidth(),
			horizontalArrangement = Arrangement.spacedBy(Space.xl),
		) {
			val (own, places) = kinds.partition { it !is ListingKind.Place }

			ChoiceList(
				persistentListOf(
					"Built-in" to own.toPersistentList(),
					"Places" to places.toPersistentList(),
				),
				kind,
				::labelOf,
				::glyphOf,
				marked = {
					listings.ownLook(role, it) ||
						Layout.entries.any { layout -> listings.ownFilters(role, it, layout) }
				},
				tag = "listing",
				hint = "Filter views",
				Modifier.width(240.dp).fillMaxHeight(),
			) {
				change { current -> current.copy(looking = current.looking.copy(kind = it)) }
			}
			ScrollArea(Modifier.weight(1f).fillMaxHeight()) {
				Column(verticalArrangement = Arrangement.spacedBy(Space.xl)) {
					Row(
						verticalAlignment = Alignment.CenterVertically,
						horizontalArrangement = Arrangement.spacedBy(Space.m),
					) {
						Text(labelOf(kind), style = type.title, modifier = Modifier.weight(1f))
						Text("For", style = type.muted)
						Segmented(
							Role.entries.toPersistentList(),
							role,
							{
								if (it == Role.Explorer)
									"Explorer"
								else
									"File picker"
							},
							tag = "Window",
						) { change { current -> current.copy(looking = current.looking.copy(role = it)) } }
					}
					LookSection(settings, change)
					FiltersSection(settings, change)
				}
			}
		}
	}
}

/**
 * What a page arranges, down its side, in [groups] under their headings: a field over them narrows them as it is
 * typed into, so that whatever there is is found. The one [chosen] is lit; one [marked] (given anything of its own)
 * has a dot.
 */
@Composable
internal fun <T> ChoiceList(
	groups: PersistentList<Pair<String, PersistentList<T>>>,
	chosen: T,
	label: (T) -> String,
	glyph: (T) -> Glyph,
	marked: (T) -> Boolean,
	tag: String,
	hint: String,
	modifier: Modifier,
	onChoose: (T) -> Unit,
) {
	val palette = LocalPalette.current
	var typed by remember { mutableStateOf("") }

	val shown =
		groups.map { (heading, group) ->
			heading to
				group.filter {
					typed.isBlank() ||
						label(
							it,
						).contains(typed.trim(), ignoreCase = true)
				}
		}

	Column(modifier, verticalArrangement = Arrangement.spacedBy(Space.s)) {
		Field(
			typed,
			{
				typed = it
			},
			Modifier.fillMaxWidth().testTag("$tag-filter"),
			hint = hint,
			leading = Glyph.Search,
		)
		Card(Modifier.weight(1f)) {
			LazyScrollArea(Modifier.fillMaxSize(), padding = PaddingValues(Space.xs)) {
				for ((heading, group) in shown) {
					if (group.isNotEmpty())
						item(key = heading) { ListHeading(heading) }
					items(group, key = { it.toString() }) { choice ->
						ListRow(
							label(choice),
							Modifier.testTag("$tag:${label(choice)}"),
							chosen = choice == chosen,
							glyph = glyph(choice),
							trailing =
								if (marked(choice)) {
									{ Box(Modifier.size(6.dp).background(palette.accentText, CircleShape)) }
								} else {
									null
								},
						) { onChoose(choice) }
					}
				}
				if (shown.all { it.second.isEmpty() })
					item(key = "none") { ListHeading("No matches") }
			}
		}
	}
}

/**
 * Whether a picker's listing has its own [what], or follows the explorer's: said at a section's head, for a picker
 * only, since the explorer's are its own always.
 */
@Composable
private fun OwnSwitch(role: Role, own: Boolean, onOwn: (Boolean) -> Unit) {
	if (role == Role.Picker)
		Row(
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(Space.s),
		) {
			Text(if (own) "Custom" else "Same as explorer", style = LocalType.current.muted)
			Switch(own, Modifier.testTag("own"), onChange = onOwn)
		}
}

/** The chosen listing's order and its columns: dragged into order by their grips, shown or not, and aligned. */
@Composable
private fun LookSection(settings: Settings, change: Changer<Settings>) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val (role, kind) = settings.looking
	val listings = settings.listings
	val look = listings.look(role, kind)
	val columns = look.columns(kind)
	val sort = look.order.sort

	fun looked(look: Look) =
		change { it.copy(listings = it.listings.looking(role, kind, look)) }

	Section(
		"Sorting and columns",
		description =
			"Drag columns to reorder them. Shift+click selects several. Name is always first." +
				(
					" Any change here applies to file pickers only.".takeIf {
						role == Role.Picker &&
							!listings.ownLook(role, kind)
					}
						?: ""
				),
		trailing = {
			OwnSwitch(role, listings.ownLook(role, kind)) { own ->
				change {
					it.copy(
						listings = it.listings.looking(role, kind, if (own) look else null),
					)
				}
			}
		},
	) {
		Card {
			SettingRow("Sort by") {
				Select(
					(
						(
							if (kind == ListingKind.Results)
								listOf<ColumnId?>(null)
							else
								emptyList()
						) +
							kind.offered
					).toPersistentList(),
					sort?.by,
					{ it?.let(kind::labelOf) ?: "Relevance" },
					Modifier.width(200.dp).testTag("order"),
				) { column ->
					looked(
						look.copy(
							order =
								column?.let { Order.By(Sort.of(it)) } ?: Order.Relevance,
						),
					)
				}
				if (sort != null)
					Segmented(
						listOf(true, false).toPersistentList(),
						sort.ascending,
						{ if (it) "Ascending" else "Descending" },
						tag = "Direction",
						glyph = { if (it) Glyph.SortUp else Glyph.SortDown },
					) { looked(look.copy(order = Order.By(sort.copy(ascending = it)))) }
			}
			ReorderableColumn(
				columns.settings,
				key = { it.id },
				moving = Moving.Several,
				onMove = { looked(look.with(columns.moved(it))) },
				movable = { it.id != ColumnId.Name },
				divided = true,
			) { column, grip ->
				val name = column.id == ColumnId.Name

				Row(
					Modifier
						.fillMaxWidth()
						.then(grip.entry)
						.background(if (grip.lit) palette.chosen else palette.raised)
						.testTag("columns:${column.id.name}")
						.padding(horizontal = Space.m, vertical = Space.s),
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(Space.m),
				) {
					GlyphIcon(
						Glyph.Grip,
						if (name)
							Color.Transparent
						else
							palette.textFaint,
						type.icon,
						Modifier.testTag("grip:${column.id.name}"),
					)
					CheckBox(
						kind.labelOf(column.id),
						column.shown,
						Modifier.weight(1f).testTag("shown:${column.id.name}"),
						enabled = !name,
					) { looked(look.with(columns.showing(column.id, it))) }
					Segmented(
						Align.entries.toPersistentList(),
						column.aligned,
						::alignedOf,
						tag = "align:${column.id.name}",
						glyph = ::glyphOf,
					) { looked(look.with(columns.aligning(column.id, it))) }
				}
			}
		}
	}
}

/** How a column's values sitting so is said. */
private fun alignedOf(align: Align): String =
	when (align) {
		Align.Start -> "Left"
		Align.Center -> "Center"
		Align.End -> "Right"
	}

private fun glyphOf(align: Align): Glyph =
	when (align) {
		Align.Start -> Glyph.AlignStart
		Align.Center -> Glyph.AlignCenter
		Align.End -> Glyph.AlignEnd
	}

/**
 * What the chosen listing leaves out, drawn as a list or as a gallery (chosen at the section's head): which hidden
 * entries it shows, and which kinds of file.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FiltersSection(settings: Settings, change: Changer<Settings>) {
	val type = LocalType.current
	val (role, kind) = settings.looking
	val layout = settings.filteringIn
	val listings = settings.listings
	val filters = listings.filters(role, kind, layout)

	fun filtered(filters: Filters) =
		change { it.copy(listings = it.listings.filtering(role, kind, layout, filters)) }

	Section(
		"Filters",
		description =
			"What each view hides. List and gallery have separate filters." +
				(
					" Any change here applies to file pickers only.".takeIf {
						role == Role.Picker &&
							!listings.ownFilters(role, kind, layout)
					}
						?: ""
				),
		trailing = {
			Segmented(Layout.entries.toPersistentList(), layout, {
				if (it ==
					Layout.List
				) "List" else "Gallery"
			}, tag = "View") {
				change { current -> current.copy(filteringIn = it) }
			}
		},
	) {
		Card {
			if (role == Role.Picker)
				SettingRow(
					"Custom filters for pickers",
					description = "When off, uses the explorer's.",
				) {
					Switch(
						listings.ownFilters(role, kind, layout),
						Modifier.testTag("own-filters"),
					) { own ->
						change {
							it.copy(
								listings =
									it.listings.filtering(
										role,
										kind,
										layout,
										if (own) filters else null,
									),
							)
						}
					}
				}
			SettingRow("Show hidden files", description = "Files whose names start with a dot.") {
				Switch(filters.hidden.files, Modifier.testTag("hidden-files")) {
					filtered(filters.copy(hidden = filters.hidden.copy(files = it)))
				}
			}
			SettingRow(
				"Show hidden folders",
				description = "Folders whose names start with a dot.",
			) {
				Switch(filters.hidden.folders, Modifier.testTag("hidden-folders")) {
					filtered(filters.copy(hidden = filters.hidden.copy(folders = it)))
				}
			}
			CardItem {
				Text("File types shown", style = type.body)
				Text("All types are shown when none is checked.", style = type.muted)
				FlowRow(
					horizontalArrangement = Arrangement.spacedBy(Space.l),
					verticalArrangement = Arrangement.spacedBy(Space.xs),
				) {
					Kind.entries.forEach { shown ->
						CheckBox(
							shown.label,
							shown in filters.kinds,
							Modifier.testTag("kind:${shown.label}"),
						) {
							filtered(
								filters.copy(
									kinds =
										(
											if (it)
												filters.kinds + shown
											else
												filters.kinds -
													shown
										).toPersistentSet(),
								),
							)
						}
					}
				}
			}
		}
	}
}

/**
 * The programs prism starts that are the user's to choose, each on a tab of its own: the terminal, and the editor a
 * line a text search found is opened in.
 */
@Composable
private fun ProgramsPage(
	settings: Settings,
	change: Changer<Settings>,
	preview: (TerminalChoice, List<String>?) -> TerminalCommand,
	terminals: TerminalOptions,
	world: World,
	environment: (String) -> String?,
) {
	PageLayout("Programs", "The terminal and the text editor prism starts.") {
		Tabs(
			ProgramTab.entries.toPersistentList(),
			settings.programs,
			ProgramTab::label,
			Modifier.testTag("program-tabs"),
		) { tab -> change { it.copy(programs = tab) } }
		when (settings.programs) {
			ProgramTab.Terminal -> TerminalSections(settings, change, preview, terminals)
			ProgramTab.Editor -> EditorSections(settings, change, preview, world, environment)
		}
	}
}

/**
 * The editor a line found is opened in: chosen from a box that lists the one found, every editor installed, Custom,
 * then those prism knows that are not installed; Custom's command line, where it is chosen; and what would run for a
 * line of a file ([editorPreview]), always, as it is chosen and typed, the terminal's own words among them where it
 * runs in one ([inTerminal]).
 */
@Composable
private fun EditorSections(
	settings: Settings,
	change: Changer<Settings>,
	inTerminal: (TerminalChoice, List<String>?) -> TerminalCommand,
	world: World,
	environment: (String) -> String?,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val installed = rememberInstalled(world)
	val form = settings.acting.editor
	val pick = form.pick
	val terminal = remember(settings.terminal) { settings.terminal.choice() }
	val named = remember(environment) { Editor.named(environment) }

	val shown =
		remember(form, terminal, installed, environment) {
			editorPreview(form, environment, installed, world.home) {
				inTerminal(terminal, it)
			}
		}

	// An editor the preferences name that prism does not know is listed too, installed or not as it is.
	val listed =
		remember(installed, pick) {
			val known = Editor.options(installed)

			known +
				listOfNotNull(
					(pick as? EditorPick.Named)
						?.name
						?.takeIf { name -> known.none { it.name == name } }
						?.let { EditorOption(it, it, installed(it.substringBefore(' '))) },
				)
		}

	val (here, missing) = listed.partition { it.installed }
	val labels = listed.associate { it.name to editorLabel(it) }

	fun labelOf(pick: EditorPick): String =
		when (pick) {
			EditorPick.Automatic ->
				"Automatic: " + (named?.let(Editor::labelOf) ?: "Default application")
			is EditorPick.Named -> labels[pick.name] ?: pick.name
			EditorPick.Custom -> "Custom"
		}

	fun edit(form: EditorForm) = change { it.copy(acting = it.acting.copy(editor = form)) }

	val groups =
		listOf<OptionGroup<EditorPick>>(
			OptionGroup(
				(
					listOf<EditorPick>(EditorPick.Automatic) +
						here.map { EditorPick.Named(it.name) } +
						EditorPick.Custom
				).toPersistentList(),
			),
			OptionGroup(
				missing
					.map<EditorOption, EditorPick> {
						EditorPick.Named(
							it.name,
						)
					}.toPersistentList(),
				heading = "Not installed",
				faint = true,
			),
		).filter { it.options.isNotEmpty() }

	Section(
		"Text editor",
		description =
			"Opens a line found by a text search. Automatic uses \$VISUAL or \$EDITOR, then the " +
				"file's default application, then the first installed editor prism knows. " +
				"Choose Custom for an editor that isn't listed.",
	) {
		Card {
			CardItem {
				ComboBox(
					groups.toPersistentList(),
					pick,
					::labelOf,
					Modifier.fillMaxWidth(),
					tag = "text-editor",
					hint = "Editor name",
				) { edit(form.picked(it)) }
				(pick as? EditorPick.Named)
					?.takeIf { chosen -> missing.any { it.name == chosen.name } }
					?.let {
						Text(
							"${labelOf(it)} isn't installed. Install it or choose another editor.",
							style = type.muted.copy(color = palette.dangerText),
							modifier = Modifier.testTag("text-editor-missing"),
						)
					}
			}
		}
	}
	if (pick == EditorPick.Custom)
		Section(
			"Custom",
			description =
				"{path} is replaced by the file, {line} by the line and {column} by the column, " +
					"both counted from 1.",
		) {
			Card {
				CardItem {
					Labelled("Open a file at a line") {
						Field(
							form.command,
							{ edit(form.typed(command = it)) },
							Modifier.fillMaxWidth().testTag("text-editor-command"),
							hint = "code --goto {path}:{line}:{column}",
							style = type.mono,
						)
					}
					CheckBox(
						"Run in terminal",
						form.terminal,
						Modifier.testTag("text-editor-terminal"),
					) {
						edit(form.typed(terminal = it))
					}
				}
			}
		}
	Section(
		"Preview",
		description =
			"The command prism would run to open line ${EditorExample.LINE}, column " +
				"${EditorExample.COLUMN} of a file in your home folder.",
	) {
		Card {
			if (shown is EditorPreview.Application)
				CardItem {
					Text(
						"The file is opened with its default application, which is told the line where " +
							"it's an editor prism knows.",
						style = type.muted,
						modifier = Modifier.testTag("text-editor-application"),
					)
				}
			when (val runs = (shown as? EditorPreview.Application)?.otherwise ?: shown) {
				EditorPreview.Unset ->
					CardItem {
						Text(
							"Enter a command line. Until then, the automatic editor is used.",
							style = type.muted,
							modifier = Modifier.testTag("text-editor-unset"),
						)
					}
				is EditorPreview.Application -> Unit
				is EditorPreview.Wrong ->
					CardItem {
						Text(
							runs.why,
							style = type.muted.copy(color = palette.dangerText),
							modifier = Modifier.testTag("text-editor-wrong"),
						)
					}
				is EditorPreview.Runs ->
					Preview(
						if (shown is EditorPreview.Application)
							"A file with no default application"
						else
							"Open in editor",
						runs.command,
						palette.dangerText,
					) {
						"The editor can't be opened in the terminal: $it"
					}
			}
		}
	}
}

/** [option] as the box lists it: what it is called, and its command where that says more. */
private fun editorLabel(option: EditorOption): String =
	if (option.label.equals(option.name, ignoreCase = true))
		option.label
	else
		"${option.label} (${option.name})"

/**
 * The terminal "Open terminal here" opens, and the one actions and applications that run in a terminal open in: chosen
 * from a box that lists the desktop's own, every terminal installed, Custom, then those prism knows that are not
 * installed (faint, still choosable, and said not to be once chosen); Custom's command lines, where it is chosen; and
 * what would run in the home folder ([preview]), always, as it is chosen and typed.
 */
@Composable
private fun TerminalSections(
	settings: Settings,
	change: Changer<Settings>,
	preview: (TerminalChoice, List<String>?) -> TerminalCommand,
	terminals: TerminalOptions,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val form = settings.terminal
	val choice = remember(form) { form.choice() }
	val opens = remember(choice) { preview(choice, null) }
	val runs = remember(choice) { preview(choice, EXAMPLE) }
	val pick = form.pick
	// A terminal the preferences name that prism neither knows nor has found is listed too, installed or not as it is.
	val named = (pick as? TerminalPick.Named)?.name

	val listed =
		terminals.options +
			listOfNotNull(
				named
					?.takeIf { name -> terminals.options.none { it.name == name } }
					?.let { TerminalOption(it, it, opens is TerminalCommand.Ready) },
			)

	val (installed, missing) = listed.partition { it.installed }
	val labels = listed.associate { it.name to it.label }

	fun labelOf(pick: TerminalPick): String =
		when (pick) {
			TerminalPick.Automatic -> terminals.preferred?.let { "Automatic: $it" } ?: "Automatic"
			is TerminalPick.Named -> labels[pick.name] ?: pick.name
			TerminalPick.Custom -> "Custom"
		}

	fun edit(form: TerminalForm) = change { it.copy(terminal = form) }

	// The desktop's own, where it names one; the terminals installed; and Custom, which is always there. Then, apart,
	// those prism knows that are not installed.
	val groups =
		listOf<OptionGroup<TerminalPick>>(
			OptionGroup(
				(
					listOfNotNull<TerminalPick>(
						TerminalPick.Automatic.takeIf {
							terminals.preferred !=
								null ||
								pick == it
						},
					) +
						installed.map { TerminalPick.Named(it.name) } +
						TerminalPick.Custom
				).toPersistentList(),
			),
			OptionGroup(
				missing
					.map<TerminalOption, TerminalPick> {
						TerminalPick.Named(it.name)
					}.toPersistentList(),
				heading = "Not installed",
				faint = true,
			),
		).filter { it.options.isNotEmpty() }

	Section(
		"Terminal application",
		description =
			"Used by “Open terminal here” and by whatever runs in a terminal. Automatic uses " +
				"\$TERMINAL or your desktop's default. Choose Custom for a terminal that isn't listed.",
	) {
		Card {
			CardItem {
				ComboBox(
					groups.toPersistentList(),
					pick,
					::labelOf,
					Modifier.fillMaxWidth(),
					tag = "terminal",
					hint = "Terminal name",
				) { edit(form.picked(it)) }
				// Chosen, though it is not installed: said under the box, in red.
				(pick as? TerminalPick.Named)
					?.takeIf { chosen -> missing.any { it.name == chosen.name } }
					?.let {
						Text(
							"${labelOf(it)} isn't installed. Install it or choose another terminal.",
							style = type.muted.copy(color = palette.dangerText),
							modifier = Modifier.testTag("terminal-missing"),
						)
					}
			}
		}
	}
	if (pick == TerminalPick.Custom)
		Section(
			"Custom",
			description =
				"{folder} is replaced by the folder and {command} by the command to run. " +
					"Leave a line empty to turn that feature off.",
		) {
			Card {
				CardItem {
					Labelled("Open in a folder") {
						Field(
							form.open,
							{ edit(form.typed(open = it)) },
							Modifier.fillMaxWidth().testTag("terminal-open"),
							hint = "ghostty --working-directory={folder}",
							style = type.mono,
						)
					}
				}
				CardItem {
					Labelled("Run a command in a folder") {
						Field(
							form.run,
							{ edit(form.typed(run = it)) },
							Modifier.fillMaxWidth().testTag("terminal-run"),
							hint = "ghostty --working-directory={folder} -e {command}",
							style = type.mono,
						)
					}
				}
			}
		}
	Section(
		"Preview",
		description = "The commands prism would run in your home folder.",
	) {
		Card {
			Preview("Open terminal here", opens, palette.dangerText) {
				"“Open terminal here” is unavailable: $it"
			}
			Preview("Run ${EXAMPLE.joinToString(" ")}", runs, palette.dangerText) {
				"Actions that run in a terminal are unavailable: $it"
			}
		}
	}
}

/** What [command] runs, under [title]; or why it cannot, said as [off] says it. */
@Composable
private fun Preview(
	title: String,
	command: TerminalCommand,
	wrong: Color,
	off: (String) -> String,
) {
	val palette = LocalPalette.current
	val type = LocalType.current

	CardItem {
		Text(title, style = type.body)
		when (command) {
			is TerminalCommand.Ready ->
				Text(
					textOf(command.words),
					style = type.mono,
					modifier =
						Modifier
							.fillMaxWidth()
							.background(palette.sunken, RoundedCornerShape(Radius.medium))
							.padding(horizontal = Space.m, vertical = Space.s),
				)
			is TerminalCommand.Failed ->
				Text(
					off(command.why),
					style = type.muted.copy(color = wrong),
				)
		}
	}
}

/** The command the Programs page shows a terminal running, as an action would. */
private val EXAMPLE = listOf("htop", "-d", "10")
