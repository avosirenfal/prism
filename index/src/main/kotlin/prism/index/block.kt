package prism.index

/**
 * A tree of entries, held as columns: one array per thing known of an entry, entry 0 the tree's root, at [root].
 *
 * Entries are in preorder: each comes before everything under it, which follows it at once. So everything under an
 * entry is the range of entries from just after it to its [end], and a folder and all it holds are a slice of every
 * column. Siblings are in the order of their names' bytes, so a tree makes the same block however it was read.
 *
 * Kept, and written to disk: each entry's [parent] (-1 for the root), its name (the names back to back in [names],
 * each from its [nameAt] to the next), its [kinds] (a [Kind]'s ordinal), its inode, the [Device] it is on (an index
 * into [devices]), and when the index first held it ([seen]). Worked out from those as the block is made, and never
 * written: each entry's [end], each name [folded] to lower case, and each name's [stem] length.
 *
 * The numbers are held as narrowly as they allow ([Column], [Ends]): given as arrays a full number wide, which are
 * let go of once the block is made.
 *
 * The root's name is the last level of [root]: empty for `/`, which is the one entry without a name, and never a
 * result of a search.
 */
class Block private constructor(
	val root: Where,
	internal val parent: IntArray,
	internal val nameAt: IntArray,
	internal val names: ByteArray,
	internal val kinds: ByteArray,
	internal val inodes: Column,
	/** Which of [devices] each entry is on. */
	internal val device: IntColumn,
	val devices: List<Device>,
	/** When the index first held each entry, as [Seen] says it. */
	internal val seen: IntColumn,
	private val derived: Derived,
) {
	internal constructor(
		root: Where,
		parent: IntArray,
		nameAt: IntArray,
		names: ByteArray,
		kinds: ByteArray,
		inodes: LongArray,
		device: ShortArray,
		devices: List<Device>,
		seen: IntArray = IntArray(parent.size),
	) : this(
		root,
		parent,
		nameAt,
		names,
		kinds,
		Column.of(inodes.size) { inodes[it] },
		IntColumn.of(device),
		devices,
		IntColumn.of(seen),
		Derived(root, parent, nameAt, names, kinds, inodes.size, device, devices),
	)

	init {
		require(seen.size == size) { "a block's columns are as long as each other" }
	}

	val size: Int get() = parent.size

	/** Where what is under each entry ends: the first entry after it that is not under it. */
	internal val end: Ends get() = derived.end

	/** The names, folded to lower case ([Fold]), at the same offsets as [names]. */
	internal val folded: ByteArray get() = derived.folded

	/** How many bytes of each name are its stem: the name up to its extension ([stemLength]). */
	internal val stem: IntColumn get() = derived.stem

	/** The names of the root's ancestors, from the top: the levels of [root] above the root itself. */
	internal val above: List<ByteArray> get() = derived.above

	/** This block with each entry first held when [seen] says: what the disk said, with what the index knew of it. */
	internal fun seenAs(seen: IntArray): Block =
		Block(
			root,
			parent,
			nameAt,
			names,
			kinds,
			inodes,
			device,
			devices,
			IntColumn.of(seen),
			derived,
		)

	/** What each column takes, held: the ones written, then the ones worked out. */
	internal fun held(): List<Pair<String, Long>> =
		listOf(
			"parent" to 4L * parent.size,
			"nameAt" to 4L * nameAt.size,
			"names" to names.size.toLong(),
			"kinds" to kinds.size.toLong(),
			"inodes" to inodes.bytes,
			"device" to device.column.bytes,
			"seen" to seen.column.bytes,
			"end (worked out)" to end.bytes,
			"folded (worked out)" to folded.size.toLong(),
			"stem (worked out)" to stem.column.bytes,
			"folders by device and inode (worked out)" to folders.bytes,
		)

	/**
	 * What is worked out from a block's columns as it is made, never written, and checked as it is: that the columns
	 * make a tree. Shared by a block and the same block seen otherwise ([seenAs]), which need not work it out again.
	 */
	private class Derived(
		root: Where,
		parent: IntArray,
		nameAt: IntArray,
		names: ByteArray,
		kinds: ByteArray,
		inodes: Int,
		device: ShortArray,
		devices: List<Device>,
	) {
		val end: Ends
		val folded: ByteArray = ByteArray(names.size)
		val stem: IntColumn
		val above: List<ByteArray> = root.levels.dropLast(1)

		init {
			val size = parent.size
			val end = IntArray(size) { it + 1 }
			val stem = ShortArray(size)

			require(size > 0) { "a block holds at least its root" }
			require(
				kinds.size == size && inodes == size && device.size == size &&
					nameAt.size == size + 1,
			) {
				"a block's columns are as long as each other"
			}
			require(nameAt[0] == 0 && nameAt[size] == names.size) {
				"a block's names are back to back"
			}
			require(parent[0] == -1) { "a block's first entry is its root" }
			require(
				java.util.Arrays.equals(names, 0, nameAt[1], root.name, 0, root.name.size),
			) { "a block's root is named as its place is" }
			require(devices.size <= 0xFFFF) { "a block is on at most ${0xFFFF} devices" }

			val open = IntBuilder()

			for (entry in 0 until size) {
				val name = nameAt[entry + 1] - nameAt[entry]
				val least =
					if (entry == 0)
						0
					else
						1

				require(name in least..Short.MAX_VALUE) { "entry $entry's name is ${name}B long" }
				require(kinds[entry] in 0 until KINDS.size) { "entry $entry is of no kind" }
				require((device[entry].toInt() and 0xFFFF) < devices.size) {
					"entry $entry is on no device"
				}

				if (entry > 0) {
					// Preorder: an entry's parent is a folder it is still under.
					var top = open.size - 1

					while (top >= 0 && open[top] != parent[entry])
						top--
					require(top >= 0) { "entry $entry is not under its parent ${parent[entry]}" }
					require(KINDS[kinds[parent[entry]].toInt()] == Kind.Directory) {
						"entry $entry is in something not a folder"
					}
					open.truncate(top + 1)
				}
				open.add(entry)

				Fold.fold(names, nameAt[entry], nameAt[entry + 1], folded, nameAt[entry])
				stem[entry] = stemLength(names, nameAt[entry], nameAt[entry + 1]).toShort()
			}

			for (entry in size - 1 downTo 1)
				end[parent[entry]] = maxOf(end[parent[entry]], end[entry])

			this.end = Ends.of(end)
			this.stem = IntColumn.of(stem)
		}
	}

	internal fun kindOf(entry: Int): Kind = KINDS[kinds[entry].toInt()]

	internal fun deviceOf(entry: Int): Device = devices[device[entry]]

	/**
	 * The block's folders by device (the kernel's, [Device.kernel]) and inode: how a change the watcher saw, which names
	 * the folder it happened in by those two numbers, finds the folder. Made the first time it is asked for. Usually
	 * one folder each; a folder bind mounted elsewhere too is two.
	 */
	internal val folders: FoldersById by lazy {
		FoldersById.of(size, {
			kindOf(it) == Kind.Directory
		}, { deviceOf(it).kernel }, { inodes[it] })
	}

	internal fun entryOf(entry: Int): Entry =
		Entry(whereOf(entry), kindOf(entry), deviceOf(entry), inodes[entry])

	internal fun nameOf(entry: Int): ByteArray =
		names.copyOfRange(
			nameAt[entry],
			nameAt[
				entry +
					1,
			],
		)

	internal fun nameLength(entry: Int): Int = nameAt[entry + 1] - nameAt[entry]

	private fun named(entry: Int, name: ByteArray): Boolean =
		nameLength(entry) == name.size &&
			java.util.Arrays.equals(names, nameAt[entry], nameAt[entry + 1], name, 0, name.size)

	/** The child of [folder] named [name] that is not [hidden], if there is one. */
	internal fun childNamed(folder: Int, name: ByteArray, hidden: Gone): Int? {
		var child = folder + 1

		while (child < end[folder]) {
			if (child !in hidden && named(child, name))
				return child
			child = end[child]
		}

		return null
	}

	/** The children of [folder] that are not [hidden], in order. */
	internal fun childrenOf(folder: Int, hidden: Gone): List<Int> =
		generateSequence(folder + 1) { end[it] }
			.takeWhile { it < end[folder] }
			.filter { it !in hidden }
			.toList()

	/** The entry at [where], which is [root] or under it, unless it is not held or [hidden]. */
	internal fun locate(where: Where, hidden: Gone): Int? {
		if (0 in hidden)
			return null

		return where.levels.drop(root.levels.size).fold<ByteArray, Int?>(0) { at, name ->
			at?.let { childNamed(it, name, hidden) }
		}
	}

	/** Where [entry] is. */
	internal fun whereOf(entry: Int): Where =
		generateSequence(entry) { parent[it].takeIf { it > 0 } }
			.takeWhile { it > 0 }
			.toList()
			.asReversed()
			.fold(root) { where, it -> where.child(nameOf(it)) }

	override fun equals(other: Any?): Boolean =
		other is Block &&
			root == other.root &&
			parent.contentEquals(other.parent) &&
			nameAt.contentEquals(other.nameAt) &&
			names.contentEquals(other.names) &&
			kinds.contentEquals(other.kinds) &&
			inodes.same(other.inodes) &&
			device.column.same(other.device.column) &&
			devices == other.devices &&
			seen.column.same(other.seen.column)

	override fun hashCode(): Int = root.hashCode() * 31 + names.contentHashCode()

	override fun toString(): String = "Block($root, $size entries)"

	internal companion object {
		val KINDS: List<Kind> = Kind.entries

		private const val DOT = '.'.code.toByte()

		/** The bit that is set in a lower case letter of ASCII and not in its capital. */
		private const val CASE = 0x20

		/**
		 * How many bytes of the name from [from] to [to] are its stem: up to its last `.`, or up to `.tar.` where the
		 * last extension follows one (`archive.tar.gz`'s stem is `archive`). A leading `.` is the stem's, so
		 * `.gitignore` is all stem.
		 */
		fun stemLength(name: ByteArray, from: Int, to: Int): Int {
			// Worked out for every entry of every block that is made, so with no number boxed and no text made.
			var dot = to - 1

			while (dot > from && name[dot] != DOT)
				dot--
			if (dot <= from)
				return to - from

			val tar = dot - 4

			val compound =
				tar > from &&
					name[tar] == DOT &&
					(name[tar + 1].toInt() or CASE) == 't'.code &&
					(name[tar + 2].toInt() or CASE) == 'a'.code &&
					(name[tar + 3].toInt() or CASE) == 'r'.code

			return (if (compound) tar else dot) - from
		}
	}
}

