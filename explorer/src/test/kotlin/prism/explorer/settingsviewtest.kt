package prism.explorer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import prime.keys.Chord
import prime.keys.Finding
import prime.keys.Hearing
import prime.keys.Trigger
import prime.ui.Palette
import prime.ui.PaletteColour
import prime.ui.PrimeTheme
import prime.ui.ScrollSpeed
import prime.ui.renderedPng
import prime.ui.with
import prime.window.ScrollDirection
import prism.browser.Action
import prism.browser.Thing
import prism.browser.World
import prism.browser.renderedPng
import prism.desktop.TerminalCommand
import prism.desktop.TerminalOption
import prism.desktop.TerminalOptions
import prism.preferences.Align
import prism.preferences.AppKey
import prism.preferences.Builtin
import prism.preferences.ClipMarks
import prism.preferences.ColumnId
import prism.preferences.EditorSpec
import prism.preferences.JumpPause
import prism.preferences.Layout
import prism.preferences.ListingKind
import prism.preferences.NamedTheme
import prism.preferences.OpenSpec
import prism.preferences.PickerKind
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Role
import prism.preferences.ShownIn
import prism.preferences.SidebarCollapse
import prism.preferences.Spot
import prism.preferences.ThemeName

/**
 * The bindings window as a player rebinds a game's keys: a binding clicked waits, and the next chord pressed, a key with
 * its modifiers or a mouse button, is it; Escape stops waiting; and Save is there only once something is changed.
 */
@OptIn(ExperimentalTestApi::class)
class SettingsViewTest {
	private fun chord(text: String) = Chord.parse(text) ?: error(text)

