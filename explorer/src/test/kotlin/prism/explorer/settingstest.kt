package prism.explorer

import java.nio.file.Path
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.Finding
import prime.keys.Hearing
import prime.keys.Rebinding
import prime.keys.Slot
import prime.keys.Took
import prime.ui.ScrollSpeed
import prime.window.ScrollDirection
import prism.browser.Action
import prism.browser.Bound
import prism.browser.DEFAULT_BINDINGS
import prism.browser.Sidebar
import prism.desktop.Place
import prism.desktop.TerminalChoice
import prism.preferences.ActionsFile
import prism.preferences.Builtin
import prism.preferences.ColumnId
import prism.preferences.DateFormat
import prism.preferences.JumpPause
import prism.preferences.ListingKind
import prism.preferences.Look
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Role
import prism.preferences.Spot
import prism.preferences.WindowKind

/**
 * The preferences window's edits: a chord given where one is awaited, and taken from whatever had it; the places pinned
 * moved, unpinned and pinned; the terminal's words; and only what was changed saved, over what the preferences are by
 * then.
 */
class SettingsTest {
	/** The place of the first of [action]'s chords as they come. */
	private fun first(action: Bindable) = Slot.Bound(action, action.defaults.first())

	private fun chord(text: String) = Chord.parse(text) ?: error(text)

	private val home = Path.of("/home/avery")
	private val places =
		listOf(
			Place("Home", Place.Kind.Home, home),
			Place("Documents", Place.Kind.Documents, home.resolve("Documents")),
			Place("Downloads", Place.Kind.Downloads, home.resolve("Downloads")),
		)
	private val known = places.map { it.path }

	@Test
	fun reversedScrollingIsKeptAsAppliedOverWhatChangedElsewhere() {
		val base = Preferences.DEFAULT
		val elsewhere = base.copy(dates = DateFormat.Iso)
		val saved =
			Settings(base)
				.edit {
					copy(scrolling = ScrollDirection.Reversed)
				}.over(elsewhere)

		assertEquals(ScrollDirection.Reversed, saved.scrolling)
		assertEquals(DateFormat.Iso, saved.dates)
		// And left as it is where the window did not change it.
		assertEquals(ScrollDirection.Reversed, Settings(base).over(saved).scrolling)
	}

	@Test
	fun aFasterWheelIsKeptAsAppliedOverWhatChangedElsewhere() {
		val base = Preferences.DEFAULT
		val faster = ScrollSpeed.nearest(2f)
		val elsewhere = base.copy(dates = DateFormat.Iso)
		val saved = Settings(base).edit { copy(scrollSpeed = faster) }.over(elsewhere)

		assertEquals(faster, saved.scrollSpeed)
		assertEquals(DateFormat.Iso, saved.dates)
		// And left as it is where the window did not change it.
		assertEquals(faster, Settings(base).over(saved).scrollSpeed)
	}

	@Test
	fun aLongerPauseForTypingToANameIsKeptAsAppliedOverWhatChangedElsewhere() {
		val base = Preferences.DEFAULT
		val longer = JumpPause.nearest(3f)
		val elsewhere = base.copy(dates = DateFormat.Iso)
		val saved = Settings(base).edit { copy(jumpPause = longer) }.over(elsewhere)

		assertEquals(longer, saved.jumpPause)
		assertEquals(DateFormat.Iso, saved.dates)
		// And left as it is where the window did not change it.
		assertEquals(longer, Settings(base).over(saved).jumpPause)
	}

