package prism.preferences

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.stored.Loaded
import prime.stored.orElse
import prime.ui.FontChoice
import prime.ui.Moved
import prime.ui.ScrollSpeed
import prime.ui.TextPart
import prime.ui.Typography
import prime.window.ScrollDirection
import prism.desktop.TerminalChoice

/**
 * The preferences: every default where nothing is set; written whole and read back as they were; a file written wrong
 * by hand left as it is until a change, then kept beside the new one. How any value kept in a file is read, changed
 * and written is prism.shared's to test (StoredTest); here is what is the preferences' own.
 */
class PreferencesTest {
	private val gimp = AppKey.of("org.gimp.GIMP")!!

	@TempDir
	lateinit var folder: Path

	private val file get() = folder.resolve("prism/preferences.json")

	@Test
	fun nothingSetIsEveryDefault_WrittenAsTheFileIsFirstOpened_EverySettingInIt() {
		PreferenceFile.open(file).let {
			assertEquals(Preferences.DEFAULT, it.preferences.value)
			assertNull(it.problem)
		}
		assertEquals(Loaded.Read(Preferences.DEFAULT), PreferenceFile.read(file))

		// Every setting is there to be seen, the defaults too: Linux's new windows among them.
		val written = file.readText()

		assertTrue("\"linux\": {" in written, written)
		assertTrue("\"newInstance\": true" in written, written)
		assertTrue("\"newInstanceByType\": {}" in written, written)
		assertFalse(PreferenceFormat.lacksAny(written.toByteArray()))
	}

	@Test
	fun aFileThatLeavesOutASettingIsWrittenWithItAsItIsOpened_AndWhatItSaysIsKept() {
		Files.createDirectories(file.parent)
		// As a version before Linux's settings wrote it, or as a person might write one by hand.
		file.writeText("{ \"terminal\": \"kitty\", \"linux\": { \"newInstance\": false } }")

		assertTrue(PreferenceFormat.lacksAny(file.readText().toByteArray()))

		PreferenceFile.open(file)

		val written = file.readText()

		assertFalse(PreferenceFormat.lacksAny(written.toByteArray()))
		assertTrue("\"newInstanceByType\": {}" in written, written)
		PreferenceFile.read(file).orElse(Preferences.DEFAULT).let {
			assertEquals(TerminalChoice.Named("kitty"), it.terminal)
			assertFalse(it.linux.newInstance)
		}

		// One that cannot be read is left as it is, to be set aside when something is changed.
		file.writeText("{ unclosed")
		PreferenceFile.open(file)
		assertEquals("{ unclosed", file.readText())
	}

	@Test
	fun aTypeOpensInANewWindowAsItSays_OrAsTheTypeItIsAKindOf_OrAsEveryType() {
		val kotlin = listOf("text/x-kotlin", "text/plain")
		val linux = LinuxPreferences()

		assertTrue(linux.newInstanceFor(kotlin))

		// Said of plain text, it is said of Kotlin too, which is a kind of it.
		val plain = linux.newInstanceOf(listOf("text/plain"), false)

		assertEquals(mapOf("text/plain" to false), plain.newInstanceByType)
		assertFalse(plain.newInstanceFor(kotlin))

		// Kotlin said otherwise is said of it alone; said as plain text has it again, it is said no more.
		val own = plain.newInstanceOf(kotlin, true)

		assertEquals(
			mapOf("text/plain" to false, "text/x-kotlin" to true),
			own.newInstanceByType,
		)
		assertTrue(own.newInstanceFor(kotlin))
		assertEquals(plain, own.newInstanceOf(kotlin, false))
		// And plain text as every type has it is said no more.
		assertEquals(linux, plain.newInstanceOf(listOf("text/plain"), true))
	}

	@Test
	fun theWheelScrollsAsTheSystemIsSetUnlessReversed_AndIsWrittenByName() {
		assertEquals(ScrollDirection.AsTheSystem, Preferences.DEFAULT.scrolling)

		val reversed = Preferences.DEFAULT.copy(scrolling = ScrollDirection.Reversed)
		val written = PreferenceFormat.written(reversed).toString(Charsets.UTF_8)

		assertTrue("\"scrolling\": \"Reversed\"" in written, written)
		assertEquals(Loaded.Read(reversed), PreferenceFormat.read(written.toByteArray()))
	}

