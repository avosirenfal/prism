package prism.preferences

import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.PersistentSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import prime.ui.Moved
import prime.ui.movedAmong
import prime.values.Value

/*
 * The sidebar's quick access: the places pinned to it, in the user's order, each for the windows that show it (its
 * [Reach]): every window, an explorer's alone, every picker, the pickers one program asks for, or the pickers of one
 * kind. A window's sidebar shows what is pinned for it, in that order: a picker's in groups, the most particular
 * first, and each place once.
 *
 * Prism's own places (what is recent, the system's drives, the home folder, its well-known folders, the trash) are
 * pinned for every window from the first, and are pinned, moved and unpinned as a folder is. One the user unpins from
 * every window is kept unpinned ([QuickAccess.unpinned]); one a version adds is pinned for every window without
 * asking, where prism's own order puts it among those already there.
 *
 * A pin keeps the keys that open it ([Pin.keys]): heard where it is shown, and gone with it when it is unpinned. So
 * too each drive the file systems show, by where it is mounted.
 */

/** A place prism itself offers in quick access, in the order it offers them. */
@Serializable
enum class Builtin {
	/** What was lately made, and the folders lately picked from: the Recents page. */
	Recents,

	/** The machine's drives, and how full each is: the System page. */
	System,
	Home,
	Desktop,
	Documents,
	Downloads,
	Pictures,
	Music,
	Videos,
	Trash,
}

/**
 * A section of the Recents page, by what it holds: the application's folders are one section, whichever
 * application a picker is for.
 */
@Serializable
enum class RecentSection {
	/** The folders most relevant to whoever asks, by how lately and how much they are used. */
	@SerialName("relevant")
	Relevant,

	/** The files lately made. */
	@SerialName("new-files")
	NewFiles,

	/** The files the application that asked was lately answered with. */
	@SerialName("application-files")
	ApplicationFiles,

	/** The files any application was. */
	@SerialName("files")
	Files,

	/** The folders the application that asked was lately answered with. */
	@SerialName("application")
	Application,

	/** The folders any application was. */
	@SerialName("folders")
	Folders,

	/** The folders gone to and picked from most. */
	@SerialName("frequent")
	Frequent,
}

/**
 * Which windows show something of the sidebar: the [explorer]'s, the [picker]s', both or neither. What an older
 * version wrote as one answer for every window (`true`, `false`) reads as that answer for both.
 */
@Serializable(with = ShownInSerializer::class)
data class ShownIn(
	val explorer: Boolean = true,
	val picker: Boolean = true,
) {
	/** Whether a window that is for [role] shows it. */
	operator fun get(role: Role): Boolean =
		when (role) {
			Role.Explorer -> explorer
			Role.Picker -> picker
		}

	/** This, with the windows for [role] showing it, or not. */
	fun with(role: Role, shown: Boolean): ShownIn =
		when (role) {
			Role.Explorer -> copy(explorer = shown)
			Role.Picker -> copy(picker = shown)
		}

	/** Whether no window shows it. */
	val nowhere: Boolean get() = !explorer && !picker

	companion object {
		val EVERYWHERE = ShownIn()
		val NOWHERE = ShownIn(explorer = false, picker = false)

		/** One answer for every window. */
		fun both(shown: Boolean): ShownIn =
			if (shown)
				EVERYWHERE
			else
				NOWHERE
	}
}

/** [ShownIn] as the file has it: `{"explorer": …, "picker": …}`; read from an older version's `true` or `false` too. */
object ShownInSerializer : KSerializer<ShownIn> {
	override val descriptor = JsonElement.serializer().descriptor

	override fun serialize(encoder: Encoder, value: ShownIn) =
		(encoder as JsonEncoder).encodeJsonElement(written(value))

	override fun deserialize(decoder: Decoder): ShownIn =
		read((decoder as JsonDecoder).decodeJsonElement())

	fun written(value: ShownIn): JsonElement =
		buildJsonObject {
			put("explorer", JsonPrimitive(value.explorer))
			put("picker", JsonPrimitive(value.picker))
		}

	fun read(element: JsonElement): ShownIn =
		when (element) {
			is JsonPrimitive -> ShownIn.both(element.booleanOrNull ?: true)
			is JsonObject ->
				ShownIn(
					explorer = element["explorer"]?.jsonPrimitive?.booleanOrNull ?: true,
					picker = element["picker"]?.jsonPrimitive?.booleanOrNull ?: true,
				)
			else -> ShownIn.EVERYWHERE
		}
}

