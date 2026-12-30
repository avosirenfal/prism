// Browsing files, as the file picker and the explorer both do: an immutable model of what is shown, a pure reducer
// from one state to the next, a composable view of it, and a session that runs the effects the reducer asks for
// against a disk (browser.source), an index, and the desktop.
plugins {
	id("prime.compose")
	`java-test-fixtures`
}

tasks.test {
	// `-Pbrowser.screenshots=DIR` has the screenshot tests write their renders there.
	providers.gradleProperty("browser.screenshots").orNull?.let {
		systemProperty("browser.screenshots", it)
	}
	// `-Pbrowser.display` runs the tests that need real windows on a display (a drag from one to another), which the
	// rest, drawn headless, do not: run under one, as `xvfb-run ./gradlew :browser:test -Pbrowser.display`.
	if (providers.gradleProperty("browser.display").isPresent) {
		systemProperty("browser.display", "true")
		// The display is this run's, read as an input: the environment a task was first configured with is otherwise
		// kept with the configuration, and would name a display that is gone.
		for (name in listOf("DISPLAY", "XAUTHORITY", "WAYLAND_DISPLAY"))
			providers.environmentVariable(name).orNull?.let { environment(name, it) }
	}
}

dependencies {
	// How often and how lately a thing was used (Uses), which is prism's own.
	api(project(":shared"))
	api("dev.primelibs:concurrent")
	api("dev.primelibs:coroutines")
	api("dev.primelibs:linux")
	api("dev.primelibs:platform")
	api("dev.primelibs:stored")
	api("dev.primelibs:values")
	// The index the picker searches (Ctrl+Shift+F), and its search language.
	api(project(":index"))
	// The desktop's file types, applications and places, and the user's preferences (pins, bindings).
	api(project(":desktop"))
	api(project(":preferences"))
	// Rich text, as a page or a document copied puts it on the clipboard, written as Markdown or plain text: what
	// "Paste as file" saves it as.
	implementation(project(":markup"))
	// FSEvents, which says what changed in a folder shown on a Mac (the JVM's watcher there only polls).
	implementation("dev.primelibs:macos")
	// Native functions as typed Kotlin functions: libX11's.
	implementation("dev.primelibs:ffi")
	// A session's states and outcome are coroutines' flows and deferreds.
	api(libs.kotlinx.coroutines.core)
	// The windows the browser is drawn in, and their clipboard and drag and drop: SDL's, native on every platform.
	api("dev.primelibs:window")
	api("dev.primelibs:ui")
	// Chords, and what each is bound to, as the libraries keep them; the browser's own actions are bound with them.
	api("dev.primelibs:keys")

	// Compose's own test harness: the picker composed headless, and pressed and typed at as a user would.
	@OptIn(org.jetbrains.compose.ExperimentalComposeLibrary::class)
	testImplementation(compose.uiTest)
	// The test fixtures count what is composed again (composed.kt), for this module's tests, the explorer's and the
	// launcher's.
	// What was composed is counted by the components' own counter, over prism's composables and theirs.
	testFixturesApi(testFixtures("dev.primelibs:ui"))
	testFixturesImplementation(compose.runtime)
}
