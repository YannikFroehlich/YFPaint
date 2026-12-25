package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.Shader
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

enum class SelTool(val label: String) {
    LASSO("Lasso"), RECT("Rechteck"), ELLIPSE("Ellipse"), POLY("Polygon"), WAND("Zauberstab"), RANGE("Farbbereich"),
}

enum class SelCombine(val label: String, val short: String) {
    NEW("Neu", "Neu"), ADD("Hinzufügen", "+"), SUBTRACT("Abziehen", "−"), INTERSECT("Schnittmenge", "∩"),
}

enum class TransformKind(val label: String) { FREE("Transformieren"), DISTORT("Verzerren"), WARP("Verformen") }

enum class TransformScope(val label: String) { LAYER("Ebene"), GROUP("Gruppe"), ALL("Alle Ebenen") }

// A selection is a document-size ALPHA_8 mask: 255 = selected, 0 = not, in between = soft edge.
// Masks are never changed once made; every edit makes a new one, so ops can keep a reference.
object Masks {
    private val black = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val dstOut = Paint().apply { blendMode = BlendMode.DST_OUT }

    private fun empty(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)

    // Keeps what is on the canvas only where the mask (placed at dx, dy) is: DST_IN, drawn through a shader.
    // Drawing an ALPHA_8 bitmap directly makes the CPU canvas treat its alpha as coverage, so DST_IN would leave
    // everything outside the mask untouched instead of clearing it.
    fun keepInside(canvas: Canvas, mask: Bitmap, dx: Float = 0f, dy: Float = 0f) {
        val p = Paint().apply {
            shader = BitmapShader(mask, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply { setTranslate(dx, dy) })
            }
            blendMode = BlendMode.DST_IN
        }
        canvas.drawRect(dx, dy, dx + mask.width, dy + mask.height, p)
    }

    fun full(w: Int, h: Int) = empty(w, h).also { it.eraseColor(Color.BLACK) }

    fun fromPath(w: Int, h: Int, p: Path) = empty(w, h).also { Canvas(it).drawPath(p, black) }

    // A cropped mask (from flood fill) placed into a document-size one.
    fun place(w: Int, h: Int, m: Bitmap, left: Int, top: Int) =
        empty(w, h).also { Canvas(it).drawBitmap(m, left.toFloat(), top.toFloat(), null) }

    fun combine(old: Bitmap?, new: Bitmap, how: SelCombine): Bitmap = when {
        old == null || how == SelCombine.NEW -> new
        else -> old.copy(Bitmap.Config.ALPHA_8, true).also {
            val c = Canvas(it)
            when (how) {
                SelCombine.INTERSECT -> keepInside(c, new)
                else -> c.drawBitmap(new, 0f, 0f, if (how == SelCombine.ADD) null else dstOut)
            }
        }
    }

    fun invert(m: Bitmap) = full(m.width, m.height).also { Canvas(it).drawBitmap(m, 0f, 0f, dstOut) }

    fun feather(m: Bitmap, radius: Float): Bitmap {
        val off = IntArray(2)
        val blurred = m.extractAlpha(Paint().apply { maskFilter = BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL) }, off)
        return empty(m.width, m.height).also { Canvas(it).drawBitmap(blurred, off[0].toFloat(), off[1].toFloat(), null) }
    }

    // Distance from every pixel to the nearest one that is selected (toInside, alpha at least half) or not, in chamfer
    // units: 3 per step, 4 per diagonal step (within 8 % of the true distance). Computed once per slider dialog, so
    // moving the slider only thresholds it (grow).
    fun distance(m: Bitmap, toInside: Boolean): IntArray {
        val w = m.width
        val h = m.height
        val a = bytes(m)
        val d = IntArray(w * h) { if (((a[it].toInt() and 255) >= 128) == toInside) 0 else Int.MAX_VALUE / 2 }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            var v = d[i]
            if (v == 0) continue
            if (x > 0) v = minOf(v, d[i - 1] + 3)
            if (y > 0) {
                v = minOf(v, d[i - w] + 3)
                if (x > 0) v = minOf(v, d[i - w - 1] + 4)
                if (x < w - 1) v = minOf(v, d[i - w + 1] + 4)
            }
            d[i] = v
        }
        for (y in h - 1 downTo 0) for (x in w - 1 downTo 0) {
            val i = y * w + x
            var v = d[i]
            if (v == 0) continue
            if (x < w - 1) v = minOf(v, d[i + 1] + 3)
            if (y < h - 1) {
                v = minOf(v, d[i + w] + 3)
                if (x < w - 1) v = minOf(v, d[i + w + 1] + 4)
                if (x > 0) v = minOf(v, d[i + w - 1] + 4)
            }
            d[i] = v
        }
        return d
    }

    // The selection grown (r > 0, d = distance(m, toInside = true)) or shrunk (r < 0, d = distance(m, false)) by
    // |r| px, with a one-pixel soft edge; soft edges it had stay where the change doesn't reach.
    fun grow(m: Bitmap, d: IntArray, r: Float): Bitmap {
        val a = bytes(m)
        for (i in a.indices) {
            val old = a[i].toInt() and 255
            val dist = d[i] / 3f
            a[i] = (if (r >= 0) maxOf(old, ((r + 0.5f - dist).coerceIn(0f, 1f) * 255).toInt())
            else minOf(old, ((dist + r + 0.5f).coerceIn(0f, 1f) * 255).toInt())).toByte()
        }
        return empty(m.width, m.height).also { out ->
            val stride = out.rowBytes
            val buf = ByteArray(stride * m.height)
            for (y in 0 until m.height) System.arraycopy(a, y * m.width, buf, y * stride, m.width)
            out.copyPixelsFromBuffer(ByteBuffer.wrap(buf))
        }
    }

    // The mask's alpha, one byte per pixel without row padding.
    private fun bytes(m: Bitmap): ByteArray {
        val stride = m.rowBytes
        val buf = ByteArray(stride * m.height)
        m.copyPixelsToBuffer(ByteBuffer.wrap(buf))
        if (stride == m.width) return buf
        return ByteArray(m.width * m.height).also { for (y in 0 until m.height) System.arraycopy(buf, y * stride, it, y * m.width, m.width) }
    }

    // m ∩ the area of a cropped mask at (left, top), as a new cropped mask.
    fun intersect(cropped: Bitmap, left: Int, top: Int, m: Bitmap): Bitmap =
        cropped.copy(Bitmap.Config.ALPHA_8, true).also { keepInside(Canvas(it), m, -left.toFloat(), -top.toFloat()) }

    // Smallest rect holding every non-zero mask pixel; null = empty mask.
    fun bounds(m: Bitmap): Rect? {
        val stride = m.rowBytes
        val bytes = ByteArray(stride * m.height)
        m.copyPixelsToBuffer(ByteBuffer.wrap(bytes))
        return scan(m.width, m.height) { x, y -> bytes[y * stride + x].toInt() != 0 }
    }

    // Smallest rect holding every pixel of a layer that isn't fully transparent; null = empty layer.
    fun contentBounds(b: Bitmap): Rect? {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return scan(b.width, b.height) { x, y -> px[y * b.width + x] ushr 24 != 0 }
    }

    private inline fun scan(w: Int, h: Int, on: (Int, Int) -> Boolean): Rect? {
        var l = w
        var t = h
        var r = -1
        var b = -1
        for (y in 0 until h) for (x in 0 until w) if (on(x, y)) {
            if (x < l) l = x
            if (x > r) r = x
            if (y < t) t = y
            b = y
        }
        return if (r < 0) null else Rect(l, t, r + 1, b + 1)
    }

    // Every pixel whose color is within tolerance of the one at (x, y), connected or not.
    fun colorRange(src: Bitmap, x: Int, y: Int, tolerance: Float): Bitmap? {
        val w = src.width
        val h = src.height
        if (x !in 0 until w || y !in 0 until h) return null
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val target = px[y * w + x]
        val tol = (tolerance * 255).roundToInt()
        for (i in px.indices) {
            val c = px[i]
            val near = abs((c ushr 24) - (target ushr 24)) <= tol &&
                abs((c shr 16 and 255) - (target shr 16 and 255)) <= tol &&
                abs((c shr 8 and 255) - (target shr 8 and 255)) <= tol &&
                abs((c and 255) - (target and 255)) <= tol
            px[i] = if (near) Color.BLACK else 0
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).extractAlpha()
    }

    // The pixels of src inside r (and inside the mask, if any), cropped to r.
    fun lift(src: Bitmap, mask: Bitmap?, r: Rect): Bitmap =
        Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                drawBitmap(src, -r.left.toFloat(), -r.top.toFloat(), null)
                if (mask != null) keepInside(this, mask, -r.left.toFloat(), -r.top.toFloat())
            }
        }
}

