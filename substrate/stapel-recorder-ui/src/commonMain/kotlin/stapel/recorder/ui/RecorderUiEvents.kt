package stapel.recorder.ui

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/** What the recording screen records. The app's own action carries the app's event. */
public object RecorderUiEvents : EventCatalog("recorder") {
    /** A button of the screen was pressed. */
    public val Pressed: StapelEvent = event(
        "recorder.button.pressed",
        "A button of the recording screen was pressed",
        "button" to "record, pause, resume, stop, done, settings or check",
    )
}
