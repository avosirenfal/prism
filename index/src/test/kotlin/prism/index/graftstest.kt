package prism.index

import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.Arrays
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import prime.platform.Dev
import prime.platform.KernelDev
import prism.index.query.Query
import prism.index.query.QueryText
import prism.index.query.RegexOn
import prism.index.query.Since
import prism.index.query.query

/**
 * An index with changes made to it and not compacted since, against what it ought to hold: a tree kept here as plain
 * paths, which every change is made to as well. After each change the index is asked everything it answers (what is
 * at a path, what a folder holds, where a folder the watcher names is, when an entry was first seen, what is newest,
 * what a search finds), and says what the tree says; and it says what the same index says compacted, whether that was
 * compacted after every change, now and then, or never.
 *
 * The changes are made at random, a great many of them, from a seed: files and trees made, folders read again with
 * some of what they held gone and some new, entries removed, a file made where a folder was, roots indexed and taken
 * away. So what is held in a graft, in a graft under a graft, hidden in one, and in a root's own block is each asked
 * about in every way, without a test for each of the ways they come about.
 */
class GraftsTest {
	@TempDir
	lateinit var folder: Path

	private val disk = Device(Dev(259, 1), KernelDev(Dev(259, 1)), "ext4")

	/** What is to be at a path: what a change says of it. */
	private data class Spec(
		val kind: Kind,
		val inode: Long,
	)

	/** What is at a path, as the index ought to hold it: what it is, and when it was first seen ([Seen]). */
	private data class Node(
		val kind: Kind,
		val inode: Long,
		val seen: Int,
	)

	/** What an index ought to hold: its roots, and every entry by its path. */
	private data class World(
		val roots: Set<String>,
		val at: Map<String, Node>,
	) {
		fun folder(path: String?): Boolean = at[path]?.kind == Kind.Directory

		/** As [Change.Present] says: held where its place is a root or in a folder that is held, each entry seen as it was. */
		fun present(root: String, tree: Map<String, Spec>, stamp: Int): World =
			if (root !in roots && !folder(parent(root)))
				this
			else
				World(
					roots,
					at.filterKeys { !within(it, root) } +
						tree.mapValues { (path, spec) ->
							Node(
								spec.kind,
								spec.inode,
								at[path]?.takeIf { it.kind == spec.kind }?.seen ?: stamp,
							)
						},
				)

		/** As [Change.Absent] says. */
		fun absent(path: String): World =
			World(
				roots.filterNot { within(it, path) }.toSet(),
				at.filterKeys { !within(it, path) },
			)

		/** As [Change.Indexed] says: a root of its own, seen as the index began, unless it is held already. */
		fun indexed(root: String, tree: Map<String, Spec>, stamp: Int): World =
			if (root in roots || folder(parent(root)))
				present(root, tree, stamp)
			else
				World(
					roots.filterNot { within(it, root) }.toSet() + root,
					at.filterKeys { !within(it, root) } +
						tree.mapValues { (_, spec) -> Node(spec.kind, spec.inode, Seen.UNKNOWN) },
				)

		fun under(path: String): Map<String, Node> = at.filterKeys { within(it, path) }

		fun children(path: String): List<String> =
			at.keys.filter { parent(it) == path }.sortedWith(BY_BYTES)
	}

	/** A change, and what the world is once it is made. */
	private class Step(
		val change: Change,
		val world: World,
	)

	private fun where(path: String): Where = Where.of(Path.of(path))

	/** [tree] as a block rooted at [root], which it holds: each folder's children in the order of their names' bytes. */
	private fun block(root: String, tree: Map<String, Spec>, stamp: Int): Block {
		val builder = BlockBuilder(where(root), stamp)
		val children = tree.keys.filter { it != root }.groupBy(::parent)

		fun add(path: String, under: Int) {
			val spec = tree.getValue(path)
			val id = builder.add(under, where(path).name, spec.kind, disk, spec.inode)

			children[path].orEmpty().sortedWith(BY_BYTES).forEach { add(it, id) }
		}

		add(root, -1)

		return builder.built()
	}

