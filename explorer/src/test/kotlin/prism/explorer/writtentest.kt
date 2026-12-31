package prism.explorer

import java.nio.file.Path
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import prime.appearance.Theme
import prime.ui.ScrollSpeed
import prime.ui.TextPart
import prime.window.ScrollDirection
import prism.desktop.TerminalChoice
import prism.preferences.Builtin
import prism.preferences.DateFormat
import prism.preferences.EditorSpec
import prism.preferences.Fold
import prism.preferences.JumpPause
import prism.preferences.ListingKind
import prism.preferences.Look
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.RecentSection
import prism.preferences.Role
import prism.preferences.Rows
import prism.preferences.SidebarCollapse
import prism.preferences.Spot
import prism.preferences.ThemeName
import prism.preferences.WindowKind

/**
 * How a window of settings writes the preferences (written.kt), held to every setting there is: each one changed in
 * the window is written, each changed elsewhere meanwhile is kept, and a setting added to the preferences and left
 * out of either is found here, by its name.
 */
class WrittenTest {
	private val default = Preferences.DEFAULT

	/** Every setting, by the name the file writes it under, changed from what it is by default. */
	private val changes: Map<String, Preferences.() -> Preferences> =
		mapOf(
			// Of quick access a window of settings changes the keys alone.
			"quickAccess" to {
				arranging(
					QuickAccess.DEFAULT.let {
						it.keying(
							it.pins.indexOfFirst { pin -> pin.spot == Spot.Own(Builtin.Home) },
							listOf("F7"),
						)
					},
				)
			},
			"pinned" to { copy(pinned = listOf(Path.of("/home/avery/Music"))) },
			"bindings" to {
				copy(
					bindings = persistentMapOf("Refresh" to persistentListOf("F6")),
				)
			},
			"pickerKeys" to {
				copy(pickerKeys = persistentMapOf("Up" to persistentListOf("Ctrl+U")))
			},
			"pickerBindings" to { copy(pickerBindings = persistentMapOf()) },
			"terminal" to { copy(terminal = TerminalChoice.Named("kitty")) },
			"actions" to { copy(actions = persistentListOf(JsonPrimitive("an action"))) },
			"places" to { copy(places = persistentListOf(JsonPrimitive("a place"))) },
			"textSearches" to { copy(textSearches = persistentListOf(JsonPrimitive("a search"))) },
			"editor" to { copy(editor = EditorSpec.Named("vim")) },
			"disabled" to { copy(disabled = persistentSetOf("builtin.copy-path")) },
			"menu" to { copy(menu = menu.copy(hidden = persistentListOf("builtin.copy-path"))) },
			"listings" to {
				copy(listings = listings.looking(Role.Picker, ListingKind.Folder, Look()))
			},
			"typography" to { copy(typography = typography.stepped(TextPart.General, 1)) },
			"rows" to { copy(rows = Rows.Compact) },
			"scales" to
				{ copy(scales = scales.copy(explorer = 1.5f, picker = 1.25f, sidebar = 2f)) },
			"dates" to { copy(dates = DateFormat.Iso) },
			"theme" to { copy(theme = Theme.Dark) },
			"themes" to { copy(themes = themes.copy(dark = ThemeName("Dusk"))) },
			"sidebarCollapse" to { copy(sidebarCollapse = SidebarCollapse.Narrower(640)) },
			"compactActions" to { copy(compactActions = true) },
			"clipMarks" to { copy(clipMarks = clipMarks.copy(cutFades = false)) },
			"titlebar" to { copy(titlebar = false) },
			"scrolling" to { copy(scrolling = ScrollDirection.Reversed) },
			"scrollSpeed" to { copy(scrollSpeed = ScrollSpeed.ALL.last()) },
			"jumpPause" to { copy(jumpPause = JumpPause.ALL.last()) },
			"launcher" to { copy(launcher = launcher.copy(rounded = false)) },
			"aliases" to { copy(aliases = persistentMapOf("music" to "ext:flac")) },
			"recentsCollapsed" to
				{ copy(recentsCollapsed = persistentSetOf(RecentSection.Relevant)) },
			"recentsView" to { copy(recentsView = recentsView.copy(tabbed = false)) },
			"linux" to { copy(linux = linux.copy(newInstance = false)) },
			"thumbnails" to { copy(thumbnails = false) },
			"recentsHidden" to { copy(recentsHidden = persistentSetOf("/home/avery/notes.txt")) },
			"sidebarShown" to { copy(sidebarShown = sidebarShown.with(Role.Picker, false)) },
			"sidebarFolded" to
				{ copy(sidebarFolded = persistentSetOf(Fold.Filesystems(Role.Explorer))) },
			"drives" to { copy(drives = drives.hiding("uuid:1234", true)) },
			"excluding" to { copy(excluding = excluding.copy(off = persistentSetOf("caches"))) },
			"indexing" to { copy(indexing = indexing.copy(watch = false)) },
			"thumbnailing" to
				{ copy(thumbnailing = thumbnailing.copy(folder = "/mnt/thumbnails")) },
		)

	@OptIn(ExperimentalSerializationApi::class)
	@Test
	fun everySettingChangedInAWindowIsWritten_AndEveryOneChangedElsewhereMeanwhileIsKept() {
		// A setting added to the preferences is added here, or this says which was not.
		assertEquals(
			Preferences
				.serializer()
				.descriptor.elementNames
				.toSet(),
			changes.keys,
		)

		changes.forEach { (name, change) ->
			val changed = default.change()

			assertNotEquals(default, changed, name)
			// Changed in the window: written, over the preferences as they were, and as they are by then.
			assertEquals(changed, changed.over(default, default), name)
			// Changed elsewhere, and not in the window: kept.
			assertEquals(changed, default.over(default, changed), name)
			// What the window opened on, and left alone, is no change to write, whatever it was.
			assertEquals(default, changed.over(changed, default), name)
		}
	}

	@Test
	fun whatWasChangedInTheWindowAndWhatWasChangedElsewhereAreBothWritten() {
		val names = changes.keys.toList()

		// Each setting changed in the window beside another changed elsewhere meanwhile: both stand.
		names.zip(names.drop(1) + names.take(1)).forEach { (here, elsewhere) ->
			val edited = default.let(changes.getValue(here))
			val current = default.let(changes.getValue(elsewhere))

			assertEquals(
				current.let(changes.getValue(here)),
				edited.over(default, current),
				"$here here, $elsewhere elsewhere",
			)
		}
	}

	@Test
	fun theOtherWindowsSizesAreNeverAWindowOfSettingsToWrite() {
		val zoomed = default.copy(scales = default.scales.with(WindowKind.Properties, 1.5f))
		val edited = default.copy(scales = default.scales.copy(sidebar = 1.25f))

		// The sidebar's size set here, a window zoomed meanwhile: each is kept.
		assertEquals(
			zoomed.scales.copy(sidebar = 1.25f),
			edited.over(default, zoomed).scales,
		)
		// And a size of another window's the window of settings happens to hold is not what is written.
		assertEquals(default.scales, zoomed.over(default, default).scales)
	}
}
