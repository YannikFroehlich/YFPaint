package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// spatial: the value is a distance in pixels, scaled down for the small preview.
class FParam(val label: String, val min: Float, val max: Float, val default: Float, val spatial: Boolean = false)

// matrix = done with a ColorMatrix. Every kind also works as an adjustment layer (PaintView.openAdjust).
enum class FilterKind(val label: String, val matrix: Boolean, val params: List<FParam>) {
    BRIGHTNESS("Helligkeit/Kontrast", true, listOf(FParam("Helligkeit", -100f, 100f, 0f), FParam("Kontrast", -100f, 100f, 0f))),
    HSL("Farbton/Sättigung", true, listOf(FParam("Farbton °", -180f, 180f, 0f), FParam("Sättigung", -100f, 100f, 0f), FParam("Helligkeit", -100f, 100f, 0f))),
    INVERT("Invertieren", true, emptyList()),
    GRAY("Graustufen", true, emptyList()),
    SEPIA("Sepia", true, emptyList()),
    LEVELS("Tonwerte", false, listOf(FParam("Schwarzpunkt", 0f, 254f, 0f), FParam("Weißpunkt", 1f, 255f, 255f), FParam("Gamma", 0.1f, 3f, 1f))),
    CURVES("Kurven", false, listOf(FParam("Tiefen", -64f, 64f, 0f), FParam("Mitten", -64f, 64f, 0f), FParam("Lichter", -64f, 64f, 0f))),
    POSTERIZE("Posterisieren", false, listOf(FParam("Stufen", 2f, 16f, 4f))),
    GRADIENT_MAP("Verlaufsumsetzung", false, emptyList()),
    BLUR("Weichzeichnen", false, listOf(FParam("Radius", 1f, 100f, 8f, spatial = true))),
    SHARPEN("Schärfen", false, listOf(FParam("Radius", 1f, 20f, 3f, spatial = true), FParam("Stärke", 0f, 3f, 1f))),
    MOTION("Bewegungsunschärfe", false, listOf(FParam("Länge", 2f, 200f, 30f, spatial = true), FParam("Winkel °", 0f, 180f, 0f))),
    NOISE("Rauschen", false, listOf(FParam("Stärke", 0f, 100f, 20f), FParam("Farbig (0/1)", 0f, 1f, 0f))),
    PIXELATE("Pixel", false, listOf(FParam("Größe", 2f, 100f, 12f, spatial = true))),
    ;

    fun defaults(): FloatArray =
        if (this == GRADIENT_MAP) Gradients.encodeParams(Gradients.PRESETS[0].spec)
        else FloatArray(params.size) { params[it].default }
}

object Filters {
    fun colorMatrix(kind: FilterKind, p: FloatArray): ColorMatrix = ColorMatrix().apply {
        when (kind) {
            FilterKind.BRIGHTNESS -> {
                val c = (p[1] + 100) / 100f // 0..2
                val b = p[0] * 2.55f
                val t = 128 * (1 - c) + b
                set(floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f))
            }
            FilterKind.HSL -> {
                hueRotate(this, p[0])
                postConcat(ColorMatrix().apply { setSaturation(1 + p[1] / 100f) })
                val l = p[2] * 2.55f
                postConcat(ColorMatrix(floatArrayOf(1f, 0f, 0f, 0f, l, 0f, 1f, 0f, 0f, l, 0f, 0f, 1f, 0f, l, 0f, 0f, 0f, 1f, 0f)))
            }
            FilterKind.INVERT -> set(floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f))
            FilterKind.GRAY -> setSaturation(0f)
            FilterKind.SEPIA -> set(floatArrayOf(
                0.393f, 0.769f, 0.189f, 0f, 0f,
                0.349f, 0.686f, 0.168f, 0f, 0f,
                0.272f, 0.534f, 0.131f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
            else -> {}
        }
    }

