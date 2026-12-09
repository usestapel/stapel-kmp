package stapel.shell

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the app shell records: the primary navigation, section rows, back and the app's action. */
public object ShellEvents : EventCatalog("shell") {
    /** A destination of the primary navigation was picked. */
    public val TabSelected: StapelEvent = event(
        "shell.tab.selected",
        "A destination of the primary navigation was picked",
        "destination" to "The destination id (`more` for the phone's More item)",
        "via" to "bar, rail, drawer or more (the phone's More sheet)",
    )

    /** A child of a section (a container root such as the account section) was opened. */
    public val SectionOpened: StapelEvent = event(
        "shell.section.opened",
        "A child destination of a section was opened from its row",
        "destination" to "The child destination id",
        "via" to "section (the section's landing screen) or drawer",
    )

    /** The person went back through the shell's chrome. */
    public val BackCommitted: StapelEvent = event(
        "shell.back.committed",
        "The person went back from a screen",
        "via" to "button (the top bar's back arrow) or swipe (the phone's swipe back)",
    )

    /** The app's one action beside the navigation was tapped. */
    public val ActionTapped: StapelEvent = event(
        "shell.action.tapped",
        "The app's action beside the primary navigation was tapped",
        "action" to "The action's label key",
    )
}
