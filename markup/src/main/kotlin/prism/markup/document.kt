package prism.markup

/*
 * A document as Markdown can write it: blocks (paragraphs, headings, lists, quotes, code, tables, rules), and in them
 * inlines (text, emphasis, code, links, pictures, line breaks). It is what HTML is read as ([Document.of]) and what is
 * written as Markdown or as plain text (markdown.kt), so the two are one reading of the HTML, written two ways.
 *
 * HTML says how text looks in two ways, and pages copied use both: by elements (`<b>`, `<em>`) and by styles
 * (`<span style="font-weight:700">`, which is all Google Docs writes, around a `<b style="font-weight:normal">` that
 * is not bold at all). So how text is set is worked out as the tree is walked, element by element, into [Marks] that
 * each run of text carries; and only once a paragraph's runs are all known are they grouped into Markdown's nested
 * inlines. That way a `<b>` around a whole document's paragraphs, or a style that undoes what its element said, comes
 * out as it looks.
 */

/** A document: its blocks, in order. */
data class Document(
	val blocks: List<Block>,
) {
	/**
	 * Whether there is more to this than its text: a heading, a list, a link, emphasis, a table. A document that is
	 * only paragraphs of plain text, or only one block of code (as an editor copies code, coloured), has nothing
	 * Markdown would keep that its text alone does not.
	 */
	val rich: Boolean by lazy {
		blocks.singleOrNull() !is Block.Code &&
			blocks.any { block ->
				block !is Block.Paragraph || block.inlines.any { it.marked }
			}
	}

	/** The text of the heading the document starts with, where it starts with one. */
	val headline: String? by lazy {
		(blocks.firstOrNull() as? Block.Heading)?.inlines?.let(::plainOf)?.trim()?.takeIf {
			it.isNotEmpty()
		}
	}

	companion object {
		/** What [html] means, as Markdown's blocks. */
		fun of(html: String): Document = of(Html.read(html))

		/** What [root] and everything in it mean, as Markdown's blocks. */
		fun of(root: Node.Element): Document =
			Document(Flow().apply { walk(root, Marks.NONE) }.blocks())
	}
}

/** A block of a document. */
sealed interface Block {
	data class Paragraph(
		val inlines: List<Inline>,
	) : Block

	data class Heading(
		val level: Level,
		val inlines: List<Inline>,
	) : Block

	/** A list, each of its items blocks of their own; numbered from [start], where it is [numbered]. */
	data class Items(
		val numbered: Numbered?,
		val items: List<Item>,
	) : Block

	data class Quote(
		val blocks: List<Block>,
	) : Block

	/** Code, line for line, in [language] where it says which. */
	data class Code(
		val text: String,
		val language: String?,
	) : Block

	/** A table: its first row the head, as Markdown's tables have one, and the rest under it. */
	data class Table(
		val head: List<List<Inline>>,
		val rows: List<List<List<Inline>>>,
	) : Block

	data object Rule : Block
}

/** A heading's level, 1 to 6, as HTML's `<h1>` to `<h6>` have them. */
@JvmInline
value class Level(
	val value: Int,
) {
	init {
		require(value in 1..6) { "a heading's level is 1 to 6" }
	}
}

/** That a list is numbered, and the number it starts at. */
data class Numbered(
	val start: Int,
)

/** An item of a list: its blocks, and whether it is ticked, where it is a task's (as GitHub's lists have them). */
data class Item(
	val blocks: List<Block>,
	val ticked: Boolean? = null,
)

/** An inline of a paragraph, a heading or a table's cell. */
sealed interface Inline {
	data class Text(
		val text: String,
	) : Inline

	data class Strong(
		val inlines: List<Inline>,
	) : Inline

	data class Emphasis(
		val inlines: List<Inline>,
	) : Inline

	data class Strike(
		val inlines: List<Inline>,
	) : Inline

	data class Code(
		val text: String,
	) : Inline

	data class Link(
		val inlines: List<Inline>,
		val target: Target,
	) : Inline

	data class Picture(
		val alt: String,
		val target: Target,
	) : Inline

