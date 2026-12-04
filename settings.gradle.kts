pluginManagement {
	// The build's conventions and the plugins they bring (see build-logic/build.gradle.kts).
	includeBuild("build-logic")
	repositories {
		// Google's mirror of Maven Central first: the same artifacts, served from its CDN. Then Google's own
		// repository, and Maven Central itself last, for anything the mirror has not caught up with: Maven Central
		// limits how often it is asked, and refuses (429) a build that asks it for everything. Keep in step with dependencyResolutionManagement
		// below and build-logic/settings.gradle.kts: a settings script cannot share a repository list with its
		// pluginManagement block.
		maven("https://maven-central.storage-download.googleapis.com/maven2/") {
			name = "GoogleMavenCentralMirror"
		}
		gradlePluginPortal()
		google()
		mavenCentral()
	}
}

plugins {
	// Provisions the JDK the modules compile for (libs.versions.toml: jdk) when none is installed. A settings
	// plugin cannot take its version from the catalog, so it is the one version that lives here.
	id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
	// Every module resolves from these and only these: a repositories block in a module script fails the build.
	repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
	repositories {
		maven("https://maven-central.storage-download.googleapis.com/maven2/") {
			name = "GoogleMavenCentralMirror"
		}
		google()
		mavenCentral()
	}
}

rootProject.name = "prism"

include(
	":cli",
	":client",
	":ffi",
	":linux",
	":macos",
	":platform",
	":shared",
	":parsing",
	":markup",
	":calc",
	":ebpf",
	":ebpf-loader",
	":dbus",
	":portal",
	":probe",
	":index",
	":watcher",
	":thumbnails",
	":daemon",
	":preferences",
	":window",
	":desktop",
	":browser",
	":launcher",
	":explorer",
	":app",
	":ktlint-rules",
)
