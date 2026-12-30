package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ClipboardManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import stapel.chat.api.error.ChatErrorCatalog
import stapel.chat.api.model.ConversationResponseState
import stapel.chat.api.model.LastMessageResponsePreviewReason
import stapel.chat.presentation.ConversationListState
import stapel.chat.model.ChatKickReason
import stapel.chat.model.OutboxEntry
import stapel.chat.model.SendRefusal
import stapel.chat.model.ThreadAccess
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.result.ErrorCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the send endpoint answers with, by its generated `CreateConversationsMessagesError`. */
private val SEND_CODES = setOf(
    "error.400.chat_attachments_disabled", "error.400.chat_body_too_long", "error.400.chat_empty_message", "error.400.chat_invalid_attachment",
    "error.400.chat_invalid_reply", "error.400.chat_unknown_attachment_type", "error.403.chat_attachment_not_owned", "error.403.chat_not_participant",
    "error.403.chat_room_closed", "error.403.chat_send_refused", "error.403.chat_write_forbidden", "error.404.chat_conversation_not_found",
    "error.503.chat_access_unavailable", "error.503.chat_blocks_unavailable",
)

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
        val closed = OutboxEntry("p1", "c1", "late", createdAt = NOW, accountId = "me", failure = SendRefusal.REST_ROOM_CLOSED)
        val forbidden = OutboxEntry("p2", "c1", "no", createdAt = NOW, accountId = "me", failure = "write_forbidden")
        val other = OutboxEntry("p3", "c1", "long", createdAt = NOW, accountId = "me", failure = "error.400.chat_body_too_long")
        val h = harness { ThreadScreen(thread(pending = listOf(closed, forbidden, other)), {}, {}) }
        h.locale = "ru"
        waitForIdle()
        assertTrue(hasTextAnywhere("Не отправлено: тема закрыта."))
        assertTrue(hasTextAnywhere("Не отправлено: вы не можете писать в этом разговоре."))
        assertTrue(exists(ChatTestTags.pendingReason("p1")) && exists(ChatTestTags.pendingReason("p2")))
        assertTrue(exists(ChatTestTags.pendingReason("p3")))
        assertTrue(hasTextAnywhere("Сообщение слишком длинное."), "the contract's code, in the reader's language")
        assertFalse(hasTextAnywhere("Message body exceeds the maximum allowed length"))
    }

    @Test
    fun everyRefusedSendShowsAReasonAndAnUnknownOneTheNeutralLine() = runComposeUiTest {
        fun refused(id: String, code: String, params: Map<String, String> = emptyMap()) =
            OutboxEntry(id, "c1", "b $id", createdAt = NOW, accountId = "me", failure = code, failureParams = params)
        var pending by mutableStateOf(emptyList<OutboxEntry>())
        harness { ThreadScreen(thread(pending = pending), {}, {}) }
        assertTrue(SEND_CODES.all { ChatErrorCatalog.spec(ErrorCode(it)) != null }, "every code of the send is in the catalog")
        val socket = listOf(
            "attachment_not_owned", "attachments_disabled", "empty", "invalid_attachment", "invalid_reply", "not_found", "room_closed",
            "send_refused", "too_long", "unauthorized", "unknown_attachment_type", "write_forbidden",
        )
        val neutral = "Not sent. Try again or delete the message."
        for (code in SEND_CODES + socket) {
            pending = listOf(refused("p", code))
            waitForIdle()
            assertTrue(exists(ChatTestTags.pendingReason("p")), code)
            assertFalse(hasTextAnywhere(neutral), code)
        }
        for (code in listOf("error.400.from_a_newer_server", "from_a_newer_server", "unknown")) {
            pending = listOf(refused("p", code))
            waitForIdle()
            assertTrue(hasTextAnywhere(neutral), "$code has no text, or lacks what its text names")
            assertFalse(hasTextAnywhere(code), "a code is not a sentence")
        }
    }

    @Test
    fun aRefusedAttachmentIsNumberedFromOneAndAsksForAnotherUpload() = runComposeUiTest {
        fun refused(code: String, params: Map<String, String>) =
            OutboxEntry("p", "c1", "b", createdAt = NOW, accountId = "me", failure = code, failureParams = params)
        var pending by mutableStateOf(listOf(refused("error.403.chat_attachment_not_owned", mapOf("index" to "0"))))
        val h = harness { ThreadScreen(thread(pending = pending), {}, {}) }
        waitForIdle()
        assertTrue(hasTextAnywhere("Not sent: attachment 1 can't be used any more. Upload the file again."))
        h.locale = "ru"
        waitForIdle()
        assertTrue(hasTextAnywhere("Не отправлено: вложение 1 больше нельзя использовать. Загрузите файл ещё раз."))
        h.locale = "en"
        // The socket names no attachment.
        pending = listOf(refused("attachment_not_owned", emptyMap()))
        waitForIdle()
        assertTrue(hasTextAnywhere("Not sent: an attachment can't be used any more. Upload the file again."))
    }

    @Suppress("DEPRECATION") // the thread writes through the common clipboard API
    @Test
    fun theTextOfAMessageNotSentCanBeCopiedBeforeItIsDeleted() = runComposeUiTest {
        val copied = mutableListOf<String>()
        val clipboard = object : ClipboardManager {
            override fun setText(annotatedString: AnnotatedString) { copied += annotatedString.text }
            override fun getText(): AnnotatedString? = null
        }
        fun refused(body: String) = OutboxEntry("p", "c1", body, createdAt = NOW, accountId = "me", failure = "error.403.chat_attachment_not_owned")
        var pending by mutableStateOf(listOf(refused("a long story")))
        harness {
            CompositionLocalProvider(LocalClipboardManager provides clipboard) { ThreadScreen(thread(pending = pending), {}, {}) }
        }
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.pendingFailed("p")), useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(exists(ChatTestTags.PENDING_CHOOSE_AGAIN) && exists(ChatTestTags.PENDING_DISCARD))
        assertFalse(exists(ChatTestTags.PENDING_RETRY), "sent as it is it can only be refused again")
        onNode(hasTestTag(ChatTestTags.PENDING_COPY), useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf("a long story"), copied)
        pending = listOf(refused(""))
        waitForIdle()
        onNode(hasTestTag(ChatTestTags.pendingFailed("p")), useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(exists(ChatTestTags.PENDING_CHOOSE_AGAIN))
        assertFalse(exists(ChatTestTags.PENDING_COPY), "no text, nothing to copy")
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
