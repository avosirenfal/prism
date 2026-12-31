@file:UseSerializers(
	PersistentListSerializer::class,
	PersistentSetSerializer::class,
)

package prism.preferences

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import prime.values.PersistentListSerializer
import prime.values.PersistentSetSerializer

/*
 * The file systems the sidebar lists, as the user has them: in what order, and which are left out. Until the user
 * drags one they are in prism's order, drives that stay before those that are pulled out before those on the network,
 * and nothing is kept; dragged once, where every one of them is is kept, since where one goes is said only among the
 * others, and they come and go.
 */

/** What kind of drive a file system is on, as far as where it is listed goes; in the order prism lists them. */
@Serializable
enum class DriveKind {
	@SerialName("internal")
	Internal,

	@SerialName("removable")
	Removable,

	@SerialName("network")
	Network,
}

/** A file system with a place in the order: what it is known by whenever it is there ([id]), and its [kind]. */
@Serializable
data class Sorted(
	val id: String,
	val kind: DriveKind,
)

/**
 * The file systems the sidebar lists: the [order] the user gave them, every one that was there when they last moved
 * one and every one kept before (none, until they move one: prism's order); and the ids of those they [hidden].
 */
@Serializable
data class DriveList(
	val order: PersistentList<Sorted>? = null,
	val hidden: PersistentSet<String> = persistentSetOf(),
) {
	/**
	 * Every file system with a place, in order: those kept, where they are kept, and each of [present] that is not
	 * among them where one new goes ([placed]), in the order they are given. With none kept, [present] in prism's
	 * order, each kind as it came.
	 */
	fun among(present: List<Sorted>): List<Sorted> =
		order?.let { kept ->
			present.fold(kept as List<Sorted>) { sofar, one ->
				if (sofar.any { it.id == one.id })
					sofar
				else
					placed(sofar, one)
			}
		} ?: present.sortedBy { it.kind }

	/** The ids of [present] in the order they are listed: without those hidden, unless [all] are shown. */
	fun listed(present: List<Sorted>, all: Boolean = false): List<String> {
		val there = present.map { it.id }.toSet()

		return among(present).map { it.id }.filter { it in there && (all || it !in hidden) }
	}

	/**
	 * These, [id] dragged to before [before] (to the end, where that is null) among [present]: the place of every one
	 * is kept from then on.
	 */
	fun moved(present: List<Sorted>, id: String, before: String?): DriveList {
		val all = among(present)
		val one = all.firstOrNull { it.id == id } ?: return this
		val rest = all - one
		val at = rest.indexOfFirst { it.id == before }.takeIf { it >= 0 } ?: rest.size

		return copy(order = (rest.take(at) + one + rest.drop(at)).toPersistentList())
	}

	/** These, [id] left out of the list, or in it again. */
	fun hiding(id: String, hide: Boolean): DriveList =
		copy(
			hidden =
				if (hide)
					hidden.adding(id)
				else
					hidden.removing(id),
		)

	/** These in prism's order again, and every file system to come: no place is kept. */
	fun reset(): DriveList = copy(order = null)

	companion object {
		/**
		 * [sofar] with [one], new, in it: after the longest run of its kind, the topmost of those as long; and where
		 * there is none of its kind, first where it is a drive that stays, last otherwise.
		 */
		fun placed(sofar: List<Sorted>, one: Sorted): List<Sorted> {
			// Each run of one kind: where it begins, and where it ends.
			val runs =
				sofar.indices
					.filter { it == 0 || sofar[it].kind != sofar[it - 1].kind }
					.let { starts -> starts.zip(starts.drop(1) + sofar.size) }
					.filter { (start, _) -> sofar[start].kind == one.kind }

			val at =
				runs.maxByOrNull { (start, end) -> end - start }?.second
					?: if (one.kind == DriveKind.Internal)
						0
					else
						sofar.size

			return sofar.take(at) + one + sofar.drop(at)
		}
	}
}
