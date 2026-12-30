package prism.explorer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.Finding
import prime.keys.Rebinding
import prime.keys.Slot
import prime.ui.Palette
import prime.ui.PrimeTheme
import prime.ui.renderedPng
import prism.browser.Action
import prism.browser.DEFAULT_BINDINGS
import prism.browser.KeyGroups
import prism.browser.PICKER_KEYS
import prism.browser.browserBindings
import prism.browser.keyed
import prism.browser.keys
import prism.browser.renderedPng
import prism.desktop.Application
import prism.launcher.LauncherAction
import prism.launcher.launcherBindings
import prism.preferences.LauncherPreferences
import prism.preferences.LauncherRows
import prism.preferences.LauncherWidth
import prism.preferences.Preferences
import prism.preferences.Role
import prism.preferences.plus

/**
 * Keys, in the groups they belong to; a picker's own, apart from an explorer's once pickers are given theirs; and the
 * launcher's, rebound on the same page in the launcher's own window of settings, which is made as the preferences' is.
 */
@OptIn(ExperimentalTestApi::class)
class KeysTest {
	/** The place of the first of [action]'s chords as they come. */
	private fun first(action: Bindable) = Slot.Bound(action, action.defaults.first())

	private fun chord(text: String) = Chord.parse(text) ?: error(text)

	private fun application(id: String, name: String) =
		Application(
			"$id.desktop",
			name,
			persistentSetOf(),
			listOf(id).toPersistentList(),
			inTerminal = false,
		)

	private val applications =
		listOf(
			application("firefox", "Firefox"),
			application("foot", "Foot"),
			application("gimp", "GIMP"),
		)

	@Test
	fun actionsAreListedInTheirGroupsEachGroupTogether() {
		val groups = Action.entries.map { it.group }

		// A group's actions follow one another: no group is listed twice.
		assertEquals(
			groups.distinct(),
			groups.zipWithNext().filter { (a, b) -> a != b }.map { it.second }.let {
				listOf(groups.first()) +
					it
			},
		)
		assertEquals(
			listOf(
				KeyGroups.Places,
				KeyGroups.Finding,
				KeyGroups.View,
				KeyGroups.Sidebar,
				KeyGroups.Cursor,
				KeyGroups.Choosing,
				KeyGroups.Files,
				KeyGroups.History,
				KeyGroups.Windows,
			),
			groups.distinct(),
		)
		// Where an action acts is said beside it, where that is not everywhere.
		assertNull(Action.Back.where)
		assertEquals("in the file list", Action.Rename.where)
		// What is found by a group's name is that group's.
		assertTrue(Finding.Words("history").shows(Action.Redo, Action.Redo.defaults))
		assertFalse(Finding.Words("history").shows(Action.Back, Action.Back.defaults))
	}

