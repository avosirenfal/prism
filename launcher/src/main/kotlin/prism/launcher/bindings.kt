package prism.launcher

import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.KeyGroup
import prime.keys.Keyboard
import prime.keys.Scope
import prime.keys.defaultChords
import prism.preferences.LauncherPreferences

/*
 * The launcher's keys: each thing it does from the keyboard, and the chords that do it, the user's where they have
 * bound others. They are bindings as the browser's are ([Bindings]), so the same page rebinds them; kept in the
 * launcher's own preferences, each action by its name, written as a chord is shown (`Ctrl+Enter`, `Cmd+Enter` on a Mac).
 */

/**
 * The launcher's window, whose keyboard is always in its field: a key that types a character is the field's, whatever
 * it is bound to.
 */
val LAUNCHER = Scope.Modal("launcher", types = true, said = null)

/** The groups the launcher's actions are listed in. */
object LauncherGroups {
	val Result = KeyGroup("Result")
	val Moving = KeyGroup("Navigation")
	val Launcher = KeyGroup("Launcher")
}

/** Something the launcher does from the keyboard, with the chords that do it until the user says otherwise. */
enum class LauncherAction(
	override val label: String,
	override val group: KeyGroup,
	private vararg val written: String,
) : Bindable {
	Open("Open", LauncherGroups.Result, "Enter"),
	ShowActions("Show actions", LauncherGroups.Result, "Right"),

	// What the row along the top says its key does: the calculator's answer copied.
	Answer("Use the answer", LauncherGroups.Result, "Shift+Enter"),
	Reveal("Show in folder", LauncherGroups.Result, "Primary+Enter"),
	Copy("Copy", LauncherGroups.Result, "Primary+C"),
	CopyPath("Copy path", LauncherGroups.Result, "Primary+Shift+C"),

	// What is typed searched for in an explorer's window, which shows every file found and not the first few.
	ShowResults("Show all results in explorer", LauncherGroups.Result, "Primary+Period"),
	Down("Move down", LauncherGroups.Moving, "Down", "Ctrl+J", "Tab"),
	Up("Move up", LauncherGroups.Moving, "Up", "Ctrl+K", "Shift+Tab"),
	PageDown("Page down", LauncherGroups.Moving, "PageDown"),
	PageUp("Page up", LauncherGroups.Moving, "PageUp"),
	First("Go to first", LauncherGroups.Moving, "Primary+Home"),
	Last("Go to last", LauncherGroups.Moving, "Primary+End"),
	Settings("Settings", LauncherGroups.Launcher, "Primary+P"),
	Dismiss("Clear or close", LauncherGroups.Launcher, "Escape"),
	;

	override val key: String get() = name
	override val scope: Scope get() = LAUNCHER

	/** The chords that do it by default on [keyboard]: a Mac's own where it has them, and these otherwise. */
	override fun defaultsOn(keyboard: Keyboard): List<Chord> {
		val chosen = MAC[this].takeIf { keyboard == Keyboard.Mac } ?: written.toList()

		return defaultChords(name, chosen, keyboard)
	}

	override val defaults: List<Chord> by lazy { defaultsOn(Keyboard.current) }

	private companion object {
		/** Where a Mac's chords are not the others' with Command for Ctrl: ⌘, for the settings, as every Mac application. */
		val MAC: Map<LauncherAction, List<String>> by lazy {
			mapOf(Settings to listOf("Primary+Comma"))
		}
	}
}

/** The launcher's bindings as [preferences] have them: each action's chords written there, or its defaults. */
fun launcherBindings(preferences: LauncherPreferences = LauncherPreferences()): Bindings =
	Bindings.of(LauncherAction.entries, preferences.bindings)

/** What [action] sends the launcher. */
internal fun eventOf(action: LauncherAction, page: Int): LauncherEvent =
	when (action) {
		LauncherAction.Open -> LauncherEvent.Entered
		LauncherAction.ShowActions -> LauncherEvent.MenuOpened()
		LauncherAction.Answer -> LauncherEvent.Answered
		LauncherAction.Reveal -> LauncherEvent.Revealed
		LauncherAction.Copy -> LauncherEvent.Copied
		LauncherAction.CopyPath -> LauncherEvent.CopiedPath
		LauncherAction.ShowResults -> LauncherEvent.ResultsShown
		LauncherAction.Down -> LauncherEvent.Moved(1)
		LauncherAction.Up -> LauncherEvent.Moved(-1)
		LauncherAction.PageDown -> LauncherEvent.Moved(page)
		LauncherAction.PageUp -> LauncherEvent.Moved(-page)
		LauncherAction.First -> LauncherEvent.MovedTo(last = false)
		LauncherAction.Last -> LauncherEvent.MovedTo(last = true)
		LauncherAction.Settings -> LauncherEvent.AskedForSettings
		LauncherAction.Dismiss -> LauncherEvent.Dismissed
	}
