package prism.browser

import java.nio.file.InvalidPathException
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneId
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import prime.ui.ActionMenu
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.Launched
import prism.desktop.Pressing
import prism.desktop.Trashed
import prism.index.query.AliasName
import prism.index.query.Aliases
import prism.index.query.Own
import prism.index.query.QueryText
import prism.preferences.Builtin
import prism.preferences.ColumnId
import prism.preferences.DriveList
import prism.preferences.Filters
import prism.preferences.JumpPause
import prism.preferences.Kind
import prism.preferences.Layout
import prism.preferences.Listings
import prism.preferences.Look
import prism.preferences.Order
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.RecentSection
import prism.preferences.RecentsView
import prism.preferences.Role
import prism.preferences.Sort

/*
 * The reducer: the picker's next state from its last and what changed it, and what it asks to be done. It is pure:
 * it reads nothing and runs nothing, so every rule here is a test of values (picker's StepTest), and whoever runs
 * the picker (session.kt) only carries out the effects and sends their answers back.
 *
 * The rules are a desktop's own file dialog's, so that nothing surprises:
 *
 * - A click chooses a row; Ctrl adds it or takes it away, and Shift chooses the run from the last row clicked,
 *   where several can be chosen. The arrows do the same from the keyboard, Ctrl moving without choosing.
 * - A double click, or Enter, opens a folder, and accepts a file.
 * - Accepting opens a chosen folder rather than returning it, except in a folder picker, which returns it.
 * - What is typed into the name field is what is accepted, looked up on disk first: a folder typed is gone into, a
 *   file is opened, and a name that is not there is said to be not found (or, saving, saved under).
 * - Saving over a file asks first.
 * - Going up lands the cursor on the folder just left.
 * - Hidden files are shown and hidden folders are not, until the user says otherwise. A kind chosen from the filter
 *   menu narrows the listing to that kind alone; chosen with Ctrl, it is added to the kinds shown (images and videos:
 *   both). The kinds stay chosen from folder to folder; none chosen is everything.
 * - Renaming, the trash and making a folder are asked of the disk, and the folder is read again after, whatever came
 *   of it. The Delete key asks before it moves anything to the trash; Shift+Delete and the menu do not. A name with a
 *   slash in it, or `.` or `..`, is refused before the disk is asked.
 * - Ctrl+Shift+F searches the index, in a window over the picker that lists
 *   the first few matches as the query is typed, its field empty each time it opens. A match chosen is gone to: a folder, into it; a file, to the folder it is in, chosen (saving, its name to
 *   save over). The search given shows every match in the listing, as a folder holding them all would show them,
 *   filtered as a folder is and ordered best first; Back from a folder gone into from them returns to them. A folder
 *   picker's search finds only folders.
 */

/**
 * The picker opened on [folder]: its first state, and the read of its folder that it waits for. Its listings look as
 * [listings] says, the user's defaults for a window, which the window keeps as its own from then on, whatever it goes
 * to; its listing is drawn [zoom] times its usual size, the nearest the wheel's steps come to it.
 */
fun opened(
	choosing: Choosing,
	folder: Path,
	home: Path,
	sidebar: Sidebar,
	title: String = titleOf(choosing),
	filters: List<TypeFilter> = listOf(TypeFilter.ALL_FILES),
	search: Search = Search.Unavailable(BrowserState.NO_INDEX),
	listings: Listings = Listings(),
	zoom: Float = 1f,
	/** The filter in use as it opens, where it is one of [filters]; their first, otherwise. */
	filter: TypeFilter? = null,
	/** The filters offered, the one in use, and those offered to be chosen at once: [filters], and [filter] in use. */
	offered: Offered = Offered.of(filters, filter),
): Step {
	val shown = folder.toAbsolutePath().normalize()

	val state =
		BrowserState(
			title = title,
			chose = choosing.unchosen(),
			at = Location.Folder(shown),
			home = home.toAbsolutePath().normalize(),
			history = History(),
			sidebar = sidebar,
			listing = Listing.Reading,
			looks = Looks(listings),
			offered = offered,
			query = "",
			pointed = null,
			address = Address.Crumbs,
			notice = null,
			waiting = null,
			search = search,
			zooms =
				Zoom.nearest(zoom).let {
					Zooms(list = Zoom.By(minOf(it.step, Zoom.LIST_LARGEST.step)), gallery = it)
				},
			rereading = Rereading(1),
		)

	return Step(state, listOf(Effect.Read(shown)).toPersistentList())
}

/** How large [preferences] say a listing is drawn as a window of [role] opens. */
fun zoomOf(preferences: Preferences, role: Role): Float =
	when (role) {
		Role.Explorer -> preferences.scales.explorer
		Role.Picker -> preferences.scales.picker
	}

/** An explorer opened on [placed]: its first state, and the listing of the place that it waits for. */
fun openedIn(
	placed: Placed,
	home: Path,
	sidebar: Sidebar,
	search: Search = Search.Unavailable(BrowserState.NO_INDEX),
	listings: Listings = Listings(),
	zoom: Float = 1f,
): Step =
	opened(
		Choosing.Exploring(),
		home,
		home,
		sidebar,
		search = search,
		listings = listings,
		zoom = zoom,
	).let {
		it.state.copy(at = Location.Place(placed)).listing(placed)
	}

/** An explorer opened on the System page: its first state, and the read of the machine's storage that it waits for. */
fun openedOnSystem(
	home: Path,
	sidebar: Sidebar,
	search: Search = Search.Unavailable(BrowserState.NO_INDEX),
	listings: Listings = Listings(),
	zoom: Float = 1f,
): Step =
	opened(
		Choosing.Exploring(),
		home,
		home,
		sidebar,
		search = search,
		listings = listings,
		zoom = zoom,
	).state.shown(Location.System(), History(), null)

fun titleOf(choosing: Choosing): String =
	when (choosing) {
		is Choosing.OneFile -> "Open"
		is Choosing.Files -> "Open files"
		is Choosing.SaveAs -> "Save as"
		is Choosing.Folder -> "Select folder"
		is Choosing.Exploring -> "Files"
	}

/** [state] after [input]. */
fun step(state: BrowserState, input: Input): Step =
	when (input) {
		is Answer -> answered(state, input)
		is BrowserEvent ->
			when (val notice = state.notice) {
				null -> did(state, input)
				else -> noticed(state, notice, input)
			}
	}

// ---- what the user did ---------------------------------------------------------------------------------------

