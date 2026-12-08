package prism.index

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * An index measured: its entries counted by what they are, its names told apart, its tree's shape, and its file's
 * frames; and that what is said of it holds none of its names.
 */
class MeasureTest {
	@TempDir
	lateinit var root: Path

	@TempDir
	lateinit var state: Path

	private val indexer = Indexer(mounts = emptyList())

	private fun made(vararg files: String) =
		files.forEach {
			root
				.resolve(it)
				.also { path ->
					path.parent.createDirectories()
				}.writeText(it)
		}

	private fun measured(): Measured = Measured.of(Index.EMPTY.with(indexer.index(root)))

	private fun count(figure: Figure): Long = (figure as Figure.Count).value

	private fun bytes(figure: Figure): Long = (figure as Figure.Bytes).value

	private fun part(figure: Figure): Long = (figure as Figure.Share).part

	@Test
	fun entriesAreCountedByWhatTheyAre() {
		made("docs/Readme.TXT", "docs/notes.txt", "music/readme.txt", "music/live/song.flac")

		val measured = measured()

		// The root, three folders and four files.
		assertEquals(8, measured.entries)
		assertEquals(4, part(measured["kinds"]["Directory"]))
		assertEquals(4, part(measured["kinds"]["File"]))
		assertEquals(4, part(measured["the tree"]["folders"]))
		assertEquals(3, (measured["the tree"]["depth"] as Figure.Spread).most)
		assertEquals(4, count(measured["folders by device and inode"]["folders"]))
	}

	@Test
	fun namesAreToldApartAsTheyAreAndFolded() {
		made("a/Readme.txt", "b/readme.txt", "c/readme.txt", "c/other.md")

		val measured = measured()
		val names =
			root.fileName.toString().length + "abc".length + "Readme.txt".length * 3 +
				"other.md".length

		assertEquals(names.toLong(), bytes(measured["names"]["bytes"]))

		// The root's, three folders', Readme.txt, readme.txt and other.md; folded, the two readmes are one.
		assertEquals(7, part(measured["names told apart"]["names"]))
		assertEquals(1, part(measured["names told apart"]["held more than once"]))
		assertEquals(2, part(measured["names told apart"]["entries so named"]))
		assertEquals(6, part(measured["names told apart, folded to one case"]["names"]))
		assertEquals(
			3,
			part(measured["names told apart, folded to one case"]["entries so named"]),
		)

		// One name starts with a capital, which is all that folding changes.
		assertEquals(1, part(measured["names"]["that folding changes"]))
		assertEquals(1, bytes(measured["names"]["bytes that folding changes"]))

		assertEquals(
			2,
			count(measured["extensions (folded, from the stem's end, the dot too)"]["told apart"]),
		)
	}

	@Test
	fun siblingsShareWhatTheirNamesStartWith() {
		made("photos/IMG_0001.jpg", "photos/IMG_0002.jpg", "photos/IMG_0003.jpg")

		val beside = measured()["names beside the sibling before them"]

		// The second and the third each share "IMG_000" with the one before.
		assertEquals(2, part(beside["entries with a sibling before"]))
		assertEquals(14, bytes(beside["bytes shared, in all"]))
	}

	@Test
	fun aFilesFramesAreMeasured() {
		made("docs/a.txt", "docs/b.txt")

		val file = state.resolve("index.prism")
		val index = Index.EMPTY.with(indexer.index(root))
		val length = IndexFile.write(file, index)
		val frames = IndexFile.frames(file)

		assertEquals(1, frames.size)
		assertTrue(frames.single().snapshot)
		assertEquals(length, 16L + 16 + frames.single().stored)

		val measured = Measured.of((IndexFile.read(file) as IndexRead.Read).index, frames)

		assertEquals(1, count(measured["the file's frames"]["snapshots"]))
		assertEquals(
			frames.single().stored.toLong(),
			bytes(measured["the file's frames"]["snapshots, stored"]),
		)
		assertEquals(emptyList<FrameSize>(), IndexFile.frames(state.resolve("none")))
	}

	@Test
	fun whatIsSaidHoldsNoName() {
		made("secrets/passwords.kdbx", "secrets/diary.odt", "taxes/return.pdf")

		val said = measured().said().joinToString("\n")

		listOf(
			"secrets",
			"passwords",
			"kdbx",
			"diary",
			"odt",
			"taxes",
			"return",
			root.fileName.toString(),
		).forEach {
			assertFalse(it in said) { "$it is said" }
		}
	}
}
