package prism.app

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Instant
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import prism.browser.Asker
import prism.browser.Choosing
import prism.browser.FileKind
import prism.browser.Offered
import prism.browser.Recents
import prism.browser.SavedTypes
import prism.browser.TypeFilter
import prism.browser.titleOf
import prism.desktop.Applications
import prism.desktop.FileTypes
import prism.desktop.MimeType
import prism.explorer.Answered
import prism.explorer.Asking
import prism.portal.AppId
import prism.portal.Asked
import prism.portal.ChooserRequest
import prism.portal.FileFilter
import prism.portal.Parent
import prism.portal.Picked
import prism.portal.initialChoices
import prism.preferences.AppKey
import prism.browser.Outcome as Ended

/*
 * A request of the portal's file chooser as prism's picker answers it (docs/portal.md): what the application asks
 * ([Asked]) made into a picker ([Asking]), and what the picker ends with made into what the portal is answered
 * ([Picked]). Both are plain functions of values, tested as such; the picker's window is the explorer's.
 */

/**
 * The picker [request] asks for, its filters' types made into names by [types]: for [asker], the application that
 * asked, where the portal could tell which, and opening where [startOf] says. A save opens on the filter that program
 * last saved as, offered the same ones ([offeredOf], as of [now]), its name given that filter's extension where that
 * is not the application's own.
 */
fun askingOf(
	request: ChooserRequest,
	types: FileTypes,
	home: Path,
	recents: Recents = Recents(),
	asker: Asker? = null,
	now: Instant = Instant.now(),
): Asking {
	val asked = request.asked
	val (filters, filter) = filtersOf(asked, types)
	val offered =
		offeredOf(asked, filters.map { it.first }, filter, recents.saved, asker?.key, now)

	val choosing =
		when (asked) {
			is Asked.Opening ->
				when {
					asked.directory -> Choosing.Folder()
					asked.multiple -> Choosing.Files()
					else -> Choosing.OneFile()
				}
			is Asked.Saving ->
				Choosing.SaveAs(
					(asked.name ?: asked.file?.fileName?.toString() ?: "").let { name ->
						if (offered.using == offered.suggested)
							name
						else
							offered.named(name, offered.using)
					},
				)
			is Asked.SavingMany -> Choosing.Folder(saving = true)
		}

	// Where the picker opens goes by what kind of file it is for: what the filter in use at first admits.
	val folder = startOf(asked, asker?.key, recents, home, offered.using)

	return Asking(
		title = asked.title.ifBlank { titleOf(choosing) },
		choosing = choosing,
		folder = folder,
		offered = offered,
		acceptLabel = asked.acceptLabel ?: "Save here".takeIf { asked is Asked.SavingMany },
		parent = (request.parent as? Parent.X11)?.window,
		asker = asker,
	)
}

/**
 * The [filters] a picker for [asked] offers, and the one in use as it opens: the one the application [named], or their
 * first. A save offered a choice of them opens instead on the one [app] last saved as, offered the same ones, and
 * offers the application's own and those [app] saves as most ([SavedTypes]) to be chosen at once.
 */
internal fun offeredOf(
	asked: Asked,
	filters: List<TypeFilter>,
	named: TypeFilter?,
	saved: SavedTypes,
	app: AppKey?,
	now: Instant,
): Offered =
	if (asked is Asked.Saving && filters.size > 1)
		Offered.of(
			filters,
			saved.last(app, filters) ?: named,
			suggested = named,
			usual = saved.most(app, filters, now),
		)
	else
		Offered.of(filters, named)

/**
 * The program [app] is, as the portal names it, and as the user does: what its desktop entry among [applications] calls
 * it, and its id where none does; none, where the portal could not tell which.
 */
fun askerOf(app: AppId?, applications: Applications): Asker? =
	AppKey.of(app?.id)?.let { key ->
		Asker(
			key,
			applications.all().firstOrNull { it.id.removeSuffix(".desktop") == key.id }?.name
				?: key.id,
		)
	}

/**
 * Where the picker for [asked] opens: in the folder the application names (the one to show, or the one the file it
 * would save over is in), where that is [there]; otherwise where [app] was last answered from that is still there
 * ([Recents.start]: a picker of files, where a file of the kind it is for ([kindsOf], by [filter], the filter in use
 * at first) was last opened, or saved, by that program, and failing that by any; then in the folder of the file it was
 * last answered with, and failing that the folder it last was; then any program's, the same way; a picker of folders,
 * by the folders alone); and with none of those, at [home].
 */
internal fun startOf(
	asked: Asked,
	app: AppKey?,
	recents: Recents,
	home: Path,
	filter: TypeFilter? = null,
	there: (Path) -> Boolean = { Files.isDirectory(it) },
): Path =
	when (asked) {
		is Asked.Opening -> asked.folder
		is Asked.Saving -> asked.folder ?: asked.file?.parent
		is Asked.SavingMany -> asked.folder
	}?.takeIf(there)
		?: recents.start(
			app,
			picksFiles(asked),
			kindsOf(asked, filter),
			directionOf(asked),
			there,
		)
		?: home

