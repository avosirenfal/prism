package prism.desktop

import java.nio.file.Path
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import prime.concurrent.Guarded

/*
 * The volumes a person plugs in, connects to and takes away: a USB stick, a card, a share on another machine. What is
 * here is what every platform has in common, and nothing of how any one of them does it: what a volume is and the
 * state it is in ([Volume]), what can be asked of it as it is ([Offer], [DriveAct]), and the one place that decides
 * whether what is asked may be done now ([GatedVolumes]). A platform supplies what it finds and how each act is
 * carried out ([VolumeBackend]): UDisks2 on Linux; DiskArbitration on macOS and the volume manager on Windows, when
 * they are written.
 *
 * Two things can be wrong with an act and neither is left to luck. It may not fit the state the volume is in (mounting
 * what is mounted): what a volume offers is worked out from its state, and an act it does not offer is refused. And it
 * may collide with something else under way: every window of every prism shares one [GatedVolumes], which lets one
 * thing at a time be done to a device, lets nothing be taken away while prism is writing to it or reading from it,
 * and lets nothing start writing to what is being taken away.
 */

/** What a volume is known by, for as long as it is there. */
@JvmInline
value class VolumeKey(
	val value: String,
)

/**
 * How a volume leaves, which is what the user is offered by name: a stick is powered down and may then be pulled out;
 * a disc or a card leaves its reader; what has nothing to power down or eject is only unmounted; a share is
 * disconnected.
 */
enum class Removal(
	val label: String,
	val doing: String,
) {
	PowerOff("Safely remove", "Removing"),
	Eject("Eject", "Ejecting"),
	Unmount("Unmount", "Unmounting"),
	Disconnect("Disconnect", "Disconnecting"),
}

/**
 * The device volumes are on: what one thing at a time is done to. [erasable] says prism will format it and rename
 * what is on it: a device plugged in by USB that the system does not run from, and nothing else.
 */
data class Device(
	val key: String,
	val name: String,
	val size: Long,
	val bus: Bus,
	val removal: Removal,
	val erasable: Boolean,
	/** The system's own name for it (`sdb`, `disk4`): what [Drive.name] is, of the same drive among the storage. */
	val node: String? = null,
)

/** A file system prism formats a device with: its [type] as the tools that make one call it. */
enum class FileSystem(
	val label: String,
	val type: String,
	/** The most a label holds, in [bytes] where the file system counts those, else in UTF-16 units. */
	private val most: Int,
	private val bytes: Boolean,
	private val banned: String,
	/** The largest file it holds; null where no file a person has is too large. */
	val largest: Long?,
	val note: String,
) {
	Fat32(
		"FAT32",
		"vfat",
		11,
		true,
		"*?.,;:/\\|+=<>[]\"",
		4L * 1024 * 1024 * 1024 - 1,
		"Read by everything; no file over 4 GB",
	),
	ExFat(
		"exFAT",
		"exfat",
		11,
		false,
		"/\\:*?\"<>|",
		null,
		"Read by Windows, macOS and Linux; large files",
	),
	Ntfs(
		"NTFS",
		"ntfs",
		32,
		false,
		"/\\:*?\"<>|",
		null,
		"Windows' own; macOS only reads it",
	),
	Ext4("ext4", "ext4", 16, true, "/", null, "Linux's own; keeps owners and permissions"),
	;

	/** Why [label] cannot be this file system's label; null where it can. An empty label is none, which every one takes. */
	fun refusal(label: String): String? {
		val length =
			if (bytes)
				label.encodeToByteArray().size
			else
				label.length
		val bad = label.firstOrNull { it in banned || it.isISOControl() }

		return when {
			length > most ->
				"${this.label} labels hold $most ${if (bytes) "bytes" else "characters"}; this is $length"
			bad != null -> "${this.label} labels cannot hold “$bad”"
			this == Fat32 &&
				label.any {
					it.code > 127
				}
			-> "FAT32 labels hold plain letters and digits only"
			label != label.trim() -> "A label cannot start or end with a space"
			else -> null
		}
	}

	companion object {
		/** The file system whose type is [type], as a mounted volume or a tool names it. */
		fun of(type: String?): FileSystem? =
			when (type) {
				"vfat", "msdos", "fat", "fat32" -> Fat32
				"exfat" -> ExFat
				"ntfs", "ntfs3", "fuseblk", "ntfs-3g" -> Ntfs
				"ext4" -> Ext4
				else -> null
			}
	}
}

