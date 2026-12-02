package prism.browser

import java.net.URI
import java.nio.file.Path
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import prism.shared.Published
import prism.window.ClipOffer
import prism.window.SystemClipboard

/*
 * Files on the clipboard, as the desktop's file managers put them there, so a file copied here pastes in any of them and
 * one copied there pastes here: a URI list (`text/uri-list`, which every desktop reads), GNOME's
 * `x-special/gnome-copied-files` (which says whether they were cut, and which most Linux file managers read), and the
 * paths as text, for anything else.
 */

/** Where files are copied and cut to, and pasted from. */
interface FileClipboard {
	fun put(clip: FileClip)

	/** What is there, as files; null where it is not files. */
	fun read(): FileClip?

	/** The same clipboard, read as whatever it holds, type by type: what "Paste as file" saves. */
	val reader: ClipReader
}

/**
 * A clipboard of this process's alone: the tests', and a picker's with no display. Files put on it are files; read
 * type by type, it holds [reader]'s, which are put there by whoever makes it.
 */
class MemoryFileClipboard(
	override val reader: ClipReader = MemoryClipReader.EMPTY,
) : FileClipboard {
	private val held = Published<FileClip?>(null)

	override fun put(clip: FileClip) = held.set(clip)

	override fun read(): FileClip? = held.now
}

/** The desktop's clipboard, through the window's (prism.window), by MIME type. */
object SystemFileClipboard : FileClipboard {
	private const val GNOME = "x-special/gnome-copied-files"
	private const val URI_LIST = "text/uri-list"

	override val reader: ClipReader get() = SystemClipReader

	override fun put(clip: FileClip) {
		// The files first and their paths as text last: a program that takes the first type it knows gets the
		// files, and one that knows only text (a terminal, an editor) their paths.
		SystemClipboard.put(
			ClipOffer(
				(
					mapOf(
						URI_LIST to uriList(clip.paths).encodeToByteArray(),
						GNOME to gnomeText(clip).encodeToByteArray(),
					) + ClipOffer.text(clip.paths.joinToString("\n")).types
				).toPersistentMap(),
			),
		)
	}

	override fun read(): FileClip? =
		when {
			SystemClipboard.has(GNOME) ->
				SystemClipboard.read(GNOME)?.decodeToString()?.let(::gnomeOf)
			SystemClipboard.has(URI_LIST) ->
				SystemClipboard
					.read(URI_LIST)
					?.decodeToString()
					?.let(::pathsOfUris)
					?.takeIf { it.isNotEmpty() }
					?.let { FileClip(it.toPersistentList(), cut = false) }
			else -> null
		}

	/** [paths] as a URI list, as every desktop names files: one a line, each line ended by CR and LF. */
	fun uriList(paths: List<Path>): String =
		paths.joinToString("") {
			it.toUri().toString() +
				"\r\n"
		}

	/** GNOME's form: `copy` or `cut`, then a URI a line. */
	fun gnomeOf(text: String): FileClip? {
		val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

		val paths =
			lines.drop(1).mapNotNull {
				try {
					Path.of(URI(it))
				} catch (wrong: IllegalArgumentException) {
					null
				} catch (wrong: java.net.URISyntaxException) {
					null
				}
			}

		return paths
			.takeIf {
				it.isNotEmpty()
			}?.let { FileClip(it.toPersistentList(), cut = lines.first() == "cut") }
	}

	/** GNOME's form of [clip]. */
	fun gnomeText(clip: FileClip): String =
		(
			listOf(if (clip.cut) "cut" else "copy") +
				clip.paths.map {
					it.toUri().toString()
				}
		).joinToString("\n")
}
