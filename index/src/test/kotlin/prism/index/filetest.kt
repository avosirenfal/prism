package prism.index

import com.github.luben.zstd.Zstd
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.zip.CRC32C
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.index.query.query

/**
 * The index's file: written and read back to the same index; changes appended, as versions before this wrote them,
 * and read back as they were made; a frame cut short or damaged dropped; and the store that keeps an index and its
 * file, writing it whole when it is asked to and only where the file is behind.
 */
class FileTest {
	@TempDir
	lateinit var root: Path

	@TempDir
	lateinit var state: Path

	private val indexer = Indexer(mounts = emptyList())

	private val file: Path get() = state.resolve("index.prism")

	private fun made(vararg files: String) =
		files.forEach {
			root
				.resolve(it)
				.also { path ->
					path.parent.createDirectories()
				}.writeText(it)
		}

	private fun where(path: String) = Where.of(root.resolve(path))

	private fun Index.shape(): List<String> =
		entries().map {
			"${it.where} ${it.kind} ${it.device} ${it.inode}"
		}

	private fun read(): IndexRead.Read = IndexFile.read(file) as IndexRead.Read

	@Test
	fun anIndexWrittenIsTheIndexRead() {
		made("docs/a.txt", "docs/b.md", "music/c.flac")

		val later =
			Indexer(
				mounts = emptyList(),
				clock =
					java.time.Clock.fixed(
						Instant.parse("2026-11-01T12:30:00Z"),
						java.time.ZoneOffset.UTC,
					),
			)

		val first = Index.EMPTY.with(indexer.index(root))

		made("docs/new.txt")

		// Through a graft and compacted as it is written.
		val index = first.with(later.reread(where("docs/new.txt"))!!)

		IndexFile.write(file, index)

		val read = read()

		assertFalse(read.torn)
		assertEquals(file.fileSize(), read.length)
		assertEquals(0, read.changes)
		assertEquals(index.roots, read.index.roots)
		assertEquals(index.shape(), read.index.shape())
		assertEquals(
			Instant.parse("2026-11-01T12:30:00Z"),
			read.index.seenAt(where("docs/new.txt")),
		)
		assertEquals(null, read.index.seenAt(where("docs/a.txt")))
	}

	@Test
	fun anIndexWithMuchPutInSinceItWasCompactIsCompactedThoughThatIsLittleOfIt() {
		val disk =
			Device(
				prism.platform.Dev(259, 1),
				prism.platform.KernelDev(prism.platform.Dev(259, 1)),
				"ext4",
			)

		// Large enough that the files made below are never an eighth of it.
		val held =
			BlockBuilder(Where.ROOT)
				.also { builder ->
					val top = builder.add(-1, ByteArray(0), Kind.Directory, disk, 1)
					val docs = builder.add(top, "docs".encodeToByteArray(), Kind.Directory, disk, 2)

					for (file in 0 until 400_000)
						builder.add(
							docs,
							"f%06d".format(file).encodeToByteArray(),
							Kind.File,
							disk,
							10L + file,
						)
				}.built()

		val store = IndexStore.inMemory(Index.of(setOf(Where.ROOT), listOf(held)))

		fun make(file: Int) {
			val where = Where.of(Path.of("/docs/new%05d".format(file)))

			store.make(
				listOf(
					Change.Present(
						BlockBuilder(where)
							.also { it.add(-1, where.name, Kind.File, disk, 1_000_000L + file) }
							.built(),
					),
				),
			)
		}

		// A file made is kept beside the root's block, until what is kept so has come to too much.
		for (file in 0 until IndexStore.GRAFTED)
			make(file)
		assertEquals(IndexStore.GRAFTED, store.index.grafted)
		assertTrue(store.index.loose * 8L < store.index.size)

		make(IndexStore.GRAFTED)
		assertEquals(0, store.index.grafted)
		assertEquals(0, store.index.loose)
		assertEquals(400_002 + IndexStore.GRAFTED + 1, store.index.size)
		assertTrue(store.index.find(Where.of(Path.of("/docs/new00007"))) != null)
	}

	@Test
	fun theSnapshotIsCompressed() {
		val names = (1..500).map { "img_%04d.jpg".format(it) }

		made(*names.map { "photos/2026/$it" }.toTypedArray())
		IndexFile.write(file, Index.EMPTY.with(indexer.index(root)))

		// A block's chunks are packed as they are held, so the payload is small already: against the names alone.
		val frame = ByteBuffer.wrap(file.readBytes(), 16, 16).order(ByteOrder.LITTLE_ENDIAN)
		val payload = frame.getInt(20)
		val stored = frame.getInt(24)
		val named = names.sumOf { it.length }

		assertTrue(payload * 3 < named, "a payload of $payload bytes for $named bytes of names")
		assertTrue(stored <= payload + 64, "$stored bytes stored of $payload")
	}

