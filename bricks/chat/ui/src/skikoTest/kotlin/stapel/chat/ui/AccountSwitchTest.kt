package stapel.chat.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.navigation.ExternalUris
import stapel.navigation.WidthClass
import stapel.result.ErrorCode
import stapel.result.ErrorEnvelope
import stapel.result.ErrorParams
import stapel.testing.FakeAnswer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** A screen that stays while another account takes over, and a link that names a message that is not there. */
@OptIn(ExperimentalTestApi::class)
class AccountSwitchTest {
    private var host: ChatHost? = null

    @AfterTest
    fun tearDown() {
        host?.close()
    }

    private fun ComposeUiTest.composer() = onNode(hasTestTag(ChatTestTags.COMPOSER) and hasSetTextAction(), useUnmergedTree = true)

    private fun ComposeUiTest.written() =
        composer().fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    @Test
    fun theNextAccountOnTheSameThreadStartsWithAnEmptyComposerAndCanType() = runComposeUiTest {
        val h = ChatHost(this).also { host = it; it.width = WidthClass.Phone; it.start() }
        h.open("c2")
        composer().performTextInput("from the first account")
        waitForIdle()

        h.switchTo("u-second")
        awaitUntil(5_000) { written() == "" }
        h.awaitThread("c2")
        composer().performTextInput("from the second")
        waitForIdle()
        assertEquals("from the second", written())

        // Left and opened again, the thread gives the second account its own draft back.
        h.systemBack()
        h.open("c2")
        assertEquals("from the second", written())
    }

    @Test
    fun aLinkToAMessageThatIsNotThereSaysSo() = runComposeUiTest {
        val h = ChatHost(this).also { host = it; it.width = WidthClass.Phone }
        h.api.on("chat_api_v1_conversations_messages_retrieve") {
            FakeAnswer.Refusal(ErrorEnvelope(ErrorCode("error.404.chat_message_not_found"), 404, ErrorParams(emptyMap()), serverText = "no"))
        }
        h.start(stapel.navigation.DeepLinkConfig(schemes = setOf("demo"), hosts = setOf("demo.example")))
        ExternalUris.offer("/chat/c2?message=gone")
        awaitUntil(10_000) { h.showsText("Message not found") }
    }
}
