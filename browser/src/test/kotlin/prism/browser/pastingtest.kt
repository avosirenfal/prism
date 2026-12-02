package prism.browser

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.collections.immutable.persistentSetOf
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.desktop.freedesktop.FreedesktopTrash
import prism.desktop.freedesktop.XdgPlaces

/**
 * "Paste as file": what the clipboard can be saved as, for what programs put on it (a screenshot, a picture copied
 * from a page, a page's text, an editor's code, an office suite's paragraph), in which order, under which name; and the
 * file saved, and taken back by an undo.
 */
class PastingTest {
	@TempDir
	lateinit var home: Path

	@TempDir
	lateinit var bin: Path

	private fun contentsOf(vararg offer: Pair<String, String>): ClipContents =
		ClipContents.of(
			MemoryClipReader(
				offer.associate { (type, text) ->
					type to
						text.encodeToByteArray()
				},
			),
		)

	private fun kindsOf(contents: ClipContents): List<PasteFormat>? =
		PasteFormats.of(contents)?.all

	private val png: ByteArray by lazy {
		ByteArrayOutputStream()
			.also { ImageIO.write(BufferedImage(4, 3, BufferedImage.TYPE_INT_RGB), "png", it) }
			.toByteArray()
	}

	private val page =
		"<meta charset='utf-8'><h1>Trip notes</h1><p>We went <b>north</b>, then " +
			"<a href=\"https://example.com/map\">this way</a>.</p>"

	@Test
	fun aScreenshotIsAPicture() {
		val contents = ClipContents.of(MemoryClipReader(mapOf("image/png" to png)))
		val formats = PasteFormats.of(contents)!!

		assertEquals(listOf(PasteFormat.AsOffered(PasteKind.Png, "image/png")), formats.all)
		assertEquals("Pasted image", suggestedStem(contents, formats.chosen))
		assertEquals(
			PastePreview.Picture(Bytes(png)),
			PastePreview.of(contents, formats.chosen),
		)
	}

	@Test
	fun aPictureCopiedFromAPageIsNamedAsTheFileItWasAndOfferedInEveryTypeLosslessFirst() {
		val contents =
			ClipContents.of(
				MemoryClipReader(
					linkedMapOf(
						"text/html" to
							"<img src=\"https://example.com/photos/Sunset%20beach.jpg?w=800\" alt=\"Sunset\">"
								.encodeToByteArray(),
						"text/_moz_htmlinfo" to "0,0".encodeToByteArray(),
						"image/bmp" to png,
						"image/jpeg" to png,
						"image/png" to png,
						"image/x-icon" to png,
					),
				),
			)

		val formats = PasteFormats.of(contents)!!

		assertEquals(
			listOf(
				PasteKind.Png,
				PasteKind.Jpeg,
				PasteKind.Bmp,
				PasteKind.Ico,
				PasteKind.Markdown,
				PasteKind.Text,
				PasteKind.Html,
			),
			formats.all.map { it.kind },
		)
		// The picture's own name, without the extension of the type the page had it in: the bytes are PNG's.
		assertEquals("Sunset beach", suggestedStem(contents, formats.chosen))
	}

	@Test
	fun aPagesTextIsMarkdownFirstAndItsPlainTextNext() {
		val contents =
			contentsOf(
				"text/html" to page,
				"text/plain;charset=utf-8" to "Trip notes\n\nWe went north, then this way.",
			)

		val formats = PasteFormats.of(contents)!!

		assertEquals(
			listOf(
				PasteFormat.FromHtml("text/html", Written.Markdown),
				PasteFormat.FromText(TextAs.Plain),
				PasteFormat.AsOffered(PasteKind.Html, "text/html"),
			),
			formats.all,
		)
		assertEquals("Trip notes", suggestedStem(contents, formats.chosen))
		assertEquals(
			"# Trip notes\n\nWe went **north**, then [this way](https://example.com/map).\n",
			formats.chosen.made(contents)?.decodeToString(),
		)
		assertEquals(
			PastePreview.Lines(
				"# Trip notes\n\nWe went **north**, then [this way](https://example.com/map).",
				more = false,
			),
			PastePreview.of(contents, formats.chosen),
		)
	}

