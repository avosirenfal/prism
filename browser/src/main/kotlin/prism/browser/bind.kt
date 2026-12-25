package prism.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.toPersistentList
import prime.keys.Chord
import prime.keys.mouseChords
import prime.ui.Act
import prime.ui.ButtonRow
import prime.ui.Chip
import prime.ui.Glyph
import prime.ui.GlyphIcon
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.Modal
import prime.ui.Radius
import prime.ui.Space
import prime.ui.Tip
import prism.preferences.AppKey

/*
 * The window that binds a key to something (docs/explorer.md, "Binding a key"): to a place of the sidebar, from its
 * menu. A key pressed in its field, or a mouse button pressed over it, is the key offered; and under it, where it would
 * be heard, and what else has it there: what it takes the key from, as particular as it is ("Replaces"); what it
 * outweighs where both are heard, which keeps the key everywhere else ("Overrides"); and what outweighs it, and where
 * ("Overridden by"). Its keys as they are can be taken away there too. "Apply" keeps what was done; Escape, or
 * "Cancel", leaves it undone. Escape is never offered, since it leaves; nor Tab, which goes on to the buttons.
 */

/**
 * The window that binds a key to [bound], with every key [keymap] binds to know what else has it; [program] names a
 * program by its key, as where a key is heard says. [onDone] is told the keys as they are to be, or none, for nothing
 * changed.
 */
@Composable
fun BindLayer(
	bound: Bound,
	keymap: Keymap,
	program: (AppKey) -> String,
	onDone: (Keymap?) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	// The keys as this window has them: those taken away here gone, the one pressed not yet among them.
	var draft by remember(keymap, bound) { mutableStateOf(keymap) }
	var pressed by remember(bound) { mutableStateOf<Chord?>(null) }
	val field = remember { FocusRequester() }
	var listening by remember { mutableStateOf(false) }
	val made = pressed?.let { draft.binding(bound, it) } ?: draft
	val changed = made != keymap
	val keys = draft.keysOf(bound).toPersistentList()
	val clashes = pressed?.takeIf { it !in keys }?.let { draft.clashes(bound, it) }.orEmpty()

	fun said(windows: Windows): String = windows.said(program)

	Modal(
		"Bind shortcut",
		onDismiss = { onDone(null) },
		tag = "bind",
		focus = field,
		buttons = {
			ButtonRow(
				Act("Apply", "bind-apply", changed) { onDone(made) },
				secondary = listOf(Act("Cancel", "bind-cancel") { onDone(null) }).toPersistentList(),
			)
		},
	) {
		Row(
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(Space.s),
		) {
			GlyphIcon(glyphOf(bound, keymap), palette.textMuted, type.icon)
			Text(
				keymap.labelOf(bound),
				style = type.strong,
				maxLines = 1,
				overflow = TextOverflow.Ellipsis,
				modifier = Modifier.testTag("bind-label"),
			)
		}
		// The field that hears the key: a key pressed in it, or a mouse button pressed over it.
		Row(
			Modifier
				.fillMaxWidth()
				.height(type.control)
				.background(palette.field, RoundedCornerShape(Radius.medium))
				.border(
					if (listening) 2.dp else 1.dp,
					if (listening)
						palette.focus
					else
						palette.fieldEdge,
					RoundedCornerShape(Radius.medium),
				).focusRequester(field)
				.onFocusChanged { listening = it.isFocused }
				.focusable()
				.onPreviewKeyEvent { key ->
					when {
						// Escape leaves, as in any modal; Tab goes on to the buttons.
						key.key == Key.Escape || key.key == Key.Tab -> false
						key.type != KeyEventType.KeyDown -> true
						else -> true.also { Chord.of(key)?.let { pressed = it } }
					}
				}.mouseChords { pressed = it }
				.testTag("bind-field")
				.padding(horizontal = Space.m),
			verticalAlignment = Alignment.CenterVertically,
			horizontalArrangement = Arrangement.spacedBy(Space.s),
		) {
			GlyphIcon(Glyph.Keyboard, palette.textMuted, type.icon * 0.9f)
			Text(
				pressed?.toString() ?: "Press keys or a mouse button",
				style =
					if (pressed ==
						null
					)
						type.body.copy(color = palette.textFaint)
					else
						type.strong,
				maxLines = 1,
				modifier = Modifier.testTag("bind-pressed"),
			)
		}
		Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
			Line("Works in", null) {
				Text(
					keymap.windowsOf(bound)?.let(::said) ?: "Nowhere",
					style = type.body,
					modifier = Modifier.testTag("bind-where"),
				)
			}
			Line("Current", null) {
				Keys(keys, onRemove = { removed -> draft = draft.unbinding(bound, removed) })
			}
			if (pressed in keys)
				Line("", null) {
					Text(
						"Already bound",
						style = type.muted,
						modifier = Modifier.testTag("bind-already"),
					)
				}
			for ((label, tip, kind) in CLASHES) {
				val these = clashes.filter(kind)

				if (these.isNotEmpty())
					Line(label, tip) {
						Column(Modifier.testTag("bind-clash:$label")) {
							for (clash in these)
								Text(
									"${draft.labelOf(clash.other)} · ${said(clash.where)}",
									style =
										type.body.copy(
											color =
												if (clash is Clash.Replaces)
													palette.dangerText
												else
													palette.text,
										),
									maxLines = 2,
									overflow = TextOverflow.Ellipsis,
								)
						}
					}
			}
		}
		LaunchedEffect(Unit) { field.requestFocus() }
	}
}

