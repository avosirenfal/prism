package prism.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prime.ui.Glyph
import prime.ui.Menu
import prime.ui.MenuEntry
import prime.ui.Palette
import prime.ui.PrimeTheme
import prism.desktop.Bus
import prism.desktop.Desktop
import prism.desktop.Device
import prism.desktop.DriveAct
import prism.desktop.DriveOutcome
import prism.desktop.Drives
import prism.desktop.FileSystem
import prism.desktop.FormatChoice
import prism.desktop.FormatPlan
import prism.desktop.GatedVolumes
import prism.desktop.Managing
import prism.desktop.Offer
import prism.desktop.Place
import prism.desktop.Places
import prism.desktop.Removal
import prism.desktop.Scheme
import prism.desktop.Volume
import prism.desktop.VolumeBackend
import prism.desktop.VolumeKey
import prism.desktop.freedesktop.Freedesktop
import prism.preferences.Context
import prism.preferences.MenuKey

/**
 * Drives in the browser: listed as they come and go, asked things from the sidebar and its menu, and formatted and
 * renamed by the windows that ask how. The volumes are a platform's stand-in kept in memory ([Sticks]), behind the
 * same gate every window shares, so what is refused here is refused as it is on a real machine.
 */
@OptIn(ExperimentalTestApi::class)
class DriveTest {
	@TempDir
	lateinit var root: Path

	private val stick = VolumeKey("stick")
	private val device =
		Device(
			"usb",
			"SanDisk Ultra",
			31_000_000_000,
			Bus.Usb,
			Removal.PowerOff,
			erasable = true,
		)

	/** A machine's volumes, in memory: what each act does to them, and each act asked, in order. */
	private inner class Sticks(
		var volumes: List<Volume>,
		var refusing: String? = null,
		/** Why what is formatted is not mounted afterwards, where it is not: a file system this kernel has not. */
		var unmountable: String? = null,
	) : VolumeBackend {
		val asked = ArrayList<DriveAct>()

		override suspend fun read() =
			Drives(
				volumes.toPersistentList(),
				Managing.Managed,
				FileSystem.entries
					.map {
						FormatChoice(
							it,
							"needs mkfs.ntfs".takeIf { _ ->
								it ==
									FileSystem.Ntfs
							},
						)
					}.toPersistentList(),
			)

		private fun mountedAs(label: String) = root.resolve("media/$label").createDirectories()

		override suspend fun carry(act: DriveAct, volume: Volume, found: Drives): DriveOutcome {
			asked += act
			refusing?.let { return DriveOutcome.Refused(it) }

			fun becomes(change: (Volume) -> Volume?) {
				volumes = volumes.mapNotNull { if (it.key == volume.key) change(it) else it }
			}

			return when (act) {
				is DriveAct.Mount ->
					DriveOutcome.Done(mountedAs(volume.label)).also { done ->
						becomes { it.copy(state = Volume.State.Mounted(done.at!!)) }
					}
				is DriveAct.Unmount ->
					DriveOutcome.Done().also {
						becomes { it.copy(state = Volume.State.Unmounted) }
					}
				// Powered down, it is gone, as a stick pulled out is.
				is DriveAct.Remove -> DriveOutcome.Done().also { becomes { null } }
				is DriveAct.Rename ->
					DriveOutcome.Done(mountedAs(act.label)).also { done ->
						becomes { it.copy(label = act.label, state = Volume.State.Mounted(done.at!!)) }
					}
				is DriveAct.Format ->
					DriveOutcome
						.Done(
							mountedAs(act.plan.label).takeIf { unmountable == null },
							unmountable,
						).also { done ->
							becomes {
								it.copy(
									label = act.plan.label,
									fileSystem = act.plan.fileSystem.type,
									state = done.at?.let(Volume.State::Mounted) ?: Volume.State.Unmounted,
								)
							}
						}
				is DriveAct.Unlock, is DriveAct.Lock -> DriveOutcome.Done()
			}
		}
	}

	private fun volume(state: Volume.State) =
		Volume(
			stick,
			"STICK",
			Volume.Kind.Removable,
			state,
			Removal.PowerOff,
			device,
			"vfat",
			31_000_000_000,
		)

	private val system =
		Volume(
			VolumeKey("root"),
			"Root",
			Volume.Kind.System,
			Volume.State.Mounted(Path.of("/")),
			null,
		)

