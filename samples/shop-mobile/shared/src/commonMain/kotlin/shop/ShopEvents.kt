package shop

import stapel.auth.api.AuthEvents
import stapel.auth.ui.AuthUiEvents
import stapel.chat.ui.ChatUiEvents
import stapel.image.editor.ImageEditorEvents
import stapel.permissions.ui.PermissionsUiEvents
import stapel.profiles.ui.ProfilesUiEvents
import stapel.runtime.EventCatalog
import stapel.runtime.Prop
import stapel.runtime.StapelEvent
import stapel.shell.ShellEvents
import stapel.ui.StapelUiEvents

/** The shop's own interaction events; the libraries declare theirs in their catalogues. */
object ShopEvents : EventCatalog("shop") {
    /** The analytics consent sheet was answered. */
    val ConsentAnswered: StapelEvent = event("shop.consent.answered", "The analytics consent sheet was answered", "choice" to Prop.oneOf("allow or decline", "allow", "decline"))

    /** The home screen's orders were requested. */
    val OrdersRequested: StapelEvent = event("shop.orders.requested", "The orders were requested from the home screen")

    /** Notifications were switched on from the home screen. */
    val PushRequested: StapelEvent = event("shop.push.requested", "Turning notifications on was requested from the home screen")

    /** The web app's install dialog was asked for from the home screen. */
    val InstallRequested: StapelEvent = event("shop.pwa.install_requested", "Installing the web app was requested from the home screen")

    /** The web app's waiting build was applied from the home screen. */
    val UpdateApplied: StapelEvent = event("shop.pwa.update_applied", "The waiting web build was applied from the home screen")
}

/**
 * Every event name the app records: the hub warns on a name outside it. The `flow.*` names of declared
 * flows are skipped by the hub.
 */
val SHOP_EVENT_REGISTRY: Set<String> = AuthEvents.registry + StapelUiEvents.registry + ShellEvents.registry +
    AuthUiEvents.registry + ProfilesUiEvents.registry + ImageEditorEvents.registry + PermissionsUiEvents.registry +
    ChatUiEvents.registry +
    ShopEvents.registry
