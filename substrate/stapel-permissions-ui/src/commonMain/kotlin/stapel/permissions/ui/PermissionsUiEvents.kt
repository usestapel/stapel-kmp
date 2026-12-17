package stapel.permissions.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the permission prompt records: the answer to our own prompt (the system dialog's is the layer's). */
public object PermissionsUiEvents : EventCatalog("permissions") {
    /** One of the prompt's two buttons was pressed. */
    public val PromptAnswered: StapelEvent = event(
        "permissions.prompt.answered",
        "A button of the permission prompt was pressed",
        "scenario" to "The scenario id",
        "permission" to "The permission kind id",
        "step" to "ask, denied_soft or denied_destructive",
        "choice" to "primary (continue, open settings) or secondary (not now, don't show again)",
    )
}
