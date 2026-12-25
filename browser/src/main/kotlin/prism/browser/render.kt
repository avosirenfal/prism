package prism.browser

import prime.ui.Palette
import prime.ui.renderedPng

/**
 * [state] drawn headless at [width] by [height] pixels in [palette], as a PNG: what the screenshot test and
 * `prism snapshot` look at, so the picker can be seen without a display. [scale] is the display's density (2 for
 * a picture a person will look at on a high-density screen). It is drawn as the libraries draw anything headless
 * (prime.ui's `renderedPng`): on a thread of its own, the scene's effects with it.
 */
fun renderedPng(
	state: BrowserState,
	width: Int,
	height: Int,
	palette: Palette = Palette.Light,
	scale: Float = 1f,
): ByteArray = renderedPng(width, height, palette, scale) { FileBrowser(state) }
