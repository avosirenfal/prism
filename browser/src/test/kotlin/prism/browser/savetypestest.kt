package prism.browser

import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import kotlinx.collections.immutable.toPersistentList
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import prism.preferences.AppKey
import prism.shared.Loaded

/**
 * Choosing what a file is saved as: a filter found by typing what it is called or its extension, the name given the
 * extension of what it is saved as, and what each program saves as kept, to open its next save on and to offer.
 */
class SaveTypesTest {
	private fun filter(label: String, vararg patterns: String) =
		TypeFilter(label, patterns.toList().toPersistentList())

	private val photoshop = filter("Photoshop", "*.psd", "*.pdd")
	private val png = filter("PNG", "*.png")
	private val jpeg = filter("JPEG", "*.jpg", "*.jpeg", "*.jpe")
	private val webp = filter("WebP", "*.webp")
	private val tiff = filter("TIFF", "*.tif", "*.tiff")
	private val sequence = filter("PNG sequence", "frame-*.png")
	private val all = TypeFilter.ALL_FILES

	/** What a painting program's "Save a copy" offers: its own format first, then every picture. */
	private val copy = listOf(photoshop, png, jpeg, webp, tiff, all)

	private val painter = AppKey.of("com.example.Painter")!!
	private val other = AppKey.of("org.example.Other")!!
	private val now: Instant = Instant.parse("2026-12-01T12:00:00Z")

	@Test
	fun whatIsTypedFindsTheClosestFirst_ByNameOrExtension() {
		val options = listOf(sequence, tiff, png, jpeg, photoshop)

		fun found(query: String) =
			narrowed(options, query) {
				listOf(it.label) + it.extensions
			}.map { it.label }

		// "png" is PNG's name and its extension; the sequence's name begins with it.
		assertEquals(listOf("PNG", "PNG sequence"), found("png"))
		// "jp" begins JPEG's name, and its extensions.
		assertEquals(listOf("JPEG"), found("jp"))
		// "tif" is an extension of TIFF's, and begins its name; "if" is only in it.
		assertEquals(listOf("TIFF"), found("tif"))
		assertEquals(listOf("TIFF"), found("if"))
		// "p": what begins with it before what has it inside, each in the order offered.
		assertEquals(listOf("PNG sequence", "PNG", "Photoshop", "JPEG"), found("p"))
		// Nothing typed, every one, as offered; nothing named, none.
		assertEquals(options.map { it.label }, found(""))
		assertEquals(emptyList<String>(), found("gif"))

		assertEquals(Match.Exact, matchOf("Png", listOf("PNG sequence", "png")))
		assertEquals(Match.Start, matchOf("png", listOf("PNG sequence")))
		assertEquals(Match.Inside, matchOf("seq", listOf("PNG sequence")))
		assertNull(matchOf("gif", listOf("PNG")))
	}

	@Test
	fun aFilterHasTheExtensionsItsPatternsAreOf() {
		assertEquals(listOf("jpg", "jpeg", "jpe"), jpeg.extensions)
		assertEquals(listOf("png"), filter("PNG", "*.PNG", "*.png").extensions)
		// A pattern of more than an extension is of none.
		assertEquals(emptyList<String>(), sequence.extensions)
		assertEquals(emptyList<String>(), filter("C", "*.[ch]").extensions)
		assertEquals(emptyList<String>(), all.extensions)
	}

	@Test
	fun theNameIsGivenTheExtensionOfWhatItIsSavedAs() {
		val offered = Offered.of(copy)

		// Its own extension, one of a filter's, is replaced; another kept, and the new one put after it.
		assertEquals("photo.png", offered.named("photo.psd", png))
		assertEquals("photo.jpg", offered.named("photo.png", jpeg))
		assertEquals("notes.v2.png", offered.named("notes.v2", png))
		assertEquals("Untitled.webp", offered.named("Untitled", webp))
		// A name the filter admits is as it is: a JPEG may end in .jpeg.
		assertEquals("photo.jpeg", offered.named("photo.jpeg", jpeg))
		// Every file, a filter of no extension of its own, and no name, change nothing.
		assertEquals("photo.psd", offered.named("photo.psd", all))
		assertEquals("photo.psd", offered.named("photo.psd", sequence))
		assertEquals("", offered.named("", png))
		// A dot that begins a name is no extension's.
		assertEquals(".hidden.png", offered.named(".hidden", png))
	}

