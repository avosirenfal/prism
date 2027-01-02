package prism.desktop.freedesktop

import java.nio.file.Path
import kotlinx.collections.immutable.toPersistentList
import kotlinx.serialization.Serializable
import prime.dbus.AnyVariant
import prime.dbus.Interfaces
import prime.dbus.ObjectPath
import prime.dbus.Properties
import prime.dbus.property
import prime.platform.Mount
import prism.desktop.Bus
import prism.desktop.Device
import prism.desktop.Doing
import prism.desktop.Drives
import prism.desktop.FileSystem
import prism.desktop.FormatChoice
import prism.desktop.Managing
import prism.desktop.Offer
import prism.desktop.Removal
import prism.desktop.Volume
import prism.desktop.VolumeKey

/*
 * Linux's volumes, worked out: what UDisks2 says of the block devices, what the kernel says is mounted, and what the
 * mount tables say of how each is to be shown, turned into the volumes prism lists. All of it one function of what
 * was read ([Seen]), with nothing remembered between two readings: a device that came, went or changed is whatever
 * the next reading says, so what prism shows cannot drift from what is there.
 *
 * Which volumes the sidebar lists follows what GVfs does, so that prism shows what GNOME's and Xfce's file managers
 * do and a machine set up for those is set up for prism: UDisks2's `HintIgnore` hides a device outright; then the
 * mount tables' `x-gvfs-show` shows a mount and `x-gvfs-hide` hides it, wherever it is; and with neither, what is
 * mounted where desktops mount drives is shown, and what the system runs from is not.
 */

internal const val UDISKS = "org.freedesktop.UDisks2"
internal const val BLOCK = "$UDISKS.Block"
internal const val FILESYSTEM = "$UDISKS.Filesystem"
internal const val PARTITION = "$UDISKS.Partition"
internal const val PARTITION_TABLE = "$UDISKS.PartitionTable"
internal const val ENCRYPTED = "$UDISKS.Encrypted"
internal const val DRIVE = "$UDISKS.Drive"
internal const val LOOP = "$UDISKS.Loop"
internal const val JOB = "$UDISKS.Job"
internal const val SWAPSPACE = "$UDISKS.Swapspace"

/** A line of a mount table (`/etc/fstab`, or `/run/mount/utab`, which keeps the options the kernel does not). */
data class Tabled(
	val dir: Path,
	val options: Set<String>,
)

/** One of UDisks2's configuration items of a block device: an fstab or crypttab line that names it. */
@Serializable
internal data class Configured(
	val type: String,
	val details: Map<String, AnyVariant>,
)

/** Everything read at one moment. */
data class Seen(
	/** UDisks2's objects; null where it is not there to ask, and [unmanaged] says why. */
	val objects: Map<ObjectPath, Interfaces>?,
	val mounts: List<Mount>,
	val tables: List<Tabled> = emptyList(),
	/** The folders GVfs has a share mounted at, under its one FUSE mount. */
	val shares: List<Path> = emptyList(),
	val unmanaged: String? = null,
	val formats: List<FormatChoice> = emptyList(),
	/**
	 * The device nodes something is built on that is not a mount of theirs (`/sys/class/block/<name>/holders`): a
	 * volume group's, an array's, a cache's. What is built on is in use, whatever is or is not mounted.
	 */
	val built: Set<String> = emptySet(),
	/** Where what is mounted could be written to, were its top folder not someone else's. */
	val anothers: Set<Path> = emptySet(),
)

/** How an act on a volume is carried out: which of the system's services answers for it. */
sealed interface Handle {
	/** One of UDisks2's block devices. */
	data class Block(
		val path: ObjectPath,
	) : Handle

	/** A FUSE file system the user mounted (sshfs, rclone): theirs to unmount. */
	data class Fuse(
		val at: Path,
	) : Handle

	/** A share GVfs mounted. */
	data class Share(
		val at: Path,
	) : Handle

	/** What the kernel mounted for root: unmounted by the user only where the mount table lets them. */
	data class Kernel(
		val at: Path,
	) : Handle
}

/** What was worked out of one reading: the volumes, and how each is acted on. */
data class Found(
	val drives: Drives,
	val handles: Map<VolumeKey, Handle>,
)

/** Who the volumes are worked out for, and how leniently. */
data class Viewer(
	val user: String,
	val home: Path,
	/**
	 * Whether a loop device stands for a USB stick: formatted, renamed and listed as one is. Only for trying prism
	 * against a file in place of a stick; see docs/testing.md.
	 */
	val loops: Boolean = false,
)

