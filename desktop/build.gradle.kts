// The desktop prism runs on, behind interfaces a platform implements: what type a file is (MIME), which applications
// open which types and which is the default, opening files and folders with them as processes of their own, the
// terminal, the well-known folders and drives, and what a file's properties are. Linux's is freedesktop.org's
// (shared-mime-info, desktop entries, mimeapps.list); macOS's is Launch Services' and uniform types'; Windows' is
// still to add.
plugins {
	id("prime.values")
	id("org.jetbrains.kotlin.plugin.serialization")
}

tasks.test {
	// `-Pdrives.bus=ADDRESS -Pdrives.device=/dev/loopN` run the volumes against a real UDisks2 on a loop device:
	// what tools/drives/check.sh starts and passes. Without them that test is skipped.
	for (name in listOf("drives.bus", "drives.device"))
		providers.gradleProperty(name).orNull?.let { systemProperty("prism.$name", it) }
}

dependencies {
	// The name of prism, as its folders are named for it.
	implementation(project(":shared"))
	api("dev.primelibs:concurrent")
	// The pool the machine's background work is done on, and failures caught where being cancelled is not one.
	implementation("dev.primelibs:coroutines")
	api("dev.primelibs:stored")
	api("dev.primelibs:values")
	// Which platform this is, and so which desktop; and the XDG Base Directory folders freedesktop's is under.
	api("dev.primelibs:platform")
	// statx(2), for when a file was made, which the JVM does not say on Linux.
	implementation("dev.primelibs:linux")
	// UDisks2, which mounts, ejects and formats for every Linux desktop, asked over the system bus.
	implementation("dev.primelibs:dbus")
	// macOS's own: uniform types, Launch Services, NSWorkspace, the system's trash, the volumes.
	implementation("dev.primelibs:macos")
	// What the system's own maker of pictures is to the thumbnails: Quick Look, on a Mac.
	api(project(":thumbnails"))
	// `zfs list -j`, read for what each dataset holds.
	implementation(libs.kotlinx.serialization.json)

	testImplementation(libs.kotlinx.coroutines.test)
	// A bus of the tests' own, for a UDisks2 of the tests' own to answer on.
	testImplementation(testFixtures("dev.primelibs:dbus"))
}
