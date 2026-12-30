package prism.browser

import androidx.compose.runtime.Immutable
import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Color
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import prime.coroutines.attempted
import prime.coroutines.or
import prime.window.SystemClipboard
import prism.markup.Block
import prism.markup.Document
import prism.markup.Inline
import prism.markup.markdown
import prism.markup.plain

/*
 * "Paste as file": what is on the clipboard saved as a file of the folder shown, under a name the user gives it.
 *
 * What is copied is offered in several types at once, and which of them is "what was copied" is not said. A browser's
 * "Copy image" offers the picture as PNG (and, through GTK, as JPEG, BMP, TIFF and more, each made from the same
 * pixels), and the `<img>` it came from as HTML; a page's text is offered as HTML and as plain text; an office suite's
 * paragraph as RTF, HTML, plain text, and a picture of the paragraph. So the types offered are read as the files they
 * could be ([PasteFormat]), and those are put in the order a person most likely wants them in ([PasteFormats.of]): the
 * first is what is chosen, and the rest are a list away.
 *
 * The order, and why:
 * - A picture first, unless an office suite put it there: a picture copied is what "Copy image" and a screenshot put
 *   on the clipboard, while an office suite offers a picture of what was copied beside the text that was. Of the
 *   pictures, a drawing (SVG) before any made of pixels, then GIF (which may move, and which no program makes from
 *   another picture's pixels, so it is the one that was copied). Then JPEG, where nothing of the picture is
 *   see-through: a file a fraction of a PNG's size, which is what most pictures copied are wanted as. It is the
 *   clipboard's own where it offers one, and otherwise made here from the picture it does offer
 *   ([PasteFormat.AsJpeg]). Then PNG, which loses nothing, and the rest. A picture with anything see-through in it
 *   is PNG first, which keeps that, and JPEG, which cannot, last.
 * - Of text: Markdown, where what was copied is rich (headings, lists, links, emphasis; [Document.rich]); JSON, where
 *   the text is JSON; then plain text; then Markdown where it would say nothing the text does not; then the HTML
 *   itself, RTF, CSV and PDF, as they were offered.
 *
 * The clipboard is read once, as the dialog opens: its types, and everything any of the formats is made from
 * ([ClipContents]). That is held while the dialog is shown: the format and the name are chosen from it, what will be
 * written is shown from it, and the file saved is made from it ([PasteFormat.made]). So what is saved is what was
 * shown, whatever is copied while the dialog is open; let go unsaved, what was held is let go with it.
 */

/** The clipboard, read type by type: the desktop's, or one held in memory (a test's). */
interface ClipReader {
	/** The types offered, as the program that offered them wrote them, in its order. */
	fun types(): List<String>

	/** What is offered as [type]; null where it is not. */
	fun read(type: String): ByteArray?

	/** What is offered as text, in whichever of the text types is there; null where none is. */
	fun text(): String?
}

/** The desktop's clipboard, through the window's (prism.window). */
object SystemClipReader : ClipReader {
	/** The types SDL lists; or, where it lists none (it may not, on a Mac), those of the types known here it has. */
	override fun types(): List<String> =
		SystemClipboard.types().ifEmpty {
			PasteKind.entries
				.flatMap { it.types }
				.plus(HTML)
				.filter(SystemClipboard::has)
		}

	override fun read(type: String): ByteArray? = SystemClipboard.read(type)

	override fun text(): String? = SystemClipboard.text()
}

/** A clipboard holding [offer]: each type, and its bytes. */
class MemoryClipReader(
	private val offer: Map<String, ByteArray>,
) : ClipReader {
	override fun types(): List<String> = offer.keys.toList()

	override fun read(type: String): ByteArray? = offer[type]

	override fun text(): String? =
		TEXT_TYPES
			.firstNotNullOfOrNull {
				offer[it]
			}?.let(::decodedText)
			?.takeIf { it.isNotEmpty() }

	companion object {
		val EMPTY = MemoryClipReader(emptyMap())
	}
}