	@Test
	fun aWheelSpedUpIsWrittenAsTimes_AndReadAsTheNearestSpeed() {
		assertEquals(1f, Preferences.DEFAULT.scrollSpeed.times)

		val faster = Preferences.DEFAULT.copy(scrollSpeed = ScrollSpeed.nearest(1.5f))
		val written = PreferenceFormat.written(faster).toString(Charsets.UTF_8)

		assertTrue("\"scrollSpeed\": 1.5" in written, written)
		assertEquals(Loaded.Read(faster), PreferenceFormat.read(written.toByteArray()))

		// Written by hand past the fastest, or between two speeds: read as the nearest there is.
		fun read(times: String) =
			(
				PreferenceFormat.read(
					"{ \"scrollSpeed\": $times }".toByteArray(),
				) as Loaded.Read
			).value.scrollSpeed

		assertEquals(ScrollSpeed.ALL.last(), read("40"))
		assertEquals(ScrollSpeed.ALL.first(), read("0"))
		assertEquals(1.25f, read("1.3").times)
	}

	@Test
	fun theJumpPauseIsASecondAndAHalf_WrittenAsSecondsAndReadAsTheNearest() {
		assertEquals(1500L, Preferences.DEFAULT.jumpPause.millis)

		val longer = Preferences.DEFAULT.copy(jumpPause = JumpPause.nearest(2.5f))
		val written = PreferenceFormat.written(longer).toString(Charsets.UTF_8)

		assertTrue("\"jumpPause\": 2.5" in written, written)
		assertEquals(Loaded.Read(longer), PreferenceFormat.read(written.toByteArray()))

		// Written by hand past the longest, or between two pauses: read as the nearest there is.
		fun read(seconds: String) =
			(PreferenceFormat.read("{ \"jumpPause\": $seconds }".toByteArray()) as Loaded.Read)
				.value
				.jumpPause

		assertEquals(JumpPause.ALL.last(), read("40"))
		assertEquals(JumpPause.ALL.first(), read("0"))
		assertEquals(1250L, read("1.3").millis)
	}

	@Test
	fun preferencesWrittenAreReadBackAndTheFileShowsEverySetting() {
		val set =
			Preferences.DEFAULT
				.arranging(
					QuickAccess.DEFAULT
						.pinning(Spot.Folder(Path.of("/home/avery/Projects")), Reach.Everywhere)
						.pinning(Spot.Folder(Path.of("/mnt/data")), Reach.Pickers)
						.pinning(Spot.Folder(Path.of("/srv/art")), Reach.Program(gimp))
						.pinning(Spot.Folder(Path.of("/srv/exports")), Reach.Picker(PickerKind.Save))
						.unpinning(Spot.Own(Builtin.Music), Context.Explorer)
						.keying(0, listOf("Ctrl+1", "Mouse Forward"))
						.keyingDrive(Path.of("/media/usb"), listOf("Ctrl+U"))
						.showingFilesystems(Role.Picker, false)
						.moved(Moved.of(7, 0)),
				).foldingSidebar(Fold.Quick(Role.Picker, Reach.Everywhere), true)
				.foldingSidebar(Fold.Filesystems(Role.Explorer), true)
				.binding("SearchIndex", listOf("Ctrl+Space"))
				.binding("Back", listOf("Mouse Back", "Alt+Left"))
				.copy(
					terminal = TerminalChoice.Named("foot"),
				)

		PreferenceFile.open(file).update { set }

		assertEquals(Loaded.Read(set), PreferenceFile.read(file))
		// Defaults are written too, for the file to say what can be set.
		assertTrue("\"quickAccess\"" in file.readText())
		// And a binding put back to its default is no longer named.
		assertEquals(
			mapOf("Back" to listOf("Mouse Back", "Alt+Left")),
			set.binding("SearchIndex", null).bindings,
		)
	}

