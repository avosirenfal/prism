package prism.desktop.freedesktop

import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import prime.dbus.Answer
import prime.dbus.AnyVariant
import prime.dbus.Connection
import prime.dbus.ErrorName
import prime.dbus.Interfaces
import prime.dbus.Method
import prime.dbus.ObjectPath
import prime.dbus.PrivateBus
import prime.dbus.method
import prime.dbus.orThrow
import prime.dbus.property
import prime.linux.Mounts
import prism.desktop.Bus
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.FileSystem
import prism.desktop.FormatChoice
import prism.desktop.FormatPlan
import prism.desktop.GatedVolumes
import prism.desktop.Holding
import prism.desktop.Managing
import prism.desktop.Offer
import prism.desktop.Removal
import prism.desktop.Scheme
import prism.desktop.Volume
import prism.desktop.VolumeKey
import prism.desktop.Working

private const val BLOCKS = "/org/freedesktop/UDisks2/block_devices"
private const val DRIVES = "/org/freedesktop/UDisks2/drives"

private inline fun <reified T> v(value: T): AnyVariant = AnyVariant.of(value)

private fun bytes(text: String): ByteArray = "$text\u0000".encodeToByteArray()

/** One line of `/proc/self/mountinfo`, of [source] mounted [at]. */
private fun line(id: Int, at: String, type: String, source: String) =
	"$id 1 8:$id / $at rw,relatime shared:1 - $type $source rw"

private fun mounts(vararg lines: String) = Mounts.parse(lines.toList())

/** A drive as UDisks2 describes one: a USB stick, or a disk inside the machine. */
private fun drive(name: String, usb: Boolean): Pair<ObjectPath, Interfaces> =
	ObjectPath("$DRIVES/$name") to
		mapOf(
			DRIVE to
				mapOf(
					"ConnectionBus" to v(if (usb) "usb" else ""),
					"CanPowerOff" to v(usb),
					"Ejectable" to v(usb),
					"Removable" to v(usb),
					"MediaRemovable" to v(false),
					"Vendor" to v(if (usb) "SanDisk" else "Samsung"),
					"Model" to v(if (usb) "Ultra" else "SSD 980"),
					"Size" to v(32_000_000_000uL),
				),
		)

/** A block device: a whole one with a partition table, or (with [table]) a partition with a file system on it. */
private fun block(
	node: String,
	drive: String,
	table: String? = null,
	label: String = "",
	type: String = "vfat",
	at: List<String> = emptyList(),
	system: Boolean = false,
	ignore: Boolean = false,
	fstab: String? = null,
): Pair<ObjectPath, Interfaces> =
	ObjectPath("$BLOCKS/$node") to
		buildMap {
			put(
				BLOCK,
				mapOf(
					"Device" to v(bytes("/dev/$node")),
					"Drive" to v(ObjectPath("$DRIVES/$drive")),
					"CryptoBackingDevice" to v(ObjectPath("/")),
					"Size" to v(31_000_000_000uL),
					"IdUsage" to v(if (table == null) "" else "filesystem"),
					"IdType" to v(if (table == null) "" else type),
					"IdLabel" to v(label),
					"HintName" to v(""),
					"HintSystem" to v(system),
					"HintIgnore" to v(ignore),
					"ReadOnly" to v(false),
					"Configuration" to
						v(
							fstab
								?.let {
									listOf(
										Configured("fstab", mapOf("opts" to v(bytes(it)))),
									)
								}.orEmpty(),
						),
				),
			)

			if (table == null) {
				put(PARTITION_TABLE, mapOf("Type" to v("dos")))
			} else {
				put(PARTITION, mapOf("Table" to v(ObjectPath("$BLOCKS/$table"))))
				put(FILESYSTEM, mapOf("MountPoints" to v(at.map(::bytes))))
			}
		}

