package stapel.chat.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The system lines the chat backend posts read in the viewer's language; an unknown marker stays generic. */
@OptIn(ExperimentalTestApi::class)
class SystemLinesTest {
    private fun system(seq: Long, body: String) = message(seq, ANA, body).copy(kind = "system", senderId = null)

    @Test
    fun closedAndReopenedRoomsReadInBothLanguagesAndAnUnknownMarkerStaysGeneric() = runComposeUiTest {
        val lines = listOf(
            system(1, "chat.room.closed:u-1"),
            system(2, "chat.room.reopened:u-1"),
            system(3, "chat.support.resolved"),
            system(4, "video.call.ended:188"),
        )
        val h = harness { ThreadScreen(thread(lines), {}, {}) }
        h.locale = "en"
        waitForIdle()
        onNodeWithText("The room was closed").assertExists()
        onNodeWithText("The room was reopened").assertExists()
        onNodeWithText("The request was resolved").assertExists()
        onNodeWithText("System message").assertExists()
        h.locale = "ru"
        waitForIdle()
        onNodeWithText("Комната закрыта").assertExists()
        onNodeWithText("Комната снова открыта").assertExists()
        onNodeWithText("Обращение решено").assertExists()
        onNodeWithText("Системное сообщение").assertExists()
    }

    @Test
    fun aSystemLineTheAppOpensIsAButtonAndTheOthersStayPlainText() = runComposeUiTest {
        val opened = mutableListOf<String>()
        val slots = ChatThreadSlots(
            systemText = { marker -> if (marker.startsWith("app.record.created:")) "Record ${marker.substringAfterLast(':')} created" else null },
            systemLineAction = { marker ->
                if (marker.startsWith("app.record.created:")) ({ opened += marker.split(':')[1] }) else null
            },
        )
        val lines = listOf(system(1, "app.record.created:rec-7:7"), system(2, "chat.room.closed:u-1"))
        harness { CompositionLocalProvider(LocalChatThreadSlots provides slots) { ThreadScreen(thread(lines), {}, {}) } }
        waitForIdle()
        val record = onNodeWithTag(ChatTestTags.systemLine("m1"), useUnmergedTree = true)
        assertEquals(Role.Button, record.fetchSemanticsNode().config.getOrNull(SemanticsProperties.Role))
        record.performClick()
        assertEquals(listOf("rec-7"), opened)
        onNodeWithText("Record 7 created", useUnmergedTree = true).assertExists()
        val closed = onNodeWithTag(ChatTestTags.systemLine("m2"), useUnmergedTree = true).fetchSemanticsNode()
        assertNull(closed.config.getOrNull(SemanticsProperties.Role), "a line the app does not open is not a button")
        assertNull(closed.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick))
    }

    @Test
    fun withoutTheSlotNoSystemLineIsTappable() = runComposeUiTest {
        harness { ThreadScreen(thread(listOf(system(1, "chat.room.closed:u-1"))), {}, {}) }
        waitForIdle()
        val line = onNodeWithTag(ChatTestTags.systemLine("m1"), useUnmergedTree = true).fetchSemanticsNode()
        assertNull(line.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick))
    }
}
