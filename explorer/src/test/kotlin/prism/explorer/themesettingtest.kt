package prism.explorer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import prime.appearance.Theme
import prime.ui.Palette
import prime.ui.PrimeTheme
import prime.ui.renderedPng
import prism.preferences.Preferences

/**
 * The theme, which is one setting chosen in two windows: the preferences' Display page and the launcher's settings.
 * Each writes it where it was changed there, and leaves it as the other wrote it where it was not.
 */
@OptIn(ExperimentalTestApi::class)
class ThemeSettingTest {
	@Test
	fun eachWindowWritesTheThemeOnlyWhereItChangedIt() {
		val base = Preferences.DEFAULT
		val elsewhere = base.copy(theme = Theme.Light)
		val darkened = Settings(base).edit { copy(theme = Theme.Dark) }
		val launcherDarkened = LauncherSettings(base).edit { copy(theme = Theme.Dark) }

		assertEquals(Theme.Auto, base.theme)
		// Changed here, it is written over whatever another window wrote meanwhile; untouched, the other's stands.
		assertEquals(Theme.Dark, darkened.over(elsewhere).theme)
		assertEquals(Theme.Light, Settings(base).over(elsewhere).theme)
		assertEquals(Theme.Dark, launcherDarkened.over(elsewhere).theme)
		assertEquals(Theme.Light, LauncherSettings(base).over(elsewhere).theme)
		// And the launcher's own settings are no part of it.
		assertEquals(base.launcher, launcherDarkened.over(elsewhere).launcher)
	}

	@Test
	fun theDisplayPageChoosesTheTheme() =
		runComposeUiTest {
			var applied = Preferences.DEFAULT
			var settings by mutableStateOf(Settings(applied))

			setContent {
				PrimeTheme {
					SettingsView(
						settings,
						{ settings = it },
						onApply = {
							applied = settings.over(applied)
							settings = settings.applied(applied)
						},
						onClose = {},
					)
				}
			}
			waitForIdle()
			onNodeWithTag("theme:Dark").performClick()
			waitForIdle()
			assertEquals(Theme.Dark, settings.edited.theme)
			// Nothing is written until it is applied.
			assertEquals(Theme.Auto, applied.theme)
			onNodeWithText("Apply").assertIsEnabled().performClick()
			waitForIdle()
			assertEquals(Theme.Dark, applied.theme)
		}

	@Test
	fun theLaunchersSettingsChooseTheSameTheme() =
		runComposeUiTest {
			var applied = Preferences(theme = Theme.Dark)
			var settings by mutableStateOf(LauncherSettings(applied))

			setContent {
				PrimeTheme {
					LauncherSettingsView(
						settings,
						persistentListOf(),
						{ settings = it },
						onApply = {
							applied = settings.over(applied)
							settings = settings.applied(applied)
						},
						onClose = {},
					)
				}
			}
			waitForIdle()
			onNodeWithTag("theme:Light").performClick()
			waitForIdle()
			onNodeWithText("Apply").assertIsEnabled().performClick()
			waitForIdle()
			assertEquals(Theme.Light, applied.theme)
			assertEquals(Preferences.DEFAULT.launcher, applied.launcher)
		}

	/**
	 * The pages that set how every window looks and is scrolled, and the Layout page, drawn headless in both
	 * palettes: with `-Pexplorer.screenshots=DIR`, kept there.
	 */
	@Test
	fun thePagesOfHowWindowsLookDraw() {
		for (page in listOf(Page.Display, Page.Input, Page.Layout))
			for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
				val png =
					renderedPng(980, 1500, palette, scale = 2f) {
						SettingsView(Settings(Preferences.DEFAULT, page = page), {}, {}, {})
					}

				assertTrue(png.size > 10_000, "${page.label}: ${png.size} bytes")
				System.getProperty("explorer.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
					Path
						.of(dir)
						.also { it.createDirectories() }
						.resolve("page-${page.label.lowercase()}-$tone.png")
						.writeBytes(png)
				}
			}
	}
}
