@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package stapel.chat

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory
import kotlinx.io.readByteArray
import org.koin.dsl.module
import stapel.audio.AccountAudioStorage
import stapel.audio.ActiveRecording
import stapel.audio.AudioCoordinator
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.EngineAudioRecorder
import stapel.audio.Interruption
import stapel.audio.MicPermission
import stapel.audio.RecordedAudio
import stapel.audio.RecordingOutcome
import stapel.audio.StartOutcome
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.AudioFocusLease
import stapel.audio.engine.AudioPurpose
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.RecorderEngine
import stapel.cache.CacheStoreFactory
import stapel.cache.ManagedStapelCache
import stapel.cache.di.cacheModule
import stapel.cache.session.CacheSessionBinding
import stapel.chat.api.model.SendMessageRequest
import stapel.chat.api.wire.ChatWire
import stapel.chat.di.chatModule
import stapel.di.stapelKoin
import stapel.network.SessionMode
import stapel.network.di.networkModule
import stapel.realtime.RealtimeTransport
import stapel.realtime.di.realtimeModule
import stapel.realtime.testing.FakeRealtimeServer
import stapel.realtime.testing.ServerFrames
import stapel.result.StapelResult
import stapel.result.TransportFailure
import stapel.runtime.AppPhase
import stapel.runtime.IdGenerator
import stapel.runtime.NoopLogger
import stapel.runtime.PlatformContext
import stapel.runtime.di.runtimeModule
import stapel.session.Erasure
import stapel.session.LogoutHook
import stapel.session.RefreshOutcome
import stapel.session.SessionConfig
import stapel.session.SessionEnd
import stapel.session.SessionKind
import stapel.session.SessionManager
import stapel.session.SessionState
import stapel.session.TokenPair
import stapel.session.TokenRefresher
import stapel.session.di.sessionModule
import stapel.session.vault.InMemoryTokenVault
import stapel.testing.FakeAnswer
import stapel.testing.FakeApiTransport
import stapel.testing.FakeAppLifecycle
import stapel.testing.FakeTransport
import stapel.testing.RecordingLogger
import stapel.testing.TestDispatchers
import stapel.testing.di.testOverridesModule
import stapel.testing.testEnvironment
import stapel.testing.virtualTimeClock
import stapel.wire.ActiveAccount
import stapel.wire.ApiTransport
import stapel.wire.MediaUploader
import stapel.wire.StoredMedia
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val SOUND = byteArrayOf(5, 6, 7)

/** Another conversation than [CONV]. */
private const val ELSEWHERE = "c2"

/** Writes to the path it is given, on start and once more on stop, as an encoder that finishes its file does. */
private class Tape : RecorderEngine {
    var starts = 0
    var running = false
    var stateAtStart = false

    /** While set, the microphone is on and [start] has not answered. */
    var opening: CompletableDeferred<Unit>? = null

    /** While set, [stop] has not finished the file. */
    var ending: CompletableDeferred<Unit>? = null
    private var place = ""
    override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

    private fun write() = SystemFileSystem.sink(Path(place)).buffered().use { it.write(SOUND) }

    override suspend fun start(target: AudioHandle): AudioFailure? {
        place = target.id
        starts++
        stateAtStart = SystemFileSystem.exists(Path("$place.state"))
        running = true
        write()
        opening?.await()
        return null
    }

    override fun level(): Float = 0.5f

    override suspend fun stop(): Boolean {
        ending?.await()
        write()
        running = false
        return true
    }

    override suspend fun abort() {
        running = false
    }
}

/** What the disk refuses. */
private class Faults {
    var deletes = true
    var writes: (AudioHandle) -> Boolean = { true }

    /** False: neither sizes nor listings are answered. */
    var answers = true

    /** Deleting the item of this name waits. */
    val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
}

private class Disk(private val inner: AudioStorage, private val faults: Faults) : AudioStorage by inner {
    override suspend fun write(handle: AudioHandle, bytes: ByteArray): Boolean = faults.writes(handle) && inner.write(handle, bytes)

