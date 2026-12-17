package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ConversationListIntent
import stapel.chat.presentation.ConversationListState
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.runtime.Analytics
import stapel.ui.LocalStapelAnalytics
import stapel.ui.LocalStapelImagePicker
import stapel.ui.LocalStapelImages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the chat screens record, with the real screens under the skin and a recording analytics: the whole
 * ordered list is compared, so a duplicate (an event recorded by a spec and its handler, a gesture
 * recorded twice) or a missing outcome fails it, and a scroll or a keystroke must add nothing.
 */
@OptIn(ExperimentalTestApi::class)
class ChatEventsTest {
    private class Recorder : Analytics {
        val tracked = mutableListOf<Pair<String, Map<String, String>>>()
        override fun track(event: String, props: Map<String, String>) {
            tracked += event to props
        }
        override fun page(name: String, props: Map<String, String>) {}
        override fun identify(userHash: String?) {}

        fun take(): List<Pair<String, Map<String, String>>> = tracked.toList().also { tracked.clear() }
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.tap(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.press(tag: String) {
        onNodeWithTag(tag).performTouchInput { longClick() }
        waitForIdle()
    }

    private fun e(name: String, vararg props: Pair<String, String>) = name to mapOf(*props)

    /** A thread whose presenter is the test: it applies the intents the way the real one would. */
    private class Thread(base: ThreadViewState) {
        var state by mutableStateOf(base)
        val intents = mutableListOf<ThreadIntent>()
        val sink: (ThreadIntent) -> Unit = { intent ->
            intents += intent
            when (intent) {
                is ThreadIntent.ComposerChanged -> state = state.copy(composer = intent.text)
                is ThreadIntent.ReplyTo -> state = state.copy(replyTo = intent.messageId)
                is ThreadIntent.StartEdit -> state = state.copy(editing = intent.messageId, composer = if (intent.messageId == null) "" else "Hello Ana")
                ThreadIntent.Send -> state = state.copy(composer = "", replyTo = null, editing = null)
                else -> Unit
            }
        }
    }

    @Test
    fun theThreadRecordsEachCommittedInteractionOnceAndNothingElse() = runComposeUiTest {
        val r = Recorder()
        val refused = OutboxEntry("p1", "c1", "late", createdAt = NOW, failure = "error.400.chat_body_too_long")
        val quoting = message(3, ANA, "Quoting", replyTo = "m1")
        val t = Thread(thread(listOf(message(1, ANA, "Hi there"), message(2, ME, "Hello Ana"), quoting), pending = listOf(refused)))
        harness { CompositionLocalProvider(LocalStapelAnalytics provides r) { ThreadScreen(t.state, t.sink, {}) } }
        waitForIdle()

        // Scrolling and typing are not decisions.
        onNodeWithTag(ChatTestTags.THREAD).performTouchInput { swipeUp() }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.COMPOSER) and hasSetTextAction(), useUnmergedTree = true).performTextInput("hello")
        waitForIdle()
        assertEquals(emptyList(), r.take(), "a scroll and typing record nothing")

        tap(ChatTestTags.SEND)
        assertEquals(listOf(e("chat.message.sent", "content" to "text", "reply" to "false")), r.take())

        press(ChatTestTags.bubble("m1"))
        tap(ChatTestTags.MENU_REPLY)
        tap(ChatTestTags.STRIP_CANCEL)
        assertEquals(
            listOf(
                e("chat.message.menu_opened", "target" to "message", "via" to "long_press"),
                e("chat.message.reply_started", "via" to "menu", "kind" to "click"),
                e("chat.message.reply_cancelled"),
            ),
            r.take(),
        )

