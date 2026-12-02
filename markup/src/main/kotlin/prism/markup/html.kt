package prism.markup

/*
 * HTML as the clipboard holds it, read into a tree. What a browser, an office suite or an editor copies is a fragment
 * of a page, often not well formed: a paragraph left open, a list item that never ends, Office's own `<o:p>` elements,
 * a `<!--StartFragment-->` comment around what was chosen. So nothing here is refused. Everything is read the way a
 * browser would mostly read it: an element that cannot be inside another closes it (a `<p>` closes the `<p>` before it,
 * an `<li>` the `<li>` before it), an end tag closes what it names and everything left open inside it, and an end tag
 * of nothing open is passed over. What a browser does beyond that for HTML that is wrong (carrying a `<b>` cut off by
 * a paragraph's end into the block after it) is not done: what a browser copies it writes out of the page it has
 * already read, so it is never wrong in that way.
 *
 * It is read by hand, a character at a time, and not by the parser combinators (prism.parsing): those are made for a
 * line typed into a field, and try one way and then another; a page copied can be megabytes, and HTML is read in one
 * pass, never backing up.
 */

/** A part of an HTML tree: an element, or the text between elements. */
sealed interface Node {
	/** An element, [name] in lower case, with its [attributes] (their names in lower case) and what is inside it. */
	data class Element(
		val name: String,
		val attributes: Map<String, String>,
		val children: List<Node>,
	) : Node {
		/** The attribute [name]'s value, where the element has it. */
		operator fun get(name: String): String? = attributes[name]

		/** The element's CSS declarations, as its `style` attribute writes them: by property, in lower case. */
		val style: Map<String, String> by lazy { declarationsOf(attributes["style"].orEmpty()) }
	}

	/** Text, its character references (`&amp;`) already read. */
	data class Text(
		val text: String,
	) : Node
}

/** Reading HTML into a tree. */
object Html {
	/** [html] as a tree, under an element of no name that holds whatever is at the top of it. */
	fun read(html: String): Node.Element =
		Builder().apply { Tokens(html).read().forEach(::take) }.done()

	/** Elements with nothing inside them and no end tag. */
	internal val VOID =
		setOf(
			"area",
			"base",
			"br",
			"col",
			"embed",
			"hr",
			"img",
			"input",
			"link",
			"meta",
			"param",
			"source",
			"track",
			"wbr",
		)

	/** Elements whose text is not HTML at all, which is read as it is until the element's own end tag. */
	private val RAW =
		setOf("script", "style", "textarea", "title", "xmp", "iframe", "noembed", "noframes")

	/** Of those, the ones whose character references are read: their text is text, if not HTML. */
	private val ESCAPABLE = setOf("textarea", "title")

	/** Elements that end a paragraph left open before them, as a browser ends one. */
	private val ENDS_PARAGRAPH =
		setOf(
			"address",
			"article",
			"aside",
			"blockquote",
			"center",
			"details",
			"dialog",
			"dir",
			"div",
			"dl",
			"fieldset",
			"figcaption",
			"figure",
			"footer",
			"form",
			"h1",
			"h2",
			"h3",
			"h4",
			"h5",
			"h6",
			"header",
			"hgroup",
			"hr",
			"main",
			"menu",
			"nav",
			"ol",
			"p",
			"pre",
			"section",
			"summary",
			"table",
			"ul",
		)

	/**
	 * What an element of each name ends where one is open (the first set), unless one of the second set is open
	 * inside it: an `<li>` ends the item before it, but not the item of a list around the list it is in.
	 */
	private val ENDS: Map<String, Pair<Set<String>, Set<String>>> =
		mapOf(
			"li" to (setOf("li") to setOf("ul", "ol", "menu")),
			"dt" to (setOf("dt", "dd") to setOf("dl")),
			"dd" to (setOf("dt", "dd") to setOf("dl")),
			"tr" to (setOf("tr", "td", "th") to setOf("table", "thead", "tbody", "tfoot")),
			"td" to (setOf("td", "th") to setOf("tr", "table")),
			"th" to (setOf("td", "th") to setOf("tr", "table")),
			"thead" to (setOf("thead", "tbody", "tfoot", "tr", "td", "th") to setOf("table")),
			"tbody" to (setOf("thead", "tbody", "tfoot", "tr", "td", "th") to setOf("table")),
			"tfoot" to (setOf("thead", "tbody", "tfoot", "tr", "td", "th") to setOf("table")),
			"option" to (setOf("option") to setOf("select", "datalist")),
		)

