package de.yf.paint

import kotlin.math.abs
import kotlin.random.Random
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