// Where lifted pixels (from rect r) go. FREE: r moved by a matrix (move, scale, rotate, flip).
// DISTORT: r's corners to four free points (skew, perspective). WARP: a 4×4 grid over r to free points.
class Placement(val kind: TransformKind, val r: Rect) {
    val matrix = Matrix()
    val poly = floatArrayOf(r.left.f, r.top.f, r.right.f, r.top.f, r.right.f, r.bottom.f, r.left.f, r.bottom.f)
    val mesh = FloatArray(32).also {
        for (j in 0..3) for (i in 0..3) {
            it[(j * 4 + i) * 2] = r.left + r.width() * i / 3f
            it[(j * 4 + i) * 2 + 1] = r.top + r.height() * j / 3f
        }
    }
    var changed = false
    private val m = Matrix()

    // Points the pen can drag, x and y in turn. FREE: corners 0..3 (from the top left, clockwise), side middles 4..7
    // (from the top) and the knob that turns it (ROTATE), rotDist beyond the top side.
    fun handles(rotDist: Float): FloatArray = when (kind) {
        TransformKind.FREE -> freePoints().also {
            matrix.mapPoints(it)
            val dx = it[8] - it[12]
            val dy = it[9] - it[13]
            val len = hypot(dx, dy).coerceAtLeast(1e-3f)
            it[16] = it[8] + dx / len * rotDist
            it[17] = it[9] + dy / len * rotDist
        }
        TransformKind.DISTORT -> poly
        TransformKind.WARP -> mesh
    }