/**
 * Which windows show a pin, and hear the keys that open it: every window ([Everywhere]: an explorer's, and every
 * picker, under the explorer's heading), an explorer's alone, every picker, the pickers one program asks for, or the
 * pickers of one kind. The file writes it as a word: `everywhere`, `explorer`, `pickers`, `program:org.gimp.GIMP`,
 * `picker:save`.
 */
@Value
@Serializable(with = ReachSerializer::class)
sealed interface Reach {
	/**
	 * How particular it is: the pickers of one kind most, then one program's, then every picker's, then an explorer's
	 * and every window's. A picker's sidebar shows the most particular first; and of two keys heard in one window, the
	 * more particular's is the one heard.
	 */
	val specificity: Int

	/** Whether the windows for [context] show what is pinned so. */
	fun shows(context: Context): Boolean

	data object Everywhere : Reach {
		override val specificity: Int get() = 0

		override fun shows(context: Context): Boolean = true
	}

	data object Explorer : Reach {
		override val specificity: Int get() = 0

		override fun shows(context: Context): Boolean = context is Context.Explorer
	}

	data object Pickers : Reach {
		override val specificity: Int get() = 1

		override fun shows(context: Context): Boolean = context is Context.Picker
	}

	/** The pickers [app] asks for. */
	data class Program(
		val app: AppKey,
	) : Reach {
		override val specificity: Int get() = 2

		override fun shows(context: Context): Boolean =
			context is Context.Picker && context.app == app
	}

	/** The pickers of [kind]. */
	data class Picker(
		val kind: PickerKind,
	) : Reach {
		override val specificity: Int get() = 3

		override fun shows(context: Context): Boolean =
			context is Context.Picker && context.kind == kind
	}

	companion object {
		/** What a window for [context] pins for, unless told otherwise: an explorer every window, a picker every picker. */
		fun of(context: Context): Reach =
			when (context) {
				Context.Explorer -> Everywhere
				is Context.Picker -> Pickers
			}

		/** The windows an older version showed an entry in, as one reach: none, for none. */
		fun of(shown: ShownIn): Reach? =
			when {
				shown.explorer && shown.picker -> Everywhere
				shown.explorer -> Explorer
				shown.picker -> Pickers
				else -> null
			}
	}
}

/** [Reach] as the file writes it: a word, and after a program's or a kind's, which. */
object ReachSerializer : KSerializer<Reach> {
	override val descriptor = PrimitiveSerialDescriptor("prism.Reach", PrimitiveKind.STRING)

	override fun serialize(encoder: Encoder, value: Reach) =
		encoder.encodeString(written(value))

	override fun deserialize(decoder: Decoder): Reach =
		decoder.decodeString().let {
			read(it)
				?: throw SerializationException("“$it” names no windows")
		}

	fun written(reach: Reach): String =
		when (reach) {
			Reach.Everywhere -> "everywhere"
			Reach.Explorer -> "explorer"
			Reach.Pickers -> "pickers"
			is Reach.Program -> "program:${reach.app.id}"
			is Reach.Picker -> "picker:${reach.kind.name.lowercase()}"
		}

	/** The reach [text] names; none, where it names none. */
	fun read(text: String): Reach? {
		val word = text.substringBefore(':')
		val which = text.substringAfter(':', "")

		return when (word) {
			"everywhere" -> Reach.Everywhere
			"explorer" -> Reach.Explorer
			"pickers" -> Reach.Pickers
			"program" -> AppKey.of(which)?.let(Reach::Program)
			"picker" ->
				PickerKind.entries
					.firstOrNull {
						it.name.equals(which, ignoreCase = true)
					}?.let(Reach::Picker)
			else -> null
		}
	}
}

/** A place quick access can pin: one of prism's own, or a folder. */
@Value
sealed interface Spot {
	/** One of prism's own places. */
	data class Own(
		val place: Builtin,
	) : Spot

	/** A folder the user pinned. */
	data class Folder(
		val path: Path,
	) : Spot
}

/**
 * [spot] pinned for the windows [reach] says, and the chords that open it in them ([keys]), written as the bindings
 * are (`Ctrl+1`, `Mouse Forward`).
 */
