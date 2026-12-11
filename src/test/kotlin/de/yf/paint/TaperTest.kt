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
        // At larger brush sizes where the taper curve is above 1 px, a tap matches the shortest tapered line.
        val big = 40f
        fun bigWidths(len: Int): List<Float> {
            val pts = MutableList(len + 1) { PaintView.Point(it.toFloat(), 0f, 0.5f) }
            taper(pts, brush, big)
            return pts.map { brush.width(big, it, Curves()) }
        }
        val bigDot = bigWidths(0).single()
        val bigShort = bigWidths(20).max()
        assertEquals("tap matches shortest tapered line", bigShort, bigDot, 0.001f)
        // Monotonic peak width across taps, micro-drags, and short lines: never thicker than a longer line.
        var prev = bigDot
        for (len in listOf(4, 10, 20, 40, 80, 200)) {
            val w = bigWidths(len).max()
            assertTrue("length $len ($w) >= previous ($prev)", w >= prev - 0.001f)
            prev = w
        }
        // At small brush sizes, a stationary tap stays visible (~1.3 px) while still much smaller than the old 30% dot.
        val smallDot = widths(0).single()
        assertTrue("small-brush tap is visible and slim ($smallDot)", smallDot in 1.2f..1.5f)
        // A tiny drag under size/2 tapers at its ends instead of forming a thick blunt capsule.
        val tiny = widths(4)
        assertTrue("tiny drag tapers at ends", tiny.first() < tiny[tiny.size / 2] && tiny.last() < tiny[tiny.size / 2])
        assertTrue("tiny drag stays thin", tiny.max() <= widths(6).max() + 0.001f)
        assertEquals(size, widths(0, brush.copy(taperIn = 0f)).single(), 0f)
        val pressed = brush.copy(pressureSize = 0.9f)
        assertEquals(pressed.width(size, PaintView.Point(0f, 0f, 0.5f), Curves()), widths(0, pressed).single(), 0f)
        assertEquals("pressure disabled behaves like pressureSize=0", smallDot, widths(0, pressed.copy(usePressure = false)).single(), 0.001f)
        assertTrue(widths(400, brush.copy(taperIn = 0f, taperOut = 0f)).all { it == size })
        assertTrue("only the end", widths(400, brush.copy(taperIn = 0f)).let { it.first() == size && it.last() < 0.5f })
    }
}
