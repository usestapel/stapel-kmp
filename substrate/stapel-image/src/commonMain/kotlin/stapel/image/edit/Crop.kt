package stapel.image.edit

import stapel.image.PixelSize
import kotlin.math.max
import kotlin.math.min

/** What a touch on the crop frame grabs. */
public enum class CropHandle {
    /** The top-left corner. */
    TopLeft,

    /** The top-right corner. */
    TopRight,

    /** The bottom-left corner. */
    BottomLeft,

    /** The bottom-right corner. */
    BottomRight,

    /** The inside: the frame moves. */
    Inside,
}

/** The whole [frame] as a crop. */
public fun fullCrop(frame: PixelSize): EditRect = EditRect(0f, 0f, frame.width.toFloat(), frame.height.toFloat())

/** Whether [crop] keeps all of [frame] (within half a pixel). */
public fun isFullFrame(crop: EditRect, frame: PixelSize): Boolean =
    crop.x <= 0.5f && crop.y <= 0.5f && crop.width >= frame.width - 0.5f && crop.height >= frame.height - 0.5f

/**
 * [rect] forced inside [frame] and up to [EditGeometry.MIN_CROP] per side (or the frame's side when
 * smaller): the size is clamped first, then the origin, then the size again — a rectangle dragged
 * past a corner can break both at once.
 */
public fun clampCrop(rect: EditRect, frame: PixelSize): EditRect {
    val fw = frame.width.toFloat()
    val fh = frame.height.toFloat()
    val minW = min(EditGeometry.MIN_CROP, fw)
    val minH = min(EditGeometry.MIN_CROP, fh)
    var w = rect.width.coerceIn(minW, fw)
    var h = rect.height.coerceIn(minH, fh)
    val x = rect.x.coerceIn(0f, fw - w)
    val y = rect.y.coerceIn(0f, fh - h)
    w = min(w, fw - x)
    h = min(h, fh - y)
    return EditRect(x, y, w, h)
}

/**
 * The handle a touch at [point] grabs on [rect], or null when it misses. [radius] is the grab
 * distance in frame pixels ([grabRadius] converts the finger-sized 44 dp); the nearest corner within
 * it wins over the inside.
 */
public fun cropHandleAt(point: EditPoint, rect: EditRect, radius: Float): CropHandle? {
    val corners = listOf(
        CropHandle.TopLeft to EditPoint(rect.x, rect.y),
        CropHandle.TopRight to EditPoint(rect.right, rect.y),
        CropHandle.BottomLeft to EditPoint(rect.x, rect.bottom),
        CropHandle.BottomRight to EditPoint(rect.right, rect.bottom),
    )
    var best: CropHandle? = null
    var bestDistance = radius
    for ((handle, corner) in corners) {
        val d = distance(point, corner)
        if (d <= bestDistance) {
            best = handle
            bestDistance = d
        }
    }
    return best ?: if (point in rect) CropHandle.Inside else null
}

/**
 * The grab radius in frame pixels for a target of [grabDp] dp on a screen of [density] px/dp, when
 * one frame pixel is drawn [pixelsPerFramePixel] screen pixels wide (zoom included).
 */
public fun grabRadius(density: Float, pixelsPerFramePixel: Float, grabDp: Float = EditGeometry.CROP_GRAB_DP): Float =
    if (pixelsPerFramePixel <= 0f) 0f else grabDp * density / pixelsPerFramePixel

/**
 * [rect] with corner [handle] dragged to [point]: the opposite corner stays, dragging past it flips
 * the rectangle, the result is clamped ([clampCrop]). [CropHandle.Inside] changes nothing (use
 * [moveCrop]).
 */
public fun resizeCrop(rect: EditRect, handle: CropHandle, point: EditPoint, frame: PixelSize): EditRect {
    val anchor = when (handle) {
        CropHandle.TopLeft -> EditPoint(rect.right, rect.bottom)
        CropHandle.TopRight -> EditPoint(rect.x, rect.bottom)
        CropHandle.BottomLeft -> EditPoint(rect.right, rect.y)
        CropHandle.BottomRight -> EditPoint(rect.x, rect.y)
        CropHandle.Inside -> return rect
    }
    return clampCrop(rectBetween(anchor, point), frame)
}

/**
 * [rect] with corner [handle] dragged to [point] keeping width / height = [aspect]: the opposite
 * corner stays, the size follows the axis the finger went further along, it stops at the frame's
 * edges and at the minimum size instead of flipping.
 */
public fun resizeCropLocked(rect: EditRect, handle: CropHandle, point: EditPoint, frame: PixelSize, aspect: Float): EditRect {
    if (aspect <= 0f) return resizeCrop(rect, handle, point, frame)
    val fw = frame.width.toFloat()
    val fh = frame.height.toFloat()
    val (ax, sx) = when (handle) {
        CropHandle.TopLeft, CropHandle.BottomLeft -> rect.right to -1f
        CropHandle.TopRight, CropHandle.BottomRight -> rect.x to 1f
        CropHandle.Inside -> return rect
    }
    val (ay, sy) = when (handle) {
        CropHandle.TopLeft, CropHandle.TopRight -> rect.bottom to -1f
        else -> rect.y to 1f
    }
    val roomW = if (sx > 0f) fw - ax else ax
    val roomH = if (sy > 0f) fh - ay else ay
    val most = min(roomW, roomH * aspect)
    var w = max((point.x - ax) * sx, (point.y - ay) * sy * aspect)
    w = min(w, most)
    w = max(w, min(max(EditGeometry.MIN_CROP, EditGeometry.MIN_CROP * aspect), most))
    val h = w / aspect
    return EditRect(if (sx > 0f) ax else ax - w, if (sy > 0f) ay else ay - h, w, h)
}

/** [rect] moved by ([dx], [dy]); it stops at the frame's edges instead of shrinking. */
public fun moveCrop(rect: EditRect, dx: Float, dy: Float, frame: PixelSize): EditRect {
    val fw = frame.width.toFloat()
    val fh = frame.height.toFloat()
    val w = min(rect.width, fw)
    val h = min(rect.height, fh)
    return EditRect((rect.x + dx).coerceIn(0f, max(0f, fw - w)), (rect.y + dy).coerceIn(0f, max(0f, fh - h)), w, h)
}

/** The largest crop of width / height = [aspect] centred in [frame] (an avatar opens with a centred square). */
public fun centeredAspectCrop(frame: PixelSize, aspect: Float): EditRect {
    val fw = frame.width.toFloat()
    val fh = frame.height.toFloat()
    if (aspect <= 0f) return fullCrop(frame)
    var w = fw
    var h = w / aspect
    if (h > fh) {
        h = fh
        w = h * aspect
    }
    return EditRect((fw - w) / 2f, (fh - h) / 2f, w, h)
}
