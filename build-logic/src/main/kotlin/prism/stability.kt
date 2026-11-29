package prism

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/*
 * What the Compose compiler proved of each composable's parameters, read from its reports, and a build that fails
 * where it proved too little. A composable is skipped where what it is given equals what it was given last; that is
 * asked of each parameter with `equals` where the compiler proved the parameter's type stable (a value, compared by
 * what it holds), and with `===` where it did not (compared by which object it is). A value of the second kind worked
 * out afresh, equal to the last but another object, composes the composable again every time: a heading for every
 * change to the window, a row for every key. So no composable of prism's is to have a parameter of the second kind.
 */

/**
 * A parameter of a composable that Compose does not compare by what it holds: of a [type], as the report writes it,
 * that the compiler did not prove stable, whether it proved it unstable or could not tell.
 */
data class IdentityCompared(
	val composable: String,
	val parameter: String,
	val type: String,
) {
	override fun toString(): String = "$composable($parameter: $type)"
}

/** A composable's heading in the report: what Compose can do with it, and its name. */
private val HEADING = Regex("""^(.*) fun ([\w.]+)\($""")

/** A parameter's line: what the compiler proved of it (`stable`, `unstable`, `unused`, or nothing), its name and type. */
private val PARAMETER = Regex("""^ {2}(?:(\w+) )?(\w+): (.*)$""")

/**
 * The parameters not compared by what they hold, of the composables Compose can skip, in a compiler's report of
 * composables (`*-composables.txt`). Those it cannot skip (one that returns a value, or a modifier's factory) are
 * composed whenever whatever calls them is, whatever they are given, and none of theirs is counted; nor is one that
 * is never read.
 *
 * The report gives each composable as its heading (`restartable skippable … fun prism.browser.Row(`), a line for each
 * parameter (`  unstable home: Path`), and a line of its own, `)`.
 */
fun identityCompared(report: String): List<IdentityCompared> =
	report.split("\n)").flatMap { declared ->
		val lines = declared.trim('\n').lines()
		val heading = HEADING.find(lines.first())

		if (heading == null || "skippable" !in heading.groupValues[1].split(' '))
			emptyList()
		else
			lines
				.drop(1)
				.mapNotNull(PARAMETER::find)
				.filter { it.groupValues[1] !in setOf("stable", "unused") }
				.map {
					IdentityCompared(
						heading.groupValues[2],
						it.groupValues[2],
						it.groupValues[3],
					)
				}
	}

/**
 * Fails where a composable of this module's has a parameter compared by which object it is ([identityCompared]),
 * naming each. What mends one is the type made a value the compiler can prove one: of vals that are themselves values;
 * where a type is not prism's, it is named in `compose-stability.conf` once it is known to be one.
 */
@CacheableTask
abstract class StabilityCheck : DefaultTask() {
	/** The compiler's reports of this module's composables. */
	@get:InputFiles
	@get:PathSensitive(PathSensitivity.NAME_ONLY)
	abstract val reports: ConfigurableFileCollection

	/** What was found: nothing, where the build goes on. */
	@get:OutputFile
	abstract val found: RegularFileProperty

	@TaskAction
	fun check() {
		val compared =
			reports.files
				.sortedBy {
					it.name
				}.flatMap { identityCompared(it.readText()) }

		found.get().asFile.writeText(compared.joinToString("\n"))
		if (compared.isNotEmpty())
			throw GradleException(
				"Compose compares these by which object each is, not by what it holds, so an equal one made " +
					"afresh composes again (see compose-stability.conf):\n" +
					compared.joinToString("\n") { "  $it" },
			)
	}
}