	@Test
	fun aChordPressedWhereOneIsAwaitedIsBoundThereAndTakenFromWhateverHadIt() {
		val start = Rebinding(DEFAULT_BINDINGS)

		// Nothing awaited, nothing pressed is taken.
		assertEquals(start, start.pressed(chord("F5")))

		// Showing hidden files given F5, which reading again had.
		val given = start.awaiting(first(Action.ToggleHidden)).pressed(chord("F5"))

		assertEquals(listOf(chord("F5")), given.bindings.of(Action.ToggleHidden))
		assertEquals(listOf(chord("Ctrl+R")), given.bindings.of(Action.Refresh))
		assertEquals(Took(chord("F5"), listOf(Action.Refresh).toPersistentList()), given.took)
		assertNull(given.awaited)

		// The place after the last adds a chord; a chord removed is gone.
		val added = given.awaiting(Slot.New(Action.ToggleHidden)).pressed(chord("Mouse Middle"))

		assertEquals(
			listOf(chord("F5"), chord("Mouse Middle")),
			added.bindings.of(Action.ToggleHidden),
		)
		assertNull(added.took)
		assertEquals(
			listOf(chord("Mouse Middle")),
			added
				.removed(Slot.Bound(Action.ToggleHidden, chord("F5")))
				.bindings
				.of(Action.ToggleHidden),
		)

		// A place is the chord in it: one that is there no longer is no place, and a chord pressed for it is not
		// bound anywhere, nor is anything removed.
		val gone = Slot.Bound(Action.ToggleHidden, chord("F8"))

		assertEquals(added.bindings, added.awaiting(gone).pressed(chord("F6")).bindings)
		assertNull(added.awaiting(gone).pressed(chord("F6")).awaited)
		assertEquals(added.bindings, added.removed(gone).bindings)

		// A move is bound to its key alone, and takes the key, whatever is held with it, from what had it.
		val moved = start.awaiting(first(Action.MoveDown)).pressed(chord("Shift+J"))

		assertEquals(listOf(chord("J")), moved.bindings.of(Action.MoveDown))

		// Escape stops waiting, and changes nothing.
		assertEquals(start, start.awaiting(first(Action.Rename)).cancelled())
	}

	@Test
	fun thePageListensForAChordToBindOrAShortcutToFindAndNeverBoth() {
		val start = Rebinding(DEFAULT_BINDINGS)

		assertFalse(start.listening)

		// The window that finds a shortcut, opened: every action shown, until a chord is pressed, which is found.
		val seeking = start.finding(Finding.Changed).seeking()

		assertTrue(seeking.listening)
		assertEquals(Finding.ALL, seeking.finding)
		assertEquals(Finding.Shortcut(chord("F5")), seeking.pressed(chord("F5")).finding)
		assertEquals(start.bindings, seeking.pressed(chord("F5")).bindings)

		// Closed, what it found is still what is shown; every action, where it found nothing.
		assertEquals(
			Hearing.Idle(Finding.Shortcut(chord("F5"))),
			seeking.pressed(chord("F5")).cancelled().hearing,
		)
		assertEquals(Hearing.Idle(), seeking.cancelled().hearing)

		// A chord awaited is what is listened for instead: the next pressed is bound, and found by nothing.
		val awaiting = seeking.pressed(chord("F5")).awaiting(first(Action.Rename))

		assertEquals(
			Hearing.Awaiting(first(Action.Rename), Finding.Shortcut(chord("F5"))),
			awaiting.hearing,
		)
		assertEquals(
			Hearing.Idle(Finding.Shortcut(chord("F5"))),
			awaiting.pressed(chord("F8")).hearing,
		)
		assertEquals(
			listOf(chord("F8")),
			awaiting.pressed(chord("F8")).bindings.of(Action.Rename),
		)

		// Finding otherwise stops whatever was listened for.
		assertEquals(Hearing.Idle(Finding.Changed), awaiting.finding(Finding.Changed).hearing)
		assertEquals(Hearing.Idle(Finding.Changed), seeking.finding(Finding.Changed).hearing)
	}

	@Test
	fun anActionResetHasItsDefaultsBackTakenFromWhateverHasThemMeanwhile() {
		val swapped =
			Rebinding(
				DEFAULT_BINDINGS,
			).awaiting(first(Action.ToggleHidden)).pressed(chord("F5"))

		val reset = swapped.reset(Action.Refresh)

		assertEquals(Action.Refresh.defaults, reset.bindings.of(Action.Refresh))
		assertEquals(emptyList<Chord>(), reset.bindings.of(Action.ToggleHidden))
		assertEquals(DEFAULT_BINDINGS, reset.reset(Action.ToggleHidden).bindings)
		assertEquals(DEFAULT_BINDINGS, swapped.resetAll().bindings)
	}

