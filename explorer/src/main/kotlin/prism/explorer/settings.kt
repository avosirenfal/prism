package prism.explorer

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import prime.appearance.Theme
import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.Finding
import prime.keys.Rebinding
import prime.keys.Took
import prime.ui.Edits
import prime.ui.Held
import prime.ui.ScrollSpeed
import prime.ui.Typography
import prime.values.Value
import prime.window.ScrollDirection
import prism.browser.Action
import prism.browser.Actions
import prism.browser.Bound
import prism.browser.Clash
import prism.browser.Keymap
import prism.browser.Sidebar
import prism.browser.browserBindings
import prism.desktop.TerminalChoice
import prism.preferences.ClipMarks
import prism.preferences.DateFormat
import prism.preferences.IndexUpkeep
import prism.preferences.JumpPause
import prism.preferences.Layout
import prism.preferences.ListingKind
import prism.preferences.Listings
import prism.preferences.LookKey
import prism.preferences.MenuKey
import prism.preferences.MenuOf
import prism.preferences.MenuSpec
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Role
import prism.preferences.Rows
import prism.preferences.Scales
import prism.preferences.TerminalChoiceSerializer
import prism.preferences.WhenSpec

/*
 * The preferences as their window edits them, as one immutable value: how windows look, the terminal, and every
 * binding, each as the user has made it, beside what they were when the window opened. Nothing is written until the
 * user saves; then only what they changed is written, over the preferences as they are by then, so what was changed
 * meanwhile elsewhere (quick access arranged from a window, a window zoomed) is kept unless it was changed here too.
 */

/** Which of the window's pages is shown. */
enum class Page(
	val label: String,
) {
	Display("Display"),
	Renderer("Renderer"),
	Indexing("Indexing"),
	Thumbnails("Thumbnails"),
	Layout("Layout"),
	Menus("Context menus"),
	Programs("Programs"),
	Input("Input"),
	Bindings("Key bindings"),
	Aliases("Aliases"),
	Actions("File actions"),
	Searches("Text searches"),
}

/** Whose keys the bindings page shows: an explorer's windows', a picker's, or the sidebar's places'. */
enum class KeyTab(
	val label: String,
) {
	Explorer("Explorer"),
	Picker("Pickers"),
	Sidebar("Sidebar items"),
}

/** Which of the Programs page's programs is shown: the terminal, or the editor. */
enum class ProgramTab(
	val label: String,
) {
	Terminal("Terminal"),
	Editor("Editor"),
}

/**
 * The preferences window's edits: [base], the preferences as they were when it opened, or were last applied; how
 * windows' listings look and what they leave out ([listings]); each part's font and size, and how large things are
 * drawn; how dates are written; the [terminal] as its fields are typed; the bindings being rebound; the [page] shown,
 * and on the listings' page, which listing ([looking]), and which layout of it its filters are for ([filteringIn]).
 */
