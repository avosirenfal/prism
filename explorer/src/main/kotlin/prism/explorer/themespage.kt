package prism.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import prime.appearance.Tone
import prime.ui.Act
import prime.ui.ButtonRow
import prime.ui.Card
import prime.ui.Changer
import prime.ui.ColourChooser
import prime.ui.ColourGroup
import prime.ui.Emphasis
import prime.ui.Field
import prime.ui.Glyph
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.Modal
import prime.ui.ModalWidth
import prime.ui.PaletteColour
import prime.ui.PushButton
import prime.ui.Radius
import prime.ui.Section
import prime.ui.Select
import prime.ui.SettingRow
import prime.ui.checkered
import prime.ui.get
import prime.ui.rememberPart
import prime.ui.rgb
import prime.ui.tabular
import prime.ui.written
import prism.preferences.NamedTheme
import prism.preferences.ThemeName
import prism.preferences.ToneThemes
import prism.preferences.themeNamed
import prime.ui.Page as PageLayout

/*
 * The preferences window's Themes page: which theme windows are drawn in where they are light and where they are
 * dark, and the themes themselves. Prism's own two are shown and never changed; a new theme is a copy of whichever
 * is shown, and every colour of one the user made is picked in a window over the page. While that window is open
 * every window of prism is drawn in the theme with the colour as picked; Cancel leaves the colour as it was, and
 * nothing of any theme is kept, or drawn once the picker has closed, until the preferences are applied.
 */

/** The Themes page. */
@Composable
internal fun ThemesPage(settings: Settings, change: Changer<Settings>) {
	val theming = settings.theming
	val listed = theming.all
	val names = listed.map(NamedTheme::name).toPersistentList()
	val chosen = settings.edited.themes
	val editing = change.rememberPart(Settings::theming) { copy(theming = it) }

	@Composable
	fun ToneRow(title: String, tone: Tone, tag: String) =
		SettingRow(title) {
			Select(
				names,
				// Prism's own for the tone, where the one chosen is gone.
				themeNamed(chosen.of(tone), theming.made)?.name ?: ToneThemes().of(tone),
				ThemeName::name,
				Modifier.width(SELECT_WIDTH).testTag(tag),
			) { name -> change { it.edit { copy(themes = themes.with(tone, name)) } } }
		}

	PageLayout(
		"Themes",
		"The colours windows are drawn in. Whether a window is light or dark is the theme " +
			"chosen on the Display page, or the desktop's.",
	) {
		Section("In use") {
			Card {
				ToneRow("Light mode", Tone.Light, "theme-light")
				ToneRow("Dark mode", Tone.Dark, "theme-dark")
			}
		}
		Section(
			"Edit",
			description =
				if (theming.editable)
					"Colours changed here are kept when the preferences are applied."
				else
					"Light and Dark are prism's own and cannot be changed. " +
						"A new theme is a copy of the one shown, which can be.",
			trailing = {
				PushButton(
					"New theme",
					Emphasis.Secondary,
					true,
					Modifier.testTag("theme-new"),
					glyph = Glyph.Plus,
				) { editing { it.copied() } }
			},
		) {
			Card {
				SettingRow("Theme") {
					Select(
						names,
						theming.theme.name,
						ThemeName::name,
						Modifier.width(SELECT_WIDTH).testTag("theme-shown"),
					) { name -> editing { it.showing(name) } }
				}
				SettingRow("Name", description = theming.unfit, enabled = theming.editable) {
					Field(
						theming.naming ?: theming.theme.name.name,
						{ text -> change { it.themeNamed(text) } },
						Modifier.width(SELECT_WIDTH).testTag("theme-name"),
						readOnly = !theming.editable,
					)
					PushButton(
						"Delete",
						Emphasis.Secondary,
						theming.editable,
						Modifier.testTag("theme-delete"),
						glyph = Glyph.Trash,
					) { change { it.themeRemoved() } }
				}
			}
		}
		ColourGroup.entries.forEach { group ->
			Section(group.label) {
				Card {
					PaletteColour.entries.filter { it.group == group }.forEach { which ->
						ColourRow(which, theming, editing)
					}
				}
			}
		}
	}
	theming.picking?.let { ColourModal(it, editing) }
}

private val SELECT_WIDTH = 220.dp

/** One colour of the theme shown: what it is, written as a file writes it, and the button that picks another. */
@Composable
private fun ColourRow(which: PaletteColour, theming: Theming, change: Changer<Theming>) {
	val palette = LocalPalette.current
	val colour = theming.theme.palette[which]
	val shape = RoundedCornerShape(Radius.medium)

	SettingRow(which.label, enabled = theming.editable) {
		Text(colour.written(), style = LocalType.current.muted.tabular())
		Box(
			Modifier
				.size(44.dp, 24.dp)
				.clip(shape)
				// Squares under it, which show through one that can be seen through.
				.drawBehind { checkered(size) }
				.background(colour)
				.border(1.dp, palette.borderStrong, shape)
				.testTag("colour:${which.name}"),
		)
		PushButton(
			"Change",
			Emphasis.Secondary,
			theming.editable,
			Modifier.testTag("pick:${which.name}"),
		) { change { it.picking(which) } }
	}
}

/**
 * The picker, over the page, moved about to see what is behind it and dimming nothing: what it changes is every
 * window. OK makes the colour picked the theme's, as Enter does where a colour is written; Cancel, and Escape,
 * leave it as it was.
 */
@Composable
private fun ColourModal(picking: Picking, change: Changer<Theming>) {
	Modal(
		picking.which.label,
		onDismiss = { change { it.dismissed() } },
		width = ModalWidth.Wide,
		outside = false,
		tag = "colour-modal",
		movable = true,
		dimmed = false,
		buttons = {
			ButtonRow(
				Act("OK", "colour-ok") { change { it.accepted() } },
				secondary =
					persistentListOf(
						Act("Cancel", "colour-cancel") {
							change { it.dismissed() }
						},
					),
			)
		},
	) {
		ColourChooser(
			picking.colour,
			picking.before.rgb(),
			onColour = { colour, _ -> change { it.picked { copy(colour = colour) } } },
			onSettle = {},
			onEnter = { change { it.accepted() } },
			onKey = { false },
			opacity = picking.opacity,
			opacityBefore = picking.before.alpha,
			onOpacity = { opacity, _ -> change { it.picked { copy(opacity = opacity) } } },
		)
	}
}