	/** What a paragraph left open is not ended past: what holds paragraphs of its own. */
	private val PARAGRAPH_SCOPE =
		setOf(
			"td",
			"th",
			"table",
			"li",
			"dd",
			"dt",
			"blockquote",
			"button",
			"caption",
			"html",
			"body",
		)

	/** A token of HTML: what the tree is built from, in the order the text has them. */
	private sealed interface Token {
		data class Start(
			val name: String,
			val attributes: Map<String, String>,
			val closed: Boolean,
		) : Token

		data class End(
			val name: String,
		) : Token

		data class Text(
			val text: String,
		) : Token
	}

	/** [html]'s tokens, read one after another: comments, doctypes and processing instructions passed over. */
	private class Tokens(
		private val html: String,
	) {
		fun read(): List<Token> {
			val tokens = ArrayList<Token>()
			var at = 0
			val text = StringBuilder()

			fun flush() {
				if (text.isNotEmpty()) {
					tokens.add(Token.Text(text.toString()))
					text.clear()
				}
			}

			while (at < html.length) {
				val lt = html.indexOf('<', at).let { if (it < 0) html.length else it }

				text.append(decoded(html, at, lt))
				at = lt
				if (at >= html.length)
					break

				val next = html.getOrNull(at + 1)

				when {
					html.startsWith("<!--", at) ->
						at =
							html.indexOf("-->", at + 4).let {
								if (it < 0)
									html.length
								else
									it + 3
							}
					html.startsWith("<![CDATA[", at) -> {
						val end = html.indexOf("]]>", at + 9).let { if (it < 0) html.length else it }

						text.append(html, at + 9, end)
						at = (end + 3).coerceAtMost(html.length)
					}
					next == '!' || next == '?' ->
						at =
							html.indexOf('>', at).let {
								if (it < 0)
									html.length
								else
									it + 1
							}
					next == '/' && html.getOrNull(at + 2)?.isLetter() == true -> {
						flush()

						val (name, after) = nameAt(at + 2)

						tokens.add(Token.End(name))
						at =
							html.indexOf('>', after).let {
								if (it < 0)
									html.length
								else
									it + 1
							}
					}
					// `</` and no name: a mistake a browser reads as a comment.
					next == '/' ->
						at =
							html.indexOf('>', at).let {
								if (it < 0)
									html.length
								else
									it + 1
							}
					next?.isLetter() == true -> {
						flush()

						val (start, after) = startAt(at + 1)

						tokens.add(start)
						at = after
						if (start.name in RAW && !start.closed) {
							val end = rawEnd(start.name, at)
							val raw = html.substring(at, end)

							if (raw.isNotEmpty())
								tokens.add(
									Token.Text(
										if (start.name in
											ESCAPABLE
										)
											decoded(raw, 0, raw.length)
										else
											raw,
									),
								)
							tokens.add(Token.End(start.name))
							at =
								html.indexOf('>', end).let {
									if (it < 0)
										html.length
									else
										it + 1
								}
						}
					}
					// A `<` that begins no tag is a `<`.
					else -> {
						text.append('<')
						at++
					}
				}
			}
			flush()

			return tokens
		}

		/** Where the end tag of [name] starts, from [from]: the end of the text, where it has none. */
		private fun rawEnd(name: String, from: Int): Int {
			var at = from

			while (true) {
				val found = html.indexOf("</", at)

				if (found < 0)
					return html.length
				if (html.regionMatches(found + 2, name, 0, name.length, ignoreCase = true) &&
					html.getOrNull(found + 2 + name.length)?.let {
						it == '>' || it == '/' ||
							it.isWhitespace()
					} !=
					false
				)
					return found
				at = found + 2
			}
		}

		/** A tag's name from [from], in lower case, and where it ends. */
		private fun nameAt(from: Int): Pair<String, Int> {
			var at = from

			while (at < html.length && !html[at].isWhitespace() && html[at] != '/' &&
				html[at] != '>'
				)
				at++

			return html.substring(from, at).lowercase() to at
		}

		/** The start tag whose name begins at [from], and where what follows it begins. */
		private fun startAt(from: Int): Pair<Token.Start, Int> {
			val (name, afterName) = nameAt(from)
			val attributes = LinkedHashMap<String, String>()
			var at = afterName
			var closed = false

			while (at < html.length) {
				val c = html[at]

				when {
					c == '>' -> return Token.Start(name, attributes, closed) to at + 1
					c.isWhitespace() -> at++
					c == '/' -> {
						closed = html.getOrNull(at + 1) == '>'
						at++
					}
					else -> {
						val nameStart = at

						while (at < html.length && !html[at].isWhitespace() && html[at] !in "/>=")
							at++

						val attribute = html.substring(nameStart, at).lowercase()

						while (at < html.length && html[at].isWhitespace())
							at++

						val value =
							if (html.getOrNull(at) == '=') {
								at++
								while (at < html.length && html[at].isWhitespace())
									at++

								val quote = html.getOrNull(at)?.takeIf { it == '"' || it == '\'' }

								if (quote != null) {
									val end = html.indexOf(quote, at + 1).let { if (it < 0) html.length else it }

									decoded(html, at + 1, end).also { at = (end + 1).coerceAtMost(html.length) }
								} else {
									val start = at

									while (at < html.length && !html[at].isWhitespace() && html[at] != '>')
										at++
									decoded(html, start, at)
								}
							} else {
								""
							}

						// The first of two attributes of a name is the one that counts.
						attributes.putIfAbsent(attribute, value)
					}
				}
			}

			return Token.Start(name, attributes, closed) to html.length
		}
	}

