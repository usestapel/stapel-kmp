package stapel.chat.internal

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonTransformingSerializer
import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.chat.api.ChatContract
import stapel.chat.ConversationFilter
import stapel.chat.api.model.ChatCapabilitiesResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.model.OutboxEntry
import stapel.chat.thread.ThreadSnapshot
import stapel.wire.CacheKey
import stapel.wire.KeyPattern
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** Bumped whenever a stored shape below changes; the cache then drops old entries on read. */
private const val STORE_SHAPE = "chat-store-1"
private val HASH = "${ChatContract.SCHEMA_SHA256}:$STORE_SHAPE"

/** [OutboxEntry] as devices hold it: one stored without its maker reads as having none ([stapel.chat.Outbox] names it). */
private object StoredOutboxEntry : JsonTransformingSerializer<OutboxEntry>(OutboxEntry.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element !is JsonObject || "accountId" in element) element else JsonObject(element + ("accountId" to JsonNull))
}

internal object ChatSpecs {
    /** The first page of the inbox; refreshed on every (re)connect of the inbox socket. */
    val conversations: QuerySpec<List<ConversationResponse>> = QuerySpec(
        CacheKey.of("chat", "conversations"),
        ListSerializer(ConversationResponse.serializer()),
        HASH,
        ReadPolicy.StaleWhileRevalidate(freshFor = 30.seconds, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    /**
     * The first page of the list narrowed by [filter] (the unfiltered one is [conversations]) in [workspace]
     * (null: the app has no workspace selection, the key is the plain one): a list is never read under
     * another workspace's key.
     */
    fun conversations(filter: ConversationFilter, workspace: String? = null): QuerySpec<List<ConversationResponse>> =
        if (filter.isEmpty && workspace == null) conversations else QuerySpec(
            CacheKey.of("chat", "conversations", *listOfNotNull(filter.storageSegment, workspace?.let { "ws=$it" }).toTypedArray()),
            ListSerializer(ConversationResponse.serializer()),
            HASH,
            ReadPolicy.StaleWhileRevalidate(freshFor = 30.seconds, retainFor = Duration.INFINITE),
            Persistence.Durable,
        )

    val conversationsPattern: KeyPattern = KeyPattern.of("chat", "conversations")

    /** What the deployment's chat accepts; it changes with a deploy, not with a person. */
    val capabilities: QuerySpec<ChatCapabilitiesResponse> = QuerySpec(
        CacheKey.of("chat", "capabilities"),
        ChatCapabilitiesResponse.serializer(),
        HASH,
        ReadPolicy.StaleWhileRevalidate(freshFor = 10.minutes, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    fun thread(conversationId: String): QuerySpec<ThreadSnapshot> = QuerySpec(
        CacheKey.of("chat", "thread", conversationId),
        ThreadSnapshot.serializer(),
        HASH,
        ReadPolicy.CacheFirst(freshFor = Duration.INFINITE, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    /** Every unsent message of the account, whichever workspace it was written in ([OutboxEntry.workspaceId]). */
    val outbox: QuerySpec<List<OutboxEntry>> = QuerySpec(
        CacheKey.of("chat", "outbox"),
        ListSerializer(StoredOutboxEntry),
        HASH,
        ReadPolicy.CacheFirst(freshFor = Duration.INFINITE, retainFor = Duration.INFINITE),
        Persistence.Durable,
        local = true,
    )
}
