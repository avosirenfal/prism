package prism.browser

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import kotlin.reflect.KProperty1
import kotlinx.collections.immutable.PersistentList
import prism.shared.Handle

/*
 * How a part of a window changes what it shows: by a Changer, and in no other way. A row handed
 * `{ onChange(edits.removed(at)) }` is handed a new function whenever `edits` changes, a letter typed into another
 * field among them, and so is composed again for every one: a page of a hundred rows composes a hundred for a key. And
 * the change is made to the edits as they were when the row was last composed, which by the time it is clicked may be
 * edits that are gone. A row handed a Changer is handed the same one every time, and what it asks for
 * (`change { it.removed(at) }`) is made to the value as it is when it is asked for: the only value it is right to make
 * it to. A part given a Changer, and the values it shows, is given nothing a change could be made from but those.
 *
 * The value a change is made to is named, `it`, and never taken for the receiver of the change: a local of the same
 * name as one of its properties would be what a bare name meant, silently, and the change would be made of what the
 * local held when it was composed. So too a part is named by its property (`Settings::aliasing`), which nothing can
 * stand in for.
 */

/**
 * What makes changes to a value: each [invoke]d with the change, made to the value as it is then. One is made only by
 * [rememberChanger], for a window's or a page's value, or for a part of another's ([rememberPart], [rememberItem],
 * [rememberMapped]); and is the same one for as long as what it changes is.
 */
@Handle
class Changer<T> internal constructor(
	private val changing: ((T) -> T) -> Unit,
) {
	/** The value made what [change] makes of it, as it is now. */
	operator fun invoke(change: (T) -> T) = changing(change)

	/** What changes what [read] makes of this one's value, which [write] puts back into it. */
	internal fun <P> part(read: (T) -> P, write: (T, P) -> T): Changer<P> =
		Changer { change -> this { write(it, change(read(it))) } }
}

/**
 * What makes changes to [value] as it is when each is made, telling [onChange] what it became: the same one from one
 * composition to the next, whatever [value] and [onChange] are each time.
 */
@Composable
fun <T> rememberChanger(value: T, onChange: (T) -> Unit): Changer<T> {
	val now by rememberUpdatedState(value)
	val changed by rememberUpdatedState(onChange)

	return remember { Changer { change -> changed(change(now)) } }
}

/**
 * What changes this one's value's [property], which [into] puts back into it (`{ copy(aliasing = it) }`): the same
 * one for as long as this is.
 */
@Composable
fun <T, P> Changer<T>.rememberPart(
	property: KProperty1<T, P>,
	into: T.(P) -> T,
): Changer<P> =
	remember(this, property) { part(property::get) { value, part -> value.into(part) } }

/**
 * What changes what [read] makes of this one's value, which [write] puts back into it: where the part is no one
 * property's. Each is given the value, by name, and makes its part of it alone. The same one for as long as this is.
 */
@Composable
fun <T, P> Changer<T>.rememberPart(read: (T) -> P, write: (T, P) -> T): Changer<P> =
	remember(this) { part(read, write) }

/** What changes the [at]th of this one's items: the same one for as long as this is. */
@Composable
fun <T> Changer<PersistentList<T>>.rememberItem(at: Int): Changer<T> =
	remember(this, at) { part({ it[at] }) { items, item -> items.replacingAt(at, item) } }

/**
 * What changes this one's value as what [to] makes of it, which [back] makes of it again: one value seen as another,
 * each from the one it is given alone. The same one for as long as this is.
 */
@Composable
fun <T, P> Changer<T>.rememberMapped(to: (T) -> P, back: (P) -> T): Changer<P> =
	remember(this) { part(to) { _, mapped -> back(mapped) } }
