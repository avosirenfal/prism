// What the user has set, the same for every window: the sidebar's pinned places, key and mouse bindings, the terminal.
// Kept in one file, read once and written whole as JSON at each change, which the store hands to every window, so a
// change made in one reaches every other. Nothing of a toolkit or a platform: the daemon holds it, and every window
// it opens is given it.
plugins {
	id("prime.values")
	id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
	// The name of prism, as its folders are named for it.
	implementation(project(":shared"))
	api("dev.primelibs:platform")
	api("dev.primelibs:stored")
	api("dev.primelibs:values")
	api("dev.primelibs:window")
	// The font of each part of a window, how far the wheel scrolls and an order rearranged are the components' own.
	api("dev.primelibs:ui")
	// The theme: light, dark, or the desktop's, as the libraries follow it.
	api("dev.primelibs:appearance")
	api(libs.kotlinx.serialization.json)
	api(libs.kotlinx.coroutines.core)
	// The terminal chosen is the desktop's description of one (prism.desktop.TerminalChoice), written here.
	api(project(":desktop"))
	// What is set of thumbnails: where they are kept, how much may be, and the programs that make them.
	api(project(":thumbnails"))
}