data class Pin(
	val spot: Spot,
	val reach: Reach = Reach.Everywhere,
	val keys: PersistentList<String> = persistentListOf(),
)

/**
 * A group of the sidebar of the windows for a role, folded away, its heading alone shown: one of quick access's
 * ([Quick], by the reach it shows the pins of: an explorer's one, every window's), or the file systems. The file writes
 * it as the role and the group: `picker/everywhere`, `picker/program:org.gimp.GIMP`, `explorer/filesystems`.
 */
@Value
@Serializable(with = FoldSerializer::class)
sealed interface Fold {
	val role: Role

	/** Quick access's group of what is pinned for [reach], in the windows for [role]. */
	data class Quick(
		override val role: Role,
		val reach: Reach,
	) : Fold

	/** The file systems, in the windows for [role]. */
	data class Filesystems(
		override val role: Role,
	) : Fold
}

/** [Fold] as the file writes it: its role, and its group, between a slash. */
object FoldSerializer : KSerializer<Fold> {
	override val descriptor = PrimitiveSerialDescriptor("prism.Fold", PrimitiveKind.STRING)

	override fun serialize(encoder: Encoder, value: Fold) {
		val group =
			when (value) {
				is Fold.Quick -> ReachSerializer.written(value.reach)
				is Fold.Filesystems -> FILESYSTEMS
			}

		encoder.encodeString("${value.role.name.lowercase()}/$group")
	}

	override fun deserialize(decoder: Decoder): Fold {
		val text = decoder.decodeString()
		val role =
			Role.entries.firstOrNull {
				it.name.equals(text.substringBefore('/'), ignoreCase = true)
			}
		val group = text.substringAfter('/', "")

		return when {
			role == null -> null
			group == FILESYSTEMS -> Fold.Filesystems(role)
			else -> ReachSerializer.read(group)?.let { Fold.Quick(role, it) }
		} ?: throw SerializationException("“$text” names no group of a sidebar")
	}

	private const val FILESYSTEMS = "filesystems"
}

/**
 * Quick access: the [pins], in order, each place pinned once for each reach it is pinned for; those of prism's own
 * places the user [unpinned] from every window; which windows show the file systems under it ([filesystems]); and the
 * chords that open each drive they show ([drives], by where it is mounted). Made only by [of], which keeps it so,
 * whatever it is given: a list read from a file that leaves one of prism's own out, or pins one twice.
 */
