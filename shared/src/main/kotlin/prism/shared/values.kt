package prism.shared

import androidx.compose.runtime.StableMarker

/*
 * What prism says of a type that the Compose compiler cannot work out for itself, in words Compose takes (each is a
 * stable marker, as Compose's own @Stable and @Immutable are) and that are kept in the classes, so that what is said
 * is checked, and not taken on trust: the app's StabilityTest fails where one is not so.
 *
 * The compiler proves a class a value from what it is made of, and never an interface: not even a sealed one, all of
 * whose kinds it has proved values, since it does not reason about what a type's kinds are. Nor can it tell a thing
 * whose identity is what it is (a session, a window) from a value it cannot see into.
 */

/**
 * A sealed type of values: each of its kinds one the compiler proves a value, or itself a sealed type of them. So
 * Compose compares one by what it holds. Checked: the type is sealed, and every kind of it, all the way down, is so.
 */
@StableMarker
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class Value

/**
 * What is the same thing for as long as a window has it, and is compared by which one it is: a session, a window, a
 * service. What changes in it reaches what is drawn through what it emits, not by its being another. Checked: neither
 * it nor anything that is one says what equals it, so the comparison is of which one it is, as it is meant to be.
 */
@StableMarker
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS)
annotation class Handle
