package prism.desktop.freedesktop

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readLines
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import prime.concurrent.Guarded
import prime.coroutines.Pool
import prime.coroutines.attempted
import prime.coroutines.or
import prime.dbus.AnyVariant
import prime.dbus.BusName
import prime.dbus.Calling
import prime.dbus.Connection
import prime.dbus.DBusError
import prime.dbus.Interfaces
import prime.dbus.Method
import prime.dbus.ObjectManager
import prime.dbus.ObjectPath
import prime.dbus.Opening
import prime.dbus.Reply
import prime.dbus.method
import prime.dbus.propertiesChanged
import prime.dbus.property
import prime.linux.Mounts
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.Drives
import prism.desktop.FileSystem
import prism.desktop.FormatChoice
import prism.desktop.GatedVolumes
import prism.desktop.Removal
import prism.desktop.Scheme
import prism.desktop.Volume
import prism.desktop.VolumeBackend
import prism.desktop.Volumes

/*
 * UDisks2, asked over the system bus: the service every Linux desktop's file manager mounts, ejects and formats
 * through. It runs as root and decides by polkit who may do what, so prism needs no privilege of its own and never
 * runs mount(8): a person at the machine mounts and ejects what they plugged in without being asked, and is asked for
 * an administrator's password, by the desktop's own prompt, for what touches the system's disks.
 *
 * Nothing here is forced. An unmount that the kernel refuses because something has a file open is refused to the
 * user, with what has it open, and not made lazy: a lazy unmount says "done" while writes are still on their way to
 * the stick, which is the one thing safe removal exists to prevent.
 */

/** An act's options, which every UDisks2 method takes: none, but for what a method says of its own. */
@Serializable
internal data class Options(
	val options: Map<String, AnyVariant> = emptyMap(),
)

@Serializable
internal data class Formatting(
	val type: String,
	val options: Map<String, AnyVariant>,
)

@Serializable
internal data class Labelling(
	val label: String,
	val options: Map<String, AnyVariant> = emptyMap(),
)

@Serializable
internal data class Unlocking(
	val passphrase: String,
	val options: Map<String, AnyVariant> = emptyMap(),
)

/** A partition made over [size] bytes from [offset] (0 and 0: all of it) and formatted as [formatType]. */
@Serializable
internal data class Partitioning(
	val offset: ULong,
	val size: ULong,
	val type: String,
	val name: String,
	val options: Map<String, AnyVariant>,
	val formatType: String,
	val formatOptions: Map<String, AnyVariant>,
)

@Serializable
internal data class Available(
	val available: Boolean,
	val missing: String,
)

@Serializable
internal data class CanFormat(
	val result: Available,
)

internal object UDisksApi {
	const val ROOT = "/org/freedesktop/UDisks2"
	val objects = ObjectManager(UDISKS, ROOT)
	val service = BusName(UDISKS)

	val canFormat: Method<String, CanFormat> =
		method(UDISKS, "$ROOT/Manager", "$UDISKS.Manager", "CanFormat")

	fun mount(path: ObjectPath): Method<Options, String> =
		method(UDISKS, path.value, FILESYSTEM, "Mount")

	fun unmount(path: ObjectPath): Method<Options, Unit> =
		method(UDISKS, path.value, FILESYSTEM, "Unmount")

	fun setLabel(path: ObjectPath): Method<Labelling, Unit> =
		method(UDISKS, path.value, FILESYSTEM, "SetLabel")

	fun takeOwnership(path: ObjectPath): Method<Options, Unit> =
		method(UDISKS, path.value, FILESYSTEM, "TakeOwnership")

	fun format(path: ObjectPath): Method<Formatting, Unit> =
		method(UDISKS, path.value, BLOCK, "Format")

	fun partition(path: ObjectPath): Method<Partitioning, ObjectPath> =
		method(UDISKS, path.value, PARTITION_TABLE, "CreatePartitionAndFormat")

	fun unlock(path: ObjectPath): Method<Unlocking, ObjectPath> =
		method(UDISKS, path.value, ENCRYPTED, "Unlock")

	fun lock(path: ObjectPath): Method<Options, Unit> =
		method(UDISKS, path.value, ENCRYPTED, "Lock")

	fun eject(path: ObjectPath): Method<Options, Unit> =
		method(UDISKS, path.value, DRIVE, "Eject")

