package stapel.ui.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import stapel.showcase.contract.assertSkinContract
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelIconIds
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.NavigationItemSpec
import stapel.ui.skin.NavigationSpec
import stapel.ui.skin.SkinChromeKey
import stapel.ui.stapelLayout
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class GlassSkinTest {
    private val items = listOf("home" to "Home", "chat" to "Chats", "me" to "Profile").map { (id, label) -> NavigationItemSpec(id, label, StapelIconIds.Info) }

    private fun ComposeUiTest.island(selected: () -> String, onSelect: (String) -> Unit, stripes: Boolean = false) = setContent {
        StapelTheme(skin = GlassSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
            Box(Modifier.size(390.dp, 300.dp).background(Color.White)) {
                GlassSkin.extension(SkinChromeKey).Host { contentArea ->
                    Column(Modifier.fillMaxSize().then(contentArea)) {
                        if (stripes) repeat(30) { Box(Modifier.fillMaxWidth().height(10.dp).background(if (it % 2 == 0) Color.Red else Color.Blue)) }
                    }
                    Box(Modifier.align(Alignment.BottomCenter)) { GlassSkin.NavigationBar(NavigationSpec(items, selected(), onSelect, "bar"), Modifier) }
                }
            }
        }
    }

    @Test
    fun theGlassSkinKeepsTheSkinContract() = runComposeUiTest { assertSkinContract(GlassSkin) }

    @Test
    fun theChromeFloats() {
        assertTrue(GlassSkin.extension(SkinChromeKey).floatingNavigation)
    }

    @Test
    fun theIslandIsAsWideAsItsDestinationsAndATapSelects() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it })
        val bar = onNodeWithTag("bar").getUnclippedBoundsInRoot()
        assertTrue(bar.right - bar.left < 240.dp, "three 60 dp destinations and the end padding, not the window's width (${bar.right - bar.left})")
        onNode(hasText("Chats")).performClick()
        waitForIdle()
        assertEquals("chat", selected)
        onNode(hasText("Chats")).assertIsSelected()
    }

    @Test
    fun aLongPressDragSelectsOnRelease() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it })
        onNodeWithTag("bar").performTouchInput {
            down(androidx.compose.ui.geometry.Offset(38f, centerY))
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
            moveBy(androidx.compose.ui.geometry.Offset(60f, 0f))
        }
        waitForIdle()
        assertEquals("home", selected, "nothing is selected while the finger is down")
        onNodeWithTag("bar").performTouchInput { up() }
        waitForIdle()
        assertEquals("me", selected, "released over the third destination")
    }

    @Test
    fun theIslandIsGlassOverTheContentBehindIt() = runComposeUiTest {
        var selected by mutableStateOf("home")
        island({ selected }, { selected = it }, stripes = true)
        val px = onNodeWithTag("bar").captureToImage().toPixelMap()
        // Over red and blue stripes, a frosted light surface: neither stripe colour survives, and it is not the opaque fill either.
        val c = px[px.width - 6, px.height / 2] // the end padding: no glyph, no selection pill
        assertTrue(c.red > 0.5f && c.blue > 0.5f && c.green > 0.3f, "tinted blur of the stripes ($c)")
        assertTrue(abs(c.red - c.green) > 0.02f || abs(c.blue - c.green) > 0.02f, "the backdrop still shows through ($c)")
    }
}
