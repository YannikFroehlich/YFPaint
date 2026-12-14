package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrushShapeTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    @Test
    fun tipIsCroppedToTheInkAndCentredOnASquare() {
        // 10×6 white picture with a black 4×2 bar at (3, 2).
        val w = 10
        val h = 6
        val px = IntArray(w * h) { i -> if (i % w in 3..6 && i / w in 2..3) black else white }
        val s = BrushShape.tip(px, w, h)!!
        assertEquals(4, s.w)
        assertEquals(4, s.h)
        // Bar in rows 1 and 2 of the 4×4 square, empty above and below.
        assertEquals(0, s.alpha[0].toInt() and 255)
        assertEquals(255, s.alpha[4].toInt() and 255)
        assertEquals(255, s.alpha[11].toInt() and 255)
        assertEquals(0, s.alpha[15].toInt() and 255)
    }

    @Test
    fun transparentPicturesAreReadByAlphaSoAnyColorCounts() {
        val px = IntArray(100) { i -> if (i == 55) white else 0 }
        val s = BrushShape.tip(px, 10, 10)!!
        assertEquals(1, s.w)
        assertEquals(255, s.alpha[0].toInt() and 255)
    }

    @Test
    fun emptyPicturesGiveNoShape() {
        assertNull(BrushShape.tip(IntArray(16) { white }, 4, 4))
        assertNull(BrushShape.paper(IntArray(16) { white }, 4, 4))
    }

    @Test
    fun bigTipsAreScaledDownAndKeepThinLines() {
        val n = 512
        // One-pixel vertical line in the middle of a black-bordered square.
        val px = IntArray(n * n) { i -> val x = i % n; val y = i / n; if (x == 0 || y == 0 || x == n - 1 || y == n - 1 || x == n / 2) black else white }
        val s = BrushShape.tip(px, n, n)!!
        assertEquals(BrushShape.MAX_TIP, s.w)
        val mid = (0 until s.w).maxOf { s.alpha[(s.h / 2) * s.w + it].toInt() and 255 }
        assertTrue("thin line survives: $mid", mid >= 50)
    }

    @Test
    fun paperIsStretchedToFullContrast() {
        // Faint stripes: light grey and slightly darker grey.
        val px = IntArray(64) { i -> if (i % 2 == 0) 0xFFE0E0E0.toInt() else 0xFFD0D0D0.toInt() }
        val s = BrushShape.paper(px, 8, 8)!!
        val values = s.alpha.map { it.toInt() and 255 }.toSet()
        assertEquals(setOf(0, 255), values)
    }

    @Test
    fun encodeDecodeRoundTripAndContentEquality() {
        val s = BrushShape(3, 2, byteArrayOf(0, 1, 2, 3, 4, -1))
        val back = BrushShape.decode(s.encode())
        assertNotNull(back)
        assertEquals(s, back)
        assertEquals(s.hashCode(), back.hashCode())
        assertNull(BrushShape.decode("2,2,AAAA")) // 3 bytes for a 2×2 shape
        assertNull(BrushShape.decode("kaputt"))
    }
}
