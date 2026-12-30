package prism.browser

import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeBytes
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.desktop.Desktop
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.Drives
import prism.desktop.GatedVolumes
import prism.desktop.Managing
import prism.desktop.Removal
import prism.desktop.Volume
import prism.desktop.VolumeBackend
import prism.desktop.VolumeKey
import prism.desktop.freedesktop.Freedesktop

/**
 * What prism will not begin: a copy to a volume that has not the room for it, or of a file larger than the file
 * system there holds, said before a byte is carried; and anything at all on a drive that is being taken away. And
 * what it will not let happen under it: a drive taken away while it is still writing there.
 */
class FittingTest {
	@TempDir
	lateinit var work: Path

	private fun file(name: String, bytes: Int): Path =
		work.resolve(name).also {
			it.parent.createDirectories()
			it.writeBytes(ByteArray(bytes))
		}

	private fun into(): Path = work.resolve("stick").createDirectories()

	@Test
	fun aCopyThereIsNotRoomForIsNotBegun_AndSaysHowMuchThereIsAndHowMuchItNeeds() {
		val sources =
			listOf(
				file("a/one.bin", 2000),
				file("a/two.bin", 1500),
			).toPersistentList()

		val disk = JvmDisk(room = { Room(3000, "ext4") })
		val refused = disk.made(Change.Copy(sources, into()))

		assertEquals(
			ChangeResult.Failed("There is not room in “stick”: 3.4 KB to copy, and 2.9 KB free"),
			refused,
		)
		assertEquals(
			emptyList<Path>(),
			into().listDirectoryEntries(),
			"nothing was copied, not even the one that fits",
		)

		// With the room, it is copied.
		assertInstanceOf(
			ChangeResult.Done::class.java,
			JvmDisk(room = {
				Room(3500, "ext4")
			}).made(Change.Copy(sources, into())),
		)
		assertEquals(2, into().listDirectoryEntries().size)
	}

	@Test
	fun aFileLargerThanFat32HoldsIsNotCopiedToOne_AndWhichFileIsSaid() {
		// Four gigabytes that take no room: a file with nothing written to it.
		val film = work.resolve("films").createDirectories().resolve("film.mkv")

		RandomAccessFile(film.toFile(), "rw").use { it.setLength(4L * 1024 * 1024 * 1024) }

		val refused =
			JvmDisk(room = { Room(Long.MAX_VALUE, "vfat") })
				.made(Change.Copy(persistentListOf(film.parent, file("small.txt", 10)), into()))

		assertEquals(
			ChangeResult.Failed(
				"“film.mkv” is 4.0 GB, and “stick” is on a FAT32 volume, which holds no file over 4.0 GB",
			),
			refused,
		)
		assertEquals(emptyList<Path>(), into().listDirectoryEntries())
	}

	@Test
	fun aCopyWithinAVolumeWhoseCopiesShareTheirBlocksNeedsNoRoom() {
		val source = file("a/one.bin", 2000)

		assertInstanceOf(
			ChangeResult.Failed::class.java,
			JvmDisk(
				room = { Room(0, "ext4") },
			).made(Change.Copy(persistentListOf(source), into())),
		)
		assertInstanceOf(
			ChangeResult.Done::class.java,
			JvmDisk(
				room = { Room(0, "btrfs") },
			).made(Change.Copy(persistentListOf(source), into())),
		)
	}

	@Test
	fun whatIsMovedWithinAVolumeNeedsNoRoom() {
		val source = file("a/one.bin", 2000)

		val moved =
			JvmDisk(room = {
				Room(0, "ext4")
			}).made(Change.Move(persistentListOf(source), into()))

		assertInstanceOf(ChangeResult.Done::class.java, moved)
		assertTrue(into().resolve("one.bin").exists())
	}

	@Test
	fun nothingIsBegunOnADriveBeingTakenAway_AndADriveBeingWrittenToIsNotTakenAway() {
		val at = into()

		val stick =
			Volume(
				VolumeKey("stick"),
				"STICK",
				Volume.Kind.Removable,
				Volume.State.Mounted(at),
				Removal.PowerOff,
			)

		val leaving = CountDownLatch(1)
		val left = CountDownLatch(1)

		val backend =
			object : VolumeBackend {
				override suspend fun read() = Drives(persistentListOf(stick), Managing.Managed)

				// Taking it away takes as long as the test says, as a slow stick's last writes do.
				override suspend fun carry(
					act: DriveAct,
					volume: Volume,
					found: Drives,
					forced: Boolean,
				): DriveOutcome {
					leaving.countDown()
					left.await(10, TimeUnit.SECONDS)

					return DriveOutcome.Done()
				}
			}

		val volumes = GatedVolumes(backend).also { runBlocking { it.refresh() } }
		val base = Freedesktop()

		val services =
			Services(
				JvmDisk(),
				desktop =
					object : Desktop by base {
						override val volumes = volumes
					},
			)

		// While it is being written to, it stays for the asking, which is answered with what is under way: the copy
		// holds it for as long as it runs.
		val writing = volumes.hold(listOf(at.resolve("film.mkv")), "Copying 1 file")

		assertEquals(
			DriveOutcome.Busy(persistentListOf("Copying 1 file")),
			runBlocking { volumes.perform(DriveAct.Remove(stick.key)) },
		)
		writing.close()

		// While it is being taken away, nothing is begun on it: not a copy to it, not a folder made in it.
		val removing = thread { runBlocking { volumes.perform(DriveAct.Remove(stick.key)) } }

		assertTrue(leaving.await(10, TimeUnit.SECONDS))

		for (change in listOf(
			Change.Copy(persistentListOf(file("one.bin", 10)), at),
			Change.MakeFolder(at.resolve("new")),
		))
			assertEquals(
				Answer.Changed(
					change,
					ChangeResult.Failed("STICK is being safely removed"),
					Doing.New,
				),
				services.answered(Effect.Make(change), Watch.NONE),
			)

		assertEquals(emptyList<Path>(), at.listDirectoryEntries())
		left.countDown()
		removing.join()

		// And once it is done with, what is asked next is asked of what is there then.
		assertInstanceOf(
			ChangeResult.Done::class.java,
			(
				services.answered(
					Effect.Make(Change.MakeFolder(at.resolve("new"))),
				) as Answer.Changed
			).result,
		)
		assertTrue(Files.isDirectory(at.resolve("new")))
	}
}