private val viewer = Viewer("avery", Path.of("/home/avery"))
private val formats =
	FileSystem.entries.map {
		FormatChoice(
			it,
			"needs mkfs.ntfs".takeIf { _ ->
				it ==
					FileSystem.Ntfs
			},
		)
	}

/** A machine with a disk the system runs from and a stick plugged in, its one volume mounted where UDisks2 mounts. */
private fun machine(
	stickAt: List<String> = listOf("/run/media/avery/STICK"),
): Map<ObjectPath, Interfaces> =
	mapOf(
		drive("disk", usb = false),
		block("nvme0n1", "disk", system = true),
		block("nvme0n1p2", "disk", "nvme0n1", type = "ext4", at = listOf("/"), system = true),
		block("nvme0n1p3", "disk", "nvme0n1", label = "Windows", type = "ntfs", system = true),
		drive("stick", usb = true),
		block("sdb", "stick"),
		block("sdb1", "stick", "sdb", label = "STICK", at = stickAt),
	)

private fun seen(
	objects: Map<ObjectPath, Interfaces>? = machine(),
	vararg lines: String =
		arrayOf(
			line(1, "/", "ext4", "/dev/nvme0n1p2"),
			line(2, "/run/media/avery/STICK", "vfat", "/dev/sdb1"),
		),
	tables: List<Tabled> = emptyList(),
	unmanaged: String? = null,
) = Seen(objects, mounts(*lines), tables, unmanaged = unmanaged, formats = formats)

private fun key(node: String) = VolumeKey("$BLOCKS/$node")

/** Linux's volumes worked out of what UDisks2 and the kernel say, and what may be asked of each. */
class VolumesTest {
	@Test
	fun aStickIsListed_TakenAwayByPoweringItDown_AndErasable_AndADiskInsideIsNeither() {
		val drives = volumesOf(seen(), viewer).drives
		val stick = drives.volume(key("sdb1"))!!
		val root = drives.volume(key("nvme0n1p2"))!!
		val windows = drives.volume(key("nvme0n1p3"))!!

		assertEquals(Managing.Managed, drives.managing)
		assertEquals(listOf("Root", "STICK"), drives.shown.map { it.label })

		assertEquals(Volume.Kind.Removable, stick.kind)
		assertEquals(Volume.State.Mounted(Path.of("/run/media/avery/STICK")), stick.state)
		assertEquals(Removal.PowerOff, stick.removal)
		assertEquals("SanDisk Ultra", stick.device!!.name)
		assertEquals(Bus.Usb, stick.device.bus)
		assertEquals(
			setOf(Offer.Remove, Offer.Unmount, Offer.Rename),
			stick.offers,
		)
		assertEquals("Safely remove", stick.labelOf(Offer.Remove))

		// The system's own: never taken away, never erased.
		assertEquals(Volume.Kind.System, root.kind)
		assertNull(root.removal)
		assertEquals(emptySet<Offer>(), root.offers)

		// Another partition of the disk the system is on: mounted from the System page, and not prism's to erase.
		assertFalse(windows.shown)
		assertEquals(setOf(Offer.Mount), windows.offers)
		assertFalse(windows.device!!.erasable)
	}

	@Test
	fun ownershipIsOfferedOnlyOfWhatIsPluggedIn_WhereItsTopFolderIsAnothers() {
		val at = Path.of("/run/media/avery/STICK")

		fun offers(objects: Map<ObjectPath, Interfaces>, anothers: Set<Path>, node: String = "sdb1") =
			volumesOf(seen(objects).copy(anothers = anothers), viewer)
				.drives
				.volume(key(node))!!
				.offers

		assertEquals(
			setOf(Offer.Remove, Offer.Unmount, Offer.Rename, Offer.TakeOwnership),
			offers(machine(), setOf(at)),
		)
		assertFalse(Offer.TakeOwnership in offers(machine(), emptySet()))
		assertFalse(Offer.TakeOwnership in offers(machine(stickAt = emptyList()), setOf(at)))
		// The disk the system runs from is root's on purpose.
		assertEquals(emptySet<Offer>(), offers(machine(), setOf(Path.of("/")), "nvme0n1p2"))

		// Read-only, owning it would not let anyone write.
		val stick = ObjectPath("$BLOCKS/sdb1")
		val readOnly =
			machine().mapValues { (path, interfaces) ->
				if (path == stick)
					interfaces + (BLOCK to interfaces.getValue(BLOCK) + ("ReadOnly" to v(true)))
				else
					interfaces
			}

		assertEquals(setOf(Offer.Remove, Offer.Unmount), offers(readOnly, setOf(at)))
	}