@Serializable(with = QuickAccessSerializer::class)
class QuickAccess private constructor(
	val pins: PersistentList<Pin>,
	val unpinned: PersistentSet<Builtin>,
	val filesystems: ShownIn,
	val drives: PersistentMap<Path, PersistentList<String>>,
) {
	/** What the windows for [context] show, in order: a place pinned for several of its reaches as often. */
	fun shownIn(context: Context): List<Pin> = pins.filter { it.reach.shows(context) }

	/** Whether the windows for [context] show [spot]. */
	fun shows(spot: Spot, context: Context): Boolean =
		pins.any {
			it.spot == spot &&
				it.reach.shows(context)
		}

	/**
	 * These, with [spot] pinned for [reach]: after everything pinned, where it is not pinned so already. Where it is
	 * pinned for one role's windows, and is pinned now for the other's, the one pin is for every window, where it is:
	 * what [unpinning] took off one role's windows comes back as it was.
	 */
	fun pinning(spot: Spot, reach: Reach): QuickAccess {
		val at = pins.indexOfFirst { it.spot == spot && it.reach.roles != null }
		val roles = reach.roles

		return if (roles != null && at >= 0)
			reaching(at, reachOf(pins[at].reach.roles.orEmpty() + roles))
		else
			of(pins + Pin(spot, reach), unpinned, filesystems, drives)
	}

	/**
	 * These, with [spot] no longer shown in the windows of [context]'s role: what every window shows is shown in the
	 * other role's alone, and what only that role's show is unpinned. One of prism's own unpinned from every window is
	 * kept unpinned.
	 */
	fun unpinning(spot: Spot, context: Context): QuickAccess =
		of(
			pins.mapNotNull { pin ->
				if (pin.spot == spot && pin.reach.shows(context))
					pin.reach.without(context.role)?.let { pin.copy(reach = it) }
				else
					pin
			},
			unpinned + listOfNotNull((spot as? Spot.Own)?.place),
			filesystems,
			drives,
		)

	/** These, with the pin at [index] pinned for [reach] instead, where it is among the rest. */
	fun reaching(index: Int, reach: Reach): QuickAccess = reaching(setOf(index), reach)

	/** These, with the pins at [indices] pinned for [reach] instead, each where it is among the rest. */
	fun reaching(indices: Collection<Int>, reach: Reach): QuickAccess =
		of(
			pins.mapIndexed { at, pin ->
				if (at in indices)
					pin.copy(reach = reach)
				else
					pin
			},
			unpinned,
			filesystems,
			drives,
		)

	/** These, with the pin at [index] pinned for [reach] instead, after everything pinned. */
	fun movingTo(index: Int, reach: Reach): QuickAccess =
		pins.getOrNull(index)?.let { moved ->
			of(
				pins.filterIndexed {
					at,
					_,
					->
					at != index
				} + moved.copy(reach = reach),
				unpinned,
				filesystems,
				drives,
			)
		} ?: this

	/**
	 * These, with [pinned] in place of their pins: the same pins rearranged, or some of them pinned for other windows.
	 * One of prism's own pinned no more is kept unpinned.
	 */
	fun repinned(pinned: List<Pin>): QuickAccess {
		val gone =
			pins.mapNotNull { (it.spot as? Spot.Own)?.place } -
				pinned.mapNotNull { (it.spot as? Spot.Own)?.place }.toSet()

		return of(pinned, unpinned + gone, filesystems, drives)
	}

	/**
	 * These, with [move] made among [among] (some of the pins, in their order: a group of them, as the user sees it);
	 * every other pin where it is among the rest.
	 */
	fun moved(move: Moved, among: List<Pin> = pins): QuickAccess =
		QuickAccess(
			pins
				.movedAmong(among, {
					it.spot to it.reach
				}, move)
				.toPersistentList(),
			unpinned,
			filesystems,
			drives,
		)

	/** These, without the pin at [index]. One of prism's own pinned for no other windows is kept unpinned. */
	fun removing(index: Int): QuickAccess =
		of(
			pins.filterIndexed { at, _ -> at != index },
			unpinned + listOfNotNull((pins.getOrNull(index)?.spot as? Spot.Own)?.place),
			filesystems,
			drives,
		)

	/** These, with [keys] the chords that open the pin at [index]. */
	fun keying(index: Int, keys: List<String>): QuickAccess =
		of(
			pins.mapIndexed { at, pin ->
				if (at ==
					index
				)
					pin.copy(keys = keys.toPersistentList())
				else
					pin
			},
			unpinned,
			filesystems,
			drives,
		)

	/** These, with [keys] the chords that open the drive mounted at [path]: none, for none. */
	fun keyingDrive(path: Path, keys: List<String>): QuickAccess =
		of(pins, unpinned, filesystems, drives + (path to keys.toPersistentList()))

	/**
	 * These, with the keys of each pin and each drive that [edited] has otherwise than [since] had them: as [edited] has
	 * them, on these pins, whatever else was changed in them meanwhile (a folder pinned, or moved, in another window).
	 */
	fun keyedAs(edited: QuickAccess, since: QuickAccess): QuickAccess {
		fun keysOf(quick: QuickAccess, pin: Pin): List<String>? =
			quick.pins.firstOrNull { it.spot == pin.spot && it.reach == pin.reach }?.keys

		return of(
			pins.map { pin ->
				keysOf(edited, pin)
					?.takeIf { it != keysOf(since, pin) }
					?.let { pin.copy(keys = it.toPersistentList()) }
					?: pin
			},
			unpinned,
			filesystems,
			(drives.keys + edited.drives.keys + since.drives.keys).associateWith { path ->
				edited.drives[path].orEmpty().takeIf { it != since.drives[path].orEmpty() }
					?: drives[path].orEmpty()
			},
		)
	}

	/** These, with the file systems shown under them in the windows for [role], or not. */
	fun showingFilesystems(role: Role, shown: Boolean): QuickAccess =
		QuickAccess(pins, unpinned, filesystems.with(role, shown), drives)

	override fun equals(other: Any?): Boolean =
		other is QuickAccess && other.pins == pins && other.unpinned == unpinned &&
			other.filesystems == filesystems && other.drives == drives

	override fun hashCode(): Int = listOf(pins, unpinned, filesystems, drives).hashCode()

	override fun toString(): String =
		"QuickAccess($pins, unpinned=$unpinned, filesystems=$filesystems, drives=$drives)"

	companion object {
		/** Prism's own places, each pinned for every window, in their own order; nothing else pinned. */
		val DEFAULT: QuickAccess = of(emptyList())

		/**
		 * [pins], each place once for each reach (the first of any pinned twice so, opened by the chords of both),
		 * with each of prism's own places neither pinned nor [unpinned] pinned for every window, where prism's own
		 * order puts it: before the first of prism's own pinned so that comes after it in that order, or at the end
		 * where none does. One pinned is not unpinned, whatever [unpinned] says; a drive opened by no chord is not
		 * kept.
		 */
		fun of(
			pins: List<Pin>,
			unpinned: Set<Builtin> = emptySet(),
			filesystems: ShownIn = ShownIn.EVERYWHERE,
			drives: Map<Path, List<String>> = emptyMap(),
		): QuickAccess {
			val distinct =
				pins
					.groupBy { it.spot to it.reach }
					.values
					.map { same ->
						same.first().copy(keys = same.flatMap { it.keys }.distinct().toPersistentList())
					}
			val pinned = distinct.mapNotNull { (it.spot as? Spot.Own)?.place }.toSet()
			val kept = unpinned - pinned

			return QuickAccess(
				Builtin.entries
					.filterNot { it in pinned || it in kept }
					.fold(distinct) { placed, missing ->
						val before =
							placed.indexOfFirst {
								it.reach == Reach.Everywhere &&
									((it.spot as? Spot.Own)?.place?.ordinal ?: -1) > missing.ordinal
							}
						val pin = Pin(Spot.Own(missing))

						if (before < 0)
							placed + pin
						else
							placed.take(before) + pin + placed.drop(before)
					}.toPersistentList(),
				kept.sortedBy { it.ordinal }.toPersistentSet(),
				filesystems,
				drives
					.mapValues { it.value.distinct().toPersistentList() }
					.filterValues { it.isNotEmpty() }
					.toPersistentMap(),
			)
		}

		/**
		 * Quick access as an older version kept it: [entries], each shown in the windows it says, those of prism's own
		 * shown in none unpinned, and a folder shown in none not pinned.
		 */
		fun older(
			entries: List<Pair<Spot, ShownIn>>,
			filesystems: ShownIn = ShownIn.EVERYWHERE,
		): QuickAccess =
			of(
				entries.mapNotNull { (spot, shown) -> Reach.of(shown)?.let { Pin(spot, it) } },
				entries
					.filter { (_, shown) -> shown.nowhere }
					.mapNotNull { (spot) -> (spot as? Spot.Own)?.place }
					.toSet(),
				filesystems,
			)

		/**
		 * What every window shows, less the windows of [role]: the other role's alone. What only [role]'s show is
		 * shown nowhere once it is taken from them.
		 */
		private fun Reach.without(role: Role): Reach? =
			roles?.minus(role)?.takeIf { it.isNotEmpty() }?.let(::reachOf)

		/** The roles every window of which this reaches, where it reaches whole roles: not a program's, nor a kind's. */
		private val Reach.roles: Set<Role>?
			get() =
				when (this) {
					Reach.Everywhere -> Role.entries.toSet()
					Reach.Explorer -> setOf(Role.Explorer)
					Reach.Pickers -> setOf(Role.Picker)
					is Reach.Program, is Reach.Picker -> null
				}

		/** What reaches every window of [roles], of one role or both. */
		private fun reachOf(roles: Set<Role>): Reach =
			when {
				roles.containsAll(Role.entries) -> Reach.Everywhere
				Role.Explorer in roles -> Reach.Explorer
				else -> Reach.Pickers
			}
	}
}