    override suspend fun delete(handle: AudioHandle): Boolean {
        faults.gates[handle.name]?.await()
        return faults.deletes && inner.delete(handle)
    }

    override suspend fun length(handle: AudioHandle): Long = if (faults.answers) inner.length(handle) else -1

    override fun folder(name: String): AudioStorage = Disk(inner.folder(name), faults)

    override suspend fun items(): List<AudioHandle>? = if (faults.answers) inner.items() else null

    override suspend fun folders(): List<String>? = if (faults.answers) inner.folders() else null
}

/** What a device keeps between two runs of the app. */
private class Device(val test: TestScope) {
    private val virtual = test.virtualTimeClock()

    /** How far the wall clock is ahead of the timers: the time the device slept. */
    var slept: Duration = Duration.ZERO
    val clock: Clock = object : Clock {
        override fun now(): Instant = virtual.now() + slept
    }
    val vault = InMemoryTokenVault()
    val stores = KeptStores()
    val faults = Faults()
    private val dir = Path(SystemTemporaryDirectory, "chat-voice-files-${Random.nextLong().toULong()}")
    val disk: AudioStorage = Disk(AudioStorage.files(dir.toString()), faults)
    private var made = 0
    val ids = IdGenerator { "id-${++made}" }
    private val runs = mutableListOf<Run>()

    /** Whether the server is reached. */
    var online = false
    val uploaded = mutableListOf<List<Byte>>()

    suspend fun launch(): Run = built().also {
        it.session.restore()
        test.runCurrent()
    }

    /** A run whose session is not read yet. */
    fun built(): Run = Run(this).also { runs += it }

    /** Every file by its place below the storage. */
    fun all(): List<String> = walk(dir, "").sorted()

    fun sounds(): List<String> = all().filter { it.endsWith(".m4a") }

    fun remove(place: String) = SystemFileSystem.delete(Path(dir, place))

    private fun walk(at: Path, prefix: String): List<String> = when {
        !SystemFileSystem.exists(at) -> emptyList()
        SystemFileSystem.metadataOrNull(at)?.isDirectory == true ->
            SystemFileSystem.list(at).flatMap { walk(it, if (prefix.isEmpty()) it.name else "$prefix/${it.name}") }
        else -> listOf(prefix)
    }

    private fun wipe(at: Path) {
        if (SystemFileSystem.metadataOrNull(at)?.isDirectory == true) SystemFileSystem.list(at).forEach(::wipe)
        SystemFileSystem.delete(at, mustExist = false)
    }

    fun close() {
        runs.forEach { it.shut() }
        test.runCurrent()
        wipe(dir)
    }
}

