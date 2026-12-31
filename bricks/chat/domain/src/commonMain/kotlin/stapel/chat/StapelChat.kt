package stapel.chat

import stapel.wire.MediaSourceUnreadable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import stapel.audio.AudioHandle
import stapel.audio.AudioRecorder
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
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
import stapel.runtime.Connectivity
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withTimeoutOrNull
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
import stapel.network.Delivery
import stapel.network.deliver
import stapel.result.TransportCarrier
import stapel.result.TransportFailure
import stapel.result.transportFailureOrNull
import stapel.result.StapelError
import stapel.runtime.AppLifecycle
import stapel.runtime.IdGenerator
import stapel.runtime.NetworkStatus
import stapel.wire.DeferredWrite
import stapel.wire.FilePart
import stapel.wire.MediaPurpose
import stapel.wire.MediaUploader
import stapel.wire.sameAccount
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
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
 * @property viewerChanges emits when [viewer] may answer differently (`chatModule()` passes the session's state), so that
 *   [StapelChat.unsent] follows a sign-out at once, and a thread whose account left while it was opening connects once that
 *   account is back. Without it, the first follows with the next change of the cache or a draft, the second is opened again.
 * @property sendPictures the composer sends pictures (where the upload queue and the server allow them). False: none can
 *   be attached, whatever is bound; received ones are shown as before.
 * @property sendVoice voice messages can be recorded and sent (where the uploader, the recorder and the server allow
 *   them). False: none, whatever is bound; received ones are shown and played as before.
 * @property attachmentRetryLimit how long a send is retried while the server answers that it cannot check an
 *   attachment (`error.503.chat_attachment_unavailable`: a passing fault and a wrong setup look the same). Then the
 *   message is marked not sent, with a retry under the same `client_msg_id`, and the ones after it go out. Only time
 *   waited online for this answer counts. `Duration.INFINITE` = retried without end.
 */
public class ChatConfig(
    public val socketBaseUrl: () -> String,
    public val viewer: () -> String?,
    public val pageSize: Int = 50,
    public val inboxPath: String = ChatWire.Sockets.INBOX_PATH,
    public val workspace: () -> String? = { null },
    public val viewerChanges: Flow<*> = emptyFlow<Unit>(),
    public val sendPictures: Boolean = true,
    public val sendVoice: Boolean = true,
    public val attachmentRetryLimit: Duration = DefaultAttachmentRetryLimit,
) {
    init {
        require(!attachmentRetryLimit.isNegative()) { "attachmentRetryLimit must not be negative, got $attachmentRetryLimit" }
    }

    /** Defaults. */
    public companion object {
        /** The default [attachmentRetryLimit]: 3 minutes. */
        public val DefaultAttachmentRetryLimit: Duration = 3.minutes
    }
}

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
 *   own storage (stapel-audio-platform's `audioModule()` binds it). Null = files, an entry holding the
 *   recording's absolute path (Android, iOS, the desktop JVM): bind the storage, or a voice that waits while an
 *   update moves the app's container is lost.
 * @property lifecycle whether the app is in front of the person: a thread on screen is announced as being
 *   viewed ([ChatThread.setViewing]) only in the foreground. Null = always in the foreground.
 * @property connectivity the device's reachability: when it comes back, waiting sends go at once. Null =
 *   they wait for their timer or the thread socket coming up.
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
    public val connectivity: Connectivity? = null,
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
    internal val outbox: Outbox = Outbox(deps, config.attachmentRetryLimit)

    /** The conversation list and its inbox stream. */
    public val inbox: ChatInbox = ChatInbox(this)

    /** The realtime transport's state, for the "reconnecting" / degradation indicator. */
    public val realtimeState: StateFlow<RealtimeState> get() = deps.realtime.state

    /** The signed-in account id, or null. */
    public val viewer: String? get() = config.viewer()

    /** Whether voice messages can be sent: the app has them on ([ChatConfig.sendVoice]) and a media uploader is bound ([ChatDependencies.media]). */
    public val canSendVoice: Boolean get() = config.sendVoice && deps.media != null

    /** The recordings on this device by account and conversation; `chatModule()` sets it. Null: they lie where the recorder puts them. */
    internal var voiceFiles: VoiceFiles? = null

    /**
     * [base] for the voice messages of [conversationId]: what it records is deleted when the account signs out or loses the
     * conversation, also when the app is closed in the middle. `ChatBrick` does this; an app that mounts `ThreadScreen`
     * itself passes it in `ChatAudio`. [base] itself for a chat built without `chatModule()`, or with no storage bound.
     */
    public fun recorder(base: AudioRecorder, conversationId: String): AudioRecorder =
        voiceFiles?.let { ConversationRecorder(base, it, deps.scope, config.viewer, conversationId) } ?: base

    /** Try the sockets again now (the action beside a refused or degraded indicator). */
    public fun reconnect(): Unit = deps.realtime.reconnect()

    internal val threads: ThreadRegistry = ThreadRegistry(this)

    internal val drafts: ChatDrafts = ChatDrafts(config.viewer)

    /**
     * What the signed-in account has not sent, read from this device alone and kept current. [ChatUnsent.known] is false
     * while that cannot be said: nobody is signed in, the outbox is not read yet, or the device could not read it.
     */
    public val unsent: Flow<ChatUnsent>
        get() = combine(outbox.stored(config.viewer), drafts.changes, config.viewerChanges.map { }.onStart { emit(Unit) }) { stored, _, _ ->
            val account = config.viewer()
            // Read while someone else, or nobody, was the viewer: nothing is known of this one yet.
            val entries = stored.entries.takeIf { account != null && sameAccount(stored.viewer, account) }
            val own = entries.orEmpty().filter { it.accountId == null || sameAccount(it.accountId, account) }
            ChatUnsent(account, own.size, own.count { it.failure != null }, drafts.holdText(account), known = entries != null)
        }.distinctUntilChanged()

    /**
     * [unsent] once it is known, or as unknown after [atMost]: a store that does not answer never holds up the sign-out
     * (`AuthConfig(confirmSignOut = { chat.unsentNow().isEmpty || askThePerson() })`).
     */
    public suspend fun unsentNow(atMost: Duration = 1.seconds): ChatUnsent {
        // On the app's scope: a read that cannot be cancelled is left to itself.
        val read = deps.scope.async { unsent.first { it.known } }
        try {
            return withTimeoutOrNull(atMost) { read.await() }
                ?: config.viewer().let { ChatUnsent(it, 0, 0, drafts.holdText(it), known = false) }
        } finally {
            read.cancel()
        }
    }

    /** [accountId] signed out: its recordings and drafts go as its stored messages do. */
    internal suspend fun forgetUnsent(accountId: String) {
        drafts.forget(accountId)
        outbox.deleteRecordingsOf(accountId)
    }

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

    /** The live thread of [conversationId] for [account], if a screen shows it. */
    fun held(conversationId: String, account: Int): ThreadCore? = live.value[conversationId]?.core?.takeIf { it.account == account }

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
 * failure (no response, timeout, 5xx, rate limit) stops the walk so a later message never overtakes an
 * earlier one; a refusal (any other 4xx) marks that entry failed and the walk goes on; an entry leaves the
 * outbox when the committed row with its `client_msg_id` arrives by either path.
 *
 * After a transient failure the conversation's queued entries wait ([OutboxEntry.waitingToRetry]) and are
 * sent again: by one timer for the whole outbox, after 5 s, 10 s, 20 s, 40 s and then every 60 s (each up to
 * a tenth shorter), or for as long as the server's `Retry-After` names; at once when the network comes back,
 * the thread socket comes up or a message is added, unless the server named the wait; at once when the
 * person asks. Only a conversation with a live thread is retried ([senders]); the entries are the account's,
 * so a sign-out or another account leaves nothing to time.
 *
 * One transient answer has a limit: [ATTACHMENT_UNAVAILABLE], which the server also gives for a setup that no wait
 * cures. Once an entry has waited [attachmentRetryLimit] for it, the entry is marked failed and the walk goes on.
 * What counts is the pauses between two such answers, each no longer than it was planned and none in which the
 * device was offline: time offline, suspended or with the app closed is not held against the message. The sum is
 * stored with the entry ([OutboxEntry.unavailableMs]), so a restart goes on from it.
 *
 * A voice entry ([OutboxEntry.voice]) is uploaded first, in its turn ([MediaPurpose.Audio]); the stored
 * reference is written back into the entry (so a retry never uploads twice) and joins its attachments,
 * then the message is sent like any other. An upload with no answer, a 5xx, a 408 or a 429 stops the
 * walk and waits like a transient send failure; any other refusal marks the entry failed with the media service's
 * code. The recording's file is deleted when the entry leaves the outbox (committed or discarded), and when its
 * account signs out ([deleteRecordingsOf]).
 *
 * The outbox is the account's, not a workspace's: a move between workspaces keeps it. An entry carries the
 * workspace it was written in and its upload and its post name that one ([DeferredWrite]), whichever is
 * active by then. Nothing holds an entry back because another workspace is active; as above, only a live
 * thread sends, so what a move interrupted goes out when its conversation is opened again.
 *
 * An entry is its writer's ([OutboxEntry.accountId]). When another account takes over, the entries of the one
 * before are held: they stay in its storage, are sent under no other account, and go out when it is signed in
 * again and the conversation is opened. A send that finds the session changed, or the server refusing it, leaves
 * the entry waiting like a transient failure, never refused. The same holds when a bearer session expires
 * (`SessionManager.keepsUnsent`): the entries go out when the account is back. A message finished on the previous account's screen
 * after the change is not kept: it is neither the new account's nor storable for the old one.
 *
 * A discarded entry is never sent: its running upload is stopped, an upload result that still comes is
 * dropped, and the walk goes on with the next entry. Only a post already on its way cannot be called back.
 */
internal class Outbox(private val deps: ChatDependencies, private val attachmentRetryLimit: Duration) {
    val media: MediaUploader? get() = deps.media

    /** Where the voice recording [handle] lives; with no storage bound an entry has its path ([voiceOf]). */
    fun recordingsOf(handle: AudioHandle): AudioStorage =
        deps.recordings ?: AudioStorage.files(handle.id.take(handle.id.lastIndexOfAny(charArrayOf('/', '\\')).coerceAtLeast(0)).ifEmpty { "." })

    /** What an entry keeps of [audio]: with no storage bound, the path its own storage gives it now. */
    suspend fun voiceOf(audio: RecordedAudio): OutboxVoice {
        val voice = OutboxVoice.of(audio)
        val place = if (deps.recordings == null) audio.storage.located(audio.handle) else null
        return if (place == null) voice else voice.copy(recording = place.id)
    }

    private val mutex = Mutex()
    private val flushing = Mutex()

    /** [entries] is null when nobody can say what is stored; [viewer] is who was signed in when that was read. */
    class Stored(val entries: List<OutboxEntry>?, val viewer: String?)

    /** Up with every change of [announced]: an account without a stored cache is told of its entries by this alone. */
    private val revision = MutableStateFlow(0)

    /** What the outbox of the account the cache is on holds, again on every change. */
    fun stored(viewer: () -> String?): Flow<Stored> {
        val read = deps.cache.observe(ChatSpecs.outbox) { StapelResult.Err(NOTHING_STORED) }.map { it to viewer() }
        return combine(read, revision) { (stored, whose), _ ->
            Stored(
                when (stored) {
                    is Resource.Ready -> stored.data
                    // Nothing is stored; what an account without a stored cache has queued is in memory.
                    is Resource.Failed -> if (stored.error == NOTHING_STORED) load() else null
                    Resource.Loading -> null
                },
                whose,
            )
        }
    }

    /** The recordings of entries this process has seen, and whose each is: a sign-out deletes the entries first. */
    private val spoken = MutableStateFlow<Map<AudioHandle, String>>(emptyMap())

    /** Deletes the recordings of [accountId]'s entries; its entries themselves go with its cache partition. */
    suspend fun deleteRecordingsOf(accountId: String) {
        val gone = spoken.value.filterValues { sameAccount(it, accountId) }.keys
        gone.forEach { recordingsOf(it).delete(it) }
        spoken.update { it - gone }
    }

    /** What the taps of the screens wait to have stored, first come first served. */
    private val stores = Channel<Job>(Channel.UNLIMITED)

    /**
     * Runs [store] on the app's scope after everything given here before it: two sends are kept in the order they were
     * tapped, whichever thread runs them. The answer completes when [store] is over; waiting for it does not bring it forward,
     * as joining the waiting coroutine itself would.
     */
    fun inOrder(store: suspend () -> Unit): Job {
        val over = CompletableDeferred<Unit>()
        val waiting = deps.scope.launch(start = CoroutineStart.LAZY) { store() }
        waiting.invokeOnCompletion { over.complete(Unit) }
        stores.trySend(waiting)
        return over
    }

    /** The running voice uploads by `client_msg_id`. */
    private val uploading = MutableStateFlow<Map<String, Job>>(emptyMap())

    /** What the listeners were last told. */
    private var announced: List<OutboxEntry> = emptyList()
    val listeners = mutableListOf<(List<OutboxEntry>) -> Unit>()

    /** The live threads: who sends a conversation's entries when their wait is over. */
    private val senders = MutableStateFlow<List<OutboxSender>>(emptyList())

    /** When the one timer goes off; null while nothing waits. */
    private val due = MutableStateFlow<Instant?>(null)

    /** How often the device went offline: a pause in which it did is not counted. */
    private val offlineTimes = MutableStateFlow(0)

    /** An answer [ATTACHMENT_UNAVAILABLE] at [at], and the pause planned after it. */
    private class Unavailable(val at: Instant, val pause: Duration, val offlineTimes: Int)

    /** The last answer of each entry when it was [ATTACHMENT_UNAVAILABLE], by `client_msg_id`; touched under [flushing] only. */
    private val unavailable = mutableMapOf<String, Unavailable>()

    fun attach(sender: OutboxSender) {
        senders.update { it + sender }
        reschedule()
    }

    fun detach(sender: OutboxSender) {
        senders.update { it - sender }
        reschedule()
    }

    /** The earliest end of a wait among the first queued entries of the conversations that have a sender. */
    private fun reschedule() {
        val queued = announced.filter { it.failure == null }
        due.value = senders.value.mapNotNull { sender -> queued.firstOrNull { it.conversationId == sender.conversationId }?.retryAt }.minOrNull()
    }

    private fun wake(attempt: Attempt) {
        val queued = announced.filter { it.failure == null }
        senders.value.distinctBy { it.conversationId }.forEach { sender ->
            val head = queued.firstOrNull { it.conversationId == sender.conversationId }
            val at = head?.retryAt ?: return@forEach
            if (attempt !is Attempt.Due || at <= attempt.upTo) sender.send(attempt)
        }
    }

    /**
     * The listeners follow the stored outbox of the account the cache is on: once the session names the
     * account (after a reload of a cookie session, a cold start on a deep link) its stored entries are
     * announced, a switch of account announces the next account's, a sign-out an empty list. The cache is
     * the only source: nothing is fetched.
     */
    init {
        deps.scope.launch { for (store in stores) store.join() }
        deps.scope.launch {
            due.collectLatest { at ->
                if (at == null) return@collectLatest
                delay(at - deps.clock.now())
                // The timer's own instant, not the clock's: the two need not agree to the millisecond.
                wake(Attempt.Due(at))
            }
        }
        deps.connectivity?.let { connectivity ->
            deps.scope.launch {
                connectivity.status.map { it == NetworkStatus.Offline }.distinctUntilChanged().filter { it }.collect { offlineTimes.update { it + 1 } }
            }
            deps.scope.launch {
                connectivity.status.map { it != NetworkStatus.Offline }.distinctUntilChanged().drop(1).filter { it }
                    .collect { wake(Attempt.Now) }
            }
        }
        deps.scope.launch {
            deps.cache.observe(ChatSpecs.outbox) { StapelResult.Err(TransportFailure.Offline("the outbox is local")) }
                .collect { stored ->
                    val now = (stored as? Resource.Ready)?.data ?: emptyList()
                    if (mutex.withLock { remember(now) }) announce(now)
                    findAgain(now)
                }
        }
    }

    /**
     * A stored [OutboxVoice.FILE_MISSING] whose recording is there after all (the directory it was kept under has moved):
     * the person may send it again. It stays failed, so nothing sends it by itself.
     */
    private suspend fun findAgain(entries: List<OutboxEntry>) {
        val found = entries.filter { entry ->
            val voice = entry.voice.takeIf { entry.failure == OutboxVoice.FILE_MISSING }
            voice != null && try {
                recordingsOf(voice.handle).length(voice.handle) >= 0
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false // a storage that fails ends the outbox's collection otherwise
            }
        }.mapTo(mutableSetOf()) { it.clientMsgId }
        if (found.isEmpty()) return
        change { list ->
            list.map { if (it.clientMsgId in found && it.failure == OutboxVoice.FILE_MISSING) it.copy(failure = NO_CODE) else it }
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
        revision.update { it + 1 }
        spoken.update { known ->
            known + entries.mapNotNull { entry -> entry.voice?.let { voice -> entry.accountId?.let { voice.handle to it } } }
        }
        return true
    }

    private fun announce(entries: List<OutboxEntry>) {
        val shown = shown(entries)
        listeners.toList().forEach { it(shown) }
        reschedule()
    }

    /**
     * The messages of this run whose pictures are still uploading, by `client_msg_id`: false while the composer shows
     * them, true once their screen was left. They are stored as [OutboxEntry.UPLOAD_INTERRUPTED], what they are when the
     * app is closed before the upload ends.
     */
    private val uploads = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /** What a thread shows of [entries]: one the composer still holds is no row yet, one it has left waits like any other. */
    fun shown(entries: List<OutboxEntry>): List<OutboxEntry> {
        val now = uploads.value
        return entries.mapNotNull { entry ->
            val left = now[entry.clientMsgId].takeIf { entry.failure == OutboxEntry.UPLOAD_INTERRUPTED }
            when (left) {
                null -> entry
                false -> null
                true -> entry.copy(failure = null)
            }
        }
    }

    /** [clientMsgId]'s pictures are uploading; [left]: its screen is gone. */
    fun uploading(clientMsgId: String, left: Boolean) = uploads.update { it + (clientMsgId to left) }

    /** [clientMsgId]'s upload is over: its entry, if there is one, is shown as it is stored. */
    suspend fun uploadOver(clientMsgId: String) {
        uploads.update { it - clientMsgId }
        announce(entries())
    }

    /** Whose outbox is open, once the session named the account; null for a session that names none. */
    suspend fun owner(): String? = deps.cache.bind(ChatSpecs.outbox).accountId

    private suspend fun change(transform: (List<OutboxEntry>) -> List<OutboxEntry>) {
        changeOf { _, list -> transform(list) }
    }

    /** [transform] gets the account the outbox belongs to and what it holds. False when nothing was written. */
    private suspend fun changeOf(transform: (String?, List<OutboxEntry>) -> List<OutboxEntry>): Boolean {
        // Waits for the account; a change that began under one account is never stored under the next.
        val stored = deps.cache.bind(ChatSpecs.outbox)
        val next = mutex.withLock {
            val updated = transform(stored.accountId, stored.peek()?.data ?: emptyList())
            if (!stored.write(updated)) return false
            remember(updated)
            updated
        }
        announce(next)
        return true
    }

    /** Keeps [entry] and says so; nothing when the outbox open now is not its writer's, or is closed. */
    suspend fun add(entry: OutboxEntry): Boolean {
        var kept = false
        val written = changeOf { owner, list ->
            kept = owner == entry.accountId
            if (kept) list.filterNot { it.clientMsgId == entry.clientMsgId } + entry else list
        }
        return written && kept
    }

    /** An entry stored before it named its writer is the account's whose storage it is in. */
    private suspend fun nameWriters() {
        if (entries().none { it.accountId == null }) return
        changeOf { owner, list -> list.map { if (it.accountId == null) it.copy(accountId = owner) else it } }
    }

    suspend fun remove(clientMsgId: String) {
        var gone: OutboxEntry? = null
        change { list ->
            gone = list.firstOrNull { it.clientMsgId == clientMsgId }
            list.filterNot { it.clientMsgId == clientMsgId }
        }
        uploading.value[clientMsgId]?.cancel()
        gone?.voice?.let { recordingsOf(it.handle).delete(it.handle) }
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
        list.map {
            if (it.clientMsgId != clientMsgId) return@map it
            it.copy(failure = code ?: NO_CODE, failureParams = params, retryAt = null, rateLimited = false)
        }
    }

    /**
     * A refused entry is queued again, with no past attempts; an entry that is not refused, or that can only be refused
     * again ([OutboxEntry.canRetry]), is left as it is. A recording refused as not the sender's is uploaded again: its
     * reference is forgotten.
     */
    suspend fun clearFailure(clientMsgId: String) = change { list ->
        list.map { entry ->
            if (entry.clientMsgId != clientMsgId || entry.failure == null || !entry.canRetry) return@map entry
            val ready = entry.copy(failure = null, failureParams = emptyMap(), attempts = 0, unavailableMs = 0)
            val voice = entry.voice?.takeIf { entry.attachmentRefused } ?: return@map ready
            ready.copy(voice = voice.copy(key = null), attachments = entry.attachments.filterNot { (it as? JsonObject)?.get("key") == JsonPrimitive(voice.key) })
        }
    }

    /** Puts [entry] in the place of the refused one with its id, or adds it when that one has left the outbox. */
    suspend fun rewrite(entry: OutboxEntry) = changeOf { owner, list ->
        when {
            owner != entry.accountId -> list
            list.any { it.clientMsgId == entry.clientMsgId } -> list.map { if (it.clientMsgId == entry.clientMsgId && it.failure != null) entry else it }
            else -> list + entry
        }
    }

    /**
     * The send of [clientMsgId] failed for a reason that may pass: it and every queued entry of its
     * conversation wait. [retryAfter] is the wait the server named, [pause] replaces the usual one, [unavailableMs]
     * is the entry's new [OutboxEntry.unavailableMs].
     */
    suspend fun park(clientMsgId: String, retryAfter: Duration? = null, pause: Duration? = null, unavailableMs: Long? = null) = change { list ->
        val failed = list.firstOrNull { it.clientMsgId == clientMsgId && it.failure == null } ?: return@change list
        val attempts = failed.attempts + 1
        val at = deps.clock.now() + (retryAfter?.coerceAtLeast(1.seconds) ?: pause ?: backoff(clientMsgId, attempts))
        list.map {
            when {
                it.clientMsgId == clientMsgId ->
                    it.copy(attempts = attempts, retryAt = at, rateLimited = retryAfter != null, unavailableMs = unavailableMs ?: it.unavailableMs)
                it.conversationId == failed.conversationId && it.failure == null -> it.copy(retryAt = at, rateLimited = retryAfter != null)
                else -> it
            }
        }
    }

    /**
     * The server could not check an attachment of [entry]; [before] is that same answer to the send before this one,
     * null when that ended otherwise or in an earlier run. The entry waits (true), or its time is up (false).
     */
    private suspend fun parkUnavailable(entry: OutboxEntry, before: Unavailable?): Boolean {
        val now = deps.clock.now()
        val offline = offlineTimes.value
        val waited = if (before == null || before.offlineTimes != offline) Duration.ZERO else (now - before.at).coerceIn(Duration.ZERO, before.pause)
        val total = entry.unavailableMs.milliseconds + waited
        val left = attachmentRetryLimit - total
        if (!left.isPositive()) return false
        // The last pause ends with the limit.
        val pause = minOf(backoff(entry.clientMsgId, entry.attempts + 1), left.coerceAtLeast(1.seconds))
        unavailable[entry.clientMsgId] = Unavailable(now, pause, offline)
        park(entry.clientMsgId, pause = pause, unavailableMs = total.inWholeMilliseconds)
        return true
    }

    /** The queued entries of [conversationId] are being sent: none of them waits any more. */
    private suspend fun resume(conversationId: String) {
        fun OutboxEntry.parked() = this.conversationId == conversationId && waitingToRetry
        if (entries().none { it.parked() }) return
        change { list -> list.map { if (it.parked()) it.copy(retryAt = null, rateLimited = false) else it } }
    }

    /** 5 s doubling to 60 s, up to a tenth shorter; the tenth differs by entry, so clients do not return together. */
    private fun backoff(clientMsgId: String, attempts: Int): Duration {
        val pause = minOf(FIRST_PAUSE * (1 shl minOf(attempts - 1, 4)), LONGEST_PAUSE)
        return pause * (1.0 - (clientMsgId.hashCode() * 31 + attempts).mod(JITTER_STEPS) / 1000.0)
    }

    /** Drops every entry of [conversationId] (the viewer lost access to it); recordings are deleted. */
    suspend fun dropConversation(conversationId: String) {
        var gone: List<OutboxEntry> = emptyList()
        change { list ->
            gone = list.filter { it.conversationId == conversationId }
            list.filterNot { it.conversationId == conversationId }
        }
        gone.forEach { uploading.value[it.clientMsgId]?.cancel() }
        gone.forEach { entry -> entry.voice?.let { recordingsOf(it.handle).delete(it.handle) } }
    }

    /**
     * Sends the waiting entries of [conversationId] in order; [onCommitted] receives each committed row,
     * [onRefused] the code of each refusal (after the entry is marked failed).
     */
    suspend fun flush(
        conversationId: String,
        attempt: Attempt = Attempt.Now,
        onRefused: suspend (String) -> Unit = {},
        onCommitted: suspend (ChatMessage) -> Unit,
    ) {
        flushing.withLock {
            nameWriters()
            val head = entries().firstOrNull { it.conversationId == conversationId && it.failure == null } ?: return
            val at = head.retryAt
            if (at != null) {
                if (attempt is Attempt.Due && at > attempt.upTo) return
                if (attempt == Attempt.Now && head.rateLimited && at > deps.clock.now()) {
                    // The server named this wait: what was added meanwhile waits with the rest.
                    change { list ->
                        list.map {
                            if (it.conversationId != conversationId || it.failure != null) it else it.copy(retryAt = at, rateLimited = true)
                        }
                    }
                    return
                }
            }
            resume(conversationId)
            for (queued in entries().filter { it.conversationId == conversationId && it.failure == null }) {
                // Read again: it may have been discarded or confirmed while an earlier entry was being sent.
                val waiting = entries().firstOrNull { it.clientMsgId == queued.clientMsgId && it.failure == null } ?: continue
                val entry = when (val voice = uploadVoice(waiting)) {
                    is VoiceStep.Wait -> {
                        voice.error?.let { park(waiting.clientMsgId, retryAfter(it)) }
                        return
                    }
                    VoiceStep.Refused, VoiceStep.Gone -> continue
                    is VoiceStep.Ready -> voice.entry
                }
                val request = SendMessageRequest(
                    body = entry.body,
                    attachments = entry.attachments.takeIf { it.isNotEmpty() },
                    replyTo = entry.replyTo,
                    clientMsgId = entry.clientMsgId,
                )
                val before = unavailable.remove(entry.clientMsgId)
                val sent = entry.deliver { deps.api.createConversationsMessages(conversationId, request) }
                val result = when (sent) {
                    is Delivery.Held -> {
                        park(entry.clientMsgId)
                        return
                    }
                    is Delivery.Settled -> sent.result
                }
                when (result) {
                    is StapelResult.Ok -> {
                        onCommitted(result.value.toChatMessage())
                        remove(entry.clientMsgId)
                    }
                    is StapelResult.Err -> {
                        if (!isAppError(result.error) && isTransient(result.error)) {
                            // Discarded while it was being sent: the walk goes on with the next one.
                            if (!holds(entry.clientMsgId)) continue
                            if (result.error.code.value != ATTACHMENT_UNAVAILABLE) {
                                park(entry.clientMsgId, retryAfter(result.error))
                                return
                            }
                            if (parkUnavailable(entry, before)) return
                        }
                        markFailed(entry.clientMsgId, result.error.code.value, result.error.params.asMap())
                        onRefused(result.error.code.value)
                    }
                }
            }
        }
    }

    private companion object {
        val FIRST_PAUSE = 5.seconds
        val LONGEST_PAUSE = 60.seconds

        /** [OutboxEntry.failure] of an entry that is not sent and has no code to tell why. */
        const val NO_CODE = "unknown"

        /** The server could not ask the media service whose an attachment is. */
        const val ATTACHMENT_UNAVAILABLE = "error.503.chat_attachment_unavailable"

        /** Thousandths of a pause the jitter may take off. */
        const val JITTER_STEPS = 101
    }
}

/** A live thread of [conversationId]: [send] walks its entries. */
internal class OutboxSender(val conversationId: String, val send: (Attempt) -> Unit)

/** What started a walk of the outbox. */
internal sealed interface Attempt {
    /** Something that may have cured the failure: a new message, the network, the thread socket. */
    data object Now : Attempt

    /** The person asked. */
    data object Forced : Attempt

    /** The waits ending at [upTo] or before are over. */
    data class Due(val upTo: Instant) : Attempt
}

private fun retryAfter(error: StapelError): Duration? = (error.transportFailureOrNull() as? TransportFailure.RateLimited)?.retryAfter

private sealed interface VoiceStep {
    /** The upload is to be tried again; [error] says why, null when it was only stopped. */
    class Wait(val error: StapelError? = null) : VoiceStep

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
    val open = recordingsOf(voice.handle).opener(voice.handle)
    if (open == null) {
        markFailed(entry.clientMsgId, OutboxVoice.FILE_MISSING)
        return VoiceStep.Refused
    }
    val file = FilePart(voice.fileName, voice.contentType, voice.sizeBytes, open)
    val stored = when (val sent = whileHeld(entry.clientMsgId) { entry.deliver { media.upload(MediaPurpose.Audio, file, null) } }) {
        null -> return if (holds(entry.clientMsgId)) VoiceStep.Wait() else VoiceStep.Gone
        is Delivery.Held -> return VoiceStep.Wait(sent.error)
        is Delivery.Settled -> sent.result
    }
    return when (stored) {
        is StapelResult.Ok -> {
            val key = stored.value.ref
            val ready = entry.copy(voice = voice.copy(key = key), attachments = entry.attachments + voiceAttachment(key, voice.durationMs))
            if (replaceEntry(ready)) VoiceStep.Ready(ready) else VoiceStep.Gone
        }
        is StapelResult.Err -> {
            if (!isAppError(stored.error) && uploadIsTransient(stored.error)) return VoiceStep.Wait(stored.error)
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

/**
 * Nothing about waiting changes these: a bug on this side or a call on a transport without a session for one, and
 * a file this device cannot read.
 */
private fun isAppError(error: StapelError): Boolean =
    error is MediaSourceUnreadable || error.transportFailureOrNull() is TransportFailure.Unexpected

/** No answer, a server fault, a timeout or a rate limit: the upload is tried again. */
private fun uploadIsTransient(error: StapelError): Boolean {
    val status = error.status ?: return true
    return status >= 500 || status == 429 || status == 408
}

/** No answer, a timeout, a server fault or a rate limit: the send is retried later, never reported as refused. */
internal fun isTransient(error: ChatApiError): Boolean {
    if (error is TransportCarrier && error.failure is TransportFailure.NoResponse) return true
    val status = error.status
    return status == null || status >= 500 || status == 429 || status == 408
}

/** What the outbox "fetches" when the cache holds none. */
private val NOTHING_STORED = TransportFailure.Offline("the outbox is local")