/** Bytes, compared by what they hold: what is read from the clipboard, kept as a value. */
@Immutable
class Bytes(
	private val held: ByteArray,
) {
	val size: Int get() = held.size

	/** A copy of them, to read: these stay as they are. */
	fun toByteArray(): ByteArray = held.copyOf()

	override fun equals(other: Any?): Boolean =
		other === this || (other is Bytes && held.contentEquals(other.held))

	override fun hashCode(): Int = held.contentHashCode()

	override fun toString(): String = "Bytes(${held.size})"
}

/** The kinds of file the clipboard can be saved as: what each is called, its extension, and the types it is offered as. */
enum class PasteKind(
	val label: String,
	val extension: String,
	val types: List<String>,
	val picture: Boolean = false,
) {
	Svg("SVG drawing", "svg", listOf("image/svg+xml"), picture = true),
	Gif("GIF image", "gif", listOf("image/gif"), picture = true),
	Png("PNG image", "png", listOf("image/png", "image/x-png"), picture = true),
	Webp("WebP image", "webp", listOf("image/webp"), picture = true),
	Avif("AVIF image", "avif", listOf("image/avif"), picture = true),
	Jpeg(
		"JPEG image",
		"jpg",
		listOf("image/jpeg", "image/jpg", "image/pjpeg"),
		picture = true,
	),
	Tiff("TIFF image", "tiff", listOf("image/tiff", "image/x-tiff"), picture = true),
	Bmp(
		"BMP image",
		"bmp",
		listOf("image/bmp", "image/x-bmp", "image/x-ms-bmp"),
		picture = true,
	),
	Ico(
		"Icon",
		"ico",
		listOf("image/x-icon", "image/vnd.microsoft.icon", "image/ico"),
		picture = true,
	),
	Markdown("Markdown", "md", listOf("text/markdown", "text/x-markdown")),
	Json("JSON", "json", listOf("application/json")),
	Text("Plain text", "txt", emptyList()),
	Html("HTML", "html", listOf(HTML)),
	Rtf("Rich Text Format", "rtf", listOf("text/rtf", "application/rtf", "text/richtext")),
	Csv("CSV", "csv", listOf("text/csv")),
	Pdf("PDF document", "pdf", listOf("application/pdf")),
	;

	/** What the list of formats says of it: what it is called, and its extension. */
	val said: String get() = "$label (.$extension)"

	companion object {
		/** The pictures, in the order the one most likely wanted comes first. */
		val PICTURES: List<PasteKind> = entries.filter { it.picture }

		/** The pictures Skia decodes, in the order the one to show is chosen from. */
		val SHOWN: List<PasteKind> = listOf(Png, Jpeg, Webp, Gif, Bmp, Ico)
	}
}

/** What text the clipboard's HTML is written as. */
enum class Written(
	val kind: PasteKind,
) {
	Markdown(PasteKind.Markdown),
	Plain(PasteKind.Text),
}

/** What the clipboard's text is saved as: text, or JSON where it is JSON. */
enum class TextAs(
	val kind: PasteKind,
) {
	Plain(PasteKind.Text),
	Json(PasteKind.Json),
}

/** A file the clipboard can be saved as: its kind, and how it is made from what is offered. */
@Immutable
sealed interface PasteFormat {
	val kind: PasteKind

	/** The bytes offered as [type], as they are. */
	data class AsOffered(
		override val kind: PasteKind,
		val type: String,
	) : PasteFormat

	/**
	 * The picture offered as [type], written as a JPEG: what a clipboard that offers no JPEG is saved as one from.
	 * Whatever of it is see-through is put on white, since a JPEG has nothing see-through.
	 */
	data class AsJpeg(
		val type: String,
	) : PasteFormat {
		override val kind: PasteKind get() = PasteKind.Jpeg
	}

	/** The HTML offered as [type], [into] Markdown or plain text. */
	data class FromHtml(
		val type: String,
		val into: Written,
	) : PasteFormat {
		override val kind: PasteKind get() = into.kind
	}

	/** The text offered, as [kind] says. */
	data class FromText(
		val saved: TextAs,
	) : PasteFormat {
		override val kind: PasteKind get() = saved.kind
	}

