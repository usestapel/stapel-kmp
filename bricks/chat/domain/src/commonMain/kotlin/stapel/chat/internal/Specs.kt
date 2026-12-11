package stapel.chat.internal

import kotlinx.serialization.builtins.ListSerializer
import stapel.cache.Persistence
import stapel.cache.QuerySpec
import stapel.cache.ReadPolicy
import stapel.chat.api.ChatContract
import stapel.chat.ConversationFilter
import stapel.chat.api.model.ConversationResponse
import stapel.chat.model.OutboxEntry
import stapel.chat.thread.ThreadSnapshot
import stapel.wire.CacheKey
import stapel.wire.KeyPattern
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Bumped whenever a stored shape below changes; the cache then drops old entries on read. */
private const val STORE_SHAPE = "chat-store-1"
private val HASH = "${ChatContract.SCHEMA_SHA256}:$STORE_SHAPE"

internal object ChatSpecs {
    /** The first page of the inbox; refreshed on every (re)connect of the inbox socket. */
    val conversations: QuerySpec<List<ConversationResponse>> = QuerySpec(
        CacheKey.of("chat", "conversations"),
        ListSerializer(ConversationResponse.serializer()),
        HASH,
        ReadPolicy.StaleWhileRevalidate(freshFor = 30.seconds, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    /** The first page of the list narrowed by [filter]; the unfiltered one is [conversations]. */
    fun conversations(filter: ConversationFilter): QuerySpec<List<ConversationResponse>> =
        if (filter.isEmpty) conversations else QuerySpec(
            CacheKey.of("chat", "conversations", filter.storageSegment),
            ListSerializer(ConversationResponse.serializer()),
            HASH,
            ReadPolicy.StaleWhileRevalidate(freshFor = 30.seconds, retainFor = Duration.INFINITE),
            Persistence.Durable,
        )

    val conversationsPattern: KeyPattern = KeyPattern.of("chat", "conversations")

    fun thread(conversationId: String): QuerySpec<ThreadSnapshot> = QuerySpec(
        CacheKey.of("chat", "thread", conversationId),
        ThreadSnapshot.serializer(),
        HASH,
        ReadPolicy.CacheFirst(freshFor = Duration.INFINITE, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    val outbox: QuerySpec<List<OutboxEntry>> = QuerySpec(
        CacheKey.of("chat", "outbox"),
        ListSerializer(OutboxEntry.serializer()),
        HASH,
        ReadPolicy.CacheFirst(freshFor = Duration.INFINITE, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )
}
