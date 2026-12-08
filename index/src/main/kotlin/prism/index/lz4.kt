package prism.index

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * LZ4's block format, written here so that it needs nothing but the JVM: bytes as sequences, each some bytes as they
 * are (literals) and then a copy of bytes already written, by how far back they are (at most 65,535) and how many (at
 * least 4). What it makes, lz4 itself reads, and what lz4 makes, it reads.
 *
 * Reading is a copy after a copy, with nothing worked out between them, which is why it is several times faster than
 * reading what packs smaller. Writing is either [Effort.Fast], which looks at one earlier place for each place and
 * moves on, or [Effort.Thorough], which looks at many and takes the longest it finds.
 */
internal object Lz4 {
	enum class Effort { Fast, Thorough }

	/** How many bytes [length] bytes come to at most, compressed: what to give [compress] room for. */
	fun bound(length: Int): Int = length + length / 255 + 16

	/**
	 * The bytes of [source] from [from] to [to], compressed into [target] from its start: how many bytes they came
	 * to. [target] has room for [bound] of them.
	 */
	fun compress(
		source: ByteArray,
		from: Int,
		to: Int,
		target: ByteArray,
		effort: Effort = Effort.Fast,
	): Int = Writer(source, from, to, target).run { written(effort) }

	/**
	 * The bytes of [source] from [from] to [to] decompressed into [target] from its start: how many bytes they came
	 * to. Bytes that are no block, or one that is of more than [target] holds, are an exception thrown, never bytes
	 * read or written outside the arrays.
	 */
	fun decompress(source: ByteArray, from: Int, to: Int, target: ByteArray): Int {
		val input = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)
		val output = ByteBuffer.wrap(target).order(ByteOrder.LITTLE_ENDIAN)
		var read = from
		var write = 0

		// Where copies eight bytes at a time, whatever their length, still end within the arrays.
		val readsFreely = to - WILD
		val writesFreely = target.size - WILD