/** One run of the app: the real graph, session, cache and recorder over [device]. */
private class Run(private val device: Device) {
    private val test = device.test
    private val dispatcher = StandardTestDispatcher(test.testScheduler)
    val scope = CoroutineScope(test.backgroundScope.coroutineContext + SupervisorJob(test.backgroundScope.coroutineContext.job))
    val lifecycle = FakeAppLifecycle()
    val log = RecordingLogger()
    val server = FakeRealtimeServer()
    val tape = Tape()
    private val api = FakeApiTransport().apply {
        on(Ops.CAPABILITIES) { FakeAnswer.Value(capabilities()) }
        on(Ops.GET) { FakeAnswer.Value(conversation()) }
        on(Ops.HISTORY) { FakeAnswer.Value(page()) }
        on(Ops.SEND) { call ->
            if (device.online) FakeAnswer.Value(rest(1, sender = ME, clientMsgId = (call.body as SendMessageRequest).clientMsgId)) else FakeAnswer.Failure(TransportFailure.Offline())
        }
    }
    val koin = stapelKoin(
        modules = listOf(
            runtimeModule(object : PlatformContext {}),
            networkModule(testEnvironment()),
            sessionModule(SessionConfig(mode = SessionMode.BearerTokens)),
            cacheModule(),
            realtimeModule(),
            module {
                single<TokenRefresher> { TokenRefresher { RefreshOutcome.Transient("tests") } }
                single<CacheStoreFactory> { device.stores }
                single<AudioStorage> { AccountAudioStorage(device.disk, get<ActiveAccount>()) }
                single<MediaUploader> {
                    MediaUploader { _, file, _ ->
                        if (device.online) {
                            device.uploaded += file.open().buffered().use { it.readByteArray() }.toList()
                            StapelResult.Ok(StoredMedia("audio/new", "cdn"))
                        } else {
                            StapelResult.Err(TransportFailure.Offline())
                        }
                    }
                }
            },
            chatModule(),
        ),
        overrides = listOf(
            testOverridesModule(
                appScope = scope, dispatchers = TestDispatchers(dispatcher), clock = device.clock, ids = device.ids, logger = log,
                lifecycle = lifecycle, transport = FakeTransport(), vault = device.vault,
            ),
            module {
                single<ApiTransport> { api }
                single<RealtimeTransport> { server }
            },
        ),
        global = false,
    ).koin
    val session = koin.get<SessionManager>()
    private val binding = CacheSessionBinding(koin.get<ManagedStapelCache>(), session, scope)
    private val coordinator = AudioCoordinator(
        object : AudioFocus {
            override fun acquire(purpose: AudioPurpose, onLost: (Interruption) -> Unit): AudioFocusLease = AudioFocusLease {}
        },
        lifecycle,
        dispatcher,
    )
    private val microphone = object : MicrophoneAccess {
        override suspend fun status(): MicPermission = MicPermission.Granted

        override suspend fun request(): MicPermission = MicPermission.Granted
    }
    private val recorder = EngineAudioRecorder(tape, microphone, coordinator, koin.get<AudioStorage>(), device.clock, device.ids, dispatcher)

    /** Built by a test that shows a chat only. */
    val chat: StapelChat get() = koin.get<StapelChat>()

    suspend fun signIn(user: String) {
        val b64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val token = b64.encode("{}".encodeToByteArray()) + "." + b64.encode("{\"user_id\":\"$user\",\"exp\":4102444800}".encodeToByteArray()) + ".sig"
        session.adopt(TokenPair(token, "refresh-$user"), SessionKind.Authenticated)
        test.runCurrent()
    }

    suspend fun signOut() {
        session.logout()
        test.runCurrent()
    }

    suspend fun start(conversation: String = CONV): StartOutcome = chat.recorder(recorder, conversation).start()

    suspend fun record(conversation: String = CONV): ActiveRecording = assertIs<StartOutcome.Started>(start(conversation)).recording

    /** A finished recording that nobody has sent. */
    suspend fun draft(conversation: String = CONV): RecordedAudio {
        val recording = record(conversation)
        test.advanceTimeBy(2.seconds)
        return assertIs<RecordingOutcome.Recorded>(recording.stop()).audio.also { test.runCurrent() }
    }

    /** A voice message waiting in the outbox. */
    suspend fun waiting(conversation: String = CONV): RecordedAudio = draft(conversation).also { audio ->
        val thread = chat.thread(conversation)
        thread.sendVoice(audio)
        thread.close()
        test.runCurrent()
        assertTrue(chat.outbox.entries().any { it.voice?.recording == audio.handle.id })
    }

    /** The person opens the conversation and what waits goes out. */
    suspend fun deliver() {
        device.online = true
        val thread = chat.thread(CONV)
        thread.open()
        thread.flush()
        test.runCurrent()
        thread.close()
    }

    fun returnToTheApp() {
        lifecycle.set(AppPhase.Background)
        test.runCurrent()
        lifecycle.set(AppPhase.Foreground)
        test.runCurrent()
    }

    /** The process ends: nothing of it runs on, and nothing is told. */
    fun kill() {
        binding.close()
        scope.coroutineContext.job.cancel()
        test.runCurrent()
    }

    fun shut() {
        tape.opening?.complete(Unit)
        tape.ending?.complete(Unit)
        recorder.close()
        coordinator.close()
    }
}

private fun onDevice(body: suspend TestScope.(Device) -> Unit): TestResult = runTest {
    val device = Device(this)
    try {
        body(device)
    } finally {
        device.close()
    }
}

