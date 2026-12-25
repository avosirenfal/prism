// The desktop portal as prism speaks to it, declared over the dbus library: the file chooser prism serves, and
// org.freedesktop.FileManager1. (The appearance settings are primelibs' appearance.)
plugins {
	id("prime.kotlin-jvm")
	id("org.jetbrains.kotlin.plugin.serialization")
}

dependencies {
	api("dev.primelibs:dbus")

	testImplementation(libs.kotlinx.coroutines.test)
}

dependencies {
	testImplementation(testFixtures("dev.primelibs:dbus"))
}
