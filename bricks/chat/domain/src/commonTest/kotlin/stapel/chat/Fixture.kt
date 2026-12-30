package stapel.chat

import stapel.chat.api.model.ChatCapabilitiesResponseAttachmentMetadata
import stapel.chat.api.model.ChatCapabilitiesResponseChatKindsItem
import stapel.chat.api.model.ChatCapabilitiesResponse
import stapel.chat.api.model.MessageResponseKind
import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.api.model.ParticipantResponseRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.withContext
import stapel.result.StapelError
import stapel.result.StapelResult
import stapel.audio.AudioStorage
import stapel.wire.ApiTransport
import stapel.wire.CallAccount
import stapel.wire.CallWorkspace
import stapel.wire.OperationCall
import stapel.wire.OperationSpec
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.cache.CacheStore
import stapel.cache.CacheStoreFactory
import stapel.cache.StoredEntry
import stapel.cache.ManagedStapelCache
import stapel.cache.MemoryCacheStoreFactory
import stapel.cache.PartitionId
import stapel.cache.PartitionStores
import stapel.cache.StapelCache
import stapel.cache.StapelCacheConfig
import stapel.cache.WorkspacePartitions
import stapel.chat.api.ChatApiClient
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.MessageResponse
import stapel.chat.api.model.PaginatedMessageResponseList
import stapel.chat.api.model.ParticipantResponse
import stapel.network.RefreshVerdict
import stapel.network.CredentialOrigins
import stapel.network.RequestAuthenticator
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeDependencies
import stapel.realtime.testing.FakeRealtimeServer
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.runtime.IdGenerator
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.FakeAppLifecycle
import stapel.testing.FakeConnectivity
import stapel.testing.virtualTimeClock
import stapel.wire.PageCursor
import stapel.wire.WireJson
import kotlin.random.Random
import kotlin.time.Instant

internal object Ops {
    const val GET = "chat_api_v1_conversations_retrieve"
    const val LIST = "chat_api_v1_conversations_list"
    const val MESSAGE = "chat_api_v1_conversations_messages_retrieve"
    const val HISTORY = "chat_api_v1_conversations_messages_list"
    const val SEND = "chat_api_v1_conversations_messages_create"
    const val EDIT = "chat_api_v1_conversations_messages_partial_update"
    const val DELETE = "chat_api_v1_conversations_messages_destroy"
    const val READ = "chat_api_v1_conversations_read_create"
    const val CREATE = "chat_api_v1_conversations_create"
    const val CAPABILITIES = "chat_api_v1_capabilities_retrieve"
    const val ACTIVITY = "chat_api_v1_conversations_activity_create"
}

internal const val CONV = "c1"
internal const val ME = "u1"
internal const val PEER = "u2"
internal const val STREAM = "chat:conv:c1"
internal val T0: Instant = Instant.parse("2026-08-24T10:00:00Z")

internal fun participant(userId: String, read: Int = 0, online: Boolean = false): ParticipantResponse =
    ParticipantResponse(userId = userId, role = ParticipantResponseRole.Member, lastReadSeq = read, lastDeliveredSeq = read, online = online)

internal fun conversation(lastSeq: Int = 0, myRead: Int = 0, peerRead: Int = 0): ConversationResponse = ConversationResponse(
    id = CONV, kind = ConversationResponseKind.Direct, scopeKey = "s", supportStatus = "", lastSeq = lastSeq, unreadCount = 0,
    createdAt = T0, updatedAt = T0, streamKey = STREAM, socketPath = "/ws/chat/$CONV",
    participants = listOf(participant(ME, myRead), participant(PEER, peerRead)),
)

/** What a deployment answers; [lease] 0 = the `viewing` frame is not wanted, which keeps it out of tests about anything else. */
internal fun capabilities(
    lease: Int = 0,
    kinds: List<ChatCapabilitiesResponseChatKindsItem> = ChatCapabilitiesResponseChatKindsItem.known,
    attachments: Boolean = true,
    maxAttachments: Int = 10,
) = ChatCapabilitiesResponse(
    attachmentTypes = emptyList(), activityStates = emptyList(), chatKinds = kinds, attachments = attachments, locationAttachments = false,
    attachmentMetadata = ChatCapabilitiesResponseAttachmentMetadata.Cdn, maxAttachments = maxAttachments, maxGroupParticipants = 50, blocksEnforced = true,
    maxPreviewB64Bytes = 1024, maxBodyLength = 4000, editWindowS = 0, subjectTypes = emptyList(), moderationTargetType = "",
    directMessagePush = lease > 0, viewingLeaseS = lease,
)