/**
 * Quick access as the file writes it: `{"pins": […], "unpinned": […], "filesystems": {…}, "drives": {…}}`, each pin
 * `{"place": "Home", "reach": "everywhere", "keys": []}` or `{"folder": "/srv", …}`; read back through
 * [QuickAccess.of], a pin that names no place, or no windows, left out. What an older version wrote is read as
 * [QuickAccess.older] has it: its entries, `{"type": "builtin", "place": "Home", "shown": {…}}` or
 * `{"type": "folder", "path": …}`, under `items`, or alone as a list.
 */
object QuickAccessSerializer : KSerializer<QuickAccess> {
	override val descriptor = JsonElement.serializer().descriptor

	override fun serialize(encoder: Encoder, value: QuickAccess) =
		(encoder as JsonEncoder).encodeJsonElement(written(value))

	override fun deserialize(decoder: Decoder): QuickAccess =
		read((decoder as JsonDecoder).decodeJsonElement())

	fun written(quick: QuickAccess): JsonElement =
		buildJsonObject {
			put(
				"pins",
				buildJsonArray {
					quick.pins.forEach { pin ->
						add(
							buildJsonObject {
								when (val spot = pin.spot) {
									is Spot.Own -> put("place", JsonPrimitive(spot.place.name))
									is Spot.Folder -> put("folder", JsonPrimitive(spot.path.toString()))
								}
								put("reach", JsonPrimitive(ReachSerializer.written(pin.reach)))
								put("keys", words(pin.keys))
							},
						)
					}
				},
			)
			put("unpinned", words(quick.unpinned.map { it.name }))
			put("filesystems", ShownInSerializer.written(quick.filesystems))
			put(
				"drives",
				buildJsonObject {
					quick.drives.forEach { (path, keys) ->
						put(path.toString(), words(keys))
					}
				},
			)
		}