/** Builds a [Block], entry by entry, in preorder. */
internal class BlockBuilder(
	private val root: Where,
	/** When the entries added were first seen, unless [add] says otherwise: when they were read ([Seen]). */
	private val stamp: Int = Seen.UNKNOWN,
) {
	private val parent = IntBuilder()
	private val nameAt = IntBuilder().also { it.add(0) }
	private val names = ByteBuilder()
	private val kinds = ByteBuilder()
	private val inodes = LongBuilder()
	private val device = ShortBuilder()
	private val seen = IntBuilder()
	private val devices = LinkedHashMap<Device, Int>()

	/** An entry, under [parent] (-1 for the root): its id. */
	fun add(
		parent: Int,
		name: ByteArray,
		kind: Kind,
		on: Device,
		inode: Long,
		from: Int = 0,
		to: Int = name.size,
		seen: Int = stamp,
	): Int {
		this.parent.add(parent)
		names.add(name, from, to)
		nameAt.add(names.size)
		kinds.add(kind.ordinal.toByte())
		inodes.add(inode)
		device.add(devices.getOrPut(on) { devices.size }.toShort())
		this.seen.add(seen)

		return this.parent.size - 1
	}

	fun built(): Block =
		Block(
			root,
			parent.toArray(),
			nameAt.toArray(),
			names.toArray(),
			kinds.toArray(),
			inodes.toArray(),
			device.toArray(),
			devices.keys.toList(),
			seen.toArray(),
		)
}

