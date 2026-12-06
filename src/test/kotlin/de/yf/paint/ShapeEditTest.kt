package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class ShapeEditTest {
    @Test
    fun rectCornerResizePinsOppositeCorner() {
        val rect = EditableShape(Tool.RECT, cx = 100f, cy = 100f, rx = 50f, ry = 50f, angle = 0f, pressure = 0.8f)
        // Drag top-right corner (index 1) from (150, 50) to (200, 30); bottom-left (50, 150) stays pinned.
        rect.dragHandle(1, 200f, 30f)
        val c = rect.corners()
        assertEquals(50f, c[6], 0.05f)  // BL.x
        assertEquals(150f, c[7], 0.05f) // BL.y
        assertEquals(200f, c[2], 0.05f) // TR.x
        assertEquals(30f, c[3], 0.05f)  // TR.y
    }

    @Test
    fun rotatedRectResizeAndRotateSnap() {
        val rect = EditableShape(Tool.RECT, cx = 200f, cy = 200f, rx = 60f, ry = 40f, angle = 0f, pressure = 1f)
        // Drag rotation knob (index 8) nearly to 90 degrees (to the right of center).
        rect.dragHandle(8, 300f, 201f)
        assertEquals((PI / 2.0).toFloat(), rect.angle, 0.001f)

        // Move and check containment inside rotated bounds (now 80 wide x 120 tall).
        rect.moveBy(10f, -20f)
        assertEquals(210f, rect.cx, 0.01f)
        assertEquals(180f, rect.cy, 0.01f)
        assertTrue(rect.contains(210f, 235f, 0f))
        assertFalse(rect.contains(270f, 180f, 0f))
    }

    @Test
    fun lineEndpointsAndBodyHitTest() {
        val line = EditableShape(Tool.LINE, 0f, 0f, 0f, 0f, 0f, 0.5f, x0 = 10f, y0 = 20f, x1 = 110f, y1 = 20f)
        assertTrue(line.contains(60f, 24f, 10f))
        assertFalse(line.contains(60f, 50f, 10f))
        line.dragHandle(1, 210f, 120f)
        assertEquals(210f, line.x1, 0.01f)
        assertEquals(120f, line.y1, 0.01f)
        line.moveBy(5f, -5f)
        assertEquals(15f, line.x0, 0.01f)
        assertEquals(15f, line.y0, 0.01f)
    }

    @Test
    fun recognizeShapeSpecDetectsRectAndProducesClosedPoints() {
        val raw = shapePoints(Tool.RECT, 40f, 60f, 240f, 180f, 0.7f)
        val spec = recognizeShapeSpec(raw)
        assertNotNull(spec)
        assertEquals(Tool.RECT, spec!!.tool)
        assertEquals(140f, spec.cx, 0.5f)
        assertEquals(120f, spec.cy, 0.5f)
        val pts = spec.points()
        assertTrue(pts.size > 20)
        assertEquals(pts.first().x, pts.last().x, 0.5f)
        assertEquals(pts.first().y, pts.last().y, 0.5f)
    }
}
