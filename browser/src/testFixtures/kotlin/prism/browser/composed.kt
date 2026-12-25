package prism.browser

import prime.ui.Composed
import prime.ui.composedDuring

/**
 * What was composed while [during] ran, of prism's own composables and of the libraries' it is drawn with (prime.ui's
 * count): what a window does again for a change, whoever's part of it that is.
 */
fun <T> composedDuring(during: () -> T): Pair<T, Composed> =
	composedDuring(listOf("prism.", "prime."), during)