	@Test
	fun aFileWrittenWrongIsKeptAndNotWrittenOverUnseen() {
		Files.createDirectories(file.parent)
		file.writeText("{ \"pinned\": [ unclosed")

		PreferenceFile.open(file).let { store ->
			assertEquals(Preferences.DEFAULT, store.preferences.value)
			assertNotNull(store.problem)

			store.update {
				arranging(QuickAccess.DEFAULT.pinning(Spot.Folder(Path.of("/srv")), Reach.Everywhere))
			}

			assertNull(store.problem)
			assertEquals(
				"{ \"pinned\": [ unclosed",
				file.resolveSibling("preferences.json.unreadable").readText(),
			)
		}
		assertInstanceOf(Loaded.Read::class.java, PreferenceFile.read(file))
	}

	@Test
	fun theListsFontAsOlderVersionsWroteItIsTheContents_AndTheFileIsWrittenAgainSayingSo() {
		fun read(text: String) =
			(PreferenceFormat.read(text.toByteArray()) as Loaded.Read).value.typography

		val older = """{ "typography": { "listing": { "family": "Inter", "points": 12.5 } } }"""

		assertEquals(FontChoice("Inter", 12.5f), read(older).content)
		// What says both is a file written since, which an older prism then wrote to as well: the newer is kept.
		assertEquals(
			FontChoice("Noto Sans"),
			read(
				"""{ "typography": { "listing": { "family": "Inter" }, "content": { "family": "Noto Sans" } } }""",
			).content,
		)
		// The older file lacks what is written now, and so is written again as it is opened, under the new name.
		assertTrue(PreferenceFormat.lacksAny(older.toByteArray()))

		Files.createDirectories(file.parent)
		file.writeText(older)

		val opened = PreferenceFile.open(file)
		val written = file.readText()

		assertEquals(FontChoice("Inter", 12.5f), opened.preferences.value.typography.content)
		assertTrue("\"content\"" in written, written)
		assertFalse("\"listing\"" in written, written)
	}

	@Test
	fun aSettingTheFileDoesNotKnowIsLeftAlone() {
		Files.createDirectories(file.parent)
		file.writeText("{ \"terminal\": \"kitty\", \"from-the-future\": true }")

		assertEquals(
			TerminalChoice.Named("kitty"),
			PreferenceFile.read(file).orElse(Preferences.DEFAULT).terminal,
		)
	}

	@Test
	fun theLaunchersNumbersAreWithinWhatItCanBeDrawnWithWhateverAFileOrAStepSays() {
		Files.createDirectories(file.parent)
		// As a file from before the numbers had bounds of their own may have them: plain numbers, any at all.
		file.writeText(
			"{ \"launcher\": { \"width\": 99999, \"rows\": -3, \"scale\": 40.0, \"fileResults\": 0 } }",
		)

		val read = PreferenceFile.read(file)

		assertInstanceOf(Loaded.Read::class.java, read)
		assertEquals(
			LauncherPreferences(
				width = LauncherWidth.of(LauncherWidth.range.last),
				rows = LauncherRows.of(LauncherRows.range.first),
				scale = LauncherScale.of(Scales.LARGEST),
				fileResults = FileResults.of(1),
			),
			read.orElse(Preferences.DEFAULT).launcher,
		)
		// One within them is as it was written, and is written as the plain number it is.
		file.writeText("{ \"launcher\": { \"width\": 800, \"rows\": 12 } }")
		assertEquals(
			800,
			PreferenceFile
				.read(file)
				.orElse(Preferences.DEFAULT)
				.launcher.width.number,
		)
		PreferenceFile.open(file).update { binding("Back", listOf("Alt+Left")) }
		assertTrue("\"width\": 800" in file.readText())

		// A step past the last stops at it, and says it is there.
		val rows = LauncherRows.of(19) + 5

		assertEquals(20, rows.number)
		assertTrue(rows.most)
		assertFalse(rows.least)
		assertTrue((rows + -100).least)
		assertTrue(LauncherScale.of(Scales.SMALLEST).stepped(-1).least)
		assertEquals(1.1f, LauncherScale.of(1f).stepped(1).times)
	}

