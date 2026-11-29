package prism.launcher

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Path
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.browser.BrowserTheme
import prism.browser.StaticFinder
import prism.browser.composedDuring
import prism.index.Index
import prism.index.Indexer
import prism.window.OpenWindows

/** How much of the launcher its arrows compose again: the result they leave, and the one they reach. */
@OptIn(ExperimentalTestApi::class)
class RecompositionTest {
	@TempDir
	lateinit var home: Path

	@Test
	fun theArrowsComposeTheResultTheyLeaveAndTheResultTheyReach() =
		runComposeUiTest {
			val folder = home.resolve("docs").createDirectories()

			repeat(1500) { folder.resolve("file-%04d.txt".format(it)).writeText("x") }

			val finder =
				StaticFinder(Index.EMPTY.with(Indexer(mounts = emptyList()).index(home)), home = home)

			setContent {
				val scope = rememberCoroutineScope()

				val session =
					remember {
						LauncherSession(
							LauncherServices(
								FakeDesktop(home),
								finder,
								MemoryLaunches(),
								home,
								clock = Clock.fixed(Instant.parse("2026-11-14T10:00:00Z"), ZoneOffset.UTC),
								windows = { OpenWindows.Unavailable },
								report = { _, failure -> throw failure },
							),
							FakeHost(),
							scope,
						)
					}

				BrowserTheme { LauncherView(session, launcherBindings()) }
			}
			onNodeWithTag("launcher-query").performTextInput("file-00")
			waitForIdle()

			val moves = 8
			val (_, composed) =
				composedDuring {
					repeat(moves) {
						onNodeWithTag("launcher-query").performKeyInput { pressKey(Key.DirectionDown) }
						waitForIdle()
					}
				}

			assertEquals(2 * moves, composed["ResultItem"], "$composed")
		}
}
