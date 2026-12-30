package prism.browser

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import java.nio.file.Path
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import prime.keys.Bindable
import prime.keys.Bindings
import prime.keys.Chord
import prime.keys.KeyGroup
import prime.keys.Keyboard
import prime.keys.Layered
import prime.keys.Scope
import prism.preferences.AppKey
import prism.preferences.Builtin
import prism.preferences.Context
import prism.preferences.PickerKind
import prism.preferences.Preferences
import prism.preferences.QuickAccess
import prism.preferences.Reach
import prism.preferences.Role
import prism.preferences.ShownIn
import prism.preferences.Spot

/*
 * Every key a window can hear, and which windows hear it (docs/explorer.md, "Keys, and the windows that hear them").
 * An explorer's actions are heard in an explorer, and each in every picker too until it is set for pickers; what is set
 * for pickers, in every picker. A place of the sidebar is opened by the keys its pin keeps wherever the pin is shown,
 * and a drive by the keys kept for it wherever the file systems are. So a key can be two things' in two windows (Ctrl+1
 * one folder in GIMP's pickers and another in Inkscape's), and two things' in one: there the more particular is the one
 * heard (a kind of picker's over a program's, a program's over every picker's, every picker's over an explorer's and
 * every window's: as particular as [Windows.specificity] says); and of two as particular as each other, binding one
 * takes the key from the other ([Keymap.binding]), so that no window has two things to do for one key.
 */

/**
 * Windows, as a key is heard in them: an explorer's, where [explorer]; and pickers, where [pickers] says which: of its
 * kind, any where it says none; for its program, any where it says none.
 */
@Immutable
data class Windows(
	val explorer: Boolean,
	val pickers: Pickers?,
) {
	/** Pickers of [kind] (any, where none), for [app] (any, where none). */
	@Immutable
	data class Pickers(
		val kind: PickerKind? = null,
		val app: AppKey? = null,
	)

	/**
	 * How particular these are, as a pin's reach is ([Reach.specificity]): the pickers of a kind most, then a
	 * program's, then every picker's, then an explorer's and every window's.
	 */
	val specificity: Int
		get() =
			when {
				pickers?.kind != null -> 3
				pickers?.app != null -> 2
				!explorer && pickers != null -> 1
				else -> 0
			}

	/** The windows both these and [other] are: none, where there are none. */
	infix fun and(other: Windows): Windows? {
		val both =
			Windows(
				explorer && other.explorer,
				pickers?.let { mine ->
					other.pickers?.let { theirs ->
						val kind = mine.kind ?: theirs.kind
						val app = mine.app ?: theirs.app

						Pickers(kind, app).takeIf {
							(theirs.kind == null || theirs.kind == kind) &&
								(theirs.app == null || theirs.app == app)
						}
					}
				},
			)

		return both.takeIf { it.explorer || it.pickers != null }
	}

	/** What these are called, as where a key is heard is said: "Explorer", "Save pickers for GIMP". */
	fun said(program: (AppKey) -> String = AppKey::id): String {
		val picked =
			pickers?.let { which ->
				(which.kind?.label ?: "Pickers") + (which.app?.let { " for ${program(it)}" } ?: "")
			}

		return when {
			explorer && picked != null -> "Explorer and ${picked.lowercase()}"
			explorer -> "Explorer"
			else -> picked.orEmpty()
		}
	}

	companion object {
		val EXPLORER = Windows(explorer = true, pickers = null)
		val PICKERS = Windows(explorer = false, pickers = Pickers())
		val EVERY = Windows(explorer = true, pickers = Pickers())

		/** The windows a pin for [reach] is shown in. */
		fun of(reach: Reach): Windows =
			when (reach) {
				Reach.Everywhere -> EVERY
				Reach.Explorer -> EXPLORER
				Reach.Pickers -> PICKERS
				is Reach.Program -> Windows(explorer = false, pickers = Pickers(app = reach.app))
				is Reach.Picker -> Windows(explorer = false, pickers = Pickers(kind = reach.kind))
			}

		/** The windows something [shown] in each role's windows, or not, is shown in: none, where it is in neither. */
		fun of(shown: ShownIn): Windows? =
			Windows(shown.explorer, Pickers().takeIf { shown.picker }).takeIf {
				shown.explorer ||
					shown.picker
			}
	}
}

/** What a key can be bound to: an action as an explorer has it, or as it is set for pickers; a place pinned; or a drive. */
@Immutable
sealed interface Bound {
	/** [action], as it is set for pickers where [pickers], and as an explorer has it where not. */
	data class Acting(
		val action: Bindable,
		val pickers: Boolean = false,
	) : Bound

	/** The place pinned as [spot] for [reach]. */
	data class Pinned(
		val spot: Spot,
		val reach: Reach,
	) : Bound

