package prism.browser

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.flow.Flow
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
	fun now(standing: Map<Lane, Silent>, full: Boolean): Unreached? =
		when (this) {
			is Quiet -> standing[lane]?.let { copy(silent = it) }
			// Over as soon as there is a thread to read with, whatever is still held; and with nothing held.
			is Crowded ->
				standing
					.takeIf {
						full && it.isNotEmpty()
					}?.let { Crowded(it.toPersistentMap()) }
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
	private val lanes = Lanes<Lane>(pool.waiting, patience, full = ::full)

	/** What is silent now, and how much is waiting on each. */
	val standing: Flow<Map<Lane, Silent>> get() = lanes.standing

	/** [why] as it is with [standing] what is silent: nothing, once it is over ([Unreached.now]). */
	fun now(why: Unreached, standing: Map<Lane, Silent>): Unreached? =
		why.now(standing, full())

	private fun full(): Boolean = pool.waitingNow >= pool.most

	private val mounted = AtomicReference(Mounted(emptyList(), read = Long.MIN_VALUE))

	private class Mounted(
		val remote: List<Path>,
		val read: Long,
	)

	/**
	 * What [path] is asked through: the remote mount it leads into, known by names and by the links of this machine
	 * alone, or its own folder.
	 */
	fun laneOf(path: Path): Lane = Following(table().remote).laneOf(path)

	// Read again a second on at the soonest: what is mounted changes rarely, and is asked on every read. Read by
	// whoever finds it old, and by nobody else meanwhile.
	private fun table(): Mounted {
		val now = System.nanoTime()
		val last = mounted.get()

		return if (now - last.read < REREAD_NANOS && last.read != Long.MIN_VALUE)
			last
		else
			Mounted(
				remote().sortedByDescending { at ->
					at.nameCount
				},
				now,
			).also { mounted.set(it) }
	}

	/**
	 * Where paths lead, their links followed, as far as that asks nothing of another machine: a link in a folder of
	 * this machine is read from this machine, and what it leads into is known by name. So a folder reached through
	 * a link into a share is asked through that share, and it is the share that is said not to answer. What was
	 * found of one path is kept for the next, which most often has the same folder.
	 */
	private class Following(
		private val remote: List<Path>,
	) {
		private val known = HashMap<Path, Path>()

		fun laneOf(path: Path): Lane {
			val whole = path.toAbsolutePath().normalize()
			val led =
				if (remote.isEmpty())
					whole
				else
					of(whole, 0)

			return remote.firstOrNull(led::startsWith)?.let(Lane::Mount) ?: Lane.Folder(led)
		}

		private fun of(path: Path, depth: Int): Path =
			known[path] ?: led(path, depth).also { known[path] = it }

		private fun led(path: Path, depth: Int): Path {
			val at = path.parent?.let { of(it, depth).resolve(path.fileName) } ?: return path

			return when {
				// On another machine from here on: nothing more is asked.
				remote.any(at::startsWith) -> at
				depth >= LINKS_MOST -> at
				else -> linkedTo(at)?.let { of(at.resolveSibling(it).normalize(), depth + 1) } ?: at
			}
		}

		private fun linkedTo(at: Path): Path? =
			try {
				at.takeIf(Files::isSymbolicLink)?.let(Files::readSymbolicLink)
			} catch (unread: IOException) {
				null
			}
	}

	/** Why nothing is asked of what [path] is on: it is on another machine that is not answering now. */
	fun silent(path: Path): Unreached.Quiet? =
		(laneOf(path) as? Lane.Mount)?.let { lane ->
			lanes.silentOn(lane)?.let { Unreached.Quiet(lane, it) }
		}

	/**
	 * What [work] reads of each of [items], which is at [at]: those on one share asked together through it, and
	 * those of this machine together, in the order they came; [unreached] for each whose lot was not waited for.
	 */
	suspend fun <P, T> readEach(
		items: List<P>,
		at: (P) -> Path,
		unreached: (P, Unreached) -> T,
		work: (List<P>, Beat) -> List<T>,
	): List<T> {
		val following = Following(table().remote)
		val lots =
			items.withIndex().groupBy { (_, item) ->
				following.laneOf(at(item)) as? Lane.Mount
			}

		return lots
			.flatMap { (mount, lot) ->
				val these = lot.map { it.value }
				val lane = mount ?: following.laneOf(at(these.first()))

				val read =
					when (val asked = asked(lanes.ask(lane) { beat -> work(these, beat) })) {
						is Asked.Did -> asked.value
						is Asked.Not -> these.map { unreached(it, asked.why) }
					}

				lot.map { it.index }.zip(read)
			}.sortedBy { it.first }
			.map { it.second }
	}

	/** What [work] reads of [path], or why it was not waited for. */
	suspend fun <T> read(path: Path, work: (Beat) -> T): Asked<T> =
		asked(lanes.ask(laneOf(path), work))

	/**
	 * [work], which changes what is at [paths], done, and waited for however long it takes; or not begun, where one
	 * of them is on another machine that is not answering. It is not itself counted as silence, however long it
	 * takes: a large file is long in the writing and says nothing meanwhile, and nothing is to take that for a
	 * share that has gone. A change that does wait on one that has is found so by the next read there.
	 */
	suspend fun <T> changing(paths: List<Path>, work: suspend () -> T): Asked<T> =
		Following(table().remote)
			.let { following -> paths.asSequence().map(following::laneOf) }
			.filterIsInstance<Lane.Mount>()
			.distinct()
			.firstNotNullOfOrNull { lane ->
				lanes.silentOn(lane)?.let { Unreached.Quiet(lane, it) }
			}?.let { Asked.Not(it) }
			?: Asked.Did(work())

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

		/** How many links one path is followed through, as the system follows no more. */
		private const val LINKS_MOST = 40

		/** This process's, every window's: what one window found silent, another does not ask. */
		val SHARED: Reach by lazy { Reach() }
	}
}

/**
 * The kinds of file system that are another machine's, or a program's that may be asking one (FUSE; but not
 * `fuseblk`, which is a disk of this machine read by a program: a stick in NTFS).
 */
private val REMOTE =
	setOf(
		"nfs",
		"nfs4",
		"cifs",
		"smb3",
		"smbfs",
		"9p",
		"ceph",
		"glusterfs",
		"davfs",
		"afs",
		"ncpfs",
	)

/** Where they are mounted here, as the kernel's own list says, which asks nothing of them. */
private fun remoteMounts(): List<Path> =
	if (Os.current == Os.Linux)
		Mounts
			.current()
			.filter {
				it.type in REMOTE ||
					(it.type.startsWith("fuse") && it.type != "fuseblk")
			}.map { it.at }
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
					.joinToString(
						"\n",
					) { (lane, silent) -> "“${lane.title}” (${lane.at}): ${waiting(silent)}" } +
				"\nNothing more can be read until one of them answers."
	}

private fun waiting(silent: Silent): String =
	(
		if (silent.calls == 1)
			"1 request has"
		else
			"${silent.calls} requests have"
	) +
		" been waiting on it for ${lasting(silent.since)}"

private fun lasting(time: Duration): String =
	when {
		time < 60.seconds -> "${time.inWholeSeconds} s"
		time.inWholeMinutes < 60 -> "${time.inWholeMinutes} min"
		else -> "${time.inWholeHours} h ${time.inWholeMinutes % 60} min"
	}
