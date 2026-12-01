package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

enum class Tool(val label: String) {
    BRUSH("Pinsel"), FILL("Füllen"),
    LINEAR("Verlauf linear"), RADIAL("Verlauf radial"), SWEEP("Verlauf kreisförmig"),
    LINE("Linie"), RECT("Rechteck"), ELLIPSE("Ellipse"), POLYGON("Polygon"), LASSO("Lasso-Füllen"), LIQUIFY("Verflüssigen"), TEXT("Text");

    val gradient get() = this == LINEAR || this == RADIAL || this == SWEEP
    val shape get() = this == LINE || this == RECT || this == ELLIPSE
}

enum class SymType(val label: String) {
    MIRROR_V("Vertikal"), MIRROR_H("Horizontal"), MIRROR_VH("Vertikal + horizontal"),
    RADIAL("Radial"), KALEIDO("Kaleidoskop"),
}

// Symmetry around (cx, cy). Every copy of a stroke is the same stroke drawn through one of these matrices;
// the first one is the identity. Stored in each stroke, so replay doesn't depend on the current setting.
data class Symmetry(val type: SymType, val n: Int, val cx: Float, val cy: Float) {
    val matrices: List<Matrix> by lazy {
        fun m(f: Matrix.() -> Unit) = Matrix().apply(f)
        when (type) {
            SymType.MIRROR_V -> listOf(Matrix(), m { setScale(-1f, 1f, cx, cy) })
            SymType.MIRROR_H -> listOf(Matrix(), m { setScale(1f, -1f, cx, cy) })
            SymType.MIRROR_VH -> listOf(Matrix(), m { setScale(-1f, 1f, cx, cy) }, m { setScale(1f, -1f, cx, cy) }, m { setScale(-1f, -1f, cx, cy) })
            SymType.RADIAL -> List(n) { k -> m { setRotate(360f * k / n, cx, cy) } }
            SymType.KALEIDO -> List(n) { k -> m { setRotate(360f * k / n, cx, cy) } } +
                List(n) { k -> m { setScale(-1f, 1f, cx, cy); postRotate(360f * k / n, cx, cy) } }
        }
    }

    // Guide directions in degrees (0 = right, 90 = down). full = line through the center, else a ray from it.
    val guides: List<Pair<Float, Boolean>>
        get() = when (type) {
            SymType.MIRROR_V -> listOf(90f to true)
            SymType.MIRROR_H -> listOf(0f to true)
            SymType.MIRROR_VH -> listOf(0f to true, 90f to true)
            SymType.RADIAL, SymType.KALEIDO -> List(n) { k -> -90f + 360f * k / n to false }
        }
}

// Points along a shape outline in document coordinates, about every 2 px, at constant pressure p.
fun shapePoints(tool: Tool, x0: Float, y0: Float, x1: Float, y1: Float, p: Float): List<PaintView.Point> {
    val out = ArrayList<PaintView.Point>()
    fun line(ax: Float, ay: Float, bx: Float, by: Float, last: Boolean) {
        val n = maxOf(1, (hypot(bx - ax, by - ay) / 2).toInt())
        for (i in 0 until n + (if (last) 1 else 0)) {
            val t = i.toFloat() / n
            out.add(PaintView.Point(ax + (bx - ax) * t, ay + (by - ay) * t, p))
        }
    }
    when (tool) {
        Tool.RECT -> {
            line(x0, y0, x1, y0, false)
            line(x1, y0, x1, y1, false)
            line(x1, y1, x0, y1, false)
            line(x0, y1, x0, y0, true)
        }
        Tool.ELLIPSE -> {
            val cx = (x0 + x1) / 2
            val cy = (y0 + y1) / 2
            val rx = abs(x1 - x0) / 2
            val ry = abs(y1 - y0) / 2
            val n = maxOf(16, (PI * (rx + ry) / 2).toInt())
            for (i in 0..n) {
                val a = 2 * PI * i / n
                out.add(PaintView.Point(cx + rx * cos(a).toFloat(), cy + ry * sin(a).toFloat(), p))
            }
        }
        else -> line(x0, y0, x1, y1, true)
    }
    return out
}

