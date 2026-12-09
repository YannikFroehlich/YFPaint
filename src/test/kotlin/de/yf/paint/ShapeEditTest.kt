package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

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
    fun recognizesTiltedAndWobblyRectangles() {
        val rad = Math.toRadians(28.0).toFloat()
        val rect = EditableShape(Tool.RECT, 300f, 300f, 120f, 70f, rad, 0.7f)
        val noisy = rect.points().mapIndexed { i, q ->
            val wobble = sin(i * 0.35f) * 3.5f
            PaintView.Point(q.x + wobble, q.y - wobble * 0.7f, q.p)
        }
        val spec = recognizeShapeSpec(noisy)
        assertNotNull(spec)
        assertEquals(Tool.RECT, spec!!.tool)
        assertEquals(rad, spec.angle, Math.toRadians(4.0).toFloat())
    }

    @Test
    fun recognizesOvershotCircleAndSnapsToPerfectCircle() {
        // Draw 440 degrees of a slightly wobbly circle (overshooting start by 80 degrees).
        val pts = List(160) { i ->
            val a = Math.toRadians(i * 440.0 / 159.0)
            val r = 100f + sin(a * 3).toFloat() * 4f
            PaintView.Point(250f + r * cos(a).toFloat() * 1.04f, 250f + r * sin(a).toFloat() * 0.96f, 0.6f)
        }
        val spec = recognizeShapeSpec(pts)
        assertNotNull(spec)
        assertEquals(Tool.ELLIPSE, spec!!.tool)
        assertEquals("snaps to perfect circle", spec.rx, spec.ry, 0.01f)
    }

    @Test
    fun recognizesTriangleWithEditableVertices() {
        val verts = floatArrayOf(200f, 80f, 340f, 300f, 80f, 290f)
        val raw = polyPoints(verts, true, 0.75f).mapIndexed { i, q ->
            PaintView.Point(q.x + sin(i * 0.25f) * 2.5f, q.y + cos(i * 0.2f) * 2.5f, q.p)
        }
        val spec = recognizeShapeSpec(raw)
        assertNotNull(spec)
        assertEquals(Tool.POLYGON, spec!!.tool)
        assertEquals(6, spec.handles(40f).size)
        assertTrue(spec.contains(200f, 220f, 0f))
        assertFalse(spec.contains(40f, 40f, 5f))
    }

    @Test
    fun recognizesNearlyHorizontalLineAndRejectsSquiggle() {
        // Nearly horizontal line (within 2 degrees) snaps cleanly to flat.
        val linePts = List(50) { i ->
            val t = i / 49f
            PaintView.Point(50f + 300f * t, 120f + 6f * t + sin(t * 10f) * 2f, 0.5f)
        }
        val line = recognizeShapeSpec(linePts)
        assertNotNull(line)
        assertEquals(Tool.LINE, line!!.tool)
        assertEquals(line.y0, line.y1, 0.01f)

        // S-curve squiggle should not be recognized as a shape.
        val squiggle = List(80) { i ->
            val t = i / 79f
            PaintView.Point(50f + 300f * t, 200f + sin(t * 2f * PI.toFloat()) * 80f, 0.5f)
        }
        assertNull(recognizeShapeSpec(squiggle))
    }

    @Test
    fun nearlyAxisAlignedRectSnapsStraightAndNearlySquareSnapsSquare() {
        val slightTilt = Math.toRadians(4.0).toFloat()
        val rect = EditableShape(Tool.RECT, 200f, 200f, 100f, 94f, slightTilt, 0.8f)
        val spec = recognizeShapeSpec(rect.points())
        assertNotNull(spec)
        assertEquals(Tool.RECT, spec!!.tool)
        assertEquals(0f, abs(spec.angle), 0.001f)
        assertEquals(spec.rx, spec.ry, 0.01f)
    }

    @Test
    fun recognizesElongatedSlightlyTiltedRectangle() {
        // 5:1 elongated rectangle tilted 5.5 degrees should still be recognized and snapped straight.
        val tilt = Math.toRadians(5.5).toFloat()
        val rect = EditableShape(Tool.RECT, 400f, 300f, 250f, 50f, tilt, 0.8f)
        val spec = recognizeShapeSpec(rect.points())
        assertNotNull(spec)
        assertEquals(Tool.RECT, spec!!.tool)
        assertEquals(0f, abs(spec.angle), 0.001f)
        assertEquals(250f, spec.rx, 5f)
        assertEquals(50f, spec.ry, 5f)
    }

    @Test
    fun largeShapesStayCompactForFastRendering() {
        val bigRect = EditableShape(Tool.RECT, 1500f, 1000f, 1400f, 900f, 0.3f, 0.8f)
        assertTrue("rect points: ${bigRect.points().size}", bigRect.points().size <= 24)
        val bigEllipse = EditableShape(Tool.ELLIPSE, 1500f, 1000f, 1400f, 900f, 0.3f, 0.8f)
        assertTrue("ellipse points: ${bigEllipse.points().size}", bigEllipse.points().size <= 100)
        val bigLine = EditableShape(Tool.LINE, 0f, 0f, 0f, 0f, 0f, 0.8f, 0f, 0f, 3000f, 2000f)
        assertTrue("line points: ${bigLine.points().size}", bigLine.points().size <= 130)
    }
}
