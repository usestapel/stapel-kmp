package stapel.chat.ui.demo

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import stapel.chat.presentation.ConversationListState
import stapel.chat.ui.ChatNavIds
import stapel.chat.ui.ChatRoute
import stapel.chat.ui.ChatStrings
import stapel.chat.ui.ConversationListScreen
import stapel.chat.ui.ThreadScreen
import stapel.chat.ui.chatNavContribution
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavPolicy
import stapel.navigation.compose.LocalPaneLayout
import stapel.navigation.compose.rememberStapelNavigator
import stapel.shell.ShellConfig
import stapel.shell.ShellTemplate
import stapel.shell.SlotPlan
import stapel.shell.StapelShell
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.stapelString

/** A tablet's width: the shell's rail, the list pane (350 dp) and the thread beside it. */
private val TABLET = 1024.dp

/**
 * The chat destination inside the app shell, the way an app mounts it: the list and the thread of
 * one conversation on one stack, split by the host. The screens draw the sample states; the bar is
 * the shell's, naming the thread with its avatar and status line.
 */
internal val shellStories: List<Story> = listOf(
    Story(
        "panes.thread_beside_list", "Conversations and a thread, in the app shell", "Panes", StoryKind.Flow,
        description = "The conversations destination in the shell with one thread open: over the list on a phone " +
            "(the shell's bar shows back, the avatar and the status line), beside it on a tablet (the row highlighted).",
        states = listOf(StoryState.Default, StoryState("tablet", "Tablet, two panes", width = TABLET)),
        covers = setOf(StoryTarget.Screen("ConversationList"), StoryTarget.Screen("Thread")),
        skins = setOf("Glass"),
    ) {
        val contribution = remember {
            chatNavContribution("0") { route ->
                val panes = LocalPaneLayout.current
                if (route.conversationId == null) {
                    val open = (panes.selected?.route as? ChatRoute)?.conversationId
                    // The open thread has marked itself read, so its row no longer counts unread messages.
                    val rows = ChatSamples.conversations.map { if (it.id == open) it.copy(unreadCount = 0) else it }
                    ConversationListScreen(ConversationListState(rows, loading = false, viewer = ChatSamples.ME), { event(it.toString()) }, selected = open)
                } else {
                    ThreadScreen(ChatSamples.thread(), { event(it.toString()) }, if (panes.showsBack) ({ event("back") }) else null)
                }
            }
        }
        val member = remember { MutableStateFlow(NavAuthState.Member) }
        val config = remember {
            ShellConfig(
                contributions = listOf(contribution),
                template = ShellTemplate.AdaptiveTabs,
                slots = SlotPlan.offered(ShellTemplate.AdaptiveTabs, listOf(contribution)),
                policy = NavPolicy(signIn = null, home = ChatNavIds.Conversations),
                auth = NavAuthSource { member },
                label = { key ->
                    when (key) {
                        ChatStrings.NavConversations.key -> stapelString(ChatStrings.NavConversations)
                        "shell.nav.back" -> "Back"
                        "shell.detail.empty" -> "Pick a conversation"
                        else -> key
                    }
                },
            )
        }
        val navigator = rememberStapelNavigator(config.contributions, config.policy, config.auth)
        // The thread opened from the list: one push onto the conversations tab, before the first frame.
        remember(navigator) { navigator.navigate(ChatRoute(ChatSamples.thread().thread.conversationId)) }
        StapelShell(navigator, config, windowInsets = WindowInsets(0, 0, 0, 0))
    },
)
