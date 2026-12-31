package prism.browser

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Path
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.ui.Held
import prime.ui.Mark
import prime.ui.MenuEntry
import prime.ui.PrimeTheme
import prism.desktop.Drives
import prism.desktop.Managing
import prism.desktop.Place
import prism.desktop.Places
import prism.desktop.Removal
import prism.desktop.Volume
import prism.desktop.VolumeKey
import prism.preferences.Context
import prism.preferences.DriveKind
import prism.preferences.DriveList
import prism.preferences.PickerKind
import prism.preferences.Preferences
import prism.preferences.Sorted

/**
 * The file systems the sidebar lists, as the user has them: in prism's order until one is dragged, then in theirs,
 * kept for every window; one left out from its menu and put back from a window that lists them all.
 */
@OptIn(ExperimentalTestApi::class)
class DriveListingTest {
	@TempDir
	lateinit var root: Path

	private fun volume(name: String, kind: Volume.Kind, at: String) =
		Volume(
			VolumeKey(name),
			name,
			kind,
			Volume.State.Mounted(Path.of(at)),
			Removal.PowerOff.takeIf { kind == Volume.Kind.Removable },
			id = "uuid:$name",
		)

	// As a machine finds them: in no order of anyone's.
	private val found =
		Drives(
			persistentListOf(
				volume("nas", Volume.Kind.Network, "/mnt/nas"),
				volume("STICK", Volume.Kind.Removable, "/media/STICK"),
				volume("Root", Volume.Kind.System, "/"),
				volume("data", Volume.Kind.Internal, "/data"),
			),
			Managing.Managed,
		)

	private val places =
		object : Places {
			override fun known(home: Path) = listOf(Place("Home", Place.Kind.Home, home))

			override fun drives(home: Path) = emptyList<Place>()
		}

	private fun sidebar(preferences: Preferences = Preferences.DEFAULT) =
		sidebarOf(places, root, preferences, found)

	private fun explorer(preferences: Preferences = Preferences.DEFAULT): BrowserState =
		opened(Choosing.Exploring(), root, root, sidebar(preferences)).state

	private fun BrowserState.listed(): List<String> =
		sidebar
			.groups(Context.Explorer)
			.single { it.heading == Sidebar.FILESYSTEMS }
			.items
			.map { it.label }

	private fun BrowserState.item(label: String): SidebarItem =
		sidebar.copy(all = true).filesystems.single { it.label == label }

	private fun BrowserState.menuOf(label: String, vararg held: Held): List<String> =
		contextMenuOf(this, Target.Sidebar(item(label)), held = held.toSet())
			.entries
			.filterIsInstance<MenuEntry.Item<BrowserEvent>>()
			.map { it.label }

	@Test
	fun theyAreListedDrivesThatStayThenThosePulledOutThenTheNetworks_UntilOneIsDragged_WhichEveryWindowIsGiven() {
		val explorer = explorer()

		assertEquals(listOf("Root", "data", "STICK", "nas"), explorer.listed())

		val moved = step(explorer, BrowserEvent.DriveMoved("uuid:nas", before = "uuid:data"))

		val kept =
			DriveList(
				persistentListOf(
					Sorted("uuid:Root", DriveKind.Internal),
					Sorted("uuid:nas", DriveKind.Network),
					Sorted("uuid:data", DriveKind.Internal),
					Sorted("uuid:STICK", DriveKind.Removable),
				),
			)

		assertEquals(listOf("Root", "nas", "data", "STICK"), moved.state.listed())
		assertEquals(listOf<Effect>(Effect.ListDrives(kept)), moved.effects)

		// Kept as a preference, which a window opened since, a picker's among them, lists them by.
		val services = Services(JvmDisk())

		moved.settled(services)
		assertEquals(kept, services.preferences.value.value.drives)
		assertEquals(
			listOf("Root", "nas", "data", "STICK"),
			sidebar(services.preferences.value.value)
				.groups(Context.Picker(PickerKind.Open, null))
				.last()
				.items
				.map { it.label },
		)

		// Dropped where it was, nothing is kept; and prism's order again forgets the user's.
		assertEquals(
			Step(explorer),
			step(explorer, BrowserEvent.DriveMoved("uuid:Root", before = "uuid:data")).let {
				Step(
					it.state.copy(sidebar = it.state.sidebar.copy(listing = DriveList())),
					persistentListOf(),
				)
			},
		)

		val reset = step(moved.state, BrowserEvent.DrivesReset)

		assertEquals(listOf("Root", "data", "STICK", "nas"), reset.state.listed())
		assertEquals(listOf<Effect>(Effect.ListDrives(DriveList())), reset.effects)
	}

