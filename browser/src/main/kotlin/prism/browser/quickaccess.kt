package prism.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import prime.keys.Chord
import prime.ui.Act
import prime.ui.ButtonRow
import prime.ui.Card
import prime.ui.CheckBox
import prime.ui.ContextMenuHost
import prime.ui.Dims
import prime.ui.Edits
import prime.ui.Emphasis
import prime.ui.Field
import prime.ui.Glyph
import prime.ui.GlyphIcon
import prime.ui.Grip
import prime.ui.Labelled
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.Menu
import prime.ui.Modal
import prime.ui.ModalWidth
import prime.ui.Moved
import prime.ui.Moving
import prime.ui.PushButton
import prime.ui.ReorderableColumn
import prime.ui.Scaled
import prime.ui.ScrollArea
import prime.ui.Select
import prime.ui.Space
import prime.ui.Tip
import prime.ui.ToolButton
import prime.ui.TriBox
import prime.ui.Undone
import prime.ui.contextMenu
import prime.ui.menu
import prime.ui.modalList
import prime.ui.rememberContextMenus
import prism.preferences.Builtin
import prism.preferences.Context
import prism.preferences.Pin
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Role
import prism.preferences.ShownIn
import prism.preferences.Spot

/*
 * The window that arranges quick access, over the browser, as large as the sidebar is drawn. Each group of quick
 * access its window's sidebar can show is a section of it, under its heading (an explorer's arranges the pickers' too,
 * which it never shows), each with every pin of it, in order: moved up or down, dragged into another section, or
 * unpinned. In the explorer's section a box says whether pickers show each pin too, and one over them all sets or
 * clears every one. Under the sections, apart from them, is whether each kind of window shows the file systems.
 *
 * There may be hundreds of pins: they scroll, and what is dragged near the top or the bottom scrolls them under it.
 *
 * What is changed is changed in a copy of its own, which the sidebar behind does not show: Apply keeps it, and every
 * window then shows it, and the window stays; Close, or Escape, leaves it, and what was not applied is forgotten, as
 * a settings window's is. Its changes are undone and done again by the window's keys for that (Ctrl+Z,
 * Ctrl+Shift+Z), while it is open, apart from what the window undoes of the disk.
 */

/**
 * The window that arranges [sidebar]'s quick access, over a window for [context] (for the program [program] names,
 * where it is a picker some program asked for); a folder typed into it with `~` is in [home].
 */
