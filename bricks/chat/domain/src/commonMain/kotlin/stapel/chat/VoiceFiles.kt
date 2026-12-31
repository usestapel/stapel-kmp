package stapel.chat

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import stapel.audio.ActiveRecording
import stapel.audio.AudioFailure
import stapel.audio.AudioHandle
import stapel.audio.AudioRecorder
import stapel.audio.AudioStorage
import stapel.audio.RecordedAudio
import stapel.audio.RecordingOutcome
import stapel.audio.RecordingState
import stapel.audio.StartOutcome
import stapel.cache.ManagedStapelCache
import stapel.chat.internal.ChatSpecs
import stapel.result.InternalStapelApi
import stapel.runtime.AppLifecycle
import stapel.runtime.AppPhase
import stapel.runtime.IdGenerator
import stapel.runtime.Sha256
import stapel.runtime.StapelLogger
import stapel.runtime.warn
import stapel.session.Erasure
import stapel.session.SessionEnd
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.wire.sameAccount
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * What lies beside a recording as `<file>.state`. Read by later versions: a new field has a default, a stored name never
 * changes. A file whose state is missing or cannot be read may be one the outbox still has to send.
 */
@Serializable
internal data class VoiceState(
    val state: Kind,
    /** The run of the app that writes this; with [beat] it tells whether somebody still holds the file. */
    val process: String,
    /** Milliseconds since the epoch, renewed every [VoiceFiles.BEAT] while the recording is held. */
    val beat: Long,
    val format: String? = null,
    val durationMs: Long = 0,
    val sizeBytes: Long = 0,
    val levels: List<Float> = emptyList(),
    val levelIntervalMs: Long = 0,
    val failedProbes: Int = 0,
) {
    @Serializable
    enum class Kind {
        /** Being recorded. */
        @SerialName("live") Live,

        /** Finished, not sent. */
        @SerialName("draft") Draft,

        /** Sent by the person: the outbox has it, or is about to. */
        @SerialName("outbox") Outbox,
    }
}

/**
 * The chat's recordings by place: `voice/<owner>/<conversation>/voice-<uuid>.<ext>`, owner and conversation being hashes. The
 * place says whose a file is, so nothing that is cut off separates the two.
 *
 * - The state ([VoiceState]) is written before the microphone opens; without it there is no recording.
 * - A sign-out or a lost conversation first writes `erase` into the folder, then empties it, the mark last. What is left of
 *   that is finished after 5 s, when the app comes to the foreground, before the owner records again and at the next start.
 * - Another account taking over leaves `held`: the outbox files stay, as their messages do; the rest goes. A session that
 *   expired and keeps what was not sent leaves `held-drafts`: finished recordings stay too.
 * - The first state that says who is signed in, or that nobody is, clears what a killed app left. A file with a running
 *   beat is another window's and stays, as does one the outbox may still send.
 *
 * Nothing is deleted while the session is `Initializing`, `Undetermined` or [Erasure.Unknown], unfinished erasures included.
 */