/**
 * What kinds of file [asked] is for, as where such files were last picked goes: a save's, the kind of the name it
 * suggests, or, where that has no extension, what its [filter] admits; an open's, what its [filter] admits. None, for
 * a folder, or several files saved into one.
 */
internal fun kindsOf(asked: Asked, filter: TypeFilter?): Set<FileKind> {
	val admitted = filter?.patterns?.let(FileKind::ofPatterns).orEmpty()

	return when (asked) {
		is Asked.Saving ->
			(asked.name ?: asked.file?.fileName?.toString())
				?.let(FileKind::of)
				?.takeIf { it.isNotEmpty() }
				?: admitted
		is Asked.Opening -> if (asked.directory) emptySet() else admitted
		is Asked.SavingMany -> emptySet()
	}
}

/** Whether what [asked] picks is to be opened or saved. */
private fun directionOf(asked: Asked): prism.browser.Picked =
	when (asked) {
		is Asked.Saving, is Asked.SavingMany -> prism.browser.Picked.Saved
		is Asked.Opening -> prism.browser.Picked.Opened
	}

/** Whether what [asked] asks for is files: to open, or one to save; not a folder, to open or to save many into. */
private fun picksFiles(asked: Asked): Boolean =
	when (asked) {
		is Asked.Opening -> !asked.directory
		is Asked.Saving -> true
		is Asked.SavingMany -> false
	}

/**
 * The picker's filters for [asked], each beside the portal's filter it was made from, and the one in use at first. A
 * rule by type is the type's name patterns, and those of its kinds; a filter none of whose rules says anything prism
 * can match by is left out, since a filter of no patterns would show every file. A filter the application says is in
 * use that is not among those it offers is offered first. With no filters, there is one, of every file.
 */
internal fun filtersOf(
	asked: Asked,
	types: FileTypes,
): Pair<List<Pair<TypeFilter, FileFilter?>>, TypeFilter?> {
	val (offered, current) =
		when (asked) {
			is Asked.Opening -> asked.filters to asked.currentFilter
			is Asked.Saving -> asked.filters to asked.currentFilter
			is Asked.SavingMany -> emptyList<FileFilter>() to null
		}

	val all =
		(
			listOfNotNull(
				current?.takeIf {
					it !in offered &&
						offered.none { o -> o.name == it.name }
				},
			) +
				offered
		).mapNotNull { filter -> typeFilterOf(filter, types)?.let { it to filter } }

	val chosen =
		current?.let { wanted ->
			all.firstOrNull { it.second == wanted }?.first
				?: all.firstOrNull { it.second.name == wanted.name }?.first
		}

	return if (all.isEmpty())
		listOf(TypeFilter.ALL_FILES to null) to null
	else
		all to chosen
}

/** [filter] as the picker's, its types made into name patterns by [types]; null where nothing in it can be matched. */
internal fun typeFilterOf(filter: FileFilter, types: FileTypes): TypeFilter? {
	val patterns =
		filter.rules
			.flatMap { rule ->
				when {
					rule.isGlob -> listOf(rule.pattern)
					rule.isMimeType -> types.patternsOf(MimeType(rule.pattern))
					else -> emptyList()
				}
			}.distinct()

	return when {
		patterns.isEmpty() -> null
		// Every file: what the picker's own filter of every file is, by no patterns.
		"*" in patterns -> TypeFilter(filter.name, persistentListOf())
		else -> TypeFilter(filter.name, patterns.toPersistentList())
	}
}

/**
 * What the portal is answered, from what the picker [answered] for [request]. Saving several, the folder chosen is
 * where each file goes, each under its own name where nothing has it, and under a free one ("a (copy).txt") where
 * something does, as the portal allows. The filter in use is the portal's own it was made from.
 */
fun pickedOf(
	request: ChooserRequest,
	asking: Asking,
	answered: Answered,
	types: FileTypes,
): Picked {
	val chosen =
		when (val outcome = answered.outcome) {
			Ended.Cancelled -> return Picked.Cancelled
			is Ended.Chosen -> outcome.paths
		}
	val asked = request.asked
	val paths =
		when (asked) {
			is Asked.SavingMany -> placedIn(chosen.first(), asked.names)
			else -> chosen
		}
	val (filters, _) = filtersOf(asked, types)
	val filter = filters.firstOrNull { it.first == answered.filter }?.second

	return Picked.Chose(paths, filter, initialChoices(asked.choices))
}

/** Each of [names] in [folder]: as itself where nothing there has that name, or under the first free one. */
internal fun placedIn(folder: Path, names: List<String>): List<Path> {
	val taken = HashSet<String>()

	return names.map { name ->
		val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length

		val free =
			(
				sequenceOf(name, "${name.substring(0, dot)} (copy)${name.substring(dot)}") +
					generateSequence(2) {
						it + 1
					}.map { "${name.substring(0, dot)} (copy $it)${name.substring(dot)}" }
			).first {
				it !in taken &&
					!Files.exists(
						folder.resolve(it),
						LinkOption.NOFOLLOW_LINKS,
					)
			}

		taken += free
		folder.resolve(free)
	}
}
