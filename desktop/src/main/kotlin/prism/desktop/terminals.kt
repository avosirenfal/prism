package prism.desktop

import java.nio.file.Path
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import prism.shared.Value

/*
 * Terminals, as a file manager opens one: in a folder ("Open terminal here"), or running a command there. Every
 * terminal is told those two things differently on its command line, and no platform standardizes it: freedesktop.org
 * has a proposal (terminals declaring their options in their desktop entries, `X-TerminalArgDir=` and the like, and
 * the user's choice in `xdg-terminals.list`), which some terminals follow; macOS and Windows open a terminal through
 * their own launchers. So a terminal is described here by what its command line takes, as values, and the command
 * that opens it is a function of that description. Which terminal is the user's is each platform's to find
 * (freedesktop/terminals.kt for Linux).
 *
 * Merely starting a terminal in the folder is not enough for some: a terminal that runs as one process for all its
 * windows (Ghostty) hands a launch given no options to the process already running, and that one opens its window
 * where it likes, typically the home folder. So a terminal is always told the folder, never left to find it.
 *
 * Nor is every terminal given a command's words as they are. Ghostty, in its older versions, leaves out of the command any
 * word that begins with `+`, which is how its own actions are written (`ghostty +list-fonts`), even after `-e`: so
 * `ghostty -e nano +12 file` runs `nano file`. A terminal that does so ([Terminal.dropsPlus]) is given a command with
 * such a word in it as one word for `sh` instead ([shelled]), which every version runs as it is written.
 */

/**
 * [command] as words no terminal reads anything into: `sh`, `-c`, and the command as a shell reads it, each word
 * quoted where it needs to be. The shell is replaced by the command (`exec`), so nothing is left running beside it.
 */
internal fun shelled(command: List<String>): List<String> =
	listOf("sh", "-c", "exec " + command.joinToString(" ", transform = ::shellWord))

private val PLAIN_WORD = Regex("[A-Za-z0-9_@%+=:,./-]+")

/** [word] as a POSIX shell reads it back: as it is where nothing in it means anything to a shell, in single quotes otherwise. */
private fun shellWord(word: String): String =
	if (PLAIN_WORD.matches(word))
		word
	else
		"'" + word.replace("'", "'\\''") + "'"

/** [command] as a terminal that [dropsPlus] is given it: [shelled] where a word of it would be dropped, and as it is otherwise. */
internal fun given(command: List<String>, dropsPlus: Boolean): List<String> =
	if (dropsPlus && command.any { it.startsWith("+") })
		shelled(command)
	else
		command

/** How a terminal is told the folder to start in: words, [FOLDER] standing for the folder in one of them. */
@JvmInline
value class FolderArgs private constructor(
	val template: PersistentList<String>,
) {
	/** The words that say [folder]. */
	fun words(folder: Path): List<String> =
		template.map { it.replace(FOLDER, folder.toString()) }

	companion object {
		const val FOLDER = "{folder}"

		/** No words at all: it starts in the folder it is started in. */
		val None = FolderArgs(persistentListOf())

		/** The folder alone, a word of its own: what macOS's `open -a Terminal` takes. */
		val Positional = FolderArgs(listOf(FOLDER).toPersistentList())

		/** An option the folder is joined to: `--working-directory=` and the folder, one word. */
		fun joined(option: String) = FolderArgs(listOf(option + FOLDER).toPersistentList())

		/** An option the folder follows as a word of its own: `--workdir`, then the folder. */
		fun separate(option: String) = FolderArgs(listOf(option, FOLDER).toPersistentList())

		/** As a desktop entry's `X-TerminalArgDir=` says it: an option ending in `=` takes the folder joined. */
		fun ofOption(option: String): FolderArgs =
			if (option.endsWith("="))
				joined(option)
			else
				separate(option)

		/**
		 * [template] as written by a person: none, or words of which exactly one says where the folder goes; null for
		 * words that do not say it, or say it twice, which would tell a terminal no folder, or two.
		 */
		fun of(template: List<String>): FolderArgs? =
			FolderArgs(template.toPersistentList()).takeIf {
				template.isEmpty() ||
					template.count { FOLDER in it } == 1
			}
	}
}