/** A block device as UDisks2 describes it. */
private class Blk(
	val path: ObjectPath,
	val interfaces: Interfaces,
) {
	val block: Properties = interfaces.getValue(BLOCK)

	fun text(name: String): String = block.property<String>(name).orEmpty()

	fun flag(name: String): Boolean = block.property<Boolean>(name) == true

	val node: String get() = block.property<ByteArray>("Device").text()
	val drive: ObjectPath? get() =
		block.property<ObjectPath>("Drive")?.takeIf {
			it.value !=
				"/"
		}
	val backing: ObjectPath? get() =
		block.property<ObjectPath>("CryptoBackingDevice")?.takeIf {
			it.value !=
				"/"
		}
	val table: ObjectPath? get() = interfaces[PARTITION]?.property<ObjectPath>("Table")
	val size: Long get() = block.property<ULong>("Size")?.toLong() ?: 0L

	/** What it holds, as a person would say it: "ZFS", "swap", "FAT"; null where nothing is known to be on it. */
	val holds: String?
		get() =
			when (val type = text("IdType")) {
				"" -> null
				"zfs_member" -> "a ZFS pool's member"
				"LVM2_member" -> "an LVM volume group's member"
				"linux_raid_member" -> "a RAID array's member"
				"swap" -> "swap"
				else -> FileSystem.of(type)?.label ?: type
			}

	/** Whether it is a volume of its own: a file system or an encrypted one, that the system does not say to ignore. */
	val listed: Boolean
		get() = !flag("HintIgnore") && (FILESYSTEM in interfaces || ENCRYPTED in interfaces)

	val mountPoints: List<Path>
		get() =
			interfaces[FILESYSTEM]
				?.property<List<ByteArray>>("MountPoints")
				.orEmpty()
				.map { Path.of(it.text()) }

	/** The options of the fstab line that names it, where one does. */
	val configured: Set<String>?
		get() =
			block
				.property<List<Configured>>("Configuration")
				.orEmpty()
				.firstOrNull { it.type == "fstab" }
				?.details
				?.property<ByteArray>("opts")
				?.text()
				?.split(',')
				?.toSet()
}

/** A C string's bytes as text: what UDisks2 sends paths as, with the NUL that ends them. */
private fun ByteArray?.text(): String =
	this?.decodeToString()?.trimEnd('\u0000').orEmpty()