		while (true) {
			val token = source[read++].toInt() and 0xFF
			var literals = token ushr 4

			if (literals == LONG) {
				do {
					val more = source[read++].toInt() and 0xFF

					literals += more
				} while (more == 0xFF)
			}

			if (literals <= 16 && read <= readsFreely && write <= writesFreely) {
				output.putLong(write, input.getLong(read))
				output.putLong(write + 8, input.getLong(read + 8))
			} else {
				System.arraycopy(source, read, target, write, literals)
			}
			read += literals
			write += literals

			// The last sequence is literals alone.
			if (read >= to)
				return write

			val back =
				(source[read].toInt() and 0xFF) or ((source[read + 1].toInt() and 0xFF) shl 8)

			read += 2

			var length = (token and LONG) + LEAST

			if (length == LONG + LEAST) {
				do {
					val more = source[read++].toInt() and 0xFF

					length += more
				} while (more == 0xFF)
			}

			val match = write - back

			require(back > 0 && match >= 0) { "a copy from before the block" }

			when {
				back >= 8 && length <= 16 && write <= writesFreely -> {
					output.putLong(write, output.getLong(match))
					output.putLong(write + 8, output.getLong(match + 8))
				}
				back >= length -> System.arraycopy(target, match, target, write, length)
				// What is copied runs into what is being written: a byte at a time, as the format means it.
				else ->
					for (at in 0 until length)
						target[write + at] = target[match + at]
			}
			write += length
		}
	}

	private const val LEAST = 4
	private const val LONG = 15
	private const val WILD = 16

	/** How far back a copy reaches at most. */
	private const val FAR = 0xFFFF

	/** A block's last bytes are literals: no copy starts within the last 12, nor reaches into the last 5. */
	private const val LAST_START = 12
	private const val LAST_LITERALS = 5

	private const val HASH_BITS = 16
	private const val LEAST_BITS = 8

	/** How many earlier places a thorough writing looks at for each place. */
	private const val TRIES = 64

	/** One block being written: where it has read to and written to, which is its alone. */
	private class Writer(
		private val source: ByteArray,
		private val from: Int,
		private val to: Int,
		private val target: ByteArray,
	) {
		private var write = 0

		/** The first byte not yet written, as a literal or within a copy. */
		private var anchor = from

		/** As many bits as places there are to tell apart, up to all that a copy reaches back over: a small block's tables are small. */
		private val bits =
			(
				32 -
					Integer.numberOfLeadingZeros(
						maxOf(1, to - from - 1),
					)
			).coerceIn(LEAST_BITS, HASH_BITS)
		private val window = (1 shl bits) - 1

		/** The place each four bytes were last seen at (by their hash), and the place before each place of the same hash. */
		private val last = IntArray(1 shl bits) { -1 }
		private val before = IntArray(1 shl bits) { -1 }

		/** The last place remembered: each is remembered once, in turn. */
		private var known = from - 1

		private val bytes = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)

		private fun four(at: Int): Int = bytes.getInt(at)

		private fun hash(at: Int): Int = (four(at) * -1640531535) ushr (32 - bits)

		/** How many bytes at [one] and at [other], which is before it, are alike, up to where copies end. */
		private fun alike(one: Int, other: Int, end: Int): Int {
			val same =
				java.util.Arrays.mismatch(
					source,
					one,
					end,
					source,
					other,
					other + (end - one),
				)

			return if (same < 0)
				end - one
			else
				same
		}

		fun written(effort: Effort): Int {
			val starts = to - LAST_START
			val ends = to - LAST_LITERALS
			var at = from

			while (at <= starts) {
				val found =
					when (effort) {
						Effort.Fast -> once(at, ends)
						Effort.Thorough -> longest(at, ends)
					}

				if (found == NONE) {
					// Bytes that pack no smaller are gone over faster the longer none have.
					at +=
						if (effort == Effort.Fast)
							1 + ((at - anchor) ushr 6)
						else
							1
					continue
				}

				var length = lengthOf(found)
				var match = at - backOf(found)

				// Thorough: a longer copy from the next place is worth this place being a literal.
				if (effort == Effort.Thorough && at + 1 <= starts) {
					val next = longest(at + 1, ends)

					if (next != NONE && lengthOf(next) > length + 1) {
						at++
						length = lengthOf(next)
						match = at - backOf(next)
					}
				}

				// What is alike before the two places is the copy's too.
				while (at > anchor && match > from && source[at - 1] == source[match - 1]) {
					at--
					match--
					length++
				}

				sequence(at - anchor, at - match, length)

				val end = at + length

				if (effort == Effort.Thorough) {
					for (place in known + 1 until minOf(end, starts + 1))
						remember(place)
				}
				at = end
				anchor = end
			}

			literals(to - anchor)
			System.arraycopy(source, anchor, target, write, to - anchor)

			return write + (to - anchor)
		}

		/**
		 * [at] remembered as a place its four bytes are at: its hash's last, with the one that was before it, which
		 * is given. Asked of a place remembered already, what was before it is given again.
		 */
		private fun remember(at: Int): Int {
			if (at <= known)
				return before[at and window]

			val slot = hash(at)
			val earlier = last[slot]

			last[slot] = at
			before[at and window] = earlier
			known = at

			return earlier
		}

		/** The copy for [at] from the one earlier place its four bytes were last seen at, if they are alike. */
		private fun once(at: Int, ends: Int): Long {
			val earlier = remember(at)

			if (earlier < 0 || at - earlier > FAR || four(earlier) != four(at))
				return NONE

			return found(at - earlier, LEAST + alike(at + LEAST, earlier + LEAST, ends))
		}

		/** The longest copy for [at] among the earlier places its four bytes were seen at, up to [TRIES] of them. */
		private fun longest(at: Int, ends: Int): Long {
			var earlier = remember(at)
			var best = NONE
			var tries = TRIES

			while (earlier >= 0 && at - earlier <= FAR && tries-- > 0) {
				if (four(earlier) == four(at)) {
					val length = LEAST + alike(at + LEAST, earlier + LEAST, ends)

					if (best == NONE || length > lengthOf(best))
						best = found(at - earlier, length)
				}

				val further = before[earlier and window]

				// A place before this one that the table no longer holds: its slot was written over.
				if (further >= earlier)
					break
				earlier = further
			}

			return best
		}

		private fun sequence(literals: Int, back: Int, length: Int) {
			val token = write++
			val more = length - LEAST

			target[token] = ((minOf(literals, LONG) shl 4) or minOf(more, LONG)).toByte()
			extended(literals)
			System.arraycopy(source, anchor, target, write, literals)
			write += literals
			target[write++] = back.toByte()
			target[write++] = (back ushr 8).toByte()
			extended(more)
		}

		/** The last sequence's start: literals alone. */
		private fun literals(literals: Int) {
			target[write++] = (minOf(literals, LONG) shl 4).toByte()
			extended(literals)
		}

		/** What of [length] its four bits of a token do not hold: bytes of 255, and then what is left. */
		private fun extended(length: Int) {
			if (length < LONG)
				return

			var left = length - LONG

			while (left >= 0xFF) {
				target[write++] = 0xFF.toByte()
				left -= 0xFF
			}
			target[write++] = left.toByte()
		}

		private companion object {
			const val NONE = -1L

			fun found(back: Int, length: Int): Long = (back.toLong() shl 32) or length.toLong()

			fun backOf(found: Long): Int = (found ushr 32).toInt()

			fun lengthOf(found: Long): Int = found.toInt()
		}
	}
}
