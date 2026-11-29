package prism.explorer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Path
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.browser.BrowserTheme
import prism.browser.Composed
import prism.browser.JvmDisk
import prism.browser.MemoryFileClipboard
import prism.browser.Search
import prism.browser.composedDuring
import prism.desktop.Application
import prism.desktop.Applications
import prism.desktop.Desktop
import prism.desktop.MimeType
import prism.preferences.MemoryPreferences
import prism.preferences.Preferences

/**
 * How much of the preferences' window, and of "Open with", a key composes again: only what shows what it changed. A
 * key typed into one field that composes every row of the page under it is slow to answer, and these say where one
 * begins to.
 */
@OptIn(ExperimentalTestApi::class)
class RecompositionTest {
	@TempDir
	lateinit var root: Path

	/** The field tagged [tag], or the one inside what is tagged so. */
	private fun ComposeUiTest.field(tag: String): SemanticsNodeInteraction =
		onNode(hasSetTextAction() and (hasTestTag(tag) or hasAnyAncestor(hasTestTag(tag))))

	/**
	 * The settings over [preferences], on [page], [before] done there; and then [text] typed into the field tagged
	 * [tag] a letter at a time: what was composed again for the letters.
	 */
	private fun typed(
		page: Page,
		tag: String,
		text: String,
		preferences: Preferences = Preferences.DEFAULT,
		before: ComposeUiTest.() -> Unit = {},
	): Composed {
		var composed: Composed? = null

		runComposeUiTest {
			var settings by mutableStateOf(Settings(preferences, page = page))

			setContent {
				BrowserTheme { SettingsView(settings, { settings = it }, onApply = {}, onClose = {}) }
			}
			waitForIdle()
			before()
			waitForIdle()
			field(tag).performClick()
			waitForIdle()
			composed =
				composedDuring {
					for (letter in text) {
						field(tag).performTextInput("$letter")
						waitForIdle()
					}
				}.second
		}

		return composed!!
	}

	@Test
	fun aRuleTypedToAddComposesNoneOfTheRulesThereAre() {
		val composed = typed(Page.Indexing, "rule-add-text", "build/")

		assertEquals(0, composed["RuleRow"], "$composed")
	}

	@Test
	fun anAliasTypedIntoComposesItsOwnRowAlone() {
		val text = "abc"

		val composed =
			typed(
				Page.Aliases,
				"alias-query:3",
				text,
				Preferences.DEFAULT.copy(
					aliases =
						(0 until 10)
							.associate {
								"name$it" to
									"~/folder$it/"
							}.toPersistentMap(),
				),
			)

		assertEquals(text.length, composed["AliasRow"], "$composed")
	}

	@Test
	fun aBindingsFilterTypedIntoComposesNeitherTheRowsItKeepsNorTheListOfPages() {
		// Spaces are no words to find: every row stays.
		val composed = typed(Page.Bindings, "bindings-filter", "   ")

		assertEquals(0, composed["BindingRow"], "$composed")
		assertEquals(0, composed["ListRow"], "$composed")
	}

	@Test
	fun aFileActionsFilterTypedIntoComposesNoneOfTheRowsItKeeps() {
		val composed = typed(Page.Actions, "scripts-filter", "   ")

		assertEquals(0, composed["EntryRow"], "$composed")
		assertEquals(0, composed["ToolButton"], "$composed")
	}

	@Test
	fun theThumbnailsFolderTypedComposesNoneOfTheSectionsUnderIt() {
		val composed = typed(Page.Thumbnails, "thumbnails-folder", "abc")

		for (unchanged in listOf(
			"LimitsSection",
			"MakingSection",
			"ProgramsSection",
			"Stepper",
		))
			assertEquals(0, composed[unchanged], "$unchanged: $composed")
	}

	@Test
	fun anActionsLabelTypedComposesNoneOfItsOtherFields() {
		val composed =
			typed(Page.Actions, "form-label", "abc") {
				field("scripts-filter").performTextReplacement("compress.zip")
				waitForIdle()
				onNodeWithTag("script-edit:compress.zip").performClick()
			}

		for (unchanged in listOf("CommandBody", "TextArea"))
			assertEquals(0, composed[unchanged], "$unchanged: $composed")
	}

	@Test
	fun openWithsArrowsComposeTheApplicationTheyLeaveAndTheOneTheyReach() =
		runComposeUiTest {
			val applications =
				(0 until 60).map {
					Application(
						"app$it.desktop",
						"Application %02d".format(it),
						setOf(MimeType.TEXT).toPersistentSet(),
						listOf("app$it").toPersistentList(),
						false,
					)
				}

			val fake = FakeDesktop(root)

			val desktop =
				object : Desktop by fake {
					override val applications =
						object : Applications {
							override fun all() = applications

							override fun forType(type: MimeType) = applications.take(5)

							override fun defaultFor(type: MimeType) = applications.first()

							override fun setDefault(type: MimeType, application: Application) = Unit
						}
				}

			val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

			val explorer =
				Explorer(
					JvmDisk(),
					null,
					desktop,
					MemoryFileClipboard(),
					MemoryPreferences(),
					scope,
					root,
					Search.Unavailable("none"),
					report = { _, failure -> throw failure },
				)

			try {
				setContent {
					BrowserTheme {
						OpenWithView(
							Choice.Open(listOf(root.resolve("a.txt")).toPersistentList(), MimeType.TEXT),
							explorer,
						) {
						}
					}
				}
				waitUntil(timeoutMillis = 5_000) {
					onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isNotEmpty()
				}
				waitForIdle()

				val moves = 8
				val (_, composed) =
					composedDuring {
						repeat(moves) {
							onNode(hasSetTextAction()).performKeyInput { pressKey(Key.DirectionDown) }
							waitForIdle()
						}
					}

				assertEquals(2 * moves, composed["ListRow"], "$composed")
			} finally {
				scope.cancel()
			}
		}
}
