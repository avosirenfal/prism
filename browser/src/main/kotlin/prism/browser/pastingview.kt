package prism.browser

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import prime.ui.ComboBox
import prime.ui.Field
import prime.ui.LocalPalette
import prime.ui.LocalType
import prime.ui.OptionGroup
import prime.ui.Radius
import prime.ui.Space
import prism.thumbnails.Encoded
import org.jetbrains.skia.Image as SkiaImage

/*
 * What "Paste as file" asks (Notice.PastingFile): the file's name, its stem chosen so that what is typed replaces it
 * and keeps the extension; the format to save it as, where there is more than one, which changes the extension with
 * it; and what would be written, shown: the picture, or the first lines of the text.
 */

/** How large, in pixels, the picture shown of what is pasted is decoded: a preview, not the picture. */
private const val SHOWN_SIDE = 640

/** How large a picture is, encoded, that is decoded to be shown as the notice is drawn rather than after it. */
private const val DECODED_AT_ONCE = 256 * 1024

/** [bytes] decoded and scaled down to be shown; null where they are no picture Skia knows. */
private fun decoded(bytes: Bytes): ImageBitmap? =
	SkiaPictures
		.scaled(
			Encoded.Bytes(bytes.toByteArray()),
			SHOWN_SIDE,
		)?.use(SkiaImage::toComposeImageBitmap)

/** How wide the words before each line of the notice are, so that what they name lines up. */
private val LABEL_WIDTH = 64.dp

/** The notice's own lines: the name, the format, why it cannot be saved where it cannot, and what would be written. */
@Composable
internal fun PastingFile(
	notice: Notice.PastingFile,
	focus: FocusRequester,
	onKey: (KeyEvent) -> Boolean,
	onEvent: (BrowserEvent) -> Unit,
) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val formats = notice.formats

	@Composable
	fun Labelled(label: String, content: @Composable () -> Unit) =
		Row(verticalAlignment = Alignment.CenterVertically) {
			Text(label, style = type.muted, modifier = Modifier.width(LABEL_WIDTH))
			Box(Modifier.weight(1f)) { content() }
		}

	Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
		Labelled("Name") {
			Field(
				notice.name,
				{ onEvent(BrowserEvent.AnswerTyped(it)) },
				Modifier.fillMaxWidth().testTag("paste-name"),
				hint = "File name",
				focus = focus,
				// The name without its extension, as a file manager chooses a name to rename.
				selecting = {
					TextRange(
						0,
						it.lastIndexOf('.').takeIf { dot ->
							dot > 0
						} ?: it.length,
					)
				},
				onKey = onKey,
			)
		}
		notice.problem?.let { problem ->
			Text(
				problem.said,
				// A name not yet typed is not a mistake.
				style =
					if (problem == NameProblem.Unnamed)
						type.muted
					else
						type.muted.copy(color = palette.dangerText),
				modifier = Modifier.padding(start = LABEL_WIDTH).testTag("paste-problem"),
			)
		}
		Labelled("Format") {
			if (formats.all.size > 1)
				ComboBox(
					persistentListOf(OptionGroup(formats.all)),
					formats.chosen,
					{ it.kind.said },
					Modifier.fillMaxWidth(),
					tag = "paste-format",
					hint = "Format",
				) { onEvent(BrowserEvent.PasteFormatChosen(it)) }
			else
				Text(
					formats.chosen.kind.said,
					style = type.body,
					modifier = Modifier.testTag("paste-format"),
				)
		}
		Shown(notice.preview)
	}
}

/** What would be written, shown: the picture, scaled down, or the first lines of the text, in a well of their own. */
@Composable
private fun Shown(preview: PastePreview) {
	val palette = LocalPalette.current
	val type = LocalType.current
	val well =
		Modifier
			.fillMaxWidth()
			.background(palette.sunken, RoundedCornerShape(Radius.medium))
			.padding(Space.m)

	when (preview) {
		is PastePreview.Picture -> {
			// A small picture decoded at once, so that it is there as the notice is; a large one (a screenshot) away
			// from the windows' thread, and shown once it is.
			val now =
				remember(preview.bytes) {
					preview.bytes.takeIf { it.size <= DECODED_AT_ONCE }?.let(::decoded)
				}

			val later by produceState<ImageBitmap?>(null, preview.bytes) {
				if (now == null)
					value = withContext(Dispatchers.Default) { decoded(preview.bytes) }
			}

			(now ?: later)?.let {
				Box(well.testTag("paste-picture"), contentAlignment = Alignment.Center) {
					Image(
						it,
						"What is on the clipboard",
						Modifier.heightIn(max = 220.dp),
						contentScale = ContentScale.Fit,
					)
				}
			}
		}
		is PastePreview.Lines ->
			Text(
				preview.text + if (preview.more) "\n…" else "",
				style = type.mono,
				maxLines = 14,
				overflow = TextOverflow.Ellipsis,
				modifier = well.heightIn(max = 260.dp).testTag("paste-lines"),
			)
		PastePreview.Nothing -> Unit
	}
}