	private fun machine(state: Volume.State? = null): Pair<Sticks, GatedVolumes> {
		val at = root.resolve("media/STICK").createDirectories()
		val sticks = Sticks(listOf(system, volume(state ?: Volume.State.Mounted(at))))

		return sticks to GatedVolumes(sticks).also { runBlocking { it.refresh() } }
	}

	private fun services(volumes: GatedVolumes): Services {
		val base = Freedesktop()

		val desktop =
			object : Desktop by base {
				override val volumes = volumes
				override val places =
					object : Places {
						override fun known(home: Path) = listOf(Place("Home", Place.Kind.Home, home))

						override fun drives(home: Path) = emptyList<Place>()
					}
			}

		return Services(JvmDisk(), desktop = desktop)
	}

	private fun sidebar(services: Services) =
		sidebarOf(services.desktop!!.places, root, volumes = services.volumes.drives.value)

	private fun explorer(services: Services, folder: Path = root): BrowserState =
		opened(Choosing.Exploring(), folder, root, sidebar(services)).settled(services)

	private fun after(
		state: BrowserState,
		services: Services,
		vararg inputs: Input,
	): BrowserState = inputs.fold(state) { at, input -> step(at, input).settled(services) }

	private fun BrowserState.drives(): List<SidebarItem> =
		sidebar.groups(Context.Explorer).single { it.heading == Sidebar.FILESYSTEMS }.items

	private fun Menu<BrowserEvent>.items(): List<MenuEntry.Item<BrowserEvent>> =
		entries.filterIsInstance<MenuEntry.Item<BrowserEvent>>()

	@Test
	fun aStickIsListedWithTheRoot_TakenAwayItIsGone_AndAWindowThatWasInItGoesHome() {
		val (sticks, volumes) = machine()
		val services = services(volumes)
		val inside = explorer(services, root.resolve("media/STICK"))

		assertEquals(listOf("Root", "STICK"), inside.drives().map { it.label })
		assertEquals(root.resolve("media/STICK"), inside.folder)

		val away = after(inside, services, BrowserEvent.Drive(DriveAct.Remove(stick)))

		assertEquals(listOf(DriveAct.Remove(stick)), sticks.asked)
		assertEquals(listOf("Root"), away.drives().map { it.label })
		assertEquals(root, away.folder, "what it showed is gone, so it shows home")
		assertNull(away.notice)
	}

	@Test
	fun aStickNotMountedIsListed_AndOpeningItMountsItAndGoesThere() {
		val (sticks, volumes) = machine(Volume.State.Unmounted)
		val services = services(volumes)
		val explorer = explorer(services)
		val listed = explorer.drives().last()

		assertTrue(listed is SidebarItem.Unmounted, "$listed")
		assertNull(listed.path)
		assertEquals(BrowserEvent.Drive(DriveAct.Mount(stick), open = true), openingOf(listed))

		val opened = after(explorer, services, openingOf(listed))

		assertEquals(listOf(DriveAct.Mount(stick)), sticks.asked)
		assertEquals(root.resolve("media/STICK"), opened.folder)
		assertTrue(opened.drives().last() is SidebarItem.Drive)
	}

	@Test
	fun aDrivesMenuOffersWhatItsStateDoes_ByTheNameItHasForIt_AndTheRootsOffersNoneOfIt() {
		val (_, volumes) = machine()
		val services = services(volumes)
		val explorer = explorer(services)
		val (rootItem, stickItem) = explorer.drives()
		val menu = contextMenuOf(explorer, Target.Sidebar(stickItem))

		assertEquals(
			listOf(
				"Open",
				"Open in new window",
				"Properties",
				"Safely remove",
				"Unmount",
				"Rename…",
				"Bind shortcut…",
			),
			menu.items().map { it.label },
		)
		assertEquals(
			BrowserEvent.Drive(DriveAct.Remove(stick)),
			menu
				.items()
				.single {
					it.label ==
						"Safely remove"
				}.action,
		)
		assertEquals(
			listOf("Open", "Open in new window", "Properties", "Bind shortcut…"),
			contextMenuOf(explorer, Target.Sidebar(rootItem)).items().map { it.label },
		)

		// Not mounted: mounted from here, taken away all the same, and only now formatted.
		val unmounted = after(explorer, services, BrowserEvent.Drive(DriveAct.Unmount(stick)))

		assertEquals(
			listOf("Mount", "Safely remove", "Rename…", "Format…"),
			contextMenuOf(unmounted, Target.Sidebar(unmounted.drives().last())).items().map {
				it.label
			},
		)
	}