@Composable
internal fun QuickAccessLayer(
	sidebar: Sidebar,
	context: Context,
	program: String?,
	home: Path,
	onEvent: (BrowserEvent) -> Unit,
) {
	// Quick access as it is kept, and as this window has it: what is changed here is changed in a copy, which the
	// sidebar behind does not show until it is applied.
	val kept = sidebar.quick
	var from by remember { mutableStateOf(kept) }
	var quick by remember { mutableStateOf(kept) }
	val sections =
		remember(sidebar, quick, context, program) {
			sidebar.copy(quick = quick).sections(context, program)
		}
	val lines = remember(sections) { linesOf(sections).toPersistentList() }
	val changed = quick != kept
	val done = remember { FocusRequester() }
	var typed by remember { mutableStateOf("") }
	// What a folder pinned here is pinned for: at first, what this window pins for from a menu.
	var reach by remember(context) { mutableStateOf(Reach.of(context)) }
	// What is typed, as the path across the top reads one: from the home folder after `~`.
	val folder = typed.trim().takeIf { it.isNotEmpty() }?.let { pathOf(it, null, home) }
	val pinnable = folder?.let(Files::isDirectory) == true
	val bindings = LocalBindings.current
	// What this window has changed, to be undone: its own, not the browser's, and gone with it.
	var edits by remember { mutableStateOf(Edits<QuickAccess>()) }
	// The copy as it is now, for the keys to undo from: the modal hears them through what it was first given.
	val now by rememberUpdatedState(quick)
	val scroll = rememberScrollState()
	val menus = rememberContextMenus<Arranging>()
	// How tall a pin's line is, as it is laid out: what the pins' room is ten of.
	var pinned by remember { mutableIntStateOf(0) }

	// Changed from elsewhere while this is open (a folder pinned from its menu in another window): a copy nothing
	// was changed in is that now; one that was changed stays as it is, and applied, is what is kept, as a settings
	// window's own fields are.
	LaunchedEffect(kept) {
		if (quick == from)
			quick = kept
		from = kept
	}

	fun arranged(to: QuickAccess) {
		if (to != quick) {
			edits = edits.edited(quick)
			quick = to
		}
	}

	/** Undone or done again, where there was something to: the copy goes back to what it was. */
	fun stepped(undone: Undone<QuickAccess>?): Boolean =
		undone
			?.also {
				edits = it.edits
				quick = it.to
			} != null

	/**
	 * The copy kept, and shown by every window: the window stays, for more to be changed. The keyboard goes to the
	 * way out, since the button it was on can no longer be pressed, and left on nothing no key would reach the window.
	 */
	fun apply() {
		onEvent(BrowserEvent.Arranged(quick))
		done.requestFocus()
	}

	fun undoing(key: KeyEvent): Boolean =
		key.type == KeyEventType.KeyDown &&
			when (Chord.of(key)?.let(bindings::leftover)) {
				Action.Undo -> stepped(edits.undo(now))
				Action.Redo -> stepped(edits.redo(now))
				else -> false
			}

	fun close() = onEvent(BrowserEvent.ArrangingQuickAccess(false))

	fun pin() {
		folder?.takeIf { pinnable }?.let { arranged(quick.pinning(sidebar.spotOf(it), reach)) }
		typed = ""
	}

	/** What a pin's menu, or one of its buttons, asks: made of the copy as it is now. */
	fun act(asked: Arranging) =
		arranged(
			when (asked) {
				is Arranging.Moving -> now.moved(Moved.of(asked.at, asked.at + asked.by), asked.among)
				is Arranging.Reaching -> now.movingTo(asked.index, asked.reach)
				is Arranging.Removing -> now.removing(asked.index)
			},
		)

	Scaled(LocalSidebarScale.current) {
		Modal(
			"Quick access",
			onDismiss = ::close,
			width = ModalWidth.Large,
			tag = "quick-access",
			focus = done,
			onKey = ::undoing,
			buttons = {
				// As a settings window's: what waits to be applied said, Apply, and Close, which applies nothing.
				ButtonRow(
					Act("Apply", "apply", changed, onClick = ::apply),
					secondary =
						listOf(
							Act("Close", "done", focus = done, onClick = ::close),
						).toPersistentList(),
					aside =
						listOf(
							Act("Reset", "reset", quick != reset(quick)) { arranged(reset(quick)) },
						).toPersistentList(),
					note = if (changed) "Unsaved changes" else "",
				)
			},
		) {
			// As tall as ten pins, or as the window has room for where that is less, and scrolled past that.
			val entry =
				with(LocalDensity.current) { pinned.takeIf { it > 0 }?.toDp() } ?: entryHeight()

			ScrollArea(
				modalList(entry, Modifier.fillMaxWidth()),
				scroll,
				tag = "quick-entries",
			) {
				Card {
					ReorderableColumn(
						lines,
						key = Line::key,
						moving = Moving.Several,
						onMove = { arranged(movedAmong(now, lines, it)) },
						movable = { it is Line.Pinned },
						divided = true,
						scroll = scroll,
					) { line, grip ->
						when (line) {
							is Line.Heading ->
								SectionHeading(line.section) {
									arranged(
										now.reaching(
											line.section.entries.map { it.index },
											if (it) Reach.Everywhere else Reach.Explorer,
										),
									)
								}
							is Line.Pinned -> {
								val label = labelOf(line.entry)

								EntryLine(
									line.entry,
									label,
									home,
									line.at,
									line.among,
									grip,
									Modifier
										.onSizeChanged { pinned = it.height }
										.contextMenu(menus) {
											entryMenu(line, sections.filter { it.reach != line.section })
										},
									inPickers =
										line
											.takeIf { it.section == Reach.Everywhere }
											?.let { it.entry.pin.reach == Reach.Everywhere },
									onPickers = { shown ->
										arranged(
											now.reaching(
												line.entry.index,
												if (shown) Reach.Everywhere else Reach.Explorer,
											),
										)
									},
									onAct = ::act,
								)
							}
						}
					}
				}
			}
			// The file systems: a group of the sidebar's, not of quick access, and so apart from it; as wide as the
			// sections over it, beside their scrollbar, so that its box for pickers is under theirs.
			Box(Modifier.padding(end = Dims.scrollbarRoom)) {
				Card {
					Filesystems(
						quick.filesystems,
					) { role, shown -> arranged(quick.showingFilesystems(role, shown)) }
				}
			}
			Labelled(
				"Pin a folder",
				help = "Enter the path of a folder.".takeIf { typed.isNotBlank() && !pinnable },
			) {
				Row(
					verticalAlignment = Alignment.CenterVertically,
					horizontalArrangement = Arrangement.spacedBy(Space.s),
				) {
					Field(
						typed,
						{ typed = it },
						Modifier.weight(1f).testTag("pin-path"),
						hint = "~/Projects",
						onKey = {
							(
								it.type == KeyEventType.KeyDown &&
									(it.key == Key.Enter || it.key == Key.NumPadEnter)
							).also { entered ->
								if (entered)
									pin()
							}
						},
					)
					Select(
						sections.map { it.reach }.toPersistentList(),
						reach,
						{ chosen -> sections.firstOrNull { it.reach == chosen }?.heading.orEmpty() },
						Modifier.width(SECTION_CHOICE).testTag("pin-for"),
					) { reach = it }
					PushButton(
						"Pin",
						Emphasis.Secondary,
						enabled = pinnable,
						Modifier.testTag("pin"),
						onClick = ::pin,
					)
				}
			}
		}
		ContextMenuHost(menus, ::act)
	}
}