	/** What is written: made from what [reader] holds; null where it holds nothing this is made from, or part of it. */
	fun made(reader: ClipReader): ByteArray? =
		when (this) {
			is AsOffered -> reader.read(type)?.takeIf { kind != PasteKind.Png || isWholePng(it) }
			is AsJpeg ->
				reader
					.read(type)
					?.takeIf { essenceOf(type) !in PasteKind.Png.types || isWholePng(it) }
					?.let(::jpegOf)
			is FromHtml ->
				reader
					.read(type)
					?.let(::decodedText)
					?.let(Document::of)
					?.let {
						when (into) {
							Written.Markdown -> it.markdown()
							Written.Plain -> it.plain()
						}
					}?.encodeToByteArray()
			is FromText -> reader.text()?.encodeToByteArray()
		}
}

/**
 * What the clipboard held as it was read to be pasted as a file: the types it offered, what was read of them then
 * (whatever a format is made from: one type of each kind of file), and its text. It answers for what it read as the
 * clipboard would, so a format is made from it as from the clipboard itself ([PasteFormat.made]), to show and to
 * save: the clipboard is not read again. [opaque] is whether the picture shown has nothing see-through in it, looked
 * at as it was read: what decides whether it is a JPEG first.
 */
@Immutable
data class ClipContents(
	val types: PersistentList<String>,
	val read: PersistentMap<String, Bytes>,
	val text: String?,
	val opaque: Boolean = false,
) : ClipReader {
	/** The type of the picture read to show, as it was offered: what a JPEG is made from; null where there is none. */
	val shown: String?
		get() = PasteKind.SHOWN.firstNotNullOfOrNull(::offered)?.takeIf(read::containsKey)

	override fun types(): List<String> = types

	override fun read(type: String): ByteArray? = read[type]?.toByteArray()

	override fun text(): String? = text

	/** The type offered of [kind], as it was written; null where it is not offered. */
	fun offered(kind: PasteKind): String? = types.firstOrNull { essenceOf(it) in kind.types }

	/** Of this, only what [format] is made from: what is held on to once the format is chosen and the file is saved. */
	fun holding(format: PasteFormat): ClipContents {
		fun only(type: String) =
			copy(read = read.filterKeys { it == type }.toPersistentMap(), text = null)

		return when (format) {
			is PasteFormat.AsOffered -> only(format.type)
			is PasteFormat.AsJpeg -> only(format.type)
			is PasteFormat.FromHtml -> only(format.type)
			is PasteFormat.FromText -> copy(read = persistentMapOf())
		}
	}

	/** What the HTML offered means, as Markdown's blocks; null where none is offered. */
	val document: Document? by lazy {
		types
			.firstOrNull {
				essenceOf(it) == HTML
			}?.let(read::get)
			?.toByteArray()
			?.let(::decodedText)
			?.let(Document::of)
	}

	companion object {
		/**
		 * What [reader] holds, read as "Paste as file" reads it as it is asked for: all a format could be made from,
		 * since whichever is chosen is made from this and not from what the clipboard holds by then.
		 */
		fun of(reader: ClipReader): ClipContents {
			val offered =
				ClipContents(reader.types().distinct().toPersistentList(), persistentMapOf(), null)

			val read =
				PasteKind.entries
					.mapNotNull(offered::offered)
					.mapNotNull { type -> reader.read(type)?.let { type to it } }
					.toMap()

			val held =
				offered.copy(
					read = read.mapValues { Bytes(it.value) }.toPersistentMap(),
					text = reader.text(),
				)

			return held.copy(opaque = held.shown?.let(read::get)?.let(::isOpaque) ?: false)
		}

		val EMPTY = ClipContents(persistentListOf(), persistentMapOf(), null)
	}
}

/**
 * The formats the clipboard can be saved as, and the one chosen, which is one of them: made only from what the
 * clipboard held ([of]), and changed only to another of them ([choosing]), so what is chosen is always offered.
 */