/** How a terminal is given a command to run. */
sealed interface ExecArg {
	/** Words before the command (`-e`, `-x`, `--`, or none): the command's own words follow, each a word of its own. */
	data class Before(
		val words: PersistentList<String>,
	) : ExecArg

	/** It cannot be given a command on its command line (macOS's Terminal through `open`). */
	data object Unsupported : ExecArg

	companion object {
		/** As a desktop entry's `X-TerminalArgExec=` says it: none (the command follows as it is), or the option. */
		fun of(option: String): ExecArg =
			Before(listOfNotNull(option.takeIf { it.isNotEmpty() }).toPersistentList())
	}
}

/**
 * A terminal: [program], its words before any option (a program, or a launcher and what it launches); and how it is
 * told a folder ([folder]) and given a command ([exec]).
 */
data class Terminal(
	val name: String,
	val program: PersistentList<String>,
	val folder: FolderArgs,
	val exec: ExecArg,
	/** Whether it leaves out of a command the words that begin with `+`, taking them for its own. */
	val dropsPlus: Boolean = false,
) {
	/** The command that opens this terminal in [folder], running [command] there where one is given; null where it cannot run one. */
	fun opening(folder: Path, command: List<String>? = null): List<String>? {
		val running =
			when {
				command == null -> emptyList()
				exec is ExecArg.Before -> exec.words + given(command, dropsPlus)
				else -> return null
			}

		return program + this.folder.words(folder) + running
	}
}

/**
 * The terminal the user has chosen, as the preferences say it: none (the desktop's own, as found), a terminal by its
 * name (which prism knows how to tell a folder and give a command, or whose desktop entry says), the terminal's
 * command lines written out, or a choice that could not be read, which is said rather than guessed at.
 */
sealed interface TerminalChoice {
	/** Whether a terminal can be opened in a folder: "Open terminal here". */
	val opensInFolder: Boolean get() = true

	/** Whether a command can be run in a terminal: the actions and applications that run in one. */
	val runsCommands: Boolean get() = true

	/** None chosen: the desktop's own, as the platform finds it. */
	data object Found : TerminalChoice

	/** A terminal by its program's name (`ghostty`) or its desktop entry's (`com.mitchellh.ghostty.desktop`). */
	data class Named(
		val name: String,
	) : TerminalChoice

	/**
	 * The terminal's command lines, each written out in full for what it is used for: [inFolder], a terminal opened in
	 * a folder ("Open terminal here"); and [running], a terminal opened in a folder running a command there (the
	 * actions and applications that run in a terminal). Each is only filled in, never made from the other; one not
	 * written is not used, and what it is for is off. Made by [of], which refuses neither being written.
	 */
	@ConsistentCopyVisibility
	data class CommandLines private constructor(
		val inFolder: FolderLine?,
		val running: CommandLine?,
	) : TerminalChoice {
		override val opensInFolder: Boolean get() = inFolder != null

		override val runsCommands: Boolean get() = running != null

		companion object {
			fun of(inFolder: FolderLine?, running: CommandLine?): CommandLines? =
				CommandLines(inFolder, running).takeIf { inFolder != null || running != null }
		}
	}

	/** A choice written so that it could not be read: [why], and what was written, [written], to be kept as it is. */
	data class Unreadable(
		val written: String,
		val why: String,
	) : TerminalChoice
}

/** Where a command line's words are to be filled in: [FOLDER] the folder, in a word or joined to an option; [COMMAND], a word of its own, a command's words. */
object Placeholders {
	const val FOLDER = FolderArgs.FOLDER
	const val COMMAND = "{command}"

