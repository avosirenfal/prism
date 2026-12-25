package prism.browser

import java.nio.file.Files
import java.nio.file.Path
import java.time.ZoneOffset
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.ui.Held
import prime.ui.Menu
import prime.ui.MenuEntry
import prism.desktop.Application
import prism.desktop.Applications
import prism.desktop.CommandLine
import prism.desktop.Desktop
import prism.desktop.FileTypes
import prism.desktop.JvmFacts
import prism.desktop.Launched
import prism.desktop.Launcher
import prism.desktop.MimeType
import prism.desktop.Place
import prism.desktop.Places
import prism.desktop.Read
import prism.desktop.TerminalChoice
import prism.desktop.freedesktop.FreedesktopTrash
import prism.preferences.AppKey
import prism.preferences.Builtin
import prism.preferences.Context
import prism.preferences.Fold
import prism.preferences.MemoryPreferences
import prism.preferences.PickerKind
import prism.preferences.Pin
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Role
import prism.preferences.ShownIn
import prism.preferences.Spot
import prism.preferences.preferences

/**
 * The browser as the explorer has it: nothing to give back, a file accepted opened with its application (or, where
 * none opens it, offered to one the user chooses), files copied, cut and pasted as a file manager's are, and made; and
 * pins, which are the user's preferences, reaching the sidebar of every window from any.
 */
class ExploreTest {
	@TempDir
	lateinit var root: Path

	@TempDir
	lateinit var bin: Path

	/** What the desktop was asked to start. */
	private val started = ArrayList<Pair<String, List<Path>>>()

	/** A desktop where `.txt` files open with an editor, and nothing opens anything else. */
	private val desktop =
		object : Desktop {
			val editor =
				Application(
					"editor.desktop",
					"Editor",
					setOf(MimeType.TEXT).toPersistentSet(),
					listOf("editor", "%F").toPersistentList(),
					false,
				)

			override val types =
				object : FileTypes {
					override fun of(path: Path) =
						if (path.toString().endsWith(".txt"))
							MimeType.TEXT
						else
							MimeType.BINARY

					override fun describe(type: MimeType) = null

					override fun lineage(type: MimeType) = listOf(type)
				}
			override val applications =
				object : Applications {
					override fun all() = listOf(editor)

					override fun forType(type: MimeType) =
						listOfNotNull(
							editor.takeIf {
								type ==
									MimeType.TEXT
							},
						)

					override fun defaultFor(type: MimeType) = forType(type).firstOrNull()

					override fun setDefault(type: MimeType, application: Application) = Unit
				}
			override val launcher =
				object : Launcher {
					override fun launch(
						application: Application,
						paths: List<Path>,
						terminal: TerminalChoice,
						newWindow: Boolean,
					): Launched {
						started += application.name to paths

						return Launched.Started(application.name)
					}

					override fun run(command: List<String>, folder: Path) =
						Launched.Started(command.first())

					override fun terminal(folder: Path, choice: TerminalChoice) =
						Launched.Started("terminal")
				}
			override val places =
				object : Places {
					override fun known(home: Path) = listOf(Place("Home", Place.Kind.Home, home))

					override fun drives(home: Path) =
						listOf(Place("Root", Place.Kind.Drive, Path.of("/")))
				}
			override val facts = JvmFacts(types)
		}

	private val preferences = MemoryPreferences()
	private val clipboard = MemoryFileClipboard()

	private fun services() =
		Services(
			JvmDisk(FreedesktopTrash(bin)),
			desktop = desktop,
			clipboard = clipboard,
			preferences = preferences,
		)

	private fun made(vararg files: String) =
		files.forEach {
			root.resolve(it).also { path -> path.parent.createDirectories() }.writeText(it)
		}

	private fun explorer(folder: Path = root): BrowserState =
		opened(
			Choosing.Exploring(),
			folder,
			root,
			sidebarOf(desktop.places, root),
		).settled(services())

	private fun after(state: BrowserState, vararg inputs: Input): BrowserState =
		inputs.fold(state) { at, input -> step(at, input).settled(services()) }

	private fun BrowserState.id(name: String) = rows.list.single { it.name == name }.id

