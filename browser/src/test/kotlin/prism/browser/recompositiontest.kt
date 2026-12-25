package prism.browser

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.unit.Density
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.ui.Composed
import prime.ui.LocalMotion
import prime.ui.PrimeTheme
import prism.index.Index
import prism.index.Indexer
import prism.preferences.Layout

/**
 * How much of the window a change composes again: only what shows what changed. A key that composes every row, or
 * every heading and button, for a change to one of them is slow to answer, and these say where one begins to.
 */
@OptIn(ExperimentalTestApi::class)
class RecompositionTest {
	@TempDir
	lateinit var root: Path

	/** A folder of 2,000 files and 30 folders, explored; and the index of it, to search. */
	private val folder: Path by lazy {
		root.resolve("d").createDirectories().also { folder ->
			repeat(2000) { folder.resolve("file-%04d.txt".format(it)).writeText("x") }
			repeat(30) { folder.resolve("folder-%02d".format(it)).createDirectories() }
		}
	}

	private val finder: Finder by lazy {
		StaticFinder(
			Index.EMPTY.with(Indexer(mounts = emptyList()).index(folder)),
			home = folder,
		)
	}

	/**
	 * The window as [first] has it, drawn, and then [events] stepped through one after another, the window settling
	 * after each: what was composed again for them, each as many times as it was over all of them.
	 */
	private fun composedBy(first: BrowserState, events: List<BrowserEvent>): Composed {
		var composed: Composed? = null

		runSkikoComposeUiTest(Size(2200f, 1440f), Density(2f)) {
			val state = mutableStateOf(first)

			setContent {
				PrimeTheme {
					CompositionLocalProvider(LocalMotion provides false) {
						FileBrowser(state.value, onEvent = {
							state.value =
								step(state.value, it).settled(JvmDisk())
						})
					}
				}
			}
			waitForIdle()
			composed =
				composedDuring {
					for (event in events) {
						state.value = step(state.value, event).settled(JvmDisk(), finder)
						waitForIdle()
					}
				}.second
		}

		return composed!!
	}

	private val explored by lazy {
		opened(Choosing.Exploring(), folder, folder, Fixtures.sidebar).settled(JvmDisk())
	}

	/** The first row clicked: where the cursor starts, and the keyboard is the listing's. */
	private val clicked by lazy {
		step(
			explored,
			BrowserEvent.Clicked(explored.rows.idAt(0), Click.Only),
		).settled(JvmDisk())
	}

	private val down = List(10) { BrowserEvent.Moved(Move.By(1), Carry.Choose) }

	@Test
	fun aStepOfTheCursorComposesTheRowItLeavesAndTheRowItReaches_AndNothingAroundThem() {
		val composed = composedBy(clicked, down)

		assertEquals(2 * down.size, composed["ListedRow"], "$composed")
		// The headings, the sidebar and the toolbar are as they were.
		for (unchanged in listOf("HeaderCell", "PlaceRow", "ToolButton", "MenuButton"))
			assertEquals(0, composed[unchanged], "$unchanged: $composed")
	}

	@Test
	fun inAGalleryAStepComposesTheTileItLeavesAndTheTileItReaches() {
		val composed =
			composedBy(step(clicked, BrowserEvent.Viewed(Layout.Gallery)).settled(JvmDisk()), down)

		assertEquals(2 * down.size, composed["GalleryTile"], "$composed")
		assertEquals(0, composed["PlaceRow"], "$composed")
	}

	@Test
	fun aNameTypedToSaveAsComposesNoRowOfTheListing() {
		val saving =
			opened(
				Choosing.SaveAs("draft.txt"),
				folder,
				folder,
				Fixtures.sidebar,
			).settled(JvmDisk())

		val composed =
			composedBy(
				saving,
				(1..10).map {
					BrowserEvent.Named("draft" + "x".repeat(it))
				},
			)

		for (unchanged in listOf("ListedRow", "EntryRow", "PlaceRow", "HeaderCell"))
			assertEquals(0, composed[unchanged], "$unchanged: $composed")
	}

	@Test
	fun theSearchWindowsArrowsComposeTheResultTheyLeaveAndTheResultTheyReach_AndNothingBehindIt() {
		val searching =
			opened(Choosing.Exploring(), folder, folder, Fixtures.sidebar, search = Search.Ready())
				.settled(JvmDisk(), finder)
				.let { step(it, BrowserEvent.OpenedSearch).settled(JvmDisk(), finder) }
				.let { step(it, BrowserEvent.SearchTyped("file-1")).settled(JvmDisk(), finder) }
		val search = searching.search as Search.Ready
		val moves = List(6) { BrowserEvent.MatchMoved(1) }

		// The arrows start in the field, on no result, with more results than they move over.
		assertNull(search.highlighted)
		assertTrue(search.listed > moves.size)

		val composed = composedBy(searching, moves)

		// The first move, from the field onto the first result, leaves none: that result alone is drawn again.
		assertEquals(2 * moves.size - 1, composed["ResultItem"], "$composed")
		for (unchanged in listOf(
			"ListedRow",
			"HeaderCell",
			"PlaceRow",
			"ToolButton",
			"MenuButton",
		))
			assertEquals(0, composed[unchanged], "$unchanged: $composed")
	}
}