	/** A line broken where it is, inside a paragraph (`<br>`). */
	data object Break : Inline

	/** Whether this is more than text: emphasis, code, a link that is not just its own address written out. */
	val marked: Boolean
		get() =
			when (this) {
				is Text, Break -> false
				is Link -> plainOf(inlines).trim() != target.href || target.title != null
				else -> true
			}
}

/** Where a link or a picture points, and its title, where it has one. */
data class Target(
	val href: String,
	val title: String? = null,
)

/** How a run of text is set: what of Markdown's emphasis it has, and the link it is part of. */
internal data class Marks(
	val strong: Boolean = false,
	val emphasis: Boolean = false,
	val strike: Boolean = false,
	val code: Boolean = false,
	val link: Target? = null,
) {
	companion object {
		val NONE = Marks()
	}
}

/** What a paragraph is made of before it is grouped into inlines: runs of text, pictures and line breaks. */
internal sealed interface Run {
	data class Words(
		val text: String,
		val marks: Marks,
	) : Run

	data class Pictured(
		val picture: Inline.Picture,
		val link: Target?,
	) : Run

	data object Break : Run
}

/** The text of [inlines], everything about how it is set left out: a picture is its description. */
internal fun plainOf(inlines: List<Inline>): String =
	inlines.joinToString("") {
		when (it) {
			is Inline.Text -> it.text
			is Inline.Code -> it.text
			is Inline.Strong -> plainOf(it.inlines)
			is Inline.Emphasis -> plainOf(it.inlines)
			is Inline.Strike -> plainOf(it.inlines)
			is Inline.Link -> plainOf(it.inlines)
			is Inline.Picture -> it.alt
			Inline.Break -> "\n"
		}
	}

/** Elements whose content is never shown. */
private val HIDDEN =
	setOf(
		"head",
		"script",
		"style",
		"title",
		"template",
		"meta",
		"link",
		"noscript",
		"svg",
		"math",
		"canvas",
		"iframe",
		"object",
		"embed",
		"select",
		"datalist",
		"button",
		"input",
		"textarea",
		"audio",
		"video",
		"map",
		"area",
		"base",
		"param",
		"source",
		"track",
	)

/** Elements that hold blocks, and are no block of their own: their content is read as if they were not there. */
private val CONTAINERS =
	setOf(
		"",
		"html",
		"body",
		"div",
		"section",
		"article",
		"header",
		"footer",
		"main",
		"nav",
		"aside",
		"figure",
		"figcaption",
		"address",
		"details",
		"summary",
		"center",
		"form",
		"fieldset",
		"legend",
		"hgroup",
		"dialog",
		"p",
		"dl",
		"dt",
		"dd",
		"caption",
		"picture",
	)

/** Elements that are blocks: what ends the paragraph before them. */
private val BLOCKS =
	CONTAINERS +
		setOf(
			"h1",
			"h2",
			"h3",
			"h4",
			"h5",
			"h6",
			"ul",
			"ol",
			"menu",
			"dir",
			"li",
			"blockquote",
			"pre",
			"table",
			"hr",
		) +
		setOf("tr", "td", "th", "thead", "tbody", "tfoot")

/** Fonts whose names say they are of one width, which is how an editor's code looks when copied. */
private val MONOSPACE =
	listOf("mono", "courier", "consolas", "menlo", "monaco", "code", "terminal", "fixed")

/** How long an address written into a page (a `data:` picture) may be and still be written into the Markdown. */
private const val LONGEST_ADDRESS = 2048

private fun Node.Element.hidden(): Boolean =
	name in HIDDEN || style["display"] == "none" || attributes.containsKey("hidden")

/** Whether [element] is laid out as code is: its spaces and line breaks kept, in a font of one width. */
private fun preformatted(element: Node.Element): Boolean =
	element.name == "pre" ||
		(
			element.name in BLOCKS &&
				element.style["white-space"].let { it == "pre" || it == "pre-wrap" } &&
				element.style["font-family"].orEmpty().let { family ->
					MONOSPACE.any { it in family }
				}
		)

