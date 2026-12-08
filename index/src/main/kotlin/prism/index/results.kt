package prism.index

/*
 * What a search found, and the order it is given in. A search walks each placed block of an index and keeps, for each,
 * the entries that passed with their scores, and the names of the first of them ([First]): a [Results.Part]. The
 * results are all the parts' entries, put in order, which is done from what the walk kept: a block is not read again
 * to order what was found in it.
 *
 * Three different numbers say where a result is, and each is a type of its own so that none can be given for another:
 * its place among the results as they are given, best first (the index a caller asks by); its [Position] among every
 * part's entries laid end to end, which is what the order is an order of; and where it is within its own part. Which
 * part a position is in is worked out in one place ([Laid]), and an entry and its score are one number ([Hit]), so
 * the two can never be of different lengths or out of step.
 */

/** An entry a search found in a block, and its score: one number, the score above the entry. */
@JvmInline
internal value class Hit(
	val packed: Long,
) {
	/** Which entry of its block it is. */
	val entry: Int get() = packed.toInt()

	/** What it scored: what puts it where it is among the results ([Ranking]). */
	val score: Int get() = (packed ushr 32).toInt()

	companion object {
		fun of(entry: Int, score: Int): Hit =
			Hit((score.toLong() shl 32) or (entry.toLong() and 0xFFFFFFFFL))
	}
}

/** The entries a walk found in a block, each with its score, in the block's order. */
internal class Hits(
	private val packed: LongArray,
) {
	val size: Int get() = packed.size

	operator fun get(at: Int): Hit = Hit(packed[at])

	/** Where among these [entry] is, which is one of them: they are in the block's order, so found by halving. */
	fun placeOf(entry: Int): Int {
		tailrec fun within(from: Int, to: Int): Int {
			check(from < to) { "an entry kept among the first is one that was found" }

			val middle = (from + to) ushr 1
			val there = Hit(packed[middle]).entry

			return when {
				there == entry -> middle
				there < entry -> within(middle + 1, to)
				else -> within(from, middle)
			}
		}

		return within(0, packed.size)
	}

	companion object {
		/** The first [count] of [found], as they are now: [found] is whoever found them's to write over. */
		fun of(found: LongArray, count: Int): Hits = Hits(found.copyOf(count))

		/** [slices], which are of one block and in its order, as one. */
		fun joined(slices: List<Hits>): Hits =
			slices.singleOrNull() ?: Hits(
				LongArray(slices.sumOf { it.size }).also { all ->
					slices.fold(0) { at, slice ->
						slice.packed.copyInto(all, at)
						at + slice.size
					}
				},
			)
	}
}

/**
 * One of the first of what was found, by score and then by name: which of what was found it is ([at]: the entry of
 * its block, as a walk keeps it; then how far into its part's hits, and then into all the results', as they are
 * joined), with its score and its name, folded. The name is the walk's copy: what puts the first results in order
 * is read from these, and never from the block again.
 */
internal class First(
	val at: Int,
	val score: Int,
	val name: ByteArray,
) {
	/** This, counted from [by] further back: one of a part as one of them all. */
	fun moved(by: Int): First =
		if (by == 0)
			this
		else
			First(at + by, score, name)

	companion object {
		/** Best first: the highest score, then the name that comes first ([Results.byNameOrder]), then the path. */
		val ORDER: Comparator<First> =
			Comparator { one, other ->
				when {
					one.score != other.score -> other.score.compareTo(one.score)
					else ->
						Results
							.byNameOrder(one.name, 0, one.name.size, other.name, 0, other.name.size)
							.takeIf { it != 0 }
							?: one.at.compareTo(other.at)
				}
			}

		/**
		 * The first of a block's [hits], from what each of those who walked it [kept] of the entries it found: each
		 * by where it is among the hits.
		 */
		fun joined(kept: List<List<First>>, hits: Hits): List<First> =
			(kept.singleOrNull() ?: kept.flatten().sortedWith(ORDER).take(Results.EXACT))
				.map { First(hits.placeOf(it.at), it.score, it.name) }
	}
}

/**
 * The first [most] of the entries of a block that walks find, by score and then name and then entry
 * ([First.ORDER]), kept as they go: each entry found is offered once, while its name is there to be read, and one
 * that comes after the last of those kept is passed over with one look. The slices of a block that one core walks
 * are offered to the same one, one slice after another and in any order, so there are as many of these as cores and
 * not as slices, and each has seen enough to pass over nearly all it is offered. It is changed, and is one thread's
 * at a time.
 */