/** How a device's partitions are laid out when it is formatted whole. */
enum class Scheme(
	val label: String,
	val note: String,
) {
	Mbr("MBR", "Read by every machine and every camera"),
	Gpt("GPT", "For devices over 2 TB"),
}

/** A device formatted: laid out as [scheme], with one [fileSystem] over all of it, called [label]; [full] zeroes it first. */
data class FormatPlan(
	val scheme: Scheme,
	val fileSystem: FileSystem,
	val label: String,
	val full: Boolean = false,
)

/** Whether this machine can make [fileSystem]; and where it cannot, [missing] says what it would need. */
data class FormatChoice(
	val fileSystem: FileSystem,
	val missing: String? = null,
)

/** What can be asked of a volume. */
enum class Offer { Mount, Unmount, Remove, Unlock, Lock, TakeOwnership, Rename, Format }

/** Something asked of the volume [volume]. */
sealed interface DriveAct {
	val volume: VolumeKey
	val offer: Offer

	data class Mount(
		override val volume: VolumeKey,
	) : DriveAct {
		override val offer get() = Offer.Mount
	}

	/** This volume alone unmounted: the device stays, and its other volumes stay as they are. */
	data class Unmount(
		override val volume: VolumeKey,
	) : DriveAct {
		override val offer get() = Offer.Unmount
	}

	/** The volume taken away as its [Removal] says: with a device, every volume on it, and then the device. */
	data class Remove(
		override val volume: VolumeKey,
	) : DriveAct {
		override val offer get() = Offer.Remove
	}

	data class Unlock(
		override val volume: VolumeKey,
		val passphrase: String,
	) : DriveAct {
		override val offer get() = Offer.Unlock

		// Never printed: what is logged of an act is not to hold what opens the volume.
		override fun toString(): String = "Unlock($volume)"
	}

	data class Lock(
		override val volume: VolumeKey,
	) : DriveAct {
		override val offer get() = Offer.Lock
	}

	/** The top folder of the volume made this user's, kept on the volume; what is in it stays whose it was. */
	data class TakeOwnership(
		override val volume: VolumeKey,
	) : DriveAct {
		override val offer get() = Offer.TakeOwnership
	}

	data class Rename(
		override val volume: VolumeKey,
		val label: String,
	) : DriveAct {
		override val offer get() = Offer.Rename
	}

	/** The whole device [volume] is on formatted, whatever was on it gone. */
	data class Format(
		override val volume: VolumeKey,
		val plan: FormatPlan,
	) : DriveAct {
		override val offer get() = Offer.Format
	}
}

/** What is being done to a volume now: [progress] from 0 to 1 where whoever does it says how far along it is. */
data class Doing(
	val offer: Offer,
	val progress: Float? = null,
)

/**
 * A volume: something a file system is on, or could be. [managed] says the platform's volume service answers for it,
 * so things can be asked of it; [shown] that it belongs among the file systems the sidebar lists.
 */