@Immutable
@ConsistentCopyVisibility
data class PasteFormats private constructor(
	val all: PersistentList<PasteFormat>,
	val chosen: PasteFormat,
) {
	fun choosing(format: PasteFormat): PasteFormats =
		if (format in all)
			PasteFormats(all, format)
		else
			this

	companion object {
		/** What [contents] can be saved as, the likeliest first and chosen; null where it can be saved as nothing. */
		fun of(contents: ClipContents): PasteFormats? =
			ordered(contents)
				.takeIf {
					it.isNotEmpty()
				}?.let { PasteFormats(it.toPersistentList(), it.first()) }

		private fun ordered(contents: ClipContents): List<PasteFormat> {
			fun offered(kind: PasteKind) =
				contents.offered(kind)?.let { PasteFormat.AsOffered(kind, it) }

			// Before any made of pixels: a drawing, and what may move.
			val first = listOf(PasteKind.Svg, PasteKind.Gif)
			val jpeg = offered(PasteKind.Jpeg) ?: contents.shown?.let(PasteFormat::AsJpeg)
			val lossless = (PasteKind.PICTURES - first - PasteKind.Jpeg).mapNotNull(::offered)

			val pictures =
				first.mapNotNull(::offered) +
					if (contents.opaque)
						listOfNotNull(jpeg) + lossless
					else
						lossless + listOfNotNull(jpeg)
			val html = contents.offered(PasteKind.Html)
			val markdown =
				offered(PasteKind.Markdown)
					?: html?.let { PasteFormat.FromHtml(it, Written.Markdown) }
			val rich = offered(PasteKind.Markdown) != null || contents.document?.rich == true
			val text = contents.text?.takeIf { it.isNotBlank() }
			val json =
				offered(PasteKind.Json)
					?: text?.takeIf(::isJson)?.let { PasteFormat.FromText(TextAs.Json) }

			val plain =
				text?.let { PasteFormat.FromText(TextAs.Plain) }
					?: html?.let { PasteFormat.FromHtml(it, Written.Plain) }

			val texts =
				listOfNotNull(
					markdown.takeIf { rich },
					json,
					plain,
					markdown.takeUnless { rich },
					offered(PasteKind.Html),
				) + listOf(PasteKind.Rtf, PasteKind.Csv, PasteKind.Pdf).mapNotNull(::offered)

			return if (fromOffice(contents))
				texts + pictures
			else
				pictures + texts
		}

		/**
		 * Whether an office suite put this on the clipboard, which offers a picture of what was copied beside it: as
		 * its own types say (LibreOffice's), or as RTF does, which only a word processor offers.
		 */
		private fun fromOffice(contents: ClipContents): Boolean =
			contents.offered(PasteKind.Rtf) != null ||
				contents.types.any { type -> OFFICE.any { essenceOf(type).startsWith(it) } }

		private val OFFICE =
			listOf(
				"application/x-openoffice",
				"application/vnd.oasis.opendocument",
				"application/x-qt-windows-mime",
			)
	}
}

/** What is shown of what a format would write: the picture, or the first lines of the text. */
@Immutable
sealed interface PastePreview {
	data class Picture(
		val bytes: Bytes,
	) : PastePreview

	/** The first lines of what would be written, and whether there is more of it than they are. */
	data class Lines(
		val text: String,
		val more: Boolean,
	) : PastePreview

	/** Nothing to show of it: a drawing, a PDF, RTF; or a picture not read. */
	data object Nothing : PastePreview

	companion object {
		private const val LINES = 12
		private const val CHARACTERS = 1200

		/** What is shown of [format], made from [contents]. */
		fun of(contents: ClipContents, format: PasteFormat): PastePreview =
			when {
				format.kind.picture ->
					PasteKind.SHOWN
						.firstNotNullOfOrNull(contents::offered)
						?.let(contents.read::get)
						?.takeIf { format.kind != PasteKind.Svg }
						?.let(::Picture)
						?: Nothing
				format.kind in setOf(PasteKind.Rtf, PasteKind.Pdf) -> Nothing
				else ->
					format.made(contents)?.let(::decodedText)?.let { text ->
						val shown =
							text
								.lines()
								.take(LINES)
								.joinToString("\n")
								.take(CHARACTERS)
								.trimEnd()

						Lines(shown, shown.length < text.trimEnd().length)
					} ?: Nothing
			}
	}
}

