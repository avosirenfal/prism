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
		// A measurement, not a check: run when asked for (PRISM_BENCH=1), since it makes a hundred thousand files.
		assumeTrue(System.getenv("PRISM_BENCH") != null, "not asked for")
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

		// The kernel's own threads at work for this process while a ring is asked: the most seen at once.
		val workers =
			java.util.concurrent.atomic
				.AtomicInteger()

		val sampling =
			java.util.concurrent.atomic
				.AtomicBoolean(true)

		val sampler =
			Thread {
				while (sampling.get()) {
					val now =
						Files.list(Path.of("/proc/self/task")).use { tasks ->
							tasks
								.filter { task ->
									try {
										Files.readString(task.resolve("comm")).startsWith("iou-wrk")
									} catch (gone: java.io.IOException) {
										false
									}
								}.count()
								.toInt()
						}

					workers.accumulateAndGet(now, ::maxOf)
				}
			}.apply { start() }

		val bulk = timed(::ring)

		sampling.set(false)
		sampler.join()
		println("RING-BENCH kernel workers at once: ${workers.get()}")

		// The same asked by plain calls from as many threads as there are cores: what the workers are compared with.
		val cores = Runtime.getRuntime().availableProcessors()
		val names = (0 until 100_000).map { work.resolve("file-$it") }

		fun statted(threads: Int): Long =
			(0 until 5).minOf {
				measureNanoTime {
					names
						.chunked(names.size / threads + 1)
						.map { lot ->
							Thread {
								lot.forEach {
									Files.readAttributes(
										it,
										java.nio.file.attribute.BasicFileAttributes::class.java,
										java.nio.file.LinkOption.NOFOLLOW_LINKS,
									)
								}
							}.apply { start() }
						}.forEach { it.join() }
				}
			}

		println(
			"RING-BENCH stat alone by plain calls: 1 thread ${statted(1) / 1_000_000}ms, " +
				"$cores threads ${statted(cores) / 1_000_000}ms",
		)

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
