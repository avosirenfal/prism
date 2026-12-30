package prism.index

import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdDecompressCtx
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReferenceArray
import java.util.stream.IntStream
import prime.coroutines.attempted
import prime.coroutines.or

/*
 * How a block holds its entries: in the order they are in, cut into chunks of [Chunks.EACH] entries, each chunk
 * packed alone, so that any one is read without the others. An index is held packed, and takes a tenth of what its
 * columns take as arrays; what reads it unpacks a chunk at a time, and lets go of it.
 *
 * What is known of a chunk's entries is packed as several streams, each read only by what needs it:
 *
 *  - its shape: how long each name is, how deep each entry is against the one before, each one's kind, and for a
 *    folder how many entries are under it;
 *  - its names, folded to lower case, back to back: what nearly every search looks in;
 *  - what folding changed: each byte of the names as they are, xored with the same byte folded, which is nothing
 *    at all for a chunk of names with no capital in them, and exact whatever the bytes are;
 *  - when each entry was first seen, and which device each is on;
 *  - each entry's inode.
 *
 * Nothing is supposed of any number: each is written in as many bytes as it needs, entry by entry, so an inode that
 * needs 64 bits costs its own entry more, and no other.
 *
 * Entries being in the order of their paths, a chunk starts somewhere inside some folders. Which those are, and what
 * each is named, is kept with the chunk, unpacked ([Chunks.Head]): so a walk starts at any chunk knowing where it
 * is, an entry's path is read from its own chunk alone, and the child of a folder is found by its name among the
 * chunks the folder spans without unpacking them.
 */

/** A block's columns as arrays, each entry's at its index: what a block is made from, and gives back whole. */
internal class Columns(
	/** Each entry's parent; -1 for the root, which is entry 0. */
	val parent: IntArray,
	/** Where each name starts in [names]: one more than there are entries, the last where they end. */
	val nameAt: IntArray,
	val names: ByteArray,
	/** Each entry's [Kind], as its ordinal. */
	val kinds: ByteArray,
	val inodes: LongArray,
	/** Which of the block's devices each entry is on. */
	val device: ShortArray,
	/** When the index first held each entry ([Seen]). */
	val seen: IntArray,
) {
	val size: Int get() = parent.size

	fun same(other: Columns): Boolean =
		parent.contentEquals(other.parent) &&
			nameAt.contentEquals(other.nameAt) &&
			names.contentEquals(other.names) &&
			kinds.contentEquals(other.kinds) &&
			inodes.contentEquals(other.inodes) &&
			device.contentEquals(other.device) &&
			seen.contentEquals(other.seen)
}

