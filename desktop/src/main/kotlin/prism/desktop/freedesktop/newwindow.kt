package prism.desktop.freedesktop

import java.nio.file.Path
import prism.desktop.Application

/*
 * Opening files in a new window of their application's, rather than in a window it has open. A desktop entry has no
 * key that says how, and an application that keeps one process (Kate, gedit, a browser) hands what a second start of
 * it is given to the first, which opens it in a tab of the window it has. So the words that ask it for a window of its
 * own are found as each application says them:
 *
 * - its desktop entry's action for a new window (`[Desktop Action new-window]`, as gedit's, GNOME Text Editor's,
 *   FeatherPad's, a browser's and Visual Studio Code's have): what that action's command adds to the program, put
 *   before what the files are given as;
 * - failing that, what prism knows of the program ([KNOWN]): Kate's `--new`, Geany's `--new-instance`.
 *
 * An application that says neither (KWrite has no way to be asked) is started as it always is.
 */

/** The words that ask a program for a window of its own, by its name, where its desktop entry does not say them. */
internal val KNOWN: Map<String, List<String>> =
	mapOf(
		// A new Kate process, with a window of its own; Kate's own entry blocks (`-b`), which a new one does not undo.
		"kate" to listOf("--new"),
		"geany" to listOf("--new-instance"),
		"pluma" to listOf("--new-window"),
		"xed" to listOf("--new-window"),
		"gedit" to listOf("--new-window"),
		"gnome-text-editor" to listOf("--new-window"),
		"featherpad" to listOf("--win"),
		"mousepad" to listOf("--opening-mode=window"),
		"code" to listOf("--new-window"),
		"codium" to listOf("--new-window"),
		"subl" to listOf("--new-window"),
		"dolphin" to listOf("--new-window"),
		"nautilus" to listOf("--new-window"),
		"firefox" to listOf("--new-window"),
		"chromium" to listOf("--new-window"),
		"google-chrome" to listOf("--new-window"),
		"eog" to listOf("--new-instance"),
	)

/** The ids an action for a new window has, as entries write it: `new-window`, `new_window`, `NewWindow`. */
private fun isNewWindow(id: String): Boolean =
	id.lowercase().filter { it.isLetter() } == "newwindow"

/** Whether [word] is, or carries, what a command is given the files as: a field code, or Flatpak's marks around one. */
private fun givesFiles(word: String): Boolean =
	word.startsWith("@@") || listOf("%f", "%F", "%u", "%U").any { it in word }

/**
 * The program [command] runs: past `env` and the variables it sets, and, of a Flatpak, the command it is run with or
 * the application it runs; by its name alone.
 */
internal fun programOf(command: List<String>): String? {
	val words =
		command.dropWhile {
			it == "env" || it.endsWith("/env") ||
				('=' in it && !it.startsWith("-"))
		}

	val program =
		words.firstOrNull()?.let { Path.of(it).fileName?.toString() } ?: return null

	return if (program == "flatpak")
		words.firstOrNull { it.startsWith("--command=") }?.removePrefix("--command=")
			?: words
				.drop(
					2,
				).firstOrNull { !it.startsWith("-") }
				?.substringAfterLast('.')
				?.lowercase()
	else
		program
}

/**
 * The words that ask [application] for a window of its own, where it is known how: those its action for a new window
 * adds to the program, or those prism knows of it; none, where neither says.
 */
internal fun newWindowWords(application: Application): List<String>? {
	val own =
		application.actions.firstOrNull { isNewWindow(it.id) }?.let { action ->
			// What the action's command adds, at its end, to the words the application's has.
			action.command
				.takeLastWhile { it !in application.command }
				.filterNot(::givesFiles)
				.takeIf { it.isNotEmpty() }
		}

	return own
		?: KNOWN[programOf(application.command)]
		?: KNOWN[
			application.id
				.removeSuffix(".desktop")
				.substringAfterLast('.')
				.lowercase(),
		]
}

/**
 * [application]'s command, asking for a window of its own: the words for it ([newWindowWords]) put before what the
 * files are given as, or at its end where they are given as nothing; none, where it is not known how.
 */
internal fun inNewWindow(application: Application): List<String>? {
	val words = newWindowWords(application) ?: return null
	val command = application.command
	val at = command.indexOfFirst(::givesFiles).takeIf { it >= 0 } ?: command.size

	return command.take(at) + words + command.drop(at)
}
