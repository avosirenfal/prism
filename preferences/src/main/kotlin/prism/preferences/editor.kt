package prism.preferences

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * The editor the user chooses, as the preferences file writes it (docs/text.md, "The editor"):
 *
 *     "editor": null                       the one found: the environment's, or the file's own application
 *     "editor": "hx"                       an editor by its program's name, told the file and the line as prism knows
 *                                          it takes them
 *     "editor": {                          its command line, written out in full:
 *         "run": ["code", "--goto", "{path}:{line}:{column}"],
 *         "terminal": false                whether it runs in the user's terminal
 *     }
 */

/** The editor chosen: none (the one found), one by its program's name, or a command line of the user's own. */
@Serializable(with = EditorSpecSerializer::class)
sealed interface EditorSpec {
	/** None chosen: the one the environment names, or the file's application; the first installed that prism knows, for a file with none. */
	data object Found : EditorSpec

	/** An editor by its program's name (`hx`), told the file and the line as prism knows it takes them. */
	data class Named(
		val name: String,
	) : EditorSpec

	/** The editor's command line, written out. */
	data class Custom(
		val open: OpenSpec,
	) : EditorSpec
}

object EditorSpecSerializer : KSerializer<EditorSpec> {
	override val descriptor: SerialDescriptor = JsonElement.serializer().descriptor

	override fun deserialize(decoder: Decoder): EditorSpec {
		val json = decoder as JsonDecoder

		return when (val written = json.decodeJsonElement()) {
			JsonNull -> EditorSpec.Found
			is JsonPrimitive ->
				written
					.takeIf { it.isString && it.content.isNotBlank() }
					?.let { EditorSpec.Named(it.content.trim()) }
					?: throw SerializationException(SHAPE)
			is JsonObject ->
				EditorSpec.Custom(json.json.decodeFromJsonElement(OpenSpec.serializer(), written))
			else -> throw SerializationException(SHAPE)
		}
	}

	override fun serialize(encoder: Encoder, value: EditorSpec) {
		val json = encoder as JsonEncoder

		json.encodeJsonElement(
			when (value) {
				EditorSpec.Found -> JsonNull
				is EditorSpec.Named -> JsonPrimitive(value.name)
				is EditorSpec.Custom ->
					json.json.encodeToJsonElement(
						OpenSpec.serializer(),
						value.open,
					)
			},
		)
	}

	private const val SHAPE =
		"expected an editor's name, or its command line: {\"run\": [...], \"terminal\": false}"
}
