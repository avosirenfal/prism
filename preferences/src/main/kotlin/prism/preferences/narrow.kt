package prism.preferences

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import prime.values.Value

/*
 * What a window does about being narrow. Its sidebar closes on its own once the window is too narrow for both it
 * and the listing ([SidebarCollapse]), and opens again as the window widens, until the user closes or opens it
 * themselves: from then on that window's is as they left it, whatever its width. The buttons at the end of its
 * toolbar are put away under one, in a menu, once there is no room for them beside the path; or always, where the
 * user asks ([Preferences.compactActions]).
 */

/** When a window's sidebar closes on its own, where the user has not opened or closed it there themselves. */
@Serializable
@Value
sealed interface SidebarCollapse {
	/** Whether a sidebar [sidebar] wide closes on its own in a window [window] wide: both in the same units. */
	fun collapses(window: Float, sidebar: Float): Boolean

	/** Never: the sidebar is as wide as it is, in any window. */
	@Serializable
	@SerialName("never")
	data object Never : SidebarCollapse {
		override fun collapses(window: Float, sidebar: Float): Boolean = false
	}

	/** Once the window is narrower than [pixels]. */
	@Serializable
	@SerialName("narrower")
	data class Narrower(
		val pixels: Int = USUAL,
	) : SidebarCollapse {
		override fun collapses(window: Float, sidebar: Float): Boolean =
			window < pixels.coerceIn(SMALLEST, LARGEST)

		companion object {
			const val USUAL = 720
			const val SMALLEST = 200
			const val LARGEST = 4000

			/** How far one step of what sets it goes. */
			const val STEP = 20
		}
	}

	/** Once the sidebar would be [percent] hundredths of the window's width, or more. */
	@Serializable
	@SerialName("share")
	data class Share(
		val percent: Int = USUAL,
	) : SidebarCollapse {
		override fun collapses(window: Float, sidebar: Float): Boolean =
			sidebar >= window * percent.coerceIn(SMALLEST, LARGEST) / 100f

		companion object {
			const val USUAL = 25
			const val SMALLEST = 5
			const val LARGEST = 90
			const val STEP = 5
		}
	}

	companion object {
		/** As prism has it until the user says otherwise: closed once it would be a quarter of the window. */
		val DEFAULT: SidebarCollapse = Share()
	}
}
