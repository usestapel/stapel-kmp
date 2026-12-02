package stapel.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import org.jetbrains.compose.resources.vectorResource
import stapel.ui.generated.resources.Res
import stapel.ui.generated.resources.allDrawableResources

/**
 * A neutral icon id (kebab-case semantic name, the nav contract's vocabulary).
 *
 * @property id the id (`bell`, `arrow-back`).
 * @property autoMirror mirror in right-to-left layouts (directional glyphs).
 */
@Immutable
public class StapelIcon(public val id: String, public val autoMirror: Boolean = false) {
    /** Equal ids are equal icons. */
    override fun equals(other: Any?): Boolean = other is StapelIcon && other.id == id && other.autoMirror == autoMirror

    /** Hash of [id] and [autoMirror]. */
    override fun hashCode(): Int = id.hashCode() * 31 + autoMirror.hashCode()

    /** The id. */
    override fun toString(): String = id
}

/** Resolves icon ids to vectors (composable: a set may load its glyphs from resources). */
public fun interface StapelIconSet {
    /** The vector for [id], or null when this set does not draw it. */
    @Composable
    public fun resolve(id: String): ImageVector?
}

/** This set first, [fallback] for ids it does not draw: `MyIcons.orElse(StapelIcons)`. */
public fun StapelIconSet.orElse(fallback: StapelIconSet): StapelIconSet = StapelIconSet { resolve(it) ?: fallback.resolve(it) }

/** The ids the default set draws. */
public object StapelIconIds {
    /** Back navigation. */
    public val ArrowBack: StapelIcon = StapelIcon("arrow-back", autoMirror = true)

    /** Close / dismiss. */
    public val Close: StapelIcon = StapelIcon("close")

    /** Check mark. */
    public val Check: StapelIcon = StapelIcon("check")

    /** Disclosure chevron. */
    public val ChevronRight: StapelIcon = StapelIcon("chevron-right", autoMirror = true)

    /** Expand chevron. */
    public val ChevronDown: StapelIcon = StapelIcon("chevron-down")

    /** Show (password). */
    public val Eye: StapelIcon = StapelIcon("eye")

    /** Hide (password). */
    public val EyeOff: StapelIcon = StapelIcon("eye-off")

    /** Error status. */
    public val AlertCircle: StapelIcon = StapelIcon("alert-circle")

    /** Warning status. */
    public val AlertTriangle: StapelIcon = StapelIcon("alert-triangle")

    /** Information status. */
    public val Info: StapelIcon = StapelIcon("info")

    /** Success status. */
    public val CheckCircle: StapelIcon = StapelIcon("check-circle")

    /** More actions. */
    public val More: StapelIcon = StapelIcon("more")

    /** Reload. */
    public val Refresh: StapelIcon = StapelIcon("refresh")

    /** E-mail. */
    public val Mail: StapelIcon = StapelIcon("mail")

    /** Phone. */
    public val Phone: StapelIcon = StapelIcon("phone")

    /** Lock / password. */
    public val Lock: StapelIcon = StapelIcon("lock")

    /** Key / passkey. */
    public val Key: StapelIcon = StapelIcon("key")

    /** User / account. */
    public val User: StapelIcon = StapelIcon("user")

    /** Sign in. */
    public val LogIn: StapelIcon = StapelIcon("log-in", autoMirror = true)

    /** Sign out. */
    public val LogOut: StapelIcon = StapelIcon("log-out", autoMirror = true)

    /** Settings. */
    public val Settings: StapelIcon = StapelIcon("settings")

    /** Home. */
    public val Home: StapelIcon = StapelIcon("home")

    /** Notifications. */
    public val Bell: StapelIcon = StapelIcon("bell")

    /** Search. */
    public val Search: StapelIcon = StapelIcon("search")

    /** Add. */
    public val Plus: StapelIcon = StapelIcon("plus")

    /** Remove one (a stepper's decrement). */
    public val Minus: StapelIcon = StapelIcon("minus")

