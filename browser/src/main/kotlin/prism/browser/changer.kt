package prism.browser

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/*
 * A page's handlers, made so that they do not compose its rows again. A row handed `{ onChange(edits.removed(at)) }`
 * is handed a new function whenever `edits` changes, a letter typed into another field among them, and so is composed
 * again for every one: a page of a hundred rows composes a hundred for a key. Handed `{ change { it.removed(at) } }`
 * instead, the row is handed the same function every time, and the change is made to the edits as they are when it is
 * made, which is also the only value it is right to make it to.
 */

/** What makes a change to a value: given the [change], it makes it to the value as it is then, and says what it became. */
typealias Changer<T> = (change: (T) -> T) -> Unit

/**
 * What makes changes to [value] as it is when each is made, telling [onChange] what it became: the same function from
 * one composition to the next, whatever [value] and [onChange] are each time.
 */
@Composable
fun <T> rememberChanger(value: T, onChange: (T) -> Unit): Changer<T> {
	val now by rememberUpdatedState(value)
	val changed by rememberUpdatedState(onChange)

	return remember { { change -> changed(change(now)) } }
}
