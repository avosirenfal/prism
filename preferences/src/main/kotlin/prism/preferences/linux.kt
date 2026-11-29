@file:UseSerializers(PersistentMapSerializer::class)

package prism.preferences

import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import prism.shared.PersistentMapSerializer

/*
 * What is asked of Linux's desktop alone. Written to the preferences file on every platform, as every preference is,
 * and read on Linux only.
 */

/**
 * How files are opened on Linux: in a new window of their application's ([newInstance]), as a second start of a
 * program gives one, rather than in a tab of a window it has open, which is what a program that keeps one process
 * (Kate, gedit, a browser) does with what it is given. Where prism knows how to ask the application for one; one it
 * does not (KWrite) is started as ever. A type can be said otherwise ([newInstanceByType], by its MIME type, as "Open
 * with"'s box sets it): what it says of a type is said of every type that is a kind of it, unless that one says
 * otherwise itself.
 */
@Serializable
data class LinuxPreferences(
	val newInstance: Boolean = true,
	val newInstanceByType: PersistentMap<String, Boolean> = persistentMapOf(),
) {
	/**
	 * Whether a file of the type [lineage] begins with (then each type it is a kind of, nearest first) opens in a new
	 * window: as the nearest that says, or as every type does.
	 */
	fun newInstanceFor(lineage: List<String>): Boolean =
		lineage.firstNotNullOfOrNull { newInstanceByType[it] } ?: newInstance

	/**
	 * These, with files of the type [lineage] begins with (then each type it is a kind of) opening in a new window or
	 * not ([newInstance]): said of the type where that is not what it would have of the types it is a kind of, and
	 * said no more of it where it is.
	 */
	fun newInstanceOf(lineage: List<String>, newInstance: Boolean): LinuxPreferences {
		val type = lineage.firstOrNull() ?: return this

		return copy(
			newInstanceByType =
				(
					if (newInstance == newInstanceFor(lineage.drop(1)))
						newInstanceByType - type
					else
						newInstanceByType + (type to newInstance)
				).toPersistentMap(),
		)
	}
}
