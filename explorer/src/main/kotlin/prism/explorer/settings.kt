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
import prime.keys.Hearing
import prime.keys.KeyLayer
import prime.keys.Layered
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
import prism.browser.EXPLORER_KEYS
import prism.browser.Keymap
import prism.browser.PICKER_KEYS
import prism.browser.Sidebar
import prism.browser.actionsOf
import prism.browser.explorerActions
import prism.browser.keyed
import prism.browser.keys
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
	Themes("Themes"),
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
	/** The layer whose keys the tab rebinds: none, for the sidebar's places, whose keys are their pins'. */
	val layer: KeyLayer?,
) {
	Explorer(EXPLORER_KEYS.label, EXPLORER_KEYS),
	Picker(PICKER_KEYS.label, PICKER_KEYS),
	Sidebar("Sidebar items", null),
}

/** Which of the Programs page's programs is shown: the terminal, or the editor. */
enum class ProgramTab(
	val label: String,
) {
	Terminal("Terminal"),
	Editor("Editor"),
}

/**
 * The preferences window's edits: [base], the preferences as they were when it opened, or were last applied, and
 * [edited], as the window has made them: everything a page sets as the preferences hold it (how listings look, each
 * part's font, the theme, the menus, the keys of quick access). What a page holds otherwise than the preferences do is
 * beside them, until it is written ([written]): the [terminal], the aliases, what the index leaves out, the thumbnails
 * and the user's actions as their fields are typed, and the bindings being rebound. The rest is where the window is:
 * the [page] shown, and on the listings' page, which listing ([looking]), and which layout of it its filters are for
 * ([filteringIn]).
 */
