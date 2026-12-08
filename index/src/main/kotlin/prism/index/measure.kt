package prism.index

import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdDecompressCtx
import java.util.Arrays
import java.util.concurrent.Callable
import java.util.concurrent.ForkJoinPool
import kotlin.math.ln
import kotlin.time.Duration
import kotlin.time.measureTime
import kotlin.time.measureTimedValue
import prism.index.query.QueryText

/*
 * An index measured: how many entries it holds and of what, how big each part of its blocks is as it is held, how
 * long reading it back and searching it take, and how big its names and numbers would be held otherwise (names told
 * apart once, numbers as steps, a tree as its shape alone). What is needed to choose how an index is best held, from
 * the index of a real machine.
 *
 * Numbers alone, and the types of the file systems: never a name, nor any part of one, so what is said of a machine's
 * index says nothing of what is on the machine.
 */

/** A number measured, as the kind of number it is: which is how it is said. */
sealed interface Figure {
	data class Count(
		val value: Long,
	) : Figure

	/** A size in bytes: said with how much that is an entry of the index. */
	data class Bytes(
		val value: Long,
	) : Figure

	/** [part] of [whole]. */
	data class Share(
		val part: Long,
		val whole: Long,
	) : Figure

	/** How long something took. */
	data class Took(
		val time: Duration,
	) : Figure

	/** How numbers are spread: the least and the most, the mean, and what half, 90% and 99% of them are at most. */
	data class Spread(
		val count: Long,
		val least: Long,
		val median: Long,
		val ninety: Long,
		val ninetyNine: Long,
		val most: Long,
		val mean: Double,
	) : Figure {
		companion object {
			fun of(values: IntArray): Spread {
				if (values.isEmpty())
					return Spread(0, 0, 0, 0, 0, 0, 0.0)

				val sorted = values.sortedArray()

				fun at(share: Double): Long = sorted[((sorted.size - 1) * share).toInt()].toLong()

				return Spread(
					sorted.size.toLong(),
					sorted.first().toLong(),
					at(0.5),
					at(0.9),
					at(0.99),
					sorted.last().toLong(),
					sorted.sumOf { it.toLong() }.toDouble() / sorted.size,
				)
			}
		}
	}
}

/** Something measured: [what] it is, and its [figure]. */
data class Measure(
	val what: String,
	val figure: Figure,
)

/** Measures of one thing. */
data class Section(
	val title: String,
	val measures: List<Measure>,
) {
	/** The figure of [what], which is there. */
	operator fun get(what: String): Figure = measures.first { it.what == what }.figure
}

/** A snapshot or a frame of changes, as a file holds it: how long its payload is, and how long it is stored. */
data class FrameSize(
	val snapshot: Boolean,
	val payload: Int,
	val stored: Int,
)

/** An index measured: its [entries], hidden ones too, and every [Section] of what was measured of them. */
class Measured(
	val entries: Long,
	val sections: List<Section>,
) {
	operator fun get(title: String): Section = sections.first { it.title == title }

	/** Every section, a line a measure. */
	fun said(): List<String> =
		sections.flatMap { section ->
			val width = section.measures.maxOfOrNull { it.what.length } ?: 0

			listOf("", "== ${section.title}") +
				section.measures.map { "${it.what.padEnd(width)}  ${said(it.figure)}" }
		}

	private fun said(figure: Figure): String =
		when (figure) {
			is Figure.Count -> "%,d".format(figure.value)
			is Figure.Bytes ->
				"%,d B = %.2f MB, %.3f B an entry".format(
					figure.value,
					figure.value / MEGABYTE,
					figure.value.toDouble() / maxOf(1, entries),
				)
			is Figure.Share ->
				"%,d of %,d (%.2f%%)".format(
					figure.part,
					figure.whole,
					100.0 * figure.part / maxOf(1, figure.whole),
				)
			is Figure.Took -> "%.1f ms".format(figure.time.inWholeMicroseconds / 1000.0)
			is Figure.Spread ->
				"least %,d, half %,d, 90%% %,d, 99%% %,d, most %,d, mean %.2f (of %,d)".format(
					figure.least,
					figure.median,
					figure.ninety,
					figure.ninetyNine,
					figure.most,
					figure.mean,
					figure.count,
				)
		}

	companion object {
		private const val MEGABYTE = 1024.0 * 1024.0

		/** [index] measured, which the [frames] of a file hold. */
		fun of(index: Index, frames: List<FrameSize> = emptyList()): Measured {
			val laid = index.placed.map { Weighed(it.block) }
			val entries = laid.sumOf { it.size.toLong() }
			val names = Told.of(laid.slices { name(it) })
			val folded = Told.of(laid.slices { folded(it) })

			return Measured(
				entries,
				listOfNotNull(
					file(frames).takeIf { frames.isNotEmpty() },
					blocks(index, laid, entries),
					kinds(laid, entries),
					held(laid),
					names(laid, entries),
					told("names told apart", names, entries),
					told("names told apart, folded to one case", folded, entries),
					perBlock(laid, names),
					extensions(laid, entries),
					siblings(laid, entries),
					tree(laid, entries),
					inodes(laid, entries),
					seen(laid, entries),
					devices(laid, entries),
					folders(laid),
					compressed(laid),
					reading(index),
					packedOtherwise(index),
					filtered(index),
					searching(index),
				),
			)
		}
	}
}