	@Test
	fun oneIsLeftOutFromItsMenuWithShiftHeld_AndPutBackFromAWindowThatListsThemAll() {
		val explorer = explorer()

		assertFalse("Hide filesystem" in explorer.menuOf("STICK"))
		assertTrue("Hide filesystem" in explorer.menuOf("STICK", Held.Shift))

		val hidden = step(explorer, BrowserEvent.DriveHidden("uuid:STICK", true))

		assertEquals(listOf("Root", "data", "nas"), hidden.state.listed())
		assertEquals(
			listOf<Effect>(Effect.ListDrives(DriveList(hidden = persistentSetOf("uuid:STICK")))),
			hidden.effects,
		)

		// The heading's menu lists them all, in this window alone: nothing is kept of that.
		val menu =
			drivesMenu(
				hidden.state,
			).entries.filterIsInstance<MenuEntry.Item<BrowserEvent>>()

		assertEquals(listOf("Show all", "Reset sort order"), menu.map { it.label })
		assertEquals(Mark.Check(false), menu.first().mark)
		assertFalse(menu.last().enabled)

		val all = step(hidden.state, menu.first().action)

		assertEquals(emptyList<Effect>(), all.effects)
		assertEquals(listOf("Root", "data", "STICK", "nas"), all.state.listed())
		assertEquals(
			Mark.Check(true),
			(drivesMenu(all.state).entries.first() as MenuEntry.Item).mark,
		)
		assertTrue("Unhide filesystem" in all.state.menuOf("STICK", Held.Shift))
		assertFalse("Hide filesystem" in all.state.menuOf("STICK", Held.Shift))
		// The sidebar told of again, as drives come and go, it lists them all still.
		assertEquals(
			listOf("Root", "data", "STICK", "nas"),
			step(
				all.state,
				Answer.Placed(sidebar(Preferences(drives = hidden.state.sidebar.listing))),
			).state.listed(),
		)

		val back = step(all.state, BrowserEvent.DriveHidden("uuid:STICK", false))

		assertEquals(listOf<Effect>(Effect.ListDrives(DriveList())), back.effects)

		// With every one of them left out, the heading is there still, to list them from.
		val none =
			found.volumes.fold(explorer) { state, volume ->
				step(state, BrowserEvent.DriveHidden(volume.id, true)).state
			}

		assertEquals(emptyList<String>(), none.listed())
		assertNull(none.sidebar.listing.order)
	}

	@Test
	fun aFileSystemIsDraggedAmongTheOthers_AndTheHeadingsMenuOpensFromItsOtherButton() {
		val events = ArrayList<BrowserEvent>()

		runComposeUiTest {
			mainClock.autoAdvance = false
			setContent { PrimeTheme { FileBrowser(explorer()) { events += it } } }
			mainClock.advanceTimeBy(500)

			// Dragged from the bottom to above the second of them.
			val nas = onNodeWithTag("place:nas").fetchSemanticsNode().boundsInRoot
			val data = onNodeWithTag("place:data").fetchSemanticsNode().boundsInRoot

			onNodeWithTag("place:nas").performMouseInput {
				moveTo(center)
				press()
				repeat(8) {
					moveBy(Offset(0f, (data.top - nas.top - 4f) / 8))
					advanceEventTime(16)
				}
				release()
			}
			mainClock.advanceTimeBy(500)
			assertEquals(
				listOf<BrowserEvent>(BrowserEvent.DriveMoved("uuid:nas", "uuid:data")),
				events,
			)

			// A click still opens it.
			onNodeWithTag("place:STICK").performMouseInput { click() }
			mainClock.advanceTimeBy(500)
			assertEquals(BrowserEvent.Opened(Path.of("/media/STICK")), events.last())

			onNodeWithTag("group:${Sidebar.FILESYSTEMS}").performMouseInput { rightClick() }
			mainClock.advanceTimeBy(500)
			onNodeWithText("Show all").assertExists()
			onNodeWithText("Reset sort order").assertExists()
		}
	}

	/** Drawn headless: with `-Pbrowser.screenshots=DIR`, kept there. */
	@Test
	fun theFileSystemsDrawInTheirOrder_OneLeftOutFaintWhereAllAreListed() {
		val hidden = step(explorer(), BrowserEvent.DriveHidden("uuid:data", true)).state
		val all = step(hidden, BrowserEvent.DrivesShown(true)).state
		val png = renderedPng(all, 1000, 500, prime.ui.Palette.Dark, scale = 2f)

		assertTrue(png.size > 20_000)
		System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
			java.nio.file.Files
				.write(Path.of(dir).resolve("drive-list-all.png"), png)
		}
	}
}
