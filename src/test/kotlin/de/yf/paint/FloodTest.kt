package de.yf.paint

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloodTest {
    // The plain definition: connected pixels within tol of the start, grown by one pixel.
    private fun naive(px: IntArray, w: Int, h: Int, x: Int, y: Int, tol: Int): BooleanArray {
        fun near(c: Int) = (0..24 step 8).all { abs((c ushr it and 255) - (px[y * w + x] ushr it and 255)) <= tol }
        fun around(i: Int) = listOfNotNull(
            (i - 1).takeIf { i % w > 0 }, (i + 1).takeIf { i % w < w - 1 }, (i - w).takeIf { i >= w }, (i + w).takeIf { i < w * (h - 1) },
        )
        val seen = BooleanArray(w * h)
        val todo = ArrayDeque(listOf(y * w + x))
        while (todo.isNotEmpty()) {
            val i = todo.removeLast()
            if (seen[i] || !near(px[i])) continue
            seen[i] = true
            todo += around(i)
        }
        return BooleanArray(w * h) { i -> seen[i] || around(i).any { seen[it] } }
    }

    private fun Flood.full(tol: Float, w: Int, h: Int) = area(tol).let { a ->
        BooleanArray(w * h) { i ->
            val x = i % w - a.left
            val y = i / w - a.top
            x in 0 until a.w && y in 0 until a.h && a.px[y * a.w + x] != 0
        }
    }

    @Test
    fun anyToleranceInAnyOrderMatchesAFreshFill() {
        val rnd = Random(14)
        repeat(40) {
            val w = rnd.nextInt(1, 24)
            val h = rnd.nextInt(1, 24)
            val px = IntArray(w * h) { rnd.nextInt() and 0x3F3F3F3F }
            val x = rnd.nextInt(w)
            val y = rnd.nextInt(h)
            val flood = Flood(px, w, h, x, y)
            // Up and down again, as while dragging.
            for (tol in listOf(30, 0, 45, 38, 255, 20)) {
                assertArrayEquals("tol $tol", naive(px, w, h, x, y, tol), flood.full(tol / 255f, w, h))
            }
        }
    }

    private fun Flood.Area.has(x: Int, y: Int) = x - left in 0 until w && y - top in 0 until h && px[(y - top) * w + x - left] != 0

    // A box with a hole of `hole` px in its right side.
    private fun box(hole: Int): IntArray = IntArray(60 * 60) {
        val x = it % 60
        val y = it / 60
        val side = x in 10..40 && y in 10..40 && (x == 10 || x == 40 || y == 10 || y == 40)
        if (side && !(x == 40 && y in 20 until 20 + hole)) 0xFF000000.toInt() else -1
    }

    @Test
    fun gapsHoldTheFillUpToTheirSize() {
        fun fill(hole: Int, gap: Int, x: Int = 25, y: Int = 25) = gapFill(box(hole), 60, 60, x, y, 0.1f, gap)
        for (hole in 1..8) {
            assertFalse("hole $hole closed", fill(hole, 8).has(50, 25))
            assertTrue("hole $hole open", fill(hole, 0).has(50, 25))
        }
        assertTrue("too wide", fill(12, 6).has(50, 25))
        // Corners belong to the fill, and it stops in the hole, from inside and from outside.
        val inside = fill(6, 8)
        for ((x, y) in listOf(11 to 11, 39 to 11, 11 to 39, 39 to 39, 39 to 22)) assertTrue("$x,$y", inside.has(x, y))
        assertFalse(inside.has(43, 22))
        val outside = fill(6, 8, 50, 50)
        assertTrue(outside.has(0, 0) && outside.has(45, 22))
        assertFalse(outside.has(36, 22))
        // Starting right at a line still fills the whole box, and nothing outside.
        val edge = fill(6, 8, 11, 11)
        assertTrue(edge.has(25, 25) && edge.has(39, 39))
        assertFalse(edge.has(50, 25))
    }

    @Test
    fun withoutAGapItIsAPlainFill() {
        val rnd = Random(3)
        repeat(30) {
            val w = rnd.nextInt(1, 24)
            val h = rnd.nextInt(1, 24)
            val px = IntArray(w * h) { rnd.nextInt() and 0x3F3F3F3F }
            val x = rnd.nextInt(w)
            val y = rnd.nextInt(h)
            val a = gapFill(px, w, h, x, y, 45 / 255f, 0)
            assertArrayEquals(naive(px, w, h, x, y, 45), BooleanArray(w * h) { a.has(it % w, it / w) })
        }
    }

    @Test
    fun toleranceDecidesWhetherALineHoldsTheFill() {
        // White, a gray line at x = 4, white: only a high tolerance crosses the line.
        val w = 9
        val px = IntArray(w * 3) { if (it % w == 4) 0xFF808080.toInt() else -1 }
        val flood = Flood(px, w, 3, 0, 0)
        assertEquals(5, flood.area(0.1f).w) // up to the line, grown onto it
        assertEquals(w, flood.area(0.6f).w)
        assertEquals(5, flood.area(0.1f).w)
    }
}