	/** Changes made at random, from a seed: each as a change to an index and what it makes of the world. */
	private inner class Making(
		seed: Int,
		/** The folder the first root is: `/` itself, or a folder under it. */
		private val top: String,
	) {
		private val random = Random(seed)
		private var inode = 1000L
		private var clock = STARTED

		/** Every inode a folder has had: what the watcher might still name, though the folder is gone. */
		val folders = HashSet<Long>()

		private fun <T> Collection<T>.any(): T = elementAt(random.nextInt(size))

		private fun chance(percent: Int): Boolean = random.nextInt(100) < percent

		private fun kind(): Kind =
			when (random.nextInt(10)) {
				0 -> Kind.LinkToFile
				1 -> Kind.LinkToDirectory
				2 -> Kind.BrokenLink
				else -> Kind.File
			}

		/** A folder at [root] with a few things in it, some of them folders with things in them, [depth] deep at most. */
		private fun tree(root: String, depth: Int, world: World): Map<String, Spec> {
			// Now and then a folder that is another as well, as one bind mounted in two places is.
			val twin =
				world.at.values
					.filter { it.kind == Kind.Directory }
					.takeIf { it.isNotEmpty() && chance(5) }
					?.any()
					?.inode
			val own = mapOf(root to Spec(Kind.Directory, twin ?: inode++))

			folders += own.getValue(root).inode

			return NAMES.shuffled(random).take(random.nextInt(5)).fold(own) { made, name ->
				val path = child(root, name)

				if (depth > 0 && chance(40))
					made + tree(path, depth - 1, world)
				else
					made + (path to Spec(kind(), inode++))
			}
		}

		/** What the world holds at [path] and under it, as a change would say it again. */
		private fun held(world: World, path: String): Map<String, Spec> =
			world.under(path).mapValues { (_, node) -> Spec(node.kind, node.inode) }

		/** The folder at [path] as it is read again: some of what it held gone, some of it another thing, some new. */
		private fun reread(world: World, path: String): Map<String, Spec> {
			val gone = world.children(path).filter { chance(25) }
			val left = held(world, path).filterKeys { at -> gone.none { within(at, it) } }

			return NAMES.shuffled(random).take(random.nextInt(3)).fold(left) { made, name ->
				val at = child(path, name)
				val without = made.filterKeys { !within(it, at) }

				if (chance(40))
					without + tree(at, 1, world)
				else
					without + (at to Spec(kind(), inode++))
			}
		}

		fun step(world: World): Step {
			val stamp = clock++
			val dirs =
				world.at
					.filterValues { it.kind == Kind.Directory }
					.keys
					.sorted()
			val all = world.at.keys.sorted()

			fun present(root: String, tree: Map<String, Spec>) =
				Step(Change.Present(block(root, tree, stamp)), world.present(root, tree, stamp))

			fun indexed(root: String, tree: Map<String, Spec>) =
				Step(Change.Indexed(block(root, tree, stamp)), world.indexed(root, tree, stamp))

			fun absent(path: String) = Step(Change.Absent(where(path)), world.absent(path))

			val roll = random.nextInt(100)

			return when {
				// Nothing is held: a root is indexed.
				dirs.isEmpty() -> indexed(top, tree(top, 2, world))
				// A file is made, or one is made where something was.
				roll < 25 ->
					child(
						dirs.any(),
						NAMES.any(),
					).let { present(it, mapOf(it to Spec(kind(), inode++))) }
				// A folder is made, or moved in, with what it holds.
				roll < 40 -> child(dirs.any(), NAMES.any()).let { present(it, tree(it, 2, world)) }
				// A folder is read again.
				roll < 55 -> dirs.any().let { present(it, reread(world, it)) }
				// Something is read again, and is as it was.
				roll < 62 -> all.any().let { present(it, held(world, it)) }
				// Something is gone.
				roll < 82 -> absent(all.filter { it !in world.roots }.ifEmpty { all }.any())
				// Something that was never there is gone, and something is made where there is no folder for it.
				roll < 85 -> absent(child(dirs.any(), "never-there"))
				roll < 88 ->
					child(child(dirs.any(), "never-there"), "orphan").let {
						present(it, mapOf(it to Spec(Kind.File, inode++)))
					}
				// A root is read again, whole.
				roll < 91 ->
					world.roots
						.sorted()
						.any()
						.let { present(it, reread(world, it)) }
				// A folder is asked to be indexed: one held already, one beside the roots, one above a root.
				roll < 94 -> dirs.any().let { indexed(it, reread(world, it)) }
				roll < 96 && top != "/" -> "/second/deep".let { indexed(it, tree(it, 2, world)) }
				roll < 98 && top != "/" -> "/second".let { indexed(it, tree(it, 2, world)) }
				// A root is gone.
				else -> absent(world.roots.sorted().any())
			}
		}
	}

