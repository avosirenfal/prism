package prism.index

import prism.platform.FileId
import prism.platform.KernelDev

/*
 * How a block holds what it knows of each entry beyond its name: as little as the numbers it was given allow. An
 * index of millions of entries is mostly these, and an array of them a full number wide often holds little: the
 * entries of a tree are on a few devices, and entries that turned up together were first seen together.
 *
 * Nothing here supposes what a number can be: a column is as wide as the largest number given to it, whatever that
 * is. So it is the size that depends on the numbers, never what is read back, and all of a column pays for its
 * largest: inodes are any 64 bits (those of ext4 fit 32; those of XFS on a large disk, of NFS and of overlayfs need
 * not), and one that needs more than 32 makes its whole block's column 8 bytes an entry.
 */

/**
 * A number for each entry of a block, none of them changed once made, held as narrowly as they allow: in as few bytes
 * each as the largest needs, or, where the same number is held by many entries in a row, as those runs. Read as the
 * unsigned numbers they are.
 */
internal sealed interface Column {
	val size: Int

	operator fun get(at: Int): Long

	/** How many bytes this takes, held. */
	val bytes: Long

	/** Each number as an array a full number wide holds it. */
	fun toLongArray(): LongArray = LongArray(size, ::get)

	/** These, read as the Ints they fit. */
	val ints: IntColumn get() = IntColumn(this)

	private class Bytes(
		private val values: ByteArray,
	) : Column {
		override val size: Int get() = values.size
		override val bytes: Long get() = values.size.toLong()

		override fun get(at: Int): Long = values[at].toLong() and 0xFF
	}

	private class Shorts(
		private val values: ShortArray,
	) : Column {
		override val size: Int get() = values.size
		override val bytes: Long get() = 2L * values.size

		override fun get(at: Int): Long = values[at].toLong() and 0xFFFF
	}

	private class Ints(
		private val values: IntArray,
	) : Column {
		override val size: Int get() = values.size
		override val bytes: Long get() = 4L * values.size

		override fun get(at: Int): Long = values[at].toLong() and 0xFFFFFFFFL
	}

	private class Longs(
		private val values: LongArray,
	) : Column {
		override val size: Int get() = values.size
		override val bytes: Long get() = 8L * values.size

		override fun get(at: Int): Long = values[at]
	}

	/**
	 * Runs of one number: where each starts ([starts], with one past the last entry after them all), and its number
	 * ([values]). An entry's run is found from the run its stretch of [STRETCH] entries starts in ([firsts]), which
	 * is at most a few runs before it wherever runs are long enough to be worth holding so.
	 */
	private class Runs(
		override val size: Int,
		private val starts: IntArray,
		private val values: Column,
		private val firsts: IntArray,
	) : Column {
		override val bytes: Long get() = 4L * starts.size + values.bytes + 4L * firsts.size

		override fun get(at: Int): Long {
			var run = firsts[at ushr SHIFT]

			while (starts[run + 1] <= at)
				run++

			return values[run]
		}
	}

	companion object {
		private const val SHIFT = 8
		private const val STRETCH = 1 shl SHIFT

		/** How many entries a run is of at least, all told, for runs to be held: a stretch is then of 16 runs or so at most. */
		private const val LEAST_RUN = 16

		/** A column of [size] numbers, the one for each entry what [at] says of it, which it is asked twice. */
		inline fun of(size: Int, at: (Int) -> Long): Column {
			var most = 0L
			var runs = 0
			var last = 0L

			for (entry in 0 until size) {
				val value = at(entry)

				if (java.lang.Long.compareUnsigned(value, most) > 0)
					most = value
				if (entry == 0 || value != last)
					runs++
				last = value
			}

			val width = widthOf(most)

			if (!worthRuns(size, runs, width))
				return plain(size, width, at)

			val starts = IntArray(runs + 1)
			val values = LongArray(runs)
			var run = -1

			for (entry in 0 until size) {
				val value = at(entry)

				if (run < 0 || value != values[run]) {
					run++
					starts[run] = entry
					values[run] = value
				}
			}
			starts[runs] = Int.MAX_VALUE

			return runs(size, starts, plain(runs, width) { values[it] })
		}

		/** How many bytes a number as large as [most] takes. */
		fun widthOf(most: Long): Int =
			when {
				most ushr 8 == 0L -> 1
				most ushr 16 == 0L -> 2
				most ushr 32 == 0L -> 4
				else -> 8
			}

		/**
		 * Whether [runs] runs are worth holding in place of [size] numbers [width] bytes wide: where they take less
		 * than half as much, and are long enough that an entry's is found within a few of where its stretch starts
		 * (finding a run costs, and a number is read for every entry a search finds).
		 */
		fun worthRuns(size: Int, runs: Int, width: Int): Boolean =
			runs.toLong() * LEAST_RUN <= size &&
				2 * (runs.toLong() * (4 + width) + 4L * (size / STRETCH + 1)) < size.toLong() * width

		inline fun plain(size: Int, width: Int, at: (Int) -> Long): Column =
			when (width) {
				1 -> bytes(ByteArray(size) { at(it).toByte() })
				2 -> shorts(ShortArray(size) { at(it).toShort() })
				4 -> ints(IntArray(size) { at(it).toInt() })
				else -> longs(LongArray(size) { at(it) })
			}

		fun bytes(values: ByteArray): Column = Bytes(values)

		fun shorts(values: ShortArray): Column = Shorts(values)

		fun ints(values: IntArray): Column = Ints(values)

		fun longs(values: LongArray): Column = Longs(values)

		fun runs(size: Int, starts: IntArray, values: Column): Column {
			val firsts = IntArray((size + STRETCH - 1) / STRETCH)
			var run = 0

			for (stretch in firsts.indices) {
				while (starts[run + 1] <= stretch * STRETCH)
					run++
				firsts[stretch] = run
			}

			return Runs(size, starts, values, firsts)
		}
	}
}

