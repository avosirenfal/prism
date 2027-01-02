package prism.browser

import androidx.compose.runtime.Immutable
import java.nio.file.Path
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import prime.keys.Bindable
import prime.keys.Bindings
import prime.ui.Held
import prime.ui.Menu
import prime.ui.MenuBuilder
import prime.ui.MenuEntry
import prime.ui.menu
import prism.desktop.DriveAct
import prism.desktop.Offer
import prism.desktop.TerminalChoice
import prism.desktop.Volume
import prism.desktop.macos.Packages
import prism.preferences.ColumnId
import prism.preferences.Context
import prism.preferences.Kind
import prism.preferences.Layout
import prism.preferences.MenuKey
import prism.preferences.MenuOf
import prism.preferences.Order
import prism.preferences.Reach
import prism.preferences.Sort

/*
 * The picker's menus, worked out from its state: pure functions, so what each offers is a test of values. Each
 * item's action is the event choosing it reports, as if the user had pressed its keys.
 *
 * What a context menu offers depends on what it is a menu of ([Target]): one row or several, a file or a folder, the
 * folder itself where no row is, or a place in the sidebar; and on what the browser is for: a picker offers what
 * choosing needs, an explorer what a file manager does. Each item shows the keys its action is bound to.
 *
 * An explorer's menus offer the user's own actions too (actions.kt), among prism's: each where its conditions hold for
 * what the menu is of, in the submenu it names. What prism does itself is done to files on disk, so an entry of a
 * place, which is nowhere on disk, is offered none of it but opening and copying, and whatever its place's actions do.
 * Every entry of prism's own has an id (`builtin.rename`), by which the preferences can hide it, as they can an action.
 */

/** What a context menu is a menu of. */
@Immutable
sealed interface Target {
	/** Rows of the listing: the one pressed, or every one chosen where it was one of them. */
	data class Rows(
		val rows: PersistentList<Row>,
	) : Target

	/** The folder shown: the listing pressed where there is no row. */
	data object Folder : Target

	/** Something the sidebar shows. */
	data class Sidebar(
		val item: SidebarItem,
	) : Target
}

/**
 * The context menu of [target] in [state], each item showing the keys [bindings] bind its action to; the user's
 * actions are those whose conditions hold in [world]. Its entries are arranged as the preferences arrange that menu
 * (arranged.kt), each shown as they say with [held] held as the menu opened.
 */
fun contextMenuOf(
	state: BrowserState,
	target: Target,
	bindings: Bindings = DEFAULT_BINDINGS,
	world: World = World.Bare(state.home),
	held: Set<Held> = emptySet(),
): Menu<BrowserEvent> {
	val subject = state.subjectOf(target)
	// A picker chooses for another application: what the user's actions do to files is an explorer's to offer. The
	// trash's rows only go back or go for good, and the trash in the sidebar is opened or emptied.
	val acting =
		state.choosing is Choosing.Exploring &&
			when (target) {
				is Target.Rows -> target.rows.any { it.item !is Item.InTrash }
				Target.Folder -> true
				is Target.Sidebar -> target.item.path != null
			}

	val offered =
		if (acting)
			state.actions.offered(subject, world)
		else
			emptyList()

	// The action that opens what was pressed, in place of its application: "Open" does it, and it is not offered twice.
	val opener =
		offered.firstOrNull { it.default }?.takeIf {
			(target as? Target.Rows)?.rows?.size ==
				1
		}

	// What looks into the files shown: an explorer's to offer, as the actions are, where there are files to look in.
	val searching =
		if (acting && state.searchable(target.takeUnless { it == Target.Folder }))
			state.actions.searching(subject, world)
		else
			emptyList()

	val own =
		ownActions(
			offered - setOfNotNull(opener),
			searching,
			subject,
			target,
			bindings,
			state.terminal,
		)

	val key = state.menuKeyOf(target)
	val slots =
		when (target) {
			is Target.Rows ->
				rowsSlots(state, target.rows, bindings, opener?.let { BrowserEvent.Did(it, subject) })
			Target.Folder -> spaceSlots(state, bindings)
			is Target.Sidebar -> sidebarSlots(state, target.item)
		} + own.associate { slotIdOf(it) to listOf(it) }

	return assembled(
		slots,
		arranged(state.menus.arrangementOf(key), defaultOf(key), own.map(::slotIdOf)),
		held,
	).without(state.actions.hidden)
}

/**
 * The menu of the heading over the file systems: whether this window lists those left out too, which is how one is
 * found to be put back; and prism's order again, where the user gave them another.
 */