/** Whose recordings are kept on a device, for how long, and what no erasure touches. */
class VoiceFilesTest {
    // ---- one recording -----------------------------------------------------------------------------------------------

    @Test
    fun theStateIsStoredBeforeTheMicrophoneStartsAndWithoutItNothingIsRecorded() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        run.draft()
        assertTrue(run.tape.stateAtStart, "the microphone was on before the state was stored")
        device.faults.writes = { !it.name.endsWith(".state") }
        assertIs<StartOutcome.Failed>(run.start(), "recorded without a state")
        assertEquals(1, run.tape.starts, "the microphone was opened without a state")
    }

    @Test
    fun aStartWhoseCallerLeftLeavesNoMicrophoneOnAndNoFile() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        val opening = CompletableDeferred<Unit>()
        run.tape.opening = opening
        val starting = backgroundScope.launch { run.start() }
        runCurrent()
        assertTrue(run.tape.running)
        // Another deletion holds the files while the microphone answers.
        val gate = CompletableDeferred<Unit>()
        device.faults.gates["slow.m4a"] = gate
        val storage = assertNotNull(run.chat.voiceFiles).storage
        backgroundScope.launch { storage.delete(AudioHandle("slow.m4a")) }
        runCurrent()
        opening.complete(Unit)
        runCurrent()
        starting.cancel()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertFalse(run.tape.running, "the microphone stays on for nobody")
        assertEquals(emptyList(), device.all())
    }

    @Test
    fun aRecordingGoesOnWhileTheStorageDoesNotAnswerAndEndsWhenItsStateWasDeleted() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        run.record()
        device.faults.answers = false
        advanceTimeBy(30.seconds)
        assertTrue(run.tape.running, "a storage that does not answer ended the recording")
        device.faults.answers = true
        advanceTimeBy(30.seconds)
        assertEquals(1, device.sounds().size)
        // Another window has erased it.
        device.remove(device.all().single { it.endsWith(".state") })
        advanceTimeBy(6.seconds)
        runCurrent()
        assertFalse(run.tape.running, "it goes on after it was erased elsewhere")
        assertEquals(emptyList(), device.all())
    }

    @Test
    fun nothingIsRecordedForAnAccountThatIsNotSignedInAnyMore() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        val files = assertNotNull(run.chat.voiceFiles)
        assertNotNull(files.open(ME, CONV))
        run.signIn(PEER)
        assertNull(files.open(ME, CONV), "a place for the former account")
        assertNotNull(files.open(PEER, CONV))
        run.signOut()
        assertNull(files.open(PEER, CONV), "a place after the sign-out")
    }

    // ---- sign-out ----------------------------------------------------------------------------------------------------

    @Test
    fun aSignOutTurnsTheMicrophoneOffAndLeavesNothing() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        run.draft()
        run.waiting(ELSEWHERE)
        val recording = run.record()
        advanceTimeBy(2.seconds)
        run.signOut()
        assertFalse(run.tape.running, "the microphone is still on")
        assertEquals(emptyList(), device.all())
        assertEquals(RecordingOutcome.Discarded, recording.stop())
        assertEquals(emptyList(), device.all())
    }

    @Test
    fun aStopThatEndsAfterTheSignOutHandsOutNothingAndLeavesNoFile() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        val recording = run.record()
        advanceTimeBy(2.seconds)
        val ending = CompletableDeferred<Unit>()
        run.tape.ending = ending
        val outcome = async { recording.stop() }
        runCurrent()
        run.signOut()
        assertIs<SessionState.Unauthenticated>(run.session.state.value)
        ending.complete(Unit)
        assertEquals(RecordingOutcome.Discarded, outcome.await(), "a late stop() hands the recording out")
        runCurrent()
        assertEquals(emptyList(), device.all())
    }

    private fun failing(returns: Boolean) = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        run.draft()
        device.faults.deletes = false
        val before = currentTime
        run.signOut()
        assertTrue(currentTime - before < 1000, "the sign-out waits for the files")
        assertIs<SessionState.Unauthenticated>(run.session.state.value)
        assertEquals(1, device.sounds().size)
        if (returns) advanceTimeBy(1.minutes)
        assertEquals(1, device.sounds().size)
        device.faults.deletes = true
        if (returns) run.returnToTheApp() else advanceTimeBy(6.seconds)
        runCurrent()
        assertEquals(emptyList(), device.all(), "not tried again")
    }

    @Test
    fun aFailedDeletionDelaysNoSignOutAndIsTriedAgainSoon() = failing(returns = false)

    @Test
    fun aFailedDeletionIsTriedAgainWhenThePersonIsBackInTheApp() = failing(returns = true)

    @Test
    fun untilTheOldRecordingsAreGoneTheSamePersonRecordsNothingNew() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        run.draft()
        device.faults.deletes = false
        run.signOut()
        run.signIn(ME)
        assertIs<StartOutcome.Failed>(run.start())
        device.faults.deletes = true
        val fresh = run.draft()
        assertEquals(listOf(fresh.handle.id), device.sounds())
        advanceTimeBy(1.minutes)
        assertEquals(listOf(fresh.handle.id), device.sounds(), "the unfinished erasure took the new one")
    }

    @Test
    fun anErasureAnotherWindowFinishedIsNotDoneAgain() = onDevice { device ->
        val first = device.launch()
        first.signIn(ME)
        first.draft()
        device.faults.deletes = false
        first.signOut()
        device.faults.deletes = true
        val second = device.launch()
        assertEquals(emptyList(), device.all())
        second.signIn(ME)
        val fresh = second.draft()
        first.returnToTheApp()
        assertEquals(listOf(fresh.handle.id), device.sounds(), "erased again by the first window")
    }

    /** The credential is gone and the process with it, before anything was told of the sign-out. */
    private fun cutOff(next: String?) = onDevice { device ->
        val before = device.launch()
        before.signIn(ME)
        val draft = before.draft()
        before.waiting()
        before.kill()
        device.vault.clear()
        // No chat is shown in this run.
        val after = device.launch()
        assertEquals(listOf(draft.handle.id), device.sounds(), "a message nobody can send any more stays")
        if (next != null) after.signIn(next)
        advanceTimeBy(4.minutes)
        assertEquals(emptyList(), device.sounds(), "a voice of the one who signed out stays")
    }

    @Test
    fun aSignOutCutOffByTheEndOfTheAppIsFinishedAtTheNextStart() = cutOff(next = null)

    @Test
    fun aSignOutCutOffIsFinishedAlsoWhenTheNextPersonSignsInAtOnce() = cutOff(next = PEER)

    @Test
    fun anErasureCutOffAfterItsMarkIsFinishedAtOnceAtTheNextStart() = onDevice { device ->
        val before = device.launch()
        before.signIn(ME)
        before.draft()
        device.faults.deletes = false
        before.signOut()
        before.kill()
        assertTrue(device.all().any { it.endsWith("/erase") })
        device.faults.deletes = true
        device.launch()
        assertEquals(emptyList(), device.all(), "the mark was not followed")
    }

    // ---- another person ----------------------------------------------------------------------------------------------

    @Test
    fun whenAnotherPersonTakesOverOnlyTheWaitingMessagesStayAndAreSentByTheirWriter() = onDevice { device ->
        val before = device.launch()
        before.signIn(ME)
        val sent = before.waiting()
        before.draft(ELSEWHERE)
        before.record(ELSEWHERE)
        advanceTimeBy(2.seconds)
        before.signIn(PEER)
        assertFalse(before.tape.running)
        assertEquals(listOf(sent.handle.id), device.sounds(), "right after the change")
        advanceTimeBy(4.minutes)
        assertEquals(listOf(sent.handle.id), device.sounds(), "a voice message that waits was deleted")
        before.kill()
        val after = device.launch()
        advanceTimeBy(4.minutes)
        assertEquals(listOf(sent.handle.id), device.sounds(), "a voice message that waits was deleted by a start")
        after.signIn(ME)
        advanceTimeBy(4.minutes)
        after.deliver()
        assertEquals(listOf(SOUND.toList()), device.uploaded)
        assertEquals(emptyList(), device.sounds())
    }

    /** Without the mark the next start takes the former account for signed out. */
    @Test
    fun aMarkThatCouldNotBeWrittenIsWrittenLaterSoThatTheMessagesStay() = onDevice { device ->
        val before = device.launch()
        before.signIn(ME)
        val sent = before.waiting()
        device.faults.writes = { it.name != "held" }
        before.signIn(PEER)
        device.faults.writes = { true }
        before.returnToTheApp()
        before.signOut()
        before.kill()
        val after = device.launch()
        advanceTimeBy(4.minutes)
        assertEquals(listOf(sent.handle.id), device.sounds(), "a held voice message was deleted")
        after.signIn(ME)
        after.deliver()
        assertEquals(listOf(SOUND.toList()), device.uploaded)
    }

    @Test
    fun anExpiredSessionKeepsFinishedRecordingsForItsPersonUntilAnotherSignsIn() = onDevice { device ->
        val before = device.launch()
        before.signIn(ME)
        val sent = before.waiting()
        val draft = before.draft()
        assertTrue(before.session.sessionLost(SessionEnd.Expired))
        runCurrent()
        before.kill()
        val after = device.launch()
        advanceTimeBy(10.minutes)
        assertEquals(setOf(sent.handle.id, draft.handle.id), device.sounds().toSet(), "what an expired session keeps")
        after.signIn(PEER)
        advanceTimeBy(4.minutes)
        assertEquals(listOf(sent.handle.id), device.sounds())
    }

    @Test
    fun whatWasGivenUpIsDeletedUnlessItsPersonIsSignedInAgain() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        val sent = run.waiting()
        val hooks = run.koin.getAll<LogoutHook>()
        hooks.forEach { it.onUnsentDiscarded(ME) }
        runCurrent()
        assertEquals(listOf(sent.handle.id), device.sounds(), "a message of the person who is signed in lost its voice")
        run.signIn(PEER)
        hooks.forEach { it.onUnsentDiscarded(ME) }
        runCurrent()
        assertEquals(emptyList(), device.sounds())
    }

    // ---- one conversation --------------------------------------------------------------------------------------------

    @Test
    fun aRevokedConversationLosesItsRecordingsAndNoOtherDoes() = onDevice { device ->
        val run = device.launch()
        run.signIn(ME)
        run.waiting()
        run.draft()
        val kept = run.draft(ELSEWHERE)
        val thread = run.chat.thread(CONV)
        thread.open()
        val socket = run.server.nextConnection().accept()
        socket.awaitHello()
        socket.push(ServerFrames.welcome(STREAM, 0))
        socket.push(ServerFrames.kick(STREAM, ChatWire.KickReasons.ACCESS_REVOKED))
        socket.close(ChatWire.CloseCodes.REVOKED)
        runCurrent()
        assertEquals(listOf(kept.handle.id), device.sounds(), "what a revocation leaves")
        thread.close()
    }

    // ---- other windows and unknown sessions --------------------------------------------------------------------------

    @Test
    fun aRecordingOfAnotherWindowStaysAndOneOfAClosedAppGoes() = onDevice { device ->
        val first = device.launch()
        first.signIn(ME)
        first.draft(ELSEWHERE)
        first.record()
        device.launch()
        advanceTimeBy(10.minutes)
        assertTrue(first.tape.running, "another window ended a running recording")
        assertEquals(2, device.sounds().size, "a recording of another window was deleted")
        first.kill()
        device.launch()
        advanceTimeBy(1.minutes)
        assertEquals(2, device.sounds().size, "deleted before its silence was seen")
        advanceTimeBy(3.minutes)
        assertEquals(emptyList(), device.sounds())
    }

    @Test
    fun timeTheDeviceSleptIsNoSilence() = onDevice { device ->
        val before = device.launch()
        before.signIn(ME)
        before.draft()
        before.kill()
        device.launch()
        advanceTimeBy(1.minutes)
        device.slept = 1.hours
        advanceTimeBy(2.minutes + 10.seconds)
        assertEquals(1, device.sounds().size, "deleted on waking, before another window could renew it")
        advanceTimeBy(3.minutes)
        assertEquals(emptyList(), device.sounds())
    }

    @Test
    fun nothingIsDeletedWhileItIsNotKnownWhetherAnybodyIsSignedIn() = onDevice { device ->
        val voices = device.disk.folder("voice")
        suspend fun put(part: AudioStorage, name: String) = assertTrue(part.write(part.create(name), SOUND))
        put(voices.folder("one").folder("c"), "voice-1.m4a")
        put(voices.folder("two"), "erase")
        put(voices.folder("two").folder("c"), "voice-2.m4a")
        put(device.disk.folder("account-$ME"), "voice-3.m4a")
        val all = device.all()
        assertEquals(4, all.size)
        val run = device.built()
        val states = MutableStateFlow<SessionState>(SessionState.Initializing)
        val session = object : SessionManager by run.session {
            override val state: StateFlow<SessionState> = states
        }
        VoiceFiles(device.disk, run.koin.get<ManagedStapelCache>(), session, run.scope, device.clock, device.ids, EmptyCoroutineContext, NoopLogger, run.lifecycle)
        val unknown = listOf<SessionState>(
            SessionState.Initializing, SessionState.Undetermined, SessionState.Unauthenticated(SessionEnd.StorageLost, Erasure.Unknown),
        )
        for (state in unknown) {
            states.value = state
            runCurrent()
            run.returnToTheApp()
            advanceTimeBy(10.minutes)
            assertEquals(all, device.all(), "deleted under $state")
        }
        states.value = SessionState.Unauthenticated(null)
        advanceTimeBy(4.minutes)
        assertEquals(emptyList(), device.all())
    }

    // ---- files of earlier versions -----------------------------------------------------------------------------------

    /** How many files are left of one in the folder [AccountAudioStorage] makes, a while after the start that follows [before]. */
    private suspend fun TestScope.earlier(device: Device, before: suspend (Run) -> Unit): Int {
        val last = device.launch()
        before(last)
        last.kill()
        val old = device.disk.folder("account-$ME")
        assertTrue(old.write(old.create("voice-old.m4a"), SOUND))
        device.launch()
        advanceTimeBy(4.minutes)
        return device.sounds().size
    }

    @Test
    fun recordingsOfEarlierVersionsGoOnceNobodyIsSignedIn() = onDevice { device ->
        assertEquals(0, earlier(device) {})
    }

    @Test
    fun recordingsOfEarlierVersionsStayWithTheAccountThatIsSignedIn() = onDevice { device ->
        assertEquals(1, earlier(device) { it.signIn(ME) })
    }

    @Test
    fun recordingsOfEarlierVersionsStayWhileMessagesOfAnAccountAreHeld() = onDevice { device ->
        val left = earlier(device) { run ->
            run.signIn(ME)
            val thread = run.chat.thread(CONV)
            thread.send("waits")
            thread.close()
            assertTrue(run.session.sessionLost(SessionEnd.Expired))
            runCurrent()
        }
        assertEquals(1, left, "a held message may name it")
    }

    // ---- names -------------------------------------------------------------------------------------------------------

    @Test
    fun noPathAndNoLogLineNamesTheAccountOrTheConversation() = onDevice { device ->
        val run = device.launch()
        val room = "room-42"
        run.signIn("Ann@Example.org")
        run.draft(room)
        run.waiting(room)
        run.record(room)
        val paths = device.all()
        assertEquals(6, paths.size, "$paths")
        val place = Regex("voice/[0-9a-f]{32}/[0-9a-f]{32}/voice-id-[0-9]+\\.m4a(\\.state)?")
        assertTrue(paths.all { place.matches(it) }, "a path names somebody: $paths")
        device.faults.deletes = false
        run.signOut()
        advanceTimeBy(1.minutes)
        val lines = run.log.records.filter { it.tag == "stapel.chat" }.map { "${it.message} ${it.fields} ${it.error}".lowercase() }
        assertTrue(lines.isNotEmpty(), "a failure is logged")
        val names = listOf("ann@", "example", room, paths.first().split('/')[1])
        assertEquals(emptyList(), lines.filter { line -> names.any { it in line } })
    }
}