private fun did(state: BrowserState, event: BrowserEvent): Step =
	when (event) {
		is BrowserEvent.Opened -> state.went(event.path)
		is BrowserEvent.Revealed ->
			state.rows[event.row]
				?.path
				?.let { path ->
					path.parent?.let {
						state.went(it, Landing.On(RowId(path.fileName.toString()), choose = true))
					}
				} ?: Step(state)
		BrowserEvent.Back -> state.back()
		BrowserEvent.Forward -> state.forward()
		BrowserEvent.Up -> state.folder?.parent?.let { state.went(it) } ?: state.upWithin()
		BrowserEvent.Refreshed -> state.reread()
		is BrowserEvent.Clicked -> Step(state.clicked(event.row, event.click))
		// What a text search found is left as any place is, by going back: nothing is chosen in it to let go of.
		BrowserEvent.ClickedNowhere ->
			if (state.text != null)
				state.back()
			else
				Step(state.copy(chose = state.choosing.unchosen()))
		is BrowserEvent.SearchedText -> state.searchingText(event.search, event.target)
		is BrowserEvent.TextTyped -> state.textTyped(event.text)
		is BrowserEvent.TextOptioned -> state.textOptioned(event.name)
		is BrowserEvent.TextMoved -> state.textMoved(event.move)
		is BrowserEvent.TextPointed -> state.textPointed(event.row)
		is BrowserEvent.TextFolded -> state.textFolded(event.path, event.folded)
		is BrowserEvent.TextFoldedAll -> state.textFoldedAll(event.folded)
		is BrowserEvent.TextOpened -> state.textOpened(event.row, event.at)
		BrowserEvent.TextStopped -> state.textStopped()
		is BrowserEvent.TextStepAdded -> state.textStepAdded(event.search)
		is BrowserEvent.TextStepChosen -> state.textStepChosen(event.index)
		is BrowserEvent.TextStepRemoved -> state.textStepRemoved(event.index)
		BrowserEvent.TextWithout -> state.textWithout()
		BrowserEvent.TextListed -> state.textListed()
		is BrowserEvent.PreviewFinding -> state.previewFinding(event.open)
		is BrowserEvent.PreviewFindTyped -> state.previewFindTyped(event.text)
		is BrowserEvent.PreviewFindStepped -> state.previewFindStepped(event.by)
		is BrowserEvent.Activated -> state.activated(event.row)
		// A row given as the answer, from its menu: saving, a file to save over, which is asked first as opening it
		// asks; otherwise chosen, and accepted.
		is BrowserEvent.Picked ->
			when {
				event.row !in state.rows -> Step(state)
				state.choosing is Choosing.SaveAs -> state.activated(event.row)
				else ->
					state.copy(chose = state.choosing.chose(setOf(event.row), state.rows)).accepted()
			}
		is BrowserEvent.Moved -> Step(state.moved(event.move, event.carry))
		BrowserEvent.Toggled -> Step(state.toggled())
		BrowserEvent.ChoseAll -> Step(state.choseAll())
		is BrowserEvent.Jumped -> Step(state.jumped(event.typed, event.at, event.pause))
		is BrowserEvent.JumpErased -> Step(state.jumpErased(event.at + event.pause.millis))
		is BrowserEvent.JumpStepped ->
			Step(state.jumpStepped(event.onward, event.at + event.pause.millis))
		is BrowserEvent.JumpEnded ->
			Step(
				if (event.until == null || state.jump?.until == event.until)
					state.copy(jump = null)
				else
					state,
			)
		// What cannot be ordered so (too many results to read every one's date) stays as it is.
		is BrowserEvent.Sorted ->
			if (state.orders(event.by))
				state.looking { copy(order = order.toggled(event.by)) }
			else
				Step(state)
		is BrowserEvent.SortedBy ->
			if (state.orders(event.sort.by))
				state.looking { copy(order = Order.By(event.sort)) }
			else
				Step(state)
		BrowserEvent.SortedByRelevance -> state.looking { copy(order = Order.Relevance) }
		is BrowserEvent.ShowedColumn ->
			state.looking {
				with(columns(state.kind).showing(event.column, event.shown))
			}
		is BrowserEvent.AlignedColumn ->
			state.looking {
				with(columns(state.kind).aligning(event.column, event.align))
			}
		is BrowserEvent.MovedColumn ->
			Step(
				state.copy(
					looks =
						state.looks.dragging(state.kind) {
							moved(state.columns, event.column, event.before)
						},
				),
			)
		is BrowserEvent.ResizedColumn ->
			Step(
				state.copy(
					looks = state.looks.dragging(state.kind) { sized(event.column, event.characters) },
				),
			)
		is BrowserEvent.Scrolled ->
			state.copy(sight = event.first..event.last).let { seen ->
				seen.scrolled(event.first, event.last)
			}
		BrowserEvent.ToggledHiddenFiles ->
			state.filtering {
				copy(hidden = hidden.copy(files = !hidden.files))
			}
		BrowserEvent.ToggledHiddenFolders ->
			state.filtering {
				copy(hidden = hidden.copy(folders = !hidden.folders))
			}
		BrowserEvent.ToggledEveryHidden -> state.filtering { copy(hidden = hidden.toggled()) }
		is BrowserEvent.ShowedOnlyKind ->
			state.filtering {
				copy(kinds = setOf(event.kind).toPersistentSet())
			}
		is BrowserEvent.ToggledKind ->
			state.filtering {
				copy(
					kinds =
						(
							if (event.kind in kinds)
								kinds - event.kind
							else
								kinds + event.kind
						).toPersistentSet(),
				)
			}
		BrowserEvent.ClearedFilters -> state.filtering { copy(kinds = persistentSetOf()) }
		// Each layout has its own filters (a gallery may leave out what a list shows), so what is shown is arranged anew.
		is BrowserEvent.Viewed ->
			state.rearranged(layout = event.layout).let {
				Step(it, it.ordering().toPersistentList())
			}
		is BrowserEvent.Zoomed -> Step(state.zoomed(event.steps))
		BrowserEvent.Unzoomed ->
			Step(
				state.copy(
					zooms =
						when (state.layout) {
							Layout.List -> state.zooms.copy(list = Zoom.NORMAL)
							Layout.Gallery -> state.zooms.copy(gallery = Zoom.NORMAL)
						},
				),
			)
		is BrowserEvent.Measured -> Step(state.copy(whole = event.whole))
		BrowserEvent.Undone -> state.reverting(again = false, sure = false)
		BrowserEvent.Redone -> state.reverting(again = true, sure = false)
		is BrowserEvent.StartedRenaming -> Step(state.renaming(event.row))
		is BrowserEvent.RenameTyped ->
			Step(
				state.copy(naming = state.renaming?.copy(text = event.text)),
			)
		BrowserEvent.Renamed -> state.renamed()
		BrowserEvent.RenameCancelled -> Step(state.copy(naming = null))
		// In the trash, what is trashed already can only be deleted for good, which is asked first.
		is BrowserEvent.Trashed ->
			if (state.inTrash)
				state.askingToErase(event.rows)
			else
				state
					.pathsOf(event.rows)
					.takeIf { it.isNotEmpty() }
					?.let { state.making(Change.Trash(it.toPersistentList())) }
					?: Step(state)
		is BrowserEvent.AskedToErase -> state.askingToErase(event.rows)
		is BrowserEvent.PutBack ->
			state
				.trashedOf(event.rows)
				.takeIf { it.isNotEmpty() }
				?.let { state.making(Change.PutBack(it.toPersistentList())) }
				?: Step(state)
		BrowserEvent.AskedToEmpty -> state.notice(Notice.ConfirmErase(Erasing.Everything))
		BrowserEvent.OpenedTrash ->
			if (state.inTrash)
				state.reread()
			else
				state.shown(
					Location.Trash,
					History((state.history.back + state.at).toPersistentList(), persistentListOf()),
					null,
				)
		BrowserEvent.OpenedRecents ->
			if (state.at == Location.Recents)
				state.reread()
			else
				state.shown(
					Location.Recents,
					History((state.history.back + state.at).toPersistentList(), persistentListOf()),
					null,
				)
		is BrowserEvent.RecentSectionToggled -> state.folding(event.section)
		// Hidden here at once, and kept so for every window; what was chosen of them is let go with their rows.
		is BrowserEvent.RecentHid ->
			Step(
				state.rearranged(
					hidden =
						if (event.hidden)
							state.recentsHidden + event.paths
						else
							state.recentsHidden - event.paths.toSet(),
				),
				listOf(Effect.HideRecent(event.paths, event.hidden)).toPersistentList(),
			)
		is BrowserEvent.RecentHiddenShown -> Step(state.rearranged(showHidden = event.shown))
		is BrowserEvent.RecentsTabbed ->
			state.viewing(
				state.recentsView.copy(tabbed = event.tabbed),
			)
		is BrowserEvent.RecentTabChosen -> Step(state.rearranged(tab = event.section))
		is BrowserEvent.RelevanceTuned ->
			state.viewing(state.recentsView.copy(relevance = event.relevance))
		BrowserEvent.OpenedSystem ->
			if (state.system != null)
				state.reread()
			else
				state.shown(
					Location.System(),
					History((state.history.back + state.at).toPersistentList(), persistentListOf()),
					null,
				)
		is BrowserEvent.ShowedStores ->
			Step(state.system?.let { state.copy(at = it.copy(shows = event.kind)) } ?: state)
		is BrowserEvent.FoldedStore ->
			Step(
				state.system?.let {
					state.copy(
						at =
							it.copy(
								folded =
									(
										if (event.key in it.folded)
											it.folded - event.key
										else
											it.folded + event.key
									).toPersistentSet(),
							),
					)
				} ?: state,
			)
		BrowserEvent.MadeFolder ->
			state.folder?.let {
				state.making(Change.MakeFolder(it.resolve(state.freeName("New folder"))))
			} ?: Step(state)
		is BrowserEvent.CopiedPaths ->
			Step(
				state,
				(
					if (event.paths.isEmpty())
						emptyList()
					else
						listOf(Effect.Copy(event.paths.joinToString("\n")))
				).toPersistentList(),
			)
		is BrowserEvent.Searched -> Step(state.rearranged(query = event.query))
		// On the Recents page, the newest files are the newest the filter admits: asked for again.
		// Saving, the name is given the extension of what it is now saved as.
		is BrowserEvent.Filtered ->
			state
				.rearranged(offered = state.offered.using(event.filter))
				.let { filtered ->
					(filtered.choosing as? Choosing.SaveAs)
						?.takeIf { filtered.typeFilter == event.filter }
						?.let {
							filtered.copy(
								chose = it.copy(name = filtered.offered.named(it.name, event.filter)),
							)
						}
						?: filtered
				}.let {
					if (it.at == Location.Recents)
						it.reread()
					else
						Step(it)
				}
		is BrowserEvent.Named ->
			Step(
				state.copy(chose = state.choosing.named(event.text)),
			)
		BrowserEvent.EditedAddress ->
			Step(
				state.copy(address = Address.Editing(state.folder?.toString().orEmpty())),
			)
		is BrowserEvent.AddressTyped ->
			Step(
				if (state.address is Address.Editing)
					state.copy(address = Address.Editing(event.text))
				else
					state,
			)
		BrowserEvent.Went -> state.goingTo()
		BrowserEvent.LeftAddress -> Step(state.copy(address = Address.Crumbs))
		BrowserEvent.Accepted -> state.accepted()
		BrowserEvent.Cancelled ->
			Step(
				state,
				listOf(Effect.Finish(Outcome.Cancelled)).toPersistentList(),
			)
		// Answers to a notice, with none shown.
		BrowserEvent.Confirmed, BrowserEvent.Dismissed -> Step(state)
		// Begun from pinned results, a search is made within them; one of anything else is of everything.
		BrowserEvent.OpenedSearch ->
			state.openedSearch("", state.shownResults?.refining ?: Refines.NONE)
		// The results shown searched for again are searched for within what they were.
		// A place is gone to from anywhere: the search is of everything, whatever results are shown.
		BrowserEvent.OpenedGoTo -> state.openedSearch("", Refines.NONE, Aim.Go())
		BrowserEvent.ToggledThumbnails ->
			Step(
				state.copy(thumbnails = !state.thumbnails),
				listOf(Effect.Thumbnail(!state.thumbnails)).toPersistentList(),
			)
		is BrowserEvent.EditedSearch ->
			state.openedSearch(event.text, state.shownResults?.refines ?: Refines.NONE)
		is BrowserEvent.PinnedSearch -> Step(state.pinned(event.pinned))
		BrowserEvent.SavingAlias -> state.namingAlias()
		BrowserEvent.ToggledSearchHelp -> Step(state.withSearch { copy(help = !help) })
		BrowserEvent.ClosedSearch ->
			Step(
				state.copy(
					search =
						when (val search = state.search) {
							is Search.Unavailable -> search.copy(open = false)
							is Search.Ready -> search.closed()
						},
				),
			)
		is BrowserEvent.SearchTyped -> state.searchTyped(event.text)
		is BrowserEvent.MatchMoved -> Step(state.withSearch { moved(event.by) })
		is BrowserEvent.MatchChosen -> state.chosenMatch(event.at)
		// With a result's menu open, Enter is the menu's: the action the arrows are on.
		// From the field, every match is shown; but where the window is to go somewhere, the first thing it lists is
		// gone to, and nothing is done while it lists nothing.
		BrowserEvent.SearchEntered ->
			(state.search as? Search.Ready)?.let { search ->
				search.menu?.let { state.acted(search, it.of, it.actions.current) }
					?: search.highlighted?.let(state::chosenMatch)
					?: Step(state).takeIf { search.aim is Aim.Go }
			} ?: state.showingMatches()
		is BrowserEvent.MatchMenuOpened -> Step(state.menuOpened(event.at))
		BrowserEvent.MatchMenuClosed -> Step(state.withSearch { copy(menu = null) })
		is BrowserEvent.MatchActionChosen ->
			(state.search as? Search.Ready)?.let { search ->
				search.menu?.let { menu ->
					menu.actions.actions
						.getOrNull(event.at)
						?.let { state.acted(search, menu.of, it) }
				}
			} ?: Step(state)
		BrowserEvent.ShowedResults ->
			if ((state.search as? Search.Ready)?.aim is Aim.Go)
				Step(state)
			else
				state.showingMatches()
		BrowserEvent.MadeFile ->
			state.folder?.let {
				state.making(Change.MakeFile(it.resolve(state.freeName("New file"))))
			} ?: Step(state)
		is BrowserEvent.CopiedFiles -> state.clipping(event.rows, cut = false)
		is BrowserEvent.CutFiles -> state.clipping(event.rows, cut = true)
		is BrowserEvent.Pasted ->
			(event.into ?: state.folder)?.let {
				Step(state, listOf(Effect.ReadClip(it)).toPersistentList())
			}
				?: state.pastingIn()
		// Only into a folder: a file is saved somewhere, and a search's results or a place are nowhere to save it.
		is BrowserEvent.PastedAsFile ->
			Step(
				state,
				listOfNotNull(
					(event.into ?: state.folder)?.let(Effect::ReadPaste),
				).toPersistentList(),
			)
		// A format chosen with no notice asking for one.
		is BrowserEvent.PasteFormatChosen -> Step(state)
		is BrowserEvent.Dropped -> state.dropped(event.paths, event.spot, event.transfer)
		// One of prism's own folders is pinned as itself, rather than as a folder beside it. What is taken off is taken
		// off the windows of this one's role: what every window shows is then the other role's alone.
		is BrowserEvent.Pinned ->
			state.arranging(
				state.sidebar.quick.pinning(state.sidebar.spotOf(event.path), event.reach),
			)
		is BrowserEvent.Unpinned ->
			state.arranging(
				event.item.spot?.let { state.sidebar.quick.unpinning(it, state.context) }
					?: state.sidebar.quick,
			)
		is BrowserEvent.Folded ->
			Step(
				state.copy(
					sidebar =
						state.sidebar.copy(
							folded =
								(
									if (event.folded)
										state.sidebar.folded + event.fold
									else
										state.sidebar.folded - event.fold
								).toPersistentSet(),
						),
				),
				listOf(Effect.FoldSidebar(event.fold, event.folded)).toPersistentList(),
			)
		// Opened or closed by the user, in this window alone: how windows start is the preferences' to say. Where the
		// window is too narrow for it, that lasts until its width next says otherwise.
		is BrowserEvent.ToggledSidebar ->
			Step(
				if (state.sidebarSqueezed)
					state.copy(sidebarOpened = !state.sidebarOpened)
				else
					state.copy(sidebarShown = !state.sidebarOpen),
			)
		is BrowserEvent.PinnedSidebar ->
			Step(state.copy(sidebarPinned = !state.sidebarPinned, sidebarOpened = false))
		// Told as the window crosses the line, either way: what the user did to the sidebar on one side of it is
		// forgotten on the other, so the sidebar closes and opens by the window's width again.
		is BrowserEvent.Fitted ->
			Step(
				if (event.narrow == state.narrow)
					state
				else
					state.copy(narrow = event.narrow, sidebarOpened = false),
			)
		is BrowserEvent.Arranged -> state.arranging(event.quick)
		is BrowserEvent.DriveMoved ->
			state.listing(
				state.sidebar.listing.moved(state.sidebar.present, event.id, event.before),
			)
		is BrowserEvent.DriveHidden ->
			state.listing(
				state.sidebar.listing.hiding(event.id, event.hide),
			)
		BrowserEvent.DrivesReset -> state.listing(state.sidebar.listing.reset())
		is BrowserEvent.DrivesShown ->
			Step(
				state.copy(sidebar = state.sidebar.copy(all = event.all)),
			)
		is BrowserEvent.ArrangingQuickAccess -> Step(state.copy(arrangingQuick = event.open))
		is BrowserEvent.Binding -> Step(state.copy(binding = event.bound))
		is BrowserEvent.AskingDrive -> Step(state.copy(driving = event.driving))
		// Asked of the volume service, which decides; the window that asked how, where it is open, waits on it.
		is BrowserEvent.Drive ->
			Step(
				state.copy(
					driving =
						state.driving?.let {
							if (it.volume == event.act.volume)
								it.copy(running = true, failed = null)
							else
								it
						},
					// Told to stop the work it waited for: it leaves as soon as that has.
					leaving =
						state.leaving?.let {
							if (it.act == event.act && event.pressing == Pressing.Force)
								it.copy(phase = Leaving.Phase.Forcing)
							else
								it
						},
				),
				persistentListOf(Effect.Drive(event.act, event.open, event.pressing)),
			)
		// Closed while it waits, the volume stays, though what was told to stop has; closed once it has left, there is
		// nothing to take back.
		BrowserEvent.Stayed ->
			Step(
				state.copy(leaving = null),
				state.leaving
					?.takeIf { !it.phase.gone }
					?.let { persistentListOf<Effect>(Effect.Stay(it.of.key)) }
					?: persistentListOf(),
			)
		// The sidebar shows what the keys of its places are at once, as quick access arranged does.
		is BrowserEvent.Rebound ->
			Step(
				state.copy(
					binding = null,
					sidebar = state.sidebar.copy(quick = event.to.sidebar.quick),
				),
				listOf(Effect.Rekey(event.from, event.to)).toPersistentList(),
			)
		// Where the terminal chosen has no place for a folder, nothing opens one in a folder: its menu item is off.
		is BrowserEvent.OpenedTerminal ->
			(event.folder ?: state.folder)
				?.takeIf { state.terminal.opensInFolder }
				?.let { Step(state, listOf(Effect.Terminal(it)).toPersistentList()) }
				?: Step(state)
		is BrowserEvent.Requested ->
			Step(
				state,
				listOf(Effect.Ask(event.request)).toPersistentList(),
			)
		is BrowserEvent.Did -> state.doing(Pending(event.action, event.subject, event.answers))
		is BrowserEvent.Answered -> state.answered(event.folder)
		is BrowserEvent.WentWithin -> state.wentWithin(event.within)
		is BrowserEvent.DroppedCarried -> state.droppedCarried(event.carried, event.spot)
		is BrowserEvent.DroppedEntries ->
			state.carrying(event.entries)?.let { state.droppedCarried(it, event.spot) }
				?: Step(state)
		is BrowserEvent.Stopped -> state.stopping(event.task)
		is BrowserEvent.CopiedText ->
			Step(
				state,
				listOf(Effect.Copy(event.text)).toPersistentList(),
			)
		is BrowserEvent.Banded ->
			Step(
				if (state.choosing.many) {
					val taken = event.rows.filterTo(LinkedHashSet()) { it in state.rows }

					state.copy(
						chose = state.choosing.chose(taken, state.rows),
						pointed = taken.lastOrNull()?.let { Cursor(it, it) } ?: state.cursor,
					)
				} else {
					state
				},
			)
		// A line typed with nothing asking for one.
		is BrowserEvent.AnswerTyped -> Step(state)
	}