data class Settings(
	val base: Preferences,
	val terminal: TerminalForm = TerminalForm.of(base.terminal),
	/** Which program the Programs page shows. */
	val programs: ProgramTab = ProgramTab.Terminal,
	/** An explorer's keys, and a picker's where pickers have none of their own. */
	val rebinding: Rebinding = Rebinding(browserBindings(base)),
	/** A picker's own keys; null where an explorer's are a picker's too. */
	val picking: Rebinding? =
		base.pickerBindings?.let { Rebinding(browserBindings(base, Role.Picker)) },
	/** Whose keys the bindings page shows. */
	val keys: KeyTab = KeyTab.Explorer,
	/** Quick access, as its keys are bound here: the pins', and the drives'. */
	val quick: QuickAccess = base.quickAccess ?: QuickAccess.DEFAULT,
	val listings: Listings = base.listings,
	/** Each part's font, and its size. */
	val typography: Typography = base.typography,
	val rows: Rows = base.rows,
	/** How large the listing of a new window is drawn, an explorer's and a picker's, and the sidebar's quick access. */
	val scales: Scales = base.scales,
	val dates: DateFormat = base.dates,
	/** Which palette every window is drawn in. */
	val theme: Theme = base.theme,
	/** How the rows of files copied or cut to the clipboard are marked. */
	val clipMarks: ClipMarks = base.clipMarks,
	/** Whether windows have a title bar. */
	val titlebar: Boolean = base.titlebar,
	/** Which way the wheel scrolls the windows. */
	val scrolling: ScrollDirection = base.scrolling,
	/** How far the wheel scrolls the windows' lists. */
	val scrollSpeed: ScrollSpeed = base.scrollSpeed,
	/** How long a pause in typing into a listing ends the letters that go to a row by its name. */
	val jumpPause: JumpPause = base.jumpPause,
	/** What the index does on its own to stay as the disk is, and whether what it hears is kept to be looked at. */
	val indexing: IndexUpkeep = base.indexing,
	val page: Page = Page.Display,
	val looking: LookKey = LookKey(Role.Explorer, ListingKind.Folder),
	val filteringIn: Layout = Layout.List,
	/** How the context menus are arranged, as the Context menus page has them. */
	val menus: MenuSpec = base.menu,
	/** The menu the Context menus page shows. */
	val menuing: MenuKey = MenuKey.Listing(ListingKind.Folder, MenuOf.File),
	/** The file it shows that menu for: any, where null. */
	val seenFor: Sample? = null,
	/** The keys it shows that menu with, as held as it opens. */
	val holding: PersistentSet<Held> = persistentSetOf(),
	/**
	 * The entries dragged on the Context menus page, by id: of two that changed places, the one dragged is the one said
	 * to have moved.
	 */
	val dragged: PersistentSet<String> = persistentSetOf(),
	/** The search aliases, as the Aliases page has them typed. */
	val aliasing: AliasEdits = AliasEdits.of(base.aliases),
	/** What the index leaves out, as the Indexing page has it. */
	val excluding: ExcludingEdits = ExcludingEdits.of(base.excluding),
	/** How thumbnails are made and kept, as the Thumbnails page has it. */
	val thumbnailing: ThumbnailEdits = ThumbnailEdits(base.thumbnailing),
	/** The user's actions and text searches, which are turned off, and the editor, as their two pages have them. */
	val acting: Acting = Acting.of(base),
	/** Which actions the File actions page shows. */
	val actionsShown: Narrowing = Narrowing(),
	/** Which text searches the Text searches page shows. */
	val searchesShown: Narrowing = Narrowing(),
	/** The window open over those pages, where one is: an action or a search being edited, or moved. */
	val modal: ActingModal? = null,
) {
	/** What stops these from being applied, where anything does: an alias changed here with something wrong with it. */
	val blocked: String?
		get() =
			AliasEdits.UNFIT.takeIf {
				aliasing != AliasEdits.of(base.aliases) &&
					!aliasing.fit
			}

	/** The actions and places there are, prism's own and those the preferences write, with what of them did not read. */
	val actions: Actions by lazy {
		Actions.read(
			listOf(Actions.SHIPPED, acting.file),
			menus.hidden.toSet(),
			acting.disabled,
			prism.desktop.SessionEnvironment::get,
		)
	}

	/** What each action is written to be offered for, by its id: prism's own, then the preferences'. */
	val specs: Map<String, WhenSpec> by lazy { specsOf(Actions.SHIPPED, acting.file) }

	/**
	 * The bindings the page shows and rebinds: an explorer's, or a picker's own; none, where it shows a picker's and
	 * they are an explorer's.
	 */
	val rebound: Rebinding?
		get() =
			when (keys) {
				KeyTab.Explorer -> rebinding
				KeyTab.Picker -> picking
				KeyTab.Sidebar -> null
			}

	/** These, with the bindings the page shows as [rebound]. */
	fun rebound(rebound: Rebinding): Settings =
		when (keys) {
			KeyTab.Explorer -> copy(rebinding = rebound)
			KeyTab.Picker -> copy(picking = rebound)
			KeyTab.Sidebar -> this
		}

	/**
	 * These, with the bindings the page shows as [rebound]; each key given an action there taken from the places of
	 * [sidebar] as particular as it, heard where it is (`Keymap.clashes`), as it is from the actions that had it, and
	 * said with them.
	 */
	fun rebound(rebound: Rebinding, sidebar: Sidebar): Settings {
		val was = this.rebound?.bindings ?: return rebound(rebound)
		val moved = rebound(rebound)
		val keymap = moved.keymap(sidebar)
		val pickers = keys == KeyTab.Picker

		val replaced =
			rebound.bindings.chords
				.flatMap { (action, chords) ->
					(chords - was.of(action).toSet()).map { action to it }
				}.flatMap { (action, chord) ->
					keymap
						.clashes(Bound.Acting(action, pickers), chord)
						.filterIsInstance<Clash.Replaces>()
						.filter { it.other !is Bound.Acting }
				}

		if (replaced.isEmpty())
			return moved

		val cleared =
			replaced.fold(
				keymap,
			) { cleared, clash -> cleared.unbinding(clash.other, clash.its) }

		val places = replaced.map { keymap.placeOf(it.other) }.distinct()

		val took =
			rebound.took?.let { it.copy(from = (it.from + places).toPersistentList()) }
				?: Took(replaced.first().its, places.toPersistentList())

		return moved.copy(quick = cleared.sidebar.quick).rebound(rebound.taking(took))
	}

	/** Every key bound here, of [sidebar]'s places too, with quick access as its keys are bound here. */
	fun keymap(sidebar: Sidebar): Keymap =
		Keymap(rebinding.bindings, picking?.bindings, sidebar.copy(quick = quick))

	/** These, with the keys [keymap] binds: an explorer's, the pickers' own, and the places'. */
	fun keyed(keymap: Keymap): Settings =
		copy(
			rebinding = rebinding.rebound(keymap.explorer),
			picking = picking?.let { own -> keymap.pickers?.let(own::rebound) ?: own },
			quick = keymap.sidebar.quick,
		)

	/**
	 * These, with pickers given keys of their [own], which start as an explorer's are here for everything a picker
	 * does; or, not their own, given an explorer's again.
	 */
	fun pickersOwn(own: Boolean): Settings =
		copy(
			picking =
				if (own)
					picking ?: Rebinding(
						Bindings(Action.PICKING.associateWith { rebinding.bindings.of(it) }),
					)
				else
					null,
		)

	/** What the window would write over its preferences, as these are. */
	val written: Preferences get() = over(base)

	/**
	 * These, the folder thumbnails are kept in changed to what is [written], which the preferences already hold: it is
	 * changed at once, by itself (thumbnailing.kt), so it is what the window edits from, and whatever else is changed
	 * here still waits to be applied.
	 */
	fun relocated(written: String?): Settings =
		copy(
			base = base.copy(thumbnailing = base.thumbnailing.copy(folder = written)),
			thumbnailing = thumbnailing.relocated(written),
		)

	/** Whether anything is changed from what the window opened on, or last applied. */
	val changed: Boolean get() = written != base

	/**
	 * These, applied: the preferences as they now are ([now]) what the window edits from, the page, and where on it,
	 * kept; and what the bindings page shows.
	 */
	fun applied(now: Preferences): Settings =
		Settings(
			now,
			page = page,
			looking = looking,
			filteringIn = filteringIn,
			menuing = menuing,
			seenFor = seenFor,
			holding = holding,
			dragged = dragged,
			keys = keys,
			actionsShown = actionsShown,
			searchesShown = searchesShown,
		).let {
			it.copy(
				rebinding = it.rebinding.finding(rebinding.finding),
				picking = it.picking?.finding(picking?.finding ?: Finding.ALL),
			)
		}

	/** [current], with what was changed here. */
	fun over(current: Preferences): Preferences {
		fun <T> kept(field: (Preferences) -> T, edited: T): T =
			if (edited != field(base))
				edited
			else
				field(current)

		val bindings = rebinding.bindings.takeIf { it != browserBindings(base) }?.differences()
		val pickersWere = base.pickerBindings?.let { browserBindings(base, Role.Picker) }

		return current
			.copy(
				terminal = kept(Preferences::terminal, terminal.choice()),
				listings = kept(Preferences::listings, listings),
				menu = kept(Preferences::menu, menus),
				typography = kept(Preferences::typography, typography),
				rows = kept(Preferences::rows, rows),
				dates = kept(Preferences::dates, dates),
				theme = kept(Preferences::theme, theme),
				clipMarks = kept(Preferences::clipMarks, clipMarks),
				titlebar = kept(Preferences::titlebar, titlebar),
				scrolling = kept(Preferences::scrolling, scrolling),
				scrollSpeed = kept(Preferences::scrollSpeed, scrollSpeed),
				jumpPause = kept(Preferences::jumpPause, jumpPause),
				indexing = kept(Preferences::indexing, indexing),
				// The other windows' sizes are each window's own, as Ctrl and the wheel leave them: never this window's.
				scales =
					current.scales.copy(
						explorer = kept({ it.scales.explorer }, scales.explorer),
						picker = kept({ it.scales.picker }, scales.picker),
						sidebar = kept({ it.scales.sidebar }, scales.sidebar),
					),
				bindings = bindings ?: current.bindings,
				// Never written with anything wrong in them: what is typed stays on the page until it is right.
				aliases =
					(
						aliasing.written?.let {
							kept(Preferences::aliases, it)
						} ?: current.aliases
					).toPersistentMap(),
				excluding = kept(Preferences::excluding, excluding.kept),
				thumbnailing = kept(Preferences::thumbnailing, thumbnailing.kept),
				actions = kept(Preferences::actions, acting.actions),
				textSearches = kept(Preferences::textSearches, acting.searches),
				disabled = kept(Preferences::disabled, acting.disabled),
				editor = kept(Preferences::editor, acting.editor.spec()),
				pickerBindings =
					if (picking?.bindings != pickersWere)
						picking?.bindings?.differences()
					else
						current.pickerBindings,
			).let { over ->
				// The keys of the places bound here, on quick access as it now is, whatever else changed in it meanwhile.
				val was = base.quickAccess ?: QuickAccess.DEFAULT

				if (quick != was)
					over.arranging(
						(current.quickAccess ?: QuickAccess.DEFAULT).keyedAs(quick, since = was),
					)
				else
					over
			}
	}
}

