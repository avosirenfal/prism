package prism.browser

import java.nio.file.Path
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import prime.keys.Chord
import prime.keys.Keyboard
import prism.desktop.Place
import prism.preferences.AppKey
import prism.preferences.Builtin
import prism.preferences.Context
import prism.preferences.PickerKind
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Spot

/**
 * Which windows hear each key, and what a window hears where one key is two things': the more particular, and of two
 * as particular, the one bound last; and what binding a key does to what else has it, where both are heard.
 */
class KeymapTest {
	private val gimp = AppKey.of("org.gimp.GIMP")!!
	private val inkscape = AppKey.of("org.inkscape.Inkscape")!!
	private val keyboard = Keyboard.current

	private val downloads = Spot.Folder(Path.of("/home/avery/Downloads"))
	private val art = Spot.Folder(Path.of("/home/avery/Art"))
	private val exports = Spot.Folder(Path.of("/home/avery/Exports"))
	private val scans = Spot.Folder(Path.of("/home/avery/Scans"))
	private val usb = Place("USB", Place.Kind.Drive, Path.of("/media/avery/USB"))

	private fun chord(text: String) = Chord.parse(text, keyboard)!!

	/** The keys [preferences] bind, of a sidebar of [quick] and one drive. */
	private fun keymapOf(
		quick: QuickAccess,
		preferences: Preferences = Preferences.DEFAULT,
	): Keymap =
		Keymap.of(
			preferences.arranging(quick),
			Sidebar(
				quick,
				persistentMapOf<Builtin, Place>().toPersistentMap(),
				persistentListOf(usb),
			),
		)

	private val quick =
		QuickAccess.DEFAULT
			.pinning(downloads, Reach.Pickers)
			.pinning(art, Reach.Program(gimp))
			.pinning(exports, Reach.Picker(PickerKind.Save))
			.pinning(scans, Reach.Picker(PickerKind.Open))

	private fun QuickAccess.keyed(
		spot: Spot,
		reach: Reach,
		vararg keys: String,
	): QuickAccess =
		keying(pins.indexOfFirst { it.spot == spot && it.reach == reach }, keys.toList())

	@Test
	fun eachIsHeardWhereItIsShown_AndAsParticularAsItsWindowsAre() {
		val keymap = keymapOf(quick)

		// An explorer's action in every window, until it is set for pickers; then in the explorer alone, and the
		// rest of what a picker does in every window still.
		val set =
			keymapOf(
				quick,
				Preferences.DEFAULT.copy(
					pickerKeys = persistentMapOf("Back" to persistentListOf("Ctrl+B")),
				),
			)

		assertEquals(Windows.EVERY, keymap.windowsOf(Bound.Acting(Action.Back)))
		assertEquals(Windows.EXPLORER, set.windowsOf(Bound.Acting(Action.Back)))
		assertEquals(Windows.EVERY, set.windowsOf(Bound.Acting(Action.Up)))
		assertEquals(Bound.Acting(Action.Back, pickers = true), set.inPickers(Action.Back))
		assertEquals(Bound.Acting(Action.Up), set.inPickers(Action.Up))
		// What a picker does not do is an explorer's alone.
		assertEquals(Windows.EXPLORER, keymap.windowsOf(Bound.Acting(Action.NewWindow)))
		assertEquals(
			Windows.PICKERS,
			keymap.windowsOf(Bound.Acting(Action.Back, pickers = true)),
		)
		// A pin where it is shown: the trash nowhere a picker is, which shows none.
		assertEquals(Windows.PICKERS, keymap.windowsOf(Bound.Pinned(downloads, Reach.Pickers)))
		assertEquals(
			Windows.EXPLORER,
			keymap.windowsOf(Bound.Pinned(Spot.Own(Builtin.Trash), Reach.Everywhere)),
		)
		assertNull(keymap.windowsOf(Bound.Pinned(Spot.Own(Builtin.Trash), Reach.Pickers)))
		// A drive where the file systems are.
		assertEquals(Windows.EVERY, keymap.windowsOf(Bound.Drive(usb.path)))

		// As particular as a pin for those windows is, for every reach there is.
		for (reach in listOf(
			Reach.Everywhere,
			Reach.Explorer,
			Reach.Pickers,
			Reach.Program(gimp),
			Reach.Picker(PickerKind.Save),
		))
			assertEquals(reach.specificity, Windows.of(reach).specificity, "$reach")

		// Where both are heard: a program's save pickers, of its pickers and every save picker; none, of two kinds.
		assertEquals(
			Windows(explorer = false, pickers = Windows.Pickers(PickerKind.Save, gimp)),
			Windows.of(Reach.Program(gimp)) and Windows.of(Reach.Picker(PickerKind.Save)),
		)
		assertNull(
			Windows.of(
				Reach.Picker(PickerKind.Save),
			) and Windows.of(Reach.Picker(PickerKind.Open)),
		)
		assertNull(Windows.of(Reach.Program(gimp)) and Windows.of(Reach.Program(inkscape)))
		assertNull(Windows.EXPLORER and Windows.PICKERS)
		assertEquals(
			"Save pickers for GIMP",
			Windows(
				false,
				Windows.Pickers(PickerKind.Save, gimp),
			).said {
				"GIMP"
			},
		)
		assertEquals("Explorer and pickers", Windows.EVERY.said())
	}