	@Test
	fun changesAppendedAreReadBackAsTheyWereMade() {
		made("a/one.txt", "b/two.txt")

		val first = Index.EMPTY.with(indexer.index(root))
		var length = IndexFile.write(file, first)

		made("a/three.txt")
		root.resolve("b/two.txt").deleteExisting()

		val changes =
			listOfNotNull(indexer.reread(where("a")), indexer.reread(where("b/two.txt")))

		length = IndexFile.append(file, length, changes.take(1))
		length = IndexFile.append(file, length, changes.drop(1))

		val read = read()
		val made = first.with(changes)

		assertEquals(length, read.length)
		assertTrue(read.changes > 0)
		assertEquals(made.shape(), read.index.shape())
		assertEquals(made.seenAt(where("a/three.txt")), read.index.seenAt(where("a/three.txt")))
		assertEquals(
			setOf(where("a/three.txt")),
			(
				read.index.search(
					query {
						+word("three")
					},
				) as Searched.Found
			).results.map { it.where }.toSet(),
		)

		// Appending the same changes again changes nothing: they say what is so.
		IndexFile.append(file, length, changes)
		assertEquals(made.shape(), read().index.shape())
	}

	@Test
	fun aFrameCutShortIsDroppedAndWrittenOver() {
		made("a/one.txt")

		val index = Index.EMPTY.with(indexer.index(root))
		val length = IndexFile.write(file, index)

		made("a/two.txt")

		val change = listOfNotNull(indexer.reread(where("a/two.txt")))
		val whole = IndexFile.append(file, length, change)

		// A crash partway through writing the frame: half of it on disk.
		file.writeBytes(file.readBytes().copyOf(((length + whole) / 2).toInt()))

		val torn = read()

		assertTrue(torn.torn)
		assertEquals(length, torn.length)
		assertEquals(index.shape(), torn.index.shape())

		// The next frame goes where the torn one began.
		IndexFile.append(file, torn.length, change)
		assertFalse(read().torn)
		assertEquals(index.with(change).shape(), read().index.shape())
	}

	@Test
	fun aFrameDamagedIsDropped() {
		made("a/one.txt")

		val index = Index.EMPTY.with(indexer.index(root))
		val length = IndexFile.write(file, index)

		made("a/two.txt")
		IndexFile.append(file, length, listOfNotNull(indexer.reread(where("a/two.txt"))))

		val bytes = file.readBytes()

		bytes[bytes.size - 3] = (bytes[bytes.size - 3].toInt() xor 0x5A).toByte()
		file.writeBytes(bytes)

		assertTrue(read().torn)
		assertEquals(index.shape(), read().index.shape())
	}

	@Test
	fun anIndexOfManyChunksWrittenIsTheIndexRead() {
		made(*(0 until 9_000).map { "d%02d/Name %04d.TXT".format(it / 300, it) }.toTypedArray())

		val index = Index.EMPTY.with(indexer.index(root))

		IndexFile.write(file, index)

		val read = read()

		assertFalse(read.torn)
		assertEquals(index.shape(), read.index.shape())
		assertEquals(
			(index.search(query { +word("name 45") }) as Searched.Found).results.names(),
			(read.index.search(query { +word("name 45") }) as Searched.Found).results.names(),
		)
		assertEquals(
			100,
			(
				read.index.search(
					query {
						+word("name 45")
					},
				) as Searched.Found
			).results.size,
		)
	}

	@Test
	fun aSnapshotWhoseChunksAreNoTreeIsDropped() {
		made("a/one.txt")
		IndexFile.write(file, Index.EMPTY.with(indexer.index(root)))

		// The frame, whole and sound, but for one byte of its payload: where its one chunk says it starts, which is
		// the last place the payload has the root's name.
		val bytes = file.readBytes()
		val frame = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
		val payload = Zstd.decompress(bytes.copyOfRange(32, bytes.size), frame.getInt(20))
		val name = root.fileName.toString().encodeToByteArray()

		val at =
			(payload.size - name.size downTo 0).first {
				java.util.Arrays.equals(payload, it, it + name.size, name, 0, name.size)
			}

		payload[at] = (payload[at].toInt() xor 1).toByte()

		val stored = Zstd.compress(payload, 3)
		val crc = CRC32C().also { it.update(stored) }

		file.writeBytes(
			bytes.copyOf(20) +
				ByteBuffer
					.allocate(12)
					.order(ByteOrder.LITTLE_ENDIAN)
					.putInt(payload.size)
					.putInt(stored.size)
					.putInt(crc.value.toInt())
					.array() +
				stored,
		)

		val read = read()

		assertTrue(read.torn)
		assertEquals(16, read.length)
		assertTrue(read.index.roots.isEmpty())
	}

