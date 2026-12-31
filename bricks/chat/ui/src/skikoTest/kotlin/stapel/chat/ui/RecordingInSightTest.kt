package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.audio.AudioCoordinator
import stapel.audio.AudioFailure
import stapel.audio.AudioFileFormat
import stapel.audio.AudioHandle
import stapel.audio.AudioStorage
import stapel.audio.EngineAudioRecorder
import stapel.audio.Interruption
import stapel.audio.MicPermission
import stapel.audio.RecorderConfig
import stapel.audio.RecordingOutcome
import stapel.audio.engine.AudioFocus
import stapel.audio.engine.MicrophoneAccess
import stapel.audio.engine.RecorderEngine
import stapel.chat.model.ChatKickReason
import stapel.chat.model.ThreadAccess
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadPresenter
import stapel.chat.ui.di.ChatBrick
import stapel.mvi.PresenterContext
import stapel.navigation.PaneLayout
import stapel.navigation.StackEntry
import stapel.navigation.WidthClass
import stapel.runtime.AppPhase
import stapel.runtime.IdGenerator
import stapel.testing.FakeAppLifecycle
import stapel.ui.ArrivedImages
import stapel.ui.ImageArrival
import stapel.ui.LocalStapelImagePicker
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImagePicker
import stapel.ui.StapelInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/** The real thread screen over the real presenter: the microphone is never on without its panel, and only the person deletes what was said. */
@OptIn(ExperimentalTestApi::class)
class RecordingInSightTest {
    private var host: ChatHost? = null

    @AfterTest
    fun tearDown() {
        host?.close()
    }

    private class Shown(val presenter: ThreadPresenter, val recorder: FakeRecorder) {
        /** What the server says of the thread, in place of the presenter's answer. */
        var access by mutableStateOf<ThreadAccess?>(null)

        /** A message deleted on the server. */
        var gone by mutableStateOf<String?>(null)

        /** Whether the thread is on screen. */
        var open by mutableStateOf(true)
        val intents = Events<ThreadIntent>()
        val state get() = presenter.state.value

        fun sentVoices() = intents.all.filterIsInstance<ThreadIntent.SendVoice>()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private suspend fun ComposeUiTest.shown(conversation: String = "c2", recorder: FakeRecorder = FakeRecorder(), picker: StapelImagePicker = StapelImagePicker.None): Shown {
        val h = ChatHost(this, brick = ChatBrick()).also { host = it }
        val presenter = ThreadPresenter(h.chat, conversation, PresenterContext(h.scope), stapel.chat.upload.ChatUploadsFactory { scope -> stapel.chat.upload.MediaUploaderQueue(h.uploader, scope, { stapel.wire.CallAccount("u1") }) })
        val shown = Shown(presenter, recorder)
        harness {
            CompositionLocalProvider(
                LocalChatAudio provides ChatAudio(recorder = recorder, players = FakePlayers()),
                LocalStapelImagePicker provides picker,
                LocalStapelImages provides Loaded,
                LocalChatImageEditRenderer provides FakeRenderer(),
            ) {
                val state by presenter.state.collectAsState()
                val access = shown.access
                val said = state.copy(items = state.items.filterNot { it is ThreadItem.Message && it.message.id == shown.gone })
                if (shown.open) ThreadScreen(if (access == null) said else said.copy(thread = said.thread.copy(access = access)), { shown.intents.sink(it); presenter.dispatch(it) }, {})
            }
        }
        awaitUntil { exists(ChatTestTags.MIC) && exists(ChatTestTags.bubble(if (conversation == "c2") "c2-m35" else "$conversation-m40")) }
        return shown
    }

    private fun ComposeUiTest.mic(act: TouchInjectionScope.() -> Unit) {
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput(act)
        waitForIdle()
    }

    private fun ComposeUiTest.lock() {
        mic {
            down(center)
            moveBy(Offset(0f, -90.dp.toPx()))
            up()
        }
        assertTrue(exists(ChatTestTags.RECORDING_CANCEL), "locked")
    }