	@Test
	fun aPickersKeysAreAnExplorersButForWhatIsSetForPickers() {
		fun written(vararg keys: Pair<String, String>) =
			keys
				.associate { (action, chord) ->
					action to persistentListOf(chord)
				}.toPersistentMap()

		val shared = Preferences(bindings = written("Back" to "Ctrl+B"))

		// Nothing set for pickers: what a picker does has an explorer's keys, and what it does not do has none.
		val inherited = browserBindings(shared, PICKER_KEYS)

		assertEquals(listOf(chord("Ctrl+B")), inherited.of(Action.Back))
		assertEquals(Action.PICKING, inherited.actions)
		assertFalse(Action.NewWindow in inherited.actions)

		// Set for pickers, an action has those keys in a picker alone; the rest are still an explorer's.
		val own = shared.copy(pickerKeys = written("Up" to "Ctrl+U"))

		assertEquals(listOf(chord("Ctrl+U")), browserBindings(own, PICKER_KEYS).of(Action.Up))
		assertEquals(listOf(chord("Ctrl+B")), browserBindings(own, PICKER_KEYS).of(Action.Back))
		assertEquals(Action.Up.defaults, browserBindings(own).of(Action.Up))

		// As pickers' keys were once written, a whole set apart, where Back was as it came: read as what is set for
		// pickers, each action that was not as an explorer's; and written so from then on, with nothing bound otherwise.
		val once = shared.copy(pickerBindings = written("Up" to "Ctrl+U"))
		val read = browserBindings(once, PICKER_KEYS)

		assertEquals(Action.Back.defaults, read.of(Action.Back))
		assertEquals(listOf(chord("Ctrl+U")), read.of(Action.Up))
		assertEquals(setOf("Back", "Up"), once.keys.of(PICKER_KEYS).keys)

		val kept = once.keyed(once.keys)

		assertNull(kept.pickerBindings)
		assertEquals(once.bindings, kept.bindings)
		assertEquals(read, browserBindings(kept, PICKER_KEYS))
		assertEquals(browserBindings(once), browserBindings(kept))

		// In the window: the pickers' tab shows what a picker inherits, and a key given there is set for pickers.
		val settings = Settings(shared, keys = KeyTab.Picker)

		assertEquals(listOf(chord("Ctrl+B")), settings.rebound!!.bindings.of(Action.Back))
		assertFalse(settings.rebound!!.changed(Action.Back))
		assertFalse(settings.changed)

		val rebound =
			settings.rebound(
				settings.rebound!!
					.awaiting(Slot.Bound(Action.Back, chord("Ctrl+B")))
					.pressed(chord("Ctrl+J")),
			)

		assertEquals(written("Back" to "Ctrl+J"), rebound.written.pickerKeys)
		assertEquals(written("Back" to "Ctrl+B"), rebound.written.bindings)
		assertTrue(rebound.rebound!!.changed(Action.Back))

		// The explorer's tab rebinds the explorer's: what is set for pickers stays, and the rest of a picker's follow.
		val explorer = rebound.showing(KeyTab.Explorer)

		assertEquals(listOf(chord("Ctrl+B")), explorer.rebound!!.bindings.of(Action.Back))

		val followed =
			explorer.rebound(
				explorer.rebinding
					.awaiting(Slot.Bound(Action.Up, Action.Up.defaults.first()))
					.pressed(chord("Ctrl+K")),
			)

		assertTrue(chord("Ctrl+K") in followed.reboundIn(PICKER_KEYS).bindings.of(Action.Up))
		assertEquals(
			listOf(chord("Ctrl+J")),
			followed.reboundIn(PICKER_KEYS).bindings.of(Action.Back),
		)
		assertEquals(written("Back" to "Ctrl+J"), followed.written.pickerKeys)

		// Applied, they are what the window edits from; put back, the action is an explorer's in a picker once more.
		val applied = rebound.applied(rebound.written)

		assertFalse(applied.changed)
		assertEquals(KeyTab.Picker, applied.keys)

		val put = applied.rebound(applied.rebound!!.reset(Action.Back))

		assertEquals(listOf(chord("Ctrl+B")), put.rebound!!.bindings.of(Action.Back))
		assertTrue(put.written.pickerKeys.isEmpty())
		assertTrue(put.changed)
	}