/**
 * When the index first held an entry, as a block's [Block.seen] keeps it: the seconds since 1970, unsigned, in an Int
 * (which holds them until 2106). An entry held since its root was first indexed was seen then with everything else,
 * which says nothing of how old it is, so it is [UNKNOWN]; one that turned up after is as new as when it did.
 */
internal object Seen {
	const val UNKNOWN = 0

	fun of(at: java.time.Instant): Int = at.epochSecond.coerceIn(1, 0xFFFFFFFFL).toInt()

	fun instantOf(seen: Int): java.time.Instant? =
		if (seen == UNKNOWN)
			null
		else
			java.time.Instant.ofEpochSecond(seen.toLong() and 0xFFFFFFFFL)
}

/** Which entries of a block are no longer there. */
internal fun interface Gone {
	operator fun contains(entry: Int): Boolean
}

/**
 * Entries no longer there, as ranges: whole subtrees, sorted and apart. Hiding is how an index takes entries out of a
 * block without making the block again; compacting makes it again without them.
 */
internal class Ranges private constructor(
	/** Each range's first entry and the entry after its last, in turn. */
	private val bounds: IntArray,
) : Gone {
	val count: Int get() = bounds.size / 2

	/** How many entries the ranges hold. */
	val entries: Int get() = (0 until count).sumOf { end(it) - start(it) }

	fun start(range: Int): Int = bounds[range * 2]

	fun end(range: Int): Int = bounds[range * 2 + 1]

	override operator fun contains(entry: Int): Boolean {
		val range = after(entry)

		return range < count && start(range) <= entry
	}

	/** The first range that ends after [entry]. */
	fun after(entry: Int): Int {
		var low = 0
		var high = count

		while (low < high) {
			val middle = (low + high) ushr 1

			if (end(middle) <= entry)
				low = middle + 1
			else
				high = middle
		}

		return low
	}

	/**
	 * These and the entries from [from] up to [to], merged where they meet: the ranges before those it meets and those
	 * after them are as they were, and are copied across as they are. A block that many changes are made in has many
	 * ranges, and each change adds one: so this is in proportion to how many there are, and no worse.
	 */
	fun plus(from: Int, to: Int): Ranges {
		// The ranges it meets: from the first that ends at [from] or after it, up to the first that starts after [to].
		val first = firstWhere { end(it) >= from }
		val beyond = firstWhere { start(it) > to }
		val met = beyond - first

		val merged = IntArray(bounds.size - met * 2 + 2)

		bounds.copyInto(merged, 0, 0, first * 2)
		merged[first * 2] =
			if (met > 0)
				minOf(from, start(first))
			else
				from
		merged[first * 2 + 1] =
			if (met > 0)
				maxOf(to, end(beyond - 1))
			else
				to
		bounds.copyInto(merged, first * 2 + 2, beyond * 2, bounds.size)

		return Ranges(merged)
	}

	/** The first range that [holds], which every range after it does too; how many there are, where none does. */
	private inline fun firstWhere(holds: (Int) -> Boolean): Int {
		var low = 0
		var high = count

		while (low < high) {
			val middle = (low + high) ushr 1

			if (holds(middle))
				high = middle
			else
				low = middle + 1
		}

		return low
	}

	/** These and [other] together, merged where they meet: one pass over both. */
	fun plus(other: Ranges): Ranges {
		if (other.count == 0)
			return this
		if (count == 0)
			return other

		val merged = IntArray(bounds.size + other.bounds.size)
		var size = 0
		var mine = 0
		var theirs = 0

		while (mine < count || theirs < other.count) {
			val own = theirs >= other.count || (mine < count && start(mine) <= other.start(theirs))

			val from =
				if (own)
					start(mine)
				else
					other.start(theirs)

			val to =
				if (own)
					end(mine++)
				else
					other.end(theirs++)

			if (size > 0 && from <= merged[size - 1]) {
				merged[size - 1] = maxOf(merged[size - 1], to)
			} else {
				merged[size++] = from
				merged[size++] = to
			}
		}

		return Ranges(merged.copyOf(size))
	}

	companion object {
		val NONE = Ranges(IntArray(0))

		/** The ranges whose first entries and the entries after their last [bounds] says in turn: sorted, and apart. */
		fun of(bounds: IntArray): Ranges =
			if (bounds.isEmpty())
				NONE
			else
				Ranges(bounds)
	}
}