	@Test
	fun theDefaultLookAndTheTypographyAreWrittenAndReadBack() {
		Files.createDirectories(file.parent)
		file.writeText(
			"""{ "listings": {
					"looks": {
						"explorer/folder": { "order": { "type": "by", "sort": { "by": "Modified", "ascending": false } },
							"columns": [ { "id": "Size", "align": "Center" }, { "id": "Name" }, { "id": "Type", "shown": false } ] },
						"picker/place:archive": { "order": { "type": "relevance" } }
					},
					"filters": { "explorer/results/gallery": { "hidden": { "files": false }, "kinds": [ "Images" ] } }
				},
				"typography": { "menus": { "points": 13.5 }, "listing": { "family": "Inter" } },
				"text": { "general": 13 }, "rows": "Compact",
				"dates": "Iso", "scales": { "sidebar": 1.25 } }""",
		)

		val read = PreferenceFile.read(file).orElse(Preferences.DEFAULT)
		val folders = read.listings.look(Role.Explorer, ListingKind.Folder)
		val columns = folders.columns(ListingKind.Folder)

		assertEquals(Sort(ColumnId.Modified, ascending = false), folders.order.sort)
		// In the file's order, the name's where the file has it; those it left out after, hidden.
		assertEquals(
			listOf(
				ColumnId.Size,
				ColumnId.Name,
				ColumnId.Type,
				ColumnId.Modified,
				ColumnId.Created,
				ColumnId.Extension,
			),
			columns.settings.map { it.id },
		)
		assertEquals(listOf(ColumnId.Size, ColumnId.Name), columns.shown.map { it.id })
		assertEquals(Align.Center, columns.settings[0].aligned)
		// A picker's folders look as the explorer's, where nothing is said of them; an archive as it is told to.
		assertEquals(folders, read.listings.look(Role.Picker, ListingKind.Folder))
		assertEquals(
			Order.Relevance,
			read.listings.look(Role.Picker, ListingKind.Place("archive")).order,
		)
		assertEquals(
			Kind.Images,
			read.listings
				.filters(Role.Picker, ListingKind.Results, Layout.Gallery)
				.kinds
				.single(),
		)
		assertEquals(
			Filters(),
			read.listings.filters(Role.Explorer, ListingKind.Results, Layout.List),
		)
		assertEquals("Inter", read.typography.familyOf(TextPart.Content))
		assertEquals(Rows.Compact, read.rows)
		assertEquals(DateFormat.Iso, read.dates)
		assertEquals(1.25f, read.scales.sidebar)
		assertEquals(13.5f, read.typography.pointsOf(TextPart.Menus))
		// What is not chosen is the default, whatever an older version's sizes said: it wrote its defaults as though
		// they were chosen, and they would hold back a larger default for ever.
		assertEquals(TextPart.General.points, read.typography.pointsOf(TextPart.General))
		assertEquals(null, read.typography.general.points)
		// A size is within what can be read, and steps half a point at a time.
		assertEquals(
			Typography.LARGEST,
			Typography(
				general = FontChoice(points = Typography.LARGEST + 10f),
			).pointsOf(TextPart.General),
		)
		assertEquals(
			11.5f,
			Typography().stepped(TextPart.General, 1).pointsOf(TextPart.General),
		)
	}

	@Test
	fun preferencesInMemoryChangeAsAFile() {
		val store = MemoryPreferences()

		store.update { copy(terminal = TerminalChoice.Named("alacritty")) }
		assertEquals(
			TerminalChoice.Named("alacritty"),
			store.preferences.value.terminal,
		)
	}