// ---- what is measured ---------------------------------------------------------------------------------------------

private fun section(title: String, vararg measures: Pair<String, Figure>): Section =
	Section(title, measures.map { (what, figure) -> Measure(what, figure) })

private fun count(value: Number): Figure = Figure.Count(value.toLong())

private fun bytes(value: Number): Figure = Figure.Bytes(value.toLong())

private fun share(part: Number, whole: Number): Figure =
	Figure.Share(part.toLong(), whole.toLong())

private fun file(frames: List<FrameSize>): Section {
	val (snapshots, changes) = frames.partition { it.snapshot }

	return section(
		"the file's frames",
		"snapshots" to count(snapshots.size),
		"snapshots, stored" to bytes(snapshots.sumOf { it.stored.toLong() }),
		"snapshots, as their payloads" to bytes(snapshots.sumOf { it.payload.toLong() }),
		"frames of changes" to count(changes.size),
		"changes, stored" to bytes(changes.sumOf { it.stored.toLong() }),
		"changes, as their payloads" to bytes(changes.sumOf { it.payload.toLong() }),
	)
}

private fun blocks(index: Index, laid: List<Weighed>, entries: Long): Section =
	section(
		"blocks",
		"roots" to count(index.roots.size),
		"blocks" to count(index.placed.size),
		"blocks that are no root's (grafts)" to
			count(index.placed.count { it.block.root !in index.roots }),
		"entries in blocks" to count(entries),
		"entries hidden" to share(index.placed.sumOf { it.hidden.entries.toLong() }, entries),
		"ranges hiding them" to count(index.placed.sumOf { it.hidden.count }),
		"entries a block" to Figure.Spread.of(laid.map { it.size }.toIntArray()),
		"levels above a block's root" to
			Figure.Spread.of(laid.map { it.block.above.size }.toIntArray()),
	)

private fun kinds(laid: List<Weighed>, entries: Long): Section =
	Section(
		"kinds",
		Kind.entries.map { kind ->
			Measure(kind.name, share(laid.count { block.kindOf(it) == kind }, entries))
		},
	)

/** Each column as the blocks hold it now, the ones worked out as a block is made too. */
private fun held(laid: List<Weighed>): Section {
	val columns =
		laid
			.flatMap { it.block.held() }
			.groupBy({ it.first }) { it.second }
			.map { (what, sizes) -> what to sizes.sum() }

	return Section(
		"the index as it is held now, packed in chunks",
		columns.map { (what, size) -> Measure(what, bytes(size)) } +
			Measure("all of them", bytes(columns.sumOf { it.second })),
	)
}

private fun names(laid: List<Weighed>, entries: Long): Section {
	val lengths = laid.every { block.nameLength(it) }

	fun within(most: Int): Figure = share(lengths.count { it <= most }, entries)

	return section(
		"names",
		"bytes" to
			bytes(
				laid.sumOf {
					it.block.names.size
						.toLong()
				},
			),
		"bytes of folders' names" to
			bytes(laid.sum({ folder(it) }) { block.nameLength(it).toLong() }),
		"length" to Figure.Spread.of(lengths),
		"at most 15 B" to within(15),
		"at most 31 B" to within(31),
		"at most 63 B" to within(63),
		"at most 127 B" to within(127),
		"at most 255 B" to within(255),
		"with a byte that is not ASCII" to
			share(laid.count { name(it).any { byte -> byte < 0 } }, entries),
		"bytes that are not ASCII" to
			bytes(laid.sum { name(it).count { byte -> byte < 0 }.toLong() }),
		"that folding changes" to
			share(laid.count { name(it).differing(folded(it)) > 0 }, entries),
		"bytes that folding changes" to
			bytes(laid.sum { name(it).differing(folded(it)).toLong() }),
		"that folding changes beyond ASCII" to
			share(laid.count { name(it).differing(folded(it)) > name(it).capitals() }, entries),
		"starting with a dot" to share(laid.count { name(it).startsWith(DOT) }, entries),
		"of digits alone" to
			share(laid.count { name(it).all { byte -> byte in DIGITS } }, entries),
		"bytes that are digits" to
			bytes(laid.sum { name(it).count { byte -> byte in DIGITS }.toLong() }),
	)
}

