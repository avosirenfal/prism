package prism.browser

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.desktop.freedesktop.FreedesktopTrash

/**
 * Files trashed, put back and deleted as files carried are: told how far they have come, stopped between one entry
 * and the next with nothing said to have failed, and what a stop interrupts.
 */
class StoppingTest {
	@TempDir
	lateinit var work: Path

	@TempDir
	lateinit var bin: Path

	// Told of every entry, and not as often as a person can read: what is stopped at is then one entry and no other.
	private val disk get() = JvmDisk(trash = FreedesktopTrash(bin), told = 0)

	/** Who watches: what it was told, and [then] done at each thing told, with how to stop it. */
	private class Watching(
		private val then: (Progress, stop: () -> Unit) -> Unit = { _, _ -> },
	) : Watch {
		val told = CopyOnWriteArrayList<Progress>()
		private val stopping = AtomicReference<() -> Unit> {}

		override fun started(stop: () -> Unit) {
			stopping.set(stop)
		}

		override fun progressed(progress: Progress) {
			told += progress
			then(progress, stopping.get())
		}
	}

	private fun explorerOf(folder: Path): BrowserState =
		opened(
			Choosing.Exploring(),
			folder,
			work,
			sidebarOf(prism.desktop.freedesktop.XdgPlaces(), work),
		).settled(JvmDisk())

	private fun files(count: Int): List<Path> =
		(1..count).map { n -> work.resolve("file-$n.txt").also { it.writeText("$n") } }

	@Test
	fun whatIsStoppedIsInterrupted_AndWhatTidiesUpAfterItIsNot_NorWhatRunsThereNext() {
		val stoppable = AtomicReference<() -> Unit>()
		val begun = CountDownLatch(1)
		val came = AtomicReference<String>()

		val watch =
			object : Watch {
				override fun started(stop: () -> Unit) {
					stoppable.set(stop)
				}
			}

		val working =
			thread {
				Stoppable(watch).run {
					try {
						begun.countDown()
						// A read that never comes back, as from a server gone quiet.
						Thread.sleep(60_000)
						came.set("slept through")
					} catch (interrupted: InterruptedException) {
						// Tidying up: stopped again meanwhile, it is not interrupted.
						whole {
							stop()
							came.set(
								if (Thread.currentThread().isInterrupted)
									"interrupted tidying"
								else
									"stopped",
							)
						}
					}
					assertTrue(stopped)
				}
				// What the thread does next is not interrupted by a stop that comes late.
				stoppable.get()()
				if (Thread.currentThread().isInterrupted)
					came.set("interrupted afterwards")
			}

		assertTrue(begun.await(10, TimeUnit.SECONDS))
		stoppable.get()()
		working.join(10_000)
		assertFalse(working.isAlive, "a stop ends what is waiting")
		assertEquals("stopped", came.get())
	}

	@Test
	fun filesTrashedAreCounted_AndStoppedThoseThatWentArePutBackByTheUndo() {
		val files = files(5)

		val watching =
			Watching { progress, stop ->
				if ((progress as? Progress.Counted)?.done == 2)
					stop()
			}

		val result = disk.make(Change.Trash(files.toPersistentList()), watching)

		assertInstanceOf(ChangeResult.Partly::class.java, result)
		result as ChangeResult.Partly
		assertNull(result.why, "stopped, it did not fail")

		val back = result.undo as Change.PutBack

		// Stopped as the third was come to, which is not begun: the first two are in the trash, and the rest are
		// where they were.
		assertEquals(files.take(2), back.originals)
		assertEquals(files.drop(2), work.listDirectoryEntries().sorted())
		assertEquals(Progress.Counted(0, 5, "file-1.txt"), watching.told.first())

		// And put back, counted the same way, they are where they were.
		val returning = Watching()

		assertEquals(
			ChangeResult.Done(Change.Trash(back.originals.toPersistentList())),
			disk.make(back, returning),
		)
		assertEquals(files, work.listDirectoryEntries().sorted())
		assertEquals(Progress.Counted(0, 2, "file-1.txt"), returning.told.first())
	}