	@Test
	fun aPinIsShownInTheWindowsItsReachSays_APickerByItsKindAndItsProgram() {
		val explorer = Context.Explorer
		val gimpOpens = Context.Picker(PickerKind.Open, gimp)
		val gimpSaves = Context.Picker(PickerKind.Save, gimp)
		val inkscapeSaves = Context.Picker(PickerKind.Save, AppKey.of("org.inkscape.Inkscape"))
		val nobodyPicksAFolder = Context.Picker(PickerKind.Folder)
		val every = listOf(explorer, gimpOpens, gimpSaves, inkscapeSaves, nobodyPicksAFolder)

		fun showing(reach: Reach) = every.filter(reach::shows)

		assertEquals(every, showing(Reach.Everywhere))
		assertEquals(listOf(explorer), showing(Reach.Explorer))
		assertEquals(every - explorer, showing(Reach.Pickers))
		assertEquals(listOf(gimpOpens, gimpSaves), showing(Reach.Program(gimp)))
		assertEquals(listOf(gimpSaves, inkscapeSaves), showing(Reach.Picker(PickerKind.Save)))

		// What a window pins for unless told otherwise: an explorer every window, a picker every picker.
		assertEquals(Reach.Everywhere, Reach.of(explorer))
		assertEquals(Reach.Pickers, Reach.of(gimpSaves))

		// The more particular, the more it is: what a picker's sidebar shows first.
		assertEquals(
			listOf(
				Reach.Picker(PickerKind.Save),
				Reach.Program(gimp),
				Reach.Pickers,
				Reach.Everywhere,
			),
			listOf(
				Reach.Everywhere,
				Reach.Pickers,
				Reach.Program(gimp),
				Reach.Picker(PickerKind.Save),
			).sortedByDescending { it.specificity },
		)
	}

	@Test
	fun aPinTakenOffTheWindowsOfOneRoleIsStillTheOthers_AndPrismsOwnUnpinnedFromEveryWindowStaysSo() {
		val projects = Spot.Folder(Path.of("/home/avery/Projects"))
		val pickers = Context.Picker(PickerKind.Open, gimp)
		val everywhere = QuickAccess.DEFAULT.pinning(projects, Reach.Everywhere)

		fun reachesOf(quick: QuickAccess, spot: Spot) =
			quick.pins
				.filter {
					it.spot == spot
				}.map { it.reach }

		// A pin for every window, taken off an explorer's, is the pickers'; taken off theirs too, it is gone.
		val unexplored = everywhere.unpinning(projects, Context.Explorer)

		assertEquals(listOf(Reach.Pickers), reachesOf(unexplored, projects))
		assertEquals(
			emptyList<Reach>(),
			reachesOf(unexplored.unpinning(projects, pickers), projects),
		)
		// Taken off the pickers', it is the explorer's alone.
		assertEquals(
			listOf(Reach.Explorer),
			reachesOf(everywhere.unpinning(projects, pickers), projects),
		)
		// Pinned again where it was taken off, it is pinned as it was, where it was: one pin, not two.
		assertEquals(everywhere, unexplored.pinning(projects, Reach.Everywhere))
		assertEquals(
			everywhere,
			everywhere.unpinning(projects, pickers).pinning(projects, Reach.Pickers),
		)
		// Pinned for the windows that show it already, nothing changes.
		assertEquals(everywhere, everywhere.pinning(projects, Reach.Pickers))

		// Whatever the picker shows it for goes: for the program, and for every picker, at once.
		val twice =
			QuickAccess.DEFAULT
				.pinning(projects, Reach.Program(gimp))
				.pinning(projects, Reach.Pickers)
				.pinning(projects, Reach.Program(AppKey.of("org.inkscape.Inkscape")!!))

		assertEquals(
			listOf(Reach.Program(AppKey.of("org.inkscape.Inkscape")!!)),
			reachesOf(twice.unpinning(projects, pickers), projects),
		)
		// And a window that does not show it changes nothing: an explorer shows none of what is pinned for pickers.
		assertEquals(twice, twice.unpinning(projects, Context.Explorer))

		// One of prism's own, unpinned from every window, is kept unpinned, and is not put back as a new one would be.
		val music = Spot.Own(Builtin.Music)

		val noMusic =
			QuickAccess.DEFAULT
				.unpinning(
					music,
					Context.Explorer,
				).unpinning(music, pickers)

		assertEquals(setOf(Builtin.Music), noMusic.unpinned)
		assertEquals(noMusic, QuickAccess.of(noMusic.pins, noMusic.unpinned))
		// Pinned again anywhere, it is no longer unpinned.
		assertEquals(emptySet<Builtin>(), noMusic.pinning(music, Reach.Pickers).unpinned)
		// Still pinned for the pickers, it is not unpinned: only what no window shows is.
		assertEquals(
			emptySet<Builtin>(),
			QuickAccess.DEFAULT.unpinning(music, Context.Explorer).unpinned,
		)
	}