	@Test
	fun aWindowHearsTheMoreParticular_WhereOneKeyIsTwoThings() {
		val keys =
			quick
				// Ctrl+1 is "List view" in every window, as it comes; bound to a pin for every picker.
				.keyed(downloads, Reach.Pickers, "Ctrl+1")
				// Alt+1 both for GIMP's pickers and for every save picker.
				.keyed(art, Reach.Program(gimp), "Alt+1")
				.keyed(exports, Reach.Picker(PickerKind.Save), "Alt+1")
				// And a drive's.
				.keyingDrive(usb.path, listOf("Ctrl+U"))

		val keymap = keymapOf(keys)

		fun heard(context: Context, key: String): Any? =
			keymap.heardIn(context).let { bindings ->
				bindings.opened(chord(key))?.bound ?: bindings.action(chord(key))
			}

		val gimpSaves = Context.Picker(PickerKind.Save, gimp)
		val gimpOpens = Context.Picker(PickerKind.Open, gimp)
		val inkscapeSaves = Context.Picker(PickerKind.Save, inkscape)

		// In an explorer, the list; in a picker, the pin for every picker, which is more particular.
		assertEquals(Action.ViewList, heard(Context.Explorer, "Ctrl+1"))
		assertEquals(Bound.Pinned(downloads, Reach.Pickers), heard(gimpOpens, "Ctrl+1"))
		// A kind of picker's over a program's: in GIMP's save picker, the save pickers' pin; in its open picker, its own.
		assertEquals(
			Bound.Pinned(exports, Reach.Picker(PickerKind.Save)),
			heard(gimpSaves, "Alt+1"),
		)
		assertEquals(Bound.Pinned(art, Reach.Program(gimp)), heard(gimpOpens, "Alt+1"))
		assertEquals(
			Bound.Pinned(exports, Reach.Picker(PickerKind.Save)),
			heard(inkscapeSaves, "Alt+1"),
		)
		assertNull(heard(Context.Picker(PickerKind.Open, inkscape), "Alt+1"))
		// The drive, wherever the file systems are shown.
		assertEquals(Bound.Drive(usb.path), heard(Context.Explorer, "Ctrl+U"))
		assertEquals(Bound.Drive(usb.path), heard(gimpSaves, "Ctrl+U"))

		// Set for pickers, an action outweighs what is pinned for every window: F5 refreshes a picker, and opens
		// the home folder in the explorer, where the two are as particular and the pin is bound last.
		val own =
			keymapOf(
				QuickAccess.DEFAULT.keyed(Spot.Own(Builtin.Home), Reach.Everywhere, "F5"),
				Preferences.DEFAULT.copy(
					pickerKeys = persistentMapOf("Refresh" to persistentListOf("F5")),
				),
			)

		assertEquals(
			Action.Refresh,
			own.heardIn(gimpSaves).let {
				it.opened(chord("F5"))?.bound
					?: it.action(chord("F5"))
			},
		)
	}

	@Test
	fun whatIsSetForPickersHasItsKeyThere_OverWhatAPickerInherits() {
		val back = Action.Back.defaults.first()
		val gimpSaves = Context.Picker(PickerKind.Save, gimp)

		val keymap =
			keymapOf(
				quick,
				Preferences.DEFAULT.copy(
					pickerKeys = persistentMapOf("Up" to persistentListOf(back.toString())),
				),
			)

		// Back has the key in an explorer, and is a picker's too; in a picker, Up, set there, is what it does.
		assertEquals(Action.Back, keymap.heardIn(Context.Explorer).action(back))
		assertEquals(Action.Up, keymap.heardIn(gimpSaves).action(back))
		assertEquals(listOf(Action.Up), keymap.heardIn(gimpSaves).listings(back))
		// And binding it says so: Up, more particular, is heard in pickers, and Back everywhere else.
		assertEquals(
			listOf(Clash.Overrides(Bound.Acting(Action.Back), back, Windows.PICKERS)),
			keymap.clashes(Bound.Acting(Action.Up, pickers = true), back),
		)
		// Written, the layers are kept as they are: what is set for pickers, apart from an explorer's.
		assertEquals(
			persistentMapOf("Up" to persistentListOf(back.toString())),
			keymap
				.binding(Bound.Acting(Action.Refresh), chord("F6"))
				.applied(Preferences.DEFAULT, keymap)
				.pickerKeys,
		)
	}