data class Settings(
	val base: Preferences,
	val edited: Preferences = base,
	val terminal: TerminalForm = TerminalForm.of(base.terminal),
	/** Which program the Programs page shows. */
	val programs: ProgramTab = ProgramTab.Terminal,
	/** The actions' keys, in their layers: an explorer's, and what is set for pickers. */
	val layers: Layered = base.keys,
	/** What the bindings page listens for, and which actions it shows: of whichever layer's keys it shows. */
	val hearing: Hearing = Hearing.Idle(),
	/** Whose keys the bindings page shows. */
	val keys: KeyTab = KeyTab.Explorer,
	val page: Page = Page.Display,
	val looking: LookKey = LookKey(Role.Explorer, ListingKind.Folder),
	val filteringIn: Layout = Layout.List,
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
	/** The themes the user made, as the Themes page has them, and the colour it is picking. */
	val theming: Theming = Theming(),
) {
	/** These, with the preferences as the window has them made what [change] makes of them. */
	fun edit(change: Preferences.() -> Preferences): Settings =
		copy(edited = edited.change())

	/** Quick access, as its keys are bound here: the pins', and the drives'. */
	val quick: QuickAccess get() = edited.quickAccess ?: QuickAccess.DEFAULT

	/** These, with quick access as [quick]; as the preferences had it, where that is what it is again. */
	private fun quick(quick: QuickAccess): Settings =
		edit {
			copy(
				quickAccess =
					if (quick == (base.quickAccess ?: QuickAccess.DEFAULT))
						base.quickAccess
					else
						quick,
			)
		}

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
			edited.menu.hidden
				.toSet(),
			acting.disabled,
			prism.desktop.SessionEnvironment::get,
		)
	}

	/** What each action is written to be offered for, by its id: prism's own, then the preferences'. */
	val specs: Map<String, WhenSpec> by lazy { specsOf(Actions.SHIPPED, acting.file) }

	/** What an explorer binds, as the window opened on it: the browser's actions, and the user's. */
	private val acts: Actions by lazy { Actions.of(base) }

	/** The keys of [layer] as the page rebinds them: what they come to, and what they inherit. */
	fun reboundIn(layer: KeyLayer): Rebinding =
		actionsOf(layer, acts).let {
			Rebinding(layers.bindings(it, layer), hearing, layers.inherited(it, layer))
		}

	/** An explorer's keys, as the page rebinds them. */
	val rebinding: Rebinding get() = reboundIn(EXPLORER_KEYS)

	/** The bindings the page shows and rebinds: a layer's; none, where it shows the sidebar's places' keys. */
	val rebound: Rebinding? get() = keys.layer?.let(::reboundIn)

	/** These, with the bindings the page shows as [rebound]: what differs in them from what their layer inherits, set in it. */
	fun rebound(rebound: Rebinding): Settings =
		keys.layer?.let {
			copy(layers = layers.bound(it, rebound.bindings), hearing = rebound.hearing)
		}
			?: this

	/** These, with the bindings page showing [tab]'s keys: narrowed as it was, and no chord awaited. */
	fun showing(tab: KeyTab): Settings =
		copy(keys = tab, hearing = Hearing.Idle(hearing.finding))

	/**
	 * These, with the bindings the page shows as [rebound]; each key given an action there taken from the places of
	 * [sidebar] as particular as it, heard where it is (`Keymap.clashes`), as it is from the actions that had it, and
	 * said with them.
	 */
	fun rebound(rebound: Rebinding, sidebar: Sidebar): Settings {
		val was = this.rebound?.bindings ?: return rebound(rebound)
		val moved = rebound(rebound)
		val keymap = moved.keymap(sidebar)

		val replaced =
			rebound.bindings.chords
				.flatMap { (action, chords) ->
					(chords - was.of(action).toSet()).map { action to it }
				}.flatMap { (action, chord) ->
					keymap
						.clashes(Bound.Acting(action, keys == KeyTab.Picker), chord)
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

		return moved.quick(cleared.sidebar.quick).rebound(rebound.taking(took))
	}

	/** Every key bound here, of [sidebar]'s places too, with quick access as its keys are bound here. */
	fun keymap(sidebar: Sidebar): Keymap =
		Keymap(layers, explorerActions(acts), sidebar.copy(quick = quick))

	/** These, with the keys [keymap] binds: the actions', and the places'. */
	fun keyed(keymap: Keymap): Settings =
		copy(layers = keymap.keys).quick(keymap.sidebar.quick)

	/**
	 * The preferences as the window has them: what its pages set, with what the rest would write. Keys bound as they
	 * were when the window opened are written as they were written then, so that a chord given and taken back is no
	 * change; and aliases are never written with anything wrong in them: what is typed stays on the page until it is
	 * right.
	 */
	private val drafted: Preferences
		get() =
			edited
				.copy(
					terminal = terminal.choice(),
					aliases = aliasing.written?.toPersistentMap() ?: base.aliases,
					excluding = excluding.kept,
					thumbnailing = thumbnailing.kept,
					actions = acting.actions,
					textSearches = acting.searches,
					disabled = acting.disabled,
					editor = acting.editor.spec(),
				).let {
					if (bound(layers) == bound(base.keys))
						it
					else
						it.keyed(layers)
				}

	/** What [keys] come to in each layer: what is written of them matters only as this differs. */
	private fun bound(keys: Layered): List<Bindings> =
		KeyTab.entries.mapNotNull(KeyTab::layer).map { keys.bindings(actionsOf(it, acts), it) }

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
	val changed: Boolean get() = written != base || theming.changed

	/**
	 * These, applied: the preferences as they now are ([now]) and the themes as the window made them what it edits
	 * from, the page, and where on it, kept; and what the bindings page shows.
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
			// The themes were written as the window has them, as the preferences were.
			theming = Theming(theming.made, shown = theming.shown),
		).copy(hearing = Hearing.Idle(hearing.finding))

	/** [current], with what was changed here, and no more (written.kt). */
	fun over(current: Preferences): Preferences = drafted.over(base, current)
}

/**
 * [edits] with the window's settings changed [from] one [to] another: a step to undo where what the window would write
 * or the themes it made changed; none where only where the window is did (its page, the menu it shows).
 */
fun Edits<Settings>.changed(from: Settings, to: Settings): Edits<Settings> =
	if (to.written != from.written || to.theming.made != from.theming.made)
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
