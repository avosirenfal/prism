package prism.index

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentHashMapOf
import kotlinx.collections.immutable.persistentHashSetOf

/** A block as it stands in an index: the block, and the entries of it no longer there. */
internal class Standing(
	val block: Block,
	val hidden: Ranges = Ranges.NONE,
) {
	/** This without [entry], nor what is under it. */
	fun without(entry: Int): Standing =
		Standing(block, hidden.plus(entry, block.endOf(entry)))

	/**
	 * Each folder the block holds, hidden or not, as the watcher names one ([FileId]) and where it is: read a chunk
	 * after another, and a place made only of an entry that is a folder.
	 */
	fun folders(): List<Pair<FileId, Where>> =
		buildList {
			block.each { chunk ->
				for (at in 0 until chunk.count)
					if (chunk.kinds[at] == Chunks.DIRECTORY)
						add(
							FileId(block.devices[chunk.device(at)].kernel, chunk.inode(at)) to
								block.whereOf(chunk.first + at),
						)
			}
		}
}

/**
 * The trees put into an index since it was last compact (its grafts), each by where it is: a tree of the folders they
 * are in, level by level, in which a place holds the tree put there, if one was, and the places under it that hold
 * any. A file made is a tree of one entry; a folder moved in is a tree of all it holds.
 *
 * So a change costs what the depth of its place does, however many trees there are: putting a tree in, or taking out
 * everything at a place and under it, makes anew the few levels above the place and shares the rest. And a folder says
 * which of the trees are in it without the others being looked at, which is what making one block of them goes by.
 *
 * A tree can be under another: a file made in a folder that was itself moved in is a tree of its own, at a place
 * under the folder's. What an index keeps true is that an entry is held live in one tree alone: where a tree is put,
 * every tree at its place or under is dropped, and the entry is hidden in the tree above that held it.
 */
internal class Grafts private constructor(
	/** The tree put at this place, if one was. */
	val tree: Standing?,
	/**
	 * What the folder at this place is, where it is one of a root's own block and that was read as a tree was put
	 * under it: kept so that the block a search walks is made of the grafts without the root's block being read
	 * again for each folder they are in ([Passage]). Null where it was not read, which is no more than that.
	 */
	val passage: Passage?,
	/** The places under this one that hold trees, each by its name (as [named] has names). */
	val under: PersistentMap<String, Grafts>,
	/** How many entries the trees here and under hold, hidden or not. */
	val entries: Int,
	/** How many of them are hidden. */
	val hidden: Int,
) {
	/** Whether there is no tree here, nor under. */
	val none: Boolean get() = tree == null && under.isEmpty()

	/** What is at [levels] under this place: null where no tree is there, nor under it. */
	fun at(levels: List<String>): Grafts? =
		levels.fold<String, Grafts?>(this) { at, name -> at?.under?.get(name) }?.takeUnless {
			it.none
		}

	/** The trees at the places on the way down [levels], this one's first and the one at the end of them last. */
	fun along(levels: List<String>): List<Standing> =
		levels
			.runningFold<String, Grafts?>(this) { at, name -> at?.under?.get(name) }
			.mapNotNull { it?.tree }

	/** Every tree here and under. */
	fun trees(): Sequence<Standing> =
		sequenceOf(tree).filterNotNull() + under.values.asSequence().flatMap { it.trees() }

	/**
	 * These with what is at [levels] under this place made what [change] makes of it ([NONE], for nothing). A place
	 * on the way that held nothing until now is what [passing] says the folder there is, asked by how many levels
	 * down it is.
	 */
	fun with(
		levels: List<String>,
		passing: (Int) -> Passage? = { null },
		change: (Grafts) -> Grafts,
	): Grafts = with(levels, 0, passing, change)

	private fun with(
		levels: List<String>,
		level: Int,
		passing: (Int) -> Passage?,
		change: (Grafts) -> Grafts,
	): Grafts {
		if (level == levels.size)
			return change(this)

		val name = levels[level]
		val held = under[name]
		val was =
			held
				?: if (level + 1 <
					levels.size
				)
					Grafts(null, passing(level + 1), NONE.under, 0, 0)
				else
					NONE
		val now = was.with(levels, level + 1, passing, change)

		return when {
			now === was && held != null -> this
			now.none && held == null -> this
			else ->
				Grafts(
					tree,
					passage,
					if (now.none)
						under.removing(name)
					else
						under.putting(name, now),
					entries - was.entries + now.entries,
					hidden - was.hidden + now.hidden,
				)
		}
	}

	/** This place holding [kept], which is the tree that was here with more of it hidden: what is under stays. */
	fun holding(kept: Standing): Grafts {
		val was = checkNotNull(tree) { "what is hidden of a tree is hidden where the tree is" }

		return Grafts(
			kept,
			null,
			under,
			entries,
			hidden - was.hidden.entries + kept.hidden.entries,
		)
	}

	companion object {
		/** No trees. */
		val NONE = Grafts(null, null, persistentHashMapOf(), 0, 0)

		/** [kept] alone, at a place with none under it. */
		fun of(kept: Standing): Grafts =
			Grafts(kept, null, persistentHashMapOf(), kept.block.size, kept.hidden.entries)

		/**
		 * [name] as these are kept by: each byte a character (ISO-8859-1), so that two are one where their bytes are,
		 * whatever the bytes, and they order as their bytes do, unsigned, which is the order a block has names in.
		 */
		fun named(name: ByteArray): String = String(name, Charsets.ISO_8859_1)

		/** The bytes of a name [named] made. */
		fun bytes(named: String): ByteArray = named.toByteArray(Charsets.ISO_8859_1)

		/** Each level of [where], as these are kept by. */
		fun levels(where: Where): List<String> = where.levels.map(::named)
	}
}

/** A folder of a root's own block that grafts are under: what an entry says of it, but its name. */
internal class Passage(
	val device: Device,
	val inode: Long,
	val seen: Int,
)

/**
 * Where the folders of an index's grafts are, by what the watcher names a folder by: asked for every change the
 * watcher sees, so it is kept as the grafts are put in and dropped, and is not made from them each time.
 *
 * It holds a folder for as long as the tree that held it is kept, though the folder has been hidden in that tree
 * since: so what it says is where to look, and [Index.foldersAt] gives only a folder that is still there.
 */
internal class GraftFolders private constructor(
	private val by: PersistentMap<FileId, PersistentSet<Where>>,
) {
	operator fun get(id: FileId): Set<Where> = by[id].orEmpty()

	/** These and the folders of [kept]. */
	fun with(kept: Standing): GraftFolders =
		GraftFolders(
			kept.folders().fold(by) { held, (id, where) ->
				held.putting(id, (held[id] ?: persistentHashSetOf()).adding(where))
			},
		)

	/** These without the folders of each of [dropped]. */
	fun without(dropped: Sequence<Standing>): GraftFolders =
		GraftFolders(
			dropped.flatMap { it.folders() }.fold(by) { held, (id, where) ->
				val left = held[id]?.removing(where)

				when {
					left == null -> held
					left.isEmpty() -> held.removing(id)
					else -> held.putting(id, left)
				}
			},
		)

	companion object {
		val NONE = GraftFolders(persistentHashMapOf())
	}
}