	@Test
	fun filesDeletedAreCountedThroughTheirFolders_AndStoppedTheRestIsAsItWas() {
		val album = work.resolve("Album").createDirectories()

		(1..20).forEach {
			album
				.resolve("deep")
				.createDirectories()
				.resolve("$it.txt")
				.writeText("$it")
		}

		val kept = work.resolve("kept.txt").also { it.writeText("kept") }
		val erasing = Erasing.Files(persistentListOf(album, kept))

		val watching =
			Watching { progress, stop ->
				if ((progress as? Progress.Counted)?.done == 5)
					stop()
			}

		assertNull(disk.erase(erasing, watching), "stopped, it did not fail")
		assertEquals(Progress.Measuring, watching.told.first())
		// Twenty files, their folder, the album, and the file beside it.
		assertEquals(23, (watching.told.last() as Progress.Counted).of)
		assertTrue(album.resolve("deep").exists())
		assertEquals(
			15,
			album.resolve("deep").listDirectoryEntries().size,
			"five were gone when it was stopped",
		)
		assertEquals("kept", kept.readText())

		// Where something knows how much there is without reading the disk, it is not counted, and is said at once;
		// and what it knows being behind the disk, no more is ever said done than there is.
		val indexed = Watching()

		assertNull(
			JvmDisk(trash = FreedesktopTrash(bin), told = 0, known = { 3 })
				.erase(Erasing.Files(persistentListOf(album.resolve("deep"))), indexed),
		)
		assertFalse(Progress.Measuring in indexed.told)
		assertEquals(
			Progress.Counted(0, 3, "1.txt").of,
			(indexed.told.first() as Progress.Counted).of,
		)
		assertTrue(indexed.told.filterIsInstance<Progress.Counted>().all { it.done < it.of })
		assertFalse(album.resolve("deep").exists())

		// Not stopped, all of it goes.
		assertNull(disk.erase(erasing, Watching()))
		assertFalse(album.exists())
		assertFalse(kept.exists())
	}

	@Test
	fun theTrashEmptiedIsStoppedBetweenItsEntries_AndWhatIsStillThereIsStillInTheTrash() {
		val files = files(4)
		val trashed = disk.make(Change.Trash(files.toPersistentList())) as ChangeResult.Trashed

		assertEquals(4, trashed.undo.entries.size)

		val watching =
			Watching { progress, stop ->
				if ((progress as? Progress.Counted)?.done == 1)
					stop()
			}

		assertNull(disk.erase(Erasing.Everything, watching))

		val left = FreedesktopTrash(bin).entries()

		// Stopped as the second was come to: it is asked before each entry, and the second is not begun.
		assertEquals(3, left.size, "$left")
		// Each still there has its record, and is put back.
		assertInstanceOf(
			ChangeResult.Done::class.java,
			disk.make(Change.PutBack(left.map { it.trashed }.toPersistentList())),
		)
		assertEquals(left.size, work.listDirectoryEntries().size)
		assertEquals(0, Files.list(bin.resolve("files")).use { it.count() })
	}

	@Test
	fun deletingAndTrashingAreShownUnderWayUntilTheyAreDone_AndStoppedAsFilesCarriedAre() {
		val files = files(2).toPersistentList()
		val erasing = Erasing.Files(files)
		val task = Task.Deleting(erasing)

		val asked =
			step(
				explorerOf(work).copy(notice = Notice.ConfirmErase(erasing)),
				BrowserEvent.Confirmed,
			)

		assertEquals(listOf(Work(task)), asked.state.running)
		assertEquals(listOf<Effect>(Effect.Erase(erasing)), asked.effects)
		assertEquals("Deleting 2 items", task.label)
		assertEquals("Emptying the trash", Task.Deleting(Erasing.Everything).label)

		val along =
			step(asked.state, Answer.Progressed(task, Progress.Counted(1, 2, "file-2.txt")))

		assertEquals(
			Progress.Counted(1, 2, "file-2.txt"),
			along.state.running
				.single()
				.progress,
		)
		assertEquals(
			listOf<Effect>(Effect.Stop(task)),
			step(along.state, BrowserEvent.Stopped(task)).effects,
		)
		assertTrue(step(along.state, Answer.Erased(erasing, null)).state.running.isEmpty())

		// Trashing is a change, shown as a move or a copy is.
		assertEquals("Moving 2 items to the trash", Task.carrying(Change.Trash(files))!!.label)
		assertEquals(
			"Putting back “file-1.txt”",
			Task
				.carrying(
					Change.PutBack(
						persistentListOf(prism.desktop.Trashed(files.first(), "file-1.txt", bin)),
					),
				)!!
				.label,
		)
	}
}
