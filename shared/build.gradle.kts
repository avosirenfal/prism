// What prism's modules share that is prism's own: its name, as its folders are named for it (program.kt), and how
// often and how lately a thing was used (frecency.kt: Used, Uses), which the index, the browser, the launcher and
// the thumbnails each keep of what is theirs. State shared between threads, values kept in files and the immutable
// collections' serializers, which were here, are the libraries' now (primelibs' concurrent, stored and values).
plugins {
	id("prime.values")
}

dependencies {
	api(libs.kotlinx.collections.immutable)
	// A program's name (Program), and the format a file of uses is written in (Format).
	api("dev.primelibs:platform")
	api("dev.primelibs:stored")
}