/** A block's entries, packed in chunks of [EACH]: [size] of them. */
internal class Chunks private constructor(
	val size: Int,
	/** Each chunk, in turn: what the index's file holds of a block, byte for byte. */
	val packed: List<Packed>,
) {
	/** How many chunks there are. */
	val count: Int get() = packed.size

	/** One chunk, packed: a stream for each thing known of its entries, and where it starts ([Head]). */
	class Packed(
		val head: Head,
		val shape: ByteArray,
		val names: ByteArray,
		/** Nothing, where folding changed nothing: the names are then the folded ones. */
		val case: ByteArray,
		/** Nothing, where every entry was seen when its root was ([Seen.UNKNOWN]): most chunks. */
		val seen: ByteArray,
		/** Nothing, where every entry is on the block's first device: most chunks. */
		val device: ByteArray,
		val inodes: ByteArray,
	)

	/**
	 * Where a chunk starts: its first entry and every folder that entry is in, from the block's root down, the first
	 * entry itself the last. For each, which entry it is, where what is under it ends, and its name as it is.
	 */
	class Head(
		val entries: IntArray,
		val ends: IntArray,
		val names: List<ByteArray>,
	) {
		/** How deep the chunk's first entry is: the root is at 0. */
		val depth: Int get() = entries.size - 1

		val bytes: Long get() = 8L * entries.size + names.sumOf { it.size.toLong() }
	}

	/** Where the [chunk]th chunk starts. */
	fun head(chunk: Int): Head = packed[chunk].head

	/**
	 * The [chunk]th chunk, read into [into], which is whoever reads it's alone: what goes through every chunk reads
	 * each into the same one, and so makes nothing.
	 */
	fun read(chunk: Int, into: Chunk): Chunk =
		into.also { it.fill(chunk * EACH, minOf(EACH, size - chunk * EACH), packed[chunk]) }

	/**
	 * Whether the names of the [chunk]th chunk, folded, hold every one of [needles] somewhere: across two names as
	 * well as in one, so what this says no to has no entry that any of them is in, and what it says yes to may have
	 * none. Only the names are unpacked, into [into], which keeps them: [read] of the same chunk into it next does
	 * not unpack them again. Until then nothing else of [into] is to be read.
	 */
	fun holds(chunk: Int, needles: Array<ByteArray>, into: Chunk): Boolean =
		into.holds(packed[chunk], needles)

	/**
	 * Every place [needle] is at in the names of the [chunk]th chunk, folded, as [Chunk.places] writes them to
	 * [places]. The names are unpacked into [into] and kept there, as [holds] keeps them.
	 */
	fun places(chunk: Int, needle: ByteArray, places: IntArray, into: Chunk): Int =
		into.also { it.named(packed[chunk]) }.places(needle, places)

	/** The last chunks asked for by [holding], each where its number puts it. */
	private val lately = AtomicReferenceArray<Chunk?>(minOf(SLOTS, count))

	/**
	 * The chunk that holds [entry], all of it read, and never changed: for what asks about one entry and then about
	 * another near it. The last few asked for are kept, so going from an entry to the next costs nothing, and going
	 * all over the block costs a chunk read each time.
	 */
	fun holding(entry: Int): Chunk {
		val chunk = entry / EACH
		val slot = chunk % lately.length()

		return lately[slot]?.takeIf { it.first == chunk * EACH }
			?: read(chunk, Chunk(minOf(EACH, size - chunk * EACH))).whole().also {
				lately[slot] =
					it
			}
	}

	/**
	 * The child of [folder] named [name], if it has one. Children are in the order of their names, and so are the
	 * chunks a folder spans by which child each starts in or under, which each chunk's [Head] says: so the chunk the
	 * child is in is found by halving, and the child itself is in a head, if it spans chunks, or in one chunk.
	 */
	fun childNamed(folder: Int, name: ByteArray): Int? {
		val own = holding(folder)
		val end = own.end[folder - own.first]

		if (end == folder + 1)
			return null

		// A child is one level below the folder: the level every chunk that starts under the folder has in its head.
		val level = own.depth[folder - own.first] + 1
		val last = (end - 1) / EACH
		var low = folder / EACH + 1
		var high = last + 1

		while (low < high) {
			val middle = (low + high) ushr 1

			if (java.util.Arrays.compareUnsigned(head(middle).names[level], name) < 0)
				low = middle + 1
			else
				high = middle
		}

		if (low <= last && head(low).names[level].contentEquals(name))
			return head(low).entries[level]

		// Not one a chunk starts in or under: all of it is in the chunk before the first that starts after it.
		val within =
			if (low - 1 == folder / EACH)
				own
			else
				holding((low - 1) * EACH)
		val names = within.original
		// Only what is under the folder is looked at, and of that only its children, one after another in the order
		// of their names, up to the first named after what is sought: not the whole chunk, which a name that is not
		// there would otherwise cost.
		val to = minOf(within.count, end - within.first)
		var at = maxOf(0, folder + 1 - within.first)

		while (at < to) {
			if (within.parent[at] != folder) {
				at++
				continue
			}

			val order =
				java.util.Arrays.compareUnsigned(
					names,
					within.nameAt[at],
					within.nameAt[at + 1],
					name,
					0,
					name.size,
				)

			when {
				order == 0 -> return within.first + at
				order > 0 -> return null
				else -> at = within.end[at] - within.first
			}
		}

		return null
	}

	/**
	 * These, once they are found to be a tree at [root], on some of [devices] devices: what every block is made of,
	 * whether its chunks were packed here or read from a file, so that nothing reads a block that is not one. Every
	 * chunk is read, all of it, and gone through once: that each starts where the one before it left off, in the
	 * folders it says it starts in; that an entry is in a folder, one level under it, and named after the one before
	 * it there; and that what is under each ends where it is said to.
	 */
	fun checked(root: Where, devices: Int): Chunks =
		also {
			attempted { Checking(root, devices).run() }.or { wrong ->
				throw when (wrong) {
					is IllegalArgumentException -> wrong
					// Streams that are not what the chunks' own writing makes: read past their end, or into no array.
					is RuntimeException ->
						IllegalArgumentException("a block's chunks do not read: $wrong", wrong)
					else -> wrong
				}
			}
		}

	/**
	 * One going through of every chunk, to check them ([checked]): the folders it is in, as a stack by depth, with
	 * what is known of the last entry at each. It is changed as it goes, and is one call's.
	 */
	private inner class Checking(
		private val root: Where,
		private val devices: Int,
	) {
		private var open = IntArray(Chunk.OPEN)
		private var ends = IntArray(Chunk.OPEN)
		private var folder = BooleanArray(Chunk.OPEN)

		/** Where in the chunk being read the last entry at each depth is; -1 where it was in a chunk before it. */
		private var within = IntArray(Chunk.OPEN) { -1 }

		/** The name of the last entry at each depth that was in a chunk before this one; null where there is none yet. */
		private var named = arrayOfNulls<ByteArray>(Chunk.OPEN)

		/** How deep the entry before is. */
		private var deep = -1

		/** Room to fold a chunk's names in again. */
		private var again = ByteArray(0)

		fun run() {
			require(size > 0) { "a block holds at least its root" }
			require(packed.size == (size + EACH - 1) / EACH) {
				"a block of $size entries in ${packed.size} chunks"
			}

			val chunk = Chunk(EACH)

			for (which in packed.indices) {
				read(which, chunk)
				lengths(chunk, packed[which])
				folding(chunk)
				for (at in 0 until chunk.count) {
					entry(chunk, at)
					if (at == 0)
						started(chunk, packed[which].head)
				}

				// What is still open is known by its name from here on, the chunk it was read from being let go.
				for (level in 0..deep)
					if (within[level] >= 0) {
						named[level] = chunk.nameOf(within[level])
						within[level] = -1
					}
			}

			for (level in 0..deep)
				require(ends[level] == size) { "a folder ends past its block" }
		}

		/** That the chunk's streams are as long as its shape says, before any is read into arrays as long. */
		private fun lengths(chunk: Chunk, packed: Packed) {
			val names = chunk.nameAt[chunk.count]

			for (at in 0 until chunk.count) {
				val entry = chunk.first + at
				val least =
					if (entry == 0)
						0
					else
						1

				require(chunk.nameLength(at) in least..Short.MAX_VALUE) {
					"entry $entry's name is ${chunk.nameLength(at)}B long"
				}
				require(chunk.kinds[at] in 0 until Block.KINDS.size) { "entry $entry is of no kind" }
			}
			require(Zstd.getFrameContentSize(packed.names) == names.toLong()) {
				"a chunk's names are not as long as said"
			}
			require(
				packed.case.isEmpty() || Zstd.getFrameContentSize(packed.case) == names.toLong(),
			) {
				"what folding changed of a chunk's names is not as long as they are"
			}
		}

		/** That the names a search looks in are the names as they are, folded: what is found is what is then shown. */
		private fun folding(chunk: Chunk) {
			val length = chunk.nameAt[chunk.count]
			val original = chunk.original

			if (again.size < length)
				again = ByteArray(length)
			for (at in 0 until chunk.count)
				Fold.fold(original, chunk.nameAt[at], chunk.nameAt[at + 1], again, chunk.nameAt[at])
			require(java.util.Arrays.equals(again, 0, length, chunk.folded, 0, length)) {
				"a chunk's names, folded, are not its names folded"
			}
		}

		private fun entry(chunk: Chunk, at: Int) {
			val entry = chunk.first + at
			val depth = chunk.depth[at]
			val end = chunk.end[at]

			if (entry == 0) {
				require(depth == 0) { "a block's first entry is its root" }
				require(chunk.nameOf(0).contentEquals(root.name)) {
					"a block's root is named as its place is"
				}
				require(end == size) { "a block is its root and what is under it" }
			} else {
				require(depth in 1..deep + 1) { "entry $entry is $depth deep, after one $deep deep" }
				require(folder[depth - 1]) { "entry $entry is in something not a folder" }

				// What was open as deep or deeper ends here, and what it is in goes on.
				for (level in depth..deep)
					require(ends[level] == entry) {
						"what is under an entry does not end where it is said to"
					}
				require(
					end > entry && end <= ends[depth - 1],
				) { "entry $entry ends outside its folder" }

				// The one before it in its folder is named before it, as a child is found by its name among them.
				val before = within[depth]
				val names = chunk.original

				val order =
					when {
						before >= 0 ->
							java.util.Arrays.compareUnsigned(
								names,
								chunk.nameAt[before],
								chunk.nameAt[before + 1],
								names,
								chunk.nameAt[at],
								chunk.nameAt[at + 1],
							)
						else ->
							named[depth]?.let {
								java.util.Arrays.compareUnsigned(
									it,
									0,
									it.size,
									names,
									chunk.nameAt[at],
									chunk.nameAt[at + 1],
								)
							} ?: -1
					}

				require(
					order < 0,
				) { "entry $entry is not named after the one before it in its folder" }
			}
			require(chunk.kinds[at] == DIRECTORY || end == entry + 1) {
				"entry $entry holds entries, and is no folder"
			}
			require(chunk.device(at) < devices) { "entry $entry is on no device" }
			chunk.inode(at)

			if (depth + 2 > open.size)
				grow()
			open[depth] = entry
			ends[depth] = end
			folder[depth] = chunk.kinds[at] == DIRECTORY
			within[depth] = at
			// Nothing is in it yet: what was last a level down was in another folder.
			within[depth + 1] = -1
			named[depth + 1] = null
			deep = depth
		}

		/**
		 * That the chunk starts where it says it does: its head, which it was unpacked by, against the folders its
		 * first entry has just been found to be in, the entry itself the last of them.
		 */
		private fun started(chunk: Chunk, head: Head) {
			require(
				head.entries.size == deep + 1 && head.ends.size == deep + 1 &&
					head.names.size == deep + 1,
			) {
				"a chunk's start is not as deep as its first entry"
			}

			for (level in 0..deep) {
				val name =
					if (level == deep)
						chunk.nameOf(0)
					else
						named[level]

				require(
					head.entries[level] == open[level] && head.ends[level] == ends[level] &&
						name != null && head.names[level].contentEquals(name),
				) { "a chunk does not start in the folders it says" }
			}
		}

		private fun grow() {
			val room = open.size * 2

			open = open.copyOf(room)
			ends = ends.copyOf(room)
			folder = folder.copyOf(room)
			within = within.copyOf(room).also { it.fill(-1, room / 2, room) }
			named = named.copyOf(room)
		}
	}

	/** These, with each entry first seen when [seen] says: everything else is shared with these. */
	fun seenAs(seen: IntArray): Chunks {
		require(seen.size == size) { "a block's columns are as long as each other" }

		return Chunks(
			size,
			packed.mapIndexed { chunk, it ->
				Packed(
					it.head,
					it.shape,
					it.names,
					it.case,
					seenPacked(seen, chunk * EACH, minOf(size, (chunk + 1) * EACH)),
					it.device,
					it.inodes,
				)
			},
		)
	}

	/** Every entry, as arrays: all of it unpacked at once, for what writes it out or measures it. */
	fun columns(): Columns {
		val parent = IntArray(size)
		val nameAt = IntArray(size + 1)
		val names = ByteBuilder()
		val kinds = ByteArray(size)
		val inodes = LongArray(size)
		val device = ShortArray(size)
		val seen = IntArray(size)
		val chunk = Chunk(EACH)

		for (which in 0 until count) {
			read(which, chunk)

			val first = chunk.first

			for (at in 0 until chunk.count) {
				parent[first + at] = chunk.parent[at]
				nameAt[first + at + 1] = names.size + chunk.nameAt[at + 1]
				inodes[first + at] = chunk.inode(at)
				device[first + at] = chunk.device(at).toShort()
				seen[first + at] = chunk.seen(at)
			}
			chunk.kinds.copyInto(kinds, first, 0, chunk.count)
			names.add(chunk.original, 0, chunk.nameAt[chunk.count])
		}

		return Columns(parent, nameAt, names.toArray(), kinds, inodes, device, seen)
	}

	/** How many bytes each stream takes, packed, over every chunk; and the heads, which are not packed. */
	fun held(): List<Pair<String, Long>> {
		fun all(stream: (Packed) -> ByteArray): Long = packed.sumOf { stream(it).size.toLong() }

		return listOf(
			"names, folded" to all { it.names },
			"what folding changed" to all { it.case },
			"shape" to all { it.shape },
			"first seen" to all { it.seen },
			"devices" to all { it.device },
			"inodes" to all { it.inodes },
			"where each chunk starts" to packed.sumOf { it.head.bytes },
		)
	}

	companion object {
		/** How many entries a chunk holds, but the last, which holds what is left. */
		const val EACH = 4096

		/** [size] entries as the chunks [packed] say they are: not yet [checked], which what holds them must be. */
		fun read(size: Int, packed: List<Packed>): Chunks = Chunks(size, packed)

		const val LEVEL = 3

		/** How many chunks are kept read for [holding]. */
		private const val SLOTS = 8

		/** The fewest chunks worth packing on every core. */
		private const val MANY = 8

		internal val DIRECTORY = Kind.Directory.ordinal.toByte()

		/**
		 * [columns] packed, which are a tree's in preorder: [end] is where what is under each entry ends, and
		 * [folded] the names folded, at the same places.
		 */
		fun of(columns: Columns, end: IntArray, folded: ByteArray): Chunks {
			val size = columns.size
			val depth = IntArray(size)

			for (entry in 1 until size)
				depth[entry] = depth[columns.parent[entry]] + 1

			val chunks = IntStream.range(0, (size + EACH - 1) / EACH)

			return Chunks(
				size,
				(
					if (size > MANY * EACH)
						chunks.parallel()
					else
						chunks
				).mapToObj { chunk ->
					val from = chunk * EACH
					val to = minOf(size, from + EACH)

					Packed(
						headOf(columns, end, from),
						shapePacked(columns, end, depth, from, to),
						pack(folded, columns.nameAt[from], columns.nameAt[to]),
						casePacked(columns.names, folded, columns.nameAt[from], columns.nameAt[to]),
						seenPacked(columns.seen, from, to),
						devicePacked(columns.device, from, to),
						pack(
							ByteBuilder().also { out ->
								for (entry in from until to)
									out.signed(
										columns.inodes[entry] -
											(
												if (entry == from)
													0
												else
													columns.inodes[entry - 1]
											),
									)
							},
						),
					)
				}.toList(),
			)
		}

		private fun headOf(columns: Columns, end: IntArray, entry: Int): Head {
			val path =
				generateSequence(entry) { columns.parent[it].takeIf { parent -> parent >= 0 } }
					.toList()
					.asReversed()

			return Head(
				IntArray(path.size) { path[it] },
				IntArray(path.size) { end[path[it]] },
				path.map { columns.names.copyOfRange(columns.nameAt[it], columns.nameAt[it + 1]) },
			)
		}

		/** Each kind of thing together, the entries' in turn: alike is beside alike, which packs smaller. */
		private fun shapePacked(
			columns: Columns,
			end: IntArray,
			depth: IntArray,
			from: Int,
			to: Int,
		): ByteArray {
			val out = ByteBuilder()

			for (entry in from until to)
				out.number((columns.nameAt[entry + 1] - columns.nameAt[entry]).toLong())
			// How deep the first is, the head says.
			for (entry in from + 1 until to)
				out.signed((depth[entry] - depth[entry - 1]).toLong())
			out.add(columns.kinds, from, to)
			for (entry in from until to)
				if (columns.kinds[entry] == DIRECTORY)
					out.number((end[entry] - entry - 1).toLong())

			return pack(out)
		}

		private fun casePacked(
			names: ByteArray,
			folded: ByteArray,
			from: Int,
			to: Int,
		): ByteArray {
			if (java.util.Arrays.equals(names, from, to, folded, from, to))
				return NOTHING

			return pack(
				ByteArray(to - from) {
					(
						names[from + it].toInt() xor
							folded[from + it].toInt()
					).toByte()
				},
			)
		}

		private fun seenPacked(seen: IntArray, from: Int, to: Int): ByteArray =
			if ((from until to).all { seen[it] == Seen.UNKNOWN })
				NOTHING
			else
				pack(
					ByteBuilder().also { out ->
						for (entry in from until to)
							out.signed(
								(
									seen[entry] - (
										if (entry == from)
											0
										else
											seen[entry - 1]
									)
								).toLong(),
							)
					},
				)

		private fun devicePacked(device: ShortArray, from: Int, to: Int): ByteArray =
			if ((from until to).all { device[it] == FIRST })
				NOTHING
			else
				pack(
					ByteBuilder().also { out ->
						for (entry in from until to)
							out.number(device[entry].toLong() and 0xFFFF)
					},
				)

		private const val FIRST: Short = 0

		private fun pack(bytes: ByteBuilder): ByteArray = Zstd.compress(bytes.toArray(), LEVEL)

		private fun pack(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): ByteArray =
			Zstd.compress(bytes.copyOfRange(from, to), LEVEL)

		private val NOTHING = ByteArray(0)

		/** A number that is not negative, in as many bytes as it needs: seven bits a byte, the least first. */
		private fun ByteBuilder.number(value: Long) {
			var left = value

			while (left and 0x7FL.inv() != 0L) {
				add((left or 0x80).toByte())
				left = left ushr 7
			}
			add(left.toByte())
		}

		/** A number of either sign, the small ones of both in few bytes. */
		private fun ByteBuilder.signed(value: Long) = number((value shl 1) xor (value shr 63))
	}
}

