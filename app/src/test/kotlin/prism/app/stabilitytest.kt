package prism.app

import org.junit.jupiter.api.Test
import prime.values.Stability

/**
 * What the Compose compiler proved of what prism's composables are given, and the libraries' it is drawn with: no
 * composable is given anything it compares by which object it is rather than by what it holds, and what is said to
 * be a value or a handle is one ([Stability], which says how each is read from the compiled classes). The classes
 * read are every module's the app is made of, so this one test is the whole program's.
 */
class StabilityTest {
	@Test
	fun everyComposableIsGivenValues() = Stability(listOf("prism.", "prime.")).check()
}
