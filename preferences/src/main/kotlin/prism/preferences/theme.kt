package prism.preferences

import kotlinx.serialization.Serializable
import prism.platform.Os

/**
 * Which palette every window is drawn in: the light one, the dark one, or whichever the desktop's colour scheme asks
 * for, followed as it changes ([Auto]). [word] is how a command line says it (`--theme`), [label] how the preferences
 * do.
 */
@Serializable
enum class Theme(
	val word: String,
	val label: String,
) {
	Auto("auto", "Auto"),
	Light("light", "Light"),
	Dark("dark", "Dark"),
	;

	/** This, as it is on [os]: itself where [os] offers it, and light where it does not. */
	fun on(os: Os = Os.current): Theme = takeIf { it in offeredOn(os) } ?: Light

	companion object {
		/**
		 * The themes there are to choose from on [os]: [Auto] only where prism can ask the desktop what it prefers,
		 * which is Linux (the portal's colour scheme) and a Mac (the appearance chosen in System Settings).
		 */
		fun offeredOn(os: Os = Os.current): List<Theme> =
			when (os) {
				Os.Linux, Os.MacOS -> entries
				Os.Windows -> entries - Auto
			}
	}
}
