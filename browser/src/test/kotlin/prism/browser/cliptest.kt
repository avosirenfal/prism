package prism.browser

import java.nio.file.Path
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** What a window knows of the files on the clipboard: which, and whether copied or cut, as the clipboard changes. */
class ClipTest {
	private val photo = Path.of("/home/user/photo.png")
	private val notes = Path.of("/home/user/notes.md")

	@Test
	fun aFileIsOnTheClipboardCopiedOrCut_AsTheFilesWithItWere() {
		val copied = FileClip(persistentListOf(photo), cut = false)
		val cut = FileClip(persistentListOf(photo, notes), cut = true)

		assertEquals(Clipped.Copied, copied.of(photo))
		assertEquals(Clipped.Cut, cut.of(notes))
		// Another file, or none (an entry of a place, which is nowhere on disk), is not on it.
		assertNull(copied.of(notes))
		assertNull(copied.of(null))
	}

	@Test
	fun aWindowTakesUpWhatTheClipboardNowHolds() {
		val clip = FileClip(persistentListOf(photo), cut = true)
		val state = Fixtures.picker(Choosing.Exploring())

		val held = step(state, Answer.Clipboard(clip)).state

		assertEquals(clip, held.clip)
		assertNull(step(held, Answer.Clipboard(null)).state.clip)
	}

	@Test
	fun aClipboardTellsWhatItHolds_FirstAndAsItChanges() =
		runBlocking {
			val clipboard = MemoryFileClipboard()
			val clip = FileClip(persistentListOf(notes), cut = false)

			assertNull(clipboard.clips.first())
			clipboard.put(clip)
			assertEquals(clip, clipboard.clips.first())
		}
}