/**
 * A chunk of a block's entries, unpacked: the entries from [first], [count] of them, each known by how far it is
 * from the first. Its shape is read as it is filled; its names, what folding changed of them, and its numbers are
 * each read when first asked for, so that what looks only at names never unpacks an inode.
 *
 * It is filled again and again by whoever goes through a block's chunks ([Chunks.read]), and is theirs alone, which
 * is the one way a search of a million entries makes no million arrays. One given out by [Chunks.holding] is read
 * whole first, and never filled again.
 */
internal class Chunk(
	room: Int,
) : Names {
	/** Which entry of the block the first is. */
	var first = 0
		private set

	var count = 0
		private set

	/** Where each name starts in [folded] and [original]: one more than there are entries. */
	val nameAt = IntArray(room + 1)

	/** Each entry's [Kind], as its ordinal. */
	val kinds = ByteArray(room)

	/** Each entry's parent, as an entry of the block: -1 for the block's root. */
	val parent = IntArray(room)

	/** How deep each entry is: the block's root is at 0. */
	val depth = IntArray(room)

	/** Where what is under each entry ends, as an entry of the block. */
	val end = IntArray(room)

	private var packed: Chunks.Packed? = null
	private var names = NOTHING
	private var cased = NOTHING
	private var seens = NO_INTS
	private var devices = NO_SHORTS
	private var inodes = NO_LONGS
	private var named = false
	private var told = false
	private var stamped = false
	private var numbered = false

	/** The entry open at each depth, as the shape is read. */
	private var open = IntArray(OPEN)

	/** Where reading has got to, in what is being unpacked. */
	private var cursor = 0

	/** How many bytes the stream last unpacked is. */
	private var length = 0

	/** How many bytes of names are read, while they are ([named]): what is looked through for what a search is after. */
	private var nameBytes = 0

	/** The names, folded to lower case, back to back. */
	override val folded: ByteArray
		get() {
			if (!named)
				name()

			return names
		}

	/** The names as they are, at the same places as [folded]. */
	override val original: ByteArray
		get() {
			if (!told)
				tell()

			return cased
		}

	fun nameLength(at: Int): Int = nameAt[at + 1] - nameAt[at]

	fun kind(at: Int): Kind = Block.KINDS[kinds[at].toInt()]

	/** When the index first held the entry ([Seen]). */
	fun seen(at: Int): Int {
		if (!stamped)
			stamp()

		return seens[at]
	}

	/** Which of the block's devices the entry is on. */
	fun device(at: Int): Int {
		if (!stamped)
			stamp()

		return devices[at].toInt() and 0xFFFF
	}

	fun inode(at: Int): Long {
		if (!numbered)
			number()

		return inodes[at]
	}

	/** How many bytes of the entry's name are its stem ([Block.stemLength]). */
	fun stem(at: Int): Int = Block.stemLength(folded, nameAt[at], nameAt[at + 1])

	fun nameOf(at: Int): ByteArray = original.copyOfRange(nameAt[at], nameAt[at + 1])

	/** This, with everything of it read: what may then be read from any thread. */
	fun whole(): Chunk =
		also {
			folded
			original
			seen(0)
			inode(0)
		}

	/**
	 * Whether the names [packed] holds, folded, hold every one of [needles] somewhere ([Chunks.holds]). The names are
	 * read for it, and are still there for a [fill] of the same chunk; nothing else of that chunk is here until then.
	 */
	fun holds(packed: Chunks.Packed, needles: Array<ByteArray>): Boolean {
		named(packed)
		for (needle in needles)
			if (!Sought.holds(names, nameBytes, needle))
				return false

		return true
	}

	/** The names [packed] holds, folded, read: nothing else of that chunk is here until a [fill] of it. */
	fun named(packed: Chunks.Packed) {
		if (this.packed === packed && named)
			return

		// How long the names are is in their shape, which is not read; what packed them says it too.
		val length = Zstd.getFrameContentSize(packed.names).toInt()

		this.packed = packed
		told = false
		stamped = false
		numbered = false
		named = false
		if (names.size < length)
			names = ByteArray(roomFor(length))
		require(unpack(packed.names, names, length) == length) {
			"a chunk's names are not as long as said"
		}
		nameBytes = length
		named = true
	}

	/**
	 * Every place [needle] is at in the names, folded, which are read ([holds], or a [fill] and then [folded]): how
	 * many, written to [into] in order, or -1 where there are more than it has room for ([Sought.places]). A place is
	 * where in [folded] it starts, and may be the end of one name and the start of the next.
	 */
	fun places(needle: ByteArray, into: IntArray): Int {
		check(named) { "a chunk's names are looked through once they are read" }

		return Sought.places(names, nameBytes, needle, into)
	}

	/** This as the chunk of [count] entries from [first] that [packed] holds, its shape read. */
	fun fill(first: Int, count: Int, packed: Chunks.Packed) {
		// Its names may be here already, read to see whether they hold what a search is after ([holds]).
		named = named && this.packed === packed
		this.first = first
		this.count = count
		this.packed = packed
		told = false
		stamped = false
		numbered = false

		val raw = unpacked(packed.shape)
		val head = packed.head
		var offset = 0

		// Read with where it has got to kept here, and a number of one byte, as nearly all are, read as that byte:
		// this is gone through for every entry of every chunk a search reads.
		var read = 0

		nameAt[0] = 0
		for (at in 0 until count) {
			val byte = raw[read++].toInt()

			offset +=
				if (byte >= 0) {
					byte
				} else {
					cursor = read - 1
					number(raw).toInt().also { read = cursor }
				}
			nameAt[at + 1] = offset
		}

		var deep = head.depth

		if (open.size <= deep)
			open = open.copyOf(maxOf(open.size * 2, deep + 1))
		head.entries.copyInto(open)
		for (at in 0 until count) {
			if (at > 0) {
				val byte = raw[read++].toInt()

				deep +=
					if (byte >= 0) {
						(byte ushr 1) xor -(byte and 1)
					} else {
						cursor = read - 1
						signed(raw).toInt().also { read = cursor }
					}
			}
			if (deep == open.size)
				open = open.copyOf(open.size * 2)
			depth[at] = deep
			parent[at] =
				if (deep == 0)
					-1
				else
					open[deep - 1]
			open[deep] = first + at
		}

		System.arraycopy(raw, read, kinds, 0, count)
		cursor = read + count
		for (at in 0 until count)
			end[at] =
				first + at + 1 +
				(
					if (kinds[at] == Chunks.DIRECTORY)
						number(raw).toInt()
					else
						0
				)
		ended()
	}

	/**
	 * That the stream just read was as long as what was read of it. One that is shorter was read on into whatever
	 * these bytes held before, which is different each time: so it is no stream of a chunk, whatever it read as.
	 */
	private fun ended() =
		require(cursor == length) {
			"a chunk's stream is ${length}B, and $cursor were read of it"
		}

	private fun source(): Chunks.Packed =
		checkNotNull(packed) {
			"a chunk is read once it is filled"
		}

	private fun name() {
		val length = nameAt[count]

		if (names.size < length)
			names = ByteArray(roomFor(length))
		require(unpack(source().names, names, length) == length) {
			"a chunk's names are not as long as said"
		}
		nameBytes = length
		named = true
	}

	private fun tell() {
		val folded = folded
		val case = source().case
		val length = nameAt[count]

		if (case.isEmpty()) {
			cased = folded
		} else {
			// Never the folded names' own array, which it may have been for the chunk before.
			if (cased.size < length || cased === folded)
				cased = ByteArray(roomFor(length))
			require(unpack(case, cased, length) == length) {
				"what folding changed of a chunk's names is not as long as they are"
			}
			for (at in 0 until length)
				cased[at] = (cased[at].toInt() xor folded[at].toInt()).toByte()
		}
		told = true
	}

	private fun stamp() {
		if (seens.size < count) {
			seens = IntArray(nameAt.size - 1)
			devices = ShortArray(nameAt.size - 1)
		}

		if (source().seen.isEmpty()) {
			seens.fill(Seen.UNKNOWN, 0, count)
		} else {
			val seen = unpacked(source().seen)
			var last = 0

			cursor = 0
			for (at in 0 until count) {
				last += signed(seen).toInt()
				seens[at] = last
			}
			ended()
		}

		if (source().device.isEmpty()) {
			devices.fill(0, 0, count)
		} else {
			val device = unpacked(source().device)

			cursor = 0
			for (at in 0 until count)
				devices[at] = number(device).toShort()
			ended()
		}
		stamped = true
	}

	private fun number() {
		if (inodes.size < count)
			inodes = LongArray(nameAt.size - 1)

		val raw = unpacked(source().inodes)
		var last = 0L

		cursor = 0
		for (at in 0 until count) {
			last += signed(raw)
			inodes[at] = last
		}
		ended()
		numbered = true
	}

	/** [packed], unpacked into this thread's own bytes, which are given: [length] of them are it. */
	private fun unpacked(packed: ByteArray): ByteArray =
		RAW.get().also { length = unpack(packed, it, it.size) }

	/** The number at the cursor of [raw], which moves past it ([Chunks]' own writing of one). */
	private fun number(raw: ByteArray): Long {
		var byte = raw[cursor++].toLong()
		var value = byte and 0x7F
		var shift = 7

		while (byte < 0) {
			byte = raw[cursor++].toLong()
			value = value or ((byte and 0x7F) shl shift)
			shift += 7
		}

		return value
	}

	private fun signed(raw: ByteArray): Long =
		number(raw).let { (it ushr 1) xor -(it and 1) }

	companion object {
		/** How many folders deep there is room for before more is made. */
		const val OPEN = 64

		private val NOTHING = ByteArray(0)
		private val NO_INTS = IntArray(0)
		private val NO_SHORTS = ShortArray(0)
		private val NO_LONGS = LongArray(0)

		/**
		 * Where each thread unpacks a stream of numbers to read them out of: as long as the longest any chunk has,
		 * which is its inodes', ten bytes each at most, or its shape, which is less.
		 */
		private val RAW: ThreadLocal<ByteArray> =
			ThreadLocal.withInitial {
				ByteArray(
					Chunks.EACH * 16,
				)
			}

		/** Room for [length] bytes of names and some more, so that the next chunk's likely fit too. */
		private fun roomFor(length: Int): Int = length + length / 4 + 64

		/**
		 * What zstd unpacks with, each lent to one unpacking at a time and then given back: making one for each of the
		 * several streams of each chunk costs as much as unpacking a short one does. As many are made as ever unpack
		 * at once, which is as many as there are threads that read.
		 */
		private val IDLE = ConcurrentLinkedQueue<ZstdDecompressCtx>()

		/** [packed], unpacked into [into], which has room for [most] bytes of it: how many bytes it was. */
		private fun unpack(packed: ByteArray, into: ByteArray, most: Int): Int {
			val with = IDLE.poll() ?: ZstdDecompressCtx()

			return try {
				with.decompressByteArray(into, 0, most, packed, 0, packed.size)
			} finally {
				IDLE.offer(with)
			}
		}
	}
}
