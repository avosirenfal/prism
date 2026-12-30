package prism.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import prime.keys.Chord
import prime.keys.KeyLayer
import prime.settings.BindingMark
import prime.settings.BindingMarks
import prime.settings.ChordMark
import prime.ui.Card
import prime.ui.Chip
import prime.ui.Divider
import prime.ui.Glyph
import prime.ui.GlyphIcon
import prime.ui.LazyScrollArea
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.Radius
import prime.ui.Space
import prime.ui.Tip
import prism.browser.Bound
import prism.browser.Clash
import prism.browser.Keymap
import prism.browser.PICKER_KEYS
import prism.browser.Sidebar
import prism.browser.glyphOf
import prism.preferences.AppKey
import prism.preferences.PickerKind
import prism.preferences.Reach

/*
 * The bindings page's tab of the sidebar's places (docs/explorer.md, "Binding a key"): each pin, in the group the
 * sidebars show it in (the explorer's quick access, the pickers', each program's, each kind of picker's), and each drive
 * the file systems show, with the keys that open it on caps. A key clicked, or the + after them, opens the window that
 * binds a key, which says what else has it, and where; a key's × takes it away. Every program's and every kind's pins are
 * here, which no one window's sidebar shows together.
 */

/** A line of the tab: a group's heading, or a place of it. */
@Immutable
private sealed interface PlaceLine {
	data class Heading(
		val heading: String,
		val first: Boolean,
	) : PlaceLine

	/** [bound], with its [keys], each outweighed where [overridden] says. */
	data class Place(
		val bound: Bound,
		val keys: PersistentList<Chord>,
		val overridden: PersistentMap<Chord, String>,
	) : PlaceLine
}

/**
 * The keys of [keymap]'s places, in their groups; [program] names a program by its key. [onBind] opens the window that
 * binds a key to a place; [onRemove] takes one of its keys away.
 */
@Composable
internal fun SidebarKeys(
	keymap: Keymap,
	program: (AppKey) -> String,
	onBind: (Bound) -> Unit,
	onRemove: (Bound, Chord) -> Unit,
) {
	val type = LocalType.current
	val lines = remember(keymap) { linesOf(keymap, program) }

	Card(Modifier.fillMaxSize()) {
		LazyScrollArea(
			Modifier.fillMaxSize(),
			padding = PaddingValues(horizontal = Space.xs, vertical = Space.xs),
			tag = "sidebar-keys",
			scrollbarTag = "sidebar-keys-scrollbar",
		) {
			items(lines, key = { line -> line.toString() }) { line ->
				when (line) {
					is PlaceLine.Heading -> Heading(line)
					is PlaceLine.Place ->
						PlaceRow(
							line,
							keymap.labelOf(line.bound),
							whereOf(line.bound, keymap),
							glyphOf(line.bound, keymap),
							onBind,
							onRemove,
						)
				}
			}
			if (lines.isEmpty())
				item(key = "none") {
					Text("Nothing is pinned.", style = type.muted, modifier = Modifier.padding(Space.m))
				}
		}
	}
}

/** [keymap]'s places, under the headings of their groups, as the tab lists them. */
private fun linesOf(keymap: Keymap, program: (AppKey) -> String): List<PlaceLine> {
	val quick = keymap.sidebar.quick

	fun pinned(reaches: Set<Reach>) =
		quick.pins.filter { it.reach in reaches }.map { Bound.Pinned(it.spot, it.reach) }

	val programs =
		quick.pins
			.mapNotNull {
				(it.reach as? Reach.Program)?.app
			}.distinct()
			.sortedBy(program)

	val groups =
		listOf(
			Sidebar.headingOf(Reach.Everywhere) to pinned(setOf(Reach.Everywhere, Reach.Explorer)),
		) +
			(Sidebar.headingOf(Reach.Pickers) to pinned(setOf(Reach.Pickers))) +
			programs.map { app -> program(app) to pinned(setOf(Reach.Program(app))) } +
			PickerKind.entries.map { kind -> kind.label to pinned(setOf(Reach.Picker(kind))) } +
			(
				Sidebar.FILESYSTEMS to
					(keymap.sidebar.drives.map { it.path } + quick.drives.keys).distinct().map(
						Bound::Drive,
					)
			)

	return groups
		.filter { (_, bound) -> bound.isNotEmpty() }
		.flatMapIndexed { at, (heading, bound) ->
			listOf(PlaceLine.Heading(heading, first = at == 0)) +
				bound.map { place ->
					val keys = keymap.keysOf(place)

					PlaceLine.Place(
						place,
						keys.toPersistentList(),
						keys
							.mapNotNull { chord ->
								overriddenOf(keymap, place, chord, program)?.let {
									chord to
										it
								}
							}.toMap()
							.toPersistentMap(),
					)
				}
		}
}

/** Where, and by what, [chord] of [bound]'s is outweighed: none, where it is heard wherever [bound] is. */
internal fun overriddenOf(
	keymap: Keymap,
	bound: Bound,
	chord: Chord,
	program: (AppKey) -> String,
): String? =
	keymap
		.clashes(bound, chord)
		.filterIsInstance<Clash.OverriddenBy>()
		.joinToString("\n") {
			"Overridden in ${it.where.said(program).lowercase()} by “${keymap.labelOf(it.other)}”"
		}.ifEmpty { null }