/**
 * How tall a pin's line is, before one is laid out to say: its name over where it is, or its buttons where they are
 * taller, with room above and below.
 */
@Composable
private fun entryHeight(): Dp {
	val type = LocalType.current
	val lines =
		with(LocalDensity.current) {
			type.body.lineHeight.toDp() +
				type.muted.lineHeight.toDp()
		}

	return maxOf(lines, type.control) + Space.s * 2
}

/** How wide the choice of the section a folder is pinned into is: as wide as its longest heading. */
private val SECTION_CHOICE = 240.dp

/** How wide the column of boxes saying whether pickers show a pin is: its heading's word, and the box under it. */
private val CELL = 96.dp

/**
 * A line of the window that arranges quick access: a section's heading, which stays where it is, or a pin of it, which
 * is moved, by its grip, among the pins of its section, or into another's.
 */
@Immutable
internal sealed interface Line {
	/** What the column tells it by. */
	val key: Any

	/** The heading of [section]. */
	data class Heading(
		val section: Sidebar.Section,
	) : Line {
		override val key: Any get() = "section:${section.reach}"
	}

	/** [entry], of the section of [section]: the [at]th of its [among]. */
	data class Pinned(
		val entry: Sidebar.Entry,
		val section: Reach,
		val at: Int,
		val among: PersistentList<Pin>,
	) : Line {
		override val key: Any get() = entry.pin.spot to entry.pin.reach
	}
}

/** [sections] as the window draws them: each one's heading, then its pins. */
internal fun linesOf(sections: List<Sidebar.Section>): List<Line> =
	sections.flatMap { section ->
		val among = section.entries.map { it.pin }.toPersistentList()

		listOf(Line.Heading(section)) +
			section.entries.mapIndexed {
				at,
				entry,
				->
				Line.Pinned(entry, section.reach, at, among)
			}
	}

/**
 * [quick], with [move] made among [lines] as the window arranging it draws them: what is moved goes into the section
 * whose heading it lands under (the first, where it lands over every heading), pinned for that section's windows where
 * it was pinned for another's, and lands among that section's pins where it was put down. What no section shows (a pin
 * of another program's, in a picker) stays as it is.
 */
internal fun movedAmong(quick: QuickAccess, lines: List<Line>, move: Moved): QuickAccess {
	val moving = move.from.mapNotNull { lines.getOrNull(it) as? Line.Pinned }

	if (moving.isEmpty())
		return quick

	val rest = lines.filterIndexed { at, _ -> at !in move.from }
	val at = move.to.coerceIn(0, rest.size)
	val into =
		(
			rest.take(at).lastOrNull { it is Line.Heading }
				?: rest.firstOrNull { it is Line.Heading }
		)?.let { (it as Line.Heading).section.reach }
			?: return quick
	val landed = rest.take(at) + moving + rest.drop(at)

	val shown =
		landed.filterIsInstance<Line.Pinned>().map { line ->
			val pin = line.entry.pin

			if (line in moving && pin.reach.grouped != into)
				pin.copy(reach = into)
			else
				pin
		}

	val shownAt = lines.filterIsInstance<Line.Pinned>().map { it.entry.index }.toSet()

	return quick.repinned(shown + quick.pins.filterIndexed { index, _ -> index !in shownAt })
}

/** What a pin's menu, and its buttons, ask of the window: made of quick access as it is when they are pressed. */
@Immutable
internal sealed interface Arranging {
	/** The [at]th of [among] moved [by] places among them. */
	data class Moving(
		val at: Int,
		val by: Int,
		val among: PersistentList<Pin>,
	) : Arranging

	/** The pin at [index] pinned for [reach] instead, after what is pinned so already. */
	data class Reaching(
		val index: Int,
		val reach: Reach,
	) : Arranging