/** Each kind of clash as the window says it: what it is called, what its tooltip says, and which clashes it is. */
private val CLASHES: List<Triple<String, String, (Clash) -> Boolean>> =
	listOf(
		Triple("Replaces", "Loses this shortcut") { it is Clash.Replaces },
		Triple("Overrides", "Keeps it where this is not heard") { it is Clash.Overrides },
		Triple("Overridden by", "Heard instead of this there") { it is Clash.OverriddenBy },
	)

/** How wide the labels down the side of the window that binds a key are. */
private val LABEL = 112.dp

/** One line of what the window says: [label] (and its [tip]) down the side, and [value] beside it. */
@Composable
private fun Line(label: String, tip: String?, value: @Composable RowScope.() -> Unit) {
	val type = LocalType.current

	Row(
		verticalAlignment = Alignment.Top,
		horizontalArrangement = Arrangement.spacedBy(Space.m),
	) {
		Row(Modifier.width(LABEL)) {
			val text = @Composable { Text(label, style = type.muted, maxLines = 1) }

			tip?.let { Tip(it) { text() } } ?: text()
		}
		value()
	}
}

/** The keys bound as they are: each on a cap, taken away by its ×; or none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RowScope.Keys(keys: PersistentList<Chord>, onRemove: (Chord) -> Unit) {
	val type = LocalType.current

	if (keys.isEmpty())
		Text("None", style = type.muted, modifier = Modifier.testTag("bind-none"))
	else
		FlowRow(
			Modifier.weight(1f),
			horizontalArrangement = Arrangement.spacedBy(Space.xs),
			verticalArrangement = Arrangement.spacedBy(Space.xs),
		) {
			for (key in keys)
				Chip(
					key.toString(),
					Modifier.testTag("bind-key:$key"),
					removeTag = "bind-remove:$key",
					onRemove = { onRemove(key) },
				) {}
		}
}

/** The icon of what [bound] is: the sidebar's own, for a place; a key, for an action. */
fun glyphOf(bound: Bound, keymap: Keymap): Glyph =
	when (bound) {
		is Bound.Acting -> Glyph.Keyboard
		is Bound.Pinned -> keymap.sidebar.itemOf(bound.spot)?.let(::glyphOf) ?: Glyph.Folder
		is Bound.Drive -> Glyph.Drive
	}