internal class Firsts(
	private val most: Int,
) {
	private val kept = ArrayList<First>(most * 2)

	/** The last of the first [most] offered so far, once there have been more than that. */
	private var last: First? = null

	/** The [entry] found, of [score], named as [names] has it folded from [from] to [to]. */
	fun offer(
		score: Int,
		entry: Int,
		names: ByteArray,
		from: Int,
		to: Int,
	) {
		val last = last

		if (last != null &&
			(score < last.score || (score == last.score && after(entry, names, from, to, last)))
		)
			return

		kept += First(entry, score, names.copyOfRange(from, to))
		if (kept.size == most * 2)
			cut()
	}

	/** Whether [entry], named so, comes after [last], which scored the same: by name, and by entry where named alike. */
	private fun after(
		entry: Int,
		names: ByteArray,
		from: Int,
		to: Int,
		last: First,
	): Boolean {
		val order = Results.byNameOrder(names, from, to, last.name, 0, last.name.size)

		return order > 0 || (order == 0 && entry > last.at)
	}

	private fun cut() {
		kept.sortWith(First.ORDER)
		kept.subList(most, kept.size).clear()
		last = kept.last()
	}

	/** The first [most], best first. */
	fun kept(): List<First> {
		if (kept.size > most)
			cut()
		else
			kept.sortWith(First.ORDER)

		return kept.toList()
	}
}

/**
 * A name's extension, in lower case, as one number: what follows the name's last dot, where that is not its first
 * byte and something follows it (`photo.JPG`'s is `jpg`, `archive.tar.gz`'s is `gz`, and `.gitignore` and `Makefile`
 * have [NONE]). Its bytes are the number's, the first the lowest, so two are the same extension exactly where they
 * are the same number, and a million names' extensions can be looked up without a text being made for any. One
 * longer than [LONGEST] bytes is [NONE] too: nothing known by its extension has one so long.
 */
@JvmInline
value class Extension private constructor(
	val packed: Long,
) {
	companion object {
		/** No extension, or one too long to be one anything is known by. */
		val NONE = Extension(0)

		/** The most bytes an extension has. */
		const val LONGEST = 8

		private const val DOT = '.'.code.toByte()

		/** The extension of the [name] of a file. */
		fun of(name: String): Extension =
			name.toByteArray().let { of(Fold.folded(it), 0, it.size) }

		/** The extension of the name that is [folded]'s bytes from [from] up to [to], which are in lower case. */
		internal fun of(folded: ByteArray, from: Int, to: Int): Extension {
			var dot = to - 1

			while (dot > from && folded[dot] != DOT)
				dot--

			if (dot <= from || dot == to - 1 || to - dot - 1 > LONGEST)
				return NONE

			var packed = 0L

			for (at in to - 1 downTo dot + 1)
				packed = (packed shl 8) or (folded[at].toLong() and 0xFF)

			return Extension(packed)
		}
	}
}

/** A result's place among every part's entries, laid end to end in the order the parts are in. */
@JvmInline
internal value class Position(
	val value: Int,
)

/**
 * Where each part's entries are among them all laid end to end: [sizes] are how many each part has, in order. A part
 * with none takes no room, so the part a position is in is never one of those, however many there are and wherever
 * they come.
 */
internal class Laid(
	sizes: List<Int>,
) {
	/** Where each part starts, and, after the last, where they all end. */
	private val starts: IntArray = sizes.runningFold(0, Int::plus).toIntArray()

	/** How many entries there are in all. */
	val total: Int get() = starts.last()

	/** The position of the [within]th entry of the [part]th part. */
	fun positionOf(part: Int, within: Int): Position = Position(starts[part] + within)

	/**
	 * What [read] makes of where [position] is: which part, and how far into it. The part is the last that starts at
	 * or before the position: the one after it starts past the position, so it holds it, and is not empty.
	 */
	inline fun <T> at(position: Position, read: (part: Int, within: Int) -> T): T {
		require(position.value in 0 until total) { "position ${position.value} of $total" }

		var low = 0
		var high = starts.size - 2

		while (low < high) {
			val middle = (low + high + 1) ushr 1

			if (starts[middle] <= position.value)
				low = middle
			else
				high = middle - 1
		}

		return read(low, position.value - starts[low])
	}
}

/**
 * The entries a search found, best first: by their scores ([Ranking]), and among equals by name, from A to Z but with
 * a name's numbers from the greatest down, so that names that differ by a date or a number (`backup_2026_11_13`,
 * `IMG_1002`) come the latest first; among equal names, by path. Each is made into an [Entry] when it is asked for, so
 * a search that finds a million entries keeps a few million numbers, not a million paths; [nameOf] and [kindOf] say
 * what a result is without making its path.
 *
 * A result asked about by its place is read from the chunk of its block it is in, which suits the few rows a window
 * shows. What is wanted of every result is asked for all at once ([noted], [names]), and read a chunk at a time.
 */
