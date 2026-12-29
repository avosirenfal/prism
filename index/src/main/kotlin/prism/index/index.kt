package prism.index

import java.util.BitSet
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.collections.immutable.toPersistentHashMap

/**
 * A change to what the index holds: what reading the disk again says ([Indexer]). Each says what is so now rather
 * than what happened, so making one twice is making it once: an index with a change made, and then made again, is the
 * index with it made once.
 */
sealed interface Change {
	/** The place it changes: what is there, and under it, is as the change says once it is made. */
	val at: Where

	/**
	 * The folder (or file) at [tree]'s root is to be indexed, with everything under it as [tree] says: a root of the
	 * index, unless it is already held under one, in which case it is read again as [Present] reads it. A new root's
	 * entries are seen as the index began ([Seen.UNKNOWN]): being indexed says nothing of how new they are.
	 */
	data class Indexed(
		val tree: Block,
	) : Change {
		override val at: Where get() = tree.root
	}

	/**
	 * The entry at [tree]'s root is now as [tree] says, with everything under it: made, changed, or read again. Not
	 * held, and dropped, where the folder it is in is not held: one the rules leave out, or one not indexed. An entry
	 * the index held already keeps when it was first seen; one it did not is as new as [tree] says.
	 */
	data class Present(
		val tree: Block,
	) : Change {
		override val at: Where get() = tree.root
	}

	/** Nothing is at [where] any more, nor under it. */
	data class Absent(
		val where: Where,
	) : Change {
		override val at: Where get() = where
	}
}

/** An [entry] the index saw turn up, and when it did ([Index.newest]). */
data class Sighting(
	val entry: Entry,
	val at: java.time.Instant,
)

/** One entry of the index, as a search finds it. */
data class Entry(
	val where: Where,
	val kind: Kind,
	val device: Device,
	val inode: Long,
)

/**
 * Everything indexed: the folders asked for (its [roots]) and everything under them that the rules let in, held as
 * [Block]s of columns, with when each entry was first seen.
 *
 * An index is a value. A change makes a new one, which shares with the old whatever did not change: a block is never
 * changed, so taking entries out hides them (each block's [Ranges]), and putting a tree in keeps it as a block of its
 * own, by where it is (a graft, [Grafts]). So a change costs what the tree it puts in does, and the depth of its
 * place: nothing for how much the index holds, nor for how many changes came before it.
 *
 * A search walks blocks, and is as slow as there are many of them, so it is not given the grafts as they are kept: it
 * walks each root's own block, and beside it one block made of all the grafts under that root ([placed]), the first
 * time one is asked for after a change. [compacted] makes one block of each root again, as the file is rewritten whole
 * now and then; until then, a search finds the same entries.
 */