	/** Why [words] are not a command line saying [FOLDER] once, and [COMMAND] once or ([command] false) never; null where they are. */
	internal fun wrongIn(words: List<String>, command: Boolean): String? =
		when {
			words.isEmpty() -> "The command line is empty."
			words.count { FOLDER in it } != 1 ->
				if (words.none { FOLDER in it })
					"Add $FOLDER where the folder goes."
				else
					"Use $FOLDER only once."
			words.any { COMMAND in it && it != COMMAND } -> "$COMMAND must be a separate word."
			!command && COMMAND in words -> "$COMMAND can't be used when opening a folder."
			command && words.count { it == COMMAND } != 1 ->
				if (COMMAND !in words)
					"Add $COMMAND where the command goes."
				else
					"Use $COMMAND only once."
			else -> null
		}
}

/** A command line that opens a terminal in a folder: [words], [Placeholders.FOLDER] once in them, and no command. */
@JvmInline
value class FolderLine private constructor(
	val words: PersistentList<String>,
) {
	/** The command line for [folder]. */
	fun filled(folder: Path): List<String> =
		words.map { it.replace(Placeholders.FOLDER, folder.toString()) }

	companion object {
		/** [words] as such a line, or why they are not one. */
		fun of(words: List<String>): Read<FolderLine> =
			Placeholders.wrongIn(words, command = false)?.let { Read.Wrong(it) }
				?: Read.Right(FolderLine(words.toPersistentList()))
	}
}

/**
 * A command line that opens a terminal in a folder running a command there: [words], [Placeholders.FOLDER] once in them,
 * and [Placeholders.COMMAND] once, a word of its own.
 */
@JvmInline
value class CommandLine private constructor(
	val words: PersistentList<String>,
) {
	/**
	 * The command line for [command] in [folder]: the command's words, each a word of its own, where it says; given as
	 * a terminal prism knows is given them ([given]), where the line names one.
	 */
	fun filled(folder: Path, command: List<String>): List<String> =
		words.flatMap {
			if (it ==
				Placeholders.COMMAND
			)
				given(command, KnownTerminals.dropsPlus(words))
			else
				listOf(it.replace(Placeholders.FOLDER, folder.toString()))
		}

	companion object {
		fun of(words: List<String>): Read<CommandLine> =
			Placeholders.wrongIn(words, command = true)?.let { Read.Wrong(it) }
				?: Read.Right(CommandLine(words.toPersistentList()))
	}
}

/** Something read from what a person wrote, or why it could not be. */
sealed interface Read<out T> {
	data class Right<out T>(
		val value: T,
	) : Read<T>

	data class Wrong(
		val why: String,
	) : Read<Nothing>
}

/** The terminals prism knows how to tell a folder and a command, for those whose desktop entry does not say. */
object KnownTerminals {
	private fun joined(option: String) = FolderArgs.joined(option)

	private fun before(vararg words: String) = ExecArg.Before(words.toPersistentList())