	@Test
	fun aFileAcceptedIsOpenedWithItsApplicationAndOneNothingOpensIsOfferedToOne() {
		made("notes.txt", "data.bin", "docs/a.txt")

		val explorer = explorer()

		// Accepted as a double click accepts it: opened, the explorer staying where it is.
		val opening = step(explorer, BrowserEvent.Activated(explorer.id("notes.txt")))

		assertEquals(
			listOf(Effect.Open(listOf(root.resolve("notes.txt")).toPersistentList())),
			opening.effects,
		)
		opening.settled(services())
		assertEquals(listOf("Editor" to listOf(root.resolve("notes.txt"))), started)

		// Nothing opens the other: the application around the explorer is asked to offer a choice.
		val unopened = step(explorer, BrowserEvent.Activated(explorer.id("data.bin")))
		val answer = services().answer(unopened.effects.single() as Effect.Asking)

		assertEquals(
			listOf(
				Effect.Ask(Request.OpenWith(listOf(root.resolve("data.bin")).toPersistentList())),
			),
			step(unopened.state, answer).effects,
		)

		// Several chosen and accepted: the files opened, together; a folder alone, gone into.
		val both =
			after(
				explorer,
				BrowserEvent.Clicked(explorer.id("notes.txt"), Click.Only),
				BrowserEvent.Clicked(explorer.id("data.bin"), Click.Toggle),
			)

		assertEquals(
			listOf(
				Effect.Open(
					listOf(root.resolve("data.bin"), root.resolve("notes.txt")).toPersistentList(),
				),
			),
			step(both, BrowserEvent.Accepted).effects,
		)
		assertEquals(
			root.resolve("docs"),
			after(
				explorer,
				BrowserEvent.Clicked(explorer.id("docs"), Click.Only),
				BrowserEvent.Accepted,
			).folder,
		)
		// And Escape lets go of what is chosen, rather than ending anything.
		assertTrue(after(both, BrowserEvent.ClickedNowhere).choosing.rows.isEmpty())
	}

	@Test
	fun filesCopiedArePastedBesideThemselvesUnderAFreeNameAndTheCopyUndone() {
		made("report.txt")

		val copied =
			after(
				explorer(),
				BrowserEvent.CopiedFiles(listOf(explorer().id("report.txt")).toPersistentList()),
			)

		assertEquals(
			FileClip(listOf(root.resolve("report.txt")).toPersistentList(), cut = false),
			clipboard.read(),
		)

		val pasted = after(copied, BrowserEvent.Pasted())
		val twice = after(pasted, BrowserEvent.Pasted())

		assertEquals(
			listOf(
				"report (copy 2).txt",
				"report (copy).txt",
				"report.txt",
			),
			twice.rows.list.map {
				it.name
			},
		)
		// The copy made is the row chosen.
		assertEquals(listOf("report (copy 2).txt"), twice.chosenRows.map { it.name })

		val undone = after(twice, BrowserEvent.Undone)

		assertFalse(root.resolve("report (copy 2).txt").exists())
		// Named as what the user did: a copy is undone by a move to the trash, but it is still the copy undone.
		assertEquals(
			listOf("Undo copy", "Redo copy"),
			labels(contextMenuOf(undone, Target.Folder)).take(2),
		)
	}

	@Test
	fun everyFileAPasteMadeIsChosenAfterIt() {
		made("a/one.txt", "a/two.txt", "a/three.txt", "b/kept.txt")

		val inA = explorer(root.resolve("a"))

		after(
			inA,
			BrowserEvent.CopiedFiles(
				listOf(inA.id("one.txt"), inA.id("two.txt")).toPersistentList(),
			),
		)

		val pasted = after(explorer(root.resolve("b")), BrowserEvent.Pasted())

		assertEquals(setOf("one.txt", "two.txt"), pasted.chosenRows.map { it.name }.toSet())

		// And every file a cut brought.
		after(pasted, BrowserEvent.CutFiles(pasted.chosenRows.map { it.id }.toPersistentList()))

		val moved = after(explorer(), BrowserEvent.Pasted())

		assertEquals(setOf("one.txt", "two.txt"), moved.chosenRows.map { it.name }.toSet())
		assertFalse(root.resolve("b/one.txt").exists())
	}

