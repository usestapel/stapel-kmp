package stapel.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.image.ImageRequest
import stapel.image.StapelImage
import stapel.tokens.ThemeMode
import stapel.ui.skin.FoundationSkin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private object Solid : StapelImages {
    private val painter = ColorPainter(Color.Gray)

    @Composable
    override fun painter(source: String): Painter = painter

    @Composable
    override fun load(request: ImageRequest): StapelImageState = StapelImageState.Ready(painter)
}

@OptIn(ExperimentalTestApi::class)
class SystemBarsTest {
    @Test
    fun theOutermostThemeOwnsTheBarsAndTheViewerTurnsThemDarkWhileItIsUp() = runComposeUiTest {
        var viewer by mutableStateOf(false)
        var lightSubtree by mutableStateOf(false)
        var outer: SystemBarRequests? = null
        var inner: SystemBarRequests? = null
        setStapelContent {
            StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light) {
                outer = LocalSystemBarRequests.current
                // A nested theme (another mode for a subtree) shares the window's bars, it does not own them.
                StapelTheme(skin = FoundationSkin, mode = ThemeMode.Dark) {
                    inner = LocalSystemBarRequests.current
                    if (lightSubtree) StapelSystemBars(darkBackground = false)
                }
                CompositionLocalProvider(LocalStapelImages provides Solid) {
                    Box(Modifier.size(390.dp, 800.dp)) {
                        if (viewer) {
                            StapelMediaViewer(listOf(StapelImage("cdn", "https://cdn.test/a.jpg")), 0, { viewer = false }, insets = WindowInsets(0, 0, 0, 0))
                        }
                    }
                }
            }
        }
        waitForIdle()
        val bars = requireNotNull(outer)
        assertEquals(bars, inner)
        assertNull(bars.darkBackground, "no request: the outermost theme's mode decides")

        viewer = true
        waitForIdle()
        assertEquals(true, bars.darkBackground, "the viewer's backdrop is dark in a light theme")

        lightSubtree = true
        waitForIdle()
        assertEquals(false, bars.darkBackground, "the newest request wins")

        lightSubtree = false
        viewer = false
        waitForIdle()
        assertNull(bars.darkBackground, "both gone: the theme's mode again")
    }
}
