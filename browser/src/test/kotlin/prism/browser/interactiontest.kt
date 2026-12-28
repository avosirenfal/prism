package prism.browser

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.KeyInjectionScope
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.MouseInjectionScope
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.awt.Container
import java.awt.event.InputEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.ExperimentalCoroutinesApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.ui.LocalMotion
import prime.ui.LocalScrollSpeed
import prime.ui.PrimeTheme
import prime.ui.ScrollSpeed
import prism.desktop.freedesktop.FreedesktopTrash
import prism.desktop.freedesktop.XdgPlaces
import prism.preferences.Builtin
import prism.preferences.ClipMarks
import prism.preferences.ColumnId
import prism.preferences.Context
import prism.preferences.Hidden
import prism.preferences.JumpPause
import prism.preferences.Layout
import prism.preferences.Listings
import prism.preferences.MemoryPreferences
import prism.preferences.Order
import prism.preferences.PickerKind
import prism.preferences.Pin
import prism.preferences.PreferenceStore
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.ShownIn
import prism.preferences.SidebarCollapse
import prism.preferences.Sort
import prism.preferences.Spot
import prism.preferences.preferences
import prism.preferences.Role as WindowRole

/**
 * The picker as a user meets it: composed headless around a running [Session] over a real folder, then clicked,
 * double-clicked and typed at through Compose's own test input, and what it shows and how it ends checked.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class InteractionTest {
	@TempDir
	lateinit var work: Path

	/** The trash the tests' disk uses, so that nothing goes to the real one. */
	@TempDir
	lateinit var bin: Path

	/** What the picker put on the clipboard, in order. */
	private val copied = mutableListOf<String>()

	/** A small home: two folders, one with a folder of its own, and a few files. */
	private fun home(): Path {
		work.resolve("Documents/Taxes").createDirectories()
		work.resolve("Music").createDirectories()
		work.resolve("Documents/letter.odt").writeText("Dear")
		work.resolve("main.kt").writeText("fun main() {}")
		work.resolve("notes.md").writeText("# notes")
		work.resolve("todo.txt").writeText("everything")

		return work
	}

	/** Everything drawn, the window and what is open over it (a modal, a menu), as one picture at [file]. */
	private fun ComposeUiTest.shot(file: Path) {
		val roots = onAllNodes(isRoot())
		val layers =
			roots.fetchSemanticsNodes().indices.map {
				roots[it].captureToImage().toAwtImage()
			}

		val whole =
			BufferedImage(
				layers.maxOf { it.width },
				layers.maxOf { it.height },
				BufferedImage.TYPE_INT_ARGB,
			)

		whole.createGraphics().apply {
			layers.forEach { drawImage(it, 0, 0, null) }
			dispose()
		}
		Files.createDirectories(file.parent)
		ImageIO.write(whole, "png", file.toFile())
	}

	/** [test] run in a window of the test's usual size, or [size]. */
	private fun windowed(size: IntSize?, test: ComposeUiTest.() -> Unit) =
		if (size == null)
			runComposeUiTest { test() }
		else
			runDesktopComposeUiTest(size.width, size.height) { test() }

	/**
	 * The picker running over [folder] and choosing [choosing], with [check] to do to it once its folder is shown; as
	 * wide as the window, or as [width] says, which the check can change, as a window is made wider or narrower. The
	 * window is the test's usual, or [window] large.
	 */
	private fun picking(
		choosing: Choosing = Choosing.OneFile(),
		folder: Path = home(),
		width: State<Dp>? = null,
		finder: Finder? = null,
		preferences: PreferenceStore = MemoryPreferences(),
		speed: ScrollSpeed = ScrollSpeed.USUAL,
		clipboard: FileClipboard = MemoryFileClipboard(),
		offered: Offered = Offered.ALL,
		window: IntSize? = null,
		marks: ClipMarks = ClipMarks(),
		check: ComposeUiTest.(Session) -> Unit,
	) = windowed(window) {
		val running = arrayOfNulls<Session>(1)

		setContent {
			val scope = rememberCoroutineScope()

			val session =
				remember {
					Session(
						opened(
							choosing,
							folder,
							work,
							sidebarOf(XdgPlaces(), work, preferences.preferences.value),
							search =
								finder?.let { Search.Ready() } ?: Search.Unavailable(
									BrowserState.NO_INDEX,
								),
							offered = offered,
						),
						Services(
							JvmDisk(trash = FreedesktopTrash(bin)),
							finder,
							clipboard = clipboard,
							preferences = preferences,
						),
						scope,
						clipboard = { copied += it },
					)
				}

			running[0] = session
			PrimeTheme {
				// The keys as a window has them: the defaults, those of the actions that ship, and those its sidebar's
				// places are given, as the preferences bind them.
				HearingKeys(session, preferences) {
					CompositionLocalProvider(
						// Nothing moves for its own sake, so that the view comes to rest and can be looked at.
						LocalMotion provides false,
						LocalScrollSpeed provides speed,
						LocalClipMarks provides marks,
						LocalSidebarCollapse provides preferences.preferences.value.sidebarCollapse,
						LocalCompactActions provides preferences.preferences.value.compactActions,
					) {
						Box(width?.let { Modifier.width(it.value) } ?: Modifier) { SessionBrowser(session) }
					}
				}
			}
		}
		waitUntil(timeoutMillis = TIMEOUT) { running[0]?.state?.value?.listing is Listing.Read }
		waitForIdle()
		check(running[0]!!)
	}

	private fun ComposeUiTest.row(name: String): SemanticsNodeInteraction =
		onNodeWithTag("row:$name")

	/** Whether what is tagged [tag] is in sight, all of it. */
	private fun ComposeUiTest.inSight(tag: String): Boolean =
		runCatching {
			// Whole, not a sliver of it at the edge of what scrolls, which a press at its middle would miss.
			val node = onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()

			node.boundsInRoot.height >= node.size.height - 0.5f
		}.getOrDefault(false)

	/**
	 * The entries of the window that arranges quick access wheeled down until what is tagged [tag] is in sight, as a
	 * hand would: what scrolls there is scrolled by the wheel.
	 */
	private fun ComposeUiTest.wheelTo(tag: String) {
		repeat(80) {
			if (inSight(tag))
				return

			onNodeWithTag("quick-entries").performMouseInput {
				moveTo(center)
				scroll(2f)
				exit()
			}
			waitForIdle()
		}
		onNodeWithTag(tag).assertIsDisplayed()
	}

	/** No row of any of [names] is shown. */
	private fun ComposeUiTest.absent(vararg names: String) =
		names.forEach {
			assertEquals(0, onAllNodes(hasTestTag("row:$it")).fetchSemanticsNodes().size, it)
		}

	/** The small home, with a real picture, a video, a hidden file and a hidden folder besides. */
	private fun media(): Path =
		home().also {
			ThumbnailTest.picture(it, "photo.png", 400, 300)
			it.resolve("clip.mp4").writeText("not really")
			it.resolve(".secret").writeText("")
			it.resolve(".stash").createDirectories()
		}

	/** No menu is open. */
	private fun ComposeUiTest.noMenu() =
		assertEquals(0, onAllNodes(hasTestTag("menu")).fetchSemanticsNodes().size)

	/** [key] pressed with Ctrl held, on whatever has the keyboard. */
	private fun ComposeUiTest.ctrl(key: Key) =
		focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(key) } }

	/** A row pressed with the right button on its name's column: a fifth of the way across, where names are. */
	private fun MouseInjectionScope.rightClickName() =
		rightClick(
			Offset(
				width * 0.2f,
				height / 2f,
			),
		)

	/** The listing pressed with the right button where there is no row: its lower right corner. */
	private fun ComposeUiTest.rightClickNowhere() =
		onNodeWithTag("listing").performMouseInput {
			rightClick(Offset(width - 20f, height - 20f))
		}

	/**
	 * What has the keyboard. A menu or a notice open has a focus of its own, beside the window's, and it is what keys
	 * go to while it is open.
	 */
	private fun ComposeUiTest.focused(): SemanticsNodeInteraction =
		listOf(
			isFocused() and hasTestTag("menu"),
			isFocused() and hasAnyAncestor(hasTestTag("notice")),
			isFocused() and hasAnyAncestor(hasTestTag("search-layer")),
		).firstOrNull { onAllNodes(it).fetchSemanticsNodes().isNotEmpty() }
			?.let { onNode(it) }
			?: onNode(isFocused())

	/** The keyboard is on the control tagged [tag], or on the part of it that takes the keyboard. */
	private fun ComposeUiTest.focusIsIn(tag: String) =
		onNode(
			isFocused() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))),
		).assertExists()

	/** The text field inside the field tagged [tag]. */
	private fun ComposeUiTest.field(tag: String): SemanticsNodeInteraction =
		onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag(tag)))

	private fun ComposeUiTest.press(key: Key) = focused().performKeyInput { pressKey(key) }

	/**
	 * [key] pressed as a real keyboard sends it: down, then the [character] it types, then up. Compose's test keyboard
	 * sends only the first and last, so the character is sent as the window would have it, from an AWT event, through
	 * a maker of key events Compose keeps for itself (which may change with Compose's version, as this test would).
	 */
	@OptIn(InternalComposeUiApi::class)
	private fun ComposeUiTest.typing(key: Key, character: Char, ctrl: Boolean = false) {
		val held = if (ctrl) listOf(Key.CtrlLeft) else emptyList()

		focused().performKeyInput { (held + key).forEach { keyDown(it) } }
		focused().performKeyPress(
			KeyEvent(
				key,
				KeyEventType.Unknown,
				character.code,
				isCtrlPressed = ctrl,
				nativeEvent =
					java.awt.event.KeyEvent(
						Container(),
						java.awt.event.KeyEvent.KEY_TYPED,
						0,
						if (ctrl) InputEvent.CTRL_DOWN_MASK else 0,
						java.awt.event.KeyEvent.VK_UNDEFINED,
						character,
					),
			),
		)
		focused().performKeyInput { (held + key).reversed().forEach { keyUp(it) } }
	}

	/**
	 * [key] pressed as prism's own window sends it (window/keys.kt): a press that says no character, then, where the
	 * key types one, the [character] typed as an event of its own, then the release. With [said], the press says
	 * that character itself, as the presses of Compose's own windows do.
	 */
	@OptIn(InternalComposeUiApi::class)
	private fun ComposeUiTest.keyed(key: Key, character: Char? = null, said: Char? = null) {
		fun awt(id: Int, char: Char) =
			java.awt.event.KeyEvent(
				Container(),
				id,
				0,
				0,
				if (id == java.awt.event.KeyEvent.KEY_TYPED)
					java.awt.event.KeyEvent.VK_UNDEFINED
				else
					key.nativeKeyCode,
				char,
			)

		fun sent(type: KeyEventType, id: Int, char: Char) =
			focused().performKeyPress(
				KeyEvent(key, type, char.code, nativeEvent = awt(id, char)),
			)

		val none = java.awt.event.KeyEvent.CHAR_UNDEFINED

		sent(KeyEventType.KeyDown, java.awt.event.KeyEvent.KEY_PRESSED, said ?: none)
		character?.let { sent(KeyEventType.Unknown, java.awt.event.KeyEvent.KEY_TYPED, it) }
		sent(KeyEventType.KeyUp, java.awt.event.KeyEvent.KEY_RELEASED, none)
	}

	/** [key] pressed with Ctrl and Shift held. */
	private fun ComposeUiTest.ctrlShift(key: Key) =
		focused().performKeyInput {
			withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(key) } }
		}

	/** The wheel turned [notches] away from the user (larger) with Ctrl held, over the listing. */
	private fun ComposeUiTest.zoomByWheel(notches: Int) {
		focused().performKeyInput { keyDown(Key.CtrlLeft) }
		onNodeWithTag("listing").performMouseInput {
			moveTo(center)
			scroll(-notches.toFloat())
		}
		focused().performKeyInput { keyUp(Key.CtrlLeft) }
	}

	/** The wheel turned [notches] toward the user, down the list, over the listing. */
	private fun ComposeUiTest.wheel(notches: Int) {
		onNodeWithTag("listing").performMouseInput {
			moveTo(center)
			scroll(notches.toFloat())
		}
		waitForIdle()
	}

	/** Whether the picker is asking something, in a notice over it. */
	private fun ComposeUiTest.asked(): Boolean =
		onAllNodes(hasTestTag("notice")).fetchSemanticsNodes().isNotEmpty()

	private fun ComposeUiTest.bounds(name: String) =
		row(name).fetchSemanticsNode().boundsInRoot

	private fun ComposeUiTest.left(name: String): Float = bounds(name).left

	private fun ComposeUiTest.top(name: String): Float = bounds(name).top

	private fun ComposeUiTest.width(name: String): Float = bounds(name).width

	private fun ComposeUiTest.shows(folder: Path, row: String) {
		waitUntil(timeoutMillis = TIMEOUT) {
			onAllNodes(hasTestTag("row:$row")).fetchSemanticsNodes().isNotEmpty()
		}
		onNodeWithTag(
			"crumb:${if (folder == work) "Home" else folder.fileName}",
		).assertIsDisplayed()
	}

	private fun ComposeUiTest.ended(session: Session): Outcome {
		waitUntil(timeoutMillis = TIMEOUT) { session.outcome.isCompleted }

		return session.outcome.getCompleted()
	}

	@Test
	fun aClickChoosesARowAndNamesIt() =
		picking { session ->
			row("notes.md").performClick()
			row("notes.md").assertIsSelected()
			field("name").assertTextEquals("notes.md")

			row("todo.txt").performClick()
			row("notes.md").assertIsNotSelected()
			field("name").assertTextEquals("todo.txt")

			onNodeWithTag("accept").performClick()
			assertEquals(
				Outcome.Chosen(listOf(work.resolve("todo.txt")).toPersistentList()),
				ended(session),
			)
		}

	@Test
	fun aDoubleClickOpensAFolderAndTheToolbarGoesBack() =
		picking {
			row("Documents").performMouseInput { doubleClick() }
			shows(work.resolve("Documents"), "letter.odt")

			onNodeWithTag("back").performClick()
			shows(work, "notes.md")

			onNodeWithTag("forward").performClick()
			shows(work.resolve("Documents"), "Taxes")

			onNodeWithTag("up").performClick()
			shows(work, "notes.md")
			// Up lands on the folder it came from.
			waitUntil(timeoutMillis = TIMEOUT) {
				it.state.value.cursor
					?.at == RowId("Documents")
			}
		}

	@Test
	fun theKeyboardBrowsesAndChooses() =
		picking { session ->
			// The keyboard starts at the listing.
			onNodeWithTag("listing").assertIsFocused()

			press(Key.DirectionDown)
			row("Documents").assertIsSelected()

			press(Key.Enter)
			shows(work.resolve("Documents"), "letter.odt")

			press(Key.Backspace)
			shows(work, "notes.md")
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.cursor
					?.at ==
					RowId("Documents")
			}

			// Letters go to the row they start.
			press(Key.T)
			row("todo.txt").assertIsSelected()

			press(Key.Enter)
			assertEquals(
				Outcome.Chosen(listOf(work.resolve("todo.txt")).toPersistentList()),
				ended(session),
			)
		}

	@Test
	fun ctrlAndShiftChooseSeveral() =
		picking(Choosing.Files()) { session ->
			row("main.kt").performClick()
			onNodeWithTag("listing").performKeyInput { keyDown(Key.CtrlLeft) }
			row("todo.txt").performMouseInput { click() }
			onNodeWithTag("listing").performKeyInput { keyUp(Key.CtrlLeft) }

			row("main.kt").assertIsSelected()
			row("notes.md").assertIsNotSelected()
			row("todo.txt").assertIsSelected()

			onNodeWithTag("listing").performKeyInput { keyDown(Key.ShiftLeft) }
			row("main.kt").performMouseInput { click() }
			onNodeWithTag("listing").performKeyInput { keyUp(Key.ShiftLeft) }

			// Shift chooses the run from the last row clicked without it.
			row("main.kt").assertIsSelected()
			row("notes.md").assertIsSelected()
			row("todo.txt").assertIsSelected()
			field("name").assertTextEquals("\"main.kt\" \"notes.md\" \"todo.txt\"")

			onNodeWithTag("accept").performClick()
			assertEquals(
				Outcome.Chosen(
					listOf("main.kt", "notes.md", "todo.txt").map(work::resolve).toPersistentList(),
				),
				ended(session),
			)
		}

	@Test
	fun tabGoesThroughThePickerInOrder() =
		picking {
			focusIsIn("listing")
			press(Key.Tab)
			focusIsIn("name")
			// Open cannot be pressed with nothing chosen, so it is passed over; with one filter of the application's
			// own (all files), there is no choice of them to show.
			press(Key.Tab)
			focusIsIn("cancel")
			focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
			focusIsIn("name")
			// Round from the end to the start: the path, the search, the places, then the listing.
			press(Key.Tab)
			press(Key.Tab)
			focusIsIn("crumbs")
			press(Key.Tab)
			focusIsIn("search")
			press(Key.Tab)
			focusIsIn("places")
			press(Key.Tab)
			focusIsIn("listing")
		}

	@Test
	fun savingStartsAtTheNameAndSavesWhatIsTyped() =
		picking(Choosing.SaveAs("draft.txt")) { session ->
			field("name").assertIsFocused()
			field("name").performTextReplacement("report.txt")
			press(Key.Enter)

			assertEquals(
				Outcome.Chosen(listOf(work.resolve("report.txt")).toPersistentList()),
				ended(session),
			)
		}

	@Test
	fun savingAClickOnlyChoosesAndADoubleClickAsksToReplace() =
		picking(Choosing.SaveAs("draft.txt")) { session ->
			// A click chooses the file, and the name to save under is left alone.
			row("notes.md").performClick()
			waitForIdle()
			row("notes.md").assertIsSelected()
			field("name").assertTextEquals("draft.txt")
			onNodeWithTag("accept").assertTextEquals("Save")

			// A folder clicked is chosen too, and the button still saves.
			row("Documents").performClick()
			waitForIdle()
			field("name").assertTextEquals("draft.txt")
			onNodeWithTag("accept").assertTextEquals("Save")

			// A double click on a file asks whether to save over it, and yes saves over it.
			row("notes.md").performMouseInput { doubleClick() }
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("notice")).fetchSemanticsNodes().isNotEmpty()
			}
			field("name").assertTextEquals("draft.txt")
			onNodeWithTag("yes").assertIsFocused()
			onNodeWithTag("yes").performClick()

			assertEquals(
				Outcome.Chosen(listOf(work.resolve("notes.md")).toPersistentList()),
				ended(session),
			)
		}

	@Test
	fun savingEnterOnAFileInTheListAsksToReplaceIt() =
		picking(Choosing.SaveAs("draft.txt")) { session ->
			row("notes.md").performClick()
			waitForIdle()
			focusIsIn("listing")
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("notice")).fetchSemanticsNodes().isNotEmpty()
			}
			assertEquals(Notice.Replace(work.resolve("notes.md")), session.state.value.notice)
			field("name").assertTextEquals("draft.txt")
		}

	@Test
	fun savingUnderTheNameOfAFileThereIsAsksFirst() =
		picking(Choosing.SaveAs("draft.txt")) { session ->
			// Typed and entered, and typed and the button pressed: asked both ways.
			field("name").performTextReplacement("notes.md")
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("notice")).fetchSemanticsNodes().isNotEmpty()
			}
			assertEquals(Notice.Replace(work.resolve("notes.md")), session.state.value.notice)
			onNodeWithTag("no").performClick()
			waitForIdle()

			onNodeWithTag("accept").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("notice")).fetchSemanticsNodes().isNotEmpty()
			}
			onNodeWithTag("yes").performClick()

			assertEquals(
				Outcome.Chosen(listOf(work.resolve("notes.md")).toPersistentList()),
				ended(session),
			)
		}

	@Test
	fun aPathTypedAcrossTheTopIsGoneTo() =
		picking {
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.L) } }
			field("address").assertIsFocused()
			field("address").assertTextEquals(work.toString())

			field("address").performTextReplacement(work.resolve("Documents/Taxes").toString())
			press(Key.Enter)

			waitUntil(timeoutMillis = TIMEOUT) {
				it.state.value.folder ==
					work.resolve("Documents/Taxes")
			}
			onNodeWithTag("crumb:Taxes").assertIsDisplayed()
			// The keyboard goes back to the listing.
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("listing") and isFocused()).fetchSemanticsNodes().isNotEmpty()
			}

			// Escape leaves a path being typed, and takes the keyboard back to the listing too.
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.L) } }
			field("address").assertIsFocused()
			press(Key.Escape)
			focusIsIn("listing")
			onNodeWithTag("crumbs").assertIsDisplayed()
		}

	@Test
	fun theSearchNarrowsTheListing() =
		picking {
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.F) } }
			field("search").assertIsFocused()
			field("search").performTextReplacement("no")

			row("notes.md").assertIsDisplayed()
			assertEquals(0, onAllNodes(hasTestTag("row:todo.txt")).fetchSemanticsNodes().size)
		}

	@Test
	fun aDoubleClickIsTwoPlainPressesOfOneRowWithNothingBetween() =
		picking(Choosing.Files()) { session ->
			// Pressed, another row pressed, then the first pressed again: three clicks, no double click.
			row("main.kt").performClick()
			row("todo.txt").performClick()
			row("main.kt").performClick()
			row("main.kt").assertIsSelected()
			assertEquals(false, session.outcome.isCompleted)

			// Pressed, then pressed again with Ctrl: a click taking it away, not a double click.
			onNodeWithTag("listing").performKeyInput { keyDown(Key.CtrlLeft) }
			row("main.kt").performMouseInput { click() }
			onNodeWithTag("listing").performKeyInput { keyUp(Key.CtrlLeft) }
			row("main.kt").assertIsNotSelected()
			assertEquals(false, session.outcome.isCompleted)

			// Two plain presses of one row: opened.
			row("notes.md").performMouseInput { doubleClick() }
			assertEquals(
				Outcome.Chosen(listOf(work.resolve("notes.md")).toPersistentList()),
				ended(session),
			)
		}

	@Test
	fun thePlacesAreOneStopWhoseArrowsMoveAndEnterOpens() =
		picking {
			// Back from the listing: the places.
			focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } }
			focusIsIn("places")
			// The arrows start at the place shown (Home); the next one down is Documents.
			press(Key.DirectionDown)
			press(Key.Enter)
			shows(work.resolve("Documents"), "letter.odt")
		}

	@Test
	fun escapeLeavesTheSearchForTheListingWithWhatWasTypedStillThereBeforeItCancels() =
		picking { session ->
			fun crossed() =
				onAllNodes(hasTestTag("field-clear"), useUnmergedTree = true)
					.fetchSemanticsNodes()
					.isNotEmpty()

			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.F) } }
			// No cross to empty a field with nothing in it.
			assertFalse(crossed())
			field("search").performTextReplacement("no")
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.arrangement.query == "no" }

			// Escape takes the keyboard back to the listing at once, as Enter does: what was typed is still there,
			// the listing still narrowed by it, and nothing is cancelled.
			press(Key.Escape)
			waitForIdle()
			onNodeWithTag("listing").assertIsFocused()
			field("search").assertTextEquals("no")
			assertEquals("no", session.state.value.arrangement.query)
			assertEquals(false, session.outcome.isCompleted)

			// The cross at the field's end is what empties it.
			onNodeWithTag("field-clear", useUnmergedTree = true).performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.arrangement.query
					.isEmpty()
			}
			field("search").assertTextEquals("")
			assertFalse(crossed())

			// Emptied so, it has the keyboard, for what is looked for next; Escape leaves it as before,
			field("search").assertIsFocused()
			press(Key.Escape)
			waitForIdle()
			onNodeWithTag("listing").assertIsFocused()
			assertEquals(false, session.outcome.isCompleted)
			// and from the listing Escape is the picker's own.
			press(Key.Escape)
			assertEquals(Outcome.Cancelled, ended(session))
		}

	@Test
	fun escapeInAnEmptySearchOfTheFolderGoesBackToTheListing() =
		picking(Choosing.Exploring()) {
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.F) } }
			field("search").assertIsFocused()
			press(Key.Escape)
			waitForIdle()
			onNodeWithTag("listing").assertIsFocused()
		}

	@Test
	fun goingUpLandsOnTheFolderLeftAndScrollsOnlyAsFarAsIt() =
		picking(
			folder =
				work
					.also {
						(1..60).forEach { n ->
							it.resolve("dir %02d".format(n)).createDirectories()
						}
					}.resolve("dir 30"),
		) {
			onNodeWithTag("up").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				it.state.value.cursor
					?.at == RowId("dir 30")
			}
			waitForIdle()
			// The window holds some sixteen rows; the thirtieth is scrolled up to the bottom of them, not to the top,
			// so the tenth row above it is in sight too.
			row("dir 30").assertIsDisplayed()
			row("dir 20").assertIsDisplayed()
		}

	@Test
	fun theButtonsComposeCallBackAndForwardAreASidewaysScrollOnLinuxAndDoNothing() =
		picking {
			row("Documents").performMouseInput { doubleClick() }
			shows(work.resolve("Documents"), "letter.odt")

			// What Compose calls back is X's button 6, a scroll to the left (sidebuttons.kt): nothing is gone back to.
			onNodeWithTag("listing").performMouseInput {
				press(COMPOSE_BACK)
				release(COMPOSE_BACK)
			}
			waitForIdle()
			shows(work.resolve("Documents"), "letter.odt")
		}

	@Test
	fun theFilterMenuTicksKindsStayingOpenAndClearsThem() =
		picking(folder = media()) {
			// Hidden files are shown at first, hidden folders not.
			row(".secret").assertExists()
			absent(".stash")

			// Nothing is ticked, so there is nothing to clear.
			onNodeWithTag("filters").performClick()
			onNodeWithTag("menu:Clear filters").assertIsNotEnabled()
			onNodeWithTag("menu:Images").assertIsNotSelected()

			// A box ticked shows its kind alone, and the menu is still there to tick another in.
			onNodeWithTag("menu:Images").performClick()
			onNodeWithTag("menu:Images").assertIsSelected()
			row("photo.png").assertExists()
			absent("notes.md", "Documents", "clip.mp4", ".secret")
			onNodeWithTag("menu:Videos").performClick()
			onNodeWithTag("menu:Videos").assertIsSelected()
			onNodeWithTag("menu:Images").assertIsSelected()
			row("photo.png").assertExists()
			row("clip.mp4").assertExists()
			absent("notes.md")
			onNodeWithTag("status").assertTextEquals("2 of 9 items")
			onNodeWithTag("menu:Clear filters").assertIsEnabled()

			// Unticked, a kind is no longer shown, and the rest are as they were; ticked again, it is back.
			onNodeWithTag("menu:Images").performClick()
			onNodeWithTag("menu:Images").assertIsNotSelected()
			onNodeWithTag("menu:Videos").assertIsSelected()
			absent("photo.png")
			onNodeWithTag("menu:Images").performClick()
			row("photo.png").assertExists()

			// With Ctrl, a third is the only one ticked, whichever were; and the menu is open still.
			focused().performKeyInput { keyDown(Key.CtrlLeft) }
			onNodeWithTag("menu:Folders").performMouseInput { click() }
			focused().performKeyInput { keyUp(Key.CtrlLeft) }
			onNodeWithTag("menu:Folders").assertIsSelected()
			onNodeWithTag("menu:Images").assertIsNotSelected()
			onNodeWithTag("menu:Videos").assertIsNotSelected()
			row("Documents").assertExists()
			absent("photo.png", "clip.mp4", "notes.md")

			// With Ctrl on the one ticked, it stays the one.
			focused().performKeyInput { keyDown(Key.CtrlLeft) }
			onNodeWithTag("menu:Folders").performMouseInput { click() }
			focused().performKeyInput { keyUp(Key.CtrlLeft) }
			onNodeWithTag("menu:Folders").assertIsSelected()

			// Cleared, every kind is shown, the menu is closed, and the button no longer says a filter is on.
			onNodeWithTag("menu:Clear filters").performClick()
			noMenu()
			row("notes.md").assertExists()
			row("photo.png").assertExists()
			onNodeWithTag("filters").assertIsNotSelected()

			// What is hidden is shown or not apart from the kinds, each box leaving the menu open; Ctrl means
			// nothing to them.
			onNodeWithTag("filters").performClick()
			onNodeWithTag("menu:Show hidden folders").performClick()
			onNodeWithTag("menu:Show hidden folders").assertIsSelected()
			row(".stash").assertExists()
			focused().performKeyInput { keyDown(Key.CtrlLeft) }
			onNodeWithTag("menu:Show hidden files").performMouseInput { click() }
			focused().performKeyInput { keyUp(Key.CtrlLeft) }
			onNodeWithTag("menu:Show hidden files").assertIsNotSelected()
			onNodeWithTag("menu:Show hidden folders").assertIsSelected()
			absent(".secret")
			row(".stash").assertExists()
		}

	@Test
	fun clearingTheFiltersLeavesWhatIsHiddenAsItWasSet() =
		picking(folder = media()) {
			onNodeWithTag("filters").performClick()
			onNodeWithTag("menu:Show hidden folders").performClick()
			onNodeWithTag("menu:Code").performClick()
			absent("notes.md")
			onNodeWithTag("menu:Clear filters").performClick()
			noMenu()
			row("notes.md").assertExists()
			row(".stash").assertExists()
			row(".secret").assertExists()
		}

	@Test
	fun aMenuIsWorkedByTheKeyboard() =
		picking(folder = media()) {
			onNodeWithTag("filters").performClick()
			// There is nothing to clear, so Down lights Folders first; Enter ticks it, and the menu stays.
			press(Key.DirectionDown)
			press(Key.Enter)
			onNodeWithTag("menu:Folders").assertIsSelected()
			row("Documents").assertExists()
			absent("notes.md")

			// Space ticks as Enter does: the images as well.
			press(Key.DirectionDown)
			press(Key.Spacebar)
			onNodeWithTag("menu:Images").assertIsSelected()
			onNodeWithTag("menu:Folders").assertIsSelected()
			row("photo.png").assertExists()

			// With Ctrl, the one lit is the only one ticked.
			press(Key.DirectionDown)
			ctrl(Key.Enter)
			onNodeWithTag("menu:Videos").assertIsSelected()
			onNodeWithTag("menu:Images").assertIsNotSelected()
			onNodeWithTag("menu:Folders").assertIsNotSelected()
			row("clip.mp4").assertExists()
			absent("Documents", "photo.png")

			// Home lights what clears them, now that there is something to clear: Enter does it, and closes the menu.
			press(Key.MoveHome)
			press(Key.Enter)
			noMenu()
			row("notes.md").assertExists()

			// Escape closes a menu without closing the picker.
			onNodeWithTag("filters").performClick()
			press(Key.Escape)
			noMenu()
			row("Documents").assertExists()
		}

	@Test
	fun aRowsMenuOpensOnItsNameAndTheFoldersOnItsOtherColumns() =
		picking { session ->
			// On the name, or the space after it in the name's column: the row's menu, the row chosen.
			row("notes.md").performMouseInput { rightClick(Offset(width * 0.4f, height / 2f)) }
			row("notes.md").assertIsSelected()
			onNodeWithTag("menu:Rename").assertExists()
			press(Key.Escape)
			noMenu()

			// On its date, its type or its size: the folder's menu, and nothing chosen by it.
			for (across in listOf(0.55f, 0.75f, 0.95f)) {
				row("todo.txt").performMouseInput { rightClick(Offset(width * across, height / 2f)) }
				onNodeWithTag("menu:New folder").assertExists()
				onNodeWithTag("menu:Rename").assertDoesNotExist()
				row("todo.txt").assertIsNotSelected()
				press(Key.Escape)
				noMenu()
			}
		}

	@Test
	fun whatIsRarelyWantedIsInAContextMenuOpenedWithShiftHeld() =
		picking { session ->
			rightClickNowhere()
			onNodeWithTag("menu:New folder").assertExists()
			onNodeWithTag("menu:Refresh").assertDoesNotExist()
			onNodeWithTag("menu:Show hidden files").assertDoesNotExist()
			press(Key.Escape)
			noMenu()

			// Shift held as it opens: refreshing, and showing what is hidden, are there too.
			onNodeWithTag("listing").performKeyInput { keyDown(Key.ShiftLeft) }
			rightClickNowhere()
			onNodeWithTag("listing").performKeyInput { keyUp(Key.ShiftLeft) }
			onNodeWithTag("menu:Refresh").assertExists()
			onNodeWithTag("menu:Show hidden files").assertExists()
		}

	@Test
	fun aBoxInAContextMenuLeavesItOpenAndShowsWhatItWasSetTo() =
		picking(folder = media()) {
			// The folder's menu, with Shift held, has what is hidden in it: each a box.
			onNodeWithTag("listing").performKeyInput { keyDown(Key.ShiftLeft) }
			rightClickNowhere()
			onNodeWithTag("listing").performKeyInput { keyUp(Key.ShiftLeft) }
			onNodeWithTag("menu:Show hidden folders").assertIsNotSelected()
			onNodeWithTag("menu:Show hidden files").assertIsSelected()

			onNodeWithTag("menu:Show hidden folders").performClick()
			onNodeWithTag("menu:Show hidden folders").assertIsSelected()
			row(".stash").assertExists()
			onNodeWithTag("menu:Show hidden files").performClick()
			onNodeWithTag("menu:Show hidden files").assertIsNotSelected()
			absent(".secret")
			// And back again, in the same visit.
			onNodeWithTag("menu:Show hidden files").performClick()
			onNodeWithTag("menu:Show hidden files").assertIsSelected()
			row(".secret").assertExists()

			// Something done closes it, as it always did.
			onNodeWithTag("menu:Refresh").performClick()
			noMenu()
		}

	@Test
	fun theHeadingsMenuShowsAndHidesSeveralColumnsInOneVisit() =
		picking {
			onNodeWithTag("column:Type").performMouseInput { rightClick() }
			onNodeWithTag("menu:Size").assertIsSelected()
			onNodeWithTag("menu:Date modified").assertIsSelected()

			// Two columns hidden, one after the other, the menu open throughout.
			onNodeWithTag("menu:Size").performClick()
			onNodeWithTag("menu:Size").assertIsNotSelected()
			onNodeWithTag("column:Size").assertDoesNotExist()
			onNodeWithTag("menu:Date modified").performClick()
			onNodeWithTag("menu:Date modified").assertIsNotSelected()
			onNodeWithTag("column:Date modified").assertDoesNotExist()

			// And one of them shown again.
			onNodeWithTag("menu:Size").performClick()
			onNodeWithTag("menu:Size").assertIsSelected()
			onNodeWithTag("column:Size").assertExists()

			// The column the menu was opened over, hidden, takes its menu with it: there is nothing it is of.
			onNodeWithTag("menu:Type").performClick()
			onNodeWithTag("column:Type").assertDoesNotExist()
			noMenu()
		}

	@Test
	fun aRowsMenuRenamesIt() =
		picking { session ->
			// The right button chooses the row it is pressed on, and opens its menu.
			row("notes.md").performMouseInput { rightClickName() }
			row("notes.md").assertIsSelected()
			onNodeWithTag("menu:Rename").performClick()

			field("rename").assertIsFocused()
			field("rename").assertTextEquals("notes.md")
			field("rename").performTextReplacement("journal.md")
			// What is typed is the field's until it is given: no key is a change of the window's, which would draw all
			// of it again for each.
			assertEquals(
				"notes.md",
				session.state.value.renaming
					?.text,
			)
			press(Key.Enter)

			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("journal.md").exists() }
			assertFalse(work.resolve("notes.md").exists())
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.chosenRows
					.map { it.name } ==
					listOf("journal.md")
			}
			// The keyboard is back in the listing.
			focusIsIn("listing")
		}

	@Test
	fun theNameBeingTypedHasThePointer_AndTheRowIsNotPressedThroughIt() =
		picking { session ->
			row("todo.txt").performClick()
			press(Key.F2)
			field("rename").assertIsFocused()

			// A click in the field puts the caret there: the row is not pressed, so the name is still being typed.
			field("rename").performMouseInput { click(Offset(width * 0.3f, height / 2f)) }
			waitForIdle()
			assertEquals(
				RowId("todo.txt"),
				session.state.value.renaming
					?.row,
			)
			field("rename").assertIsFocused()
			field("rename").assertTextEquals("todo.txt")

			// Dragged across, it selects what it is dragged over, and drags no file.
			field("rename").performMouseInput {
				press()
				moveTo(Offset(width * 0.05f, height / 2f))
				moveTo(Offset(width * 0.9f, height / 2f))
				release()
			}
			waitForIdle()
			assertEquals(
				RowId("todo.txt"),
				session.state.value.renaming
					?.row,
			)
			field("rename").assertIsFocused()

			// Typed over and given, the name is the file's.
			field("rename").performTextReplacement("done.txt")
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("done.txt").exists() }
		}

	@Test
	fun aSavesFileTypeIsFoundByTyping_AndTheUsualAreAButtonAway() {
		fun filter(label: String, vararg patterns: String) =
			TypeFilter(label, patterns.toList().toPersistentList())

		val psd = filter("Photoshop", "*.psd")
		val png = filter("PNG", "*.png")
		val jpeg = filter("JPEG", "*.jpg", "*.jpeg")
		val webp = filter("WebP", "*.webp")

		picking(
			Choosing.SaveAs("photo.psd"),
			offered = Offered.of(listOf(psd, png, jpeg, webp), psd, usual = listOf(png, webp)),
		) { session ->
			fun saving() = session.state.value

			// The box clicked, what it shows is chosen to be typed over: "jp" finds JPEG, by its name and extension,
			// and Enter chooses it, and the name with it.
			field("filter").performClick()
			field("filter").performTextReplacement("jp")
			onNodeWithTag("option:JPEG").assertExists()
			onNodeWithTag("option:PNG").assertDoesNotExist()
			field("filter").performKeyInput { pressKey(Key.Enter) }
			waitForIdle()
			assertEquals(jpeg, saving().typeFilter)
			assertEquals("photo.jpg", saving().nameField)
			field("filter").assertTextEquals("JPEG")

			// What names none is no file type: left, the box shows what is chosen, as it was.
			field("filter").performClick()
			field("filter").performTextReplacement("gif")
			onNodeWithText("No matches").assertExists()
			field("filter").performKeyInput { pressKey(Key.Enter) }
			field("filter").performKeyInput { pressKey(Key.Escape) }
			waitForIdle()
			assertEquals(jpeg, saving().typeFilter)
			field("filter").assertTextEquals("JPEG")

			// The button beside it offers the application's own, then the usual.
			onNodeWithTag("usual-filters").performClick()
			listOf("Photoshop", "PNG", "WebP").forEach { onNodeWithTag("menu:$it").assertExists() }
			onNodeWithTag("menu:JPEG").assertDoesNotExist()
			onNodeWithTag("menu:WebP").performClick()
			waitForIdle()
			assertEquals(webp, saving().typeFilter)
			assertEquals("photo.webp", saving().nameField)
		}
	}

	@Test
	fun f2RenamesAndEscapeLeavesTheNameAsItWas() =
		picking { session ->
			row("todo.txt").performClick()
			press(Key.F2)
			field("rename").performTextReplacement("done.txt")
			press(Key.Escape)

			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.renaming == null }
			assertTrue(work.resolve("todo.txt").exists())
			assertFalse(work.resolve("done.txt").exists())
			// Escape left the name; it did not cancel the picker.
			assertFalse(session.outcome.isCompleted)
		}

	@Test
	fun deleteTrashesWithoutAskingAndCtrlZPutsBack() =
		picking { session ->
			row("todo.txt").performClick()
			press(Key.Delete)

			waitUntil(timeoutMillis = TIMEOUT) { !work.resolve("todo.txt").exists() }
			assertFalse(asked())
			assertEquals("everything", bin.resolve("files/todo.txt").readText())
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("row:todo.txt")).fetchSemanticsNodes().isEmpty()
			}
			// The keyboard is still in the listing, where Ctrl+Z puts the file back, chosen, and Ctrl+Shift+Z moves it
			// to the trash again.
			focusIsIn("listing")
			ctrl(Key.Z)
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("todo.txt").exists() }
			assertFalse(bin.resolve("files/todo.txt").exists())
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.chosenRows
					.map { it.name } ==
					listOf("todo.txt")
			}
			ctrlShift(Key.Z)
			waitUntil(timeoutMillis = TIMEOUT) { !work.resolve("todo.txt").exists() }

			// The menu's "Move to trash" is the same.
			row("main.kt").performMouseInput { rightClickName() }
			onNodeWithTag("menu:Move to trash").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { !work.resolve("main.kt").exists() }
			assertFalse(asked())
			assertEquals("fun main() {}", bin.resolve("files/main.kt").readText())
		}

	@Test
	fun theTrashIsInQuickAccess_ItsEntriesPutBackFromIt() =
		picking(Choosing.Exploring()) { session ->
			row("todo.txt").performClick()
			press(Key.Delete)
			waitUntil(timeoutMillis = TIMEOUT) { !work.resolve("todo.txt").exists() }

			onNodeWithTag("place:Trash").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("row:todo.txt")).fetchSemanticsNodes().isNotEmpty()
			}
			assertTrue(session.state.value.inTrash)
			onNodeWithTag("trash-bar").assertExists()

			row("todo.txt").performMouseInput { rightClickName() }
			onNodeWithTag("menu:Restore").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("todo.txt").exists() }
			assertEquals("everything", work.resolve("todo.txt").readText())
		}

	@Test
	fun quickAccessIsArrangedInAWindowOfItsOwn_ASectionForEachGroup() =
		picking(Choosing.Exploring()) { session ->
			fun quick() = session.state.value.sidebar.quick

			fun indexOf(place: Builtin) = quick().pins.indexOf(Pin(Spot.Own(place)))

			val music = Spot.Own(Builtin.Music)

			onNodeWithTag("place:Music").assertExists()

			// The button beside quick access's heading opens its window: the explorer's section, and the pickers', which
			// an explorer arranges though it shows them nowhere.
			onNodeWithTag("arrange-quick-access").performClick()
			onNodeWithTag("quick-access").assertExists()
			onNodeWithTag("section:Explorer quick access").assertExists()
			onNodeWithTag("section:Picker quick access").assertExists()
			// Nothing changed yet, there is nothing to apply.
			onNodeWithTag("apply").assertIsNotEnabled()
			onNodeWithTag("buttons-note").assertTextEquals("")
			// Unticked for pickers, it is the explorer's alone: changed in the window alone, until it is applied.
			wheelTo("pickers:Music")
			onNodeWithTag("pickers:Music").performClick()
			waitForIdle()
			onNodeWithTag("buttons-note").assertTextEquals("Unsaved changes")
			assertTrue(quick().shows(music, Context.Picker(PickerKind.Open)))
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				!quick().shows(music, Context.Picker(PickerKind.Open))
			}
			assertTrue(quick().shows(music, Context.Explorer))
			onNodeWithTag("place:Music").assertExists()
			// Applied, the window stays, with nothing more to apply.
			onNodeWithTag("quick-access").assertExists()
			onNodeWithTag("apply").assertIsNotEnabled()

			// Unpinned, one of prism's own goes from every window, and stays unpinned.
			onNodeWithTag("remove:Music").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("place:Music")).fetchSemanticsNodes().isEmpty()
			}
			assertEquals(setOf(Builtin.Music), quick().unpinned)

			// The trash, last of them, is past what the window has room for: scrolled to, as the wheel does.
			onNodeWithTag("quick:Videos").performMouseInput {
				moveTo(center)
				scroll(40f)
				// The pointer away again, for the finger that drags an entry further on.
				exit()
			}
			waitForIdle()

			// Moved, it is moved in what the sidebar shows from.
			val trashWas = indexOf(Builtin.Trash)

			onNodeWithTag("up:Trash").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { indexOf(Builtin.Trash) == trashWas - 1 }

			// Undone in the window, it is back where it was; done again, moved again. The browser's own undo, of what
			// it did to the disk, is not this.
			val undoneBefore = session.state.value.changes

			fun quickKeys(chord: KeyInjectionScope.() -> Unit) {
				onNode(
					isFocused() and hasAnyAncestor(hasTestTag("quick-access")),
				).performKeyInput(chord)
			}

			quickKeys { withKeyDown(Key.CtrlLeft) { pressKey(Key.Z) } }
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { indexOf(Builtin.Trash) == trashWas }
			quickKeys {
				withKeyDown(
					Key.CtrlLeft,
				) { withKeyDown(Key.ShiftLeft) { pressKey(Key.Z) } }
			}
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { indexOf(Builtin.Trash) == trashWas - 1 }
			assertEquals(undoneBefore, session.state.value.changes)

			// Dragged by its grip, an entry goes where it is let go: the trash, up past the two above it.
			val trashAt = indexOf(Builtin.Trash)

			val line =
				onNodeWithTag("quick:Trash")
					.fetchSemanticsNode()
					.size.height
					.toFloat()

			onNodeWithTag("grip:Trash").performTouchInput {
				down(center)
				repeat(10) { moveBy(Offset(0f, -line * 0.25f)) }
				up()
			}
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { indexOf(Builtin.Trash) == trashAt - 2 }

			// Dragged under another section's heading, it is pinned for that section's windows: the videos, down into
			// the pickers', which has nothing in it yet.
			onNodeWithTag("grip:Videos").performTouchInput {
				down(center)
				repeat(10) { moveBy(Offset(0f, line * 0.25f)) }
				up()
			}
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				quick().pins.any { it == Pin(Spot.Own(Builtin.Videos), Reach.Pickers) }
			}
			onNodeWithTag("place:Videos").assertDoesNotExist()
			onNodeWithTag("done").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("quick-access")).fetchSemanticsNodes().isEmpty()
			}

			// Opened again, and something changed: closed, or left by Escape wherever in it the keyboard is, what
			// was not applied is not kept, as a settings window's is not.
			val applied = quick()

			onNodeWithTag("arrange-quick-access").performClick()
			onNodeWithTag("all:pickers").performClick()
			waitForIdle()
			onNodeWithTag("apply").assertIsEnabled()
			onNode(isFocused() and hasAnyAncestor(hasTestTag("quick-access"))).performKeyInput {
				pressKey(Key.Escape)
			}
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("quick-access")).fetchSemanticsNodes().isEmpty()
			}
			assertEquals(applied, quick())

			// And opened once more it is as it is kept, with nothing of what was left behind.
			onNodeWithTag("arrange-quick-access").performClick()
			onNodeWithTag("apply").assertIsNotEnabled()
			onNodeWithTag("all:pickers").assertIsOn()
			onNodeWithTag("done").performClick()
		}

	@Test
	fun quickAccessSaysWhetherPickersShowEachOfTheExplorersPins_AndWhereTheFileSystemsAreShown() =
		picking(Choosing.Exploring()) { session ->
			fun quick() = session.state.value.sidebar.quick

			fun explorerPins() =
				quick().pins.filter {
					it.reach == Reach.Everywhere ||
						it.reach == Reach.Explorer
				}

			onNodeWithTag("place:Root").assertExists()
			onNodeWithTag("arrange-quick-access").performClick()

			// The box over the explorer's pins stands for every one's box saying whether pickers show it too: all
			// ticked, it clears them; cleared, it ticks them; and it is barred where some are ticked and some not.
			onNodeWithTag("all:pickers").assertIsOn()
			onNodeWithTag("all:pickers").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(
				timeoutMillis = TIMEOUT,
			) { explorerPins().all { it.reach == Reach.Explorer } }
			onNodeWithTag("all:pickers").assertIsOff()
			onNodeWithTag("pickers:Home").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				quick().shows(Spot.Own(Builtin.Home), Context.Picker(PickerKind.Open))
			}
			onNodeWithTag("all:pickers").assert(
				SemanticsMatcher.expectValue(
					SemanticsProperties.ToggleableState,
					ToggleableState.Indeterminate,
				),
			)
			onNodeWithTag("all:pickers").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(
				timeoutMillis = TIMEOUT,
			) { explorerPins().all { it.reach == Reach.Everywhere } }

			// The file systems, apart from the sections: unticked for the explorer, they go from this sidebar.
			onNodeWithTag("filesystems:explorer").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("place:Root")).fetchSemanticsNodes().isEmpty()
			}
			assertEquals(ShownIn(explorer = false, picker = true), quick().filesystems)
			onNodeWithTag("filesystems:explorer").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("place:Root")).fetchSemanticsNodes().isNotEmpty()
			}

			// A folder typed from the home folder, as a path is typed anywhere: pinned for every window, an explorer's
			// own choice, and shown.
			val taxes = Spot.Folder(work.resolve("Documents/Taxes"))

			onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("pin-path")))
				.performTextInput("~/Documents/Taxes")
			onNodeWithTag("pin").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { Pin(taxes) in quick().pins }
			onNodeWithTag("place:Taxes").assertExists()
			// Unpinned, it is in neither kind of window.
			wheelTo("remove:Taxes")
			onNodeWithTag("remove:Taxes").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { quick().pins.none { it.spot == taxes } }

			// Pinned for the pickers alone, as the choice beside the field says, it is in the pickers' section.
			onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("pin-path")))
				.performTextInput("~/Documents/Taxes")
			onNodeWithTag("pin-for").performClick()
			onNodeWithTag("option:Picker quick access").performClick()
			onNodeWithTag("pin").performClick()
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { Pin(taxes, Reach.Pickers) in quick().pins }
			onNodeWithTag("place:Taxes").assertDoesNotExist()
			onNodeWithTag("done").performClick()
		}

	@Test
	fun theQuickAccessWindowFitsEveryWindowSize_AndItsPinsScrollPastTen() {
		val sizes =
			listOf(
				IntSize(640, 480),
				IntSize(800, 600),
				IntSize(1024, 768),
				IntSize(1366, 768),
				IntSize(1280, 1024),
				IntSize(900, 1600),
				IntSize(1920, 1080),
				IntSize(1920, 1200),
				IntSize(2560, 1440),
				IntSize(3840, 2160),
			)

		for (extra in listOf(0, 3, 120)) {
			val preferences = MemoryPreferences()

			// The sidebar is what is looked at, in windows of every width: none closes it for want of room.
			preferences.update { copy(sidebarCollapse = SidebarCollapse.Never) }

			val folders = (1..extra).map { "pin-%03d".format(it) }

			folders.forEach { work.resolve("pins/$it").createDirectories() }
			preferences.update {
				arranging(
					folders.fold(QuickAccess.DEFAULT) { quick, name ->
						quick.pinning(Spot.Folder(work.resolve("pins/$name")), Reach.Everywhere)
					},
				)
			}

			for (size in sizes)
				picking(Choosing.Exploring(), preferences = preferences, window = size) { session ->
					val said = "${size.width}x${size.height}, $extra more pinned"

					waitUntil(timeoutMillis = TIMEOUT) {
						session.state.value.sidebar.quick.pins.size >=
							8 + extra
					}
					onNodeWithTag("arrange-quick-access").performClick()
					waitForIdle()

					fun snap(shown: String) =
						System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
							shot(
								Path
									.of(
										dir,
									).resolve("quick-access-$extra-${size.width}x${size.height}$shown.png"),
							)
						}

					snap("")

					fun bounds(tag: String) = onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

					// What is under the pins, and the buttons, are all in the window, whole.
					val window = bounds("quick-access")

					for (tag in listOf("quick-filesystems", "pin-path", "apply", "done", "reset"))
						bounds(tag).let {
							assertTrue(
								it.top >= window.top && it.bottom <= window.bottom &&
									it.left >= window.left && it.right <= window.right,
								"$said: $tag at $it, out of $window",
							)
						}

					// The pins are never taller than ten of them; more than that, in a window with room, ten of them.
					// A pin's height as it is laid out, though it be scrolled out of sight.
					val pin =
						onNodeWithTag("quick:Home")
							.fetchSemanticsNode()
							.size.height
							.toFloat()
					val list = bounds("quick-entries").height

					assertTrue(list <= pin * 10.5f, "$said: the pins are ${list / pin} tall")
					if (extra > 10 && size.height >= 1024)
						assertTrue(list >= pin * 9.5f, "$said: the pins are ${list / pin} tall")

					// Where pickers have no pins of their own, that is said under their heading, not over it: however many
					// the explorer has, so looked at where it has few, rather than scrolled past a hundred at every size,
					// which drawn without a GPU takes a minute at the largest.
					if (extra <= 10) {
						val heading = bounds("section:Picker quick access")

						wheelTo("nothing-pinned:Picker quick access")
						snap("-scrolled")
						bounds("nothing-pinned:Picker quick access").let {
							val under = bounds("section:Picker quick access")

							assertTrue(
								it.top >= under.bottom - 0.5f,
								"$said: “Nothing pinned” at $it, over $under ($heading)",
							)
						}
					}
				}
		}
	}

	@Test
	fun manyFoldersPinnedScrollWhereTheyAreArranged_AndWhatIsDraggedScrollsThemUnderIt() {
		val folders = (1..120).map { "pin-%03d".format(it) }
		val preferences = MemoryPreferences()

		folders.forEach { work.resolve("pins/$it").createDirectories() }
		preferences.update {
			arranging(
				folders.fold(QuickAccess.DEFAULT) { quick, name ->
					quick.pinning(Spot.Folder(work.resolve("pins/$name")), Reach.Everywhere)
				},
			)
		}

		picking(Choosing.Exploring(), preferences = preferences) { session ->
			fun at(name: String) =
				session.state.value.sidebar.quick.pins
					.indexOf(Pin(Spot.Folder(work.resolve("pins/$name"))))

			waitUntil(timeoutMillis = TIMEOUT) { at("pin-120") == 129 }
			onNodeWithTag("arrange-quick-access").performClick()
			onNodeWithTag("quick-access").assertExists()

			// What is under the sections stays in sight, however many pins there are; the last is not.
			onNodeWithTag("quick-filesystems").assertIsDisplayed()
			onNodeWithTag("pin-path").assertIsDisplayed()
			onNodeWithTag("done").assertIsDisplayed()
			onNodeWithTag("apply").assertIsDisplayed()
			onNodeWithTag("quick:pin-120").assertIsNotDisplayed()

			// The first folder pinned, held and brought down to the foot of the list: the list scrolls under it
			// while it is held there, and it is let go further on than was in sight when it was taken.
			val before = at("pin-001")

			wheelTo("grip:pin-001")

			val room =
				onNodeWithTag("quick-entries")
					.fetchSemanticsNode()
					.boundsInRoot

			val held =
				onNodeWithTag("grip:pin-001")
					.fetchSemanticsNode()
					.boundsInRoot.center

			onNodeWithTag("grip:pin-001").performTouchInput {
				down(center)
				// To just above the foot of what is in sight, and held there.
				repeat(10) { moveBy(Offset(0f, (room.bottom - 10f - held.y) / 10)) }
				repeat(60) {
					advanceEventTime(16)
					moveBy(Offset(0f, 0f))
				}
				up()
			}
			onNodeWithTag("apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { at("pin-001") > before + 8 }
			onNodeWithTag("done").performClick()
		}
	}

	@Test
	fun shiftAndADigitOpenThatRowOfTheSidebar_EachRowSayingItsKey() =
		picking(Choosing.Exploring()) { session ->
			val rows = session.state.value.sidebarRows

			// The first five rows each say the key that opens them, as a menu says an entry's; the sixth says none.
			onNodeWithTag(
				"place-keys:${rows[0].label}",
				useUnmergedTree = true,
			).assertTextEquals("Shift+1")
			onNodeWithTag(
				"place-keys:${rows[4].label}",
				useUnmergedTree = true,
			).assertTextEquals("Shift+5")
			onNodeWithTag(
				"place-keys:${rows[5].label}",
				useUnmergedTree = true,
			).assertDoesNotExist()

			// From the listing: the first row, the Recents page.
			row("todo.txt").performClick()
			focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.One) } }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.at == Location.Recents }
			assertEquals(BrowserEvent.OpenedRecents, openingOf(rows[0]))
		}

	@Test
	fun theKeysThatOpenSidebarRowsGoOnWorking_ThroughPagesThatAreNoListing() =
		picking(Choosing.OneFile()) { session ->
			val rows = session.state.value.sidebarRows

			fun shifted(key: Key) {
				onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(key) } }
				waitForIdle()
			}

			row("todo.txt").performClick()
			// The first rows, one after another: the System page, drawn in the listing's place, keeps the keyboard.
			assertEquals(SidebarItem.System, rows[1])
			shifted(Key.Two)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.system != null }
			onNode(isFocused()).assertExists()
			shifted(Key.One)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.at == Location.Recents }
			shifted(Key.Two)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.system != null }
			shifted(Key.Three)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.folder == rows[2].path }
			onNode(isFocused()).assertExists()
		}

	@Test
	fun aShortcutIsBoundToARowOfTheSidebarFromItsMenu_SayingWhatElseHasIt() =
		picking(Choosing.Exploring()) { session ->
			fun quick() = session.state.value.sidebar.quick

			// From the row's menu, the window that binds a key to it: for every window, as the row is pinned.
			onNodeWithTag("place:Music").performMouseInput { rightClick(center) }
			onNodeWithTag("menu:Bind shortcut…").performClick()
			onNodeWithTag("bind").assertExists()
			onNodeWithTag("bind-label", useUnmergedTree = true).assertTextEquals("Music")
			onNodeWithTag(
				"bind-where",
				useUnmergedTree = true,
			).assertTextEquals("Explorer and pickers")
			onNodeWithTag("bind-none", useUnmergedTree = true).assertExists()
			onNodeWithTag("bind-apply").assertIsNotEnabled()

			// Ctrl+1 is the list's, in every window, as particular: it would be taken from it.
			onNodeWithTag("bind-field").performKeyInput {
				withKeyDown(Key.CtrlLeft) { pressKey(Key.One) }
			}
			waitForIdle()
			onNodeWithTag("bind-pressed", useUnmergedTree = true).assertTextEquals("Ctrl+1")
			onNodeWithTag("bind-clash:Replaces", useUnmergedTree = true).assertExists()
			onNode(
				hasText("List view · Explorer and pickers"),
				useUnmergedTree = true,
			).assertExists()
			onNodeWithTag("bind-apply").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				quick().pins.any { it.spot == Spot.Own(Builtin.Music) && it.keys == listOf("Ctrl+1") }
			}
			onNodeWithTag("bind").assertDoesNotExist()
			// The row says its own key now; and the key opens it, from the listing.
			onNodeWithTag("place-keys:Music", useUnmergedTree = true).assertTextEquals("Ctrl+1")
			row("todo.txt").performClick()
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.One) } }
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.folder
					?.fileName
					?.toString() ==
					"Music"
			}
		}

	@Test
	fun theSidebarIsPutAwayByItsButtonAndItsKey_AndTheListingTakesItsRoom() =
		picking(Choosing.Exploring()) { session ->
			val wide =
				onNodeWithTag("listing")
					.fetchSemanticsNode()
					.size.width

			onNodeWithTag("places").assertExists()
			onNodeWithTag("toggle-sidebar").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("places")).fetchSemanticsNodes().isEmpty()
			}
			assertFalse(session.state.value.sidebar.open[WindowRole.Explorer])
			assertTrue(
				onNodeWithTag("listing")
					.fetchSemanticsNode()
					.size.width > wide,
			)
			// The button stays where it was, to bring it back; so does its key.
			onNodeWithTag("toggle-sidebar").assertIsDisplayed()
			row("todo.txt").performClick()
			press(Key.F9)
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("places")).fetchSemanticsNodes().isNotEmpty()
			}
		}

	@Test
	fun shiftDeleteDeletesForGoodOnlyOnceAsked_TheKeyboardStartingOnYes() =
		picking {
			row("todo.txt").performClick()
			focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Delete) } }

			waitUntil(timeoutMillis = TIMEOUT) { asked() }
			// Nothing is deleted until it is answered; Escape answers no.
			assertTrue(work.resolve("todo.txt").exists())
			press(Key.Escape)
			waitUntil(timeoutMillis = TIMEOUT) { !asked() }
			assertTrue(work.resolve("todo.txt").exists())

			// Deleting for good is what was asked for, so the keyboard starts on Yes, and Enter says it.
			focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.Delete) } }
			waitUntil(timeoutMillis = TIMEOUT) { asked() }
			waitForIdle()
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { !work.resolve("todo.txt").exists() }
			// Gone for good: not in the trash.
			assertFalse(bin.resolve("files/todo.txt").exists())
		}

	/** Whether each of [programs] is on the `PATH`: what the archive actions that ship need, to be offered. */
	private fun has(vararg programs: String): Boolean =
		programs.all { program ->
			System
				.getenv(
					"PATH",
				).orEmpty()
				.split(':')
				.any { java.io.File(it, program).canExecute() }
		}

	/** A home with a zip of its notes beside them, made by the machine's own `zip`. */
	private fun zipped(): Path =
		home().also {
			assumeTrue(has("zip", "unzip", "zipinfo"))
			assertEquals(
				0,
				ProcessBuilder("zip", "-q", "old.zip", "notes.md", "todo.txt")
					.directory(it.toFile())
					.start()
					.waitFor(),
			)
			it.resolve("notes.md").toFile().delete()
		}

	@Test
	fun theUsersActionsAreInAFilesMenuAndASubmenusAsksBeforeItRuns() =
		picking(Choosing.Exploring(), folder = zipped()) { session ->
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.actions.actions
					.isNotEmpty()
			}

			// An archive is extracted from its menu, and the folder read again once it has been.
			row("old.zip").performMouseInput { rightClickName() }
			onNodeWithTag("menu:Extract here").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("notes.md").exists() }
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("row:notes.md")).fetchSemanticsNodes().isNotEmpty()
			}
			noMenu()

			// An action in a submenu asks for a name first, in a field, with what it would be called to type over.
			row("main.kt").performMouseInput { rightClickName() }
			onNodeWithTag("menu:Compress").performMouseInput { moveTo(center) }
			onNodeWithTag("menu:As a .zip…").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.notice is Notice.Asking }
			field("answer").assertTextEquals("main")
			field("answer").performTextReplacement("sources")
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("sources.zip").exists() }
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.cursor
					?.at ==
					RowId("sources.zip")
			}
		}

	@Test
	fun inAnArchiveDeleteRemovesAnEntryAndAskedFirst() =
		picking(Choosing.Exploring(), folder = zipped()) { session ->
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.actions.actions
					.isNotEmpty()
			}

			// The archive's place, in this window: as opening it shows it, but for the window.
			val state = session.state.value
			val view = state.actions["archive.zip.open"]!!

			session.send(
				BrowserEvent.Did(
					view.copy(deed = (view.deed as Deed.Show).copy(window = false)),
					state.subjectOf(
						Target.Rows(
							listOf(state.rows.list.single { it.name == "old.zip" }).toPersistentList(),
						),
					),
				),
			)
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("row:todo.txt")).fetchSemanticsNodes().isNotEmpty() &&
					session.state.value.place != null
			}
			onNodeWithTag("place").assertExists()
			// An archive's window is the archive's: the places on disk are not beside it.
			assertEquals(0, onAllNodes(hasTestTag("places")).fetchSemanticsNodes().size)

			// Ctrl+Shift+F searches the archive, by its own listing, though this window has no index of the disk.
			session.send(BrowserEvent.OpenedSearch)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.search.open }
			session.send(BrowserEvent.SearchTyped("todo"))
			waitUntil(timeoutMillis = TIMEOUT) {
				(session.state.value.search as? Search.Ready)?.matched?.matches?.size == 1
			}
			session.send(BrowserEvent.ShowedResults)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.results != null }
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("row:todo.txt")).fetchSemanticsNodes().size == 1 &&
					onAllNodes(hasTestTag("row:notes.md")).fetchSemanticsNodes().isEmpty()
			}
			session.send(BrowserEvent.Back)
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("row:notes.md")).fetchSemanticsNodes().isNotEmpty()
			}

			// The menu of an entry is its place's: nothing of the trash, or of renaming.
			row("todo.txt").performMouseInput { rightClickName() }
			onNodeWithTag("menu:Extract to…").assertExists()
			onNodeWithTag("menu:Remove from archive").assertExists()
			assertEquals(
				0,
				onAllNodes(hasTestTag("menu:Move to trash")).fetchSemanticsNodes().size,
			)
			press(Key.Escape)

			// Delete, which the place's action is bound to here, asks first; then the entry is gone from the archive.
			row("todo.txt").performClick()
			press(Key.Delete)
			waitUntil(
				timeoutMillis = TIMEOUT,
			) { session.state.value.notice is Notice.ConfirmAction }
			onNodeWithTag("yes").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.running
					.isEmpty() &&
					onAllNodes(hasTestTag("row:todo.txt")).fetchSemanticsNodes().isEmpty()
			}
			row("notes.md").assertExists()
		}

	@Test
	fun aCommandUnderWayIsShownOverTheBrowserWithWhatItSaysAndAButtonThatStopsIt() =
		picking(Choosing.Exploring()) { session ->
			assumeTrue(has("sh", "sleep"))

			val slow =
				Actions
					.read(
						listOf(
							prism.preferences.ActionsFile.parse(
								"""{"actions": [{"id": "slow", "label": "Counting", "when": {"target": "folder"},
								"run": ["sh", "-c", "echo one; echo two; sleep 60"], "how": {"watched": true}}]}""",
							),
						),
					).actions
					.single()

			session.send(BrowserEvent.Did(slow, session.state.value.subjectOf(Target.Folder)))
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("work")).fetchSemanticsNodes().isNotEmpty() &&
					session.state.value.running
						.singleOrNull()
						?.said == listOf("one", "two")
			}
			onNodeWithTag("work-said").assertTextEquals("one\ntwo")

			// The button stops it, and what showed it running goes with it; nothing is said to have failed.
			onNodeWithTag("stop").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.running
					.isEmpty()
			}
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("work")).fetchSemanticsNodes().isEmpty()
			}
			assertEquals(null, session.state.value.notice)
		}

	@Test
	fun aRectangleDraggedOutFromWhereNoRowIsChoosesTheRowsItTakesIn() =
		picking(Choosing.Exploring()) { session ->
			val listing = onNodeWithTag("listing")
			// The last two rows, from below them: the home's rows are Documents, Music, main.kt, notes.md, todo.txt.
			val last = onNodeWithTag("row:todo.txt").fetchSemanticsNode().boundsInRoot
			val top = listing.fetchSemanticsNode().boundsInRoot.top

			listing.performMouseInput {
				moveTo(Offset(width - 60f, height - 40f))
				press()
				moveTo(Offset(width - 120f, last.bottom - top + 40f))
				moveTo(Offset(width - 200f, last.top - top - last.height / 2))
			}
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.choosing.rows ==
					setOf<RowId>(RowId("notes.md"), RowId("todo.txt"))
			}
			listing.performMouseInput { release() }
			waitForIdle()
			assertEquals(
				setOf<RowId>(RowId("notes.md"), RowId("todo.txt")),
				session.state.value.choosing.rows,
			)

			// With Ctrl held, a rectangle adds to what is chosen; a plain press where no row is lets go of it all.
			onNodeWithTag("row:Documents").performClick()
			listing.performKeyInput { keyDown(Key.CtrlLeft) }
			listing.performMouseInput {
				moveTo(Offset(width - 60f, height - 40f))
				press()
				moveTo(Offset(width - 200f, last.top - top + last.height / 2))
				release()
			}
			listing.performKeyInput { keyUp(Key.CtrlLeft) }
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.choosing.rows ==
					setOf<RowId>(RowId("Documents"), RowId("todo.txt"))
			}
			listing.performMouseInput { click(Offset(width - 60f, height - 40f)) }
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.choosing.rows
					.isEmpty()
			}
		}

	@Test
	fun theSearchsChordPressedAgainEmptiesItsFieldAndKeepsTheKeyboardThere() =
		picking(
			Choosing.Exploring(),
			finder = StaticFinder(prism.index.Index.EMPTY, home = work),
		) { session ->
			ctrlShift(Key.F)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.search.open }
			field("search-query").performTextReplacement("report")
			waitUntil(timeoutMillis = TIMEOUT) {
				(session.state.value.search as Search.Ready).text ==
					"report"
			}

			ctrlShift(Key.F)
			waitUntil(timeoutMillis = TIMEOUT) {
				(session.state.value.search as Search.Ready).text.isEmpty()
			}
			field("search-query").assertTextEquals("")
			assertTrue(session.state.value.search.open)
			focusIsIn("search-query")
		}

	@Test
	fun whatFailedCanBeSelectedAndCopied() =
		picking(Choosing.Exploring()) { session ->
			val why = (1..12).joinToString("\n") { "line $it of what the command wrote" }

			// A failure as a command's is said: how it ended, and many lines of what it wrote.
			session.send(
				BrowserEvent.Did(failing(why), session.state.value.subjectOf(Target.Folder)),
			)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.notice is Notice.Failed }
			onNodeWithTag("failure").assertExists()

			// Copy takes all of it, and leaves the notice where it is.
			onNodeWithTag("copy").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { copied.isNotEmpty() }
			assertTrue(copied.last().startsWith("“Fails” failed"), copied.last())
			assertTrue("line 12 of what the command wrote" in copied.last(), copied.last())
			assertTrue(session.state.value.notice is Notice.Failed)
		}

	/** An action whose command writes [why] to standard error, line by line, and fails. */
	private fun failing(why: String): UserAction =
		Actions
			.read(
				listOf(
					prism.preferences.ActionsFile.parse(
						"""{"actions": [{"id": "fails", "label": "Fails", "when": {"target": "folder"},
						"run": ["sh", "-c", "printf '%s\\n' \"$1\" >&2; exit 3", "sh", ${kotlinx.serialization.json.JsonPrimitive(
							why,
						)}],
						"how": {"watched": true}}]}""",
					),
				),
			).actions
			.single()

	@Test
	fun aSubmenuClosesWhenThePointerMovesToAnotherEntry() =
		picking {
			rightClickNowhere()
			onNodeWithTag("menu:Sort by").performMouseInput { moveTo(center) }
			onNodeWithTag("menu:Size").assertExists()

			// Down the menu, off the submenu's entry: its submenu closes, and the entry under the pointer is lit.
			onNodeWithTag("menu:New folder").performMouseInput { moveTo(center) }
			waitForIdle()
			assertEquals(0, onAllNodes(hasTestTag("menu:Size")).fetchSemanticsNodes().size)

			// From one submenu's entry to the next, the first closes and the second opens.
			onNodeWithTag("menu:Sort by").performMouseInput { moveTo(center) }
			onNodeWithTag("menu:View").performMouseInput { moveTo(center) }
			waitForIdle()
			assertEquals(0, onAllNodes(hasTestTag("menu:Size")).fetchSemanticsNodes().size)
			onNodeWithTag("menu:Gallery").assertExists()
		}

	@Test
	fun theFoldersMenuSortsAndMakesAFolder() =
		picking { session ->
			rightClickNowhere()
			// Hovering a submenu's entry opens it.
			onNodeWithTag("menu:Sort by").performMouseInput { moveTo(center) }
			onNodeWithTag("menu:Size").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.look.order.sort
					?.by ==
					ColumnId.Size
			}
			noMenu()

			rightClickNowhere()
			onNodeWithTag("menu:New folder").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("rename")).fetchSemanticsNodes().isNotEmpty()
			}
			assertTrue(work.resolve("New folder").exists())
			field("rename").assertTextEquals("New folder")
			field("rename").performTextReplacement("Archive")
			press(Key.Enter)

			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("Archive").exists() }
			assertFalse(work.resolve("New folder").exists())

			// Undone the latest first: the rename, from the menu, which says what it undoes; then the folder itself.
			rightClickNowhere()
			onNodeWithTag("menu:Undo rename").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("New folder").exists() }
			assertFalse(work.resolve("Archive").exists())
			ctrl(Key.Z)
			waitUntil(timeoutMillis = TIMEOUT) { !work.resolve("New folder").exists() }

			// And done again in the order it was done.
			ctrlShift(Key.Z)
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("New folder").exists() }
			rightClickNowhere()
			onNodeWithTag("menu:Redo rename").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("Archive").exists() }
		}

	@Test
	fun copyPathPutsItOnTheClipboard() =
		picking {
			row("notes.md").performMouseInput { rightClickName() }
			onNodeWithTag("menu:Copy path").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { copied.isNotEmpty() }
			assertEquals(listOf(work.resolve("notes.md").toString()), copied)
		}

	@Test
	fun shiftF10OpensTheMenuFromTheKeyboard() =
		picking { session ->
			press(Key.DirectionDown)
			focused().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
			// The menu of the row chosen, which is a folder.
			onNodeWithTag("menu:Open").assertExists()
			press(Key.Escape)
			noMenu()
			assertFalse(session.outcome.isCompleted)
		}

	@Test
	fun ctrlAndTheWheelMakeTheListingLargerAndSmaller() =
		picking { session ->
			focused().performKeyInput { keyDown(Key.CtrlLeft) }
			// A test's mouse starts at the window's corner, and a wheel turns where the mouse is: over the listing, then.
			onNodeWithTag("listing").performMouseInput {
				moveTo(center)
				scroll(-1f)
			}
			focused().performKeyInput { keyUp(Key.CtrlLeft) }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.By(3) }

			focused().performKeyInput { keyDown(Key.CtrlLeft) }
			onNodeWithTag("listing").performMouseInput {
				moveTo(center)
				scroll(2f)
			}
			focused().performKeyInput { keyUp(Key.CtrlLeft) }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.By(1) }

			ctrl(Key.Zero)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.NORMAL }

			// Anywhere in the window, whatever has the keyboard: over the places, typing in the search.
			ctrl(Key.F)
			focusIsIn("search")
			focused().performKeyInput { keyDown(Key.CtrlLeft) }
			onNodeWithTag("places").performMouseInput {
				moveTo(center)
				scroll(-1f)
			}
			focused().performKeyInput { keyUp(Key.CtrlLeft) }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.By(3) }
			focusIsIn("search")
		}

	@Test
	fun lettersTypedInTheListingGoToTheRowTheyNameAsPrismsWindowTypesThem() =
		picking { session ->
			fun jump() = session.state.value.jump

			fun chosen() =
				session.state.value.chosenRows
					.map { it.name }

			row("todo.txt").performClick()
			waitForIdle()
			focusIsIn("listing")

			// A press says no character, and the character comes after it: one letter, once.
			keyed(Key.N, 'n')
			waitUntil(timeoutMillis = TIMEOUT) { chosen() == listOf("notes.md") }
			assertEquals("n", jump()?.typed)
			onNodeWithTag("jump").assertTextEquals("n")
			onNodeWithTag("jump").assertIsDisplayed()

			// Space is bound to choosing, and is a letter of a name being typed; Backspace takes a letter back
			// and does not go up a folder; and Escape lets the letters go, and nothing else.
			keyed(Key.O, 'o')
			keyed(Key.Spacebar, ' ')
			assertEquals("no ", jump()?.typed)
			assertEquals(false, jump()?.found)
			assertEquals(listOf("notes.md"), chosen())
			keyed(Key.Backspace)
			keyed(Key.Backspace)
			assertEquals("n", jump()?.typed)
			assertEquals(work, session.state.value.folder)
			keyed(Key.Escape)
			waitForIdle()
			assertEquals(null, jump())
			assertEquals(0, onAllNodes(hasTestTag("jump")).fetchSemanticsNodes().size)
			assertEquals(listOf("notes.md"), chosen())
			assertFalse(session.outcome.isCompleted)

			// With no name being typed, Space chooses as it is bound to, and what it types is no letter.
			keyed(Key.Spacebar, ' ')
			waitForIdle()
			assertEquals(null, jump())

			// While they are typed, Down and Up go to the next and the one before of the rows they name ("Music"
			// and "main.kt" start with an m), and not to the rows next to the cursor.
			keyed(Key.M, 'm')
			waitUntil(timeoutMillis = TIMEOUT) { chosen() == listOf("Music") }
			press(Key.DirectionDown)
			waitUntil(timeoutMillis = TIMEOUT) { chosen() == listOf("main.kt") }
			press(Key.DirectionUp)
			waitUntil(timeoutMillis = TIMEOUT) { chosen() == listOf("Music") }
			assertEquals("m", jump()?.typed)

			// A pause ends the letters: the chip goes, and what is typed next names a row anew.
			mainClock.advanceTimeBy(JumpPause.USUAL.millis + 100)
			waitUntil(timeoutMillis = TIMEOUT) { jump() == null }
			assertEquals(0, onAllNodes(hasTestTag("jump")).fetchSemanticsNodes().size)
		}

	@Test
	fun lettersTypedInTheListingGoToTheRowTheyNameWhereThePressSaysTheLetter() =
		picking { session ->
			fun chosen() =
				session.state.value.chosenRows
					.map { it.name }

			row("todo.txt").performClick()
			waitForIdle()
			focusIsIn("listing")

			// The press says the letter, and nothing is typed after it.
			keyed(Key.M, said = 'm')
			waitUntil(timeoutMillis = TIMEOUT) { chosen() == listOf("Music") }
			assertEquals(
				"m",
				session.state.value.jump
					?.typed,
			)

			// A keyboard that says it both ways (Compose's own windows): still one letter a press; and Space, a
			// letter of the name, once.
			keyed(Key.A, 'a', said = 'a')
			waitUntil(timeoutMillis = TIMEOUT) { chosen() == listOf("main.kt") }
			assertEquals(
				"ma",
				session.state.value.jump
					?.typed,
			)
			keyed(Key.Spacebar, ' ', said = ' ')
			assertEquals(
				"ma ",
				session.state.value.jump
					?.typed,
			)
			keyed(Key.Backspace)
			assertEquals(
				"ma",
				session.state.value.jump
					?.typed,
			)

			// Compose's test keyboard says the letter with the press, too.
			press(Key.I)
			waitForIdle()
			assertEquals(
				"mai",
				session.state.value.jump
					?.typed,
			)
			assertEquals(listOf("main.kt"), chosen())

			// A letter with Ctrl is what it is bound to, and no letter of a name.
			ctrl(Key.L)
			waitForIdle()
			assertEquals(
				"mai",
				session.state.value.jump
					?.typed,
			)
			field("address").assertIsFocused()
		}

	@Test
	fun theKeysWithCtrlWorkInTheSearchAndTypeNothingIntoIt() =
		picking { session ->
			ctrl(Key.F)
			focusIsIn("search")

			// A letter typed is searched for: what a key types does reach the field.
			typing(Key.N, 'n')
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.arrangement.query == "n" }

			// Ctrl+2 types its "2" as well, and that goes nowhere; Ctrl+= its "=".
			typing(Key.Two, '2', ctrl = true)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.layout == Layout.Gallery }
			typing(Key.Equals, '=', ctrl = true)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.By(3) }
			typing(Key.One, '1', ctrl = true)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.layout == Layout.List }

			waitForIdle()
			focusIsIn("search")
			field("search").assertTextEquals("n")
			assertEquals("n", session.state.value.arrangement.query)
		}

	@Test
	fun aNotchOfTheWheelMovesTheListThreeRows_HoweverLargeItIsDrawn() =
		picking(
			folder =
				work.also {
					(1..60).forEach { n ->
						it.resolve("dir %02d".format(n)).createDirectories()
					}
				},
		) {
			waitForIdle()

			val first = top("dir 01")

			// At its usual size, a notch down: the fourth row is where the first was.
			wheel(1)
			assertEquals(first, top("dir 04"), 1.5f)

			// Drawn larger, a notch still moves three of its rows, and not a third as many.
			zoomByWheel(4)
			waitForIdle()
			assertEquals(first, top("dir 04"), 1.5f)
			wheel(1)
			assertEquals(first, top("dir 07"), 1.5f)
		}

	@Test
	fun aNotchMovesTheListAsManyTimesFurtherAsTheUserSpeedsItUp() =
		picking(
			folder =
				work.also {
					(1..60).forEach { n ->
						it.resolve("dir %02d".format(n)).createDirectories()
					}
				},
			speed = ScrollSpeed.nearest(2f),
		) {
			waitForIdle()

			val first = top("dir 01")

			// Twice as fast: a notch down moves six rows, and the seventh is where the first was.
			wheel(1)
			assertEquals(first, top("dir 07"), 1.5f)
		}

	@Test
	fun aTouchpadsScrollsMoveTheListAsTheyCome_AndANotchGlidesFromItsFirstFrameOn() =
		picking(
			folder =
				work.also {
					(1..60).forEach { n ->
						it.resolve("dir %02d".format(n)).createDirectories()
					}
				},
		) {
			waitForIdle()

			val first = top("dir 05")
			// A row's height, from eight of them, each top whole pixels.
			val row = (top("dir 09") - top("dir 01")) / 8

			fun turned(notches: Float) =
				onNodeWithTag("listing").performMouseInput {
					moveTo(center)
					scroll(notches)
				}

			mainClock.autoAdvance = false

			// A touchpad's scroll, half a notch: moved at once, a frame later, by all of it, a row and a half.
			turned(0.5f)
			mainClock.advanceTimeByFrame()
			assertEquals(first - row * 1.5f, top("dir 05"), 1.5f)

			// A notch moves from its first frame; another turned while it glides adds to where it is going, and it
			// goes on rather than stopping to start again.
			val before = top("dir 05")

			turned(1f)
			mainClock.advanceTimeByFrame()

			val once = top("dir 05")

			assertTrue(once < before, "moved on the first frame")
			turned(1f)
			mainClock.advanceTimeByFrame()
			assertTrue(top("dir 05") < once, "still moving")

			// Done, it is where the three scrolls take it, seven and a half rows down: the twelfth row, seven below the
			// fifth, is half a row above where the fifth was.
			mainClock.autoAdvance = true
			waitForIdle()
			assertEquals(first - row * 0.5f, top("dir 12"), 1.5f)
		}

	@Test
	fun aListingTooWideForItsWindowScrollsAcross_ItsHeadingsWithItsRows() {
		val wide = mutableStateOf(1000.dp)

		picking(width = wide) {
			val listing = onNodeWithTag("listing").fetchSemanticsNode().boundsInRoot

			// Where something is laid out across, in sight or not: what is out of sight is clipped from its bounds.
			fun across(tag: String): ClosedFloatingPointRange<Float> =
				onNodeWithTag(tag).fetchSemanticsNode().layoutInfo.coordinates.let {
					val left = it.positionInRoot().x

					left..(left + it.size.width)
				}

			// At its usual size, every column is in sight.
			assertTrue(across("column:Size").endInclusive <= listing.right)

			// Drawn twice as large, the columns are wider than the listing: the last is past its edge, not cut down.
			zoomByWheel(4)
			waitForIdle()
			assertTrue(
				across("column:Size").start >= listing.right,
				"the size's heading is out of sight",
			)
			assertTrue(
				across("row:Documents").endInclusive > listing.right,
				"the rows are wider than the listing",
			)

			// Shift and the wheel bring it in, the rows with it.
			val before = across("row:Documents").start

			focused().performKeyInput { keyDown(Key.ShiftLeft) }
			onNodeWithTag("listing").performMouseInput {
				moveTo(center)
				scroll(10f)
			}
			focused().performKeyInput { keyUp(Key.ShiftLeft) }
			waitForIdle()
			assertTrue(
				across("column:Size").endInclusive <= listing.right,
				"the size's heading is in sight",
			)
			assertTrue(across("row:Documents").start < before, "the rows moved across with it")
		}
	}

	@Test
	fun theGalleryZoomsInToOneTileAtATimeAndAWindowMadeSmallerMakesItSmaller() {
		val wide = mutableStateOf(1000.dp)

		picking(folder = media(), width = wide) { session ->
			ctrl(Key.Two)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.layout == Layout.Gallery }

			// Twice the usual size: the gallery, some 770 wide, has room for two tiles a line.
			zoomByWheel(3)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.By(5) }
			waitForIdle()
			assertTrue(left("Music") > left("Documents"), "beside each other")

			// The window made so narrow that not even one tile of that size fits: it is drawn smaller, to fit, one a
			// line. The size chosen is kept, for when there is room again.
			wide.value = 420.dp
			waitForIdle()
			assertEquals(left("Documents"), left("Music"), "one above the other")
			assertTrue(
				width(
					"Documents",
				) <= onNodeWithTag("listing").fetchSemanticsNode().boundsInRoot.width,
			)
			assertEquals(Zoom.By(5), session.state.value.zoom)
			wide.value = 1000.dp
			waitForIdle()
			assertTrue(left("Music") > left("Documents"), "beside each other again")

			// As far in as it goes, however far the wheel turns: one tile at a time, filling the gallery.
			zoomByWheel(20)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.zoom == Zoom.Whole }
			waitForIdle()

			val gallery = onNodeWithTag("listing").fetchSemanticsNode().boundsInRoot

			assertTrue(
				bounds("Documents").height > gallery.height * 0.9f,
				"as high as the gallery",
			)
			assertTrue(width("Documents") > gallery.width * 0.9f, "as wide as the gallery")
			// The next is below it, out of sight.
			absent("Music")
		}
	}

	@Test
	fun aRowOfSeveralChosenPressedKeepsThemAllUntilThePressEndsWithoutADrag() {
		picking(Choosing.Files()) { session ->
			fun chosen() =
				session.state.value.chosenRows
					.map { it.name }
					.toSet()

			row("notes.md").performClick()
			onNodeWithTag("listing").performKeyInput { keyDown(Key.CtrlLeft) }
			row("todo.txt").performMouseInput { click() }
			onNodeWithTag("listing").performKeyInput { keyUp(Key.CtrlLeft) }
			waitForIdle()
			assertEquals(setOf("notes.md", "todo.txt"), chosen())

			// Pressed and held, as a drag of them both would begin: both are still chosen.
			row("notes.md").performMouseInput {
				moveTo(center)
				press()
			}
			waitForIdle()
			assertEquals(setOf("notes.md", "todo.txt"), chosen())

			// Let go without dragging: it alone, as a click of it is.
			row("notes.md").performMouseInput { release() }
			waitForIdle()
			assertEquals(setOf("notes.md"), chosen())
		}
	}

	@Test
	fun aSearchsTilesShowTheirOwnPicturesNotThoseOfTheSearchBefore() {
		// A search's rows are known by their places among its results, so the first result of one search and the first of
		// the next are the same tile to the gallery. Here the first search finds only pictures, and the next only
		// folders: the tiles that showed pictures now show folders, and must not go on showing the pictures.
		val folder = home().resolve("shots").createDirectories()

		ThumbnailTest.picture(folder, "a1.png", 400, 300)
		ThumbnailTest.picture(folder, "a2.png", 400, 300)
		folder.resolve("album").createDirectories()
		folder.resolve("art").createDirectories()

		picking(folder = folder, finder = finderOf(folder)) { session ->
			fun search(text: String, shown: (List<Row>) -> Boolean) {
				session.send(BrowserEvent.OpenedSearch)
				session.send(BrowserEvent.SearchTyped(text))
				waitUntil(timeoutMillis = TIMEOUT) {
					(session.state.value.search as? Search.Ready)?.found is Finding.Matched
				}
				session.send(BrowserEvent.ShowedResults)
				waitUntil(timeoutMillis = TIMEOUT) {
					session.state.value.let { it.results != null && shown(it.rows.list) }
				}
			}

			fun pictured(name: String) =
				onAllNodes(hasTestTag("picture:$name")).fetchSemanticsNodes().isNotEmpty()

			session.send(BrowserEvent.Viewed(Layout.Gallery))
			search("ext:png") { rows -> rows.map { it.name }.toSet() == setOf("a1.png", "a2.png") }
			waitUntil(timeoutMillis = TIMEOUT) { pictured("a1.png") && pictured("a2.png") }

			search(
				"is:dir",
			) { rows -> rows.any { it.name == "album" } && rows.all { it.isFolder } }
			waitForIdle()

			assertFalse(pictured("album"), "the folder album shows a picture")
			assertFalse(pictured("art"), "the folder art shows a picture")
		}
	}

	@Test
	fun theGalleryShowsEachEntryAsATileWithAPicture() =
		picking(folder = media()) { session ->
			onNodeWithTag("layout:Gallery").performClick()
			onNodeWithTag("layout:Gallery").assertIsSelected()
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("picture:photo.png")).fetchSemanticsNodes().isNotEmpty()
			}
			// Only an image has a picture; the rest have their icons.
			assertEquals(0, onAllNodes(hasTestTag("picture:notes.md")).fetchSemanticsNodes().size)

			// Left and Right move along a line of tiles; Down goes a whole line down, and Up back.
			press(Key.MoveHome)
			press(Key.DirectionRight)
			row("Music").assertIsSelected()
			press(Key.DirectionDown)
			assertTrue(
				(
					session.state.value.cursor
						?.at
						?.let(session.state.value.rows::indexOf) ?: 0
				) > 2,
			)
			press(Key.DirectionUp)
			row("Music").assertIsSelected()

			// A double click on a folder's tile opens it, in the gallery still.
			row("Documents").performMouseInput { doubleClick() }
			shows(work.resolve("Documents"), "letter.odt")
			assertEquals(Layout.Gallery, session.state.value.layout)

			// Ctrl+1 for the list, Ctrl+2 for the gallery.
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.One) } }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.layout == Layout.List }
			focused().performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Two) } }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.layout == Layout.Gallery }
		}

	@Test
	fun escapeCancels() =
		picking { session ->
			press(Key.Escape)

			assertEquals(Outcome.Cancelled, ended(session))
		}

	@Test
	fun theCursorIsKeptInSightAndNothingElseMoves() =
		picking(
			folder =
				work.also {
					(1..60).forEach { n ->
						it.resolve("file %02d.txt".format(n)).writeText("")
					}
				},
		) {
			row("file 01.txt").performClick()
			row("file 01.txt").assertIsDisplayed()

			press(Key.MoveEnd)
			row("file 60.txt").assertIsDisplayed()

			press(Key.MoveHome)
			row("file 01.txt").assertIsDisplayed()

			// A row already in sight, chosen, scrolls nothing.
			row("file 06.txt").performClick()
			row("file 01.txt").assertIsDisplayed()

			// Down past the last row in sight (the window holds some sixteen) scrolls by a row, not a page: the rows
			// just above the cursor are still in sight, where a page's jump would have left them above it.
			press(Key.MoveHome)
			repeat(19) { press(Key.DirectionDown) }
			row("file 20.txt").assertIsSelected()
			row("file 20.txt").assertIsDisplayed()
			row("file 19.txt").assertIsDisplayed()
			row("file 10.txt").assertIsDisplayed()
		}

	private companion object {
		const val TIMEOUT = 5_000L

		/** What Compose calls the back button: AWT's fourth, which on Linux is X's sideways scroll. */
		val COMPOSE_BACK = MouseButton(3)
	}

	/** A finder over an index of [folder], as `prism pick --index` searches one. */
	private fun finderOf(folder: Path): Finder =
		StaticFinder(
			prism.index.Index.EMPTY.with(
				prism.index.Indexer(mounts = emptyList()).index(folder),
			),
			home = folder,
		)

	@Test
	fun ctrlShiftFSearchesTheIndexAndEnterShowsEveryMatchInTheListing() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { session ->
			ctrlShift(Key.F)
			waitForIdle()
			onNodeWithTag("search-layer").assertExists()
			focusIsIn("search-query")

			field("search-query").performTextReplacement("notes")
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("match:notes.md")).fetchSemanticsNodes().isNotEmpty()
			}

			// Enter from the field: every match, in the listing, and the window put away.
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.results != null }
			waitForIdle()
			assertEquals(0, onAllNodes(hasTestTag("search-layer")).fetchSemanticsNodes().size)
			onNodeWithTag("results").assertIsDisplayed()
			row("notes.md").assertIsDisplayed()
			onNodeWithTag("status").assertTextEquals("1 result")

			// Opened again, its field is empty; opened from the results' bar, it holds what they were searched for.
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").assertTextEquals("")
			press(Key.Escape)
			waitForIdle()
			onNodeWithTag("results").performClick()
			waitForIdle()
			field("search-query").assertTextEquals("notes")
		}
	}

	@Test
	fun resultsArePinnedFromTheirBarAndTheSearchsWindowShowsItSearchesWithinThem() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { session ->
			fun shown(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

			fun results() = session.state.value.at as Location.Results

			ctrlShift(Key.F)
			waitForIdle()
			// A search of everything says nothing of a pin.
			assertFalse(shown("search-pinned"))
			field("search-query").performTextReplacement("notes")
			waitUntil(timeoutMillis = TIMEOUT) { shown("match:notes.md") }
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.results != null }
			waitForIdle()
			assertFalse(shown("results-pinned"))

			// "Search results", right-clicked, pins them: its menu's one item, and the bar shows a pin.
			onNodeWithTag(
				"results-crumb",
				useUnmergedTree = true,
			).performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("menu:Pin search").performClick()
			waitForIdle()
			assertTrue(results().pinned)
			onNodeWithTag("results-pinned", useUnmergedTree = true).assertExists()
			row("notes.md").assertIsDisplayed()

			// The search opened from them is empty, and shows that it searches within them.
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").assertTextEquals("")
			onNodeWithTag("search-pinned", useUnmergedTree = true).assertExists()
			field("search-query").performTextReplacement(".md")
			waitUntil(timeoutMillis = TIMEOUT) { shown("match:notes.md") }
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { results().searches == listOf("notes", ".md") }
			waitForIdle()
			// What it found is pinned as what it was found within is.
			onNodeWithTag("results-pinned", useUnmergedTree = true).assertExists()

			// The same menu lets them go, and a search from them is of everything again.
			onNodeWithTag(
				"results-crumb",
				useUnmergedTree = true,
			).performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("menu:Unpin search").performClick()
			waitForIdle()
			assertFalse(results().pinned)
			assertFalse(shown("results-pinned"))
			ctrlShift(Key.F)
			waitForIdle()
			assertFalse(shown("search-pinned"))
		}
	}

	@Test
	fun theResultsBarKeepsTheSearchAsAnAliasUnderTheNameTypedForIt() {
		val home = home()
		val preferences =
			MemoryPreferences(Preferences(aliases = mapOf("md" to ".md").toPersistentMap()))

		picking(folder = home, finder = finderOf(home), preferences = preferences) { session ->
			fun shown(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

			fun results() = session.state.value.at as Location.Results

			fun saves() = onNodeWithTag("yes")

			fun said() = onNodeWithTag("alias-problem", useUnmergedTree = true)

			// Results pinned and searched within: two searches, kept as one.
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").performTextReplacement("notes")
			waitUntil(timeoutMillis = TIMEOUT) { shown("match:notes.md") }
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.results != null }
			waitForIdle()
			onNodeWithTag(
				"results-crumb",
				useUnmergedTree = true,
			).performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("menu:Pin search").performClick()
			waitForIdle()
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").performTextReplacement("md@")
			waitUntil(timeoutMillis = TIMEOUT) { shown("match:notes.md") }
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { results().searches == listOf("notes", "md@") }
			waitForIdle()

			// The bar's menu asks for its name, the keyboard in the field, the search shown under it.
			onNodeWithTag(
				"results-crumb",
				useUnmergedTree = true,
			).performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("menu:Save as alias…").performClick()
			waitForIdle()
			field("alias-name").assertIsFocused()
			onNodeWithTag("alias-query", useUnmergedTree = true).assertTextEquals("notes md@")
			// Nothing typed, there is nothing to save, and Enter saves nothing.
			saves().assertIsNotEnabled()
			said().assertTextEquals("Enter a name")
			press(Key.Enter)
			waitForIdle()
			assertTrue(session.state.value.notice is Notice.NamingAlias)

			// A name that is none, and one that is taken, say so and are not saved.
			field("alias-name").performTextReplacement("my notes")
			waitForIdle()
			said().assertTextEquals("Use only letters and digits")
			saves().assertIsNotEnabled()
			field("alias-name").performTextReplacement("MD")
			waitForIdle()
			said().assertTextEquals("“md@” is already defined")
			saves().assertIsNotEnabled()

			// One that can be is saved by Enter: written to the preferences, and in effect at once.
			field("alias-name").performTextReplacement("mdnotes")
			waitForIdle()
			assertFalse(shown("alias-problem"))
			saves().assertIsEnabled()
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) {
				preferences.preferences.value.aliases ==
					mapOf("md" to ".md", "mdnotes" to "notes md@")
			}
			waitForIdle()
			assertEquals(null, session.state.value.notice)
			assertFalse(shown("notice"))
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").performTextReplacement("mdnotes@")
			waitUntil(timeoutMillis = TIMEOUT) { shown("match:notes.md") }
			press(Key.Escape)
			waitForIdle()

			// Asked for again and let go of with Escape, nothing more is kept.
			onNodeWithTag(
				"results-crumb",
				useUnmergedTree = true,
			).performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("menu:Save as alias…").performClick()
			waitForIdle()
			field("alias-name").performTextReplacement("another")
			waitForIdle()
			press(Key.Escape)
			waitForIdle()
			assertEquals(null, session.state.value.notice)
			assertEquals(
				setOf("md", "mdnotes"),
				preferences.preferences.value.aliases.keys,
			)
		}
	}

	@Test
	fun theQuestionMarkShowsHowAQueryIsWrittenInTheSearchsPlaceUntilItIsLeft() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { _ ->
			fun shown(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

			ctrlShift(Key.F)
			waitForIdle()
			onNodeWithTag("search-layer").assertExists()
			focusIsIn("search-query")
			assertFalse(shown("search-help-shown"))

			// The question mark shows the language in short, in the place of the field and what it found.
			onNodeWithTag("search-help").performClick()
			waitForIdle()
			onNodeWithTag("search-help-shown").assertExists()
			assertFalse(shown("search-query"))

			// An example clicked is typed into the field, and searched for, the field shown again with the keyboard.
			onNodeWithTag("help:.pdf").performClick()
			waitForIdle()
			assertFalse(shown("search-help-shown"))
			field("search-query").assertTextEquals(".pdf")
			focusIsIn("search-query")

			// Its × leaves it for the search, which is as it was.
			onNodeWithTag("search-help").performClick()
			waitForIdle()
			onNodeWithTag("search-help-close").performClick()
			waitForIdle()
			assertFalse(shown("search-help-shown"))
			field("search-query").assertTextEquals(".pdf")

			// So does Escape, once: the search is still there, and the next Escape puts that away.
			onNodeWithTag("search-help").performClick()
			waitForIdle()
			press(Key.Escape)
			waitForIdle()
			assertFalse(shown("search-help-shown"))
			onNodeWithTag("search-layer").assertExists()
			focusIsIn("search-query")
			press(Key.Escape)
			waitForIdle()
			assertFalse(shown("search-layer"))
		}
	}

	@Test
	fun aBareQuestionMarkEnteredShowsHowAQueryIsWritten() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { _ ->
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").performTextReplacement("?")
			waitForIdle()
			onNodeWithTag("own:Search help").assertExists()
			press(Key.Enter)
			waitForIdle()
			onNodeWithTag("search-help-shown").assertExists()
		}
	}

	@Test
	fun aMatchChosenWithTheArrowsGoesToTheFileChosen() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { session ->
			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").performTextReplacement("letter")
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("match:letter.odt")).fetchSemanticsNodes().isNotEmpty()
			}
			press(Key.DirectionDown)
			waitForIdle()
			onNodeWithTag("match:letter.odt").assertIsSelected()
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.chosenRows
					.map { it.name } == listOf("letter.odt")
			}
			assertEquals(work.resolve("Documents"), session.state.value.folder)
			row("letter.odt").assertIsSelected()
		}
	}

	@Test
	fun ctrlGAsksForAPlaceAndEnterGoesToTheFirstThingListed() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { session ->
			ctrl(Key.G)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.search.open }
			assertEquals(Aim.Go(), (session.state.value.search as Search.Ready).aim)
			field("search-query").performTextReplacement("letter")
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("match:letter.odt")).fetchSemanticsNodes().isNotEmpty()
			}
			// The arrows are on it already, and there is no showing every match here.
			onNodeWithTag("match:letter.odt").assertIsSelected()
			assertTrue(onAllNodes(hasTestTag("search-go")).fetchSemanticsNodes().isEmpty())
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.chosenRows
					.map { it.name } == listOf("letter.odt")
			}
			assertEquals(work.resolve("Documents"), session.state.value.folder)
			assertFalse(session.state.value.search.open)
			assertEquals(false, session.outcome.isCompleted)

			// Asked for again while a search of everything is open, the window is for going somewhere.
			ctrlShift(Key.F)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.search.open }
			assertEquals(Aim.Find, (session.state.value.search as Search.Ready).aim)
			ctrl(Key.G)
			waitUntil(timeoutMillis = TIMEOUT) {
				(session.state.value.search as Search.Ready).aim is Aim.Go
			}
		}
	}

	@Test
	fun theToolbarsButtonTurnsThumbnailsOffAndOn() =
		picking { session ->
			assertTrue(session.state.value.thumbnails)
			onNodeWithTag("thumbnails").assertIsSelected()
			onNodeWithTag("thumbnails").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { !session.state.value.thumbnails }
			onNodeWithTag("thumbnails").assertIsNotSelected()
			onNodeWithTag("thumbnails").performClick()
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.thumbnails }
		}

	@Test
	fun theRightArrowShowsWhatCanBeDoneToAMatchAndLeftAndEscapeLeaveOnlyTheMenu() {
		val home = home()

		picking(folder = home, finder = finderOf(home)) { session ->
			fun shown(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

			fun menu() = (session.state.value.search as Search.Ready).menu

			ctrlShift(Key.F)
			waitForIdle()
			field("search-query").performTextReplacement("letter")
			waitUntil(timeoutMillis = TIMEOUT) { shown("match:letter.odt") }

			// From the field, with the arrows on nothing, the right arrow has nothing to show the actions of.
			press(Key.DirectionRight)
			waitForIdle()
			assertFalse(shown("actions"))

			// On a match, it shows them, by the match; the keyboard stays in the field.
			press(Key.DirectionDown)
			press(Key.DirectionRight)
			waitForIdle()
			onNodeWithTag("actions").assertIsDisplayed()
			onNodeWithTag("actions:Go to").assertIsSelected()
			focusIsIn("search-query")

			// It is just under the row it is of.
			val menu = onNodeWithTag("actions").fetchSemanticsNode().boundsInRoot
			val row = onNodeWithTag("match:letter.odt").fetchSemanticsNode().boundsInRoot

			assertTrue((menu.top - row.bottom) in 0f..8f, "$menu under $row")

			// The arrows are the menu's while it is open.
			press(Key.DirectionDown)
			waitForIdle()
			onNodeWithTag("actions:Copy path").assertIsSelected()
			onNodeWithTag("match:letter.odt").assertIsSelected()

			// The left arrow puts the menu away, and only the menu.
			press(Key.DirectionLeft)
			waitForIdle()
			assertFalse(shown("actions"))
			onNodeWithTag("search-layer").assertExists()
			field("search-query").assertTextEquals("letter")

			// With the menu away, the left arrow is the caret's; and the right arrow is too, until the caret is at
			// the end of what is typed again, where it has nowhere to go.
			press(Key.DirectionLeft)
			waitForIdle()
			press(Key.DirectionRight)
			waitForIdle()
			assertFalse(shown("actions"))
			press(Key.DirectionRight)
			waitForIdle()
			onNodeWithTag("actions").assertIsDisplayed()

			// Escape puts the menu away first, and the search only then.
			press(Key.Escape)
			waitForIdle()
			assertFalse(shown("actions"))
			onNodeWithTag("search-layer").assertExists()

			// A right click on a match shows its actions too, and a click on one does it.
			onNodeWithTag("match:letter.odt").performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("actions").assertIsDisplayed()
			assertEquals(MatchAction.GoTo, menu()?.actions?.current)
			onNodeWithTag("actions:Go to").performClick()
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.chosenRows
					.map { it.name } == listOf("letter.odt")
			}
			assertFalse(shown("search-layer"))
			assertEquals(work.resolve("Documents"), session.state.value.folder)
		}
	}

	@Test
	fun withNoIndexTheSearchSaysSo() {
		picking { _ ->
			ctrlShift(Key.F)
			waitForIdle()
			onNodeWithTag("search-ok").assertIsDisplayed()
			press(Key.Escape)
			waitForIdle()
			assertEquals(0, onAllNodes(hasTestTag("search-layer")).fetchSemanticsNodes().size)
		}
	}

	@Test
	fun filesCopiedOrCutAreMarkedAsTheUserSays_UntilTheClipboardHoldsSomethingElse() {
		val clipboard = MemoryFileClipboard()
		val notes = work.resolve("notes.md")
		val photo = home().resolve("photo.png")

		ImageIO.write(
			BufferedImage(160, 100, BufferedImage.TYPE_INT_RGB),
			"png",
			photo.toFile(),
		)

		fun ComposeUiTest.marked(tag: String) =
			onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

		picking(
			Choosing.Exploring(),
			clipboard = clipboard,
			marks = ClipMarks(cutIcon = true, copyIcon = true),
		) { session ->
			row("todo.txt").performClick()
			ctrl(Key.C)
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.clip
					?.cut == false
			}
			waitForIdle()
			snap("clip-copied")
			// What was copied is marked so, and nothing else is.
			assertEquals(1, marked("clipped:copied:todo.txt"))
			assertEquals(0, marked("clipped:copied:notes.md"))

			ctrl(Key.X)
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.clip
					?.cut == true
			}
			waitForIdle()
			snap("clip-cut")
			assertEquals(1, marked("clipped:cut:todo.txt"))
			assertEquals(0, marked("clipped:copied:todo.txt"))

			// The gallery marks its tiles as the list its rows.
			ctrl(Key.Two)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.layout == Layout.Gallery }
			waitForIdle()
			snap("clip-cut-gallery")
			assertEquals(1, marked("clipped:cut:todo.txt"))

			// Something else put on the clipboard, here or by another program: what is marked is what it now holds.
			clipboard.put(FileClip(persistentListOf(notes, photo), cut = false))
			waitUntil(timeoutMillis = TIMEOUT) {
				session.state.value.clip
					?.paths ==
					listOf(notes, photo)
			}
			waitUntil(timeoutMillis = TIMEOUT) { marked("picture:photo.png") == 1 }
			waitForIdle()
			snap("clip-copied-gallery")
			assertEquals(0, marked("clipped:cut:todo.txt"))
			assertEquals(1, marked("clipped:copied:notes.md"))
			assertEquals(1, marked("clipped:copied:photo.png"))
		}
	}

	@Test
	fun filesOnTheClipboardHaveAnIconOnThem_UnlessTheUserHasTurnedItOff() {
		val clipboard = MemoryFileClipboard()

		fun ComposeUiTest.marked() =
			onAllNodes(hasTestTag("clipped:cut:todo.txt")).fetchSemanticsNodes().size

		clipboard.put(FileClip(persistentListOf(work.resolve("todo.txt")), cut = true))
		// As the preferences are at first.
		picking(Choosing.Exploring(), clipboard = clipboard) { session ->
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.clip != null }
			waitForIdle()
			assertEquals(1, marked())
		}
		picking(
			Choosing.Exploring(),
			clipboard = clipboard,
			marks = ClipMarks(cutIcon = false, copyIcon = false),
		) { session ->
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.clip != null }
			waitForIdle()
			assertEquals(0, marked())
		}
	}

	/** What is shown now, at `<browser.screenshots>/[name].png`, where screenshots are asked for. */
	private fun ComposeUiTest.snap(name: String) {
		System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
			shot(Path.of(dir).resolve("$name.png"))
		}
	}

	@Test
	fun ctrlShiftVSavesAPagesTextAsMarkdownOrAsPlainTextUnderTheNameTyped() {
		val page = "<h1>Trip notes</h1><p>We went <b>north</b>.</p>"

		val clipboard =
			MemoryFileClipboard(
				MemoryClipReader(
					linkedMapOf(
						"text/html" to page.encodeToByteArray(),
						"text/plain;charset=utf-8" to "Trip notes\n\nWe went north.".encodeToByteArray(),
					),
				),
			)

		picking(Choosing.Exploring(), clipboard = clipboard) { session ->
			ctrlShift(Key.V)
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.notice is Notice.PastingFile }
			waitForIdle()

			// The keyboard in the name, which is the page's heading; the Markdown it would write shown under it.
			field("paste-name").assertIsFocused()
			field("paste-name").assertTextEquals("Trip notes.md")
			onNodeWithTag("paste-lines", useUnmergedTree = true)
				.assertTextEquals("# Trip notes\n\nWe went **north**.")

			// Plain text chosen instead: the name's extension, and what is shown, go with it.
			onNodeWithTag("paste-format").performClick()
			waitForIdle()
			onNodeWithTag("option:Plain text (.txt)").performClick()
			waitForIdle()
			field("paste-name").assertTextEquals("Trip notes.txt")
			onNodeWithTag(
				"paste-lines",
				useUnmergedTree = true,
			).assertTextEquals("Trip notes\n\nWe went north.")

			// A name taken is said, and not saved over.
			field("paste-name").performTextReplacement("todo.txt")
			waitForIdle()
			onNodeWithTag("paste-problem", useUnmergedTree = true)
				.assertTextEquals("“todo.txt” already exists in this folder.")
			onNodeWithTag("yes").assertIsNotEnabled()

			field("paste-name").performTextReplacement("trip.txt")
			waitForIdle()
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("trip.txt").exists() }
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.notice == null }
			assertEquals("Trip notes\n\nWe went north.", work.resolve("trip.txt").readText())
			assertEquals("everything", work.resolve("todo.txt").readText())
		}
	}

	@Test
	fun aPictureOnTheClipboardIsShownAndSavedAsAJpegOfIt() {
		val png =
			java.io
				.ByteArrayOutputStream()
				.also {
					javax.imageio.ImageIO.write(
						java.awt.image.BufferedImage(40, 30, java.awt.image.BufferedImage.TYPE_INT_RGB),
						"png",
						it,
					)
				}.toByteArray()

		picking(
			Choosing.Exploring(),
			clipboard =
				MemoryFileClipboard(
					MemoryClipReader(
						mapOf("image/png" to png),
					),
				),
		) {
			ctrlShift(Key.V)
			waitUntil(timeoutMillis = TIMEOUT) {
				onAllNodes(hasTestTag("paste-picture")).fetchSemanticsNodes().isNotEmpty()
			}
			// Nothing of it see-through: a JPEG, made from the PNG that is offered, unless PNG is chosen.
			field("paste-name").assertTextEquals("Pasted image.jpg")
			press(Key.Enter)
			waitUntil(timeoutMillis = TIMEOUT) { work.resolve("Pasted image.jpg").exists() }

			val saved = javax.imageio.ImageIO.read(work.resolve("Pasted image.jpg").toFile())

			assertEquals(40 to 30, saved.width to saved.height)
		}
	}

	/** A picture of the window kept where `-Pbrowser.screenshots` says, as [name]. */
	private fun ComposeUiTest.kept(name: String) {
		System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
			shot(Path.of(dir).resolve("$name.png"))
		}
	}

	private fun ComposeUiTest.there(tag: String): Boolean =
		onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

	@Test
	fun aWindowWithRoomHasEveryButtonOfItsToolbarAndItsSidebar() {
		picking(Choosing.Exploring(), window = IntSize(1280, 720)) { session ->
			assertTrue(
				there("thumbnails") && there("filters") && there("search") && there("places"),
			)
			assertFalse(there("view-options") || there("search-call"))
			assertFalse(session.state.value.narrow)
			kept("toolbar-roomy")
		}
	}

	@Test
	fun aNarrowerWindowPutsTheButtonsAtTheEndOfItsToolbarUnderOne() {
		picking(Choosing.Exploring(), window = IntSize(820, 600)) { session ->
			assertTrue(there("view-options") && there("search"))
			assertFalse(there("thumbnails") || there("filters"))
			kept("toolbar-compact")

			// What the buttons did, the menu does.
			onNodeWithTag("view-options").performClick()
			waitForIdle()
			kept("toolbar-compact-menu")
			onNodeWithTag("menu:Gallery").performClick()
			waitForIdle()
			assertEquals(Layout.Gallery, session.state.value.layout)
		}
	}

	@Test
	fun aWindowWithRoomHasTheOneButtonWhereThePreferencesAskForIt() {
		val preferences = MemoryPreferences()

		preferences.update { copy(compactActions = true) }
		picking(Choosing.Exploring(), preferences = preferences, window = IntSize(1280, 720)) {
			assertTrue(there("view-options") && there("search") && there("places"))
			assertFalse(there("thumbnails") || there("filters"))
		}
	}

	@Test
	fun aTightWindowPutsItsSearchAwayUntilItIsCalledForAndClosesItsSidebar() {
		picking(Choosing.Exploring(), window = IntSize(440, 600)) { session ->
			// A quarter of the window is less than the sidebar is wide: closed, though nobody closed it.
			waitUntil(timeoutMillis = TIMEOUT) { session.state.value.narrow }
			waitForIdle()
			assertFalse(there("places"))
			assertFalse(session.state.value.sidebarOpened)
			// Back, forward and up are still there: the window is not yet so narrow.
			assertTrue(there("back") && there("forward") && there("up"))
			assertTrue(there("search-call") && there("view-options"))
			assertFalse(there("search"))
			kept("toolbar-tight")

			// Its key calls the field, which has the keyboard, and narrows the folder.
			ctrl(Key.F)
			waitForIdle()
			assertTrue(there("search"))
			focusIsIn("search")
			field("search").performTextInput("*.txt")
			waitForIdle()
			assertEquals(
				listOf("todo.txt"),
				session.state.value.rows.list
					.map { it.name },
			)
			kept("toolbar-tight-typing")

			// Left with something typed, it stays, as wide as what is typed; emptied and left, it is put away.
			press(Key.Escape)
			waitForIdle()
			assertTrue(there("search"))
			assertTrue(
				onNodeWithTag("search").fetchSemanticsNode().boundsInRoot.width <= 150f,
				"no wider than what is typed needs",
			)
			kept("toolbar-tight-typed")
			session.send(BrowserEvent.Searched(""))
			waitForIdle()
			assertFalse(there("search"))

			// Opened by the user, the sidebar is open in this window, and closed by them again.
			onNodeWithTag("toggle-sidebar").performClick()
			waitForIdle()
			assertTrue(there("places"))
			assertTrue(session.state.value.sidebarOpened)
			kept("toolbar-tight-sidebar")
			onNodeWithTag("toggle-sidebar").performClick()
			waitForIdle()
			assertFalse(there("places"))

			// Its button's own menu pins it: open however narrow the window, until it is closed by the button.
			onNodeWithTag("toggle-sidebar").performMouseInput { rightClick() }
			waitForIdle()
			onNodeWithTag("menu:Pin sidebar").performClick()
			waitForIdle()
			assertTrue(session.state.value.sidebarPinned)
			assertTrue(there("places"))
		}
	}

	@Test
	fun theSearchIsNarrowerWithTheWindowSoThatThePathAndItGiveUpRoomTogether() {
		fun widths(window: Int): Pair<Float, Float> {
			var found = 0f to 0f

			picking(Choosing.Exploring(), window = IntSize(window, 600)) {
				found =
					onNodeWithTag("search").fetchSemanticsNode().boundsInRoot.width to
					onNodeWithTag("crumbs").fetchSemanticsNode().boundsInRoot.width
			}

			return found
		}

		val (wideSearch, _) = widths(1280)
		val (search, path) = widths(700)
		val (leastSearch, leastPath) = widths(490)

		// Each narrower than the last, and the path too: neither gives up everything before the other gives any.
		assertEquals(260f, wideSearch)
		assertTrue(
			search < wideSearch && leastSearch < search,
			"$wideSearch, $search, $leastSearch",
		)
		assertTrue(leastPath < path, "$path, $leastPath")
		assertTrue(leastSearch >= 84f && leastPath > leastSearch, "$leastSearch, $leastPath")
	}

	@Test
	fun aWindowNarrowerStillPutsTheWayBackForwardAndUpInItsMenu() {
		picking(Choosing.Exploring(), window = IntSize(340, 600)) { session ->
			assertFalse(there("back") || there("forward") || there("up") || there("search"))
			assertTrue(there("view-options") && there("search-call") && there("crumbs"))
			kept("toolbar-least")

			val from = session.state.value.folder

			onNodeWithTag("view-options").performClick()
			waitForIdle()
			kept("toolbar-least-menu")
			onNodeWithTag("menu:Parent folder").performClick()
			waitForIdle()
			assertEquals(from?.parent, session.state.value.folder)
		}
	}

	@Test
	fun aHeadingDraggedAlongTheOthersIsPutWhereItIsLetGoInThisWindowAlone() {
		val preferences = MemoryPreferences()

		picking(
			Choosing.Exploring(),
			preferences = preferences,
			window = IntSize(1280, 720),
		) { session ->
			fun shown() =
				session.state.value.columns.shown
					.map { it.id }

			assertEquals(
				listOf(ColumnId.Name, ColumnId.Modified, ColumnId.Type, ColumnId.Size),
				shown(),
			)

			val to = onNodeWithTag("column:Date modified").fetchSemanticsNode().boundsInRoot
			val from = onNodeWithTag("column:Size").fetchSemanticsNode().boundsInRoot

			onNodeWithTag("column:Size").performMouseInput {
				moveTo(center)
				press()
				// Across the type's heading to the first half of the date's.
				moveBy(Offset(-40f, 0f))
				moveBy(Offset(to.left + to.width / 4 - from.center.x + 40f, 0f))
			}
			waitForIdle()
			kept("columns-dragging")
			onNodeWithTag("column:Size").performMouseInput { release() }
			waitForIdle()
			assertEquals(
				listOf(ColumnId.Name, ColumnId.Size, ColumnId.Modified, ColumnId.Type),
				shown(),
			)
			// Dragged, and not clicked: the order of the rows is as it was.
			assertEquals(Order.By(Sort.BY_NAME), session.state.value.look.order)
			// The preferences know nothing of it; and what they change later leaves the window's order as it is.
			assertEquals(Listings(), preferences.preferences.value.listings)
			kept("columns-dragged")

			// A heading let go before the name's is first; and the name's is dragged as any other is.
			onNodeWithTag("column:Type").performMouseInput {
				moveTo(center)
				press()
				moveBy(Offset(-40f, 0f))
				moveTo(Offset(-2000f, center.y))
				release()
			}
			waitForIdle()
			assertEquals(
				listOf(ColumnId.Type, ColumnId.Name, ColumnId.Size, ColumnId.Modified),
				shown(),
			)
			onNodeWithTag("column:Name").performMouseInput {
				moveTo(center)
				press()
				moveBy(Offset(40f, 0f))
				moveTo(Offset(4000f, center.y))
				release()
			}
			waitForIdle()
			assertEquals(
				listOf(ColumnId.Type, ColumnId.Size, ColumnId.Modified, ColumnId.Name),
				shown(),
			)

			// A heading clicked still orders the rows by its column.
			onNodeWithTag("column:Size").performClick()
			waitForIdle()
			assertEquals(
				ColumnId.Size,
				session.state.value.look.order.sort
					?.by,
			)
		}
	}

	@Test
	fun theEdgeOfAHeadingDraggedMakesItsColumnWiderAndPressedTwiceGivesItBack() {
		picking(Choosing.Exploring(), window = IntSize(1280, 720)) { session ->
			fun wide(label: String) =
				onNodeWithTag("column:$label").fetchSemanticsNode().boundsInRoot.width

			val was = wide("Type")
			val name = wide("Name")

			onNodeWithTag("column-edge:Type").performMouseInput {
				moveTo(center)
				press()
				moveBy(Offset(30f, 0f))
				moveBy(Offset(30f, 0f))
				release()
			}
			waitForIdle()
			assertEquals(was + 60f, wide("Type"), 2f)
			assertTrue(
				wide("Name") < name,
				"the room came from the columns that share what is left",
			)
			assertTrue(ColumnId.Type in session.state.value.columnWidths)
			kept("columns-resized")

			// Dragged narrower than can be read, it is still there to drag wider again.
			onNodeWithTag("column-edge:Type").performMouseInput {
				moveTo(center)
				press()
				moveBy(Offset(-200f, 0f))
				moveBy(Offset(-800f, 0f))
				release()
			}
			waitForIdle()
			assertTrue(wide("Type") in 20f..was)

			onNodeWithTag("column-edge:Type").performMouseInput { doubleClick() }
			waitForIdle()
			assertEquals(was, wide("Type"), 1f)
			assertTrue(
				session.state.value.columnWidths
					.isEmpty(),
			)
		}
	}
}