	@Test
	fun onlyWhatWasChangedHereIsSavedOverThePreferencesAsTheyAreBySaving() {
		val base = Preferences(terminal = TerminalChoice.Named("foot"))
		val opened = Settings(base)

		assertFalse(opened.changed)

		// Meanwhile, quick access arranged from a window, and a window zoomed; and the bindings changed here.
		val elsewhere =
			base
				.arranging(
					QuickAccess.DEFAULT.pinning(
						prism.preferences.Spot.Folder(home.resolve("Projects")),
						prism.preferences.Reach.Everywhere,
					),
				).copy(scales = base.scales.with(WindowKind.Properties, 1.5f))

		val rebound =
			opened.copy(
				rebinding = opened.rebinding.awaiting(first(Action.Refresh)).pressed(chord("F7")),
			)

		assertTrue(rebound.changed)
		assertEquals(
			elsewhere.copy(
				bindings =
					mapOf("Refresh" to listOf("F7", "Ctrl+R"))
						.mapValues {
							it.value.toPersistentList()
						}.toPersistentMap(),
			),
			rebound.over(elsewhere),
		)

		// A new window's look, and the sidebar's size, changed here: those are written, and the window zoomed kept.
		val looked =
			opened.edit {
				copy(
					listings =
						listings.looking(
							Role.Explorer,
							ListingKind.Folder,
							Look().let {
								it.with(
									it.columns(ListingKind.Folder).showing(ColumnId.Size, false),
								)
							},
						),
					scales = scales.copy(sidebar = 1.25f),
					dates = DateFormat.Iso,
				)
			}

		val saved = looked.over(elsewhere)

		assertFalse(
			saved.listings
				.look(
					Role.Explorer,
					ListingKind.Folder,
				).columns(ListingKind.Folder)
				.isShown(ColumnId.Size),
		)
		assertEquals(1.25f, saved.scales.sidebar)
		assertEquals(1.5f, saved.scales.of(WindowKind.Properties))
		assertEquals(DateFormat.Iso, saved.dates)
		assertEquals(elsewhere.quickAccess, saved.quickAccess)

		// Applied, the window edits from what is applied: nothing changed, the page where it was.
		val applied = looked.copy(page = Page.Layout).applied(saved)

		assertFalse(applied.changed)
		assertEquals(Page.Layout, applied.page)
		assertEquals(saved, applied.base)

		// Automatic chosen, it is the desktop's own.
		assertEquals(
			TerminalChoice.Found,
			opened
				.copy(
					terminal = opened.terminal.picked(TerminalPick.Automatic),
				).over(base)
				.terminal,
		)
	}

	@Test
	fun theTerminalChosenIsTheChoiceSaved_AndCustomLinesThatCannotBeOneAreSaidSo() {
		assertEquals(TerminalChoice.Found, TerminalForm().choice())
		assertEquals(
			TerminalChoice.Named("ghostty"),
			TerminalForm(TerminalPick.Named("ghostty")).choice(),
		)

		val lines =
			TerminalForm()
				.typed(
					open = "ghostty --working-directory={folder}",
					run = "ghostty --working-directory={folder} -e {command}",
				).choice()

		assertTrue(
			lines is TerminalChoice.CommandLines && lines.opensInFolder && lines.runsCommands,
		)
		assertEquals(lines, TerminalForm.of(lines).choice())

		// Lines typed are kept while another terminal is chosen, to come back to.
		val typed = TerminalForm().typed(open = "ghostty --working-directory={folder}")

		assertEquals(
			typed.choice(),
			typed.picked(TerminalPick.Named("foot")).picked(TerminalPick.Custom).choice(),
		)

		// Custom with nothing written, or a line that cannot be filled in rightly: said to be wrong, and why.
		val empty = TerminalForm().picked(TerminalPick.Custom).choice()
		val noFolder = TerminalForm().typed(open = "ghostty --font-size=14").choice()

		assertTrue(empty is TerminalChoice.Unreadable && "enter a command line" in empty.why)
		assertTrue(noFolder is TerminalChoice.Unreadable && "{folder}" in noFolder.why)
		// A choice the file holds that cannot be read is kept while nothing is changed.
		assertEquals(noFolder, TerminalForm.of(noFolder).choice())
	}

