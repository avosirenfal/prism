package prism.browser

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import prime.ui.Glyph
import prime.ui.LocalPalette
import prime.ui.Palette
import prime.ui.drawGlyph

/*
 * A file's icon says what kind of file it is: the libraries draw the page (prime.ui's glyphs), and prism marks it, in
 * the kind's colour, with a small picture of what such a file holds.
 */

/**
 * [glyph] as the libraries draw it, [size] large, in [tint] where it is drawn in one colour; and where it is a file's
 * page, what [category] of file it is, marked on it.
 */
@Composable
fun KindIcon(
	glyph: Glyph,
	tint: Color,
	size: Dp,
	modifier: Modifier = Modifier,
	category: Category = Category.Other,
) {
	val palette = LocalPalette.current

	Canvas(modifier.size(size)) { drawKind(glyph, tint, palette, category) }
}

/** What [KindIcon] draws, filling what it is drawn in. */
fun DrawScope.drawKind(
	glyph: Glyph,
	tint: Color,
	palette: Palette,
	category: Category = Category.Other,
) {
	drawGlyph(glyph, tint, palette)

	if (glyph == Glyph.File)
		marked(this.size.minDimension / 24f, palette.mark(category), category)
}

/** What [category] of file a page is, drawn on the page in [mark], on the glyphs' grid of 24 [unit]s. */
private fun DrawScope.marked(unit: Float, mark: Color, category: Category) {
	when (category) {
		Category.Image -> {
			drawCircle(mark, 1.4f * unit, at(unit, 9.5f, 11f))
			drawPath(
				Path().apply {
					moveTo(7f * unit, 18.5f * unit)
					lineTo(11f * unit, 13.5f * unit)
					lineTo(13.5f * unit, 16f * unit)
					lineTo(15f * unit, 14.5f * unit)
					lineTo(17f * unit, 18.5f * unit)
					close()
				},
				mark,
			)
		}
		Category.Audio -> {
			drawCircle(mark, 1.9f * unit, at(unit, 10f, 17f))
			stroked(unit, mark, listOf(11.8f to 17f, 11.8f to 10.5f, 15.5f to 9.5f))
		}
		Category.Video ->
			drawPath(
				Path().apply {
					moveTo(9.5f * unit, 11f * unit)
					lineTo(15.5f * unit, 14.5f * unit)
					lineTo(9.5f * unit, 18f * unit)
					close()
				},
				mark,
			)
		Category.Archive ->
			for (row in 0 until 4)
				drawRect(
					mark,
					at(
						unit,
						if (row % 2 ==
							0
						) 10.5f else 12f,
						9f + row * 2.4f,
					),
					Size(1.6f * unit, 1.6f * unit),
				)
		Category.Code -> {
			stroked(unit, mark, listOf(10f to 11.5f, 8f to 14.5f, 10f to 17.5f))
			stroked(unit, mark, listOf(14f to 11.5f, 16f to 14.5f, 14f to 17.5f))
		}
		Category.Text, Category.Document ->
			for (row in 0 until 4)
				drawLine(
					mark,
					at(unit, 8f, 11f + row * 2.4f),
					at(unit, if (row == 3) 13f else 16f, 11f + row * 2.4f),
					strokeWidth = 1.3f * unit,
					cap = StrokeCap.Round,
				)
		Category.Pdf ->
			drawRoundRect(
				mark,
				at(unit, 6.5f, 14f),
				Size(11f * unit, 4.5f * unit),
				CornerRadius(1f * unit),
			)
		Category.Link ->
			stroked(
				unit,
				mark,
				listOf(
					8.5f to 17.5f,
					15.5f to 10.5f,
					11f to 10.5f,
					15.5f to 10.5f,
					15.5f to 15f,
				),
			)
		Category.Folder, Category.Other -> Unit
	}
}

private fun at(unit: Float, x: Float, y: Float) = Offset(x * unit, y * unit)

/** A polyline through [points], on the grid. */
private fun DrawScope.stroked(
	unit: Float,
	tint: Color,
	points: List<Pair<Float, Float>>,
) {
	val path =
		Path().apply {
			points.forEachIndexed { index, (x, y) ->
				if (index == 0)
					moveTo(x * unit, y * unit)
				else
					lineTo(x * unit, y * unit)
			}
		}

	drawPath(
		path,
		tint,
		style = Stroke(width = 1.7f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
	)
}
