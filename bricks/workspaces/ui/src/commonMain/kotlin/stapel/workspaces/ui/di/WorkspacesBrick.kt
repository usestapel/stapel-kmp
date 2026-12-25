package stapel.workspaces.ui.di

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import org.koin.core.Koin
import org.koin.core.module.Module
import stapel.app.di.BrickContext
import stapel.app.di.NavigatingBrick
import stapel.i18n.I18nBundle
import stapel.mvi.compose.PresenterFactory
import stapel.navigation.NavCommand
import stapel.navigation.Navigator
import stapel.navigation.StapelNavigator
import stapel.navigation.compose.EmbedScope
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.network.WorkspaceHeaderPlugin
import stapel.result.text.ErrorCatalog
import stapel.workspaces.StapelWorkspaces
import stapel.workspaces.WorkspaceRefusalRule
import stapel.workspaces.di.DefaultAccountWide
import stapel.workspaces.di.workspacesModule
import stapel.workspaces.model.WorkspaceChange
import stapel.workspaces.ui.DefaultWorkspacesScreens
import stapel.workspaces.ui.LocalWorkspacesScreens
import stapel.workspaces.ui.WorkspaceSwitcher
import stapel.workspaces.ui.WorkspacesPage
import stapel.workspaces.ui.WorkspacesPresenterFactory
import stapel.workspaces.ui.WorkspacesRoute
import stapel.workspaces.ui.WorkspacesScreens
import stapel.workspaces.ui.WorkspacesUiBundle
import stapel.workspaces.ui.generated.StapelBuildInfo
import stapel.workspaces.ui.workspacesErrorCatalogs
import stapel.workspaces.ui.workspacesNavContribution

/** Where [WorkspacesBrick] offers the switch. */
public enum class SwitcherPlace {
    /** The current workspace at the start of the top bar (the embed `workspaces.switcher`). */
    TopBar,

    /** The list page in the account section (`workspaces.list`). */
    Page,
}

/** What happens to the open screens when the app leaves a workspace. */
public fun interface WorkspaceNavigationReset {
    /** Moves [navigator] away from the screens of [change]'s old workspace. Called before the new one's data is shown. */
    public fun reset(navigator: StapelNavigator, change: WorkspaceChange)

    /** The policies. */
    public companion object {
        /** Every tab returns to its root, the shown tab stays shown: an open item closes to its list. */
        public val TabRoots: WorkspaceNavigationReset = WorkspaceNavigationReset { navigator, _ -> navigator.dispatch(NavCommand.StartOver) }

        /** The screens stay; the app closes what it must by itself. */
        public val Keep: WorkspaceNavigationReset = WorkspaceNavigationReset { _, _ -> }
    }
}

/**
 * The workspaces brick, for `stapelApp { bricks(AuthBrick(), WorkspacesBrick()) }`: requests carry the active
 * workspace, cached data is kept per workspace, and the person switches in the top bar or on the list page.
 * The app reads the state from [StapelWorkspaces] and wraps what needs a workspace in `WorkspaceGate`.
 *
 * @param create offers "create workspace" to those the server lets create one.
 * @param switcher where the switch is offered; empty for an app that draws its own.
 * @param onSecondFactor starts the app's second-factor step for a workspace that asks for one; the app calls
 *   [StapelWorkspaces.refresh] when it is confirmed. Null offers a retry instead.
 * @param reset what happens to the open screens when a workspace is left.
 * @param accountWide brick keys whose cached data stays with the account; see `workspacesModule`.
 * @param headerName the header naming the workspace.
 * @param extraOrigins origins besides the environment's endpoints that get the header.
 * @param refusals error keys of the app's own backend that say how a workspace refuses the person (not let in, a second
 *   factor, suspended), added to `DefaultWorkspaceRefusals`. The second-factor screen needs one: no default key asks for it.
 * @param screens the screen table (replace single screens by delegation to [DefaultWorkspacesScreens]).
 * @param hideSingleSwitcher draws no top-bar switcher while the person works in the only workspace they have; creating
 *   one is then offered on the list page only.
 */
public class WorkspacesBrick(
    private val create: Boolean = false,
    private val switcher: Set<SwitcherPlace> = setOf(SwitcherPlace.TopBar, SwitcherPlace.Page),
    private val onSecondFactor: ((Navigator) -> Unit)? = null,
    private val reset: WorkspaceNavigationReset = WorkspaceNavigationReset.TabRoots,
    private val accountWide: Set<String> = DefaultAccountWide,
    @Suppress("StapelCredentialHeader") // the name only; the header plugin asks the origins before sending it
    private val headerName: String = WorkspaceHeaderPlugin.DEFAULT_HEADER,
    private val extraOrigins: Set<String> = emptySet(),
    private val refusals: Map<String, WorkspaceRefusalRule> = emptyMap(),
    private val screens: WorkspacesScreens = DefaultWorkspacesScreens,
    private val hideSingleSwitcher: Boolean = false,
) : NavigatingBrick {
    private var leaving: AutoCloseable? = null

    /** `workspaces`, the backend library key. */
    override val key: String = "workspaces"

    /** [WorkspacesUiBundle] (en, ru). */
    override val strings: List<I18nBundle> = listOf(WorkspacesUiBundle)

    /** The contract's English texts ([workspacesErrorCatalogs]). */
    override val errorCatalogs: List<ErrorCatalog> = workspacesErrorCatalogs()

    /** `workspacesModule()`. */
    override fun modules(): List<Module> = listOf(workspacesModule(accountWide, headerName, extraOrigins, refusals))

    /** The places of [switcher] over the app's [StapelWorkspaces]. */
    override fun navigation(context: BrickContext): NavContribution {
        val page: @Composable ScreenScope.(WorkspacesRoute) -> Unit = {
            Screens(context) { WorkspacesPage(it, create, secondFactor(navigator)) }
        }
        val embed: @Composable EmbedScope.() -> Unit = {
            Screens(context) { WorkspaceSwitcher(it, create, secondFactor(navigator), hideSingleSwitcher) }
        }
        return workspacesNavContribution(
            version = StapelBuildInfo.VERSION,
            page = page.takeIf { SwitcherPlace.Page in switcher },
            switcher = embed.takeIf { SwitcherPlace.TopBar in switcher },
        )
    }

    /** Applies [reset] whenever a workspace is left. */
    override fun attach(context: BrickContext, navigator: StapelNavigator) {
        leaving?.close()
        leaving = context.koin.get<StapelWorkspaces>().onLeave { reset.reset(navigator, it) }
    }

    /** [WorkspacesPresenterFactory] over the app's [StapelWorkspaces], chained before [next]. */
    override fun presenters(context: BrickContext, next: PresenterFactory): PresenterFactory =
        WorkspacesPresenterFactory(context.koin.get<StapelWorkspaces>(), next)

    private fun secondFactor(navigator: Navigator): (() -> Unit)? = onSecondFactor?.let { start -> { start(navigator) } }

    @Composable
    private fun Screens(context: BrickContext, content: @Composable (StapelWorkspaces) -> Unit) {
        val koin: Koin = context.koin
        val workspaces = remember(koin) { koin.get<StapelWorkspaces>() }
        CompositionLocalProvider(LocalWorkspacesScreens provides screens) { content(workspaces) }
    }
}
