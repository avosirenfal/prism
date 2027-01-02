package prism.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runComposeUiTest
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeBytes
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
import prism.desktop.Holding
import prism.desktop.Managing
import prism.desktop.Offer
import prism.desktop.Place
import prism.desktop.Places
import prism.desktop.Pressing
import prism.desktop.Removal
import prism.desktop.Scheme
import prism.desktop.Volume
import prism.desktop.VolumeBackend
import prism.desktop.VolumeKey
import prism.desktop.Working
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
				is DriveAct.Unlock, is DriveAct.Lock, is DriveAct.TakeOwnership -> DriveOutcome.Done()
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
				"Unmount",
				"Safely remove",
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
	fun aDriveWhoseTopFolderIsAnothersHasTakeOwnershipInItsMenu() {
		val at = root.resolve("media/STICK").createDirectories()
		val (_, volumes) = machine(Volume.State.Mounted(at, Volume.Writing.Anothers))
		val explorer = explorer(services(volumes))
		val items = contextMenuOf(explorer, Target.Sidebar(explorer.drives().last())).items()

		assertEquals(
			BrowserEvent.Drive(DriveAct.TakeOwnership(stick)),
			items.single { it.label == "Take ownership" }.action,
		)
	}

	@Test
	fun whileprismIsAtWorkOnADrive_ItIsStillAskedToLeave_AndEachEntryIsHiddenByThePreferencesLikeAnyOther() {
		val (_, volumes) = machine()
		val services = services(volumes)
		val hold = volumes.hold(listOf(root.resolve("media/STICK/film.mkv")), "Copy")
		val held = after(explorer(services), services, Answer.Placed(sidebar(services)))
		val offered = contextMenuOf(held, Target.Sidebar(held.drives().last())).items()

		// Nothing is greyed for it: asked to leave, the window that waits for the work opens, and says what it is.
		assertEquals(emptyList<String>(), offered.filterNot { it.enabled }.map { it.label })
		assertEquals(
			listOf(Working("Copy")),
			held
				.drives()
				.last()
				.known!!
				.held,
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
				"builtin.own-drive",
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

	/** [asked] of [volumes] on a thread of its own, as a window that waits asks it. */
	private fun asking(volumes: GatedVolumes, act: DriveAct, pressing: Pressing) =
		CompletableFuture.supplyAsync { runBlocking { volumes.perform(act, pressing) } }

	/** Waits until nothing new is begun under [at]: until a volume there is waiting to leave. */
	private fun untilLeaving(volumes: GatedVolumes, at: Path): Holding {
		repeat(1000) {
			when (val hold = volumes.hold(listOf(at), "Looking")) {
				is Holding.Refused -> return hold
				is Holding.Held -> hold.close()
			}
			Thread.sleep(10)
		}

		error("nothing came to wait for $at")
	}

	@Test
	fun aStickPrismIsAtWorkOnWaitsToLeave_AndTheWindowSaysSo_UntilItHasLeftOrIsToldToStayOrToStopTheWork() {
		val (sticks, volumes) = machine()
		val at = root.resolve("media/STICK")
		val copying = volumes.hold(listOf(at.resolve("film.mkv")), "Copy") as Holding.Held
		val explorer = explorer(services(volumes))
		val remove = DriveAct.Remove(stick)

		// Asked for from its menu, it is asked whether it may: it may not, and the answer is what is under way, and
		// how much is left of it as the work last said.
		copying.tell(3)

		val asked = step(explorer, BrowserEvent.Drive(remove))
		val busy = runBlocking { volumes.perform(remove) }

		assertEquals(listOf<Effect>(Effect.Drive(remove, false, Pressing.Ask)), asked.effects)
		assertEquals(DriveOutcome.Busy(persistentListOf(Working("Copy", 3))), busy)
		assertEquals(emptyList<DriveAct>(), sticks.asked)
		copying.tell(2)
		assertEquals(
			listOf(Working("Copy", 2)),
			volumes.drives.value
				.volume(stick)!!
				.held,
		)
		assertEquals("Copy is in progress. 2 items remaining.", saidOf(Working("Copy", 2)))
		assertEquals("Copy is in progress. 1 item remaining.", saidOf(Working("Copy", 1)))
		assertEquals(
			"Thumbnail generation is in progress.",
			saidOf(Working("Thumbnail generation")),
		)

		// So the window that waits opens, and the stick is asked again, to leave once the work is done.
		val waiting = step(asked.state, Answer.Drove(remove, busy, false))

		assertEquals(Leaving.Phase.Waiting, waiting.state.leaving?.phase)
		assertEquals(
			listOf<Effect>(Effect.Drive(remove, false, Pressing.Wait)),
			waiting.effects,
		)
		assertNull(waiting.state.notice)

		// While it waits nothing new is begun on it, not so much as a thumbnail; and it does not leave.
		val waited = asking(volumes, remove, Pressing.Wait)

		assertEquals(
			Holding.Refused("STICK is about to be taken away"),
			untilLeaving(volumes, at),
		)
		assertEquals(
			Holding.Refused("STICK is about to be taken away"),
			volumes.hold(listOf(at), "Thumbnail generation"),
		)
		assertFalse(waited.isDone)

		// The work over, it leaves by itself; and the window says that it has, until it is closed.
		copying.close()
		assertEquals(DriveOutcome.Done(), waited.get(10, TimeUnit.SECONDS))
		assertEquals(listOf<DriveAct>(remove), sticks.asked)

		val left = step(waiting.state, Answer.Drove(remove, DriveOutcome.Done(), false))

		assertEquals(Leaving.Phase.Left, left.state.leaving?.phase)
		assertEquals(
			Step(left.state.copy(leaving = null)),
			step(left.state, BrowserEvent.Stayed),
		)

		// Closed while it waits, the stick is told to stay.
		val stayed = step(waiting.state, BrowserEvent.Stayed)

		assertNull(stayed.state.leaving)
		assertEquals(listOf<Effect>(Effect.Stay(stick)), stayed.effects)

		// Told to stop the work, it is asked so, and what waited is what answers: the window says the work was
		// stopped once it has gone, and is not closed by the asking being answered as nothing more to do.
		val forcing = step(waiting.state, BrowserEvent.Drive(remove, pressing = Pressing.Force))

		assertEquals(Leaving.Phase.Forcing, forcing.state.leaving?.phase)
		assertEquals(
			listOf<Effect>(Effect.Drive(remove, false, Pressing.Force)),
			forcing.effects,
		)
		assertEquals(
			Leaving.Phase.Forcing,
			step(
				forcing.state,
				Answer.Drove(remove, DriveOutcome.Dismissed, false),
			).state.leaving?.phase,
		)
		assertEquals(
			Leaving.Phase.Stopped,
			step(
				forcing.state,
				Answer.Drove(remove, DriveOutcome.Done(), false),
			).state.leaving?.phase,
		)
		// Closed while the work is stopping, the stick stays all the same.
		assertEquals(
			listOf<Effect>(Effect.Stay(stick)),
			step(forcing.state, BrowserEvent.Stayed).effects,
		)
	}

	@Test
	fun aStickToldToStayIsWorkedOnAgain_AndOneForcedStopsTheWorkAndLeavesOnlyOnceItHasStopped() {
		val (sticks, volumes) = machine()
		val at = root.resolve("media/STICK")
		val remove = DriveAct.Remove(stick)

		// A thumbnail being made is asked about as anything is.
		volumes.hold(listOf(at.resolve("photo.jpg")), "Thumbnail generation").use {
			assertEquals(
				DriveOutcome.Busy(persistentListOf(Working("Thumbnail generation"))),
				runBlocking { volumes.perform(DriveAct.Unmount(stick)) },
			)
		}

		// Told to stay while it waits for a copy, what waited is answered as taken back, and work begins on it again.
		val stops = AtomicInteger(0)
		val copying =
			volumes.hold(listOf(at.resolve("film.mkv")), "Copy") {
				stops.incrementAndGet()
			}
		val waited = asking(volumes, remove, Pressing.Wait)

		untilLeaving(volumes, at)
		volumes.stay(stick)
		assertEquals(DriveOutcome.Dismissed, waited.get(10, TimeUnit.SECONDS))
		volumes.hold(listOf(at), "Copy").let {
			assertTrue(it is Holding.Held)
			it.close()
		}
		assertEquals(emptyList<DriveAct>(), sticks.asked)
		assertEquals(0, stops.get())

		// Forced, the copy is told to stop, and the stick is not asked to go until it has: nothing leaves from under
		// work that is still writing.
		val forced = asking(volumes, remove, Pressing.Force)

		untilLeaving(volumes, at)
		assertEquals(1, stops.get())
		assertFalse(forced.isDone)
		assertEquals(emptyList<DriveAct>(), sticks.asked)
		copying.close()
		assertEquals(DriveOutcome.Done(), forced.get(10, TimeUnit.SECONDS))
		assertEquals(listOf<DriveAct>(remove), sticks.asked)

		// Forced while something already waits for it, the work is told to stop and the one that waited takes it away.
		val again = machine()
		val writing =
			again.second.hold(listOf(at.resolve("film.mkv")), "Copy") {
				stops.incrementAndGet()
			}
		val waits = asking(again.second, remove, Pressing.Wait)

		untilLeaving(again.second, at)
		assertEquals(
			DriveOutcome.Dismissed,
			runBlocking {
				again.second.perform(remove, Pressing.Force)
			},
		)
		assertEquals(2, stops.get())
		assertFalse(waits.isDone)
		writing.close()
		assertEquals(DriveOutcome.Done(), waits.get(10, TimeUnit.SECONDS))
		assertEquals(listOf<DriveAct>(remove), again.first.asked)
	}

	@Test
	fun aCopySaysHowManyFilesAreLeftToWhoeverWaitsForTheStick_AndForcedItIsStoppedBeforeTheStickGoes() {
		val (sticks, volumes) = machine()
		val services = services(volumes)
		val at = root.resolve("media/STICK")
		val sources =
			(1..3).map {
				root.resolve("$it.bin").also { file ->
					file.writeBytes(ByteArray(4000))
				}
			}
		val copy = Change.Copy(sources.toPersistentList(), at)

		fun held() =
			volumes.drives.value
				.volume(stick)!!
				.held

		// As each file is begun, what holds the stick says how many are still to arrive.
		val seen = ArrayList<List<Working>>()
		val watching = Watching { _, _ -> seen += held() }

		runBlocking { services.answer(Effect.Make(copy), watching.stop, watching) }
		assertEquals(
			listOf(3, 2, 1),
			seen.flatten().mapNotNull { it.left }.distinct(),
		)
		assertEquals(setOf("Copy"), seen.flatten().map { it.what }.toSet())
		assertEquals(emptyList<Working>(), held())
		assertEquals(
			listOf("1.bin", "2.bin", "3.bin"),
			at
				.listDirectoryEntries()
				.map {
					it.name
				}.sorted(),
		)

		// Forced as the second file is come to, the copy is stopped where it stands, and only then is the stick
		// asked to go: what was being copied is not left half there.
		val into = at.resolve("more").createDirectories()
		val forced = ArrayList<CompletableFuture<DriveOutcome>>()

		val stopping =
			Watching { progress, _ ->
				if ((progress as? Progress.Carried)?.left == 2 && forced.isEmpty()) {
					forced += asking(volumes, DriveAct.Remove(stick), Pressing.Force)
					untilLeaving(volumes, at)
					assertEquals(emptyList<DriveAct>(), sticks.asked)
				}
			}

		val made =
			runBlocking {
				services.answer(
					Effect.Make(Change.Copy(sources.toPersistentList(), into)),
					stopping.stop,
					stopping,
				)
			}

		assertTrue(stopping.stop.asked)
		assertTrue((made as Answer.Changed).result is ChangeResult.Partly, "${made.result}")
		assertEquals(DriveOutcome.Done(), forced.single().get(10, TimeUnit.SECONDS))
		assertEquals(listOf<DriveAct>(DriveAct.Remove(stick)), sticks.asked)
		assertEquals(listOf("1.bin"), into.listDirectoryEntries().map { it.name })
	}

	@Test
	fun theWindowThatWaitsHasTheKeyboardOnCancel_AndItsRedButtonCountsDownBeforeItCanBePressed() {
		val (_, volumes) = machine()
		val services = services(volumes)

		val copying =
			volumes.hold(
				listOf(root.resolve("media/STICK/film.mkv")),
				"Copy",
			) as Holding.Held

		val remove = DriveAct.Remove(stick)
		val events = ArrayList<BrowserEvent>()

		copying.tell(3)

		val explorer = after(explorer(services), services, Answer.Placed(sidebar(services)))

		runComposeUiTest {
			mainClock.autoAdvance = false

			setContent {
				PrimeTheme {
					FileBrowser(
						explorer.copy(leaving = Leaving(explorer.drives().last().known!!, remove)),
					) { events += it }
				}
			}
			mainClock.advanceTimeBy(500)

			onNodeWithTag(
				"leaving-doing",
			).assertTextEquals("Copy is in progress. 3 items remaining.")
			onNodeWithText("Waiting to safely remove").assertExists()
			onNodeWithText(
				"STICK will be safely removed when complete. " +
					"Interruption may leave the drive or its files in an invalid state.",
			).assertExists()
			onNodeWithTag("leaving-cancel").assertIsFocused()
			onNodeWithTag("leaving-force").assertIsNotEnabled().assertTextEquals("3")

			mainClock.advanceTimeBy(FORCE_AFTER_SECONDS * 1000L)
			onNodeWithTag(
				"leaving-force",
			).assertIsEnabled().assertTextEquals("Force remove").performClick()
			mainClock.advanceTimeBy(100)
			assertEquals(
				listOf<BrowserEvent>(BrowserEvent.Drive(remove, pressing = Pressing.Force)),
				events,
			)
		}
		copying.close()

		for ((leaving, title, body) in listOf(
			Triple(
				Leaving(explorer.drives().last().known!!, remove, Leaving.Phase.Left),
				"STICK may be safely removed.",
				"All operations complete.",
			),
			Triple(
				Leaving(
					explorer.drives().last().known!!,
					DriveAct.Unmount(stick),
					Leaving.Phase.Stopped,
				),
				"STICK was unmounted safely.",
				"Operations cancelled.",
			),
			// Told to stop, it says what is stopping, as long as anything is.
			Triple(
				Leaving(explorer.drives().last().known!!, remove, Leaving.Phase.Forcing),
				"Waiting to safely remove",
				"Stopping copy…",
			),
		))
			runComposeUiTest {
				mainClock.autoAdvance = false
				setContent { PrimeTheme { FileBrowser(explorer.copy(leaving = leaving)) {} } }
				mainClock.advanceTimeBy(500)
				onNodeWithText(title).assertExists()
				onNodeWithText(body).assertExists()
				if (leaving.phase.gone)
					onNodeWithTag("leaving-force").assertDoesNotExist()
			}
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

		val hold =
			volumes.hold(
				listOf(root.resolve("media/STICK/film.mkv")),
				"Copy",
			) as Holding.Held

		hold.tell(3)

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
								"STICK is in use by vlc: close what has files open there, and try again",
							),
					),
				"leaving" to
					held.copy(
						leaving = Leaving(held.drives().last().known!!, DriveAct.Remove(stick)),
					),
				"leaving-left" to
					explorer.copy(
						leaving = Leaving(volume, DriveAct.Remove(stick), Leaving.Phase.Left),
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
