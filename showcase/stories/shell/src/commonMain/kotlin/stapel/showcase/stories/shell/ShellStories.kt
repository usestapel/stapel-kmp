package stapel.showcase.stories.shell

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.NavAuthSource
import stapel.navigation.NavAuthState
import stapel.navigation.NavIcons
import stapel.navigation.NavPolicy
import stapel.navigation.PathCodec
import stapel.navigation.compose.navContribution
import stapel.shell.ShellConfig
import stapel.shell.SlotPlan
import stapel.shell.ShellTemplate
import stapel.shell.StapelShell
import stapel.showcase.Story
import stapel.showcase.StoryCatalog
import stapel.showcase.StoryKind
import stapel.showcase.StoryState
import stapel.ui.StapelIconIds
import stapel.ui.StapelIconView
import stapel.ui.StapelListItem
import stapel.ui.StapelPage

@Serializable internal data object InboxRoute : stapel.navigation.Route

@Serializable internal data object FilesRoute : stapel.navigation.Route

@Serializable internal data object SettingsRoute : stapel.navigation.Route

private val LABELS = mapOf(
    "demo.inbox" to "Inbox",
    "demo.files" to "Search",
    "demo.settings" to "Settings",
    "shell.detail.empty" to "Pick a conversation",
    "shell.nav.back" to "Back",
    "shell.nav.more" to "More",
    "shell.waiting" to "Loading",
)

@Composable
private fun Rows(prefix: String, count: Int) {
    for (i in 1..count) {
        StapelListItem(
            headline = "$prefix $i",
            supporting = "Supporting line $i",
            trailing = { StapelIconView(StapelIconIds.ChevronRight, null) },
            onClick = {},
        )
    }
}

private val demoContribution = navContribution("io.github.usestapel:stapel-shell-stories", "0") {
    destination<InboxRoute>(id = "demo.inbox", path = "inbox", labelKey = "demo.inbox", icon = NavIcons.Bell, codec = PathCodec.constant(InboxRoute), order = 1) {
        StapelPage(title = "Inbox") { Rows("Conversation", 6) }
    }
    destination<FilesRoute>(id = "demo.files", path = "files", labelKey = "demo.files", icon = NavIcons.Search, codec = PathCodec.constant(FilesRoute), order = 2) {
        StapelPage(title = "Search") { Rows("Saved search", 3) }
    }
    destination<SettingsRoute>(id = "demo.settings", path = "settings", labelKey = "demo.settings", icon = NavIcons.Settings, codec = PathCodec.constant(SettingsRoute), order = 3) {
        StapelPage(title = "Settings") { Rows("Setting", 3) }
    }
}

/** A tablet's width: two panes (the list pane 350 dp, the detail the rest), the rail on the start side. */
private val TABLET = 1024.dp

private val shellStories: List<Story> = listOf(
    Story(
        "shell.tab_root", "Shell, a tab root", "Shell", StoryKind.Screen,
        description = "The adaptive-tabs shell around a tab root: the bottom bar on a phone; on a tablet the rail, " +
            "the tab root in the list pane and the detail placeholder beside it.",
        states = listOf(StoryState.Default, StoryState("tablet", "Tablet, two panes", width = TABLET)),
    ) {
        val member = remember { MutableStateFlow(NavAuthState.Member) }
        val config = remember {
            ShellConfig(
                contributions = listOf(demoContribution),
                template = ShellTemplate.AdaptiveTabs,
                slots = SlotPlan.offered(ShellTemplate.AdaptiveTabs, listOf(demoContribution)),
                policy = NavPolicy(signIn = null, home = DestinationId("demo.inbox")),
                auth = NavAuthSource { member },
                label = { LABELS[it] ?: it },
            )
        }
        StapelShell(config, windowInsets = WindowInsets(0, 0, 0, 0))
    },
)

/** The shell's stories, discovered by the gallery. */
val storyCatalog: StoryCatalog = StoryCatalog("shell", "Shell", shellStories)
