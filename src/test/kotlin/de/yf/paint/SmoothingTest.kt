package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SmoothingTest {
    // A fast horizontal stroke (1500 px/s at 240 samples/s) whose samples jump 2 px up and down.
    private val pen = List(200) { PaintView.Point(it * 6.25f, if (it % 2 == 0) 2f else -2f, 0.5f) }

    // Feeds the pen samples one by one, like PaintView.add, and checks the line after each.
    private fun draw(smoothing: Float): List<PaintView.Point> {
        val raw = ArrayList<PaintView.Point>()
        val out = ArrayList<PaintView.Point>()
        for (p in pen) {
            val settled = out.take(maxOf(0, out.size - unsettled(smoothing)))
            raw.add(p)
            smoothLast(raw, out, smoothing)
            assertEquals(raw.size, out.size)
            assertEquals("ends at the pen", p.x, out.last().x, 0.01f)
            assertEquals("ends at the pen", p.y, out.last().y, 0.01f)
            // The wet layer and smudge strokes have drawn these already.
            for (i in settled.indices) assertSame("settled point $i moved", settled[i], out[i])
        }
        assertEquals("starts at the pen", pen[0].x, out[0].x, 0.01f)
        return out
    }

    private fun wobble(line: List<PaintView.Point>) = line.subList(50, 150).maxOf { abs(it.y) }

    @Test
    fun lineStaysAtThePenAndSettles() {
        for (s in listOf(0f, 0.01f, 0.3f, 0.5f, 0.99f, 1f)) {
            val line = draw(s)
            // Along the stroke no point lags behind its sample either.
            for (i in line.indices) assertEquals("smoothing $s, point $i", pen[i].x, line[i].x, 0.01f)
        }
    }

    @Test
    fun moreSmoothingMeansLessWobble() {
        assertEquals(2f, wobble(draw(0f)), 0f)
        val half = wobble(draw(0.5f))
        val full = wobble(draw(1f))
        assertTrue("50 %: $half", half < 1f)
        assertTrue("100 %: $full", full < 0.2f)
    }
}