/**
 * The name to suggest for [contents] saved as [format]: where a picture came from a page, the name of the file it was
 * there (its `<img>`'s address, or failing that what it says it shows); where text begins with a heading, the
 * heading; and otherwise what it is ("Pasted image", "Pasted text"). Never with anything a name cannot hold.
 */
fun suggestedStem(contents: ClipContents, format: PasteFormat): String {
	val said =
		if (format.kind.picture)
			contents.document?.let(::firstPicture)?.let { stemOfAddress(it.target.href) ?: it.alt }
		else
			contents.document?.headline ?: contents.text?.let(::markdownHeadline)

	return said?.let(::fitForName)?.takeIf { it.isNotEmpty() }
		?: if (format.kind.picture)
			"Pasted image"
		else
			"Pasted text"
}

/** [name], saved as [from], renamed for [to]: its extension swapped, where it ends with [from]'s; as it is, where not. */
fun renamedFor(name: String, from: PasteFormat, to: PasteFormat): String =
	if (name.endsWith(".${from.kind.extension}", ignoreCase = true))
		name.dropLast(from.kind.extension.length) + to.kind.extension
	else
		name

private fun firstPicture(document: Document): Inline.Picture? {
	fun inInlines(inlines: List<Inline>): Inline.Picture? =
		inlines.firstNotNullOfOrNull {
			when (it) {
				is Inline.Picture -> it
				is Inline.Link -> inInlines(it.inlines)
				is Inline.Strong -> inInlines(it.inlines)
				is Inline.Emphasis -> inInlines(it.inlines)
				is Inline.Strike -> inInlines(it.inlines)
				else -> null
			}
		}

	fun inBlocks(blocks: List<Block>): Inline.Picture? =
		blocks.firstNotNullOfOrNull {
			when (it) {
				is Block.Paragraph -> inInlines(it.inlines)
				is Block.Heading -> inInlines(it.inlines)
				is Block.Quote -> inBlocks(it.blocks)
				is Block.Items -> it.items.firstNotNullOfOrNull { item -> inBlocks(item.blocks) }
				is Block.Table ->
					(
						listOf(
							it.head,
						) + it.rows
					).flatten().firstNotNullOfOrNull(::inInlines)
				else -> null
			}
		}

	return inBlocks(document.blocks)
}

/** The name of the file at [address], without its extension; null where it names none (a `data:` picture). */
private fun stemOfAddress(address: String): String? =
	try {
		URI(address.trim())
			.takeIf { it.scheme == null || it.scheme in setOf("http", "https", "file") }
			?.rawPath
			?.substringAfterLast('/')
			?.let { URLDecoder.decode(it.replace("+", "%2B"), Charsets.UTF_8) }
			?.substringBeforeLast('.')
			?.takeIf { it.isNotBlank() }
	} catch (wrong: URISyntaxException) {
		null
	} catch (wrong: IllegalArgumentException) {
		null
	}

/** The heading Markdown text starts with (`# Title`), where it starts with one. */
private fun markdownHeadline(text: String): String? =
	text
		.lineSequence()
		.firstOrNull { it.isNotBlank() }
		?.let { Regex("""^\s{0,3}#{1,6}\s+(.+?)\s*#*\s*$""").find(it) }
		?.groupValues
		?.get(1)

/** The longest a suggested name is, before its extension. */
private const val LONGEST_STEM = 64

/** [said] made fit to be a file's name: on one line, with no `/`, not hidden, and not too long, cut between words. */
private fun fitForName(said: String): String {
	val line =
		said
			.map {
				if (it == '/' || it == '\\' || it.isISOControl())
					' '
				else
					it
			}.joinToString("")
			.replace(Regex("\\s+"), " ")
			.trim()
			.trimStart('.')
			.trim()

	return if (line.length <= LONGEST_STEM)
		line
	else
		line
			.take(LONGEST_STEM)
			.substringBeforeLast(' ')
			.ifEmpty { line.take(LONGEST_STEM) }
			.trimEnd(' ', ',', ';', ':', '-')
}

/**
 * Whether [bytes] are a PNG to its end: its chunks, each as long as it says, down to the one that ends it (`IEND`).
 * What a program stopped writing part way is not, though a reader shows the top of it as if it were.
 */