fun drivesMenu(state: BrowserState): Menu<BrowserEvent> =
	menu {
		check("Show all", state.sidebar.all, BrowserEvent.DrivesShown(!state.sidebar.all))
		item(
			"Reset sort order",
			BrowserEvent.DrivesReset,
			enabled =
				state.sidebar.listing.order != null,
		)
	}

/** Which menu the menu of [target] is, as the preferences arrange it: a listing's of a file, a folder, several, or none. */
fun BrowserState.menuKeyOf(target: Target): MenuKey =
	when (target) {
		is Target.Rows ->
			MenuKey.Listing(
				kind,
				target.rows.singleOrNull()?.let { if (it.isFolder) MenuOf.Folder else MenuOf.File }
					?: MenuOf.Several,
			)
		Target.Folder -> MenuKey.Listing(kind, MenuOf.Space)
		is Target.Sidebar -> MenuKey.Sidebar
	}

/** The slot an entry of the user's actions takes: an action's own, by its id; a submenu of them, by its name. */
private fun slotIdOf(entry: MenuEntry<*>): String =
	when (entry) {
		is MenuEntry.Item -> entry.id ?: entry.label
		is MenuEntry.Submenu -> submenuId(entry.label)
		MenuEntry.Separator -> "-"
	}

/** A menu's entries before they are arranged, each in its slot, by the slot's id. */
private class Slots {
	val by = LinkedHashMap<String, List<MenuEntry<BrowserEvent>>>()

	/** The slot [id], holding what [build] builds; none, where it builds nothing. */
	fun slot(id: String, build: MenuBuilder<BrowserEvent>.() -> Unit) {
		menu(build).entries.takeIf { it.isNotEmpty() }?.let { by[id] = it }
	}
}

private fun slots(build: Slots.() -> Unit): Map<String, List<MenuEntry<BrowserEvent>>> =
	Slots().apply(build).by

/** The first chord [action] is bound to, as a menu shows it; nothing where it is bound to none. */
private fun Bindings.keys(action: Bindable): String? =
	of(action).firstOrNull()?.toString()

/**
 * [offered], the user's actions for [subject], and [searching], the text searches for it, as a menu's entries: those
 * of no submenu, then each submenu, nested. A search chosen from the menu of [target] looks in what the menu is of:
 * the rows, or everything the window shows.
 */
private fun ownActions(
	offered: List<UserAction>,
	searching: List<TextSearch>,
	subject: Subject,
	target: Target,
	bindings: Bindings,
	terminal: TerminalChoice,
): List<MenuEntry<BrowserEvent>> {
	// An action that runs in a terminal is off where the terminal chosen has no place for a command.
	fun runs(action: UserAction): Boolean =
		terminal.runsCommands || (action.deed as? Deed.Run)?.how != How.Terminal

	val within = target.takeUnless { it == Target.Folder }

	// Each with the submenus it is under.
	val items: List<Pair<List<String>, MenuEntry.Item<BrowserEvent>>> =
		offered.map {
			it.submenu to
				MenuEntry.Item(
					it.label,
					BrowserEvent.Did(it, subject) as BrowserEvent,
					keys = bindings.keys(Custom(it)),
					enabled = runs(it),
					id = it.id,
				)
		} +
			searching.map {
				it.submenu to
					MenuEntry.Item(
						it.label,
						BrowserEvent.SearchedText(it, within) as BrowserEvent,
						// Its key opens it on everything shown, which is what it does from the menu of that alone.
						keys = bindings.keys(Searching(it)).takeIf { within == null },
						id = it.id,
					)
			}

	fun entries(
		items: List<Pair<List<String>, MenuEntry.Item<BrowserEvent>>>,
		depth: Int,
	): List<MenuEntry<BrowserEvent>> {
		val here = items.filter { it.first.size == depth }
		val below = items.filter { it.first.size > depth }.groupBy { it.first[depth] }

		return here.map { it.second } +
			below.map { (label, under) ->
				MenuEntry.Submenu(label, Menu(entries(under, depth + 1).toPersistentList()))
			}
	}

	return entries(items, 0)
}

/**
 * The menu of [row] of the text search [state] shows (docs/text.md). A line found is opened in the editor, and is
 * offered what the user's actions that are for this search's lines do. A file is a file on disk, and is offered
 * whatever their actions do to one, wherever it is shown.
 */
