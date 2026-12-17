package stapel.ui

import stapel.runtime.EventCatalog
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
        "via" to "double_tap or pinch",
        "zoom" to "in or out (the scale after the gesture)",
    )

    /** The media viewer settled on another picture. */
    public val MediaPaged: StapelEvent = event(
        "ui.media_viewer.paged",
        "The media viewer was swiped to another picture",
        "index" to "The picture now shown, 0-based",
        "count" to "How many pictures the viewer holds",
    )

    /** The media viewer was closed by the person. */
    public val MediaDismissed: StapelEvent = event(
        "ui.media_viewer.dismissed",
        "The media viewer was closed",
        "via" to "swipe (a vertical drag past the threshold), button (the back button) or back (the platform back)",
    )

    /** The image source chooser ran one of its actions. */
    public val ImageSourceChosen: StapelEvent = event(
        "ui.image_source.chosen",
        "The person chose where a photo comes from in the camera / gallery chooser",
        "source" to "camera or gallery",
    )

    /** A camera route handed the capture over to the next one (the in-app camera to the system camera). */
    public val CameraFellBack: StapelEvent = event(
        "ui.camera.fell_back",
        "The camera opened its next way of taking a photo",
        "reason" to "no_camera, denied, timeout, error or chosen (CameraFallbackReason.wire)",
    )

    /** A capture left the camera seam as taken, not re-encoded (its metadata goes to the server, which strips it). */
    public val CameraKept: StapelEvent = event(
        "ui.camera.kept",
        "A camera photo was sent as taken instead of re-encoded on the device",
        "reason" to "undecodable (the device could not decode it: a format it lacks, or memory pressure), animated, no_transcoder or other",
    )

    /** A photo was taken but the camera seam could not prepare it; the caller got no photo. */
    public val CameraNormalizeFailed: StapelEvent = event(
        "ui.camera.normalize_failed",
        "A camera photo was taken but could not be prepared, so the caller got none",
    )
}
