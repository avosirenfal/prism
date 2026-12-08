package prism.app

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.cli.InputError
import prism.cli.Invocation
import prism.cli.invocation

/**
 * `prism measure --scan`: an index made of a folder and measured with no index file read or written, and nothing left
 * behind of the file it was written to on the way; and what is said where there is no file and none was asked to be
 * made.
 */
class MeasureCommandTest {
	@TempDir
	lateinit var root: Path

	private fun measured(vararg words: String): String =
		MeasureCommand
			.run(
				(invocation(MeasureCommand, words.toList()) as Invocation.Run).args,
			).text

	/** The folders this command left where temporary files go. */
	private fun left(): List<Path> =
		Path(System.getProperty("java.io.tmpdir")).listDirectoryEntries("prism-measure*")

	@Test
	fun aFolderScannedIsMeasuredWithNoIndexFile() {
		// Named as nothing the measures are: "the tree" is one of them.
		val tree = root.resolve("zebrafish")
		val file = root.resolve("index.prism")

		for (name in listOf("Quarterly Report.pdf", "notes/meeting.txt", "notes/todo.txt"))
			tree
				.resolve(name)
				.also { it.parent.createDirectories() }
				.writeText(name)

		val before = left()
		val said = measured("--scan", tree.toString(), "--file", file.toString())

		// The folder, the folder in it, and three files: read, written to a file of its own, and that read back.
		assertTrue(said.lines().first().startsWith("scanned in "), said.lines().first())
		assertTrue(Regex("""entries in blocks\s+5\b""").containsMatchIn(said), said)
		assertTrue(Regex("""snapshots\s+1\b""").containsMatchIn(said), said)

		// Numbers alone: none of its names, nor where it is.
		for (name in listOf("Quarterly", "meeting", "todo", "notes", tree.name, root.name))
			assertFalse(said.contains(name, ignoreCase = true), name)

		// No index file made where one would be, and nothing left of the one it was written to.
		assertFalse(file.exists())
		assertEquals(before, left())
	}

	@Test
	fun withNoFileAndNoScanItSaysHowToMeasureWithoutOne() {
		val missing = root.resolve("missing.prism")

		val refused =
			assertThrows(InputError::class.java) { measured("--file", missing.toString()) }

		assertTrue(refused.message!!.contains("--scan"), refused.message)
		assertFalse(Files.exists(missing))
	}
}