fun isWholePng(bytes: ByteArray): Boolean {
	fun int(at: Int) =
		(0..3).fold(0L) { sum, i ->
			sum shl 8 or
				(bytes[at + i].toLong() and 0xFF)
		}

	tailrec fun ended(at: Int): Boolean =
		when {
			at + PNG_CHUNK > bytes.size -> false
			String(bytes, at + 4, 4, Charsets.ISO_8859_1) == "IEND" -> true
			else -> {
				val next = at + PNG_CHUNK + int(at)

				next <= bytes.size && ended(next.toInt())
			}
		}

	return bytes.size >= PNG_SIGNATURE && ended(PNG_SIGNATURE)
}

/** How long a PNG's signature is, and a chunk of it besides what it holds: its length, its name, and its check. */
private const val PNG_SIGNATURE = 8
private const val PNG_CHUNK = 12

/** How much of a picture a JPEG made here keeps, of 100: enough that what is lost is not seen. */
private const val JPEG_QUALITY = 90

/** The picture [encoded] holds, read; null where it is no picture Skia reads. */
private fun <T> picture(encoded: ByteArray, read: (Image) -> T): T? =
	attempted { Image.makeFromEncoded(encoded).use(read) }.or { null }

/** Whether the picture [encoded] holds has nothing see-through in it; false where it is no picture Skia reads. */
fun isOpaque(encoded: ByteArray): Boolean =
	picture(encoded) { image ->
		image.isOpaque || Bitmap.makeFromImage(image).use { it.computeIsOpaque() }
	} ?: false

/**
 * The picture [encoded] holds, as a JPEG: what of it is see-through put on white. Null where it is no picture Skia
 * reads.
 */
fun jpegOf(encoded: ByteArray): ByteArray? =
	picture(encoded) { image ->
		Surface.makeRasterN32Premul(image.width, image.height).use { surface ->
			surface.canvas.clear(Color.WHITE)
			surface.canvas.drawImage(image, 0f, 0f)
			surface.makeImageSnapshot().use { flat ->
				flat.encodeToData(EncodedImageFormat.JPEG, JPEG_QUALITY)?.use { it.bytes }
			}
		}
	}

/** A type's essence: what it is, without its parameters (`text/html;charset=utf-8` is `text/html`), in lower case. */
fun essenceOf(type: String): String = type.substringBefore(';').trim().lowercase()

/**
 * Text as a program put it on the clipboard: UTF-8, unless it says otherwise by a byte-order mark, or is UTF-16 with
 * none (as Firefox has put HTML on the clipboard), which every other byte being zero says. A NUL some programs end it
 * with is not part of it.
 */
fun decodedText(bytes: ByteArray): String {
	fun at(index: Int) = bytes.getOrNull(index)?.toInt()?.and(0xFF)

	val text =
		when {
			at(
				0,
			) == 0xEF && at(
				1,
			) == 0xBB && at(2) == 0xBF -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
			at(0) == 0xFF && at(1) == 0xFE -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
			at(0) == 0xFE && at(1) == 0xFF -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
			bytes.size >= 4 && at(
				0,
			) != 0 && at(1) == 0 && at(3) == 0 -> String(bytes, Charsets.UTF_16LE)
			else -> String(bytes, Charsets.UTF_8)
		}

	return text.trimEnd('\u0000')
}

/** Whether [text] is a JSON object or array: what is worth saving as JSON, and not a number or a word that parses. */
private fun isJson(text: String): Boolean =
	text.trim().let { trimmed ->
		(trimmed.startsWith('{') || trimmed.startsWith('[')) &&
			try {
				Json.parseToJsonElement(trimmed).let { it is JsonObject || it is JsonArray }
			} catch (wrong: SerializationException) {
				false
			} catch (wrong: IllegalArgumentException) {
				false
			}
	}

private const val HTML = "text/html"

/** The types text is offered as, as a clipboard held in memory looks for it. */
private val TEXT_TYPES =
	listOf("text/plain;charset=utf-8", "text/plain", "UTF8_STRING", "STRING", "TEXT")