data class Volume(
	val key: VolumeKey,
	val label: String,
	val kind: Kind,
	val state: State,
	val removal: Removal?,
	val device: Device? = null,
	val fileSystem: String? = null,
	val size: Long? = null,
	/** It is what was inside an encrypted volume, unlocked: it can be locked again. */
	val unlocked: Boolean = false,
	val shown: Boolean = true,
	val managed: Boolean = true,
	val doing: Doing? = null,
	/** What prism is doing with it: it is not taken away meanwhile, and asked to leave it waits for these. */
	val held: PersistentList<Working> = persistentListOf(),
	/**
	 * What it is known by whenever it is there, plugged in again or after a restart: its file system's own id where
	 * it has one, and its [key] where nothing better is known. What is kept of a volume is kept by this.
	 */
	val id: String = key.value,
) {
	enum class Kind { System, Internal, Removable, Network }

	/** Whether this user can write in the top folder of a mounted volume, and where not, why. */
	enum class Writing {
		Allowed,

		/** Nobody can: the device, or how it is mounted, is read-only. */
		ReadOnly,

		/**
		 * The file system keeps owners, and the folder is someone else's: root's, where a tool run as root made the
		 * file system. Owning it is what would let this user write.
		 */
		Anothers,
	}

	sealed interface State {
		data class Mounted(
			val at: Path,
			val writing: Writing = Writing.Allowed,
		) : State

		data object Unmounted : State

		/** Encrypted, and not unlocked: nothing of it can be read. */
		data object Locked : State

		/** Nothing is on it: it can only be formatted. */
		data object Blank : State

		/**
		 * A device that [holds] only what prism does not mount (a ZFS pool's member, swap, partitions nothing is
		 * recognised on): there is nowhere of it to go, so the sidebar does not list it, and it can be taken away
		 * or formatted from where the machine's storage is shown.
		 */
		data class Foreign(
			val holds: String,
		) : State
	}

	/** Where it is mounted; null where it is not. */
	val at: Path? get() = (state as? State.Mounted)?.at

	/** What nothing else is done to while something is: the device it is on, or itself where it is on none. */
	val claim: String get() = device?.key ?: key.value

	/**
	 * What can be asked of it in the state it is in. Taking it away is offered of what can leave; unmounting it alone
	 * only where that is something else (a stick's one volume unmounted, the stick left in). Formatting and renaming
	 * are offered of an [Device.erasable] device's volumes and of no other, and formatting of none that is mounted.
	 * Taking ownership is offered of what is plugged in, where its top folder is another's ([Writing.Anothers]): what
	 * stays in the machine may be another person's on purpose.
	 */
	val offers: Set<Offer>
		get() =
			if (!managed)
				emptySet()
			else
				buildSet {
					val leaves = removal == Removal.PowerOff || removal == Removal.Eject

					when (state) {
						is State.Mounted -> {
							if (removal != null)
								add(Offer.Remove)

							if (leaves)
								add(Offer.Unmount)

							if (state.writing == Writing.Anothers && kind == Kind.Removable && removal != null)
								add(Offer.TakeOwnership)
						}
						State.Unmounted -> {
							add(Offer.Mount)

							if (unlocked)
								add(Offer.Lock)
						}
						State.Locked -> add(Offer.Unlock)
						State.Blank, is State.Foreign -> Unit
					}

					if (leaves && state !is State.Mounted)
						add(Offer.Remove)

					if (device?.erasable == true) {
						// Not of what is mounted: what is open is not erased from under whoever has it open, and
						// the way to it is to unmount it first, which is asked for in so many words.
						if (state !is State.Mounted)
							add(Offer.Format)

						val written =
							(state is State.Mounted && state.writing != Writing.ReadOnly) ||
								state == State.Unmounted

						if (written && FileSystem.of(fileSystem) != null)
							add(Offer.Rename)
					}
				}

	/** Why nothing can be asked of it just now, though its state offers something; null where something can. */
	val blocked: String?
		get() =
			doing?.let { "$label is being ${said(it.offer)}" }

	/** [offer] as what is being done to this volume: "ejected", "safely removed", "formatted". */
	fun said(offer: Offer): String =
		when (offer) {
			Offer.Mount -> "mounted"
			Offer.Unmount -> "unmounted"
			Offer.Remove ->
				when (removal) {
					Removal.PowerOff -> "safely removed"
					Removal.Eject -> "ejected"
					Removal.Disconnect -> "disconnected"
					Removal.Unmount, null -> "unmounted"
				}
			Offer.Unlock -> "unlocked"
			Offer.Lock -> "locked"
			Offer.TakeOwnership -> "given to you"
			Offer.Rename -> "renamed"
			Offer.Format -> "formatted"
		}

	/** What the entry that asks [offer] of this volume is called. */
	fun labelOf(offer: Offer): String =
		when (offer) {
			Offer.Mount -> "Mount"
			Offer.Unmount -> "Unmount"
			Offer.Remove -> removal?.label ?: "Unmount"
			Offer.Unlock -> "Unlock…"
			Offer.Lock -> "Lock"
			Offer.TakeOwnership -> "Take ownership"
			Offer.Rename -> "Rename…"
			Offer.Format -> "Format…"
		}
}

/** Whether the platform's volume service is there to ask things of. */
sealed interface Managing {
	data object Managed : Managing

	/** It is not, and [why]: volumes are still listed, as what is mounted, and nothing can be asked of them. */
	data class Unmanaged(
		val why: String,
	) : Managing
}

