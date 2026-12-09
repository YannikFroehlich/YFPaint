package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuidesTest {
    @Test
    fun thirdsAndGoldenProduceFourLines() {
        val thirds = DrawingGrid(GridType.THIRDS).lineSegments(900, 600)
        assertEquals(16, thirds.size) // 4 lines * 4 coords
        assertEquals(300f, thirds[0], 1e-3f)
        assertEquals(600f, thirds[4], 1e-3f)
        assertEquals(200f, thirds[9], 1e-3f)
        assertEquals(400f, thirds[13], 1e-3f)

        val golden = DrawingGrid(GridType.GOLDEN).lineSegments(1000, 1000)
        assertEquals(16, golden.size)
        assertEquals(381.966f, golden[0], 0.1f)
        assertEquals(618.034f, golden[4], 0.1f)

        val diag = DrawingGrid(GridType.DIAGONAL).lineSegments(800, 400)
        assertEquals(16, diag.size)
    }

    @Test
    fun squareGridSpacingCoarsensWhenZoomedOut() {
        val g = DrawingGrid(GridType.SQUARE, spacing = 20f)
        val full = g.lineSegments(400, 400, zoom = 1f)
        val zoomedOut = g.lineSegments(400, 400, zoom = 0.2f) // 20 * 0.2 = 4 < 10 -> coarsens to 80
        assertTrue(zoomedOut.size < full.size)
        assertEquals(32, zoomedOut.size) // 4 vertical + 4 horizontal = 8 lines * 4 coords
    }

    @Test
    fun scaleClampsSpacing() {
        val g = DrawingGrid(GridType.SQUARE, spacing = 100f)
        assertEquals(50f, g.scale(0.5f).spacing, 1e-3f)
        assertEquals(DrawingGrid.MIN_SPACING, g.scale(0.01f).spacing, 1e-3f)
        assertEquals(DrawingGrid.MAX_SPACING, g.scale(100f).spacing, 1e-3f)
    }
}
