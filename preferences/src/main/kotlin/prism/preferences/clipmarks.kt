package prism.preferences

import kotlinx.serialization.Serializable

/**
 * How the rows of files on the clipboard are marked: a file cut drawn faded ([cutFades]), as other file managers draw
 * it, and an icon on each file a copy or a cut was taken of ([cutIcon], [copyIcon]), so that it is seen that it was.
 * Each is said apart, and all are on at first; where none is, a file on the clipboard looks as any other.
 */
@Serializable
data class ClipMarks(
	val cutFades: Boolean = true,
	val cutIcon: Boolean = true,
	val copyIcon: Boolean = true,
)