	@Test
	fun whileprismIsAtWorkOnADrive_ItsEntriesAreGreyed_AndEachIsHiddenByThePreferencesLikeAnyOther() {
		val (_, volumes) = machine()
		val services = services(volumes)
		val hold = volumes.hold(listOf(root.resolve("media/STICK/film.mkv")), "Copying 3 files")
		val held = after(explorer(services), services, Answer.Placed(sidebar(services)))
		val greyed = contextMenuOf(held, Target.Sidebar(held.drives().last())).items()

		assertEquals(
			listOf("Safely remove", "Unmount", "Rename…"),
			greyed.filterNot { it.enabled }.map { it.label },
		)

		hold.close()

		// Each is one of prism's own entries: listed for the sidebar's menu, where the preferences arrange and hide it.
		val ids =
			listOf(
				"builtin.mount",
				"builtin.unlock",
				"builtin.eject",
				"builtin.unmount",
				"builtin.lock",
				"builtin.rename-drive",
				"builtin.format",
			)

		assertTrue(
			builtinsOf(MenuKey.Sidebar).containsAll(ids),
			"${builtinsOf(MenuKey.Sidebar)}",
		)
		assertTrue(ids.all { it in BUILTINS })

		val free = after(held, services, Answer.Placed(sidebar(services)))

		val hiding =
			free.copy(
				actions =
					free.actions.copy(
						hidden = listOf("builtin.format", "builtin.unmount").toPersistentSet(),
					),
			)

		assertEquals(
			listOf(
				"Open",
				"Open in new window",
				"Properties",
				"Safely remove",
				"Rename…",
				"Bind shortcut…",
			),
			contextMenuOf(hiding, Target.Sidebar(hiding.drives().last())).items().map { it.label },
		)
	}

	@Test
	fun whatIsRefusedIsSaidAsANotice_AndNothingChanges() {
		val (sticks, volumes) = machine()
		val services = services(volumes)

		sticks.refusing =
			"STICK is in use by vlc: close what has files open there, and try again"

		val refused =
			after(explorer(services), services, BrowserEvent.Drive(DriveAct.Remove(stick)))

		assertEquals(
			Notice.Failed("Couldn't safely remove STICK", sticks.refusing!!),
			refused.notice,
		)
		assertEquals(listOf("Root", "STICK"), refused.drives().map { it.label })
	}

	@Test
	fun theWindowThatFormatsStaysUntilItIsDone_SaysWhyWhereItIsNot_AndClosesWhenItIs() {
		// Not mounted: what is mounted is not offered to be formatted.
		val (sticks, volumes) = machine(Volume.State.Unmounted)
		val services = services(volumes)
		val explorer = explorer(services)
		val volume = explorer.drives().last().known!!
		val asking =
			after(explorer, services, BrowserEvent.AskingDrive(Driving(volume, Offer.Format)))
		val plan = FormatPlan(Scheme.Mbr, FileSystem.ExFat, "PHOTOS")

		// As a stick of its size is formatted, unless the user says otherwise: FAT32, MBR, the label it has.
		assertEquals(
			FormatPlan(Scheme.Mbr, FileSystem.Fat32, "STICK"),
			planFor(volume, volumes.drives.value.formats),
		)

		// Under way, the window waits: it cannot be closed from under what it started.
		val started = step(asking, BrowserEvent.Drive(DriveAct.Format(stick, plan)))

		assertEquals(Driving(volume, Offer.Format, running = true), started.state.driving)
		assertEquals(
			persistentListOf(Effect.Drive(DriveAct.Format(stick, plan), open = false)),
			started.effects,
		)

		sticks.refusing = "STICK is in use by vlc"

		val failed = started.settled(services)

		assertEquals(
			Driving(volume, Offer.Format, failed = "STICK is in use by vlc"),
			failed.driving,
		)
		assertNull(failed.notice, "said in the window that asked")

		sticks.refusing = null

		val done = after(failed, services, BrowserEvent.Drive(DriveAct.Format(stick, plan)))

		assertNull(done.driving)
		assertEquals(listOf("Root", "PHOTOS"), done.drives().map { it.label })
		assertEquals(
			"exfat",
			done
				.drives()
				.last()
				.known!!
				.fileSystem,
		)
	}

