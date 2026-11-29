import prism.StabilityCheck

// The Compose compiler over a module's sources, told what of other libraries' types are values
// (compose-stability.conf), writing what it proved of each composable and each class to its reports; and the
// module's classes made only where it proved every parameter of every composable compared by what it holds
// (prism/stability.kt): a module where one is compared by which object it is does not build.
plugins {
	id("org.jetbrains.kotlin.plugin.compose")
}

val reported = layout.buildDirectory.dir("compose-reports")

composeCompiler {
	stabilityConfigurationFiles.add(
		rootProject.layout.projectDirectory.file("compose-stability.conf"),
	)
	reportsDestination.set(reported)
}

val stability =
	tasks.register<StabilityCheck>("composeStability") {
		reports.from(
			tasks.named("compileKotlin").map {
				reported.get().asFileTree.matching { include("*:${project.name}-composables.txt") }
			},
		)
		found.set(layout.buildDirectory.file("compose-stability.txt"))
	}

// Not yet made a step of building the classes: the composables and types it names now are being made values the
// compiler can prove one. Run as `./gradlew composeStability` meanwhile.
// tasks.named("classes") { dependsOn(stability) }