/** How text inside [element] is set, from how text around it is: by what the element is, then by its style. */
private fun Marks.under(element: Node.Element): Marks {
	val named =
		when (element.name) {
			"b", "strong" -> copy(strong = true)
			"i", "em", "cite", "dfn", "var" -> copy(emphasis = true)
			"s", "strike", "del" -> copy(strike = true)
			"code", "kbd", "samp", "tt" -> copy(code = true)
			"a" ->
				element["href"]
					?.let(
						::targetOf,
					)?.let { copy(link = it.copy(title = element["title"])) }
					?: this
			else -> this
		}

	val style = element.style
	val weight = style["font-weight"]
	val strong =
		when {
			weight == null -> named.strong
			weight == "bold" || weight == "bolder" -> true
			weight == "normal" || weight == "lighter" -> false
			else -> weight.toIntOrNull()?.let { it >= 600 } ?: named.strong
		}

	val emphasis =
		when (style["font-style"]) {
			null -> named.emphasis
			"italic", "oblique" -> true
			else -> false
		}

	val strike =
		named.strike ||
			listOfNotNull(style["text-decoration"], style["text-decoration-line"]).any {
				"line-through" in
					it
			}

	val code =
		named.code ||
			style["font-family"]?.let { family -> MONOSPACE.any { it in family } } == true

	return named.copy(strong = strong, emphasis = emphasis, strike = strike, code = code)
}

/** Where a link written [href] points; none, for one that runs a script, which is nowhere a document can point. */
private fun targetOf(href: String): Target? =
	href
		.trim()
		.takeIf { it.isNotEmpty() && !it.startsWith("javascript:", ignoreCase = true) }
		?.let(::Target)

/**
 * A part of a document as it is read: the blocks so far, and the runs of the paragraph being read, which is ended (and
 * becomes a block) as a block begins. Where it is [flat], what it reads is one paragraph whatever is in it, its blocks
 * a line each: what a heading, or a table's cell, can hold.
 */