/** What telling [told]'s names apart, each kept once, would come to: the names once, and a number an entry. */
private fun told(title: String, told: Told, entries: Long): Section {
	val once = told.each.indices.filter { told.times[it] == 1 }
	val often = told.each.indices.filter { told.times[it] > 1 }
	val ranked = told.times.sortedArrayDescending()

	fun covered(most: Int): Figure = share(ranked.take(most).sumOf { it.toLong() }, entries)

	val bits = 32 - Integer.numberOfLeadingZeros(maxOf(1, told.each.size - 1))

	// Shannon's: what the numbers would take were each as short as how often it is used allows.
	val entropy =
		ranked.sumOf { it * ln(entries.toDouble() / it) / ln(2.0) }

	val joined = told.joined()

	return section(
		title,
		"names" to share(told.each.size, entries),
		"their bytes" to bytes(told.each.sumOf { it.length.toLong() }),
		"their length" to Figure.Spread.of(told.each.map { it.length }.toIntArray()),
		"held once" to share(once.size, told.each.size),
		"bytes of those held once" to bytes(once.sumOf { told.each[it].length.toLong() }),
		"held more than once" to share(often.size, told.each.size),
		"bytes of those, each once" to bytes(often.sumOf { told.each[it].length.toLong() }),
		"entries so named" to share(often.sumOf { told.times[it].toLong() }, entries),
		"bytes of those entries' names" to
			bytes(often.sumOf { told.times[it].toLong() * told.each[it].length }),
		"times a name is held" to Figure.Spread.of(told.times),
		"entries of the 255 most held" to covered(255),
		"entries of the 4,095 most held" to covered(4095),
		"entries of the 65,535 most held" to covered(65535),
		"entries of the 1,048,575 most held" to covered(1048575),
		"sorted, front coded in 16s" to bytes(told.frontCoded(16)),
		"sorted, front coded in 64s" to bytes(told.frontCoded(64)),
		"sorted, zstd 9 whole" to bytes(Zstd.compress(joined, WHOLE_LEVEL).size),
		"sorted, zstd 3 in 64 KB pieces" to bytes(pieces(joined).sumOf { it.size.toLong() }),
		"bits a number, all as wide" to count(bits),
		"numbers, all as wide" to bytes((entries * bits + 7) / 8),
		"numbers, in whole bytes" to bytes(entries * ((bits + 7) / 8)),
		"numbers, varints by how often held" to
			bytes(ranked.indices.sumOf { ranked[it].toLong() * varint(it.toLong()) }),
		"numbers, at their entropy" to bytes((entropy / 8).toLong()),
	)
}

/** What a list of names apart for each block would come to, where there is more than one block. */
private fun perBlock(laid: List<Weighed>, all: Told): Section? {
	if (laid.size < 2)
		return null

	val each = laid.map { Told.of(listOf(it).slices { name(it) }) }
	val entries = laid.sumOf { it.size.toLong() }

	return section(
		"names told apart, block by block",
		"names, summed" to share(each.sumOf { it.each.size.toLong() }, entries),
		"names, across all blocks" to share(all.each.size, entries),
		"their bytes, summed" to
			bytes(each.sumOf { told -> told.each.sumOf { it.length.toLong() } }),
		"front coded in 16s, summed" to bytes(each.sumOf { it.frontCoded(16) }),
		"numbers, in whole bytes, summed" to
			bytes(
				each.indices.sumOf {
					val bits = 32 - Integer.numberOfLeadingZeros(maxOf(1, each[it].each.size - 1))

					laid[it].size.toLong() * ((bits + 7) / 8)
				},
			),
	)
}

private fun extensions(laid: List<Weighed>, entries: Long): Section {
	val with = laid.count { extension(it).length > 0 }
	val told = Told.of(laid.slices({ extension(it).length > 0 }) { extension(it) })
	val ranked = told.times.sortedArrayDescending()

	fun covered(most: Int): Figure = share(ranked.take(most).sumOf { it.toLong() }, with)

	return section(
		"extensions (folded, from the stem's end, the dot too)",
		"entries with one" to share(with, entries),
		"files with one" to
			share(
				laid.count { !folder(it) && extension(it).length > 0 },
				laid.count { !folder(it) },
			),
		"their bytes" to bytes(laid.sum { extension(it).length.toLong() }),
		"length" to
			Figure.Spread.of(laid.every({ extension(it).length > 0 }) { extension(it).length }),
		"told apart" to count(told.each.size),
		"bytes told apart" to bytes(told.each.sumOf { it.length.toLong() }),
		"held once" to share(told.times.count { it == 1 }, told.each.size),
		"entries of the 15 most held" to covered(15),
		"entries of the 255 most held" to covered(255),
		"entries of the 4,095 most held" to covered(4095),
		"stems told apart" to
			share(Told.of(laid.slices { stem(it) }).each.size, entries),
	)
}

/** How alike a name is to its folder's name before it: what coding each as its difference from that one would save. */
private fun siblings(laid: List<Weighed>, entries: Long): Section {
	val shared = laid.every({ before[it] >= 0 }) { name(it).shared(name(before[it])) }
	val names =
		laid.sumOf {
			it.block.names.size
				.toLong()
		}
	val saved = shared.sumOf { minOf(it, 255).toLong() }

	return section(
		"names beside the sibling before them",
		"entries with a sibling before" to share(shared.size, entries),
		"bytes shared at the start" to Figure.Spread.of(shared),
		"sharing none" to share(shared.count { it == 0 }, shared.size),
		"sharing 4 or more" to share(shared.count { it >= 4 }, shared.size),
		"bytes shared, in all" to bytes(saved),
		"names front coded in place (a byte for what is shared)" to
			bytes(names - saved + entries),
		"bytes shared, folded" to
			bytes(
				laid.sum({
					before[it] >= 0
				}) { minOf(255, folded(it).shared(folded(before[it]))).toLong() },
			),
		"bytes shared at the end" to
			bytes(
				laid.sum({
					before[it] >= 0
				}) { minOf(255, name(it).sharedAtEnd(name(before[it]))).toLong() },
			),
	)
}

