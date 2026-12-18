package prism.browser

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.desktop.erased
import prism.desktop.freedesktop.FreedesktopTrash
import prism.desktop.freedesktop.XdgPlaces

/**
 * Files moved and copied as `mv` and `cp` would: a folder with files in it to another volume (shared memory, where it
 * is one), told how far it has come, stopped part of the way, and finished though its window is closed.
 */
class HaulingTest {
	@TempDir
	lateinit var work: Path

	@TempDir
	lateinit var bin: Path

	private val disk get() = JvmDisk(trash = FreedesktopTrash(bin))

	private val made = CopyOnWriteArrayList<Path>()

	@AfterEach
	fun removed() {
		made.filter { it.exists() }.forEach(::erased)
	}

	/** A folder on another volume than [work]'s; the test is skipped where there is none. */
	private fun elsewhere(): Path {
		val shared = Path.of("/dev/shm")

		assumeTrue(
			Files.isDirectory(shared) && Files.isWritable(shared) &&
				Files.getAttribute(shared, "unix:dev") != Files.getAttribute(work, "unix:dev"),
		)

		return Files.createTempDirectory(shared, "prism-hauling").also(made::add)
	}

	/** Who watches a change: what it was told, and [then] done at each thing told, with how to stop it. */
	private class Watching(
		private val then: (Progress, stop: () -> Unit) -> Unit = { _, _ -> },
	) : Watch {
		val told = CopyOnWriteArrayList<Progress>()
		private var stop: () -> Unit = {}

		override fun started(stop: () -> Unit) {
			this.stop = stop
		}

		override fun progressed(progress: Progress) {
			told += progress
			then(progress, stop)
		}
	}

	private fun album(): Path {
		val album = work.resolve("Album").createDirectories()

		album.resolve("one.txt").writeText("one")
		album
			.resolve("deep/er")
			.createDirectories()
			.resolve("two.txt")
			.writeText("two")
		Files.createSymbolicLink(album.resolve("link"), Path.of("one.txt"))
		Files.setPosixFilePermissions(
			album.resolve("one.txt"),
			PosixFilePermissions.fromString("r-xr-----"),
		)
		Files.setLastModifiedTime(
			album.resolve("one.txt"),
			FileTime.fromMillis(1_000_000_000_000),
		)
		Files.setLastModifiedTime(album.resolve("deep"), FileTime.fromMillis(1_100_000_000_000))

		return album
	}

	@Test
	fun aFolderWithFilesInItIsMovedToAnotherVolumeAsItWasAndMovedBackByItsUndo() {
		val far = elsewhere()
		val album = album()
		val watching = Watching()
		val moved = disk.make(Change.Move(listOf(album).toPersistentList(), far), watching)
		val there = far.resolve("Album")

		assertEquals(
			ChangeResult.Done(Change.Relocate(listOf(Moved(there, album)).toPersistentList())),
			moved,
		)
		assertFalse(album.exists())
		assertEquals("one", there.resolve("one.txt").readText())
		assertEquals("two", there.resolve("deep/er/two.txt").readText())
		assertEquals(Path.of("one.txt"), Files.readSymbolicLink(there.resolve("link")))
		assertEquals(
			"r-xr-----",
			PosixFilePermissions.toString(Files.getPosixFilePermissions(there.resolve("one.txt"))),
		)
		assertEquals(
			1_000_000_000_000,
			Files.getLastModifiedTime(there.resolve("one.txt")).toMillis(),
		)
		// A folder's date is its source's, though files were made in it since.
		assertEquals(
			1_100_000_000_000,
			Files.getLastModifiedTime(there.resolve("deep")).toMillis(),
		)

		// It was counted, then told as it went, never past all there was.
		assertEquals(Progress.Measuring, watching.told.first())
		assertTrue(
			watching.told.drop(1).all {
				it is Progress.Carried && it.of == 6L &&
					it.done <= 6L
			},
		)

		// The undo is a move to another volume as well.
		assertEquals(
			ChangeResult.Done(Change.Relocate(listOf(Moved(album, there)).toPersistentList())),
			disk.make((moved as ChangeResult.Done).undo),
		)
		assertEquals("two", album.resolve("deep/er/two.txt").readText())
		assertFalse(there.exists())
	}