    // Hue rotation that keeps luminance, the usual matrix for it.
    private fun hueRotate(m: ColorMatrix, degrees: Float) {
        val a = degrees * PI.toFloat() / 180f
        val c = cos(a)
        val s = sin(a)
        val lr = 0.213f
        val lg = 0.715f
        val lb = 0.072f
        m.set(floatArrayOf(
            lr + c * (1 - lr) + s * -lr, lg + c * -lg + s * -lg, lb + c * -lb + s * (1 - lb), 0f, 0f,
            lr + c * -lr + s * 0.143f, lg + c * (1 - lg) + s * 0.140f, lb + c * -lb + s * -0.283f, 0f, 0f,
            lr + c * -lr + s * -(1 - lr), lg + c * -lg + s * lg, lb + c * (1 - lb) + s * lb, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
    }

    // The filtered picture as a new bitmap of the same size. Pure: same input, same output (replay relies on it).
    fun apply(src: Bitmap, kind: FilterKind, p: FloatArray): Bitmap {
        if (kind.matrix) {
            return Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawBitmap(src, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(colorMatrix(kind, p)) })
            }
        }
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        when (kind) {
            FilterKind.LEVELS, FilterKind.CURVES, FilterKind.POSTERIZE -> lut(px, table(kind, p)!!)
            FilterKind.GRADIENT_MAP -> Gradients.applyLut(px, Gradients.buildLut256(Gradients.decodeParams(p)))
            FilterKind.BLUR -> premultiplied(px) { boxBlur(it, w, h, p[0].roundToInt()) }
            FilterKind.SHARPEN -> {
                val orig = px.copyOf()
                premultiplied(px) { boxBlur(it, w, h, p[0].roundToInt()) }
                val k = p[1]
                for (i in px.indices) {
                    val o = orig[i]
                    val b = px[i]
                    fun ch(s: Int): Int {
                        val ov = o shr s and 255
                        return (ov + k * (ov - (b shr s and 255))).roundToInt().coerceIn(0, 255)
                    }
                    px[i] = (o and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
                }
            }
            FilterKind.MOTION -> return motionBlur(src, p[0], p[1])
            FilterKind.NOISE -> {
                val r = Random(7)
                val amount = p[0] / 100f * 255
                val color = p[1] >= 0.5f
                for (i in px.indices) {
                    val c = px[i]
                    val n0 = (r.nextFloat() - 0.5f) * amount
                    val n1 = if (color) (r.nextFloat() - 0.5f) * amount else n0
                    val n2 = if (color) (r.nextFloat() - 0.5f) * amount else n0
                    fun ch(s: Int, n: Float) = ((c shr s and 255) + n).roundToInt().coerceIn(0, 255)
                    px[i] = (c and 0xFF000000.toInt()) or (ch(16, n0) shl 16) or (ch(8, n1) shl 8) or ch(0, n2)
                }
            }
            FilterKind.PIXELATE -> premultiplied(px) { pixelate(it, w, h, p[0].roundToInt().coerceAtLeast(1)) }
            else -> {}
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
    }

    // Table kinds: one 0..255 table for R, G and B (unpremultiplied), alpha stays. null for the other kinds.
    // Adjustment layers use the same table on the GPU (PaintView.lutEffect) and on the CPU (applyTable).
    fun table(kind: FilterKind, p: FloatArray): IntArray? {
        val f: (Float) -> Float = when (kind) {
            FilterKind.LEVELS -> ({ v ->
                val t = ((v - p[0]) / maxOf(p[1] - p[0], 1f)).coerceIn(0f, 1f)
                t.pow(1 / p[2]) * 255
            })
            FilterKind.CURVES -> {
                // Smooth curve through (0,0), (64, 64+shadows), (128, 128+mids), (192, 192+highlights), (255, 255).
                val xs = floatArrayOf(0f, 64f, 128f, 192f, 255f)
                val ys = floatArrayOf(0f, 64 + p[0], 128 + p[1], 192 + p[2], 255f)
                ({ v -> catmull(xs, ys, v) })
            }
            FilterKind.POSTERIZE -> {
                val n = p[0].roundToInt().coerceAtLeast(2) - 1
                ({ v -> (v / 255f * n).roundToInt() * 255f / n })
            }
            else -> return null
        }
        return IntArray(256) { f(it.toFloat()).roundToInt().coerceIn(0, 255) }
    }

    // The table applied to a mutable bitmap in place.
    fun applyTable(b: Bitmap, t: IntArray) {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        lut(px, t)
        b.setPixels(px, 0, b.width, 0, 0, b.width, b.height)
    }

    // 256-entry RGB color LUT for Gradient Map (maps luminance 0..255 to an ARGB color), null for other kinds.
    fun colorLut(kind: FilterKind, p: FloatArray): IntArray? =
        if (kind == FilterKind.GRADIENT_MAP) Gradients.buildLut256(Gradients.decodeParams(p)) else null

    // Applies a 256-entry luminance-to-RGB LUT to a mutable bitmap in place.
    fun applyColorLut(b: Bitmap, lut: IntArray) {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        Gradients.applyLut(px, lut)
        b.setPixels(px, 0, b.width, 0, 0, b.width, b.height)
    }

    private fun lut(px: IntArray, t: IntArray) {
        for (i in px.indices) {
            val c = px[i]
            px[i] = (c and 0xFF000000.toInt()) or (t[c shr 16 and 255] shl 16) or (t[c shr 8 and 255] shl 8) or t[c and 255]
        }
    }

    private fun catmull(xs: FloatArray, ys: FloatArray, x: Float): Float {
        var i = 0
        while (i < xs.size - 2 && x > xs[i + 1]) i++
        val t = (x - xs[i]) / (xs[i + 1] - xs[i])
        val p0 = ys[maxOf(i - 1, 0)]
        val p1 = ys[i]
        val p2 = ys[i + 1]
        val p3 = ys[minOf(i + 2, ys.lastIndex)]
        return 0.5f * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t * t + (-p0 + 3 * p1 - 3 * p2 + p3) * t * t * t)
    }

    // Runs f on each premultiplied channel (A, R, G, B) separately, then puts the colors back unpremultiplied.
    // Averaging premultiplied values keeps transparent edges from turning dark.
    // Each color channel is written back into its own bits of px right away; the original alpha bits stay until
    // the end because the next channels still premultiply with them. Memory: px plus three working arrays.
    private inline fun premultiplied(px: IntArray, f: (IntArray) -> Unit) {
        val n = px.size
        val ch = IntArray(n)
        for (i in 0 until n) ch[i] = px[i] ushr 24
        f(ch)
        val alpha = ch.copyOf()
        for (shift in intArrayOf(16, 8, 0)) {
            for (i in 0 until n) ch[i] = (px[i] shr shift and 255) * (px[i] ushr 24) / 255
            f(ch)
            for (i in 0 until n) {
                val a = alpha[i]
                val c = if (a <= 0) 0 else (ch[i] * 255 / a).coerceIn(0, 255)
                px[i] = (px[i] and (255 shl shift).inv()) or (c shl shift)
            }
        }
        for (i in 0 until n) {
            val a = alpha[i].coerceIn(0, 255)
            px[i] = if (a == 0) 0 else (px[i] and 0x00FFFFFF) or (a shl 24)
        }
    }

    // Three box blurs in a row look like a Gaussian; each pass is O(pixels) whatever the radius.
    internal fun boxBlur(ch: IntArray, w: Int, h: Int, r: Int) {
        if (r < 1) return
        val tmp = IntArray(ch.size)
        repeat(3) {
            boxH(ch, tmp, w, h, r)
            boxV(tmp, ch, w, h, r)
        }
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val d = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sum = 0
            for (k in -r..r) sum += src[row + k.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                dst[row + x] = sum / d
                sum += src[row + (x + r + 1).coerceAtMost(w - 1)] - src[row + (x - r).coerceAtLeast(0)]
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val d = 2 * r + 1
        for (x in 0 until w) {
            var sum = 0
            for (k in -r..r) sum += src[k.coerceIn(0, h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = sum / d
                sum += src[(y + r + 1).coerceAtMost(h - 1) * w + x] - src[(y - r).coerceAtLeast(0) * w + x]
            }
        }
    }

    private fun pixelate(ch: IntArray, w: Int, h: Int, s: Int) {
        for (by in 0 until h step s) for (bx in 0 until w step s) {
            val x1 = minOf(bx + s, w)
            val y1 = minOf(by + s, h)
            var sum = 0L
            for (y in by until y1) for (x in bx until x1) sum += ch[y * w + x]
            val avg = (sum / ((x1 - bx) * (y1 - by))).toInt()
            for (y in by until y1) for (x in bx until x1) ch[y * w + x] = avg
        }
    }

    // Motion blur at any angle: turn the picture so the motion is horizontal, blur horizontally only, turn back.
    private fun motionBlur(src: Bitmap, length: Float, angle: Float): Bitmap {
        val w = src.width
        val h = src.height
        val d = ceil(hypot(w.toFloat(), h.toFloat())).toInt()
        val turned = Bitmap.createBitmap(d, d, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        Canvas(turned).apply {
            rotate(-angle, d / 2f, d / 2f)
            drawBitmap(src, (d - w) / 2f, (d - h) / 2f, paint)
        }
        val px = IntArray(d * d)
        turned.getPixels(px, 0, d, 0, 0, d, d)
        val r = (length / 2).roundToInt().coerceAtLeast(1)
        premultiplied(px) {
            val tmp = IntArray(it.size)
            boxH(it, tmp, d, d, r)
            tmp.copyInto(it)
        }
        turned.setPixels(px, 0, d, 0, 0, d, d)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                rotate(angle, w / 2f, h / 2f)
                drawBitmap(turned, (w - d) / 2f, (h - d) / 2f, paint)
            }
            turned.recycle()
        }
    }
}

enum class LiquifyMode(val label: String) { PUSH("Schieben"), BLOAT("Aufblähen"), PINCH("Zusammenziehen"), SWIRL("Wirbeln") }

// Walks a liquify stroke and warps the bitmap one dab at a time. Live drawing and replay feed it the same points
// in the same order, so both give the same pixels. mask (ALPHA_8 selection): the warp weakens towards its edge and
// leaves pixels outside it as they are.
class LiquifyWalker(
    private val bmp: Bitmap, private val mode: LiquifyMode, private val radius: Float, private val strength: Float,
    private val mask: Bitmap?,
    // Told which pixels (left, top, right, bottom) each dab changed.
    private val onChanged: ((Int, Int, Int, Int) -> Unit)? = null,
) {
    private var lastX = Float.NaN
    private var lastY = Float.NaN

    fun add(x: Float, y: Float) {
        if (lastX.isNaN()) {
            lastX = x
            lastY = y
            if (mode != LiquifyMode.PUSH) dab(x, y, 0f, 0f)
            return
        }
        val step = maxOf(1f, radius * 0.15f)
        var dx = x - lastX
        var dy = y - lastY
        var len = hypot(dx, dy)
        while (len >= step) {
            val nx = lastX + dx / len * step
            val ny = lastY + dy / len * step
            dab(nx, ny, nx - lastX, ny - lastY)
            lastX = nx
            lastY = ny
            dx = x - lastX
            dy = y - lastY
            len = hypot(dx, dy)
        }
    }

    private fun dab(cx: Float, cy: Float, mx: Float, my: Float) {
        val r = radius
        val x0 = maxOf((cx - r).toInt(), 0)
        val y0 = maxOf((cy - r).toInt(), 0)
        val x1 = minOf(ceil(cx + r).toInt(), bmp.width)
        val y1 = minOf(ceil(cy + r).toInt(), bmp.height)
        if (x1 <= x0 || y1 <= y0) return
        val rw = x1 - x0
        val rh = y1 - y0
        val src = IntArray(rw * rh)
        bmp.getPixels(src, 0, rw, x0, y0, rw, rh)
        val sel = mask?.let { m -> IntArray(rw * rh).also { m.getPixels(it, 0, rw, x0, y0, rw, rh) } }
        val out = src.copyOf()
        for (j in 0 until rh) for (i in 0 until rw) {
            val px = x0 + i + 0.5f
            val py = y0 + j + 0.5f
            val dx = px - cx
            val dy = py - cy
            val d = sqrt(dx * dx + dy * dy) / r
            if (d >= 1f) continue
            val inside = if (sel == null) 1f else (sel[j * rw + i] ushr 24) / 255f
            if (inside == 0f) continue
            val f = (1 - d * d).let { it * it } * strength * inside
            // Where this pixel's new color comes from.
            var sx: Float
            var sy: Float
            when (mode) {
                LiquifyMode.PUSH -> { sx = px - mx * f * 1.5f; sy = py - my * f * 1.5f }
                LiquifyMode.BLOAT -> { sx = cx + dx * (1 - 0.15f * f); sy = cy + dy * (1 - 0.15f * f) }
                LiquifyMode.PINCH -> { sx = cx + dx * (1 + 0.15f * f); sy = cy + dy * (1 + 0.15f * f) }
                LiquifyMode.SWIRL -> {
                    val a = 0.25f * f
                    val c = cos(a)
                    val s = sin(a)
                    sx = cx + dx * c - dy * s
                    sy = cy + dx * s + dy * c
                }
            }
            out[j * rw + i] = sample(src, rw, rh, sx - x0 - 0.5f, sy - y0 - 0.5f, out[j * rw + i])
        }
        bmp.setPixels(out, 0, rw, x0, y0, rw, rh)
        onChanged?.invoke(x0, y0, x1, y1)
    }

    // Bilinear sample, weighted by alpha so transparent neighbors don't darken the color. Outside the region: keep.
    private fun sample(src: IntArray, w: Int, h: Int, x: Float, y: Float, keep: Int): Int {
        if (x < 0 || y < 0 || x > w - 1 || y > h - 1) return keep
        val ix = x.toInt()
        val iy = y.toInt()
        val fx = x - ix
        val fy = y - iy
        var a = 0f
        var r = 0f
        var g = 0f
        var b = 0f
        for (k in 0..3) {
            val xx = minOf(ix + (k and 1), w - 1)
            val yy = minOf(iy + (k shr 1), h - 1)
            val wgt = (if (k and 1 == 0) 1 - fx else fx) * (if (k shr 1 == 0) 1 - fy else fy)
            val c = src[yy * w + xx]
            val ca = (c ushr 24) * wgt
            a += ca
            r += (c shr 16 and 255) * ca
            g += (c shr 8 and 255) * ca
            b += (c and 255) * ca
        }
        if (a < 0.5f) return 0
        return (a.roundToInt().coerceIn(0, 255) shl 24) or ((r / a).roundToInt().coerceIn(0, 255) shl 16) or
            ((g / a).roundToInt().coerceIn(0, 255) shl 8) or (b / a).roundToInt().coerceIn(0, 255)
    }
}
