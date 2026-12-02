package stapel.chat.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import stapel.chat.presentation.ConversationListIntent
import stapel.chat.presentation.ConversationListState
import stapel.chat.presentation.ThreadIntent
import stapel.chat.presentation.ThreadViewState
import stapel.ui.StapelSnackbarHostState

/**
 * The screen table: every chat screen as a stateless composable of its presenter's state and
 * callbacks. A project replaces one screen by delegation and keeps every flow:
 *
 * ```kotlin
 * object MyScreens : ChatScreens by DefaultChatScreens {
 *     @Composable override fun ConversationList(state: ConversationListState, onIntent: (ConversationListIntent) -> Unit, selected: String?) { … }
 * }
 * ChatBrick(screens = MyScreens)
 * ```
 */
@Stable
public interface ChatScreens {
    /**
     * The conversation list.
     *
     * @param selected the conversation open beside the list in two panes (highlight it); null on a phone.
     */
    @Composable
    public fun ConversationList(state: ConversationListState, onIntent: (ConversationListIntent) -> Unit, selected: String?)

    /**
     * One conversation.
     *
     * @param onBack back to the list; null when the thread has no way back (a split pane).
     * @param snackbars where failed edits and deletes are reported.
     */
    @Composable
    public fun Thread(state: ThreadViewState, onIntent: (ThreadIntent) -> Unit, onBack: (() -> Unit)?, snackbars: StapelSnackbarHostState?)
}

/** The default screens ([ConversationListScreen], [ThreadScreen]). */
public object DefaultChatScreens : ChatScreens {
    @Composable
    override fun ConversationList(state: ConversationListState, onIntent: (ConversationListIntent) -> Unit, selected: String?) {
        ConversationListScreen(state, onIntent, selected = selected)
    }

    @Composable
    override fun Thread(state: ThreadViewState, onIntent: (ThreadIntent) -> Unit, onBack: (() -> Unit)?, snackbars: StapelSnackbarHostState?) {
        ThreadScreen(state, onIntent, onBack, snackbars = snackbars)
    }
}

/** The screen table of the subtree ([DefaultChatScreens] unless a host provides another). */
public val LocalChatScreens: ProvidableCompositionLocal<ChatScreens> = staticCompositionLocalOf { DefaultChatScreens }