	private val rules =
		Exclusions.of(
			off = Exclusions.DEFAULTS.toSet() - "node_modules/",
			changed = mapOf("node_modules/" to Exclusion.Hidden),
			own = mapOf(".cache" to Exclusion.Hidden),
			home = Path.of("/home/nobody"),
		)

	private val plain =
		SearchContext(
			home = Path.of("/home/nobody"),
			now =
				Instant.ofEpochSecond(STARTED + 3600L),
		)
	private val hiding = plain.copy(hiding = rules.hiding)

	/** What each search asked here is, by what it is called. */
	private fun queries(top: String): Map<String, Query> =
		listOf(
			"a",
			"report",
			"is:dir",
			"is:file a",
			"ext:txt",
			"*.md",
			"docs/",
			"dir:docs",
			"dir:a b",
			"-is:hidden",
			"is:hidden",
			"new:2d",
			"recent:1w",
			"${top.trimEnd('/')}/docs/",
			"${top.trimEnd('/')}/a/ a",
			"${top.trimEnd('/')}/.cache/",
		).associateWith { QueryText.read(it).query } +
			mapOf(
				"not a" to query { -word("a") },
				"path regex" to query { +regex("docs/.*[a-z]", RegexOn.Path) },
				"name regex" to query { +regex("^[ab]") },
				"new in a day, not a folder" to
					query {
						+new(Since.Within(kotlin.time.Duration.parse("1d")))
						-isA(prism.index.query.Flag.Dir)
					},
			)

	private fun Index.found(query: Query, context: SearchContext): List<String> =
		when (val searched = search(query, context)) {
			is Searched.Found -> searched.results.map { "${it.where} ${it.kind} ${it.inode}" }
			is Searched.Refused -> error("refused: ${searched.why}")
		}

	/** What [query] finds, each with the score that says where among the results it is. */
	private fun Index.scored(query: Query, context: SearchContext): List<Pair<String, Int>> =
		when (val searched = search(query, context)) {
			is Searched.Found ->
				searched.results.indices.map {
					searched.results[it].let { found ->
						"${found.where} ${found.kind} ${found.inode}"
					} to
						searched.results.scoreOf(it)
				}
			is Searched.Refused -> error("refused: ${searched.why}")
		}

	/**
	 * A search by someone whose home folder is one of the tree's, and who has picked some of what it may hold: what
	 * was used, and what is in a folder that was, or under the home folder, is found before the rest.
	 */
	private fun used(top: String): SearchContext =
		listOf("a", "docs/report.txt", "a/b", ".cache/a", "docs/a/notes.md", "ab/docs").let { picked ->
			plain.copy(
				home = Path.of(child(top, "a")),
				usage =
					Usage.NONE.picked(
						picked.map { where(child(top, it)) },
						plain.now.minusSeconds(600),
					),
			)
		}

	private fun Index.held(): List<String> =
		entries().map {
			"${it.where} ${it.kind} ${it.inode}"
		}

	private fun World.held(): Set<String> =
		at
			.filterKeys { it != "/" }
			.map { (path, node) ->
				"$path ${node.kind} ${node.inode}"
			}.toSet()

