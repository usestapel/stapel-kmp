package stapel.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.audio.AudioStorage
import stapel.cache.StapelCache
import stapel.chat.api.ChatApi
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.ChatCapabilitiesResponse
import stapel.chat.api.model.ConversationResponse
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.api.wire.ChatWire
import stapel.chat.internal.ChatSpecs
import stapel.chat.model.ChatMessage
import stapel.chat.model.OutboxEntry
import stapel.chat.model.OutboxVoice
import stapel.chat.model.toChatMessage
import stapel.chat.thread.ChatThread
import stapel.chat.thread.ThreadCore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration.Companion.minutes
import stapel.runtime.AppPhase
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import stapel.realtime.RealtimeClient
import stapel.realtime.RealtimeState
import kotlinx.coroutines.flow.StateFlow
import stapel.result.StapelResult
import stapel.result.state.Resource
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.result.StapelError
import stapel.runtime.AppLifecycle
import stapel.runtime.IdGenerator
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * Where the chat library finds the things it does not own.
 *
 * @property socketBaseUrl the chat service's HTTP base URL; socket URLs are built beside it
 *   (`https://host/…` + a row's `socket_path` → `wss://host/ws/chat/<id>`).
 * @property viewer the signed-in account id, or null (the inbox stream key and "is this mine").
 * @property pageSize messages per history page.
 * @property inboxPath the inbox socket route (`ws/chat/inbox` on the shipped backend).
 * @property workspace the selected workspace id, or null for none (stapel-network's `ActiveWorkspace` when the app
 *   binds one): the conversation lists are cached per workspace, so a switch never shows the previous one's rooms.
 */
public class ChatConfig(
    public val socketBaseUrl: () -> String,
    public val viewer: () -> String?,
    public val pageSize: Int = 50,
    public val inboxPath: String = ChatWire.Sockets.INBOX_PATH,
    public val workspace: () -> String? = { null },
)

/**
 * Collaborators of [StapelChat].
 *
 * @property api the generated client.
 * @property cache the app's cache (threads, the inbox page and the outbox are stored in it).
 * @property realtime the app's realtime client.
 * @property scope the application scope (socket consumers, typing expiry).
 * @property clock time source (outbox timestamps, activity expiry).
 * @property ids `client_msg_id` source.
 * @property media stores voice recordings before their message is sent ([MediaPurpose.Audio]; stapel-cdn's
 *   `cdnModule()` binds one); null = voice messages cannot be sent ([StapelChat.canSendVoice] false).
 * @property recordings where the outbox's voice recordings are read for upload and deleted: the recorder's
 *   own storage (stapel-audio-platform's `audioModule()` binds it). Null = files, a handle being the
 *   recording's absolute path (Android, iOS, the desktop JVM).
 * @property lifecycle whether the app is in front of the person: a thread on screen is announced as being
 *   viewed ([ChatThread.setViewing]) only in the foreground. Null = always in the foreground.
 */
public class ChatDependencies(
    public val api: ChatApi,
    public val cache: StapelCache,
    public val realtime: RealtimeClient,
    public val scope: CoroutineScope,
    public val clock: Clock,
    public val ids: IdGenerator,
    public val media: MediaUploader? = null,
    public val recordings: AudioStorage? = null,
    public val lifecycle: AppLifecycle? = null,
)

/**
 * The chat library's entry: one per app. The conversation list is [inbox]; a thread is [thread], opened
 * by its screen and closed when the screen goes. Sockets are the module (the backend has no polling mode);
 * REST serves history, hydration, the sends and the writes a socket does not own.
 */
public class StapelChat(
    internal val deps: ChatDependencies,
    internal val config: ChatConfig,
) {
    internal val outbox: Outbox = Outbox(deps)

    /** The conversation list and its inbox stream. */
    public val inbox: ChatInbox = ChatInbox(this)

    /** The realtime transport's state, for the "reconnecting" / degradation indicator. */
    public val realtimeState: StateFlow<RealtimeState> get() = deps.realtime.state

    /** The signed-in account id, or null. */
    public val viewer: String? get() = config.viewer()

    /** Whether voice messages can be sent: a media uploader is bound ([ChatDependencies.media]). */
    public val canSendVoice: Boolean get() = deps.media != null

    /** Try the sockets again now (the action beside a refused or degraded indicator). */
    public fun reconnect(): Unit = deps.realtime.reconnect()

    internal val threads: ThreadRegistry = ThreadRegistry(this)

    internal val drafts: ChatDrafts = ChatDrafts(config.viewer)

    private val takeovers = MutableStateFlow(0)

    /**
     * Goes up each time another account takes over from the one signed in before, with or without a sign-out
     * between them. A screen that may outlive that keys what it holds by this value.
     */
    public val accountChanges: StateFlow<Int> = takeovers.asStateFlow()

    private var lastViewer: String? = config.viewer()

    init {
        deps.scope.launch {
            // A user-scoped entry is read again whenever the cache moves to another account's partition.
            deps.cache.observe(ChatSpecs.outbox) { StapelResult.Err(TransportFailure.Offline("the outbox is local")) }.collect {
                val now = config.viewer() ?: return@collect
                val before = lastViewer
                lastViewer = now
                if (before != null && before != now) takeOver()
            }
        }
    }

    /** The inbox stream is the account's own: it is opened again for the new one. */
    private fun takeOver() {
        val listening = inbox.running.value
        if (listening) inbox.stop()
        takeovers.update { it + 1 }
        if (listening) inbox.start()
    }

    private val direct = DirectConversations(this)

    /**
     * What this deployment's chat accepts, through the cache: which conversation kinds can be created,
     * whether messages carry attachments, how long a [ChatThread.setViewing] announcement holds. A client
     * hides what an axis turns off; while the answer is not known (loading, failed) nothing that needs an
     * axis is offered.
     */
    public val capabilities: Flow<Resource<ChatCapabilitiesResponse>>
        get() = deps.cache.observe(ChatSpecs.capabilities) { deps.api.getCapabilities() }

    /** How many thread handles are on screen ([ChatThread.setViewing]). */
    internal val shownThreads = MutableStateFlow(0)

    /** A chat screen is shown and the app is in the foreground. */
    private val attended: Flow<Boolean> =
        combine(shownThreads, deps.lifecycle?.phase ?: flowOf(AppPhase.Foreground)) { shown, phase -> shown > 0 && phase == AppPhase.Foreground }

    /**
     * [capabilities] as they are known: null while they are not. A failed read is tried again only while a
     * chat screen is shown in the foreground, after a pause that doubles from [CAPABILITIES_RETRY] up to
     * [CAPABILITIES_RETRY_MAX]. All collectors share one reader.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    internal val knownCapabilities: Flow<ChatCapabilitiesResponse?> = flow {
        var pause = CAPABILITIES_RETRY
        emitAll(
            capabilities.transformLatest { read ->
                emit((read as? Resource.Ready)?.data)
                if (read is Resource.Ready) pause = CAPABILITIES_RETRY
                while (read is Resource.Failed) {
                    attended.first { it }
                    delay(pause)
                    if (!attended.first()) continue
                    pause = minOf(pause * 2, CAPABILITIES_RETRY_MAX)
                    val again = deps.cache.get(ChatSpecs.capabilities) { deps.api.getCapabilities() }
                    if (again is StapelResult.Ok) {
                        emit(again.value)
                        break
                    }
                }
            },
        )
    }.distinctUntilChanged().shareIn(deps.scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), replay = 1)

    /**
     * Opens the direct conversation with [userId]: the one the two already have, else a new one. Idempotent:
     * repeated and simultaneous calls end in the same conversation, and a caller that goes away does not
     * undo it for the others. A conversation held in [inbox] is answered without a request.
     *
     * A refusal is `ChatSendRefused` whatever its reason (a block, a rule of the app, an id that names
     * nobody); show a neutral line, never a guess ([stapel.chat.presentation.isDirectRefusal]). An existing
     * conversation is still returned to someone who may no longer write in it.
     */
    public suspend fun openDirect(userId: String): StapelResult<ConversationResponse, ChatApiError> = direct.open(userId)

    /**
     * A handle on one conversation; call [ChatThread.open] to start it and [ChatThread.close] when done
     * (opened or not). Handles of one conversation share its live thread and its one stream subscription.
     */
    public fun thread(conversationId: String): ChatThread = ChatThread(threads.acquire(conversationId))

    private companion object {
        /** Before the first retry of a failed capabilities read, and the longest pause between two. */
        val CAPABILITIES_RETRY = 30.seconds
        val CAPABILITIES_RETRY_MAX = 5.minutes
    }
}

/**
 * The live threads by conversation, each with the number of handles holding it. A handle takes its
 * thread when created and lets go when closed; the last one out shuts it down, and the next handle of that
 * conversation gets a fresh one (from the cache). Transitions are atomic, so handles may come and go on any
 * thread.
 */
internal class ThreadRegistry(private val chat: StapelChat) {
    private class Held(val core: ThreadCore, val handles: Int)

    private val live = MutableStateFlow<Map<String, Held>>(emptyMap())

    fun acquire(conversationId: String): ThreadCore {
        var fresh: ThreadCore? = null
        val next = live.updateAndGet { all ->
            // A thread held for the account before is never joined.
            val held = all[conversationId]?.takeIf { it.core.account == chat.accountChanges.value }
            if (held != null) {
                all + (conversationId to Held(held.core, held.handles + 1))
            } else {
                val core = fresh ?: ThreadCore(chat, conversationId).also { fresh = it }
                all + (conversationId to Held(core, 1))
            }
        }
        val core = next.getValue(conversationId).core
        // A core built for a lost race was never started: it holds no subscription, only its idle job.
        fresh?.takeIf { it !== core }?.shutdown()
        return core
    }

    fun release(core: ThreadCore) {
        var last = false
        live.update { all ->
            last = false
            val held = all[core.conversationId]
            when {
                // Replaced by the next account's thread of the same conversation: nothing else will stop it.
                held == null || held.core !== core -> all.also { last = true }
                held.handles > 1 -> all + (core.conversationId to Held(core, held.handles - 1))
                else -> {
                    last = true
                    all - core.conversationId
                }
            }
        }
        if (last) core.shutdown()
    }
}

/**
 * The durable outbox: sends survive a dropped connection and a process restart (with a durable cache).
 *
 * Rules: one entry per `client_msg_id`; entries of a conversation are sent in order, and a transient
 * failure (no response, 5xx) stops the walk so a later message never overtakes an earlier one; a refusal
 * (4xx) marks that entry failed and the walk goes on; an entry leaves the outbox when the committed row
 * with its `client_msg_id` arrives by either path.
 *
 * A voice entry ([OutboxEntry.voice]) is uploaded first, in its turn ([MediaPurpose.Audio]); the stored
 * reference is written back into the entry (so a retry never uploads twice) and joins its attachments,
 * then the message is sent like any other. An upload with no answer, a 5xx, a 408 or a 429 stops the
 * walk like a transient send failure; any other refusal marks the entry failed with the media service's
 * code. The recording's file is deleted when the entry leaves the outbox (committed or discarded).
 *
 * A discarded entry is never sent: its running upload is stopped, an upload result that still comes is
 * dropped, and the walk goes on with the next entry. Only a post already on its way cannot be called back.
 */
internal class Outbox(private val deps: ChatDependencies) {
    val media: MediaUploader? get() = deps.media

    /** Where voice recordings live; a file storage reads any absolute-path handle. */
    val recordings: AudioStorage by lazy { deps.recordings ?: AudioStorage.files(".") }

    private val mutex = Mutex()
    private val flushing = Mutex()

    /** The running voice uploads by `client_msg_id`. */
    private val uploading = MutableStateFlow<Map<String, Job>>(emptyMap())

    /** What the listeners were last told. */
    private var announced: List<OutboxEntry> = emptyList()
    val listeners = mutableListOf<(List<OutboxEntry>) -> Unit>()

    /**
     * The listeners follow the stored outbox of the account the cache is on: once the session names the
     * account (after a reload of a cookie session, a cold start on a deep link) its stored entries are
     * announced, a switch of account announces the next account's, a sign-out an empty list. The cache is
     * the only source: nothing is fetched.
     */
    init {
        deps.scope.launch {
            deps.cache.observe(ChatSpecs.outbox) { StapelResult.Err(TransportFailure.Offline("the outbox is local")) }
                .collect { stored ->
                    val now = (stored as? Resource.Ready)?.data ?: emptyList()
                    if (mutex.withLock { remember(now) }) announce(now)
                }
        }
    }

    /**
     * The entries of the signed-in account, read from the cache every time: the cache keeps them per account
     * partition, so a read before the session named the account is empty without hiding what is stored, and
     * another account never sees them. A read that differs from what the listeners last saw is announced.
     */
    suspend fun entries(): List<OutboxEntry> {
        val (now, changed) = mutex.withLock { load().let { it to remember(it) } }
        if (changed) announce(now)
        return now
    }

    private suspend fun load(): List<OutboxEntry> = deps.cache.peek(ChatSpecs.outbox)?.data ?: emptyList()

    private fun remember(entries: List<OutboxEntry>): Boolean {
        if (entries == announced) return false
        announced = entries
        return true
    }

    private fun announce(entries: List<OutboxEntry>) = listeners.toList().forEach { it(entries) }

    private suspend fun change(transform: (List<OutboxEntry>) -> List<OutboxEntry>) {
        val next = mutex.withLock {
            val updated = transform(load())
            deps.cache.write(ChatSpecs.outbox, updated)
            remember(updated)
            updated
        }
        announce(next)
    }

    suspend fun add(entry: OutboxEntry) = change { list -> list.filterNot { it.clientMsgId == entry.clientMsgId } + entry }

    suspend fun remove(clientMsgId: String) {
        var gone: OutboxEntry? = null
        change { list ->
            gone = list.firstOrNull { it.clientMsgId == clientMsgId }
            list.filterNot { it.clientMsgId == clientMsgId }
        }
        uploading.value[clientMsgId]?.cancel()
        gone?.voice?.let { recordings.delete(it.handle) }
    }

    /** Puts [entry] in place of the one with its id; false when that one has left the outbox. */
    suspend fun replaceEntry(entry: OutboxEntry): Boolean {
        var held = false
        change { list ->
            held = list.any { it.clientMsgId == entry.clientMsgId }
            list.map { if (it.clientMsgId == entry.clientMsgId) entry else it }
        }
        return held
    }

    suspend fun holds(clientMsgId: String): Boolean = entries().any { it.clientMsgId == clientMsgId }

    /** Runs [upload] for the entry [clientMsgId] until it leaves the outbox; null when the upload was stopped. */
    suspend fun <T : Any> whileHeld(clientMsgId: String, upload: suspend () -> T): T? = coroutineScope {
        val running = async { upload() }
        // Known to `remove` before the entry is looked for: a discard at any moment is seen by one of the two.
        uploading.update { it + (clientMsgId to running) }
        try {
            if (!holds(clientMsgId)) running.cancel()
            running.join()
            if (running.isCancelled) null else running.await()
        } finally {
            uploading.update { it - clientMsgId }
        }
    }

    suspend fun markFailed(clientMsgId: String, code: String?, params: Map<String, String> = emptyMap()) = change { list ->
        list.map { if (it.clientMsgId == clientMsgId) it.copy(failure = code ?: "unknown", failureParams = params) else it }
    }

    suspend fun clearFailure(clientMsgId: String) =
        change { list -> list.map { if (it.clientMsgId == clientMsgId) it.copy(failure = null, failureParams = emptyMap()) else it } }

    /** Drops every entry of [conversationId] (the viewer lost access to it); recordings are deleted. */
    suspend fun dropConversation(conversationId: String) {
        var gone: List<OutboxEntry> = emptyList()
        change { list ->
            gone = list.filter { it.conversationId == conversationId }
            list.filterNot { it.conversationId == conversationId }
        }
        gone.forEach { uploading.value[it.clientMsgId]?.cancel() }
        gone.forEach { entry -> entry.voice?.let { recordings.delete(it.handle) } }
    }

    /**
     * Sends the waiting entries of [conversationId] in order; [onCommitted] receives each committed row,
     * [onRefused] the code of each refusal (after the entry is marked failed).
     */
    suspend fun flush(
        conversationId: String,
        onRefused: suspend (String) -> Unit = {},
        onCommitted: suspend (ChatMessage) -> Unit,
    ) {
        flushing.withLock {
            for (queued in entries().filter { it.conversationId == conversationId && it.failure == null }) {
                // Read again: it may have been discarded or confirmed while an earlier entry was being sent.
                val waiting = entries().firstOrNull { it.clientMsgId == queued.clientMsgId && it.failure == null } ?: continue
                val entry = when (val voice = uploadVoice(waiting)) {
                    VoiceStep.Wait -> return
                    VoiceStep.Refused, VoiceStep.Gone -> continue
                    is VoiceStep.Ready -> voice.entry
                }
                val request = SendMessageRequest(
                    body = entry.body,
                    attachments = entry.attachments.takeIf { it.isNotEmpty() },
                    replyTo = entry.replyTo,
                    clientMsgId = entry.clientMsgId,
                )
                when (val result = deps.api.createConversationsMessages(conversationId, request)) {
                    is StapelResult.Ok -> {
                        onCommitted(result.value.toChatMessage())
                        remove(entry.clientMsgId)
                    }
                    is StapelResult.Err -> {
                        if (isTransient(result.error)) return
                        markFailed(entry.clientMsgId, result.error.code.value, result.error.params.asMap())
                        onRefused(result.error.code.value)
                    }
                }
            }
        }
    }
}

private sealed interface VoiceStep {
    data object Wait : VoiceStep

    data object Refused : VoiceStep

    /** The entry left the outbox meanwhile: there is nothing to send. */
    data object Gone : VoiceStep

    class Ready(val entry: OutboxEntry) : VoiceStep
}

/** Uploads [entry]'s recording when it has one not yet stored; [VoiceStep.Ready] carries the entry to send. */
private suspend fun Outbox.uploadVoice(entry: OutboxEntry): VoiceStep {
    val voice = entry.voice
    if (voice == null || voice.key != null) return VoiceStep.Ready(entry)
    val media = media
    if (media == null) {
        markFailed(entry.clientMsgId, OutboxVoice.UNAVAILABLE)
        return VoiceStep.Refused
    }
    val open = recordings.opener(voice.handle)
    if (open == null) {
        markFailed(entry.clientMsgId, OutboxVoice.FILE_MISSING)
        return VoiceStep.Refused
    }
    val file = FilePart(voice.fileName, voice.contentType, voice.sizeBytes, open)
    return when (val stored = whileHeld(entry.clientMsgId) { media.upload(MediaPurpose.Audio, file, null) }) {
        null -> if (holds(entry.clientMsgId)) VoiceStep.Wait else VoiceStep.Gone
        is StapelResult.Ok -> {
            val key = stored.value.ref
            val ready = entry.copy(voice = voice.copy(key = key), attachments = entry.attachments + voiceAttachment(key, voice.durationMs))
            if (replaceEntry(ready)) VoiceStep.Ready(ready) else VoiceStep.Gone
        }
        is StapelResult.Err -> {
            if (uploadIsTransient(stored.error)) return VoiceStep.Wait
            markFailed(entry.clientMsgId, stored.error.code.value, stored.error.params.asMap())
            VoiceStep.Refused
        }
    }
}

/** The send attachment of a stored voice recording: the contract's `{key, type}` plus the recorded `duration_ms`. */
internal fun voiceAttachment(key: String, durationMs: Long): JsonObject = JsonObject(
    mapOf(
        "key" to JsonPrimitive(key),
        "type" to JsonPrimitive(OutboxVoice.ATTACHMENT_TYPE),
        "duration_ms" to JsonPrimitive(durationMs),
    ),
)

/** No answer, a server fault, a timeout or a rate limit: the upload is tried again with the next flush. */
private fun uploadIsTransient(error: StapelError): Boolean {
    val status = error.status ?: return true
    return status >= 500 || status == 429 || status == 408
}

/** No answer, or a server fault: the send is retried later, never reported as refused. */
internal fun isTransient(error: ChatApiError): Boolean {
    if (error is TransportCarrier && error.failure is TransportFailure.NoResponse) return true
    val status = error.status
    return status == null || status >= 500 || status == 429
}