/** While a notice is shown, it is all the picker answers to: the rest of it is behind the notice. */
private fun noticed(state: BrowserState, notice: Notice, event: BrowserEvent): Step =
	when (event) {
		BrowserEvent.Confirmed ->
			when (notice) {
				is Notice.Replace -> state.finished(listOf(notice.path))
				// Shown as under way until it is done, as files carried are, and stopped as they are.
				is Notice.ConfirmErase ->
					Step(
						state.copy(
							notice = null,
							running = (state.running + Work(Task.Deleting(notice.erasing))).toPersistentList(),
						),
						listOf(Effect.Erase(notice.erasing)).toPersistentList(),
					)
				is Notice.NotFound, is Notice.NotAFolder, is Notice.Trouble, is Notice.NoFolder ->
					Step(
						state.copy(notice = null),
					)
				is Notice.Asking -> state.copy(notice = null).typed(notice.text)
				// Kept only where it can be one: while it cannot, the notice stays, saying why.
				is Notice.NamingAlias ->
					if (notice.problem == null)
						state.copy(notice = null).aliasing(notice.name, notice.query)
					else
						Step(state)
				is Notice.ConfirmRevert ->
					state.copy(notice = null).reverting(notice.again, sure = true)
				is Notice.ConfirmAction ->
					state.pending?.let { state.copy(notice = null).doing(it.copy(confirmed = true)) }
						?: Step(state.copy(notice = null))
				// Saved only under a name it can have: while it cannot, the notice stays, saying why.
				is Notice.PastingFile ->
					if (notice.problem == null)
						state
							.copy(notice = null)
							.making(
								Change.Pasted(
									notice.folder.resolve(notice.name),
									notice.formats.chosen,
									notice.contents.holding(notice.formats.chosen),
								),
							)
					else
						Step(state)
			}
		// An action that was asking is let go with its question.
		BrowserEvent.Dismissed ->
			Step(
				state.copy(
					notice = null,
					pending =
						state.pending.takeUnless {
							notice is Notice.Asking ||
								notice is Notice.ConfirmAction
						},
				),
			)
		is BrowserEvent.AnswerTyped ->
			Step(
				when (notice) {
					is Notice.Asking -> state.copy(notice = notice.copy(text = event.text))
					// The `@` is how a name is used: typed here, it is not part of the name.
					is Notice.NamingAlias ->
						state.copy(
							notice = notice.copy(name = event.text.removeSuffix("${AliasName.SIGN}")),
						)
					is Notice.PastingFile ->
						state.copy(
							notice = notice.copy(name = event.text, typed = true),
						)
					else -> state
				},
			)
		is BrowserEvent.PasteFormatChosen ->
			Step(
				(notice as? Notice.PastingFile)?.let {
					state.copy(
						notice = it.choosing(event.format),
					)
				}
					?: state,
			)
		BrowserEvent.Cancelled ->
			Step(
				state,
				listOf(Effect.Finish(Outcome.Cancelled)).toPersistentList(),
			)
		is BrowserEvent.Stopped -> state.stopping(event.task)
		// Copying what the notice says leaves it shown.
		is BrowserEvent.CopiedText ->
			Step(
				state,
				listOf(Effect.Copy(event.text)).toPersistentList(),
			)
		else -> Step(state)
	}

// ---- going places ----------------------------------------------------------------------------------------------

/**
 * [to] gone to: the place left goes behind it in the history, and nothing is ahead. Going to the folder shown reads
 * it again, and lands where [landing] says when that read arrives.
 */
internal fun BrowserState.went(to: Path, landing: Landing? = landingFrom(to)): Step {
	val target = to.toAbsolutePath().normalize()

	return if (target == folder)
		reread(landing).let { Step(it.state.copy(address = Address.Crumbs), it.effects) }
	else
		shown(
			Location.Folder(target),
			History((history.back + at).toPersistentList(), persistentListOf()),
			landing,
		)
}

/**
 * The place shown read again, the cursor to land where [landing] says (if anywhere) when the read arrives: a folder
 * read, or a search's results searched for again, shown in their place when they are found.
 */
internal fun BrowserState.reread(landing: Landing? = null): Step =
	when (val at = at) {
		// Shown as it is until the read arrives; what it is told of meanwhile is read after that.
		is Location.Folder ->
			Step(
				copy(
					landing = landing ?: this.landing,
					rereading = rereading?.let { it.copy(reads = it.reads + 1) } ?: Rereading(1),
				),
				listOf(Effect.Read(at.path)).toPersistentList(),
			)
		is Location.Results -> {
			val text = at.finding.text

			Step(
				this,
				listOf(
					Effect.Search(
						text,
						queryOf(
							QueryText.read(text, aliases, here = at.here),
							choosing,
							at.refines,
							aliases,
							at.here,
						),
						Purpose.Refresh,
						inPlace?.tree,
					),
				).toPersistentList(),
			)
		}
		// A place is listed again, what it shows staying until the new listing arrives; but for the files a text
		// search found, which no command lists: they are what they were found to be.
		is Location.Place ->
			if (at.placed.type === FOUND_FILES)
				Step(this)
			else
				copy(landing = landing ?: this.landing).listing(at.placed)
		Location.Trash ->
			Step(
				copy(landing = landing ?: this.landing),
				listOf(Effect.ReadTrash).toPersistentList(),
			)
		// What it shows stays until the new read arrives.
		is Location.System -> Step(this, listOf(Effect.ReadStorage).toPersistentList())
		// Its steps are run again; what it found stays until the last of them gives something.
		is Location.Text -> textReran()
		Location.Recents -> Step(this, listOf(readingRecents()).toPersistentList())
	}

internal fun BrowserState.back(): Step =
	history.back.lastOrNull()?.let {
		shown(
			it,
			History(
				history.back.dropLast(1).toPersistentList(),
				(listOf(at) + history.forward).toPersistentList(),
			),
			landingFrom(it),
		)
	} ?: Step(this)

private fun BrowserState.forward(): Step =
	history.forward.firstOrNull()?.let {
		shown(
			it,
			History(
				(history.back + at).toPersistentList(),
				history.forward.drop(1).toPersistentList(),
			),
			landingFrom(it),
		)
	} ?: Step(this)

/** Going from the folder shown to its parent lands on the folder left, as every file manager does. */
private fun BrowserState.landingFrom(to: Location): Landing? =
	(to as? Location.Folder)?.let { landingFrom(it.path) }

private fun BrowserState.landingFrom(to: Path): Landing? =
	folder
		?.takeIf { it.parent == to }
		?.fileName
		?.let { Landing.On(RowId(it.toString()), choose = false) }

/**
 * [to] shown in place of what is shown, with nothing chosen and nothing searched for in the listing: a folder,
 * waiting for its read; a search's results, at once, and their sizes and dates read as [rows] in sight need them.
 */
internal fun BrowserState.shown(to: Location, history: History, landing: Landing?): Step {
	val left =
		copy(
			at = to,
			history = history,
			listing = Listing.Reading,
			landing = landing,
			naming = null,
			query = "",
			chose = choosing.unchosen(),
			pointed = null,
			address = Address.Crumbs,
			waiting = null,
			// What was being typed named a row of the place left.
			jump = null,
			// And what was being read was the place left.
			rereading = null,
		)

	val gone =
		when (to) {
			is Location.Folder ->
				Step(
					left.copy(rereading = Rereading(1)),
					listOf(Effect.Read(to.path)).toPersistentList(),
				)
			is Location.Results -> left.showingResults(to.finding)
			// A place listed already is shown from what its listing gave; one that is not, once it is listed.
			is Location.Place ->
				to.tree?.let { Step(left.arrived(Listing.Shown(it.rows(to.within)))) }
					?: left.listing(to.placed)
			Location.Trash -> Step(left, listOf(Effect.ReadTrash).toPersistentList())
			// Read afresh: what it showed when it was left is not what is so now.
			// Which kind it showed, and what was folded, are as they were.
			is Location.System ->
				Step(
					left.copy(at = to.copy(storage = null)),
					listOf(Effect.ReadStorage).toPersistentList(),
				)
			// It lists no files, and waits for none to be read.
			is Location.Text -> left.copy(listing = Listing.Shown(emptyList())).textShown(to)
			Location.Recents -> Step(left, listOf(left.readingRecents()).toPersistentList())
		}

	// A text search left stops looking: what it found so far is found again when it is come back to.
	return if ((at as? Location.Text)?.running != null && to !is Location.Text)
		Step(gone.state, (listOf(Effect.FindText(null)) + gone.effects).toPersistentList())
	else
		gone
}

/**
 * The read of the Recents page, for this window: the folders of the application it is a picker for, and the newest
 * files its filter of names admits; none, for a picker of folders, which shows no files.
 */
private fun BrowserState.readingRecents(): Effect.ReadRecents =
	Effect.ReadRecents(
		asker?.key,
		typeFilter.takeUnless {
			choosing is Choosing.Folder
		},
		picksOf(choosing).toPersistentSet(),
	)

/**
 * [finding]'s results in the listing, nothing of them read on disk yet: few enough, every one read at once, the best
 * first; more, those in sight first, as the view says what is (and the rest as it is scrolled to). Their order is the
 * arrangement's, where it can be had of these results, and best first where it cannot.
 */
private fun BrowserState.showingResults(finding: Finding.Matched): Step {
	val listing = Listing.Found(finding, Stats.none(finding.matches.size))
	// The window's order of results, where these can be had in it; best first, from now on, where they cannot.
	val orderable =
		look.order.sort
			?.by
			?.let(listing::orders) != false

	val shown =
		rearranged(
			looks =
				if (orderable)
					looks
				else
					looks.looking(kind, look.copy(order = Order.Relevance)),
			listing = listing,
		)

	// What is shown is the listing just made's, whatever else: with none of it shown, those found, best first.
	val rows = shown.rows as? Rows.Found
	val inSight = rows?.ranksBetween(0, if (listing.few) rows.size else PAGE) ?: Ranks.NONE
	val first =
		if (listing.few)
			inSight.then(listing.matches.ranks)
		else
			inSight

	return shown.stating(first).let {
		Step(
			it.state,
			(it.effects + it.state.ordering()).toPersistentList(),
		)
	}
}

/** The results at [ranks] asked to be read on disk, those not asked for already, in batches. */
private fun BrowserState.stating(ranks: Ranks): Step {
	val listing = listing as? Listing.Found ?: return Step(this)
	val asked = listing.stats.unasked(ranks)

	if (asked.isEmpty())
		return Step(this)

	return Step(
		copy(
			listing = listing.knowing(listing.stats.asking(asked), asked),
		),
		asked.chunked(STAT_BATCH).map { Effect.Stat(listing.matches, it) }.toPersistentList(),
	)
}

/** The rows from [first] to [last] in sight: of a search's results, those and the next few read, where not yet. */
private fun BrowserState.scrolled(first: Int, last: Int): Step {
	val rows = rows as? Rows.Found ?: return Step(this)

	return stating(rows.ranksBetween(first - BEHIND, last + 1 + AHEAD))
}

/** The order the arrangement asks of a search's results, asked to be worked out behind where it is not yet. */
private fun BrowserState.ordering(): List<Effect> {
	val listing = listing as? Listing.Found ?: return emptyList()

	return listOfNotNull(
		listing.pending(arrangement.order)?.let {
			Effect.Order(listing.matches, it)
		},
	)
}

/** How many results are read on disk at a time. */
private const val STAT_BATCH = 256

/** How many of too many results are read first, before the view says which are in sight: a window's worth and more. */
private const val PAGE = 120

/** How many rows behind and ahead of those in sight are read with them, so a scroll finds them read. */
private const val BEHIND = 40
private const val AHEAD = 160

/** The cursor where [landing] says, if that row is shown. */
internal fun BrowserState.landed(landing: Landing): BrowserState =
	if (landing is Landing.Each)
		Landing
			.each(
				(listOf(landing.row) + landing.others).filter {
					it in rows
				},
			)?.let(::landedOn)
			?: this
	else if (landing.row !in rows)
		this
	else
		landedOn(landing)

/** The cursor where [landing] says, every row of which is shown. */
private fun BrowserState.landedOn(landing: Landing): BrowserState =
	when (landing) {
		is Landing.On ->
			copy(
				pointed = Cursor(landing.row, landing.row),
				chose =
					if (landing.choose)
						choosing.chose(setOf(landing.row), rows)
					else
						choosing,
			)
		is Landing.Each ->
			copy(
				pointed = Cursor(landing.row, landing.row),
				chose = choosing.chose(landing.others + landing.row, rows),
			)
		is Landing.Renaming -> renaming(landing.row)
	}

// ---- the listing ------------------------------------------------------------------------------------------------

/**
 * The listing's look changed by [change], and kept for its kind in this window, wherever it goes; the listing arranged
 * anew, and an order of results asked for behind where it is not worked out yet.
 */
private fun BrowserState.looking(change: Look.() -> Look): Step =
	rearranged(looks = looks.looking(kind, look.change())).let {
		Step(it, it.ordering().toPersistentList())
	}

/** What the listing leaves out changed by [change], kept for its kind and its layout in this window. */
private fun BrowserState.filtering(change: Filters.() -> Filters): Step =
	Step(rearranged(looks = looks.filtering(kind, layout, entryFilters.change())))

/** Whether the listing can be put in an order by [column]: a search's results not always (too many to read). */
private fun BrowserState.orders(column: ColumnId): Boolean =
	(listing as? Listing.Found)?.orders(column) ?: true

/**
 * [listing] shown, arranged as [looks], [layout], the filter [offered] has in use and [query] say, in place of what
 * was and how it was arranged. What was chosen is kept where it is still shown, and let go where it is not: a state
 * says nothing is marked that it does not show whatever it is given ([Marks]), and what is let go here is not marked
 * again when the row comes back (a query cleared, a filter lifted).
 */
private fun BrowserState.rearranged(
	looks: Looks = this.looks,
	layout: Layout = this.layout,
	offered: Offered = this.offered,
	query: String = this.query,
	listing: Listing = this.listing,
	collapsed: Set<RecentSection> = this.recentsCollapsed,
	hidden: Set<Path> = this.recentsHidden,
	showHidden: Boolean = this.recentsShowHidden,
	view: RecentsView = this.recentsView,
	tab: RecentSection? = this.recentsTab,
): BrowserState {
	val rows =
		rowsOf(
			listing,
			Arrangement(
				looks.look(role, kind).order,
				looks.filters(role, kind, layout),
				offered.using,
				query,
				recentAt(at, collapsed, hidden, showHidden, view, tab),
			),
		)

	return copy(
		listing = listing,
		looks = looks,
		layout = layout,
		offered = offered,
		query = query,
		recentsCollapsed = collapsed.toPersistentSet(),
		recentsHidden = hidden.toPersistentSet(),
		recentsShowHidden = showHidden,
		recentsView = view,
		recentsTab = tab,
		chose = choosing.within(rows),
		pointed = cursor.within(rows),
		naming = renaming?.takeIf { it.row in rows },
	)
}