/** The volumes there are, and what can be done about them. */
data class Drives(
	val volumes: PersistentList<Volume> = persistentListOf(),
	val managing: Managing =
		Managing.Unmanaged(
			"This desktop has no volume service prism knows",
		),
	val formats: PersistentList<FormatChoice> = persistentListOf(),
) {
	fun volume(key: VolumeKey): Volume? = volumes.firstOrNull { it.key == key }

	/**
	 * The volume that stands for the whole device the system calls [node], where none of what is on it is a volume
	 * of its own: what is asked of a device with nothing on it, or nothing prism mounts.
	 */
	fun whole(node: String): Volume? =
		volumes.firstOrNull {
			it.device?.node == node &&
				(it.state == Volume.State.Blank || it.state is Volume.State.Foreign)
		}

	/** The volume [path] is on: the one mounted deepest above it. */
	fun holding(path: Path): Volume? =
		volumes
			.filter { volume ->
				volume.at?.let(path.toAbsolutePath().normalize()::startsWith) ==
					true
			}.maxByOrNull { it.at!!.nameCount }

	/** What the sidebar lists: what is [Volume.shown], the system's first, then by name. */
	val shown: List<Volume>
		get() =
			volumes
				.filter { it.shown }
				.sortedWith(compareBy({ it.kind != Volume.Kind.System }, { it.label.lowercase() }))
}

/** How an act ended. */
sealed interface DriveOutcome {
	/**
	 * Done; [at] is where the volume is now mounted, where the act mounts it. [but] is what did not follow, where
	 * the act itself was done and what comes after it was not: a device formatted that then would not mount is
	 * formatted, and saying it failed would have it formatted again.
	 */
	data class Done(
		val at: Path? = null,
		val but: String? = null,
	) : DriveOutcome

	/** Not done, and [why], in words for the user. Nothing was changed, or what was is said. */
	data class Refused(
		val why: String,
	) : DriveOutcome

	/** The user was asked to authorise it and declined, or took back what they asked: there is nothing to tell them. */
	data object Dismissed : DriveOutcome

	/**
	 * Not done, and nothing changed: prism is at work on the volume ([doing], each in its own words), and what was
	 * asked would take it from under that. Asked again, it can wait for the work or be done regardless ([Pressing]).
	 */
	data class Busy(
		val doing: PersistentList<Working>,
	) : DriveOutcome
}

/**
 * Work of prism's on a volume: [what] it is, as a name that reads before "is in progress" ("Copy"), and how many
 * entries are [left] to it, where it counts them and as it last said.
 */
data class Working(
	val what: String,
	val left: Int? = null,
) {
	/** As said in the middle of a sentence. */
	val within: String get() = what.replaceFirstChar(Char::lowercase)
}

/**
 * How hard a volume is asked to leave (unmounted, or taken away) while prism is at work on it; of anything else
 * asked of a volume, and of one nothing is at work on, it says nothing.
 */
enum class Pressing {
	/** Not at all: the answer is what is under way ([DriveOutcome.Busy]), and the volume is as it was. */
	Ask,

	/** Once the work is done: nothing new is begun on the volume meanwhile, and it leaves when the last of it ends. */
	Wait,

	/** As soon as the work, told to stop, has: what cannot be stopped is waited for all the same. */
	Force,
}

/** A hold on the volumes prism is at work on: nothing is taken away until it is closed. */
sealed interface Holding : AutoCloseable {
	class Held internal constructor(
		private val telling: (Int) -> Unit = {},
		private val release: () -> Unit,
	) : Holding {
		/** [left] entries are still to be done: said to whoever waits for the volume. */
		fun tell(left: Int) = telling(left)

		override fun close() = release()
	}

	/** No hold was given, and [why]: a volume is being taken away, and nothing new is started on it. */
	data class Refused(
		val why: String,
	) : Holding {
		override fun close() = Unit
	}
}

/** The volumes of this machine, as they change, and the one way anything is asked of them. */
interface Volumes {
	val drives: StateFlow<Drives>

	/**
	 * [act] carried out, where the volume's state and what else is under way allow it. A volume prism is at work on
	 * leaves as [pressing] says: not at all, once the work is done, or once it has stopped for being told to.
	 */
	suspend fun perform(act: DriveAct, pressing: Pressing = Pressing.Ask): DriveOutcome

	/** What waits for [volume] to be free ([Pressing.Wait]) waits no longer, and is answered as taken back. */
	fun stay(volume: VolumeKey)

