package prism.browser

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runSkikoComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.Density
import java.nio.file.Path
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlinx.collections.immutable.toPersistentSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.ui.LocalMotion
import prime.ui.Palette
import prime.ui.PrimeTheme
import prime.ui.renderedPng
import prism.browser.Fixtures.home
import prism.browser.Fixtures.picker
import prism.desktop.freedesktop.XdgPlaces
import prism.preferences.AppKey
import prism.preferences.Builtin
import prism.preferences.ColumnId
import prism.preferences.Context
import prism.preferences.DateFormat
import prism.preferences.Fold
import prism.preferences.Hidden
import prism.preferences.Kind
import prism.preferences.Layout
import prism.preferences.Order
import prism.preferences.PickerKind
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Role
import prism.preferences.Sort
import prism.preferences.Spot

/**
 * The picker's model, its source and its drawing. The model's rules are checked as values; the view is composed and
 * drawn headless, in both palettes, which is the test that it composes at all, and with `-Pbrowser.screenshots=DIR`
 * writes what it drew there to look at.
 */
class PickerTest {
	@TempDir
	lateinit var work: Path

	private fun id(name: String) = RowId(name)

	/** The picker over the fixture's home, a file chosen. */
	private fun fixture(
		choosing: Choosing = Choosing.OneFile(),
		vararg inputs: Input,
	): BrowserState = after(picker(choosing), *inputs)

