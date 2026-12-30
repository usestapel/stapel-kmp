package stapel.chat.internal

import kotlinx.serialization.builtins.ListSerializer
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

/** Bumped whenever the stored shape of server data below changes; the cache then drops old entries on read. */
private const val STORE_SHAPE = "chat-store-1"

/**
 * The mark every stored outbox carries. It NEVER changes, whatever the contract or [STORE_SHAPE] do: the cache deletes an
 * entry stored under another mark, and nothing brings an unsent message back. The value is only what devices already
 * hold; it says nothing about the contract and is for the outbox alone.
 *
 * When the stored form of [OutboxEntry] changes, keep this string and teach [StoredOutbox] to read the old form too: new
 * fields get defaults, a renamed one keeps its stored name, anything else is transformed on read.
 */
internal const val OUTBOX_MARK: String = "1136d50ab60076ef9953cb4556fc2ec2444b750eb445407987221ea2cff6b916:chat-store-1"

/** The chat's cache entries under the pinned contract. */
internal object ChatSpecs : ContractSpecs(ChatContract.SCHEMA_SHA256)

/** The cache entries of a release whose contract has the digest [contract]: server data is dropped when it changes. */
internal open class ContractSpecs(contract: String) {
    private val hash = "$contract:$STORE_SHAPE"

    /** The first page of the inbox; refreshed on every (re)connect of the inbox socket. */
    val conversations: QuerySpec<List<ConversationResponse>> = QuerySpec(
        CacheKey.of("chat", "conversations"),
        ListSerializer(ConversationResponse.serializer()),
        hash,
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
            hash,
            ReadPolicy.StaleWhileRevalidate(freshFor = 30.seconds, retainFor = Duration.INFINITE),
            Persistence.Durable,
        )

    val conversationsPattern: KeyPattern = KeyPattern.of("chat", "conversations")

    /** What the deployment's chat accepts; it changes with a deploy, not with a person. */
    val capabilities: QuerySpec<ChatCapabilitiesResponse> = QuerySpec(
        CacheKey.of("chat", "capabilities"),
        ChatCapabilitiesResponse.serializer(),
        hash,
        ReadPolicy.StaleWhileRevalidate(freshFor = 10.minutes, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    fun thread(conversationId: String): QuerySpec<ThreadSnapshot> = QuerySpec(
        CacheKey.of("chat", "thread", conversationId),
        ThreadSnapshot.serializer(),
        hash,
        ReadPolicy.CacheFirst(freshFor = Duration.INFINITE, retainFor = Duration.INFINITE),
        Persistence.Durable,
    )

    /**
     * Every unsent message of the account, whichever workspace it was written in ([OutboxEntry.workspaceId]). Stored
     * under [OUTBOX_MARK]: a new contract does not drop it.
     */
    val outbox: QuerySpec<List<OutboxEntry>> = QuerySpec(
        CacheKey.of("chat", "outbox"),
        StoredOutbox,
        OUTBOX_MARK,
        ReadPolicy.CacheFirst(freshFor = Duration.INFINITE, retainFor = Duration.INFINITE),
        Persistence.Durable,
        local = true,
    )
}