	/**
	 * The tree, built as tokens come: the elements open, innermost last, each with what has been put in it so far.
	 * What is built is changed in place, as a parser's stack is; the tree it gives is made of values.
	 */
	private class Builder {
		private class Open(
			val name: String,
			val attributes: Map<String, String>,
			val children: MutableList<Node> = ArrayList(),
		) {
			fun closed(): Node.Element = Node.Element(name, attributes, children.toList())
		}

		private val open = ArrayList<Open>().apply { add(Open("", emptyMap())) }

		fun take(token: Token) {
			when (token) {
				is Token.Text -> open.last().children.add(Node.Text(token.text))
				is Token.Start -> start(token)
				// `</br>` is a line break, as a browser reads it; `</p>` with no paragraph open, an empty one.
				is Token.End ->
					when {
						token.name == "br" -> start(Token.Start("br", emptyMap(), closed = true))
						token.name == "p" && open.none { it.name == "p" } -> {
							start(Token.Start("p", emptyMap(), closed = false))
							closeTo("p")
						}
						else -> closeTo(token.name)
					}
			}
		}

		private fun start(start: Token.Start) {
			if (start.name in ENDS_PARAGRAPH)
				endWithin(setOf("p"), PARAGRAPH_SCOPE)
			ENDS[start.name]?.let { (ends, scope) -> endWithin(ends, scope) }

			if (start.name in VOID || start.closed)
				open.last().children.add(Node.Element(start.name, start.attributes, emptyList()))
			else
				open.add(Open(start.name, start.attributes))
		}

		/** The innermost element open of one of [names] closed, unless one of [scope] is open inside it. */
		private fun endWithin(names: Set<String>, scope: Set<String>) {
			for (index in open.indices.reversed()) {
				val name = open[index].name

				if (name in names) {
					closeAt(index)

					return
				}
				if (name in scope || index == 0)
					return
			}
		}

		/** The innermost element open named [name] closed, with everything open inside it; nothing, where none is. */
		private fun closeTo(name: String) {
			val index = open.indexOfLast { it.name == name }

			if (index > 0)
				closeAt(index)
		}

		private fun closeAt(index: Int) {
			while (open.size > index) {
				val closing = open.removeAt(open.lastIndex)

				open.last().children.add(closing.closed())
			}
		}

		fun done(): Node.Element {
			closeAt(1)

			return open.single().closed()
		}
	}

	/** [text] from [from] to [to], its character references read. */
	internal fun decoded(text: String, from: Int, to: Int): String {
		val amp = text.indexOf('&', from)

		if (amp < 0 || amp >= to)
			return text.substring(from, to)

		val out = StringBuilder(to - from)
		var at = from

		while (at < to) {
			val c = text[at]

			if (c != '&') {
				out.append(c)
				at++
				continue
			}

			val (read, after) = reference(text, at + 1, to) ?: ("&" to at + 1)

			out.append(read)
			at = after
		}

		return out.toString()
	}

	/** The character reference after an `&` at [from], and where it ends; null where there is none. */
	private fun reference(text: String, from: Int, to: Int): Pair<String, Int>? {
		if (text.getOrNull(from) == '#') {
			val hex = text.getOrNull(from + 1)?.let { it == 'x' || it == 'X' } == true
			val digits =
				if (hex)
					from + 2
				else
					from + 1
			var end = digits

			while (end < to && (
					if (hex)
						text[end].isHexDigit()
					else
						text[end].isDigit()
				)
				)
				end++
			if (end == digits)
				return null

			val point = text.substring(digits, end).take(8).toLongOrNull(if (hex) 16 else 10)
			val char =
				point
					?.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }
					?.let { WINDOWS_1252[it.toInt()] ?: String(Character.toChars(it.toInt())) }
					?: "�"

			return char to
				if (text.getOrNull(end) == ';')
					end + 1
				else
					end
		}

