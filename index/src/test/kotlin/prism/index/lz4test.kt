package prism.index

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * LZ4's blocks as they are written and read here: whatever is written is read back as it was; what lz4 itself wrote
 * is read; and what repeats comes to less.
 */
class Lz4Test {
	private fun packed(bytes: ByteArray, effort: Lz4.Effort): ByteArray {
		val target = ByteArray(Lz4.bound(bytes.size))

		return target.copyOf(Lz4.compress(bytes, 0, bytes.size, target, effort))
	}

	private fun unpacked(packed: ByteArray, length: Int): ByteArray {
		val target = ByteArray(length)

		assertEquals(length, Lz4.decompress(packed, 0, packed.size, target))

		return target
	}

	private fun assertReadBack(bytes: ByteArray) =
		Lz4.Effort.entries.forEach {
			assertArrayEquals(bytes, unpacked(packed(bytes, it), bytes.size)) {
				"$it, ${bytes.size} bytes"
			}
		}

	/** Names as an index holds them: words of a few, in folders that share them. */
	private fun names(random: Random, length: Int): ByteArray {
		val words =
			listOf(
				"report",
				"IMG_",
				"notes",
				".txt",
				".jpg",
				"2024",
				"config",
				"src",
				"-",
				"_",
				"main",
			)

		val out = StringBuilder()

		while (out.length < length)
			out
				.append(
					words[random.nextInt(words.size)],
				).append(
					random
						.nextInt(1000)
						.toString()
						.takeIf {
							random.nextBoolean()
						}.orEmpty(),
				)

		return out.toString().take(length).encodeToByteArray()
	}

	@Test
	fun whatIsWrittenIsReadBack() {
		val random = Random(1)

		// Nothing, too little to hold a copy, and every length about where a block's last bytes start.
		(0..40).forEach { assertReadBack(names(random, it)) }
		(0..40).forEach { assertReadBack(ByteArray(it) { 7 }) }

		repeat(40) { assertReadBack(names(random, random.nextInt(1, 200_000))) }

		// Bytes that do not repeat, runs of one byte, and copies from as far back as a copy reaches and further.
		assertReadBack(random.nextBytes(100_000))
		assertReadBack(ByteArray(300_000))
		assertReadBack(random.nextBytes(65_535).let { it + it + it })
		assertReadBack(random.nextBytes(65_536).let { it + it })
		assertReadBack(random.nextBytes(70_000).let { it + ByteArray(1000) + it })
	}

	@Test
	fun whatRepeatsComesToLess() {
		val bytes = names(Random(2), 500_000)
		val fast = packed(bytes, Lz4.Effort.Fast).size
		val thorough = packed(bytes, Lz4.Effort.Thorough).size

		assertTrue(fast < bytes.size * 3 / 4) { "$fast of ${bytes.size}" }
		assertTrue(thorough < fast) { "$thorough thorough, $fast fast" }
		assertTrue(packed(ByteArray(100_000), Lz4.Effort.Fast).size < 500)
	}

	@Test
	fun whatLz4ItselfWroteIsRead() {
		// liblz4 1.9.4's LZ4_compress_HC, level 9, of the text.
		val text =
			"docs/readme.txt docs/readme.md docs/notes-2024-01.txt docs/notes-2024-02.txt " +
				"a".repeat(40) +
				" photos/IMG_0001.jpg photos/IMG_0002.jpg photos/IMG_0003.jpg"

		val block =
			(
				"f801646f63732f726561646d652e747874201000226d640f00d66e6f7465732d" +
					"323032342d30312600081700113217001f61010014fb052070686f746f732f" +
					"494d475f303030312e6a706714001f3214000050332e6a7067"
			).chunked(2).map { it.toInt(16).toByte() }.toByteArray()

		assertEquals(text, unpacked(block, text.length).decodeToString())
	}

	@Test
	fun whatIsNoBlockIsRefused() {
		val block = packed(names(Random(3), 10_000), Lz4.Effort.Fast)

		// More than there is room for, and a copy from before the block's start.
		assertThrows(RuntimeException::class.java) {
			Lz4.decompress(block, 0, block.size, ByteArray(100))
		}
		assertThrows(RuntimeException::class.java) {
			Lz4.decompress(byteArrayOf(0x10, 'a'.code.toByte(), 9, 0, 0), 0, 5, ByteArray(100))
		}
	}
}
