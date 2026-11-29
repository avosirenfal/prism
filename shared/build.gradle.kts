// What is shared, and how it stays whole: state shared between threads, reached only under its lock (Guarded and its
// kin), and state shared between runs and processes, a value kept in a file that is only ever read, changed and
// written as one step (Stored). A module of its own because every module that keeps a file or shares state between
// threads needs it, and it is about neither Linux nor any one of them: it depends on nothing but coroutines, for the
// state a stored value is handed to its readers as. And the immutable collections every value of prism's is made of,
// with how each is written by kotlinx.serialization (immutables.kt): every module has them through this one.
plugins {
	id("prism.values")
}

dependencies {
	api(libs.kotlinx.coroutines.core)
	api(libs.kotlinx.collections.immutable)
	api(libs.kotlinx.serialization.core)
	testImplementation(libs.kotlinx.coroutines.test)
}