	@Test
	fun theQuickChoicesAreTheApplicationsOwnThenTheUsual() {
		val offered =
			Offered.of(
				copy,
				png,
				suggested = photoshop,
				usual = listOf(png, photoshop, jpeg, webp, tiff),
			)

		assertEquals(png, offered.using)
		assertEquals(photoshop, offered.suggested)
		// The usual, but the application's own, three at most.
		assertEquals(listOf(png, jpeg, webp), offered.usual)
		assertEquals(listOf(photoshop, png, jpeg, webp), offered.quick)

		// What is not offered is neither in use, nor suggested, nor usual.
		val strange = filter("Strange", "*.x")

		Offered.of(copy, strange, suggested = strange, usual = listOf(strange)).let {
			assertEquals(photoshop, it.using)
			assertEquals(photoshop, it.suggested)
			assertEquals(listOf(photoshop), it.quick)
		}
		// Another chosen, the suggestion and the usual stay.
		assertEquals(offered.quick, offered.using(jpeg).quick)
	}

	@Test
	fun eachProgramIsKeptToWhatItSavesAs_WithEachSetOfFiltersApart() {
		val saved =
			listOf(
				Duration.ofDays(30) to jpeg,
				Duration.ofDays(20) to jpeg,
				Duration.ofDays(10) to jpeg,
				Duration.ofHours(1) to png,
			).fold(SavedTypes()) { kept, (ago, filter) ->
				kept.saved(painter, Offered.of(copy, filter), now.minus(ago))
			}

		// The last saved as is PNG; the most, JPEG, saved as three times, if not lately.
		assertEquals(png, saved.last(painter, copy))
		assertEquals(listOf(jpeg, png), saved.most(painter, copy, now).take(2))

		// The same filters in another order are the same set.
		assertEquals(png, saved.last(painter, copy.reversed()))
		// Another set of filters ("Save as": its own format alone, and every file) is apart; so is another program.
		assertNull(saved.last(painter, listOf(photoshop, all)))
		assertNull(saved.last(other, copy))
		assertNull(saved.last(null, copy))
	}

	@Test
	fun whatIsSavedAsIsKeptInAFile() {
		val saved =
			SavedTypes()
				.saved(painter, Offered.of(copy, png), now)
				.saved(null, Offered.of(copy, jpeg), now.plusSeconds(5))

		val read = (SavedFormat.read(SavedFormat.written(saved)) as Loaded.Read).value

		assertEquals(saved, read)
		assertEquals(png, read.last(painter, copy))
		assertEquals(jpeg, read.last(null, copy))
		// A line that says nothing is left out.
		assertEquals(
			SavedTypes(),
			(SavedFormat.read("nonsense\n".toByteArray()) as Loaded.Read).value,
		)
	}

	@Test
	fun aSaveAnsweredKeepsWhatItWasSavedAs_ButNotAnOpenOrASaveWithNoChoice() {
		val recents = MemoryRecents()
		val saved = Path.of("/home/user/photo.png")

		recents.picked(
			listOf(saved),
			Choosing.SaveAs("photo.png"),
			painter,
			now,
			Offered.of(copy, png),
		)
		assertEquals(png, recents.read().saved.last(painter, copy))

		// An open, and a save offered one filter, choose nothing to keep.
		recents.picked(
			listOf(saved),
			Choosing.OneFile(),
			painter,
			now.plusSeconds(1),
			Offered.of(copy, jpeg),
		)
		recents.picked(
			listOf(saved),
			Choosing.SaveAs("photo.png"),
			other,
			now,
			Offered.of(listOf(png)),
		)
		assertEquals(png, recents.read().saved.last(painter, copy))
		assertNull(recents.read().saved.last(other, listOf(png)))
	}

	@Test
	fun choosingWhatToSaveAsGivesTheNameItsExtension() {
		val saving =
			Fixtures.picker(
				Choosing.SaveAs("photo.psd"),
				filters = copy,
			)

		val asPng = after(saving, BrowserEvent.Filtered(png))

		assertEquals(png, asPng.typeFilter)
		assertEquals("photo.png", asPng.nameField)
		// Every file changes nothing of the name; neither does a filter not offered.
		assertEquals("photo.png", after(asPng, BrowserEvent.Filtered(all)).nameField)
		assertEquals(
			"photo.png",
			after(asPng, BrowserEvent.Filtered(filter("Strange", "*.x"))).nameField,
		)
		// A picker that opens files keeps what was typed.
		assertEquals(
			"photo.psd",
			after(
				after(Fixtures.picker(filters = copy), BrowserEvent.Named("photo.psd")),
				BrowserEvent.Filtered(png),
			).nameField,
		)
	}
}
