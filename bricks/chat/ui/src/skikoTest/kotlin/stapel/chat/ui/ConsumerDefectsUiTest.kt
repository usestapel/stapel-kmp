package stapel.chat.ui

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.api.error.ChatApiError
import stapel.chat.api.model.ConversationResponseKind
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.chat.thread.ThreadState
import stapel.result.ErrorEnvelope
import stapel.result.TransportFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ConsumerDefectsUiTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.says(text: String) =
        onAllNodes(hasText(text, substring = true), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun aRoomOfTwoIsDrawnAsARoomNotAsThePerson() = runComposeUiTest {
        val base = thread()
        val room = base.copy(
            thread = base.thread.copy(conversation = conversation(title = "Garage").copy(kind = ConversationResponseKind.Group)),
        )
        harness { ThreadScreen(room, {}, {}) }
        waitForIdle()
        assertTrue(says("Garage"))
        assertFalse(says("Online"), "no personal presence on a room")
        assertEquals("u-me", room.viewer)
    }

    @Test
    fun aFailedFirstLoadOffersARetryAndNamesNobody() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val failed = ThreadViewState(
            thread = ThreadState("c1", error = ChatApiError.Transport(TransportFailure.ServerFault(ErrorEnvelope.synthesized(500)))),
            items = emptyList(),
            viewer = ME,
        )
        val h = harness { ThreadScreen(failed, intents.sink, {}) }
        eachSkinAndLocale(h) { skin, locale ->
            assertTrue(says(if (locale == "ru") "Переписка" else "Conversation"), "$skin/$locale: a neutral title")
            assertFalse(says(if (locale == "ru") "Имя недоступно" else "Name unavailable"), "$skin/$locale")
            assertTrue(exists(ChatTestTags.THREAD_ERROR), "$skin/$locale")
        }
        h.locale = "en"
        waitForIdle()
        onNode(hasText("Try again")).performClick()
        waitForIdle()
        assertEquals(listOf<ThreadIntent>(ThreadIntent.Reload), intents.all)
    }

    @Test
    fun aFailedFirstLoadIsTitledWithTheListsRow() = runComposeUiTest {
        val base = thread()
        val failed = base.copy(
            thread = base.thread.copy(
                messages = emptyList(), shown = false,
                error = ChatApiError.Transport(TransportFailure.ServerFault(ErrorEnvelope.synthesized(500))),
            ),
            items = emptyList(),
        )
        val h = harness { ThreadScreen(failed, {}, {}) }
        eachSkinAndLocale(h) { skin, locale ->
            assertTrue(says("Ana Lima"), "$skin/$locale")
            assertTrue(exists(ChatTestTags.HEADER_AVATAR), "$skin/$locale")
            assertTrue(exists(ChatTestTags.THREAD_ERROR), "$skin/$locale")
            assertFalse(says(if (locale == "ru") "в сети" else "Online"), "$skin/$locale: the list's presence may be old")
        }
    }

    @Test
    fun theComposerCountsNearTheLimitAndRefusesOverIt() = runComposeUiTest {
        val h = harness { ThreadScreen(thread().copy(composer = "a".repeat(10), maxBodyLength = 100), {}, {}) }
        waitForIdle()
        assertFalse(exists(ChatTestTags.LENGTH_COUNTER), "well under the limit")
        h.content = { ThreadScreen(thread().copy(composer = "a".repeat(95), maxBodyLength = 100), {}, {}) }
        waitForIdle()
        assertTrue(says("95 / 100"))
        h.content = { ThreadScreen(thread().copy(composer = "a".repeat(101), maxBodyLength = 100), {}, {}) }
        waitForIdle()
        assertTrue(exists(ChatTestTags.TOO_LONG) && says("101 of 100"))
        assertTrue(says("a".repeat(101)), "the text is not cut")
    }
}