	@Test
	fun aStickNotMountedIsListedToBeMounted_AndABlankOneToBeFormatted() {
		val unmounted =
			volumesOf(
				seen(machine(stickAt = emptyList())),
				viewer,
			).drives.volume(key("sdb1"))!!

		assertTrue(unmounted.shown)
		assertEquals(Volume.State.Unmounted, unmounted.state)
		assertEquals(
			setOf(Offer.Mount, Offer.Remove, Offer.Format, Offer.Rename),
			unmounted.offers,
		)

		// Nothing on it at all: no table and no file system.
		val bare = machine() - ObjectPath("$BLOCKS/sdb1") - ObjectPath("$BLOCKS/sdb")
		val raw =
			block("sdb", "stick").let { (path, interfaces) ->
				path to
					interfaces - PARTITION_TABLE
			}
		val blank = volumesOf(seen(bare + raw), viewer).drives.volume(key("sdb"))!!

		assertEquals(Volume.State.Blank, blank.state)
		assertEquals(setOf(Offer.Remove, Offer.Format), blank.offers)
		assertEquals("SanDisk Ultra", blank.label)

		// Partitioned, and its one partition holds nothing the system knows: not blank, for all prism can tell, and
		// with nowhere to go, so not the sidebar's; a volume all the same, taken away and formatted from the System page.
		val empty =
			block("sdb1", "stick", table = "sdb").let { (path, interfaces) ->
				path to
					(interfaces - FILESYSTEM).mapValues { (name, properties) ->
						if (name == BLOCK)
							properties + mapOf("IdUsage" to v(""), "IdType" to v(""))
						else
							properties
					}
			}

		val unknown = volumesOf(seen(bare + block("sdb", "stick") + empty), viewer).drives

		assertEquals(
			Volume.State.Foreign("partitions nothing is recognized on"),
			unknown.volume(key("sdb"))!!.state,
		)
		assertFalse(unknown.volume(key("sdb"))!!.shown)
		assertEquals(setOf(Offer.Remove, Offer.Format), unknown.volume(key("sdb"))!!.offers)
		assertEquals(unknown.volume(key("sdb")), unknown.whole("sdb"))
		assertEquals(null, unknown.volume(key("sdb1")))
		// The blank one is the sidebar's, and the device's too; a stick with a file system is no device to ask.
		assertTrue(blank.shown)
		assertEquals("sdb", blank.device?.node)
		assertEquals(null, volumesOf(seen(machine()), viewer).drives.whole("sdb"))
	}

	/**
	 * A USB disk a system was installed on: a boot partition the system says to ignore, swap, and a ZFS pool's
	 * member. None of it is a volume prism mounts.
	 */
	private fun installed(): Map<ObjectPath, Interfaces> {
		fun member(node: String, type: String, label: String = "") =
			block(node, "stick", "sdb", label = label, type = type).let { (path, interfaces) ->
				path to
					(interfaces - FILESYSTEM).mapValues { (name, properties) ->
						if (name == BLOCK)
							properties + mapOf("IdUsage" to v("other"))
						else
							properties
					}
			}

		return machine() - ObjectPath("$BLOCKS/sdb1") +
			block("sdb1", "stick", "sdb", ignore = true) +
			member("sdb2", "swap") +
			member("sdb3", "zfs_member", "zroot")
	}

