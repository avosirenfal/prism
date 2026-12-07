package prism.window

import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import prism.platform.Os

/**
 * What another program writes to the clipboard's pipe, read: whole, however much more than a pipe holds it is and
 * however plainly it is written; and not at all, where the writer stops before it is done.
 */
class PipeTest {
	/** Far more than a pipe holds (64 KiB): a picture's size. */
	private val picture = Random(7).nextBytes(5 * 1024 * 1024)

	@Test
	fun whatIsWrittenPlainlyIsReadWholeThoughItIsFarMoreThanAPipeHolds() {
		assumeTrue(Os.current == Os.Linux)

		val pipe = Posix.pipe()!!

		// As a program that only writes does: one write after another, stopping at the first that fails. A pipe that
		// did not block would fail it at 64 KiB.
		val writer =
			thread {
				Posix.written(pipe.writing, picture)
				Posix.close(pipe.writing)
			}

		assertArrayEquals(picture, Posix.drained(pipe.reading))
		writer.join()
	}

	@Test
	fun aWriterThatStopsPartWayIsNothingAndNotThePartItWrote() {
		assumeTrue(Os.current == Os.Linux)

		val pipe = Posix.pipe()!!

		assertTrue(Posix.written(pipe.writing, picture.copyOf(1000)))
		// The pipe left open, and nothing more written to it.
		assertNull(Posix.drained(pipe.reading, idle = 200.milliseconds))
		Posix.close(pipe.writing)
	}

	@Test
	fun nothingWrittenIsNothing() {
		assumeTrue(Os.current == Os.Linux)

		val pipe = Posix.pipe()!!

		Posix.close(pipe.writing)
		assertNull(Posix.drained(pipe.reading))
	}
}
