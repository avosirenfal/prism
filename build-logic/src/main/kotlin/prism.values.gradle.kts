import org.gradle.api.artifacts.ExternalModuleDependency
import org.gradle.api.artifacts.MinimalExternalModuleDependency
import prism.libs

// A module of values that windows show, and that draws nothing itself: the preferences, the index's rules and
// queries, the desktop's applications. The Compose compiler is run over it all the same, so that what it proves of
// each class (a value, of vals that are values) is known to the windows that show one, and is not taken on trust. Its
// runtime is needed only to compile: what the compiler adds to the classes is annotations and fields of its own, and
// nothing is called, so the daemon and the command line run without it.
plugins {
	id("prism.kotlin-jvm")
	id("prism.compose-stability")
}

// The runtime's classes alone, and none of what it depends on: the compiler needs them to run, and nothing here uses
// the runtime itself. Taking what it depends on would take the versions it asks for (an older kotlinx-coroutines), not
// the ones prism builds with, which a module of no dependencies of its own would then be built against; and the Nix
// build's lock holds only those. The tests are compiled by it too, and need the same.
dependencies {
	for (compiled in listOf("compileOnly", "testCompileOnly"))
		for (runtime in listOf("compose-runtime", "compose-runtime-annotation"))
			addProvider<MinimalExternalModuleDependency, ExternalModuleDependency>(
				compiled,
				libs.library(runtime),
			) {
				isTransitive = false
			}
}