// Points along the straight edges between corners (x, y pairs), back to the first one if closed.
fun polyPoints(c: FloatArray, closed: Boolean, p: Float): List<PaintView.Point> {
    val n = c.size / 2
    val out = ArrayList<PaintView.Point>()
    for (k in 0 until if (closed) n else n - 1) {
        val e = (k + 1) % n
        // Each edge without its start, which the edge before already has.
        out.addAll(shapePoints(Tool.LINE, c[2 * k], c[2 * k + 1], c[2 * e], c[2 * e + 1], p).let { if (k > 0) it.drop(1) else it })
    }
    if (n == 1) out.add(PaintView.Point(c[0], c[1], p))
    return out
}

// A rectangle or ellipse fitted into a four-corner outline q (from Guide.quad): the outline itself, or the ellipse
// the quad's perspective makes of a circle in a square.
fun quadPoints(tool: Tool, q: FloatArray, p: Float): List<PaintView.Point> {
    if (tool != Tool.ELLIPSE) return polyPoints(q, true, p)
    val m = Matrix().apply { setPolyToPoly(floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f), 0, q, 0, 4) }
    var len = 0f
    for (k in 0..3) len += hypot(q[(2 * k + 2) % 8] - q[2 * k], q[(2 * k + 3) % 8] - q[2 * k + 1])
    val n = maxOf(16, (len * PI / 8).toInt())
    val c = FloatArray(2 * (n + 1))
    for (i in 0..n) {
        val a = 2 * PI * i / n
        c[2 * i] = 0.5f + 0.5f * cos(a).toFloat()
        c[2 * i + 1] = 0.5f + 0.5f * sin(a).toFloat()
    }
    m.mapPoints(c)
    return List(n + 1) { PaintView.Point(c[2 * it], c[2 * it + 1], p) }
}

// Hold-to-shape: a freehand stroke that is nearly a straight line, an ellipse or a rectangle becomes that shape,
// at the stroke's average pressure. null = keep the freehand stroke.
fun recognizeShape(pts: List<PaintView.Point>): List<PaintView.Point>? {
    if (pts.size < 5) return null
    val p = pts.map { it.p }.average().toFloat()
    val a = pts.first()
    val b = pts.last()
    var l = a.x
    var t = a.y
    var r = a.x
    var bm = a.y
    for (q in pts) {
        l = minOf(l, q.x); r = maxOf(r, q.x); t = minOf(t, q.y); bm = maxOf(bm, q.y)
    }
    val diag = hypot(r - l, bm - t)
    if (diag < 10) return null
    val closed = hypot(b.x - a.x, b.y - a.y) < 0.25f * diag
    if (!closed) {
        val len = hypot(b.x - a.x, b.y - a.y)
        if (len < 10) return null
        val worst = pts.maxOf { abs((b.x - a.x) * (a.y - it.y) - (a.x - it.x) * (b.y - a.y)) / len }
        return if (worst <= maxOf(6f, 0.06f * len)) shapePoints(Tool.LINE, a.x, a.y, b.x, b.y, p) else null
    }
    val cx = (l + r) / 2
    val cy = (t + bm) / 2
    val rx = maxOf((r - l) / 2, 1f)
    val ry = maxOf((bm - t) / 2, 1f)
    // Average distance to each candidate outline, relative to the shape size.
    val ellipseErr = pts.map { q -> abs(sqrt(((q.x - cx) / rx).let { it * it } + ((q.y - cy) / ry).let { it * it }) - 1) }.average()
    val rectErr = pts.map { q -> minOf(abs(q.x - l) / rx, abs(q.x - r) / rx, abs(q.y - t) / ry, abs(q.y - bm) / ry) }.average()
    return when {
        ellipseErr <= rectErr && ellipseErr < 0.12 -> shapePoints(Tool.ELLIPSE, l, t, r, bm, p)
        rectErr < ellipseErr && rectErr < 0.08 -> shapePoints(Tool.RECT, l, t, r, bm, p)
        else -> null
    }
}