private class Flow(
	val flat: Boolean = false,
) {
	private val done = ArrayList<Block>()
	private val runs = ArrayList<Run>()

	fun blocks(): List<Block> {
		end()

		return done.toList()
	}

	/** The runs read, for a flat flow, and a line break between what were blocks. */
	fun inlines(): List<Inline> = inlinesOf(runs)

	private fun end() {
		paragraphsOf(runs)
			.map(::inlinesOf)
			.filter { it.isNotEmpty() }
			.forEach { done.add(Block.Paragraph(it)) }
		runs.clear()
	}

	/** A block begun: the paragraph before it ended, or, flat, a line broken. */
	private fun begin() {
		if (flat)
			runs.add(Run.Break)
		else
			end()
	}

	private fun add(block: Block) {
		if (flat) {
			runs.add(Run.Break)
			runs.add(Run.Words(plainBlock(block), Marks.NONE))
			runs.add(Run.Break)
		} else {
			end()
			done.add(block)
		}
	}

	fun walk(node: Node, marks: Marks) {
		when (node) {
			is Node.Text -> runs.add(Run.Words(node.text, marks))
			is Node.Element -> element(node, marks)
		}
	}

	private fun children(element: Node.Element, marks: Marks) =
		element.children.forEach {
			walk(it, marks)
		}

	private fun element(element: Node.Element, outer: Marks) {
		if (element.hidden())
			return

		val marks = outer.under(element)

		when {
			element.name == "br" -> runs.add(Run.Break)
			element.name == "img" -> picture(element, marks)
			element.name == "hr" -> add(Block.Rule)
			preformatted(element) -> add(Block.Code(codeOf(element), languageOf(element)))
			element.name.isHeading() ->
				add(
					Block.Heading(
						Level(element.name[1].digitToInt()),
						// A heading is bold already: bold inside it says nothing more.
						flatOf(element, marks.copy(strong = false)) { it.copy(strong = false) },
					),
				)
			element.name in setOf("ul", "ol", "menu", "dir") -> add(listOf(element, marks))
			element.name == "li" -> add(Block.Items(null, listOf(itemOf(element, marks))))
			element.name == "blockquote" -> add(Block.Quote(blocksOf(element, marks)))
			element.name == "table" -> table(element, marks)
			element.name == "dt" -> {
				begin()
				children(element, marks.copy(strong = true))
				begin()
			}
			element.name in BLOCKS -> {
				begin()
				children(element, marks)
				begin()
			}
			else -> children(element, marks)
		}
	}

	private fun picture(element: Node.Element, marks: Marks) {
		val alt = element["alt"].orEmpty().trim()
		val src = element["src"]?.trim().orEmpty()

		when {
			src.isNotEmpty() && src.length <= LONGEST_ADDRESS ->
				runs.add(Run.Pictured(Inline.Picture(alt, Target(src, element["title"])), marks.link))
			// A picture held in the page itself, too long to write: what it shows, said in words, where it is said.
			alt.isNotEmpty() -> runs.add(Run.Words(alt, marks))
		}
	}

	private fun listOf(element: Node.Element, marks: Marks): Block.Items {
		val items = ArrayList<Item>()

		for (child in element.children) {
			when {
				child is Node.Text && child.text.isBlank() -> Unit
				child is Node.Element && child.hidden() -> Unit
				child is Node.Element && child.name == "li" -> items.add(itemOf(child, marks))
				// A list right inside a list, as Google Docs nests them: the item before it holds it.
				child is Node.Element && child.name in setOf("ul", "ol") && items.isNotEmpty() -> {
					val last = items.removeAt(items.lastIndex)

					items.add(last.copy(blocks = last.blocks + listOf(child, marks)))
				}
				else -> {
					val blocks = Flow().apply { walk(child, marks) }.blocks()

					if (blocks.isNotEmpty())
						items.add(Item(blocks))
				}
			}
		}

		val numbered =
			(element.name == "ol").takeIf { it }?.let {
				Numbered(element["start"]?.trim()?.toIntOrNull()?.coerceIn(0, 999_999_999) ?: 1)
			}

		return Block.Items(numbered, items.toList())
	}

	private fun itemOf(element: Node.Element, marks: Marks): Item {
		val box = firstBox(element)

		return Item(blocksOf(element, marks), box?.attributes?.containsKey("checked"))
	}

	/** The tick box a task's item starts with (GitHub's), where it starts with one. */
	private fun firstBox(element: Node.Element): Node.Element? =
		element.children.firstNotNullOfOrNull { child ->
			when {
				child is Node.Element && child.name == "input" ->
					child.takeIf { it["type"]?.lowercase() == "checkbox" }
				child is Node.Element && child.name in
					setOf(
						"p",
						"label",
						"span",
						"div",
					)
				-> firstBox(child)
				else -> null
			}
		}

	private fun table(element: Node.Element, marks: Marks) {
		val rows = ArrayList<List<List<Inline>>>()
		val captions = ArrayList<Node.Element>()

		fun rowsIn(part: Node.Element) {
			for (child in part.children.filterIsInstance<Node.Element>()) {
				when (child.name) {
					"tr" ->
						rows.add(
							child.children
								.filterIsInstance<Node.Element>()
								.filter { it.name == "td" || it.name == "th" }
								.map { flatOf(it, marks) { marks -> marks } },
						)
					"thead", "tbody", "tfoot" -> rowsIn(child)
					"caption" -> captions.add(child)
				}
			}
		}

		rowsIn(element)

		// A table of one column is a page laid out, not a table: what is in its cells is read as blocks.
		if (rows.all { it.size <= 1 }) {
			begin()
			children(element, marks)
			begin()

			return
		}

		captions.forEach { children(it, marks) }
		add(Block.Table(rows.first(), rows.drop(1)))
	}

	private fun blocksOf(element: Node.Element, marks: Marks): List<Block> =
		Flow().apply { children(element, marks) }.blocks()

	/** What is in [element] as one paragraph, each run's marks as [marking] has them. */
	private fun flatOf(
		element: Node.Element,
		marks: Marks,
		marking: (Marks) -> Marks,
	): List<Inline> =
		Flow(flat = true)
			.apply { children(element, marks) }
			.runs
			.map {
				if (it is Run.Words)
					it.copy(marks = marking(it.marks))
				else
					it
			}.let(::inlinesOf)
}

