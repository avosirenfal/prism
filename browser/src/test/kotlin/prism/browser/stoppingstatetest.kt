package prism.browser

import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

/**
 * What a browser can stop of its work ([Stopping]), turn by turn: every stop that is given is either kept or said to
 * be called, and a browser closed keeps none.
 */
class StoppingStateTest {
	private val trashing =
		Task.carrying(
			Change.Trash(
				persistentListOf(
					java.nio.file.Path
						.of("/a"),
				),
			),
		)!!
	private val deleting = Task.Deleting(Erasing.Everything)

	private val first: () -> Unit = {}
	private val second: () -> Unit = {}

	@Test
	fun whatHasStartedIsStoppedWhenAsked_AndWhatHasNotIsStoppedAsItStarts() {
		val run = Stopping.Run(trashing)
		val started = Stopping.Open().started(run, first)

		assertEquals(emptyList<() -> Unit>(), started.now)
		assertEquals(listOf(first), started.then.asked(trashing).now)

		// Asked of another task, nothing of this one is stopped, and that one is as it starts.
		val waiting = started.then.asked(deleting)

		assertEquals(emptyList<() -> Unit>(), waiting.now)
		assertEquals(listOf(second), waiting.then.started(Stopping.Run(deleting), second).now)
		// Answered, it is no longer kept; and what was asked of a task that ended without starting is not kept
		// for the next of the same.
		assertEquals(Stopping.Open(), started.then.ended(run))
		assertEquals(
			Stopping.Open(),
			Stopping
				.Open()
				.asked(trashing)
				.then
				.ended(run),
		)
	}

	@Test
	fun twoOfTheSameTaskAreEachItsOwn_OneEndingLeavesTheOtherToBeStopped() {
		val one = Stopping.Run(trashing)
		val other = Stopping.Run(trashing)

		val both =
			Stopping
				.Open()
				.started(one, first)
				.then
				.started(other, second)
				.then

		assertEquals(setOf(first, second), both.asked(trashing).now.toSet())
		assertEquals(listOf(second), both.ended(one).closed().now)
	}

	@Test
	fun aBrowserClosedStopsAllThatHasStarted_KeepsNothing_AndStopsWhateverStartsAfterwards() {
		val open =
			Stopping
				.Open()
				.started(Stopping.Run(trashing), first)
				.then
				.started(Stopping.Run(deleting), second)
				.then

		val closed = open.closed()

		assertEquals(setOf(first, second), closed.now.toSet())
		assertSame(Stopping.Closed, closed.then)

		// Closed, there is nothing it can become but closed, and no stop it is given that it does not say to call.
		val late = Stopping.Run(trashing)

		assertEquals(
			Stopping.Turn(Stopping.Closed, listOf(first)),
			closed.then.started(late, first),
		)
		assertEquals(Stopping.Turn(Stopping.Closed), closed.then.asked(trashing))
		assertEquals(Stopping.Turn(Stopping.Closed), closed.then.closed())
		assertSame(Stopping.Closed, closed.then.ended(late))
	}
}