        onNodeWithTag(ChatTestTags.bubble("m1")).performTouchInput { doubleClick() }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.COMPOSER) and hasSetTextAction(), useUnmergedTree = true).performTextInput("answer")
        waitForIdle()
        tap(ChatTestTags.SEND)
        assertEquals(
            listOf(e("chat.message.reply_started", "via" to "double_tap"), e("chat.message.sent", "content" to "text", "reply" to "true")),
            r.take(),
        )

        onNodeWithTag(ChatTestTags.swipeReply("m1")).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(-10.dp.toPx(), 0f)) }
            up()
        }
        waitForIdle()
        tap(ChatTestTags.STRIP_CANCEL)
        assertEquals(listOf(e("chat.message.reply_started", "via" to "swipe"), e("chat.message.reply_cancelled")), r.take())

        press(ChatTestTags.bubble("m2"))
        tap(ChatTestTags.MENU_EDIT)
        tap(ChatTestTags.STRIP_CANCEL)
        press(ChatTestTags.bubble("m2"))
        tap(ChatTestTags.MENU_EDIT)
        tap(ChatTestTags.SEND)
        press(ChatTestTags.bubble("m2"))
        tap(ChatTestTags.MENU_DELETE)
        assertEquals(
            listOf(
                e("chat.message.menu_opened", "target" to "message", "via" to "long_press"),
                e("chat.message.edit_started", "kind" to "click"),
                e("chat.message.edit_cancelled"),
                e("chat.message.menu_opened", "target" to "message", "via" to "long_press"),
                e("chat.message.edit_started", "kind" to "click"),
                e("chat.message.edit_saved"),
                e("chat.message.menu_opened", "target" to "message", "via" to "long_press"),
                e("chat.message.deleted", "kind" to "click"),
            ),
            r.take(),
        )

        tap(ChatTestTags.quote("m3"))
        assertEquals(listOf(e("chat.quote.tapped")), r.take())

        tap(ChatTestTags.pendingFailed("p1"))
        tap(ChatTestTags.PENDING_RETRY)
        tap(ChatTestTags.pending("p1"))
        tap(ChatTestTags.PENDING_DISCARD)
        assertEquals(
            listOf(
                e("chat.message.menu_opened", "target" to "failed_send", "via" to "tap"),
                e("chat.message.retried", "kind" to "click"),
                e("chat.message.menu_opened", "target" to "failed_send", "via" to "tap"),
                e("chat.message.discarded", "kind" to "click"),
            ),
            r.take(),
        )
        assertTrue(t.intents.any { it is ThreadIntent.Retry } && t.intents.any { it is ThreadIntent.Discard })
    }

    @Test
    fun theLatestButtonRecordsItsTapWithTheUnreadCount() = runComposeUiTest {
        val r = Recorder()
        val many = (1L..40L).map { message(it, if (it % 3 == 0L) ME else ANA, "line $it") }
        harness { CompositionLocalProvider(LocalStapelAnalytics provides r) { ThreadScreen(thread(many), {}, {}) } }
        waitForIdle()
        onNodeWithTag(ChatTestTags.THREAD).performScrollToIndex(25)
        waitForIdle()
        assertEquals(emptyList(), r.take(), "scrolling a long thread records nothing")
        tap(ChatTestTags.LATEST)
        assertEquals(listOf(e("chat.thread.latest_tapped", "unread" to "0")), r.take())
    }

    @Test
    fun picturesRecordTheirOpeningTheStagedOnesTheirActionsAndTheAttachButtonItsTap() = runComposeUiTest {
        val r = Recorder()
        val photo = message(1, ANA, "").copy(attachments = listOf(attachment(1)))
        val t = Thread(thread(listOf(photo, message(2, ME, "caption"))).copy(canAttach = true, staged = listOf(staged(7, stapel.chat.upload.StagePhase.Done("image/a", "image")))))
        harness {
            CompositionLocalProvider(LocalStapelAnalytics provides r, LocalStapelImagePicker provides OnePicker(), LocalStapelImages provides Loaded) {
                ThreadScreen(t.state, t.sink, {})
            }
        }
        waitForIdle()
        tap(ChatTestTags.ATTACH)
        tap(ChatTestTags.stagedRemove(7))
        assertEquals(listOf(e("chat.attachment.picker_opened"), e("chat.attachment.removed")), r.take())
        tap(ChatTestTags.picture("m1", 0))
        assertEquals(listOf(e("chat.photo.opened", "pending" to "false")), r.take())
        assertTrue(exists(ChatTestTags.VIEWER))
    }

    @Test
    fun theListRecordsAnOpenedRowAndAPullButNotAScroll() = runComposeUiTest {
        val r = Recorder()
        val intents = mutableListOf<ConversationListIntent>()
        harness {
            CompositionLocalProvider(LocalStapelAnalytics provides r) {
                ConversationListScreen(ConversationListState(listOf(conversation(), conversation("c2", title = "Group")), loading = false, viewer = ME), { intents += it })
            }
        }
        waitForIdle()
        onNodeWithTag(ChatTestTags.LIST_ROWS).performTouchInput { swipeUp() }
        waitForIdle()
        assertEquals(emptyList(), r.take(), "a scroll records nothing")
        tap(ChatTestTags.row("c1"))
        assertEquals(listOf(e("chat.conversation.opened", "conversation" to "direct", "kind" to "click")), r.take())
        assertEquals(listOf(ConversationListIntent.Open("c1")), intents.filterIsInstance<ConversationListIntent.Open>())
    }

    @Test
    fun aVoiceDragThatIsCancelledRecordsTheCancelNotASend() = runComposeUiTest {
        val r = Recorder()
        val recorder = FakeRecorder()
        val t = Thread(thread().copy(canRecord = true))
        harness {
            CompositionLocalProvider(LocalStapelAnalytics provides r, LocalChatAudio provides ChatAudio(recorder = recorder)) {
                ThreadScreen(t.state, t.sink, {})
            }
        }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { moveBy(Offset(-100.dp.toPx(), 0f)) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { up() }
        waitForIdle()
        assertEquals(
            listOf(e("chat.voice.record_started", "mode" to "hold"), e("chat.voice.record_cancelled", "via" to "slide")),
            r.take(),
        )
        assertTrue(t.intents.none { it is ThreadIntent.SendVoice })

        // Hold and release sends; a slide up locks and the docked button sends; Cancel of a locked one cancels.
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { up() }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { moveBy(Offset(0f, -100.dp.toPx())) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { up() }
        waitForIdle()
        tap(ChatTestTags.MIC)
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { down(center) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { moveBy(Offset(0f, -100.dp.toPx())) }
        waitForIdle()
        onNodeWithTag(ChatTestTags.MIC, useUnmergedTree = true).performTouchInput { up() }
        waitForIdle()
        tap(ChatTestTags.RECORDING_CANCEL)
        assertEquals(
            listOf(
                e("chat.voice.record_started", "mode" to "hold"),
                e("chat.voice.sent", "via" to "hold"),
                e("chat.voice.record_started", "mode" to "hold"),
                e("chat.voice.record_locked"),
                e("chat.voice.sent", "via" to "locked"),
                e("chat.voice.record_started", "mode" to "hold"),
                e("chat.voice.record_locked"),
                e("chat.voice.record_cancelled", "via" to "button"),
            ),
            r.take(),
        )
        assertEquals(2, t.intents.count { it is ThreadIntent.SendVoice })
    }

    @Test
    fun aPlayedVoiceRecordsPlayPauseSpeedAndSeekOnce() = runComposeUiTest {
        val r = Recorder()
        val voice = stapel.chat.api.model.AttachmentResponse(key = "audio/h1", type = "audio", href = "https://cdn.test/v1.m4a", durationMs = 10_000)
        val state = thread(listOf(message(1, ANA, "").copy(attachments = listOf(voice))))
        harness {
            CompositionLocalProvider(LocalStapelAnalytics provides r, LocalChatAudio provides ChatAudio(players = FakePlayers())) {
                ThreadScreen(state, {}, {})
            }
        }
        waitForIdle()
        val play = ChatTestTags.voicePlay("m:m1#0")
        tap(play)
        tap(ChatTestTags.voiceSpeed("m:m1#0"))
        onNodeWithTag(ChatTestTags.voiceWave("m:m1#0"), useUnmergedTree = true).performTouchInput { click(centerRight - Offset(4f, 0f)) }
        waitForIdle()
        tap(play)
        assertEquals(
            listOf(
                e("chat.voice.played", "retry" to "false"),
                e("chat.voice.speed_changed", "speed" to "1.5"),
                e("chat.voice.sought", "via" to "gesture"),
                e("chat.voice.paused"),
            ),
            r.take(),
        )
    }
}
