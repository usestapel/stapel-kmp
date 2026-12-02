package stapel.image.editor

import stapel.image.edit.EditPoint
import stapel.image.edit.EditRect
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewportTest {
    private val vp = EditorViewport(EditRect(0f, 0f, 2000f, 1000f), boxWidth = 400f, boxHeight = 800f, inset = 0f)

    private fun near(a: Float, b: Float) = abs(a - b) < 0.01f

    @Test
    fun fittedAndCentred() {
        assertEquals(0.2f, vp.fitScale)
        assertEquals(0f, vp.left)
        assertEquals(300f, vp.top, "200 px high picture centred in 800")
        val p = vp.toScreen(EditPoint(1000f, 500f))
        assertTrue(near(p.x, 200f) && near(p.y, 400f))
    }

    @Test
    fun screenAndFrameAreInverse() {
        val z = vp.copy(zoom = 3f, panX = 40f, panY = -25f)
        val f = EditPoint(1234f, 567f)
        val back = z.toScreen(f).let { z.toFrame(it.x, it.y) }
        assertTrue(near(back.x, f.x) && near(back.y, f.y), "$back")
    }

    @Test
    fun pinchKeepsThePointUnderTheFingers() {
        val c = EditPoint(100f, 350f)
        val under = vp.toFrame(c.x, c.y)
        val zoomed = vp.transformed(c.x, c.y, zoomBy = 2f, dx = 0f, dy = 0f)
        assertEquals(2f, zoomed.zoom)
        val still = zoomed.toFrame(c.x, c.y)
        assertTrue(near(still.x, under.x) && near(still.y, under.y), "$under vs $still")
        val panned = zoomed.transformed(c.x, c.y, 1f, 30f, 0f)
        assertTrue(near(panned.toScreen(under).x, c.x + 30f))
    }

    @Test
    fun zoomIsClampedAndOneMeansCentred() {
        assertEquals(EditorViewport.MAX_ZOOM, vp.transformed(0f, 0f, 100f, 0f, 0f).zoom)
        val out = vp.copy(zoom = 2f, panX = 50f).transformed(0f, 0f, 0.1f, 0f, 0f)
        assertEquals(1f, out.zoom)
        assertEquals(0f, out.panX)
        val far = vp.copy(zoom = 2f).transformed(200f, 400f, 1f, 100000f, 0f)
        assertTrue(far.panX < 1000f, "cannot push the picture away: ${far.panX}")
    }
}
