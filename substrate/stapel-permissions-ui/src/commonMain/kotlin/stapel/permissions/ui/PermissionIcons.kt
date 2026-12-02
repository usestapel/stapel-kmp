package stapel.permissions.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import stapel.permissions.PermissionKind
import stapel.ui.StapelIconSet
import stapel.ui.StapelIcons

/**
 * Glyphs for the predefined kinds, keyed by the kind's id (a scenario's default icon id): 24 × 24
 * strokes in the default set's style (stroke 1.75, round caps), drawn here because the default
 * `stapel-ui` set has no microphone, camera, picture, pin, people, calendar, Bluetooth, activity or
 * target glyph. Notifications use the default set's `bell`. An app's own icon set (the theme's) wins:
 * the host asks it first for the scenario's icon id.
 */
public val PermissionIcons: StapelIconSet = object : StapelIconSet {
    @Composable
    override fun resolve(id: String): ImageVector? = when (id) {
        PermissionKind.Notifications.id, PermissionKind.NotificationsProvisional.id -> StapelIcons.resolve("bell")
        else -> GLYPHS[id]
    }
}

private fun glyph(name: String, draw: PathBuilder.() -> Unit): ImageVector =
    ImageVector.Builder(name = name, defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.75f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = draw,
        )
        .build()

private fun PathBuilder.circle(cx: Float, cy: Float, r: Float) {
    moveTo(cx - r, cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx + r, y1 = cy)
    arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = true, x1 = cx - r, y1 = cy)
    close()
}

private fun PathBuilder.rounded(left: Float, top: Float, right: Float, bottom: Float, r: Float) {
    moveTo(left + r, top)
    lineTo(right - r, top)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = right, y1 = top + r)
    lineTo(right, bottom - r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = right - r, y1 = bottom)
    lineTo(left + r, bottom)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = left, y1 = bottom - r)
    lineTo(left, top + r)
    arcTo(r, r, 0f, isMoreThanHalf = false, isPositiveArc = true, x1 = left + r, y1 = top)
    close()
}

private val microphone = glyph("microphone") {
    rounded(9f, 2.5f, 15f, 14.5f, 3f)
    moveTo(5.5f, 11f)
    curveTo(5.5f, 14.6f, 8.4f, 17.5f, 12f, 17.5f)
    curveTo(15.6f, 17.5f, 18.5f, 14.6f, 18.5f, 11f)
    moveTo(12f, 17.5f)
    lineTo(12f, 21.5f)
    moveTo(8.5f, 21.5f)
    lineTo(15.5f, 21.5f)
}

private val camera = glyph("camera") {
    moveTo(3f, 9f)
    curveTo(3f, 7.9f, 3.9f, 7f, 5f, 7f)
    lineTo(7.5f, 7f)
    lineTo(9f, 4.5f)
    lineTo(15f, 4.5f)
    lineTo(16.5f, 7f)
    lineTo(19f, 7f)
    curveTo(20.1f, 7f, 21f, 7.9f, 21f, 9f)
    lineTo(21f, 18f)
    curveTo(21f, 19.1f, 20.1f, 20f, 19f, 20f)
    lineTo(5f, 20f)
    curveTo(3.9f, 20f, 3f, 19.1f, 3f, 18f)
    close()
    circle(12f, 13.25f, 3.5f)
}

private val picture = glyph("picture") {
    rounded(3f, 4f, 21f, 20f, 2f)
    circle(8.5f, 9.5f, 1.75f)
    moveTo(21f, 15.5f)
    lineTo(16f, 10.5f)
    lineTo(5f, 20f)
}

private val pin = glyph("pin") {
    moveTo(12f, 21.5f)
    curveTo(12f, 21.5f, 5f, 15f, 5f, 9.5f)
    curveTo(5f, 5.6f, 8.1f, 2.5f, 12f, 2.5f)
    curveTo(15.9f, 2.5f, 19f, 5.6f, 19f, 9.5f)
    curveTo(19f, 15f, 12f, 21.5f, 12f, 21.5f)
    close()
    circle(12f, 9.5f, 2.5f)
}

private val people = glyph("people") {
    circle(9f, 8f, 3.5f)
    moveTo(3f, 20f)
    curveTo(3f, 16.1f, 5.7f, 13.5f, 9f, 13.5f)
    curveTo(12.3f, 13.5f, 15f, 16.1f, 15f, 20f)
    moveTo(15.5f, 4.8f)
    curveTo(17f, 5.2f, 18f, 6.5f, 18f, 8f)
    curveTo(18f, 9.5f, 17f, 10.8f, 15.5f, 11.2f)
    moveTo(17.5f, 14f)
    curveTo(19.6f, 14.8f, 21f, 16.9f, 21f, 20f)
}

private val calendar = glyph("calendar") {
    rounded(3f, 5f, 21f, 21f, 2f)
    moveTo(3f, 10f)
    lineTo(21f, 10f)
    moveTo(8f, 3f)
    lineTo(8f, 7f)
    moveTo(16f, 3f)
    lineTo(16f, 7f)
}

private val bluetooth = glyph("bluetooth") {
    moveTo(6.5f, 7f)
    lineTo(17.5f, 17f)
    lineTo(12f, 22f)
    lineTo(12f, 2f)
    lineTo(17.5f, 7f)
    lineTo(6.5f, 17f)
}

private val activity = glyph("activity") {
    moveTo(2.5f, 12f)
    lineTo(6.5f, 12f)
    lineTo(9.5f, 4f)
    lineTo(14.5f, 20f)
    lineTo(17.5f, 12f)
    lineTo(21.5f, 12f)
}

private val target = glyph("target") {
    circle(12f, 12f, 9f)
    circle(12f, 12f, 3f)
    moveTo(12f, 1.5f)
    lineTo(12f, 5f)
    moveTo(12f, 19f)
    lineTo(12f, 22.5f)
    moveTo(1.5f, 12f)
    lineTo(5f, 12f)
    moveTo(19f, 12f)
    lineTo(22.5f, 12f)
}

private val shield = glyph("shield") {
    moveTo(12f, 2.5f)
    lineTo(19.5f, 5.5f)
    lineTo(19.5f, 11f)
    curveTo(19.5f, 15.8f, 16.3f, 19.6f, 12f, 21.5f)
    curveTo(7.7f, 19.6f, 4.5f, 15.8f, 4.5f, 11f)
    lineTo(4.5f, 5.5f)
    close()
    moveTo(9f, 12f)
    lineTo(11f, 14f)
    lineTo(15f, 10f)
}

private val GLYPHS: Map<String, ImageVector> = mapOf(
    PermissionKind.Microphone.id to microphone,
    PermissionKind.Camera.id to camera,
    PermissionKind.PhotosRead.id to picture,
    PermissionKind.PhotosAdd.id to picture,
    PermissionKind.PhotosPick.id to picture,
    PermissionKind.LocationWhenInUse.id to pin,
    PermissionKind.LocationAlways.id to pin,
    PermissionKind.Contacts.id to people,
    PermissionKind.Calendar.id to calendar,
    PermissionKind.Bluetooth.id to bluetooth,
    PermissionKind.Motion.id to activity,
    PermissionKind.Tracking.id to target,
    GENERIC to shield,
)

/** The ids [PermissionIcons] draws itself (for the coverage test). */
internal val PERMISSION_GLYPH_IDS: Set<String> get() = GLYPHS.keys