	@Test
	fun quickAccessAsOlderVersionsWroteItIsPinnedAsItWasShown_AndAsItIsWrittenNowItIsReadBack() {
		val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
		val projects = Spot.Folder(Path.of("/home/avery/Projects"))

		fun read(text: String) = json.decodeFromString(QuickAccess.serializer(), text)

		fun reachesOf(quick: QuickAccess, spot: Spot) =
			quick.pins
				.filter {
					it.spot == spot
				}.map { it.reach }

		// A list of entries, one answer each for every window, and nothing of the file systems.
		val oldest =
			read(
				"""
				[
					{"type": "builtin", "place": "Home"},
					{"type": "builtin", "place": "Music", "shown": false},
					{"type": "folder", "path": "/home/avery/Projects"}
				]
				""".trimIndent(),
			)

		assertEquals(listOf(Reach.Everywhere), reachesOf(oldest, Spot.Own(Builtin.Home)))
		assertEquals(setOf(Builtin.Music), oldest.unpinned)
		assertEquals(listOf(Reach.Everywhere), reachesOf(oldest, projects))
		assertEquals(ShownIn.EVERYWHERE, oldest.filesystems)

		// Then each entry's windows, and the file systems': shown in one role's alone, pinned for those; in none, a
		// folder not pinned at all.
		val older =
			read(
				"""
				{
					"items": [
						{"type": "builtin", "place": "Home", "shown": {"explorer": true, "picker": false}},
						{"type": "builtin", "place": "Pictures", "shown": {"explorer": false, "picker": true}},
						{"type": "folder", "path": "/home/avery/Projects", "shown": {"explorer": false, "picker": false}},
						{"type": "folder", "path": "/srv", "shown": {"explorer": true, "picker": true}}
					],
					"filesystems": {"explorer": true, "picker": false}
				}
				""".trimIndent(),
			)

		assertEquals(listOf(Reach.Explorer), reachesOf(older, Spot.Own(Builtin.Home)))
		assertEquals(listOf(Reach.Pickers), reachesOf(older, Spot.Own(Builtin.Pictures)))
		assertEquals(emptyList<Reach>(), reachesOf(older, projects))
		assertEquals(listOf(Reach.Everywhere), reachesOf(older, Spot.Folder(Path.of("/srv"))))
		assertEquals(ShownIn(explorer = true, picker = false), older.filesystems)

		// As it is written now, it is read back as it was: each pin's windows and keys, what is unpinned, the drives'
		// keys, and the file systems'.
		val now =
			older
				.pinning(projects, Reach.Program(gimp))
				.pinning(Spot.Folder(Path.of("/srv/exports")), Reach.Picker(PickerKind.Save))
				.keying(0, listOf("Ctrl+1"))
				.unpinning(Spot.Own(Builtin.Music), Context.Explorer)
				.unpinning(Spot.Own(Builtin.Music), Context.Picker(PickerKind.Open))
				.keyingDrive(Path.of("/media/usb"), listOf("Ctrl+U"))
		val written = json.encodeToString(QuickAccess.serializer(), now)

		assertEquals(now, read(written))
		assertTrue("\"reach\":\"program:org.gimp.GIMP\"" in written, written)
		assertTrue("\"reach\":\"picker:save\"" in written, written)
		assertTrue("\"unpinned\":[\"Music\"]" in written, written)

		// A pin that names no place, or windows nobody knows, is left out, and the rest read.
		val odd =
			read(
				"""
				{"pins": [
					{"place": "Nowhere", "reach": "everywhere"},
					{"folder": "relative/path", "reach": "everywhere"},
					{"folder": "/srv", "reach": "somewhere"},
					{"folder": "/srv/kept"}
				]}
				""".trimIndent(),
			)

		assertEquals(
			listOf(Pin(Spot.Folder(Path.of("/srv/kept")))),
			odd.pins.filter { it.spot is Spot.Folder },
		)
	}

