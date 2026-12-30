package stapel.chat.internal

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.chat.model.OutboxEntry
import stapel.chat.model.OutboxVoice
import kotlin.time.Instant

/**
 * The outbox as devices hold it: a JSON list read entry by entry. An entry stored without its maker reads as having none
 * ([stapel.chat.Outbox] names it). One that cannot be read does not take the others with it: what is left of it is kept as
 * a message not sent ([OutboxEntry.UNREADABLE]) for the person to copy or delete.
 */
internal object StoredOutbox : KSerializer<List<OutboxEntry>> {
    private val list: KSerializer<List<OutboxEntry>> = ListSerializer(OutboxEntry.serializer())
    override val descriptor: SerialDescriptor = list.descriptor

    override fun serialize(encoder: Encoder, value: List<OutboxEntry>): Unit = encoder.encodeSerializableValue(list, value)

    override fun deserialize(decoder: Decoder): List<OutboxEntry> {
        if (decoder !is JsonDecoder) return decoder.decodeSerializableValue(list)
        val stored = decoder.decodeJsonElement() as? JsonArray ?: throw SerializationException("the stored outbox is not a list")
        return stored.mapIndexedNotNull { index, element -> read(decoder.json, element) ?: remains(decoder.json, element, index) }
    }

    private fun read(json: Json, element: JsonElement): OutboxEntry? {
        if (element !is JsonObject) return null
        val named = if ("accountId" in element) element else JsonObject(element + ("accountId" to JsonNull))
        return decode(json, OutboxEntry.serializer(), named)
    }

    /** What [element] still says; null when it does not name its conversation, so no thread could show it. */
    private fun remains(json: Json, element: JsonElement, index: Int): OutboxEntry? {
        val fields = element as? JsonObject ?: return null
        fun text(name: String): String? = (fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val conversation = text("conversationId") ?: return null
        return OutboxEntry(
            clientMsgId = text("clientMsgId") ?: "unreadable-$index",
            conversationId = conversation,
            body = text("body").orEmpty(),
            createdAt = text("createdAt")?.let(Instant::parseOrNull) ?: Instant.fromEpochMilliseconds(0),
            failure = OutboxEntry.UNREADABLE,
            voice = fields["voice"]?.let { decode(json, OutboxVoice.serializer(), it) },
            accountId = text("accountId"),
            workspaceId = text("workspaceId"),
        )
    }

    private fun <T> decode(json: Json, serializer: KSerializer<T>, element: JsonElement): T? = try {
        json.decodeFromJsonElement(serializer, element)
    } catch (_: IllegalArgumentException) {
        null
    }
}
