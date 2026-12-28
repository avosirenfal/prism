package prism.preferences

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import prime.appearance.Tone
import prime.platform.OwnFolders
import prime.ui.Palette
import prime.ui.reading
import prime.ui.written
import prism.shared.PROGRAM

/*
 * The themes windows are drawn in: prism's own two, light and dark, which are never changed, and those the user
 * makes of them, each a whole palette under a name. The preferences say which theme is drawn where the desktop is
 * light and which where it is dark ([ToneThemes]), by name; a theme the user made is a file of its own beside the
 * preferences (`themes/<name>.json`), named for the theme, so one is shared by copying its file and removed by
 * deleting it.
 */

/**
 * What a theme is called, which is what its file is named: letters, digits, spaces and `-_.`, so that it is a
 * file's name wherever prism runs. Two that differ only by case are the same theme, as they are the same file on
 * some disks.
 */
@Serializable
@JvmInline
value class ThemeName(
	val name: String,
) {
	/** Whether this is one of prism's own, which cannot be changed. */
	val builtIn: Boolean get() = BUILT_IN.any { same(it) }

	fun same(other: ThemeName): Boolean = name.equals(other.name, ignoreCase = true)

	/** What stops a theme the user makes being called this, where anything does. */
	fun unfit(others: Iterable<ThemeName>): String? =
		when {
			name.isBlank() -> "A theme needs a name."
			name.length > LONGEST -> "A theme's name is at most $LONGEST characters."
			name != name.trim() || name.startsWith(".") ||
				name.any { !(it.isLetterOrDigit() || it in " -_.") } ->
				"A theme's name is letters, digits, spaces, and - _ ."
			builtIn || others.any { same(it) } -> "There is already a theme called this."
			else -> null
		}

	companion object {
		val LIGHT = ThemeName("Light")
		val DARK = ThemeName("Dark")
		val BUILT_IN = listOf(LIGHT, DARK)
		const val LONGEST = 60
	}
}

/** Which theme windows are drawn in where the desktop, or the theme chosen, is [light], and which where [dark]. */
@Serializable
data class ToneThemes(
	val light: ThemeName = ThemeName.LIGHT,
	val dark: ThemeName = ThemeName.DARK,
) {
	fun of(tone: Tone): ThemeName =
		when (tone) {
			Tone.Light -> light
			Tone.Dark -> dark
		}

	fun with(tone: Tone, theme: ThemeName): ToneThemes =
		when (tone) {
			Tone.Light -> copy(light = theme)
			Tone.Dark -> copy(dark = theme)
		}

	/** These, with [to] chosen wherever [from] was: a theme called something else. */
	fun renamed(from: ThemeName, to: ThemeName): ToneThemes =
		copy(
			light = if (light.same(from)) to else light,
			dark = if (dark.same(from)) to else dark,
		)

	/** These, with prism's own chosen wherever [gone] was: a theme that is no more. */
	fun without(gone: ThemeName): ToneThemes =
		copy(
			light = if (light.same(gone)) ThemeName.LIGHT else light,
			dark = if (dark.same(gone)) ThemeName.DARK else dark,
		)
}

/** A theme: its [name], and every colour it draws with. */
data class NamedTheme(
	val name: ThemeName,
	val palette: Palette,
) {
	companion object {
		/** Prism's own, first the light. */
		val BUILT_IN: PersistentList<NamedTheme> =
			persistentListOf(
				NamedTheme(ThemeName.LIGHT, Palette.Light),
				NamedTheme(ThemeName.DARK, Palette.Dark),
			)
	}
}

/** The theme called [name] among prism's own and [made], where there is one. */
fun themeNamed(name: ThemeName, made: List<NamedTheme>): NamedTheme? =
	(NamedTheme.BUILT_IN + made).firstOrNull { it.name.same(name) }

/**
 * The palette a window of [tone] is drawn in: that of the theme [chosen] for the tone among prism's own and [made];
 * prism's own for the tone, where the one chosen is gone.
 */
fun paletteOf(tone: Tone, chosen: ToneThemes, made: List<NamedTheme>): Palette =
	themeNamed(chosen.of(tone), made)?.palette
		?: when (tone) {
			Tone.Light -> Palette.Light
			Tone.Dark -> Palette.Dark
		}

