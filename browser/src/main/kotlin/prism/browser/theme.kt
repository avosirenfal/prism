package prism.browser

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import prime.ui.Palette
import prime.ui.Space
import prime.ui.Type
import prism.preferences.ClipMarks
import prism.preferences.DateFormat
import prism.preferences.Rows
import prism.preferences.SidebarCollapse

/*
 * How prism looks, beyond how every program built on the libraries does (prime.ui's theme: the palette, the type, the
 * spacing): the colours a file manager has that nothing else needs (a kind of file's, a file's on the clipboard), the
 * sizes of a listing's rows and a gallery's tiles, and what the user has set of how files are shown, which the views
 * read where they draw.
 */

/** The colour each kind of file is marked with: on its icon, and wherever else the kind is said by a colour. */
@Immutable
data class Kinds(
	val image: Color,
	val audio: Color,
	val video: Color,
	val archive: Color,
	val code: Color,
	val writing: Color,
	val document: Color,
	val pdf: Color,
) {
	companion object {
		val Light =
			Kinds(
				image = Color(0xFF2E9E6B),
				audio = Color(0xFFD94E8F),
				video = Color(0xFF7A5AE0),
				archive = Color(0xFFA36A2E),
				code = Color(0xFF2B7BD6),
				writing = Color(0xFF6B7785),
				document = Color(0xFF2A5FAF),
				pdf = Color(0xFFD13B3B),
			)

		val Dark =
			Kinds(
				image = Color(0xFF4CC28A),
				audio = Color(0xFFF07AB0),
				video = Color(0xFFA48BFF),
				archive = Color(0xFFD29A5A),
				code = Color(0xFF5AA8FF),
				writing = Color(0xFF9AA6B4),
				document = Color(0xFF6E9EF0),
				pdf = Color(0xFFF0645F),
			)
	}
}

/** The kinds' colours as this palette draws them: light on a dark surface, and darker on a light one. */
val Palette.kinds: Kinds get() =
	if (isDark)
		Kinds.Dark
	else
		Kinds.Light

/** The colour [category]'s icon is marked with. */
fun Palette.mark(category: Category): Color =
	when (category) {
		Category.Folder -> folder
		Category.Image -> kinds.image
		Category.Audio -> kinds.audio
		Category.Video -> kinds.video
		Category.Archive -> kinds.archive
		Category.Code -> kinds.code
		Category.Text -> kinds.writing
		Category.Document -> kinds.document
		Category.Pdf -> kinds.pdf
		Category.Link, Category.Other -> textMuted
	}

/** The scissors on a file cut to the clipboard: grey, and quiet, as what is cut is not yet gone anywhere. */
val Palette.clipCut: Color get() = textMuted

/** The sheets on a file copied to the clipboard: a blue with little of its colour, said without being loud. */
val Palette.clipCopy: Color get() =
	if (isDark)
		Color(0xFF8A9DBD)
	else
		Color(0xFF6A84AB)

/** How dates are written, as the user's preferences say. */
val LocalDateFormat = staticCompositionLocalOf { DateFormat.Written }

/** How tall the list's rows are, and how large their icons. */
val LocalRows = staticCompositionLocalOf { Rows.Larger }

/** How the rows of files on the clipboard are marked: faded where cut, and an icon on each, as the user says. */
val LocalClipMarks = staticCompositionLocalOf { ClipMarks() }

/** How many times its usual size the sidebar's quick access, and the window that arranges it, are drawn. */
val LocalSidebarScale = staticCompositionLocalOf { 1f }

/** When a window's sidebar closes on its own for want of room, as the user's preferences say. */
val LocalSidebarCollapse = staticCompositionLocalOf { SidebarCollapse.DEFAULT }

/** Whether the buttons at the end of the toolbar are always under one, in a menu, as the user's preferences say. */
val LocalCompactActions = staticCompositionLocalOf { false }

/** The dimensions a listing's parts have, which no other shares. */
object ListingDims {
	/** How much of a heading's end is the edge that is dragged to make its column wider or narrower. */
	val columnEdge = 7.dp

	/** A gallery's tile, its picture, and the least width a tile takes. */
	val tile = 136.dp
	val tileHeight = 156.dp

	/** The room each side of a column's values, so two columns' never meet; and at the list's two edges. */
	val cell = Space.s
	val edge = Space.m

	/** The room between a gallery's tiles, and around them: somewhere to start a rectangle, or open the folder's menu. */
	val tileGap = Space.l
	val tilePad = Space.m
}

/** How tall a list's row is, for [rows] of [type]'s text: an icon of [rowIconOf], and room above and below it. */
fun rowHeightOf(rows: Rows, type: Type): Dp =
	maxOf(rowIconOf(rows, type), type.line) + Space.m

/** How large a list's row's icon is: larger, as Thunar draws them, or as large as the text. */
fun rowIconOf(rows: Rows, type: Type): Dp =
	when (rows) {
		Rows.Larger -> type.icon * 1.75f
		Rows.Compact -> type.icon
	}
