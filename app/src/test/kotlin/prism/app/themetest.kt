package prism.app

import java.io.ByteArrayInputStream
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.appearance.Appearance
import prime.appearance.ColorScheme
import prime.appearance.SettingChanged
import prime.appearance.Settings
import prime.appearance.Theme
import prime.dbus.Answer
import prime.dbus.PrivateBus
import prime.dbus.Variant
import prime.dbus.method
import prime.dbus.orThrow
import prime.platform.Os
import prime.ui.Palette
import prime.ui.reading
import prime.ui.renderedPng
import prism.browser.Choosing
import prism.browser.pickerOf
import prism.browser.renderedPng
import prism.preferences.MemoryPreferences
import prism.preferences.NamedTheme
import prism.preferences.Preferences
import prism.preferences.ThemeName
import prism.preferences.ThemeStore
import prism.preferences.ToneThemes

@Serializable
data class NameRequest(
	val name: String,
	val flags: UInt,
)

private val requestName =
	method<NameRequest, UInt>(
		"org.freedesktop.DBus",
		"/org/freedesktop/DBus",
		"org.freedesktop.DBus",
		"RequestName",
	)

/**
 * The picker's palette from the theme the preferences name and from the desktop's colour scheme: the whole way from a
 * portal on a bus to the picture the picker draws (the rule, and following it, are the libraries': prime.appearance). The portal is one of the test's own, on a private bus. Self-skips without dbus-daemon.
 */
class ThemeTest {
	@TempDir
	lateinit var folder: Path

	/** No theme of the user's: prism's own are all there are. */
	private val none = ThemeStore.inMemory()

	@Test
	fun theThemeSetInThePreferencesIsFollowedAsItChangesUnlessOneIsNamed() {
		val preferences = MemoryPreferences(Preferences(theme = Theme.Dark))

		Appearance.follow(themeOf(null, preferences), emptyMap()).use { appearance ->
			assertEquals(Palette.Dark, appearance.opening(preferences, none))

			runBlocking {
				withTimeout(30.seconds) {
					val palettes = appearance.palettes(preferences, none)

					preferences.update { copy(theme = Theme.Light) }
					palettes.first { it == Palette.Light }
					// Following a desktop that says nothing is light, and so no change; dark again is one.
					preferences.update { copy(theme = Theme.Auto) }
					preferences.update { copy(theme = Theme.Dark) }
					palettes.first { it == Palette.Dark }
				}
			}
		}

		// A theme named on the command line is the one, whatever the preferences say.
		Appearance.follow(themeOf(Theme.Light, preferences), emptyMap()).use {
			assertEquals(Palette.Light, it.opening(preferences, none))
		}
	}

	@Test
	fun aToneIsDrawnInTheThemeChosenForIt_AsItIsChosenAndChanged_AndInOneBeingTriedWhileItIs() {
		val dusk = Palette.Dark.reading(mapOf("Accent" to "#aa5500"))
		val later = dusk.reading(mapOf("Text" to "#ffffff"))
		val tried = Palette.Light.reading(mapOf("Window" to "#102030"))
		val made = ThemeStore.inMemory(listOf(NamedTheme(ThemeName("Dusk"), dusk)))

		val preferences =
			MemoryPreferences(
				Preferences(theme = Theme.Dark, themes = ToneThemes(dark = ThemeName("Dusk"))),
			)

		Appearance.follow(themeOf(null, preferences), emptyMap()).use { appearance ->
			assertEquals(dusk, appearance.opening(preferences, made))

			runBlocking {
				withTimeout(30.seconds) {
					val palettes = appearance.palettes(preferences, made)

					// The theme changed and applied is what is drawn; one tried is, whatever is chosen, while it is.
					made.write(listOf(NamedTheme(ThemeName("Dusk"), later)))
					palettes.first { it == later }
					made.tried.value = tried
					palettes.first { it == tried }
					made.tried.value = null
					palettes.first { it == later }
					// Another chosen for the tone, and the light tone's own.
					preferences.update { copy(themes = ToneThemes()) }
					palettes.first { it == Palette.Dark }
					preferences.update {
						copy(theme = Theme.Light, themes = ToneThemes(light = ThemeName("Dusk")))
					}
					palettes.first { it == later }
				}
			}
		}
	}

	@Test
	fun thePickerOpensInTheDesktopsSchemeAndFollowsItsChanges() {
		PrivateBus.start().use { bus ->
			runBlocking {
				withTimeout(30.seconds) {
					bus.connect().use { portal ->
						assertEquals(
							1u,
							portal.call(requestName, NameRequest(Settings.DESKTOP, 0u)).orThrow(),
						)
						portal.serve(Settings.readColorScheme) {
							Answer.Returned(Variant(ColorScheme.PreferDark))
						}

						Appearance
							.follow(
								flowOf(Theme.Auto),
								mapOf("DBUS_SESSION_BUS_ADDRESS" to bus.address),
							).use { appearance ->
								val preferencesOf = MemoryPreferences()

								// What the window opens in, and the picture it draws: the window's own background is dark.
								assertEquals(Palette.Dark, appearance.opening(preferencesOf, none))
								assertEquals(
									Palette.Dark.window.toArgb(),
									cornerOf(appearance.opening(preferencesOf, none)),
								)

								// The user changes their preference; the window follows. (The changes replay the latest, so
								// the light scheme is waited for as such: it may arrive before the waiting starts.)

								portal
									.emit(
										Settings.colorSchemeChanged,
										SettingChanged(
											Settings.APPEARANCE,
											Settings.COLOR_SCHEME,
											Variant(ColorScheme.PreferLight),
										),
									).orThrow()
								appearance.palettes(preferencesOf, none).first { it == Palette.Light }
							}
					}
				}
			}
		}
	}

	/** The colour of the top-left corner of the picker drawn over [folder] in [palette]: the window's background. */
	private fun cornerOf(palette: Palette): Int {
		val png =
			renderedPng(pickerOf(folder, Choosing.OneFile(null), home = folder), 400, 300, palette)

		return ImageIO.read(ByteArrayInputStream(png)).getRGB(2, 2)
	}

	private fun androidx.compose.ui.graphics.Color.toArgb(): Int =
		(
			((alpha * 255).toInt() shl 24) or ((red * 255).toInt() shl 16) or
				((green * 255).toInt() shl 8) or
				(blue * 255).toInt()
		)
}
