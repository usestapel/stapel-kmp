package stapel.showcase.stories.shell

import androidx.compose.foundation.layout.WindowInsets
import stapel.runtime.Untracked
import stapel.runtime.Tracking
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
import stapel.shell.ShellAction
import stapel.shell.ShellConfig
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import stapel.navigation.RouteAddress
import stapel.navigation.compose.rememberStapelNavigator
import stapel.ui.StapelTheme
import stapel.shell.SlotPlan
import stapel.shell.ShellTemplate
import stapel.shell.StapelShell
import stapel.shell.WideLayout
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

@Serializable internal data class ConversationRoute(val n: Int) : stapel.navigation.Route

private val LABELS = mapOf(
    "demo.inbox" to "Inbox",
    "demo.files" to "Search",
    "demo.settings" to "Settings",
    "demo.conversation" to "Conversation",
    "demo.create" to "New conversation",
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
            onClick = {}, event = StoryEvent,
        )
    }
}

private val demoContribution = navContribution("io.github.usestapel:stapel-shell-stories", "0") {
    destination<InboxRoute>(id = "demo.inbox", path = "inbox", labelKey = "demo.inbox", icon = NavIcons.Bell, codec = PathCodec.constant(InboxRoute), order = 1) {
        StapelPage(title = "Inbox") { Rows("Conversation", 6) }
    }
    destination<ConversationRoute>(
        id = "demo.conversation", path = "/inbox/:n", labelKey = "demo.conversation", icon = NavIcons.Message,
        codec = PathCodec({ p, _ -> p["n"]?.toIntOrNull()?.let(::ConversationRoute) }, { RouteAddress(path = mapOf("n" to it.n.toString())) }),
        menuVisibleDefault = false,
    ) { route ->
        StapelPage(title = "Conversation ${route.n}", subtitle = "3 participants") {
            Box(Modifier.fillMaxWidth().height(96.dp).background(StapelTheme.colors.brandSubtle))
            Rows("Message", 8)
        }
    }
    destination<FilesRoute>(id = "demo.files", path = "files", labelKey = "demo.files", icon = NavIcons.Search, codec = PathCodec.constant(FilesRoute), order = 2) {
        StapelPage(title = "Search") { Rows("Saved search", 3) }
    }
    destination<SettingsRoute>(id = "demo.settings", path = "settings", labelKey = "demo.settings", icon = NavIcons.Settings, codec = PathCodec.constant(SettingsRoute), order = 3) {
        StapelPage(title = "Settings") { Rows("Setting", 3) }
    }
}

/** A tablet's width: two panes (the list pane 350 dp, the detail the rest). */
private val TABLET = 1024.dp

private val shellStories: List<Story> = listOf(
    Story(
        "shell.tab_root", "Shell, a tab root", "Shell", StoryKind.Screen,
        description = "The adaptive-tabs shell around a tab root: the bottom bar on a phone; on a tablet the " +
            "tab root in the list pane and the detail placeholder beside it, with a docked skin's rail or the glass " +
            "skin's island over the list pane.",
        states = listOf(StoryState.Default, StoryState("tablet", "Tablet, two panes", width = TABLET)),
        skins = setOf("Glass"),
    ) {
        StapelShell(demoConfig(), windowInsets = WindowInsets(0, 0, 0, 0))
    },
    Story(
        "shell.detail_open", "Shell, a screen drilled from a tab", "Shell", StoryKind.Screen,
        description = "A conversation opened from the inbox: on a phone it takes the window with the shell's one bar " +
            "(back, title, status line); on a tablet each pane has its own bar, the list pane naming the tab and the " +
            "detail pane the conversation.",
        states = listOf(StoryState.Default, StoryState("tablet", "Tablet, two panes", width = TABLET)),
        skins = setOf("Glass"),
    ) {
        val config = demoConfig()
        val navigator = rememberStapelNavigator(config.contributions, config.policy, config.auth)
        remember(navigator) { navigator.navigate(ConversationRoute(2)) }
        StapelShell(navigator, config, windowInsets = WindowInsets(0, 0, 0, 0))
    },
    Story(
        "shell.side_panel", "Shell, the side panel in a wide window", "Shell", StoryKind.Screen,
        description = "WideLayout.SidePanel: the primary navigation moves to a panel on the start side of a wide " +
            "window under every skin, the glass one included.",
        states = listOf(StoryState("tablet", "Tablet, two panes", width = TABLET)),
        skins = setOf("Glass"),
    ) {
        StapelShell(demoConfig(wideLayout = WideLayout.SidePanel), windowInsets = WindowInsets(0, 0, 0, 0))
    },
    Story(
        "shell.full_screen", "Shell, one full-width screen in a wide window", "Shell", StoryKind.Screen,
        description = "WideLayout.FullScreen: the screen takes the whole width and the navigation is the bar (the glass " +
            "skin's island), with no side panel and no second pane.",
        states = listOf(StoryState("tablet", "Tablet, one pane", width = TABLET)),
        skins = setOf("Glass"),
    ) {
        StapelShell(demoConfig(wideLayout = WideLayout.FullScreen), windowInsets = WindowInsets(0, 0, 0, 0))
    },
    Story(
        "shell.action", "Shell, an action beside the navigation", "Shell", StoryKind.Screen,
        description = "The app's one action (ShellConfig.action) beside the destinations: a round island beside the " +
            "glass navigation island, a button at the end of a docked bar.",
        skins = setOf("Glass"),
    ) {
        StapelShell(demoConfig(ShellAction("demo.create", StapelIconIds.Plus, { event("create") })), windowInsets = WindowInsets(0, 0, 0, 0))
    },
)

@Composable
private fun demoConfig(action: ShellAction? = null, wideLayout: WideLayout = WideLayout.ListDetail): ShellConfig {
    val member = remember { MutableStateFlow(NavAuthState.Member) }
    return remember {
        ShellConfig(
            contributions = listOf(demoContribution),
            template = ShellTemplate.AdaptiveTabs,
            slots = SlotPlan.offered(ShellTemplate.AdaptiveTabs, listOf(demoContribution)),
            policy = NavPolicy(signIn = null, home = DestinationId("demo.inbox")),
            auth = NavAuthSource { member },
            label = { LABELS[it] ?: it },
            action = action,
            wideLayout = wideLayout,
        )
    }
}

/** The shell's stories, discovered by the gallery. */
val storyCatalog: StoryCatalog = StoryCatalog("shell", "Shell", shellStories)

private val StoryEvent: Tracking = Untracked("story")