	@Test
	fun filesCutAreMovedWherePastedAndPutBackByAnUndo() {
		made("a/one.txt", "b/two.txt")

		val inA = explorer(root.resolve("a"))
		val cut =
			after(inA, BrowserEvent.CutFiles(listOf(inA.id("one.txt")).toPersistentList()))

		assertEquals(
			FileClip(listOf(root.resolve("a/one.txt")).toPersistentList(), cut = true),
			clipboard.read(),
		)

		val moved = after(cut, BrowserEvent.Pasted(root.resolve("b")))

		assertTrue(root.resolve("b/one.txt").exists())
		assertFalse(root.resolve("a/one.txt").exists())
		assertTrue(moved.rows.isEmpty())

		val back = after(moved, BrowserEvent.Undone)

		assertEquals("a/one.txt", root.resolve("a/one.txt").readText())
		assertEquals(listOf("one.txt"), back.rows.list.map { it.name })

		// A folder never into itself.
		root.resolve("c/inner").createDirectories()

		val folder = explorer()

		val intoItself =
			after(
				after(folder, BrowserEvent.CutFiles(listOf(folder.id("c")).toPersistentList())),
				BrowserEvent.Pasted(root.resolve("c/inner")),
			)

		assertInstanceOf(Notice.Failed::class.java, intoItself.notice)
		assertTrue(root.resolve("c/inner").exists())
	}

	@Test
	fun aFileMadeIsNamedAsItIsTypedAndRemovedByAnUndoWhileEmpty() {
		val made = after(explorer(), BrowserEvent.MadeFile)

		assertTrue(Files.exists(root.resolve("New file")))
		assertEquals("New file", made.renaming?.text)

		after(made, BrowserEvent.RenameCancelled, BrowserEvent.Undone)
		assertFalse(Files.exists(root.resolve("New file")))
	}

	@Test
	fun aPlacePinnedIsTheUsersPreferenceAndEveryWindowsSidebarFollowsIt() {
		made("projects/x.txt")

		val projects = root.resolve("projects")
		val picker = Context.Picker(PickerKind.Open)
		val explorer = explorer()
		val pinning = step(explorer, BrowserEvent.Pinned(projects, Reach.Everywhere))
		val pinned = QuickAccess.DEFAULT.pinning(Spot.Folder(projects), Reach.Everywhere)

		assertEquals(listOf(Effect.Arrange(pinned)), pinning.effects)
		pinning.settled(services())
		assertEquals(pinned, preferences.preferences.value.quickAccess)

		// A window is given the sidebar the preference makes: prism's own places that are here, then the folder pinned.
		val placed =
			step(
				explorer,
				Answer.Placed(sidebarOf(desktop.places, root, preferences.preferences.value)),
			).state

		fun headed(sidebar: Sidebar, context: Context) =
			sidebar.groups(context, trash = context == Context.Explorer).map { group ->
				group.heading to group.items.map { it.label }
			}

		val quick = listOf("Recents", "System", "Home", "Trash", "projects")

		assertEquals(
			Sidebar.QUICK_ACCESS to quick,
			headed(placed.sidebar, Context.Explorer).first(),
		)
		assertInstanceOf(
			SidebarItem.Pinned::class.java,
			placed.sidebar
				.groups(Context.Explorer)
				.first()
				.items
				.last(),
		)
		// Pinned in the explorer, it is pinned for every window: in a picker, under the explorer's heading, without the
		// trash, whose entries no picker gives.
		assertEquals(
			"Explorer quick access" to quick - "Trash",
			headed(placed.sidebar, picker).first(),
		)

		// Taken off the explorer's windows, one of prism's own and a folder alike are the pickers' alone.
		val home =
			placed.sidebar.groups(Context.Explorer).first().items.single {
				it is SidebarItem.Own
			}

		assertEquals(
			listOf(Effect.Arrange(pinned.unpinning(Spot.Own(Builtin.Home), Context.Explorer))),
			step(placed, BrowserEvent.Unpinned(home)).effects,
		)

		val unpinned =
			step(
				placed,
				BrowserEvent.Unpinned(
					SidebarItem.Pinned(Place("projects", Place.Kind.Folder, projects)),
				),
			).state

		assertEquals(
			Sidebar.QUICK_ACCESS to listOf("Recents", "System", "Home", "Trash"),
			headed(unpinned.sidebar, Context.Explorer).first(),
		)
		assertEquals(
			listOf(
				"Picker quick access" to listOf("projects"),
				"Explorer quick access" to listOf("Recents", "System", "Home"),
			),
			headed(unpinned.sidebar, picker).take(2),
		)
		// Pinned again in the explorer, it is pinned as it was, for every window, where it was.
		assertEquals(
			listOf(Effect.Arrange(pinned)),
			step(unpinned, BrowserEvent.Pinned(projects, Reach.Everywhere)).effects,
		)

		// The file systems under quick access, where quick access says a window of this kind shows them.
		assertEquals(
			listOf(Sidebar.QUICK_ACCESS, Sidebar.FILESYSTEMS),
			placed.sidebar.groups(Context.Explorer).map { it.heading },
		)

		val without =
			placed.sidebar.copy(
				quick = pinned.showingFilesystems(Role.Explorer, false),
			)

		assertEquals(
			listOf(Sidebar.QUICK_ACCESS),
			without.groups(Context.Explorer).map {
				it.heading
			},
		)
		assertEquals(
			listOf("Explorer quick access", Sidebar.FILESYSTEMS),
			without.groups(picker).map { it.heading },
		)
		// Pinning what quick access shows changes nothing; pinning one of prism's own taken off pins it as it was.
		assertEquals(
			emptyList<Effect>(),
			step(placed, BrowserEvent.Pinned(root, Reach.Everywhere)).effects,
		)

		val hidden = step(placed, BrowserEvent.Unpinned(home)).state

		assertEquals(
			listOf(Effect.Arrange(pinned)),
			step(hidden, BrowserEvent.Pinned(root, Reach.Everywhere)).effects,
		)
	}

