package prism.browser

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf

/**
 * What a browser can stop of what it has under way, and whether it still has anything to do with it: a value, changed
 * only by the four things that happen to it below, each of which says how it stands afterwards and what is to be
 * stopped now ([Turn]). Nothing here does anything; whoever keeps it stops what a turn says to.
 *
 * It is [Open] while the browser is, and [Closed] once it is done with. Closed, it holds nothing: there is no way to
 * keep work under way that was not told to stop, and whatever starts afterwards is told to as it starts.
 */
internal sealed interface Stopping {
	/** One piece of work, from when it is asked for until it is answered: itself, and no other of the same [task]. */
	class Run(
		val task: Task,
	)

	/** How it stands [then], and what is to be stopped [now]. */
	data class Turn(
		val then: Stopping,
		val now: List<() -> Unit> = emptyList(),
	)

	/**
	 * How to stop each piece of work that has started ([running]); and the tasks asked to stop before theirs had
	 * ([asked]), which are stopped as they start.
	 */
	data class Open(
		val running: PersistentMap<Run, () -> Unit> = persistentMapOf(),
		val asked: PersistentSet<Task> = persistentSetOf(),
	) : Stopping

	data object Closed : Stopping

	/** [run] has started, and [stop] stops it: kept, or stopped at once where that was asked, or the browser is closed. */
	fun started(run: Run, stop: () -> Unit): Turn =
		when (this) {
			Closed -> Turn(Closed, listOf(stop))
			is Open ->
				if (run.task in asked)
					Turn(copy(asked = asked.removing(run.task)), listOf(stop))
				else
					Turn(copy(running = running.putting(run, stop)))
		}

	/** [run] is answered: there is nothing of it left to stop, and nothing asked of its task is kept for another. */
	fun ended(run: Run): Stopping =
		when (this) {
			Closed -> Closed
			is Open -> copy(running = running.removing(run), asked = asked.removing(run.task))
		}

	/** [task] is to stop: every piece of it that has started is stopped; where none has, it is as it starts. */
	fun asked(task: Task): Turn =
		when (this) {
			Closed -> Turn(Closed)
			is Open ->
				running.filterKeys { it.task == task }.values.toList().let { stops ->
					if (stops.isEmpty())
						Turn(copy(asked = asked.adding(task)))
					else
						Turn(this, stops)
				}
		}

	/** The browser is done with: everything that has started is stopped, and nothing is kept. */
	fun closed(): Turn =
		when (this) {
			Closed -> Turn(Closed)
			is Open -> Turn(Closed, running.values.toList())
		}
}