	/** [index] asked everything it answers, which is to be what [world] says. */
	private fun agrees(index: Index, world: World, making: Making, said: String) {
		assertEquals(world.roots, index.roots.map { it.toString() }.toSet()) { said }
		assertEquals(world.held(), index.held().toSet()) { said }
		assertEquals(world.at.size, index.size) { "$said: how many are held" }

		for ((path, node) in world.at) {
			val found = index.find(where(path))

			assertEquals(node.kind, found?.kind) { "$said: what is at $path" }
			assertEquals(node.inode, found?.inode) { "$said: which is at $path" }
			assertEquals(Seen.instantOf(node.seen), index.seenAt(where(path))) {
				"$said: when $path was seen"
			}
			assertEquals(
				world.children(path).takeIf { node.kind == Kind.Directory },
				index.childrenOf(where(path))?.map { it.where.toString() },
			) { "$said: what $path holds" }
			// Itself and all under it: what a path under a path begins with, with a slash between.
			if (path != "/")
				assertEquals(
					world.at.keys.count { it == path || it.startsWith("$path/") },
					index.count(where(path)),
				) { "$said: how many are at and under $path" }
		}
		assertNull(index.count(where("/never/there"))) { said }
		assertNull(index.find(where("/never/there"))) { said }
		assertNull(index.childrenOf(where("/never/there"))) { said }

		// Each folder there ever was, by what the watcher names it by: where it is now, or nowhere.
		for (inode in making.folders)
			assertEquals(
				world.at.filterValues { it.kind == Kind.Directory && it.inode == inode }.keys,
				index.foldersAt(FileId(disk.kernel, inode)).map { it.toString() }.toSet(),
			) { "$said: where the folder $inode is" }

		val seen =
			world.at
				.filter { (path, node) -> node.seen != Seen.UNKNOWN && path != "/" }
				.map { (path, node) -> path to Seen.instantOf(node.seen) }

		assertEquals(
			seen.toSet(),
			index.newest(world.at.size + 1).map { it.entry.where.toString() to it.at }.toSet(),
		) { "$said: what is new" }
		assertEquals(
			seen.map { it.second }.sortedByDescending { it }.take(3),
			index.newest(3).map { it.at },
		) { "$said: the three newest" }

		// What a search finds is what is held that it asks for, each once.
		fun named(wanted: (String, Node) -> Boolean): Set<String> =
			World(
				world.roots,
				world.at.filter { (path, node) ->
					wanted(path.substringAfterLast('/'), node)
				},
			).held()

		val words = index.found(QueryText.read("a").query, plain)
		val dirs = index.found(QueryText.read("is:dir").query, plain)

		assertEquals(
			named { name, _ -> name.contains('a', ignoreCase = true) },
			words.toSet(),
		) {
			"$said: a"
		}
		assertEquals(words.size, words.toSet().size) { "$said: a, each once" }
		assertEquals(
			named { _, node -> node.kind.isDirectory },
			dirs.toSet(),
		) { "$said: is:dir" }
		assertEquals(dirs.size, dirs.toSet().size) { "$said: is:dir, each once" }
	}

	/** [index] and [other] asked the same, which hold the same and so are to say the same. */
	private fun same(index: Index, other: Index, top: String, said: String) {
		assertEquals(other.held(), index.held()) { said }
		assertEquals(other.size, index.size) { said }

		// Each search finds the same, each result once and with the same score: what it is found before and after.
		for ((name, query) in queries(top))
			for ((context, called) in listOf(
				plain to "plain",
				hiding to "hiding",
				used(top) to "used",
			)) {
				val found = index.scored(query, context)

				assertEquals(other.scored(query, context).toMap(), found.toMap()) {
					"$said: $name, $called"
				}
				assertEquals(found.toMap().size, found.size) { "$said: $name, $called, each once" }
				assertEquals(found.map { it.second }.sortedDescending(), found.map { it.second }) {
					"$said: $name, $called, the best first"
				}
			}

		for (context in listOf(Hiding.NONE, rules.hiding))
			assertEquals(
				other.newestFiles(5, context).map { it.at },
				index.newestFiles(5, context).map { it.at },
			) { "$said: the newest files" }
	}