	/** On Linux and the BSDs, by the name of their program: the first found on the `PATH` is the one used, in this order. */
	val unix: List<Terminal> =
		listOf(
			// One process for all its windows, unless it is told otherwise: then the window opens where it likes.
			// Told a folder, Ghostty opens it in a process of its own: its one process for every window (GTK's single
			// instance) is for launches given no options, and would open where it likes.
			Terminal(
				"Ghostty",
				listOf("ghostty").toPersistentList(),
				joined("--working-directory="),
				before("-e"),
				dropsPlus = true,
			),
			Terminal(
				"foot",
				listOf("foot").toPersistentList(),
				joined("--working-directory="),
				before(),
			),
			Terminal(
				"kitty",
				listOf("kitty").toPersistentList(),
				joined("--directory="),
				before(),
			),
			Terminal(
				"Alacritty",
				listOf("alacritty").toPersistentList(),
				joined("--working-directory="),
				before("-e"),
			),
			Terminal(
				"WezTerm",
				listOf("wezterm", "start").toPersistentList(),
				joined("--cwd="),
				before("--"),
			),
			Terminal(
				"Rio",
				listOf("rio").toPersistentList(),
				joined("--working-dir="),
				before("-e"),
			),
			Terminal(
				"Ptyxis",
				listOf("ptyxis").toPersistentList(),
				joined("--working-directory="),
				before("--"),
			),
			Terminal(
				"Console",
				listOf("kgx").toPersistentList(),
				joined("--working-directory="),
				before("--"),
			),
			Terminal(
				"GNOME Terminal",
				listOf("gnome-terminal").toPersistentList(),
				joined("--working-directory="),
				before("--"),
			),
			Terminal(
				"Konsole",
				listOf("konsole").toPersistentList(),
				FolderArgs.separate("--workdir"),
				before("-e"),
			),
			Terminal(
				"Xfce Terminal",
				listOf("xfce4-terminal").toPersistentList(),
				joined("--working-directory="),
				before("-x"),
			),
			Terminal(
				"MATE Terminal",
				listOf("mate-terminal").toPersistentList(),
				joined("--working-directory="),
				before("-x"),
			),
			Terminal(
				"Tilix",
				listOf("tilix").toPersistentList(),
				joined("--working-directory="),
				before("-x"),
			),
			Terminal(
				"Terminator",
				listOf("terminator").toPersistentList(),
				joined("--working-directory="),
				before("-x"),
			),
			Terminal(
				"LXTerminal",
				listOf("lxterminal").toPersistentList(),
				joined("--working-directory="),
				before("-e"),
			),
			Terminal(
				"QTerminal",
				listOf("qterminal").toPersistentList(),
				FolderArgs.separate("--workdir"),
				before("-e"),
			),
			Terminal(
				"st",
				listOf("st").toPersistentList(),
				FolderArgs.separate("-d"),
				before("-e"),
			),
			Terminal(
				"urxvt",
				listOf("urxvt").toPersistentList(),
				FolderArgs.separate("-cd"),
				before("-e"),
			),
			Terminal("XTerm", listOf("xterm").toPersistentList(), FolderArgs.None, before("-e")),
		)

	/**
	 * On macOS, through `open`, each by its application's bundle identifier (`-b`), which is how Launch Services knows
	 * it wherever it is installed (nix-darwin's `/Applications/Nix Apps` among the rest), and how whether it is
	 * installed is asked: Terminal and iTerm take the folder as what they open, and no command; Ghostty, as an
	 * application of its own (`-n`), takes its options after `--args`.
	 */
	val mac: List<MacTerminal> =
		listOf(
			MacTerminal.of(BundleIdentifier("com.mitchellh.ghostty")) { bundle ->
				Terminal(
					"Ghostty",
					listOf("open", "-nb", bundle, "--args").toPersistentList(),
					joined("--working-directory="),
					before("-e"),
					dropsPlus = true,
				)
			},
			MacTerminal.of(BundleIdentifier("com.googlecode.iterm2")) { bundle ->
				Terminal(
					"iTerm",
					listOf("open", "-b", bundle).toPersistentList(),
					FolderArgs.Positional,
					ExecArg.Unsupported,
				)
			},
			MacTerminal.of(BundleIdentifier("com.apple.Terminal")) { bundle ->
				Terminal(
					"Terminal",
					listOf("open", "-b", bundle).toPersistentList(),
					FolderArgs.Positional,
					ExecArg.Unsupported,
				)
			},
		)

	/** On Windows: Windows Terminal (`wt.exe -d`), and PowerShell in a console of its own where there is none. */
	val windows: List<Terminal> =
		listOf(
			Terminal(
				"Windows Terminal",
				listOf("wt.exe").toPersistentList(),
				FolderArgs.separate("-d"),
				before(),
			),
			Terminal(
				"PowerShell",
				listOf("cmd.exe", "/c", "start", "", "powershell.exe", "-NoExit").toPersistentList(),
				FolderArgs.None,
				before("-Command"),
			),
		)

	/** Whether the command line [words] names a terminal known to leave out a command's words that begin with `+`. */
	fun dropsPlus(words: List<String>): Boolean {
		val names = words.map { it.substringAfterLast('/') }.toSet()

		return unix.any { it.dropsPlus && it.program.first() in names } ||
			mac.any { it.terminal.dropsPlus && it.bundle.name in names }
	}

