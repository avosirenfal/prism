package prism.desktop.freedesktop

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import prime.dbus.BusAddress
import prime.dbus.Connection
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.FileSystem
import prism.desktop.FormatPlan
import prism.desktop.GatedVolumes
import prism.desktop.Holding
import prism.desktop.Managing
import prism.desktop.Offer
import prism.desktop.Scheme
import prism.desktop.Volume
import prism.desktop.Working

/**
 * prism's volumes against the real UDisks2, on a loop device standing for a stick: formatted, mounted, written to,
 * renamed and taken away by the daemon every desktop uses, with the kernel doing the mounting. Run by
 * `tools/drives/check.sh`, which starts a udisksd on a bus of its own and makes the device; skipped anywhere else
 * (`-Pdrives.bus=ADDRESS -Pdrives.device=/dev/loopN` are what it passes).
 */
class RealUDisksTest {
	private val address: String? = System.getProperty("prism.drives.bus")
	private val node: String? = System.getProperty("prism.drives.device")

	@Test
	fun aStickIsFormattedMountedHeldRenamedAndTakenAway_ByTheRealDaemon() =
		runBlocking<Unit> {
			assumeTrue(address != null && node != null, "no UDisks2 of the tests' own to ask")

			val backend =
				UDisks(
					Viewer(
						System.getProperty("user.name"),
						Path.of(System.getProperty("user.home")),
						loops = true,
					),
					open = { Connection.open(BusAddress.parse(address!!)) },
				)

			val volumes = GatedVolumes(backend)

			suspend fun stick(): Volume {
				volumes.refresh()

				return volumes.drives.value.volumes
					.single { it.device?.key?.substringAfterLast('/') == node!!.substringAfterLast('/') }
			}

			assertEquals(Managing.Managed, stick().let { volumes.drives.value.managing })
			assertTrue(stick().device!!.erasable, "a loop device stands for a stick here")

			// What the kernel here mounts decides which file system the stick is used as: FAT32 where it can be, as a
			// stick is, and else Linux's own. The others are still made, and checked as far as being made goes.
			val kernel =
				Path
					.of("/proc/filesystems")
					.readLines()
					.map {
						it.substringAfterLast('\t')
					}.toSet()

			val made =
				volumes.drives.value.formats
					.filter {
						it.missing == null
					}.map { it.fileSystem }

			val main =
				listOf(FileSystem.Fat32, FileSystem.ExFat, FileSystem.Ext4).first {
					it in
						made &&
						it.type in kernel
				}

			// Formatted whole: one partition over all of it, mounted where UDisks2 mounts.
			val formatted =
				volumes.perform(
					DriveAct.Format(stick().key, FormatPlan(Scheme.Mbr, main, "PRISM")),
				)

			val at = assertInstanceOf(DriveOutcome.Done::class.java, formatted, "$formatted").at!!

			assertEquals("PRISM", at.name)
			stick().let {
				assertEquals("PRISM", it.label)
				assertEquals(Volume.State.Mounted(at), it.state)
				assertEquals(main, FileSystem.of(it.fileSystem))
				assertEquals(setOf(Offer.Remove, Offer.Rename), it.offers)
			}

			// What prism is at work on is not taken away, and says what the work is.
			val note = at.resolve("note.txt").also { it.writeText("kept") }
			val hold = volumes.hold(listOf(note), "Copy")

			assertInstanceOf(Holding.Held::class.java, hold)
			assertEquals(listOf(Working("Copy")), stick().held)
			assertTrue(
				(
					volumes.perform(
						DriveAct.Remove(stick().key),
					) as DriveOutcome.Refused
				).why.contains("still copying 1 file"),
			)
			hold.close()

			// Nor is what another program has a file open on: the kernel says busy, and prism says who.
			FileChannel.open(note, StandardOpenOption.READ).use {
				val busy = volumes.perform(DriveAct.Remove(stick().key)) as DriveOutcome.Refused

				assertTrue("in use" in busy.why, busy.why)
				assertTrue(stick().state is Volume.State.Mounted, "left mounted")
			}

			// Renamed: unmounted, labelled, and mounted again at a folder of the new name, with what was on it.
			val renamed =
				(
					volumes.perform(
						DriveAct.Rename(stick().key, "RENAMED"),
					) as DriveOutcome.Done
				).at!!

			assertEquals("RENAMED", renamed.name)
			assertEquals("kept", renamed.resolve("note.txt").readText())
			assertEquals("RENAMED", stick().label)

			// Two windows asking at once: one takes it away, and the other is told.
			val key = stick().key

			val both =
				listOf(
					async(Dispatchers.IO) { volumes.perform(DriveAct.Remove(key)) },
					async(Dispatchers.IO) { volumes.perform(DriveAct.Remove(key)) },
				).awaitAll()

			assertEquals(1, both.count { it is DriveOutcome.Done }, "$both")
			assertEquals(1, both.count { it is DriveOutcome.Refused }, "$both")
			assertEquals(Volume.State.Unmounted, stick().state)
			assertTrue(!renamed.exists(), "its folder is gone with it")

			// Nothing new is started on what is not mounted; and it mounts again.
			assertEquals(setOf(Offer.Mount, Offer.Format, Offer.Rename), stick().offers)
			assertTrue(
				(
					volumes.perform(
						DriveAct.Mount(key),
					) as DriveOutcome.Done
				).at!!.resolve("note.txt").exists(),
			)

			// Formatted again as each of the others this machine can make, laid out the other way. One the kernel
			// here does not mount is made all the same, and said to be made and not mounted; and is renamed as it is.
			for (other in made - main) {
				// What is mounted is not formatted: let go of first, where the last one was mounted. A loop device
				// is let go of by unmounting it, which is what taking it away is.
				if (stick().state is Volume.State.Mounted)
					assertEquals(DriveOutcome.Done(), volumes.perform(DriveAct.Remove(stick().key)))

				val again =
					volumes.perform(
						DriveAct.Format(stick().key, FormatPlan(Scheme.Gpt, other, "AGAIN")),
					)

				assertEquals(other, FileSystem.of(stick().fileSystem), "$again")
				assertEquals("AGAIN", stick().label)

				if (other.type in kernel) {
					assertTrue(
						Files.isWritable((again as DriveOutcome.Done).at!!),
						"$other is the user's to write",
					)
				} else {
					assertTrue("not configured" in (again as DriveOutcome.Done).but!!, "$again")
					assertEquals(Volume.State.Unmounted, stick().state)
					assertEquals(
						DriveOutcome.Done(),
						volumes.perform(DriveAct.Rename(stick().key, "TWICE")),
					)
					assertEquals("TWICE", stick().label)
				}
			}

			if (stick().state is Volume.State.Mounted)
				assertInstanceOf(
					DriveOutcome.Done::class.java,
					volumes.perform(DriveAct.Remove(stick().key)),
				)
		}
}