fun textMenuOf(
	state: BrowserState,
	row: TextRow,
	bindings: Bindings = DEFAULT_BINDINGS,
	world: World = World.Bare(state.home),
): Menu<BrowserEvent> {
	val text = state.text ?: return Menu(persistentListOf())
	val path = row.id.path
	val subject = state.textSubject(row.id)

	val offered =
		subject
			?.let { state.actions.offered(it, world) }
			.orEmpty()
			// A line is not its file: only what says it is for a text search's lines is offered for one.
			.filter { offer ->
				row is TextRow.File ||
					offer.conditions.within?.any { it in Where.Text(text.search).words } == true
			}

	return menu {
		item(
			"Open in editor",
			BrowserEvent.TextOpened(row.id),
			id = "builtin.open-in-editor",
		)
		if (row is TextRow.File)
			item(
				"Open with…",
				BrowserEvent.Requested(Request.OpenWith(listOf(path).toPersistentList())),
				id = "builtin.open-with",
			)
		subject?.let {
			ownActions(
				offered,
				emptyList(),
				it,
				Target.Folder,
				bindings,
				state.terminal,
			).forEach(::add)
		}
		separator()
		if (row is TextRow.Line)
			item("Copy line", BrowserEvent.CopiedText(row.hit.text), id = "builtin.copy-line")
		item(
			"Copy path",
			BrowserEvent.CopiedPaths(listOf(path).toPersistentList()),
			keys = bindings.keys(Action.CopyPaths),
			id = "builtin.copy-path",
		)
		if (row is TextRow.File) {
			item(
				"Properties",
				BrowserEvent.Requested(Request.Properties(listOf(path).toPersistentList())),
				keys = bindings.keys(Action.Properties),
				id = "builtin.properties",
			)
			separator()
			item(
				if (row.folded) "Expand" else "Collapse",
				BrowserEvent.TextFolded(path),
			)
			item("Collapse all", BrowserEvent.TextFoldedAll(true))
			item("Expand all", BrowserEvent.TextFoldedAll(false))
		}
	}.without(state.actions.hidden)
}

/**
 * What can be added as a step to the text search [text] shows: each search there is, to look in the files its last
 * step gave, or, of those that take lines, in the lines it gave, where it gave any; and a query of the files' names.
 */
fun stepMenuOf(state: BrowserState, text: Location.Text): Menu<BrowserEvent> =
	menu {
		val lines = text.lined(text.stages.size) != null

		state.actions.searches
			.filter { it.id !in state.actions.hidden && (it.takes == Takes.Files || lines) }
			.forEach { item(it.label, BrowserEvent.TextStepAdded(it), id = it.id) }
		separator()
		item(
			"Filter files by name…",
			BrowserEvent.TextStepAdded(null),
			id = "builtin.filter-names",
		)
	}

/**
 * The menu of line [at] of [path], shown beside the lines a text search found in it: any line of the file, which need
 * be none that was found, opened in the editor.
 */
fun previewMenuOf(path: Path, at: Long?, line: String): Menu<BrowserEvent> =
	menu {
		item(
			if (at == null)
				"Open in editor"
			else
				"Edit this line",
			BrowserEvent.TextOpened(TextRowId.File(path), at),
			id = "builtin.edit-line",
		)
		separator()
		item("Copy line", BrowserEvent.CopiedText(line), id = "builtin.copy-line")
	}

