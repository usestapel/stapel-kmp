package stapel.workspaces.ui

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.EmbedSurface
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.SlotId
import stapel.navigation.Surface
import stapel.navigation.compose.EmbedScope
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.navContribution

/** Ids of what this library contributes to navigation; equal to the web pair's manifest ids. */
public object WorkspacesNavIds {
    /** The list page. */
    public val List: DestinationId = DestinationId("workspaces.list")

    /** The account section the page is listed in (another library's). */
    public val AccountRoot: DestinationId = DestinationId("account.root")

    /** The switcher. */
    public const val SWITCHER: String = "workspaces.switcher"

    /** Where a shell shows the switcher: at the start of the top bar. */
    public val SwitcherSlot: SlotId = SlotId("topbar.start")
}

/** Route of `workspaces.list`. */
@Serializable
public data object WorkspacesRoute : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val WORKSPACES_UI_ARTIFACT: String = "io.github.usestapel:stapel-workspaces-ui"

/**
 * This library's navigation contribution, each part equal to the web pair's manifest: `workspaces.list`
 * (`workspaces` under `account.root`, members, order 10) and the embed `workspaces.switcher` (`topbar.start`,
 * members, order 10).
 *
 * @param version this library's version (the manifest's `version`).
 * @param page draws `workspaces.list`; null = no page.
 * @param switcher draws `workspaces.switcher`; null = no embed.
 */
public fun workspacesNavContribution(
    version: String,
    page: (@Composable ScreenScope.(WorkspacesRoute) -> Unit)?,
    switcher: (@Composable EmbedScope.() -> Unit)?,
): NavContribution = navContribution(WORKSPACES_UI_ARTIFACT, version) {
    if (page != null) {
        destination<WorkspacesRoute>(
            id = WorkspacesNavIds.List.value,
            path = "workspaces",
            labelKey = WorkspacesStrings.Title.key,
            icon = NavIcons.Apps,
            codec = PathCodec.constant(WorkspacesRoute),
            placement = Placement.Submenu(WorkspacesNavIds.AccountRoot),
            menuVisibleDefault = true,
            requiresAuth = true,
            surface = Surface.Member,
            order = 10,
            content = page,
        )
    }
    if (switcher != null) {
        embed(
            id = WorkspacesNavIds.SWITCHER,
            slot = WorkspacesNavIds.SwitcherSlot,
            order = 10,
            surface = EmbedSurface.Member,
            content = switcher,
        )
    }
}