/**
 * [edits] with the window's settings changed [from] one [to] another: a step to undo where what the window would write
 * changed; none where only where the window is did (its page, the menu it shows).
 */
fun Edits<Settings>.changed(from: Settings, to: Settings): Edits<Settings> =
	if (to.written != from.written)
		edited(from)
	else
		this

/** What the Programs page has chosen for the terminal: the desktop's own terminal, one by its name, or command lines of the user's own. */
sealed interface TerminalPick {
	data object Automatic : TerminalPick

	data class Named(
		val name: String,
	) : TerminalPick

	data object Custom : TerminalPick
}

/**
 * The terminal as the Programs page has it: what is chosen ([pick]), and the custom command lines as typed, [open]
 * (opened in a folder) and [run] (opened in a folder running a command), which are kept while another is chosen, to
 * come back to. [kept] is a choice the file holds that could not be read, kept as it is while nothing is changed.
 */
data class TerminalForm(
	val pick: TerminalPick = TerminalPick.Automatic,
	val open: String = "",
	val run: String = "",
	val kept: TerminalChoice.Unreadable? = null,
) {
	/** The choice the page makes; custom lines that cannot be one, as a choice that cannot be read, which says why. */
	fun choice(): TerminalChoice =
		kept ?: when (pick) {
			TerminalPick.Automatic -> TerminalChoice.Found
			is TerminalPick.Named -> TerminalChoice.Named(pick.name)
			TerminalPick.Custom ->
				if (wordsOf(open).isEmpty() && wordsOf(run).isEmpty())
					wrongly("enter a command line for the custom terminal")
				else
					TerminalChoiceSerializer.choiceOf(json())
		}

	/** These, with [pick] chosen. */
	fun picked(pick: TerminalPick): TerminalForm = copy(pick = pick, kept = null)

	/** These, the custom command lines typed as [open] and [run]. */
	fun typed(open: String = this.open, run: String = this.run): TerminalForm =
		copy(pick = TerminalPick.Custom, open = open, run = run, kept = null)

	/** What the command lines' fields say, as the file writes it. */
	private fun json() =
		buildJsonObject {
			wordsOf(open)
				.takeIf {
					it.isNotEmpty()
				}?.let { put("open", JsonArray(it.map(::JsonPrimitive))) }
			wordsOf(run)
				.takeIf {
					it.isNotEmpty()
				}?.let { put("run", JsonArray(it.map(::JsonPrimitive))) }
		}

	private fun wrongly(why: String) =
		TerminalChoice.Unreadable(
			json().toString(),
			"the terminal setting is invalid: $why",
		)

	companion object {
		/** [choice] on the page. */
		fun of(choice: TerminalChoice): TerminalForm =
			when (choice) {
				TerminalChoice.Found -> TerminalForm()
				is TerminalChoice.Named -> TerminalForm(TerminalPick.Named(choice.name))
				is TerminalChoice.CommandLines ->
					TerminalForm(
						TerminalPick.Custom,
						open =
							choice.inFolder
								?.words
								?.let(::textOf)
								.orEmpty(),
						run =
							choice.running
								?.words
								?.let(::textOf)
								.orEmpty(),
					)
				is TerminalChoice.Unreadable -> TerminalForm(TerminalPick.Custom, kept = choice)
			}
	}
}