    /** Security. */
    public val ShieldCheck: StapelIcon = StapelIcon("shield-check")

    /** A device / session. */
    public val Device: StapelIcon = StapelIcon("device")

    /** A conversation / chat (a speech bubble). */
    public val Message: StapelIcon = StapelIcon("message")

    /** Apps / a catalogue of sections (a two by two grid). */
    public val Apps: StapelIcon = StapelIcon("apps")

    /** Microphone (voice, recording). */
    public val Microphone: StapelIcon = StapelIcon("microphone")

    /** Camera. */
    public val Camera: StapelIcon = StapelIcon("camera")

    /** A picture / photos. */
    public val Image: StapelIcon = StapelIcon("image")

    /** A place / location (a map pin). */
    public val MapPin: StapelIcon = StapelIcon("map-pin")

    /** People / contacts. */
    public val Users: StapelIcon = StapelIcon("users")

    /** Calendar / a date. */
    public val Calendar: StapelIcon = StapelIcon("calendar")

    /** Bluetooth. */
    public val Bluetooth: StapelIcon = StapelIcon("bluetooth")

    /** Activity / motion (a pulse line). */
    public val Activity: StapelIcon = StapelIcon("activity")

    /** Target / tracking. */
    public val Target: StapelIcon = StapelIcon("target")

    /** Attach (a paper clip). */
    public val Paperclip: StapelIcon = StapelIcon("paperclip")

    /** Send / upload (an arrow up). */
    public val ArrowUp: StapelIcon = StapelIcon("arrow-up")

    /** Play (a solid triangle pointing to the end). */
    public val Play: StapelIcon = StapelIcon("play", autoMirror = true)

    /** Pause (two solid bars). */
    public val Pause: StapelIcon = StapelIcon("pause")

    /** Delete (a bin). */
    public val Delete: StapelIcon = StapelIcon("delete")

    /** Edit / freehand drawing (a pencil). */
    public val Pencil: StapelIcon = StapelIcon("pencil")

    /** An arrow pointing up and to the end (an arrow tool, an external link). */
    public val ArrowUpRight: StapelIcon = StapelIcon("arrow-up-right")

    /** A straight line (a line tool). */
    public val Line: StapelIcon = StapelIcon("line")

    /** A rectangle outline (a shape tool). */
    public val Square: StapelIcon = StapelIcon("square")

    /** Text (a type tool). */
    public val Type: StapelIcon = StapelIcon("type")

    /** Undo. */
    public val Undo: StapelIcon = StapelIcon("undo", autoMirror = true)

    /** Redo. */
    public val Redo: StapelIcon = StapelIcon("redo", autoMirror = true)

    /** Rotate counter-clockwise (the direction is the picture's, never mirrored). */
    public val RotateCcw: StapelIcon = StapelIcon("rotate-ccw")

    /** Rotate clockwise (never mirrored). */
    public val RotateCw: StapelIcon = StapelIcon("rotate-cw")

    /** Back to the original (a circular arrow). */
    public val RotateReset: StapelIcon = StapelIcon("rotate-reset")

    /** Flip left to right. */
    public val FlipHorizontal: StapelIcon = StapelIcon("flip-horizontal")

    /** Flip top to bottom. */
    public val FlipVertical: StapelIcon = StapelIcon("flip-vertical")

    /** Crop. */
    public val Crop: StapelIcon = StapelIcon("crop")

    /** The generic square drawn for an id no set knows. */
    public val Unknown: StapelIcon = StapelIcon("unknown")
}