    // The handles before the matrix; the knob's place is still empty.
    private fun freePoints(): FloatArray {
        val cx = r.exactCenterX()
        val cy = r.exactCenterY()
        return floatArrayOf(
            r.left.f, r.top.f, r.right.f, r.top.f, r.right.f, r.bottom.f, r.left.f, r.bottom.f,
            cx, r.top.f, r.right.f, cy, cx, r.bottom.f, r.left.f, cy, 0f, 0f,
        )
    }

    // Whether document point (x, y) lies on the pixels' rect (FREE only).
    fun contains(x: Float, y: Float): Boolean {
        val inv = Matrix()
        val p = floatArrayOf(x, y)
        if (kind != TransformKind.FREE || !matrix.invert(inv)) return false
        inv.mapPoints(p)
        return p[0] in r.left.f..r.right.f && p[1] in r.top.f..r.bottom.f
    }

    fun copy() = Placement(kind, Rect(r)).also {
        it.matrix.set(matrix)
        poly.copyInto(it.poly)
        mesh.copyInto(it.mesh)
        it.changed = changed
    }

    // bmp: the lifted pixels, r.width() × r.height().
    fun draw(canvas: Canvas, bmp: Bitmap, paint: Paint?) {
        when (kind) {
            TransformKind.FREE -> {
                m.setTranslate(r.left.f, r.top.f)
                m.postConcat(matrix)
                canvas.drawBitmap(bmp, m, paint)
            }
            TransformKind.DISTORT -> {
                val w = bmp.width.f
                val h = bmp.height.f
                m.setPolyToPoly(floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h), 0, poly, 0, 4)
                canvas.drawBitmap(bmp, m, paint)
            }
            TransformKind.WARP -> canvas.drawBitmapMesh(bmp, 3, 3, mesh, 0, null, 0, paint)
        }
    }

    // Outline of where the pixels end up, for display.
    fun outline(): Path = Path().apply {
        when (kind) {
            TransformKind.FREE -> {
                val c = floatArrayOf(r.left.f, r.top.f, r.right.f, r.top.f, r.right.f, r.bottom.f, r.left.f, r.bottom.f)
                matrix.mapPoints(c)
                quad(c)
            }
            TransformKind.DISTORT -> quad(poly)
            TransformKind.WARP -> {
                // Grid lines between the mesh points.
                for (j in 0..3) {
                    moveTo(mesh[j * 8], mesh[j * 8 + 1])
                    for (i in 1..3) lineTo(mesh[(j * 4 + i) * 2], mesh[(j * 4 + i) * 2 + 1])
                }
                for (i in 0..3) {
                    moveTo(mesh[i * 2], mesh[i * 2 + 1])
                    for (j in 1..3) lineTo(mesh[(j * 4 + i) * 2], mesh[(j * 4 + i) * 2 + 1])
                }
            }
        }
    }

    private fun Path.quad(c: FloatArray) {
        moveTo(c[0], c[1])
        for (k in 1..3) lineTo(c[k * 2], c[k * 2 + 1])
        close()
    }

    fun moveAll(dx: Float, dy: Float) {
        matrix.postTranslate(dx, dy)
        for (k in poly.indices step 2) { poly[k] += dx; poly[k + 1] += dy }
        for (k in mesh.indices step 2) { mesh[k] += dx; mesh[k + 1] += dy }
        changed = true
    }

    // Drags handle i to document point (x, y). FREE: a corner keeps the proportions, a side stretches; what lies
    // opposite stays where it is.
    fun moveHandle(i: Int, x: Float, y: Float) {
        changed = true
        if (kind != TransformKind.FREE) {
            val h = handles(0f)
            h[i * 2] = x
            h[i * 2 + 1] = y
            return
        }
        val p = freePoints()
        if (i == ROTATE) {
            val c = floatArrayOf(r.exactCenterX(), r.exactCenterY(), p[8], p[9]).also { matrix.mapPoints(it) }
            val now = Math.toDegrees(atan2(c[3] - c[1], c[2] - c[0]).toDouble()).toFloat()
            var to = Math.toDegrees(atan2(y - c[1], x - c[0]).toDouble()).toFloat()
            // Sticks to multiples of 45° when close.
            val near = (to / 45).roundToInt() * 45f
            if (abs(to - near) < ROTATE_STICK_DEG) to = near
            matrix.postRotate(to - now, c[0], c[1])
            return
        }
        val inv = Matrix()
        if (!matrix.invert(inv)) return
        val q = floatArrayOf(x, y).also { inv.mapPoints(it) }
        val o = if (i < 4) (i + 2) % 4 else (i - 2) % 4 + 4 // the one opposite
        val ax = p[o * 2]
        val ay = p[o * 2 + 1]
        val vx = p[i * 2] - ax
        val vy = p[i * 2 + 1] - ay
        // How far along the line from the opposite handle; never through it, and never too small to grab again.
        val v = floatArrayOf(vx, vy).also { matrix.mapVectors(it) }
        val s = (((q[0] - ax) * vx + (q[1] - ay) * vy) / (vx * vx + vy * vy)).coerceAtLeast(MIN_SIDE / hypot(v[0], v[1]).coerceAtLeast(1e-3f))
        matrix.preScale(if (i < 4 || vx != 0f) s else 1f, if (i < 4 || vy != 0f) s else 1f, ax, ay)
    }

    // Mirror around the middle of where the pixels are now.
    fun flip(horizontal: Boolean) {
        val o = outline()
        val b = android.graphics.RectF()
        o.computeBounds(b, true)
        val sx = if (horizontal) -1f else 1f
        val sy = if (horizontal) 1f else -1f
        matrix.postScale(sx, sy, b.centerX(), b.centerY())
        for (pts in listOf(poly, mesh)) for (k in pts.indices step 2) {
            if (horizontal) pts[k] = 2 * b.centerX() - pts[k] else pts[k + 1] = 2 * b.centerY() - pts[k + 1]
        }
        changed = true
    }

    private val Int.f get() = toFloat()

    companion object {
        const val ROTATE = 8
        private const val ROTATE_STICK_DEG = 2.5f
        // Smallest side (px in the document) a handle can make.
        private const val MIN_SIDE = 4f
    }
}
