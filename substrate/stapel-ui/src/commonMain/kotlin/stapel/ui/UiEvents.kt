package stapel.ui

import stapel.runtime.EventCatalog
import stapel.runtime.Prop
import stapel.runtime.StapelEvent

/**
 * The events `stapel-ui`'s own composites record (gestures no caller handles). A slot component records
 * what its caller names in the spec's `event`; these are only the composites' own.
 */
public object StapelUiEvents : EventCatalog("ui") {
    /** The media viewer zoomed in or back out. */
    public val MediaZoomed: StapelEvent = event(
        "ui.media_viewer.zoomed",
        "The media viewer's picture was zoomed in or back to its fitted size",
        "via" to Prop.oneOf("double_tap or pinch", "double_tap", "pinch"),
        "zoom" to Prop.oneOf("in or out (the scale after the gesture)", "in", "out"),
    )

    /** The media viewer settled on another picture. */
    public val MediaPaged: StapelEvent = event(
        "ui.media_viewer.paged",
        "The media viewer was swiped to another picture",
        "index" to Prop.number("The picture now shown, 0-based"),
        "count" to Prop.number("How many pictures the viewer holds"),
    )

    /** The media viewer was closed by the person. */
    public val MediaDismissed: StapelEvent = event(
        "ui.media_viewer.dismissed",
        "The media viewer was closed",
        "via" to Prop.oneOf("swipe (a vertical drag past the threshold), button (the back button) or back (the platform back)", "swipe", "button", "back"),
    )
}
