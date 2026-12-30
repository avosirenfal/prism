package prism.browser

import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import prime.coroutines.Beat
import prime.coroutines.Lanes
import prime.coroutines.Pool
import prime.coroutines.Reached
import prime.coroutines.Silent
import prime.linux.Mounts
import prime.platform.Os

/**
 * What a path is asked through, as far as not answering goes: what stops answering together. A file system that is
 * on another machine ([Mount]) answers or does not as one, so one folder of it silent, nothing more is asked of any.
 * A disk of this machine is not held up by one folder ([Folder]): where a read of one never comes back (a link out
 * of it into a share that has gone, which no name says), that folder alone is let be, and every other is read as
 * ever.
 */
sealed interface Lane {
	val at: Path

	data class Mount(
		override val at: Path,
	) : Lane

	data class Folder(
		override val at: Path,
	) : Lane

	/** What it is called where it is said not to answer. */
	val title: String get() = at.fileName?.toString() ?: at.toString()
}

/** Why something was not read, for want of an answer: said where the folder's entries would be. */
sealed interface Unreached {
	/** What it is on is not answering: [silent] says how much is waiting on it and since when. */
	data class Quiet(
		val lane: Lane,
		val silent: Silent,
	) : Unreached

	/** Every thread prism reads with is waiting on what does not answer: [by] says what, and how many each holds. */
	data class Crowded(
		val by: PersistentMap<Lane, Silent>,
	) : Unreached

	/**
	 * This as it is with [standing] what is silent now: the same with its numbers as they are; or nothing, where
	 * what it was for want of has answered, and the read is worth asking again.
	 */
	fun now(standing: Map<Lane, Silent>): Unreached? =
		when (this) {
			is Quiet -> standing[lane]?.let { copy(silent = it) }
			// A thread has come free once fewer are held than were.
			is Crowded ->
				standing
					.takeIf { held -> held.isNotEmpty() && held.values.sumOf { it.calls } >= by.values.sumOf { it.calls } }
					?.let { Crowded(it.toPersistentMap()) }
		}
}

/**
 * What prism asks the disk through, wherever what it asks may never be answered: each read and each change is
 * counted against what its path is on ([Lane]), given up on where it is a read that has gone silent, and not begun
 * where that is silent already ([Lanes]). Nothing limits what is asked of what answers.
 */
class Reach(
	private val pool: Pool = Pool.machine,
	patience: Duration = PATIENCE,
	/** Where the file systems of other machines are mounted, read without touching any of them. */
	private val remote: () -> List<Path> = ::remoteMounts,
) : AutoCloseable {
	private val lanes = Lanes<Lane>(pool.waiting, patience, full = { pool.waitingNow >= pool.most })

	/** What is silent now, and how much is waiting on each. */
	val standing: Flow<Map<Lane, Silent>> get() = lanes.standing

	/** [why] as it comes to be: each time it differs, and nothing once it is over, after which nothing more. */
	fun following(why: Unreached): Flow<Unreached?> = lanes.standing.map(why::now).distinctUntilChanged()

	private val mounted = AtomicReference(Mounted(emptyList(), read = Long.MIN_VALUE))

	private class Mounted(
		val remote: List<Path>,
		val read: Long,
	)

	/** What [path] is asked through: the remote mount it is under, by its name alone, or its own folder. */
	fun laneOf(path: Path): Lane {
		val now = System.nanoTime()

		val table =
			mounted.updateAndGet {
				// Read again a second on at the soonest: what is mounted changes rarely, and is asked on every read.
				if (now - it.read < REREAD_NANOS && it.read != Long.MIN_VALUE)
					it
				else
					Mounted(remote().sortedByDescending { at -> at.nameCount }, now)
			}

		return table.remote.firstOrNull(path::startsWith)?.let(Lane::Mount) ?: Lane.Folder(path)
	}

	/** What [work] reads of [path], or why it was not waited for. */
	suspend fun <T> read(path: Path, work: (Beat) -> T): Asked<T> = asked(lanes.ask(laneOf(path), work))

	/**
	 * [work], which changes what is at [paths], done, and waited for however long it takes; or not begun, where what
	 * one of them is on is not answering.
	 */
	suspend fun <T> changing(paths: List<Path>, work: suspend () -> T): Asked<T> =
		paths
			.map(::laneOf)
			.distinct()
			.fold(suspend { Asked.Did(work()) as Asked<T> }) { inner, lane ->
				suspend {
					when (val reached = asked(lanes.during(lane) { inner() })) {
						is Asked.Did -> reached.value
						is Asked.Not -> reached
					}
				}
			}()

	private fun <T> asked(reached: Reached<Lane, T>): Asked<T> =
		when (reached) {
			is Reached.Answered -> Asked.Did(reached.value)
			is Reached.Unanswered -> Asked.Not(Unreached.Quiet(reached.key, reached.silent))
			is Reached.Crowded -> Asked.Not(Unreached.Crowded(reached.by.toPersistentMap()))
		}

	override fun close() = lanes.close()

	/** What was asked, or why it was not. */
	sealed interface Asked<out T> {
		data class Did<T>(
			val value: T,
		) : Asked<T>

		data class Not(
			val why: Unreached,
		) : Asked<Nothing>
	}

	companion object {
		/** How long a read may say nothing before it is given up on. */
		val PATIENCE = 5.seconds

		private const val REREAD_NANOS = 1_000_000_000L

		/** This process's, every window's: what one window found silent, another does not ask. */
		val SHARED: Reach by lazy { Reach() }
	}
}

/** The kinds of file system that are another machine's, or a program's that may be asking one. */
private val REMOTE =
	setOf("nfs", "nfs4", "cifs", "smb3", "smbfs", "9p", "ceph", "glusterfs", "davfs", "afs", "ncpfs")

/** Where they are mounted here, as the kernel's own list says, which asks nothing of them. */
private fun remoteMounts(): List<Path> =
	if (Os.current == Os.Linux)
		Mounts.current().filter { it.type in REMOTE || it.type.startsWith("fuse") }.map { it.at }
	else
		emptyList()

/** [why], said where the folder's entries would be: a title, and under it what is waiting on what. */
fun saidOf(why: Unreached): Pair<String, String> =
	when (why) {
		is Unreached.Quiet ->
			"“${why.lane.title}” is not answering" to
				"${waiting(why.silent)}. This folder is read as soon as it answers."
		is Unreached.Crowded ->
			"Everything prism reads with is waiting" to
				why.by.entries
					.sortedByDescending { it.value.calls }
					.joinToString("\n") { (lane, silent) -> "“${lane.title}” (${lane.at}): ${waiting(silent)}" } +
				"\nNothing more can be read until one of them answers."
	}

private fun waiting(silent: Silent): String =
	(if (silent.calls == 1) "1 request has" else "${silent.calls} requests have") +
		" been waiting on it for ${lasting(silent.since)}"

private fun lasting(time: Duration): String =
	when {
		time < 60.seconds -> "${time.inWholeSeconds} s"
		time.inWholeMinutes < 60 -> "${time.inWholeMinutes} min"
		else -> "${time.inWholeHours} h ${time.inWholeMinutes % 60} min"
	}
