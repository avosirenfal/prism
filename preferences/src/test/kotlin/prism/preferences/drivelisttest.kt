package prism.preferences

import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** The file systems the sidebar lists: prism's order, the user's once they give one, and where one new to it goes. */
class DriveListTest {
	private fun internal(id: String) = Sorted(id, DriveKind.Internal)

	private fun removable(id: String) = Sorted(id, DriveKind.Removable)

	private fun network(id: String) = Sorted(id, DriveKind.Network)

	private fun DriveList.ids(present: List<Sorted>) = among(present).map { it.id }

	@Test
	fun untilOneIsDraggedTheyAreInPrismsOrder_AndNothingIsKept() {
		val present =
			listOf(
				network("nas"),
				removable("stick"),
				internal("root"),
				removable("card"),
				internal("data"),
			)

		assertEquals(
			listOf("root", "data", "stick", "card", "nas"),
			DriveList().listed(present),
		)
		assertNull(DriveList().order)
	}

	@Test
	fun oneDraggedKeepsThePlaceOfEveryOne_ThoseNotThereNowAmongThem() {
		val present =
			listOf(internal("root"), internal("data"), removable("stick"), network("nas"))
		val moved = DriveList().moved(present, "nas", before = "data")

		assertEquals(
			persistentListOf(
				internal("root"),
				network("nas"),
				internal("data"),
				removable("stick"),
			),
			moved.order,
		)
		// To the end, where it is put before none.
		assertEquals(
			listOf("nas", "data", "stick", "root"),
			moved.moved(present, "root", before = null).listed(present),
		)
		// The stick pulled out, its place is kept, and it is back in it when it is.
		assertEquals(listOf("root", "nas", "data"), moved.listed(present - removable("stick")))
		assertEquals(
			persistentListOf(
				internal("data"),
				internal("root"),
				network("nas"),
				removable("stick"),
			),
			moved.moved(present - removable("stick"), "data", before = "root").order,
		)
		assertEquals(DriveList(), moved.reset())
	}

	@Test
	fun oneNewToTheOrderGoesAfterTheLongestRunOfItsKind_TheTopmostOfThoseAsLong() {
		val kept =
			DriveList(
				persistentListOf(
					removable("a"),
					internal("root"),
					removable("b"),
					removable("c"),
					network("nas"),
					removable("d"),
					removable("e"),
				),
			)

		// Two runs of two: after the topmost.
		assertEquals(
			listOf("a", "root", "b", "c", "new", "nas", "d", "e"),
			kept.ids(listOf(removable("new"))),
		)
		// One of each of the others: after it.
		assertEquals(
			listOf("a", "root", "disk", "b", "c", "nas", "share", "d", "e"),
			kept.ids(listOf(internal("disk"), network("share"))),
		)
		// What is kept and there again is where it was kept.
		assertEquals(
			kept.order!!.map { it.id },
			kept.ids(listOf(removable("c"), network("nas"))),
		)
	}

	@Test
	fun oneWithNoneOfItsKindGoesFirstWhereItStays_AndLastOtherwise() {
		val sticks = DriveList(persistentListOf(removable("a"), removable("b")))

		assertEquals(listOf("disk", "a", "b"), sticks.ids(listOf(internal("disk"))))
		assertEquals(listOf("a", "b", "nas"), sticks.ids(listOf(network("nas"))))
		assertEquals(
			listOf("root", "nas", "stick"),
			DriveList(
				persistentListOf(internal("root"), network("nas")),
			).ids(listOf(removable("stick"))),
		)
	}

	@Test
	fun oneHiddenIsListedOnlyWhereAllAre_AndTheFileReadsItAllBack() {
		val present = listOf(internal("root"), removable("stick"))
		val hidden = DriveList().hiding("stick", true)

		assertEquals(listOf("root"), hidden.listed(present))
		assertEquals(listOf("root", "stick"), hidden.listed(present, all = true))
		assertEquals(DriveList(), hidden.hiding("stick", false))

		val kept = hidden.moved(present, "stick", before = "root")
		val json = Json { encodeDefaults = false }
		val written = json.encodeToString(Preferences.serializer(), Preferences(drives = kept))

		assertEquals(
			"""{"drives":{"order":[{"id":"stick","kind":"removable"},{"id":"root","kind":"internal"}],"hidden":["stick"]}}""",
			written,
		)
		assertEquals(kept, json.decodeFromString(Preferences.serializer(), written).drives)
		assertEquals(persistentSetOf("stick"), kept.hidden)
	}
}
