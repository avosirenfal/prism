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
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import prism.browser.BrowserTheme
import prism.preferences.Preferences
import prism.preferences.Theme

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
		val darkened = Settings(base).copy(theme = Theme.Dark)
		val launcherDarkened = LauncherSettings(base).copy(theme = Theme.Dark)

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
				BrowserTheme {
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
			assertEquals(Theme.Dark, settings.theme)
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
				BrowserTheme {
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
}