    private fun ComposeUiTest.tapEdit() {
        onNode(hasTestTag(ChatTestTags.bubble("c2-m35"))).performTouchInput { longClick() }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.MENU_EDIT)).performClick()
        waitForIdle()
    }

    /** The microphone is off, or its panel is there. */
    private fun ComposeUiTest.assertInSight(s: Shown) {
        val rec = s.recorder.last
        assertTrue(rec.stops + rec.cancels > 0 || exists(ChatTestTags.RECORDING), "the microphone is on and nothing shows it")
    }

    private suspend fun ComposeUiTest.assertKept(s: Shown) {
        awaitIdle()
        assertTrue(s.recorder.last.stops + s.recorder.last.cancels > 0, "the microphone is still on")
        assertEquals(0, s.recorder.last.cancels, "what was said is deleted")
        awaitUntil { s.state.voiceDraft != null }
        assertEquals(emptyList(), s.sentVoices(), "nothing is sent by itself")
        assertEquals(1, s.recorder.recordings.size, "nothing records again by itself")
    }

    @Test
    fun anEditStopsALockedRecordingWhichIsBackAfterTheEdit() = runComposeUiTest {
        val s = shown()
        lock()
        tapEdit()
        awaitUntil { exists(ChatTestTags.EDIT_STRIP) }
        assertInSight(s)
        assertKept(s)
        awaitUntil { !exists(ChatTestTags.RECORDING) }
        assertFalse(exists(ChatTestTags.VOICE_DRAFT), "the edited text is not covered")
        assertTrue(exists(ChatTestTags.SEND))
        onNodeWithTag(ChatTestTags.STRIP_CANCEL, useUnmergedTree = true).performClick()
        awaitUntil { exists(ChatTestTags.VOICE_DRAFT) && exists(ChatTestTags.voice(DRAFT_VOICE_ID)) }
        mic { down(center); up() }
        awaitUntil { s.state.thread.pending.any { it.voice != null } }
        assertNull(s.state.voiceDraft)
    }

    @Test
    fun anEditTheAppAsksForKeepsAHeldRecordingToo() = runComposeUiTest {
        val s = shown()
        mic { down(center) }
        s.presenter.dispatch(ThreadIntent.StartEdit("c2-m35"))
        awaitUntil { exists(ChatTestTags.EDIT_STRIP) }
        assertInSight(s)
        assertKept(s)
    }

    @Test
    fun aDraftStepsAsideForAnEditAndComesBack() = runComposeUiTest {
        val s = shown()
        lock()
        s.recorder.last.interrupt()
        awaitUntil { exists(ChatTestTags.VOICE_DRAFT) }
        val draft = assertNotNull(s.state.voiceDraft)
        tapEdit()
        awaitUntil { exists(ChatTestTags.EDIT_STRIP) }
        assertFalse(exists(ChatTestTags.VOICE_DRAFT), "the edited text is covered")
        s.presenter.dispatch(ThreadIntent.StartEdit(null))
        awaitUntil { exists(ChatTestTags.VOICE_DRAFT) }
        assertEquals(draft, s.state.voiceDraft)
        onNodeWithTag(ChatTestTags.VOICE_DRAFT_DISCARD, useUnmergedTree = true).performClick()
        awaitUntil { s.state.voiceDraft == null }
    }

    @Test
    fun aRecordingTooShortIsDroppedByAnEditAsByARelease() = runComposeUiTest {
        val s = shown(recorder = FakeRecorder(outcome = { RecordingOutcome.TooShort(120.milliseconds) }))
        lock()
        tapEdit()
        awaitUntil { onAllNodes(hasText("Hold to record"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, s.recorder.last.stops)
        assertNull(s.state.voiceDraft)
    }

    @Test
    fun aReplyLeavesTheRecordingInSightAndGoesWithIt() = runComposeUiTest {
        val s = shown()
        lock()
        onNode(hasTestTag(ChatTestTags.bubble("c2-m35"))).performTouchInput { longClick() }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.MENU_REPLY)).performClick()
        awaitUntil { exists(ChatTestTags.REPLY_STRIP) }
        assertTrue(exists(ChatTestTags.RECORDING))
        assertEquals(0, s.recorder.last.stops + s.recorder.last.cancels)
        mic { down(center); up() }
        awaitUntil { s.state.thread.pending.any { it.voice != null } }
        assertEquals("c2-m35", s.state.thread.pending.single { it.voice != null }.replyTo)
    }

    @Test
    fun anOpenedPictureStopsTheRecordingAndKeepsIt() = runComposeUiTest {
        val s = shown("c3")
        lock()
        onNodeWithTag(ChatTestTags.picture("c3-m40"), useUnmergedTree = true).performClick()
        awaitUntil { exists(ChatTestTags.VIEWER) }
        assertKept(s)
    }

    @Test
    fun aViewerWhosePictureIsGoneEndsNoLaterRecording() = runComposeUiTest {
        val s = shown("c3")
        onNodeWithTag(ChatTestTags.picture("c3-m40"), useUnmergedTree = true).performClick()
        awaitUntil { exists(ChatTestTags.VIEWER) }
        s.gone = "c3-m40"
        awaitUntil { !exists(ChatTestTags.VIEWER) }
        mic { down(center) }
        assertEquals(0, s.recorder.last.stops + s.recorder.last.cancels, "a viewer nobody sees ends the recording")
        mic { up() }
        awaitUntil { s.sentVoices().size == 1 }
    }

    @Test
    fun aDroppedPictureWhosePreviewCoversTheRecordingKeepsIt() = runComposeUiTest {
        val picker = ArrivingPicker()
        val s = shown(picker = picker)
        lock()
        picker.incoming.tryEmit(ArrivedImages(listOf(picked("a.png")), ImageArrival.Dropped))
        awaitUntil { exists(ChatTestTags.PICTURE_CONFIRM) }
        assertKept(s)
    }

    @Test
    fun picturesStagedDuringARecordingLeaveItItsButton() = runComposeUiTest {
        val picker = ArrivingPicker()
        val s = shown(picker = picker)
        lock()
        picker.incoming.tryEmit(ArrivedImages(listOf(picked("a.png"), picked("b.png")), ImageArrival.Dropped))
        awaitUntil { s.state.staged.size == 2 }
        waitForIdle()
        assertTrue(exists(ChatTestTags.RECORDING))
        assertTrue(exists(ChatTestTags.MIC), "a locked recording can only be thrown away")
        mic { down(center); up() }
        awaitUntil { s.sentVoices().size == 1 }
    }

    @Test
    fun theAttachButtonUnderTheRecordingTakesNoTouch() = runComposeUiTest {
        val picker = OnePicker()
        shown(picker = picker)
        awaitUntil { exists(ChatTestTags.ATTACH) }
        lock()
        onNodeWithTag(ChatTestTags.COMPOSER_ROW, useUnmergedTree = true).performTouchInput {
            down(Offset(20.dp.toPx(), centerY))
            up()
        }
        waitForIdle()
        assertEquals(0, picker.opened)
        assertTrue(exists(ChatTestTags.RECORDING))
    }

    @Test
    fun aRoomThatClosesStopsTheRecordingAndKeepsItLockedOrHeld() = runComposeUiTest {
        val s = shown()
        for (hold in listOf(false, true)) {
            if (hold) mic { down(center) } else lock()
            s.access = ThreadAccess.RoomClosed
            waitForIdle()
            assertTrue(exists(ChatTestTags.READ_ONLY))
            assertInSight(s)
            val rec = s.recorder.last
            assertEquals(1 to 0, rec.stops to rec.cancels, "stopped and not deleted, held = $hold")
            awaitUntil { s.state.voiceDraft != null }
            s.access = null
            awaitUntil { exists(ChatTestTags.VOICE_DRAFT) }
            if (hold) onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { cancel() }
            s.presenter.dispatch(ThreadIntent.DiscardVoiceDraft)
            awaitUntil { s.state.voiceDraft == null && !exists(ChatTestTags.VOICE_DRAFT) }
        }
        assertEquals(emptyList(), s.sentVoices())
    }

    @Test
    fun aRevokedThreadTurnsTheMicrophoneOff() = runComposeUiTest {
        val s = shown()
        lock()
        s.access = ThreadAccess.Ended(ChatKickReason.AccessRevoked)
        awaitUntil { exists(ChatTestTags.ENDED) && s.recorder.last.stops + s.recorder.last.cancels > 0 }
        assertEquals(emptyList(), s.sentVoices())
    }

    @Test
    fun whateverInterruptsALockedRecordingLeavesItAsTheDraft() = runComposeUiTest {
        val s = shown()
        for (cause in Interruption.entries) {
            val before = s.recorder.recordings.size
            lock()
            s.recorder.last.interrupt(cause)
            awaitUntil { exists(ChatTestTags.VOICE_DRAFT) }
            assertFalse(exists(ChatTestTags.RECORDING), "$cause")
            assertEquals(before + 1, s.recorder.recordings.size, "$cause: nothing records again by itself")
            assertEquals(emptyList(), s.sentVoices(), "$cause: nothing is sent by itself")
            s.presenter.dispatch(ThreadIntent.DiscardVoiceDraft)
            awaitUntil { !exists(ChatTestTags.VOICE_DRAFT) }
        }
    }

    @Test
    fun aRecordingUnderWayIsNotTheNextAccounts() = runComposeUiTest {
        val recorder = FakeRecorder()
        val h = ChatHost(this, brick = ChatBrick(), recorder = recorder, input = StapelInput.Touch).also { host = it; it.width = WidthClass.Phone; it.start() }
        h.open("c2")
        awaitUntil { h.exists(ChatTestTags.MIC) }
        lock()
        h.switchTo("u-second")
        awaitUntil { recorder.last.cancels == 1 }
        h.awaitThread("c2")
        assertFalse(h.exists(ChatTestTags.RECORDING) || h.exists(ChatTestTags.VOICE_DRAFT))
        assertTrue(h.api.calls.none { it.first == "chat_api_v1_conversations_messages_create" })
    }

    /** A locked recording whose recorder takes its time to stop: what is asked for meanwhile, then the answer. */
    private suspend fun ComposeUiTest.stoppingSlowly(meanwhile: suspend (Shown) -> Unit): Shown {
        val s = shown()
        lock()
        val closed = CompletableDeferred<Unit>()
        s.recorder.last.closing = closed
        meanwhile(s)
        closed.complete(Unit)
        awaitUntil { !s.recorder.last.running && !exists(ChatTestTags.RECORDING) }
        return s
    }

    private fun ComposeUiTest.tapSend() = mic { down(center); up() }

    private fun ComposeUiTest.tapCancel() {
        onNodeWithTag(ChatTestTags.RECORDING_CANCEL, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun cancelAfterSendTakesNothingBack() = runComposeUiTest {
        val s = stoppingSlowly {
            tapSend()
            assertEquals(1, it.recorder.last.stops)
            tapCancel()
        }
        assertEquals(0, s.recorder.last.cancels, "the file of a recording being sent is deleted")
        awaitUntil { s.state.thread.pending.count { it.voice != null } == 1 }
        assertNull(s.state.voiceDraft)
    }

    @Test
    fun cancelAfterEditTakesNothingBack() = runComposeUiTest {
        val s = stoppingSlowly {
            tapEdit()
            assertEquals(1, it.recorder.last.stops, "the microphone is still on")
            tapCancel()
        }
        assertKept(s)
    }

    @Test
    fun anEditOpenedWhileARecordingIsBeingSentStaysAnEdit() = runComposeUiTest {
        val s = stoppingSlowly {
            tapSend()
            tapEdit()
            assertInSight(it)
        }
        assertEquals(1 to 0, s.recorder.last.stops to s.recorder.last.cancels)
        awaitUntil { s.sentVoices().size == 1 }
        awaitIdle()
        assertEquals(1, s.state.thread.pending.count { it.voice != null }, "the recording leaves once")
        assertNull(s.state.voiceDraft)
        assertEquals("c2-m35" to "c2 line 35", s.state.editing to s.state.composer)
        assertTrue(exists(ChatTestTags.EDIT_STRIP))
    }

    @Test
    fun sendAfterEditLeavesTheRecordingToTheDraft() = runComposeUiTest {
        val s = stoppingSlowly {
            tapEdit()
            tapSend()
        }
        assertKept(s)
        assertEquals(1, s.recorder.last.stops)
    }

    @Test
    fun aCancelledRecordingIsInSightUntilItsMicrophoneIsOffAndTheNextOneStarts() = runComposeUiTest {
        val s = stoppingSlowly {
            tapCancel()
            assertEquals(1, it.recorder.last.cancels)
            assertTrue(exists(ChatTestTags.RECORDING), "the microphone is on and nothing shows it")
            tapSend()
            assertEquals(1, it.recorder.recordings.size)
        }
        lock()
        assertEquals(2, s.recorder.recordings.size)
        assertTrue(s.recorder.last.running)
        assertNull(s.state.voiceDraft)
        assertEquals(emptyList(), s.sentVoices())
    }

    @Test
    fun aThreadLeftWhileItsRecordingStopsKeepsNoDeletedDraft() = runComposeUiTest {
        val s = stoppingSlowly {
            tapEdit()
            it.open = false
            waitForIdle()
            assertEquals(1, it.recorder.last.cancels)
        }
        awaitIdle()
        assertEquals(0, s.intents.all.count { it is ThreadIntent.StageVoice }, "a deleted file is kept as the draft")
    }

    @Test
    fun anEditWhileTheMicrophoneOpensStopsTheRecordingAndKeepsIt() = runComposeUiTest {
        val opened = CompletableDeferred<Unit>()
        val s = shown(recorder = FakeRecorder().also { it.opening = opened })
        mic { down(center) }
        s.presenter.dispatch(ThreadIntent.StartEdit("c2-m35"))
        awaitUntil { exists(ChatTestTags.EDIT_STRIP) }
        assertTrue(s.recorder.recordings.isEmpty())
        opened.complete(Unit)
        awaitUntil { s.recorder.recordings.isNotEmpty() }
        assertKept(s)
    }

    /** The whole brick with nothing special about it: a recording starts, stays, is sent by its button. */
    private suspend fun ComposeUiTest.sentFromTheBrick(width: WidthClass, input: StapelInput) {
        val recorder = FakeRecorder()
        val h = ChatHost(this, brick = ChatBrick(), recorder = recorder, input = input).also { host = it; it.width = width; it.start() }
        h.open("c2")
        awaitUntil { h.exists(ChatTestTags.MIC) }
        if (input == StapelInput.Touch) lock() else mic { click() }
        awaitIdle()
        assertTrue(h.exists(ChatTestTags.RECORDING_CANCEL), "nothing records")
        assertTrue(recorder.last.running, "the recording ended by itself")
        tapSend()
        awaitUntil { onAllNodes(sentVoice, useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        assertEquals(1 to 0, recorder.last.stops to recorder.last.cancels)
        assertEquals(1, recorder.recordings.size)
        assertFalse(h.exists(ChatTestTags.RECORDING) || h.exists(ChatTestTags.VOICE_DRAFT))
    }

    /** A voice of the outbox in the thread. */
    private val sentVoice = SemanticsMatcher("a sent voice") {
        val tag = it.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
        tag.startsWith(ChatTestTags.voice(pendingVoiceId("cid-"))) && tag.endsWith(".play")
    }

    @Test
    fun aPlainRecordingOnAPhoneIsLockedAndSent() = runComposeUiTest { sentFromTheBrick(WidthClass.Phone, StapelInput.Touch) }

    @Test
    fun aPlainRecordingBesideTheListIsLockedAndSent() = runComposeUiTest { sentFromTheBrick(WidthClass.Tablet, StapelInput.Touch) }

    @Test
    fun aPlainRecordingUnderAPointerIsClickedAndSent() = runComposeUiTest { sentFromTheBrick(WidthClass.Tablet, StapelInput.Pointer) }

    private suspend fun ComposeUiTest.keptUnderADialog(width: WidthClass) {
        val recorder = FakeRecorder()
        val h = ChatHost(this, brick = ChatBrick(), recorder = recorder, signIn = true, input = StapelInput.Touch).also { host = it; it.width = width; it.start() }
        h.open("c2")
        awaitUntil { h.exists(ChatTestTags.MIC) && h.exists(ChatTestTags.bubble("c2-m40")) }
        lock()
        onNode(hasTestTag(ChatTestTags.bubble("c2-m40"))).performTouchInput { longClick() }
        awaitUntil { h.exists(ChatTestTags.MENU_REPLY) }
        assertEquals(0, recorder.last.stops + recorder.last.cancels, "the message menu ends the recording")
        onNode(hasTestTag(ChatTestTags.MENU_REPLY)).performClick()
        waitForIdle()
        assertTrue(h.exists(ChatTestTags.RECORDING))
        runOnIdle { h.navigator.navigate(TestDialogRoute) }
        awaitUntil { h.exists("dialog") }
        assertEquals(1 to 0, recorder.last.stops to recorder.last.cancels, "the microphone is on under the dialog")
        runOnIdle { h.navigator.back() }
        awaitUntil { h.exists(ChatTestTags.VOICE_DRAFT) }
    }

    @Test
    fun aDialogOverTheThreadStopsTheRecordingAndKeepsIt() = runComposeUiTest { keptUnderADialog(WidthClass.Phone) }

    @Test
    fun besideTheListTheRecordingGoesOnUntilADialogCoversIt() = runComposeUiTest { keptUnderADialog(WidthClass.Tablet) }

    @Test
    fun onlyWhatLiesOverTheThreadCoversIt() {
        val thread = StackEntry("thread", ChatRoute("c2"))
        val list = StackEntry("list", ChatRoute())
        val over = StackEntry("over", TestDialogRoute)
        assertFalse(PaneLayout(false, listOf(list), listOf(thread), emptyList()).covers(thread))
        assertFalse(PaneLayout(true, listOf(thread), listOf(list), emptyList()).covers(thread), "a pane beside the thread covers it")
        assertFalse(PaneLayout(false, listOf(list), emptyList(), listOf(over)).covers(thread), "a thread that left is covered")
        assertFalse(PaneLayout(false, listOf(list), emptyList(), listOf(over, thread)).covers(thread))
        assertTrue(PaneLayout(false, listOf(list), listOf(thread), listOf(over)).covers(thread))
        assertTrue(PaneLayout(true, listOf(thread), listOf(list), listOf(over)).covers(thread))
        assertTrue(PaneLayout(false, listOf(list), emptyList(), listOf(thread, over)).covers(thread))
    }

    /** Counts how often the microphone opened. */
    private class CountingEngine : RecorderEngine {
        var starts = 0
        override val format: AudioFileFormat get() = AudioFileFormat.M4aAac

        override suspend fun start(target: AudioHandle): AudioFailure? {
            starts++
            return null
        }

        override fun level(): Float = 0f

        override suspend fun stop(): Boolean = true

        override suspend fun abort() = Unit
    }

    @Test
    fun aPermissionAnsweredInTheBackgroundLeavesAnIdleComposerThatRecordsAtOnce() = runComposeUiTest {
        val asked = CompletableDeferred<Unit>()
        val microphone = object : MicrophoneAccess {
            override suspend fun status(): MicPermission {
                asked.await()
                return MicPermission.Granted
            }

            override suspend fun request(): MicPermission = status()
        }
        val lifecycle = FakeAppLifecycle(AppPhase.Foreground)
        val engine = CountingEngine()
        val main = Dispatchers.Main.immediate
        val coordinator = AudioCoordinator(AudioFocus.Always, lifecycle, main)
        // No level sample while the test runs.
        val config = RecorderConfig(sampleInterval = 5.minutes)
        val recorder = EngineAudioRecorder(engine, microphone, coordinator, AudioStorage.memory("test"), Clock.System, IdGenerator { "voice" }, main, config)
        val voice = ChatVoiceState(VoicePhase.Idle, Duration.ZERO, Offset.Zero, false, null)
        try {
            harness {
                CompositionLocalProvider(LocalChatAudio provides ChatAudio(recorder = recorder)) { ThreadScreen(thread().copy(canRecord = true), {}, {}, voice = voice) }
            }
            waitForIdle()
            val slideUp: TouchInjectionScope.() -> Unit = {
                down(center)
                moveBy(Offset(0f, -90.dp.toPx()))
                up()
            }
            mic(slideUp)
            assertEquals(VoicePhase.Starting, voice.phase)
            lifecycle.set(AppPhase.Background)
            asked.complete(Unit)
            awaitUntil { voice.phase != VoicePhase.Starting }
            assertEquals(0, engine.starts, "the microphone opens out of sight")
            awaitUntil { voice.phase == VoicePhase.Idle }
            lifecycle.set(AppPhase.Foreground)
            waitForIdle()
            assertNull(voice.hint, "nothing is explained")
            assertFalse(exists(ChatTestTags.RECORDING))
            mic(slideUp)
            awaitUntil { exists(ChatTestTags.RECORDING_CANCEL) }
            assertEquals(1, engine.starts)
        } finally {
            recorder.close()
            coordinator.close()
        }
    }
}