class Results internal constructor(
	private val parts: List<Part>,
) : AbstractList<Entry>() {
	/** The entries found in one placed block of an index, each with its score, in the block's order. */
	internal class Part(
		val index: Index,
		val placed: Int,
		val hits: Hits,
		/** The first of [hits] by score and then name, best first: at least those that are among the first of all. */
		val first: List<First>,
	) {
		val block: Block get() = index.placed[placed].block
	}

	private val laid = Laid(parts.map { it.hits.size })

	/** Each result's position, best first. */
	private val order: IntArray = ranked()

	override val size: Int get() = laid.total

	override fun get(index: Int): Entry =
		at(index) { part, hit -> part.index.entryAt(part.placed, hit.entry) }

	/** The name of the [index]th result, as text. */
	fun nameOf(index: Int): String =
		at(index) { part, hit ->
			val chunk = part.block.holding(hit.entry)
			val at = hit.entry - chunk.first

			String(chunk.original, chunk.nameAt[at], chunk.nameLength(at), Charsets.UTF_8)
		}

	fun kindOf(index: Int): Kind = at(index) { part, hit -> part.block.kindOf(hit.entry) }

	/** What is made of a result from what is known of it without its path: one byte, to keep a million of. */
	fun interface Noting {
		/** [dotted]: whether its name starts with a dot. */
		fun of(kind: Kind, extension: Extension, dotted: Boolean): Byte
	}

	/**
	 * What [noting] makes of every result, best first: what a listing's filters need of each. Read a chunk at a time
	 * on whatever cores are free, each chunk that holds a result once more after the search read it; nothing is made
	 * of a name but its [Extension].
	 */
	fun noted(noting: Noting): ByteArray =
		ByteArray(size).also { notes ->
			each { rank, chunk, at ->
				val from = chunk.nameAt[at]
				val to = chunk.nameAt[at + 1]

				notes[rank] =
					noting.of(
						chunk.kind(at),
						Extension.of(chunk.folded, from, to),
						to > from && chunk.folded[from] == DOT,
					)
			}
		}

	/** Every result's name, as text, best first: what puts them all in another order reads them here, at once. */
	fun names(): List<String> =
		arrayOfNulls<String>(size)
			.also { names ->
				each { rank, chunk, at ->
					names[rank] =
						String(chunk.original, chunk.nameAt[at], chunk.nameLength(at), Charsets.UTF_8)
				}
			}.map { checkNotNull(it) }

	/**
	 * [read] given every result, each as its rank and where it is in a chunk that is [read]'s for that call alone:
	 * in the order the blocks hold them, so each chunk with a result in it is read once, and on every core.
	 */
	private fun each(read: (rank: Int, chunk: Chunk, at: Int) -> Unit) {
		val ranks =
			IntArray(size).also { ranks ->
				order.forEachIndexed { rank, position ->
					ranks[position] =
						rank
				}
			}

		val slices =
			parts.indices.flatMap { which ->
				(0 until parts[which].hits.size step SLICE).map { which to it }
			}

		Searching.run {
			slices.parallelStream().forEach { (which, start) ->
				val part = parts[which]
				val chunks = part.block.chunks
				val chunk = Chunk(Chunks.EACH)
				var filled = -1

				for (found in start until minOf(start + SLICE, part.hits.size)) {
					val entry = part.hits[found].entry

					if (entry / Chunks.EACH != filled) {
						filled = entry / Chunks.EACH
						chunks.read(filled, chunk)
					}
					read(ranks[laid.positionOf(which, found).value], chunk, entry - chunk.first)
				}
			}
		}
	}

	/** The [index]th result's score: what put it where it is. */
	fun scoreOf(index: Int): Int = at(index) { _, hit -> hit.score }

	/** What [read] makes of the [index]th result, best first: the part that found it, and what it found. */
	private inline fun <T> at(index: Int, read: (Part, Hit) -> T): T {
		if (index !in 0 until size)
			throw IndexOutOfBoundsException("$index of $size")

		return placed(Position(order[index]), read)
	}

	/** What [read] makes of the result at [position]: the part that found it, and what it found. */
	private inline fun <T> placed(position: Position, read: (Part, Hit) -> T): T =
		laid.at(position) { part, within -> read(parts[part], parts[part].hits[within]) }

	/**
	 * Every result's position, in order of score from the highest: a counting sort, which leaves equals in the order
	 * they are taken in, which is that of their paths, since a block holds its entries so. The first [EXACT] results
	 * are then put in the order of their names among equals, and only those: past them, equals stay in the order of
	 * their paths. Which those are, and their names, each walk kept as it went ([First]), so it is the first of a few
	 * thousand names that are sorted here, whatever was found.
	 */
	private fun ranked(): IntArray {
		val counts = IntArray(Ranking.MOST + 1)

		for (part in parts)
			for (found in 0 until part.hits.size)
				counts[part.hits[found].score]++

		// Where each score's results begin: the best score's first.
		val begins = IntArray(Ranking.MOST + 1)
		var at = 0

		for (score in Ranking.MOST downTo 0) {
			begins[score] = at
			at += counts[score]
		}

		val order = IntArray(at)
		val next = begins.copyOf()

		parts.forEachIndexed { which, part ->
			for (found in 0 until part.hits.size)
				order[next[part.hits[found].score]++] = laid.positionOf(which, found).value
		}

		// The first of them all, each by its position: among every part's first, which hold them.
		val first =
			parts
				.flatMapIndexed { which, part ->
					part.first.map { it.moved(laid.positionOf(which, 0).value) }
				}.sortedWith(First.ORDER)
				.take(EXACT)

		val picked =
			java.util.BitSet(order.size).also { picked ->
				first.forEach {
					picked.set(it.at)
				}
			}

		// Each score that has some of them: those first, in the order of their names, and then the rest as they were.
		first.groupBy { it.score }.forEach { (score, named) ->
			val from = begins[score]
			val rest = IntArray(counts[score] - named.size)
			var filled = 0

			for (place in from until from + counts[score])
				if (!picked[order[place]])
					rest[filled++] = order[place]

			named.forEachIndexed { place, it -> order[from + place] = it.at }
			rest.copyInto(order, from + named.size)
		}

		return order
	}

	companion object {
		/** Nothing found. */
		val NONE = Results(emptyList())

		/** The results of several searches as one, best first among them all: an index's and those of places beside it. */
		fun of(results: List<Results>): Results =
			// One search's results are in their order already: putting them in it again would be a second sort of
			// every one of them, which a search of an index with nothing beside it would pay for nothing.
			results.singleOrNull() ?: Results(results.flatMap { it.parts })

		/**
		 * How many of the first results are in the order of their names among equals, whatever was found: as many as
		 * anybody reads down a listing for the order's sake, and few enough that picking them out of a million equals
		 * is one look at each, as it is found ([Firsts]).
		 */
		internal const val EXACT = 1_000

		/** How many of a part's results are read on one core, where every one of them is ([each]). */
		private const val SLICE = 1 shl 16

		/**
		 * The order of two names among results otherwise equal: byte by byte from the least, which is from A to Z,
		 * but a run of digits as the number it is, and from the greatest: `a_2026` before `a_2025` before `b_2027`,
		 * and `img_10` before `img_9`. So what differs by a date or a count comes the latest first, and everything
		 * else as a listing has it. Bytes are compared unsigned, which is the order of UTF-8's characters.
		 */
		internal fun byNameOrder(
			a: ByteArray,
			aFrom: Int,
			aTo: Int,
			b: ByteArray,
			bFrom: Int,
			bTo: Int,
		): Int {
			fun digit(byte: Byte) = byte in ZERO..NINE

			tailrec fun from(i: Int, j: Int): Int {
				if (i == aTo || j == bTo)
					return (aTo - i).compareTo(bTo - j)

				if (!digit(a[i]) || !digit(b[j]))
					return if (a[i] == b[j])
						from(i + 1, j + 1)
					else
						(a[i].toInt() and 0xFF).compareTo(b[j].toInt() and 0xFF)

				// Two numbers: without the zeros before them, the longer is the greater, and of two as long, the
				// one greater at the first digit they differ in.
				val aDigits = pastWhile(a, i, aTo, ::digit)
				val bDigits = pastWhile(b, j, bTo, ::digit)
				val aFirst = pastWhile(a, i, aDigits) { it == ZERO }
				val bFirst = pastWhile(b, j, bDigits) { it == ZERO }

				val greater =
					(aDigits - aFirst).compareTo(bDigits - bFirst).takeIf { it != 0 }
						?: java.util.Arrays.compare(a, aFirst, aDigits, b, bFirst, bDigits)

				// The greater number is the first.
				return if (greater != 0)
					-greater
				else
					from(aDigits, bDigits)
			}

			return from(aFrom, bFrom)
		}

		/** The first place from [from] up to [to] whose byte [holds] does not take; [to] where it takes them all. */
		private inline fun pastWhile(
			bytes: ByteArray,
			from: Int,
			to: Int,
			holds: (Byte) -> Boolean,
		): Int {
			var at = from

			while (at < to && holds(bytes[at]))
				at++

			return at
		}

		private const val DOT = '.'.code.toByte()
		private const val ZERO = '0'.code.toByte()
		private const val NINE = '9'.code.toByte()
	}
}