/** What the tab says of where [bound] is, under its name: a folder's path, or that it is the explorer's alone. */
private fun whereOf(bound: Bound, keymap: Keymap): String? =
	when (bound) {
		is Bound.Pinned ->
			listOfNotNull(
				keymap.sidebar
					.itemOf(bound.spot)
					?.path
					?.toString(),
				"Explorer only".takeIf { bound.reach == Reach.Explorer },
			).joinToString(" · ").ifEmpty { null }
		is Bound.Drive -> bound.path.toString()
		is Bound.Acting -> null
	}

/** A group's heading, with a rule over every one but the first. */
@Composable
private fun Heading(line: PlaceLine.Heading) {
	val type = LocalType.current

	Column(Modifier.fillMaxWidth().testTag("place-group:${line.heading}")) {
		if (!line.first) {
			Spacer(Modifier.height(Space.s))
			Divider()
		}
		Text(
			line.heading,
			style = type.strong,
			maxLines = 1,
			modifier =
				Modifier.padding(
					start = Space.s,
					end = Space.s,
					top = Space.m,
					bottom = Space.xs,
				),
		)
	}
}

/** One place: its icon, name and where it is, and its keys on caps, the + after them binding another. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlaceRow(
	line: PlaceLine.Place,
	label: String,
	where: String?,
	glyph: Glyph,
	onBind: (Bound) -> Unit,
	onRemove: (Bound, Chord) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val hover = remember { MutableInteractionSource() }
	val hovered by hover.collectIsHoveredAsState()

	Row(
		Modifier
			.fillMaxWidth()
			.background(
				if (hovered) palette.hover else Color.Transparent,
				RoundedCornerShape(Radius.medium),
			).hoverable(hover)
			.padding(horizontal = Space.s, vertical = Space.xs)
			.testTag("place-keys:$label"),
		verticalAlignment = Alignment.CenterVertically,
		horizontalArrangement = Arrangement.spacedBy(Space.m),
	) {
		Row(
			Modifier.weight(0.45f),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(Space.s),
		) {
			GlyphIcon(glyph, palette.textMuted, type.icon)
			Column(Modifier.weight(1f)) {
				Text(label, style = type.body, maxLines = 1, overflow = TextOverflow.Ellipsis)
				where?.let {
					Text(
						it,
						style = type.muted.copy(color = palette.textFaint),
						maxLines = 1,
						overflow = TextOverflow.Ellipsis,
					)
				}
			}
		}
		FlowRow(
			Modifier.weight(0.55f),
			horizontalArrangement = Arrangement.spacedBy(Space.xs),
			verticalArrangement = Arrangement.spacedBy(Space.xs),
		) {
			line.keys.forEach { chord ->
				Outweighed(line.overridden[chord], chord) {
					Chip(
						chord.toString(),
						Modifier.testTag("place-chord:$label:$chord"),
						removeTag = "place-remove:$label:$chord",
						onRemove = { onRemove(line.bound, chord) },
					) { onBind(line.bound) }
				}
			}
			Chip("+", Modifier.testTag("place-chord:$label:+")) { onBind(line.bound) }
		}
	}
}

/**
 * [cap], a key of something, with a mark after it where it is outweighed somewhere ([where]: where, and by what), which
 * says so when the pointer rests on it.
 */
@Composable
internal fun Outweighed(where: String?, chord: Chord, cap: @Composable () -> Unit) {
	val palette = LocalPalette.current
	val type = LocalType.current

	if (where == null)
		cap()
	else
		Tip(where) {
			Row(
				verticalAlignment = Alignment.CenterVertically,
				horizontalArrangement = Arrangement.spacedBy(Space.xxs),
			) {
				cap()
				GlyphIcon(
					Glyph.Warning,
					palette.textMuted,
					type.icon * 0.7f,
					Modifier.testTag("outweighed:$chord"),
				)
			}
		}
}

/**
 * What the page that rebinds [layer]'s keys says of them, which the bindings alone cannot: each key of an action that
 * something more particular has somewhere it is heard (a place of the sidebar, or an action set for pickers), marked
 * with where, and by what.
 */
internal fun marksOf(
	keymap: Keymap,
	layer: KeyLayer,
	program: (AppKey) -> String,
): BindingMarks {
	val pickers = layer == PICKER_KEYS

	return BindingMarks(
		of =
			(if (pickers) keymap.pickers else keymap.explorer)
				.chords
				.mapNotNull { (action, chords) ->
					val bound =
						if (pickers)
							keymap.inPickers(action)
						else
							Bound.Acting(action)

					chords
						.mapNotNull { chord ->
							overriddenOf(keymap, bound, chord, program)?.let { chord to ChordMark(it) }
						}.takeIf { it.isNotEmpty() }
						?.let { action to BindingMark(it.toMap().toPersistentMap(), grave = false) }
				}.toMap()
				.toPersistentMap(),
	)
}
