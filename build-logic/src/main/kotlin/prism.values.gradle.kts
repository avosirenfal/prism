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

// The tests are compiled by it too, and need it the same way.
dependencies {
	compileOnly(libs.library("compose-runtime"))
	testCompileOnly(libs.library("compose-runtime"))
}
