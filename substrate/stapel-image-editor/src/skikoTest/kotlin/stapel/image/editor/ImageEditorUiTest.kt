package stapel.image.editor

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import stapel.image.PixelSize
import stapel.image.edit.EditRect
import stapel.image.edit.EditShape
import stapel.image.edit.EditTool
import stapel.image.edit.ImageEdit
import stapel.tokens.StapelDefaultTokens
import stapel.tokens.ThemeMode
import stapel.ui.StapelInput
import stapel.ui.StapelTheme
import stapel.ui.skin.FoundationSkin
import stapel.ui.stapelLayout
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import stapel.ui.testing.setStapelContent

/**
 * The editor driven by real pointer input on the skiko targets (desktop and the iOS simulator). The
 * picture is 1000 × 1000 frame pixels drawn into the canvas, so gesture distances map 1:1-ish to marks.
 */
private fun EditorViewport.screen(p: stapel.image.edit.EditPoint): Offset = toScreen(p).let { Offset(it.x, it.y) }

@OptIn(ExperimentalTestApi::class)
class ImageEditorUiTest {
    private val display = PixelSize(1000, 1000)
    private val picture = ImageBitmap(100, 100)

    private class Outcome {
        var cancelled = 0
        var done: ImageEdit? = null
    }

    private fun ComposeUiTest.editor(
        options: ImageEditorOptions = ImageEditorOptions(),
        initial: ImageEdit? = null,
        rtl: Boolean = false,
        prepare: (ImageEditorState) -> Unit = {},
    ): Pair<ImageEditorState, Outcome> {
        val outcome = Outcome()
        val state = ImageEditorState(display, initial ?: options.startEdit(display), options).also(prepare)
        setStapelContent {
            Themed(rtl) {
                Box(Modifier.size(390.dp, 760.dp)) {
                    ImageEditor(picture, state, onCancel = { outcome.cancelled++ }, onDone = { outcome.done = it })
                }
            }
        }
        waitForIdle()
        return state to outcome
    }