	@Test
	fun aMoveWithinAVolumeIsARenameWhichCountsNothingAndNeverGoesOverWhatIsThere() {
		val album = album()
		val into = work.resolve("Into").createDirectories()
		val watching = Watching()

		into.resolve("Album").writeText("taken")
		assertEquals(
			ChangeResult.Done(
				Change.Relocate(
					listOf(Moved(into.resolve("Album (copy)"), album)).toPersistentList(),
				),
			),
			disk.make(Change.Move(listOf(album).toPersistentList(), into), watching),
		)
		assertEquals(emptyList<Progress>(), watching.told)
		assertEquals("taken", into.resolve("Album").readText())

		// Put back exactly where it says, and refused where something is there now.
		album.writeText("in the way")
		assertEquals(
			ChangeResult.Partly(null, "“Album” already exists here."),
			disk.make(
				Change.Relocate(
					listOf(Moved(into.resolve("Album (copy)"), album)).toPersistentList(),
				),
			),
		)
		assertEquals("in the way", album.readText())
		assertEquals("one", into.resolve("Album (copy)/one.txt").readText())
	}

	@Test
	fun aMoveStoppedPartOfTheWayLeavesEachEntryWhereItWasOrWhereItWasGoing() {
		val far = elsewhere()
		val first = work.resolve("first").createDirectories()
		val second = work.resolve("second").createDirectories()

		first.resolve("a.bin").writeBytes(ByteArray(1000))
		second.resolve("b.bin").writeBytes(ByteArray(3000))
		second.resolve("c.bin").writeBytes(ByteArray(5000))

		// Stopped as the second folder is come to: the first is across by then.
		val watching =
			Watching { progress, stop ->
				if ((progress as? Progress.Carried)?.done == 1000L)
					stop()
			}

		assertEquals(
			ChangeResult.Partly(
				Change.Relocate(listOf(Moved(far.resolve("first"), first)).toPersistentList()),
				null,
			),
			disk.make(Change.Move(listOf(first, second).toPersistentList(), far), watching),
		)
		assertFalse(first.exists())
		assertEquals(1000, Files.size(far.resolve("first/a.bin")))
		assertEquals(3000, Files.size(second.resolve("b.bin")))
		assertEquals(5000, Files.size(second.resolve("c.bin")))
		assertFalse(far.resolve("second").exists())
		assertEquals(9000L, (watching.told.last() as Progress.Carried).of)
	}

	@Test
	fun aCopyIsToldAsItGoesAndStoppedLeavesNothingOfWhatItWasCopying() {
		val album = album()
		val into = work.resolve("Into").createDirectories()
		val watching = Watching()

		assertEquals(
			ChangeResult.Done(Change.Trash(listOf(into.resolve("Album")).toPersistentList())),
			disk.make(Change.Copy(listOf(album).toPersistentList(), into), watching),
		)
		assertEquals("two", into.resolve("Album/deep/er/two.txt").readText())
		assertEquals("one", album.resolve("one.txt").readText())
		assertTrue(watching.told.any { it is Progress.Carried })

		val stopped =
			Watching { progress, stop ->
				if (progress is Progress.Carried)
					stop()
			}

		assertEquals(
			ChangeResult.Partly(null, null),
			disk.make(Change.Copy(listOf(album).toPersistentList(), into), stopped),
		)
		assertFalse(into.resolve("Album (copy)").exists())

		// A folder is not copied into itself, and what was copied before one that fails is still undone.
		assertEquals(
			ChangeResult.Partly(
				Change.Trash(listOf(into.resolve("one.txt")).toPersistentList()),
				"“Into” can't be placed inside itself.",
			),
			disk.make(
				Change.Copy(listOf(album.resolve("one.txt"), into).toPersistentList(), into),
			),
		)
	}

	private fun explorerOf(folder: Path): BrowserState =
		opened(
			Choosing.Exploring(),
			folder,
			work,
			sidebarOf(XdgPlaces(), work),
		).settled(JvmDisk())

	/** [paths], cut, pasted into [folder]'s explorer: the step that asks the disk to move them. */
	private fun pasting(folder: Path, paths: List<Path>): Step =
		step(
			explorerOf(folder),
			Answer.Clipped(folder, FileClip(paths.toPersistentList(), cut = true)),
		)

