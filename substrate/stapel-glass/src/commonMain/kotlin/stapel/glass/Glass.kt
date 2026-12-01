package stapel.glass

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.min

/** What the platform can draw. */
public enum class GlassSupport {
    /** No backdrop effect (Android below 12): glass is a flat surface. */
    None,

    /** Blur only (Android 12): no edge refraction. */
    Blur,

    /** Blur and the edge lens. */
    Full,
}

/** What this device can draw; decided once per process. */
public val glassSupport: GlassSupport get() = platformGlassSupport

/** Refraction at the rim: the outer [bevel] of the shape bends what is behind it by up to [displacement]. */
@Immutable
public class GlassLens(
    /** Width of the refracting rim. */
    public val bevel: Dp,
    /** The largest shift of the backdrop, at the very edge. */
    public val displacement: Dp,
)

/**
 * How a piece of glass looks.
 *
 * @property cornerRadius corner radius of the rounded rectangle, capped at half the shorter side (so a large value is a pill or a disc).
 * @property tint painted over the blurred backdrop (a surface colour at partial alpha).
 * @property fallback the opaque fill where glass cannot be drawn ([GlassSupport.None], no backdrop yet, glass inside its own backdrop).
 * @property blur blur radius of the backdrop; zero keeps it sharp.
 * @property lens edge refraction, or null.
 * @property border a hairline around the shape, or [Color.Unspecified] for none.
 * @property magnification scale of the backdrop about the centre (a magnifier is above 1).
 * @property underlay an opaque fill under the sampled backdrop, for a backdrop with transparent parts; [Color.Unspecified] for none.
 */
@Immutable
public class GlassStyle(
    public val cornerRadius: Dp,
    public val tint: Color,
    public val fallback: Color,
    public val blur: Dp = 20.dp,
    public val lens: GlassLens? = null,
    public val border: Color = Color.Unspecified,
    public val magnification: Float = 1f,
    public val underlay: Color = Color.Unspecified,
)

/**
 * Content captured for glass to sample. One capture per screen, any number of glass surfaces over it:
 * mark the content with [glassBackdrop], draw chrome above it with [glass].
 */
@Stable
public class GlassBackdrop internal constructor() {
    internal var layer: GraphicsLayer? by mutableStateOf(null)
    internal var origin: Offset by mutableStateOf(Offset.Zero)
    internal var recording: Boolean = false
}

/** A [GlassBackdrop] remembered in the composition. */
@Composable
public fun rememberGlassBackdrop(): GlassBackdrop = remember { GlassBackdrop() }

/** Captures this content as [backdrop] (it is still drawn in place). */
@Composable
public fun Modifier.glassBackdrop(backdrop: GlassBackdrop): Modifier {
    if (glassSupport == GlassSupport.None) return this
    val layer = rememberGraphicsLayer()
    return onGloballyPositioned { backdrop.origin = it.positionInRoot() }
        .drawWithContent {
            backdrop.recording = true
            try {
                layer.record { this@drawWithContent.drawContent() }
            } finally {
                backdrop.recording = false
            }
            backdrop.layer = layer
            drawLayer(layer)
        }
}

/**
 * Draws this element as glass over [backdrop]: the captured content behind it, blurred and refracted
 * at the rim, under [GlassStyle.tint]; the element's own content is drawn on top. The shape is clipped.
 *
 * Glass never samples a backdrop it is part of: a surface placed inside the content marked with the
 * same [backdrop] draws [GlassStyle.fallback] instead. So does every surface where [glassSupport] is
 * [GlassSupport.None].
 */
@Composable
public fun Modifier.glass(backdrop: GlassBackdrop, style: GlassStyle): Modifier {
    val layer = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    return onGloballyPositioned { origin = it.positionInRoot() }
        .drawWithContent {
            val radius = min(style.cornerRadius.toPx(), size.minDimension / 2f)
            val corner = CornerRadius(radius)
            val source = backdrop.layer
            if (source == null || glassSupport == GlassSupport.None || backdrop.recording) {
                drawRoundRect(style.fallback, cornerRadius = corner)
            } else {
                val shift = backdrop.origin - origin
                layer.record {
                    scale(style.magnification, style.magnification, pivot = Offset(size.width / 2f, size.height / 2f)) {
                        translate(shift.x, shift.y) { drawLayer(source) }
                    }
                }
                layer.renderEffect = glassEffect(size, radius, style.blur.toPx(), style.lens?.takeIf { glassSupport == GlassSupport.Full }?.let { it.bevel.toPx() to it.displacement.toPx() })
                layer.clip = true
                layer.setRoundRectOutline(Offset.Zero, size, radius)
                if (style.underlay != Color.Unspecified) drawRoundRect(style.underlay, cornerRadius = corner)
                drawLayer(layer)
                drawRoundRect(style.tint, cornerRadius = corner)
            }
            if (style.border != Color.Unspecified) {
                val stroke = HAIRLINE.toPx()
                drawRoundRect(
                    style.border,
                    topLeft = Offset(stroke / 2f, stroke / 2f),
                    size = Size(size.width - stroke, size.height - stroke),
                    cornerRadius = CornerRadius((radius - stroke / 2f).coerceAtLeast(0f)),
                    style = Stroke(stroke),
                )
            }
            drawContent()
        }
}

private val HAIRLINE = 0.5.dp

internal expect val platformGlassSupport: GlassSupport

/** The effect for a surface of [size] with corner [radius]: a blur of [blur] px, then the lens ([lens] = bevel to displacement, px). */
internal expect fun glassEffect(size: Size, radius: Float, blur: Float, lens: Pair<Float, Float>?): RenderEffect?

/**
 * The lens, in the shading language Skia and Android share: inside the rim the sample point moves
 * toward the centre along the shape's normal, by `displacement` at the edge falling to zero at `bevel`.
 */
internal const val LENS_SHADER: String = """
uniform shader content;
uniform float2 size;
uniform float radius;
uniform float bevel;
uniform float displacement;

half4 main(float2 xy) {
    float2 half_size = size * 0.5;
    float2 p = xy - half_size;
    float2 q = abs(p) - (half_size - float2(radius));
    float outside = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
    float depth = -outside;
    if (depth >= bevel || depth < 0.0 || bevel <= 0.0) {
        return content.eval(xy);
    }
    float2 n;
    if (q.x > 0.0 && q.y > 0.0) {
        n = normalize(q);
    } else if (q.x > q.y) {
        n = float2(1.0, 0.0);
    } else {
        n = float2(0.0, 1.0);
    }
    n *= sign(p);
    float t = 1.0 - depth / bevel;
    float bend = 1.0 - sqrt(max(0.0, 1.0 - t * t));
    return content.eval(xy - n * displacement * bend);
}
"""