private fun String.isHeading(): Boolean =
	length == 2 && this[0] == 'h' && this[1] in '1'..'6'

/** [block]'s text, on a line, for a flat flow to hold. */
private fun plainBlock(block: Block): String =
	when (block) {
		is Block.Code -> block.text
		Block.Rule -> ""
		else -> Document(listOf(block)).plain().trim()
	}

/**
 * The text of a block laid out as code: as it is, but for a line broken at every `<br>` and around every block in
 * it (an editor's lines are each a `<div>`), and the line break a `<pre>` starts with, which is not part of it.
 */
private fun codeOf(element: Node.Element): String {
	val out = StringBuilder()

	fun line() {
		if (out.isNotEmpty() && !out.endsWith("\n"))
			out.append('\n')
	}

	fun walk(node: Node) {
		when (node) {
			is Node.Text -> out.append(node.text)
			is Node.Element ->
				when {
					node.hidden() -> Unit
					node.name == "br" -> out.append('\n')
					node.name in BLOCKS -> {
						line()
						node.children.forEach(::walk)
						line()
					}
					else -> node.children.forEach(::walk)
				}
		}
	}

	element.children.forEach(::walk)

	return out
		.toString()
		.replace(' ', ' ')
		.replace("\r\n", "\n")
		.removePrefix("\n")
		.trimEnd('\n', ' ')
}

/** The language code is written in, as the classes pages give it say (`language-kotlin`, `lang-js`). */
private fun languageOf(element: Node.Element): String? {
	val said = Regex("""(?:^|\s)(?:language|lang)-([\w+#.-]+)""")

	fun of(element: Node.Element): String? =
		element["data-lang"]?.takeIf { it.isNotBlank() }
			?: element["class"]?.let { said.find(it)?.groupValues?.get(1) }

	return of(element)
		?: element.children
			.filterIsInstance<Node.Element>()
			.firstOrNull { it.name == "code" }
			?.let(::of)
}

/**
 * Whitespace as HTML collapses it: a run of it is a space. A no-break space is not collapsed by a browser, but it is
 * here: what pages use it for (keeping words together, indenting by hand) Markdown cannot say, and as a space of its
 * own at the start of a line it would be read as Markdown's indenting.
 */
private val COLLAPSED = Regex("[ \t\n\r\u000C]+")

/**
 * A paragraph's [runs] as Markdown's inlines: their whitespace collapsed as a browser collapses it (none at the
 * start or end of a line), then grouped by how they are set, a link outermost and code innermost.
 */
internal fun inlinesOf(runs: List<Run>): List<Inline> {
	val collapsed =
		runs.map {
			if (it is Run.Words)
				it.copy(text = it.text.replace('\u00A0', ' ').replace(COLLAPSED, " "))
			else
				it
		}

	// Forward: no space at the start of a line, nor after a space.
	val forward = ArrayList<Run>()
	var afterSpace = true

	for (run in collapsed) {
		when (run) {
			is Run.Words -> {
				val text =
					if (afterSpace)
						run.text.trimStart(' ')
					else
						run.text

				if (text.isNotEmpty()) {
					forward.add(run.copy(text = text))
					afterSpace = text.endsWith(' ')
				}
			}
			Run.Break -> {
				forward.add(run)
				afterSpace = true
			}
			is Run.Pictured -> {
				forward.add(run)
				afterSpace = false
			}
		}
	}

	// Backward: no space at the end of a line.
	val trimmed = ArrayList<Run>()
	var beforeEnd = true

	for (run in forward.asReversed()) {
		when (run) {
			is Run.Words -> {
				val text =
					if (beforeEnd)
						run.text.trimEnd(' ')
					else
						run.text

				if (text.isNotEmpty()) {
					trimmed.add(run.copy(text = text))
					beforeEnd = false
				}
			}
			Run.Break -> {
				trimmed.add(run)
				beforeEnd = true
			}
			is Run.Pictured -> {
				trimmed.add(run)
				beforeEnd = false
			}
		}
	}

	// No line broken at the start or the end of a paragraph, nor twice in a row.
	val kept =
		trimmed
			.asReversed()
			.dropWhile { it == Run.Break }
			.dropLastWhile { it == Run.Break }

	val lines =
		kept.filterIndexed { index, run ->
			run != Run.Break ||
				kept.getOrNull(index + 1) != Run.Break
		}

	return grouped(lines, Grouping.entries.first())
}