	@Test
	fun htmlThatSaysNothingMoreThanItsTextIsPlainTextFirst() {
		val code =
			"<div style=\"font-family: 'Droid Sans Mono', monospace; white-space: pre;\"><div><span>val x = 1</span></div></div>"

		assertEquals(
			listOf(PasteKind.Text, PasteKind.Markdown, PasteKind.Html),
			kindsOf(contentsOf("text/html" to code, "text/plain" to "val x = 1"))?.map { it.kind },
		)
		// With no text offered beside it, the text is the HTML's, its formatting left out.
		assertEquals(
			listOf(
				PasteFormat.FromHtml("text/html", Written.Markdown),
				PasteFormat.FromHtml("text/html", Written.Plain),
			),
			kindsOf(contentsOf("text/html" to page))?.take(2),
		)
	}

	@Test
	fun textIsTextAndJsonIsJsonFirst() {
		assertEquals(
			listOf(PasteFormat.FromText(TextAs.Plain)),
			kindsOf(contentsOf("text/plain;charset=utf-8" to "just words")),
		)
		assertEquals(
			listOf(PasteFormat.FromText(TextAs.Json), PasteFormat.FromText(TextAs.Plain)),
			kindsOf(contentsOf("UTF8_STRING" to "{\"a\": [1, 2]}")),
		)
		// A number is JSON too, but nothing worth a .json of its own.
		assertEquals(
			listOf(PasteFormat.FromText(TextAs.Plain)),
			kindsOf(
				contentsOf("text/plain" to "42"),
			),
		)
		assertEquals(
			listOf(PasteFormat.FromText(TextAs.Plain)),
			kindsOf(
				contentsOf("text/plain" to "{not json"),
			),
		)
	}

	@Test
	fun markdownOfferedAsMarkdownIsTakenAsItIs() {
		val contents =
			contentsOf(
				"text/markdown" to "# Title\n\ntext",
				"text/plain" to "# Title\n\ntext",
			)

		assertEquals(
			PasteFormat.AsOffered(PasteKind.Markdown, "text/markdown"),
			PasteFormats.of(contents)?.chosen,
		)
		assertEquals("Title", suggestedStem(contents, PasteFormat.FromText(TextAs.Plain)))
	}

	@Test
	fun anOfficeSuitesPictureOfWhatWasCopiedComesLast() {
		val contents =
			ClipContents.of(
				MemoryClipReader(
					linkedMapOf(
						"application/x-openoffice-embed-source-xml;" +
							"windows_formatname=\"Star Embed Source (XML)\"" to png,
						"text/rtf" to "{\\rtf1 hello}".encodeToByteArray(),
						"text/html" to "<p>hello <b>there</b></p>".encodeToByteArray(),
						"image/png" to png,
						"text/plain;charset=utf-8" to "hello there".encodeToByteArray(),
					),
				),
			)

		assertEquals(
			listOf(
				PasteKind.Markdown,
				PasteKind.Text,
				PasteKind.Html,
				PasteKind.Rtf,
				PasteKind.Png,
			),
			kindsOf(contents)?.map { it.kind },
		)
	}

	@Test
	fun whatCannotBeAFileIsNothingToPaste() {
		assertNull(PasteFormats.of(ClipContents.EMPTY))
		assertNull(
			PasteFormats.of(
				contentsOf(
					"TARGETS" to "",
					"TIMESTAMP" to "",
					"text/plain" to "  \n",
				),
			),
		)
	}

	@Test
	fun aNameIsSuggestedFromWhatItIsAndMadeFitForAFile() {
		fun stem(text: String) =
			suggestedStem(contentsOf("text/plain" to text), PasteFormat.FromText(TextAs.Plain))

		assertEquals("Pasted text", stem("no heading here"))
		assertEquals("a b", stem("## a/b ##"))
		assertEquals("Pasted text", stem("# ..."))
		assertEquals(
			"Lorem ipsum dolor sit amet consectetur adipiscing elit sed do",
			stem("# Lorem ipsum dolor sit amet consectetur adipiscing elit sed do eiusmod tempor"),
		)
	}

