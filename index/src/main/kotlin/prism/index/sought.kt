package prism.index

import java.lang.invoke.MethodHandles
import java.nio.ByteOrder

/**
 * Looking for some bytes in many, eight places at a time. A search asks of each chunk whether its names hold the
 * text it is after anywhere at all, before it looks at any entry of the chunk; most chunks hold none of what most
 * searches are after, so this is run over nearly every byte of every name, and is what a search's time is made of.
 *
 * Eight bytes are read as one number, and so are the eight that lie a needle's length less one further on. A place
 * where the first is the needle's first byte and the second its last is found by arithmetic on the two numbers, with
 * no branch a byte; only there is the rest of the needle compared. Few places pass that are not the needle.
 */
internal object Sought {
	private val LONGS =
		MethodHandles.byteArrayViewVarHandle(
			LongArray::class.java,
			ByteOrder.LITTLE_ENDIAN,
		)

	/** A byte in each of a number's eight. */
	private const val ONES = 0x0101010101010101L
	private const val LOW = 0x7F7F7F7F7F7F7F7FL

	/** The top bit of each byte of [bytes] that is zero, and no other: exact, with nothing carried between bytes. */
	private fun zeros(bytes: Long): Long = (((bytes and LOW) + LOW) or bytes or LOW).inv()

	/** Whether the first [length] bytes of [bytes] hold [needle] anywhere. An empty needle is held by anything. */
	fun holds(bytes: ByteArray, length: Int, needle: ByteArray): Boolean =
		needle.isEmpty() || each(bytes, length, needle) { true }

	/**
	 * Every place [needle], which is not empty, is at in the first [length] bytes of [bytes], written to [into] in
	 * order: how many there are, or -1 where there are more than [into] has room for.
	 */
	fun places(bytes: ByteArray, length: Int, needle: ByteArray, into: IntArray): Int {
		var count = 0

		val over =
			each(bytes, length, needle) { at ->
				if (count == into.size) {
					true
				} else {
					into[count++] = at
					false
				}
			}

		return if (over)
			-1
		else
			count
	}

	/**
	 * [found] told each place [needle], which is not empty, is at in the first [length] bytes of [bytes], in order,
	 * until it says to stop: whether it did.
	 */
	private inline fun each(
		bytes: ByteArray,
		length: Int,
		needle: ByteArray,
		found: (Int) -> Boolean,
	): Boolean {
		val size = needle.size

		if (size > length)
			return false

		val first = (needle[0].toLong() and 0xFF) * ONES
		val last = (needle[size - 1].toLong() and 0xFF) * ONES

		// The last place a needle could start, and the last from which eight starts are read without leaving the bytes.
		val starts = length - size
		val wide = starts - (Long.SIZE_BYTES - 1)
		var at = 0

		while (at <= wide) {
			var both =
				zeros((LONGS.get(bytes, at) as Long) xor first) and
					zeros((LONGS.get(bytes, at + size - 1) as Long) xor last)

			while (both != 0L) {
				val place = at + (java.lang.Long.numberOfTrailingZeros(both) ushr 3)

				if (holdsAt(bytes, place, needle) && found(place))
					return true
				both = both and (both - 1)
			}
			at += Long.SIZE_BYTES
		}
		while (at <= starts) {
			if (bytes[at] == needle[0] && holdsAt(bytes, at, needle) && found(at))
				return true
			at++
		}

		return false
	}

	/** Whether [needle] is at [at]: its first byte and its last are known to be, where this is asked eight at a time. */
	private fun holdsAt(bytes: ByteArray, at: Int, needle: ByteArray): Boolean {
		for (index in 1 until needle.size)
			if (bytes[at + index] != needle[index])
				return false

		return true
	}
}