internal fun rest(seq: Int, revSeq: Int = seq, sender: String = PEER, body: String = "m$seq", clientMsgId: String? = null, deleted: Boolean = false) =
    MessageResponse(
        id = "m$seq", conversationId = CONV, seq = seq, revSeq = revSeq, kind = MessageResponseKind.Text, body = if (deleted) "" else body,
        createdAt = T0, senderId = sender, clientMsgId = clientMsgId, deleted = deleted, attachments = emptyList(),
    )

internal fun page(vararg items: MessageResponse, older: String? = null) = PaginatedMessageResponseList(
    items = items.toList(), nextAnchor = older?.let(::PageCursor), hasNext = older != null, hasPrev = false, count = items.size,
)

/** The socket payload exactly as `realtime.message_payload` writes it (`message_id`, not `id`). */
internal fun wire(
    seq: Long,
    revSeq: Long = seq,
    sender: String? = PEER,
    body: String = "m$seq",
    clientMsgId: String? = null,
    deleted: Boolean = false,
    id: String = "m$seq",
    hidden: Boolean = false,
    movedTo: String? = null,
    replyTo: String? = null,
) =
    JsonObject(
        mapOf(
            "message_id" to JsonPrimitive(id), "conversation_id" to JsonPrimitive(CONV),
            "sender_id" to (sender?.let(::JsonPrimitive) ?: JsonNull), "seq" to JsonPrimitive(seq), "rev_seq" to JsonPrimitive(revSeq),
            "kind" to JsonPrimitive("text"), "body" to JsonPrimitive(if (deleted || hidden) "" else body),
            "reply_to" to (replyTo?.let(::JsonPrimitive) ?: JsonNull),
            "attachments" to JsonArray(emptyList()), "client_msg_id" to (clientMsgId?.let(::JsonPrimitive) ?: JsonNull),
            "edited" to JsonPrimitive(revSeq != seq && !deleted && !hidden), "edited_at" to JsonNull,
            "deleted" to JsonPrimitive(deleted), "deleted_at" to if (deleted) JsonPrimitive("2026-08-24T10:05:00Z") else JsonNull,
            "created_at" to JsonPrimitive("2026-08-24T10:00:00Z"),
            "hidden" to JsonPrimitive(hidden), "hidden_at" to if (hidden) JsonPrimitive("2026-08-24T10:06:00Z") else JsonNull,
            "hidden_by" to JsonPrimitive(""), "hide_reason" to JsonPrimitive(""),
            "moved_from" to JsonNull, "moved_to" to (movedTo?.let(::JsonPrimitive) ?: JsonNull),
        ),
    )

internal fun refusal(code: String, status: Int): FakeAnswer =
    FakeAnswer.Refusal(ErrorEnvelope(ErrorCode(code), status, ErrorParams(emptyMap()), serverText = code))

private object Auth : RequestAuthenticator {
    override suspend fun accessToken(): String = "tok"
    override suspend fun refresh(failedToken: String?): RefreshVerdict = RefreshVerdict.Unavailable
}