	fun powerOff(path: ObjectPath): Method<Options, Unit> =
		method(UDISKS, path.value, DRIVE, "PowerOff")

	const val ERROR = "$UDISKS.Error"
}

/**
 * Linux's volumes: UDisks2's on the bus [open] gives, what the kernel has [mounts]ed, and the mount [tables]. Without
 * UDisks2, or without a system bus, it finds what is mounted and says why nothing can be asked of it.
 */
class UDisks(
	private val viewer: Viewer,
	private val open: suspend () -> Opening = { Connection.system() },
	private val mounts: () -> List<prime.platform.Mount> = Mounts::current,
	private val tables: () -> List<Tabled> = ::systemTables,
	private val built: () -> Set<String> = ::builtOn,
	/** What has files open under a mount point, by name: said where an unmount is refused for being busy. */
	private val users: (Path) -> List<String> = ::usersOf,
	/** Whether the folder at a mount point is not this user's to write in, though the mount can be written to. */
	private val barred: (Path) -> Boolean = ::barredFrom,
	private val run: (List<String>) -> String? = ::ran,
) : VolumeBackend {
	private class Linked(
		var connection: Connection? = null,
		var formats: List<FormatChoice>? = null,
		var found: Found? = null,
		var objects: Map<ObjectPath, Interfaces>? = null,
	)

	private val linked = Guarded(Linked())

	/** The system bus, opened once and again where it was lost; null with why where there is none. */
	private suspend fun connection(): Pair<Connection?, String?> {
		linked.guarded { connection?.takeIf { it.isOpen } }?.let { return it to null }

		return when (val opening = open()) {
			is Opening.Opened -> {
				linked.guarded {
					connection = opening.connection
					formats = null
				}
				opening.connection to null
			}
			is Opening.Failed ->
				null to
					"There is no system bus to reach UDisks2 on (${opening.message})"
		}
	}

	override suspend fun read(): Drives {
		val (connection, noBus) = connection()

		val (objects, unmanaged) =
			when (val reply = connection?.call(UDisksApi.objects.managedObjects)) {
				null -> null to noBus
				is Reply.Returned -> reply.value to null
				is Reply.Failed -> null to absent(reply.error)
			}

		val formats =
			if (connection == null || objects == null)
				emptyList()
			else
				linked.guarded { formats } ?: FileSystem.entries
					.map { fileSystem ->
						when (val can = connection.call(UDisksApi.canFormat, fileSystem.type)) {
							is Reply.Returned ->
								FormatChoice(
									fileSystem,
									"needs ${can.value.result.missing}".takeUnless { can.value.result.available },
								)
							is Reply.Failed -> FormatChoice(fileSystem, "UDisks2 cannot make it")
						}
					}.also { linked.guarded { formats = it } }

		val all = mounts()
		val gvfs = all.firstOrNull { it.type == "fuse.gvfsd-fuse" }?.at

		val found =
			volumesOf(
				Seen(
					objects,
					all,
					tables(),
					gvfs?.let(::children).orEmpty(),
					unmanaged,
					formats,
					built(),
					// Asked only of file systems that keep owners: the others' folders are whose the mount says.
					all
						.filter { it.type in OWNED }
						.map { it.at }
						.filter(barred)
						.toSet(),
				),
				viewer,
			)

		linked.guarded {
			this.found = found
			this.objects = objects
		}

		return found.drives
	}

	/** Why UDisks2 gave no answer, for the user: it is not installed, or it is and something else is wrong. */
	private fun absent(error: DBusError): String =
		when {
			error is DBusError.Remote && error.name.value.endsWith(".ServiceUnknown") ->
				"UDisks2 is not installed, so prism lists what is mounted and cannot mount, eject or format"
			else -> "UDisks2 does not answer (${error.message})"
		}

	/**
	 * A tick each time something may have changed: UDisks2 said an object came, went or changed, or the kernel's
	 * mounts are not what they were. What changed is not said: whoever listens reads everything again.
	 */
	fun changes(): Flow<Unit> =
		channelFlow {
			launch {
				var before: Any? = null

				while (true) {
					val now = mounts() to linked.guarded { connection?.isOpen }

					if (now != before)
						send(Unit)

					before = now
					delay(MOUNTS)
				}
			}

			launch {
				while (true) {
					val connection = connection().first

					if (connection != null)
						try {
							kotlinx.coroutines.coroutineScope {
								val sender = UDisksApi.service

								launch {
									connection
										.signals(
											UDisksApi.objects.interfacesAdded,
											sender,
										).collect { send(Unit) }
								}
								launch {
									connection
										.signals(
											UDisksApi.objects.interfacesRemoved,
											sender,
										).collect { send(Unit) }
								}
								launch { connection.signals(propertiesChanged, sender).collect { send(Unit) } }
								// A service that starts says nothing of what it holds: asked again when it does.
								launch { connection.arrivals(sender).collect { send(Unit) } }
							}
						} catch (lost: prime.dbus.DBusException) {
							send(Unit)
						}

					delay(RETRY)
				}
			}
		}.conflate()

	override suspend fun carry(act: DriveAct, volume: Volume, found: Drives): DriveOutcome {
		val (handle, objects) =
			linked.guarded {
				this.found?.handles?.get(volume.key) to
					objects.orEmpty()
			}

		return when (handle) {
			null -> DriveOutcome.Refused("${volume.label} is no longer there")
			is Handle.Block -> withBus { Carrying(it, objects, volume).carry(act, handle.path) }
			// FUSE's own tool, by whichever name this system has it: the user's mount is the user's to take away.
			is Handle.Fuse ->
				unmounted(volume, listOf("fusermount3", "-u", handle.at.toString())).let { first ->
					if (first is DriveOutcome.Refused && "is not installed" in first.why)
						unmounted(volume, listOf("fusermount", "-u", handle.at.toString()))
					else
						first
				}
			is Handle.Share ->
				unmounted(
					volume,
					listOf("gio", "mount", "-u", handle.at.toString()),
				)
			is Handle.Kernel ->
				unmounted(volume, listOf("umount", handle.at.toString())).let {
					if (it is DriveOutcome.Refused)
						DriveOutcome.Refused(
							"${volume.label} was mounted by the system, and disconnecting it needs an " +
								"administrator (${it.why})",
						)
					else
						it
				}
		}
	}

	private suspend fun withBus(body: suspend (Connection) -> DriveOutcome): DriveOutcome {
		val (connection, why) = connection()

		return connection?.let { body(it) }
			?: DriveOutcome.Refused(why ?: "There is no system bus")
	}

	/** A mount that is not UDisks2's taken away by [command], the tool whose mount it is. */
	private suspend fun unmounted(volume: Volume, command: List<String>): DriveOutcome =
		withContext(Pool.machine.waiting) {
			run(command)?.let {
				DriveOutcome.Refused("${volume.label} could not be disconnected: $it")
			}
				?: DriveOutcome.Done()
		}

	/** One act on UDisks2's devices, as they were ([objects]) when it was let through. */
	private inner class Carrying(
		private val connection: Connection,
		private val objects: Map<ObjectPath, Interfaces>,
		private val volume: Volume,
	) {
		private suspend fun <A, R> ask(
			method: Method<A, R>,
			arguments: A,
			wait: Duration = PROMPT,
		): Reply<R> = connection.call(method, arguments, wait, Calling.INTERACTIVE)

		/** Why [failed] did, for the user; [at] is where the volume is mounted, where being busy is the reason. */
		private fun refusal(
			failed: Reply.Failed,
			doing: String,
			at: Path? = null,
		): DriveOutcome {
			val error = failed.error
			val name = (error as? DBusError.Remote)?.name?.value.orEmpty()
			val said =
				(error as? DBusError.Remote)?.detail?.substringAfter("$name: ") ?: error.message

			return when {
				name == "${UDisksApi.ERROR}.NotAuthorizedDismissed" -> DriveOutcome.Dismissed
				name.startsWith("${UDisksApi.ERROR}.NotAuthorized") ->
					DriveOutcome.Refused("You are not allowed to: $doing ${volume.label}")
				name == "${UDisksApi.ERROR}.DeviceBusy" || "busy" in said -> {
					val open = at?.let(users).orEmpty()

					DriveOutcome.Refused(
						"${volume.label} is in use" +
							(
								if (open.isEmpty())
									""
								else
									" by ${open.joinToString(", ")}"
							) +
							": close what has files open there, and try again",
					)
				}
				else -> DriveOutcome.Refused("Could not $doing ${volume.label}: $said")
			}
		}

		private fun blockOf(path: ObjectPath): Interfaces = objects[path].orEmpty()

		private fun under(path: ObjectPath): ObjectPath? =
			blockOf(path)[BLOCK]?.property<ObjectPath>("CryptoBackingDevice")?.takeIf {
				it.value !=
					"/"
			}
				?: blockOf(path)[PARTITION]?.property<ObjectPath>("Table")

		private tailrec fun whole(path: ObjectPath): ObjectPath =
			when (val below = under(path)) {
				null -> path
				else -> whole(below)
			}

		private fun mountPoints(path: ObjectPath): List<Path> =
			blockOf(path)[FILESYSTEM]
				?.property<List<ByteArray>>("MountPoints")
				.orEmpty()
				.map { Path.of(it.decodeToString().trimEnd('\u0000')) }

		/** Every block of the device [path] is on, what is mounted deepest first. */
		private fun family(path: ObjectPath): List<ObjectPath> {
			val whole = whole(path)

			return objects.keys
				.filter { BLOCK in objects.getValue(it) && whole(it) == whole }
				.sortedByDescending { other -> mountPoints(other).maxOfOrNull { it.nameCount } ?: -1 }
		}

		/** Everything on the device [path] is on let go of: unmounted, and what was unlocked locked again. */
		private suspend fun released(path: ObjectPath, doing: String): DriveOutcome? {
			for (block in family(path)) {
				for (at in mountPoints(block))
					(ask(UDisksApi.unmount(block), Options(), FLUSH) as? Reply.Failed)?.let {
						return refusal(it, doing, at)
					}

				val backing =
					blockOf(block)[BLOCK]?.property<ObjectPath>("CryptoBackingDevice")?.takeIf {
						it.value !=
							"/"
					}

				if (backing != null)
					(ask(UDisksApi.lock(backing), Options()) as? Reply.Failed)?.let {
						return refusal(it, doing)
					}
			}

			return null
		}

		private suspend fun mounted(path: ObjectPath): DriveOutcome =
			when (val reply = ask(UDisksApi.mount(path), Options())) {
				is Reply.Returned -> DriveOutcome.Done(Path.of(reply.value))
				is Reply.Failed -> refusal(reply, "mount")
			}

		suspend fun carry(act: DriveAct, path: ObjectPath): DriveOutcome =
			when (act) {
				is DriveAct.Mount -> mounted(path)
				is DriveAct.Unmount ->
					(ask(UDisksApi.unmount(path), Options(), FLUSH) as? Reply.Failed)
						?.let { refusal(it, "unmount", volume.at) }
						?: DriveOutcome.Done()
				is DriveAct.Remove -> removed(path)
				is DriveAct.Unlock ->
					when (val reply = ask(UDisksApi.unlock(path), Unlocking(act.passphrase))) {
						is Reply.Returned -> mounted(reply.value)
						is Reply.Failed -> refusal(reply, "unlock")
					}
				is DriveAct.Lock ->
					under(path)
						?.let {
							(ask(UDisksApi.lock(it), Options()) as? Reply.Failed)?.let { no ->
								refusal(no, "lock")
							}
						}
						?: DriveOutcome.Done()
				is DriveAct.TakeOwnership ->
					keepingMode(volume.at) { ask(UDisksApi.takeOwnership(path), Options()) }
						.let { it as? Reply.Failed }
						?.let { refusal(it, "take ownership of") }
						?: DriveOutcome.Done()
				is DriveAct.Rename -> renamed(act, path)
				is DriveAct.Format -> formatted(act, path)
			}

		private suspend fun removed(path: ObjectPath): DriveOutcome {
			val doing = volume.removal?.label?.lowercase() ?: "unmount"

			released(path, doing)?.let { return it }

			val drive =
				blockOf(whole(path))[BLOCK]?.property<ObjectPath>("Drive")?.takeIf { it.value != "/" }
					?: return DriveOutcome.Done()

			val leaving =
				when (volume.removal) {
					Removal.PowerOff -> ask(UDisksApi.powerOff(drive), Options(), FLUSH)
					Removal.Eject -> ask(UDisksApi.eject(drive), Options(), FLUSH)
					Removal.Unmount, Removal.Disconnect, null -> return DriveOutcome.Done()
				}

			return (leaving as? Reply.Failed)?.let { refusal(it, doing) } ?: DriveOutcome.Done()
		}

		/**
		 * The label set with the volume unmounted, and mounted again where it was: a mounted FAT's label cannot be
		 * set at all, and a volume is mounted at a folder named for its label, which a new label is to change.
		 */
		private suspend fun renamed(act: DriveAct.Rename, path: ObjectPath): DriveOutcome {
			val was = volume.at

			if (was != null)
				(ask(UDisksApi.unmount(path), Options(), FLUSH) as? Reply.Failed)?.let {
					return refusal(it, "rename", was)
				}

			val set = ask(UDisksApi.setLabel(path), Labelling(act.label), FLUSH)
			val back =
				if (was != null)
					mounted(path)
				else
					DriveOutcome.Done()

			return (set as? Reply.Failed)?.let { refusal(it, "rename") } ?: back.orNotMounted()
		}

		/** [this], what mounting it afterwards came to, as the outcome of what was done before: done, [but] that. */
		private fun DriveOutcome.orNotMounted(): DriveOutcome =
			when (this) {
				is DriveOutcome.Refused -> DriveOutcome.Done(but = why)
				else -> this
			}

		/**
		 * The device laid out afresh and one file system made over all of it: everything on it let go of, a new
		 * partition table written (which is what erases what was there), one partition made and formatted, and that
		 * mounted. Each step is UDisks2's own, so what wipes the old signatures and tells the kernel is its code.
		 */
		private suspend fun formatted(act: DriveAct.Format, path: ObjectPath): DriveOutcome {
			val whole = whole(path)
			val plan = act.plan

			released(path, "format")?.let { return it }

			val erase =
				if (plan.full)
					mapOf("erase" to AnyVariant.of("zero"))
				else
					emptyMap()
			val table = if (plan.scheme == Scheme.Gpt) "gpt" else "dos"

			(ask(UDisksApi.format(whole), Formatting(table, erase), ERASE) as? Reply.Failed)?.let {
				return refusal(it, "format")
			}

			val options =
				mapOf(
					"label" to AnyVariant.of(plan.label),
					"update-partition-type" to AnyVariant.of(true),
				) +
					if (plan.fileSystem ==
						FileSystem.Ext4
					)
						mapOf("take-ownership" to AnyVariant.of(true))
					else
						emptyMap()

			val making = Partitioning(0uL, 0uL, "", "", emptyMap(), plan.fileSystem.type, options)

			// The table's interface appears a moment after the table does, once udev has looked at the device.
			tailrec suspend fun made(tries: Int): Reply<ObjectPath> {
				val reply = ask(UDisksApi.partition(whole), making, ERASE)
				val early =
					(reply as? Reply.Failed)?.error.let {
						it is DBusError.Remote &&
							it.name.value.endsWith(".UnknownMethod")
					}

				return if (!early || tries == 0) {
					reply
				} else {
					delay(SETTLES)
					made(tries - 1)
				}
			}

			return when (val part = made(20)) {
				is Reply.Failed -> refusal(part, "format")
				is Reply.Returned ->
					mounted(part.value).orNotMounted()
			}
		}
	}

	companion object {
		/** How long a call the user may be asked to authorise waits: as long as a person at a password prompt takes. */
		private val PROMPT = 5.minutes

		/** How long what waits on writes reaching a slow stick is given. */
		private val FLUSH = 2.hours

		/** How long making a file system, or zeroing a device first, is given. */
		private val ERASE = 48.hours

		private val SETTLES = 250.milliseconds
		private val MOUNTS = 1.seconds
		private val RETRY = 5.seconds

		private val Int.milliseconds: Duration get() =
			with(Duration.Companion) {
				this@milliseconds.milliseconds
			}

		/**
		 * Linux's volumes, kept up to date for as long as the process runs: read at once, and again a moment after
		 * each change, on a scope of their own.
		 */
		fun volumes(viewer: Viewer): Volumes {
			val backend = UDisks(viewer)
			val gated = GatedVolumes(backend)
			val scope = CoroutineScope(SupervisorJob() + Pool.machine.waiting)

			scope.launch {
				backend.changes().collect {
					// What changes together is read once: a stick's partitions arrive one after another.
					delay(SETTLES)
					gated.refresh()
				}
			}

			return gated
		}
	}
}

