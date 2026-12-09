package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TaperTest {
    private val brush = Brush("", pressureSize = 0f, taperIn = 0.3f, taperOut = 0.3f) // 9 widths at each end
    private val size = 10f

    // Widths along a straight line of this length, one point per px.
    private fun widths(length: Int, b: Brush = brush): List<Float> {
        val pts = MutableList(length + 1) { PaintView.Point(it.toFloat(), 0f, 0.5f) }
        taper(pts, b, size)
        return pts.map { b.width(size, it, Curves()) }
    }

    @Test
    fun thinThenFullThenThin() {
        val w = widths(400)
        assertTrue(w.first() < 0.5f && w.last() < 0.5f)
        assertEquals("full width in between", size, w[200], 0f)
        for (i in 1..90) assertTrue("swells at $i", w[i] >= w[i - 1])
        for (i in 311..400) assertTrue("thins at $i", w[i] <= w[i - 1])
    }

    @Test
    fun shortLineStaysThinnerAndEven() {
        val w = widths(60)
        assertTrue(w.max() < 0.6f * size)
        assertTrue(w.first() < 0.5f && w.last() < 0.5f)
        // No kink where both ends meet.
        for (i in 1..w.lastIndex) assertTrue(kotlin.math.abs(w[i] - w[i - 1]) < 0.5f)
    }

    // Like PaintView: each new sample comes at full width, then the whole line gets its thin ends.
    @Test
    fun liftingThePenChangesNothing() {
        for (b in listOf(brush, brush.copy(taperIn = 0f), brush.copy(taperOut = 0f))) {
            val pts = ArrayList<PaintView.Point>()
            for (x in 0..400) {
                val before = pts.toList()
                pts.add(PaintView.Point(x.toFloat(), 0f, 0.5f))
                val first = taper(pts, b, size, drawing = true)
                // The wet layer only gets the points from here on.
                for (i in 0 until minOf(first, before.size)) assertSame(before[i], pts[i])
                if (x == 0) assertTrue("starts thin", pts[0].k < 0.05f)
                if (x == 400 && b.taperOut > 0f) assertTrue("only the end changes: $first", first in 300..320)
                if (x >= size / 2) assertEquals("$x px long", pts.size, taper(pts.toMutableList(), b, size))
            }
        }
    }

    @Test
    fun tapIsADotAndOtherBrushesKeepTheirWidth() {
        assertEquals("small, pressure can't make it smaller", 0.3f * size, widths(0).single(), 0.001f)
        assertEquals(size, widths(0, brush.copy(taperIn = 0f)).single(), 0f)
        val pressed = brush.copy(pressureSize = 0.9f)
        assertEquals(pressed.width(size, PaintView.Point(0f, 0f, 0.5f), Curves()), widths(0, pressed).single(), 0f)
        assertTrue(widths(400, brush.copy(taperIn = 0f, taperOut = 0f)).all { it == size })
        assertTrue("only the end", widths(400, brush.copy(taperIn = 0f)).let { it.first() == size && it.last() < 0.5f })
    }
}