	@Test
	fun aUsbDiskThatHoldsOnlyWhatprismDoesNotMountIsNoneOfTheSidebars_AndIsTakenAwayOrFormattedAsTheDevice() {
		val found = volumesOf(seen(installed()), viewer).drives
		val disk = found.volume(key("sdb"))!!

		assertEquals(Volume.State.Foreign("swap, a ZFS pool's member"), disk.state)
		assertEquals("SanDisk Ultra", disk.label)
		assertFalse(disk.shown)
		assertEquals(disk, found.whole("sdb"))
		assertEquals(Volume.Kind.Removable, disk.kind)
		assertEquals(setOf(Offer.Remove, Offer.Format), disk.offers)
		assertEquals(
			listOf(key("sdb")),
			found.volumes
				.filter {
					it.device == disk.device
				}.map { it.key },
		)
	}

	@Test
	fun aDeviceInUseIsNeitherTakenAwayNorFormatted_ThoughNothingOfItIsMounted() {
		val objects = installed()

		// Its pool imported: mounted by ZFS, of which UDisks2 knows nothing.
		val imported =
			volumesOf(
				seen(
					objects,
					line(1, "/", "ext4", "/dev/nvme0n1p2"),
					line(2, "/tank", "zfs", "zroot/data"),
				),
				viewer,
			).drives

		assertEquals(null, imported.volume(key("sdb")))

		// Something built on one of its partitions (a volume group, an array).
		val built =
			volumesOf(
				Seen(objects, mounts(), formats = formats, built = setOf("sdb2")),
				viewer,
			).drives

		assertEquals(null, built.volume(key("sdb")))

		// Its swap on.
		val swapping =
			objects.mapValues { (path, interfaces) ->
				if (path.value.endsWith("/sdb2"))
					interfaces + (SWAPSPACE to mapOf("Active" to v(true)))
				else
					interfaces
			}

		assertEquals(null, volumesOf(seen(swapping), viewer).drives.volume(key("sdb")))
	}

	@Test
	fun whatUDisks2SaysToIgnoreIsNoVolume_AndTheMountTablesShowAndHideTheRest() {
		val objects =
			machine() +
				block(
					"sdb1",
					"stick",
					"sdb",
					label = "STICK",
					at = listOf("/run/media/avery/STICK"),
					ignore = true,
				) +
				block(
					"nvme0n1p4",
					"disk",
					"nvme0n1",
					label = "Data",
					type = "ext4",
					at = listOf("/srv/data"),
					system = true,
				) +
				block(
					"nvme0n1p5",
					"disk",
					"nvme0n1",
					label = "Scratch",
					type = "ext4",
					at = listOf("/mnt/scratch"),
					system = true,
				) +
				block(
					"nvme0n1p6",
					"disk",
					"nvme0n1",
					label = "Backup",
					type = "ext4",
					fstab = "noauto,x-gvfs-show",
					system = true,
				)

		val drives =
			volumesOf(
				seen(
					objects,
					line(1, "/", "ext4", "/dev/nvme0n1p2"),
					line(2, "/run/media/avery/STICK", "vfat", "/dev/sdb1"),
					line(3, "/srv/data", "ext4", "/dev/nvme0n1p4"),
					line(4, "/mnt/scratch", "ext4", "/dev/nvme0n1p5"),
					line(5, "/mnt/films", "nfs4", "nas:/export/films"),
					line(6, "/home/avery/.cache/remote", "fuse.sshfs", "avery@build:/srv"),
					line(7, "/net/music", "cifs", "//nas/music"),
					line(8, "/mnt/plain", "ext4", "/dev/mapper/other"),
					tables =
						fstab(
							listOf("/dev/nvme0n1p4 /srv/data ext4 defaults,x-gvfs-show 0 2", "# a comment"),
						) +
							utab(listOf("SRC=/dev/nvme0n1p5 TARGET=/mnt/scratch ROOT=/ OPTS=x-gvfs-hide")),
				),
				viewer,
			).drives

		assertNull(drives.volume(key("sdb1")), "HintIgnore: not a volume at all")
		assertEquals(
			// Shown where the table says so, wherever it is; a share wherever it is mounted; what is mounted where
			// drives are; and one not mounted that its fstab line says to show.
			listOf("Root", "Backup", "Data", "films on nas", "music on nas", "plain"),
			drives.shown.map { it.label },
		)
		assertFalse(drives.volume(key("nvme0n1p5"))!!.shown, "x-gvfs-hide")
		// Under a hidden folder: not listed, and still the user's to disconnect.
		drives.volumes.single { it.label == "srv on build" }.let {
			assertFalse(it.shown)
			assertEquals(setOf(Offer.Remove), it.offers)
			assertEquals("Disconnect", it.labelOf(Offer.Remove))
		}
		// What nothing answers for is listed and offers nothing.
		assertEquals(emptySet<Offer>(), drives.volumes.single { it.label == "plain" }.offers)
	}