	@Test
	fun aPickersSidebarShowsWhatIsPinnedForItsKindAndItsProgramFirst_EachPlaceOnce_AndFoldsAway() {
		made("art/a.png", "exports/b.png", "downloads/c.txt")

		val gimp = AppKey.of("org.gimp.GIMP")!!
		val saves = Context.Picker(PickerKind.Save, gimp)
		val art = root.resolve("art")
		val exports = root.resolve("exports")
		val downloads = root.resolve("downloads")
		val quick =
			QuickAccess.DEFAULT
				.pinning(Spot.Folder(downloads), Reach.Pickers)
				.pinning(Spot.Folder(art), Reach.Program(gimp))
				.pinning(Spot.Folder(exports), Reach.Picker(PickerKind.Save))
				// Pinned for every picker too, it is shown once, where it is pinned most particularly.
				.pinning(Spot.Folder(exports), Reach.Pickers)
		val sidebar = sidebarOf(desktop.places, root, Preferences.DEFAULT.arranging(quick))

		fun headed(context: Context, program: String? = null) =
			sidebar.groups(context, trash = false, program = program).map { group ->
				group.heading to group.items.map { it.label }
			}

		assertEquals(
			listOf(
				"Save pickers" to listOf("exports"),
				"GIMP" to listOf("art"),
				"Picker quick access" to listOf("downloads"),
				"Explorer quick access" to listOf("Recents", "System", "Home"),
			),
			headed(saves, "GIMP").take(4),
		)
		// Another program's, or another kind's, shows none of what is pinned for GIMP's, or for saving.
		assertEquals(
			listOf(
				"Picker quick access" to listOf("downloads", "exports"),
				"Explorer quick access" to listOf("Recents", "System", "Home"),
			),
			headed(Context.Picker(PickerKind.Open, AppKey.of("org.inkscape.Inkscape"))).take(2),
		)

		// The home folder pinned as a folder, by hand, beside prism's own: one place, shown once.
		val twice = sidebar.copy(quick = quick.pinning(Spot.Folder(root), Reach.Everywhere))

		assertEquals(
			1,
			twice.groups(Context.Explorer).flatMap { it.items }.count { it.path == root },
		)
		// A program's heading is its id where nothing names it; the explorer shows none of it.
		assertEquals("org.gimp.GIMP" to listOf("art"), headed(saves)[1])
		assertEquals(
			listOf(Sidebar.QUICK_ACCESS to listOf("Recents", "System", "Home", "Trash")),
			sidebar.groups(Context.Explorer).take(1).map {
				it.heading to
					it.items.map { item -> item.label }
			},
		)
		// Only the first of quick access's groups opens the window that arranges it.
		assertEquals(
			listOf(true, false, false, false),
			sidebar.groups(saves).take(4).map {
				it.arranged
			},
		)

		// Folded away, a group's heading alone is shown, in every picker; the explorer's own group stays as it is.
		val state =
			opened(
				Choosing.SaveAs("a.png"),
				root,
				root,
				sidebar,
			).state.copy(asker = Asker(gimp, "GIMP"))

		val fold = Fold.Quick(Role.Picker, Reach.Everywhere)
		val folding = step(state, BrowserEvent.Folded(fold, true))
		val explorerGroup =
			folding.state.sidebar
				.groups(saves)
				.single { it.fold == fold }

		assertEquals(listOf(Effect.FoldSidebar(fold, true)), folding.effects)
		assertTrue(explorerGroup.folded)
		assertEquals(emptyList<SidebarItem>(), explorerGroup.shown)
		// The keys that open a row by where it is count what is shown, in order, the most particular first: the
		// explorer's folded away, the file systems come next.
		assertEquals(
			listOf("exports", "art", "downloads") +
				folding.state.sidebar.drives
					.map { it.label },
			folding.state.sidebarRows.map { it.label },
		)
		assertFalse(
			folding.state.sidebar
				.groups(Context.Explorer)
				.first()
				.folded,
		)
		folding.settled(services())
		assertEquals(setOf(fold), preferences.preferences.value.sidebarFolded)
		assertEquals(
			setOf(fold),
			sidebarOf(desktop.places, root, preferences.preferences.value).folded,
		)

		// Pinned from the picker, a folder is pinned for every picker, for the program, or for its kind, as it says.
		val pictures = root.resolve("art")

		assertEquals(
			quick.pinning(Spot.Folder(pictures), Reach.Pickers),
			(
				step(
					state,
					BrowserEvent.Pinned(pictures, Reach.Pickers),
				).effects.single() as Effect.Arrange
			).quick,
		)
	}