	@Test
	fun bindingsThatTakeNothingTypedRefuseAKeyThatTypesAndGoOnWaiting() {
		val rebinding = Rebinding(launcherBindings())
		val waiting = rebinding.awaiting(first(LauncherAction.Settings))

		for (typed in listOf("K", "Shift+K", "5", "Space", "Comma")) {
			val refused = waiting.pressed(chord(typed))

			assertEquals(chord(typed), refused.refused, typed)
			assertEquals(waiting.awaited, refused.awaited, typed)
			assertEquals(rebinding.bindings, refused.bindings, typed)
		}
		for (taken in listOf("Ctrl+K", "Alt+5", "F4", "Enter", "Down", "Tab", "Mouse Middle")) {
			val bound = waiting.pressed(chord(taken))

			assertNull(bound.refused, taken)
			assertNull(bound.awaited, taken)
			assertEquals(listOf(chord(taken)), bound.bindings.of(LauncherAction.Settings), taken)
		}

		// The key that shows a result's actions is bound again as any other is, and the right arrow, which types
		// nothing, is taken back for it.
		val shows = first(LauncherAction.ShowActions)
		val other = rebinding.awaiting(shows).pressed(chord("Ctrl+O"))

		assertEquals(listOf(chord("Ctrl+O")), other.bindings.of(LauncherAction.ShowActions))

		val back =
			other
				.awaiting(Slot.Bound(LauncherAction.ShowActions, chord("Ctrl+O")))
				.pressed(chord("Right"))

		assertNull(back.refused)
		assertEquals(listOf(chord("Right")), back.bindings.of(LauncherAction.ShowActions))
		// An explorer's take any: a letter acts from the listing, where nothing is typed.
		assertEquals(
			listOf(chord("K")),
			Rebinding(DEFAULT_BINDINGS)
				.awaiting(first(Action.Refresh))
				.pressed(chord("K"))
				.bindings
				.of(Action.Refresh)
				.take(1),
		)

		// How many are changed, and those alone found.
		val changed = waiting.pressed(chord("Ctrl+G"))

		assertEquals(1, changed.changed)
		assertTrue(
			Finding.Changed.shows(
				LauncherAction.Settings,
				changed.bindings.of(LauncherAction.Settings),
			),
		)
		assertFalse(
			Finding.Changed.shows(LauncherAction.Open, changed.bindings.of(LauncherAction.Open)),
		)
	}

	@Test
	fun theLaunchersSettingsAreWrittenOnlyOnceAppliedAndOnlyWhatWasChanged() {
		val base = Preferences(launcher = LauncherPreferences(rows = LauncherRows.of(12)))
		val opened = LauncherSettings(base)

		assertFalse(opened.changed)

		val edited =
			opened
				.set { copy(width = width + 40, files = false) }
				.let {
					it.copy(
						rebinding =
							it.rebinding
								.awaiting(first(LauncherAction.Reveal))
								.pressed(chord("Alt+Enter")),
					)
				}

		assertTrue(edited.changed)

		// Over the preferences as they are by then: what another window changed meanwhile is kept.
		val meanwhile =
			base.copy(
				bindings =
					mapOf("Back" to listOf("Ctrl+B"))
						.mapValues {
							it.value.toPersistentList()
						}.toPersistentMap(),
			)

		val written = edited.over(meanwhile)

		assertEquals(mapOf("Back" to listOf("Ctrl+B")), written.bindings)
		assertEquals(
			LauncherPreferences(
				width = LauncherWidth.of(800),
				rows = LauncherRows.of(12),
				files = false,
				bindings =
					mapOf("Reveal" to listOf("Alt+Enter"))
						.mapValues {
							it.value.toPersistentList()
						}.toPersistentMap(),
			),
			written.launcher,
		)
		assertEquals(
			listOf(chord("Alt+Enter")),
			launcherBindings(written.launcher).of(LauncherAction.Reveal),
		)
		// Nothing changed writes nothing.
		assertEquals(meanwhile, opened.over(meanwhile))

		val applied = edited.copy(page = LauncherPage.Bindings).applied(written)

		assertFalse(applied.changed)
		assertEquals(LauncherPage.Bindings, applied.page)
		// A number stops at what the launcher can be drawn with.
		assertEquals(
			LauncherRows.range.last,
			opened
				.set { copy(rows = rows + 999) }
				.launcher.rows.number,
		)
	}

