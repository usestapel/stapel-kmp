package stapel.glass

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.ImageFilter
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

internal actual val platformGlassSupport: GlassSupport = GlassSupport.Full

private val lensEffect: RuntimeEffect by lazy { RuntimeEffect.makeForShader(LENS_SHADER) }

internal actual fun glassEffect(size: Size, radius: Float, blur: Float, lens: Pair<Float, Float>?): RenderEffect? {
    // Skia's sigma is about half the radius the platforms name.
    val blurred = if (blur > 0f) ImageFilter.makeBlur(blur / 2f, blur / 2f, FilterTileMode.CLAMP) else null
    if (lens == null) return blurred?.asComposeRenderEffect()
    val builder = RuntimeShaderBuilder(lensEffect)
    builder.uniform("size", size.width, size.height)
    builder.uniform("radius", radius)
    builder.uniform("bevel", lens.first)
    builder.uniform("displacement", lens.second)
    return ImageFilter.makeRuntimeShader(builder, "content", blurred).asComposeRenderEffect()
}