/**
 * [runs] as paragraphs: split where a line is broken twice or more in a row (`<br><br>`), which Markdown says by a
 * blank line between paragraphs and cannot say inside one.
 */
internal fun paragraphsOf(runs: List<Run>): List<List<Run>> {
	val paragraphs = ArrayList<List<Run>>()
	val current = ArrayList<Run>()
	var at = 0

	fun blank(run: Run) = run is Run.Words && run.text.isBlank()

	while (at < runs.size) {
		val run = runs[at]

		if (run == Run.Break) {
			var next = at + 1

			while (next < runs.size && blank(runs[next]))
				next++
			if (runs.getOrNull(next) == Run.Break) {
				paragraphs.add(current.toList())
				current.clear()
				while (next < runs.size && (runs[next] == Run.Break || blank(runs[next])))
					next++
				at = next
				continue
			}
		}
		current.add(run)
		at++
	}
	paragraphs.add(current.toList())

	return paragraphs
}

/** What runs are grouped by, outermost first. */
private enum class Grouping {
	Link,
	Strong,
	Emphasis,
	Strike,
	Code,
	;

	/** What of [run]'s marks this groups by: runs of one group have the same. */
	fun of(run: Run): Any? =
		when (run) {
			Run.Break -> null
			is Run.Pictured -> if (this == Link) run.link else null
			is Run.Words ->
				when (this) {
					Link -> run.marks.link
					Strong -> run.marks.strong
					Emphasis -> run.marks.emphasis
					Strike -> run.marks.strike
					Code -> run.marks.code
				}
		}
}

/** [runs] grouped by [by], and what each group holds by the groupings inside it. */
private fun grouped(runs: List<Run>, by: Grouping): List<Inline> {
	val groups = ArrayList<Pair<Any?, MutableList<Run>>>()

	for (run in runs) {
		val key = by.of(run)

		if (groups.isNotEmpty() && groups.last().first == key && run != Run.Break)
			groups.last().second.add(run)
		else
			groups.add(key to arrayListOf(run))
	}

	val inner = Grouping.entries.getOrNull(by.ordinal + 1)

	return merged(
		groups.flatMap { (key, members) ->
			val content: () -> List<Inline> = {
				if (inner != null)
					grouped(members, inner)
				else
					members.map(::leafOf)
			}

			when {
				members.singleOrNull() == Run.Break -> listOf(Inline.Break)
				by == Grouping.Link && key is Target -> listOf(Inline.Link(content(), key))
				by == Grouping.Code && key == true ->
					listOf(Inline.Code(members.joinToString("") { (it as? Run.Words)?.text.orEmpty() }))
				key == true ->
					listOf(
						when (by) {
							Grouping.Strong -> Inline.Strong(content())
							Grouping.Emphasis -> Inline.Emphasis(content())
							else -> Inline.Strike(content())
						},
					)
				else -> content()
			}
		},
	)
}

private fun leafOf(run: Run): Inline =
	when (run) {
		is Run.Words -> Inline.Text(run.text)
		is Run.Pictured -> run.picture
		Run.Break -> Inline.Break
	}

/** [inlines] with text next to text made one. */
private fun merged(inlines: List<Inline>): List<Inline> =
	inlines.fold(ArrayList<Inline>()) { out, inline ->
		val last = out.lastOrNull()

		if (last is Inline.Text && inline is Inline.Text)
			out[out.lastIndex] = Inline.Text(last.text + inline.text)
		else
			out.add(inline)
		out
	}