/**
 * The words [text] is made of, as a shell would split them, though nothing in it is run by a shell: split at spaces,
 * but not inside quotes, where a backslash keeps the quote it comes before.
 */
fun wordsOf(text: String): List<String> {
	data class Splitting(
		val words: PersistentList<String> = persistentListOf(),
		val word: String? = null,
		val quote: Char? = null,
		val escaped: Boolean = false,
	) {
		fun ended(): List<String> = words + listOfNotNull(word)
	}

	return text
		.fold(Splitting()) { at, char ->
			when {
				at.escaped -> at.copy(word = at.word.orEmpty() + char, escaped = false)
				at.quote != null && char == '\\' -> at.copy(escaped = true)
				at.quote != null && char == at.quote -> at.copy(quote = null)
				at.quote != null -> at.copy(word = at.word.orEmpty() + char)
				char == '"' || char == '\'' -> at.copy(word = at.word.orEmpty(), quote = char)
				char.isWhitespace() -> Splitting(at.ended().toPersistentList())
				else -> at.copy(word = at.word.orEmpty() + char)
			}
		}.ended()
}

/** [words] as they are typed: each with a space, a quote or a backslash in it quoted, so that [wordsOf] reads it back. */
fun textOf(words: List<String>): String =
	words.joinToString(" ") { word ->
		if (word.isEmpty() ||
			word.any { it.isWhitespace() || it == '"' || it == '\'' || it == '\\' }
		)
			"\"" + word.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
		else
			word
	}
