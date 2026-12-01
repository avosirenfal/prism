package prism.preferences

import prism.shared.Value

/*
 * Which window something is for. A window is an explorer's, or a picker: of one kind (what it picks, and what for),
 * asked for by a program, where the portal could tell which. What quick access shows of what is pinned (quick.kt), and
 * which keys a window hears, are said of these.
 */

/** A program that asks for pickers, by the id the desktop portal knows it by. Never blank: one unknown is none. */
@JvmInline
value class AppKey private constructor(
	val id: String,
) {
	override fun toString(): String = id

	companion object {
		/** The program [id] names; none, where it names nothing (as the portal says of one it cannot tell). */
		fun of(id: String?): AppKey? =
			id?.trim()?.takeIf { it.isNotEmpty() && '\n' !in it }?.let(::AppKey)
	}
}

/**
 * What a picker is for: to open files (one, or several), to save them (one, or several into a folder), or to pick a
 * folder.
 */
enum class PickerKind(
	/** What its pickers are called, together: "Save pickers". */
	val label: String,
) {
	Open("Open pickers"),
	Save("Save pickers"),
	Folder("Folder pickers"),
}

/** Which window something is for: an explorer's, or a picker of [Picker.kind] that a program asked for. */
@Value
sealed interface Context {
	/** What the window is for: exploring, or choosing. */
	val role: Role

	data object Explorer : Context {
		override val role: Role get() = Role.Explorer
	}

	/** A picker of [kind], asked for by [app]; by a program nobody could tell, where null. */
	data class Picker(
		val kind: PickerKind,
		val app: AppKey? = null,
	) : Context {
		override val role: Role get() = Role.Picker
	}
}