	@Test
	fun theSidebarIsClosedAndOpenedInEveryWindowOfTheKindItIsClosedIn() {
		val explorer = explorer()

		assertTrue(explorer.sidebar.open[Role.Explorer])

		val closing = step(explorer, BrowserEvent.ToggledSidebar)

		// Closed at once in this window, and kept so for the explorer's windows: the pickers' are as they were.
		assertFalse(closing.state.sidebar.open[Role.Explorer])
		assertTrue(closing.state.sidebar.open[Role.Picker])
		assertEquals(listOf(Effect.ShowSidebar(Role.Explorer, false)), closing.effects)
		closing.settled(services())
		assertEquals(
			ShownIn(explorer = false, picker = true),
			preferences.preferences.value.sidebarShown,
		)

		// Another window is given it as the preference has it; and opened again, it is everywhere again.
		val other =
			step(
				explorer,
				Answer.Placed(sidebarOf(desktop.places, root, preferences.preferences.value)),
			).state

		assertFalse(other.sidebar.open[Role.Explorer])

		val opening = step(other, BrowserEvent.ToggledSidebar)

		assertEquals(listOf(Effect.ShowSidebar(Role.Explorer, true)), opening.effects)
		opening.settled(services())
		assertEquals(ShownIn.EVERYWHERE, preferences.preferences.value.sidebarShown)
	}