	private fun screenshot(name: String, png: ByteArray) {
		System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
			Path(dir).createDirectories().resolve("$name.png").writeBytes(png)
		}
	}

	private val reportChosen =
		BrowserEvent.Clicked(
			RowId("Quarterly report.pdf"),
			Click.Only,
		)

	@Test
	fun thePickerDrawsInBothPalettes() {
		// As a picker opens: hidden files shown (dimmed), hidden folders not.
		val state =
			after(
				picker(hidden = Hidden()),
				BrowserEvent.Opened(Path("/")),
				BrowserEvent.Opened(home),
				BrowserEvent.Clicked(RowId("Holiday in Lisbon.jpg"), Click.Only),
			)

		for ((name, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
			val png = renderedPng(state, 1100, 680, palette, scale = 2f)

			// A PNG's signature, and more than a blank image would take.
			assertEquals(0x89.toByte(), png[0])
			assertTrue(png.size > 20_000, "$name: ${png.size} bytes")
			screenshot("picker-$name", png)
		}
	}

	@Test
	fun everyKindOfPickerDraws() {
		val kinds =
			mapOf(
				"files" to
					fixture(
						Choosing.Files(),
						BrowserEvent.Clicked(id("main.kt"), Click.Only),
						BrowserEvent.Clicked(id("notes.md"), Click.Toggle),
					),
				"save" to fixture(Choosing.SaveAs("Quarterly report (final).pdf")),
				"folder" to
					fixture(Choosing.Folder(), BrowserEvent.Clicked(id("Projects"), Click.Only)),
				"replace" to fixture(Choosing.SaveAs("notes.md"), BrowserEvent.Accepted),
				"address" to fixture(Choosing.OneFile(), BrowserEvent.EditedAddress),
				"search" to fixture(Choosing.OneFile(), BrowserEvent.Searched("shot")),
				"unreadable" to fixture(Choosing.OneFile(), BrowserEvent.Opened(Path("/root"))),
				"gallery" to
					fixture(Choosing.OneFile(), BrowserEvent.Viewed(Layout.Gallery), reportChosen),
				"kinds" to
					fixture(
						Choosing.OneFile(),
						BrowserEvent.ToggledKind(Kind.Images),
						BrowserEvent.ToggledKind(Kind.Videos),
					),
			)

		for ((name, state) in kinds)
			screenshot("picker-$name", renderedPng(state, 1100, 680, Palette.Light, scale = 2f))

		assertInstanceOf(Notice.Replace::class.java, kinds.getValue("replace").notice)
		assertInstanceOf(Listing.Unreadable::class.java, kinds.getValue("unreadable").listing)
	}

	@Test
	fun theWindowThatArrangesQuickAccessDraws_WithAFewEntriesAndWithHundreds() {
		fun arranged(quick: QuickAccess, vararg inputs: Input) =
			fixture(Choosing.Exploring(), *inputs).let { state ->
				state.copy(sidebar = state.sidebar.copy(quick = quick), arrangingQuick = true)
			}

		// A few pins, some the explorer's alone, some the pickers', one of prism's own unpinned, and the file systems
		// the explorer's alone.
		val explorer = Context.Explorer
		val picker = Context.Picker(PickerKind.Open)

		val few =
			QuickAccess.DEFAULT
				.pinning(Spot.Folder(home.resolve("Projects")), Reach.Everywhere)
				.pinning(Spot.Folder(Path("/srv/media")), Reach.Everywhere)
				.unpinning(Spot.Own(Builtin.Music), picker)
				.unpinning(Spot.Own(Builtin.Videos), picker)
				.unpinning(Spot.Own(Builtin.Trash), picker)
				.unpinning(Spot.Folder(Path("/srv/media")), explorer)
				.unpinning(Spot.Own(Builtin.Desktop), explorer)
				.unpinning(Spot.Own(Builtin.Desktop), picker)
				.showingFilesystems(Role.Picker, false)

		// And hundreds of folders pinned, which scroll between what is over them and what is under.
		val many =
			(1..200).fold(QuickAccess.DEFAULT) { quick, at ->
				quick.pinning(
					Spot.Folder(Path("/data/projects/project-%03d".format(at))),
					Reach.Everywhere,
				)
			}

		for ((name, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
			screenshot(
				"quick-few-$name",
				renderedPng(arranged(few), 1100, 760, palette, scale = 2f),
			)
			screenshot(
				"quick-many-$name",
				renderedPng(arranged(many), 1100, 760, palette, scale = 2f),
			)
			// As narrow as a picker is made, the columns of boxes keep their room.
			screenshot(
				"quick-narrow-$name",
				renderedPng(arranged(few), 760, 620, palette, scale = 2f),
			)

			// The sidebar closed: the listing across the window, the button that opens it where it was.
			val closed = fixture(Choosing.Exploring(), BrowserEvent.ToggledSidebar)

			assertFalse(closed.sidebar.open[Role.Explorer])
			screenshot("sidebar-closed-$name", renderedPng(closed, 1100, 680, palette, scale = 2f))
			screenshot(
				"sidebar-open-$name",
				renderedPng(fixture(Choosing.Exploring()), 1100, 680, palette, scale = 2f),
			)
			screenshot(
				"sidebar-closed-narrow-$name",
				renderedPng(closed, 760, 560, palette, scale = 2f),
			)
		}
	}

	@Test
	fun aPickersSidebarGroupsWhatIsPinnedForIt_AndItsWindowArrangesEachGroup() {
		val gimp = AppKey.of("org.gimp.GIMP")!!
		val quick =
			QuickAccess.DEFAULT
				.pinning(Spot.Folder(home.resolve("Exports")), Reach.Picker(PickerKind.Save))
				.pinning(Spot.Folder(home.resolve("Art")), Reach.Program(gimp))
				.pinning(Spot.Folder(home.resolve("Art/Textures")), Reach.Program(gimp))
				.pinning(Spot.Folder(Path("/srv/media")), Reach.Pickers)
				.unpinning(Spot.Own(Builtin.Music), Context.Picker(PickerKind.Save))
				.unpinning(Spot.Own(Builtin.Videos), Context.Picker(PickerKind.Save))

		fun saving(folded: Set<Fold> = emptySet(), arranging: Boolean = false) =
			fixture(Choosing.SaveAs("cat.png")).let { state ->
				state.copy(
					sidebar = state.sidebar.copy(quick = quick, folded = folded.toPersistentSet()),
					asker = Asker(gimp, "GIMP"),
					arrangingQuick = arranging,
				)
			}

		val groups = saving().sidebar.groups(saving().context, trash = false, program = "GIMP")

		assertEquals(
			listOf(
				"Save pickers",
				"GIMP",
				"Picker quick access",
				"Explorer quick access",
				Sidebar.FILESYSTEMS,
			),
			groups.map { it.heading },
		)

		for ((name, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
			screenshot(
				"sidebar-picker-$name",
				renderedPng(saving(), 1100, 760, palette, scale = 2f),
			)
			screenshot(
				"sidebar-picker-folded-$name",
				renderedPng(
					saving(
						setOf(Fold.Quick(Role.Picker, Reach.Everywhere), Fold.Filesystems(Role.Picker)),
					),
					1100,
					760,
					palette,
					scale = 2f,
				),
			)
			screenshot(
				"quick-picker-$name",
				renderedPng(saving(arranging = true), 1100, 760, palette, scale = 2f),
			)
		}
	}

	/**
	 * The window that binds a key to a place of the sidebar, a key pressed in it: what it would outweigh, and what would
	 * outweigh it, where each is heard. Drawn in a window of the test's, since the key is pressed in it.
	 */
	@OptIn(ExperimentalTestApi::class)
	@Test
	fun theWindowThatBindsAKeySaysWhatElseHasIt() {
		val gimp = AppKey.of("org.gimp.GIMP")!!
		val downloads = Spot.Folder(home.resolve("Downloads"))
		val exports = Spot.Folder(home.resolve("Exports"))

		val quick =
			QuickAccess.DEFAULT
				.pinning(downloads, Reach.Pickers)
				.pinning(exports, Reach.Picker(PickerKind.Save))
				.pinning(Spot.Folder(home.resolve("Art")), Reach.Program(gimp))
				.let {
					it.keying(
						it.pins.indexOfFirst { pin ->
							pin.spot == exports
						},
						listOf("Ctrl+1"),
					)
				}.let {
					it.keying(
						it.pins.indexOfFirst { pin ->
							pin.spot == downloads
						},
						listOf("Alt+D"),
					)
				}

		val state =
			fixture(Choosing.SaveAs("cat.png")).let {
				it.copy(
					sidebar = it.sidebar.copy(quick = quick),
					asker = Asker(gimp, "GIMP"),
					binding = Bound.Pinned(downloads, Reach.Pickers),
				)
			}

		val keymap = Keymap.of(Preferences.DEFAULT.arranging(quick), state.sidebar)

		for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark))
			runSkikoComposeUiTest(Size(2200f, 1520f), Density(2f)) {
				setContent {
					PrimeTheme(palette) {
						CompositionLocalProvider(
							LocalMotion provides false,
							LocalKeymap provides keymap,
							LocalBindings provides keymap.heardIn(state.context),
						) { FileBrowser(state) }
					}
				}
				waitForIdle()
				onNodeWithTag("bind-field").performKeyInput {
					withKeyDown(Key.CtrlLeft) { pressKey(Key.One) }
				}
				waitForIdle()
				onNodeWithTag("bind-clash:Overrides", useUnmergedTree = true).assertExists()
				onNodeWithTag("bind-clash:Overridden by", useUnmergedTree = true).assertExists()
				screenshot(
					"bind-$tone",
					onNodeWithTag("bind").captureToImage().toAwtImage().let { image ->
						java.io
							.ByteArrayOutputStream()
							.also { javax.imageio.ImageIO.write(image, "png", it) }
							.toByteArray()
					},
				)
			}
	}

	/**
	 * The window that arranges quick access with something changed in it and not applied: the sidebar behind as it
	 * was, "Unsaved changes" said, and Apply to be pressed. Drawn in a window of the test's, since what is changed
	 * is the window's own until it is applied, and is changed by pressing it.
	 */
	@OptIn(ExperimentalTestApi::class)
	@Test
	fun whatIsChangedInTheWindowThatArrangesQuickAccessWaitsToBeApplied() {
		val state = fixture(Choosing.Exploring()).copy(arrangingQuick = true)

		for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark))
			runSkikoComposeUiTest(Size(2200f, 1520f), Density(2f)) {
				// The window itself: it is drawn over the browser, apart from it.
				fun drawn(name: String) =
					screenshot(
						name,
						onNodeWithTag("quick-access").captureToImage().toAwtImage().let { image ->
							java.io
								.ByteArrayOutputStream()
								.also { javax.imageio.ImageIO.write(image, "png", it) }
								.toByteArray()
						},
					)

				setContent {
					PrimeTheme(palette) {
						CompositionLocalProvider(LocalMotion provides false) { FileBrowser(state) }
					}
				}
				waitForIdle()
				onNodeWithTag("apply").assertIsNotEnabled()
				drawn("quick-clean-$tone")

				onNodeWithTag("pickers:Home").performClick()
				onNodeWithTag("remove:Documents").performClick()
				waitForIdle()
				onNodeWithTag("apply").assertIsEnabled()
				onNodeWithTag("buttons-note").assertTextEquals("Unsaved changes")
				// Behind it, the sidebar is as it was.
				onNodeWithTag("place:Documents").assertExists()
				drawn("quick-changed-$tone")
			}
	}

	/**
	 * Quick access changed from elsewhere while its window is open (a folder pinned from its menu in another
	 * window): a window nothing was changed in takes it up; one something was changed in keeps what it has, and
	 * applied, that is what is kept, as a settings window's own fields are.
	 */
	@OptIn(ExperimentalTestApi::class)
	@Test
	fun quickAccessChangedElsewhereIsTakenUpByAWindowNothingWasChangedIn_AndWrittenOverByOneThatWas() =
		runSkikoComposeUiTest(Size(1100f, 760f), Density(1f)) {
			val taxes = home.resolve("Documents/Taxes")
			val letters = home.resolve("Documents/Letters")
			var state by mutableStateOf(fixture(Choosing.Exploring()).copy(arrangingQuick = true))

			fun pinnedElsewhere(folder: Path) {
				state =
					state.copy(
						sidebar =
							state.sidebar.copy(
								quick = state.sidebar.quick.pinning(Spot.Folder(folder), Reach.Everywhere),
							),
					)
			}

			fun listed(name: String) =
				onAllNodes(hasTestTag("quick:$name")).fetchSemanticsNodes().isNotEmpty()

			setContent {
				PrimeTheme(Palette.Light) {
					CompositionLocalProvider(LocalMotion provides false) {
						FileBrowser(state) { event ->
							if (event is BrowserEvent.Arranged)
								state = state.copy(sidebar = state.sidebar.copy(quick = event.quick))
						}
					}
				}
			}
			waitForIdle()

			pinnedElsewhere(taxes)
			waitForIdle()
			assertTrue(listed("Taxes"))
			onNodeWithTag("apply").assertIsNotEnabled()

			onNodeWithTag("pickers:Home").performClick()
			waitForIdle()
			pinnedElsewhere(letters)
			waitForIdle()
			assertFalse(listed("Letters"))
			onNodeWithTag("apply").assertIsEnabled()
			onNodeWithTag("apply").performClick()
			waitForIdle()
			assertEquals(
				listOf(taxes),
				state.sidebar.quick.pins
					.mapNotNull { (it.spot as? Spot.Folder)?.path },
			)
			assertFalse(
				state.sidebar.quick.shows(Spot.Own(Builtin.Home), Context.Picker(PickerKind.Open)),
			)
			onNodeWithTag("apply").assertIsNotEnabled()
		}

	@Test
	fun oneNameIsWrittenAsItIsAndSeveralInQuotes() {
		assertEquals(
			"Quarterly report.pdf",
			fixture(Choosing.OneFile(), reportChosen).nameField,
		)
		assertEquals(
			"\"main.kt\" \"notes.md\"",
			fixture(
				Choosing.Files(),
				BrowserEvent.Clicked(id("main.kt"), Click.Only),
				BrowserEvent.Clicked(id("notes.md"), Click.Toggle),
			).nameField,
		)
		// What is typed is what is shown, until a row is chosen again.
		assertEquals(
			"other",
			fixture(Choosing.OneFile(), reportChosen, BrowserEvent.Named("other")).nameField,
		)
		assertEquals(
			"main.kt",
			fixture(
				Choosing.OneFile(),
				BrowserEvent.Named("other"),
				BrowserEvent.Clicked(id("main.kt"), Click.Only),
			).nameField,
		)
	}

	@Test
	fun theButtonIsWhatHasBeenChosen() {
		assertEquals(Accept("Open", false), fixture().accept)
		assertEquals(Accept("Open", true), fixture(Choosing.OneFile(), reportChosen).accept)
		assertEquals(Accept("Open", false), fixture(Choosing.Files()).accept)
		assertEquals(
			Accept("Open", true),
			fixture(Choosing.OneFile(), BrowserEvent.Named("x")).accept,
		)
		assertEquals(Accept("Save", false), fixture(Choosing.SaveAs("  ")).accept)
		assertEquals(Accept("Save", true), fixture(Choosing.SaveAs("a.txt")).accept)
		// A folder picker always has a folder: the one shown.
		assertEquals(Accept("Select folder", true), fixture(Choosing.Folder()).accept)
	}

	@Test
	fun theQueryNarrowsTheRows() {
		val narrowed =
			fixture(
				Choosing.OneFile(),
				BrowserEvent.Searched("SCREEN"),
			).rows.list.map {
				it.name
			}

		assertEquals(listOf("screenshot 2.png", "screenshot 10.png"), narrowed)
	}

	@Test
	fun foldersComeFirstAndNumbersByTheirValue() {
		val names = fixture().rows.list.map { it.name }

		assertTrue(names.indexOf("Videos") < names.indexOf("Budget 2026.xlsx"), "$names")
		assertTrue(
			names.indexOf("screenshot 2.png") < names.indexOf("screenshot 10.png"),
			"$names",
		)
		assertTrue(naturalOrder("file9", "file10") < 0)
		assertTrue(naturalOrder("file010", "file9") > 0)
		assertTrue(naturalOrder("a", "ab") < 0)
		assertTrue(naturalOrder("File", "file") != 0)
		assertEquals(0, naturalOrder("same", "same"))
	}

	@Test
	fun aColumnOrdersByItsValueNotItsWords() {
		val rows = Fixtures.homeRows
		val byDate =
			sorted(rows, Order.By(Sort(ColumnId.Modified, ascending = true)))
				.filterNot {
					it.isFolder
				}.map { it.name }

		val bySize =
			sorted(rows, Order.By(Sort(ColumnId.Size, ascending = false)))
				.filterNot {
					it.isFolder
				}.map { it.name }

		// "12 Sep" is before "8 Nov" in time, though not in the words for it.
		assertEquals(".bashrc", byDate.first())
		assertEquals("main.kt", byDate.last())
		// 312 MB before 38 MB, though "3" comes before "3" and "1" before "8".
		assertEquals(listOf("backup.tar.gz", "trailer.mp4", "song.flac"), bySize.take(3))
		assertEquals("todo.txt", bySize.last())
	}

	@Test
	fun sizesAreSaidAsPeopleReadThem() {
		assertEquals("1 byte", sizeOf(1))
		assertEquals("214 bytes", sizeOf(214))
		assertEquals("4.2 KB", sizeOf(4300))
		assertEquals("312 MB", sizeOf(312L * 1024 * 1024))
	}

	@Test
	fun theTypeIsTheExtensionsOwn() {
		assertEquals("Kotlin source", typeOf("main.kt", categoryOf("main.kt")))
		assertEquals(Category.Image, categoryOf("A.JPEG"))
		assertEquals("XYZ file", typeOf("a.xyz", categoryOf("a.xyz")))
		// A dotfile's dot is not an extension.
		assertEquals("File", typeOf(".bashrc", categoryOf(".bashrc")))
	}

	@Test
	fun thePathIsCrumbsFromHomeOrFromTheRoot() {
		assertEquals(
			listOf(
				"Home",
				"Documents",
				"Taxes",
			),
			crumbsOf(home.resolve("Documents/Taxes"), home).map {
				it.label
			},
		)
		assertEquals(
			listOf("/", "etc"),
			crumbsOf(Path("/etc"), home).map { it.label },
		)
		assertEquals(listOf("/"), crumbsOf(Path("/"), home).map { it.label })
	}

	@Test
	fun aRealFolderIsReadIntoRows() {
		work.resolve("Folder").createDirectory()
		work.resolve("photo.png").writeText("not really")
		work.resolve(".hidden").writeText("")

		val state = pickerOf(work, Choosing.OneFile(), JvmDisk(), home = work)
		val rows = state.rows.list

		// Hidden entries are shown until the user hides them.
		assertEquals(listOf("Folder", ".hidden", "photo.png"), rows.map { it.name })
		assertEquals("PNG image", rows[2].type)
		assertEquals(Shown(10L, "10 bytes"), rows[2].size)
		assertTrue(rows[1].hidden)
		assertEquals(listOf("Home"), state.crumbs.map { it.label })
	}

	@Test
	fun aRealDiskSaysWhatIsAtAPath() {
		work.resolve("Folder").createDirectory()
		work.resolve("file.txt").writeText("")

		val found =
			JvmDisk().look(
				listOf(
					work.resolve("Folder"),
					work.resolve("file.txt"),
					work.resolve("new.txt"),
					work.resolve("no/new.txt"),
				),
			)

		assertEquals(Found.Folder, found[work.resolve("Folder")])
		assertEquals(Found.File, found[work.resolve("file.txt")])
		assertEquals(Found.Nothing(inFolder = true), found[work.resolve("new.txt")])
		assertEquals(Found.Nothing(inFolder = false), found[work.resolve("no/new.txt")])
	}

	@Test
	fun aFolderThatCannotBeReadIsSaidSo() {
		assertInstanceOf(
			Listing.Unreadable::class.java,
			listingOf(work.resolve("nowhere")),
		)
	}

	@Test
	fun theUsersOwnFolderNamesAreRead() {
		work.resolve(".config").createDirectory()
		work
			.resolve(
				".config/user-dirs.dirs",
			).writeText("XDG_DOWNLOAD_DIR=\"\$HOME/Téléchargements\"\n")

		assertEquals(
			work.resolve("Téléchargements"),
			XdgPlaces.userDirectories(work)["XDG_DOWNLOAD_DIR"],
		)
		assertEquals(
			work.resolve("Desktop"),
			XdgPlaces.userDirectories(work)["XDG_DESKTOP_DIR"],
		)
	}

	@Test
	fun datesAreWrittenEachCommonWayInTheZoneGiven() {
		val at = Instant.parse("2026-11-08T09:41:00Z")

		assertEquals(
			listOf(
				"8 Nov 2026, 09:41",
				"Nov 8, 2026, 9:41 AM",
				"2026-11-08 09:41",
				"08/11/2026, 09:41",
				"11/08/2026, 9:41 AM",
				"08.11.2026, 09:41",
			),
			DateFormat.entries
				.filter {
					it != DateFormat.System
				}.map { it.write(at, ZoneOffset.UTC) },
		)
	}
}