/**
 * A theme as its file holds it: whether it is a [dark] one, and each of its [colours] by name. A colour the file
 * leaves out, or writes as no colour is written, is prism's own light or dark theme's; one it names that there is
 * no such colour of is left alone: so a file written by hand, or by another version, still reads.
 */
@Serializable
private data class ThemeFile(
	val dark: Boolean = false,
	val colours: Map<String, String> = emptyMap(),
) {
	val palette: Palette
		get() =
			(if (dark) Palette.Dark else Palette.Light).reading(colours)

	companion object {
		fun of(palette: Palette): ThemeFile = ThemeFile(palette.isDark, palette.written())
	}
}

/**
 * The themes the user has made, as every window reads them, and the one way to change them: [write] makes them what
 * the preferences window applied, each in its file. Beside them is the palette being [tried]: while a colour is
 * being picked in the preferences window, every window is drawn in the theme it is a colour of, as it would be with
 * that colour, whatever theme is chosen; none is, once the picker has closed.
 */
class ThemeStore private constructor(
	private val folder: Path?,
	read: List<NamedTheme>,
	private val report: (String) -> Unit,
) {
	private val held = MutableStateFlow(read.toPersistentList())

	val themes: StateFlow<PersistentList<NamedTheme>> = held.asStateFlow()

	val tried = MutableStateFlow<Palette?>(null)

	/**
	 * The themes made [themes]: each that is new or changed written to its file, and the file of each that is no
	 * longer among them deleted. What cannot be written is reported, and the windows are drawn by [themes] all the same.
	 */
	fun write(themes: List<NamedTheme>) {
		val before = held.value
		val made = themes.filterNot { it.name.builtIn }

		held.value = made.toPersistentList()
		folder ?: return

		try {
			Files.createDirectories(folder)
			before.filter { was -> made.none { it.name.same(was.name) } }.forEach {
				Files.deleteIfExists(fileOf(folder, it.name))
			}
			made.filter { it !in before }.forEach {
				Files.writeString(
					fileOf(folder, it.name),
					FORMAT.encodeToString(ThemeFile.serializer(), ThemeFile.of(it.palette)) + "\n",
				)
			}
		} catch (failure: IOException) {
			report("the themes could not be written to $folder: ${failure.message}")
		}
	}

	companion object {
		private val FORMAT =
			Json {
				prettyPrint = true
				prettyPrintIndent = "\t"
				ignoreUnknownKeys = true
				isLenient = true
			}

		private fun fileOf(folder: Path, name: ThemeName): Path =
			folder.resolve("${name.name}.json")

		/**
		 * `themes` in prism's folder for what the user sets, beside the preferences: `$XDG_CONFIG_HOME/prism/themes`
		 * on Linux, `~/Library/Application Support/prism/themes` on macOS.
		 */
		fun defaultFolder(): Path =
			OwnFolders
				.of(PROGRAM)
				.config.path
				.resolve("themes")

		/**
		 * The themes in [folder], each file of it one, read now, and written there as they change. A file that does
		 * not read as a theme, or whose name is none a theme has, is reported and left as it is.
		 */
		fun open(
			folder: Path = defaultFolder(),
			report: (String) -> Unit = { System.err.println("prism: $it") },
		): ThemeStore {
			val files =
				try {
					if (Files.isDirectory(folder))
						folder
							.listDirectoryEntries()
							.filter {
								it.isRegularFile() && it.extension == "json"
							}.sorted()
					else
						emptyList()
				} catch (failure: IOException) {
					report("the themes in $folder could not be listed: ${failure.message}")
					emptyList()
				}

			val read =
				files.fold(emptyList<NamedTheme>()) { themes, file ->
					val name = ThemeName(file.nameWithoutExtension)
					val unfit = name.unfit(themes.map { it.name })

					if (unfit != null)
						themes.also { report("$file is not a theme: $unfit") }
					else
						try {
							themes +
								NamedTheme(
									name,
									FORMAT.decodeFromString(ThemeFile.serializer(), Files.readString(file)).palette,
								)
						} catch (failure: IOException) {
							themes.also { report("$file could not be read: ${failure.message}") }
						} catch (failure: SerializationException) {
							themes.also { report("$file is not a theme: ${failure.message}") }
						}
				}

			return ThemeStore(folder, read, report)
		}

		/** Themes held in memory alone: where prism runs without a file, and the tests. */
		fun inMemory(themes: List<NamedTheme> = emptyList()): ThemeStore =
			ThemeStore(null, themes) {}
	}
}
