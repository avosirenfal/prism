package prism.index

import com.github.luben.zstd.Zstd
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import prism.index.query.query
import prism.platform.Dev
import prism.platform.FileId
import prism.platform.KernelDev

/**
 * A block held packed, a chunk of entries at a time: that what is read back of it is what it was made from, whichever
 * way it is read (whole, an entry at a time, a chunk after another by a search), over a tree of many chunks whose
 * folders start and end wherever they happen to among them. The tree is made here from numbers picked by a seed, and
 * kept beside the block as the arrays it was made from, which every answer is checked against.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class ChunksTest {
	private val devices =
		listOf(
			Device(Dev(8, 1), KernelDev(Dev(8, 1)), "ext4"),
			Device(Dev(0, 40), KernelDev(Dev(0, 41)), "zfs"),
			Device(Dev(0, 50), KernelDev(Dev(0, 50)), null),
		)

	/** The tree as it was given to the block: each entry's parent, name, kind, inode, device and first sighting. */
	private class Made(
		val parent: IntArray,
		val names: List<ByteArray>,
		val kinds: List<Kind>,
		val inodes: LongArray,
		val device: IntArray,
		val seen: IntArray,
	) {
		val size: Int get() = parent.size

		val end: IntArray =
			IntArray(size) { it + 1 }.also { end ->
				for (entry in size - 1 downTo 1)
					end[parent[entry]] = maxOf(end[parent[entry]], end[entry])
			}

		fun where(entry: Int): Where =
			generateSequence(entry) { parent[it] }
				.takeWhile { it > 0 }
				.toList()
				.asReversed()
				.fold(Where.ROOT) { where, it -> where.child(names[it]) }
	}

	private val random = Random(7)
	private val builder = BlockBuilder(Where.ROOT)
	private val parents = ArrayList<Int>()
	private val named = ArrayList<ByteArray>()
	private val kinds = ArrayList<Kind>()
	private val inodes = ArrayList<Long>()
	private val on = ArrayList<Int>()
	private val seens = ArrayList<Int>()

	private fun add(parent: Int, name: ByteArray, kind: Kind, alike: Boolean = false): Int {
		// Inodes of every width, the top bit set in some; a few first sightings, some past what a signed Int holds.
		val inode =
			when (random.nextInt(4)) {
				0 -> random.nextLong()
				1 -> random.nextLong(1L shl 40)
				else -> random.nextLong(1L shl 20)
			}

		val device =
			if (random.nextInt(50) == 0)
				random.nextInt(devices.size)
			else
				0

		val seen =
			when (if (alike) 2 else random.nextInt(20)) {
				0 -> random.nextInt()
				1 -> 1_700_000_000 + random.nextInt(1000)
				else -> Seen.UNKNOWN
			}

		parents += parent
		named += name
		kinds += kind
		inodes += inode
		on += device
		seens += seen

		return builder.add(parent, name, kind, devices[device], inode, seen = seen)
	}

	/** Some names for one folder, no two alike, in the order of their bytes: capitals, dots, UTF-8, and bytes that are not. */
	private fun names(count: Int, stem: String): List<ByteArray> =
		(0 until count)
			.map { at ->
				when (at % 7) {
					0 -> "$stem$at.txt".encodeToByteArray()
					1 -> "${stem.uppercase()}_$at.TAR.GZ".encodeToByteArray()
					2 -> ".$stem$at".encodeToByteArray()
					3 -> "Ünï $stem 日本 $at".encodeToByteArray()
					4 -> "$stem$at".encodeToByteArray() + byteArrayOf(-1, -2, 0x41)
					5 -> "camelCase${stem}Name$at.Kt".encodeToByteArray()
					else -> "$at".encodeToByteArray()
				}
			}.sortedWith { one, other -> java.util.Arrays.compareUnsigned(one, other) }

	private fun fill(folder: Int, depth: Int) {
		val count =
			when {
				// Now and then a tree that reaches over several chunks.
				depth == 0 -> if (random.nextInt(8) == 0) 500 else 40
				depth > 5 -> random.nextInt(3)
				else -> random.nextInt(12)
			}

		for (name in names(count, "n$depth")) {
			val isFolder = depth < 6 && random.nextInt(3) == 0

			val id =
				add(
					folder,
					name,
					if (isFolder)
						Kind.Directory
					else
						KINDS[random.nextInt(KINDS.size)],
				)

			if (isFolder)
				fill(id, depth + 1)
		}
	}

	private val block: Block
	private val made: Made

	init {
		val root = add(-1, ByteArray(0), Kind.Directory)

		// Before everything else by name: a folder of more files than two chunks hold, all named alike but for a number.
		val many = add(root, "!many".encodeToByteArray(), Kind.Directory)

		// Seen when everything was, each of them, so that a search for them ranks them all alike.
		repeat(9_000) {
			add(many, "file%05d.txt".format(it).encodeToByteArray(), Kind.File, alike = true)
		}
		repeat(2_000) { add(many, "g%05d".format(it).encodeToByteArray(), Kind.File) }

		// Folders inside folders, deeper than anything is likely to be.
		var deep = add(root, "#deep".encodeToByteArray(), Kind.Directory)

		repeat(90) { deep = add(deep, "level$it".encodeToByteArray(), Kind.Directory) }
		add(deep, "bottom.txt".encodeToByteArray(), Kind.File)

		while (parents.size < 150_000) {
			val top =
				add(root, "top%04d".format(parents.size / 100).encodeToByteArray(), Kind.Directory)

			fill(top, 0)
		}

		block = builder.built()
		made =
			Made(
				parents.toIntArray(),
				named,
				kinds,
				inodes.toLongArray(),
				on.toIntArray(),
				seens.toIntArray(),
			)
	}

	private fun sample(count: Int): List<Int> =
		List(count) { random.nextInt(made.size) } + listOf(0, made.size - 1)

	@Test
	fun theTreeIsOfManyChunks() {
		assertEquals(made.size, block.size)
		assertTrue(block.chunks.count > 2 * 16) { "${block.chunks.count} chunks" }
	}

	@Test
	fun whatIsPackedIsReadBackWholeAsItWas() {
		val columns = block.columns()

		assertArrayEquals(made.parent, columns.parent)
		assertArrayEquals(made.inodes, columns.inodes)
		assertArrayEquals(made.seen, columns.seen)
		assertEquals(
			made.device.map { devices[it] },
			columns.device.map { block.devices[it.toInt()] },
		)
		assertArrayEquals(
			ByteArray(made.size) { made.kinds[it].ordinal.toByte() },
			columns.kinds,
		)
		for (entry in 0 until made.size)
			assertArrayEquals(
				made.names[entry],
				columns.names.copyOfRange(columns.nameAt[entry], columns.nameAt[entry + 1]),
			)
	}

	@Test
	fun anEntryIsReadFromItsOwnChunk() {
		for (entry in sample(5_000)) {
			assertEquals(made.kinds[entry], block.kindOf(entry))
			assertArrayEquals(made.names[entry], block.nameOf(entry))
			assertEquals(made.names[entry].size, block.nameLength(entry))
			assertEquals(made.end[entry], block.endOf(entry))
			assertEquals(made.inodes[entry], block.inodeOf(entry))
			assertEquals(made.seen[entry], block.seenOf(entry))
			assertEquals(devices[made.device[entry]], block.deviceOf(entry))
			assertEquals(made.where(entry), block.whereOf(entry))
			assertEquals(
				made.parent[entry],
				block.holding(entry).let { it.parent[entry - it.first] },
			)
		}
	}

	@Test
	fun everyChunkSaysWhatItStartsIn() {
		for (chunk in 0 until block.chunks.count) {
			val head = block.chunks.head(chunk)
			val first = chunk * Chunks.EACH
			val path =
				generateSequence(first) {
					made.parent[it].takeIf { parent ->
						parent >= 0
					}
				}.toList().asReversed()

			assertArrayEquals(path.toIntArray(), head.entries)
			assertArrayEquals(IntArray(path.size) { made.end[path[it]] }, head.ends)
			path.forEachIndexed {
				level,
				entry,
				->
				assertArrayEquals(made.names[entry], head.names[level])
			}
		}
	}

	@Test
	fun aChildIsFoundByItsNameWhereverItsFolderReaches() {
		// Every entry is its parent's child of its name: those that span chunks, start one, or lie inside one.
		for (entry in 1 until made.size)
			assertEquals(
				entry,
				block.childNamed(made.parent[entry], made.names[entry], Ranges.NONE),
			) {
				"entry $entry of ${made.size}"
			}

		for (entry in sample(2_000))
			assertEquals(entry, block.locate(made.where(entry), Ranges.NONE))
	}

	@Test
	fun aNameNoChildHasFindsNothing() {
		val absent =
			listOf("", "!", "zzzz", "file", "top", "n1", "ÿ").map {
				it.encodeToByteArray()
			}

		for (entry in sample(2_000).filter { made.kinds[it] == Kind.Directory })
			for (name in absent + (made.names[entry] + 1.toByte()))
				if ((entry + 1 until made.end[entry]).none {
						made.parent[it] == entry &&
							made.names[it].contentEquals(name)
					}
				)
					assertNull(block.childNamed(entry, name, Ranges.NONE))

		// What is not a folder has no children, and what is hidden is not found.
		val file = (1 until made.size).first { made.kinds[it] != Kind.Directory }

		assertNull(block.childNamed(file, "x".encodeToByteArray(), Ranges.NONE))
		assertNull(
			block.childNamed(
				made.parent[file],
				made.names[file],
				Ranges.of(
					intArrayOf(
						file,
						file + 1,
					),
				),
			),
		)
	}

	@Test
	fun childrenAreListedInOrder() {
		for (folder in sample(500).filter { made.kinds[it] == Kind.Directory } + listOf(0, 1))
			assertEquals(
				(folder + 1 until made.end[folder]).filter { made.parent[it] == folder },
				block.childrenOf(folder, Ranges.NONE),
			)
	}

	@Test
	fun seenOtherwiseIsTheSameBlockButForThat() {
		val seen = IntArray(made.size) { it * 31 }
		val other = block.seenAs(seen)

		assertArrayEquals(seen, other.seens())
		assertArrayEquals(made.seen, block.seens())
		assertArrayEquals(block.columns().names, other.columns().names)
		assertArrayEquals(block.columns().inodes, other.columns().inodes)
		assertEquals(block, other.seenAs(made.seen))
		assertTrue(block != other)
	}

	@Test
	fun aFolderIsFoundByItsDeviceAndInode() {
		val index = Index.of(block)

		for (folder in sample(3_000).filter { made.kinds[it] == Kind.Directory && it > 0 }) {
			val id = FileId(devices[made.device[folder]].kernel, made.inodes[folder])

			assertTrue(made.where(folder) in index.foldersAt(id)) { "folder $folder" }
		}
	}

	@Test
	fun childrenOutOfOrderAreNoBlock() {
		val unordered = BlockBuilder(Where.ROOT)
		val root = unordered.add(-1, ByteArray(0), Kind.Directory, devices[0], 1)

		unordered.add(root, "b".encodeToByteArray(), Kind.File, devices[0], 2)
		unordered.add(root, "a".encodeToByteArray(), Kind.File, devices[0], 3)
		assertThrows(IllegalArgumentException::class.java) { unordered.built() }

		val twice = BlockBuilder(Where.ROOT)
		val top = twice.add(-1, ByteArray(0), Kind.Directory, devices[0], 1)

		twice.add(top, "a".encodeToByteArray(), Kind.File, devices[0], 2)
		twice.add(top, "a".encodeToByteArray(), Kind.File, devices[0], 3)
		assertThrows(IllegalArgumentException::class.java) { twice.built() }
	}

	private fun Chunks.Packed.with(
		head: Chunks.Head = this.head,
		shape: ByteArray = this.shape,
		names: ByteArray = this.names,
		inodes: ByteArray = this.inodes,
	) = Chunks.Packed(head, shape, names, case, seen, device, inodes)

	private fun Chunks.Head.with(
		entries: IntArray = this.entries,
		ends: IntArray = this.ends,
		names: List<ByteArray> = this.names,
	) = Chunks.Head(entries, ends, names)

	/** A stream unpacked, [change]d, and packed again. */
	private fun repacked(stream: ByteArray, change: (ByteArray) -> ByteArray): ByteArray =
		Zstd.compress(
			change(Zstd.decompress(stream, Zstd.getFrameContentSize(stream).toInt())),
			3,
		)

	/** The block that [packed] are, read as a file's chunks are: checked to be one. */
	private fun read(
		packed: List<Chunks.Packed>,
		size: Int = block.size,
		on: List<Device> = block.devices,
	): Block = Block.read(block.root, on, Chunks.read(size, packed))

	/** [block]'s chunks, the one at [which] made [other]. */
	private fun but(
		which: Int,
		other: (Chunks.Packed) -> Chunks.Packed,
	): List<Chunks.Packed> =
		block.chunks.packed.mapIndexed { at, it ->
			if (at == which)
				other(it)
			else
				it
		}

	@Test
	fun chunksReadAreTheBlockTheyWereWrittenFrom() {
		assertEquals(block, read(block.chunks.packed))
	}

	@Test
	fun chunksThatAreNoTreeAreNoBlock() {
		val packed = block.chunks.packed
		val last = { head: Chunks.Head -> head.depth }

		val wrong: Map<String, () -> Block> =
			mapOf(
				"a chunk that starts in a folder ending elsewhere" to {
					read(
						but(5) {
							it.with(
								head =
									it.head.with(
										ends =
											it.head.ends.copyOf().also { ends ->
												ends[1]++
											},
									),
							)
						},
					)
				},
				"a chunk whose first entry ends elsewhere" to {
					read(
						but(5) {
							it.with(
								head =
									it.head.with(
										ends =
											it.head.ends.copyOf().also { ends ->
												ends[last(it.head)]++
											},
									),
							)
						},
					)
				},
				"a chunk that starts in another folder" to {
					read(
						but(5) {
							it.with(
								head =
									it.head.with(
										entries =
											it.head.entries.copyOf().also { entries ->
												entries[1]++
											},
									),
							)
						},
					)
				},
				"a chunk that starts in a folder named otherwise" to {
					read(
						but(5) {
							it.with(
								head =
									it.head.with(
										names =
											listOf("other".encodeToByteArray()) + it.head.names.drop(1),
									),
							)
						},
					)
				},
				"a chunk that starts less deep than it does" to {
					read(
						but(5) {
							it.with(
								head =
									Chunks.Head(
										it.head.entries.copyOf(it.head.depth),
										it.head.ends.copyOf(it.head.depth),
										it.head.names.dropLast(1),
									),
							)
						},
					)
				},
				"a shape cut short" to {
					read(
						but(7) { it.with(shape = repacked(it.shape) { raw -> raw.copyOf(raw.size - 1) }) },
					)
				},
				"a shape with more after it" to {
					read(but(7) { it.with(shape = repacked(it.shape) { raw -> raw + 0 }) })
				},
				"a folder said to hold more than it does" to {
					// The last of the first chunk's shape is how many entries its last folder holds.
					read(
						but(0) {
							it.with(
								shape =
									repacked(it.shape) { raw ->
										raw.copyOf().also { bytes ->
											bytes[
												bytes.size -
													1,
											]++
										}
									},
							)
						},
					)
				},
				"a shape that is no stream" to
					{ read(but(7) { it.with(shape = byteArrayOf(1, 2, 3)) }) },
				"inodes cut short" to {
					read(
						but(
							7,
						) { it.with(inodes = repacked(it.inodes) { raw -> raw.copyOf(raw.size - 1) }) },
					)
				},
				"inodes with more after them" to {
					read(but(7) { it.with(inodes = repacked(it.inodes) { raw -> raw + 0 }) })
				},
				"names cut short" to {
					read(
						but(7) { it.with(names = repacked(it.names) { raw -> raw.copyOf(raw.size - 1) }) },
					)
				},
				"names folded that hold a capital" to {
					read(
						but(7) {
							it.with(
								names =
									repacked(it.names) { raw ->
										raw.copyOf().also { bytes ->
											val at =
												bytes.indexOfFirst { byte ->
													byte in
														'a'.code.toByte()..'z'.code.toByte()
												}

											bytes[at] = (bytes[at] - 32).toByte()
										}
									},
							)
						},
					)
				},
				"two chunks, each where the other was" to {
					read(packed.take(3) + packed[4] + packed[3] + packed.drop(5))
				},
				"a chunk too few" to { read(packed.dropLast(1)) },
				"an entry more than the chunks hold" to { read(packed, size = block.size + 1) },
				"entries on a device the block is not on" to
					{ read(packed, on = block.devices.take(1)) },
			)

		for ((what, made) in wrong)
			assertThrows(IllegalArgumentException::class.java, { made() }, what)
	}

	/** The entries of [made] whose names' stems, folded, hold [word]: what a bare word of a query asks for. */
	private fun holding(word: String): List<Int> {
		val needle = Fold.folded(word.encodeToByteArray())

		return (1 until made.size).filter { entry ->
			val name = Fold.folded(made.names[entry])

			(0..Block.stemLength(name, 0, name.size) - needle.size).any {
				java.util.Arrays.equals(name, it, it + needle.size, needle, 0, needle.size)
			}
		}
	}

	private fun found(index: Index, word: String): Results =
		(index.search(query { +word(word) }) as Searched.Found).results

	@Test
	fun aSearchOverEveryChunkFindsWhatEachNameSays() {
		val index = Index.of(block)

		for (word in listOf("n3", "CAMEL", "日本", "_1", "bottom", "nothing-is-named-this")) {
			val results = found(index, word)
			val expected = holding(word)

			assertEquals(expected.size, results.size) { word }
			assertEquals(
				expected.map(made::where).toSet(),
				results.map { it.where }.toSet(),
			) { word }
		}
	}

	@Test
	fun aChunksNamesAreLookedThroughBeforeOrAfterItIsRead_AndReadOnce() {
		val chunks = block.chunks
		val chunk = Chunk(Chunks.EACH)
		val there = arrayOf("file00010.txt".encodeToByteArray())
		val nowhere = arrayOf("nothing-is-named-this".encodeToByteArray())

		// Read and its names looked at, as a search with nothing to look for leaves it: then looked through.
		chunks.read(0, chunk).folded
		assertTrue(chunks.holds(0, there, chunk))
		assertTrue(!chunks.holds(0, nowhere, chunk))
		// Every one is to be there; and another chunk's names are not this one's.
		assertTrue(!chunks.holds(0, there + nowhere, chunk))
		assertTrue(!chunks.holds(chunks.count - 1, there, chunk))

		// Looked through and then read: what is read is the chunk, as it is read with no looking first.
		for (which in listOf(0, 7, chunks.count - 1)) {
			val plain = chunks.read(which, Chunk(Chunks.EACH))

			chunks.holds(which, nowhere, chunk)
			chunks.read(which, chunk)
			assertEquals(plain.count, chunk.count)
			for (at in 0 until plain.count) {
				assertArrayEquals(plain.nameOf(at), chunk.nameOf(at))
				assertEquals(plain.stem(at), chunk.stem(at))
			}
		}
	}

	@Test
	fun aSearchFindsTheSameWhateverItsThreadsReadBefore() {
		val index = Index.of(block)

		// A search with a text to look for after one with none, and after one for another text, over and over: the
		// threads' chunks are left by each as the next finds them.
		repeat(3) {
			for (word in listOf("e", "bottom", "n3", "file00010", "CAMEL")) {
				val expected = holding(word)

				assertEquals(
					expected.map(made::where).toSet(),
					found(index, word)
						.map {
							it.where
						}.toSet(),
				) { word }
			}
		}
	}

	@Test
	fun whatASearchFindsAndItsOrderAreTheSameHoweverManyChunksACoreIsGiven() {
		val index = Index.of(block)

		for (word in listOf("e", "file", "n3", "bottom")) {
			val query = query { +word(word) }

			fun ordered(chunks: Int): List<Where> =
				(index.searched(query, SearchContext(), chunks) as Searched.Found).results.map {
					it.where
				}

			// Shared out among the cores in slices of one size and then of others, which they take in whatever
			// order: the first of what is found are the same ones, in the same order, each time.
			val most = ordered(MOST_CHUNKS_A_SLICE)

			repeat(3) {
				for (chunks in listOf(1, CHUNKS_A_SLICE))
					assertEquals(most, ordered(chunks)) { "$word, $chunks chunks a slice" }
			}
		}
	}

	@Test
	fun aGlobOfOneTextFindsWhatTheSameGlobMatchedAsAGlobDoes() {
		val index = Index.of(block)

		fun found(text: String, start: Boolean, end: Boolean): Set<Where> =
			(
				index.search(
					query {
						+word(text, start, end)
					},
				) as Searched.Found
			).results.map { it.where }.toSet()

		// Each glob beside one that says the same with a class in it, which is matched as a glob in full.
		val alike =
			listOf(
				"*.txt" to "*[.]txt",
				"n3*" to "n[3]*",
				"*camel*" to "*c[a]mel*",
				"*_1*.tar*" to "*_[1]*.tar*",
			)

		for ((plain, classed) in alike)
			for (start in listOf(false, true))
				for (end in listOf(false, true))
					assertEquals(found(classed, start, end), found(plain, start, end)) {
						"$plain, $start, $end"
					}

		for ((plain, _) in alike)
			assertTrue(found(plain, start = false, end = false).isNotEmpty()) { plain }
		assertTrue(found("n3*", start = true, end = false).isNotEmpty())
		assertTrue(found("*.txt", start = false, end = true).isNotEmpty())
	}

	@Test
	fun whatIsHiddenIsPassedOverWhereverItLies() {
		// A tree hidden from inside one chunk to inside another some chunks on, and one hidden within a chunk.
		val wide =
			(1 until made.size).first {
				made.end[it] - it > 3 * Chunks.EACH &&
					made.parent[it] == 0 &&
					it > 12_000
			}
		val narrow = (made.end[wide] until made.size).first { made.end[it] - it in 3..50 }

		val index =
			Index.of(
				block,
				Ranges.of(intArrayOf(wide, made.end[wide], narrow, made.end[narrow])),
			)

		val expected =
			holding("n2").filter {
				it !in wide until made.end[wide] &&
					it !in narrow until made.end[narrow]
			}

		assertTrue(expected.size < holding("n2").size)
		assertEquals(
			expected.map(made::where).toSet(),
			found(index, "n2")
				.map {
					it.where
				}.toSet(),
		)

		// Made again without what is hidden, it is the tree without it.
		val kept =
			(1 until made.size).filter {
				it !in wide until made.end[wide] &&
					it !in narrow until made.end[narrow]
			}

		assertEquals(kept.map(made::where), index.compacted().entries().map { it.where })
	}

	@Test
	fun theFirstResultsAreByNameAndTheRestByPath() {
		val index = Index.of(block)
		val results = found(index, "file")
		val entryAt = (0 until made.size).associateBy(made::where)
		val entries = results.map { entryAt.getValue(it.where) }
		val names = results.names().map { Fold.folded(it.encodeToByteArray()) }

		fun byName(one: Int, other: Int): Int =
			Results.byNameOrder(names[one], 0, names[one].size, names[other], 0, names[other].size)

		// More of one score than are put in order by name: the folder of files named alike.
		val top = results.scoreOf(0)
		val equals = results.indices.count { results.scoreOf(it) == top }

		assertTrue(equals > Results.EXACT) { "$equals of the best score" }

		for (rank in 1 until results.size) {
			val same = results.scoreOf(rank) == results.scoreOf(rank - 1)

			assertTrue(results.scoreOf(rank) <= results.scoreOf(rank - 1))
			when {
				!same -> Unit
				// By name, and by path among names alike.
				rank < Results.EXACT ->
					assertTrue(
						byName(rank - 1, rank) < 0 ||
							(byName(rank - 1, rank) == 0 && entries[rank - 1] < entries[rank]),
					)
				// Past those, in the block's order, which is that of their paths.
				rank > Results.EXACT -> assertTrue(entries[rank - 1] < entries[rank]) { "rank $rank" }
			}
		}

		// None of the rest of that score comes before the last of the first by name.
		for (rank in Results.EXACT until equals)
			assertTrue(byName(Results.EXACT - 1, rank) <= 0) { "rank $rank" }
	}

	@Test
	fun whatIsAskedOfEveryResultIsWhatIsAskedOfEach() {
		val results = found(Index.of(block), "n")
		val names = results.names()

		val notes =
			results.noted { kind, extension, dotted ->
				(
					kind.ordinal + (if (dotted) 32 else 0) + (
						if (extension ==
							Extension.NONE
						) 64 else 0
					)
				).toByte()
			}

		assertTrue(results.size > 3 * Chunks.EACH)
		for (rank in results.indices step 7) {
			val name = results.nameOf(rank)

			assertEquals(name, names[rank])
			assertEquals(
				results.kindOf(rank).ordinal + (if (name.startsWith(".")) 32 else 0) +
					(
						if (Extension.of(name) == Extension.NONE)
							64
						else
							0
					),
				notes[rank].toInt(),
			)
		}
	}

	private companion object {
		val KINDS = Kind.entries.filter { it != Kind.Directory }
	}
}