	@ParameterizedTest
	@ValueSource(ints = [1, 2, 3, 4, 5, 6, 7, 8])
	fun anIndexSaysOfEveryChangeWhatTheTreeSays_CompactedOrNot(seed: Int) {
		// Half of them with `/` itself the root, which is the one entry without a name.
		val top = if (seed % 2 == 0) "/" else "/top"
		val making = Making(seed, top)

		data class At(
			val world: World,
			/** Never compacted, compacted after every change, and compacted now and then. */
			val loose: Index,
			val tight: Index,
			val mixed: Index,
		)

		val compacting = Random(seed)
		val kept = ArrayList<At>()

		(0 until STEPS).fold(
			At(World(emptySet(), emptyMap()), Index.EMPTY, Index.EMPTY, Index.EMPTY),
		) { at, step ->
			val made = making.step(at.world)
			val said = "seed $seed, change $step (${made.change.at}, ${made.change::class.simpleName})"

			val next =
				At(
					made.world,
					at.loose.with(made.change),
					at.tight.with(made.change).compacted(),
					at.mixed.with(made.change).let {
						if (compacting.nextInt(10) == 0)
							it.compacted()
						else
							it
					},
				)

			agrees(next.loose, next.world, making, "$said, never compacted")
			agrees(next.mixed, next.world, making, "$said, compacted now and then")
			agrees(next.tight, next.world, making, "$said, compacted each time")
			same(next.loose, next.tight, top, "$said, never compacted")
			same(next.mixed, next.tight, top, "$said, compacted now and then")

			// A change made twice is a change made once.
			assertEquals(next.loose.held(), next.loose.with(made.change).held()) {
				"$said, made twice"
			}
			agrees(next.loose.with(made.change), next.world, making, "$said, made twice")

			// What is under a place is one tree, whichever blocks it is held in.
			next.world.at.keys.sorted().let { paths ->
				if (paths.isNotEmpty()) {
					val place = where(paths[step % paths.size])

					assertEquals(next.tight.tree(place), next.loose.tree(place)) {
						"$said: the tree at $place"
					}
					assertEquals(
						next.tight.tree(place, where("/moved/to")),
						next.mixed.tree(place, where("/moved/to")),
					) { "$said: the tree at $place, put elsewhere" }
				}
			}

			assertEquals(0, next.loose.compacted().loose) { said }
			assertEquals(0, next.loose.compacted().grafted) { said }

			// An index is a value: one that changes were made from says what it said.
			if (step % 16 == 0)
				kept += next
			kept.lastOrNull()?.let {
				agrees(it.loose, it.world, making, "$said: the index as it was")
			}

			// And its file holds it as it is.
			if (step % 32 == 0) {
				val file = folder.resolve("index-$seed-$step")

				IndexFile.write(file, next.loose)

				val read = (IndexFile.read(file) as IndexRead.Read).index

				agrees(read, next.world, making, "$said, read from its file")
				Files.delete(file)
			}

			next
		}
	}

	/** A root with a folder of documents, some of them under two levels of folders. */
	private val base: Map<String, Spec> =
		mapOf(
			"/" to Spec(Kind.Directory, 1),
			"/home" to Spec(Kind.Directory, 2),
			"/home/me" to Spec(Kind.Directory, 3),
			"/home/me/.cache" to Spec(Kind.Directory, 4),
			"/home/me/.cache/old.bin" to Spec(Kind.File, 5),
			"/home/me/docs" to Spec(Kind.Directory, 6),
			"/home/me/docs/report.txt" to Spec(Kind.File, 7),
			"/home/me/docs/taxes" to Spec(Kind.Directory, 8),
			"/home/me/docs/taxes/2025.pdf" to Spec(Kind.File, 9),
			"/srv" to Spec(Kind.Directory, 10),
		)

	private val indexed = Index.EMPTY.with(Change.Indexed(block("/", base, Seen.UNKNOWN)))

	private fun Index.file(path: String, inode: Long, stamp: Int = STARTED): Index =
		with(Change.Present(block(path, mapOf(path to Spec(Kind.File, inode)), stamp)))

	private fun Index.paths(text: String, context: SearchContext = plain): List<String> =
		found(QueryText.read(text).query, context).map { it.substringBefore(' ') }