// Pixels connected to (x, y) whose color is within tolerance (0..1, per channel) of it, grown by 1 px so
// anti-aliased edges get covered too. px: the image's pixels (w × h). Returns the mask cropped to its bounds as
// ALPHA_8, with its left/top. Touches only its arguments, so it runs on any thread (PaintView.floodLater).
fun floodFill(px: IntArray, w: Int, h: Int, x: Int, y: Int, tolerance: Float): Triple<Bitmap, Int, Int>? {
    if (x !in 0 until w || y !in 0 until h) return null
    val target = px[y * w + x]
    val tol = (tolerance * 255).roundToInt()
    fun near(c: Int) = abs((c ushr 24) - (target ushr 24)) <= tol &&
        abs((c shr 16 and 255) - (target shr 16 and 255)) <= tol &&
        abs((c shr 8 and 255) - (target shr 8 and 255)) <= tol &&
        abs((c and 255) - (target and 255)) <= tol
    val mask = BooleanArray(w * h)
    var stack = IntArray(1024)
    var top = 0
    fun push(i: Int) {
        if (top == stack.size) stack = stack.copyOf(stack.size * 2)
        stack[top++] = i
    }
    var minX = x; var maxX = x; var minY = y; var maxY = y
    push(y * w + x)
    // Scanline fill: fill a whole run, then queue the start of each fillable run above and below it.
    while (top > 0) {
        val idx = stack[--top]
        if (mask[idx] || !near(px[idx])) continue
        val row = idx / w * w
        val yy = idx / w
        var l = idx - row
        var r = l
        while (l > 0 && !mask[row + l - 1] && near(px[row + l - 1])) l--
        while (r < w - 1 && !mask[row + r + 1] && near(px[row + r + 1])) r++
        for (i in l..r) mask[row + i] = true
        minX = minOf(minX, l); maxX = maxOf(maxX, r); minY = minOf(minY, yy); maxY = maxOf(maxY, yy)
        for (ny in intArrayOf(yy - 1, yy + 1)) {
            if (ny !in 0 until h) continue
            var inRun = false
            for (i in l..r) {
                val j = ny * w + i
                val ok = !mask[j] && near(px[j])
                if (ok && !inRun) push(j)
                inRun = ok
            }
        }
    }
    // Grow by one pixel.
    val left = maxOf(minX - 1, 0)
    val topY = maxOf(minY - 1, 0)
    val bw = minOf(maxX + 1, w - 1) - left + 1
    val bh = minOf(maxY + 1, h - 1) - topY + 1
    val out = IntArray(bw * bh)
    for (j in 0 until bh) for (i in 0 until bw) {
        val gx = left + i
        val gy = topY + j
        val g = gy * w + gx
        val on = mask[g] || (gx > 0 && mask[g - 1]) || (gx < w - 1 && mask[g + 1]) ||
            (gy > 0 && mask[g - w]) || (gy < h - 1 && mask[g + w])
        if (on) out[j * bw + i] = Color.BLACK
    }
    return Triple(Bitmap.createBitmap(out, bw, bh, Bitmap.Config.ARGB_8888).extractAlpha(), left, topY)
}

// What a text layer was made of, so the text can be edited again: textBitmap's input, its size (w × h, margin pad)
// and where it sits in the document (matrix, from that bitmap into the document).
data class TextSpec(
    val text: String, val size: Float, val color: Int, val family: String, val bold: Boolean,
    val pad: Int, val w: Int, val h: Int, val matrix: Matrix,
)

fun textName(text: String) = "Text: ${text.lines().first().take(16)}"

// Text (may have several lines) as a bitmap, with a margin for glyphs that reach past their advance (cursive).
// pad = that margin; the text's top-left is at (pad, pad).
fun textBitmap(text: String, size: Float, color: Int, typeface: Typeface): Pair<Bitmap, Int> {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = size
        this.typeface = typeface
    }
    val w = ceil(text.lines().maxOf { Layout.getDesiredWidth(it, paint) }).toInt().coerceIn(1, 8192)
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, w).build()
    val pad = (size / 4).toInt()
    val bw = w + 2 * pad
    val bh = layout.height + 2 * pad
    require(bw.toLong() * bh <= 4096L * 4096) { "Text zu groß" }
    val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
    Canvas(b).apply {
        translate(pad.toFloat(), pad.toFloat())
        layout.draw(this)
    }
    return b to pad
}

// Gradient from color to transparent: linear along the drag, radial around the start, or sweep around the start
// beginning in the drag direction.
fun gradientShader(tool: Tool, x0: Float, y0: Float, x1: Float, y1: Float, color: Int): Shader {
    val clear = color and 0x00FFFFFF
    return when (tool) {
        Tool.RADIAL -> RadialGradient(x0, y0, maxOf(1f, hypot(x1 - x0, y1 - y0)), color, clear, Shader.TileMode.CLAMP)
        Tool.SWEEP -> SweepGradient(x0, y0, intArrayOf(color, clear), null).apply {
            setLocalMatrix(Matrix().apply { setRotate(Math.toDegrees(atan2(y1 - y0, x1 - x0).toDouble()).toFloat(), x0, y0) })
        }
        else -> LinearGradient(x0, y0, x1, y1, color, clear, Shader.TileMode.CLAMP)
    }
}