	@Test
	fun theBindingsPageListsGroupsNarrowsThemByWhatIsTypedAndShowsThoseChanged() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Bindings))

			setContent {
				PrimeTheme { SettingsView(settings, { settings = it }, onApply = {}, onClose = {}) }
			}
			waitForIdle()
			onNodeWithTag("key-group:Navigation").assertExists()
			onNodeWithTag("key-group:Search").assertExists()
			assertEquals(0, onAllNodesWithTag("bindings-changed").fetchSemanticsNodes().size)

			// Typed into the filter: the actions that fit, under their groups, and no group with none.
			onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("bindings-filter")))
				.performTextReplacement("search")
			waitForIdle()
			onNodeWithTag("key-group:Search").assertExists()
			onNodeWithTag("binding:SearchIndex").assertExists()
			assertEquals(
				0,
				onAllNodesWithTag("key-group:Navigation").fetchSemanticsNodes().size,
			)
			assertEquals(0, onAllNodesWithTag("binding:Back").fetchSemanticsNodes().size)

			// A group's name finds the group's.
			onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("bindings-filter")))
				.performTextReplacement("navig")
			waitForIdle()
			onNodeWithTag("binding:Back").assertExists()
			onNodeWithTag("binding:EditAddress").assertExists()
			assertEquals(0, onAllNodesWithTag("binding:SearchIndex").fetchSemanticsNodes().size)

			// One rebound is marked, counted, and found by the count's chip; reset, it is as it came.
			onNodeWithTag("chord:Alt+Left").performClick()
			onNode(isFocused()).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.B) } }
			waitForIdle()
			onNodeWithTag("binding-changed:Back").assertExists()
			onNodeWithTag("bindings-changed").performClick()
			waitForIdle()
			assertEquals(Finding.Changed, settings.rebinding.finding)
			onNodeWithTag("binding:Back").assertExists()
			assertEquals(0, onAllNodesWithTag("binding:EditAddress").fetchSemanticsNodes().size)
			onNodeWithTag("reset:Back").performClick()
			waitForIdle()
			assertEquals(Action.Back.defaults, settings.rebinding.bindings.of(Action.Back))
			onNodeWithText("No shortcuts have been changed.").assertExists()
		}

	@Test
	fun aKeyIsSetForPickersOnTheirTab() =
		runComposeUiTest {
			var settings by mutableStateOf(Settings(Preferences.DEFAULT, page = Page.Bindings))
			var applied = Preferences.DEFAULT

			setContent {
				PrimeTheme {
					SettingsView(
						settings,
						{ settings = it },
						onApply = {
							applied = settings.over(applied)
							settings = settings.applied(applied)
						},
						onClose = {},
					)
				}
			}
			waitForIdle()
			onNodeWithText("Pickers").performClick()
			waitForIdle()
			// What a picker inherits is there to be set for pickers.
			onNodeWithTag("binding:Back").assertExists()
			// What a picker does not do is not there to be bound.
			assertEquals(0, onAllNodesWithTag("binding:NewWindow").fetchSemanticsNodes().size)

			onNodeWithTag("chord:Alt+Left").performClick()
			onNode(isFocused()).performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.B) } }
			waitForIdle()
			onNodeWithText("Apply").assertIsEnabled().performClick()
			waitForIdle()

			assertEquals(mapOf("Back" to listOf("Ctrl+B", "Mouse Back")), applied.pickerKeys)
			assertEquals(emptyMap<String, List<String>>(), applied.bindings)
			onNodeWithText("Apply").assertIsNotEnabled()
			// The explorer's tab still has the explorer's.
			onNodeWithTag("tab:Explorer").performClick()
			waitForIdle()
			onNodeWithTag("chord:Alt+Left").assertExists()
		}

	@Test
	fun theLaunchersSettingsAreChangedAndItsKeysReboundInAWindowMadeAsThePreferencesIs() =
		runComposeUiTest {
			var settings by mutableStateOf(LauncherSettings(Preferences.DEFAULT))
			var applied = Preferences.DEFAULT
			val asked = ArrayList<String>()

			setContent {
				PrimeTheme {
					LauncherSettingsView(
						settings,
						applications.toPersistentList(),
						{ settings = it },
						onApply = {
							applied = settings.over(applied)
							settings = settings.applied(applied)
						},
						onClose = { asked += "close" },
					)
				}
			}
			waitForIdle()
			onNodeWithText("Apply").assertIsNotEnabled()
			onNodeWithTag("launcher-width:larger").performClick()
			onNodeWithTag("launcher-rows:smaller").performClick()
			onNodeWithTag("launcher-files").performClick()
			waitForIdle()
			// Nothing is written until it is applied.
			assertEquals(Preferences.DEFAULT, applied)
			onNodeWithText("Apply").assertIsEnabled()

			// Its keys, on the page an explorer's are rebound on: in their groups, and none that types.
			onNodeWithTag("page:Key bindings").performClick()
			waitForIdle()
			onNodeWithTag("key-group:Result").assertExists()
			onNodeWithTag("chord:Ctrl+Enter").performClick()
			onNode(isFocused()).performKeyInput { pressKey(Key.K) }
			waitForIdle()
			onNodeWithTag("bindings-refused").assertExists()
			onNode(
				isFocused(),
			).performKeyInput { withKeyDown(Key.AltLeft) { pressKey(Key.Enter) } }
			waitForIdle()
			assertEquals(0, onAllNodesWithTag("bindings-refused").fetchSemanticsNodes().size)

			// An application switched off, found by its name.
			onNodeWithTag("page:Applications").performClick()
			waitForIdle()
			onNode(
				hasSetTextAction() and hasAnyAncestor(hasTestTag("launcher-applications-filter")),
			).performTextReplacement("fire")
			waitForIdle()
			assertEquals(
				0,
				onAllNodesWithTag("launcher-application:foot.desktop").fetchSemanticsNodes().size,
			)
			onNodeWithTag("launcher-application:firefox.desktop").performClick()
			waitForIdle()

			onNodeWithText("Apply").performClick()
			waitForIdle()
			assertEquals(
				LauncherPreferences(
					width = LauncherWidth.of(800),
					rows = LauncherRows.of(8),
					files = false,
					hidden = setOf("firefox.desktop").toPersistentSet(),
					bindings =
						mapOf("Reveal" to listOf("Alt+Enter"))
							.mapValues {
								it.value.toPersistentList()
							}.toPersistentMap(),
				),
				applied.launcher,
			)
			onNodeWithText("Apply").assertIsNotEnabled()
			onNodeWithText("Close").performClick()
			assertEquals(listOf("close"), asked)
			assertNotNull(settings)
		}

	/** Drawn headless, in both palettes: with `-Pexplorer.screenshots=DIR`, kept there. */
	@Test
	fun theKeysPagesAndTheLaunchersSettingsDraw() {
		val changed =
			Settings(
				Preferences(
					bindings =
						mapOf(
							"Back" to listOf("Ctrl+B", "Mouse Back"),
							"NewFile" to listOf("Ctrl+Alt+N"),
						).mapValues { it.value.toPersistentList() }.toPersistentMap(),
				),
				page = Page.Bindings,
			)

		val drawn: Map<String, @androidx.compose.runtime.Composable () -> Unit> =
			mapOf(
				"keys-explorer" to { SettingsView(changed, {}, onApply = {}, onClose = {}) },
				"keys-pickers" to {
					SettingsView(
						changed.showing(KeyTab.Picker).let {
							it.rebound(
								it.rebound!!
									.awaiting(Slot.Bound(Action.Up, Action.Up.defaults.first()))
									.pressed(chord("Ctrl+U")),
							)
						},
						{},
						onApply = {},
						onClose = {},
					)
				},
				"keys-pickers-inherited" to {
					SettingsView(changed.copy(keys = KeyTab.Picker), {}, onApply = {}, onClose = {})
				},
				"launcher-settings" to {
					LauncherSettingsView(
						LauncherSettings(
							Preferences.DEFAULT,
						),
						applications.toPersistentList(),
						{
						},
						{},
						{},
					)
				},
				"launcher-keys" to {
					LauncherSettingsView(
						LauncherSettings(Preferences.DEFAULT, page = LauncherPage.Bindings),
						applications.toPersistentList(),
						{},
						{},
						{},
					)
				},
				"launcher-applications" to {
					LauncherSettingsView(
						LauncherSettings(
							Preferences(
								launcher = LauncherPreferences(hidden = setOf("foot.desktop").toPersistentSet()),
							),
							page = LauncherPage.Applications,
						),
						applications.toPersistentList(),
						{},
						{},
						{},
					)
				},
			)

		for ((name, content) in drawn)
			for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
				val png = renderedPng(980, 760, palette, scale = 2f) { content() }

				assertTrue(png.size > 10_000, "$name: ${png.size} bytes")
				System.getProperty("explorer.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
					Path
						.of(dir)
						.also { it.createDirectories() }
						.resolve("$name-$tone.png")
						.toFile()
						.writeBytes(png)
				}
			}
	}
}