	fun read(element: JsonElement): QuickAccess =
		when {
			element is JsonArray -> QuickAccess.older(element.mapNotNull(::olderEntry))
			element !is JsonObject -> QuickAccess.DEFAULT
			"pins" !in element && "items" in element ->
				QuickAccess.older(
					(element["items"] as? JsonArray).orEmpty().mapNotNull(::olderEntry),
					element["filesystems"]?.let(ShownInSerializer::read) ?: ShownIn.EVERYWHERE,
				)
			else ->
				QuickAccess.of(
					(element["pins"] as? JsonArray).orEmpty().mapNotNull(::pinOf),
					wordsOf(element["unpinned"]).mapNotNull(::builtinOf).toSet(),
					element["filesystems"]?.let(ShownInSerializer::read) ?: ShownIn.EVERYWHERE,
					(element["drives"] as? JsonObject)
						.orEmpty()
						.mapNotNull { (path, keys) -> pathOf(path)?.let { it to wordsOf(keys) } }
						.toMap(),
				)
		}

	/** A pin as the file has it; none, where it names no place, or no windows. */
	private fun pinOf(element: JsonElement): Pin? {
		val fields = element as? JsonObject ?: return null
		val spot =
			textOf(fields["place"])?.let(::builtinOf)?.let(Spot::Own)
				?: textOf(fields["folder"])?.let(::pathOf)?.let(Spot::Folder)
				?: return null

		val reach =
			fields["reach"]?.let { textOf(it)?.let(ReachSerializer::read) ?: return null }
				?: Reach.Everywhere

		return Pin(spot, reach, wordsOf(fields["keys"]).toPersistentList())
	}

	/** An entry as an older version wrote it, and the windows it was shown in; none, where it names no place. */
	private fun olderEntry(element: JsonElement): Pair<Spot, ShownIn>? {
		val fields = element as? JsonObject ?: return null
		val spot =
			when (textOf(fields["type"])) {
				"builtin" -> textOf(fields["place"])?.let(::builtinOf)?.let(Spot::Own)
				"folder" -> textOf(fields["path"])?.let(::pathOf)?.let(Spot::Folder)
				else -> null
			} ?: return null

		return spot to (fields["shown"]?.let(ShownInSerializer::read) ?: ShownIn.EVERYWHERE)
	}

	private fun textOf(element: JsonElement?): String? =
		(element as? JsonPrimitive)
			?.takeIf {
				it.isString
			}?.contentOrNull

	private fun wordsOf(element: JsonElement?): List<String> =
		(element as? JsonArray).orEmpty().mapNotNull(::textOf)

	private fun words(words: Collection<String>): JsonArray =
		buildJsonArray {
			words.forEach { add(JsonPrimitive(it)) }
		}

	private fun builtinOf(name: String): Builtin? =
		Builtin.entries.firstOrNull {
			it.name ==
				name
		}

	/** The absolute path [text] is; none, where it is none. */
	private fun pathOf(text: String): Path? =
		try {
			Path.of(text).takeIf { it.isAbsolute }
		} catch (unspellable: InvalidPathException) {
			null
		}
}
