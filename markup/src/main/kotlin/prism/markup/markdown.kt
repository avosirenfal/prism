package prism.markup

/*
 * A document written out: as Markdown (CommonMark, with GitHub's tables, strikethrough and task lists), or as plain
 * text, with nothing of how it was set but its line breaks, its lists' bullets and numbers, and its tables' columns.
 *
 * Markdown is written to be read as much as rendered: emphasis as `*` and `**`, lists as `-` and `1.`, a code block
 * fenced, and only those characters of the text escaped that would otherwise be read as Markdown where they are (an
 * `_` inside a word is not, a `#` at the start of a line is).
 */

/** This document as Markdown, ending in a line break. */
fun Document.markdown(): String =
	blocksMarkdown(blocks, tight = false).let {
		if (it.isEmpty())
			it
		else
			it +
				"\n"
	}

/** This document as plain text, ending in a line break. */
fun Document.plain(): String =
	blocksPlain(blocks, tight = false).let {
		if (it.isEmpty())
			it
		else
			it +
				"\n"
	}

private fun blocksMarkdown(blocks: List<Block>, tight: Boolean): String =
	blocks.joinToString(if (tight) "\n" else "\n\n") { blockMarkdown(it) }

private fun blockMarkdown(block: Block): String =
	when (block) {
		is Block.Paragraph -> linesEscaped(inlinesMarkdown(block.inlines, Where.Paragraph))
		is Block.Heading ->
			"#".repeat(block.level.value) + " " + inlinesMarkdown(block.inlines, Where.Line).trim()
		is Block.Items ->
			itemsWritten(block, ::blocksMarkdown, bullet = "-", ticked = {
				if (it) "[x] " else "[ ] "
			})
		is Block.Quote ->
			blocksMarkdown(block.blocks, tight = false).lines().joinToString("\n") {
				if (it.isEmpty())
					">"
				else
					"> $it"
			}
		is Block.Code -> {
			val longest = Regex("`+").findAll(block.text).maxOfOrNull { it.value.length } ?: 0
			val fence = "`".repeat(maxOf(3, longest + 1))

			"$fence${block.language.orEmpty()}\n${block.text}\n$fence"
		}
		is Block.Table -> {
			val columns = maxOf(block.head.size, block.rows.maxOfOrNull { it.size } ?: 0)

			fun row(cells: List<List<Inline>>): String =
				(0 until columns).joinToString(" | ", "| ", " |") { column ->
					cells.getOrNull(column)?.let { inlinesMarkdown(it, Where.Cell).trim() }.orEmpty()
				}

			(
				listOf(row(block.head), (0 until columns).joinToString(" | ", "| ", " |") { "---" }) +
					block.rows.map(::row)
			).joinToString("\n")
		}
		Block.Rule -> "---"
	}

/** A list written: each item's marker, then its blocks, the lines after its first set in under the first's text. */
private fun itemsWritten(
	items: Block.Items,
	blocks: (List<Block>, Boolean) -> String,
	bullet: String,
	ticked: (Boolean) -> String,
): String {
	// Tight, as a list of a line each is written, unless an item holds more than one block of its own.
	val tight = items.items.all { item -> item.blocks.count { it !is Block.Items } <= 1 }

	return items.items
		.mapIndexed { index, item ->
			val marker = items.numbered?.let { "${it.start + index}." } ?: bullet
			val text = item.ticked?.let(ticked).orEmpty() + blocks(item.blocks, tight)
			val indent = " ".repeat(marker.length + 1)

			text
				.lines()
				.mapIndexed { line, it ->
					when {
						line == 0 -> "$marker $it".trimEnd()
						it.isEmpty() -> it
						else -> indent + it
					}
				}.joinToString("\n")
		}.joinToString(if (tight) "\n" else "\n\n")
}

/** Where inlines are written: a paragraph's lines, or a line that cannot be broken (a heading's), or a table's cell. */
private enum class Where {
	Paragraph,
	Line,
	Cell,
}

private fun inlinesMarkdown(inlines: List<Inline>, where: Where): String =
	inlines.joinToString("") { inlineMarkdown(it, where) }

private fun inlineMarkdown(inline: Inline, where: Where): String =
	when (inline) {
		is Inline.Text -> escaped(inline.text, where)
		is Inline.Strong -> delimited("**", inlinesMarkdown(inline.inlines, where))
		is Inline.Emphasis -> delimited("*", inlinesMarkdown(inline.inlines, where))
		is Inline.Strike -> delimited("~~", inlinesMarkdown(inline.inlines, where))
		is Inline.Code -> codeSpan(inline.text)
		is Inline.Link -> {
			val text = inlinesMarkdown(inline.inlines, where)
			val href = inline.target.href

			// A link whose text is its address is written as the address alone, which Markdown makes a link of.
			if (plainOf(inline.inlines).trim() == href && inline.target.title == null &&
				AUTOLINK.matches(href)
			)
				"<$href>"
			else
				"[$text](${destination(inline.target)})"
		}
		is Inline.Picture -> "![${escaped(
			inline.alt,
			Where.Line,
		)}](${destination(inline.target)})"
		Inline.Break -> if (where == Where.Paragraph) "\\\n" else " "
	}