	@Test
	fun whatIsNotAnIndexIsSaidSo() {
		assertEquals(IndexRead.Missing, IndexFile.read(file))

		file.writeText("not an index at all")
		assertInstanceOf(IndexRead.Unreadable::class.java, IndexFile.read(file))
	}

	@Test
	fun aStoreStartsEmptyWhereThereIsNoFileAndReadsWhereThereIsOne() {
		made("docs/a.txt", "docs/b.txt")

		val store = IndexStore.open(file)

		assertEquals(IndexStore.Origin.Missing, store.origin)
		assertEquals(0, store.index.size)
		assertFalse(file.exists())

		// What is made is written when a write is asked for, the whole index at once; and not before.
		assertTrue(store.unwritten)
		store.make(listOf(indexer.index(root)))
		assertFalse(file.exists())
		store.write()
		assertTrue(file.exists())
		assertFalse(store.unwritten)

		made("docs/c.txt")
		store.make(listOfNotNull(indexer.reread(where("docs/c.txt"))))
		store.write()

		val reopened = IndexStore.open(file)

		assertEquals(IndexStore.Origin.Read(torn = false), reopened.origin)
		assertEquals(store.index.shape(), reopened.index.shape())

		// A file of something else is said to be, and written over by the next write.
		file.writeText("something else")

		val over = IndexStore.open(file)

		assertInstanceOf(IndexStore.Origin.Unreadable::class.java, over.origin)
		over.make(listOf(indexer.index(root)))
		over.write()
		assertEquals(store.index.shape(), IndexStore.open(file).index.shape())
	}

	@Test
	fun aStoreInMemoryWritesNothing() {
		made("a.txt")

		val store = IndexStore.inMemory()

		store.make(listOf(indexer.index(root)))
		store.write()
		assertFalse(store.unwritten)
		assertEquals(IndexStore.Origin.Memory, store.origin)
		assertEquals(
			listOf(Where.of(root.resolve("a.txt"))),
			store.index
				.entries()
				.map {
					it.where
				}.drop(1),
		)
		assertEquals(emptyList<Path>(), Files.list(state).use { it.toList() })
	}

	@Test
	fun aStoreWritesItsIndexWhole_AndOnlyWhereTheFileIsBehindIt() {
		made(*(1..50).map { "docs/file$it.txt" }.toTypedArray())

		val store =
			IndexStore.open(file).also {
				it.make(listOf(indexer.index(root)))
				it.write()
			}

		fun stamp() = Files.getLastModifiedTime(file) to file.fileSize()

		// Changes are made in memory, and the file is as it was until a write is asked for.
		val before = stamp()

		for (round in 1..40) {
			made("docs/new$round.txt")
			store.make(listOfNotNull(indexer.reread(where("docs/new$round.txt"))))
		}
		assertEquals(before, stamp())
		assertEquals(
			Index.EMPTY.with(indexer.index(root)).shape(),
			store.index.compacted().shape(),
		)

		// Written, it is one snapshot of the index as it now is, compact: nothing is added after it.
		store.write()

		val read = read()

		assertEquals(0L to false, read.changes to read.torn)
		assertEquals(file.fileSize(), read.length)
		assertEquals(0, store.index.loose)
		assertEquals(Index.EMPTY.with(indexer.index(root)).shape(), read.index.shape())

		// With nothing made since, a write writes nothing: the file is not touched.
		val written = stamp()

		Files.setLastModifiedTime(
			file,
			java.nio.file.attribute.FileTime
				.fromMillis(1_000),
		)
		store.write()
		assertEquals(1_000L, Files.getLastModifiedTime(file).toMillis())
		assertEquals(written.second, file.fileSize())

		// Nothing was left half written beside it, and the store reads as it holds.
		assertEquals(
			emptyList<String>(),
			Files.list(state).use { all ->
				all
					.map { it.fileName.toString() }
					.filter {
						it != "index.prism" &&
							!it.endsWith(".lock")
					}.toList()
			},
		)
		assertEquals(store.index.shape(), IndexStore.open(file).index.shape())
	}