	@Test
	fun aStickFormattedThatThenWillNotMountIsFormatted_TheWindowClosesAndWhatDidNotFollowIsSaid() {
		// Not mounted: what is mounted is not offered to be formatted.
		val (sticks, volumes) = machine(Volume.State.Unmounted)
		val services = services(volumes)
		val explorer = explorer(services)
		val volume = explorer.drives().last().known!!
		val plan = FormatPlan(Scheme.Mbr, FileSystem.ExFat, "PHOTOS")

		sticks.unmountable = "Filesystem type exfat not configured in kernel"

		val done =
			after(
				after(explorer, services, BrowserEvent.AskingDrive(Driving(volume, Offer.Format))),
				services,
				BrowserEvent.Drive(DriveAct.Format(stick, plan)),
			)

		// Not a failure to answer again: answering again would format what is formatted.
		assertNull(done.driving)
		assertEquals(
			Notice.Failed(
				"The drive is formatted, but was not mounted",
				"Filesystem type exfat not configured in kernel",
			),
			done.notice,
		)
		assertEquals(
			Volume.State.Unmounted,
			done
				.drives()
				.last()
				.known!!
				.state,
		)
		assertEquals("PHOTOS", done.drives().last().label)
	}

	@Test
	fun aDrivesRowHasTheIconOfItsKind_AndTheFormatWindowStartsOnlyWithALabelItsFileSystemHolds() {
		val (_, volumes) = machine()
		val services = services(volumes)
		val explorer = explorer(services)
		val events = ArrayList<BrowserEvent>()

		runComposeUiTest {
			var state by mutableStateOf(explorer)

			setContent {
				PrimeTheme {
					FileBrowser(state) {
						events += it
						state = step(state, it).state
					}
				}
			}

			// Taking a drive away is in its menu, not on its row; what it is, the row's icon says.
			assertEquals(0, onAllNodesWithTag("eject:STICK").fetchSemanticsNodes().size)
			assertEquals(
				listOf(Glyph.Drive, Glyph.Removable),
				state.drives().map(::glyphOf).distinct(),
			)
			assertEquals(Glyph.Network, glyphOf(Volume.Kind.Network))

			state =
				step(
					state,
					BrowserEvent.AskingDrive(Driving(state.drives().last().known!!, Offer.Format)),
				).state
			waitForIdle()
			onNodeWithTag("format-warning").assertExists()
			onNodeWithTag("format-start").assertIsEnabled()

			// FAT32 holds eleven bytes: one more, and there is nothing to start.
			onNode(
				hasSetTextAction() and hasAnyAncestor(hasTestTag("format-label")),
			).performTextReplacement("HOLIDAY-2026")
			waitForIdle()
			onNodeWithTag("format-refusal").assertExists()
			onNodeWithTag("format-start").assertIsNotEnabled()
		}
	}

	/** Drawn headless, in both palettes: with `-Pbrowser.screenshots=DIR`, kept there. */
	@Test
	fun theDrivesAndTheirWindowsDraw() {
		val (_, volumes) = machine()
		val services = services(volumes)
		val explorer = explorer(services)
		val volume = explorer.drives().last().known!!
		val hold = volumes.hold(listOf(root.resolve("media/STICK/film.mkv")), "Copying 3 files")
		val held = after(explorer, services, Answer.Placed(sidebar(services)))

		hold.close()

		val drawn =
			mapOf(
				"sidebar" to explorer,
				"sidebar-held" to held,
				"format" to
					after(explorer, services, BrowserEvent.AskingDrive(Driving(volume, Offer.Format))),
				"format-running" to
					explorer.copy(driving = Driving(volume, Offer.Format, running = true)),
				"format-failed" to
					explorer.copy(
						driving =
							Driving(
								volume,
								Offer.Format,
								failed = "STICK is in use by vlc: close what has files open there, and try again",
							),
					),
				"rename" to
					after(explorer, services, BrowserEvent.AskingDrive(Driving(volume, Offer.Rename))),
				"unlock" to
					explorer.copy(
						driving = Driving(volume.copy(state = Volume.State.Locked), Offer.Unlock),
					),
				"refused" to
					explorer.copy(
						notice =
							Notice.Failed(
								"Couldn't safely remove STICK",
								"STICK cannot be safely removed yet: prism is still copying 3 files there",
							),
					),
			)

		for ((name, state) in drawn)
			for ((tone, palette) in listOf("light" to Palette.Light, "dark" to Palette.Dark)) {
				val png = renderedPng(state, 1000, 700, palette, scale = 2f)

				assertTrue(png.size > 20_000, "$name: ${png.size} bytes")
				System.getProperty("browser.screenshots")?.takeIf { it.isNotBlank() }?.let { dir ->
					Files.write(Path.of(dir).createDirectories().resolve("drive-$name-$tone.png"), png)
				}
			}

		assertFalse(drawn.isEmpty())
	}
}