	@Test
	fun anOlderVersionsPinsAreReadAsQuickAccess() {
		val known = Fixtures.known

		val older =
			Preferences(
				pinned =
					listOf(
						Fixtures.home.resolve("Documents"),
						Path.of("/srv/media"),
						Fixtures.home,
					),
			)

		val quick = quickAccessOf(older, known)

		// The pins in their order, for every window, prism's own among them; those of prism's own they left out,
		// unpinned, since the user had unpinned them; and the Recents page, the System page and the trash, which are
		// newer than they are, pinned where prism's own order puts them: the two pages before the first of prism's
		// own, the trash after the last.
		assertEquals(
			listOf(
				Pin(Spot.Own(Builtin.Recents)),
				Pin(Spot.Own(Builtin.System)),
				Pin(Spot.Own(Builtin.Documents)),
				Pin(Spot.Folder(Path.of("/srv/media"))),
				Pin(Spot.Own(Builtin.Home)),
				Pin(Spot.Own(Builtin.Trash)),
			),
			quick.pins,
		)
		assertEquals(
			setOf(
				Builtin.Desktop,
				Builtin.Downloads,
				Builtin.Pictures,
				Builtin.Music,
				Builtin.Videos,
			),
			quick.unpinned,
		)
		// Nothing written by an older version: prism's own, every one pinned for every window.
		assertEquals(QuickAccess.DEFAULT, quickAccessOf(Preferences(), known))
		// Once arranged, what the older version wrote is forgotten.
		assertEquals(null, older.arranging(quick).pinned)
	}

	@Test
	fun theExplorersMenusOfferWhatAFileManagersDo() {
		made("notes.txt", "docs/a.txt")

		val explorer = explorer()
		val file = explorer.rows.list.single { it.name == "notes.txt" }
		val folder = explorer.rows.list.single { it.name == "docs" }

		assertEquals(
			listOf(
				"Open",
				"Open with…",
				"—",
				"Cut",
				"Copy",
				"—",
				"Rename",
				"Copy path",
				"—",
				"Move to trash",
				"Delete permanently",
				"—",
				"Properties",
			),
			labels(contextMenuOf(explorer, Target.Rows(listOf(file).toPersistentList()))),
		)
		assertEquals(
			listOf(
				"Open",
				"Open in new window",
				"—",
				"Cut",
				"Copy",
				"Paste into folder",
				"—",
				"Rename",
				"Copy path",
				// Pinning is there with Shift held as the menu opens.
				"Open terminal here",
				"—",
				"Move to trash",
				"Delete permanently",
				"—",
				"Properties",
			),
			labels(contextMenuOf(explorer, Target.Rows(listOf(folder).toPersistentList()))),
		)
		assertTrue(
			"Pin to sidebar" in
				labels(
					contextMenuOf(
						explorer,
						Target.Rows(listOf(folder).toPersistentList()),
						held = setOf(Held.Shift),
					),
				),
		)
		assertTrue("New file" in labels(contextMenuOf(explorer, Target.Folder)))
		assertTrue("Paste" in labels(contextMenuOf(explorer, Target.Folder)))
		assertEquals(
			listOf("New window", "Open terminal here", "—", "Preferences…", "Close window"),
			labels(appMenuOf(explorer)),
		)

		// A terminal chosen whose command line has no place for a folder opens in none: its items are off, and its
		// key does nothing.
		val noFolder =
			explorer.copy(
				terminal =
					TerminalChoice.CommandLines.of(
						null,
						(CommandLine.of(listOf("foot", "{folder}", "{command}")) as Read.Right).value,
					)!!,
			)

		fun terminalItems(menu: Menu<BrowserEvent>) =
			menu.entries.filterIsInstance<MenuEntry.Item<BrowserEvent>>().filter {
				it.label ==
					"Open terminal here"
			}

		assertTrue(terminalItems(appMenuOf(explorer)).all { it.enabled })
		assertTrue(terminalItems(appMenuOf(noFolder)).none { it.enabled })
		assertTrue(
			terminalItems(
				contextMenuOf(noFolder, Target.Rows(listOf(folder).toPersistentList())),
			).none {
				it.enabled
			},
		)
		assertEquals(emptyList<Effect>(), step(noFolder, BrowserEvent.OpenedTerminal()).effects)
		assertEquals(
			listOf(Effect.Terminal(explorer.folder!!)),
			step(explorer, BrowserEvent.OpenedTerminal()).effects,
		)

		// Closing the window ends the explorer's session, as cancelling ends a picker's.
		assertEquals(
			listOf(Effect.Finish(Outcome.Cancelled)),
			step(explorer, BrowserEvent.Cancelled).effects,
		)
	}

	private fun labels(menu: Menu<BrowserEvent>) =
		menu.entries.map {
			when (it) {
				is MenuEntry.Item -> it.label
				is MenuEntry.Submenu -> it.label
				MenuEntry.Separator -> "—"
			}
		}
}