/** What prism offers for [rows], each in its slot. */
private fun rowsSlots(
	state: BrowserState,
	rows: List<Row>,
	bindings: Bindings,
	/** What opening the one row does, where an action of the user's opens it in place of its application. */
	opening: BrowserEvent?,
): Map<String, List<MenuEntry<BrowserEvent>>> {
	val one = rows.singleOrNull()
	val ids = rows.map { it.id }

	// What is in the trash is put back, or deleted for good, and nothing else.
	if (rows.all { it.item is Item.InTrash })
		return slots {
			slot("builtin.put-back") {
				item("Restore", BrowserEvent.PutBack(ids.toPersistentList()), id = "builtin.put-back")
			}
			slot("builtin.erase") {
				item(
					"Delete permanently",
					BrowserEvent.AskedToErase(ids.toPersistentList()),
					keys = bindings.keys(Action.Erase),
					id = "builtin.erase",
				)
			}
		}

	// What prism does itself, it does to files on disk: where any row is not one, there are no paths to do it to.
	val paths = rows.mapNotNull { it.path }.takeIf { it.size == rows.size }
	val exploring = state.choosing is Choosing.Exploring
	val folder = one?.takeIf { it.isFolder }?.path

	return slots {
		one?.let { row ->
			when {
				row.isFolder -> {
					slot("builtin.open") {
						item(
							"Open",
							opening ?: BrowserEvent.Activated(row.id),
							keys = bindings.keys(Action.Open),
							id = "builtin.open",
						)
					}
					if (exploring)
						folder?.let {
							slot("builtin.open-in-new-window") {
								item(
									"Open in new window",
									BrowserEvent.Requested(Request.NewWindow(it)),
									id = "builtin.open-in-new-window",
								)
							}
						}
					// A folder picker gives a folder: this one, without going into it.
					if (state.choosing is Choosing.Folder)
						slot("builtin.select-folder") {
							item("Select folder", BrowserEvent.Picked(row.id), id = "builtin.select-folder")
						}
				}
				state.choosing is Choosing.SaveAs ->
					slot("builtin.save-over") {
						item("Replace", BrowserEvent.Picked(row.id), id = "builtin.save-over")
					}
				else ->
					slot("builtin.open") {
						item(
							"Open",
							opening ?: BrowserEvent.Picked(row.id),
							keys = bindings.keys(Action.Open),
							id = "builtin.open",
						)
					}
			}
			// A Mac's package is opened as one thing, and is a folder all the same: gone into from here.
			row.path?.takeIf { !row.isFolder && Packages.holds(row.name) }?.let { inside ->
				slot("builtin.open-as-folder") {
					item("Open as folder", BrowserEvent.Opened(inside), id = "builtin.open-as-folder")
				}
			}
		}
		// Several files open together, each with its application.
		if (exploring && one == null && paths != null && rows.any { !it.isFolder })
			slot("builtin.open") {
				item(
					"Open",
					BrowserEvent.Accepted,
					keys = bindings.keys(Action.Open),
					id = "builtin.open",
				)
			}
		if (exploring && rows.none { it.isFolder })
			paths?.let {
				slot("builtin.open-with") {
					item(
						"Open with…",
						// Another application can still be chosen for what an action opens, this once: it is the action
						// that is its default, which choosing an application does not change.
						BrowserEvent.Requested(
							Request.OpenWith(
								it.toPersistentList(),
								settable =
									opening == null,
							),
						),
						id = "builtin.open-with",
					)
				}
			}
		// A row of many folders' (a result, a row of the Recents page) is shown where it is: in its folder, chosen.
		if (state.folder == null && state.place == null)
			one?.takeIf { it.path?.parent != null }?.let { row ->
				slot("builtin.show-in-folder") {
					item("Show in folder", BrowserEvent.Revealed(row.id), id = "builtin.show-in-folder")
				}
			}
		// A row of the Recents page is left out of it from now on, or, hidden and shown all the same, put back.
		if (state.at == Location.Recents && paths != null) {
			val hidden = paths.all { it in state.recentsHidden }

			slot("builtin.hide-from-recent") {
				item(
					if (hidden)
						"Show in recent"
					else
						"Hide from recent",
					BrowserEvent.RecentHid(paths.toPersistentList(), !hidden),
					id = "builtin.hide-from-recent",
				)
			}
		}
		if (exploring) {
			if (paths != null)
				slot("builtin.cut") {
					item(
						"Cut",
						BrowserEvent.CutFiles(ids.toPersistentList()),
						keys = bindings.keys(Action.CutFiles),
						id = "builtin.cut",
					)
				}
			// Entries of a place are copied where their place says how they are brought out of it.
			if (paths != null || state.carrying(rows) != null)
				slot("builtin.copy") {
					item(
						"Copy",
						BrowserEvent.CopiedFiles(ids.toPersistentList()),
						keys = bindings.keys(Action.CopyFiles),
						id = "builtin.copy",
					)
				}
			folder?.let {
				slot("builtin.paste-into") {
					item("Paste into folder", BrowserEvent.Pasted(it), id = "builtin.paste-into")
				}
			}
		}
		paths?.let {
			one?.let { row ->
				slot("builtin.rename") {
					item(
						"Rename",
						BrowserEvent.StartedRenaming(row.id),
						keys = bindings.keys(Action.Rename),
						id = "builtin.rename",
					)
				}
			}
			slot("builtin.copy-path") {
				item(
					if (one != null) "Copy path" else "Copy paths",
					BrowserEvent.CopiedPaths(it.toPersistentList()),
					keys = bindings.keys(Action.CopyPaths),
					id = "builtin.copy-path",
				)
			}
		}
		folder?.let { pinning(state, it) }
		if (exploring)
			folder?.let {
				slot("builtin.terminal") {
					item(
						"Open terminal here",
						BrowserEvent.OpenedTerminal(it),
						enabled = state.terminal.opensInFolder,
						id = "builtin.terminal",
					)
				}
			}
		// The trash apart from the rest, where it is not pressed in passing; deleting for good is asked first.
		if (paths != null) {
			slot("builtin.trash") {
				item(
					"Move to trash",
					BrowserEvent.Trashed(ids.toPersistentList()),
					keys = bindings.keys(Action.Trash),
					id = "builtin.trash",
				)
			}
			if (exploring)
				slot("builtin.erase") {
					item(
						"Delete permanently",
						BrowserEvent.AskedToErase(ids.toPersistentList()),
						keys = bindings.keys(Action.Erase),
						id = "builtin.erase",
					)
				}
		}
		if (exploring)
			paths?.let {
				slot("builtin.properties") {
					item(
						"Properties",
						BrowserEvent.Requested(Request.Properties(it.toPersistentList())),
						keys = bindings.keys(Action.Properties),
						id = "builtin.properties",
					)
				}
			}
	}
}