	@Test
	fun aCommandsWordsAreSplitAsAShellWouldAndWrittenBackSoTheyReadTheSame() {
		assertEquals(
			listOf("foot", "--working-directory", "{folder}"),
			wordsOf("foot  --working-directory {folder}"),
		)
		assertEquals(
			listOf("kitty", "--title", "a shell", ""),
			wordsOf("""kitty --title "a shell" ''"""),
		)
		assertEquals(listOf("say", "it's \"so\""), wordsOf("""say "it's \"so\"""""))
		assertEquals(emptyList<String>(), wordsOf("   "))

		for (words in listOf(listOf("a b", "c"), listOf("it's", "\\", "\"q\""), listOf("")))
			assertEquals(words, wordsOf(textOf(words)), "$words")
	}

	@Test
	fun anActionWrittenWrongIsSaidWithWhyAndTheRestAreListed() {
		val written =
			ActionsFile.parse(
				"""{"actions": [
					{"id": "mine", "label": "Mine", "run": ["true"], "key": "F8"},
					{"id": "wrong", "label": "Wrong", "run": ["cp", "{nowhere}"]}
				]}""",
			)

		val settings = Settings(Preferences(actions = written.actions))

		assertEquals("Mine", settings.actions["mine"]?.label)
		assertEquals(listOf("wrong"), settings.actions.broken.map { it.id })
		assertTrue(
			"Unknown placeholder “{nowhere}”" in
				settings.actions.broken
					.single()
					.why,
		)
		// What reads is bound like any of prism's own, by the chord it names until another is given it.
		assertTrue(
			settings.rebinding.bindings.actions
				.any { it.key == "action:mine" },
		)
	}

	@Test
	fun aKeyGivenAnActionIsTakenFromThePlacesAsParticular_AndTheirKeysAreWrittenOnQuickAccessAsItIs() {
		val home = Spot.Own(Builtin.Home)
		val downloads = Spot.Folder(Path.of("/home/avery/Downloads"))

		val quick =
			QuickAccess.DEFAULT
				.pinning(downloads, Reach.Pickers)
				.let { it.keying(it.pins.indexOfFirst { pin -> pin.spot == home }, listOf("F7")) }
				.let {
					it.keying(
						it.pins.indexOfFirst { pin ->
							pin.spot == downloads
						},
						listOf("F8"),
					)
				}

		val base = Preferences.DEFAULT.arranging(quick)
		val sidebar = Sidebar(quick, persistentMapOf(), persistentListOf())
		val opened = Settings(base)

		// F7 given to Refresh, an explorer's action heard in every window: taken from the home folder's pin, for every
		// window too, and said; F8 on the pickers' pin is more particular, and keeps its key.
		val given =
			opened.rebound(
				opened.rebinding.awaiting(first(Action.Refresh)).pressed(chord("F7")),
				sidebar,
			)

		assertEquals(
			chord("F7"),
			given.rebinding.bindings
				.of(Action.Refresh)
				.first(),
		)
		assertEquals(
			emptyList<String>(),
			given.quick.pins
				.single { it.spot == home }
				.keys,
		)
		assertEquals(
			listOf("Home"),
			given.rebinding.took
				?.from
				?.map { it.label },
		)

		val outweighed =
			opened.rebound(
				opened.rebinding.awaiting(first(Action.Refresh)).pressed(chord("F8")),
				sidebar,
			)

		assertEquals(
			listOf("F8"),
			outweighed.quick.pins
				.single { it.spot == downloads }
				.keys,
		)
		assertNull(outweighed.rebinding.took)
		// And where the pin outweighs it, the page says so.
		assertEquals(
			"Overridden in pickers by “Downloads”",
			overriddenOf(outweighed.keymap(sidebar), Bound.Acting(Action.Refresh), chord("F8")) {
				it.id
			},
		)

		// Bound in the window that binds a key, and applied over preferences in which a folder was pinned meanwhile:
		// the keys bound here, on quick access as it is.
		val keyed =
			opened.keyed(
				opened.keymap(sidebar).binding(Bound.Pinned(downloads, Reach.Pickers), chord("F9")),
			)

		val meanwhile =
			base.arranging(
				quick.pinning(Spot.Folder(Path.of("/srv")), Reach.Everywhere),
			)

		val written = keyed.over(meanwhile).quickAccess!!

		assertEquals(listOf("F8", "F9"), written.pins.single { it.spot == downloads }.keys)
		assertEquals(1, written.pins.count { it.spot == Spot.Folder(Path.of("/srv")) })
		// F9 was the sidebar's to toggle, every window's, less particular: it keeps it, outweighed in pickers.
		assertEquals(
			Action.ToggleSidebar.defaults,
			keyed.rebinding.bindings.of(Action.ToggleSidebar),
		)
	}
}