/**
 * [section] of the Recents page collapsed to its heading, or opened again where it is collapsed, and kept so. Its
 * entries, collapsed, are no rows of the listing: what was chosen among them is let go, and the cursor, where it was
 * on one, goes to the nearest row left (the one after them, or, where none is, the one before).
 */
private fun BrowserState.folding(section: RecentSection): Step {
	val collapsing = section !in recentsCollapsed
	val was = cursor?.at?.let(rows::indexOf)

	val folded =
		rearranged(
			collapsed =
				if (collapsing)
					recentsCollapsed + section
				else
					recentsCollapsed - section,
		)

	// The rows after the cursor's as they were, then those before it, nearest first: the first still shown.
	val nearest =
		was
			?.takeIf { folded.cursor == null }
			?.let { at -> (at + 1 until rows.size) + (at - 1 downTo 0) }
			?.map(rows::idAt)
			?.firstOrNull { it in folded.rows }

	return Step(
		nearest?.let { folded.copy(pointed = Cursor(it, it)) } ?: folded,
		listOf(Effect.FoldRecents(section, collapsing)).toPersistentList(),
	)
}

/**
 * The Recents page shown as [view] says: here at once, and kept so, for every window. What the preferences say of it
 * is not taken up until it is kept ([BrowserState.recentsKeeping]).
 */
private fun BrowserState.viewing(view: RecentsView): Step {
	val ask = (recentsKeeping ?: 0) + 1

	return Step(
		rearranged(view = view).copy(recentsKeeping = ask),
		listOf(Effect.KeepRecentsView(view, ask)).toPersistentList(),
	)
}

/** [listing] shown in place of what was, arranged as the window arranges it, what was chosen kept where it still is. */
private fun BrowserState.relisted(listing: Listing): BrowserState =
	rearranged(listing = listing)

private fun BrowserState.clicked(row: RowId, click: Click): BrowserState {
	if (row !in rows)
		return this

	val anchor = cursor?.anchor ?: row

	return when {
		!choosing.many || click == Click.Only ->
			copy(chose = choosing.chose(setOf(row), rows), pointed = Cursor(row, row))
		click == Click.Toggle ->
			copy(
				chose = choosing.toggled(row, rows),
				pointed = Cursor(row, row),
			)
		else ->
			copy(
				chose = choosing.chose(rows.between(anchor, row), rows),
				pointed = Cursor(row, anchor),
			)
	}
}

private fun BrowserState.moved(move: Move, carry: Carry): BrowserState {
	if (rows.isEmpty())
		return this

	val from = cursor?.at?.let(rows::indexOf)
	val to =
		when (move) {
			Move.First -> 0
			Move.Last -> rows.size - 1
			// The first move with no cursor yet lands on the first row, whichever way it goes.
			is Move.By -> from?.let { (it + move.rows).coerceIn(0, rows.size - 1) } ?: 0
		}
	val target = rows.idAt(to)
	val anchor = cursor?.anchor ?: target

	return when {
		carry == Carry.Extend && choosing.many ->
			copy(
				chose = choosing.chose(rows.between(anchor, target), rows),
				pointed = Cursor(target, anchor),
			)
		carry == Carry.Stay && choosing.many -> copy(pointed = Cursor(target, anchor))
		else ->
			copy(
				chose = choosing.chose(setOf(target), rows),
				pointed = Cursor(target, target),
			)
	}
}

private fun BrowserState.toggled(): BrowserState =
	cursor?.let {
		copy(chose = choosing.toggled(it.at, rows), pointed = Cursor(it.at, it.at))
	}
		?: moved(Move.First, Carry.Choose)

private fun BrowserState.choseAll(): BrowserState =
	if (choosing.many)
		copy(
			chose =
				choosing.chose(
					(0 until rows.size).mapTo(LinkedHashSet(), rows::idAt),
					rows,
				),
		)
	else
		this

/**
 * [typed] typed into the listing at [at]: added to the letters typed before it, where their [pause] had not run out,
 * and the first of new ones otherwise; and the cursor to a row they name ([sought]). A space begins nothing: it is a
 * letter only of a name already begun.
 */
private fun BrowserState.jumped(typed: Char, at: Long, pause: JumpPause): BrowserState {
	val before =
		jump
			?.takeIf { at < it.until }
			?.typed
			.orEmpty()

	if (before.isEmpty() && typed.isWhitespace())
		return this

	return sought(before + typed, at + pause.millis)
}

/**
 * The last of the letters being typed taken back, the rest going on [until] then: the cursor to a row they name, or
 * nothing typed.
 */
private fun BrowserState.jumpErased(until: Long): BrowserState {
	val left = jump?.typed?.dropLast(1) ?: return this

	return if (left.isEmpty())
		copy(jump = null)
	else
		sought(left, until)
}

/**
 * The cursor to a row [typed] names, the letters going on [until] then: where it is, while its row is one of them, so
 * that a letter more only narrows what the cursor is on; and otherwise the next of them after it, round from the top
 * past the last. Where none is named, nothing moves, and the jump says so.
 */
private fun BrowserState.sought(typed: String, until: Long): BrowserState {
	val named = rows.namedBy(typed)
	val from = cursor?.at?.let(rows::indexOf)

	return landed(
		named?.let { from?.takeIf(named) ?: rows.next(from, onward = true, named) },
		Jump(typed, until, found = named != null),
	)
}

/**
 * The cursor to the next row the letters being typed name, going [onward] or back, round past the last or the first;
 * the letters going on [until] then. Where none is named, nothing moves.
 */
private fun BrowserState.jumpStepped(onward: Boolean, until: Long): BrowserState {
	val jump = jump ?: return this
	val from = cursor?.at?.let(rows::indexOf)

	return landed(
		rows.namedBy(jump.typed)?.let { rows.next(from, onward, it) },
		jump.copy(until = until),
	)
}

/**
 * Whether the row at a place is one [typed] names: where any name starts with it, those that do; where none does, those
 * that have it anywhere. Case is not told apart. None, where no name has it at all.
 */
private fun Rows.namedBy(typed: String): ((Int) -> Boolean)? =
	sequenceOf<(String) -> Boolean>(
		{ it.startsWith(typed, ignoreCase = true) },
		{ it.contains(typed, ignoreCase = true) },
	).map { names -> { place: Int -> names(nameAt(place)) } }
		.firstOrNull { named -> (0 until size).any(named) }

/**
 * The place of the next row [named] from [from], going [onward] or back, and round past the last or the first, to
 * [from] itself again last of all; from nowhere, the first such row, or the last going back.
 */
private fun Rows.next(from: Int?, onward: Boolean, named: (Int) -> Boolean): Int? {
	val step =
		if (onward)
			1
		else
			-1

	val start =
		from ?: if (onward)
			-1
		else
			size

	return (1..size)
		.asSequence()
		.map { (start + it * step).mod(size) }
		.firstOrNull(named)
}

/** [jump] being typed, and the cursor on the row at [place], chosen, where there is one; where not, it stays. */
private fun BrowserState.landed(place: Int?, jump: Jump): BrowserState {
	val found = place?.let(rows::idAt) ?: return copy(jump = jump)

	return copy(
		chose = choosing.chose(setOf(found), rows),
		pointed = Cursor(found, found),
		jump = jump,
	)
}

internal fun BrowserState.activated(id: RowId): Step {
	val row = rows[id] ?: return Step(this)

	val path = row.path ?: return activatedInPlace(row)

	return when {
		row.isFolder -> went(path)
		choosing is Choosing.Exploring ->
			Step(
				this,
				listOf(Effect.Open(listOf(path).toPersistentList())).toPersistentList(),
			)
		// Saving, a file opened is the file to save over: chosen, and saved over once the user says so. The name
		// typed is left as it is, for the answer to be no.
		choosing is Choosing.SaveAs ->
			copy(chose = choosing.chose(setOf(id), rows)).notice(Notice.Replace(path))
		else -> finished(listOf(path))
	}
}

// ---- accepting ---------------------------------------------------------------------------------------------------

internal fun BrowserState.accepted(): Step {
	if (waiting != null)
		return Step(this)

	val chosen = chosenRows
	val files = chosen.filterNot { it.isFolder }

	return when (choosing) {
		// What is chosen opened: the files with their applications; a folder alone, gone into.
		is Choosing.Exploring ->
			when {
				// An entry of a place is opened as a double click opens it; several are not opened together.
				chosen.any { it.path == null } ->
					chosen.singleOrNull()?.let { activated(it.id) }
						?: Step(this)
				files.isNotEmpty() ->
					Step(
						this,
						listOf(
							Effect.Open(
								files
									.mapNotNull {
										it.path
									}.toPersistentList(),
							),
						).toPersistentList(),
					)
				else -> chosen.singleOrNull()?.let { activated(it.id) } ?: Step(this)
			}
		is Choosing.OneFile ->
			when {
				choosing.typed != null -> looking(choosing.typed)
				else -> chosen.singleOrNull()?.let { opening(it) } ?: Step(this)
			}
		is Choosing.Files ->
			when {
				choosing.typed != null -> looking(choosing.typed)
				files.isNotEmpty() -> finished(files.mapNotNull { it.path })
				else -> chosen.singleOrNull()?.let { opening(it) } ?: Step(this)
			}
		// The name typed is what is saved under, whatever row is chosen.
		is Choosing.SaveAs -> looking(choosing.name)
		is Choosing.Folder ->
			when {
				!choosing.typed.isNullOrBlank() -> looking(choosing.typed)
				else ->
					(chosen.singleOrNull()?.path ?: folder)?.let { finished(listOf(it)) } ?: Step(this)
			}
	}
}

private fun BrowserState.opening(row: Row): Step {
	val path = row.path ?: return activated(row.id)

	return if (row.isFolder)
		went(path)
	else
		finished(listOf(path))
}

/** What [text] names, looked up on disk before anything is done with it. */
private fun BrowserState.looking(text: String): Step {
	val names = namesIn(text)

	if (names.isEmpty())
		return Step(this)

	val paths = names.mapNotNull { pathOf(it, base, home) }

	if (paths.size < names.size)
		return Step(
			copy(
				notice =
					if (base ==
						null
					)
						Notice.NoFolder(text.trim())
					else
						Notice.NotFound(text.trim()),
			),
		)

	val lookup = Lookup.Accepting(text, paths.toPersistentList())

	return Step(copy(waiting = lookup), listOf(Effect.Look(lookup)).toPersistentList())
}

private fun BrowserState.goingTo(): Step {
	val text = (address as? Address.Editing)?.text?.trim() ?: return Step(this)

	if (text.isEmpty())
		return Step(copy(address = Address.Crumbs))

	val path =
		pathOf(text, folder, home)
			?: return Step(
				copy(
					notice =
						if (folder ==
							null
						)
							Notice.NoFolder(text)
						else
							Notice.NotFound(text),
				),
			)

	return goingTo(text, path)
}

/** [path] gone to as a path typed as [text] is: a folder gone into, a file's folder gone to with it chosen. */
private fun BrowserState.goingTo(text: String, path: Path): Step {
	val lookup = Lookup.Going(text, path)

	return Step(copy(waiting = lookup), listOf(Effect.Look(lookup)).toPersistentList())
}

/**
 * Files dropped on [spot]. On a folder, they are given to it as [transfer] says. On the listing itself, an explorer
 * gives them to the folder shown (results, which are no folder, take nothing); a picker goes to the first of them
 * instead, as to a path typed, since files dropped on a picker are files to choose.
 */
private fun BrowserState.dropped(
	paths: List<Path>,
	spot: DropSpot,
	transfer: Transfer,
): Step =
	when (spot) {
		is DropSpot.Into -> transferring(paths, spot.folder, transfer)
		DropSpot.Here ->
			when {
				choosing is Choosing.Exploring ->
					folder?.let { transferring(paths, it, transfer) }
						?: givingIn(paths)
				else -> paths.firstOrNull()?.let { goingTo(it.toString(), it) } ?: Step(this)
			}
	}

/**
 * [sources] given to [into] as [transfer] says, as a paste or a drop gives them. Nothing is done for what would be no
 * change at all: a folder given to itself, or files moved to the folder they are in.
 */
internal fun BrowserState.transferring(
	sources: List<Path>,
	into: Path,
	transfer: Transfer,
): Step {
	val given =
		sources
			.filter { it != into }
			.filter { transfer != Transfer.Move || it.parent != into }

	return if (given.isEmpty())
		Step(this)
	else
		making(transfer.changeOf(given, into))
}

private fun BrowserState.finished(paths: List<Path>): Step =
	Step(
		this,
		listOf(Effect.Finish(Outcome.Chosen(paths.toPersistentList()))).toPersistentList(),
	)

internal fun BrowserState.notice(notice: Notice): Step = Step(copy(notice = notice))

/**
 * What the clipboard held, read to be saved as a file of [into]: its name and its format asked for, or, where it holds
 * nothing that can be a file, that said. Asked while another notice is shown, which comes first, nothing.
 */
private fun BrowserState.pasteRead(into: Path, contents: ClipContents): Step =
	if (notice != null)
		Step(this)
	else
		notice(
			Notice.PastingFile.of(into, contents, namesIn(into))
				?: Notice.Failed(
					"Nothing to paste",
					"The clipboard is empty, or holds nothing that can be saved as a file.",
				),
		)

/** The names of [folder]'s entries, where it is the folder shown and its entries are read; none, where not. */
private fun BrowserState.namesIn(folder: Path): PersistentSet<String> =
	(listing as? Listing.Shown)
		?.takeIf { folder == this.folder }
		?.entries
		?.mapTo(HashSet()) { it.name }
		?.toPersistentSet()
		?: persistentSetOf()

// ---- what the disk said -------------------------------------------------------------------------------------------

