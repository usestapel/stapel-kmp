package stapel.image.editor

import stapel.i18n.I18nBundle
import stapel.image.PixelSize
import stapel.image.edit.CropHandle
import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import stapel.image.edit.EditShape
import stapel.image.edit.EditThickness
import stapel.image.edit.EditTool
import stapel.image.edit.ImageEdit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditorStateTest {
    private val display = PixelSize(2000, 1000)
    private fun state(options: ImageEditorOptions = ImageEditorOptions()) = ImageEditorState(display, options.startEdit(display), options)

    @Test
    fun aStrokeBecomesOneUndoableShape() {
        val s = state()
        s.tool = EditTool.Arrow
        s.thickness = EditThickness.Bold
        s.strokeStart(EditPoint(10f, 10f))
        s.strokeTo(EditPoint(50f, 10f), 1f)
        s.strokeTo(EditPoint(300f, 200f), 1f)
        assertIs<EditShape.Arrow>(s.strokeShape)
        s.strokeEnd()
        val arrow = assertIs<EditShape.Arrow>(s.edit.shapes.single())
        assertEquals(EditPoint(300f, 200f), arrow.to)
        assertEquals(20f, arrow.width, "bold on a 2000 px picture: 10 x 2")
        assertTrue(s.canUndo && s.hasChanges)
        s.undo()
        assertTrue(s.edit.shapes.isEmpty())
        assertFalse(s.hasChanges)
        s.redo()
        assertEquals(1, s.edit.shapes.size)
    }

    @Test
    fun aTapOrACancelledStrokeAddsNothing() {
        val s = state()
        s.strokeStart(EditPoint(10f, 10f))
        s.strokeEnd()
        s.strokeStart(EditPoint(10f, 10f))
        s.strokeTo(EditPoint(400f, 400f), 1f)
        s.strokeCancel()
        s.strokeEnd()
        assertTrue(s.edit.shapes.isEmpty())
        assertFalse(s.canUndo)
    }

    @Test
    fun textIsAddedAtThePointWithTheThicknessSize() {
        val s = state()
        s.thickness = EditThickness.Thin
        s.openText(EditPoint(100f, 100f))
        s.commitText("Look\nhere  ")
        val t = assertIs<EditShape.Text>(s.edit.shapes.single())
        assertEquals("Look\nhere", t.text)
        assertEquals(32f, t.size, "16 x 2")
        assertNull(s.textAt)
        s.openText(EditPoint(1f, 1f))
        s.commitText("   ")
        assertEquals(1, s.edit.shapes.size, "blank text adds nothing")
    }

    @Test
    fun cropDragsAreOneStepEach() {
        val s = state(ImageEditorOptions(initialMode = EditorMode.Crop))
        val start = s.shownCrop
        assertEquals(EditRect(0f, 0f, 2000f, 1000f), start)
        s.cropDrag(CropHandle.TopLeft, EditPoint(0f, 0f), EditPoint(300f, 100f), start)
        s.cropDrag(CropHandle.TopLeft, EditPoint(0f, 0f), EditPoint(400f, 200f), start)
        assertFalse(s.canUndo, "nothing recorded mid-gesture")
        s.cropEnd()
        assertEquals(EditRect(400f, 200f, 1600f, 800f), s.edit.crop)
        s.undo()
        assertNull(s.edit.crop)
    }

    @Test
    fun aFixedAspectSurvivesTurns() {
        val s = state(ImageEditorOptions(aspect = 4f / 3f))
        val c0 = s.edit.crop!!
        assertEquals(4f / 3f, c0.width / c0.height, 0.001f)
        s.rotateRight()
        val c1 = s.edit.crop!!
        assertEquals(4f / 3f, c1.width / c1.height, 0.001f)
        assertEquals(PixelSize(1000, 2000), s.edit.frame)
        s.reset()
        assertEquals(ImageEditorOptions(aspect = 4f / 3f).startEdit(display), s.edit)
        assertTrue(s.canUndo, "reset is a step too")
    }

    @Test
    fun theAvatarStartsWithACentredSquare() {
        val e = ImageEditorOptions.Avatar.startEdit(display)
        assertEquals(EditRect(500f, 0f, 1000f, 1000f), e.crop)
        assertTrue(ImageEditorOptions.Avatar.tools.isEmpty())
        assertEquals(EditorMode.Crop, ImageEditorOptions.Avatar.initialMode)
        // A square picture needs no crop at all.
        assertNull(ImageEditorOptions.Avatar.startEdit(PixelSize(800, 800)).crop)
    }

    @Test
    fun marksOutsideTheCropAreReported() {
        val s = state(ImageEditorOptions(initialMode = EditorMode.Crop))
        s.apply(ImageEdit(display, shapes = listOf(EditShape.Line(s.color, 6f, EditPoint(10f, 10f), EditPoint(100f, 10f)))))
        assertFalse(s.marksOutside)
        s.apply(s.edit.copy(crop = EditRect(500f, 0f, 1000f, 1000f)))
        assertTrue(s.marksOutside)
    }

    @Test
    fun theBundleIsCompleteInEveryLanguage() {
        val bundle: I18nBundle = ImageEditorBundle
        assertEquals(setOf("en", "ru"), bundle.locales.keys)
        assertEquals(EDITOR_KEYS, EDITOR_RU_KEYS)
        val typed = EDITOR_TYPED_KEYS
        assertEquals(EDITOR_KEYS, typed, "every typed key has copy and every copy a typed key")
    }
}
