package stapel.listings.seller.ui.demo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.dp
import stapel.image.ImageRequest
import stapel.listings.error.ListingsError
import stapel.result.TransportFailure
import stapel.showcase.CanvasOptions
import stapel.showcase.Story
import stapel.showcase.StoryKind
import stapel.showcase.StoryScope
import stapel.showcase.StoryState
import stapel.showcase.StoryTarget
import stapel.ui.LocalStapelImages
import stapel.ui.StapelImageState
import stapel.ui.StapelImages
import stapel.ui.StapelTheme

internal val ru = StoryState("ru", "Russian", locale = "ru")
internal val wide = StoryState("wide", "Wide window", width = 1024.dp)
internal val offline = ListingsError.of(TransportFailure.Offline("demo"))

/** A story of [screen] in the window of a phone. */
internal fun story(id: String, title: String, vararg states: StoryState, screen: String, canvas: CanvasOptions = CanvasOptions(), content: @Composable StoryScope.() -> Unit): Story = Story(
    id, title, "Selling", StoryKind.Screen,
    states = if (states.isEmpty()) emptyList() else listOf(StoryState.Default) + states,
    covers = setOf(StoryTarget.Screen(screen)), canvas = canvas,
) { SamplePictures { content() } }

/** A picture drawn from role colours: a horizon with a hill, so that a cut or a turned photo shows. */
private class Landscape(private val sky: Color, private val hill: Color, private val sun: Color) : Painter() {
    override val intrinsicSize: Size = Size(800f, 600f)
    override fun DrawScope.onDraw() {
        drawRect(sky)
        drawCircle(sun, radius = size.minDimension * 0.1f, center = center.copy(x = size.width * 0.75f, y = size.height * 0.28f))
        drawPath(
            Path().apply {
                moveTo(0f, size.height)
                lineTo(0f, size.height * 0.75f)
                quadraticTo(size.width * 0.35f, size.height * 0.35f, size.width * 0.6f, size.height * 0.7f)
                quadraticTo(size.width * 0.8f, size.height * 0.55f, size.width, size.height * 0.8f)
                lineTo(size.width, size.height)
                close()
            },
            hill,
        )
    }
}

/** Draws every picture at once: stories load nothing. */
@Composable
private fun SamplePictures(content: @Composable () -> Unit) {
    val colors = StapelTheme.colors
    val picture = Landscape(colors.infoBg, colors.success, colors.warning)
    val images = object : StapelImages {
        @Composable
        override fun painter(source: String): Painter = picture

        @Composable
        override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(picture)
    }
    CompositionLocalProvider(LocalStapelImages provides images, content = content)
}