/** The volumes of [seen], for [viewer]. */
fun volumesOf(seen: Seen, viewer: Viewer): Found {
	val blocks =
		seen.objects
			.orEmpty()
			.filter {
				BLOCK in it.value
			}.map { Blk(it.key, it.value) }
	val byPath = blocks.associateBy { it.path }
	val insides = blocks.filter { it.backing != null }.associateBy { it.backing }
	val mounted = seen.mounts.associateBy { it.at }

	val tabled =
		seen.tables
			.groupBy({
				it.dir
			}, { it.options })
			.mapValues { it.value.flatten().toSet() }

	/** The block of the whole device [blk] is on: what a partition is cut from, and what is under an unlocked one. */
	tailrec fun whole(blk: Blk): Blk =
		when (val under = (blk.backing ?: blk.table)?.let(byPath::get)) {
			null -> blk
			else -> whole(under)
		}

	// How far along UDisks2 says it is with each device it is working on.
	val progress =
		seen.objects
			.orEmpty()
			.values
			.mapNotNull { it[JOB] }
			.filter { it.property<Boolean>("ProgressValid") == true }
			.flatMap { job ->
				job.property<List<ObjectPath>>("Objects").orEmpty().map {
					it to (job.property<Double>("Progress") ?: 0.0).toFloat()
				}
			}.toMap()

	fun deviceOf(blk: Blk, system: Boolean): Device {
		val whole = whole(blk)
		val drive = whole.drive?.let { seen.objects?.get(it)?.get(DRIVE) }
		val loop = LOOP in whole.interfaces

		val bus =
			when {
				loop -> Bus.Virtual
				drive?.property<String>("ConnectionBus") == "usb" -> Bus.Usb
				drive?.property<String>("ConnectionBus") == "sdio" -> Bus.Sd
				else -> Bus.Other
			}

		return Device(
			key = (whole.drive ?: whole.path).value,
			name =
				drive
					?.let {
						"${it.property<String>(
							"Vendor",
						).orEmpty()} ${it.property<String>("Model").orEmpty()}".trim()
					}?.takeIf { it.isNotEmpty() }
					?: whole.node.substringAfterLast('/'),
			size = drive?.property<ULong>("Size")?.toLong()?.takeIf { it > 0 } ?: whole.size,
			bus = bus,
			removal =
				when {
					drive?.property<Boolean>("CanPowerOff") == true -> Removal.PowerOff
					drive?.property<Boolean>("Ejectable") == true -> Removal.Eject
					else -> Removal.Unmount
				},
			// What prism erases: what came in by USB and the system neither runs from nor calls its own.
			erasable =
				!system &&
					((bus == Bus.Usb && !whole.flag("HintSystem")) || (loop && viewer.loops)),
			node = whole.node.substringAfterLast('/'),
		)
	}

	/** Whether [blk] is in use by what is no mount of UDisks2's: built on, swapped to, or in a pool that is mounted. */
	fun used(blk: Blk): Boolean =
		blk.node.substringAfterLast('/') in seen.built ||
			blk.interfaces[SWAPSPACE]?.property<Boolean>("Active") == true ||
			blk.interfaces[BLOCK]
				?.property<ObjectPath>(
					"MDRaidMember",
				)?.value
				?.let { it != "/" } ==
			true ||
			(
				blk.text("IdType") == "zfs_member" &&
					seen.mounts.any {
						it.type == "zfs" && it.source.substringBefore('/') == blk.text("IdLabel")
					}
			)

	val fromBlocks =
		blocks.mapNotNull { blk ->
			val whole = whole(blk)
			val family = blocks.filter { whole(it).path == whole.path }
			// In use by more than a mount prism could unmount: the system runs from it, or something is built on it
			// or reads it (a pool that is imported, swap that is on). Such a device is neither erased nor let go of.
			val system =
				family.flatMap { it.mountPoints }.any { it in SYSTEM } || family.any(::used)
			val device = deviceOf(blk, system)
			val at = blk.mountPoints.firstOrNull { it in mounted } ?: blk.mountPoints.firstOrNull()

			val state =
				when {
					blk.flag("HintIgnore") -> null
					FILESYSTEM in blk.interfaces ->
						at?.let {
							Volume.State.Mounted(
								it,
								when {
									blk.flag("ReadOnly") -> Volume.Writing.ReadOnly
									it in seen.anothers -> Volume.Writing.Anothers
									else -> Volume.Writing.Allowed
								},
							)
						} ?: Volume.State.Unmounted
					// What is inside it stands for it once it is unlocked.
					ENCRYPTED in blk.interfaces ->
						Volume.State.Locked.takeIf {
							insides[blk.path] == null
						}
					// A whole device none of which is a volume of its own: with nothing on it at all, or with only what
					// prism does not mount (a pool's member, swap, partitions nothing is recognised on). A volume all the
					// same, so that what is plugged in is never out of reach: it is taken away, and formatted where prism
					// formats such a device, from the System page.
					blk.path == whole.path &&
						family.none { it.listed } ->
						when {
							// In use, there is nothing to ask of it; and a device inside is the System page's.
							system || blk.size <= 0 -> null
							!device.erasable && device.bus != Bus.Usb && device.bus != Bus.Sd -> null
							// All that is on it is what the system says to ignore: ignored, the device with it.
							family.any { it.flag("HintIgnore") } &&
								family.none { !it.flag("HintIgnore") && it.holds != null } -> null
							else ->
								family
									.filterNot { it.flag("HintIgnore") }
									.mapNotNull { it.holds }
									.distinct()
									.takeIf { it.isNotEmpty() }
									?.let { Volume.State.Foreign(it.joinToString(", ")) }
									// Partitions, and nothing known on any: not blank, for all prism can tell.
									?: Volume.State
										.Foreign("partitions nothing is recognized on")
										.takeIf { family.size > 1 }
									?: Volume.State.Blank.takeIf { device.erasable }
						}
					else -> null
				} ?: return@mapNotNull null

			val drive = whole.drive?.let { seen.objects?.get(it)?.get(DRIVE) }

			val kind =
				when {
					at == ROOT -> Volume.Kind.System
					device.erasable ||
						(
							!whole.flag("HintSystem") &&
								(
									device.bus == Bus.Usb || device.bus == Bus.Sd ||
										drive?.property<Boolean>("Removable") == true ||
										drive?.property<Boolean>("MediaRemovable") == true
								)
						) -> Volume.Kind.Removable
					else -> Volume.Kind.Internal
				}

			val key = VolumeKey(blk.path.value)

			Volume(
				key = key,
				label =
					when {
						at == ROOT -> XdgPlaces.ROOT
						else ->
							listOf(
								blk.text("HintName"),
								blk.text("IdLabel"),
								at?.fileName?.toString().orEmpty(),
							).firstOrNull { it.isNotBlank() }
								?: device.name
					},
				kind = kind,
				state = state,
				removal = device.removal.takeIf { kind != Volume.Kind.System && !system },
				device = device,
				fileSystem = blk.text("IdType").takeIf { it.isNotEmpty() },
				size = blk.size.takeIf { it > 0 },
				unlocked = blk.backing != null,
				// The sidebar lists where there is to go, or could be: not a device with nowhere of it to go.
				shown =
					state !is Volume.State.Foreign &&
						shows(
							at,
							at?.let(tabled::get) ?: blk.configured,
							kind,
							viewer,
						),
				doing = (progress[blk.path] ?: progress[whole.path])?.let { Doing(Offer.Format, it) },
				// A file system's own id is the same wherever it is plugged in; what has none is known by its device.
				id = blk.text("IdUUID").takeIf { it.isNotEmpty() }?.let { "uuid:$it" } ?: key.value,
			) to Handle.Block(blk.path)
		}

	val claimed = blocks.flatMap { it.mountPoints }.toSet()

	val fromMounts =
		seen.mounts
			.filter { it.at !in claimed && it.type !in PSEUDO }
			// What is mounted over is not what is there: the last mounted at a place is.
			.associateBy { it.at }
			.values
			.mapNotNull { mount ->
				val network = mount.type in NETWORKED
				val root = mount.at == ROOT

				val kind =
					when {
						root -> Volume.Kind.System
						network -> Volume.Kind.Network
						else -> Volume.Kind.Internal
					}

				val shown = shows(mount.at, tabled[mount.at], kind, viewer)

				// What nothing lists and nothing is asked of is no volume of anyone's: the system's own mounts.
				if (!shown && !network)
					return@mapNotNull null

				val handle =
					when {
						mount.type.startsWith("fuse.") -> Handle.Fuse(mount.at)
						else -> Handle.Kernel(mount.at)
					}

				Volume(
					key = VolumeKey("mount:${mount.at}"),
					label =
						if (root)
							XdgPlaces.ROOT
						else if (network)
							sourceLabel(mount)
						else
							mount.at.fileName.toString(),
					kind = kind,
					state = Volume.State.Mounted(mount.at),
					removal = Removal.Disconnect.takeIf { network },
					fileSystem = mount.type,
					shown = shown,
					managed = network,
					// A share is the same share wherever it is mounted; what else is mounted is known by where.
					id =
						if (network)
							"mount:${mount.source}"
						else
							"mount:${mount.at}",
				) to handle
			}

	val fromShares =
		seen.shares.map { at ->
			Volume(
				key = VolumeKey("share:$at"),
				label = shareLabel(at.fileName.toString()),
				kind = Volume.Kind.Network,
				state = Volume.State.Mounted(at),
				removal = Removal.Disconnect,
				fileSystem = "gvfs",
				id = "share:${at.fileName}",
			) to Handle.Share(at)
		}

	val all = fromBlocks + fromMounts + fromShares

	return Found(
		Drives(
			all
				.map { (volume, _) ->
					if (seen.objects ==
						null
					)
						volume.unmanagedBlock()
					else
						volume
				}.toPersistentList(),
			seen.unmanaged?.let(Managing::Unmanaged) ?: Managing.Managed,
			seen.formats.toPersistentList(),
		),
		all.associate { (volume, handle) -> volume.key to handle },
	)
}

