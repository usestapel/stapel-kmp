package stapel.camera

import stapel.runtime.EventCatalog
import stapel.runtime.StapelEvent

/**
 * What the in-app camera records: kinds and counts only — never a camera label, an id or the photo.
 * The session records [Opened], [PermissionAnswered] and [Failed]; the controls record the rest.
 */
public object CameraEvents : EventCatalog("camera") {
    /** The capture screen opened. */
    public val Opened: StapelEvent = event("camera.capture.opened", "The in-app camera opened", "mode" to "photo")

    /** The system prompt was answered (only when it was shown). */
    public val PermissionAnswered: StapelEvent = event(
        "camera.permission.answered",
        "The browser's camera prompt was answered",
        "result" to "granted, denied or unanswered (timed out)",
    )

    /** The camera list was opened. */
    public val PickerOpened: StapelEvent = event("camera.picker.opened", "The camera picker was opened", "count" to "How many cameras it lists")

    /** Another camera was picked. */
    public val Switched: StapelEvent = event(
        "camera.device.switched",
        "Another camera was picked",
        "count" to "How many cameras were listed",
        "facing" to "front, back or unknown: the picked camera's direction",
    )

    /** The shutter was pressed. */
    public val ShotTaken: StapelEvent = event("camera.photo.taken", "The shutter was pressed", "via" to "button or key")

    /** The photo was discarded to take another. */
    public val Retaken: StapelEvent = event("camera.photo.retaken", "The photo was discarded to take another")

    /** The photo was used. */
    public val Used: StapelEvent = event("camera.photo.used", "The photo was used")

    /** The camera was closed without a photo. */
    public val Cancelled: StapelEvent = event(
        "camera.capture.cancelled",
        "The in-app camera was closed without a photo",
        "via" to "button, key (Esc), back (the platform back) or rationale (not now)",
    )

    /** The in-app camera failed. */
    public val Failed: StapelEvent = event(
        "camera.capture.failed",
        "The in-app camera could not be used",
        "reason" to "unsupported, insecure_context, denied, no_camera, in_use, timeout, interrupted or error",
    )

    /** The person chose the system camera: after a failure, or with "Not now" on the rationale. */
    public val FallbackChosen: StapelEvent = event(
        "camera.fallback.chosen",
        "The system camera was chosen instead of the in-app camera",
        "reason" to "The failure's reason, or rationale (\"Not now\" on the rationale opened the system camera)",
    )
}
