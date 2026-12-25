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
import prime.stored.Format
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
object PreferenceFormat : Format<Preferences> {
	private val json =
		Json {
			prettyPrint = true
			encodeDefaults = true
			ignoreUnknownKeys = true
		}

	override val none: Preferences get() = Preferences.DEFAULT

	override fun read(bytes: ByteArray): Parsed<Preferences> =
		try {
			Loaded.Read(
				json.decodeFromJsonElement(
					Preferences.serializer(),
					current(json.parseToJsonElement(bytes.toString(Charsets.UTF_8))),
				),
			)
		} catch (wrong: SerializationException) {
			Loaded.Unreadable(wrong.message ?: wrong.toString())
		} catch (wrong: IllegalArgumentException) {
			Loaded.Unreadable(wrong.message ?: wrong.toString())
		}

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

	/**
	 * Whether [bytes] leave out anything the file of what they say would have ([written]): a setting this version has
	 * that the version that wrote them did not, or a file written by hand that leaves out what it does not change.
	 * Every object of what would be written is looked at, inside one another; text that is no JSON object lacks all.
	 */
	fun lacksAny(bytes: ByteArray): Boolean {
		val read = read(bytes) as? Loaded.Read ?: return false

		fun lacks(whole: JsonElement, had: JsonElement?): Boolean =
			when (whole) {
				is JsonObject ->
					had !is JsonObject ||
						whole.any { (key, value) -> key !in had || lacks(value, had[key]) }
				else -> false
			}

		return try {
			lacks(
				json.encodeToJsonElement(Preferences.serializer(), read.value),
				json.parseToJsonElement(bytes.toString(Charsets.UTF_8)),
			)
		} catch (wrong: SerializationException) {
			false
		}
	}

	override fun written(value: Preferences): ByteArray =
		(
			json.encodeToString(
				Preferences.serializer(),
				value,
			) + "\n"
		).toByteArray(Charsets.UTF_8)
}

/** The preferences' file. */
object PreferenceFile {
	/**
	 * The preferences in [file], held, and kept there as they change. Where the file is not there yet, or leaves out
	 * a setting ([PreferenceFormat.lacksAny]), it is written now, every setting in it, defaults too: so that what can
	 * be set is there to be seen and changed by hand from the first. A file that cannot be read is left as it is until
	 * something is changed, and one that cannot be written is only held.
	 */
	fun open(file: Path = defaultFile()): PreferenceStore =
		Stored.of(file, PreferenceFormat).also { store ->
			val complete =
				store.problem != null ||
					try {
						Files.exists(file) && !PreferenceFormat.lacksAny(Files.readAllBytes(file))
					} catch (unread: IOException) {
						true
					}

			if (!complete)
				try {
					store.update { this }
				} catch (unwritten: IOException) {
					// Held, and written with the first change, where it can be by then.
				}
		}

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