	@Test
	fun withoutUDisks2WhatIsMountedIsListed_NothingIsOffered_AndWhyIsSaid() {
		val drives =
			volumesOf(
				seen(
					null,
					line(1, "/", "ext4", "/dev/nvme0n1p2"),
					line(2, "/run/media/avery/STICK", "vfat", "/dev/sdb1"),
					line(3, "/proc", "proc", "proc"),
					unmanaged = "UDisks2 is not installed",
				),
				viewer,
			).drives

		assertEquals(Managing.Unmanaged("UDisks2 is not installed"), drives.managing)
		assertEquals(listOf("Root", "STICK"), drives.shown.map { it.label })
		assertTrue(drives.volumes.all { it.offers.isEmpty() })
	}

	@Test
	fun aLabelIsWhatItsFileSystemHolds() {
		assertNull(FileSystem.Fat32.refusal("PHOTOS"))
		assertNull(FileSystem.Fat32.refusal(""))
		assertEquals(
			"FAT32 labels hold 11 bytes; this is 12",
			FileSystem.Fat32.refusal("HOLIDAY-2026"),
		)
		assertEquals("FAT32 labels cannot hold “.”", FileSystem.Fat32.refusal("A.B"))
		assertEquals(
			"FAT32 labels hold plain letters and digits only",
			FileSystem.Fat32.refusal("ÉTÉ"),
		)
		assertNull(FileSystem.ExFat.refusal("Été 2026"))
		assertEquals(
			"exFAT labels hold 11 characters; this is 12",
			FileSystem.ExFat.refusal("Holiday 2026"),
		)
		assertNull(FileSystem.Ext4.refusal("backup-2026"))
		assertEquals("A label cannot start or end with a space", FileSystem.Ntfs.refusal(" x"))
	}
}

/**
 * A UDisks2 of the tests' own on a bus of the tests' own: what it is asked, and in what order, is kept ([asked]), and
 * what it answers is as the test says ([failing]). A stick's power cannot be cut in a test, nor a password prompt
 * dismissed: what prism asks for, and what it makes of each answer, can.
 */
class FakeUDisksTest {
	private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
	private val failing = java.util.concurrent.ConcurrentHashMap<String, Answer.Failed>()
	private val stuck =
		java.util.concurrent
			.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Unit>>()

	@Volatile
	private var objects = machine()

	private fun live(test: suspend CoroutineScope.(PrivateBus) -> Unit) =
		runBlocking<Unit> {
			PrivateBus.start().use { bus -> withTimeout(60.seconds) { test(bus) } }
		}

	private suspend inline fun <reified A> Connection.answers(
		method: Method<A, Unit>,
		name: String,
	) = serve(method) { called ->
		asked +=
			if (called.interactive)
				name
			else
				"$name without leave to ask"
		stuck[name]?.await()
		failing[name] ?: Answer.Returned(Unit)
	}

