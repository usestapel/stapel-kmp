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
import kotlin.math.absoluteValue
import kotlin.time.Clock
import kotlin.time.Duration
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
 *   that is finished after 5 s and at growing intervals, when the app comes to the foreground, before the owner records again
 *   and at the next start.
 * - Another account taking over leaves `held`: the outbox files stay, as their messages do; the rest goes. A session that
 *   expired and keeps what was not sent leaves `held-drafts`: finished recordings stay too.
 * - The first state that says who is signed in, or that nobody is, clears what a killed app left. A file with a running
 *   beat is another window's and stays, as does one the outbox may still send.
 * - What the storage or the cache does not answer is not known: nothing is deleted on it, and the question is asked again.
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

    /** Recordings of this run that could not be deleted yet. */
    private val loose = mutableSetOf<AudioHandle>()

    /** Whether the storage has ever listed: one that has and does not answer has failed, another may be unable to list. */
    private var listed = false

    /** Sessions up to this generation are over: they record nothing any more. */
    @Volatile
    private var over = 0L

    /** What the first known state asks for, until all of it is done. Only [follow] uses it. */
    private enum class Start { Unknown, SignedOut, Expired, Done }

    private var start = Start.Unknown
    private var retrying: Job? = null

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

    /** Another window signed [account] out and erases: only what this one holds goes, for the account may be back there. */
    fun letGo(account: String): Job {
        over = maxOf(over, session.state.value.generation() ?: 0)
        return scope.launch {
            val owner = ownerOf(account)
            val gone = files { close { it.owner == owner } }
            stop(gone)
            files { deleteAll(gone) }
        }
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
                deleteAll(gone)
                markKept()
                if (unmarked.isNotEmpty()) again()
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
        again()
    }

    /** Tries what is owed again, soon at first, until nothing is. */
    private fun again() {
        retrying?.cancel()
        retrying = scope.launch {
            var wait = RETRY
            do {
                delay(wait)
                wait = minOf(wait * 2, QUIET)
            } while (!finishOwed())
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
        if (items == null) {
            if (lists()) return false
            if (key !in owed) return true
            // Told to clear, it may have failed as silently: then the mark is still there.
            part.clear()
            return (base.length(part.create(ERASE)) < 0).also { if (it) owed -= key }
        }
        val marked = items.any { it.name == ERASE }
        // Its mark is gone: another window finished it, and what lies there now was recorded since.
        if (!marked && owed[key] == true) owed -= key
        if (!marked && key !in owed) return true
        if (key !in owed) owed[key] = true
        return clear(part).also { if (it) owed -= key }
    }

    /** Whether the bound storage can say what it holds, now or ever before; then a part that cannot has failed. */
    private suspend fun lists(): Boolean {
        if (!listed) listed = base.items() != null && base.folders() != null
        return listed
    }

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

    /** False when something is still owed, or cannot be known. */
    private suspend fun finishOwed(): Boolean {
        if (!session.state.value.known()) return true
        val done = files {
            markKept()
            for (handle in loose.toList()) if (delete(handle)) loose -= handle
            var known = true
            val stored = mutableSetOf<Pair<String, String?>>()
            val owners = owners()
            if (owners == null && lists()) known = false
            for (owner in owners.orEmpty()) {
                stored += owner to null
                val conversations = voices.folder(owner).folders()
                if (conversations == null) known = false
                conversations.orEmpty().mapTo(stored) { owner to it }
            }
            val left = (owed.keys + stored).count { (owner, conversation) -> !finish(owner, conversation) }
            known && left == 0 && unmarked.isEmpty() && loose.isEmpty()
        }
        if (!done) logger.warn(TAG) { "recordings could not be deleted yet" }
        return done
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
        if (start == Start.Unknown) {
            start = when {
                state !is SessionState.Unauthenticated -> Start.Done
                // The start itself ended the session and nobody chose it: the cache keeps the messages too.
                state.cause == SessionEnd.StorageLost || state.cause == SessionEnd.Expired && session.keepsUnsent(SessionEnd.Expired) -> Start.Expired
                else -> Start.SignedOut
            }
        }
        if (!finishOwed()) again()
        var wait = RETRY
        while (!sweep(state, account)) {
            delay(wait)
            wait = minOf(wait * 2, QUIET)
            finishOwed()
        }
    }

    /** False when something could not be judged or deleted: it is to be done again. */
    private suspend fun sweep(state: SessionState, account: String?): Boolean = when {
        account != null -> sweepFor(state, account)
        start == Start.Expired -> keepExpired()
        start == Start.SignedOut -> sweepSignedOut(state)
        else -> true
    }

    private suspend fun keepExpired(): Boolean {
        val done = files {
            var done = true
            for (owner in owners() ?: return@files false) {
                when (held(owner)) {
                    null -> done = false
                    false -> keep(owner, HELD_DRAFTS)
                    true -> Unit
                }
            }
            done && unmarked.isEmpty()
        }
        if (done) start = Start.Done
        return done
    }

    /** The owners that have a folder; an app's own folders beside them are none. Null when the storage does not say. */
    private suspend fun owners(): List<String>? = voices.folders()?.filter { OWNER.matches(it) }

    /** Null when the storage does not say. */
    private suspend fun held(owner: String): Boolean? = voices.folder(owner).items()?.any { it.name == HELD || it.name == HELD_DRAFTS }

    /** [account] is signed in: what nobody holds goes, of the others all but what their outboxes have. */
    private suspend fun sweepFor(state: SessionState, account: String): Boolean {
        val own = ownerOf(account)
        val left = files {
            if (session.state.value != state) return@files emptyList()
            unmarked -= own
            close { it.owner != own && it.kind != VoiceState.Kind.Outbox }
        }
        stop(left)
        var done = files {
            deleteAll(left)
            val marks = voices.folder(own).items()?.filter { it.name == HELD || it.name == HELD_DRAFTS }
            marks != null && marks.count { !base.delete(it) } == 0
        }
        if (start == Start.Expired) start = Start.Done
        // Before they are marked as held: nobody was signed in, and the storage could not say yet what was there.
        if (start == Start.SignedOut && !clearSignedOut(state, except = own)) return false
        start = Start.Done
        files {
            val owners = owners()
            if (owners == null) done = false
            for (owner in owners.orEmpty()) {
                if (owner == own) continue
                when (held(owner)) {
                    null -> done = false
                    false -> keep(owner, HELD)
                    true -> Unit
                }
            }
            if (unmarked.isNotEmpty()) done = false
        }
        return deleteSilent { true } && done
    }

    /**
     * Nobody is signed in at a start: a sign-out may have been cut off, so all of an owner goes whose messages are not held,
     * unless another window still has a recording of it.
     */
    private suspend fun sweepSignedOut(state: SessionState): Boolean {
        // At once: the next person may sign in before the wait below is over, and their start keeps such files.
        val cleared = clearSignedOut(state)
        val silent = deleteSilent { owner -> voices.folder(owner).items()?.none { it.name == HELD_DRAFTS } }
        if (!cleared || !silent || !clearSignedOut(state, idleOnly = true)) return false
        start = Start.Done
        return true
    }

    /**
     * Deletes what is sent, or cannot be read, of the owners that are not marked, and all of an owner without unsent recordings;
     * [idleOnly], the latter alone. False when that could not be judged for all but [except].
     */
    private suspend fun clearSignedOut(state: SessionState, except: String? = null, idleOnly: Boolean = false): Boolean {
        // The app may have been closed after messages were set aside and before their recordings were marked.
        val waiting = cache.holdsOthers()
        return files {
            if (session.state.value != state) return@files false
            var done = waiting != null
            for (owner in owners() ?: return@files false) {
                if (owner == except) continue
                val held = held(owner)
                val unsent = unsent(owner)
                when {
                    held == null || unsent == null -> done = false
                    held || waiting != false -> Unit
                    unsent.isEmpty() -> {
                        owed[owner to null] = mark(voices.folder(owner), ERASE)
                        if (!finish(owner, null)) again()
                    }
                    !idleOnly -> if (!deleteAllBut(owner, unsent)) done = false
                }
            }
            done
        }
    }

    /** Deletes the recordings of [owner] except [kept] and what this run holds. Under [lock]. */
    private suspend fun deleteAllBut(owner: String, kept: List<Found>): Boolean {
        val stay = kept.map { it.file.id.removeSuffix(STATE) }.toSet() + places.mapNotNull { it.handle?.id }
        val part = voices.folder(owner)
        var done = true
        for (conversation in part.folders() ?: return false) {
            val items = part.folder(conversation).items()
            if (items == null) done = false
            for (item in items.orEmpty()) if (item.name != ERASE && item.id.removeSuffix(STATE) !in stay && !base.delete(item)) done = false
        }
        return done
    }

    /** A state read from the disk; [sound] is null when there is none beside it. */
    private data class Found(val owner: String, val sound: AudioHandle?, val file: AudioHandle, val state: VoiceState)

    /** The recordings and drafts of [owner] that this run does not hold; null when the storage does not say. */
    private suspend fun unsent(owner: String): List<Found>? {
        val mine = places.mapNotNull { it.handle?.id }.toSet()
        val part = voices.folder(owner)
        val found = mutableListOf<Found>()
        for (conversation in part.folders() ?: return null) {
            val items = part.folder(conversation).items() ?: return null
            for (file in items) {
                val id = file.id.removeSuffix(STATE)
                if (!file.name.endsWith(STATE) || id in mine) continue
                val state = read(file) ?: return null
                if (state.state != VoiceState.Kind.Outbox) found += Found(owner, items.firstOrNull { it.id == id }, file, state)
            }
        }
        return found
    }

    /** Deletes the recordings and drafts of the owners that [match] whose state does not change any more; false when that is not known of all. */
    private suspend fun deleteSilent(match: suspend (String) -> Boolean?): Boolean {
        var done = true
        val before = mutableListOf<Found>()
        files {
            val owners = owners()
            if (owners == null) done = false
            for (owner in owners.orEmpty()) {
                val matches = match(owner)
                val unsent = if (matches == false) emptyList() else unsent(owner)
                if (matches == null || unsent == null) done = false else before += unsent
            }
        }
        val (old, recent) = before.partition { isOld(it.state) }
        if (old.isNotEmpty()) {
            // The clock may have been set, or the device just woken: another window writes a new beat within this time.
            quiet(GLANCE)
            if (!deleteUnchanged(old)) done = false
        }
        if (recent.isNotEmpty()) {
            quiet(QUIET)
            if (!deleteUnchanged(recent)) done = false
        }
        return done
    }

    private suspend fun deleteUnchanged(before: List<Found>): Boolean {
        val named = cache.peek(ChatSpecs.outbox)?.data.orEmpty().mapNotNullTo(mutableSetOf()) { it.voice?.recording }
        return files {
            var done = true
            for (owner in before.map { it.owner }.distinct()) {
                val unsent = unsent(owner)
                if (unsent == null) done = false
                for (now in unsent.orEmpty()) {
                    if (now !in before || now.file.id.removeSuffix(STATE) in named) continue
                    // A browser writes the sound at the end, and may slow a hidden page down.
                    if (now.sound == null && !isOld(now.state)) continue
                    deleteOrOwe(AudioHandle(now.file.id.removeSuffix(STATE)))
                }
            }
            done
        }
    }

    /** Whether the beat of [state] is more than [OLD] away, on either side: the clock may have been set back. */
    private fun isOld(state: VoiceState): Boolean = (clock.now().toEpochMilliseconds() - state.beat).absoluteValue >= OLD.inWholeMilliseconds

    /**
     * Waits [time], counted while the device is awake. Asleep nobody renews a beat, and on waking this wait may end before the
     * other windows' timers have run.
     */
    private suspend fun quiet(time: Duration) {
        var slept = true
        while (slept) {
            val from = clock.now()
            delay(time)
            slept = clock.now() - from > time + LATE
        }
    }

    // ---------------------------------------------------------------- one recording

    /** The state stored in [file], [UNREADABLE] when it is none; null when the storage does not give it. */
    private suspend fun read(file: AudioHandle): VoiceState? = try {
        base.opener(file)?.invoke()?.buffered()?.use { it.readByteArray() }?.let { stateIn(it) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun stateIn(bytes: ByteArray): VoiceState = try {
        json.decodeFromString<VoiceState>(bytes.decodeToString())
    } catch (_: IllegalArgumentException) {
        UNREADABLE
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
        deleteOrOwe(handle)
    }

    /** [delete], tried again later when it fails. Under [lock]. */
    private suspend fun deleteOrOwe(handle: AudioHandle): Boolean = delete(handle).also {
        if (it) {
            loose -= handle
        } else if (handle.id.contains("voice/")) {
            // Any other handle may lead out of the storage, and is refused every time.
            loose += handle
            again()
        }
    }

    private suspend fun deleteAll(gone: List<VoicePlace>) = gone.forEach { place -> place.handle?.let { deleteOrOwe(it) } }

    /** Where [handle] is being recorded or waits to be sent, whatever storage its recorder names; null when this run does not hold it. */
    suspend fun placeOf(handle: AudioHandle): VoicePlace? = files { places.firstOrNull { it.handle == handle } }

    /** Whether somebody is signed in whose account the session does not name. */
    val nameless: Boolean get() = session.state.value.let { it.generation() != null && it.accountId() == null }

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
            place.handle?.let { deleteOrOwe(it) }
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
                files { deleteOrOwe(handle) }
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

        /** A beat this far away needs no [QUIET]. */
        val OLD = 24.hours

        /** For such a beat: after the clock was set, a hidden page renews it within a minute. */
        val GLANCE = 90.seconds
        val RETRY = 5.seconds
        private val STOP_WAIT = 2000.milliseconds
        private const val TAG = "stapel.chat"
        private val OWNER = Regex("[0-9a-f]{32}")

        /** What is no state may be one of a message that waits. */
        private val UNREADABLE = VoiceState(VoiceState.Kind.Outbox, "", 0)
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

    /** No outbox has it: it goes. */
    suspend fun drop() = files.drop(this)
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
        // A session that names no account has no place of its own; with nobody signed in nothing is recorded.
        val account = viewer() ?: return if (files.nameless) base.start() else refused()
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