    @Composable
    private fun Themed(rtl: Boolean, content: @Composable () -> Unit) {
        StapelTheme(skin = FoundationSkin, mode = ThemeMode.Light, layout = stapelLayout(StapelDefaultTokens, 390.dp, StapelInput.Touch, 44.dp), reduceMotion = true) {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr, content = content)
        }
    }

    @Test
    fun oneFingerDrawsAShape() = runComposeUiTest {
        val (state, _) = editor { it.tool = EditTool.Arrow }
        onNodeWithTag(ImageEditorTags.CANVAS).performTouchInput {
            down(0, center - Offset(80f, 0f))
            for (i in 1..10) moveTo(0, center - Offset(80f - 16f * i, 0f))
            up(0)
        }
        waitForIdle()
        val arrow = assertIs<EditShape.Arrow>(state.edit.shapes.single())
        assertTrue(arrow.to.x > arrow.from.x + 100f, "drawn left to right in frame pixels: $arrow")
        assertEquals(1f, state.zoom)
    }

    @Test
    fun twoFingersZoomAndPanAndNeverDraw() = runComposeUiTest {
        val (state, _) = editor { it.tool = EditTool.Pencil }
        onNodeWithTag(ImageEditorTags.CANVAS).performTouchInput {
            down(0, center - Offset(30f, 0f))
            down(1, center + Offset(30f, 0f))
            for (i in 1..10) {
                moveTo(0, center - Offset(30f + 10f * i, 0f))
                moveTo(1, center + Offset(30f + 10f * i, 0f))
            }
            up(0)
            up(1)
        }
        waitForIdle()
        assertTrue(state.edit.shapes.isEmpty(), "two fingers draw nothing: ${state.edit.shapes}")
        assertTrue(state.zoom > 2f, "pinched open: ${state.zoom}")
        assertTrue(state.stroke.isEmpty())
    }

    @Test
    fun aSecondFingerJoiningAStrokeDropsIt() = runComposeUiTest {
        val (state, _) = editor { it.tool = EditTool.Pencil }
        onNodeWithTag(ImageEditorTags.CANVAS).performTouchInput {
            down(0, center)
            for (i in 1..6) moveTo(0, center + Offset(12f * i, 6f * i))
            down(1, center + Offset(0f, 120f))
            for (i in 1..6) moveTo(1, center + Offset(0f, 120f + 10f * i))
            up(1)
            moveTo(0, center + Offset(150f, 150f))
            up(0)
        }
        waitForIdle()
        assertTrue(state.edit.shapes.isEmpty(), "the stroke a second finger joined is dropped: ${state.edit.shapes}")
        assertTrue(state.panY != 0f || state.zoom != 1f, "the two-finger part moved the view")
    }

    @Test
    fun aCornerIsGrabbedWithin44DpAndTheInsideMovesTheCrop() = runComposeUiTest {
        val crop = EditRect(200f, 200f, 600f, 600f)
        val (state, _) = editor(ImageEditorOptions(initialMode = EditorMode.Crop), ImageEdit(display, crop = crop))
        val node = onNodeWithTag(ImageEditorTags.CANVAS)
        val size = node.fetchSemanticsNode().size
        val vp = viewportOf(state, size.width.toFloat(), size.height.toFloat(), 16f * density.density)
        val corner = vp.screen(stapel.image.edit.EditPoint(crop.x, crop.y))
        // 30 dp diagonal from the corner, outside the crop: still the corner (44 dp radius).
        val near = corner - Offset(21f, 21f) * density.density
        node.performTouchInput {
            down(0, near)
            for (i in 1..8) moveTo(0, near + Offset(8f * i, 8f * i))
            up(0)
        }
        waitForIdle()
        val resized = assertNotNull(state.edit.crop)
        assertTrue(resized.x > crop.x + 20f && abs(resized.right - crop.right) < 0.5f, "top-left dragged, right edge stays: $resized")
        // Inside, far from every corner: the whole frame moves.
        val inside = vp.screen(stapel.image.edit.EditPoint(resized.x + resized.width / 2f, resized.y + resized.height / 2f))
        node.performTouchInput {
            down(0, inside)
            for (i in 1..8) moveTo(0, inside + Offset(5f * i, 0f))
            up(0)
        }
        waitForIdle()
        val moved = assertNotNull(state.edit.crop)
        assertEquals(resized.width, moved.width, 0.5f, "moving keeps the size")
        assertTrue(moved.x > resized.x)
        // 70 dp diagonal from the corner, outside the crop: misses everything.
        val far = vp.screen(stapel.image.edit.EditPoint(moved.x, moved.y)) - Offset(50f, 50f) * density.density
        node.performTouchInput {
            down(0, far)
            for (i in 1..8) moveTo(0, far + Offset(8f * i, 8f * i))
            up(0)
        }
        waitForIdle()
        assertEquals(moved, state.edit.crop, "a touch beyond the grab radius and outside the crop changes nothing")
    }

    @Test
    fun undoRedoAndDoneThroughTheButtons() = runComposeUiTest {
        val (state, outcome) = editor { it.apply(ImageEdit(display, shapes = listOf(EditShape.Rect(it.color, 6f, EditRect(10f, 10f, 100f, 100f))))) }
        onNodeWithTag(ImageEditorTags.UNDO).performClick()
        waitForIdle()
        assertTrue(state.edit.shapes.isEmpty())
        onNodeWithTag(ImageEditorTags.REDO).performClick()
        waitForIdle()
        assertEquals(1, state.edit.shapes.size)
        onNodeWithTag(ImageEditorTags.DONE).performClick()
        waitForIdle()
        assertEquals(state.edit, outcome.done)
    }

    @Test
    fun cancelWithChangesAsksFirst() = runComposeUiTest {
        val (_, outcome) = editor { it.apply(it.edit.copy(quarterTurns = 1)) }
        onNodeWithTag(ImageEditorTags.CANCEL).performClick()
        waitForIdle()
        assertEquals(0, outcome.cancelled, "not yet: the discard confirmation shows")
        onNodeWithText("Discard").performClick()
        waitForIdle()
        assertEquals(1, outcome.cancelled)
    }

    @Test
    fun cancelWithoutChangesLeavesAtOnce() = runComposeUiTest {
        val (_, outcome) = editor()
        onNodeWithTag(ImageEditorTags.CANCEL).performClick()
        waitForIdle()
        assertEquals(1, outcome.cancelled)
    }

    @Test
    fun theTextToolTapsOpenTheDialogAndAddALabel() = runComposeUiTest {
        val (state, _) = editor { it.tool = EditTool.Text }
        onNodeWithTag(ImageEditorTags.CANVAS).performTouchInput { click(center) }
        waitForIdle()
        assertNotNull(state.textAt)
        onNodeWithTag("stapel.image_editor.text.field").performTextInput("Here")
        onNodeWithTag("stapel.image_editor.text.add").performClick()
        waitForIdle()
        assertNull(state.textAt)
        assertEquals("Here", assertIs<EditShape.Text>(state.edit.shapes.single()).text)
    }

    @Test
    fun everyControlHasAnAccessibleName() = runComposeUiTest {
        for (mode in EditorMode.entries) {
            val state = ImageEditorState(display, ImageEdit(display), ImageEditorOptions(initialMode = mode))
            setStapelContent { Themed(false) { Box(Modifier.size(390.dp, 760.dp)) { ImageEditor(picture, state, {}, {}) } } }
            waitForIdle()
            val clickable = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)).fetchSemanticsNodes()
            assertTrue(clickable.size >= if (mode == EditorMode.Draw) 15 else 8, "$mode: ${clickable.size} controls")
            for (n in clickable) {
                val described = n.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
                val text = n.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
                    ?: n.children.firstNotNullOfOrNull { c -> c.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text }
                assertTrue(!described.isNullOrBlank() || !text.isNullOrBlank(), "$mode: a control without a name: ${n.config}")
            }
            assertEquals(
                "Picture being edited",
                onNodeWithTag(ImageEditorTags.CANVAS).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].single(),
            )
        }
    }

    @Test
    fun rightToLeftMirrorsTheChromeNotThePicture() = runComposeUiTest {
        val (state, _) = editor(rtl = true) { it.tool = EditTool.Arrow }
        val cancel = onNodeWithTag(ImageEditorTags.CANCEL).fetchSemanticsNode().boundsInRoot
        val done = onNodeWithTag(ImageEditorTags.DONE).fetchSemanticsNode().boundsInRoot
        assertTrue(cancel.left > done.left, "cancel at the start (right) in RTL")
        onNodeWithTag(ImageEditorTags.CANVAS).performTouchInput {
            down(0, center - Offset(80f, 0f))
            for (i in 1..10) moveTo(0, center - Offset(80f - 16f * i, 0f))
            up(0)
        }
        waitForIdle()
        val arrow = assertIs<EditShape.Arrow>(state.edit.shapes.single())
        assertTrue(arrow.to.x > arrow.from.x, "the picture is not mirrored: a left-to-right drag stays left to right")
    }

    @Test
    fun theWheelZoomsAboutThePointerAndADragOffTheCropPans() = runComposeUiTest {
        val (state, _) = editor(ImageEditorOptions.Avatar, initial = ImageEdit(display, crop = EditRect(400f, 400f, 200f, 200f)))
        onNodeWithTag(ImageEditorTags.CANVAS).performMouseInput {
            moveTo(center)
            scroll(-3f)
        }
        waitForIdle()
        assertTrue(state.zoom > 1.4f, "three notches up zoom in: ${state.zoom}")
        val zoomed = state.zoom
        onNodeWithTag(ImageEditorTags.CANVAS).performMouseInput {
            moveTo(center)
            scroll(1f)
        }
        waitForIdle()
        assertTrue(state.zoom < zoomed, "a notch down zooms out: ${state.zoom}")
        // Zoomed, a drag that starts off the crop (above the square, on the picture) moves the view, not the crop.
        val crop = state.shownCrop
        state.zoom = 1.5f
        state.panX = 0f
        state.panY = 0f
        waitForIdle()
        val size = onNodeWithTag(ImageEditorTags.CANVAS).fetchSemanticsNode().size
        val vp = viewportOf(state, size.width.toFloat(), size.height.toFloat(), with(density) { 16.dp.toPx() })
        val off = vp.screen(stapel.image.edit.EditPoint(250f, 250f))
        onNodeWithTag(ImageEditorTags.CANVAS).performTouchInput {
            val start = off
            down(start)
            moveTo(start + Offset(60f, 0f))
            moveTo(start + Offset(120f, 0f))
            up()
        }
        waitForIdle()
        assertEquals(crop, state.shownCrop, "the crop stays")
        assertTrue(state.panX != 0f, "the view moved: ${state.panX}")
    }

    @Test
    fun theAvatarCropShadesEverythingButTheCircle() = runComposeUiTest {
        val white = ImageBitmap(100, 100).also { b ->
            androidx.compose.ui.graphics.Canvas(b).drawRect(0f, 0f, 100f, 100f, androidx.compose.ui.graphics.Paint().apply { color = androidx.compose.ui.graphics.Color.White })
        }
        val state = ImageEditorState(display, ImageEditorOptions.Avatar.startEdit(display), ImageEditorOptions.Avatar)
        setStapelContent {
            Themed(false) {
                Box(Modifier.size(390.dp, 760.dp)) { ImageEditor(white, state, onCancel = {}, onDone = {}) }
            }
        }
        waitForIdle()
        val node = onNodeWithTag(ImageEditorTags.CANVAS)
        val bounds = node.fetchSemanticsNode().size
        val pixels = node.captureToImage().toPixelMap()
        val vp = viewportOf(state, bounds.width.toFloat(), bounds.height.toFloat(), with(density) { 16.dp.toPx() })
        val crop = state.shownCrop
        val inside = vp.toScreen(stapel.image.edit.EditPoint(crop.x + crop.width / 2f, crop.y + crop.height / 2f))
        // A point inside the square but outside the circle: near the crop's top-left corner.
        val corner = vp.toScreen(stapel.image.edit.EditPoint(crop.x + crop.width * 0.08f, crop.y + crop.height * 0.08f))
        val centre = pixels[inside.x.toInt(), inside.y.toInt()]
        val cut = pixels[corner.x.toInt(), corner.y.toInt()]
        assertTrue(centre.red > 0.95f, "the circle shows the picture as it is: $centre")
        assertTrue(cut.red < 0.6f, "the square's corner, outside the circle, is shaded: $cut")
    }
}