	@Test
	fun choosingAnotherFormatSwapsTheExtensionOfANameTypedAndSuggestsAnotherWhereNoneWas() {
		val notice =
			Notice.PastingFile.of(
				home,
				contentsOf(
					"text/html" to page,
					"text/plain" to "Trip notes",
				),
				persistentSetOf("Trip notes.md"),
			)!!

		// The name suggested is free in the folder.
		assertEquals("Trip notes 2.md", notice.name)

		val plain = notice.choosing(PasteFormat.FromText(TextAs.Plain))

		assertEquals("Trip notes.txt", plain.name)

		val typed = notice.copy(name = "journal.md", typed = true)

		assertEquals("journal.txt", typed.choosing(PasteFormat.FromText(TextAs.Plain)).name)
		assertEquals(
			"journal",
			typed.copy(name = "journal").choosing(PasteFormat.FromText(TextAs.Plain)).name,
		)
		// Only to what is offered.
		assertEquals(
			notice,
			notice.choosing(PasteFormat.AsOffered(PasteKind.Pdf, "application/pdf")),
		)

		assertEquals(
			NameProblem.Taken("Trip notes.md"),
			typed.copy(name = "Trip notes.md").problem,
		)
		assertEquals(NameProblem.Unnamed, typed.copy(name = " ").problem)
		assertEquals(
			NameProblem.Refused("A name can't contain “/”."),
			typed.copy(name = "a/b").problem,
		)
		assertNull(typed.problem)
	}

	@Test
	fun textIsReadInTheEncodingItIsIn() {
		assertEquals("<p>é</p>", decodedText("<p>é</p>".toByteArray(Charsets.UTF_16LE)))
		assertEquals("<p>é</p>", decodedText("<p>é</p>".toByteArray(Charsets.UTF_16LE)))
		assertEquals("<p>é</p>", decodedText("﻿<p>é</p>".toByteArray(Charsets.UTF_16BE)))
		assertEquals("<p>é</p>", decodedText("<p>é</p>\u0000".toByteArray(Charsets.UTF_8)))
		assertEquals(
			"é",
			decodedText(
				byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "é".toByteArray(),
			),
		)
	}