private fun tree(laid: List<Weighed>, entries: Long): Section {
	val folders = laid.count { folder(it) }
	val children = laid.every({ folder(it) }) { children[it] }
	val under = laid.every({ folder(it) }) { block.end[it] - it - 1 }
	val back = laid.every({ it > 0 }) { it - block.parent[it] }
	val steps = laid.every({ it > 0 }) { depth[it] - depth[it - 1] }

	return section(
		"the tree",
		"folders" to share(folders, entries),
		"depth" to Figure.Spread.of(laid.every { depth[it] }),
		"children a folder" to Figure.Spread.of(children),
		"folders with none" to share(children.count { it == 0 }, folders),
		"folders with one" to share(children.count { it == 1 }, folders),
		"folders with more than 255" to share(children.count { it > 255 }, folders),
		"entries under a folder" to Figure.Spread.of(under),
		"folders with under 256 beneath" to share(under.count { it < 256 }, folders),
		"folders with under 65,536 beneath" to share(under.count { it < 65536 }, folders),
		"entries back to the parent" to Figure.Spread.of(back),
		"parents under 256 back" to share(back.count { it < 256 }, back.size),
		"parents under 65,536 back" to share(back.count { it < 65536 }, back.size),
		"steps of depth that are 0" to share(steps.count { it == 0 }, steps.size),
		"steps of depth that are +1" to share(steps.count { it == 1 }, steps.size),
		"steps of depth that are -1" to share(steps.count { it == -1 }, steps.size),
		"steps of depth below -1" to share(steps.count { it < -1 }, steps.size),
		"as parentheses (2 bits)" to bytes((entries + 3) / 4),
		"a byte of depth each" to bytes(entries),
		"an end for folders alone (4 B)" to bytes(4L * folders),
	)
}

private fun inodes(laid: List<Weighed>, entries: Long): Section {
	fun Weighed.stepFrom(entry: Int, other: Int): Long =
		block.inodes[entry] - (
			if (other < 0)
				0
			else
				block.inodes[other]
		)

	fun Weighed.stepSize(entry: Int, other: Int): Long =
		varint(zigzag(stepFrom(entry, other))).toLong()

	val widest =
		laid.maxOfOrNull { each ->
			(0 until each.size).maxOf { each.block.inodes[it].toULong() }
		}
			?: 0u

	return section(
		"inodes",
		"bits of the largest" to
			count(64 - java.lang.Long.numberOfLeadingZeros(widest.toLong())),
		"under 2^32" to share(laid.count { block.inodes[it] in 0 until (1L shl 32) }, entries),
		"under 2^40" to share(laid.count { block.inodes[it] in 0 until (1L shl 40) }, entries),
		"one more than the entry before's" to
			share(laid.count { stepFrom(it, it - 1) == 1L }, entries),
		"within 63 of the entry before's" to
			share(laid.count { stepSize(it, it - 1) == 1L }, entries),
		"within 8,191 of the entry before's" to
			share(laid.count { stepSize(it, it - 1) <= 2L }, entries),
		"as steps from the entry before, varints" to bytes(laid.sum { stepSize(it, it - 1) }),
		"as steps from the parent, varints" to
			bytes(laid.sum { stepSize(it, block.parent[it]) }),
		"as steps from the sibling before (or the parent), varints" to
			bytes(
				laid.sum {
					stepSize(
						it,
						if (before[it] >= 0)
							before[it]
						else
							block.parent[it],
					)
				},
			),
		"folders' alone (8 B)" to bytes(8 * laid.count { folder(it) }),
		"folders held again (one device and inode)" to
			count(laid.sumOf { it.again { entry -> it.folder(entry) } }),
		"others held again (hard links)" to
			count(laid.sumOf { it.again { entry -> !it.folder(entry) } }),
	)
}

private fun seen(laid: List<Weighed>, entries: Long): Section {
	val all = laid.every { block.seen[it] }
	val runs = laid.count { it == 0 || block.seen[it] != block.seen[it - 1] }

	return section(
		"when first seen",
		"unknown" to share(all.count { it == Seen.UNKNOWN }, entries),
		"known" to share(all.count { it != Seen.UNKNOWN }, entries),
		"times told apart" to
			count(
				all.sortedArray().let { sorted ->
					sorted.indices.count {
						it == 0 ||
							sorted[it] != sorted[it - 1]
					}
				},
			),
		"runs of one time" to count(runs),
		"as runs (8 B)" to bytes(8 * runs),
		"the known alone, with their entries (8 B)" to
			bytes(8L * all.count { it != Seen.UNKNOWN }),
	)
}

private fun devices(laid: List<Weighed>, entries: Long): Section {
	val runs = laid.count { it == 0 || block.device[it] != block.device[it - 1] }

	val byType =
		laid
			.flatMap { each ->
				each.block.devices.indices.map { device ->
					(each.block.devices[device].type ?: "of no known type") to
						(0 until each.size)
							.count {
								each.block.device[it] == device
							}.toLong()
				}
			}.groupBy({ it.first }) { it.second }
			.mapValues { it.value.sum() }
			.entries
			.sortedByDescending { it.value }

	return Section(
		"devices",
		listOf(
			Measure("devices, block by block", count(laid.sumOf { it.block.devices.size })),
			Measure("devices told apart", count(laid.flatMap { it.block.devices }.toSet().size)),
			Measure(
				"blocks on one device",
				share(
					laid
						.filter {
							it.block.devices.size == 1
						}.size,
					laid.size,
				),
			),
			Measure(
				"devices a block",
				Figure.Spread.of(
					laid
						.map {
							it.block.devices.size
						}.toIntArray(),
				),
			),
			Measure("runs of one device", count(runs)),
			Measure("as runs (6 B)", bytes(6 * runs)),
		) + byType.map { Measure("entries on ${it.key}", share(it.value, entries)) },
	)
}

