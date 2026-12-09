package stapel.chat.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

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
}
