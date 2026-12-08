package prism.app

import kotlin.io.path.fileSize
import kotlin.time.measureTimedValue
import prism.cli.Args
import prism.cli.Command
import prism.cli.InputError
import prism.cli.Outcome
import prism.cli.ParamType
import prism.index.IndexFile
import prism.index.IndexRead
import prism.index.Measured

/**
 * `prism measure`: the index's file read, and what it holds measured ([Measured]): how many entries and of what, how
 * big each part of the index is as a daemon holds it, and how big each would be held otherwise. Numbers alone, and
 * the types of the file systems, never a name: so what it prints can be shown to anyone. The file is read and not
 * written, so a daemon may be running.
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

	override fun run(args: Args): Outcome {
		val file = args[file].toAbsolutePath().normalize()
		val (read, reading) = measureTimedValue { IndexFile.read(file) }

		val index =
			when (read) {
				IndexRead.Missing -> throw InputError(
					"there is no index at $file; `prism index` makes one",
				)
				is IndexRead.Unreadable -> throw InputError(read.why)
				is IndexRead.Read -> read.index
			}

		val (measured, measuring) =
			measureTimedValue {
				Measured.of(index, IndexFile.frames(file))
			}
		val runtime = Runtime.getRuntime()

		val first =
			listOf(
				"the file: %,d B".format(file.fileSize()),
				"read in %,d ms, measured in %,d ms".format(
					reading.inWholeMilliseconds,
					measuring.inWholeMilliseconds,
				),
				"java %s, heap of at most %,d MB, %d processors".format(
					Runtime.version(),
					runtime.maxMemory() shr 20,
					runtime.availableProcessors(),
				),
			)

		return Outcome((first + measured.said()).joinToString("\n"))
	}
}