internal class VoiceFiles(
    private val base: AudioStorage,
    private val cache: ManagedStapelCache,
    private val session: SessionManager,
    private val scope: CoroutineScope,
    private val clock: Clock,
    ids: IdGenerator,
    private val io: CoroutineContext,
    private val logger: StapelLogger,
    lifecycle: AppLifecycle?,
) {
    private val voices = base.folder("voice")
    private val process = ids.uuid()
    private val lock = Mutex()

    /** What this run holds: recordings, drafts and what is on its way to the outbox. Under [lock], as the rest. */
    private val places = mutableSetOf<VoicePlace>()

    /** Folders to be emptied: owner, and conversation or null. True when its mark is stored, so that a missing one says it is done. */
    private val owed = mutableMapOf<Pair<String, String?>, Boolean>()

    /** The mark an owner's folder still has to get: without it the next start takes its messages for signed out of. */
    private val unmarked = mutableMapOf<String, String>()

    /** Sessions up to this generation are over: they record nothing any more. */
    @Volatile
    private var over = 0L
    private var settled = false

    /** The bound storage; deleting a recording deletes its state with it. */
    val storage: AudioStorage = object : AudioStorage by base {
        override suspend fun delete(handle: AudioHandle): Boolean = remove(handle)
    }

    init {
        scope.launch { session.state.collectLatest { follow(it) } }
        if (lifecycle != null) scope.launch { lifecycle.phase.filter { it == AppPhase.Foreground }.collect { finishOwed() } }
    }

    private suspend fun <T> files(work: suspend () -> T): T = withContext(io) { lock.withLock { work() } }

    /** Where the next recording of [account] in [conversationId] goes; null when its session is over or an erasure is unfinished. */
    suspend fun open(account: String, conversationId: String): VoicePlace? = files {
        val owner = ownerOf(account)
        val conversation = conversationOf(account, conversationId)
        // [account] was read before the wait for the lock: another one may be signed in by now.
        val state = session.state.value
        val current = sameAccount(state.accountId(), account) && state.generation().let { it != null && it > over }
        if (!current || !finish(owner, null) || !finish(owner, conversation)) return@files null
        VoicePlace(this, owner, conversation, voices.folder(owner).folder(conversation)).also { places += it }
    }

    /** [account] signed out: everything it recorded goes. The job goes on when the caller stops waiting. */
    fun erase(account: String): Job {
        over = maxOf(over, session.state.value.generation() ?: 0)
        return scope.launch { empty(ownerOf(account), null) }
    }

    /** [account] gave up what was kept for it; it is not signed in. */
    fun discard(account: String): Job = scope.launch { empty(ownerOf(account), null) }

    /** [account] may no longer see [conversationId]. */
    fun revoke(account: String, conversationId: String): Job =
        scope.launch { empty(ownerOf(account), conversationOf(account, conversationId)) }

    /** The session of [account] ended and its unsent messages stay; with [drafts] its finished recordings do too. */
    fun hold(account: String, drafts: Boolean): Job {
        over = maxOf(over, session.state.value.generation() ?: 0)
        return scope.launch {
            val owner = ownerOf(account)
            val gone = files {
                if (stored(owner)) keep(owner, if (drafts) HELD_DRAFTS else HELD)
                close { it.owner == owner && (it.kind == VoiceState.Kind.Live || !drafts && it.kind == VoiceState.Kind.Draft) }
            }
            stop(gone)
            files {
                gone.forEach { place -> place.handle?.let { delete(it) } }
                markKept()
            }
        }
    }

    private suspend fun empty(owner: String, conversation: String?) {
        val mine = files {
            owed[owner to conversation] = stored(owner) && mark(folder(owner, conversation), ERASE)
            if (conversation == null) unmarked -= owner
            close { it.owner == owner && (conversation == null || it.conversation == conversation) }
        }
        stop(mine)
        if (files { finish(owner, conversation) }) return
        logger.warn(TAG) { "recordings could not be deleted yet" }
        scope.launch {
            delay(RETRY)
            finishOwed()
        }
    }

    /** Takes the places that [match] out of use; what they still bring is deleted. Under [lock]. */
    private fun close(match: (VoicePlace) -> Boolean): List<VoicePlace> =
        places.filter(match).onEach {
            it.closed = true
            it.beating?.cancel()
            places -= it
        }

    /** The microphone goes off before the files go: an open file cannot be deleted everywhere. */
    private suspend fun stop(closed: List<VoicePlace>) {
        val stopping = closed.mapNotNull { it.recording }.map { recording -> scope.launch { recording.cancel() } }
        withTimeoutOrNull(STOP_WAIT) { stopping.joinAll() }
    }

    private fun folder(owner: String, conversation: String?): AudioStorage =
        voices.folder(owner).let { if (conversation == null) it else it.folder(conversation) }

    /** Empties the folder if it is to be; true when nothing is owed there. Under [lock]. */
    private suspend fun finish(owner: String, conversation: String?): Boolean {
        val part = folder(owner, conversation)
        val key = owner to conversation
        val items = part.items()
        if (items == null && lists()) return false
        val marked = items?.any { it.name == ERASE } == true
        // Its mark is gone: another window finished it, and what lies there now was recorded since.
        if (!marked && owed[key] == true && items != null) owed -= key
        if (!marked && key !in owed) return true
        if (key !in owed) owed[key] = true
        return clear(part).also { if (it) owed -= key }
    }

    /** Whether the bound storage can say what it holds; then a part that cannot has failed. */
    private suspend fun lists(): Boolean = base.items() != null && base.folders() != null

    /** Deletes all of [part], the mark last; false when something is left. A storage that cannot list is only told to clear. */
    private suspend fun clear(part: AudioStorage): Boolean {
        val items = part.items()
        val folders = part.folders()
        if (items == null || folders == null) {
            if (lists()) return false
            part.clear()
            return true
        }
        var done = true
        for (name in folders) if (!clear(part.folder(name))) done = false
        val (marks, rest) = items.partition { it.name == ERASE }
        for (item in rest) if (!base.delete(item)) done = false
        if (done) for (mark in marks) if (!base.delete(mark)) done = false
        return done
    }

    private suspend fun finishOwed() {
        if (!session.state.value.known()) return
        val left = files {
            markKept()
            val stored = voices.folders().orEmpty().flatMap { owner ->
                listOf(owner to null) + voices.folder(owner).folders().orEmpty().map { owner to it }
            }
            (owed.keys + stored).toList().count { (owner, conversation) -> !finish(owner, conversation) }
        }
        if (left > 0) logger.warn(TAG) { "recordings could not be deleted yet" }
    }

    /** Whether [owner] has a folder: a mark alone makes none. */
    private suspend fun stored(owner: String): Boolean = voices.folders()?.contains(owner) != false

    private suspend fun mark(part: AudioStorage, name: String): Boolean =
        part.write(part.create(name), byteArrayOf(1)).also { if (!it) logger.warn(TAG) { "a mark beside the recordings was not written" } }

    /** Marks the folder of [owner] with [name], now or as soon as it can be written. Under [lock]. */
    private suspend fun keep(owner: String, name: String) {
        if (mark(voices.folder(owner), name)) unmarked -= owner else unmarked[owner] = name
    }

    private suspend fun markKept() {
        for ((owner, name) in unmarked.toList()) keep(owner, name)
    }

    // ---------------------------------------------------------------- what a killed app left

    private suspend fun follow(state: SessionState) {
        if (!state.known()) return
        val account = state.accountId()
        if (account == null && state !is SessionState.Unauthenticated) return
        if (state.generation().let { it != null && it <= over }) return
        val first = !settled
        settled = true
        finishOwed()
        when {
            account != null -> sweepFor(account)
            !first || state !is SessionState.Unauthenticated -> Unit
            // The start itself ended the session and nobody chose it: the cache keeps the messages too.
            state.cause == SessionEnd.StorageLost || state.cause == SessionEnd.Expired && session.keepsUnsent(SessionEnd.Expired) ->
                files { owners().filter { !held(it) }.forEach { keep(it, HELD_DRAFTS) } }
            else -> sweepSignedOut()
        }
    }

    private suspend fun owners(): List<String> = voices.folders().orEmpty()

    private suspend fun held(owner: String): Boolean = voices.folder(owner).items().orEmpty().any { it.name == HELD || it.name == HELD_DRAFTS }

    /** [account] is signed in: what nobody holds goes, of the others all but what their outboxes have. */
    private suspend fun sweepFor(account: String) {
        val own = ownerOf(account)
        files {
            unmarked -= own
            for (owner in owners()) {
                val part = voices.folder(owner)
                if (owner == own) {
                    part.items().orEmpty().filter { it.name == HELD || it.name == HELD_DRAFTS }.forEach { base.delete(it) }
                } else if (!held(owner)) {
                    keep(owner, HELD)
                }
            }
        }
        deleteSilent { true }
    }

    /**
     * Nobody is signed in at a start: a sign-out may have been cut off, so all of an owner goes whose messages are not held,
     * unless another window still has a recording of it.
     */
    private suspend fun sweepSignedOut() {
        val (idle, busy) = files { owners().filter { !held(it) }.map { it to unsent(it) } }.partition { it.second.isEmpty() }
        for ((owner, _) in idle) empty(owner, null)
        // At once: the next person may sign in before the wait below is over, and their start keeps such files.
        files { for ((owner, _) in busy) deleteAllBut(owner, unsent(owner)) }
        val earlier = files { earlier() }
        if (busy.isEmpty() && earlier.isEmpty() && files { owners() }.isEmpty()) return
        deleteSilent(wait = earlier.isNotEmpty()) { owner -> voices.folder(owner).items().orEmpty().none { it.name == HELD_DRAFTS } }
        for ((owner, _) in busy) if (files { unsent(owner) }.isEmpty()) empty(owner, null)
        // Folders of the storage's own by account: an outbox that is held may name their files.
        if (earlier.isNotEmpty() && cache.holdsOthers() == false) {
            files {
                if (session.state.value !is SessionState.Unauthenticated) return@files
                earlier().forEach { (name, before) -> if (earlier[name] == before) base.folder(name).clear() }
            }
        }
    }

    /** Deletes the recordings of [owner] except [kept] and what this run holds. Under [lock]. */
    private suspend fun deleteAllBut(owner: String, kept: List<Found>) {
        val stay = kept.map { it.file.id.removeSuffix(STATE) }.toSet() + places.mapNotNull { it.handle?.id }
        val part = voices.folder(owner)
        for (conversation in part.folders().orEmpty()) {
            for (item in part.folder(conversation).items().orEmpty()) if (item.name != ERASE && item.id.removeSuffix(STATE) !in stay) base.delete(item)
        }
    }

    /** The folders by account the storage made itself, each with its files and their lengths. Under [lock]. */
    private suspend fun earlier(): Map<String, Map<String, Long>> = base.folders().orEmpty().filter { it.startsWith("account-") }
        .associateWith { name -> base.folder(name).items().orEmpty().associate { it.id to base.length(it) } }

    /** A state read from the disk; [sound] is null when there is none beside it. */
    private data class Found(val owner: String, val sound: AudioHandle?, val file: AudioHandle, val state: VoiceState)

    /** The recordings and drafts of [owner] that this run does not hold; a state that cannot be read is none of them. */
    private suspend fun unsent(owner: String): List<Found> {
        val mine = places.mapNotNull { it.handle?.id }.toSet()
        val part = voices.folder(owner)
        return part.folders().orEmpty().flatMap { conversation ->
            val items = part.folder(conversation).items().orEmpty()
            items.filter { it.name.endsWith(STATE) }.mapNotNull { file ->
                val id = file.id.removeSuffix(STATE)
                val state = if (id in mine) null else read(file)
                if (state == null || state.state == VoiceState.Kind.Outbox) null else Found(owner, items.firstOrNull { it.id == id }, file, state)
            }
        }
    }

    /** Deletes the recordings and drafts of the owners that [match] whose state did not change for [QUIET]; with [wait] it takes that long in any case. */
    private suspend fun deleteSilent(wait: Boolean = false, match: suspend (String) -> Boolean) {
        val before = files { owners().filter { match(it) }.flatMap { unsent(it) } }.associateBy { it.file.id }
        if (before.isEmpty() && !wait) return
        quiet()
        val named = cache.peek(ChatSpecs.outbox)?.data.orEmpty().mapNotNullTo(mutableSetOf()) { it.voice?.recording }
        files {
            for (now in owners().flatMap { unsent(it) }) {
                if (before[now.file.id] != now || now.file.id.removeSuffix(STATE) in named) continue
                // A browser writes the sound at the end, and may slow a hidden page down.
                if (now.sound == null && clock.now().toEpochMilliseconds() - now.state.beat < SOUNDLESS.inWholeMilliseconds) continue
                delete(AudioHandle(now.file.id.removeSuffix(STATE)))
            }
        }
    }

    /**
     * Waits [QUIET] of the time the device is awake. Asleep nobody renews a beat, and on waking this wait may end before the
     * other windows' timers have run.
     */
    private suspend fun quiet() {
        var slept = true
        while (slept) {
            val from = clock.now()
            delay(QUIET)
            slept = clock.now() - from > QUIET + LATE
        }
    }

    // ---------------------------------------------------------------- one recording

    suspend fun read(file: AudioHandle): VoiceState? = try {
        base.opener(file)?.invoke()?.buffered()?.use { json.decodeFromString<VoiceState>(it.readByteArray().decodeToString()) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun write(place: VoicePlace, handle: AudioHandle, change: VoiceState.() -> VoiceState): Boolean {
        val next = (place.state ?: VoiceState(VoiceState.Kind.Live, process, 0)).change().copy(beat = clock.now().toEpochMilliseconds())
        return base.write(stateOf(handle), json.encodeToString(next).encodeToByteArray()).also { if (it) place.state = next }
    }

    /** The sound first: what is left without it is known to be nothing. Under [lock]. */
    private suspend fun delete(handle: AudioHandle): Boolean =
        base.delete(handle) && (!handle.id.contains("voice/") || base.delete(stateOf(handle)))

    suspend fun remove(handle: AudioHandle): Boolean = files {
        places.filter { it.handle == handle }.forEach { release(it) }
        delete(handle)
    }

    private fun release(place: VoicePlace) {
        place.beating?.cancel()
        places -= place
    }

    /** [place] holds nothing any more. */
    suspend fun leave(place: VoicePlace) = withContext(NonCancellable) { files { release(place) } }

    /** Nobody got the recording of [place]: what there is of it goes. */
    suspend fun drop(place: VoicePlace) = withContext(NonCancellable) {
        files {
            release(place)
            place.handle?.let { delete(it) }
        }
        Unit
    }

    /** The state of [handle] is stored before anything is recorded into it. */
    suspend fun begin(place: VoicePlace, handle: AudioHandle) = files {
        if (place.closed || !write(place, handle) { this }) return@files
        place.handle = handle
        place.beating = scope.launch {
            do delay(BEAT) while (beat(place, handle))
        }
    }

    /** False when the recording is over: the state is gone when another window erased it, and the sound follows. */
    private suspend fun beat(place: VoicePlace, handle: AudioHandle): Boolean {
        val going = files {
            if (place.closed || place !in places) return@files false
            if (!gone(place, handle)) {
                write(place, handle) { this }
                return@files true
            }
            // Not from this coroutine: closing the place ends it.
            scope.launch {
                stop(files { close { it === place } })
                files { delete(handle) }
            }
            false
        }
        return going
    }

    /** Whether the state of [handle] was deleted. A storage that only fails to answer has deleted nothing. */
    private suspend fun gone(place: VoicePlace, handle: AudioHandle): Boolean =
        base.length(stateOf(handle)) < 0 && folder(place.owner, place.conversation).items()?.none { it.id == handle.id + STATE } == true

    /** The microphone is on for [place]; false when its session ended meanwhile. */
    suspend fun started(place: VoicePlace, recording: ActiveRecording): Boolean = files {
        if (!place.closed) place.recording = recording
        !place.closed
    }

    /** How the recording of [place] ended; asked by whoever stops it and by the recording's own end, in any order. */
    suspend fun ended(place: VoicePlace, outcome: RecordingOutcome): RecordingOutcome {
        val audio = (outcome as? RecordingOutcome.Recorded)?.audio ?: return outcome.also { leave(place) }
        val kept = files {
            when {
                place.closed -> false
                place.handle != audio.handle -> true.also { release(place) }
                else -> {
                    if (place.kind == VoiceState.Kind.Live) {
                        write(place, audio.handle) {
                            copy(
                                state = VoiceState.Kind.Draft,
                                format = audio.format.name,
                                durationMs = audio.duration.inWholeMilliseconds,
                                sizeBytes = audio.sizeBytes,
                                levels = audio.levels,
                                levelIntervalMs = audio.levelInterval.inWholeMilliseconds,
                            )
                        }
                    }
                    true
                }
            }
        }
        if (kept) return outcome
        audio.delete()
        return RecordingOutcome.Discarded
    }

    /** The outbox takes [audio] next. Without a stored state the file counts as one it may still send. */
    suspend fun sending(place: VoicePlace, audio: RecordedAudio) = files {
        val handle = place.handle
        if (place.closed || handle != audio.handle || gone(place, handle)) return@files
        if (!write(place, handle) { copy(state = VoiceState.Kind.Outbox) }) {
            release(place)
            base.delete(stateOf(handle))
        }
    }

    private fun stateOf(handle: AudioHandle) = AudioHandle(handle.id + STATE)

    companion object {
        const val STATE = ".state"
        const val ERASE = "erase"
        const val HELD = "held"
        const val HELD_DRAFTS = "held-drafts"
        val BEAT = 5.seconds

        /** Browsers run the timers of a hidden page once a minute. */
        val QUIET = 3.minutes

        /** How much later than asked a timer of a hidden page may run. */
        val LATE = 1.minutes
        val SOUNDLESS = 24.hours
        val RETRY = 5.seconds
        private val STOP_WAIT = 2000.milliseconds
        private const val TAG = "stapel.chat"
        private val json = Json { ignoreUnknownKeys = true }

        /** Letter case does not tell two accounts apart. */
        fun ownerOf(account: String): String = hash("o|${account.lowercase()}")

        fun conversationOf(account: String, conversationId: String): String = hash("c|${account.lowercase()}|$conversationId")

        @OptIn(InternalStapelApi::class)
        private fun hash(text: String): String = Sha256().apply { update(text.encodeToByteArray()) }.hexDigest().take(32)
    }
}

/** The storage one recording is made into: it takes nothing before the recording's state is stored. */
internal class VoicePlace(
    private val files: VoiceFiles,
    val owner: String,
    val conversation: String,
    private val inner: AudioStorage,
) : AudioStorage by inner {
    /** The recording once its state is stored. Written by [VoiceFiles] under its lock, as what follows. */
    var handle: AudioHandle? = null
    var state: VoiceState? = null
    var recording: ActiveRecording? = null
    var beating: Job? = null
    var closed: Boolean = false
    val kind: VoiceState.Kind get() = state?.state ?: VoiceState.Kind.Live

    override suspend fun create(name: String): AudioHandle = inner.create(name).also { files.begin(this, it) }

    /** Null, so that the recorder fails, for a recording whose state is not stored. */
    override suspend fun located(handle: AudioHandle): AudioHandle? = if (handle == this.handle) inner.located(handle) else null

    override suspend fun delete(handle: AudioHandle): Boolean = files.remove(handle)

    suspend fun sending(audio: RecordedAudio) = files.sending(this, audio)

    /** The outbox has the recording. */
    suspend fun stored() = files.leave(this)
}

/** [base], recording into the place of its account and conversation ([VoiceFiles]). */
internal class ConversationRecorder(
    private val base: AudioRecorder,
    private val files: VoiceFiles,
    private val scope: CoroutineScope,
    private val viewer: () -> String?,
    private val conversationId: String,
) : AudioRecorder by base {
    override suspend fun start(): StartOutcome {
        // A session that names no account has no place of its own.
        val account = viewer() ?: return base.start()
        val place = files.open(account, conversationId) ?: return refused()
        var recording: ActiveRecording? = null
        var given = false
        try {
            val started = base.startIn(place)
            if (started !is StartOutcome.Started) return started
            recording = started.recording
            if (!files.started(place, started.recording)) return refused()
            given = true
            scope.launch {
                val end = started.recording.state.first { it is RecordingState.Ended } as RecordingState.Ended
                files.ended(place, end.outcome)
            }
            return StartOutcome.Started(Placed(started.recording, place))
        } finally {
            // Refused, failed, or the caller is gone: the microphone does not stay on for nobody.
            if (!given) {
                withContext(NonCancellable) { recording?.cancel() }
                files.drop(place)
            }
        }
    }

    private fun refused() = StartOutcome.Failed(AudioFailure.Io("no place for the recording"))

    private inner class Placed(private val recording: ActiveRecording, private val place: VoicePlace) : ActiveRecording by recording {
        override suspend fun stop(): RecordingOutcome = files.ended(place, recording.stop())
    }
}

private fun SessionState.generation(): Long? = when (this) {
    is SessionState.Authenticated -> generation
    is SessionState.Anonymous -> generation
    else -> null
}

private fun SessionState.accountId(): String? = when (this) {
    is SessionState.Authenticated -> accountId
    is SessionState.Anonymous -> accountId
    else -> null
}

/** Whether it says who is signed in, or that nobody is. */
private fun SessionState.known(): Boolean = when (this) {
    SessionState.Initializing, SessionState.Undetermined -> false
    is SessionState.Unauthenticated -> erasure != Erasure.Unknown
    is SessionState.Authenticated, is SessionState.Anonymous -> true
}
