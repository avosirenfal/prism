package prism.app

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** A prism with no window open holds less, and holds what it did again once it has one. */
@OptIn(ExperimentalCoroutinesApi::class)
class RestingTest {
	/** Options as a JVM keeps them: it refuses a least above the most, whichever is set. */
	private class Options(
		least: Int,
		most: Int,
	) : VmOptions {
		private val values =
			mutableMapOf(
				"MinHeapFreeRatio" to least,
				"MaxHeapFreeRatio" to most,
			)

		override fun get(name: String): String = values.getValue(name).toString()

		override fun set(name: String, value: String) {
			values[name] = value.toInt()
			check(values.getValue("MinHeapFreeRatio") <= values.getValue("MaxHeapFreeRatio")) {
				"$name=$value leaves the least above the most"
			}
		}
	}

	private val started = HeapSlack(20, 50)

	private fun heap(slack: HeapSlack = started) =
		Heap.of(Options(slack.least, slack.most))!!

	@Test
	fun theHeapsSlackIsSetWhicheverWayItGoes() {
		val heap = heap()

		assertEquals(started, heap.slack)

		// Down, up, and past where it was either way: never the least above the most on the way.
		listOf(
			HeapSlack(5, 10),
			started,
			HeapSlack(60, 80),
			HeapSlack(0, 0),
			HeapSlack(100, 100),
			started,
		).forEach {
			heap.keep(it)
			assertEquals(it, heap.slack)
		}
		assertEquals(started, heap.started)
	}

	@Test
	fun aHeapStartedTighterThanItRestsIsLeftAsTight() {
		assertEquals(HeapSlack(2, 8), HeapSlack.RESTING.atMost(HeapSlack(2, 8)))
		assertEquals(HeapSlack(5, 8), HeapSlack.RESTING.atMost(HeapSlack(8, 8)))
		assertEquals(HeapSlack.RESTING, HeapSlack.RESTING.atMost(started))
	}

	@Test
	fun optionsWithNoSuchWordsAreNoHeap() {
		assertNull(Heap.of(null))
		assertNull(
			Heap.of(
				object : VmOptions {
					override fun get(name: String): String = throw IllegalArgumentException(name)

					override fun set(name: String, value: String) = Unit
				},
			),
		)
	}

	@Test
	fun thisJvmsHeapIsSetAndPutBack() {
		val heap = Heap.of(VmOptions.ofThisProcess())

		assertNotNull(heap)
		heap!!

		try {
			heap.keep(HeapSlack.RESTING)
			assertEquals(HeapSlack.RESTING, heap.slack)
		} finally {
			heap.keep(heap.started)
		}
		assertEquals(heap.started, heap.slack)
	}

	@Test
	fun itRestsOnceTheLastWindowHasBeenClosedAWhileAndWorksAsSoonAsOneOpens() =
		runTest {
			val heap = heap()
			val done = mutableListOf<String>()

			val resting =
				Resting(heap, forget = { done += "forgot" }, collect = {
					done +=
						"collected ${heap.slack}"
				})

			val windowless = MutableStateFlow(true)
			val following = launch { resting.follow(windowless, after = 1.minutes) }

			// Not at once: a window may be opened again.
			advanceTimeBy(59.seconds)
			assertEquals(emptyList<String>(), done)

			// One is, and closed again: the wait begins again.
			windowless.value = false
			runCurrent()
			windowless.value = true
			advanceTimeBy(59.seconds)
			assertEquals(emptyList<String>(), done)
			assertEquals(started, heap.slack)

			// Left closed: the pictures are let go of, and garbage collected with the heap told to keep little.
			advanceTimeBy(2.seconds)
			assertEquals(listOf("forgot", "collected ${HeapSlack.RESTING}"), done)

			// A window opens: the heap is as it was started, at once, and nothing is collected for it.
			windowless.value = false
			runCurrent()
			assertEquals(started, heap.slack)
			assertEquals(2, done.size)

			following.cancel()
		}

	@Test
	fun whereTheHeapCannotBeToldItStillLetsGoOfThePictures() =
		runTest {
			val done = mutableListOf<String>()

			Resting(heap = null, forget = {
				done += "forgot"
			}, collect = { done += "collected" }).run {
				rest()
				work()
			}
			assertEquals(listOf("forgot", "collected"), done)
		}
}