/** A volume UDisks2 would answer for, with no UDisks2: listed, and nothing asked of it. Network mounts are not its. */
private fun Volume.unmanagedBlock(): Volume =
	if (kind ==
		Volume.Kind.Network
	)
		this
	else
		copy(managed = false)

/**
 * Whether the sidebar lists a volume mounted [at] (or not mounted, where null), whose mount-table line has [options]:
 * GVfs's rule, with shares on other machines listed wherever they are mounted, since a share is somewhere a person
 * goes whichever folder holds it.
 */
internal fun shows(
	at: Path?,
	options: Set<String>?,
	kind: Volume.Kind,
	viewer: Viewer,
): Boolean =
	when {
		options?.any { it == "x-gvfs-show" || it == "comment=x-gvfs-show" } == true -> true
		options?.any { it == "x-gvfs-hide" || it == "comment=x-gvfs-hide" } == true -> false
		at == ROOT -> true
		// Not mounted: what is plugged in is listed, to be mounted from there; a disk's other partitions are not.
		at == null -> kind == Volume.Kind.Removable
		at in SYSTEM || INTERNAL.any(at::startsWith) -> false
		at.any { it.toString().startsWith(".") } -> false
		kind == Volume.Kind.Network -> true
		at.startsWith(viewer.home) && at != viewer.home -> true
		else ->
			at.parent in setOf(Path.of("/media"), Path.of("/mnt"), Path.of("/run/media")) ||
				at.parent in
				setOf(Path.of("/media/${viewer.user}"), Path.of("/run/media/${viewer.user}"))
	}

