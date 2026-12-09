package stapel.chat.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.model.LastMessageResponsePreviewReason
import stapel.chat.presentation.ConversationListState
import stapel.chat.model.ChatKickReason
import stapel.chat.model.OutboxEntry
import stapel.chat.model.SendRefusal
import stapel.chat.model.ThreadAccess
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The screens' side of moderation and room lifecycle: placeholders, read-only threads, refusals, the end. */
@OptIn(ExperimentalTestApi::class)
class ModerationScreensTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.hasTextAnywhere(text: String) = onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ThreadViewState.withAccess(access: ThreadAccess) = copy(thread = thread.copy(access = access))

    @Test
    fun aHiddenMessageIsAPlaceholderWithNoActionsAndItsQuoteSaysSoToo() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val hidden = message(1, ANA, "").copy(hidden = true)
        harness { ThreadScreen(thread(listOf(hidden, message(2, ME, "What was it?", replyTo = "m1"))), intents.sink, {}) }
        waitForIdle()
        val placeholder = "Message hidden by a moderator"
        assertEquals(2, onAllNodes(hasText(placeholder), useUnmergedTree = true).fetchSemanticsNodes().size, "the bubble and the quote")
        onNode(hasTestTag(ChatTestTags.bubble("m1"))).performTouchInput { longClick() }
        waitForIdle()
        assertFalse(exists(ChatTestTags.MENU_REPLY) || exists(ChatTestTags.MENU_COPY) || exists(ChatTestTags.MENU_EDIT), "nothing to reply to, copy or edit")
        assertTrue(intents.all.none { it is ThreadIntent.ReplyTo })
    }

    @Test
    fun aReadOnlyThreadReplacesTheComposerWithItsReason() = runComposeUiTest {
        var access by mutableStateOf<ThreadAccess>(ThreadAccess.RoomClosed)
        val intents = Events<ThreadIntent>()
        val h = harness { ThreadScreen(thread().withAccess(access), intents.sink, {}) }
        eachSkinAndLocale(h) { skin, locale ->
            assertTrue(exists(ChatTestTags.READ_ONLY), "$skin/$locale")
            assertFalse(exists(ChatTestTags.COMPOSER), "$skin/$locale: no composer")
            assertFalse(hasTextAnywhere("chat.ui."), "$skin/$locale: an unresolved key")
        }
        h.locale = "en"
        waitForIdle()
        assertTrue(hasTextAnywhere("This topic is closed. You can read it, but nobody can write here."))
        onNode(hasTestTag(ChatTestTags.bubble("m2"))).performTouchInput { longClick() }
        waitForIdle()
        assertTrue(exists(ChatTestTags.MENU_COPY), "copying writes nothing")
        assertFalse(exists(ChatTestTags.MENU_REPLY) || exists(ChatTestTags.MENU_EDIT) || exists(ChatTestTags.MENU_DELETE))

        access = ThreadAccess.WriteForbidden
        waitForIdle()
        assertTrue(hasTextAnywhere("You can read this conversation but cannot write in it."))
        access = ThreadAccess.Ended(ChatKickReason.LeftConversation)
        waitForIdle()
        assertTrue(hasTextAnywhere("You left this conversation."))
        access = ThreadAccess.Writable
        waitForIdle()
        assertTrue(exists(ChatTestTags.COMPOSER))
        assertFalse(exists(ChatTestTags.READ_ONLY))
    }

    @Test
    fun aSendRefusedByTheRoomSaysWhyUnderItsBubble() = runComposeUiTest {
        val closed = OutboxEntry("p1", "c1", "late", createdAt = NOW, failure = SendRefusal.REST_ROOM_CLOSED)
        val forbidden = OutboxEntry("p2", "c1", "no", createdAt = NOW, failure = "write_forbidden")
        val other = OutboxEntry("p3", "c1", "long", createdAt = NOW, failure = "error.400.chat_body_too_long")
        val h = harness { ThreadScreen(thread(pending = listOf(closed, forbidden, other)), {}, {}) }
        h.locale = "ru"
        waitForIdle()
        assertTrue(hasTextAnywhere("Не отправлено: тема закрыта."))
        assertTrue(hasTextAnywhere("Не отправлено: вы не можете писать в этом разговоре."))
        assertTrue(exists(ChatTestTags.pendingReason("p1")) && exists(ChatTestTags.pendingReason("p2")))
        assertFalse(exists(ChatTestTags.pendingReason("p3")), "other refusals keep the marker and its menu only")
    }

    @Test
    fun revokedAccessIsATerminalStateWithNothingOfTheThread() = runComposeUiTest {
        val ended = thread().let { it.copy(thread = it.thread.copy(messages = emptyList(), conversation = null, access = ThreadAccess.Ended(ChatKickReason.AccessRevoked))) }
        harness { ThreadScreen(ended.copy(items = emptyList()), {}, {}) }
        waitForIdle()
        assertTrue(exists(ChatTestTags.ENDED))
        assertTrue(hasTextAnywhere("You no longer have access to this conversation."))
        assertFalse(exists(ChatTestTags.COMPOSER))
        assertFalse(exists(ChatTestTags.THREAD))
    }

    @Test
    fun aRowWhoseLastLineIsHiddenOrDeletedSaysSoNotAttachment() = runComposeUiTest {
        val base = conversation()
        val hidden = base.copy(lastMessage = base.lastMessage!!.copy(senderId = ANA, bodyPreview = null, previewReason = LastMessageResponsePreviewReason.Hidden))
        val deleted = base.copy(id = "c2", lastMessage = base.lastMessage!!.copy(senderId = ANA, bodyPreview = null, previewReason = LastMessageResponsePreviewReason.Deleted))
        val h = harness { ConversationListScreen(ConversationListState(listOf(hidden, deleted), loading = false, viewer = ME), {}) }
        h.locale = "en"
        waitForIdle()
        assertTrue(hasTextAnywhere("Message hidden by a moderator"))
        assertTrue(hasTextAnywhere("Message deleted"))
        assertFalse(hasTextAnywhere("Attachment"))
    }

    @Test
    fun theReadOnlyLineFollowsTheAccess() {
        assertNull(readOnlyKey(ThreadAccess.Writable))
        assertEquals(ChatUiStrings.ReadOnlyClosed, readOnlyKey(ThreadAccess.RoomClosed))
        assertEquals(ChatUiStrings.ReadOnlyForbidden, readOnlyKey(ThreadAccess.WriteForbidden))
        assertEquals(ChatStrings.TransportRevoked, readOnlyKey(ThreadAccess.Ended(ChatKickReason.AccessRevoked)))
        assertEquals(ChatUiStrings.EndedRemoved, readOnlyKey(ThreadAccess.Ended(ChatKickReason.RemovedFromConversation)))
        assertEquals(ChatUiStrings.EndedOther, readOnlyKey(ThreadAccess.Ended(ChatKickReason.Unknown("banned"))))
        assertEquals(ConversationResponseState.Closed, ConversationResponseState.of("closed"))
    }
}
