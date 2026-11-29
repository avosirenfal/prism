// The Compose compiler over a module's sources, told what of other libraries' types are values
// (compose-stability.conf). What it proves of each composable's parameters is checked over all of prism at once, in
// the compiled classes: the app's StabilityTest.
plugins {
	id("org.jetbrains.kotlin.plugin.compose")
}

composeCompiler {
	stabilityConfigurationFiles.add(
		rootProject.layout.projectDirectory.file("compose-stability.conf"),
	)
}