/**
 * Pinning [path] to the sidebar, or taking it off where quick access has it in this window. An explorer pins for every
 * window; a picker for every picker, or for the program that asked alone (where it could tell which), or for pickers
 * of its kind alone.
 */
private fun Slots.pinning(state: BrowserState, path: Path) {
	val context = state.context

	if (state.sidebar.shows(path, context)) {
		state.sidebar.itemOf(state.sidebar.spotOf(path))?.let { unpinning(it) }
	} else {
		slot("builtin.pin") {
			item(
				"Pin to sidebar",
				BrowserEvent.Pinned(path, Reach.of(context)),
				id = "builtin.pin",
			)
		}
		if (context is Context.Picker) {
			context.app?.let { app ->
				slot("builtin.pin-program") {
					item(
						"Pin only for this program",
						BrowserEvent.Pinned(path, Reach.Program(app)),
						id = "builtin.pin-program",
					)
				}
			}
			slot("builtin.pin-picker") {
				item(
					"Pin only for this picker",
					BrowserEvent.Pinned(path, Reach.Picker(context.kind)),
					id = "builtin.pin-picker",
				)
			}
		}
	}
}

/**
 * Taking [shown] off the sidebar of the windows of this one's role, as one entry whatever it is: a folder pinned, or
 * one of prism's own, which to the user is pinned all the same.
 */
private fun Slots.unpinning(shown: SidebarItem) {
	if (shown.spot != null)
		slot("builtin.unpin") {
			item("Unpin from sidebar", BrowserEvent.Unpinned(shown), id = "builtin.unpin")
		}
}