	/**
	 * A hold on every volume one of [paths] is on, for work called [what] (as [Working.what]), which [stop] asks to
	 * end early where it can be. Refused where one of them is being taken away or formatted, or is waiting to be.
	 * Everything prism writes is done under one, whatever began it, so that what leaves never leaves from under it:
	 * this is the one way work is known to be on a volume.
	 */
	fun hold(paths: Collection<Path>, what: String, stop: () -> Unit = {}): Holding

	/** Whether [path] is on a volume that may be pulled out: what is written there is flushed as it goes. */
	fun removable(path: Path): Boolean =
		drives.value.holding(path)?.kind == Volume.Kind.Removable

	companion object {
		/** No volumes known, and nothing to ask. */
		val NONE: Volumes =
			object : Volumes {
				override val drives = MutableStateFlow(Drives()).asStateFlow()

				override suspend fun perform(act: DriveAct, pressing: Pressing) =
					DriveOutcome.Refused(Drives().unmanagedWhy)

				override fun stay(volume: VolumeKey) = Unit

				override fun hold(paths: Collection<Path>, what: String, stop: () -> Unit): Holding =
					Holding.Held {}
			}
	}
}

private val Drives.unmanagedWhy: String
	get() = (managing as? Managing.Unmanaged)?.why ?: "Nothing can be asked of this volume"

/** What a platform supplies: what it finds, and how an act that may be done is carried out. */
interface VolumeBackend {
	/** What is there now, read whole: no [Volume.doing] and no [Volume.held], which are [GatedVolumes]'s to say. */
	suspend fun read(): Drives

	/** [act] on [volume], which offers it, carried out; [found] is what was read last. */
	suspend fun carry(act: DriveAct, volume: Volume, found: Drives): DriveOutcome
}

/**
 * What is under way: one act for each device ([Volume.claim]), what prism holds each for, and which are waiting to
 * leave once nothing holds them ([leaving]). Immutable, and changed only by the functions here, each of which says no
 * where saying yes would let two things collide.
 */
