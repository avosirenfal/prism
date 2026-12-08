package prism.index

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Bytes looked for eight places at a time ([Sought]): that it says what looking a place at a time says, for needles
 * of every length at every place, over bytes of few values (so that a needle's first and last byte are everywhere)
 * and of all of them, the top bit set in some.
 */
class SoughtTest {
	private fun naive(bytes: ByteArray, length: Int, needle: ByteArray): Boolean =
		(0..length - needle.size).any { at ->
			needle.indices.all { bytes[at + it] == needle[it] }
		}

	@Test
	fun itFindsWhatLookingAPlaceAtATimeFinds() {
		val random = Random(11)

		for (alphabet in listOf(2, 4, 26, 256))
			repeat(4_000) {
				val bytes =
					ByteArray(random.nextInt(0, 80)) {
						(
							random.nextInt(alphabet) -
								alphabet / 2
						).toByte()
					}
				// Not all of the array is the bytes: what is past their length is never found in.
				val length = random.nextInt(0, bytes.size + 1)

				val needle =
					if (bytes.isNotEmpty() && random.nextBoolean())
						// Cut from the bytes, anywhere: at their very start and end, and past their length.
						random.nextInt(bytes.size).let { from ->
							bytes.copyOfRange(
								from,
								random.nextInt(
									from,
									bytes.size + 1,
								),
							)
						}
					else
						ByteArray(
							random.nextInt(0, 12),
						) { (random.nextInt(alphabet) - alphabet / 2).toByte() }

				assertEquals(naive(bytes, length, needle), Sought.holds(bytes, length, needle)) {
					"${needle.toList()} in the first $length of ${bytes.toList()}"
				}
			}
	}

	@Test
	fun aNeedleIsFoundAtEveryPlaceItCanBe() {
		val needle = "config".encodeToByteArray()

		for (length in needle.size..40)
			for (at in 0..length - needle.size) {
				val bytes = ByteArray(48) { 'x'.code.toByte() }.also { needle.copyInto(it, at) }

				assertTrue(Sought.holds(bytes, length, needle)) { "at $at of $length" }
				// One byte short of it, at either end, it is not there.
				assertFalse(Sought.holds(bytes, at + needle.size - 1, needle)) { "cut short at $at" }
				assertFalse(
					Sought.holds(
						bytes.copyOf().also {
							it[at] = 'x'.code.toByte()
						},
						length,
						needle,
					),
				) { "at $at" }
			}
	}
}
