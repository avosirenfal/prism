package prism.app

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.deleteRecursively
import kotlin.io.path.fileSize
import kotlin.time.Duration
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import prism.cli.Args
import prism.cli.Command
import prism.cli.Given
import prism.cli.InputError
import prism.cli.Outcome
import prism.cli.ParamType
import prism.index.FrameSize
import prism.index.Index
import prism.index.IndexFile
import prism.index.IndexRead
import prism.index.IndexStore
import prism.index.Indexer
import prism.index.Measured
import prism.index.Where

/**
 * `prism measure`: an index, and what it holds measured ([Measured]): how many entries and of what, how big each part
 * of the index is as a daemon holds it, how long reading and searching it take, and how big each part would be held
 * otherwise. Numbers alone, and the types of the file systems, never a name: so what it prints can be shown to
 * anyone.
 *
 * The index is the one in the index's file, which is read and not written, so a daemon may be running. Or, with
 * `--scan`, it is one made here by reading a folder as a daemon would, kept in memory alone: neither a daemon nor its
 * file is touched, so a prism other than the one that is running can be measured beside it.
 */
object MeasureCommand : Command(
	"measure",
	"print how big each part of the index is, and how small it could be held (numbers only, no names)",
) {
	private val file =
		option(
			"--file",
			type = ParamType.PATH,
			default = defaultIndexFile(),
			help = "index file",
			shown = defaultIndex.said,
		)

	private val scan =
		optionalValue(
			"--scan",
			type = ParamType.FOLDER,
			help =
				"measure an index made now by reading DIR (default /) as a daemon would, " +
					"instead of the index file's: held in memory, and written only to a " +
					"temporary file to see how big it is, so a running daemon and its index " +
					"file are left as they are",
		)

	/** An index to measure: the frames of the file it is in, and what is said of how it was come by. */
	private class Got(
		val index: Index,
		val frames: List<FrameSize>,
		val said: List<String>,
	)

	override fun run(args: Args): Outcome {
		val got =
			when (val scan = args[scan]) {
				null -> kept(args[file].toAbsolutePath().normalize())
				Given.Alone -> scanned(Path("/"))
				is Given.With -> scanned(scan.value.toAbsolutePath().normalize())
			}

		val (measured, measuring) = measureTimedValue { Measured.of(got.index, got.frames) }
		val runtime = Runtime.getRuntime()

		val first =
			got.said +
				listOf(
					"measured in ${millis(measuring)}",
					"java %s, heap of at most %,d MB, %d processors".format(
						Runtime.version(),
						runtime.maxMemory() shr 20,
						runtime.availableProcessors(),
					),
				)

		return Outcome((first + measured.said()).joinToString("\n"))
	}

	/** The index [file] holds. */
	private fun kept(file: Path): Got {
		val (index, reading) = measureTimedValue { read(file) }

		return Got(
			index,
			IndexFile.frames(file),
			listOf("the file: %,d B".format(file.fileSize()), "read in ${millis(reading)}"),
		)
	}

	/**
	 * The index a daemon asked for [root] would make: read with its rules, of its roots. It is written to a file of
	 * its own, in a folder made for it and deleted after, and what is measured is that file read back: what a daemon
	 * holds once it has started from its file.
	 */
	@OptIn(ExperimentalPathApi::class)
	private fun scanned(root: Path): Got {
		val roots = daemonRoots(listOf(root))
		val indexer =
			Indexer(rules = daemonRules()).let {
				it.mounted(it.mounts, roots.map(Where::of).toSet())
			}

		val (made, scanning) =
			measureTimedValue {
				IndexStore.inMemory().also { it.make(roots.map(indexer::index)) }.index
			}
		val folder = Files.createTempDirectory("prism-measure")

		return try {
			val file = folder.resolve("index.prism")
			val writing = measureTime { IndexFile.write(file, made) }
			val (index, reading) = measureTimedValue { read(file) }

			Got(
				index,
				IndexFile.frames(file),
				listOf(
					"scanned in ${millis(scanning)}",
					"the file it makes: %,d B".format(file.fileSize()),
					"written in ${millis(writing)}, read in ${millis(reading)}",
				),
			)
		} finally {
			folder.deleteRecursively()
		}
	}

	private fun read(file: Path): Index =
		when (val read = IndexFile.read(file)) {
			IndexRead.Missing -> throw InputError(
				"there is no index at $file; `prism index` makes one, and " +
					"`prism measure --scan` measures one without a file",
			)
			is IndexRead.Unreadable -> throw InputError(
				"${read.why}. `prism measure --scan` measures an index made now, and leaves " +
					"the file as it is",
			)
			is IndexRead.Read -> read.index
		}

	private fun millis(elapsed: Duration): String =
		"%,d ms".format(elapsed.inWholeMilliseconds)
}
