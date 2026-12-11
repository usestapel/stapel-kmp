package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.model.ChatMessage
import stapel.chat.presentation.ThreadIntent
import stapel.chat.model.ThreadAccess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The app's own actions in the message menu: both skins, own and other messages, hidden, a closed room. */
@OptIn(ExperimentalTestApi::class)
class MessageActionsTest {
    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.openMenuOf(id: String) {
        onNode(hasTestTag(ChatTestTags.bubble(id))).performTouchInput { longClick() }
        waitForIdle()
    }

    @Test
    fun anAppActionIsInTheMenuOfOthersMessagesInBothSkinsAndRunsWithTheMessage() = runComposeUiTest {
        val chosen = mutableListOf<ChatMessage>()
        val report = ChatMessageAction("report", "Report", { chosen += it }, visible = { _, mine -> !mine })
        val h = harness {
            CompositionLocalProvider(LocalChatThreadSlots provides ChatThreadSlots(messageActions = listOf(report))) {
                ThreadScreen(thread(), {}, {})
            }
        }
        eachSkinAndLocale(h) { skin, locale ->
            openMenuOf("m2")
            assertFalse(exists(ChatTestTags.menuAction("report")), "$skin/$locale: not offered on the viewer's own message")
            onNode(hasTestTag(ChatTestTags.MENU_EDIT)).performClick()
            waitForIdle()
            openMenuOf("m1")
            assertTrue(exists(ChatTestTags.menuAction("report")), "$skin/$locale: offered on another person's message")
            onNode(hasTestTag(ChatTestTags.menuAction("report"))).performClick()
            waitForIdle()
            assertEquals("m1", chosen.last().id, "$skin/$locale")
        }
    }

    @Test
    fun anAppActionIsOfferedInAClosedRoomWhereReplyIsNot() = runComposeUiTest {
        val intents = Events<ThreadIntent>()
        val report = ChatMessageAction("report", "Report", {})
        val base = thread()
        val h = harness {
            CompositionLocalProvider(LocalChatThreadSlots provides ChatThreadSlots(messageActions = listOf(report))) {
                ThreadScreen(base.copy(thread = base.thread.copy(access = ThreadAccess.RoomClosed)), intents.sink, {})
            }
        }
        eachSkinAndLocale(h) { skin, locale ->
            openMenuOf("m1")
            assertTrue(exists(ChatTestTags.menuAction("report")), "$skin/$locale")
            assertFalse(exists(ChatTestTags.MENU_REPLY), "$skin/$locale: reply stays off")
            onNode(hasTestTag(ChatTestTags.menuAction("report"))).performClick()
            waitForIdle()
        }
    }

    @Test
    fun aHiddenMessageOffersAnAppActionOnlyWhenItsPredicateSaysSo() = runComposeUiTest {
        val hidden = message(1, ANA, "").copy(hidden = true)
        val byDefault = ChatMessageAction("a", "Default", {})
        val forHidden = ChatMessageAction("b", "For hidden", {}, visible = { m, _ -> m.hidden })
        harness {
            CompositionLocalProvider(LocalChatThreadSlots provides ChatThreadSlots(messageActions = listOf(byDefault, forHidden))) {
                ThreadScreen(thread(listOf(hidden)), {}, {})
            }
        }
        waitForIdle()
        openMenuOf("m1")
        assertFalse(exists(ChatTestTags.menuAction("a")), "the default skips a hidden message")
        assertTrue(exists(ChatTestTags.menuAction("b")))
    }
}
