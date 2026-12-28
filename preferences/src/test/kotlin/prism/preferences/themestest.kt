package prism.preferences

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.appearance.Tone
import prime.ui.Palette
import prime.ui.reading

/** The themes the user makes: each a file of its own named for it, read as it was written, and chosen by name. */
class ThemesTest {
	@TempDir
	lateinit var folder: Path

	private val dusk =
		NamedTheme(ThemeName("Dusk"), Palette.Dark.reading(mapOf("Accent" to "#aa5500")))

	@Test
	fun aThemeIsAFileNamedForIt_ReadAsWritten_AndDeletedWithIt() {
		val themes = folder.resolve("themes")
		val store = ThemeStore.open(themes)

		assertEquals(emptyList<NamedTheme>(), store.themes.value)
		store.write(listOf(dusk))
		assertTrue(themes.resolve("Dusk.json").readText().contains("\"Accent\": \"#aa5500\""))
		assertEquals(listOf(dusk), ThemeStore.open(themes).themes.value)

		// Called something else, it is another file, and the one it was is gone.
		val dawn = dusk.copy(name = ThemeName("Dawn"))

		store.write(listOf(dawn))
		assertFalse(themes.resolve("Dusk.json").exists())
		assertEquals(listOf(dawn), ThemeStore.open(themes).themes.value)
		store.write(emptyList())
		assertFalse(themes.resolve("Dawn.json").exists())
	}

	@Test
	fun aFileWrittenByHandKeepsPrismsOwnForWhatItLeavesOut_AndOneThatIsNoThemeIsLeftAlone() {
		val said = mutableListOf<String>()

		folder.createDirectories()
		folder
			.resolve(
				"Mine.json",
			).writeText("""{"dark": true, "colours": {"Text": "#ffffff", "Nothing": "#000"}}""")
		folder.resolve("Light.json").writeText("""{"dark": false}""")
		folder.resolve("Broken.json").writeText("not json")

		val read = ThemeStore.open(folder, said::add).themes.value

		assertEquals(
			listOf(
				NamedTheme(ThemeName("Mine"), Palette.Dark.reading(mapOf("Text" to "#ffffff"))),
			),
			read,
		)
		assertEquals(2, said.size)
		assertTrue(folder.resolve("Broken.json").exists())
	}

	@Test
	fun aToneIsDrawnInTheThemeChosenForIt_AndInPrismsOwnWhereThatIsGone() {
		val chosen = ToneThemes(light = ThemeName("dusk"), dark = ThemeName("Gone"))

		assertEquals(dusk.palette, paletteOf(Tone.Light, chosen, listOf(dusk)))
		assertEquals(Palette.Dark, paletteOf(Tone.Dark, chosen, listOf(dusk)))
		assertEquals(Palette.Light, paletteOf(Tone.Light, ToneThemes(), listOf(dusk)))
		// Either of prism's own can be the one for either tone.
		assertEquals(
			Palette.Dark,
			paletteOf(Tone.Light, ToneThemes(light = ThemeName.DARK), emptyList()),
		)
	}

	@Test
	fun aNameIsAFilesNameAndNoOtherThemes() {
		val others = listOf(ThemeName("Dusk"))

		assertNull(ThemeName("Solarized dark-2").unfit(others))
		listOf(
			"",
			" ",
			"dusk",
			"Light",
			"dark",
			"a/b",
			".hidden",
			" padded",
			"x".repeat(61),
		).forEach {
			assertNotNull(ThemeName(it).unfit(others), it)
		}
	}
}