	private suspend fun service(bus: PrivateBus): Connection {
		val service = bus.connect()

		val own =
			method<NameRequest, UInt>(
				"org.freedesktop.DBus",
				"/org/freedesktop/DBus",
				"org.freedesktop.DBus",
				"RequestName",
			)

		assertEquals(1u, service.call(own, NameRequest(UDISKS, 0u)).orThrow())
		service.serve(UDisksApi.objects.managedObjects) { Answer.Returned(objects) }
		service.serve(UDisksApi.canFormat) {
			Answer.Returned(
				CanFormat(
					Available(it.arguments != "ntfs", "mkfs.ntfs"),
				),
			)
		}
		service.answers(UDisksApi.unmount(ObjectPath("$BLOCKS/sdb1")), "unmount sdb1")
		service.answers(UDisksApi.takeOwnership(ObjectPath("$BLOCKS/sdb1")), "own sdb1")
		service.answers(UDisksApi.powerOff(ObjectPath("$DRIVES/stick")), "power off")
		service.answers(UDisksApi.format(ObjectPath("$BLOCKS/sdb")), "table")
		service.serve(UDisksApi.partition(ObjectPath("$BLOCKS/sdb"))) { called ->
			asked += "partition as ${called.arguments.formatType} called " +
				called.arguments.formatOptions.property<String>("label")
			Answer.Returned(ObjectPath("$BLOCKS/sdb1"))
		}
		service.serve(UDisksApi.mount(ObjectPath("$BLOCKS/sdb1"))) {
			asked += "mount sdb1"
			Answer.Returned("/run/media/avery/NEW")
		}

		return service
	}

	private fun volumes(
		bus: PrivateBus,
		type: String = "vfat",
		barred: (Path) -> Boolean = { false },
	): GatedVolumes =
		GatedVolumes(
			UDisks(
				viewer,
				open = { Connection.open(bus.addresses) },
				mounts = {
					mounts(
						line(1, "/", "ext4", "/dev/nvme0n1p2"),
						line(2, "/run/media/avery/STICK", type, "/dev/sdb1"),
					)
				},
				tables = { emptyList() },
				users = { listOf("vlc") },
				barred = barred,
			),
		)

	private fun error(name: String, text: String) =
		Answer.Failed(ErrorName("${UDisksApi.ERROR}.$name"), text)

	@Test
	fun aStickIsUnmountedAndThenPoweredDown_EachAskedWithLeaveToPromptForAPassword() =
		live { bus ->
			service(bus).use {
				val volumes = volumes(bus).also { it.refresh() }

				assertEquals(DriveOutcome.Done(), volumes.perform(DriveAct.Remove(key("sdb1"))))
				assertEquals(listOf("unmount sdb1", "power off"), asked)
			}
		}

	@Test
	fun aBusyStickIsLeftAsItIs_AndWhoHasItOpenIsSaid_AndNothingIsForced() =
		live { bus ->
			service(bus).use {
				val volumes = volumes(bus).also { it.refresh() }

				failing["unmount sdb1"] =
					error("DeviceBusy", "Error unmounting /dev/sdb1: target is busy")

				assertEquals(
					DriveOutcome.Refused(
						"STICK is in use by vlc: close what has files open there, and try again",
					),
					volumes.perform(DriveAct.Remove(key("sdb1"))),
				)
				assertEquals(listOf("unmount sdb1"), asked, "its power is not cut")
			}
		}

	@Test
	fun ownershipIsTakenThroughUDisks2_AndIsThenNoLongerOffered() =
		live { bus ->
			service(bus).use {
				val volumes =
					volumes(bus, "ext4") { it.endsWith("STICK") && "own sdb1" !in asked }
						.also { it.refresh() }
				val take = DriveAct.TakeOwnership(key("sdb1"))

				assertEquals(DriveOutcome.Done(), volumes.perform(take))
				assertEquals(listOf("own sdb1"), asked)
				assertEquals(
					DriveOutcome.Refused("STICK cannot be given to you as it is now"),
					volumes.perform(take),
				)
			}
		}