	/** The terminal of [program]'s name on Linux and the BSDs (a path, or a name), with that program; null for one not known. */
	fun unixOf(program: String): Terminal? {
		val name = program.substringAfterLast('/')

		return unix.firstOrNull { it.program.first() == name }?.let {
			it.copy(
				program =
					(listOf(program) + it.program.drop(1)).toPersistentList(),
			)
		}
	}
}

/** What Launch Services knows an application by, whatever it is named and wherever it is: `com.apple.Terminal`. */
@JvmInline
value class BundleIdentifier(
	val name: String,
)

/**
 * A terminal of a Mac's, and the bundle identifier of its application ([bundle]): what it is opened by, and what
 * whether it is installed is asked of. Made by [of], with its command made of the identifier, so that what is opened
 * and what is asked of are one.
 */
@ConsistentCopyVisibility
data class MacTerminal private constructor(
	val bundle: BundleIdentifier,
	val terminal: Terminal,
) {
	val name: String get() = terminal.name

	companion object {
		/** The terminal [made] of [bundle]'s identifier, as its command names it. */
		fun of(bundle: BundleIdentifier, made: (String) -> Terminal): MacTerminal =
			MacTerminal(bundle, made(bundle.name))
	}
}

/**
 * A terminal the preferences can name: what it is called ([label]), the name the preferences keep for it ([name]: its
 * program's, `ghostty`, or its desktop entry's), and whether it is [installed]: its program on the `PATH`, or, on a
 * Mac, its application known to Launch Services.
 */
data class TerminalOption(
	val label: String,
	val name: String,
	val installed: Boolean,
)

/**
 * The terminals there are to choose from: every one prism knows or has found ([options]), and the one the desktop says
 * is the user's ([preferred], by what it is called), where it says one.
 */
data class TerminalOptions(
	val preferred: String?,
	val options: PersistentList<TerminalOption>,
) {
	companion object {
		val NONE = TerminalOptions(null, persistentListOf())
	}
}

/**
 * The command this choice's terminal is opened with in [folder], running [command] there where one is given; or why it
 * cannot be. The desktop says which terminal is the user's ([preferred]), which it knows by a name ([named]), and
 * whether one of a name is installed at all ([installed], which is looked for [where]).
 */
fun TerminalChoice.commandIn(
	folder: Path,
	command: List<String>?,
	preferred: () -> Terminal?,
	named: (String) -> Terminal?,
	installed: (String) -> Boolean,
	where: String,
): TerminalCommand {
	val terminal =
		when (this) {
			TerminalChoice.Found ->
				preferred()
					?: return TerminalCommand.Failed(
						"a terminal",
						"No terminal was found. Choose one in Preferences.",
					)
			// The command lines as written, each only filled in; one not written is not used.
			is TerminalChoice.CommandLines ->
				return when {
					command == null ->
						inFolder?.let { TerminalCommand.Ready(it.filled(folder).toPersistentList()) }
							?: TerminalCommand.Failed(
								"the terminal",
								"No command line is set for opening a folder.",
							)
					else ->
						running?.let {
							TerminalCommand.Ready(
								it.filled(folder, command).toPersistentList(),
							)
						}
							?: TerminalCommand.Failed(
								"the terminal",
								"No command line is set for running a command.",
							)
				}
			is TerminalChoice.Named ->
				named(name)
					?: return TerminalCommand.Failed(
						name,
						if (!installed(name))
							"“$name” isn't installed or isn't $where."
						else
							"prism doesn't know how to start “$name”. Set its command lines in Preferences.",
					)
			is TerminalChoice.Unreadable -> return TerminalCommand.Failed("the terminal", why)
		}

	return terminal.opening(folder, command)?.let {
		TerminalCommand.Ready(it.toPersistentList())
	}
		?: TerminalCommand.Failed(terminal.name, "It can't run a command.")
}

/** The command a terminal is opened with, or why there is none. */
@Value
sealed interface TerminalCommand {
	data class Ready(
		val words: PersistentList<String>,
	) : TerminalCommand

	data class Failed(
		val what: String,
		val why: String,
	) : TerminalCommand
}
