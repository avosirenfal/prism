package prism.index

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import prism.platform.Dev
import prism.platform.FileId
import prism.platform.KernelDev

/**
 * What a block holds of each entry beyond its name, held narrowly: numbers read back as they were given whatever
 * they are held as, and taking no more than they need; where what is under each entry ends; and a folder found by
 * its device and inode.
 */
class ColumnsTest {
	private fun column(values: LongArray): Column = Column.of(values.size) { values[it] }

	private fun assertHolds(values: LongArray, bytes: Long? = null) {
		val column = column(values)

		assertEquals(values.size, column.size)
		assertArrayEquals(values, column.toLongArray())
		if (bytes != null)
			assertEquals(bytes, column.bytes)
	}

	@Test
	fun numbersAreHeldAsNarrowlyAsTheLargestAllows() {
		val random = Random(1)

		fun some(below: Long): LongArray =
			LongArray(1000) { random.nextLong(below) }.also {
				it[500] =
					below - 1
			}

		assertHolds(some(1L shl 8), 1000)
		assertHolds(some(1L shl 16), 2000)
		assertHolds(some(1L shl 32), 4000)
		assertHolds(some(Long.MAX_VALUE), 8000)

		// Unsigned: a number with its top bit set is the largest there is, and is read back as it was given.
		assertHolds(longArrayOf(1, -1, 2, Long.MIN_VALUE), 32)
		assertHolds(LongArray(0), 0)
	}

	@Test
	fun runsOfOneNumberAreHeldAsRuns() {
		// Runs that start and end within a stretch, at a stretch's edge, and that span many stretches.
		val values =
			LongArray(10_000) {
				when {
					it < 3 -> 7
					it < 256 -> 70_000
					it < 257 -> 1
					it < 5_000 -> 0
					it < 5_120 -> 9
					else -> 1L shl 40
				}
			}

		assertHolds(values)
		assertTrue(column(values).bytes < 400) { "${column(values).bytes} B for six runs" }

		// One run, as every entry of a tree on one device is.
		assertHolds(LongArray(100_000) { 3 })
		assertTrue(column(LongArray(100_000) { 3 }).bytes < 2_000)

		// Runs too short to be worth finding are held as the numbers they are.
		assertHolds(LongArray(10_000) { (it / 2).toLong() and 0xFF }, 10_000)
	}

	@Test
	fun runsOfEveryLengthAreReadBackAsGiven() {
		val random = Random(2)

		repeat(50) {
			var value = 0L

			val values =
				LongArray(random.nextInt(1, 5_000)) {
					if (random.nextInt(200) == 0)
						value = random.nextLong(1L shl random.nextInt(1, 40))
					value
				}

			assertHolds(values)
		}
	}

	@Test
	fun columnsOfTheSameNumbersAreTheSameHoweverHeld() {
		val values = LongArray(2_000) { 5 }

		assertTrue(column(values).same(Column.longs(values)))
		assertFalse(column(values).same(Column.longs(values.copyOf().also { it[1_999] = 6 })))
		assertFalse(column(values).same(column(values.copyOf(1_999))))
	}

	@Test
	fun intsAreReadBackWithTheirSign() {
		val seen = intArrayOf(0, 1, Int.MAX_VALUE, Int.MIN_VALUE, -1)

		assertArrayEquals(seen, IntColumn.of(seen).toIntArray())
		assertArrayEquals(
			intArrayOf(0, 65_535, 3),
			IntColumn.of(shortArrayOf(0, -1, 3)).toIntArray(),
		)
	}

	@Test
	fun whereAnEntrysTreeEndsIsWhatItWasGiven() {
		val random = Random(3)

		// A tree in preorder: each entry a child of one of the open folders, or of none of them and so the last's sibling.
		repeat(20) {
			val size = random.nextInt(1, 3_000)
			val parent = IntArray(size) { -1 }
			val open = ArrayList<Int>().also { it.add(0) }

			for (entry in 1 until size) {
				repeat(random.nextInt(0, open.size)) { open.removeLast() }
				parent[entry] = open.last()
				if (random.nextInt(4) == 0)
					open.add(entry)
			}

			val ends = IntArray(size) { it + 1 }

			for (entry in size - 1 downTo 1)
				ends[parent[entry]] = maxOf(ends[parent[entry]], ends[entry])

			val held = Ends.of(ends)

			assertArrayEquals(ends, IntArray(size) { held[it] })
		}
	}

	@Test
	fun anEndIsHeldOnlyForWhatHasSomethingUnderIt() {
		// A folder of 9,999 files: one end to hold.
		val held =
			Ends.of(
				IntArray(10_000) {
					if (it == 0)
						10_000
					else
						it + 1
				},
			)

		assertEquals(10_000, held[0])
		assertEquals(5_001, held[5_000])
		assertTrue(held.bytes < 2_000) { "${held.bytes} B" }
	}

	@Test
	fun aFolderIsFoundByItsDeviceAndInode() {
		val disk = KernelDev(Dev(8, 1))
		val other = KernelDev(Dev(0, 40))

		// Entries 0 to 7: files at 2 and 5; inodes out of order, one of them (-3, as large as there is) with its top
		// bit set; and entries 3 and 6 one folder, held twice.
		val inodes = longArrayOf(900, 5, 77, 12, -3, 5, 12, 5)
		val devices = listOf(disk, disk, disk, disk, disk, disk, disk, other)

		val folders = FoldersById.of(8, { it != 2 && it != 5 }, { devices[it] }, { inodes[it] })

		assertEquals(6, folders.size)
		assertEquals(5, folders.keys)
		assertArrayEquals(intArrayOf(0), folders[FileId(disk, 900)])
		assertArrayEquals(intArrayOf(1), folders[FileId(disk, 5)])
		assertArrayEquals(intArrayOf(3, 6), folders[FileId(disk, 12)])
		assertArrayEquals(intArrayOf(4), folders[FileId(disk, -3)])
		assertArrayEquals(intArrayOf(7), folders[FileId(other, 5)])

		// A file's inode, an inode no folder has, and a device nothing is on.
		assertArrayEquals(IntArray(0), folders[FileId(disk, 77)])
		assertArrayEquals(IntArray(0), folders[FileId(disk, 13)])
		assertArrayEquals(IntArray(0), folders[FileId(other, 900)])
		assertArrayEquals(IntArray(0), folders[FileId(KernelDev(Dev(1, 1)), 5)])
	}
}