	@Test
	fun theFileThatWasThereIsThereWholeUntilTheNewOneIs() {
		made("a.txt")

		val store =
			IndexStore.open(file).also {
				it.make(listOf(indexer.index(root)))
				it.write()
			}
		val old = file.readBytes()

		// A write that cannot finish (its folder taken away from under it) leaves the file as it was.
		made("b.txt")
		store.make(listOfNotNull(indexer.reread(where("b.txt"))))
		state.toFile().setWritable(false)
		try {
			org.junit.jupiter.api.Assumptions.assumeFalse(
				Files.isWritable(state),
				"runs as a user no folder refuses",
			)
			assertThrows(java.io.IOException::class.java) { store.write() }
			assertTrue(old.contentEquals(file.readBytes()))
		} finally {
			state.toFile().setWritable(true)
		}

		// And it is written the next time it is asked for: what could not be written was kept.
		store.write()
		assertEquals(store.index.shape(), IndexStore.open(file).index.shape())
		assertTrue(
			"b.txt" in
				IndexStore
					.open(file)
					.index
					.shape()
					.joinToString(),
		)
	}

	@Test
	fun aFileWithChangesAfterItsSnapshotIsReadAndThenWrittenAsOne() {
		made("a.txt")

		val length = IndexFile.write(file, Index.EMPTY.with(indexer.index(root)))

		made("b.txt")
		IndexFile.append(file, length, listOfNotNull(indexer.reread(where("b.txt"))))
		assertTrue(read().changes > 0)

		val store = IndexStore.open(file)

		assertEquals(IndexStore.Origin.Read(torn = false), store.origin)
		assertTrue("b.txt" in store.index.shape().joinToString())
		// Nothing was made in it, and still the file is not as one is written now: a write makes it so.
		store.write()
		assertEquals(0L, read().changes)
		assertEquals(store.index.shape(), read().index.shape())
	}

	@Test
	fun appendingAfterTheGoodPartCutsOffWhatFollowsIt() {
		made("a.txt")

		val length = IndexFile.write(file, Index.EMPTY.with(indexer.index(root)))

		Files.write(file, ByteArray(40) { 7 }, StandardOpenOption.APPEND)
		assertTrue(read().torn)

		val after = IndexFile.append(file, read().length, emptyList())

		assertEquals(after, file.fileSize())
		assertFalse(read().torn)
		assertTrue(after > length)
	}

	/**
	 * A file as a daemon leaves it after a day of work: one snapshot, and after it a great many changes, each of
	 * another folder. Reading it makes every one of them, and must take time in proportion to how many there are: it is
	 * read before a window opens. It once took time as their number squared, which was a minute for a day's changes.
	 *
	 * So the same is read with four times the changes, and may take no more than eight times as long: four, were it
	 * exactly in proportion, and sixteen, were it as the square. Each is the best of three readings, so that a pause
	 * of the machine's is not taken for the reading's.
	 */
	@Test
	fun aFileOfManyChangesIsReadInTimeInProportionToThem() {
		// Folders in folders, as they are on a disk: a hundred to each, so that no one folder holds them all.
		fun folder(at: Int) = "d${at / 100}/f${at % 100}"

		/** How long the file takes to read, in nanoseconds, once [folders] of the tree have each been changed in it. */
		fun readingAfter(from: Int, folders: Int): Long {
			var length = read().length

			// Twenty changes to a frame, as a flush writes what gathered since the last.
			(from until folders).chunked(20).forEach { batch ->
				batch.forEach { made("${folder(it)}/b.txt") }
				length =
					IndexFile.append(file, length, batch.map { indexer.reread(where(folder(it)))!! })
			}

			return (1..3).minOf {
				val began = System.nanoTime()

				read()
				System.nanoTime() - began
			}
		}

		(0 until MANY).forEach { made("${folder(it)}/a.txt") }
		IndexFile.write(file, Index.EMPTY.with(indexer.index(root)))

		val few = readingAfter(0, MANY / 4)
		val many = readingAfter(MANY / 4, MANY)
		val read = read()

		// Every change was made: each folder holds both its files, and the index is the one a fresh look gives.
		assertEquals(1 + MANY / 100 + MANY * 3, read.index.size)
		assertEquals(
			Index.EMPTY.with(indexer.index(root)).shape(),
			read.index.compacted().shape(),
		)
		assertTrue(
			many < few * 8,
			"${MANY / 4} changes read in ${few / 1_000_000} ms, and $MANY in ${many / 1_000_000} ms",
		)
	}

	private companion object {
		/** How many folders the file of many changes changes. */
		const val MANY = 6000
	}
}