	/** The drive mounted at [path], which the file systems show. */
	data class Drive(
		val path: Path,
	) : Bound
}

/**
 * A place of the sidebar ([bound]: a pin, or a drive) as something a key is bound to. Heard unless a field types its
 * key, as a row of the sidebar is opened from anywhere in its window.
 */
sealed interface PlaceKey : Bindable {
	val bound: Bound

	override val key: String get() = "place:$bound"
	override val group: KeyGroup get() = KeyGroups.Sidebar
	override val defaults: List<Chord> get() = emptyList()
	override val scope: Scope get() = Scope.Leftover
}

/** A place as a key opens it: as [item], the row of the sidebar that shows it. */
@Immutable
data class OpenPlace(
	override val bound: Bound,
	val item: SidebarItem,
) : PlaceKey {
	override val label: String get() = item.label
}

/**
 * A place by what it is called ([label]), whether or not a sidebar here shows it: what a key is matched against,
 * and what a key given to something else is said to have been taken from.
 */
@Immutable
data class NamedPlace(
	override val bound: Bound,
	override val label: String,
) : PlaceKey

/**
 * What binding a key to one thing does to [other], which has it too ([its], as [other] has it), in the windows both are
 * heard in ([where]): as particular as each other, it [Replaces] it, which loses the key; less particular, it is
 * overridden there and keeps the key elsewhere ([Overrides]); more particular, it is heard there and this is not
 * ([OverriddenBy]).
 */
@Immutable
sealed interface Clash {
	val other: Bound
	val its: Chord
	val where: Windows

	data class Replaces(
		override val other: Bound,
		override val its: Chord,
		override val where: Windows,
	) : Clash

	data class Overrides(
		override val other: Bound,
		override val its: Chord,
		override val where: Windows,
	) : Clash

	data class OverriddenBy(
		override val other: Bound,
		override val its: Chord,
		override val where: Windows,
	) : Clash
}

/**
 * Every key bound, and which windows hear each: the actions' ([acts], everything an explorer binds), in the layers
 * the preferences keep ([keys]: an explorer's, and what is set for pickers), and those of what the [sidebar] shows,
 * which its pins keep, and quick access for its drives.
 */