internal data class Gate(
	val doing: PersistentMap<String, Offer> = persistentMapOf(),
	val holds: PersistentMap<String, PersistentList<Hold>> = persistentMapOf(),
	val leaving: PersistentSet<String> = persistentSetOf(),
	/** How many entries are left to each hold that has said. */
	val left: PersistentMap<Hold, Int> = persistentMapOf(),
) {
	/** One piece of work, known by being this object: [what] it is called, and what asks it to [stop]. */
	internal class Hold(
		val what: String,
		val stop: () -> Unit = {},
	)

	/** What is said of [hold]. */
	private fun working(hold: Hold) = Working(hold.what, left[hold])

	/** These, [hold] having [count] entries left to do. */
	fun told(hold: Hold, count: Int): Gate =
		if (holds.values.any { hold in it })
			copy(left = left.putting(hold, count))
		else
			this

	/** What asking a volume to leave comes to, before it is let through. */
	sealed interface Left {
		/** Nothing to wait for, or nothing that waits: [admit] decides. */
		data object Free : Left

		/** Prism is at work on it, and was not asked to wait. */
		data class Busy(
			val doing: PersistentList<Working>,
		) : Left

		/**
		 * It waits, as [gate] has it, on [claim], until nothing holds that; [already] where something waited for it
		 * before this did. [stops] ask what holds it to end early.
		 */
		data class Waits(
			val gate: Gate,
			val claim: String,
			val already: Boolean,
			val stops: List<() -> Unit>,
		) : Left
	}

	/** Whether nothing holds [claim]. */
	fun free(claim: String): Boolean = holds[claim].isNullOrEmpty()

	/**
	 * What [act] is to wait for, asked as [pressing] says: nothing, where it takes no volume away or the volume is
	 * held by nothing; what is under way, where the user is to be asked first; else the wait itself.
	 */
	fun left(act: DriveAct, found: Drives, pressing: Pressing): Left {
		val volume = found.volume(act.volume)?.takeIf { it.managed && act.offer in it.offers }
		val held = volume?.let { holds[it.claim] }.orEmpty()

		return when {
			volume == null || act.offer !in LEAVING || held.isEmpty() ||
				doing[volume.claim] != null -> Left.Free
			pressing == Pressing.Ask -> Left.Busy(held.map(::working).toPersistentList())
			else ->
				Left.Waits(
					copy(leaving = leaving.adding(volume.claim)),
					volume.claim,
					volume.claim in leaving,
					held.map { it.stop },
				)
		}
	}

	/** These, with nothing waiting for [claim] to be free. */
	fun stayed(claim: String): Gate = copy(leaving = leaving.removing(claim))

	sealed interface Admitted {
		data class Yes(
			val gate: Gate,
			val volume: Volume,
		) : Admitted

		data class No(
			val why: String,
		) : Admitted
	}

	/** [act] let through, or why not: asked of [found] as it is this moment, with what else is under way. */
	fun admit(act: DriveAct, found: Drives): Admitted {
		val volume = found.volume(act.volume) ?: return Admitted.No("It is no longer there")
		val under = doing[volume.claim]
		val held = holds[volume.claim].orEmpty()

		return when {
			!volume.managed -> Admitted.No(found.unmanagedWhy)
			under != null -> Admitted.No("${volume.label} is already being ${volume.said(under)}")
			act is DriveAct.Mount && volume.state is Volume.State.Foreign ->
				Admitted.No(
					"${volume.label} holds nothing prism can mount (${volume.state.holds}). " +
						"It can be taken away or formatted from its menu",
				)
			act is DriveAct.Format && volume.state is Volume.State.Mounted &&
				volume.device?.erasable == true ->
				Admitted.No("${volume.label} is mounted: unmount it before formatting it")
			act.offer !in volume.offers ->
				Admitted.No("${volume.label} cannot be ${volume.said(act.offer)} as it is now")
			act.offer in EXCLUSIVE && held.isNotEmpty() ->
				Admitted.No(
					"${volume.label} cannot be ${volume.said(act.offer)} yet: " +
						"${working(held.first()).within} is in progress there",
				)
			act is DriveAct.Rename && volume.renames(act.label) != null ->
				Admitted.No(volume.renames(act.label)!!)
			act is DriveAct.Format && act.plan.fileSystem.refusal(act.plan.label) != null ->
				Admitted.No(act.plan.fileSystem.refusal(act.plan.label)!!)
			act is DriveAct.Format &&
				found.formats.none { it.fileSystem == act.plan.fileSystem && it.missing == null } ->
				Admitted.No("This machine cannot make ${act.plan.fileSystem.label} file systems")
			else -> Admitted.Yes(copy(doing = doing.putting(volume.claim, act.offer)), volume)
		}
	}

	fun finished(claim: String): Gate = copy(doing = doing.removing(claim))

	/** [hold] taken on each of [claims]; null where one is being taken away, or waits to be. */
	fun held(claims: Set<String>, hold: Hold): Gate? =
		if (claims.any { doing[it] in EXCLUSIVE || it in leaving })
			null
		else
			copy(
				holds =
					claims.fold(
						holds,
					) { all, claim ->
						all.putting(
							claim,
							all[claim].orEmpty().toPersistentList().adding(hold),
						)
					},
			)

	fun released(hold: Hold): Gate =
		copy(
			holds =
				holds.entries.fold(persistentMapOf()) { all, (claim, held) ->
					held
						.filter {
							it !== hold
						}.takeIf { it.isNotEmpty() }
						?.let { all.putting(claim, it.toPersistentList()) }
						?: all
				},
			left = left.removing(hold),
		)

	/** [found] with what is under way said of each volume. */
	fun over(found: Drives): Drives =
		found.copy(
			volumes =
				found.volumes
					.map { volume ->
						volume.copy(
							// What the platform says of how far along it is, kept: the gate knows only that it is.
							doing = doing[volume.claim]?.let { Doing(it, volume.doing?.progress) },
							held =
								holds[volume.claim]
									.orEmpty()
									.map(::working)
									.toPersistentList(),
						)
					}.toPersistentList(),
		)

	private companion object {
		/** What cannot be done to a device prism is at work on, and what nothing new is started on a device during. */
		val EXCLUSIVE =
			setOf(Offer.Unmount, Offer.Remove, Offer.Lock, Offer.Rename, Offer.Format)

		/** What takes a volume away: what can wait for prism's work on it, or be done from under it. */
		val LEAVING = setOf(Offer.Unmount, Offer.Remove)
	}
}

