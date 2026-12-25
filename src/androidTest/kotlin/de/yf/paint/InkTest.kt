package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

// A stroke drawn as ink plus the rest must look like the whole stroke drawn at once, at any length.
class InkTest {
    private val w = 1100
    private val h = 900

    // (pixels that differ by more than 100 in a color channel, pixels away from the tiles' edges that differ by more than 16). Colors
    // premultiplied, so invisible pixels don't count. Skia smooths a path's edges slightly differently where the path is
    // cut by the tile's edge, so there only the first number counts.
    private fun diff(a: Bitmap, b: Bitmap): Pair<Int, Int> {
        val pa = IntArray(w * h).also { a.getPixels(it, 0, w, 0, 0, w, h) }
        val pb = IntArray(w * h).also { b.getPixels(it, 0, w, 0, 0, w, h) }
        var most = 0
        var many = 0
        for (i in pa.indices) if (pa[i] != pb[i]) {
            val aa = Color.alpha(pa[i])
            val ab = Color.alpha(pb[i])
            var d = abs(aa - ab)
            for (s in 0..16 step 8) d = maxOf(d, abs((pa[i] shr s and 255) * aa - (pb[i] shr s and 255) * ab) / 255)
            if (d > 100) most++
            if (d > 16 && (i % w + 80) % 512 > 160 && (i / w + 80) % 512 > 160) many++
        }
        return most to many
    }

    private fun picture() = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }

    private fun check(brush: Brush, size: Float, erase: Boolean, sym: Symmetry?, lock: Boolean = false) {
        val what = "${brush.name} erase=$erase sym=${sym?.type}"
        val s = PaintView.Stroke(PaintView.Layer("", picture()), 0xFFE53935.toInt(), size, brush, erase, seed = 7, lockAlpha = lock, sym = sym)
        val raw = ArrayList<PaintView.Point>()
        val r = StrokeRenderer()
        var ink: Ink? = null
        var restarts = 0
        for (k in 0 until 400) {
            val t = k * 0.02f
            // Runs off the picture now and then.
            raw += PaintView.Point(w * (0.5f + 0.55f * sin(3 * t)), h * (0.5f + 0.4f * sin(2.3f * t + 1)), 0.5f + 0.4f * sin(5 * t), 0.2f, 0.3f)
            smoothLast(raw, s.points, brush.smoothing)
            val changed = if (erase) s.points.size else taper(s.points, brush, size, drawing = true)
            if (ink != null && changed < ink.size) {
                ink = null
                restarts++
            }
            val n = if (erase) s.points.size else tapered(s.points, brush, size)
            val i = ink ?: Ink(s, w, h, { it.run() }, { it.run() }).also { ink = it }
            i.grow(s.points, minOf(n, s.points.size - unsettled(brush.smoothing)))
            if (k % 133 == 132) {
                val whole = picture().also { r.drawFinished(Canvas(it), s) }
                val parts = picture().also { r.drawFinished(Canvas(it), s, i) }
                val (most, many) = diff(whole, parts)
                assertTrue("$what: $most pixels differ a lot, $many a bit, after $k points (${i.size} in ink)", most <= 50 && many <= 20)
            }
        }
        assertTrue("$what: started over $restarts times", restarts <= 2)
        val ends = (brush.taperIn + brush.taperOut) * size * 30
        if (erase || ends < 1500) assertTrue("$what: only ${ink!!.size} points in ink", ink!!.size > 100)
    }

    @Test
    fun everyBrush() = Brushes.presets.filter { it.smudge == 0f }.forEach { b ->
        check(b, 24f, erase = false, sym = null)
        check(b, 24f, erase = true, sym = null)
        check(b, 24f, erase = false, sym = Symmetry(SymType.KALEIDO, 5, w / 2f, h / 2f), lock = true)
    }

    // Stamps in many colors, also where symmetric copies cross.
    @Test
    fun colorfulBrushes() = Brushes.presets.filter { it.colorful }.forEach { b ->
        check(b, 24f, erase = false, sym = null)
        check(b, 24f, erase = false, sym = Symmetry(SymType.KALEIDO, 5, w / 2f, h / 2f), lock = true)
    }

    @Test
    fun thinEnds() = check(Brushes.presets[0].copy(taperIn = 0.5f, taperOut = 0.7f, smoothing = 0.8f), 12f, erase = false, sym = null)

    @Test
    fun opacityAndGrain() = check(Brushes.presets[0].copy(opacity = 0.4f, grain = 0.6f), 60f, erase = false, sym = Symmetry(SymType.MIRROR_V, 2, w / 2f, h / 2f))
}