/** A share's name from where it comes from: `nas:/export/films` and `//nas/films` are both "films on nas". */
private fun sourceLabel(mount: Mount): String {
	val source = mount.source.substringAfter('@')

	val (host, path) =
		when {
			source.startsWith("//") ->
				source.drop(2).substringBefore('/') to
					source.drop(2).substringAfter('/', "")
			':' in source -> source.substringBefore(':') to source.substringAfter(':')
			else -> return mount.at.fileName.toString()
		}

	val name = path.trimEnd('/').substringAfterLast('/')

	return if (name.isEmpty())
		host
	else
		"$name on $host"
}

/** A GVfs share's name from its folder's: `smb-share:server=nas,share=films` is "films on nas". */
private fun shareLabel(folder: String): String {
	val fields =
		folder
			.substringAfter(':', "")
			.split(',')
			.associate { it.substringBefore('=') to it.substringAfter('=', "") }

	val host = fields["server"] ?: fields["host"]
	val share = fields["share"] ?: fields["volume"]

	return when {
		host == null -> folder
		share != null -> "$share on $host"
		else -> host
	}
}

private val ROOT: Path = Path.of("/")

/** Where the system itself is mounted: nothing mounted at one of these is a drive a person goes to. */
private val SYSTEM: Set<Path> =
	listOf(
		"/",
		"/bin",
		"/boot",
		"/boot/efi",
		"/efi",
		"/dev",
		"/etc",
		"/home",
		"/lib",
		"/lib64",
		"/libexec",
		"/media",
		"/mnt",
		"/nix",
		"/nix/store",
		"/opt",
		"/proc",
		"/root",
		"/run",
		"/sbin",
		"/srv",
		"/sys",
		"/tmp",
		"/usr",
		"/usr/local",
		"/var",
		"/var/lib",
		"/var/log",
		"/var/tmp",
	).map(Path::of).toSet()

/** What everything under is the system's own. */
private val INTERNAL: List<Path> =
	listOf(
		"/dev",
		"/proc",
		"/sys",
		"/boot",
		"/nix/store",
	).map(Path::of)

/** File systems that are views of the kernel or of memory, and never a volume. */
private val PSEUDO: Set<String> =
	setOf(
		"proc",
		"sysfs",
		"devtmpfs",
		"devpts",
		"tmpfs",
		"cgroup",
		"cgroup2",
		"securityfs",
		"debugfs",
		"tracefs",
		"configfs",
		"fusectl",
		"mqueue",
		"hugetlbfs",
		"pstore",
		"bpf",
		"autofs",
		"binfmt_misc",
		"efivarfs",
		"ramfs",
		"rpc_pipefs",
		"nsfs",
		"overlay",
		"squashfs",
		"fuse.gvfsd-fuse",
		"fuse.portal",
		"fuse.lxcfs",
		"selinuxfs",
	)

/** The lines of an fstab that mount something somewhere: `SPEC DIR TYPE OPTIONS …`, a path's spaces as `\040`. */
fun fstab(lines: List<String>): List<Tabled> =
	lines
		.map { it.substringBefore('#').trim().split(Regex("\\s+")) }
		.filter { it.size >= 4 && it[1].startsWith("/") }
		.map { Tabled(Path.of(unescaped(it[1])), it[3].split(',').toSet()) }

/** The lines of libmount's utab: `SRC=… TARGET=… OPTS=…`, which keeps the options that are not the kernel's. */
fun utab(lines: List<String>): List<Tabled> =
	lines.mapNotNull { line ->
		val fields =
			line.split(' ').associate {
				it.substringBefore('=') to
					it.substringAfter('=', "")
			}

		fields["TARGET"]?.let {
			Tabled(Path.of(unescaped(it)), fields["OPTS"].orEmpty().split(',').toSet())
		}
	}

private fun unescaped(field: String): String =
	Regex("\\\\([0-7]{3})").replace(field) {
		it.groupValues[1]
			.toInt(8)
			.toChar()
			.toString()
	}