/** The folders by device and inode, as each block finds them for the watcher. */
private fun folders(laid: List<Weighed>): Section {
	val keys =
		laid.sumOf {
			it.block.folders.keys
				.toLong()
		}

	val held =
		laid.sumOf {
			it.block.folders.size
				.toLong()
		}

	return section(
		"folders by device and inode",
		"keys" to count(keys),
		"folders" to count(held),
		"folders of a key another is of too" to count(held - keys),
	)
}

/**
 * Each column as the file writes it, compressed alone: how little there is to say of each, which is what holding it
 * well could come near. And the names in pieces, each compressed alone and so read without the rest, with how long
 * reading them all back takes: what searching names held so would cost.
 */
private fun compressed(laid: List<Weighed>): Section {
	fun column(write: ByteBuilder.(Weighed) -> Unit): ByteArray =
		ByteBuilder(1 shl 16).also { out -> laid.forEach { out.write(it) } }.toArray()

	fun steps(of: Weighed.(Int) -> Long): ByteArray =
		column { each ->
			(0 until each.size).forEach {
				unsigned(
					zigzag(
						each.of(it) -
							if (it == 0)
								0
							else
								each.of(it - 1),
					),
				)
			}
		}

	val names = column { add(it.block.names) }
	val folded = column { add(it.block.folded) }
	val namePieces = pieces(names)

	val columns =
		listOf(
			"depths, as steps" to steps { depth[it].toLong() },
			"names' lengths" to
				column { each ->
					(0 until each.size).forEach { unsigned(each.block.nameLength(it).toLong()) }
				},
			"names" to names,
			"names, folded" to folded,
			"kinds" to column { add(it.block.kinds) },
			"inodes, as steps" to steps { block.inodes[it] },
			"devices" to
				column { each ->
					(0 until each.size).forEach { unsigned(each.block.device[it].toLong()) }
				},
			"seen, as steps" to steps { block.seen[it].toLong() and 0xFFFFFFFFL },
			"stems' lengths" to
				column { each ->
					(0 until each.size).forEach { unsigned(each.block.stem[it].toLong()) }
				},
		)

	val reading =
		(1..TIMES).minOf {
			measureTime { namePieces.forEach { Zstd.decompress(it, PIECE) } }
		}

	return Section(
		"columns compressed alone (zstd $WHOLE_LEVEL, each whole)",
		columns.flatMap { (what, column) ->
			listOf(
				Measure("$what, as written", bytes(column.size)),
				Measure("$what, compressed", bytes(Zstd.compress(column, WHOLE_LEVEL).size)),
			)
		} +
			listOf(
				Measure(
					"names, zstd $PIECE_LEVEL in 64 KB pieces",
					bytes(
						namePieces.sumOf {
							it.size.toLong()
						},
					),
				),
				Measure("pieces", count(namePieces.size)),
				Measure(
					"reading every piece back, one thread, the best of $TIMES",
					Figure.Took(reading),
				),
				Measure(
					"names, folded, zstd $PIECE_LEVEL in 64 KB pieces",
					bytes(pieces(folded).sumOf { it.size.toLong() }),
				),
			),
	)
}

/**
 * How long searches take of the index as it is held now, and how much each finds: what holding it otherwise is
 * against. Each is also run on one thread alone, which is all the work it is, so that the two say how well the cores
 * share it; and with each core given fewer chunks at a time than a search gives it, to see whether they share it
 * better so.
 */
private fun searching(index: Index): Section {
	val context = SearchContext()

	fun took(times: Int, search: () -> Searched): Figure =
		Figure.Took(
			(1..times).minOf {
				measureTime { search() }
			},
		)

	return ForkJoinPool(1).use { alone ->
		Section(
			"searching as it is held now (the best of $SEARCH_TIMES; of $ALONE_TIMES on one thread)",
			SEARCHES.flatMap { text ->
				val query = QueryText.read(text).query

				listOf(
					Measure(
						"$text, found",
						count((index.search(query) as? Searched.Found)?.results?.size ?: -1),
					),
					Measure("$text, took", took(SEARCH_TIMES) { index.search(query) }),
					Measure(
						"$text, on one thread",
						took(ALONE_TIMES) { alone.submit(Callable { index.search(query) }).join() },
					),
				) +
					SLICES.map { chunks ->
						Measure(
							"$text, a core given $chunks of the chunks at a time, not $CHUNKS_A_SLICE",
							took(SEARCH_TIMES) { index.searched(query, context, chunks) },
						)
					}
			},
		)
	}
}

/**
 * What knowing which three bytes together each chunk's names have would save a search: of some texts searches are
 * after, how many chunks hold each, and how many a filter of so many bytes a chunk would say may hold it (a bit for
 * each three bytes together, by a hash of them, and a text may be there where each three of its bytes are).
 */