	@Test
	fun aGroupOfTheSidebarFoldedAwayIsWrittenAsItsRoleAndItsGroup() {
		val json = kotlinx.serialization.json.Json

		val folds =
			mapOf(
				Fold.Quick(Role.Picker, Reach.Program(gimp)) to "\"picker/program:org.gimp.GIMP\"",
				Fold.Quick(Role.Explorer, Reach.Everywhere) to "\"explorer/everywhere\"",
				Fold.Quick(
					Role.Picker,
					Reach.Picker(PickerKind.Folder),
				) to "\"picker/picker:folder\"",
				Fold.Filesystems(Role.Explorer) to "\"explorer/filesystems\"",
			)

		for ((fold, written) in folds) {
			assertEquals(written, json.encodeToString(Fold.serializer(), fold))
			assertEquals(fold, json.decodeFromString(Fold.serializer(), written))
		}

		val folded = Preferences.DEFAULT.foldingSidebar(folds.keys.first(), true)

		assertEquals(setOf(folds.keys.first()), folded.sidebarFolded)
		assertEquals(Preferences.DEFAULT, folded.foldingSidebar(folds.keys.first(), false))
	}

	@Test
	fun theSidebarIsShownOrNotInEachKindOfWindowApart() {
		val closed = Preferences.DEFAULT.showingSidebar(Role.Picker, false)

		assertEquals(ShownIn(explorer = true, picker = false), closed.sidebarShown)
		assertEquals(Preferences.DEFAULT, closed.showingSidebar(Role.Picker, true))
	}

	@Test
	fun quickAccessPinsEachOfPrismsOwnUnlessUnpinned_AndEachPlaceOnceForEachReach() {
		val projects = Spot.Folder(Path.of("/home/avery/Projects"))

		val read =
			QuickAccess.of(
				listOf(
					Pin(projects),
					Pin(Spot.Own(Builtin.Trash), keys = persistentListOf("Ctrl+T")),
					Pin(Spot.Own(Builtin.Trash), keys = persistentListOf("Ctrl+Delete", "Ctrl+T")),
					Pin(projects),
					Pin(projects, Reach.Pickers),
				),
			)

		// The first of what is pinned twice for the same windows, opened by the keys of both; prism's own that were
		// left out pinned for every window, where their own order puts them: before the trash, after every one.
		assertEquals(
			listOf(Pin(projects)) +
				Builtin.entries.filter { it != Builtin.Trash }.map { Pin(Spot.Own(it)) } +
				Pin(Spot.Own(Builtin.Trash), keys = persistentListOf("Ctrl+T", "Ctrl+Delete")) +
				Pin(projects, Reach.Pickers),
			read.pins,
		)

		// One a later version adds goes where its order puts it among those pinned for every window: the System
		// page before the home folder, wherever that is.
		val older =
			listOf(
				Pin(projects),
				Pin(Spot.Own(Builtin.Home)),
				Pin(Spot.Own(Builtin.Recents), Reach.Pickers),
			) +
				Builtin.entries
					.filter { it != Builtin.System && it != Builtin.Home && it != Builtin.Recents }
					.map { Pin(Spot.Own(it)) }

		assertEquals(
			listOf(Pin(projects), Pin(Spot.Own(Builtin.System)), Pin(Spot.Own(Builtin.Home))),
			QuickAccess.of(older).pins.take(3),
		)

		// One pinned is not unpinned, whatever is said of it.
		assertEquals(
			emptySet<Builtin>(),
			QuickAccess.of(listOf(Pin(Spot.Own(Builtin.Home))), setOf(Builtin.Home)).unpinned,
		)

		// Moved among one group's, the rest stay where they are among theirs.
		val pickers = read.pins.filter { it.reach == Reach.Pickers }
		val mixed = read.pinning(Spot.Folder(Path.of("/srv")), Reach.Pickers)
		val among = mixed.pins.filter { it.reach == Reach.Pickers }

		assertEquals(listOf(Pin(projects, Reach.Pickers)), pickers)
		assertEquals(
			listOf(Pin(Spot.Folder(Path.of("/srv")), Reach.Pickers), Pin(projects, Reach.Pickers)),
			mixed.moved(Moved.of(1, 0), among).pins.filter { it.reach == Reach.Pickers },
		)
		assertEquals(
			mixed.pins.filter { it.reach != Reach.Pickers },
			mixed.moved(Moved.of(1, 0), among).pins.filter { it.reach != Reach.Pickers },
		)

		// Moved to another group, it goes after everything pinned; pinned for other windows where it is, it stays.
		assertEquals(
			Pin(projects, Reach.Program(gimp)),
			read.movingTo(0, Reach.Program(gimp)).pins.last(),
		)
		assertEquals(
			Pin(projects, Reach.Explorer),
			read.reaching(0, Reach.Explorer).pins.first(),
		)
		// Removed, a folder is gone; one of prism's own is unpinned, unless another of its pins is left.
		assertEquals(
			listOf(Pin(projects, Reach.Pickers)),
			read.removing(0).pins.filter {
				it.spot ==
					projects
			},
		)
		assertEquals(
			setOf(Builtin.Home),
			read.removing(read.pins.indexOf(Pin(Spot.Own(Builtin.Home)))).unpinned,
		)
		assertEquals(
			setOf(Builtin.Home),
			read.repinned(read.pins.filterNot { it.spot == Spot.Own(Builtin.Home) }).unpinned,
		)
	}

