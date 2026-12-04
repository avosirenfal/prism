package prism.browser

import androidx.compose.runtime.Immutable
import java.security.MessageDigest
import java.time.Instant
import prism.preferences.AppKey
import prism.shared.Format
import prism.shared.Used
import prism.shared.Uses
import prism.shared.mapped

/*
 * What each program saves as: of the filters a program offers a save with, the one in use as it saved, kept by how
 * often and how lately ([Uses]). A program offers the same filters for the same kind of save and others for another
 * (a painting program's "Save as" offers its own format alone; its "Save a copy", every picture), so what it saves as
 * is kept apart for each set of filters it offers, told by a digest of their patterns. A save that offers that set
 * again opens on what was saved as last ([SavedTypes.last]), and offers what is saved as most ([SavedTypes.most]).
 */

/** A digest of [text]: short, and the same wherever and whenever it is made. */
private fun digestOf(text: String): String =
	MessageDigest
		.getInstance("SHA-256")
		.digest(text.encodeToByteArray())
		.take(8)
		.joinToString("") { "%02x".format(it) }

/** What a digest is written as: sixteen hexadecimal digits. */
private val DIGEST = Regex("[0-9a-f]{16}")

/**
 * A set of filters a program offers, told from any other by their patterns (`*.png`), whatever the filters are called
 * and in whatever order: the same set is the same, offered again.
 */
@JvmInline
value class FilterSet private constructor(
	val digest: String,
) {
	companion object {
		fun of(filters: List<TypeFilter>): FilterSet =
			FilterSet(
				digestOf(
					filters
						.flatMap { filter -> filter.patterns.map(String::lowercase) }
						.distinct()
						.sorted()
						.joinToString("\n"),
				),
			)

		/** One written as [digest]; none, where that is not a digest. */
		fun read(digest: String): FilterSet? = digest.takeIf(DIGEST::matches)?.let(::FilterSet)
	}
}

/** One filter of a set, told from the others by what it is called and its patterns. */
@JvmInline
value class FilterId private constructor(
	val digest: String,
) {
	companion object {
		fun of(filter: TypeFilter): FilterId =
			FilterId(digestOf((listOf(filter.label) + filter.patterns).joinToString("\n")))

		/** One written as [digest]; none, where that is not a digest. */
		fun read(digest: String): FilterId? = digest.takeIf(DIGEST::matches)?.let(::FilterId)
	}
}

/** That [app] (where it could be told) saved as [filter], offered [offered]. */
data class SavedAs(
	val app: AppKey?,
	val offered: FilterSet,
	val filter: FilterId,
)

/** How much each program has saved as each filter of each set it offers. A value: a save makes another. */
@Immutable
data class SavedTypes(
	val uses: Uses<SavedAs> = Uses(),
) {
	/** Which of [filters] [app] last saved as, with those offered; none, where it has not. */
	fun last(app: AppKey?, filters: List<TypeFilter>): TypeFilter? =
		saved(app, filters).maxByOrNull { (_, used) -> used.at }?.first

	/** Those of [filters] [app] has saved as, with those offered, the most saved as first, as of [now]. */
	fun most(app: AppKey?, filters: List<TypeFilter>, now: Instant): List<TypeFilter> =
		saved(app, filters)
			.sortedByDescending { (_, used) -> used.weightAt(now) }
			.map { it.first }

	/** These, with [app] having saved as the filter [offered] has in use, [at]; no more than [MOST] are kept. */
	fun saved(app: AppKey?, offered: Offered, at: Instant): SavedTypes =
		SavedTypes(
			uses
				.used(SavedAs(app, FilterSet.of(offered.filters), FilterId.of(offered.using)), at)
				.capped(MOST, at),
		)

	/** Each of [filters] [app] has saved as, with those offered, and how. */
	private fun saved(
		app: AppKey?,
		filters: List<TypeFilter>,
	): List<Pair<TypeFilter, Used>> {
		val set = FilterSet.of(filters)

		return filters.mapNotNull { filter ->
			uses.uses[SavedAs(app, set, FilterId.of(filter))]?.let { filter to it }
		}
	}

	companion object {
		/** How many are kept, of every program's every set ([Uses.capped]). */
		const val MOST = 1_000
	}
}

/**
 * What each program saved as, as a file ([Uses.format]): each by the program (nothing, for one nobody could tell), the
 * digest of the set of filters it offered, and that of the filter, between tabs.
 */
val SavedFormat: Format<SavedTypes> =
	Uses
		.format(
			read = { text ->
				val (app, set, filter) = (text.split('\t', limit = 3) + listOf("", "", "")).take(3)
				val offered = FilterSet.read(set)
				val saved = FilterId.read(filter)

				if (offered == null || saved == null)
					null
				else
					SavedAs(AppKey.of(app), offered, saved)
			},
			written = { "${it.app?.id.orEmpty()}\t${it.offered.digest}\t${it.filter.digest}" },
		).mapped(::SavedTypes, SavedTypes::uses)
