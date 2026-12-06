package prism.app

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import prism.browser.Palette
import prism.cli.ParamType
import prism.macos.prefersDark
import prism.platform.Os
import prism.portal.ColorScheme
import prism.portal.sessionColorScheme
import prism.preferences.PreferenceStore
import prism.preferences.Theme
import prism.preferences.preferences

/*
 * Which palette prism's windows are drawn in: the one the user's theme names (the preferences' Display page, and the
 * launcher's settings), which is light, dark, or the desktop's. The desktop's is the one its colour scheme asks for,
 * as the portal reports it and each time it changes: dark where the user prefers dark, light otherwise, and light
 * where there is no session bus or no portal to ask. On a Mac, the appearance the user has chosen in System Settings,
 * asked each second (it is one preference read, and the system says nothing of a change to a process that is not an
 * application of its own). The theme is followed as the preferences change, so a window changes palette as it is
 * applied; a command line that names one (`--theme`) has that one throughout, whatever the preferences say.
 */

/** `--theme`'s words: each theme's. */
internal val THEME: ParamType<Theme> = ParamType.choice(Theme.entries) { it.word }

/** The palette [theme] gives where the desktop prefers [scheme]. */
fun paletteOf(theme: Theme, scheme: ColorScheme): Palette =
	when (theme.on()) {
		Theme.Light -> Palette.Light
		Theme.Dark -> Palette.Dark
		Theme.Auto ->
			if (scheme == ColorScheme.PreferDark)
				Palette.Dark
			else
				Palette.Light
	}

/**
 * The palette [theme] gives, as it changes: its own alone where it names one, and the desktop's scheme's, asked of the
 * session bus [environment] names, where it follows the desktop.
 */
fun palettesOf(
	theme: Theme,
	environment: Map<String, String> = System.getenv(),
): Flow<Palette> =
	when (theme.on()) {
		Theme.Light, Theme.Dark -> flowOf(paletteOf(theme, ColorScheme.NoPreference))
		Theme.Auto -> desktopColorScheme(environment).map { paletteOf(theme, it) }
	}

/** The theme windows are drawn in: [given], where a command line named one, and [preferences]' as they change. */
internal fun themeOf(given: Theme?, preferences: PreferenceStore): Flow<Theme> =
	given?.let(::flowOf) ?: preferences.preferences.map { it.theme }

/**
 * The palette a window is drawn in, as it follows it: [first], what it is as the window opens, and [palettes], each
 * one after. The desktop is asked only while the theme follows it, on one connection, open until this is closed.
 */
class Appearance private constructor(
	val first: Palette,
	val palettes: Flow<Palette>,
	private val scope: CoroutineScope,
) : AutoCloseable {
	override fun close() {
		scope.cancel()
	}

	companion object {
		/**
		 * How long a window waits for the portal's first answer before it opens light. The portal answers in
		 * milliseconds; this is for a session whose portal is slow to start, so the window is never held up long.
		 */
		private val FIRST_ANSWER = 500.milliseconds

		/**
		 * The palette of [themes], each as it is the theme: the desktop's scheme asked of the session bus [environment]
		 * names. A theme that follows the desktop keeps the palette there was until the desktop has answered.
		 */
		@OptIn(ExperimentalCoroutinesApi::class)
		fun follow(
			themes: Flow<Theme>,
			environment: Map<String, String> = System.getenv(),
		): Appearance {
			val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
			val palettes =
				themes
					.distinctUntilChanged()
					.flatMapLatest { palettesOf(it, environment) }
					.distinctUntilChanged()
					.shareIn(scope, SharingStarted.Eagerly, replay = 1)

			val first =
				runBlocking { withTimeoutOrNull(FIRST_ANSWER) { palettes.first() } }
					?: Palette.Light

			return Appearance(first, palettes, scope)
		}

		/** The palette of one [theme] throughout. */
		fun follow(
			theme: Theme,
			environment: Map<String, String> = System.getenv(),
		): Appearance = follow(flowOf(theme), environment)
	}
}

/** The desktop's colour scheme, as it changes: the portal's on Linux, the appearance chosen on a Mac. */
fun desktopColorScheme(
	environment: Map<String, String> = System.getenv(),
): Flow<ColorScheme> =
	when (Os.current) {
		Os.MacOS -> macColorScheme()
		Os.Linux, Os.Windows -> sessionColorScheme(environment)
	}

/** A Mac's appearance, asked every [every]: dark or light, as it is first and each time it changes. */
fun macColorScheme(every: Duration = 1.seconds): Flow<ColorScheme> =
	flow {
		while (true) {
			emit(
				if (prefersDark())
					ColorScheme.PreferDark
				else
					ColorScheme.PreferLight,
			)
			delay(every)
		}
	}.distinctUntilChanged().flowOn(Dispatchers.IO)