/** Why this volume cannot be called [label]; null where it can. */
fun Volume.renames(label: String): String? =
	when {
		label == this.label -> "It is already called that"
		else -> FileSystem.of(fileSystem)?.refusal(label)
	}

/**
 * [backend]'s volumes behind the one gate: every act and every hold goes through [gate], under its lock, so whether an
 * act may start is decided against what is true at that moment and never against what a window last drew.
 */
class GatedVolumes(
	private val backend: VolumeBackend,
) : Volumes {
	private class Held(
		var gate: Gate = Gate(),
		var found: Drives = Drives(),
	)

	private val held = Guarded(Held())
	private val shown = MutableStateFlow(Drives())

	override val drives: StateFlow<Drives> = shown.asStateFlow()

	/** The gate as it last changed: what a volume waiting to leave watches for its holds to end. */
	private val gates = MutableStateFlow(Gate())

	private fun publish() {
		val (gate, over) = held.guarded { gate to gate.over(found) }

		gates.value = gate
		shown.value = over
	}

	/** What is there read again, and told to whoever watches. */
	suspend fun refresh() {
		val read = backend.read()

		held.guarded { found = read }
		publish()
	}

	override suspend fun perform(act: DriveAct, pressing: Pressing): DriveOutcome {
		val waits =
			when (
				val left =
					held.guarded {
						gate.left(act, found, pressing).also {
							if (it is Gate.Left.Waits)
								gate = it.gate
						}
					}
			) {
				Gate.Left.Free -> null
				is Gate.Left.Busy -> return DriveOutcome.Busy(left.doing)
				is Gate.Left.Waits -> left
			}?.let { waiting ->
				publish()

				// Told to go now, what holds it is told to stop; and where something waits for it already, that is
				// what takes it away when it has, with nothing more to do or say here.
				if (pressing == Pressing.Force) {
					waiting.stops.forEach { it() }

					if (waiting.already)
						return DriveOutcome.Dismissed
				}

				waiting.claim
			}

		if (waits != null) {
			// Until nothing holds it, or it is told to stay; cancelled, it stays, and work is begun on it again.
			val stayed =
				try {
					gates.first { it.free(waits) || waits !in it.leaving }.let { waits !in it.leaving }
				} catch (stopped: CancellationException) {
					stay(act.volume)
					throw stopped
				}

			if (stayed)
				return DriveOutcome.Dismissed
		}

		val (volume, found) =
			held.guarded {
				// What waited waits no longer, in the moment it is let through: nothing is begun on it in between.
				waits?.let { gate = gate.stayed(it) }

				when (val admitted = gate.admit(act, found)) {
					is Gate.Admitted.No -> return DriveOutcome.Refused(admitted.why)
					is Gate.Admitted.Yes -> {
						gate = admitted.gate
						admitted.volume to found
					}
				}
			}

		publish()

		// Begun, it is finished whoever stops waiting for it: a stick half taken away is no state to leave.
		return withContext(NonCancellable) {
			try {
				backend.carry(act, volume, found)
			} finally {
				held.guarded { gate = gate.finished(volume.claim) }
				refresh()
			}
		}
	}

	override fun stay(volume: VolumeKey) {
		held.guarded { found.volume(volume)?.let { gate = gate.stayed(it.claim) } }
		publish()
	}

	override fun hold(paths: Collection<Path>, what: String, stop: () -> Unit): Holding {
		val hold = Gate.Hold(what, stop)

		val refused =
			held.guarded {
				val volumes = paths.mapNotNull(found::holding).distinctBy { it.claim }
				val next = gate.held(volumes.map { it.claim }.toSet(), hold)

				if (next == null)
					volumes.firstOrNull { gate.doing[it.claim] != null }?.let {
						"${it.label} is being ${it.said(gate.doing.getValue(it.claim))}"
					}
						?: volumes.firstOrNull { it.claim in gate.leaving }?.let {
							"${it.label} is about to be taken away"
						}
						?: "A volume is being taken away"
				else
					null.also { gate = next }
			}

		publish()

		return refused?.let(Holding::Refused) ?: Holding.Held(
			telling = { left ->
				// Said only where it is news: work says how far it is far more often than that changes.
				if (held.guarded { (gate.left[hold] != left).also { gate = gate.told(hold, left) } })
					publish()
			},
		) {
			held.guarded { gate = gate.released(hold) }
			publish()
		}
	}
}