	@Test
	fun aBindingClickedTakesTheNextChordPressed() =
		runComposeUiTest {
			var settings by mutableStateOf(
				Settings(Preferences.DEFAULT, page = Page.Bindings),
			)

			setContent {
				PrimeTheme {
					SettingsView(
						settings,
						{ settings = it },
						onApply = {},
						onClose = {},
					)
				}
			}
			onNodeWithText("Apply").assertIsNotEnabled()

			// Back: its first chord clicked, then Escape, which changes nothing.
			onNodeWithTag("chord:Alt+Left").performClick()
			onNode(isFocused()).performKeyInput { pressKey(Key.Escape) }
			waitForIdle()

			assertEquals(Action.Back.defaults, settings.rebinding.bindings.of(Action.Back))

			// Back given another chord, from the mouse's middle button.
			onAllNodesWithTag("chord:+")[0].performClick()
			waitForIdle()
			onNodeWithTag("page:Display").performMouseInput {
				press(MouseButton.Tertiary)
				release(MouseButton.Tertiary)
			}
			waitForIdle()

			assertEquals(
				Action.Back.defaults + chord("Mouse Middle"),
				settings.rebinding.bindings.of(Action.Back),
			)

			// And a chord removed by its ×.
			onNodeWithTag("remove:Alt+Left").performClick()
			waitForIdle()

			assertEquals(
				listOf(chord("Mouse Back"), chord("Mouse Middle")),
				settings.rebinding.bindings.of(Action.Back),
			)
			onNodeWithText("Apply").assertIsEnabled()

			// Refreshing, found by its name (the list holds more than is in sight): its first chord clicked, waiting,
			// then Ctrl+K.
			onNode(
				hasSetTextAction() and
					(hasTestTag("bindings-filter") or hasAnyAncestor(hasTestTag("bindings-filter"))),
			).performTextReplacement("Refresh")
			waitForIdle()
			onNodeWithTag("chord:F5").performClick()
			onNodeWithTag("chord:awaited").assertExists()
			onNode(isFocused()).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.K) } }
			waitForIdle()

			assertEquals(
				listOf(chord("Ctrl+K"), chord("Ctrl+R")),
				settings.rebinding.bindings.of(Action.Refresh),
			)
			onNodeWithTag("chord:Ctrl+K").assertExists()
			assertEquals(
				mapOf(
					"Back" to listOf("Mouse Back", "Mouse Middle"),
					"Refresh" to listOf("Ctrl+K", "Ctrl+R"),
				),
				settings.over(Preferences.DEFAULT).bindings,
			)
		}

	@Test
	fun theBindingsAreFoundByTheirWordsOrByAKeyPressed_AndTheListsBarShowsItScrolls() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Bindings))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}
			onNodeWithTag("bindings-scrollbar").assertExists()

			// Ctrl+F, from wherever the keyboard is, goes to the filter; words typed there leave the rest out.
			onNode(isFocused()).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.F) } }
			waitForIdle()
			onNode(
				isFocused() and
					(hasTestTag("bindings-filter") or hasAnyAncestor(hasTestTag("bindings-filter"))),
			).assertExists()
			onNode(isFocused()).performTextReplacement("terminal")
			waitForIdle()
			onNodeWithText(Action.OpenTerminal.label).assertExists()
			onNodeWithText(Action.Back.label).assertDoesNotExist()

			// The window that finds a shortcut takes a key pressed while it is open, shows what it does, and binds nothing.
			onNodeWithTag("find-by-key").performClick()
			waitForIdle()
			onNodeWithTag("find-shortcut").assertExists()
			onNodeWithTag("shortcut-field").performKeyInput {
				withKeyDown(Key.CtrlLeft) { pressKey(Key.H) }
			}
			waitForIdle()

			assertEquals(Hearing.Seeking(chord("Ctrl+H")), settings.rebinding.hearing)
			assertEquals(Finding.Shortcut(chord("Ctrl+H")), settings.rebinding.finding)
			onNodeWithText(Action.ToggleHidden.label).assertExists()
			onNodeWithText(Action.OpenTerminal.label).assertDoesNotExist()
			assertEquals(Preferences.DEFAULT.bindings, settings.over(Preferences.DEFAULT).bindings)

			// Closed, it takes no more keys; what it found is still what is shown, until the button opens it afresh.
			onNodeWithTag("shortcut-field").performKeyInput { pressKey(Key.Escape) }
			waitForIdle()
			onNodeWithTag("find-shortcut").assertDoesNotExist()
			assertEquals(
				Hearing.Idle(Finding.Shortcut(chord("Ctrl+H"))),
				settings.rebinding.hearing,
			)
			assertEquals(false, settings.rebinding.listening)
			onNodeWithTag("find-by-key").performClick()
			waitForIdle()
			onNodeWithText(Action.Back.label).assertExists()
		}

	@Test
	fun aListingIsFoundByName_AGallerysFiltersApartFromAListsAndAPickersFromTheExplorers() =
		runComposeUiTest {
			val zip = ListingKind.Place("archive.zip")
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Layout))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}

			// Every kind of listing is listed down the side; what is typed over them narrows them to those it names.
			onNodeWithTag("listing:Folders").assertExists()
			onNode(
				hasSetTextAction() and hasAnyAncestor(hasTestTag("listing-filter")),
			).performTextReplacement("zip")
			waitForIdle()
			onNodeWithTag("listing:Folders").assertDoesNotExist()
			onNodeWithTag("listing:Archive (zip)").performClick()
			waitForIdle()
			assertEquals(zip, settings.looking.kind)

			// A gallery's hidden files left out, and a list's still shown: the filters are wheeled to, under the columns.
			onNodeWithTag("Window:Explorer").performMouseInput {
				moveTo(center)
				scroll(40f)
			}
			waitForIdle()
			onNodeWithTag("View:Gallery").performClick()
			waitForIdle()
			onNodeWithTag("hidden-files").performClick()
			waitForIdle()
			assertFalse(
				settings.edited.listings
					.filters(Role.Explorer, zip, Layout.Gallery)
					.hidden.files,
			)
			assertTrue(
				settings.edited.listings
					.filters(Role.Explorer, zip, Layout.List)
					.hidden.files,
			)

			// A column aligned, from its row, wheeled back to.
			onNodeWithTag("hidden-files").performMouseInput {
				moveTo(center)
				scroll(-40f)
			}
			waitForIdle()
			onNodeWithTag("align:Size:Center").performClick()
			waitForIdle()
			assertEquals(
				Align.Center,
				settings.edited.listings
					.look(Role.Explorer, zip)
					.columns(zip)
					.settings
					.single { it.id == ColumnId.Size }
					.aligned,
			)

			// A picker's are the explorer's, until it is given its own.
			onNodeWithTag("Window:File picker").performClick()
			waitForIdle()
			assertFalse(settings.edited.listings.ownLook(Role.Picker, zip))
			onNodeWithTag("own").performClick()
			waitForIdle()
			assertTrue(settings.edited.listings.ownLook(Role.Picker, zip))
			onNodeWithText("Apply").assertIsEnabled()
		}

	@Test
	fun theInputPageReversesTheWheel_AndSlidesItsSpeedByThePointerAndTheKeys() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Bindings))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}

			// Scrolling is no longer the key bindings' to set.
			onNodeWithTag("scroll-reversed").assertDoesNotExist()
			settings = settings.copy(page = Page.Input)
			waitForIdle()

			// The wheel's way, turned round.
			onNodeWithTag("scroll-reversed").performClick()
			waitForIdle()
			assertEquals(ScrollDirection.Reversed, settings.edited.scrolling)

			// As fast as it usually is, until the track is pressed at its far end: as fast as it goes.
			onNodeWithTag("scroll-speed-shown").assertTextEquals("100 %")
			onNodeWithTag("scroll-speed").performMouseInput { click(centerRight) }
			waitForIdle()
			assertEquals(ScrollSpeed.ALL.last(), settings.edited.scrollSpeed)
			onNodeWithTag("scroll-speed-shown").assertTextEquals("300 %")

			// A step back by the keys, then to the slowest.
			onNodeWithTag("scroll-speed").requestFocus()
			onNodeWithTag("scroll-speed").performKeyInput { pressKey(Key.DirectionLeft) }
			waitForIdle()
			onNodeWithTag("scroll-speed-shown").assertTextEquals("275 %")
			onNodeWithTag("scroll-speed").performKeyInput { pressKey(Key.MoveHome) }
			waitForIdle()
			assertEquals(ScrollSpeed.ALL.first(), settings.edited.scrollSpeed)

			onNodeWithText("Apply").assertIsEnabled()
			assertEquals(ScrollSpeed.ALL.first(), settings.over(Preferences.DEFAULT).scrollSpeed)
		}

	@Test
	fun theDisplayPageSlidesHowLongTypingToANameLasts() =
		// Tall enough that the slider is in the window, to be pressed.
		runDesktopComposeUiTest(1024, 2400) {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Display))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}

			// A second and a half, until the track is pressed at its far end: as long as it goes.
			onNodeWithTag("jump-pause-shown").assertTextEquals("1.5 s")
			onNodeWithTag("jump-pause").performMouseInput { click(centerRight) }
			waitForIdle()
			assertEquals(JumpPause.ALL.last(), settings.edited.jumpPause)
			onNodeWithTag("jump-pause-shown").assertTextEquals("4 s")

			// A step back by the keys.
			onNodeWithTag("jump-pause").requestFocus()
			onNodeWithTag("jump-pause").performKeyInput { pressKey(Key.DirectionLeft) }
			waitForIdle()
			onNodeWithTag("jump-pause-shown").assertTextEquals("3.75 s")

			onNodeWithText("Apply").assertIsEnabled()
			assertEquals(3.75f, settings.over(Preferences.DEFAULT).jumpPause.seconds)
		}

	@Test
	fun theDisplayPageSaysHowFilesOnTheClipboardAreMarked_EveryMarkOnAtFirst() =
		// Tall enough that the page's every section is in the window, to be pressed.
		runDesktopComposeUiTest(1024, 2400) {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Display))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}

			// A file cut fades, as other file managers have it, and one cut or copied has an icon on it.
			assertEquals(
				ClipMarks(cutFades = true, cutIcon = true, copyIcon = true),
				settings.edited.clipMarks,
			)

			listOf("cut-fades", "cut-icon", "copy-icon").forEach {
				onNodeWithTag(it).performClick()
				waitForIdle()
			}
			assertEquals(
				ClipMarks(cutFades = false, cutIcon = false, copyIcon = false),
				settings.edited.clipMarks,
			)
			assertEquals(settings.edited.clipMarks, settings.over(Preferences.DEFAULT).clipMarks)
		}

	@Test
	fun aTerminalIsFoundByTypingItsName_OneNotInstalledSaidSo_AndCustomShowsItsLines() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Programs))

			val terminals =
				TerminalOptions(
					"Ghostty",
					listOf(
						TerminalOption("Ghostty", "ghostty", installed = true),
						TerminalOption("foot", "foot", installed = true),
						TerminalOption("kitty", "kitty", installed = false),
					).toPersistentList(),
				)

			setContent {
				PrimeTheme {
					SettingsView(settings, {
						settings = it
					}, onApply = {}, onClose = {}, terminals = terminals)
				}
			}

			// The box shows what is chosen; clicked, every terminal, those not installed among them.
			onNodeWithText("Automatic: Ghostty").assertExists()
			onNodeWithTag("terminal").performClick()
			waitForIdle()
			onNodeWithTag("option:foot").assertExists()
			onNodeWithTag("option:kitty").assertExists()
			onNodeWithTag("option:Custom").assertExists()

			// Typed into, only those whose names have what is typed; Enter chooses the first.
			onNode(
				hasSetTextAction() and hasAnyAncestor(hasTestTag("terminal")),
			).performTextReplacement("kit")
			waitForIdle()
			onNodeWithTag("option:foot").assertDoesNotExist()
			onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("terminal"))).performKeyInput {
				pressKey(Key.Enter)
			}
			waitForIdle()
			assertEquals(TerminalPick.Named("kitty"), settings.terminal.pick)
			// Not installed: said under the box.
			onNodeWithTag("terminal-missing").assertExists()
			onNodeWithTag("terminal-open").assertDoesNotExist()

			// Custom: its lines are shown, and what they would run.
			onNodeWithTag("terminal").performClick()
			waitForIdle()
			onNodeWithTag("option:Custom").performClick()
			waitForIdle()
			assertEquals(TerminalPick.Custom, settings.terminal.pick)
			onNodeWithTag("terminal-missing").assertDoesNotExist()
			onNodeWithTag("terminal-open").assertExists()
			onNodeWithText("Preview").assertExists()
		}

	@Test
	fun theEditorIsChosenOnItsOwnTab_AndWhatItWouldRunIsShownTheTerminalsWordsWithIt() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Programs))
			val home = Path.of("/home/avery")

			val world =
				object : World {
					override val home = home

					override fun lineage(thing: Thing) = emptyList<String>()

					override fun installed(program: String) = program in setOf("nano", "hx", "code")

					override fun exists(path: Path) = false
				}

			setContent {
				PrimeTheme {
					SettingsView(
						settings,
						{ settings = it },
						onApply = {},
						onClose = {},
						world = world,
						environment = { null },
						terminalPreview = { _, command ->
							TerminalCommand.Ready(
								(listOf("ghostty", "-e") + command.orEmpty()).toPersistentList(),
							)
						},
					)
				}
			}

			onNodeWithText("Editor").performClick()
			waitForIdle()
			assertEquals(ProgramTab.Editor, settings.programs)

			// With nothing chosen and nothing in the environment, the file's application; and, for a file with none,
			// the first installed: nano, in the terminal.
			onNodeWithText("Automatic: Default application").assertExists()
			onNodeWithTag("text-editor-application").assertExists()
			onNodeWithText("A file with no default application").assertExists()
			onNodeWithText("ghostty -e nano +12 /home/avery/notes.txt").assertExists()

			// The box lists the one found, those installed and Custom; and, apart and further down, those that are not.
			onNodeWithTag("text-editor").performClick()
			waitForIdle()
			onNodeWithTag("option:Helix (hx)").assertExists()
			onNodeWithTag("option:Custom").assertExists()
			onNodeWithTag("option:Visual Studio Code (code)").performClick()
			waitForIdle()
			assertEquals(EditorSpec.Named("code"), settings.over(Preferences.DEFAULT).editor)
			// One with a window of its own is run as it is, and told the column.
			onNodeWithText("code --goto /home/avery/notes.txt:12:5").assertExists()
			onNodeWithTag("text-editor-missing").assertDoesNotExist()

			// Custom: nothing typed is nothing chosen; what is typed is what is run, in the terminal where it says.
			onNodeWithTag("text-editor").performClick()
			waitForIdle()
			onNodeWithTag("option:Custom").performClick()
			waitForIdle()
			onNodeWithTag("text-editor-unset").assertExists()
			assertEquals(EditorSpec.Found, settings.over(Preferences.DEFAULT).editor)
			onNode(
				hasSetTextAction() and hasAnyAncestor(hasTestTag("text-editor-command")),
			).performTextReplacement("hx {path}:{line}:{column}")
			onNodeWithTag("text-editor-terminal").performClick()
			waitForIdle()
			assertEquals(
				EditorSpec.Custom(
					OpenSpec(listOf("hx", "{path}:{line}:{column}").toPersistentList(), terminal = true),
				),
				settings.over(Preferences.DEFAULT).editor,
			)
			onNodeWithText("ghostty -e hx /home/avery/notes.txt:12:5").assertExists()
			// One that names no file is said to be wrong.
			onNode(
				hasSetTextAction() and hasAnyAncestor(hasTestTag("text-editor-command")),
			).performTextReplacement("hx")
			waitForIdle()
			onNodeWithTag("text-editor-wrong").assertExists()
		}

	/** Quick access with a pin for every picker bound to F8, a program's, and a save picker's bound to Ctrl+1. */
	private val keyedQuick: QuickAccess =
		QuickAccess.DEFAULT
			.pinning(Spot.Folder(Path.of("/home/avery/Downloads")), Reach.Pickers)
			.pinning(
				Spot.Folder(Path.of("/home/avery/Art")),
				Reach.Program(AppKey.of("org.gimp.GIMP")!!),
			).pinning(Spot.Folder(Path.of("/home/avery/Exports")), Reach.Picker(PickerKind.Save))
			.let {
				it.keying(
					it.pins.indexOfFirst { pin ->
						pin.reach == Reach.Pickers
					},
					listOf("F8"),
				)
			}.let {
				it.keying(
					it.pins.indexOfFirst { pin ->
						pin.reach ==
							Reach.Picker(PickerKind.Save)
					},
					listOf("Ctrl+1"),
				)
			}

	@OptIn(ExperimentalTestApi::class)
	@Test
	fun theSidebarsPlacesAreBoundOnTheirOwnTab_InTheWindowThatSaysWhatElseHasTheKey() =
		runComposeUiTest {
			val base = Preferences.DEFAULT.arranging(keyedQuick)

			var settings by mutableStateOf(
				Settings(base, page = Page.Bindings, keys = KeyTab.Sidebar),
			)

			setContent {
				PrimeTheme {
					SettingsView(
						settings,
						{ settings = it },
						onApply = {},
						onClose = {},
						program = { if (it.id == "org.gimp.GIMP") "GIMP" else it.id },
					)
				}
			}
			// The explorer's group first, then the pickers', each program's, and each kind's.
			onNodeWithTag("place-group:Explorer quick access").assertExists()

			// The home folder's +: the window that binds a key to it, which says Ctrl+H would be taken from the action
			// that has it, every window's as the pin is.
			onNodeWithTag("place-chord:Home:+").performClick()
			waitForIdle()
			onNodeWithTag("bind").assertExists()
			onNodeWithTag("bind-field").performKeyInput {
				withKeyDown(Key.CtrlLeft) { pressKey(Key.H) }
			}
			waitForIdle()
			onNodeWithTag("bind-clash:Replaces", useUnmergedTree = true).assertExists()
			onNodeWithTag("bind-apply").performClick()
			waitForIdle()
			onNodeWithTag("bind").assertDoesNotExist()
			assertEquals(
				listOf("Ctrl+H"),
				settings.quick.pins
					.single {
						it.spot ==
							Spot.Own(Builtin.Home)
					}.keys,
			)
			assertEquals(emptyList<Chord>(), settings.rebinding.bindings.of(Action.ToggleHidden))

			// Applied, both are written.
			val written = settings.over(base)

			assertEquals(
				listOf("Ctrl+H"),
				written.quickAccess!!
					.pins
					.single {
						it.spot ==
							Spot.Own(Builtin.Home)
					}.keys,
			)
			assertEquals(emptyList<String>(), written.bindings["ToggleHidden"])
		}

	@Test
	fun theDisplayPageSaysWhenTheSidebarClosesOnItsOwn_AndKeepsTheToolbarsButtonsUnderOne() =
		runDesktopComposeUiTest(1024, 2400) {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Display))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}

			// A quarter of the window at first, stepped five hundredths at a time.
			assertEquals(SidebarCollapse.Share(25), settings.edited.sidebarCollapse)
			onNodeWithTag("sidebar-collapse-at:larger").performClick()
			waitForIdle()
			assertEquals(SidebarCollapse.Share(30), settings.edited.sidebarCollapse)

			// By the window's width in pixels instead, typed; or never.
			onNodeWithText("Pixels").performClick()
			waitForIdle()
			assertEquals(SidebarCollapse.Narrower(720), settings.edited.sidebarCollapse)
			onNodeWithTag("sidebar-collapse-at:typed").performTextReplacement("650")
			onNodeWithTag("sidebar-collapse-at:typed").performKeyInput { pressKey(Key.Enter) }
			waitForIdle()
			assertEquals(SidebarCollapse.Narrower(650), settings.edited.sidebarCollapse)
			onNodeWithText("Off").performClick()
			waitForIdle()
			assertEquals(SidebarCollapse.Never, settings.edited.sidebarCollapse)

			// Whether windows start with their sidebar: the explorer's and the pickers' each their own.
			assertEquals(ShownIn.EVERYWHERE, settings.edited.sidebarShown)
			onNodeWithTag("sidebar-shown:Picker").performClick()
			waitForIdle()
			assertEquals(
				ShownIn(explorer = true, picker = false),
				settings.over(Preferences.DEFAULT).sidebarShown,
			)

			assertFalse(settings.edited.compactActions)
			onNodeWithTag("compact-actions").performClick()
			waitForIdle()
			assertTrue(settings.over(Preferences.DEFAULT).compactActions)
			assertEquals(SidebarCollapse.Never, settings.over(Preferences.DEFAULT).sidebarCollapse)
		}

	@Test
	fun aThemeIsACopyOfAnother_ItsColoursPickedAndTriedInEveryWindow_AndCancelLeavesOneAsItWas() =
		runDesktopComposeUiTest(1100, 3200) {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Themes))

			setContent {
				PrimeTheme {
					SettingsView(settings, { settings = it }, onApply = {}, onClose = {})
				}
			}

			fun hex(text: String) {
				onNode(
					hasSetTextAction() and (hasTestTag("hex") or hasAnyAncestor(hasTestTag("hex"))),
					useUnmergedTree = true,
				).performTextReplacement(text)
				waitForIdle()
			}

			// Prism's own cannot be changed: nothing of the light theme is picked.
			onNodeWithTag("pick:Accent").assertIsNotEnabled()
			onNodeWithTag("theme-delete").assertIsNotEnabled()
			onNodeWithText("Apply").assertIsNotEnabled()

			// A new theme is a copy of the one shown, and is the one then shown.
			onNodeWithTag("theme-new").performClick()
			waitForIdle()
			assertEquals(
				listOf(NamedTheme(ThemeName("Light copy"), Palette.Light)),
				settings.theming.made,
			)
			assertEquals(ThemeName("Light copy"), settings.theming.shown)
			onNodeWithText("Apply").assertIsEnabled()

			// A colour picked is tried, and is not the theme's; cancelled, it is as it was.
			onNodeWithTag("pick:Accent").assertIsEnabled().performClick()
			waitForIdle()
			hex("#aa5500")
			assertEquals(Color(0xFFAA5500), settings.theming.tried?.accent)
			assertEquals(Palette.Light.accent, settings.theming.theme.palette.accent)
			onNodeWithTag("colour-cancel").performClick()
			waitForIdle()
			assertEquals(null, settings.theming.tried)
			assertEquals(Palette.Light, settings.theming.theme.palette)

			// Accepted, it is the theme's, and nothing is tried any more.
			onNodeWithTag("pick:Accent").performClick()
			waitForIdle()
			hex("#aa5500")
			onNodeWithTag("colour-ok").performClick()
			waitForIdle()
			assertEquals(null, settings.theming.tried)
			assertEquals(
				Palette.Light.with(PaletteColour.Accent, Color(0xFFAA5500)),
				settings.theming.theme.palette,
			)
		}

	@Test
	fun aThemeRenamedIsStillTheOneChosen_AndOneDeletedGivesWayToPrismsOwn() {
		val made = Settings(Preferences.DEFAULT).let { it.copy(theming = it.theming.copied()) }
		val chosen = made.edit { copy(themes = themes.copy(dark = ThemeName("Light copy"))) }

		// A name no theme can have is kept as typed, and the theme is called what it was.
		val mistyped = chosen.themeNamed("Dark")

		assertEquals(ThemeName("Light copy"), mistyped.theming.shown)
		assertEquals("Dark", mistyped.theming.naming)
		assertTrue(mistyped.theming.unfit != null)

		val renamed = mistyped.themeNamed("Dusk")

		assertEquals(listOf(ThemeName("Dusk")), renamed.theming.made.map { it.name })
		assertEquals(ThemeName("Dusk"), renamed.edited.themes.dark)
		assertEquals(null, renamed.theming.naming)
		assertTrue(renamed.changed)

		val removed = renamed.themeRemoved()

		assertEquals(emptyList<NamedTheme>(), removed.theming.made)
		assertEquals(ThemeName.DARK, removed.edited.themes.dark)
		assertFalse(removed.changed)
		// Prism's own are never removed, nor renamed.
		assertEquals(removed, removed.themeRemoved())
		assertEquals(removed, removed.themeNamed("Mine"))
	}

	@Test
	fun closingWithSomethingChangedAndNotAppliedAsksFirst() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Display))
			var closed by mutableStateOf(0)
			var asked by mutableStateOf(0)

			setContent {
				PrimeTheme {
					SettingsView(settings, {
						settings = it
					}, onApply = {}, onClose = { closed++ }, closeAsked = asked)
				}
			}

			// Nothing changed, the window's own button closes it at once, as Close does.
			asked++
			waitForIdle()
			assertEquals(1, closed)
			onNodeWithText("Close").performClick()
			waitForIdle()
			assertEquals(2, closed)

			// Something changed, either asks; Cancel stays, with what was changed.
			settings = settings.edit { copy(compactActions = true) }
			waitForIdle()
			onNodeWithText("Close").performClick()
			waitForIdle()
			onNodeWithText("Exit without saving preferences?").assertExists()
			assertEquals(2, closed)
			onNodeWithTag("leaving-cancel").performClick()
			waitForIdle()
			onNodeWithText("Exit without saving preferences?").assertDoesNotExist()
			assertTrue(settings.changed)

			// Exit leaves.
			asked++
			waitForIdle()
			onNodeWithTag("leaving-exit").performClick()
			waitForIdle()
			assertEquals(3, closed)
		}

	/** The Themes page, a colour of a theme being picked over it, drawn headless: with `-Pexplorer.screenshots=DIR`, kept. */
	@Test
	fun theThemesPageDraws() {
		val made =
			Settings(Preferences.DEFAULT, page = Page.Themes).let {
				it.copy(theming = it.theming.copied())
			}

		val shown =
			listOf(
				"themes" to made,
				"themes-picking" to made.copy(theming = made.theming.picking(PaletteColour.Accent)),
			)

		for ((name, settings) in shown) {
			val png =
				renderedPng(1100, 760, Palette.Dark, scale = 2f) {
					SettingsView(settings, {}, onApply = {}, onClose = {})
				}

			assertTrue(png.size > 10_000)
			System.getProperty("explorer.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
				Path
					.of(dir)
					.also { it.createDirectories() }
					.resolve("$name.png")
					.writeBytes(png)
			}
		}
	}

	/** The bindings page's tab of the sidebar's places, drawn headless, in both palettes: with `-Pexplorer.screenshots=DIR`, kept. */
	@Test
	fun theSidebarsPlacesTabDraws() {
		val settings =
			Settings(
				Preferences.DEFAULT.arranging(keyedQuick),
				page = Page.Bindings,
				keys = KeyTab.Sidebar,
			)

		for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
			val png =
				renderedPng(1100, 760, palette, scale = 2f) {
					SettingsView(
						settings,
						{},
						onApply = {},
						onClose = {},
						program = { if (it.id == "org.gimp.GIMP") "GIMP" else it.id },
					)
				}

			assertTrue(png.size > 10_000)
			System.getProperty("explorer.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
				Path
					.of(dir)
					.also {
						it.createDirectories()
					}.resolve("bindings-sidebar-$tone.png")
					.writeBytes(png)
			}
		}
	}

	/** The programs page's editor tab, drawn headless, in both palettes: with `-Pexplorer.screenshots=DIR`, kept. */
	@Test
	fun theEditorsTabDraws() {
		val settings =
			Settings(Preferences.DEFAULT, page = Page.Programs, programs = ProgramTab.Editor)

		val world =
			object : World {
				override val home = Path.of("/home/avery")

				override fun lineage(thing: Thing) = emptyList<String>()

				override fun installed(program: String) = program in setOf("nano", "hx", "code")

				override fun exists(path: Path) = false
			}

		for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
			val png =
				renderedPng(1100, 760, palette, scale = 2f) {
					SettingsView(
						settings,
						{},
						onApply = {},
						onClose = {},
						world = world,
						environment = { null },
						terminalPreview = { _, command ->
							TerminalCommand.Ready(
								(listOf("ghostty", "-e") + command.orEmpty()).toPersistentList(),
							)
						},
					)
				}

			assertTrue(png.size > 10_000)
			System.getProperty("explorer.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
				Path
					.of(dir)
					.also {
						it.createDirectories()
					}.resolve("programs-editor-$tone.png")
					.writeBytes(png)
			}
		}
	}
}
