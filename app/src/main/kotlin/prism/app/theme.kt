package prism.app

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import prime.appearance.Appearance
import prime.appearance.Theme
import prime.cli.ParamType
import prime.ui.Palette
import prism.preferences.PreferenceStore
import prism.preferences.ThemeStore
import prism.preferences.paletteOf
import prism.preferences.preferences

/*
 * Which palette prism's windows are drawn in: the one the user's theme names (the preferences' Display page, and the
 * launcher's settings), which is light, dark, or the desktop's, as the libraries follow it (prime.appearance: the
 * portal's colour scheme on Linux, the appearance chosen in System Settings on a Mac). The theme is followed as the
 * preferences change, so a window changes palette as it is applied; a command line that names one (`--theme`) has
 * that one throughout, whatever the preferences say. Light and dark are each drawn in the theme the preferences
 * choose for it: prism's own, or one the user made (prism.preferences.ThemeStore).
 */

/** `--theme`'s words: each theme's name, as a command line writes one (`auto`, `light`, `dark`). */
internal val THEME: ParamType<Theme> =
	ParamType.choice(Theme.entries) {
		it.name.lowercase()
	}

/** The theme windows are drawn in: [given], where a command line named one, and [preferences]' as they change. */
internal fun themeOf(given: Theme?, preferences: PreferenceStore): Flow<Theme> =
	given?.let(::flowOf) ?: preferences.preferences.map { it.theme }

/**
 * The palette a window opens in: that of the theme [preferences] choose for the tone it opens in, among prism's own
 * and those the user [made].
 */
fun Appearance.opening(preferences: PreferenceStore, made: ThemeStore): Palette =
	paletteOf(first, preferences.preferences.value.themes, made.themes.value)

/**
 * Each palette the window is drawn in after that, as the theme and the desktop change, as another theme is chosen
 * for light or for dark, and as the themes the user [made] are applied changed; and while the preferences window
 * tries one out, that one.
 */
fun Appearance.palettes(preferences: PreferenceStore, made: ThemeStore): Flow<Palette> =
	combine(
		tones.onStart { emit(first) },
		preferences.preferences.map { it.themes }.distinctUntilChanged(),
		made.themes,
		made.tried,
	) { tone, chosen, themes, tried -> tried ?: paletteOf(tone, chosen, themes) }