	@Test
	fun aSearchWalksTwoBlocksARootHoweverManyChangesWereMade() {
		val changed =
			(0 until 500).fold(indexed) { index, file ->
				index.file("/home/me/docs/taxes/new$file.pdf", 100L + file).file(
					"/srv/log$file",
					1000L + file,
				)
			}

		assertEquals(1, indexed.placed.size)
		assertEquals(2, changed.placed.size)
		assertEquals(1000, changed.grafted)
		assertEquals(indexed.size + 1000, changed.size)
		// The second holds what was put in, and the folders it is in, which are held in the first.
		assertEquals(1000 + 6, changed.placed[1].block.size)
		assertEquals(6, changed.placed[1].passages?.cardinality())
		assertEquals(null, changed.placed[0].passages)
		assertEquals(1, changed.compacted().placed.size)
	}

	@Test
	fun aFolderAGraftIsInIsFoundOnceAndWhatIsInItUnderItsNames() {
		val changed = indexed.file("/home/me/docs/taxes/2026.pdf", 20)

		assertEquals(listOf("/home/me/docs/taxes"), changed.paths("taxes"))
		assertEquals(listOf("/home/me/docs"), changed.paths("docs"))
		assertEquals(
			setOf("/home/me/docs/taxes/2025.pdf", "/home/me/docs/taxes/2026.pdf"),
			changed.paths("dir:taxes").toSet(),
		)
		assertEquals(
			setOf("/home/me/docs/taxes/2025.pdf", "/home/me/docs/taxes/2026.pdf"),
			changed.paths("/home/me/docs/taxes/ ext:pdf").toSet(),
		)
		assertEquals(listOf("/home/me/docs/taxes/2026.pdf"), changed.paths("docs/taxes/2026"))
		assertEquals(emptyList<String>(), changed.paths("dir:srv ext:pdf"))
		assertEquals(
			listOf("/home/me/docs/taxes/2026.pdf"),
			changed.found(query { +regex("^/home/me/docs/taxes/2026", RegexOn.Path) }, plain).map {
				it.substringBefore(' ')
			},
		)
	}

	@Test
	fun whatIsPutInAHiddenFolderIsHiddenAndFoundWhereTheFolderIsAskedFor() {
		val changed =
			indexed
				.file(
					"/home/me/.cache/new.bin",
					20,
				).file("/home/me/docs/new.bin", 21)

		assertEquals(
			setOf("/home/me/.cache/old.bin", "/home/me/.cache/new.bin", "/home/me/docs/new.bin"),
			changed.paths("ext:bin").toSet(),
		)
		assertEquals(listOf("/home/me/docs/new.bin"), changed.paths("ext:bin", hiding))
		assertEquals(
			setOf("/home/me/.cache/old.bin", "/home/me/.cache/new.bin"),
			changed.paths("/home/me/.cache/ ext:bin", hiding).toSet(),
		)
		assertEquals(
			listOf("/home/me/docs/new.bin"),
			changed.newestFiles(5, rules.hiding).map {
				it.entry.where.toString()
			},
		)

		// A folder made hidden, and a file put in it after: a graft under a graft.
		val nested =
			indexed
				.with(
					Change.Present(
						block(
							"/srv/node_modules",
							mapOf("/srv/node_modules" to Spec(Kind.Directory, 30)),
							STARTED,
						),
					),
				).file("/srv/node_modules/left.js", 31)

		assertEquals(listOf("/srv/node_modules/left.js"), nested.paths("left"))
		assertEquals(
			listOf(".cache", "node_modules/"),
			rules.rules
				.filter {
					it.on
				}.map { it.written }
				.sorted(),
		)
		assertEquals(emptyList<String>(), nested.paths("left", hiding))
		assertEquals(emptyList<String>(), nested.compacted().paths("left", hiding))
	}

	@Test
	fun whatWasPickedLatelyIsFoundWhereverItIsHeld() {
		val changed = indexed.file("/home/me/docs/taxes/2026.pdf", 20)

		val picked =
			listOf(
				"/home/me/docs/taxes/2026.pdf",
				"/home/me/docs/report.txt",
				"/home/me/docs/taxes",
			)

		val context =
			plain.copy(usage = Usage.NONE.picked(picked.map(::where), plain.now.minusSeconds(60)))

		assertEquals(picked.toSet(), changed.paths("recent:1w", context).toSet())
		assertEquals(3, changed.paths("recent:1w", context).size)
		assertEquals(picked.toSet(), changed.compacted().paths("recent:1w", context).toSet())
		// What was used is found before what was not, in a graft as in the root's block.
		assertEquals("/home/me/docs/taxes/2026.pdf", changed.paths("ext:pdf", context).first())
		assertEquals(
			"/home/me/docs/taxes/2026.pdf",
			changed.compacted().paths("ext:pdf", context).first(),
		)
	}