/** An address Markdown makes a link of written between `<` and `>`: a web or mail address, with nothing to escape. */
private val AUTOLINK = Regex("""(?:https?://|mailto:)[^\s<>]+""")

/** [inner] between [delimiter]s, any space it starts or ends with outside them, where Markdown wants it. */
private fun delimited(delimiter: String, inner: String): String {
	val core = inner.trim(' ')

	return if (core.isEmpty() || core.contains("\n"))
		inner
	else
		inner.takeWhile { it == ' ' } + delimiter + core + delimiter +
			inner.takeLastWhile { it == ' ' }
}

/** [text] as a code span: between enough backticks that none in it ends it. */
private fun codeSpan(text: String): String {
	val longest = Regex("`+").findAll(text).maxOfOrNull { it.value.length } ?: 0
	val ticks = "`".repeat(longest + 1)
	val pad =
		if (text.startsWith('`') || text.endsWith('`'))
			" "
		else
			""

	return "$ticks$pad$text$pad$ticks"
}

/** A link's or a picture's address, and its title, as Markdown writes them between parentheses. */
private fun destination(target: Target): String {
	val href =
		if (target.href.any {
				it.isWhitespace() || it == '(' || it == ')' || it == '<' ||
					it == '>'
			}
		)
			"<" +
				target.href
					.replace("<", "%3C")
					.replace(">", "%3E")
					.replace("\n", "%0A") + ">"
		else
			target.href

	return href +
		target.title
			?.let {
				" \"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
			}.orEmpty()
}

/** Characters that are Markdown wherever they are. */
private const val ALWAYS = "\\`*[]<~"

/** [text] with what Markdown would read as markup escaped, where it is. */
private fun escaped(text: String, where: Where): String {
	val out = StringBuilder(text.length + 8)

	text.forEachIndexed { index, c ->
		val before = text.getOrNull(index - 1)
		val after = text.getOrNull(index + 1)

		val escape =
			when (c) {
				in ALWAYS -> true
				// Inside a word an underscore is a letter; at its edge it can start or end emphasis.
				'_' -> before?.isLetterOrDigit() != true || after?.isLetterOrDigit() != true
				// What would be read as a character reference.
				'&' -> ENTITY.matchesAt(text, index)
				'|' -> where == Where.Cell
				else -> false
			}

		if (escape)
			out.append('\\')
		out.append(c)
	}

	return out.toString()
}

private val ENTITY =
	Regex("""&(?:#[0-9]{1,8}|#[xX][0-9a-fA-F]{1,8}|[A-Za-z][A-Za-z0-9]{0,31});""")

/** A paragraph's [lines], each with what would make it a block of another kind at its start escaped. */
private fun linesEscaped(lines: String): String =
	lines.lines().joinToString("\n") { line ->
		when {
			LINE_HEADING.containsMatchIn(line) || line.startsWith(">") ||
				LINE_BULLET.containsMatchIn(line) ->
				"\\" + line
			LINE_UNDERLINE.matches(line) -> "\\" + line
			else ->
				LINE_NUMBER.find(line)?.let {
					"${it.groupValues[1]}\\${line.substring(it.groupValues[1].length)}"
				}
					?: line
		}
	}

private val LINE_HEADING = Regex("""^#{1,6}(?:\s|$)""")
private val LINE_BULLET = Regex("""^[-+](?:\s|$)""")
private val LINE_UNDERLINE = Regex("""^(?:=+|-+)\s*$""")
private val LINE_NUMBER = Regex("""^(\d{1,9})[.)](?:\s|$)""")

private fun blocksPlain(blocks: List<Block>, tight: Boolean): String =
	blocks
		.filter {
			it != Block.Rule
		}.joinToString(if (tight) "\n" else "\n\n") { blockPlain(it) }

private fun blockPlain(block: Block): String =
	when (block) {
		is Block.Paragraph -> plainOf(block.inlines)
		is Block.Heading -> plainOf(block.inlines).replace('\n', ' ').trim()
		is Block.Items ->
			itemsWritten(block, ::blocksPlain, bullet = "•", ticked = {
				if (it) "☑ " else "☐ "
			})
		is Block.Quote ->
			blocksPlain(block.blocks, tight = false).lines().joinToString("\n") {
				if (it.isEmpty())
					it
				else
					"    $it"
			}
		is Block.Code -> block.text
		is Block.Table ->
			(listOf(block.head) + block.rows).joinToString("\n") { row ->
				row.joinToString("\t") { plainOf(it).replace('\n', ' ').trim() }
			}
		Block.Rule -> ""
	}