/** The library over a scripted REST transport, a scripted socket server and a memory cache. */
internal class Fixture(
    scope: TestScope,
    var viewer: String? = ME,
    media: stapel.wire.MediaUploader? = null,
    stores: CacheStoreFactory = MemoryCacheStoreFactory(),
    val lifecycle: FakeAppLifecycle = FakeAppLifecycle(),
    val connectivity: FakeConnectivity = FakeConnectivity(),
    workspaces: WorkspacePartitions? = null,
    recordings: AudioStorage? = null,
    sendPictures: Boolean = true,
    sendVoice: Boolean = true,
    session: RequestAuthenticator = Auth,
    attachmentRetryLimit: kotlin.time.Duration = ChatConfig.DefaultAttachmentRetryLimit,
) {
    /** The session's state, which says that [viewer] may answer differently. */
    val viewerChanges = MutableSharedFlow<Unit>()

    /** Every call in order: the operation and the workspace it names, by itself or as the one selected. */
    val sentAs = mutableListOf<Pair<String, String?>>()

    /** The same calls and the account each is bound to; null = whoever is signed in. */
    val sentBy = mutableListOf<Pair<String, CallAccount?>>()

    val api = FakeApiTransport().apply { on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities()) } }
    private val holds = mutableMapOf<String, ArrayDeque<CompletableDeferred<Unit>>>()

    /**
     * The next call of [op] is answered only once the returned gate completes, and then even if its caller
     * was cancelled meanwhile: a response already on its way (an HTTP engine resumes a call whose answer
     * arrived before the cancellation was seen).
     */
    fun hold(op: String): CompletableDeferred<Unit> = CompletableDeferred<Unit>().also { holds.getOrPut(op) { ArrayDeque() }.addLast(it) }
    /** Operations that are never answered: the call waits until its caller is cancelled. */
    val stalled = mutableSetOf<String>()
    val server = FakeRealtimeServer()
    private val virtual = scope.virtualTimeClock()
    private var lag: kotlin.time.Duration = kotlin.time.Duration.ZERO

    /** The app's wall clock: virtual time, behind it by [clockLag] (a wall clock and a timer need not agree). */
    val clock: kotlin.time.Clock = object : kotlin.time.Clock {
        override fun now(): kotlin.time.Instant = virtual.now() - lag
    }

    /** From now on the wall clock reads [by] behind virtual time. */
    fun clockLag(by: kotlin.time.Duration) {
        lag = by
    }
    val cache: ManagedStapelCache = StapelCache(StapelCacheConfig(json = WireJson, scope = scope.backgroundScope, clock = clock, storeFactory = stores, workspaces = workspaces))
    val realtime = RealtimeClient(RealtimeDependencies(server, session, CredentialOrigins(setOf("https://api.test")), scope.backgroundScope, clock, Random(3)))
    private var nextId = 0

    /** The selected workspace (stapel-network's `ActiveWorkspace`), read by the chat on every use. */
    var workspace: String? = null
    val chat = StapelChat(
        ChatDependencies(ChatApiClient(HeldTransport(api, holds, stalled) { op, named, account -> sentBy += op to account; sentAs += op to (if (named != null) named.id else workspace) }), cache, realtime, scope.backgroundScope, clock, IdGenerator { "cid-${++nextId}" }, media, recordings, lifecycle = lifecycle, connectivity = connectivity),
        ChatConfig(socketBaseUrl = { "https://api.test/" }, viewer = { viewer }, workspace = { workspace }, viewerChanges = viewerChanges, sendPictures = sendPictures, sendVoice = sendVoice, attachmentRetryLimit = attachmentRetryLimit),
    )

    suspend fun signIn() {
        cache.setAccount(viewer)
    }

    fun calls(op: String) = api.calls.filter { it.first == op }.map { it.second }
}

/** [inner] with per-operation gates ([Fixture.hold]). */
private class HeldTransport(
    private val inner: FakeApiTransport,
    private val holds: MutableMap<String, ArrayDeque<CompletableDeferred<Unit>>>,
    private val stalled: Set<String>,
    private val called: (String, CallWorkspace?, CallAccount?) -> Unit,
) : ApiTransport by inner {
    override suspend fun <B, T, E : StapelError> execute(spec: OperationSpec<B, T, E>, call: OperationCall<B>): StapelResult<T, E> {
        called(spec.id, currentCoroutineContext()[CallWorkspace], currentCoroutineContext()[CallAccount])
        if (spec.id in stalled) awaitCancellation()
        val gate = holds[spec.id]?.removeFirstOrNull()
        if (gate != null) withContext(NonCancellable) { gate.await() }
        return inner.execute(spec, call)
    }
}

/**
 * Storage that outlives its cache, like a database across a reload: memory partitions that a close keeps
 * (one instance shared by the fixtures of the "before" and "after" page).
 */
internal class KeptStores : CacheStoreFactory {
    private val inner = MemoryCacheStoreFactory()
    private val open = mutableMapOf<PartitionId, PartitionStores>()

    override val durable: Boolean get() = true

    /** Runs before an entry is read: throw to fail, suspend to hold. */
    var onGet: suspend () -> Unit = {}

    override suspend fun open(partition: PartitionId): PartitionStores {
        val stores = open.getOrPut(partition) { inner.open(partition) }
        val entries = object : CacheStore by stores.entries {
            override suspend fun get(storageKey: String): StoredEntry? {
                onGet()
                return stores.entries.get(storageKey)
            }
        }
        return PartitionStores(entries, stores.lists) {}
    }

    override suspend fun destroy(partition: PartitionId) {
        open.remove(partition)
        inner.destroy(partition)
    }

    override suspend fun listPartitions(): List<PartitionId> = inner.listPartitions()
}
