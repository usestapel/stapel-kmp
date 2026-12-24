package stapel.chat.ui

import stapel.chat.api.model.ConversationResponseKind
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import stapel.chat.presentation.ThreadItem
import stapel.chat.presentation.ThreadViewState
import kotlin.test.Test
import kotlin.test.assertEquals

/** A group bubble's author line: the name, then the subtitle the app gives the person; the name alone without one. */
@OptIn(ExperimentalTestApi::class)
class AuthorSubtitleTest {
    private val bea = "u-bea"

    private val subtitled = object : ChatPeople {
        @Composable
        override fun person(userId: String): ChatPerson? = when (userId) {
            ANA -> ChatPerson("Ana Lima", subtitle = "unit 22")
            bea -> ChatPerson("Bea Ruiz")
            else -> null
        }
    }

    private fun groupThread(): ThreadViewState {
        val base = thread(listOf(message(1, ANA, "Hi all"), message(2, bea, "Hello"), message(3, ME, "Hey")))
        val room = base.thread.conversation!!.copy(kind = ConversationResponseKind.Group)
        return base.copy(
            thread = base.thread.copy(conversation = room),
            items = base.thread.messages.map { ThreadItem.Message(it, it.senderId == ME, false) },
        )
    }

    private fun ComposeUiTest.authorTexts(messageId: String): List<String> =
        onAllNodes(hasAnyAncestor(hasTestTag(ChatTestTags.author(messageId))), useUnmergedTree = true).fetchSemanticsNodes()
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    @Test
    fun theSubtitleFollowsTheNameAndIsLeftOutWhenThereIsNone() = runComposeUiTest {
        val h = harness {
            CompositionLocalProvider(LocalChatPeople provides subtitled) { ThreadScreen(groupThread(), {}, {}) }
        }
        eachSkinAndLocale(h) { _, _ ->
            assertEquals(listOf("Ana Lima", " · unit 22"), authorTexts("m1"))
            assertEquals(listOf("Bea Ruiz"), authorTexts("m2"))
            onNodeWithTag(ChatTestTags.author("m3"), useUnmergedTree = true).assertDoesNotExist()
        }
    }

    @Test
    fun aPersonWithoutSubtitleKeepsTheOldConstructor() {
        val person = ChatPerson("Ana Lima", null)
        kotlin.test.assertNull(person.subtitle)
    }
}