/** What prism offers for the space around the rows: the folder shown, or what else is. */
private fun spaceSlots(
	state: BrowserState,
	bindings: Bindings,
): Map<String, List<MenuEntry<BrowserEvent>>> {
	val folders = state.choosing is Choosing.Folder
	val exploring = state.choosing is Choosing.Exploring
	// A place takes what is pasted where it says what taking files in does.
	val takes = state.place?.let { state.actions.into(it.placed) } != null
	val hidden = state.entryFilters.hidden

	return slots {
		state.changes.undo.lastOrNull()?.let {
			slot("builtin.undo") {
				item(
					"Undo ${doneBy(it.done)}",
					BrowserEvent.Undone,
					keys = bindings.keys(Action.Undo),
					id = "builtin.undo",
				)
			}
		}
		state.changes.redo.lastOrNull()?.let {
			slot("builtin.redo") {
				item(
					"Redo ${doneBy(it.done)}",
					BrowserEvent.Redone,
					keys = bindings.keys(Action.Redo),
					id = "builtin.redo",
				)
			}
		}
		if (state.inTrash)
			slot("builtin.empty-trash") {
				item(
					"Empty trash",
					BrowserEvent.AskedToEmpty,
					enabled = state.entryCount > 0,
					id = "builtin.empty-trash",
				)
			}
		if (exploring && (state.folder != null || takes))
			slot("builtin.paste") {
				item(
					"Paste",
					BrowserEvent.Pasted(),
					keys = bindings.keys(Action.Paste),
					id = "builtin.paste",
				)
			}
		if (exploring && state.folder != null)
			slot("builtin.paste-as-file") {
				item(
					"Paste as file…",
					BrowserEvent.PastedAsFile(),
					keys = bindings.keys(Action.PasteAsFile),
					id = "builtin.paste-as-file",
				)
			}
		slot("builtin.sort") { submenu("Sort by") { sorts(state) } }
		slot("builtin.view") {
			submenu("View") {
				radio(
					"List",
					state.layout == Layout.List,
					BrowserEvent.Viewed(Layout.List),
					keys = bindings.keys(Action.ViewList),
				)
				radio(
					"Gallery",
					state.layout == Layout.Gallery,
					BrowserEvent.Viewed(Layout.Gallery),
					keys = bindings.keys(Action.ViewGallery),
				)
				separator()
				// Each can be chosen where it would change something: what it would do is asked of the reducer itself.
				item(
					"Zoom in",
					BrowserEvent.Zoomed(1),
					keys = bindings.keys(Action.ZoomIn),
					enabled = state.changedBy(BrowserEvent.Zoomed(1)),
				)
				item(
					"Zoom out",
					BrowserEvent.Zoomed(-1),
					keys = bindings.keys(Action.ZoomOut),
					enabled = state.changedBy(BrowserEvent.Zoomed(-1)),
				)
				item(
					"Reset zoom",
					BrowserEvent.Unzoomed,
					keys = bindings.keys(Action.ZoomReset),
					enabled = state.changedBy(BrowserEvent.Unzoomed),
				)
			}
		}
		// A folder picker has no files to show.
		if (!folders)
			slot("builtin.hidden-files") {
				check(
					"Show hidden files",
					hidden.files,
					BrowserEvent.ToggledHiddenFiles,
				)
			}
		slot("builtin.hidden-folders") {
			check(
				"Show hidden folders",
				hidden.folders,
				BrowserEvent.ToggledHiddenFolders,
			)
		}
		// A search's results, and a place, are in no one folder: there is nowhere to make one, and no path to copy.
		state.folder?.let {
			slot("builtin.new-folder") {
				item(
					"New folder",
					BrowserEvent.MadeFolder,
					keys = bindings.keys(Action.NewFolder),
					id = "builtin.new-folder",
				)
			}
			if (exploring)
				slot("builtin.new-file") {
					item(
						"New file",
						BrowserEvent.MadeFile,
						keys = bindings.keys(Action.NewFile),
						id = "builtin.new-file",
					)
				}
			slot("builtin.copy-path") {
				item(
					"Copy path",
					BrowserEvent.CopiedPaths(listOf(it).toPersistentList()),
					id = "builtin.copy-path",
				)
			}
			pinning(state, it)
			if (exploring)
				slot("builtin.terminal") {
					item(
						"Open terminal here",
						BrowserEvent.OpenedTerminal(it),
						keys = bindings.keys(Action.OpenTerminal),
						enabled = state.terminal.opensInFolder,
						id = "builtin.terminal",
					)
				}
		}
		slot("builtin.refresh") {
			item(
				"Refresh",
				BrowserEvent.Refreshed,
				keys = bindings.keys(Action.Refresh),
				id = "builtin.refresh",
			)
		}
		if (exploring)
			state.folder?.let {
				slot("builtin.properties") {
					item(
						"Properties",
						BrowserEvent.Requested(Request.Properties(listOf(it).toPersistentList())),
						id = "builtin.properties",
					)
				}
			}
	}
}

/**
 * An explorer's own menu, behind its toolbar's button: another window, a terminal here, the preferences, and closing
 * the window, which a window with no title bar has no other button for.
 */
fun appMenuOf(
	state: BrowserState,
	bindings: Bindings = DEFAULT_BINDINGS,
): Menu<BrowserEvent> =
	menu {
		item(
			"New window",
			BrowserEvent.Requested(Request.NewWindow(state.folder ?: state.home)),
			keys = bindings.keys(Action.NewWindow),
		)
		state.folder?.let {
			item(
				"Open terminal here",
				BrowserEvent.OpenedTerminal(it),
				keys = bindings.keys(Action.OpenTerminal),
				enabled = state.terminal.opensInFolder,
			)
		}
		separator()
		item(
			"Preferences…",
			BrowserEvent.Requested(Request.Preferences),
			keys = bindings.keys(Action.Preferences),
		)
		item("Close window", BrowserEvent.Cancelled, keys = bindings.keys(Action.CloseWindow))
	}

/**
 * What prism offers for something the sidebar shows: open it, here or in a window of its own; the trash emptied; and,
 * for what quick access shows, taken off it, or quick access arranged.
 */