	/** The pin at [index] unpinned. */
	data class Removing(
		val index: Int,
	) : Arranging
}

/** A pin's menu: moved up or down among its section's, into another of [others], or unpinned. */
private fun entryMenu(line: Line.Pinned, others: List<Sidebar.Section>): Menu<Arranging> =
	menu {
		item("Move up", Arranging.Moving(line.at, -1, line.among), enabled = line.at > 0)
		item(
			"Move down",
			Arranging.Moving(line.at, 1, line.among),
			enabled =
				line.at < line.among.lastIndex,
		)
		if (others.isNotEmpty())
			submenu("Move to") {
				for (section in others)
					item(section.heading, Arranging.Reaching(line.entry.index, section.reach))
			}
		separator()
		item("Unpin", Arranging.Removing(line.entry.index))
	}

/**
 * A section's heading, and whose it is where the heading does not say. Over the explorer's section's pins, the box
 * that stands for every one's box saying whether pickers show it: ticked where they show every one, empty where none,
 * and barred where some. Pressed, every one is shown in pickers; all shown already, none is ([onPickers]).
 */
@Composable
private fun SectionHeading(section: Sidebar.Section, onPickers: (Boolean) -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current

	// The heading, and under it, where the section has no pins, that it has none: one entry of the column, the one
	// over the other.
	Column(Modifier.fillMaxWidth()) {
		Heading(section, onPickers)
		if (section.entries.isEmpty())
			Text(
				"Nothing pinned",
				style = type.muted.copy(color = palette.textFaint),
				modifier =
					Modifier
						.testTag("nothing-pinned:${section.heading}")
						.padding(
							horizontal = Space.m + type.icon * 2 + Space.s * 2,
							vertical = Space.s,
						),
			)
	}
}

/** A section's heading, with the box over the explorer's pins' boxes for pickers ([SectionHeading]). */
@Composable
private fun Heading(section: Sidebar.Section, onPickers: (Boolean) -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current

	Row(
		Modifier
			.fillMaxWidth()
			.background(palette.sunken)
			.testTag("section:${section.heading}")
			.padding(horizontal = Space.m, vertical = Space.s)
			// As tall in every section, the explorer's box for pickers or none.
			.heightIn(min = type.control),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.s),
	) {
		Box(Modifier.weight(1f)) {
			val heading = @Composable { Text(section.heading, style = type.strong, maxLines = 1) }

			section.tip?.let { Tip(it) { heading() } } ?: heading()
		}
		if (section.reach == Reach.Everywhere) {
			val shown = section.entries.count { it.pin.reach == Reach.Everywhere }
			val state =
				when (shown) {
					section.entries.size -> ToggleableState.On
					0 -> ToggleableState.Off
					else -> ToggleableState.Indeterminate
				}

			Box(Modifier.width(CELL)) {
				Tip("Shown in pickers too") {
					TriBox("Pickers", state, Modifier.testTag("all:pickers")) {
						onPickers(state != ToggleableState.On)
					}
				}
			}
		}
		// An entry's three buttons, or the room they would take.
		Spacer(Modifier.width(type.control * 3))
	}
}

/**
 * One pin: its grip, icon, name and where it is; whether pickers show it too, in the explorer's section ([inPickers],
 * none elsewhere); and moved up, down, or unpinned. [menu] opens its menu.
 */