class Index private constructor(
	/** Each root's own block: the tree as it was when the index was last compact, and what of it has gone since. */
	private val bases: PersistentMap<Where, Standing>,
	/** Every tree put in since. */
	private val grafts: Grafts,
	private val folders: GraftFolders,
) {
	val roots: Set<Where> get() = bases.keys

	/**
	 * A block a search walks, and the entries of it no longer there. It is a root's own, or the one made of the grafts
	 * under a root, which holds the folders its grafts are in as well, so that each entry of it is as deep, and under
	 * the same names, as in the root's own: those are its [passages], which a search walks through and never finds,
	 * since the root's own block is where they are held.
	 */
	internal class Placed(
		val kept: Standing,
		val passages: BitSet?,
	) {
		val block: Block get() = kept.block
		val hidden: Ranges get() = kept.hidden
	}

	/** An entry, as it is held: the block it is in, which entry of it, and the grafts under where it is. */
	private class Held(
		val kept: Standing,
		val entry: Int,
		val grafts: Grafts?,
	) {
		val block: Block get() = kept.block
		val kind: Kind get() = block.kindOf(entry)
	}

	/**
	 * The blocks a search walks: each root's own, in the order of the roots, and then one for each root that has
	 * grafts under it, made of them all. Made the first time it is asked for, and kept for as long as this index is.
	 */
	internal val placed: List<Placed> by lazy {
		val sorted = bases.entries.sortedBy { it.key.key }

		sorted.map { Placed(it.value, null) } +
			sorted.mapNotNull { (root, base) -> overlaid(root, base) }
	}

	/** How many entries are held. */
	val size: Int
		get() =
			bases.values.sumOf { it.block.size - it.hidden.entries } + grafts.entries -
				grafts.hidden

	/**
	 * How far from compact the index is: the entries hidden, and the entries in grafts. What [compacted] does away
	 * with, and so how much it would gain.
	 */
	val loose: Int get() = bases.values.sumOf { it.hidden.entries } + grafts.entries

	/**
	 * How many entries the grafts hold: what the blocks made of them for a search are made from, again after each
	 * change, so what the first search after a change waits for.
	 */
	val grafted: Int get() = grafts.entries

	/** The index with [change] made. */
	fun with(change: Change): Index =
		when (change) {
			is Change.Indexed -> indexed(change.tree)
			is Change.Present -> present(change.tree)
			is Change.Absent -> without(change.where)
		}

	/** The index with [changes] made, in order. */
	fun with(changes: Iterable<Change>): Index = changes.fold(this, Index::with)

	private fun indexed(tree: Block): Index {
		val at = tree.root

		return if (at in roots || at.parent?.let(::isFolder) == true)
			present(tree)
		else
			// What was held at it or under it goes, the roots under it with their blocks.
			without(at).rooted(tree.seenAs(IntArray(tree.size)))
	}

	private fun present(tree: Block): Index {
		val at = tree.root
		val root = at in roots

		if (!root && at.parent?.let(::isFolder) != true)
			return this

		// Each entry seen when it was, read from what is held before that is taken away.
		val carried = carried(tree)
		val cleared = without(at)

		return if (root)
			cleared.rooted(carried)
		else
			Index(
				cleared.bases,
				cleared.grafts.with(Grafts.levels(at), cleared.passing(at)) {
					Grafts.of(Standing(carried))
				},
				cleared.folders.with(Standing(carried)),
			)
	}

	/** This with [tree] as a root's own block. */
	private fun rooted(tree: Block): Index =
		Index(bases.putting(tree.root, Standing(tree)), grafts, folders)

	/**
	 * Without the entry at [where] and everything under it: the grafts there and under dropped, the roots there and
	 * under with their blocks, and the entry hidden in the block that holds it.
	 */
	private fun without(where: Where): Index {
		val levels = Grafts.levels(where)
		val dropped = grafts.at(levels)

		val left =
			Index(
				bases.keys
					.filter {
						it.within(
							where,
						)
					}.fold(bases) { kept, root -> kept.removing(root) },
				if (dropped == null)
					grafts
				else
					grafts.with(levels) { Grafts.NONE },
				if (dropped == null)
					folders
				else
					folders.without(dropped.trees()),
			)

		val held = left.held(where) ?: return left
		val hidden = held.kept.without(held.entry)
		val root = held.block.root

		return if (left.bases[root] === held.kept)
			Index(left.bases.putting(root, hidden), left.grafts, left.folders)
		else
			Index(
				left.bases,
				left.grafts.with(Grafts.levels(root)) { it.holding(hidden) },
				left.folders,
			)
	}

	/**
	 * Where the entry at [where] is held: of the grafts at it or above it, and the block of the root it is under, the
	 * one that still has it, the nearest looked in first; null where it is not held.
	 */
	private fun held(where: Where): Held? {
		val base = bases.entries.firstOrNull { where.within(it.key) }?.value ?: return null
		val levels = Grafts.levels(where)

		return (grafts.along(levels).asReversed() + base).firstNotNullOfOrNull { kept ->
			kept.block.locate(where, kept.hidden)?.let { Held(kept, it, grafts.at(levels)) }
		}
	}

	/**
	 * How many entries are held at [where] and under it, itself among them; null where nothing is held there. Read
	 * from what is held alone, so it is had at once, and is as right as the index is: what the index leaves out is
	 * not counted.
	 */
	fun count(where: Where): Int? = held(where)?.let(::count)

	private fun count(held: Held): Int =
		1 +
			if (held.kind == Kind.Directory)
				children(held).sumOf(::count)
			else
				0

	private fun isFolder(where: Where): Boolean = held(where)?.kind == Kind.Directory

	/**
	 * What each folder above [where] is, by how many levels down from `/` it is, for those under a root in the root's
	 * own block ([Grafts.passage]): read from the block the first time one is asked for, all of them at once, on the
	 * one way down to where [where] is.
	 */
	private fun passing(where: Where): (Int) -> Passage? {
		val (root, base) = bases.entries.firstOrNull { where.within(it.key) } ?: return { null }
		val block = base.block
		val top = root.levels.size

		val along by lazy {
			where.levels
				.drop(top)
				.dropLast(1)
				.runningFold<ByteArray, Int?>(0) { at, name ->
					at?.let {
						block.childNamed(it, name, base.hidden)
					}
				}.drop(1)
				.map { entry ->
					entry?.let { Passage(block.deviceOf(it), block.inodeOf(it), block.seenOf(it)) }
				}
		}

		return { level -> along.getOrNull(level - top - 1) }
	}

	/**
	 * What the folder [of] holds: the entries under it in its own block that are not hidden, and the grafts put in
	 * it, in the order of their names' bytes.
	 */
	private fun children(of: Held): List<Held> {
		val own = of.block.childrenOf(of.entry, of.kept.hidden)
		val under = of.grafts?.under

		if (under.isNullOrEmpty())
			return own.map { Held(of.kept, it, null) }

		// An entry of its own with a graft at its place is hidden, an index keeping what it does: the graft is it.
		val within =
			own.mapNotNull { child ->
				val below = under[Grafts.named(of.block.nameOf(child))]

				Held(of.kept, child, below).takeIf { below?.tree == null }
			}

		val grafted =
			under.values.mapNotNull { below ->
				below.tree?.let { Held(it, 0, below) }
			}

		// A block's own are in the order of their names already: only what is grafted among them is to be put in it.
		return if (grafted.isEmpty())
			within
		else
			(within + grafted).sortedWith { one, other ->
				named(one.block, one.entry, other.block, other.entry)
			}
	}

	/**
	 * Where the entry at [where] is among the blocks a search walks: which, and which entry of it; null where it is
	 * not held.
	 */
	internal fun locate(where: Where): Pair<Int, Int>? =
		placed.indices.firstNotNullOfOrNull { at ->
			val (block, hidden) = placed[at].let { it.block to it.hidden }

			if (where.within(block.root))
				block
					.locate(where, hidden)
					?.takeIf { placed[at].passages?.get(it) != true }
					?.let { at to it }
			else
				null
		}

	/** The entry at [where], if it is held. */
	fun find(where: Where): Entry? = held(where)?.let { it.block.entryOf(it.entry) }

	internal fun entryAt(at: Int, entry: Int): Entry = placed[at].block.entryOf(entry)

	/** Every entry held, but `/` itself, in the order of their paths' bytes. */
	fun entries(): List<Entry> =
		compacted().placed.flatMap { placed ->
			val block = placed.block

			(0 until block.size)
				.filter { block.nameLength(it) > 0 }
				.map(block::entryOf)
		}

	/**
	 * Where the folders held as [id] are: the folder a change the watcher saw happened in, which it names by the
	 * kernel's device ([Device.kernel]) and inode. Usually one; none where the index does not hold it (one the rules
	 * leave out, or one not read yet); two for a folder bind mounted in two places.
	 */
	fun foldersAt(id: FileId): List<Where> {
		val based =
			bases.values.flatMap { base ->
				base.block.folders[id]
					.filter { it !in base.hidden }
					.map(base.block::whereOf)
			}

		// A graft's folder is where it was put for as long as the graft is kept: it is one still only where it is held.
		val grafted =
			folders[id].filter { where ->
				held(where)?.let { it.kind == Kind.Directory && it.id == id } == true
			}

		return (based + grafted).distinct()
	}

	private val Held.id: FileId get() =
		FileId(
			block.deviceOf(entry).kernel,
			block.inodeOf(entry),
		)

	/**
	 * What the folder at [where] holds, as the index has it: its children, in a block or grafted beside it, in the
	 * order of their names' bytes; null where the index does not hold a folder there.
	 */
	fun childrenOf(where: Where): List<Entry>? =
		held(where)
			?.takeIf { it.kind == Kind.Directory }
			?.let(::children)
			?.map { it.block.entryOf(it.entry) }

	/** When the index first held the entry at [where]: null for one held since its root was indexed, or not held. */
	fun seenAt(where: Where): java.time.Instant? =
		held(where)?.let { Seen.instantOf(it.block.seenOf(it.entry)) }

	/**
	 * The [count] newest entries that [wanted] takes, the newest first: those the index first saw last, which is the
	 * order they were made in (or moved in), as the watcher said it as it happened. What a picker offers as what was
	 * lately made. What was there when a root was indexed is not among them: when it was made, the index never saw.
	 * One pass over the stamps, so cheap enough to ask for as a window opens.
	 */
	fun newest(
		count: Int,
		hiding: Hiding = Hiding.NONE,
		wanted: (Entry) -> Boolean = { true },
	): List<Sighting> {
		// The oldest of those kept is at the head, to be let go as a newer one is found.
		val kept =
			java.util.PriorityQueue<Triple<Long, Int, Int>>(
				compareBy({ it.first }, { -it.second }, { -it.third }),
			)

		placed.forEachIndexed { at, it ->
			val block = it.block
			val passages = it.passages
			// What a search leaves out is not what was lately made either: nothing asks for it here by its path.
			val hidden = it.hidden.plus(hiding.skipped(block, emptyList()))

			// A chunk after another, and of each no more than when its entries were seen, unless one is new enough.
			block.each { chunk ->
				for (within in 0 until chunk.count) {
					val seen = chunk.seen(within)
					val entry = chunk.first + within

					if (seen == Seen.UNKNOWN || chunk.nameLength(within) == 0)
						continue

					val stamp = seen.toLong() and 0xFFFFFFFFL

					if (kept.size >= count && stamp <= kept.peek().first)
						continue
					if (entry in hidden || passages?.get(entry) == true || !wanted(block.entryOf(entry)))
						continue

					kept.add(Triple(stamp, at, entry))
					if (kept.size > count)
						kept.poll()
				}
			}
		}

		return generateSequence { kept.poll() }
			.map { (stamp, at, entry) ->
				Sighting(entryAt(at, entry), java.time.Instant.ofEpochSecond(stamp))
			}.toList()
			.asReversed()
	}

	/**
	 * The [count] newest files a person would know as their own, the newest first ([newest]): files, neither hidden
	 * nor inside a hidden folder (what programs keep for themselves), nor what [hiding] leaves out of searches, whose
	 * names [named] takes. A name is asked of
	 * only for a file new enough to be among them, so a filter of names costs little over a large index.
	 */
	fun newestFiles(
		count: Int,
		hiding: Hiding = Hiding.NONE,
		named: (String) -> Boolean = { true },
	): List<Sighting> =
		newest(count, hiding) { entry ->
			entry.kind == Kind.File &&
				!entry.where.dotted &&
				entry.where.path
					?.fileName
					?.toString()
					?.let(named) == true
		}

	/**
	 * The index as one block a root, made again from what is held now, without what is hidden. It holds the same
	 * entries as this index, each seen when it was, and a search of it finds the same.
	 */
	fun compacted(): Index {
		if (grafts.none && bases.values.all { it.hidden.count == 0 })
			return this

		return Index(
			bases.entries.fold(bases) { compact, (root, base) ->
				compact.putting(
					root,
					Standing(
						BlockBuilder(root)
							.also { copy(it, -1, Held(base, 0, grafts.at(Grafts.levels(root))), null) }
							.built(),
					),
				)
			},
			Grafts.NONE,
			GraftFolders.NONE,
		)
	}

	/**
	 * What is held at [where], with everything under it, as one block of its own, each entry seen when it was: the
	 * same block [compacted] would make of it, were it a root. Rooted at [at], where that is somewhere else: the same
	 * tree as it would be there, which is how a file system mounted in another place than it was is put where it is
	 * now. Null where nothing is held at [where].
	 */
	fun tree(where: Where, at: Where = where): Block? =
		held(where)?.let { held ->
			BlockBuilder(at).also { copy(it, -1, held, at.name) }.built()
		}

	/**
	 * [held], and everything under it that is not hidden, the grafts put in its folders among them, added to [builder]
	 * under [under]; named [named], where that is given: the top of a tree that is to be somewhere else.
	 */
	private fun copy(builder: BlockBuilder, under: Int, held: Held, named: ByteArray?) {
		val id = added(builder, under, held, named)

		if (held.kind == Kind.Directory)
			children(held).forEach { copy(builder, id, it, null) }
	}

	/** [held] alone added to [builder] under [under], named [named] where that is given: its id there. */
	private fun added(
		builder: BlockBuilder,
		under: Int,
		held: Held,
		named: ByteArray?,
	): Int {
		val block = held.block
		val chunk = block.holding(held.entry)
		val within = held.entry - chunk.first

		return builder.add(
			under,
			named ?: chunk.original,
			chunk.kind(within),
			block.devices[chunk.device(within)],
			chunk.inode(within),
			if (named == null)
				chunk.nameAt[within]
			else
				0,
			if (named == null)
				chunk.nameAt[within + 1]
			else
				named.size,
			chunk.seen(within),
		)
	}

	/**
	 * The block a search walks for the grafts under [root], whose own block is [base]: every graft there, each with
	 * the grafts under it, as [compacted] would have them, and of the root's own tree only the folders they are in,
	 * each a passage. Null where no graft is under the root.
	 *
	 * So a search of it meets each graft's entries at the depth they are at and under the names they are under, and
	 * what goes by those (a path sought, a folder left out of searches, where the home folder is) says of them what it
	 * would in one block of everything. Made in proportion to what the grafts hold, and the root's own block is not
	 * gone through for it: each passage is found by its name in the folder above it.
	 */
	private fun overlaid(root: Where, base: Standing): Placed? {
		val under = grafts.at(Grafts.levels(root)) ?: return null
		val builder = BlockBuilder(root)
		val passages = BitSet()

		passage(builder, -1, root.name, base, lazyOf(0), under, passages)

		return Placed(Standing(builder.built()), passages)
	}

	/**
	 * A folder of [base] that [grafts] are under, named [name], added to [builder] as a passage, and of what it holds
	 * only what the grafts have under it. What the folder is was kept as the first graft was put under it
	 * ([Grafts.passage]); where it was not, it is read from [base], in which it is the [entry].
	 */
	private fun passage(
		builder: BlockBuilder,
		under: Int,
		name: ByteArray,
		base: Standing,
		entry: Lazy<Int>,
		grafts: Grafts,
		passages: BitSet,
	) {
		val known = grafts.passage
		val id =
			if (known != null)
				builder.add(under, name, Kind.Directory, known.device, known.inode, seen = known.seen)
			else
				added(builder, under, Held(base, entry.value, null), null)

		passages.set(id)
		grafts.under.entries.sortedBy { it.key }.forEach { (named, below) ->
			val tree = below.tree
			val bytes = Grafts.bytes(named)

			if (tree != null)
				copy(builder, id, Held(tree, 0, below), null)
			else
				passage(
					builder,
					id,
					bytes,
					base,
					lazy {
						checkNotNull(base.block.childNamed(entry.value, bytes, base.hidden)) {
							"a graft is in a folder the index does not hold"
						}
					},
					below,
					passages,
				)
		}
	}

	/**
	 * [tree] with each entry held already seen when the index first saw it, and the rest as [tree] says: the old
	 * entries and the new walked side by side, folder by folder, each folder's children matched by name (in the
	 * order of their names' bytes, which both keep). An entry is the same entry where it has the same path and is
	 * the same kind of thing; a folder made where a file was is new.
	 */
	private fun carried(tree: Block): Block {
		val start = held(tree.root) ?: return tree
		val seen = tree.seens()

		fun carry(new: Int, old: Held) {
			if (old.kind != tree.kindOf(new))
				return

			seen[new] = old.block.seenOf(old.entry)

			if (tree.kindOf(new) != Kind.Directory)
				return

			val olds = children(old)
			val news = tree.childrenOf(new, Ranges.NONE)
			var i = 0
			var j = 0

			while (i < news.size && j < olds.size) {
				val order = named(tree, news[i], olds[j].block, olds[j].entry)

				when {
					order < 0 -> i++
					order > 0 -> j++
					else -> carry(news[i++], olds[j++])
				}
			}
		}

		carry(0, start)

		return tree.seenAs(seen)
	}

	companion object {
		/** An index of nothing. */
		val EMPTY = Index(persistentHashMapOf(), Grafts.NONE, GraftFolders.NONE)

		/** An index of [block] alone, as a root, without the entries [hidden] of it. */
		internal fun of(block: Block, hidden: Ranges = Ranges.NONE): Index =
			Index(
				persistentHashMapOf(block.root to Standing(block, hidden)),
				Grafts.NONE,
				GraftFolders.NONE,
			)

		/** An index as a file holds it: [roots], and one block of each. */
		internal fun of(roots: Set<Where>, blocks: List<Block>): Index {
			require(blocks.map { it.root }.toSet() == roots && blocks.size == roots.size) {
				"a compact index holds one block a root"
			}

			return Index(
				blocks.associate { it.root to Standing(it) }.toPersistentHashMap(),
				Grafts.NONE,
				GraftFolders.NONE,
			)
		}
	}
}

/** The entry [one] of [a] and the entry [other] of [b], in the order of their names' bytes. */
private fun named(a: Block, one: Int, b: Block, other: Int): Int {
	val first = a.holding(one)
	val second = b.holding(other)

	return java.util.Arrays.compareUnsigned(
		first.original,
		first.nameAt[one - first.first],
		first.nameAt[one - first.first + 1],
		second.original,
		second.nameAt[other - second.first],
		second.nameAt[other - second.first + 1],
	)
}
