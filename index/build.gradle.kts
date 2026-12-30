// The index of the files and folders on the machine: how it is read (the scanners), what it skips, how it is held in
// memory and on disk, and how it is searched. Nothing here watches the disk: the watcher is a module of its own, and
// the daemon module runs the two together.
plugins {
	id("prime.values")
}

dependencies {
	api("dev.primelibs:concurrent")
	// The threads a scan in a process that draws windows borrows, so that it and the rest take no more than there are.
	api("dev.primelibs:coroutines")
	api("dev.primelibs:platform")
	api("dev.primelibs:stored")
	api("dev.primelibs:values")
	api("dev.primelibs:linux")
	// macOS's volumes (getfsstat) and their ids, for the index on a Mac.
	implementation("dev.primelibs:macos")
	// What is kept in files (the usage, what is kept of unmounted file systems), and state shared between threads.
	api(project(":shared"))
	// The search language's grammar is made of these.
	api("dev.primelibs:parsing")
	// zstd, for the index's file: the JNI binding, which carries the native library for each platform in its jar.
	implementation(libs.zstd)
}

tasks.test {
	// `-Pindex.benchmark=N` runs the search benchmark over a made-up index of N entries, which is otherwise skipped.
	providers.gradleProperty("index.benchmark").orNull?.let {
		systemProperty("index.benchmark", it)
	}
	// `-Pparser.seed=N -Pparser.texts=N` has the parser's fuzzing read other random texts, and more of them.
	for (property in listOf("parser.seed", "parser.texts"))
		providers.gradleProperty(property).orNull?.let { systemProperty(property, it) }
}