private fun filtered(index: Index): Section {
	val chunk = Chunk(Chunks.EACH)
	val texts = FILTERED.map { it.encodeToByteArray() }
	val sizes = listOf(1024, 2048, 4096, 8192)
	val seen = LongArray(1 shl 18)
	val distinct = ArrayList<Int>()
	val holding = IntArray(texts.size)
	val let = Array(sizes.size) { IntArray(texts.size) }
	val fill = DoubleArray(sizes.size)
	var chunks = 0

	fun hash(three: Int): Int = (three * -0x61c88647) ushr 8

	for (placed in index.placed)
		for (which in 0 until placed.block.chunks.count) {
			val read = placed.block.chunks.read(which, chunk)
			val names = read.folded
			val filters = sizes.map { LongArray(it / 8) }
			var count = 0

			seen.fill(0)
			for (at in 0 until read.count)
				for (i in read.nameAt[at] until read.nameAt[at + 1] - 2) {
					val three =
						(names[i].toInt() and 0xFF shl 16) or (names[i + 1].toInt() and 0xFF shl 8) or
							(names[i + 2].toInt() and 0xFF)

					if (seen[three ushr 6] ushr three and 1L == 0L) {
						seen[three ushr 6] = seen[three ushr 6] or (1L shl three)
						count++
						for (filter in filters) {
							val bit = hash(three) % (filter.size * 64)

							filter[bit ushr 6] = filter[bit ushr 6] or (1L shl bit)
						}
					}
				}
			distinct += count
			chunks++
			filters.forEachIndexed { size, filter ->
				fill[size] += filter.sumOf { it.countOneBits() }.toDouble() / (filter.size * 64)
			}
			texts.forEachIndexed { text, bytes ->
				if (Sought.holds(names, read.nameAt[read.count], bytes))
					holding[text]++
				filters.forEachIndexed { size, filter ->
					val may =
						(0..bytes.size - 3).all { i ->
							val three =
								(bytes[i].toInt() and 0xFF shl 16) or (bytes[i + 1].toInt() and 0xFF shl 8) or
									(bytes[i + 2].toInt() and 0xFF)
							val bit = hash(three) % (filter.size * 64)

							filter[bit ushr 6] ushr bit and 1L != 0L
						}

					if (may)
						let[size][text]++
				}
			}
		}

	return Section(
		"three bytes together in each chunk's names, and a filter of them",
		listOf(
			Measure("chunks", count(chunks)),
			Measure("threes told apart, a chunk", Figure.Spread.of(distinct.toIntArray())),
		) +
			sizes.mapIndexed { size, bytes ->
				Measure(
					"bits set in a filter of $bytes B, of 100",
					count((fill[size] * 100 / chunks).toInt()),
				)
			} +
			FILTERED.flatMapIndexed { text, said ->
				listOf(Measure("$said, chunks holding it", share(holding[text], chunks))) +
					sizes.mapIndexed { size, bytes ->
						Measure(
							"$said, chunks a filter of $bytes B lets by",
							share(let[size][text], chunks),
						)
					}
			},
	)
}

/** Texts searches are after, for [filtered]. */
private val FILTERED =
	listOf("config", "report", "2024", ".txt", ".pdf", "src", "doc", "readme", "invoice")

// ---- read back -----------------------------------------------------------------------------------------------

/**
 * How long reading every chunk of the index takes, on one thread: what a search pays to have the entries before it,
 * over what looking at them costs, and shares out over the cores it runs on. Each line reads the chunks' shape and
 * then what it names, since nothing is read of a chunk without its shape.
 */
private fun reading(index: Index): Section {
	val chunk = Chunk(Chunks.EACH)

	fun took(read: (Chunk) -> Unit): Figure =
		Figure.Took(
			(1..SEARCH_TIMES).minOf {
				measureTime {
					for (placed in index.placed)
						for (which in 0 until placed.block.chunks.count)
							read(placed.block.chunks.read(which, chunk))
				}
			},
		)

	return section(
		"reading every chunk, one thread (the best of $SEARCH_TIMES)",
		"chunks" to count(index.placed.sumOf { it.block.chunks.count }),
		"their shape" to took { },
		"and names, folded" to took { it.folded },
		"and names as they are" to took { it.original },
		"and first seen, and devices" to took { it.seen(0) },
		"and inodes" to took { it.inode(0) },
	)
}

/**
 * What the names a search looks in would take packed harder or less hard than they are, a chunk at a time as they
 * are, and how long unpacking them all would then take on one thread. Unpacking the names is most of what a search
 * pays to read a chunk, so this is what packing them otherwise would be chosen by. Below 0, zstd leaves out the part
 * of its packing that is slowest to undo.
 */
private fun packedOtherwise(index: Index): Section {
	val chunk = Chunk(Chunks.EACH)

	val names =
		index.placed.flatMap { placed ->
			(0 until placed.block.chunks.count).map { which ->
				placed.block.chunks
					.read(which, chunk)
					.let { it.folded.copyOf(it.nameAt[it.count]) }
			}
		}

	val into = ByteArray(names.maxOfOrNull { it.size } ?: 0)

	return Section(
		"names, folded, packed otherwise, a chunk at a time (unpacked on one thread, the best of $UNPACK_TIMES)",
		ZstdDecompressCtx().use { with ->
			NAME_LEVELS.flatMap { level ->
				val packed = names.map { Zstd.compress(it, level) }

				val took =
					(1..UNPACK_TIMES).minOf {
						measureTime {
							for (at in packed.indices)
								with.decompressByteArray(into, 0, names[at].size, packed[at], 0, packed[at].size)
						}
					}

				val what =
					if (level == Chunks.LEVEL)
						"zstd $level, as they are held"
					else
						"zstd $level"

				listOf(
					Measure(what, bytes(packed.sumOf { it.size.toLong() })),
					Measure("$what, unpacked in", Figure.Took(took)),
				)
			}
		},
	)
}