	@Test
	fun bindingAKeySaysWhatElseHasItWhereBothAreHeard_AndTakesItFromWhatIsAsParticular() {
		val keys =
			quick
				.keyed(exports, Reach.Picker(PickerKind.Save), "Ctrl+1")
				.keyed(scans, Reach.Picker(PickerKind.Open), "Ctrl+5")
				.keyed(art, Reach.Program(gimp), "Ctrl+6")
		val keymap = keymapOf(keys)
		val downloadsPinned = Bound.Pinned(downloads, Reach.Pickers)

		// Ctrl+1 on the pin for every picker: it outweighs the list in pickers, which keeps it in the explorer; and
		// the save pickers' pin outweighs it in theirs.
		assertEquals(
			setOf(
				Clash.Overrides(Bound.Acting(Action.ViewList), chord("Ctrl+1"), Windows.PICKERS),
				Clash.OverriddenBy(
					Bound.Pinned(exports, Reach.Picker(PickerKind.Save)),
					chord("Ctrl+1"),
					Windows(false, Windows.Pickers(PickerKind.Save)),
				),
			),
			keymap.clashes(downloadsPinned, chord("Ctrl+1")).toSet(),
		)
		// A key the open pickers' pin has is no clash for the save pickers': no window shows both.
		assertEquals(
			emptyList<Clash>(),
			keymap.clashes(Bound.Pinned(exports, Reach.Picker(PickerKind.Save)), chord("Ctrl+5")),
		)
		// GIMP's pin and the save pickers' are both in GIMP's save pickers; and the list, in all of GIMP's.
		assertEquals(
			setOf(
				Clash.Overrides(
					Bound.Acting(Action.ViewList),
					chord("Ctrl+1"),
					Windows(false, Windows.Pickers(app = gimp)),
				),
				Clash.OverriddenBy(
					Bound.Pinned(exports, Reach.Picker(PickerKind.Save)),
					chord("Ctrl+1"),
					Windows(false, Windows.Pickers(PickerKind.Save, gimp)),
				),
			),
			keymap.clashes(Bound.Pinned(art, Reach.Program(gimp)), chord("Ctrl+1")).toSet(),
		)

		// Bound, it is the pin's; what outweighs it, or what it outweighs, keeps the key.
		val bound = keymap.binding(downloadsPinned, chord("Ctrl+1"))

		assertEquals(listOf(chord("Ctrl+1")), bound.keysOf(downloadsPinned))
		assertEquals(
			listOf(chord("Ctrl+1")),
			bound.keysOf(Bound.Pinned(exports, Reach.Picker(PickerKind.Save))),
		)
		assertEquals(Action.ViewList.defaults, bound.keysOf(Bound.Acting(Action.ViewList)))

		// As particular as each other, the one bound takes the key from the other: an explorer's action from a pin
		// for every window, where both are.
		val home = Bound.Pinned(Spot.Own(Builtin.Home), Reach.Everywhere)
		val homeKeyed = keymap.binding(home, chord("Ctrl+H"))

		assertEquals(
			listOf(
				Clash.Replaces(Bound.Acting(Action.ToggleHidden), chord("Ctrl+H"), Windows.EVERY),
			),
			keymap.clashes(home, chord("Ctrl+H")),
		)
		assertEquals(listOf(chord("Ctrl+H")), homeKeyed.keysOf(home))
		assertEquals(emptyList<Chord>(), homeKeyed.keysOf(Bound.Acting(Action.ToggleHidden)))

		// Unbound, it is the action's again in nothing: it was taken, not lent.
		assertEquals(
			emptyList<Chord>(),
			homeKeyed.unbinding(home, chord("Ctrl+H")).keysOf(Bound.Acting(Action.ToggleHidden)),
		)
	}

	@Test
	fun whatChangedIsWrittenIntoThePreferencesAsTheyAreNow_WhateverElseChangedMeanwhile() {
		val keymap = keymapOf(quick)
		val home = Bound.Pinned(Spot.Own(Builtin.Home), Reach.Everywhere)

		val changed =
			keymap
				.binding(
					home,
					chord("Ctrl+H"),
				).binding(Bound.Drive(usb.path), chord("Ctrl+U"))

		// Meanwhile, a folder pinned elsewhere.
		val now =
			Preferences.DEFAULT.arranging(
				quick.pinning(Spot.Folder(Path.of("/srv")), Reach.Everywhere),
			)

		val written = changed.applied(now, since = keymap)
		val pins = written.quickAccess!!.pins

		assertEquals(listOf("Ctrl+H"), pins.single { it.spot == Spot.Own(Builtin.Home) }.keys)
		assertEquals(listOf("Ctrl+U"), written.quickAccess!!.drives[usb.path])
		// The folder pinned meanwhile is still pinned; the action whose key was taken has none, as the file says.
		assertEquals(1, pins.count { it.spot == Spot.Folder(Path.of("/srv")) })
		assertEquals(emptyList<String>(), written.bindings["ToggleHidden"])
		// Nothing changed, nothing is written.
		assertEquals(now, keymap.applied(now, since = keymap))
	}
}
