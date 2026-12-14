package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Shader
import kotlin.math.roundToInt

// A brush tip or paper texture made from a picture (PAINT-5): an alpha mask, w×h bytes, 255 = full ink (tip) or
// fully cut out (paper). It is stored in the brush itself (Brush.shape, Brush.paper, saved with the brush's JSON),
// and strokes keep their brush, so a stroke replays with the shape it was drawn with even after the brush changes.
// Immutable; equal by content, so brushes stay comparable (data class equality, imports).
class BrushShape(val w: Int, val h: Int, val alpha: ByteArray) {
    init {
        require(w in 1..MAX_PAPER && h in 1..MAX_PAPER && alpha.size == w * h) { "bad shape" }
    }

    private val hash = 31 * (31 * w + h) + alpha.contentHashCode()
    override fun equals(other: Any?) = other is BrushShape && other.w == w && other.h == h && other.alpha.contentEquals(alpha)
    override fun hashCode() = hash

    // As a stamp tip, drawn in the paint color like Tips.get's masks.
    val bitmap: Bitmap by lazy {
        val px = IntArray(w * h) { (alpha[it].toInt() and 255) shl 24 }
        Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).extractAlpha()
    }

    // As paper grain, repeated over the document like Tips.grain.
    val shader: Shader by lazy {
        val px = IntArray(w * h) { (alpha[it].toInt() and 255) shl 24 }
        BitmapShader(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    fun encode(): String = "$w,$h," + java.util.Base64.getEncoder().encodeToString(alpha)

    companion object {
        // Long side of a tip: enough for a sharp stamp at large sizes, small enough to keep brushes light in prefs.
        const val MAX_TIP = 128
        // Side of a paper tile; 1 tile pixel = 1 document pixel.
        const val MAX_PAPER = 256

        fun decode(s: String): BrushShape? = runCatching {
            val parts = s.split(',', limit = 3)
            BrushShape(parts[0].toInt(), parts[1].toInt(), java.util.Base64.getDecoder().decode(parts[2]))
        }.getOrNull()

        // How much ink each pixel holds, 0..1. A picture with real transparency (a drawn shape on an empty layer) is
        // read by its alpha, so any color counts; an opaque one (a scan, a photo) by its darkness, white = nothing.
        fun ink(px: IntArray): FloatArray {
            val clear = px.count { (it ushr 24) < 250 }
            val byAlpha = clear > px.size / 20
            return FloatArray(px.size) { i ->
                val c = px[i]
                val a = (c ushr 24) / 255f
                if (byAlpha) a
                else {
                    val lum = (0.299f * (c shr 16 and 255) + 0.587f * (c shr 8 and 255) + 0.114f * (c and 255)) / 255f
                    a * (1 - lum)
                }
            }
        }

        // A tip: cropped to where the ink is, centered on a square (so the stamp is not stretched), scaled down to
        // at most MAX_TIP. null = nothing in it.
        fun tip(px: IntArray, w: Int, h: Int): BrushShape? {
            val ink = ink(px)
            var x0 = w
            var y0 = h
            var x1 = -1
            var y1 = -1
            for (y in 0 until h) for (x in 0 until w) if (ink[y * w + x] > 0.02f) {
                if (x < x0) x0 = x
                if (x > x1) x1 = x
                if (y < y0) y0 = y
                if (y > y1) y1 = y
            }
            if (x1 < 0) return null
            val side = maxOf(x1 - x0 + 1, y1 - y0 + 1)
            val sq = FloatArray(side * side)
            val ox = (side - (x1 - x0 + 1)) / 2
            val oy = (side - (y1 - y0 + 1)) / 2
            for (y in y0..y1) for (x in x0..x1) sq[(y - y0 + oy) * side + (x - x0 + ox)] = ink[y * w + x]
            val n = minOf(side, MAX_TIP)
            return BrushShape(n, n, toBytes(scale(sq, side, side, n, n)))
        }

        // Paper: the middle square of the picture, scaled to at most MAX_PAPER and stretched to full contrast, so a
        // faint photo of paper still gives a texture. null = a flat picture without any structure.
        fun paper(px: IntArray, w: Int, h: Int): BrushShape? {
            val ink = ink(px)
            val side = minOf(w, h)
            val sx = (w - side) / 2
            val sy = (h - side) / 2
            val sq = FloatArray(side * side) { i -> ink[(sy + i / side) * w + sx + i % side] }
            val n = minOf(side, MAX_PAPER)
            val v = scale(sq, side, side, n, n)
            val lo = v.minOrNull() ?: return null
            val hi = v.maxOrNull() ?: return null
            if (hi - lo < 0.02f) return null
            for (i in v.indices) v[i] = (v[i] - lo) / (hi - lo)
            return BrushShape(n, n, toBytes(v))
        }

        // Area average from sw×sh down to dw×dh (dw ≤ sw, dh ≤ sh): every source pixel counts by how much of it
        // falls into each target pixel, so thin lines don't vanish as with plain sampling.
        fun scale(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
            if (sw == dw && sh == dh) return src.copyOf()
            val out = FloatArray(dw * dh)
            val fx = sw.toFloat() / dw
            val fy = sh.toFloat() / dh
            for (ty in 0 until dh) {
                val ya = ty * fy
                val yb = ya + fy
                for (tx in 0 until dw) {
                    val xa = tx * fx
                    val xb = xa + fx
                    var sum = 0f
                    var y = ya.toInt()
                    while (y < yb && y < sh) {
                        val wy = minOf(yb, y + 1f) - maxOf(ya, y.toFloat())
                        var x = xa.toInt()
                        while (x < xb && x < sw) {
                            val wx = minOf(xb, x + 1f) - maxOf(xa, x.toFloat())
                            sum += src[y * sw + x] * wx * wy
                            x++
                        }
                        y++
                    }
                    out[ty * dw + tx] = sum / (fx * fy)
                }
            }
            return out
        }

        private fun toBytes(v: FloatArray) = ByteArray(v.size) { (v[it].coerceIn(0f, 1f) * 255).roundToInt().toByte() }
    }
}
