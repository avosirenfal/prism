package prism.preferences

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import prime.platform.OwnFolders
import prime.stored.JsonFormat
import prime.stored.Loaded
import prime.stored.OnDisk
import prime.stored.Parsed
import prime.stored.Stored
import prism.shared.PROGRAM

/*
 * Where the preferences are kept, and how a change reaches every window. They are a value kept in a file
 * (prime.stored.Stored): the store holds what they are now as a state every window collects, and a change is made
 * through the store alone, which reads the file as it is, makes the change to that, writes it whole, and hands it
 * to every window. No window reads the file, and nothing reads it again because it changed. A process has one
 * store of the file, read once as it starts; a file changed by hand while prism runs is as it was written the next
 * time prism starts.
 */

/** The preferences, as every window reads them, and the one way to change them. */
typealias PreferenceStore = Stored<Preferences>

/** What the preferences are now, and each thing they become. */
val PreferenceStore.preferences: StateFlow<Preferences> get() = value

/** Preferences held in memory alone: a picker or an explorer run without a file, and the tests. */
@Suppress("FunctionName")
fun MemoryPreferences(initial: Preferences = Preferences.DEFAULT): PreferenceStore =
	Stored.inMemory(initial)

/**
 * The preferences as a file: JSON, every setting written, defaults too, so the file shows what can be set, and read
 * leniently (a setting it does not know is left alone). A file that does not read as preferences is every default
 * meanwhile, and is kept beside itself (`.unreadable`) before anything is written over it.
 */
object PreferenceFormat :
	JsonFormat<Preferences>(Preferences.serializer(), Preferences.DEFAULT, SHOWN, ::current)

/**
 * [read] as this version writes it, where an older one wrote it otherwise. The font of the list of files was
 * `typography.listing`; it is `typography.content`, as the libraries prism is built on call the part of a window
 * that is what the window is about.
 */
private fun current(read: JsonElement): JsonElement {
	val typography = (read as? JsonObject)?.get("typography") as? JsonObject ?: return read
	val listing =
		typography["listing"]?.takeUnless { "content" in typography } ?: return read

	return JsonObject(
		read + ("typography" to JsonObject(typography - "listing" + ("content" to listing))),
	)
}

/** The preferences' file. */
object PreferenceFile {
	/**
	 * The preferences in [file], held, and kept there as they change. Where the file is not there yet, or leaves out
	 * a setting, it is written now, every setting in it, defaults too ([JsonFormat.open]): so that what can be set is
	 * there to be seen and changed by hand from the first.
	 */
	fun open(file: Path = defaultFile()): PreferenceStore = PreferenceFormat.open(file)

	/**
	 * `preferences.json` in prism's folder for what the user sets ([OwnFolders.config]): `$XDG_CONFIG_HOME/prism` on
	 * Linux, `~/Library/Application Support/prism` on macOS.
	 */
	fun defaultFile(): Path =
		OwnFolders
			.of(PROGRAM)
			.config.path
			.resolve("preferences.json")

	/** What [file] says, read now: for looking at one that no store here holds. */
	fun read(file: Path): Loaded<Preferences> = OnDisk(file, PreferenceFormat).read()
}