	@Test
	fun aListingsColumnsAreEachThatItsKindOffersOnce_TheNamesMovedAndHiddenAsAnyOther() {
		val columns = ListingKind.Results.columnsOf(emptyList())

		// As the kind has them by default: a search's results say where each is, and not when it was made.
		assertEquals(ListingKind.Results.offered, columns.settings.map { it.id })
		assertFalse(ColumnId.Created in columns.settings.map { it.id })
		assertFalse(columns.isShown(ColumnId.Extension))
		// The name's is a column like any other: another is moved before it, it is moved itself, and it is hidden.
		assertEquals(
			ColumnId.Type,
			columns
				.moved(Moved.of(3, 0))
				.settings
				.first()
				.id,
		)
		assertEquals(
			3,
			columns.moved(Moved.of(0, 3)).settings.indexOfFirst {
				it.id ==
					ColumnId.Name
			},
		)
		assertFalse(columns.showing(ColumnId.Name, false).isShown(ColumnId.Name))
		// But a listing shows something: with every other hidden, the name's is shown whatever is said.
		assertEquals(
			listOf(ColumnId.Name),
			columns.settings
				.fold(columns) { hidden, column -> hidden.showing(column.id, false) }
				.shown
				.map { it.id },
		)
		// Aligned as the column is by its own, the setting says nothing.
		assertEquals(
			null,
			columns
				.aligning(ColumnId.Size, Align.End)
				.settings
				.single {
					it.id ==
						ColumnId.Size
				}.align,
		)
		// The trash's location is where an entry was.
		assertEquals("Original location", ListingKind.Trash.labelOf(ColumnId.Location))
		assertEquals(ListingKind.Place("archive"), ListingKind.of("place:archive"))
	}

	@Test
	fun aDateIsWrittenPartByPart_EachFieldANumberOrAWord() {
		val at = java.time.Instant.parse("2026-11-02T14:03:00Z")
		val utc = java.time.ZoneOffset.UTC

		assertEquals("2 Nov 2026, 14:03", DateFormat.Written.write(at, utc))
		assertEquals("Nov 2, 2026, 2:03 PM", DateFormat.WrittenMonthFirst.write(at, utc))
		assertEquals("2026-11-02 14:03", DateFormat.Iso.write(at, utc))

		// The parts a listing lines up: each field, and the words between them.
		val parts = DateFormat.WrittenMonthFirst.dateParts

		assertEquals(
			listOf(
				DatePart.Field("MMM"),
				DatePart.Words(" "),
				DatePart.Field("d"),
				DatePart.Words(", "),
				DatePart.Field("yyyy"),
			),
			parts,
		)
		// A month's name is a word, lined up at its start; a day and a year are numbers, lined up at their ends.
		assertEquals(
			listOf(false, true, true),
			parts.filterIsInstance<DatePart.Field>().map {
				it.numeric
			},
		)
		assertEquals("Nov", DateFormat.WrittenMonthFirst.write(parts[0], at, utc))
		// Words in quotes are words, and two quotes are a quote.
		assertEquals(
			listOf(DatePart.Field("HH"), DatePart.Words(" o'clock")),
			DatePart.of("HH 'o''clock'"),
		)
	}
}