/** The block devices something is built on, as sysfs lists who holds each. */
private fun builtOn(): Set<String> =
	try {
		Path.of("/sys/class/block").listDirectoryEntries().mapNotNullTo(HashSet()) { device ->
			device.fileName.toString().takeIf {
				try {
					device.resolve("holders").listDirectoryEntries().isNotEmpty()
				} catch (gone: java.io.IOException) {
					false
				}
			}
		}
	} catch (none: java.io.IOException) {
		emptySet()
	}

/** What `/etc/fstab` and libmount's own table say of how mounts are shown. */
private fun systemTables(): List<Tabled> =
	listOf(
		Path.of("/etc/fstab") to ::fstab,
		Path.of("/run/mount/utab") to ::utab,
	).flatMap { (file, read) ->
		try {
			if (file.exists())
				read(file.readLines())
			else
				emptyList()
		} catch (unreadable: java.io.IOException) {
			emptyList()
		}
	}

/** The folders in [gvfs], GVfs's one mount: read on a thread that is given up on, since a FUSE mount may not answer. */
private fun children(gvfs: Path): List<Path> =
	try {
		CompletableFuture
			.supplyAsync {
				gvfs.listDirectoryEntries().filter { it.isDirectory() }.sortedBy { it.name }
			}.get(1, TimeUnit.SECONDS)
	} catch (unanswered: TimeoutException) {
		emptyList()
	} catch (unreadable: ExecutionException) {
		emptyList()
	}

