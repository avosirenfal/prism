package prism.shared

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/*
 * The collections prism's values are made of: kotlinx's persistent ones, which nothing can change once made, so that a
 * value made of them is one, and the Compose compiler can prove it is; one changed (`items + item`) is another, which
 * shares what did not change with it. Written and read as kotlinx.serialization
 * writes Kotlin's own lists, sets and maps, so a file is the same whichever it was written from; a file of serializable
 * values names these with `@file:UseSerializers(PersistentListSerializer::class, …)`.
 */

/** A persistent list written as a list of what it holds, as [element] writes each. */
class PersistentListSerializer<T>(
	element: KSerializer<T>,
) : KSerializer<PersistentList<T>> {
	private val list = ListSerializer(element)

	override val descriptor = list.descriptor

	override fun serialize(encoder: Encoder, value: PersistentList<T>) =
		list.serialize(encoder, value)

	override fun deserialize(decoder: Decoder): PersistentList<T> =
		list.deserialize(decoder).toPersistentList()
}

/** A persistent set written as a list of what it holds, as [element] writes each. */
class PersistentSetSerializer<T>(
	element: KSerializer<T>,
) : KSerializer<PersistentSet<T>> {
	private val set = SetSerializer(element)

	override val descriptor = set.descriptor

	override fun serialize(encoder: Encoder, value: PersistentSet<T>) =
		set.serialize(encoder, value)

	override fun deserialize(decoder: Decoder): PersistentSet<T> =
		set.deserialize(decoder).toPersistentSet()
}

/** A persistent map written as an object of what it holds, its keys as [key] writes them and its values as [value]. */
class PersistentMapSerializer<K, V>(
	key: KSerializer<K>,
	value: KSerializer<V>,
) : KSerializer<PersistentMap<K, V>> {
	private val map = MapSerializer(key, value)

	override val descriptor = map.descriptor

	override fun serialize(encoder: Encoder, value: PersistentMap<K, V>) =
		map.serialize(encoder, value)

	override fun deserialize(decoder: Decoder): PersistentMap<K, V> =
		map.deserialize(decoder).toPersistentMap()
}