private fun answered(state: BrowserState, answer: Answer): Step =
	when (answer) {
		// What nothing opened is offered to an application the user chooses; what failed to start is said.
		is Answer.Opened ->
			Step(
				state.copy(
					notice =
						answer.opening.failures.firstOrNull()?.let {
							Notice.Failed("Couldn't open “${it.what}”", it.why)
						}
							?: state.notice,
				),
				listOfNotNull(
					answer.opening.unopened
						.takeIf {
							it.isNotEmpty()
						}?.let { Effect.Ask(Request.OpenWith(it)) },
				).toPersistentList(),
			)
		is Answer.Started ->
			when (val launched = answer.launched) {
				is Launched.Started -> Step(state)
				is Launched.Failed ->
					state.notice(
						Notice.Failed("Couldn't open ${launched.what}", launched.why),
					)
			}
		is Answer.Broke -> state.broke(answer.asking, answer.fault)
		is Answer.Clipped -> state.pasted(answer.into, answer.clip, answer.carried)
		is Answer.PasteRead -> state.pasteRead(answer.into, answer.contents)
		is Answer.Listed -> state.listed(answer.placed, answer.listing)
		is Answer.Ran -> state.ran(answer.job, answer.failure)
		is Answer.Said -> state.said(answer.task, answer.line)
		is Answer.Progressed -> state.progressed(answer.task, answer.progress)
		// The folder shown changed on disk: what is chosen and where the cursor is are kept as they are. Told which
		// of its entries changed, those alone are read again; told only that something did, all of it is.
		is Answer.Touched ->
			if (answer.folder == state.folder)
				state.touched(answer.folder, answer.touch)
			else
				Step(state)
		is Answer.EntriesRead ->
			if (answer.folder == state.folder)
				Step(state.retold(answer.rows))
			else
				Step(state)
		is Answer.TempMade -> state.openingOut(answer.folder, answer.carried)
		is Answer.ScratchMade -> state.scratched(answer.folder, answer.pending)
		is Answer.Configured ->
			Step(
				state.copy(
					actions = answer.actions,
					terminal = answer.terminal,
					menus = answer.menus,
				),
			)
		is Answer.Placed -> state.placed(answer.sidebar)
		is Answer.Drove -> state.drove(answer)
		is Answer.Relisted ->
			Step(
				state.copy(looks = state.looks.relisted(state.role, answer.listings)),
			)
		is Answer.Aliased -> state.aliased(answer.aliases)
		is Answer.RecentsFolded -> Step(state.rearranged(collapsed = answer.collapsed))
		is Answer.Thumbnailed -> Step(state.copy(thumbnails = answer.shown))
		is Answer.Clipboard -> Step(state.copy(clip = answer.clip))
		is Answer.Located -> state.located(answer)
		is Answer.RecentsHid -> Step(state.rearranged(hidden = answer.hidden))
		// Taken up, unless what this window asked last is still to be kept: then it is a step on the way to that.
		is Answer.RecentsViewed ->
			Step(
				if (state.recentsKeeping == null)
					state.rearranged(view = answer.view)
				else
					state,
			)
		is Answer.RecentsViewKept ->
			Step(
				if (state.recentsKeeping == answer.ask)
					state.rearranged(view = answer.view).copy(recentsKeeping = null)
				else
					state,
			)
		// Only what is shown for want of that answer is changed by it: anything else has moved on.
		is Answer.Stood ->
			when {
				state.listing != Listing.Unreached(answer.was) -> Step(state)
				// Reading, and no longer said not to answer: what else is told of it meanwhile has nothing to change.
				answer.now == null -> state.copy(listing = Listing.Reading).reread()
				else -> Step(state.copy(listing = Listing.Unreached(answer.now)))
			}
		// A read of a folder no longer shown is too late to matter.
		is Answer.Arrived ->
			if (answer.folder == state.folder)
				state.read(answer.folder, answer.read)
			else
				Step(state)
		is Answer.Changed -> state.changed(answer.change, answer.result, answer.doing)
		// Gone for good: whatever is shown read again, and where something could not be, why.
		is Answer.Erased ->
			state
				.copy(
					running =
						state.running
							.filterNot { it.task == Task.Deleting(answer.erasing) }
							.toPersistentList(),
				).reread()
				.let {
					Step(
						it.state.copy(
							notice =
								answer.failed?.let { why ->
									Notice.Failed("Couldn't delete ${erasedOf(answer.erasing)}", why)
								}
									?: it.state.notice,
						),
						it.effects,
					)
				}
		is Answer.TrashRead ->
			if (state.inTrash)
				Step(state.arrived(answer.read))
			else
				Step(state)
		// Shown where the page still is, the cursor and what is chosen staying where the new read still has them.
		is Answer.RecentsRead ->
			if (state.at == Location.Recents)
				Step(state.relisted(Listing.Recent(answer.page)).copy(landing = null))
			else
				Step(state)
		// The System page lists no files: once read, there is nothing more to wait for.
		is Answer.StorageRead ->
			state.system?.let {
				Step(
					state.copy(
						at = it.copy(storage = answer.storage),
						listing = Listing.Shown(emptyList()),
					),
				)
			} ?: Step(state)
		is Answer.Searched -> state.searched(answer.finding, answer.purpose)
		is Answer.TextFound -> state.textFound(answer.run, answer.hits)
		is Answer.TextEnded -> state.textEnded(answer.run, answer.ending)
		is Answer.Previewed -> state.previewed(answer.ask, answer.preview)
		is Answer.TextFiltered -> state.textFiltered(answer.ask, answer.admitted)
		is Answer.FoundListed -> state.foundListed(answer.ask, answer.tree, answer.finding)
		// What was read of results, or an order of them, for results no longer shown, is too late too.
		is Answer.Stated ->
			when (val listing = state.listing) {
				is Listing.Found ->
					Step(
						if (listing.matches === answer.matches)
							state.relisted(
								listing.knowing(listing.stats.read(answer.ranks, answer.stats), answer.ranks),
							)
						else
							state,
					)
				else -> Step(state)
			}
		is Answer.Ordered ->
			when (val listing = state.listing) {
				is Listing.Found ->
					Step(
						if (listing.matches === answer.matches)
							state.relisted(
								Listing.Found(
									listing.finding,
									listing.stats,
									listing.orders + (answer.column to answer.order),
								),
							)
						else
							state,
					)
				else -> Step(state)
			}
		// So is a lookup the picker no longer waits for.
		is Answer.Looked ->
			if (answer.lookup == state.waiting)
				state.copy(waiting = null).looked(answer.lookup) {
					answer.found[it]
						?: Found.Nothing(inFolder = false)
				}
			else
				Step(state)
	}

/**
 * prism went wrong answering [asking] ([fault]). Whatever waited for the answer is told there is none, each in the way
 * that is true of it (a folder not read is shown as that; what was being read of a result is not known, and is not
 * asked again; an order that cannot be had is given up), and nothing is put in an answer's place. It is said as
 * prism's mistake: in the listing, where that is where it shows; in the search's window, for a search; and otherwise
 * as a notice. An answer too late to matter (for a folder since left) changes nothing, as any such answer.
 */
private fun BrowserState.broke(asking: Effect.Asking, fault: Fault): Step {
	fun Step.said() =
		Step(state.copy(notice = Notice.Broke(failingOf(asking), fault)), effects)

	val unread = Listing.Unreadable(fault.said)

	return when (asking) {
		is Effect.Read ->
			if (asking.folder == folder)
				read(asking.folder, unread)
			else
				Step(this)
		Effect.ReadTrash ->
			if (inTrash)
				Step(arrived(unread))
			else
				Step(this)
		is Effect.ReadRecents ->
			if (at == Location.Recents)
				Step(arrived(unread))
			else
				Step(this)
		is Effect.ListPlace -> listed(asking.placed, PlaceListing.Failed(fault.said))
		// Said where the file would have been shown.
		is Effect.Preview -> previewed(asking.ask, Preview.Unshown(fault.said))
		// Its step has failed, and says so.
		is Effect.FilterText -> textFiltered(asking.ask, Reading.Wrong(fault.said))
		is Effect.ListFound -> Step(this).said()
		is Effect.Look ->
			if (asking.lookup == waiting)
				Step(copy(waiting = null)).said()
			else
				Step(this)
		// Nothing is known to be there, then: the index's matches are what there is to go to.
		is Effect.Locate -> Step(this)
		// A change half done is a change: what is shown is read again, and nothing is kept to undo.
		is Effect.Make -> rested(asking.change).reread().said()
		is Effect.Erase -> reread().said()
		// What was last read of the machine's storage stays, which is what it is.
		Effect.ReadStorage ->
			if (system != null)
				Step(this).said()
			else
				Step(this)
		// The search's window says so itself; results shown that were to be searched again stay, and it is said.
		is Effect.Search ->
			searched(Finding.Failed(asking.text, fault), asking.purpose).let {
				if (asking.purpose == Purpose.Refresh && results?.text == asking.text)
					it.said()
				else
					it
			}
		is Effect.Stat ->
			(listing as? Listing.Found)
				?.takeIf { it.matches === asking.matches }
				?.let {
					Step(
						relisted(it.knowing(it.stats.unknown(asking.ranks), asking.ranks)),
					).said()
				}
				?: Step(this)
		// What changed is not known, then: the folder is shown as it was, until it is next read.
		is Effect.ReadEntries -> Step(this).said()
		// The order that could not be worked out is given up: the results are best first, as they are before any.
		is Effect.Order ->
			(listing as? Listing.Found)
				?.takeIf {
					it.matches === asking.matches &&
						it.pending(arrangement.order) == asking.column
				}?.let {
					Step(
						rearranged(looks = looks.looking(kind, look.copy(order = Order.Relevance))),
					).said()
				}
				?: Step(this)
		// It is no longer under way, and what it may have half done is read again; nothing follows it.
		is Effect.Run -> ran(asking.job, fault.said).said()
		is Effect.Open, is Effect.Terminal, is Effect.ReadClip, is Effect.ReadPaste,
		is Effect.Launch,
		is Effect.Scratch, is Effect.Temp,
		-> Step(this).said()
	}
}

/** What could not be done, [asking] having gone wrong, as what is said of it names it. */
internal fun failingOf(asking: Effect.Asking): String =
	when (asking) {
		is Effect.Read -> "Couldn't read “${asking.folder.fileName ?: asking.folder}”"
		is Effect.Look, is Effect.Locate -> "Couldn't look up the path"
		is Effect.Make -> failingOf(asking.change, asking.doing)
		is Effect.Erase -> "Couldn't delete ${erasedOf(asking.erasing)}"
		Effect.ReadTrash -> "Couldn't read the trash"
		is Effect.ReadRecents -> "Couldn't read recent files and folders"
		Effect.ReadStorage -> "Couldn't read this computer's storage"
		is Effect.Search -> "Couldn't search for “${asking.text}”"
		is Effect.Preview -> "Couldn't show “${asking.ask.path.fileName ?: asking.ask.path}”"
		is Effect.FilterText -> "Couldn't filter the files by “${asking.ask.text}”"
		is Effect.ListFound -> "Couldn't list the files found"
		is Effect.Stat -> "Couldn't read the sizes and dates of the results"
		is Effect.ReadEntries ->
			"Couldn't read what changed in “${asking.folder.fileName ?: asking.folder}”"
		is Effect.Order -> "Couldn't sort the results"
		is Effect.Open -> "Couldn't open ${countOf(asking.paths)}"
		is Effect.Terminal -> "Couldn't open a terminal"
		is Effect.ReadClip, is Effect.ReadPaste -> "Couldn't read the clipboard"
		is Effect.ListPlace -> "Couldn't open “${asking.placed.title}”"
		is Effect.Run -> "“${asking.job.label}” failed"
		is Effect.Launch -> "Couldn't open ${asking.job.label}"
		is Effect.Scratch -> "“${asking.pending.action.label}” failed"
		is Effect.Temp -> "“${asking.carried.pending.action.label}” failed"
	}

/**
 * [read] shown: what was chosen kept where it is still there (nothing was, in a folder just gone to), and the cursor
 * landed where the state says it should. A folder picker's listing holds only folders.
 */
internal fun BrowserState.arrived(read: Listing.Read): BrowserState {
	val held =
		when {
			read is Listing.Shown && choosing is Choosing.Folder ->
				Listing
					.Shown(
						read.entries.filter {
							it.isFolder
						},
					)
			else -> read
		}

	// What is shown already, read again: the listing it was, as far as it is ([Listing.Shown.reread]).
	val was = listing as? Listing.Shown
	val listing = (held as? Listing.Shown)?.let { was?.reread(it) } ?: held

	// Nothing of it differs: nothing is marked anew, and nothing shown is touched.
	val shown =
		if (listing === this.listing)
			this
		else
			relisted(listing)

	return if (shown === this && landing == null)
		this
	else
		shown.copy(landing = null).let { landing?.let(it::landed) ?: it }
}

/**
 * [folder], which is shown, told to have changed on disk, and what of it ([touch]): the entries named are read
 * again, those alone, or, where it cannot be said which, the whole of it. While the whole of it is being read
 * already, nothing is read yet: what a read that began before the change says would undo what was read of the
 * change, so the change is read once that read is back ([read]).
 */
private fun BrowserState.touched(folder: Path, touch: Touch): Step {
	val rereading = rereading

	return when {
		rereading != null ->
			Step(copy(rereading = rereading.copy(touched = rereading.touched + touch)))
		touch is Touch.Entries && listing is Listing.Shown ->
			Step(this, listOf(Effect.ReadEntries(folder, touch.names)).toPersistentList())
		else -> reread()
	}
}

/**
 * [folder], which is shown, read, the whole of it ([arrived]); and, that being the last such read under way, what
 * it was told had changed while they were is read now, after them.
 */
private fun BrowserState.read(folder: Path, read: Listing.Read): Step {
	val under = rereading?.takeIf { it.reads > 1 }?.let { it.copy(reads = it.reads - 1) }
	val shown = arrived(read)

	val settled =
		if (shown.rereading == under)
			shown
		else
			shown.copy(rereading = under)

	return when (val touched = rereading?.touched?.takeIf { under == null }) {
		null, Touch.NOTHING -> Step(settled)
		else -> settled.touched(folder, touched)
	}
}