@Composable
private fun EntryLine(
	entry: Sidebar.Entry,
	label: String,
	home: Path?,
	at: Int,
	among: PersistentList<Pin>,
	grip: Grip,
	menu: Modifier,
	inPickers: Boolean?,
	onPickers: (Boolean) -> Unit,
	onAct: (Arranging) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val item = entry.item
	val builtin = (entry.pin.spot as? Spot.Own)?.place

	Row(
		Modifier
			.then(grip.entry)
			.then(menu)
			.background(if (grip.lit) palette.chosen else palette.raised)
			.testTag("quick:$label")
			.padding(horizontal = Space.m, vertical = Space.s)
			.fillMaxWidth(),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.s),
	) {
		GlyphIcon(Glyph.Grip, palette.textFaint, type.icon, Modifier.testTag("grip:$label"))
		GlyphIcon(
			item?.let(::glyphOf) ?: builtin?.let(::glyphOf) ?: Glyph.Folder,
			palette.textMuted,
			type.icon,
		)
		Column(Modifier.weight(1f)) {
			Text(
				label,
				style =
					if (item == null)
						type.body.copy(color = palette.textFaint)
					else
						type.body,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)

			// Where it is, for a folder; and, for one of prism's own that is not on this computer, that it is not.
			val where =
				when (item) {
					null -> "Not on this computer"
					SidebarItem.Trash -> "Deleted items from every drive"
					SidebarItem.System -> "Drives and storage"
					SidebarItem.Recents -> "Recent files and folders"
					else -> item.path?.let { tildeOf(it, home) }
				}

			where?.let {
				Text(it, style = type.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
			}
		}
		inPickers?.let { shown ->
			Box(Modifier.width(CELL)) {
				CheckBox("", shown, Modifier.testTag("pickers:$label"), onChange = onPickers)
			}
		}
		Row(
			Modifier.width(type.control * 3),
			horizontalArrangement = Arrangement.End,
			verticalAlignment = Alignment.CenterVertically,
		) {
			ToolButton(
				Glyph.Up,
				"Move up",
				enabled = at > 0,
				Modifier.testTag("up:$label"),
				icon = type.icon * 0.8f,
			) { onAct(Arranging.Moving(at, -1, among)) }
			ToolButton(
				Glyph.Down,
				"Move down",
				enabled = at < among.lastIndex,
				Modifier.testTag("down:$label"),
				icon = type.icon * 0.8f,
			) { onAct(Arranging.Moving(at, 1, among)) }
			ToolButton(
				Glyph.Close,
				"Unpin",
				enabled = true,
				Modifier.testTag("remove:$label"),
				icon = type.icon * 0.8f,
			) { onAct(Arranging.Removing(entry.index)) }
		}
	}
}

/**
 * The file systems: shown under quick access in the windows of each role, or not. A group of the sidebar's, not of
 * quick access: so apart from its sections, with a box for each kind of window.
 */
@Composable
private fun Filesystems(shown: ShownIn, onShown: (Role, Boolean) -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current

	Row(
		Modifier
			.fillMaxWidth()
			.testTag("quick-filesystems")
			.padding(horizontal = Space.m, vertical = Space.s),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.s),
	) {
		Spacer(Modifier.width(type.icon))
		GlyphIcon(Glyph.Drive, palette.textMuted, type.icon)
		Column(Modifier.weight(1f)) {
			Text(Sidebar.FILESYSTEMS, style = type.body, maxLines = 1)
			Text(
				"Mounted drives",
				style = type.muted,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
			)
		}
		Box(Modifier.width(CELL)) {
			CheckBox("Explorer", shown.explorer, Modifier.testTag("filesystems:explorer")) {
				onShown(Role.Explorer, it)
			}
		}
		// Under the explorer's section's box for pickers, in the column of the pins' boxes.
		Box(Modifier.width(CELL)) {
			CheckBox("Pickers", shown.picker, Modifier.testTag("filesystems:picker")) {
				onShown(Role.Picker, it)
			}
		}
		Spacer(Modifier.width(type.control * 3))
	}
}

/** What [entry] is called: its place's name where it is there, or the name of the place of prism's own it would be. */
private fun labelOf(entry: Sidebar.Entry): String =
	entry.item?.label ?: (entry.pin.spot as? Spot.Own)?.place?.let(::nameOf).orEmpty()

/** What one of prism's own places is called where the desktop does not name it (it is not on this computer). */
internal fun nameOf(builtin: Builtin): String =
	when (builtin) {
		Builtin.Home -> "Home"
		Builtin.Desktop -> "Desktop"
		Builtin.Documents -> "Documents"
		Builtin.Downloads -> "Downloads"
		Builtin.Pictures -> "Pictures"
		Builtin.Music -> "Music"
		Builtin.Videos -> "Videos"
		Builtin.Trash -> "Trash"
		Builtin.System -> "System"
		Builtin.Recents -> "Recents"
	}

/** [path], from `~` where it is in [home]. */
private fun tildeOf(path: Path, home: Path?): String =
	if (home != null && path.startsWith(home))
		"~" + path.toString().removePrefix(home.toString())
	else
		path.toString()

/**
 * [quick] with prism's own places as they come: each pinned for every window, in their own order, before the rest,
 * and opened by the keys any pin of it was; and the file systems shown in every window. The folders pinned stay as
 * they are pinned.
 */
private fun reset(quick: QuickAccess): QuickAccess =
	QuickAccess.of(
		Builtin.entries.map { place ->
			Pin(
				Spot.Own(place),
				Reach.Everywhere,
				quick.pins
					.filter { it.spot == Spot.Own(place) }
					.flatMap { it.keys }
					.distinct()
					.toPersistentList(),
			)
		} + quick.pins.filter { it.spot is Spot.Folder },
		drives = quick.drives,
	)