// 24 x 24 stroke glyphs (stroke 1.75, round caps and joins, square corners), drawn for this set; the
// transport glyphs (play, pause) are solid, the convention for media controls. They are vector drawables in
// `composeResources/drawable/stapel_icon_<id with underscores>.xml` (Compose Multiplatform resources,
// packaged with the library for every target).
private val DRAWN: List<String> = listOf(
    "arrow-back",
    "close",
    "check",
    "chevron-right",
    "chevron-down",
    "eye",
    "eye-off",
    "alert-circle",
    "alert-triangle",
    "info",
    "check-circle",
    "more",
    "refresh",
    "mail",
    "phone",
    "lock",
    "key",
    "user",
    "log-in",
    "log-out",
    "settings",
    "home",
    "bell",
    "search",
    "plus",
    "minus",
    "shield-check",
    "device",
    "message",
    "apps",
    "microphone",
    "camera",
    "image",
    "map-pin",
    "users",
    "calendar",
    "bluetooth",
    "activity",
    "target",
    "paperclip",
    "arrow-up",
    "play",
    "pause",
    "delete",
    "pencil",
    "arrow-up-right",
    "line",
    "square",
    "type",
    "undo",
    "redo",
    "rotate-ccw",
    "rotate-cw",
    "rotate-reset",
    "flip-horizontal",
    "flip-vertical",
    "crop",
    "unknown",
)

/** The default icon set (the ids of [StapelIconIds]); tint comes from the caller. */
public val StapelIcons: StapelIconSet = object : StapelIconSet {
    @Composable
    override fun resolve(id: String): ImageVector? {
        if (id !in DRAWN) return null
        val resource = Res.allDrawableResources["stapel_icon_" + id.replace('-', '_')] ?: return null
        return vectorResource(resource)
    }
}

/** The ids the default set draws (for coverage tests). */
public val StapelIconIdsDrawn: Set<String> get() = DRAWN.toSet()

/**
 * The vector [StapelTheme.icons] draws for [icon] (the default set's glyph for an id the theme's set
 * does not draw, the unknown square for an id no set draws). A directional [StapelIcon.autoMirror] icon
 * is always mirrored in right-to-left layouts, also when the set's vector does not say so itself.
 */
@Composable
public fun stapelIconVector(icon: StapelIcon): ImageVector {
    val set = StapelTheme.icons
    val vector = set.resolve(icon.id) ?: StapelIcons.resolve(icon.id) ?: StapelIcons.resolve(StapelIconIds.Unknown.id)!!
    return if (icon.autoMirror && !vector.autoMirror) remember(vector) { vector.autoMirrored() } else vector
}

/** A copy of this vector that mirrors itself in right-to-left layouts. */
internal fun ImageVector.autoMirrored(): ImageVector {
    val builder = ImageVector.Builder(
        name = name, defaultWidth = defaultWidth, defaultHeight = defaultHeight,
        viewportWidth = viewportWidth, viewportHeight = viewportHeight,
        tintColor = tintColor, tintBlendMode = tintBlendMode, autoMirror = true,
    )
    copyChildren(root, builder)
    return builder.build()
}

private fun copyChildren(group: VectorGroup, builder: ImageVector.Builder) {
    for (node in group) {
        when (node) {
            is VectorPath -> builder.addPath(
                pathData = node.pathData, pathFillType = node.pathFillType, name = node.name,
                fill = node.fill, fillAlpha = node.fillAlpha, stroke = node.stroke, strokeAlpha = node.strokeAlpha,
                strokeLineWidth = node.strokeLineWidth, strokeLineCap = node.strokeLineCap, strokeLineJoin = node.strokeLineJoin,
                strokeLineMiter = node.strokeLineMiter, trimPathStart = node.trimPathStart, trimPathEnd = node.trimPathEnd,
                trimPathOffset = node.trimPathOffset,
            )
            is VectorGroup -> {
                builder.addGroup(
                    name = node.name, rotate = node.rotation, pivotX = node.pivotX, pivotY = node.pivotY,
                    scaleX = node.scaleX, scaleY = node.scaleY, translationX = node.translationX, translationY = node.translationY,
                    clipPathData = node.clipPathData,
                )
                copyChildren(node, builder)
                builder.clearGroup()
            }
        }
    }
}