/**
 * The folder shown, some of its entries having changed on disk: [rows] says what each of those named now is (none,
 * for one no longer there). The listing is what it was but for those; where none of them differs from what was held
 * (a file written and the same size and date as before), it is the very listing it was, and the state the very state.
 * A folder picker's listing holds no files, so one that came is not among them.
 */
private fun BrowserState.retold(rows: Map<String, Row?>): BrowserState {
	val was = listing as? Listing.Shown ?: return this

	val listing =
		was.with(
			rows
				.mapKeys { (name, _) -> RowId(name) }
				.mapValues { (_, row) ->
					row?.takeIf { it.isFolder || choosing !is Choosing.Folder }
				},
		)

	return if (listing === was)
		this
	else
		relisted(listing)
}

private fun BrowserState.looked(lookup: Lookup, at: (Path) -> Found): Step =
	when (lookup) {
		is Lookup.Going ->
			when (at(lookup.path)) {
				Found.Folder -> went(lookup.path)
				Found.File ->
					if (choosing is Choosing.Folder)
						notice(Notice.NotAFolder(lookup.text))
					else
						lookup.path.parent?.let {
							went(it, Landing.On(RowId(lookup.path.fileName.toString()), choose = true))
						}
							?: notice(Notice.NotFound(lookup.text))
				is Found.Nothing -> notice(Notice.NotFound(lookup.text))
			}
		is Lookup.Accepting -> accepting(lookup, lookup.paths.map { it to at(it) })
	}

private fun BrowserState.accepting(
	lookup: Lookup.Accepting,
	found: List<Pair<Path, Found>>,
): Step {
	val one = found.singleOrNull()
	val notFound = notice(Notice.NotFound(lookup.text.trim()))

	return when (choosing) {
		// Nothing is typed to be accepted while exploring: a lookup of one is too late to matter.
		is Choosing.Exploring -> Step(this)
		is Choosing.OneFile ->
			when (one?.second) {
				Found.Folder -> went(one.first)
				Found.File -> finished(listOf(one.first))
				else -> notFound
			}
		is Choosing.Files -> {
			val missing = found.firstOrNull { it.second is Found.Nothing }
			val files = found.filter { it.second == Found.File }

			when {
				missing != null ->
					notice(
						Notice.NotFound(missing.first.fileName?.toString() ?: lookup.text),
					)
				files.isNotEmpty() -> finished(files.map { it.first })
				one != null -> went(one.first)
				else -> Step(this)
			}
		}
		is Choosing.SaveAs ->
			when (val what = one?.second) {
				// A folder named is gone into, to save in, with the name to save under still to give.
				Found.Folder -> copy(chose = Choosing.SaveAs(name = "")).went(one.first)
				Found.File -> notice(Notice.Replace(one.first))
				is Found.Nothing ->
					if (what.inFolder)
						finished(listOf(one.first))
					else
						notice(Notice.NotFound(one.first.parent?.toString() ?: lookup.text))
				null -> notFound
			}
		is Choosing.Folder ->
			when (one?.second) {
				Found.Folder -> finished(listOf(one.first))
				Found.File -> notice(Notice.NotAFolder(lookup.text.trim()))
				else -> notFound
			}
	}
}

// ---- the search of the index ------------------------------------------------------------------------------------

/** The search as [change] makes it, where there is an index to search. */
private fun BrowserState.withSearch(change: Search.Ready.() -> Search): BrowserState =
	when (val search = search) {
		is Search.Ready -> copy(search = search.change())
		is Search.Unavailable -> this
	}

/**
 * The search's window opened with [text] in its field and searched for: nothing, for a search begun (and begun again,
 * where it was open already), since what was searched for last is seldom what is wanted next; what the results shown
 * were searched for, where those are to be changed. It searches within [refines]: the pinned results it was begun
 * from, where it was, which is no search for prism's own things. What it finds is shown pinned where the results it
 * was opened from are: a search made from pinned results is one more of the same refining, and the next is made
 * within it without its being pinned by hand. With no index, the window says why there is no search.
 */
private fun BrowserState.openedSearch(
	text: String,
	refines: Refines,
	aim: Aim = Aim.Find,
): Step {
	val opened =
		Search
			.Ready(
				open = true,
				// How a query is written is still to be asked for; the rest are not among any search's results, and
				// none of them is a place to go to.
				offers =
					offers
						.filter { aim is Aim.Find && (!refines.any || it == Own.Help) }
						.toPersistentList(),
				refines = refines,
				pins = aim is Aim.Find && shownResults?.pinned == true,
				aliases = aliases,
				aim = aim,
				here = here,
			).typed(text)

	return when (val search = search) {
		// A place is searched by its own listing, whether or not there is an index of the disk.
		is Search.Unavailable ->
			if (inPlace?.tree != null)
				copy(search = opened).previewing()
			else
				Step(copy(search = search.copy(open = true)))
		is Search.Ready -> copy(search = opened).previewing()
	}
}

/** The results shown, where a search's results are what is shown. */
private val BrowserState.shownResults: Location.Results? get() = at as? Location.Results

/**
 * The folder a search opened now means by `:here`: the one shown; of a search's results, the one they were searched
 * for from, so that a search made within them, or made again, means what theirs did. None, of anything else.
 */
private val BrowserState.here: Path? get() = folder ?: shownResults?.here

/**
 * The results shown pinned, or not, as [pinned] says: the same
 * results in the same place, so nothing is searched again and nothing of the listing changes, and the history is as
 * it was. Nothing, where no results are shown.
 */
private fun BrowserState.pinned(pinned: Boolean): BrowserState =
	shownResults?.let { copy(at = it.copy(pinned = pinned)) } ?: this

/**
 * The name asked for, under which the search whose results are shown is kept as an alias: of the whole index's
 * results only, since that is what an alias searches. Results found within pinned searches are all of those searches
 * at once, written as one ([QueryText.joined]); where one of them was left unfinished they cannot be written so, and
 * that is said instead.
 */
private fun BrowserState.namingAlias(): Step {
	val results = shownResults?.takeIf { it.within == null } ?: return Step(this)
	val query = QueryText.joined(results.searches)

	return notice(
		if (query != null)
			Notice.NamingAlias(query, "", aliases)
		else
			Notice.Failed(
				"Couldn't save as alias",
				results.searches
					.firstNotNullOfOrNull { text ->
						QueryText.unfinished(text)?.let { "${it.message} in “$text”." }
					}.orEmpty() + " Edit the search, then save it.",
			),
	)
}

/**
 * An alias, [name] for [query], one more of those there are: in every search of this window at once, and kept for
 * every window.
 */
private fun BrowserState.aliasing(name: String, query: String): Step =
	aliased(Aliases.of(aliases.written + (name to query)).aliases).let {
		Step(it.state, (it.effects + Effect.Alias(name, query)).toPersistentList())
	}

/**
 * The search aliases as they now are: a search open is read with them, and searched for again where it is open,
 * since what it was typed as may mean something else now. Told of the aliases it already has (as a window is once,
 * when it opens, of what the preferences say), nothing has changed and nothing is searched for again.
 */
private fun BrowserState.aliased(aliases: Aliases): Step =
	if (aliases.written == this.aliases.written)
		Step(this)
	else
		changedAliases(aliases)

private fun BrowserState.changedAliases(aliases: Aliases): Step =
	copy(
		aliases = aliases,
		// A name being asked for is one more of the aliases there now are.
		notice = (notice as? Notice.NamingAlias)?.copy(among = aliases) ?: notice,
	).withSearch { copy(aliases = aliases) }.let {
		if (it.search.open)
			it.previewing()
		else
			Step(it)
	}

/** The search's text searched for, for the window's matches; nothing, for no text. */
private fun BrowserState.previewing(): Step {
	val search = search as? Search.Ready ?: return Step(this)

	// Where a place to go to is asked for and what is typed is a path, what is at it on the disk is asked too: the
	// index need not hold it for it to be gone to.
	val locating =
		listOfNotNull(
			search.text
				.trim()
				.takeIf { search.aim is Aim.Go && (it.startsWith("/") || it.startsWith("~")) }
				?.let { pathOf(it, null, home) }
				?.let { Effect.Locate(search.text, it) },
		)

	// Nothing typed, or nothing yet that can be searched for (`ext:` alone), would find everything: nothing is found.
	if (!search.searchable)
		return Step(
			copy(search = search.copy(found = null).aimed()),
			locating.toPersistentList(),
		)

	return Step(
		this,
		(
			locating +
				Effect.Search(
					search.text,
					queryOf(search.read, choosing, search.refines, search.aliases, search.here),
					Purpose.Preview,
					inPlace?.tree,
				)
		).toPersistentList(),
	)
}

/**
 * What is on the disk at the path typed, for a search's window that is to go somewhere and still has that typed: a
 * folder or a file there is listed first, to be gone to; nothing there, and nothing is listed for it.
 */
private fun BrowserState.located(answer: Answer.Located): Step {
	val search = search as? Search.Ready ?: return Step(this)

	if (search.aim !is Aim.Go || search.text != answer.text)
		return Step(this)

	val there =
		when (answer.found) {
			Found.Folder -> Aim.There(answer.text, answer.path, folder = true)
			Found.File -> Aim.There(answer.text, answer.path, folder = false)
			is Found.Nothing -> null
		}

	return Step(copy(search = search.copy(aim = Aim.Go(there), menu = null).aimed()))
}

private fun Search.Ready.closed(): Search =
	copy(open = false, highlighted = null, showing = false, menu = null)

private fun BrowserState.searchTyped(text: String): Step =
	withSearch {
		typed(text)
	}.previewing()

/**
 * Which of prism's own things a search in this window can find: all of them, in an explorer; in a picker, which is
 * another application's window for a moment and has no preferences of its own to open, the system's page and how a
 * query is written.
 */
private val BrowserState.offers: List<Own>
	get() =
		when (role) {
			Role.Explorer -> Own.ALL
			Role.Picker -> listOf(Own.System, Own.Help)
		}

/**
 * The arrows' match [by] down: from the field, the first; up from the first, back to the field. With a result's menu
 * open, they move through its actions instead, and the result stays the one it is.
 */
private fun Search.Ready.moved(by: Int): Search {
	if (menu != null)
		return copy(menu = menu.copy(actions = menu.actions.moved(by)))
	if (listed == 0)
		return copy(highlighted = null)

	val next = (highlighted ?: -1) + by

	return copy(
		highlighted =
			if (next < 0)
				null
			else
				next.coerceAtMost(listed - 1),
	)
}

/**
 * The menu of what can be done to what the window lists [at] opened, the arrows put on that; with no [at], of what
 * the arrows are on. Nothing, where there is nothing there.
 */
private fun BrowserState.menuOpened(at: Int?): BrowserState =
	withSearch {
		val on = at ?: highlighted

		on
			?.let(::listedAt)
			?.let { listed ->
				ActionMenu
					.of(actionsOf(listed, role, terminal.opensInFolder))
					?.let { copy(highlighted = on, menu = Search.Menu(listed, it)) }
			} ?: this
	}

/**
 * [action] done to [of], which the search's window lists, from its menu: the window put away, as it is for a match
 * gone to (but for how a query is written, which is shown in it).
 */
private fun BrowserState.acted(
	search: Search.Ready,
	of: Search.Listed,
	action: MatchAction,
): Step {
	val closed = copy(search = search.closed())

	val (matches, rank) =
		when (of) {
			is Search.Listed.Prisms -> return chosenOwn(search.copy(menu = null), of.own)
			is Search.Listed.Named -> return searchTyped(of.completed)
			is Search.Listed.Place ->
				return when (action) {
					MatchAction.CopyPath ->
						Step(
							closed,
							listOf(Effect.Copy(of.path.toString())).toPersistentList(),
						)
					else -> gone(search, of)
				}
			is Search.Listed.Match -> of
		}

	val path = matches.pathOf(rank)
	val name = matches.nameOf(rank)

	/** To the folder it is in, with it selected. */
	fun revealed(): Step =
		path.parent?.let { closed.went(it, Landing.On(RowId(name), choose = true)) }
			?: Step(closed)

	return when (action) {
		MatchAction.GoTo, MatchAction.Enter, MatchAction.Own, MatchAction.Use ->
			gone(
				search,
				of,
			)
		// A match of a search in a place is shown where it is in the place, which going to it does.
		MatchAction.Reveal ->
			if (matches.tree != null || !matches.isFolder(rank))
				gone(search, of)
			else
				revealed()
		MatchAction.OpenFile ->
			Step(
				closed,
				listOf(Effect.Open(listOf(path).toPersistentList())).toPersistentList(),
			)
		MatchAction.OpenWith ->
			Step(
				closed,
				listOf(
					Effect.Ask(Request.OpenWith(listOf(path).toPersistentList())),
				).toPersistentList(),
			)
		MatchAction.CopyPath ->
			Step(
				closed,
				listOf(Effect.Copy(path.toString())).toPersistentList(),
			)
		MatchAction.CopyName -> Step(closed, listOf(Effect.Copy(name)).toPersistentList())
		MatchAction.Terminal ->
			Step(
				closed,
				listOfNotNull(
					(if (matches.isFolder(rank)) path else path.parent)?.let(Effect::Terminal),
				).toPersistentList(),
			)
		MatchAction.Properties ->
			Step(
				closed,
				listOf(
					Effect.Ask(Request.Properties(listOf(path).toPersistentList())),
				).toPersistentList(),
			)
		// As the listing's own Delete does it: to the trash, and undone by an undo.
		MatchAction.Trash -> closed.making(Change.Trash(listOf(path).toPersistentList()))
	}
}

/**
 * One of prism's [own] chosen in the search's window: how a query is written, shown there in place of the field and
 * what it found; anything else done with the window put away, by whoever keeps this one's windows where it is another
 * window's to show.
 */
private fun BrowserState.chosenOwn(search: Search.Ready, own: Own): Step {
	val closed = copy(search = search.closed())

	return when (own) {
		Own.Help -> Step(copy(search = search.copy(help = true)))
		Own.Settings -> Step(closed, listOf(Effect.Ask(Request.Preferences)).toPersistentList())
		Own.Bindings -> Step(closed, listOf(Effect.Ask(Request.KeyBindings)).toPersistentList())
		Own.System -> step(closed, BrowserEvent.OpenedSystem)
	}
}

