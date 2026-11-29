package prism.browser

import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionTracer
import androidx.compose.runtime.InternalComposeTracingApi
import java.util.concurrent.ConcurrentHashMap

/*
 * What a change composes again, counted: a window that composes far more than it shows changed is slow to answer a
 * key, however little the key changed, and the tests that measure how much is composed say so where it begins to.
 */

/**
 * Prism's composables that ran, each by its name, and how many times: those composed again, and not those skipped
 * because what they were given equalled what they were given last.
 */
data class Composed(
	val counts: Map<String, Int>,
) {
	/** How many times the composable [name] ran: none, where it did not. */
	operator fun get(name: String): Int = counts[name] ?: 0

	/** How many times prism's composables ran, in all. */
	val total: Int get() = counts.values.sum()

	override fun toString(): String =
		counts.entries
			.sortedByDescending {
				it.value
			}.joinToString(", ", "Composed(", ")") { "${it.key} ${it.value}" }
}

/**
 * What of prism's own was composed while [during] ran. Each composable as the Compose compiler makes it says that it
 * runs, after its look at whether it can be skipped and before anything else, to whatever traces compositions: that
 * is what counts here, so nothing is changed in what is counted.
 *
 * The tracer is the whole JVM's, and is put back to none after: tests that measure are not to run at once.
 */
@OptIn(InternalComposeTracingApi::class)
fun <T> composedDuring(during: () -> T): Pair<T, Composed> {
	val counts = ConcurrentHashMap<String, Int>()

	Composer.setTracer(
		object : CompositionTracer {
			override fun isTraceInProgress(): Boolean = true

			override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) {
				// As "prism.browser.EntryRow (view.kt:3020)": prism's, by the last part of its name.
				if (info.startsWith("prism."))
					counts.merge(info.substringBefore(" (").substringAfterLast('.'), 1, Int::plus)
			}

			override fun traceEventEnd() = Unit
		},
	)

	return try {
		during() to Composed(counts.toMap())
	} finally {
		Composer.setTracer(Off)
	}
}

/** Tracing nothing: what the tracer is once a measure is done. */
@OptIn(InternalComposeTracingApi::class)
private object Off : CompositionTracer {
	override fun isTraceInProgress(): Boolean = false

	override fun traceEventStart(key: Int, dirty1: Int, dirty2: Int, info: String) = Unit

	override fun traceEventEnd() = Unit
}
