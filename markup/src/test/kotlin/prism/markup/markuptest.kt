package prism.markup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** HTML as programs put it on the clipboard, read and written as Markdown and as plain text. */
class MarkupTest {
	private fun markdown(html: String): String = Document.of(html).markdown()

	/** HTML as a program put it on the clipboard, kept as it was in the tests' resources. */
	private fun sample(name: String): String =
		requireNotNull(javaClass.getResource("/clipboard/$name")) { name }.readText().trimEnd()

	@Test
	fun aPageCopiedInChromeKeepsItsHeadingsListsAndLinks() {
		val html = sample("chrome-page.html")

		assertEquals(
			"## Getting started\n\nSome **bold** words and [a link](https://example.com/x).\n\n- one\n- two\n  - nested\n",
			markdown(html),
		)
		assertEquals(
			"Getting started\n\nSome bold words and a link.\n\n• one\n• two\n  • nested\n",
			Document.of(html).plain(),
		)
		assertTrue(Document.of(html).rich)
		assertEquals("Getting started", Document.of(html).headline)
	}

	@Test
	fun googleDocsBoldIsItsStylesAndNotTheBoldAroundEverything() {
		val html = sample("google-docs.html")

		assertEquals(
			"# Plan\n\n**Bold** then *italic*\n\n- a\n  - b\n\nafter\n",
			markdown(html),
		)
	}

	@Test
	fun firefoxsFragmentMarkersAreNotText() {
		val html =
			"<html><body>\n<!--StartFragment--><p>Fish &amp; chips</p><!--EndFragment-->\n" +
				"</body>\n</html>"

		assertEquals("Fish & chips\n", markdown(html))
		assertFalse(Document.of(html).rich)
	}

	@Test
	fun codeCopiedFromAnEditorIsOneBlockOfCodeAndNothingRicher() {
		val html = sample("vscode.html")
		val document = Document.of(html)

		assertEquals(
			"```\nfun main() {\n    println(\"*hi*\")\n\n}\n```\n",
			document.markdown(),
		)
		assertFalse(document.rich)
	}

	@Test
	fun preformattedCodeSaysItsLanguage() {
		assertEquals(
			"```kotlin\nval x = 1 < 2\n```\n",
			markdown(
				"<pre><code class=\"hljs language-kotlin\">\nval x = 1 &lt; 2\n</code></pre>",
			),
		)
		assertEquals("````\na ``` b\n````\n", markdown("<pre>a ``` b</pre>"))
	}

	@Test
	fun tablesHaveAHeadAndTheirPipesEscaped() {
		val html =
			"<table><thead><tr><th>A</th><th>B</th></tr></thead>" +
				"<tbody><tr><td>1 | 2</td><td><b>x</b></td></tr><tr><td>only one</td></tr></tbody></table>"

		assertEquals(
			"| A | B |\n| --- | --- |\n| 1 \\| 2 | **x** |\n| only one |  |\n",
			markdown(html),
		)
		assertEquals("A\tB\n1 | 2\tx\nonly one\n", Document.of(html).plain())
	}

	@Test
	fun aTableOfOneColumnIsAPageLaidOut() {
		assertEquals(
			"Hello\n\n- there\n",
			markdown("<table><tr><td><p>Hello</p><ul><li>there</li></ul></td></tr></table>"),
		)
	}

	@Test
	fun textThatWouldBeMarkdownIsEscapedOnlyWhereItWouldBe() {
		assertEquals(
			"\\*not\\* emphasis, snake_case, \\_edge\\_, \\[x\\] and AT&T\n",
			markdown("<p>*not* emphasis, snake_case, _edge_, [x] and AT&amp;T</p>"),
		)
		assertEquals(
			"\\# not a heading\n\n1\\. not a list\n\n\\- nor this\n",
			markdown("<p># not a heading</p><p>1. not a list</p><p>- nor this</p>"),
		)
		assertEquals("\\&amp; written out\n", markdown("<p>&amp;amp; written out</p>"))
	}