private fun sidebarSlots(
	state: BrowserState,
	item: SidebarItem,
): Map<String, List<MenuEntry<BrowserEvent>>> {
	val exploring = state.choosing is Choosing.Exploring

	return slots {
		// What is mounted nowhere is not opened but mounted, unlocked or formatted, each by its own name below.
		if (item !is SidebarItem.Unmounted)
			slot("builtin.open") { item("Open", openingOf(item), id = "builtin.open") }

		item.known?.let { drive(it) }
		// A file system is left out of the list from here, and one left out, listed where all are, put back.
		item.sorted?.let { sorted ->
			slot("builtin.hide-drive") {
				if (state.sidebar.hides(item))
					item(
						"Unhide filesystem",
						BrowserEvent.DriveHidden(sorted.id, false),
						id = "builtin.hide-drive",
					)
				else
					item(
						"Hide filesystem",
						BrowserEvent.DriveHidden(sorted.id, true),
						id = "builtin.hide-drive",
					)
			}
		}
		when (val path = item.path) {
			null ->
				if (exploring && item == SidebarItem.Trash)
					slot("builtin.empty-trash") {
						item("Empty trash", BrowserEvent.AskedToEmpty, id = "builtin.empty-trash")
					}
			else -> {
				if (exploring) {
					slot("builtin.open-in-new-window") {
						item(
							"Open in new window",
							BrowserEvent.Requested(Request.NewWindow(path)),
							id = "builtin.open-in-new-window",
						)
					}
					slot("builtin.properties") {
						item(
							"Properties",
							BrowserEvent.Requested(Request.Properties(listOf(path).toPersistentList())),
							id = "builtin.properties",
						)
					}
				}
			}
		}
		state.sidebar.boundOf(item, state.context)?.let { bound ->
			slot("builtin.bind") {
				item("Bind shortcut…", BrowserEvent.Binding(bound), id = "builtin.bind")
			}
		}
		if (item !is SidebarItem.Drive && item !is SidebarItem.Unmounted) {
			unpinning(item)
			slot("builtin.arrange") {
				item(
					"Edit quick access…",
					BrowserEvent.ArrangingQuickAccess(true),
					id = "builtin.arrange",
				)
			}
		}
	}
}

/**
 * What can be asked of [volume] as it is: each thing it offers, in the slot of its own, by the name it has for this
 * volume ("Safely remove" of a stick, "Eject" of a disc, "Disconnect" of a share). Greyed while something is being
 * done to it: the volume service would refuse it, and says why if asked. One prism is at work on is asked to leave
 * all the same, and the window that then opens waits for the work.
 */
private fun Slots.drive(volume: Volume) {
	val free = volume.blocked == null

	for (offer in volume.offers) {
		val (id, event) =
			when (offer) {
				Offer.Mount ->
					"builtin.mount" to
						BrowserEvent.Drive(DriveAct.Mount(volume.key), open = true)
				Offer.Unmount -> "builtin.unmount" to BrowserEvent.Drive(DriveAct.Unmount(volume.key))
				Offer.Remove -> "builtin.eject" to BrowserEvent.Drive(DriveAct.Remove(volume.key))
				Offer.Lock -> "builtin.lock" to BrowserEvent.Drive(DriveAct.Lock(volume.key))
				Offer.Unlock -> "builtin.unlock" to BrowserEvent.AskingDrive(Driving(volume, offer))
				Offer.TakeOwnership ->
					"builtin.own-drive" to
						BrowserEvent.Drive(DriveAct.TakeOwnership(volume.key))
				Offer.Rename ->
					"builtin.rename-drive" to
						BrowserEvent.AskingDrive(Driving(volume, offer))
				Offer.Format -> "builtin.format" to BrowserEvent.AskingDrive(Driving(volume, offer))
			}

		slot(id) { item(volume.labelOf(offer), event, enabled = free, id = id) }
	}
}

/**
 * The orders the listing can be put in: a folder's by each column, either way; a search's best first as well, and by
 * each column it can be ordered by ([Listing.Found.orders]), the rest shown but not to be chosen.
 */
private fun MenuBuilder<BrowserEvent>.sorts(state: BrowserState) {
	val found = state.listing as? Listing.Found
	val order = state.look.order
	val sort = order.sort

	if (found != null) {
		radio("Relevance", order == Order.Relevance, BrowserEvent.SortedByRelevance)
		separator()
	}
	// Each column the listing offers, shown or not: an order is not a column's to be seen in.
	for (column in state.kind.offered)
		radio(
			state.kind.labelOf(column),
			sort?.by == column,
			BrowserEvent.SortedBy(sort?.copy(by = column) ?: Sort.of(column)),
			enabled = found?.orders(column) != false,
		)
	if (sort != null) {
		separator()
		radio("Ascending", sort.ascending, BrowserEvent.SortedBy(sort.copy(ascending = true)))
		radio(
			"Descending",
			!sort.ascending,
			BrowserEvent.SortedBy(sort.copy(ascending = false)),
		)
	}
}

/**
 * The filter menu. First what undoes it: "Clear filters", which unticks every kind, and can be done while one is
 * ticked. Then a box for each kind of entry: ticked ones are the kinds shown, and none ticked shows every kind. A
 * click ticks or unticks a box and leaves the rest; with Ctrl held it leaves that box the only one ticked. Then
 * whether hidden files and hidden folders are shown, which are not filters of this visit but how the listing is kept
 * (the listing's own menu has them too), so clearing the filters leaves them as they are.
 *
 * Every item keeps its place whichever are on, and the menu stays open as boxes are ticked: several are set in one
 * visit.
 */