	@Test
	fun aFolderTakenIsAsOpenToOthersAsItWas() {
		val at = java.nio.file.Files.createTempDirectory("prism-taken")

		fun mode() = (java.nio.file.Files.getAttribute(at, "unix:mode") as Int) and 0xFFF

		fun become(mode: Int) = java.nio.file.Files.setAttribute(at, "unix:mode", mode)

		try {
			become("555".toInt(8))
			runBlocking { keepingMode(at) { become("700".toInt(8)) } }
			assertEquals("755".toInt(8), mode())
		} finally {
			java.nio.file.Files.delete(at)
		}
	}

	@Test
	fun ownershipIsNotAskedAboutOnAFileSystemThatKeepsNone_AndARefusalIsSaid() =
		live { bus ->
			service(bus).use {
				val take = DriveAct.TakeOwnership(key("sdb1"))
				val fat = volumes(bus) { true }.also { it.refresh() }

				assertInstanceOf(DriveOutcome.Refused::class.java, fat.perform(take))
				assertEquals(emptyList<String>(), asked)

				failing["own sdb1"] = error("NotAuthorized", "Not authorized to perform operation")
				assertEquals(
					DriveOutcome.Refused("You are not allowed to: take ownership of STICK"),
					volumes(bus, "ext4") { true }.also { it.refresh() }.perform(take),
				)
			}
		}

	@Test
	fun aPasswordPromptDismissedIsNothingToTell_AndOneRefusedIsSaid() =
		live { bus ->
			service(bus).use {
				val volumes = volumes(bus).also { it.refresh() }

				failing["unmount sdb1"] =
					error("NotAuthorizedDismissed", "The authentication dialog was dismissed")
				assertEquals(DriveOutcome.Dismissed, volumes.perform(DriveAct.Unmount(key("sdb1"))))

				failing["unmount sdb1"] =
					error("NotAuthorized", "Not authorized to perform operation")
				assertEquals(
					DriveOutcome.Refused("You are not allowed to: unmount STICK"),
					volumes.perform(DriveAct.Unmount(key("sdb1"))),
				)
			}
		}

	@Test
	fun whileAStickIsBeingTakenAway_ASecondAskingIsRefused_NothingNewStartsOnIt_AndItSaysSo() =
		live { bus ->
			service(bus).use {
				val volumes = volumes(bus).also { it.refresh() }
				val going = kotlinx.coroutines.CompletableDeferred<Unit>()

				stuck["unmount sdb1"] = going

				val first = async(Dispatchers.IO) { volumes.perform(DriveAct.Remove(key("sdb1"))) }

				while (volumes.drives.value
						.volume(key("sdb1"))
						?.doing == null
					)
					kotlinx.coroutines.delay(10)

				assertEquals(
					"STICK is being safely removed",
					volumes.drives.value
						.volume(key("sdb1"))!!
						.blocked,
				)
				assertEquals(
					DriveOutcome.Refused("STICK is already being safely removed"),
					volumes.perform(DriveAct.Remove(key("sdb1"))),
				)
				assertEquals(
					DriveOutcome.Refused("STICK is already being safely removed"),
					volumes.perform(
						DriveAct.Format(key("sdb1"), FormatPlan(Scheme.Mbr, FileSystem.Fat32, "X")),
					),
				)
				// A copy that would start now is not started.
				assertEquals(
					Holding.Refused("STICK is being safely removed"),
					volumes.hold(listOf(Path.of("/run/media/avery/STICK/film.mkv")), "Copying 1 file"),
				)

				going.complete(Unit)
				assertEquals(DriveOutcome.Done(), first.await())
				assertNull(
					volumes.drives.value
						.volume(key("sdb1"))!!
						.doing,
				)
			}
		}