/** The file systems that keep whose each file is, of those UDisks2 changes the owner of. */
private val OWNED = setOf("ext2", "ext3", "ext4", "xfs", "btrfs", "f2fs")

/**
 * [taking] the ownership of the folder [at], which is then as open to others as it was: UDisks2 closes what it gives to
 * all but its new owner (0700), which is more than was asked. Its owner can write in it, whatever it was.
 */
internal suspend fun <T> keepingMode(at: Path?, taking: suspend () -> T): T {
	val before = attempted { at?.let { Files.getAttribute(it, "unix:mode") as Int } }.or { null }
	val taken = taking()

	// Refused, the folder is still another's, and its mode not this user's to set: there is nothing to put back.
	if (at != null && before != null)
		attempted { Files.setAttribute(at, "unix:mode", (before and MODE_BITS) or OWNERS_ALL) }.or { }

	return taken
}

private const val MODE_BITS = 0xFFF

/** rwx, for the owner. */
private const val OWNERS_ALL = 0x1C0

private fun barredFrom(at: Path): Boolean =
	try {
		!Files.isWritable(at) && !Files.getFileStore(at).isReadOnly
	} catch (unreadable: java.io.IOException) {
		false
	}

/** The programs with a file open, or working, under [at]: those of them this user may look at. */
private fun usersOf(at: Path): List<String> =
	try {
		Path
			.of(
				"/proc",
			).listDirectoryEntries()
			.filter { it.name.all(Char::isDigit) }
			.mapNotNull { process ->
				val held =
					attempted {
						(listOf(process.resolve("cwd")) + process.resolve("fd").listDirectoryEntries())
							.any { Files.readSymbolicLink(it).startsWith(at) }
					}.or { false }

				if (held)
					try {
						process.resolve("comm").readLines().firstOrNull()
					} catch (gone: java.io.IOException) {
						null
					}
				else
					null
			}.distinct()
			.take(5)
	} catch (unreadable: java.io.IOException) {
		emptyList()
	}

/** [command] run to its end: null where it succeeded, else what it said, or why it could not be run. */
private fun ran(command: List<String>): String? =
	try {
		val process = ProcessBuilder(command).redirectErrorStream(true).start()
		val said = process.inputReader().readText().trim()

		when {
			!process.waitFor(60, TimeUnit.SECONDS) ->
				"${command.first()} did not finish".also {
					process.destroyForcibly()
				}
			process.exitValue() == 0 -> null
			else -> said.ifEmpty { "${command.first()} failed" }
		}
	} catch (missing: java.io.IOException) {
		"${command.first()} is not installed"
	}
