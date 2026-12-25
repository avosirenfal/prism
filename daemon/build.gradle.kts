// The daemon: the index kept current. A live index (one that can be told to read places again, and that reads the
// places a search asks after that the rules leave out, in memory alone), and the glue that starts the watcher before
// the index is read, so that no change is missed, and makes what it sees in the index.
plugins {
	id("prime.kotlin-jvm")
}

dependencies {
	api("dev.primelibs:concurrent")
	api("dev.primelibs:linux")
	api("dev.primelibs:platform")
	api(project(":index"))
	api(project(":watcher"))
	// FSEvents, which keeps the index current on a Mac.
	implementation("dev.primelibs:macos")
}
