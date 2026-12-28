package prism.browser

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import prime.keys.Chord
import prime.keys.mouseChords
import prime.ui.Palette
import prime.ui.PrimeTheme
import prime.ui.TitleBarTone
import prime.ui.Typography
import prime.window.NativeWindow
import prism.preferences.DateFormat
import prism.preferences.PreferenceStore
import prism.preferences.Scales
import prism.preferences.preferences

/**
 * [content] in its [window], as every window of prism hosts what it shows: the title bar, where the platform's window
 * manager draws one from what it is told (X11), asked for in [palette]'s tone; and [palette] itself.
 */
@Composable
fun HostedWindow(
	window: NativeWindow,
	palette: Palette,
	typography: Typography = Typography(),
	dates: DateFormat = DateFormat.Written,
	content: @Composable () -> Unit,
) {
	TitleBarTone(window, palette.isDark)
	PrimeTheme(palette, typography) {
		CompositionLocalProvider(LocalDateFormat provides dates, content = content)
	}
}

/**
 * A browser [session] (a picker's, or an explorer's) in its [window]: hosted as every window is ([HostedWindow]), with
 * the mouse's buttons bound as keys are, and every key bound as the user's [preferences] say, changing as they change.
 */
@Composable
fun HostedBrowser(
	window: NativeWindow,
	session: Session,
	preferences: PreferenceStore,
	palette: Palette,
) {
	val chords =
		remember {
			MutableSharedFlow<Chord>(
				extraBufferCapacity = 8,
				onBufferOverflow = BufferOverflow.DROP_OLDEST,
			)
		}

	val set by preferences.preferences.collectAsState()

	HostedWindow(window, palette, set.typography, set.dates) {
		HearingKeys(session, preferences) {
			CompositionLocalProvider(
				LocalSidebarScale provides
					set.scales.sidebar.coerceIn(
						Scales.SMALLEST,
						Scales.LARGEST,
					),
				LocalRows provides set.rows,
				LocalClipMarks provides set.clipMarks,
				LocalSidebarCollapse provides set.sidebarCollapse,
				LocalCompactActions provides set.compactActions,
			) {
				Box(Modifier.fillMaxSize().mouseChords { chords.tryEmit(it) }) {
					SessionBrowser(session, mouseChords = chords)
				}
			}
		}
	}
}

/**
 * [content], hearing the keys [session]'s window hears as [preferences] bind them ([LocalBindings]), with every key
 * they bind to say what a key bound anew would clash with ([LocalKeymap]): changing as the preferences change, and as
 * what the window's sidebar shows does.
 */
@Composable
fun HearingKeys(
	session: Session,
	preferences: PreferenceStore,
	content: @Composable () -> Unit,
) {
	val set by preferences.preferences.collectAsState()
	// Which window this is, and what its sidebar shows: what decides which keys it hears. What a session is, it stays;
	// what its sidebar shows changes as the preferences do.
	val seen by remember(session) {
		session.state.map { it.sidebar to it.context }.distinctUntilChanged()
	}.collectAsState(session.state.value.let { it.sidebar to it.context })
	val keymap = remember(set, seen.first) { Keymap.of(set, seen.first) }
	val bindings = remember(keymap, seen.second) { keymap.heardIn(seen.second) }

	CompositionLocalProvider(
		LocalBindings provides bindings,
		LocalKeymap provides keymap,
		content = content,
	)
}