	@Test
	fun aFolderOfAGraftIsFoundByWhatTheWatcherNamesItUntilItIsGone() {
		val moved =
			mapOf(
				"/srv/in" to Spec(Kind.Directory, 40),
				"/srv/in/deep" to Spec(Kind.Directory, 41),
				"/srv/in/deep/file" to Spec(Kind.File, 42),
			)

		val changed = indexed.with(Change.Present(block("/srv/in", moved, STARTED)))

		fun Index.at(inode: Long) = foldersAt(FileId(disk.kernel, inode)).map { it.toString() }

		assertEquals(listOf("/srv/in/deep"), changed.at(41))
		assertEquals(listOf("/srv"), changed.at(10))
		// Not a file's, whatever its inode.
		assertEquals(emptyList<String>(), changed.at(42))

		// Hidden in its graft, it is nowhere; and made again as another folder, it is that one.
		val gone = changed.with(Change.Absent(where("/srv/in/deep")))

		assertEquals(emptyList<String>(), gone.at(41))
		assertEquals(listOf("/srv/in"), gone.at(40))

		val again =
			gone.with(
				Change.Present(
					block("/srv/in/deep", mapOf("/srv/in/deep" to Spec(Kind.Directory, 43)), STARTED),
				),
			)

		assertEquals(emptyList<String>(), again.at(41))
		assertEquals(listOf("/srv/in/deep"), again.at(43))
		assertEquals(emptyList<String>(), again.with(Change.Absent(where("/srv"))).at(43))
		assertEquals(listOf("/srv/in/deep"), again.compacted().at(43))
	}

	@Test
	fun aChangeIsMadeAsFastWhateverWasMadeBeforeIt() {
		// Not a measure of time, which a test cannot hold to: of how much is made anew. Each file is put in one
		// folder among thousands put there already, and the grafts beside it are the ones there were.
		val many =
			(0 until 5000).fold(indexed) { index, file ->
				index.file(
					"/srv/f$file",
					100L + file,
				)
			}

		val one = many.file("/home/me/docs/one", 9000)

		assertEquals(5001, one.grafted)
		assertEquals(many.find(where("/srv/f77")), one.find(where("/srv/f77")))
		assertEquals(5000, one.childrenOf(where("/srv"))?.size)
		assertEquals(many.size + 1, one.size)
		assertTrue(one.paths("f77").contains("/srv/f77"))
	}

	private companion object {
		/** How many changes are made to an index, of each seed. */
		const val STEPS = 400

		/** When the first change is made, as [Seen] has it: each after it a second later. */
		const val STARTED = 1_800_000_000

		/**
		 * The names things are made by: few, so that one is often made where another was, some of them hidden, and
		 * some that are in another order as names than as paths (`a.b` is before `a/…` as text, and after it as a
		 * tree).
		 */
		val NAMES =
			listOf(
				"a",
				"b",
				"a.b",
				"a-b",
				"ab",
				"A",
				".cache",
				".git",
				"docs",
				"report.txt",
				"Report.TXT",
				"notes.md",
				"é.txt",
				"x y",
				"node_modules",
			)

		/** Paths in the order a block has the entries of one folder: by their names' bytes, unsigned. */
		val BY_BYTES: Comparator<String> =
			Comparator { one, other ->
				Arrays.compareUnsigned(
					one.substringAfterLast('/').encodeToByteArray(),
					other.substringAfterLast('/').encodeToByteArray(),
				)
			}

		fun parent(path: String): String? =
			when {
				path == "/" -> null
				path.lastIndexOf('/') == 0 -> "/"
				else -> path.substringBeforeLast('/')
			}

		fun child(path: String, name: String): String =
			if (path == "/")
				"/$name"
			else
				"$path/$name"

		fun within(path: String, other: String): Boolean =
			other == "/" || path == other || path.startsWith("$other/")
	}
}
