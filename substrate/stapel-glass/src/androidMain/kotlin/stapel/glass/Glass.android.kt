package stapel.glass

import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.asComposeRenderEffect
import android.graphics.RenderEffect as AndroidRenderEffect

internal actual val platformGlassSupport: GlassSupport = when {
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> GlassSupport.Full
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> GlassSupport.Blur
    else -> GlassSupport.None
}

internal actual fun glassEffect(size: Size, radius: Float, blur: Float, lens: Pair<Float, Float>?): RenderEffect? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val blurred = if (blur > 0f) AndroidRenderEffect.createBlurEffect(blur, blur, Shader.TileMode.CLAMP) else null
    if (lens == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return blurred?.asComposeRenderEffect()
    val refracted = lensEffect(size, radius, lens)
    return (if (blurred == null) refracted else AndroidRenderEffect.createChainEffect(refracted, blurred)).asComposeRenderEffect()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun lensEffect(size: Size, radius: Float, lens: Pair<Float, Float>): AndroidRenderEffect {
    val shader = RuntimeShader(LENS_SHADER)
    shader.setFloatUniform("size", size.width, size.height)
    shader.setFloatUniform("radius", radius)
    shader.setFloatUniform("bevel", lens.first)
    shader.setFloatUniform("displacement", lens.second)
    return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content")
}