// ---- what it is measured with -------------------------------------------------------------------------------------

private const val WHOLE_LEVEL = 9
private const val PIECE_LEVEL = 3
private const val PIECE = 1 shl 16
private const val TIMES = 5

/** How many times each search is run, and each reading of the chunks: enough that the last are of code made fast. */
private const val SEARCH_TIMES = 40

/** How many times each search is run on one thread, where a broad one takes many times as long. */
private const val ALONE_TIMES = 10

/** How many chunks a core is given at a time instead, to see what that does. */
private val SLICES = listOf(16, 1)

/** How many times all the names are unpacked, at each level they are tried at. */
private const val UNPACK_TIMES = 10

/** The levels the names are tried at: three that pack less and unpack faster, the one they are held at, and one harder. */
private val NAME_LEVELS = listOf(-5, -3, -1, 1, Chunks.LEVEL, 9)

/** Searches of no one's files in particular: a letter most names hold, words, an extension, a kind, and a path. */
private val SEARCHES =
	listOf("e", "config", "report 2024", "*.txt", "ext:pdf", "is:dir src", "usr/share/doc")
private const val DOT = '.'.code.toByte()
private val DIGITS = '0'.code.toByte()..'9'.code.toByte()

/** [bytes] in pieces of 64 KB, each compressed alone. */
private fun pieces(bytes: ByteArray): List<ByteArray> =
	(bytes.indices step PIECE).map {
		Zstd.compress(bytes.copyOfRange(it, minOf(bytes.size, it + PIECE)), PIECE_LEVEL)
	}

/** How many bytes [value] is as a LEB128 varint, which is how the file writes its numbers. */
private fun varint(value: Long): Int =
	(70 - java.lang.Long.numberOfLeadingZeros(value or 1)) / 7

private fun zigzag(value: Long): Long = (value shl 1) xor (value shr 63)

private fun ByteBuilder.unsigned(value: Long) {
	var rest = value

	while (rest and 0x7FL.inv() != 0L) {
		add(((rest and 0x7F) or 0x80).toByte())
		rest = rest ushr 7
	}
	add(rest.toByte())
}

/** Some bytes of an array, as they lie in it: a name, or part of one, never copied out. */
private class Slice(
	private val bytes: ByteArray,
	private val from: Int,
	private val to: Int,
) : Comparable<Slice> {
	val length: Int get() = to - from

	override fun compareTo(other: Slice): Int =
		Arrays.compareUnsigned(bytes, from, to, other.bytes, other.from, other.to)

	inline fun count(holds: (Byte) -> Boolean): Int =
		(from until to).count {
			holds(bytes[it])
		}

	inline fun any(holds: (Byte) -> Boolean): Boolean =
		(from until to).any {
			holds(bytes[it])
		}

	/** Whether every byte [holds], of at least one. */
	inline fun all(holds: (Byte) -> Boolean): Boolean =
		length > 0 && (from until to).all { holds(bytes[it]) }

	fun startsWith(byte: Byte): Boolean = length > 0 && bytes[from] == byte

	/** How many capitals of ASCII there are: what folding changes of ASCII. */
	fun capitals(): Int = count { it in 'A'.code.toByte()..'Z'.code.toByte() }

	/** How many bytes are not [other]'s, which is as long. */
	fun differing(other: Slice): Int =
		(0 until length).count {
			bytes[from + it] !=
				other.bytes[other.from + it]
		}

	/** How many bytes this and [other] start with alike. */
	fun shared(other: Slice): Int =
		Arrays.mismatch(bytes, from, to, other.bytes, other.from, other.to).let {
			if (it < 0)
				length
			else
				it
		}

	/** How many bytes this and [other] end with alike. */
	fun sharedAtEnd(other: Slice): Int =
		(0 until minOf(length, other.length))
			.firstOrNull { bytes[to - 1 - it] != other.bytes[other.to - 1 - it] }
			?: minOf(length, other.length)

	fun into(out: ByteBuilder) = out.add(bytes, from, to)
}

/** Names told apart: [each] one once, in the order of their bytes, and how many [times] each was there. */
private class Told(
	val each: List<Slice>,
	val times: IntArray,
) {
	/**
	 * What the names come to front coded: in groups of [group], the first of each whole, and each after it as how
	 * much of the one before it starts with, how much more there is, and that; with 4 bytes a group to find it by.
	 */
	fun frontCoded(group: Int): Long =
		each.indices.sumOf { at ->
			val length = each[at].length

			if (at % group == 0) {
				4L + varint(length.toLong()) + length
			} else {
				val shared = each[at].shared(each[at - 1])

				0L + varint(shared.toLong()) + varint((length - shared).toLong()) + length - shared
			}
		}

	/** The names one after another, a zero after each: which no name holds. */
	fun joined(): ByteArray =
		ByteBuilder(1 shl 16)
			.also { out ->
				each.forEach {
					it.into(out)
					out.add(0)
				}
			}.toArray()

	companion object {
		fun of(slices: List<Slice>): Told {
			val sorted = slices.sorted()
			val firsts =
				sorted.indices.filter {
					it == 0 ||
						sorted[it].compareTo(sorted[it - 1]) != 0
				}

			return Told(
				firsts.map(sorted::get),
				IntArray(firsts.size) { firsts.getOrElse(it + 1) { sorted.size } - firsts[it] },
			)
		}
	}
}

