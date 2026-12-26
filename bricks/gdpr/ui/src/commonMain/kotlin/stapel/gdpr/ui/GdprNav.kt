package stapel.gdpr.ui

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import stapel.navigation.DestinationId
import stapel.navigation.NavIcons
import stapel.navigation.PathCodec
import stapel.navigation.Placement
import stapel.navigation.Route
import stapel.navigation.Surface
import stapel.navigation.compose.NavContribution
import stapel.navigation.compose.ScreenScope
import stapel.navigation.compose.navContribution

/** Ids of what this library contributes to navigation; equal to the web pair's manifest ids. */
public object GdprNavIds {
    /** The privacy page. */
    public val Privacy: DestinationId = DestinationId("account.privacy")

    /** The account section the page is listed in (another library's). */
    public val AccountRoot: DestinationId = DestinationId("account.root")
}

/** Route of `account.privacy`. */
@Serializable
public data object PrivacyRoute : Route

/** Maven coordinates of this library without version (the manifest's `package`). */
public const val GDPR_UI_ARTIFACT: String = "io.github.usestapel:stapel-gdpr-ui"

/**
 * This library's navigation contribution, equal to the web pair's manifest: `account.privacy` (`privacy` under
 * `account.root`, members, order 90).
 *
 * @param version this library's version (the manifest's `version`).
 * @param page draws `account.privacy`.
 */
public fun gdprNavContribution(version: String, page: @Composable ScreenScope.(PrivacyRoute) -> Unit): NavContribution =
    navContribution(GDPR_UI_ARTIFACT, version) {
        destination<PrivacyRoute>(
            id = GdprNavIds.Privacy.value,
            path = "privacy",
            labelKey = GdprStrings.Privacy.key,
            icon = NavIcons.ShieldCheck,
            codec = PathCodec.constant(PrivacyRoute),
            placement = Placement.Submenu(GdprNavIds.AccountRoot),
            menuVisibleDefault = true,
            requiresAuth = true,
            surface = Surface.Member,
            order = 90,
            content = page,
        )
    }