@Immutable
class Keymap(
	val keys: Layered,
	val acts: List<Bindable>,
	val sidebar: Sidebar,
	private val keyboard: Keyboard = Keyboard.current,
) {
	/** An explorer's keys. */
	val explorer: Bindings by lazy { keys.bindings(acts, EXPLORER_KEYS, keyboard) }

	/** A picker's keys, as its layer comes to: what is set for pickers, over an explorer's. */
	val pickers: Bindings by lazy { keys.bindings(Action.PICKING, PICKER_KEYS, keyboard) }

	/** Whether [action] has in a picker the chords set for pickers, and not an explorer's. */
	fun setForPickers(action: Bindable): Boolean = keys.sets(PICKER_KEYS, action)

	/** [action] as a picker has it: as it is set for pickers, or as an explorer has it, which a picker inherits. */
	fun inPickers(action: Bindable): Bound.Acting =
		Bound.Acting(action, setForPickers(action))

	/** The windows [bound] is heard in: none, for a drive the file systems are shown in nowhere, or the trash in a picker alone. */
	fun windowsOf(bound: Bound): Windows? =
		when (bound) {
			is Bound.Acting ->
				when {
					bound.pickers -> Windows.PICKERS
					bound.action in Action.PICKING && !setForPickers(bound.action) -> Windows.EVERY
					else -> Windows.EXPLORER
				}
			// A picker shows no trash, whose entries it cannot give.
			is Bound.Pinned ->
				Windows.of(bound.reach).let {
					if (bound.spot == Spot.Own(Builtin.Trash))
						it.copy(pickers = null).takeIf { trash -> trash.explorer }
					else
						it
				}
			is Bound.Drive -> Windows.of(sidebar.quick.filesystems)
		}

	/** The keys [bound] is bound to. */
	fun keysOf(bound: Bound): List<Chord> =
		when (bound) {
			is Bound.Acting -> setOf(bound).of(bound.action)
			is Bound.Pinned ->
				sidebar.quick.pins
					.firstOrNull { it.spot == bound.spot && it.reach == bound.reach }
					?.keys
					.orEmpty()
					.mapNotNull { Chord.parse(it, keyboard) }
			is Bound.Drive ->
				sidebar.quick.drives[bound.path].orEmpty().mapNotNull {
					Chord.parse(it, keyboard)
				}
		}

	/** Everything a key can be bound to: an explorer's actions, those set for pickers, every pin, and every drive with keys kept for it. */
	val bounds: List<Bound>
		get() =
			acts.map { Bound.Acting(it) } +
				Action.PICKING.filter(::setForPickers).map { Bound.Acting(it, pickers = true) } +
				sidebar.quick.pins.map { Bound.Pinned(it.spot, it.reach) } +
				(sidebar.drives.map { it.path } + sidebar.quick.drives.keys).distinct().map(
					Bound::Drive,
				)

	/**
	 * What a window for [context] hears: the actions of its role's keys, and the places of its sidebar by theirs; where
	 * one key is two things', the more particular's, and of two as particular, a place's. In a picker what is set for
	 * pickers is more particular than what a picker inherits, and than a place pinned for every window.
	 */
	fun heardIn(context: Context): Bindings {
		val picker = context.role == Role.Picker
		val base = if (picker) pickers else explorer
		val own = base.chords.filterKeys { picker && setForPickers(it) }

		/** Whether [chord] of [other] is a key of something set for pickers, which keeps it. */
		fun outweighed(other: Bindable, chord: Chord): Boolean =
			own.any { (action, its) ->
				action != other && its.any { base.same(other, chord, action, it) }
			}

		val (under, over) =
			placesIn(context).partition { (_, _, at) -> at < Windows.PICKERS.specificity }

		val start =
			Bindings(
				base.chords.mapValues { (action, its) ->
					if (action in own)
						its
					else
						its.filterNot { outweighed(action, it) }
				},
				keyboard,
			)

		return laid(
			start,
			under.map { (opening, chords, at) ->
				Triple(opening, chords.filterNot { outweighed(opening, it) }, at)
			} + over,
		)
	}

	/** [bindings] with each of [places] laid on in turn, the least particular first: each takes its keys from what is under it. */
	private fun laid(
		bindings: Bindings,
		places: List<Triple<OpenPlace, List<Chord>, Int>>,
	): Bindings =
		places.sortedBy { (_, _, at) -> at }.fold(bindings) { under, (opening, chords) ->
			chords.fold(
				Bindings(under.chords + (opening to under.of(opening)), keyboard),
			) { laying, chord ->
				laying.bound(opening, laying.of(opening).size, chord)
			}
		}

	/** The places a window for [context] shows with keys to open them, each with its keys and how particular it is. */
	private fun placesIn(context: Context): List<Triple<OpenPlace, List<Chord>, Int>> {
		val pinned =
			sidebar.quick.pins
				.filter { it.keys.isNotEmpty() && it.reach.shows(context) }
				.mapNotNull { pin ->
					val bound = Bound.Pinned(pin.spot, pin.reach)

					sidebar
						.itemOf(pin.spot)
						?.takeIf {
							windowsOf(bound) != null &&
								(context == Context.Explorer || it != SidebarItem.Trash)
						}?.let { Triple(OpenPlace(bound, it), keysOf(bound), pin.reach.specificity) }
				}

		val drives =
			sidebar.drives
				.takeIf { sidebar.quick.filesystems[context.role] }
				.orEmpty()
				.mapNotNull { place ->
					val bound = Bound.Drive(place.path)

					keysOf(bound)
						.takeIf { it.isNotEmpty() }
						?.let {
							Triple(
								OpenPlace(bound, SidebarItem.Drive(place)),
								it,
								windowsOf(bound)?.specificity ?: 0,
							)
						}
				}

		return pinned + drives
	}

	/**
	 * What binding [chord] to [bound] does to everything else that has it, in the windows both are heard in: each
	 * [Clash]. Nothing, where nothing heard where it is heard has it.
	 */
	fun clashes(bound: Bound, chord: Chord): List<Clash> {
		val mine = windowsOf(bound) ?: return emptyList()
		val me = placeOf(bound)

		return this.bounds
			.filter { it != bound }
			.mapNotNull { other ->
				val theirs = windowsOf(other) ?: return@mapNotNull null

				val its =
					keysOf(other).firstOrNull { explorer.same(me, chord, placeOf(other), it) }

				val where = its?.let { mine and theirs }

				when {
					its == null || where == null -> null
					theirs.specificity == mine.specificity -> Clash.Replaces(other, its, where)
					theirs.specificity < mine.specificity -> Clash.Overrides(other, its, where)
					else -> Clash.OverriddenBy(other, its, where)
				}
			}
	}

	/**
	 * These, with [chord] one of [bound]'s keys: taken from everything as particular that is heard where it is
	 * ([Clash.Replaces]). What is more particular, or less, keeps it: the one is heard where both are, and the other
	 * everywhere else.
	 */
	fun binding(bound: Bound, chord: Chord): Keymap =
		clashes(bound, chord)
			.filterIsInstance<Clash.Replaces>()
			.fold(this) { keymap, replaced -> keymap.unbinding(replaced.other, replaced.its) }
			.keying(bound, keysOf(bound) + given(bound, chord))

	/** These, without [chord] among [bound]'s keys. */
	fun unbinding(bound: Bound, chord: Chord): Keymap = keying(bound, keysOf(bound) - chord)

	/** [chord] as [bound] is given it: a move of the cursor by its key alone, Shift and Ctrl aside. */
	private fun given(bound: Bound, chord: Chord): Chord =
		if ((bound as? Bound.Acting)?.action?.moves == true)
			chord.bare(keyboard)
		else
			chord

	/** These, with [keys] (each once) [bound]'s. */
	private fun keying(bound: Bound, keys: List<Chord>): Keymap {
		val distinct = keys.distinct()

		return when (bound) {
			is Bound.Acting ->
				if (bound.pickers)
					keyed(this.keys.bound(PICKER_KEYS, pickers.with(bound.action, distinct)))
				else
					keyed(this.keys.bound(EXPLORER_KEYS, explorer.with(bound.action, distinct)))
			is Bound.Pinned ->
				sidebar.quick.pins
					.indexOfFirst { it.spot == bound.spot && it.reach == bound.reach }
					.takeIf { it >= 0 }
					?.let { at -> quicker(sidebar.quick.keying(at, distinct.map(Chord::toString))) }
					?: this
			is Bound.Drive ->
				quicker(
					sidebar.quick.keyingDrive(bound.path, distinct.map(Chord::toString)),
				)
		}
	}

	private fun quicker(quick: QuickAccess): Keymap =
		Keymap(keys, acts, sidebar.copy(quick = quick), keyboard)

	/** These, with the actions' keys [keys]. */
	fun keyed(keys: Layered): Keymap = Keymap(keys, acts, sidebar, keyboard)

	/** The set of keys [acting] is of. */
	private fun setOf(acting: Bound.Acting): Bindings =
		if (acting.pickers)
			pickers
		else
			explorer

	/**
	 * What [bound] is, as something a key is bound to: an action, or a place by its name, which moves nothing. What a
	 * key is matched against another's as, and what one given elsewhere is said to have been taken from.
	 */
	fun placeOf(bound: Bound): Bindable =
		when (bound) {
			is Bound.Acting -> bound.action
			is Bound.Pinned, is Bound.Drive -> NamedPlace(bound, labelOf(bound))
		}

	/** What [bound] is called, as the windows that bind keys say: an action by its name, a place as the sidebar names it. */
	fun labelOf(bound: Bound): String =
		when (bound) {
			is Bound.Acting -> bound.action.label
			is Bound.Pinned -> sidebar.itemOf(bound.spot)?.label ?: nameOf(bound.spot)
			is Bound.Drive ->
				sidebar.drives.firstOrNull { it.path == bound.path }?.label
					?: bound.path.toString()
		}

	/**
	 * [preferences] with what changed in these since [since]: the actions' keys, where any changed, as the preferences
	 * keep them (in each layer, what is set in it); and each pin's keys, and each drive's, changed, on quick access as [preferences]
	 * have it, whatever else was changed in it meanwhile.
	 */
	fun applied(preferences: Preferences, since: Keymap): Preferences {
		val quick = preferences.quickAccess ?: quickAccessOf(preferences, sidebar.known)

		return (
			if (keys != since.keys)
				preferences.keyed(keys)
			else
				preferences
		).let {
			if (sidebar.quick != since.sidebar.quick)
				it.arranging(quick.keyedAs(sidebar.quick, since.sidebar.quick))
			else
				it
		}
	}

	override fun equals(other: Any?): Boolean =
		other is Keymap && other.keys == keys && other.acts == acts && other.sidebar == sidebar

	override fun hashCode(): Int = listOf(keys, acts, sidebar).hashCode()

	override fun toString(): String = "Keymap(keys=$keys, quick=${sidebar.quick})"

	companion object {
		/** Every key [preferences] bind, of [sidebar]'s places too. */
		fun of(
			preferences: Preferences,
			sidebar: Sidebar,
			actions: Actions = Actions.of(preferences),
		): Keymap = Keymap(preferences.keys, explorerActions(actions), sidebar)

		/** Prism's own keys, and a sidebar of nothing but quick access as it comes. */
		val DEFAULT =
			Keymap(
				Layered(),
				Action.entries,
				Sidebar(QuickAccess.DEFAULT, persistentMapOf(), persistentListOf()),
			)
	}
}

/** What one of prism's own places is called where the desktop does not name it, or what a folder pinned is. */
internal fun nameOf(spot: Spot): String =
	when (spot) {
		is Spot.Folder -> spot.path.fileName?.toString() ?: spot.path.toString()
		is Spot.Own -> nameOf(spot.place)
	}

/** Every key bound, and which windows hear each: the user's, given by whoever runs the browser. */
val LocalKeymap = staticCompositionLocalOf { Keymap.DEFAULT }