/**
 * A block unpacked whole, each column an array as long as the block: what the figures here are worked out from, and
 * what a block was held as before it was held packed. It takes several times what the block does, for as long as it
 * is measured.
 */
private class Unpacked(
	private val of: Block,
) {
	private val columns = of.columns()

	val size: Int get() = of.size
	val root: Where get() = of.root
	val devices: List<Device> get() = of.devices
	val above: List<ByteArray> get() = of.above
	val folders: FoldersById get() = of.folders
	val parent: IntArray get() = columns.parent
	val nameAt: IntArray get() = columns.nameAt
	val names: ByteArray get() = columns.names
	val kinds: ByteArray get() = columns.kinds
	val inodes: LongArray get() = columns.inodes
	val seen: IntArray get() = columns.seen
	val device: IntArray = IntArray(size) { columns.device[it].toInt() and 0xFFFF }
	val folded: ByteArray = Fold.folded(columns.names)

	val end: IntArray =
		IntArray(size) { it + 1 }.also { end ->
			for (entry in size - 1 downTo 1)
				end[parent[entry]] = maxOf(end[parent[entry]], end[entry])
		}

	val stem: IntArray =
		IntArray(size) { Block.stemLength(names, nameAt[it], nameAt[it + 1]) }

	fun held(): List<Pair<String, Long>> = of.held()

	fun kindOf(entry: Int): Kind = Block.KINDS[kinds[entry].toInt()]

	fun nameLength(entry: Int): Int = nameAt[entry + 1] - nameAt[entry]
}

/** A block, with what measuring it needs worked out of it once. */
private class Weighed(
	of: Block,
) {
	val block = Unpacked(of)

	val size: Int get() = block.size

	/** How many folders each entry is under, within the block. */
	val depth: IntArray =
		IntArray(size).also {
			for (entry in 1 until size)
				it[entry] = it[block.parent[entry]] + 1
		}

	val children: IntArray =
		IntArray(size).also {
			for (entry in 1 until size)
				it[block.parent[entry]]++
		}

	/** The sibling before each entry; -1 for a folder's first. */
	val before: IntArray =
		IntArray(size) { -1 }.also { before ->
			val last = IntArray(size) { -1 }

			for (entry in 1 until size) {
				before[entry] = last[block.parent[entry]]
				last[block.parent[entry]] = entry
			}
		}

	fun folder(entry: Int): Boolean = block.kindOf(entry) == Kind.Directory

	fun name(entry: Int): Slice =
		Slice(
			block.names,
			block.nameAt[entry],
			block.nameAt[
				entry +
					1,
			],
		)

	fun folded(entry: Int): Slice =
		Slice(
			block.folded,
			block.nameAt[entry],
			block.nameAt[
				entry +
					1,
			],
		)

	fun stem(entry: Int): Slice =
		Slice(block.folded, block.nameAt[entry], block.nameAt[entry] + block.stem[entry])

	/** What follows the stem, folded: empty where the name is all stem. */
	fun extension(entry: Int): Slice =
		Slice(block.folded, block.nameAt[entry] + block.stem[entry], block.nameAt[entry + 1])

	/** How many of the entries that [hold] are on a device and of an inode that one before them is too. */
	inline fun again(hold: (Int) -> Boolean): Long =
		block.devices.indices.sumOf { device ->
			val inodes =
				(0 until size)
					.filter { block.device[it] == device && hold(it) }
					.map { block.inodes[it] }
					.sorted()

			(1 until inodes.size).count { inodes[it] == inodes[it - 1] }.toLong()
		}
}

private inline fun List<Weighed>.count(holds: Weighed.(Int) -> Boolean): Long =
	sumOf { each -> (0 until each.size).count { each.holds(it) }.toLong() }

private inline fun List<Weighed>.sum(
	holds: Weighed.(Int) -> Boolean = {
		true
	},
	of: Weighed.(Int) -> Long,
): Long =
	sumOf { each ->
		(0 until each.size).sumOf {
			if (each.holds(it))
				each.of(it)
			else
				0L
		}
	}

/** [of] every entry that [holds], block after block. */
private inline fun List<Weighed>.every(
	holds: Weighed.(Int) -> Boolean = { true },
	of: Weighed.(Int) -> Int,
): IntArray =
	IntBuilder(1 shl 16)
		.also { out ->
			forEach { each ->
				for (entry in 0 until each.size)
					if (each.holds(entry))
						out.add(each.of(entry))
			}
		}.toArray()

private inline fun List<Weighed>.slices(
	holds: Weighed.(Int) -> Boolean = {
		true
	},
	of: Weighed.(Int) -> Slice,
): List<Slice> =
	flatMap { each -> (0 until each.size).filter { each.holds(it) }.map { each.of(it) } }
