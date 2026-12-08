package prism.index

/**
 * A tree of entries: entry 0 the tree's root, at [root], and everything under it.
 *
 * Entries are in preorder: each comes before everything under it, which follows it at once. So everything under an
 * entry is the range of entries from just after it to where it ends ([endOf]). Siblings are in the order of their
 * names' bytes, no two named alike, so a tree makes the same block however it was read, and entries are in the order
 * of their paths.
 *
 * Known of each entry, and written to disk: its parent, its name, its [Kind], its inode, the [Device] it is on (one
 * of [devices]), and when the index first held it ([Seen]). A block is made from those as arrays ([Columns]), checked
 * to be a tree, and then held packed, a chunk of entries at a time ([Chunks]): what goes through every entry reads a
 * chunk after another ([each]), and what asks about one entry reads the chunk it is in ([holding]).
 *
 * The root's name is the last level of [root]: empty for `/`, which is the one entry without a name, and never a
 * result of a search.
 */
class Block private constructor(
	val root: Where,
	val devices: List<Device>,
	internal val chunks: Chunks,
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
		devices,
		packed(root, Columns(parent, nameAt, names, kinds, inodes, device, seen), devices),
	)

	val size: Int get() = chunks.size

	/** The names of the root's ancestors, from the top: the levels of [root] above the root itself. */
	internal val above: List<ByteArray> = root.levels.dropLast(1)

	/** This block with each entry first held when [seen] says: what the disk said, with what the index knew of it. */
	internal fun seenAs(seen: IntArray): Block = Block(root, devices, chunks.seenAs(seen))

	/** Every entry's columns, as arrays: the block unpacked whole. */
	internal fun columns(): Columns = chunks.columns()

	/** What the block takes, held: each stream of its chunks, and what is worked out of them. */
	internal fun held(): List<Pair<String, Long>> =
		chunks.held() + ("folders by device and inode (worked out)" to folders.bytes)

	/** The chunk [entry] is in, all of it read ([Chunks.holding]): the entry is its [Chunk.first] and some. */
	internal fun holding(entry: Int): Chunk = chunks.holding(entry)

	/** Every chunk in turn, read into one chunk that is [read]'s for as long as it is given it. */
	internal inline fun each(read: (Chunk) -> Unit) {
		val chunk = Chunk(Chunks.EACH)

		for (which in 0 until chunks.count)
			read(chunks.read(which, chunk))
	}

	internal fun kindOf(entry: Int): Kind = holding(entry).let { it.kind(entry - it.first) }

	internal fun deviceOf(entry: Int): Device =
		holding(entry).let {
			devices[it.device(entry - it.first)]
		}

	internal fun inodeOf(entry: Int): Long =
		holding(entry).let { it.inode(entry - it.first) }

	/** When the index first held [entry], as [Seen] says it. */
	internal fun seenOf(entry: Int): Int = holding(entry).let { it.seen(entry - it.first) }

	/** Where what is under [entry] ends: the first entry after it that is not under it. */
	internal fun endOf(entry: Int): Int = holding(entry).let { it.end[entry - it.first] }

	internal fun nameOf(entry: Int): ByteArray =
		holding(entry).let {
			it.nameOf(entry - it.first)
		}

	internal fun nameLength(entry: Int): Int =
		holding(entry).let {
			it.nameLength(entry - it.first)
		}

	/** When the index first held each entry. */
	internal fun seens(): IntArray =
		IntArray(size).also { seen ->
			each { chunk ->
				for (at in 0 until chunk.count)
					seen[chunk.first + at] = chunk.seen(at)
			}
		}

	/**
	 * The block's folders by device (the kernel's, [Device.kernel]) and inode: how a change the watcher saw, which names
	 * the folder it happened in by those two numbers, finds the folder. Made the first time it is asked for. Usually
	 * one folder each; a folder bind mounted elsewhere too is two.
	 */
	internal val folders: FoldersById by lazy {
		val entries = IntBuilder()
		val on = ShortBuilder()
		val inodes = LongBuilder()

		each { chunk ->
			for (at in 0 until chunk.count)
				if (chunk.kinds[at] == Chunks.DIRECTORY) {
					entries.add(chunk.first + at)
					on.add(chunk.device(at).toShort())
					inodes.add(chunk.inode(at))
				}
		}

		val device = on.toArray()
		val inode = inodes.toArray()

		FoldersById.of(entries.toArray(), {
			devices[device[it].toInt() and 0xFFFF].kernel
		}, { inode[it] })
	}

	/** A place that was used, as this block holds it: which entry, whether it is a folder, and how much it was used. */
	internal class UsedAt(
		val entry: Int,
		val folder: Boolean,
		val used: prism.shared.Used,
	)

	/**
	 * Where this block holds each place [usage] says was used: what ranks a search's results, found once for a usage
	 * and kept until another is asked about, since every search asks until something else is picked.
	 */
	internal fun used(usage: Usage): List<UsedAt> =
		lastUsed.get()?.takeIf { it.first === usage }?.second
			?: usage.places
				.filterKeys { it.within(root) }
				.mapNotNull { (where, used) ->
					locate(where, Ranges.NONE)?.let { UsedAt(it, kindOf(it) == Kind.Directory, used) }
				}.also { lastUsed.set(usage to it) }

	private val lastUsed =
		java.util.concurrent.atomic
			.AtomicReference<Pair<Usage, List<UsedAt>>?>()

	internal fun entryOf(entry: Int): Entry =
		holding(entry).let { chunk ->
			val at = entry - chunk.first

			Entry(whereOf(entry), chunk.kind(at), devices[chunk.device(at)], chunk.inode(at))
		}

	/** The child of [folder] named [name] that is not [hidden], if there is one. */
	internal fun childNamed(folder: Int, name: ByteArray, hidden: Gone): Int? =
		chunks.childNamed(folder, name)?.takeIf { it !in hidden }

	/** The children of [folder] that are not [hidden], in order. */
	internal fun childrenOf(folder: Int, hidden: Gone): List<Int> {
		val end = endOf(folder)

		return generateSequence(folder + 1, ::endOf)
			.takeWhile { it < end }
			.filter { it !in hidden }
			.toList()
	}

	/** The entry at [where], which is [root] or under it, unless it is not held or [hidden]. */
	internal fun locate(where: Where, hidden: Gone): Int? {
		if (0 in hidden)
			return null

		return where.levels.drop(root.levels.size).fold<ByteArray, Int?>(0) { at, name ->
			at?.let { childNamed(it, name, hidden) }
		}
	}

	/**
	 * Where [entry] is: read from its own chunk, which holds the entry and the folders it is in that come after the
	 * chunk's start, and says of itself which folders it starts in ([Chunks.Head]).
	 */
	internal fun whereOf(entry: Int): Where {
		val chunk = holding(entry)
		val head = chunks.head(entry / Chunks.EACH)

		val within =
			generateSequence(entry) { chunk.parent[it - chunk.first] }
				.takeWhile { it >= chunk.first && it > 0 }
				.toList()
				.asReversed()

		// The folders before the chunk that the entry is in: the head's, down to the level above the first within.
		val before =
			chunk.depth[(within.firstOrNull() ?: entry) - chunk.first] -
				(if (within.isEmpty()) 0 else 1)

		return within.fold(
			(1..before).fold(root) { where, level -> where.child(head.names[level]) },
		) {
			where,
			it,
			->
			where.child(chunk.nameOf(it - chunk.first))
		}
	}

	override fun equals(other: Any?): Boolean =
		other is Block &&
			root == other.root &&
			devices == other.devices &&
			size == other.size &&
			columns().same(other.columns())

	override fun hashCode(): Int = root.hashCode() * 31 + size

	override fun toString(): String = "Block($root, $size entries)"

	internal companion object {
		val KINDS: List<Kind> = Kind.entries

		private const val DOT = '.'.code.toByte()

		/** The bit that is set in a lower case letter of ASCII and not in its capital. */
		private const val CASE = 0x20

		/**
		 * [columns] packed, once they are checked to be a tree at [root] on [devices]: what is worked out of them on
		 * the way (where each entry's tree ends, each name folded) is what packing them needs, and is let go of with
		 * them.
		 */
		private fun packed(root: Where, columns: Columns, devices: List<Device>): Chunks {
			val size = columns.size
			val parent = columns.parent
			val nameAt = columns.nameAt
			val names = columns.names
			val kinds = columns.kinds
			val end = IntArray(size) { it + 1 }
			val folded = ByteArray(names.size)

			require(size > 0) { "a block holds at least its root" }
			require(
				kinds.size == size && columns.inodes.size == size && columns.device.size == size &&
					columns.seen.size == size && nameAt.size == size + 1,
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
				require((columns.device[entry].toInt() and 0xFFFF) < devices.size) {
					"entry $entry is on no device"
				}

				if (entry > 0) {
					// Preorder: an entry's parent is a folder it is still under.
					var top = open.size - 1

					while (top >= 0 && open[top] != parent[entry])
						top--
					require(top >= 0) { "entry $entry is not under its parent ${parent[entry]}" }
					require(kinds[parent[entry]] == Chunks.DIRECTORY) {
						"entry $entry is in something not a folder"
					}

					// The one open below the parent is the child before this one: named before it, as a child is
					// found by its name among them.
					if (top + 1 < open.size) {
						val before = open[top + 1]

						require(
							java.util.Arrays.compareUnsigned(
								names,
								nameAt[before],
								nameAt[before + 1],
								names,
								nameAt[entry],
								nameAt[entry + 1],
							) < 0,
						) { "entry $entry is not named after the one before it in its folder" }
					}
					open.truncate(top + 1)
				}
				open.add(entry)

				Fold.fold(names, nameAt[entry], nameAt[entry + 1], folded, nameAt[entry])
			}

			for (entry in size - 1 downTo 1)
				end[parent[entry]] = maxOf(end[parent[entry]], end[entry])

			return Chunks.of(columns, end, folded)
		}

		/**
		 * How many bytes of the name from [from] to [to] are its stem: up to its last `.`, or up to `.tar.` where the
		 * last extension follows one (`archive.tar.gz`'s stem is `archive`). A leading `.` is the stem's, so
		 * `.gitignore` is all stem.
		 */
		fun stemLength(name: ByteArray, from: Int, to: Int): Int {
			// Worked out for every entry a search looks at the stem of, so with no number boxed and no text made.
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
