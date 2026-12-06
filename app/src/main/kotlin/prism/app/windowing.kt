package prism.app

import java.nio.file.Path
import java.time.Instant
import kotlin.io.path.Path
import kotlin.io.path.isDirectory
import prism.browser.Action
import prism.browser.BrowserState
import prism.browser.Finder
import prism.browser.IndexSource
import prism.browser.Search
import prism.browser.StaticFinder
import prism.cli.Args
import prism.cli.Command
import prism.cli.Given
import prism.cli.Param
import prism.cli.ParamType
import prism.cli.Parsed
import prism.desktop.Activation
import prism.desktop.ActivationToken
import prism.desktop.Desktop
import prism.desktop.currentDesktop
import prism.desktop.macos.ApplicationSource
import prism.index.IndexFile
import prism.index.IndexRead
import prism.index.Usage
import prism.index.UsageFile
import prism.preferences.Theme
import prism.shared.Loaded
import prism.shared.orElse
import prism.window.activationToken

/*
 * What the commands that open windows (`prism pick`, `prism explore`) take alike: the index Ctrl+Shift+F searches, the
 * palette, and whether the window manager draws a title bar.
 */

/**
 * The desktop prism is on, for a command that opens windows: what it starts is brought forward from them, by the
 * token the windows' platform makes of the user's last press in one (prism.window's `activationToken`).
 */
internal fun windowsDesktop(
	applicationsFrom: ApplicationSource = ApplicationSource.Folders,
): Desktop =
	currentDesktop(
		Activation { appId ->
			activationToken(appId)?.let(::ActivationToken)
		},
		applicationsFrom,
	)

/** `--theme`: the palette, whatever the preferences say; null where it is not given, and theirs is the one. */
internal fun Command.themeOption(): Param<Theme?> =
	option(
		"--theme",
		type = THEME,
		help =
			"colour theme, instead of the one set in the preferences; " +
				"auto follows the desktop's setting",
	)

/**
 * `--decorated`: a title bar on every window, whatever the preferences say (`titlebar`, on unless turned off in
 * Display); without one, a window is closed as [closing] says.
 */
internal fun Command.decoratedFlag(closing: String): Param<Boolean> =
	flag(
		"--decorated",
		help =
			"give windows a title bar even where the preferences turn it off; " +
				"without one, $closing",
	)

/** A file that is not a folder: what `--index` reads, told apart so from the folder that may follow it. */
private val INDEX_FILE =
	ParamType("FILE") { word ->
		if (Path(word).isDirectory())
			Parsed.Invalid("$word is a folder, not an index file")
		else
			Parsed.Value(Path(word))
	}

/**
 * `--index [FILE]` of [command]: Ctrl+Shift+F searches an index read once from its file (and the usage beside it), as
 * it was read: what the daemon will hand a window it opens, kept current; for now, a copy to develop against. Where
 * there is none, or it cannot be read, the command says so on standard error and opens without.
 */
internal class Indexing(
	private val command: Command,
) {
	private val index =
		command.optionalValue(
			"--index",
			type = INDEX_FILE,
			help =
				"enable search (${Action.SearchIndex.defaults.first()}) from an index file, read " +
					"once and not kept up to date; FILE defaults to ${defaultIndex.said}",
		)

	/** Whether [args] ask for an index at all. */
	fun given(args: Args): Boolean = args[index] != null

	/**
	 * The search [args] ask for, what it searches, and where that comes from: none without `--index`, unless this
	 * prism is [isolated], which reads the index's own file; with it, the index in its file, with the usage
	 * (`$XDG_STATE_HOME/prism/usage.prism`); or, where there is no index there or it cannot be read, no search, and a
	 * warning where `--index` asked for one.
	 */
	fun searchOf(
		args: Args,
		home: Path,
		isolated: Boolean = false,
		/** The index's own file: what `--index` alone reads, and an isolated prism without it. */
		usual: Path = defaultIndexFile(),
	): Searching {
		val given = args[index]

		val file =
			when (given) {
				null ->
					if (isolated)
						usual
					else
						return Searching(
							Search.Unavailable(
								"${BrowserState.NO_INDEX} Start prism ${command.name} with --index to " +
									"search one.",
							),
							null,
							IndexSource.None(
								usual,
								"No index loaded. Start prism daemon to keep one, or start with " +
									"--index to read the index file.",
								isolated = false,
							),
						)
				Given.Alone -> usual
				is Given.With -> given.value
			}

		return when (val read = IndexFile.read(file)) {
			is IndexRead.Read -> {
				val usage = UsageFile.read(UsageFile.default())

				if (usage is Loaded.Unreadable)
					warn(
						command,
						"can't read the usage file (${usage.why}); results are ranked without it",
					)

				Searching(
					Search.Ready(),
					StaticFinder(read.index, usage.orElse(Usage.NONE), home) {
						exclusionsNow().hiding
					},
					IndexSource.File(file, Instant.now(), read.index.size.toLong(), isolated),
				)
			}
			IndexRead.Missing -> {
				if (given != null)
					warn(
						command,
						"no index at $file, so search is unavailable; run prism index to create one",
					)
				Searching(
					Search.Unavailable("No index at $file. Run prism index to create one."),
					null,
					IndexSource.None(
						file,
						"No index file yet. Run prism daemon or prism index to create one.",
						isolated,
					),
				)
			}
			is IndexRead.Unreadable -> {
				if (given != null)
					warn(
						command,
						"can't read the index at $file (${read.why}), so search is unavailable",
					)
				Searching(
					Search.Unavailable("Can't read the index at $file: ${read.why}"),
					null,
					IndexSource.None(file, "Can't read the index file: ${read.why}", isolated),
				)
			}
		}
	}
}

/** What a prism's windows search ([finder], none where there is no index), how a search starts, and where it is from. */
internal data class Searching(
	val search: Search,
	val finder: Finder?,
	val source: IndexSource,
)

/** [line] on standard error, as [command]'s warning. */
internal fun warn(command: Command, line: String) =
	System.err.println("prism ${command.name}: warning: $line")
