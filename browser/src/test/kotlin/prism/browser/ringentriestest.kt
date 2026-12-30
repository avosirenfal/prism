package prism.browser

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectory
import kotlin.io.path.writeText
import kotlin.system.measureNanoTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.linux.Ring
import prime.linux.Sys

/** A folder read by asking the kernel about its entries in bulk reads as one read an entry at a time does. */
class RingEntriesTest {
	@TempDir
	lateinit var work: Path

	private fun ring(): Ring? = (Ring.open(256) as? Sys.Ok)?.value

	@Test
	fun aFolderAskedAboutInBulkReadsAsOneAskedAboutEntryByEntry() {
		assumeTrue(LinuxEntries.there && Ring.supported, "no io_uring here")

		(0 until 5000).forEach { n ->
			when (n % 5) {
				0 -> work.resolve("folder-$n").createDirectory()
				1 -> Files.createSymbolicLink(work.resolve("link-$n"), Path.of("folder-${n - 1}"))
				2 -> Files.createSymbolicLink(work.resolve("dangling-$n"), Path.of("nowhere"))
				else -> work.resolve("file-$n.txt").writeText("x".repeat(n % 97))
			}
		}

		val plain = LinuxEntries.all(work, asking = null).sortedBy { it.name }
		val bulk = LinuxEntries.all(work, asking = ::ring).sortedBy { it.name }

		assertEquals(5000, plain.size)
		assertEquals(plain, bulk)
		// A ring that cannot be had, or that fails, leaves the folder read as ever.
		assertEquals(plain, LinuxEntries.all(work, asking = { null }).sortedBy { it.name })

		// Too few to be worth a ring: none is asked for.
		val few = work.resolve("folder-0")

		few.resolve("only.txt").writeText("x")
		assertEquals(
			listOf("only.txt"),
			LinuxEntries
				.all(few, asking = {
					error("not asked for")
				})
				.map { it.name },
		)
	}

	@Test
	fun howLongEachTakes() {
		// A measurement, not a check: run when asked for (-Dprism.bench), since it makes a hundred thousand files.
		assumeTrue(System.getProperty("prism.bench") != null, "not asked for")
		assumeTrue(LinuxEntries.there && Ring.supported, "no io_uring here")
		repeat(100_000) { work.resolve("file-$it").writeText("") }

		fun timed(asking: (() -> Ring?)?): Long =
			(0 until 7)
				.map {
					measureNanoTime {
						assertEquals(100_000, LinuxEntries.all(work, asking = asking).size)
					}
				}.min()

		// Warmed, each; then the best of several.
		timed(null)
		timed(::ring)

		val plain = timed(null)
		val bulk = timed(::ring)

		// With nothing of it in memory (where this may say so to the kernel): each read once, the disk asked.
		fun cold(asking: (() -> Ring?)?): Long? {
			val drop = Path.of("/proc/sys/vm/drop_caches")

			if (!Files.isWritable(drop))
				return null
			Files.writeString(drop, "3")

			return measureNanoTime { LinuxEntries.all(work, asking = asking) }
		}

		val colds = (0 until 3).map { cold(null) to cold(::ring) }

		println(
			"RING-BENCH warm plain=${plain / 1_000_000}ms bulk=${bulk / 1_000_000}ms; cold " +
				colds.joinToString { (one, many) ->
					"plain=${one?.div(1_000_000)}ms bulk=${many?.div(1_000_000)}ms"
				},
		)
		assertTrue(plain > 0 && bulk > 0)
	}
}