	@Test
	fun filesBeingMovedAreShownUnderWayWithHowFarTheyHaveComeUntilTheyAreMoved() {
		val album = album()
		val into = work.resolve("Into").createDirectories()
		val change = Change.Move(listOf(album).toPersistentList(), into)
		val task = Task.carrying(change)!!
		val asked = pasting(into, listOf(album))

		assertEquals("Moving “Album”", task.label)
		assertEquals(listOf(Work(task)), asked.state.running)
		assertEquals(listOf<Effect>(Effect.Make(change)), asked.effects)

		val told = step(asked.state, Answer.Progressed(task, Progress.Carried(3, 6, "one.txt")))

		assertEquals(
			Progress.Carried(3, 6, "one.txt"),
			told.state.running
				.single()
				.progress,
		)
		assertEquals(
			0.5f,
			(
				told.state.running
					.single()
					.progress as Progress.Carried
			).fraction,
		)

		// Stopped by the user, what went is undone by an undo, and nothing is said to have failed.
		val stopping = step(told.state, BrowserEvent.Stopped(task))

		assertEquals(listOf<Effect>(Effect.Stop(task)), stopping.effects)

		val went =
			Change.Relocate(
				listOf(Moved(into.resolve("Album"), album)).toPersistentList(),
			)

		val stopped =
			step(
				stopping.state,
				Answer.Changed(change, ChangeResult.Partly(went, null), Doing.New),
			).state

		assertEquals(persistentListOf<Work>(), stopped.running)
		assertNull(stopped.notice)
		assertEquals(
			went,
			stopped.changes.undo
				.single()
				.by,
		)

		// Failed part of the way, why is said.
		val failed =
			step(
				stopping.state,
				Answer.Changed(
					change,
					ChangeResult.Partly(null, "No space left on device"),
					Doing.New,
				),
			).state

		assertEquals(persistentListOf<Work>(), failed.running)
		assertEquals("No space left on device", (failed.notice as Notice.Failed).why)
		assertTrue(failed.changes.undo.isEmpty())
	}

	@Test
	fun aMoveUnderWayIsStoppedFromItsWindowAndNotByItsWindowClosing() {
		val album = album()
		val into = work.resolve("Into").createDirectories()
		val real = disk

		fun held(): Triple<Disk, CountDownLatch, Pair<CountDownLatch, AtomicBoolean>> {
			val begun = CountDownLatch(1)
			val released = CountDownLatch(1)
			val stopped = AtomicBoolean(false)

			// A disk whose move is still under way until it is let go, or stopped.
			val slow =
				object : Disk by real {
					override fun make(change: Change, watch: Watch): ChangeResult {
						watch.started {
							stopped.set(true)
							released.countDown()
						}
						watch.progressed(Progress.Measuring)
						begun.countDown()
						released.await()

						return if (stopped.get())
							ChangeResult.Partly(null, null)
						else
							real.make(change, watch)
					}
				}

			return Triple(slow, begun, released to stopped)
		}

		// Stopped from the window: the disk is told, and the window shows nothing under way, and no failure.
		held().let { (slow, begun, ending) ->
			val window = CoroutineScope(SupervisorJob() + Dispatchers.Default)

			val session =
				Session(
					pasting(into, listOf(album)),
					Services(slow, unfinished = Unfinished()),
					window,
				)

			try {
				assertTrue(begun.await(10, TimeUnit.SECONDS))
				runBlocking {
					withTimeout(10_000) {
						session.state.first { it.running.singleOrNull()?.progress == Progress.Measuring }
					}
				}
				session.send(
					BrowserEvent.Stopped(
						session.state.value.running
							.single()
							.task,
					),
				)
				runBlocking { withTimeout(10_000) { session.state.first { it.running.isEmpty() } } }
				assertTrue(ending.second.get())
				assertNull(session.state.value.notice)
				assertTrue(album.exists())
			} finally {
				window.cancel()
			}
		}

		// Its window closed, it is not stopped, and is finished.
		held().let { (slow, begun, ending) ->
			val services = Services(slow, unfinished = Unfinished())
			val window = CoroutineScope(SupervisorJob() + Dispatchers.Default)

			Session(pasting(into, listOf(album)), services, window)
			assertTrue(begun.await(10, TimeUnit.SECONDS))
			window.cancel()
			runBlocking { withTimeout(10_000) { window.coroutineContext.job.join() } }
			assertFalse(ending.second.get())
			ending.first.countDown()
			runBlocking { withTimeout(10_000) { services.unfinished.none.first { it } } }
			assertFalse(album.exists())
			assertEquals("one", into.resolve("Album/one.txt").readText())
		}
	}
}
