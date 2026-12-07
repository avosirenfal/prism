package prism.linux

import java.lang.foreign.Arena
import java.nio.file.Files
import java.nio.file.Path
import kotlin.concurrent.thread
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Memory freed is given back to the system, whatever was freed before it. */
class MallocTest {
	private fun residentMegabytes(): Long =
		Files
			.readAllLines(Path.of("/proc/self/status"))
			.first { it.startsWith("VmRSS") }
			.filter(Char::isDigit)
			.toLong() / 1024

	/** [megabytes] of memory outside the heap, written to and freed. */
	private fun held(megabytes: Long) =
		Arena.ofConfined().use { it.allocate(megabytes shl 20).fill(1) }

	@Test
	fun whatThreadsFreedIsNotKeptOnceALargeBlockWasFreed() {
		assertTrue(freedMemoryGivenBack())

		// A block mapped on its own and freed: what glibc, left to itself, takes for the size to keep from then on.
		held(megabytes = 30)

		val before = residentMegabytes()
		val decoding =
			(1..THREADS).map {
				thread {
					repeat(3) { held(megabytes = 12) }
					// The thread lives on, as a worker waiting for work does, and its arena with it.
					Thread.sleep(1500)
				}
			}

		Thread.sleep(1000)

		val kept = residentMegabytes() - before

		decoding.forEach(Thread::join)

		// Left to itself it keeps each thread's twelve: 190 MB or so here.
		assertTrue(kept < 50, "kept $kept MB of what $THREADS threads freed")
	}

	private companion object {
		const val THREADS = 16
	}
}
