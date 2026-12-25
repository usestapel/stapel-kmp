package stapel.chat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import stapel.chat.model.ThreadAccess
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.chat.model.OutboxEntry
import stapel.chat.presentation.ConversationListIntent
import stapel.chat.presentation.ConversationListState
import stapel.chat.presentation.ThreadIntent
import stapel.realtime.RealtimeDegradation
import stapel.realtime.RealtimeState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ScreensTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.hasTextAnywhere(text: String, substring: Boolean = false) =
        onAllNodes(hasText(text, substring = substring), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aRowOpensItsThreadAndAnUnknownPersonIsNeverShownAsAnId() = runComposeUiTest {
        val intents = Events<ConversationListIntent>()
        val state = ConversationListState(listOf(conversation("c1"), conversation("c2", peer = "u-stranger")), loading = false, viewer = ME)
        val h = harness { ConversationListScreen(state, intents.sink) }
        eachSkinAndLocale(h) { skin, locale ->
            assertFalse(hasTextAnywhere("u-stranger", substring = true), "$skin/$locale: an id on screen")
            assertFalse(hasTextAnywhere("chat.", substring = true), "$skin/$locale: an unresolved key")
        }
        h.locale = "en"
        waitForIdle()
        assertTrue(hasTextAnywhere("Name unavailable"))
        assertTrue(hasTextAnywhere("You: see you"), "the viewer's own last line is marked")
        onNode(hasTestTag(ChatTestTags.row("c1"))).performClick()
        waitForIdle()
        assertEquals(listOf<ConversationListIntent>(ConversationListIntent.Open("c1")), intents.all)
    }

    @Test
    fun aListThatNeverWentLiveSaysSoAndOffersReconnect() = runComposeUiTest {
        val intents = Events<ConversationListIntent>()
        val never = RealtimeState(degradation = RealtimeDegradation(RealtimeDegradation.Kind.NeverConnected, NOW, 3))
        harness { ConversationListScreen(ConversationListState(listOf(conversation()), loading = false, realtime = never, viewer = ME), intents.sink) }
        waitForIdle()
        assertTrue(exists(ChatTestTags.DEGRADED))
        onNode(hasText("Reconnect")).performClick()
        waitForIdle()
        assertEquals(listOf<ConversationListIntent>(ConversationListIntent.Reconnect), intents.all)
    }

    @Test
    fun theSendButtonExistsOnlyWithTextAndSends() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val h = harness { ThreadScreen(thread(), intents.sink, {}) }
        waitForIdle()
        assertFalse(exists(ChatTestTags.SEND), "no send button over an empty composer")
        onNode(hasTestTag(ChatTestTags.COMPOSER)).performTextInput("x")
        waitForIdle()
        assertTrue(ThreadIntent.ComposerChanged("x") in intents.all)
        h.content = { ThreadScreen(thread().copy(composer = "hi"), intents.sink, {}) }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.SEND)).performClick()
        waitForIdle()
        assertEquals(ThreadIntent.Send, intents.all.last())
    }

    @Test
    fun theMenuOffersEditAndDeleteOnlyOnOwnMessages() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        harness { ThreadScreen(thread(), intents.sink, {}) }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.bubble("m1"))).performTouchInput { longClick() }
        waitForIdle()
        assertTrue(exists(ChatTestTags.MENU_REPLY) && exists(ChatTestTags.MENU_COPY))
        assertFalse(exists(ChatTestTags.MENU_EDIT) || exists(ChatTestTags.MENU_DELETE), "another person's message")
        onNode(hasTestTag(ChatTestTags.MENU_REPLY)).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.bubble("m2"))).performTouchInput { longClick() }
        waitForIdle()
        assertTrue(exists(ChatTestTags.MENU_EDIT) && exists(ChatTestTags.MENU_DELETE))
        onNode(hasTestTag(ChatTestTags.MENU_EDIT)).performClick()
        waitForIdle()
        assertTrue(ThreadIntent.ReplyTo("m1") in intents.all)
        assertTrue(ThreadIntent.StartEdit("m2") in intents.all)
    }

    @Test
    fun theSwipeToReplyBoxCarriesAReplyActionForScreenReadersAndNoneWhereReplyIsOff() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val base = thread()
        var closed by mutableStateOf(false)
        harness { ThreadScreen(if (closed) base.copy(thread = base.thread.copy(access = ThreadAccess.RoomClosed)) else base, intents.sink, {}) }
        waitForIdle()
        val box = ChatTestTags.swipeReply("m1")
        onNode(hasTestTag(box)).assert(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        val label = onNode(hasTestTag(box)).fetchSemanticsNode().config[SemanticsActions.CustomActions].map { it.label }
        assertEquals(listOf("Reply"), label)
        val reply = onNode(hasTestTag(box)).fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        runOnIdle { assertTrue(reply.action()) }
        waitForIdle()
        assertEquals(listOf<ThreadIntent>(ThreadIntent.ReplyTo("m1")), intents.all.filterIsInstance<ThreadIntent.ReplyTo>())
        closed = true
        waitForIdle()
        assertFalse(exists(box), "no reply, no swipe box, no action")
    }

    @Test
    fun theListAsksForTheNextPageWhenItsEndIsNearAndOnlyWhileThereIsMore() = runComposeUiTest {
        val intents = Events<ConversationListIntent>()
        var more by mutableStateOf(true)
        harness {
            ConversationListScreen(ConversationListState(listOf(conversation("c1"), conversation("c2")), loading = false, viewer = ME, hasMore = more), intents.sink)
        }
        waitForIdle()
        assertTrue(ConversationListIntent.LoadMore in intents.all, "a short list is already at its end")
        intents.all.clear()
        more = false
        waitForIdle()
        assertFalse(ConversationListIntent.LoadMore in intents.all, "nothing more to ask")
    }

    @Test
    fun aRefusedSendOffersRetryAndDiscard() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val refused = OutboxEntry("p1", "c1", "late", createdAt = NOW, accountId = "me", failure = "error.400.chat_body_too_long")
        harness { ThreadScreen(thread(pending = listOf(refused, OutboxEntry("p2", "c1", "next", createdAt = NOW, accountId = "me"))), intents.sink, {}) }
        waitForIdle()
        assertFalse(exists(ChatTestTags.pendingFailed("p2")), "a waiting send has no error marker")
        onNode(hasTestTag(ChatTestTags.pendingFailed("p1"))).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.PENDING_RETRY)).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.pending("p1"))).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.PENDING_DISCARD)).performClick()
        waitForIdle()
        assertEquals(listOf(ThreadIntent.Retry("p1"), ThreadIntent.Discard("p1")), intents.all.filter { it is ThreadIntent.Retry || it is ThreadIntent.Discard })
    }

    @Test
    fun aWaitingSendSaysSoAndOffersRetryNowAndDiscard() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val waiting = OutboxEntry("p1", "c1", "late", createdAt = NOW, accountId = "me", attempts = 1, retryAt = NOW)
        val h = harness { ThreadScreen(thread(pending = listOf(waiting, OutboxEntry("p2", "c1", "next", createdAt = NOW, accountId = "me"))), intents.sink, {}) }
        eachSkinAndLocale(h) { skin, locale ->
            val words = if (locale == "ru") "Пока не отправлено. Отправим ещё раз." else "Not sent yet. It will be retried."
            assertTrue(hasTextAnywhere(words), "$skin $locale")
        }
        assertFalse(exists(ChatTestTags.pendingFailed("p1")), "waiting is not refused")
        assertFalse(exists(ChatTestTags.pendingWaiting("p2")), "a send in flight has no marker")
        onNode(hasTestTag(ChatTestTags.pendingWaiting("p1"))).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.PENDING_RETRY)).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.pending("p1"))).performClick()
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.PENDING_DISCARD)).performClick()
        waitForIdle()
        assertEquals(listOf(ThreadIntent.Retry("p1"), ThreadIntent.Discard("p1")), intents.all.filter { it is ThreadIntent.Retry || it is ThreadIntent.Discard })
    }

    @Test
    fun theStripAboveTheComposerNamesWhatIsAnsweredOrEditedAndCancels() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val h = harness { ThreadScreen(thread().copy(replyTo = "m1"), intents.sink, {}) }
        waitForIdle()
        assertTrue(exists(ChatTestTags.REPLY_STRIP))
        assertTrue(
            onAllNodes(hasText("Ana Lima") and hasAnyAncestor(hasTestTag(ChatTestTags.REPLY_STRIP)), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
            "the strip names the author answered",
        )
        onNode(hasTestTag(ChatTestTags.STRIP_CANCEL)).performClick()
        h.content = { ThreadScreen(thread().copy(editing = "m2", composer = "Hello Ana"), intents.sink, {}) }
        waitForIdle()
        assertTrue(exists(ChatTestTags.EDIT_STRIP))
        onNode(hasTestTag(ChatTestTags.STRIP_CANCEL)).performClick()
        waitForIdle()
        assertTrue(ThreadIntent.ReplyTo(null) in intents.all)
        assertTrue(ThreadIntent.StartEdit(null) in intents.all)
    }

    @Test
    fun aQuoteOfAMissingMessageSaysWhetherItIsEarlierOrGone() = runComposeUiTest {
        val messages = listOf(message(1, ANA, "Hi"), message(2, ME, "Yes", replyTo = "m0"))
        val h = harness { ThreadScreen(thread(messages, hasOlder = false), {}, {}) }
        waitForIdle()
        assertTrue(hasTextAnywhere("Message deleted"))
        h.content = { ThreadScreen(thread(messages, hasOlder = true), {}, {}) }
        waitForIdle()
        assertTrue(hasTextAnywhere("Earlier message"))
    }

    @Test
    fun theNewestVisibleMessageIsReportedViewed() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        harness { ThreadScreen(thread(), intents.sink, {}) }
        waitForIdle()
        assertEquals(ThreadIntent.Viewed(2), intents.all.filterIsInstance<ThreadIntent.Viewed>().last())
    }

    @Test
    fun bothScreensResolveEveryKeyAtDoubleTextInBothSkinsAndLocales() = runComposeUiTest {
        val h = harness { ThreadScreen(thread(pending = listOf(OutboxEntry("p", "c1", "x", createdAt = NOW, accountId = "me"))).copy(replyTo = "m1"), {}, {}) }
        h.fontScale = 2f
        eachSkinAndLocale(h) { skin, locale ->
            assertFalse(hasTextAnywhere("chat.", substring = true), "$skin/$locale thread: an unresolved key")
        }
        h.content = { ConversationListScreen(ConversationListState(listOf(conversation()), loading = false, viewer = ME), {}) }
        eachSkinAndLocale(h) { skin, locale ->
            assertFalse(hasTextAnywhere("chat.", substring = true), "$skin/$locale list: an unresolved key")
        }
    }

    @Test
    fun theMetaSitsInTheLastLineWhenItFitsAndUnderItWhenItDoesNot() = runComposeUiTest {
        val h = harness {
            Box(Modifier.width(300.dp)) {
                TextWithMeta("Hello there", messageTextStyle(), androidx.compose.ui.graphics.Color.Unspecified, fill = false, Modifier.testTag("block")) {
                    Box(Modifier.size(40.dp, 12.dp))
                }
            }
        }
        waitForIdle()
        val inline = onNode(hasTestTag("block")).fetchSemanticsNode().size.height
        h.content = {
            Box(Modifier.width(300.dp)) {
                TextWithMeta("Hello there", messageTextStyle(), androidx.compose.ui.graphics.Color.Unspecified, fill = false, Modifier.testTag("block")) {
                    Box(Modifier.size(250.dp, 12.dp))
                }
            }
        }
        waitForIdle()
        val below = onNode(hasTestTag("block")).fetchSemanticsNode().size.height
        val meta = 12 * density.density
        assertTrue(below >= inline + meta - 4 * density.density, "a meta that does not fit goes under the text ($inline → $below)")
        assertTrue(inline < 2 * 20 * density.density, "a short text and a small meta stay on one line ($inline)")
    }
}