/** Whether [this] and [other] hold the same numbers, however each holds them. */
internal fun Column.same(other: Column): Boolean =
	size == other.size && (0 until size).all { this[it] == other[it] }

/** A [Column] of numbers that fit an Int, read as Ints: with their sign, where all 32 bits are used. */
@JvmInline
internal value class IntColumn(
	val column: Column,
) {
	val size: Int get() = column.size

	operator fun get(at: Int): Int = column[at].toInt()

	fun toIntArray(): IntArray = IntArray(size, ::get)

	companion object {
		fun of(values: IntArray): IntColumn =
			Column
				.of(values.size) {
					values[it].toLong() and
						0xFFFFFFFFL
				}.ints

		fun of(values: ShortArray): IntColumn =
			Column
				.of(values.size) {
					values[it].toLong() and
						0xFFFF
				}.ints
	}
}

/**
 * Where what is under each entry of a tree in preorder ends: the first entry after it that is not under it. That is
 * the entry after it for every entry with nothing under it, which most are (every file, every empty folder), so only
 * the rest's are held: which entries those are, a bit an entry ([under]), how many of them come before each 64
 * ([before]), and the end of each in turn ([ends]).
 */
internal class Ends private constructor(
	private val under: LongArray,
	private val before: IntArray,
	private val ends: IntArray,
) {
	val bytes: Long get() = 8L * under.size + 4L * before.size + 4L * ends.size

	operator fun get(entry: Int): Int {
		val word = under[entry ushr 6]
		val bit = 1L shl entry

		return if (word and bit == 0L)
			entry + 1
		else
			ends[before[entry ushr 6] + java.lang.Long.bitCount(word and (bit - 1))]
	}

	companion object {
		/** [ends], each entry's, held so. */
		fun of(ends: IntArray): Ends {
			val under = LongArray((ends.size + 63) / 64)

			for (entry in ends.indices)
				if (ends[entry] != entry + 1)
					under[entry ushr 6] = under[entry ushr 6] or (1L shl entry)

			val before = IntArray(under.size)

			for (word in 1 until under.size)
				before[word] = before[word - 1] + java.lang.Long.bitCount(under[word - 1])

			return Ends(
				under,
				before,
				ends.indices
					.filter { ends[it] != it + 1 }
					.map { ends[it] }
					.toIntArray(),
			)
		}
	}
}

/**
 * A block's folders by device (the kernel's, [Device.kernel]) and inode: how a change the watcher saw, which names
 * the folder it happened in by those two numbers, finds the folder. Usually one folder each; a folder bind mounted
 * elsewhere too is two. Each device's folders are held in the order of their inodes, so one is found by halving.
 */
internal class FoldersById private constructor(
	private val on: Map<KernelDev, Sorted>,
) {
	/** How many folders there are. */
	val size: Int get() = on.values.sumOf { it.entries.size }

	/** How many devices and inodes they are of: fewer than there are folders where two are one. */
	val keys: Int get() = on.values.sumOf { it.keys }

	val bytes: Long get() = on.values.sumOf { it.inodes.bytes + 4L * it.entries.size }

	/** The folders that are [id], in the block's order: none where there is none. */
	operator fun get(id: FileId): IntArray = on[id.dev]?.get(id.ino) ?: NONE

	/** A device's folders: the inode of each, in order, and the entry it is. */
	private class Sorted(
		val inodes: Column,
		val entries: IntArray,
	) {
		val keys: Int get() = entries.indices.count { it == 0 || inodes[it] != inodes[it - 1] }

		operator fun get(inode: Long): IntArray {
			var low = 0
			var high = entries.size

			while (low < high) {
				val middle = (low + high) ushr 1

				if (java.lang.Long.compareUnsigned(inodes[middle], inode) < 0)
					low = middle + 1
				else
					high = middle
			}

			val to = (low until entries.size).firstOrNull { inodes[it] != inode } ?: entries.size

			return entries.copyOfRange(low, to)
		}
	}

	companion object {
		private val NONE = IntArray(0)

		/** The folders among [size] entries: [folder] says which are, [device] and [inode] what each is. */
		fun of(
			size: Int,
			folder: (Int) -> Boolean,
			device: (Int) -> KernelDev,
			inode: (Int) -> Long,
		): FoldersById =
			FoldersById(
				(0 until size)
					.filter(folder)
					.groupBy(device)
					.mapValues { (_, folders) ->
						// Folders of one inode stay in the block's order: the sort keeps what it is given.
						val sorted =
							folders.sortedWith {
								one,
								other,
								->
								java.lang.Long.compareUnsigned(inode(one), inode(other))
							}

						Sorted(Column.of(sorted.size) { inode(sorted[it]) }, sorted.toIntArray())
					},
			)
	}
}
