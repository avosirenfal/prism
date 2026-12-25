// The desktop prism runs on, behind interfaces a platform implements: what type a file is (MIME), which applications
// open which types and which is the default, opening files and folders with them as processes of their own, the
// terminal, the well-known folders and drives, and what a file's properties are. Linux's is freedesktop.org's
// (shared-mime-info, desktop entries, mimeapps.list); macOS's is Launch Services' and uniform types'; Windows' is
// still to add.
plugins {
	id("prime.values")
}

dependencies {
	// The name of prism, as its folders are named for it.
	implementation(project(":shared"))
	api("dev.primelibs:concurrent")
	api("dev.primelibs:stored")
	api("dev.primelibs:values")
	// Which platform this is, and so which desktop; and the XDG Base Directory folders freedesktop's is under.
	api("dev.primelibs:platform")
	// statx(2), for when a file was made, which the JVM does not say on Linux.
	implementation("dev.primelibs:linux")
	// macOS's own: uniform types, Launch Services, NSWorkspace, the system's trash, the volumes.
	implementation("dev.primelibs:macos")
	// What the system's own maker of pictures is to the thumbnails: Quick Look, on a Mac.
	api(project(":thumbnails"))
	// `zfs list -j`, read for what each dataset holds.
	implementation(libs.kotlinx.serialization.json)
}