/**
 * The [at]th match the window lists gone to, the window put away: a folder, into it; a file, to the folder it is in,
 * chosen there, so that opening opens it once the user says so. Saving, it is only chosen: the name to save under is
 * what the name's field holds.
 */
private fun BrowserState.chosenMatch(at: Int): Step {
	val search = search as? Search.Ready ?: return Step(this)

	return search.listedAt(at)?.let { gone(search, it) } ?: Step(this)
}

/** [listed], which the search's window lists, gone to as Enter on it goes: what [chosenMatch] does, for it. */
private fun BrowserState.gone(search: Search.Ready, listed: Search.Listed): Step {
	val (matches, rank) =
		when (listed) {
			is Search.Listed.Prisms -> return chosenOwn(search.copy(menu = null), listed.own)
			// Its name goes in the field, which stays open for the rest of the query.
			is Search.Listed.Named -> return searchTyped(listed.completed)
			is Search.Listed.Place ->
				return copy(search = search.closed()).wentTo(listed.path, listed.folder)
			is Search.Listed.Match -> listed
		}

	val path = matches.pathOf(rank)
	val closed = copy(search = search.closed())

	// A match of a search in a place is gone to in the place: into a folder, or to the folder an entry sits in.
	matches.tree?.let { tree ->
		val sits = path.map { it.toString() }
		val row = tree.row(sits)?.id ?: return Step(closed)

		if (matches.isFolder(rank))
			return closed.wentWithin(sits)

		val gone = closed.wentWithin(sits.dropLast(1), Landing.On(row, choose = true))

		// Already in that folder, there is nowhere to go: the cursor is put on the entry where it is.
		return if (gone.state.at == closed.at)
			Step(closed.landed(Landing.On(row, choose = true)))
		else
			gone
	}

	return closed.wentTo(path, matches.isFolder(rank))
}

/** To what is at [path] on the disk: into it, where it is a [folder]; to the folder a file is in, the file chosen. */
private fun BrowserState.wentTo(path: Path, folder: Boolean): Step =
	if (folder)
		went(path)
	else
		path.parent?.let {
			went(it, Landing.On(RowId(path.fileName.toString()), choose = true))
		}
			?: Step(this)

/** Every match shown in the listing: at once where the search for what is typed is back, and once it is otherwise. */
private fun BrowserState.showingMatches(): Step {
	val search = search as? Search.Ready ?: return Step(this)

	if (!search.searchable)
		return Step(this)

	// What was found is shown only if it was found where the window is: in this place, or on the disk.
	search.matched?.takeIf { it.matches.tree === inPlace?.tree }?.let {
		return copy(search = search.closed()).showing(it, search)
	}

	// Refused for this text: nothing to show, and the window says why.
	if (search.found?.text == search.text)
		return Step(this)

	return Step(
		copy(search = search.copy(showing = true)),
		listOf(
			Effect.Search(
				search.text,
				queryOf(search.read, choosing, search.refines, search.aliases, search.here),
				Purpose.Show,
				inPlace?.tree,
			),
		).toPersistentList(),
	)
}

/**
 * [finding]'s results shown in the listing, in place of what is shown, which goes behind them in the history: the
 * results of [search], made within what it refines, and pinned where it was opened from pinned results. What is
 * behind them is as it was, pinned or not, with its own search.
 */
private fun BrowserState.showing(finding: Finding.Matched, search: Search.Ready): Step =
	shown(
		Location.Results(finding, inPlace, search.refines, search.pins, search.here),
		History((history.back + at).toPersistentList(), persistentListOf()),
		null,
	)

/**
 * What a search came back with. For the window, kept where it is for what is typed now (a search overtaken by typing
 * is dropped), and shown in the listing where that was asked for meanwhile. For the results shown, searched again,
 * shown in their place, where they are still shown.
 */
private fun BrowserState.searched(finding: Finding, purpose: Purpose): Step {
	val search = search as? Search.Ready ?: return Step(this)

	return when (purpose) {
		Purpose.Preview, Purpose.Show -> {
			if (finding.text != search.text)
				return Step(this)

			// The arrows stay on the match they were on, where the new matches still list that many.
			val found =
				search
					.copy(found = finding, menu = null)
					.let {
						it.copy(highlighted = it.highlighted?.takeIf { at -> at < it.listed })
					}.aimed()

			when {
				!search.showing -> Step(copy(search = found))
				finding is Finding.Matched ->
					copy(search = found.closed()).showing(finding, search)
				else -> Step(copy(search = found.copy(showing = false)))
			}
		}
		Purpose.Refresh -> {
			val shown = shownResults

			// What was chosen was a result of the old search, and is none of the new one's ([RowId.Found]): it is not
			// among the rows shown, and is let go with them. They are the results they were, found again: within what
			// they were, and pinned if they were.
			if (shown == null || finding !is Finding.Matched || finding.text != shown.finding.text)
				Step(this)
			else
				copy(at = shown.copy(finding = finding)).showingResults(finding)
		}
	}
}

// ---- how large it is drawn ----------------------------------------------------------------------------------------

/**
 * [steps] larger, or smaller where negative, as far as there are sizes. The list's sizes are the scale's, up to twice
 * the usual. The gallery's are the scale's that leave a tile smaller than the listing, then the whole listing, so a
 * size the window has grown too small for counts as the whole, and a step smaller from it is a step smaller than what
 * is shown.
 */
private fun BrowserState.zoomed(steps: Int): BrowserState =
	when (layout) {
		Layout.List ->
			copy(
				zooms =
					zooms.copy(
						list = Zoom.By((zooms.list.step + steps).coerceIn(0, Zoom.LIST_LARGEST.step)),
					),
			)
		Layout.Gallery -> {
			val sizes =
				Zoom.SCALE.indices
					.filter { Zoom.SCALE[it] < whole }
					.map { Zoom.By(it) } + Zoom.Whole
			val at = sizes.indexOf(zooms.gallery).takeIf { it >= 0 } ?: sizes.lastIndex

			copy(zooms = zooms.copy(gallery = sizes[(at + steps).coerceIn(0, sizes.lastIndex)]))
		}
	}

// ---- changing what is on disk -----------------------------------------------------------------------------------

/** [id]'s name made into a field to type over, the row chosen alone. */
private fun BrowserState.renaming(id: RowId): BrowserState {
	val row = rows[id] ?: return this

	return copy(
		naming = Renaming(id, row.name),
		chose = choosing.chose(setOf(id), rows),
		pointed = Cursor(id, id),
	)
}

/** The name typed given: refused here if it cannot be a name, left alone if it is the same, asked of the disk. */
private fun BrowserState.renamed(): Step {
	val naming = renaming ?: return Step(this)
	val row = rows[renaming.row] ?: return Step(copy(naming = null))
	val name = renaming.text.trim()
	val old = row.name
	val refusal = refusalOf(name)

	return when {
		name == old || name.isEmpty() -> Step(copy(naming = null))
		refusal != null -> notice(Notice.Failed("Couldn't rename “$old”", refusal))
		else ->
			copy(
				naming = null,
			).let { state ->
				row.path?.let { state.making(Change.Rename(it, it.resolveSibling(name))) }
					?: Step(state)
			}
	}
}

/**
 * The last change taken back, or, [again], the last taken back made again. One that would copy more than
 * [CONFIRMED_OVER] to another volume (a large move to one, undone) is asked about first, unless the user is [sure]: it
 * takes as long as the move did, and Ctrl+Z is easily pressed.
 */
private fun BrowserState.reverting(again: Boolean, sure: Boolean): Step {
	val kept = if (again) changes.redo else changes.undo
	val last = kept.lastOrNull() ?: return Step(this)
	val rest = kept.dropLast(1).toPersistentList()

	return if (!sure && ((last.by as? Change.Relocate)?.carried ?: 0) > CONFIRMED_OVER)
		Step(copy(notice = Notice.ConfirmRevert(last, again)))
	else if (again)
		copy(changes = changes.copy(redo = rest)).making(last.by, Doing.Redo(last.done))
	else
		copy(changes = changes.copy(undo = rest)).making(last.by, Doing.Undo(last.done))
}

/** How many bytes a move taken back may copy to another volume without being asked about first: 100 MB. */
const val CONFIRMED_OVER = 100L * 1024 * 1024

/** [change] asked of the disk, for [doing]: shown as under way until it is made, where it is one that may take long. */
private fun BrowserState.making(change: Change, doing: Doing = Doing.New): Step =
	Step(
		Task.carrying(change)?.let { copy(running = (running + Work(it)).toPersistentList()) }
			?: this,
		listOf(Effect.Make(change, doing)).toPersistentList(),
	)

/** This, with [change] no longer under way. */
private fun BrowserState.rested(change: Change): BrowserState =
	Task.carrying(change)?.let { task ->
		copy(running = running.filterNot { it.task == task }.toPersistentList())
	} ?: this

/**
 * What came of a change. Whatever it was, the folder is read again, since a change half done is a change. Done, what
 * undoes it is kept: a change asked for anew, or redone, can then be undone (and a change anew leaves nothing to redo);
 * a change undone can be redone. The cursor lands on what the change made: a renamed entry, chosen; a folder just
 * made, its name to type over (or chosen, made again by a redo); entries put back from the trash, chosen. What failed
 * is said, with why.
 */
private fun BrowserState.changed(
	change: Change,
	result: ChangeResult,
	doing: Doing,
): Step = rested(change).changedTo(change, result, doing)

private fun BrowserState.changedTo(
	change: Change,
	result: ChangeResult,
	doing: Doing,
): Step =
	when (result) {
		is ChangeResult.Done ->
			copy(
				changes = changes.after(change, result.undo, doing),
			).reread(landingAfter(change, doing, result.undo))
		is ChangeResult.Failed ->
			reread().let {
				Step(
					it.state.copy(notice = Notice.Failed(failingOf(change, doing), result.why)),
					it.effects,
				)
			}
		// What went before it ended is taken back by an undo, as all of it would have been. Stopped by the user, it
		// did not fail: they know why it ended.
		is ChangeResult.Partly -> {
			val went =
				result.undo?.let {
					copy(changes = changes.after(change, it, doing))
						.reread(landingAfter(change, doing, it))
				} ?: reread()

			Step(
				went.state.copy(
					notice =
						result.why?.let { Notice.Failed(failingOf(change, doing), it) }
							?: went.state.notice,
				),
				went.effects,
			)
		}
		// What had a trash went to it, and is put back by an undo; what had none is asked about, unless a move failed,
		// which is said instead: the rest was not tried, and Delete again asks of all of it.
		is ChangeResult.Trashed -> {
			val moved =
				if (result.undo.entries.isEmpty())
					this
				else
					copy(changes = changes.after(change, result.undo, doing))

			moved.reread().let {
				Step(
					it.state.copy(
						notice =
							when {
								result.failed != null -> Notice.Failed(failingOf(change, doing), result.failed)
								result.nowhere.isNotEmpty() ->
									Notice.ConfirmErase(
										Erasing.Files(result.nowhere.map { it.path }.toPersistentList()),
										result.nowhere
											.map { it.why }
											.distinct()
											.joinToString("; "),
									)
								else -> it.state.notice
							},
					),
					it.effects,
				)
			}
		}
	}

/** What [erasing] deletes, as what is said of it names it. */
fun erasedOf(erasing: Erasing): String =
	when (erasing) {
		is Erasing.Files -> countOf(erasing.paths)
		is Erasing.FromTrash -> countOf(erasing.entries.map { it.original })
		Erasing.Everything -> "everything in the trash"
	}

/**
 * [change] as it is kept once done, to say what an undo undoes: a paste without what it wrote, which is in the file
 * now, and which nothing makes again (what redoes a paste undone puts its file back from the trash).
 */
private fun Change.remembered(): Change =
	when (this) {
		is Change.Pasted -> copy(held = ClipContents.EMPTY)
		else -> this
	}

/** The changes after [change] is done for [doing]: what takes it back, [by], kept to undo, or, for an undo, to redo. */
private fun Changes.after(change: Change, by: Change, doing: Doing): Changes =
	when (doing) {
		Doing.New ->
			Changes(
				undo = undo.plusElement(Undoable(change.remembered(), by)).toPersistentList(),
				redo = persistentListOf(),
			)
		is Doing.Redo ->
			copy(
				undo = undo.plusElement(Undoable(doing.done, by)).toPersistentList(),
			)
		is Doing.Undo ->
			copy(
				redo = redo.plusElement(Undoable(doing.done, by)).toPersistentList(),
			)
	}

/**
 * Where the cursor goes once [change] is done, if it made something in the folder shown; [undo] is what undoes it,
 * which says what a copy or a move made, since the disk chose their names.
 */
private fun BrowserState.landingAfter(
	change: Change,
	doing: Doing,
	undo: Change,
): Landing? {
	fun here(path: Path) = path.parent == folder

	fun rowOf(path: Path) = RowId(path.fileName.toString())

	val made =
		when (undo) {
			is Change.Trash -> undo.paths.takeIf { change is Change.Copy || change is Change.Link }
			is Change.Relocate -> undo.moves.map { it.from }
			else -> null
		}

	return when (change) {
		is Change.Copy, is Change.Link, is Change.Move, is Change.Relocate ->
			made?.filter(::here)?.map(::rowOf)?.let(Landing::each)
		is Change.MakeFile ->
			change.path.takeIf(::here)?.let {
				if (doing == Doing.New)
					Landing.Renaming(rowOf(it))
				else
					Landing.On(rowOf(it), choose = true)
			}
		is Change.RemoveFile -> null
		is Change.Pasted ->
			change.path.takeIf(::here)?.let {
				Landing.On(rowOf(it), choose = true)
			}
		is Change.Rename ->
			change.to
				.takeIf(
					::here,
				)?.let { Landing.On(rowOf(it), choose = true) }
		is Change.MakeFolder ->
			change.path.takeIf(::here)?.let {
				if (doing == Doing.New)
					Landing.Renaming(rowOf(it))
				else
					Landing.On(rowOf(it), choose = true)
			}
		is Change.PutBack ->
			Landing.each(change.originals.filter(::here).map(::rowOf))
		is Change.Trash, is Change.RemoveFolder -> null
	}
}

