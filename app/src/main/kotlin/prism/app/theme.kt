package prism.app

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import prime.appearance.Appearance
import prime.appearance.Theme
import prime.appearance.Tone
import prime.cli.ParamType
import prime.ui.Palette
import prism.preferences.PreferenceStore
import prism.preferences.preferences

/*
 * Which palette prism's windows are drawn in: the one the user's theme names (the preferences' Display page, and the
 * launcher's settings), which is light, dark, or the desktop's, as the libraries follow it (prime.appearance: the
 * portal's colour scheme on Linux, the appearance chosen in System Settings on a Mac). The theme is followed as the
 * preferences change, so a window changes palette as it is applied; a command line that names one (`--theme`) has
 * that one throughout, whatever the preferences say.
 */

/** `--theme`'s words: each theme's name, as a command line writes one (`auto`, `light`, `dark`). */
internal val THEME: ParamType<Theme> =
	ParamType.choice(Theme.entries) {
		it.name.lowercase()
	}

/** The theme windows are drawn in: [given], where a command line named one, and [preferences]' as they change. */
internal fun themeOf(given: Theme?, preferences: PreferenceStore): Flow<Theme> =
	given?.let(::flowOf) ?: preferences.preferences.map { it.theme }

/** The palette a window of this tone is drawn in. */
val Tone.palette: Palette get() =
	when (this) {
		Tone.Light -> Palette.Light
		Tone.Dark -> Palette.Dark
	}

/** The palette a window opens in. */
val Appearance.opening: Palette get() = first.palette

/** Each palette the window is drawn in after that, as the theme and the desktop change. */
val Appearance.palettes: Flow<Palette> get() = tones.map { it.palette }