	@Test
	fun whatPrismIsWritingToIsNotTakenAway_UntilItIsDone() =
		live { bus ->
			service(bus).use {
				val volumes = volumes(bus).also { it.refresh() }

				val hold =
					volumes.hold(
						listOf(Path.of("/run/media/avery/STICK/film.mkv")),
						"Copy",
					)

				assertInstanceOf(Holding.Held::class.java, hold)
				(hold as Holding.Held).tell(3)
				assertEquals(
					listOf(Working("Copy", 3)),
					volumes.drives.value
						.volume(key("sdb1"))!!
						.held,
				)
				// Asked to leave, it does not: the answer is what is under way, for whoever asked to wait or not.
				assertEquals(
					DriveOutcome.Busy(persistentListOf(Working("Copy", 3))),
					volumes.perform(DriveAct.Remove(key("sdb1"))),
				)
				assertEquals(emptyList<String>(), asked, "UDisks2 was never asked")

				hold.close()
				assertEquals(DriveOutcome.Done(), volumes.perform(DriveAct.Remove(key("sdb1"))))
			}
		}

	@Test
	fun aStickIsFormattedWhole_OnlyOnceItIsUnmounted_ThenLaidOut_ThenMounted_AndOnlyAsWhatThisMachineMakes() =
		live { bus ->
			service(bus).use {
				val volumes = volumes(bus).also { it.refresh() }
				val plan = FormatPlan(Scheme.Gpt, FileSystem.ExFat, "NEW")

				// Mounted, it is not formatted, whatever asks: it is unmounted first, in so many words.
				assertEquals(
					DriveOutcome.Refused("STICK is mounted: unmount it before formatting it"),
					volumes.perform(DriveAct.Format(key("sdb1"), plan)),
				)
				assertEquals(emptyList<String>(), asked, "nothing was asked of UDisks2")
				objects = machine(stickAt = emptyList())
				volumes.refresh()

				assertEquals(
					DriveOutcome.Done(Path.of("/run/media/avery/NEW")),
					volumes.perform(DriveAct.Format(key("sdb1"), plan)),
				)
				assertEquals(
					listOf("table", "partition as exfat called NEW", "mount sdb1"),
					asked,
				)

				asked.clear()
				assertEquals(
					DriveOutcome.Refused("This machine cannot make NTFS file systems"),
					volumes.perform(
						DriveAct.Format(key("sdb1"), FormatPlan(Scheme.Mbr, FileSystem.Ntfs, "NEW")),
					),
				)
				assertEquals(
					DriveOutcome.Refused("FAT32 labels hold 11 bytes; this is 14"),
					volumes.perform(
						DriveAct.Format(
							key("sdb1"),
							FormatPlan(Scheme.Mbr, FileSystem.Fat32, "FAR TOO LONG A"),
						),
					),
				)
				// The disk the system runs from is not prism's to format, whatever asks.
				assertEquals(
					DriveOutcome.Refused("Windows cannot be formatted as it is now"),
					volumes.perform(
						DriveAct.Format(key("nvme0n1p3"), FormatPlan(Scheme.Mbr, FileSystem.Fat32, "X")),
					),
				)
				assertEquals(emptyList<String>(), asked, "nothing was asked of UDisks2")
			}
		}

	@Test
	fun withNoUDisks2OnTheBus_WhatIsMountedIsListed_AndAnActIsRefusedWithWhy() =
		live { bus ->
			val volumes = volumes(bus).also { it.refresh() }
			val drives = volumes.drives.value

			assertEquals(
				Managing.Unmanaged(
					"UDisks2 is not installed, so prism lists what is mounted and cannot mount, eject or format",
				),
				drives.managing,
			)
			assertEquals(listOf("Root", "STICK"), drives.shown.map { it.label })
			assertEquals(
				DriveOutcome.Refused(
					"UDisks2 is not installed, so prism lists what is mounted and cannot mount, eject or format",
				),
				volumes.perform(DriveAct.Remove(drives.shown.last().key)),
			)
		}
}

/** `RequestName`'s arguments: the name, and how to take it. */
@kotlinx.serialization.Serializable
internal data class NameRequest(
	val name: String,
	val flags: UInt,
)