		var end = from

		while (end < to && end - from < LONGEST_NAME && text[end].isLetterOrDigit())
			end++

		val name = text.substring(from, end)

		return when {
			text.getOrNull(end) == ';' -> ENTITIES[name]?.let { it to end + 1 }
			// The few a browser reads without their semicolon, as old pages wrote them.
			else ->
				LEGACY
					.firstOrNull { name.startsWith(it) }
					?.let { ENTITIES.getValue(it) to from + it.length }
		}
	}

	private fun Char.isHexDigit(): Boolean =
		isDigit() || this in 'a'..'f' || this in 'A'..'F'

	/** The numbers in 128–159 that pages mean as Windows' code page has them, as a browser reads them. */
	private val WINDOWS_1252: Map<Int, String> =
		mapOf(
			0x80 to "€",
			0x82 to "‚",
			0x83 to "ƒ",
			0x84 to "„",
			0x85 to "…",
			0x86 to "†",
			0x87 to "‡",
			0x88 to "ˆ",
			0x89 to "‰",
			0x8A to "Š",
			0x8B to "‹",
			0x8C to "Œ",
			0x8E to "Ž",
			0x91 to "‘",
			0x92 to "’",
			0x93 to "“",
			0x94 to "”",
			0x95 to "•",
			0x96 to "–",
			0x97 to "—",
			0x98 to "˜",
			0x99 to "™",
			0x9A to "š",
			0x9B to "›",
			0x9C to "œ",
			0x9E to "ž",
			0x9F to "Ÿ",
		)

	private val LEGACY = listOf("amp", "lt", "gt", "quot", "nbsp", "copy", "reg")

	private const val LONGEST_NAME = 32

	/** The named references pages copied from use: not all of HTML's two thousand, but every one in common use. */
	private val ENTITIES: Map<String, String> =
		mapOf(
			"amp" to "&",
			"lt" to "<",
			"gt" to ">",
			"quot" to "\"",
			"apos" to "'",
			"nbsp" to " ",
			"ensp" to " ",
			"emsp" to " ",
			"thinsp" to " ",
			"zwnj" to "‌",
			"zwj" to "‍",
			"lrm" to "‎",
			"rlm" to "‏",
			"shy" to "­",
			"copy" to "©",
			"reg" to "®",
			"trade" to "™",
			"hellip" to "…",
			"mdash" to "—",
			"ndash" to "–",
			"lsquo" to "‘",
			"rsquo" to "’",
			"sbquo" to "‚",
			"ldquo" to "“",
			"rdquo" to "”",
			"bdquo" to "„",
			"laquo" to "«",
			"raquo" to "»",
			"lsaquo" to "‹",
			"rsaquo" to "›",
			"bull" to "•",
			"middot" to "·",
			"prime" to "′",
			"Prime" to "″",
			"dagger" to "†",
			"Dagger" to "‡",
			"permil" to "‰",
			"sect" to "§",
			"para" to "¶",
			"deg" to "°",
			"plusmn" to "±",
			"times" to "×",
			"divide" to "÷",
			"minus" to "−",
			"frac12" to "½",
			"frac14" to "¼",
			"frac34" to "¾",
			"sup1" to "¹",
			"sup2" to "²",
			"sup3" to "³",
			"micro" to "µ",
			"euro" to "€",
			"pound" to "£",
			"yen" to "¥",
			"cent" to "¢",
			"curren" to "¤",
			"iexcl" to "¡",
			"iquest" to "¿",
			"ordf" to "ª",
			"ordm" to "º",
			"not" to "¬",
			"macr" to "¯",
			"acute" to "´",
			"cedil" to "¸",
			"uml" to "¨",
			"brvbar" to "¦",
			"larr" to "←",
			"rarr" to "→",
			"uarr" to "↑",
			"darr" to "↓",
			"harr" to "↔",
			"lArr" to "⇐",
			"rArr" to "⇒",
			"hArr" to "⇔",
			"le" to "≤",
			"ge" to "≥",
			"ne" to "≠",
			"asymp" to "≈",
			"equiv" to "≡",
			"infin" to "∞",
			"sum" to "∑",
			"prod" to "∏",
			"radic" to "√",
			"part" to "∂",
			"nabla" to "∇",
			"isin" to "∈",
			"notin" to "∉",
			"cap" to "∩",
			"cup" to "∪",
			"sub" to "⊂",
			"sup" to "⊃",
			"and" to "∧",
			"or" to "∨",
			"forall" to "∀",
			"exist" to "∃",
			"empty" to "∅",
			"loz" to "◊",
			"spades" to "♠",
			"clubs" to "♣",
			"hearts" to "♥",
			"diams" to "♦",
			"check" to "✓",
			"star" to "☆",
			"Agrave" to "À",
			"Aacute" to "Á",
			"Acirc" to "Â",
			"Atilde" to "Ã",
			"Auml" to "Ä",
			"Aring" to "Å",
			"AElig" to "Æ",
			"Ccedil" to "Ç",
			"Egrave" to "È",
			"Eacute" to "É",
			"Ecirc" to "Ê",
			"Euml" to "Ë",
			"Igrave" to "Ì",
			"Iacute" to "Í",
			"Icirc" to "Î",
			"Iuml" to "Ï",
			"ETH" to "Ð",
			"Ntilde" to "Ñ",
			"Ograve" to "Ò",
			"Oacute" to "Ó",
			"Ocirc" to "Ô",
			"Otilde" to "Õ",
			"Ouml" to "Ö",
			"Oslash" to "Ø",
			"Ugrave" to "Ù",
			"Uacute" to "Ú",
			"Ucirc" to "Û",
			"Uuml" to "Ü",
			"Yacute" to "Ý",
			"THORN" to "Þ",
			"szlig" to "ß",
			"agrave" to "à",
			"aacute" to "á",
			"acirc" to "â",
			"atilde" to "ã",
			"auml" to "ä",
			"aring" to "å",
			"aelig" to "æ",
			"ccedil" to "ç",
			"egrave" to "è",
			"eacute" to "é",
			"ecirc" to "ê",
			"euml" to "ë",
			"igrave" to "ì",
			"iacute" to "í",
			"icirc" to "î",
			"iuml" to "ï",
			"eth" to "ð",
			"ntilde" to "ñ",
			"ograve" to "ò",
			"oacute" to "ó",
			"ocirc" to "ô",
			"otilde" to "õ",
			"ouml" to "ö",
			"oslash" to "ø",
			"ugrave" to "ù",
			"uacute" to "ú",
			"ucirc" to "û",
			"uuml" to "ü",
			"yacute" to "ý",
			"thorn" to "þ",
			"yuml" to "ÿ",
			"OElig" to "Œ",
			"oelig" to "œ",
			"Scaron" to "Š",
			"scaron" to "š",
			"Yuml" to "Ÿ",
			"fnof" to "ƒ",
			"circ" to "ˆ",
			"tilde" to "˜",
			"Alpha" to "Α",
			"Beta" to "Β",
			"Gamma" to "Γ",
			"Delta" to "Δ",
			"Epsilon" to "Ε",
			"Zeta" to "Ζ",
			"Eta" to "Η",
			"Theta" to "Θ",
			"Iota" to "Ι",
			"Kappa" to "Κ",
			"Lambda" to "Λ",
			"Mu" to "Μ",
			"Nu" to "Ν",
			"Xi" to "Ξ",
			"Omicron" to "Ο",
			"Pi" to "Π",
			"Rho" to "Ρ",
			"Sigma" to "Σ",
			"Tau" to "Τ",
			"Upsilon" to "Υ",
			"Phi" to "Φ",
			"Chi" to "Χ",
			"Psi" to "Ψ",
			"Omega" to "Ω",
			"alpha" to "α",
			"beta" to "β",
			"gamma" to "γ",
			"delta" to "δ",
			"epsilon" to "ε",
			"zeta" to "ζ",
			"eta" to "η",
			"theta" to "θ",
			"iota" to "ι",
			"kappa" to "κ",
			"lambda" to "λ",
			"mu" to "μ",
			"nu" to "ν",
			"xi" to "ξ",
			"omicron" to "ο",
			"pi" to "π",
			"rho" to "ρ",
			"sigmaf" to "ς",
			"sigma" to "σ",
			"tau" to "τ",
			"upsilon" to "υ",
			"phi" to "φ",
			"chi" to "χ",
			"psi" to "ψ",
			"omega" to "ω",
		)
}

/** CSS declarations as a `style` attribute writes them (`font-weight: 700; color: red`), by property. */
internal fun declarationsOf(style: String): Map<String, String> =
	style
		.split(';')
		.mapNotNull { declaration ->
			val colon = declaration.indexOf(':')

			if (colon < 0)
				null
			else
				declaration.substring(0, colon).trim().lowercase() to
					declaration
						.substring(colon + 1)
						.trim()
						.removeSuffix("!important")
						.trim()
						.lowercase()
		}.filter { it.first.isNotEmpty() }
		.toMap()
