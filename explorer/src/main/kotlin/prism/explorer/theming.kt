package prism.explorer

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import prime.colour.Rgb
import prime.ui.Palette
import prime.ui.PaletteColour
import prime.ui.color
import prime.ui.get
import prime.ui.rgb
import prime.ui.with
import prism.preferences.NamedTheme
import prism.preferences.ThemeName
import prism.preferences.themeNamed

/*
 * The themes as the preferences window's Themes page edits them: those the user made, beside what they were when
 * the window opened, the one the page shows, and the colour of it being picked, where one is. Nothing here is a
 * theme any window is drawn in until the window applies; the one exception is seen and not kept: while a colour is
 * being picked, every window is drawn in the theme shown with that colour ([Theming.tried]), to see what it does.
 */

/**
 * A colour being picked: [which] of the theme shown, what it was [before] the picker opened, and what the picker
 * has made of it since, its [colour] and how much of it there is ([opacity]). Left without being accepted, the
 * theme's colour is as it was.
 */
@Immutable
data class Picking(
	val which: PaletteColour,
	val before: Color,
	val colour: Rgb = before.rgb(),
	val opacity: Float = before.alpha,
) {
	/** The colour as picked: the very one it was, where the picker changed nothing. */
	val now: Color
		get() =
			if (colour == before.rgb() && opacity == before.alpha)
				before
			else
				colour.color(opacity)
}

/**
 * The themes the user made, as they were applied ([base]) and as the page has them ([made]); the theme the page
 * [shown], prism's own or one of those; its name as it is being typed, where that is no name it can have
 * ([naming]); and the colour being picked ([picking]).
 */
@Immutable
data class Theming(
	val base: PersistentList<NamedTheme> = persistentListOf(),
	val made: PersistentList<NamedTheme> = base,
	val shown: ThemeName = ThemeName.LIGHT,
	val naming: String? = null,
	val picking: Picking? = null,
) {
	/** Every theme there is to choose and to copy: prism's own, then the user's. */
	val all: PersistentList<NamedTheme> get() =
		(NamedTheme.BUILT_IN + made)
			.toPersistentList()

	/** The theme the page shows: prism's light one, where the one it showed is gone. */
	val theme: NamedTheme get() = themeNamed(shown, made) ?: NamedTheme.BUILT_IN.first()

	/** Whether the theme shown can be changed: prism's own cannot. */
	val editable: Boolean get() = !theme.name.builtIn

	val changed: Boolean get() = made != base

	/** What every window is drawn in while a colour is being picked: the theme shown, with the colour as picked. */
	val tried: Palette? get() = picking?.let { theme.palette.with(it.which, it.now) }

	/** What is wrong with the name being typed, where it is no name the theme can have. */
	val unfit: String?
		get() =
			naming?.let {
				ThemeName(it).unfit(
					all.map(NamedTheme::name).filterNot { name ->
						name ==
							shown
					},
				)
			}

	fun showing(name: ThemeName): Theming = copy(shown = name, naming = null, picking = null)

	/** These, with a copy of the theme shown, under a name no theme has, which is then the one shown. */
	fun copied(): Theming {
		val names = all.map(NamedTheme::name)

		val name =
			generateSequence(1) { it + 1 }
				.map {
					ThemeName(
						"${theme.name.name} copy" +
							if (it == 1)
								""
							else
								" $it",
					)
				}.first { it.unfit(names) == null }

		return copy(made = made.adding(NamedTheme(name, theme.palette))).showing(name)
	}

	/** These, with the theme shown gone, where it is the user's. */
	fun removed(): Theming =
		if (editable)
			copy(made = made.removingAll { it.name == shown }).showing(ThemeName.LIGHT)
		else
			this

	/**
	 * These, with [text] typed as the name of the theme shown: it is called that at once where it can be, and until
	 * then is called what it was, the text kept beside it to be typed on.
	 */
	fun named(text: String): Theming {
		val name = ThemeName(text)
		val others = all.map(NamedTheme::name).filterNot { it == shown }

		return if (!editable)
			this
		else if (name.unfit(others) == null)
			copy(
				made =
					made
						.map {
							if (it.name ==
								shown
							)
								it.copy(name = name)
							else
								it
						}.toPersistentList(),
				shown = name,
				naming = null,
			)
		else
			copy(naming = text)
	}

	/** These, with the picker opened on the theme shown's [which]. */
	fun picking(which: PaletteColour): Theming =
		if (editable)
			copy(picking = Picking(which, theme.palette[which]))
		else
			this

	/** These, as [change] makes the colour being picked. */
	fun picked(change: Picking.() -> Picking): Theming = copy(picking = picking?.change())

	/** These, with the colour picked the theme's, and the picker closed. */
	fun accepted(): Theming =
		copy(
			made =
				made
					.map { theme ->
						if (theme.name == shown && picking != null)
							theme.copy(palette = theme.palette.with(picking.which, picking.now))
						else
							theme
					}.toPersistentList(),
			picking = null,
		)

	/** These, with the picker closed and the colour as it was. */
	fun dismissed(): Theming = copy(picking = null)
}

/** These, with [text] typed as the name of the theme shown, which is still the one chosen wherever it was. */
fun Settings.themeNamed(text: String): Settings {
	val was = theming.shown
	val named = theming.named(text)

	return copy(theming = named).edit { copy(themes = themes.renamed(was, named.shown)) }
}

/** These, with the theme shown gone, and prism's own chosen wherever it was. */
fun Settings.themeRemoved(): Settings {
	val gone = theming.shown

	return if (theming.editable)
		copy(theming = theming.removed()).edit { copy(themes = themes.without(gone)) }
	else
		this
}
