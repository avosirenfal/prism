package prism.desktop.freedesktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import prism.desktop.Application
import prism.desktop.ApplicationAction
import prism.desktop.Launched

/** How an application is asked to open files in a new window of its own (newwindow.kt), as its desktop entry says it. */
class NewWindowTest {
	@TempDir
	lateinit var root: Path

	private fun application(
		id: String,
		command: String,
		vararg actions: Pair<String, String>,
	) = Application(
		id,
		id.removeSuffix(".desktop"),
		persistentSetOf(),
		Exec.split(command)!!.toPersistentList(),
		inTerminal = false,
		actions =
			actions
				.map { (action, exec) ->
					ApplicationAction(action, action, Exec.split(exec)!!.toPersistentList())
				}.toPersistentList(),
	)

	// As the desktop entries of Ubuntu's packages have them.
	private val gedit =
		application(
			"org.gnome.gedit.desktop",
			"gedit %U",
			"new-window" to "gedit --new-window",
			"new-document" to "gedit --new-document",
		)
	private val kate = application("org.kde.kate.desktop", "kate -b %U")
	private val kwrite = application("org.kde.kwrite.desktop", "kwrite %U")
	private val featherpad =
		application(
			"featherpad.desktop",
			"featherpad %U",
			"new-window" to "featherpad --win",
			"standalone-window" to "featherpad --standalone",
		)

	@Test
	fun theWordsAreTheEntrysOwnForANewWindow_OrWhatPrismKnowsOfTheProgram_OrNone() {
		assertEquals(listOf("--new-window"), newWindowWords(gedit))
		assertEquals(listOf("--win"), newWindowWords(featherpad))
		// Kate's entry says nothing, and Kate starts a process of its own, with its own window, when asked.
		assertEquals(listOf("--new"), newWindowWords(kate))
		// KWrite cannot be asked: it opens in the window it has.
		assertNull(newWindowWords(kwrite))
		// An action of another name, however its words read, is not one.
		assertNull(
			newWindowWords(
				application(
					"x.desktop",
					"x %F",
					"new-document" to "x --new-window",
				),
			),
		)
		assertEquals(
			listOf("--new-window"),
			newWindowWords(application("y.desktop", "y %F", "NewWindow" to "y --new-window")),
		)
	}

	@Test
	fun theWordsGoBeforeWhatTheFilesAreGivenAs() {
		assertEquals(listOf("gedit", "--new-window", "%U"), inNewWindow(gedit))
		assertEquals(listOf("kate", "-b", "--new", "%U"), inNewWindow(kate))
		assertNull(inNewWindow(kwrite))

		// A Flatpak's: past the command it is run with, and before the marks Flatpak puts around the files.
		val flatpak =
			application(
				"org.gnome.gedit.desktop",
				"$FLATPAK --command=gedit --file-forwarding " +
					"org.gnome.gedit @@u %U @@",
				"new-window" to
					"$FLATPAK --command=gedit org.gnome.gedit --new-window",
			)

		assertEquals(
			Exec.split(
				"$FLATPAK --command=gedit --file-forwarding " +
					"org.gnome.gedit --new-window @@u %U @@",
			),
			inNewWindow(flatpak),
		)
		// A Flatpak of Kate's, which says nothing: known by the command it runs.
		assertEquals(
			listOf("--new"),
			newWindowWords(
				application(
					"org.kde.kate.desktop",
					"$FLATPAK --command=kate --file-forwarding " +
						"org.kde.kate -b @@u %U @@",
				),
			),
		)
		// Run through `env`: the program after it.
		assertEquals("kate", programOf(Exec.split("env LANG=C kate %U")!!))
	}

	@Test
	fun aLauncherAskedForANewWindowStartsTheApplicationSo_AndOnlyThen() {
		val bin = Files.createDirectories(root.resolve("bin"))

		for (name in listOf("kate", "kwrite"))
			bin
				.resolve(name)
				.also { it.writeText("#!/bin/sh\n") }
				.toFile()
				.setExecutable(true)

		val started = ArrayList<List<String>>()

		val launcher =
			DetachedLauncher(
				Xdg(mapOf("PATH" to bin.toString()).toPersistentMap(), root),
			) { command, _, _ ->
				started += command
				Launched.Started(command.last())
			}

		val file = root.resolve("notes.txt")
		// What `%U` gives: the file as a URI.
		val given = file.toUri().toString()

		launcher.launch(kate, listOf(file), newWindow = true)
		launcher.launch(kate, listOf(file))
		launcher.launch(kwrite, listOf(file), newWindow = true)

		assertEquals(
			listOf(
				listOf("kate", "-b", "--new", given),
				listOf("kate", "-b", given),
				listOf("kwrite", given),
			),
			started,
		)
		assertTrue(launcher.opensNewWindows(kate))
		assertFalse(launcher.opensNewWindows(kwrite))
	}

	private companion object {
		/** How a Flatpak's desktop entry runs it. */
		const val FLATPAK = "/usr/bin/flatpak run --branch=stable --arch=x86_64"
	}
}
