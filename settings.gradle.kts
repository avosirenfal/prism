pluginManagement {
	// The build's conventions are the libraries' (prime.kotlin-jvm and friends, primelibs' build-logic). Where the
	// libraries are is said once more below: this block is read before the rest of the script, and sees nothing of it.
	includeBuild(
		providers.environmentVariable("PRIMELIBS").getOrElse("../primelibs") + "/build-logic",
	)
	repositories {
		// Google's mirror of Maven Central first: the same artifacts, served from its CDN. Then Google's own
		// repository, and Maven Central itself last, for anything the mirror has not caught up with: Maven Central
		// limits how often it is asked, and refuses (429) a build that asks it for everything. Keep in step with
		// dependencyResolutionManagement below: a settings script cannot share a repository list with its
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

// The libraries prism is built on (its windows, the kernel and the desktop as typed Kotlin, its command line, what
// it keeps in files): the revision the flake pins, in the copy its development shell and its package make
// ($PRIMELIBS, flake.nix and nix/package.nix), or a checkout beside this one. They are built from source with
// prism, and asked for by name (`dev.primelibs:window`).
val primelibs = providers.environmentVariable("PRIMELIBS").getOrElse("../primelibs")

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
	versionCatalogs {
		create("libs") {
			// The libraries' versions of Kotlin, Compose and the rest are prism's: one build, one of each.
			from(files("$primelibs/gradle/libs.versions.toml"))
			// What prism alone uses: the index's blocks are compressed with zstd.
			library("zstd", "com.github.luben:zstd-jni:1.5.7-24")
		}
	}
}

rootProject.name = "prism"

includeBuild(primelibs)

include(
	":client",
	":shared",
	":markup",
	":calc",
	":portal",
	":probe",
	":index",
	":watcher",
	":thumbnails",
	":daemon",
	":preferences",
	":desktop",
	":browser",
	":launcher",
	":explorer",
	":app",
)