/** What [change], made for [doing], did, as the notice of its failure says it. */
private fun failingOf(change: Change, doing: Doing): String =
	when (doing) {
		Doing.New ->
			when (change) {
				is Change.Rename -> "Couldn't rename “${change.from.fileName}”"
				is Change.Trash -> "Couldn't move ${countOf(change.paths)} to the trash"
				is Change.MakeFolder -> "Couldn't create the folder"
				is Change.PutBack -> "Couldn't restore ${countOf(change.originals)}"
				is Change.RemoveFolder -> "Couldn't remove “${change.path.fileName}”"
				is Change.MakeFile -> "Couldn't create the file"
				is Change.RemoveFile -> "Couldn't remove “${change.path.fileName}”"
				is Change.Pasted -> "Couldn't save “${change.path.fileName}”"
				is Change.Copy -> "Couldn't copy ${countOf(change.sources)}"
				is Change.Link -> "Couldn't link to ${countOf(change.sources)}"
				is Change.Move -> "Couldn't move ${countOf(change.sources)}"
				is Change.Relocate -> "Couldn't move ${countOf(change.moves.map { it.from })}"
			}
		is Doing.Undo -> "Couldn't undo ${doneBy(doing.done)}"
		is Doing.Redo -> "Couldn't redo ${doneBy(doing.done)}"
	}

/** What the user did, [change], in words: what the undo and redo menu items, and a failed undo or redo, name. */
fun doneBy(change: Change): String =
	when (change) {
		is Change.Rename -> "rename"
		is Change.Trash -> "move to trash"
		is Change.MakeFolder -> "new folder"
		is Change.PutBack -> "restore"
		is Change.RemoveFolder -> "folder removal"
		is Change.MakeFile -> "new file"
		is Change.RemoveFile -> "file removal"
		is Change.Pasted -> "paste as file"
		is Change.Copy -> "copy"
		is Change.Link -> "link"
		is Change.Move, is Change.Relocate -> "move"
	}

/** "“a.txt”" for one path, "3 items" for several: how a change's paths are named in what is said of it. */
fun countOf(paths: List<Path>): String =
	paths.singleOrNull()?.let { "“${it.fileName}”" } ?: "${paths.size} items"

/** Why [name] cannot be a name of an entry, if it cannot. */
fun refusalOf(name: String): String? =
	when {
		'/' in name -> "A name can't contain “/”."
		'\u0000' in name -> "A name can't contain a NUL character."
		name == "." || name == ".." -> "“$name” can't be used as a name."
		name.toByteArray().size > 255 -> "The name is too long."
		else -> null
	}

/** The rows [ids] put on the clipboard as files, to be moved where they are pasted where [cut]. */
private fun BrowserState.clipping(ids: List<RowId>, cut: Boolean): Step {
	val chosen = rows.inOrder(ids.toSet())

	// Entries of a place are copied as what brings them out of it, where its place says what does: never cut.
	if (chosen.any { it.path == null })
		return carrying(chosen)?.let { Step(this, listOf(Effect.Carry(it)).toPersistentList()) }
			?: Step(this)

	return chosen
		.mapNotNull { it.path }
		.takeIf { it.isNotEmpty() }
		?.let {
			Step(
				this,
				listOf(Effect.Clip(FileClip(it.toPersistentList(), cut))).toPersistentList(),
			)
		}
		?: Step(this)
}

/** The paths of [ids] that the listing shows, in the order they are shown. */
private fun BrowserState.pathsOf(ids: List<RowId>): List<Path> =
	rows.inOrder(ids.toSet()).mapNotNull { it.path }

/** [wanted], or, if the folder holds an entry of that name, the first of "[wanted] 2", "[wanted] 3", ... it does not. */
private fun BrowserState.freeName(wanted: String): String {
	val taken = (listing as? Listing.Shown)?.entries?.mapTo(HashSet()) { it.name }.orEmpty()

	return (
		sequenceOf(
			wanted,
		) + generateSequence(2) { it + 1 }.map { "$wanted $it" }
	).first {
		it !in
			taken
	}
}

// ---- what is chosen ---------------------------------------------------------------------------------------------

/**
 * [ids] chosen in place of what was: all of them where several can be, and otherwise the one (callers give one).
 * Opening, choosing a row puts the name field back to showing what is chosen; saving, the name to save under is
 * left as it is.
 */
internal fun Choosing.chose(ids: Set<RowId>, rows: Rows): Choosing {
	val one = ids.lastOrNull()

	return when (this) {
		is Choosing.OneFile -> Choosing.OneFile(one)
		is Choosing.Files -> Choosing.Files(ids.toPersistentSet())
		is Choosing.SaveAs -> copy(chosen = one)
		is Choosing.Folder -> Choosing.Folder(one)
		is Choosing.Exploring -> Choosing.Exploring(ids.toPersistentSet())
	}
}

/** [id] added to what is chosen, or taken away, where several can be; chosen alone otherwise. */
private fun Choosing.toggled(id: RowId, rows: Rows): Choosing =
	when (this) {
		is Choosing.Files ->
			Choosing.Files(
				(
					if (id in chosen)
						chosen - id
					else
						chosen + id
				).toPersistentSet(),
			)
		is Choosing.Exploring ->
			Choosing.Exploring(
				(
					if (id in chosen)
						chosen - id
					else
						chosen + id
				).toPersistentSet(),
			)
		else -> chose(setOf(id), rows)
	}

/** Nothing chosen; what was typed stays. */
internal fun Choosing.unchosen(): Choosing =
	when (this) {
		is Choosing.OneFile -> copy(chosen = null)
		is Choosing.Files -> copy(chosen = persistentSetOf())
		is Choosing.SaveAs -> copy(chosen = null)
		is Choosing.Folder -> copy(chosen = null)
		is Choosing.Exploring -> copy(chosen = persistentSetOf())
	}

/** [text] typed into the name field. */
private fun Choosing.named(text: String): Choosing =
	when (this) {
		is Choosing.OneFile -> copy(typed = text)
		is Choosing.Files -> copy(typed = text)
		is Choosing.SaveAs -> copy(name = text)
		is Choosing.Folder -> copy(typed = text)
		// Nothing is typed into a name field while exploring: there is none.
		is Choosing.Exploring -> this
	}

// ---- what is typed ------------------------------------------------------------------------------------------------

/** The names [text] gives: several in quotes (`"a.txt" "b.txt"`), as the name field writes them, or one as it is. */
fun namesIn(text: String): List<String> {
	val quoted =
		Regex("\"([^\"]*)\"")
			.findAll(text)
			.map { it.groupValues[1].trim() }
			.filter { it.isNotEmpty() }
			.toList()

	return quoted.ifEmpty { listOfNotNull(text.trim().takeIf { it.isNotEmpty() }) }
}

/**
 * [name] as a path: absolute as it is, from [home] after `~`, and in [folder] otherwise; null if it cannot be one, or
 * if it needs a folder and there is none.
 */
fun pathOf(name: String, folder: Path?, home: Path): Path? =
	try {
		when {
			name == "~" -> home
			name.startsWith("~/") -> home.resolve(name.drop(2))
			Path.of(name).isAbsolute -> Path.of(name)
			else -> folder?.resolve(name)
		}?.normalize()
	} catch (bad: InvalidPathException) {
		null
	}

// ---- when the folder's files were made ----------------------------------------------------------------------------

/** The file systems listed as [listing] says, shown so at once, and kept for every window. */
private fun BrowserState.listing(listing: DriveList): Step =
	if (listing == sidebar.listing)
		Step(this)
	else
		Step(
			copy(sidebar = sidebar.copy(listing = listing)),
			listOf(Effect.ListDrives(listing)).toPersistentList(),
		)

/** Quick access arranged as [quick], shown so at once, and kept for every window. */
private fun BrowserState.arranging(quick: QuickAccess): Step =
	if (quick == sidebar.quick)
		Step(this)
	else
		Step(
			copy(sidebar = sidebar.copy(quick = quick)),
			listOf(Effect.Arrange(quick)).toPersistentList(),
		)

/** The user asked whether to delete [rows] for good: entries of the trash, in the trash; files where they are elsewhere. */
private fun BrowserState.askingToErase(rows: List<RowId>): Step {
	val erasing =
		if (inTrash)
			trashedOf(rows)
				.takeIf {
					it.isNotEmpty()
				}?.let { Erasing.FromTrash(it.toPersistentList()) }
		else
			pathsOf(rows).takeIf { it.isNotEmpty() }?.let { Erasing.Files(it.toPersistentList()) }

	return erasing?.let { notice(Notice.ConfirmErase(it)) } ?: Step(this)
}

/** The entries of the trash [rows] are, of those shown. */
private fun BrowserState.trashedOf(rows: List<RowId>): List<Trashed> =
	rows.mapNotNull { (this.rows[it]?.item as? Item.InTrash)?.trashed }

/** This step, and then what [next] makes of the state it leaves: both steps' effects, in order. */
private fun Step.then(next: (BrowserState) -> Step): Step =
	next(state).let {
		Step(
			it.state,
			(effects + it.effects).toPersistentList(),
		)
	}

/**
 * The sidebar as it now is. A window showing a folder of a drive that is no longer mounted goes home: what it showed
 * is gone, and a folder that is not there is nowhere to be left. The window that asks about a volume closes with
 * the volume, unless what it asked is under way, which ends by saying how.
 */
private fun BrowserState.placed(sidebar: Sidebar): Step {
	val gone =
		this.sidebar.drives.map { it.path }.filter { was ->
			was.nameCount > 0 &&
				sidebar.drives.none { it.path == was }
		}
	val here = (at as? Location.Folder)?.path

	val next =
		copy(
			// Whether the file systems left out are listed is this window's own, whatever else the sidebar now is.
			sidebar = sidebar.copy(all = this.sidebar.all),
			driving = driving?.takeIf { it.running || sidebar.volumes.volume(it.volume) != null },
		)

	return if (here != null && gone.any(here::startsWith))
		next.went(home)
	else
		Step(next)
}

/**
 * How an act on a volume ended. Done, the window that asked how closes, and where it left the volume mounted is gone
 * to where that was asked. Refused, the window that asked says why and is answered again; with no such window, why
 * is a notice. A password prompt the user dismissed is nothing to tell them.
 */
private fun BrowserState.drove(answer: Answer.Drove): Step =
	waited(answer).let { (now, effects) ->
		now.ended(answer).let { it.copy(effects = (effects + it.effects).toPersistentList()) }
	}

/**
 * What an act's end is to the window that waits for a volume to leave. A volume prism is at work on does not leave
 * for the asking ([DriveOutcome.Busy]): the window opens, and the act is asked again, to wait for the work. The
 * work over or stopped, it left, which the window says; and the window closes where the wait was taken back
 * elsewhere, or the volume would not go.
 */
private fun BrowserState.waited(answer: Answer.Drove): Pair<BrowserState, List<Effect>> {
	val waiting = leaving?.takeIf { it.act == answer.act }

	return when (val outcome = answer.outcome) {
		is DriveOutcome.Busy ->
			(sidebar.volumes.volume(answer.act.volume) ?: waiting?.of)?.let {
				copy(leaving = Leaving(it, answer.act)) to
					listOf(Effect.Drive(answer.act, answer.open, Pressing.Wait))
			} ?: (this to emptyList())
		is DriveOutcome.Done ->
			when (waiting?.phase) {
				Leaving.Phase.Waiting -> copy(leaving = waiting.copy(phase = Leaving.Phase.Left))
				Leaving.Phase.Forcing -> copy(leaving = waiting.copy(phase = Leaving.Phase.Stopped))
				Leaving.Phase.Left, Leaving.Phase.Stopped, null -> this
			} to emptyList()
		DriveOutcome.Dismissed ->
			(
				if (waiting?.phase == Leaving.Phase.Waiting)
					copy(leaving = null)
				else
					this
			) to
				emptyList()
		is DriveOutcome.Refused ->
			(
				if (waiting != null)
					copy(leaving = null)
				else
					this
			) to
				emptyList()
	}
}

/** How an act on a volume ended, to everything but the window that waits for one to leave ([waited]). */
private fun BrowserState.ended(answer: Answer.Drove): Step {
	val asked = driving?.takeIf { it.volume == answer.act.volume && it.running }

	return when (val outcome = answer.outcome) {
		// Said by the window that waits, which is all there is to say.
		is DriveOutcome.Busy -> Step(this)
		is DriveOutcome.Done -> {
			val closed = if (asked != null) copy(driving = null) else this

			// Done, though what follows it was not: the window that asked is answered, and what was not is said.
			val told =
				outcome.but?.let {
					val done =
						when (answer.act) {
							is DriveAct.Format -> "formatted"
							is DriveAct.Rename -> "renamed"
							else -> "done"
						}

					closed.copy(notice = Notice.Failed("The drive is $done, but was not mounted", it))
				} ?: closed

			outcome.at?.takeIf { answer.open }?.let { told.went(it) } ?: Step(told)
		}
		DriveOutcome.Dismissed -> Step(copy(driving = asked?.copy(running = false) ?: driving))
		is DriveOutcome.Refused ->
			if (asked != null) {
				Step(copy(driving = asked.copy(running = false, failed = outcome.why)))
			} else {
				val volume = sidebar.volumes.volume(answer.act.volume)

				val verb =
					when (answer.act) {
						is DriveAct.Remove -> volume?.removal?.label?.lowercase() ?: "unmount"
						is DriveAct.TakeOwnership -> "take ownership of"
						else ->
							answer.act.offer.name
								.lowercase()
					}

				Step(
					copy(
						notice =
							Notice.Failed(
								"Couldn't $verb ${volume?.label ?: "the drive"}",
								outcome.why,
							),
					),
				)
			}
	}
}
