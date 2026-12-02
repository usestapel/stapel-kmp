package stapel.image.editor

import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import kotlin.math.max
import kotlin.math.min

/**
 * Where a part of the frame ([region]) is drawn in a box of [boxWidth] × [boxHeight] screen pixels:
 * fitted inside the box minus [inset] on every side, centred, never upscaled beyond [maxFitScale],
 * then zoomed by [zoom] about the box centre and moved by ([panX], [panY]).
 *
 * @property region the frame rectangle shown.
 * @property boxWidth the box width in pixels.
 * @property boxHeight the box height in pixels.
 * @property inset the free margin around the picture at zoom 1, in pixels.
 * @property zoom 1 = fitted; up to [MAX_ZOOM].
 * @property panX horizontal offset in pixels.
 * @property panY vertical offset in pixels.
 * @property maxFitScale the largest fitted scale (screen pixels per frame pixel).
 */
public data class EditorViewport(
    val region: EditRect,
    val boxWidth: Float,
    val boxHeight: Float,
    val inset: Float = 0f,
    val zoom: Float = 1f,
    val panX: Float = 0f,
    val panY: Float = 0f,
    val maxFitScale: Float = Float.MAX_VALUE,
) {
    /** Screen pixels per frame pixel at zoom 1. */
    public val fitScale: Float
        get() {
            val w = max(1f, boxWidth - 2 * inset)
            val h = max(1f, boxHeight - 2 * inset)
            if (region.width <= 0f || region.height <= 0f) return 1f
            return min(maxFitScale, min(w / region.width, h / region.height))
        }

    /** Screen pixels per frame pixel, zoom included. */
    public val scale: Float get() = fitScale * zoom

    /** The region's left edge on screen. */
    public val left: Float get() = boxWidth / 2f + panX - region.width * scale / 2f

    /** The region's top edge on screen. */
    public val top: Float get() = boxHeight / 2f + panY - region.height * scale / 2f

    /** A frame point on screen. */
    public fun toScreen(p: EditPoint): EditPoint = EditPoint(left + (p.x - region.x) * scale, top + (p.y - region.y) * scale)

    /** A screen point in the frame. */
    public fun toFrame(x: Float, y: Float): EditPoint = EditPoint(region.x + (x - left) / scale, region.y + (y - top) / scale)

    /**
     * This viewport after a two-finger step: the span changed by [zoomBy] about ([cx], [cy]) and the
     * centroid moved by ([dx], [dy]). Zoom stays within 1..[MAX_ZOOM] and the picture cannot be
     * pushed off the box ([clamped]).
     */
    public fun transformed(cx: Float, cy: Float, zoomBy: Float, dx: Float, dy: Float): EditorViewport {
        val newZoom = (zoom * zoomBy).coerceIn(1f, MAX_ZOOM)
        val k = newZoom / zoom
        // Keep the frame point under the centroid under it: pan' = (pan - (c - centre)) * k + (c - centre) + d.
        val ox = cx - boxWidth / 2f
        val oy = cy - boxHeight / 2f
        return copy(zoom = newZoom, panX = (panX - ox) * k + ox + dx, panY = (panY - oy) * k + oy + dy).clamped()
    }

    /** At zoom 1 centred; zoomed, the pan never shows more than half a box of empty space. */
    public fun clamped(): EditorViewport {
        if (zoom <= 1f) return copy(zoom = 1f, panX = 0f, panY = 0f)
        val w = region.width * scale
        val h = region.height * scale
        val limitX = max(0f, (w - boxWidth) / 2f + boxWidth / 2f)
        val limitY = max(0f, (h - boxHeight) / 2f + boxHeight / 2f)
        return copy(panX = panX.coerceIn(-limitX, limitX), panY = panY.coerceIn(-limitY, limitY))
    }

    /** Limits. */
    public companion object {
        /** The deepest zoom. */
        public const val MAX_ZOOM: Float = 6f
    }
}