	@Test
	fun lineBreaksBreakLinesAndTwoInARowAParagraph() {
		assertEquals("a\\\nb\n\nc\n", markdown("<p>a<br>b<br>\n<br>c<br></p>"))
	}

	@Test
	fun listsNumberFromWhereTheyStartAndTasksAreTicked() {
		assertEquals("3. x\n4. y\n", markdown("<ol start=\"3\"><li>x<li>y</ol>"))
		assertEquals(
			"- [x] done\n- [ ] todo\n",
			markdown(sample("github-tasks.html")),
		)
		assertEquals(
			"- First paragraph.\n\n  Second paragraph.\n\n- Next\n",
			markdown(
				"<ul><li><p>First paragraph.</p><p>Second paragraph.</p></li><li>Next</li></ul>",
			),
		)
	}

	@Test
	fun picturesAndLinks() {
		assertEquals(
			"[![A cat](https://e.com/cat.png)](https://e.com)\n",
			markdown(
				"<a href=\"https://e.com\"><img src=\"https://e.com/cat.png\" alt=\"A cat\"></a>",
			),
		)
		assertEquals(
			"<https://e.com>\n",
			markdown("<a href=\"https://e.com\">https://e.com</a>"),
		)
		assertFalse(Document.of("<a href=\"https://e.com\">https://e.com</a>").rich)
		assertEquals(
			"[a](<https://e.com/a b>)\n",
			markdown("<a href=\"https://e.com/a b\">a</a>"),
		)
		assertEquals("a script\n", markdown("<a href=\"javascript:void(0)\">a script</a>"))
	}

	@Test
	fun emphasisKeepsItsSpacesOutsideAndNests() {
		assertEquals("a **bold** b\n", markdown("<p>a<b> bold </b>b</p>"))
		assertEquals("**bold *both***\n", markdown("<p><b>bold <i>both</i></b></p>"))
		assertEquals(
			"~~gone~~ and `code`\n",
			markdown("<p><del>gone</del> and <code>code</code></p>"),
		)
		assertEquals("``a`b``\n", markdown("<code>a`b</code>"))
	}

	@Test
	fun quotesAndRules() {
		assertEquals(
			"> said\n>\n> twice\n\n---\n\nafter\n",
			markdown("<blockquote><p>said</p><p>twice</p></blockquote><hr>after"),
		)
	}

	@Test
	fun htmlLeftOpenIsClosedAsABrowserWouldCloseIt() {
		val root =
			Html.read(
				"<p>one<p>two <b>bold</p><ul><li>a<li>b</ul><dl><dt>term<dd>meaning</dl></i>end",
			)

		assertEquals(
			listOf(
				"p",
				"p",
				"ul",
				"dl",
			),
			root.children.filterIsInstance<Node.Element>().map {
				it.name
			},
		)
		assertEquals(
			"one\n\ntwo **bold**\n\n- a\n- b\n\n**term**\n\nmeaning\n\nend\n",
			Document.of(root).markdown(),
		)
	}

	@Test
	fun referencesAndAttributesAreRead() {
		val root =
			Html.read(
				"<a href=x title='a &quot;b&quot;' data-x>caf&eacute; &#x1F600; &copy 2026 &bogus; &#128;</a>",
			)

		val a = root.children.single() as Node.Element

		assertEquals("x", a["href"])
		assertEquals("a \"b\"", a["title"])
		assertEquals("", a["data-x"])
		assertEquals("café 😀 © 2026 &bogus; €", (a.children.single() as Node.Text).text)
	}

	@Test
	fun whatIsNeverShownIsNotWritten() {
		assertEquals(
			"shown\n",
			markdown(
				"<style>p { color: red }</style><script>if (a < b) {}</script><p>shown</p><p style=\"display:none\">hidden</p>",
			),
		)
		assertEquals("", markdown("<!-- nothing -->"))
		assertNull(Document.of("<p>no heading</p>").headline)
	}
}
