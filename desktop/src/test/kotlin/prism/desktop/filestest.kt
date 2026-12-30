package prism.desktop

import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class FilesTest {
	@TempDir
	lateinit var work: Path

	@Test
	fun aRenameIsNeverOverWhatIsThere() {
		val from = work.resolve("from.txt").also { it.writeText("from") }
		val there = work.resolve("there.txt").also { it.writeText("there") }
		val folder = work.resolve("folder").createDirectories()

		assertThrows(FileAlreadyExistsException::class.java) { renamed(from, there) }
		assertThrows(FileAlreadyExistsException::class.java) { renamed(from, folder) }
		assertEquals("from", from.readText())
		assertEquals("there", there.readText())

		// A link that leads nowhere is something there too.
		val dangling = Files.createSymbolicLink(work.resolve("dangling"), Path.of("nowhere"))

		assertThrows(FileAlreadyExistsException::class.java) { renamed(from, dangling) }

		val to = work.resolve("to.txt")

		assertEquals(to, renamed(from, to))
		assertEquals("from", to.readText())
		assertFalse(from.exists())
		assertEquals(folder.resolve("in"), renamed(to, folder.resolve("in")))
	}

	private fun tree(): Path {
		val root = work.resolve("tree")

		(0 until 6).forEach { a ->
			(0 until 5).forEach { b ->
				val deep =
					root
						.resolve("a$a")
						.resolve("b$b")
						.resolve("c")
						.createDirectories()

				(0 until 20).forEach { deep.resolve("file-$it").writeText("x") }
			}
		}
		root.resolve("empty").createDirectories()

		return root
	}

	@Test
	fun aFolderIsDeletedWithAllItHolds_ALinkItselfAndNeverWhatItLeadsTo_EachEntryAskedAboutOnce() {
		val kept = work.resolve("kept").createDirectories()

		kept.resolve("precious.txt").writeText("precious")

		val root = tree()

		Files.createSymbolicLink(root.resolve("a0").resolve("out"), kept)
		Files.createSymbolicLink(root.resolve("to-file"), kept.resolve("precious.txt"))

		val there = Files.walk(root).use { it.toList() }.toSet()
		val asked = ArrayList<Path>()

		assertTrue(erased(root) { asked.add(it) })
		assertFalse(Files.exists(root, LinkOption.NOFOLLOW_LINKS))
		assertEquals("precious", kept.resolve("precious.txt").readText())
		// Every entry once, and each folder after what it held.
		assertEquals(there, asked.toSet())
		assertEquals(there.size, asked.size)
		asked.forEachIndexed { at, entry ->
			assertTrue(
				asked.subList(at + 1, asked.size).none { it.startsWith(entry) && it != entry },
			)
		}
		assertEquals(root, asked.last())
	}

	@Test
	fun stoppedPartOfTheWay_WhatWasNotReachedIsAsItWas() {
		val root = tree()
		val all = Files.walk(root).use { it.count() }
		var asked = 0

		assertFalse(erased(root) { ++asked <= 150 })
		assertTrue(Files.isDirectory(root))
		assertEquals(all - 150, Files.walk(root).use { it.count() })
		// And the rest goes when asked again.
		erased(root)
		assertFalse(root.exists())
	}

	@Test
	fun byItsWholePathAFolderGoesTheSameWay() {
		val root = tree()

		assertTrue(erasedByPath(root, { true }, itself = false))
		assertEquals(emptyList<Path>(), Files.list(root).use { it.toList() })
	}
}
