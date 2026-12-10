package stapel.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class GlassTest {
    private val clear = Color.Transparent
    private val solid = Color(0xFF00FF00)

    private fun style(blur: Int = 12, lens: GlassLens? = null, magnification: Float = 1f) =
        GlassStyle(cornerRadius = 0.dp, tint = clear, fallback = solid, blur = blur.dp, lens = lens, magnification = magnification)

    private fun near(a: Color, b: Color, tolerance: Float = 0.04f) =
        abs(a.red - b.red) < tolerance && abs(a.green - b.green) < tolerance && abs(a.blue - b.blue) < tolerance

    /** Left half red, right half blue, with a 100 × 40 glass strip across the seam. */
    private fun androidx.compose.ui.test.ComposeUiTest.scene(style: GlassStyle, inside: Boolean = false) = setContent {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.size(200.dp, 100.dp)) {
            Row(Modifier.fillMaxSize().glassBackdrop(backdrop)) {
                Box(Modifier.size(100.dp, 100.dp).background(Color.Red))
                Box(Modifier.size(100.dp, 100.dp).background(Color.Blue)) {
                    if (inside) Box(Modifier.size(40.dp).glass(backdrop, style).testTag("inner"))
                }
            }
            if (!inside) Box(Modifier.align(Alignment.Center).size(100.dp, 40.dp).glass(backdrop, style).testTag("glass"))
        }
    }

    @Test
    fun sharpGlassShowsWhatIsBehindIt() = runComposeUiTest {
        scene(style(blur = 0))
        val px = onNodeWithTag("glass").captureToImage().toPixelMap()
        assertTrue(near(px[10, 20], Color.Red), "left of the seam is the red half (${px[10, 20]})")
        assertTrue(near(px[px.width - 10, 20], Color.Blue), "right of the seam is the blue half")
    }

    @Test
    fun blurMixesTheSeam() = runComposeUiTest {
        scene(style(blur = 12))
        val px = onNodeWithTag("glass").captureToImage().toPixelMap()
        val seam = px[px.width / 2 - 3, 20]
        assertTrue(seam.red > 0.2f && seam.blue > 0.2f, "three pixels left of the seam both halves show ($seam)")
        assertTrue(near(px[4, 20], Color.Red), "far from the seam the colour is unchanged (edges clamp, they do not darken)")
    }

    /** The seam sits [seamInset] dp inside the left edge of a 100 × 40 glass strip. */
    private fun androidx.compose.ui.test.ComposeUiTest.rimScene(style: GlassStyle, seamInset: Int) = setContent {
        val backdrop = rememberGlassBackdrop()
        Box(Modifier.size(200.dp, 100.dp)) {
            Row(Modifier.fillMaxSize().glassBackdrop(backdrop)) {
                Box(Modifier.size((50 + seamInset).dp, 100.dp).background(Color.Red))
                Box(Modifier.size((150 - seamInset).dp, 100.dp).background(Color.Blue))
            }
            Box(Modifier.align(Alignment.Center).size(100.dp, 40.dp).glass(backdrop, style).testTag("glass"))
        }
    }

    @Test
    fun theLensPullsTheRimInwardAndLeavesTheMiddleAlone() = runComposeUiTest {
        // Bevel 15, displacement 20: 5 px from the edge the sample moves 5.1 px inward, past a seam at 8.
        rimScene(style(blur = 0, lens = GlassLens(bevel = 15.dp, displacement = 20.dp)), seamInset = 8)
        val bent = onNodeWithTag("glass").captureToImage().toPixelMap()
        assertTrue(near(bent[5, 20], Color.Blue), "5 px in, the rim shows what lies beyond the seam (${bent[5, 20]})")
        assertTrue(near(bent[50, 20], Color.Blue) && near(bent[30, 20], Color.Blue), "inside the bevel nothing moves")
    }

    @Test
    fun withoutALensTheRimIsStraight() = runComposeUiTest {
        rimScene(style(blur = 0), seamInset = 8)
        val flat = onNodeWithTag("glass").captureToImage().toPixelMap()
        assertTrue(near(flat[5, 20], Color.Red), "the same pixel without the lens is still the red side")
    }

    @Test
    fun magnificationScalesAboutTheCentre() = runComposeUiTest {
        scene(style(blur = 0, magnification = 2f))
        val px = onNodeWithTag("glass").captureToImage().toPixelMap()
        assertTrue(near(px[px.width / 2 - 2, 20], Color.Red) && near(px[px.width / 2 + 2, 20], Color.Blue), "the seam stays in the middle")
    }

    @Test
    fun glassInsideItsOwnBackdropIsFlat() = runComposeUiTest {
        scene(style(), inside = true)
        val px = onNodeWithTag("inner").captureToImage().toPixelMap()
        assertTrue(near(px[px.width / 2, px.height / 2], solid), "the fallback, not a sample of itself")
    }

    /** Glass drawn in a graphics layer of its own (alpha, a lazy row, a transform) is drawn after the capture, not during it. */
    @Test
    fun glassInItsOwnLayerInsideItsBackdropIsFlat() = runComposeUiTest {
        setContent {
            val backdrop = rememberGlassBackdrop()
            Box(Modifier.size(200.dp, 100.dp).glassBackdrop(backdrop)) {
                Box(Modifier.fillMaxSize().background(Color.Red))
                Box(Modifier.size(40.dp).graphicsLayer { alpha = 0.99f }) {
                    Box(Modifier.fillMaxSize().glass(backdrop, style()).testTag("layered"))
                }
            }
        }
        val px = onNodeWithTag("layered").captureToImage().toPixelMap()
        assertTrue(near(px[px.width / 2, px.height / 2], solid, tolerance = 0.05f), "the fallback, not a sample of the layer it is drawn in (${px[px.width / 2, px.height / 2]})")
    }

    /**
     * Two sibling captures, each holding glass (in a layer of its own) that samples the other: sampling
     * would loop (A holds glass that records B, B holds glass that records A). Both draw the fallback.
     */
    @Test
    fun siblingCapturesSamplingEachOtherAreFlat() = runComposeUiTest {
        setContent {
            val a = rememberGlassBackdrop()
            val b = rememberGlassBackdrop()
            Row(Modifier.size(200.dp, 100.dp)) {
                Box(Modifier.size(100.dp).glassBackdrop(a).background(Color.Red)) {
                    Box(Modifier.size(40.dp).graphicsLayer { alpha = 0.99f }) { Box(Modifier.fillMaxSize().glass(b, style(blur = 0)).testTag("inA")) }
                }
                Box(Modifier.size(100.dp).glassBackdrop(b).background(Color.Blue)) {
                    Box(Modifier.size(40.dp).graphicsLayer { alpha = 0.99f }) { Box(Modifier.fillMaxSize().glass(a, style(blur = 0)).testTag("inB")) }
                }
            }
        }
        for (tag in listOf("inA", "inB")) {
            val px = onNodeWithTag(tag).captureToImage().toPixelMap()
            assertTrue(near(px[px.width / 2, px.height / 2], solid, tolerance = 0.05f), "$tag samples a sibling capture: the fallback (${px[px.width / 2, px.height / 2]})")
        }
    }

    /**
     * A shell's capture holding a card of glass with a glass button on it (both sampling the shell), and a
     * page: its own capture (red content) with a floating glass bar beside it, inside the shell's content.
     * The card and the button are inside the capture they sample: flat. The bar is outside the page's
     * capture and every capture around it (the shell's) is around the page's too: it samples the page.
     */
    @Test
    fun nestedShellCardButtonAndPageBarDrawFlatOrSampledByTheRule() = runComposeUiTest {
        setContent {
            val shell = rememberGlassBackdrop()
            val page = rememberGlassBackdrop()
            Box(Modifier.size(200.dp, 200.dp).glassBackdrop(shell).background(Color.Blue)) {
                Box(Modifier.size(100.dp, 60.dp).glass(shell, style(blur = 0)).testTag("card")) {
                    Box(Modifier.size(40.dp).graphicsLayer { alpha = 0.99f }) { Box(Modifier.fillMaxSize().glass(shell, style(blur = 0)).testTag("button")) }
                }
                Box(Modifier.offset(y = 80.dp).size(200.dp, 120.dp)) {
                    Box(Modifier.fillMaxSize().glassBackdrop(page).background(Color.Red))
                    Box(Modifier.size(80.dp, 40.dp).graphicsLayer { alpha = 0.99f }) { Box(Modifier.fillMaxSize().glass(page, style(blur = 0)).testTag("bar")) }
                }
            }
        }
        for (tag in listOf("card", "button")) {
            val px = onNodeWithTag(tag).captureToImage().toPixelMap()
            assertTrue(near(px[px.width - 4, px.height - 4], solid, tolerance = 0.05f), "$tag is inside the capture it samples: flat")
        }
        val bar = onNodeWithTag("bar").captureToImage().toPixelMap()
        assertTrue(near(bar[bar.width / 2, bar.height / 2], Color.Red, tolerance = 0.05f), "the page's bar samples the page (${bar[bar.width / 2, bar.height / 2]})")
    }

    @Test
    fun glassFollowsTheBackdropWhenItChanges() = runComposeUiTest {
        var shift = androidx.compose.runtime.mutableStateOf(0)
        setContent {
            val backdrop = rememberGlassBackdrop()
            Box(Modifier.size(200.dp, 100.dp)) {
                Box(Modifier.fillMaxSize().glassBackdrop(backdrop)) {
                    Row(Modifier.offset(x = shift.value.dp)) {
                        Box(Modifier.size(100.dp, 100.dp).background(Color.Red))
                        Box(Modifier.size(300.dp, 100.dp).background(Color.Blue))
                    }
                }
                Box(Modifier.align(Alignment.Center).size(100.dp, 40.dp).glass(backdrop, style(blur = 0)).testTag("glass"))
            }
        }
        assertTrue(near(onNodeWithTag("glass").captureToImage().toPixelMap()[10, 20], Color.Red))
        shift.value = -100
        waitForIdle()
        assertTrue(near(onNodeWithTag("glass").captureToImage().toPixelMap()[10, 20], Color.Blue), "the content moved: the glass shows the new content")
    }
}