	@Test
	fun theFileIsSavedAsTheClipboardHoldsItAsItIsSavedAndAnUndoTrashesIt() {
		home.resolve("old.txt").writeText("old")

		val clipboard =
			MemoryFileClipboard(
				MemoryClipReader(
					mapOf("text/html" to page.encodeToByteArray()),
				),
			)

		val services = Services(JvmDisk(trash = FreedesktopTrash(bin)), clipboard = clipboard)

		fun after(state: BrowserState, vararg inputs: Input): BrowserState =
			inputs.fold(state) { at, input -> step(at, input).settled(services) }

		val shown =
			opened(
				Choosing.Exploring(),
				home,
				home,
				sidebarOf(XdgPlaces(), home),
			).settled(services)

		val asked = after(shown, BrowserEvent.PastedAsFile())
		val notice = asked.notice as Notice.PastingFile

		assertEquals(home, notice.folder)
		assertEquals("Trip notes.md", notice.name)
		assertEquals(persistentSetOf("old.txt"), notice.taken)

		// A name taken is not saved over: the notice stays, saying why.
		val clash = after(asked, BrowserEvent.AnswerTyped("old.txt"), BrowserEvent.Confirmed)

		assertEquals(NameProblem.Taken("old.txt"), (clash.notice as Notice.PastingFile).problem)
		assertEquals("old", home.resolve("old.txt").readText())

		val saved =
			after(
				asked,
				BrowserEvent.PasteFormatChosen(PasteFormat.FromHtml("text/html", Written.Plain)),
				BrowserEvent.AnswerTyped("trip.txt"),
				BrowserEvent.Confirmed,
			)

		assertNull(saved.notice)
		assertEquals(
			"Trip notes\n\nWe went north, then this way.\n",
			home.resolve("trip.txt").readText(),
		)
		// Landed on, chosen, as what a change makes is.
		assertEquals(setOf(RowId("trip.txt")), saved.choosing.rows)
		assertEquals(
			"Undo paste as file",
			"Undo ${doneBy(
				saved.changes.undo
					.last()
					.done,
			)}",
		)

		val undone = after(saved, BrowserEvent.Undone)

		assertFalse(home.resolve("trip.txt").exists())
		assertTrue(undone.rows.list.none { it.name == "trip.txt" })
	}

	@Test
	fun whatWasReadIsSavedAsItIsNowAndAPictureByteForByte() {
		val clipboard = MemoryFileClipboard(MemoryClipReader(mapOf("image/png" to png)))
		val services = Services(JvmDisk(trash = FreedesktopTrash(bin)), clipboard = clipboard)

		val shown =
			opened(
				Choosing.Exploring(),
				home,
				home,
				sidebarOf(XdgPlaces(), home),
			).settled(services)

		val asked = step(shown, BrowserEvent.PastedAsFile()).settled(services)

		step(asked, BrowserEvent.Confirmed).settled(services)
		assertArrayEquals(png, home.resolve("Pasted image.png").readBytes())

		// What is no longer on the clipboard as it is saved is not saved, and that is said.
		val emptied =
			Services(JvmDisk(trash = FreedesktopTrash(bin)), clipboard = MemoryFileClipboard())

		val failed =
			step(
				step(shown, BrowserEvent.PastedAsFile()).settled(services),
				BrowserEvent.Confirmed,
			).settled(emptied)

		assertEquals("Couldn't save “Pasted image.png”", (failed.notice as Notice.Failed).doing)
		assertArrayEquals(png, home.resolve("Pasted image.png").readBytes())

		// Nothing to paste is said too.
		assertEquals(
			"Nothing to paste",
			(
				step(
					shown,
					BrowserEvent.PastedAsFile(),
				).settled(emptied).notice as Notice.Failed
			).doing,
		)
	}

	/** Drawn headless, in both palettes: with `-Pbrowser.screenshots=DIR`, kept there. */
	@Test
	fun theNoticeDraws() {
		val picture =
			BufferedImage(320, 200, BufferedImage.TYPE_INT_RGB).apply {
				for (x in 0 until width)
					for (y in 0 until height)
						setRGB(
							x,
							y,
							java.awt.Color.HSBtoRGB(
								x / width.toFloat(),
								0.55f,
								0.5f + y / (2f * height),
							),
						)
			}

		val photo =
			ByteArrayOutputStream()
				.also {
					ImageIO.write(picture, "png", it)
				}.toByteArray()

		home.resolve("Trip notes.md").writeText("taken")

		fun asked(offer: Map<String, ByteArray>): BrowserState {
			val services =
				Services(
					JvmDisk(trash = FreedesktopTrash(bin)),
					clipboard = MemoryFileClipboard(MemoryClipReader(offer)),
				)

			return step(
				opened(
					Choosing.Exploring(),
					home,
					home,
					sidebarOf(XdgPlaces(), home),
				).settled(services),
				BrowserEvent.PastedAsFile(),
			).settled(services)
		}

		val text =
			asked(
				linkedMapOf(
					"text/html" to page.encodeToByteArray(),
					"text/plain" to "Trip notes".encodeToByteArray(),
				),
			)

		val pictures =
			listOf(
				"page" to text,
				"page-taken" to step(text, BrowserEvent.AnswerTyped("Trip notes.md")).state,
				"picture" to
					asked(
						linkedMapOf(
							"text/html" to "<img src=\"https://e.com/Rainbow.jpg\">".encodeToByteArray(),
							"image/png" to photo,
						),
					),
			)

		for ((name, state) in pictures)
			for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
				val png = renderedPng(state, 1100, 680, palette, scale = 2f)

				assertTrue(png.size > 20_000, "$name: ${png.size} bytes")
				System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
					Path
						.of(dir)
						.also { Files.createDirectories(it) }
						.resolve("paste-$name-$tone.png")
						.toFile()
						.writeBytes(png)
				}
			}
	}
}
