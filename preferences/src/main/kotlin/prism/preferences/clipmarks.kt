package prism.preferences

import kotlinx.serialization.Serializable

/**
 * How the rows of files on the clipboard are marked: a file cut drawn faded ([cutFades]), as other file managers draw
 * it, and, where the user would rather see that a copy or a cut was taken, an icon on each file that was ([cutIcon],
 * [copyIcon]). Each is said apart; where none is, a file on the clipboard looks as any other.
 */
@Serializable
data class ClipMarks(
	val cutFades: Boolean = true,
	val cutIcon: Boolean = false,
	val copyIcon: Boolean = false,
)