/**
 * The ranges of a block as they are added to, many times over: what [Ranges] holds, kept so that one more costs no
 * more however many there are. An index has a great many changes made to it at once as its file is read, each of
 * which takes a tree out of the block it was in; a set of ranges made anew for each is the whole set copied each time.
 *
 * It is changed, and is its maker's alone: what is read of it elsewhere is the [Ranges] it comes to ([ranges]).
 */
internal class Hides(
	from: Ranges,
) : Gone {
	/** What these were as they began, while nothing has been added: given back as it is, where nothing is. */
	private var untouched: Ranges? = from

	/** Each range's first entry, and the entry after its last. */
	private val ends = java.util.TreeMap<Int, Int>()

	init {
		for (range in 0 until from.count)
			ends[from.start(range)] = from.end(range)
	}

	override operator fun contains(entry: Int): Boolean =
		ends.floorEntry(entry)?.let { it.value > entry } == true

	/** The entries from [from] up to [to] added, merged with the ranges they meet. */
	fun hide(from: Int, to: Int) {
		// The range that starts before and reaches it, and every range that starts in it or at its end: one, with it.
		val before = ends.floorEntry(from)?.takeIf { it.value >= from }
		val met = ends.subMap(from, true, to, true)
		val reach = maxOf(to, before?.value ?: to, met.values.maxOrNull() ?: to)

		met.clear()
		ends[before?.key ?: from] = reach
		untouched = null
	}

	/** These, as ranges that are no longer added to. */
	fun ranges(): Ranges =
		untouched
			?: Ranges.of(
				IntArray(ends.size * 2).also { bounds ->
					ends.entries.forEachIndexed { at, range ->
						bounds[at * 2] = range.key
						bounds[at * 2 + 1] = range.value
					}
				},
			)
}