fun filterMenuOf(state: BrowserState): Menu<BrowserEvent> {
	val kinds = state.entryFilters.kinds
	val folders = state.choosing is Choosing.Folder

	return menu {
		// A folder picker shows only folders: there are no kinds to choose among, and so none to clear.
		if (!folders) {
			button(CLEAR_FILTERS, BrowserEvent.ClearedFilters, enabled = kinds.isNotEmpty())
			separator()
			for (kind in Kind.entries)
				check(
					kind.label,
					kind in kinds,
					BrowserEvent.ToggledKind(kind),
					alternate = BrowserEvent.ShowedOnlyKind(kind),
				)
			separator()
		}
		hiddenChecks(state, folders)
	}
}

/** What the sidebar's button offers when pressed with the secondary button: pinning it open in this window. */
fun sidebarMenuOf(state: BrowserState): Menu<BrowserEvent> =
	menu { check("Pin sidebar", state.sidebarPinned, BrowserEvent.PinnedSidebar) }

/**
 * What the buttons at the end of the toolbar do, as one menu, for a window too narrow for them (or one whose user
 * would rather have the one button): thumbnails shown or not, a list or a gallery, and the filters, under their own
 * heading; on the Recents page, whether its sections are tabs. In a window too narrow for the way back, forward and
 * up as well, those are here first ([steps]).
 */
fun viewMenuOf(state: BrowserState, steps: Boolean = false): Menu<BrowserEvent> =
	menu {
		if (steps) {
			item("Back", BrowserEvent.Back, enabled = state.canGoBack)
			item("Forward", BrowserEvent.Forward, enabled = state.canGoForward)
			item("Parent folder", BrowserEvent.Up, enabled = state.canGoUp)
			separator()
		}
		if (state.at == Location.Recents) {
			check(
				"Sections as tabs",
				state.recentsView.tabbed,
				BrowserEvent.RecentsTabbed(!state.recentsView.tabbed),
			)
			separator()
		}
		if (state.listsFiles) {
			check("Thumbnails", state.thumbnails, BrowserEvent.ToggledThumbnails)
			separator()
			for (layout in Layout.entries)
				radio(layoutLabel(layout), state.layout == layout, BrowserEvent.Viewed(layout))
			separator()
			submenu("Filters") { filterMenuOf(state).entries.forEach(::add) }
		}
	}

/** What a layout is called where it is chosen by name. */
private fun layoutLabel(layout: Layout): String =
	when (layout) {
		Layout.List -> "List"
		Layout.Gallery -> "Gallery"
	}

/** What unticks every kind of the filter menu. */
const val CLEAR_FILTERS = "Clear filters"

/** Whether hidden files and hidden folders are shown, each its own; a folder picker has no files to show. */
private fun MenuBuilder<BrowserEvent>.hiddenChecks(
	state: BrowserState,
	folders: Boolean,
) {
	val hidden = state.entryFilters.hidden

	if (!folders)
		check(
			"Show hidden files",
			hidden.files,
			BrowserEvent.ToggledHiddenFiles,
		)
	check(
		"Show hidden folders",
		hidden.folders,
		BrowserEvent.ToggledHiddenFolders,
	)
}

/** What results pinned say of themselves, and a search made within them says of itself. */
const val PINNED_SEARCH = "Pinned search"

/**
 * The menu of the bar that says a search's [results] are shown: they are pinned, or, pinned, let go, which the key
 * [bindings] bind to it does too; and the search is kept as an alias, to be searched for again by a name.
 */
fun resultsMenuOf(
	results: Location.Results,
	bindings: Bindings = DEFAULT_BINDINGS,
): Menu<BrowserEvent> =
	menu {
		item(
			if (results.pinned)
				"Unpin search"
			else
				"Pin search",
			BrowserEvent.PinnedSearch(!results.pinned),
			keys = bindings.keys(Action.PinSearch),
		)

		// What was searched for inside a place (an archive, say) is not a search of the index, which is what an
		// alias stands for.
		if (results.within == null) {
			separator()
			item("Save as alias…", BrowserEvent.SavingAlias)
		}
	}

/** Whether [event] would change how the listing is drawn: whether a menu item that does it has anything to do. */
private fun BrowserState.changedBy(event: BrowserEvent): Boolean =
	step(this, event).state.zooms != zooms
