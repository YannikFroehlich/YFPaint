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
    LINE("Linie"), RECT("Rechteck"), ELLIPSE("Ellipse"), POLYGON("Polygon"), LASSO("Lasso-Füllen"), LIQUIFY("Verflüssigen"), CLONE("Klonstempel"), TEXT("Text");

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

// Smoothing (Brush.smoothing): how many pen samples before and after a point count for it, 11.5 at full strength.
// Calibration knob: a factor closer to 1 smooths more.
private fun smoothRadius(smoothing: Float) = (smoothing.coerceIn(0f, 1f) * 0.92f).let { it / (1 - it) }

// So many points at the end of a stroke in progress can still move when the next sample comes.
fun unsettled(smoothing: Float) = ceil(smoothRadius(smoothing)).toInt()

// Brings the smoothed points `out` up to date after one sample was added to `raw` (both have one entry per sample).
// Each point is the average of the samples around it, as many after it as before it, so the line doesn't trail behind
// the pen. Past both ends the samples go on mirrored through the end sample: the line starts and ends exactly at the
// pen and is smooth up to there.
fun smoothLast(raw: List<PaintView.Point>, out: MutableList<PaintView.Point>, smoothing: Float) {
    val last = raw.lastIndex
    val r = minOf(smoothRadius(smoothing), last.toFloat())
    val n = r.toInt()
    val part = r - n // the outermost samples count in part
    val from = maxOf(0, last - unsettled(smoothing))
    out.subList(from, out.size).clear()
    for (i in from..last) {
        var x = 0f
        var y = 0f
        fun add(k: Int, w: Float) {
            val end = raw[k.coerceIn(0, last)]
            val q = raw[if (k < 0) -k else if (k > last) 2 * last - k else k]
            // Inside the stroke both are sample k itself.
            x += (2 * end.x - q.x) * w
            y += (2 * end.y - q.y) * w
        }
        for (k in i - n..i + n) add(k, 1f)
        if (part > 0f) {
            add(i - n - 1, part)
            add(i + n + 1, part)
        }
        val w = 1 + 2 * r
        out.add(raw[i].let { PaintView.Point(x / w, y / w, it.p, it.tilt, it.v) })
    }
}

// Brush.taperIn and taperOut are fractions of this many brush widths.
private const val TAPER_WIDTHS = 30f
// Thinnest width factor. Not 0, which Paint draws as a hairline.
private const val MIN_TAPER = 0.03f
// Minimum document-pixel diameter of a stationary tap dot so a single drawPoint stays visible (sub-pixel circles fade out).
private const val MIN_TAP_PX = 1.3f

// Width factor (Point.k) at distance d from a stroke's end that gets thin, taper = Brush.taperIn or taperOut. Rises
// fast at the tip and levels off, so the stroke swells like a lens.
private fun taperAt(d: Float, taper: Float, size: Float): Float {
    val length = taper * TAPER_WIDTHS * size
    return if (d >= length) 1f else sin(d / length * PI.toFloat() / 2).coerceAtLeast(MIN_TAPER)
}

// Makes both ends of a line thin, as the brush asks for. A line too short for that gets shorter ends and stays
// thinner in between; a tap is a dot, full size or (when thin at both ends without pressure) matching the peak width
// at the tap boundary so a tap is never thicker than a short line. Not for smudge: it is already drawn into its layer
// while the pen moves.
// drawing = the pen is still down: the line looks as if it ended here, so lifting the pen changes nothing, and it is no
// tap yet. Returns the index of the first point that changed, pts.size if none did.
fun taper(pts: MutableList<PaintView.Point>, b: Brush, size: Float, drawing: Boolean = false): Int {
    if (pts.isEmpty() || b.smudge > 0f || (b.taperIn == 0f && b.taperOut == 0f)) return pts.size
    val at = FloatArray(pts.size)
    for (i in 1..pts.lastIndex) at[i] = at[i - 1] + hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
    val len = at.last()
    val total = (b.taperIn + b.taperOut) * TAPER_WIDTHS * size
    val fit = minOf(1f, len / total)
    val most = sin(fit * PI.toFloat() / 2)
    val tapLen = size / 2
    val bothFixed = (!b.usePressure || b.pressureSize == 0f) && b.taperIn > 0f && b.taperOut > 0f
    val dot = if (bothFixed) sin(minOf(1f, tapLen / total) * PI.toFloat() / 2).coerceAtLeast(MIN_TAPER) else 1f
    val flatTap = !drawing && len < if (bothFixed) dot * size else tapLen
    val tapK = if (bothFixed) maxOf(dot, minOf(1f, MIN_TAP_PX / size)) else 1f
    val peak = if (!drawing && bothFixed && len < tapLen) dot else most
    var first = pts.size
    for (i in pts.indices) {
        val k = if (flatTap) tapK
        else (peak * taperAt(at[i], b.taperIn * fit, size) * taperAt(len - at[i], b.taperOut * fit, size)).coerceAtLeast(MIN_TAPER)
        if (pts[i].k == k) continue
        pts[i] = pts[i].let { PaintView.Point(it.x, it.y, it.p, it.tilt, it.v, k) }
        first = minOf(first, i)
    }
    return first
}

// So many points at the start of a line in progress whose width taper() won't change anymore: none until the line has
// room for both thin ends, then all but the thin end and a bit (the end can get shorter while smoothing moves it).
fun tapered(pts: List<PaintView.Point>, b: Brush, size: Float): Int {
    if (b.taperIn == 0f && b.taperOut == 0f) return pts.size
    val end = b.taperOut * TAPER_WIDTHS * size + size
    val both = (b.taperIn + b.taperOut) * TAPER_WIDTHS * size + size
    var d = 0f
    var n = 0
    for (i in pts.lastIndex downTo 1) {
        if (n == 0 && d >= end) n = i + 1
        if (d >= both) return n
        d += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
    }
    return 0
}

// Live editable geometry of a recognized hold-to-shape stroke (LINE, RECT, ELLIPSE or POLYGON triangle).
// LINE uses endpoints (x0, y0)..(x1, y1); RECT and ELLIPSE use center (cx, cy), half-extents (rx, ry) and rotation (rad);
// POLYGON uses vertex coordinates `verts` (x, y pairs).
class EditableShape(
    val tool: Tool,
    var cx: Float,
    var cy: Float,
    var rx: Float,
    var ry: Float,
    var angle: Float,
    val pressure: Float,
    var x0: Float = 0f,
    var y0: Float = 0f,
    var x1: Float = 0f,
    var y1: Float = 0f,
    val verts: FloatArray = FloatArray(0),
) {
    private fun localToDoc(lx: Float, ly: Float): Pair<Float, Float> {
        val c = cos(angle)
        val s = sin(angle)
        return (cx + lx * c - ly * s) to (cy + lx * s + ly * c)
    }

    private fun docToLocal(x: Float, y: Float): Pair<Float, Float> {
        val dx = x - cx
        val dy = y - cy
        val c = cos(angle)
        val s = sin(angle)
        return (dx * c + dy * s) to (-dx * s + dy * c)
    }

    // 4 rotated bounding-box corners (TL, TR, BR, BL) in document coordinates.
    fun corners(): FloatArray {
        if (tool == Tool.POLYGON) return verts.copyOf()
        val (x0, y0) = localToDoc(-rx, -ry)
        val (x1, y1) = localToDoc(rx, -ry)
        val (x2, y2) = localToDoc(rx, ry)
        val (x3, y3) = localToDoc(-rx, ry)
        return floatArrayOf(x0, y0, x1, y1, x2, y2, x3, y3)
    }

    // Anchor handle positions (x, y pairs) in document coordinates.
    // LINE: 0=start, 1=end. POLYGON: vertices 0..n-1.
    // RECT/ELLIPSE: 0..3=corners (TL, TR, BR, BL), 4..7=edge midpoints (T, R, B, L), 8=rotate knob.
    fun handles(rotDist: Float): FloatArray {
        if (tool == Tool.LINE) return floatArrayOf(x0, y0, x1, y1)
        if (tool == Tool.POLYGON) return verts.copyOf()
        val (tlx, tly) = localToDoc(-rx, -ry)
        val (trx, try_) = localToDoc(rx, -ry)
        val (brx, bry) = localToDoc(rx, ry)
        val (blx, bly) = localToDoc(-rx, ry)
        val (tx, ty) = localToDoc(0f, -ry)
        val (rxp, ryp) = localToDoc(rx, 0f)
        val (bx, by) = localToDoc(0f, ry)
        val (lxp, lyp) = localToDoc(-rx, 0f)
        val (rotx, roty) = localToDoc(0f, -ry - rotDist)
        return floatArrayOf(
            tlx, tly, trx, try_, brx, bry, blx, bly,
            tx, ty, rxp, ryp, bx, by, lxp, lyp,
            rotx, roty,
        )
    }

    fun moveBy(dx: Float, dy: Float) {
        when (tool) {
            Tool.LINE -> { x0 += dx; y0 += dy; x1 += dx; y1 += dy }
            Tool.POLYGON -> for (k in verts.indices step 2) { verts[k] += dx; verts[k + 1] += dy }
            else -> { cx += dx; cy += dy }
        }
    }

    // Drags handle `index` to document point (x, y). Resizing keeps the opposite corner or edge pinned.
    fun dragHandle(index: Int, x: Float, y: Float) {
        if (tool == Tool.LINE) {
            if (index == 0) { x0 = x; y0 = y } else if (index == 1) { x1 = x; y1 = y }
            return
        }
        if (tool == Tool.POLYGON) {
            if (index * 2 + 1 < verts.size && index >= 0) {
                verts[2 * index] = x
                verts[2 * index + 1] = y
            }
            return
        }
        if (index == 8) {
            val raw = atan2(y - cy, x - cx) + (PI / 2.0).toFloat()
            // Gentle snap to multiples of 45 degrees within ~2.5 degrees.
            val step = (PI / 4.0).toFloat()
            val snapped = (raw / step).roundToInt() * step
            angle = if (abs(raw - snapped) < 0.045f) snapped else raw
            return
        }
        val (lx, ly) = docToLocal(x, y)
        var left = -rx
        var right = rx
        var top = -ry
        var bottom = ry
        val minSize = 8f
        when (index) {
            0 -> { left = minOf(lx, right - minSize); top = minOf(ly, bottom - minSize) }
            1 -> { right = maxOf(lx, left + minSize); top = minOf(ly, bottom - minSize) }
            2 -> { right = maxOf(lx, left + minSize); bottom = maxOf(ly, top + minSize) }
            3 -> { left = minOf(lx, right - minSize); bottom = maxOf(ly, top + minSize) }
            4 -> top = minOf(ly, bottom - minSize)
            5 -> right = maxOf(lx, left + minSize)
            6 -> bottom = maxOf(ly, top + minSize)
            7 -> left = minOf(lx, right - minSize)
            else -> return
        }
        val shiftX = (left + right) / 2f
        val shiftY = (top + bottom) / 2f
        val c = cos(angle)
        val s = sin(angle)
        cx += shiftX * c - shiftY * s
        cy += shiftX * s + shiftY * c
        rx = (right - left) / 2f
        ry = (bottom - top) / 2f
    }

    // True when document point (x, y) lies inside the shape (or within `pad` of its outline).
    fun contains(x: Float, y: Float, pad: Float): Boolean {
        if (tool == Tool.LINE) return distToSegment(x, y, x0, y0, x1, y1) <= pad
        if (tool == Tool.POLYGON) {
            val n = verts.size / 2
            if (n < 3) return false
            // Point-in-polygon (ray casting) OR within `pad` of any edge.
            var inside = false
            for (k in 0 until n) {
                val e = (k + 1) % n
                val ax = verts[2 * k]; val ay = verts[2 * k + 1]
                val bx = verts[2 * e]; val by = verts[2 * e + 1]
                if (distToSegment(x, y, ax, ay, bx, by) <= pad) return true
                if ((ay > y) != (by > y) && x < (bx - ax) * (y - ay) / (by - ay) + ax) inside = !inside
            }
            return inside
        }
        val (lx, ly) = docToLocal(x, y)
        return abs(lx) <= rx + pad && abs(ly) <= ry + pad
    }

    // Compact points along straight polygon edges: two points near each corner keep smooth-brush corners crisp
    // without emitting thousands of redundant points along long straight sides (stamps() walks segments directly).
    private fun compactPolyPoints(c: FloatArray): List<PaintView.Point> {
        val n = c.size / 2
        if (n == 0) return emptyList()
        val out = ArrayList<PaintView.Point>(n * 4 + 1)
        for (k in 0 until n) {
            val e = (k + 1) % n
            val ax = c[2 * k]; val ay = c[2 * k + 1]
            val bx = c[2 * e]; val by = c[2 * e + 1]
            if (k == 0) out.add(PaintView.Point(ax, ay, pressure))
            val len = hypot(bx - ax, by - ay)
            if (len > 4f) {
                val d = minOf(2f, len * 0.25f) / len
                out.add(PaintView.Point(ax + (bx - ax) * d, ay + (by - ay) * d, pressure))
                out.add(PaintView.Point(ax + (bx - ax) * (1f - d), ay + (by - ay) * (1f - d), pressure))
            }
            out.add(PaintView.Point(bx, by, pressure))
        }
        return out
    }

    fun points(): List<PaintView.Point> = when (tool) {
        Tool.LINE -> {
            val len = hypot(x1 - x0, y1 - y0)
            val n = minOf(128, maxOf(1, (len / 2f).toInt()))
            List(n + 1) { i ->
                val t = i.toFloat() / n
                PaintView.Point(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t, pressure)
            }
        }
        Tool.RECT -> compactPolyPoints(corners())
        Tool.POLYGON -> compactPolyPoints(verts)
        Tool.ELLIPSE -> {
            val c = cos(angle)
            val s = sin(angle)
            val n = minOf(96, maxOf(32, (PI * (rx + ry) / 10).toInt()))
            List(n + 1) { i ->
                val a = 2 * PI * i / n
                val lx = rx * cos(a).toFloat()
                val ly = ry * sin(a).toFloat()
                PaintView.Point(cx + lx * c - ly * s, cy + lx * s + ly * c, pressure)
            }
        }
        else -> emptyList()
    }
}

private fun distToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val dx = bx - ax
    val dy = by - ay
    val len2 = dx * dx + dy * dy
    val t = if (len2 < 1e-4f) 0f else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}

// Resamples a polyline to `count` points spaced evenly by arc length so pausing at the end doesn't bias recognition.
private fun resampleUniform(pts: List<PaintView.Point>, count: Int): List<Pair<Float, Float>> {
    val cum = FloatArray(pts.size)
    for (i in 1..pts.lastIndex) cum[i] = cum[i - 1] + hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
    val total = cum.last()
    if (total < 1e-3f) return emptyList()
    val out = ArrayList<Pair<Float, Float>>(count)
    var seg = 0
    for (k in 0 until count) {
        val target = total * k / (count - 1)
        while (seg < pts.lastIndex - 1 && cum[seg + 1] < target) seg++
        val segLen = cum[seg + 1] - cum[seg]
        val t = if (segLen < 1e-5f) 0f else ((target - cum[seg]) / segLen).coerceIn(0f, 1f)
        out.add((pts[seg].x + (pts[seg + 1].x - pts[seg].x) * t) to (pts[seg].y + (pts[seg + 1].y - pts[seg].y) * t))
    }
    return out
}

private fun resamplePairs(pts: List<Pair<Float, Float>>, count: Int): List<Pair<Float, Float>> {
    val cum = FloatArray(pts.size)
    for (i in 1..pts.lastIndex) cum[i] = cum[i - 1] + hypot(pts[i].first - pts[i - 1].first, pts[i].second - pts[i - 1].second)
    val total = cum.last()
    if (total < 1e-3f) return emptyList()
    val out = ArrayList<Pair<Float, Float>>(count)
    var seg = 0
    for (k in 0 until count) {
        val target = total * k / (count - 1)
        while (seg < pts.lastIndex - 1 && cum[seg + 1] < target) seg++
        val segLen = cum[seg + 1] - cum[seg]
        val t = if (segLen < 1e-5f) 0f else ((target - cum[seg]) / segLen).coerceIn(0f, 1f)
        out.add((pts[seg].first + (pts[seg + 1].first - pts[seg].first) * t) to (pts[seg].second + (pts[seg + 1].second - pts[seg].second) * t))
    }
    return out
}

// Hold-to-shape: recognizes straight lines (with gentle horizontal/vertical snap), oriented rectangles, squares,
// oriented ellipses, circles and triangles, handling hand wobble and closing overshoot. null = keep freehand stroke.
fun recognizeShapeSpec(pts: List<PaintView.Point>): EditableShape? {
    if (pts.size < 5) return null
    val p = pts.map { it.p }.average().toFloat()
    var pathLen = 0f
    for (i in 1..pts.lastIndex) pathLen += hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
    if (pathLen < 14f) return null

    val uniform = resampleUniform(pts, 96)
    if (uniform.size < 5) return null
    val a = uniform.first()
    val b = uniform.last()
    val chord = hypot(b.first - a.first, b.second - a.second)

    // 1. Straight line: doesn't double back or curve far from segment a..b.
    if (chord >= 14f && pathLen <= chord * 1.18f) {
        var sumDev = 0f
        var maxDev = 0f
        for ((x, y) in uniform) {
            val d = distToSegment(x, y, a.first, a.second, b.first, b.second)
            sumDev += d
            if (d > maxDev) maxDev = d
        }
        val avgDev = sumDev / uniform.size
        if (avgDev <= maxOf(4.5f, 0.038f * chord) && maxDev <= maxOf(11f, 0.09f * chord)) {
            var x1 = b.first
            var y1 = b.second
            val ang = atan2(y1 - a.second, x1 - a.first)
            val snapRad = Math.toRadians(3.0).toFloat()
            val nearH = abs(ang) < snapRad || abs(abs(ang) - PI.toFloat()) < snapRad
            val nearV = abs(abs(ang) - (PI / 2.0).toFloat()) < snapRad
            if (nearH) y1 = a.second else if (nearV) x1 = a.first
            return EditableShape(Tool.LINE, (a.first + x1) / 2f, (a.second + y1) / 2f, 0f, 0f, 0f, p, a.first, a.second, x1, y1)
        }
    }

    // 2. Closed-loop check (tolerates both small gaps and overshooting past the start point).
    var minX = a.first; var maxX = a.first; var minY = a.second; var maxY = a.second
    for ((x, y) in uniform) {
        minX = minOf(minX, x); maxX = maxOf(maxX, x)
        minY = minOf(minY, y); maxY = maxOf(maxY, y)
    }
    val diag = hypot(maxX - minX, maxY - minY)
    if (diag < 16f || pathLen < 1.8f * diag || pathLen > 5.0f * diag) return null

    val n = uniform.size
    val loop: List<Pair<Float, Float>> = if (chord < 0.34f * diag) {
        uniform
    } else {
        // Look for an overshoot crossing where the end comes close to an early part (or start to a late part).
        var bestD = Float.MAX_VALUE
        var bestS = 0
        var bestE = n - 1
        val maxStart = (n * 0.35f).toInt()
        val minEnd = (n * 0.65f).toInt()
        val minSpan = (n * 0.55f).toInt()
        for (s in 0..maxStart) {
            val ps = uniform[s]
            for (e in maxOf(minEnd, s + minSpan) until n) {
                val pe = uniform[e]
                val d = hypot(pe.first - ps.first, pe.second - ps.second)
                if (d < bestD) { bestD = d; bestS = s; bestE = e }
            }
        }
        if (bestD >= 0.24f * diag) return null
        resamplePairs(uniform.subList(bestS, bestE + 1), 96).ifEmpty { return null }
    }

    // 3. Oriented Rectangle and Oriented Ellipse via angle sweep + refinement.
    data class Fit(val angle: Float, val cx: Float, val cy: Float, val rx: Float, val ry: Float, val rectErr: Float, val ellipseErr: Float, val rectSides: Int)
    fun evalAngle(theta: Float): Fit {
        val c = cos(theta)
        val s = sin(theta)
        var minU = Float.MAX_VALUE; var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
        for ((x, y) in loop) {
            val u = x * c + y * s
            val v = -x * s + y * c
            if (u < minU) minU = u; if (u > maxU) maxU = u
            if (v < minV) minV = v; if (v > maxV) maxV = v
        }
        val cu = (minU + maxU) / 2f
        val cv = (minV + maxV) / 2f
        val ru = maxOf((maxU - minU) / 2f, 1f)
        val rv = maxOf((maxV - minV) / 2f, 1f)
        var sumR = 0f
        var sumE = 0f
        var hitL = 0; var hitR = 0; var hitT = 0; var hitB = 0
        for ((x, y) in loop) {
            val nx = (x * c + y * s - cu) / ru
            val ny = (-x * s + y * c - cv) / rv
            val ax = abs(nx)
            val ay = abs(ny)
            sumR += abs(maxOf(ax, ay) - 1f)
            sumE += abs(hypot(nx, ny) - 1f)
            if (abs(nx + 1f) < 0.24f) hitL++
            if (abs(nx - 1f) < 0.24f) hitR++
            if (abs(ny + 1f) < 0.24f) hitT++
            if (abs(ny - 1f) < 0.24f) hitB++
        }
        val minSide = (loop.size * 0.06f).toInt().coerceAtLeast(3)
        val sides = (if (hitL >= minSide) 1 else 0) + (if (hitR >= minSide) 1 else 0) +
            (if (hitT >= minSide) 1 else 0) + (if (hitB >= minSide) 1 else 0)
        // Center back in document coordinates.
        val cx = cu * c - cv * s
        val cy = cu * s + cv * c
        return Fit(theta, cx, cy, ru, rv, sumR / loop.size, sumE / loop.size, sides)
    }

    var bestRect = evalAngle(0f)
    var bestEll = bestRect
    for (deg in 2 until 90 step 2) {
        val f = evalAngle(Math.toRadians(deg.toDouble()).toFloat())
        if (f.rectSides == 4 && (bestRect.rectSides < 4 || f.rectErr < bestRect.rectErr)) bestRect = f
        if (f.ellipseErr < bestEll.ellipseErr) bestEll = f
    }
    // Fine 0.5-degree refinement around the best rectangle and ellipse angles.
    for (step in -3..3) {
        if (step == 0) continue
        val d = Math.toRadians(step * 0.5).toFloat()
        val fr = evalAngle(bestRect.angle + d)
        if (fr.rectSides == 4 && (bestRect.rectSides < 4 || fr.rectErr < bestRect.rectErr)) bestRect = fr
        val fe = evalAngle(bestEll.angle + d)
        if (fe.ellipseErr < bestEll.ellipseErr) bestEll = fe
    }

    // Normalize orientation to (-45 deg, +45 deg] without changing the fitted error; axis snapping happens only after picking.
    fun normalizeFit(f: Fit): Fit {
        var ang = f.angle
        var rx = f.rx
        var ry = f.ry
        val q = (PI / 4.0).toFloat()
        if (ang > q) {
            ang -= (PI / 2.0).toFloat()
            val tmp = rx; rx = ry; ry = tmp
        } else if (ang <= -q) {
            ang += (PI / 2.0).toFloat()
            val tmp = rx; rx = ry; ry = tmp
        }
        return f.copy(angle = ang, rx = rx, ry = ry)
    }
    bestRect = normalizeFit(bestRect)
    bestEll = normalizeFit(bestEll)

    // Enclosed polygon area (shoelace formula) helps distinguish slightly rounded rectangles from ellipses.
    var area2 = 0f
    for (i in loop.indices) {
        val j = (i + 1) % loop.size
        area2 += loop[i].first * loop[j].second - loop[j].first * loop[i].second
    }
    val polyArea = abs(area2) / 2f

    // 4. Triangle fit: 3 dominant vertices maximizing triangle area, with 1-pass greedy refinement.
    var mx = 0f; var my = 0f
    for ((x, y) in loop) { mx += x; my += y }
    mx /= loop.size; my /= loop.size
    fun farthestFrom(px: Float, py: Float) = loop.maxBy { (x, y) -> hypot(x - px, y - py) }
    fun triArea(a0: Pair<Float, Float>, b0: Pair<Float, Float>, c0: Pair<Float, Float>) =
        abs((b0.first - a0.first) * (c0.second - a0.second) - (b0.second - a0.second) * (c0.first - a0.first)) / 2f
    var v0 = farthestFrom(mx, my)
    var v1 = farthestFrom(v0.first, v0.second)
    var v2 = loop.maxBy { triArea(v0, v1, it) }
    v0 = loop.maxBy { triArea(it, v1, v2) }
    v1 = loop.maxBy { triArea(v0, it, v2) }
    v2 = loop.maxBy { triArea(v0, v1, it) }
    val tArea = triArea(v0, v1, v2)
    val tPerim = hypot(v1.first - v0.first, v1.second - v0.second) +
        hypot(v2.first - v1.first, v2.second - v1.second) +
        hypot(v0.first - v2.first, v0.second - v2.second)
    val inR = if (tPerim > 1e-3f) 2f * tArea / tPerim else 0f
    var triErr = Float.MAX_VALUE
    var triEdges = 0
    if (inR >= 6f) {
        var sumT = 0f
        var c0 = 0; var c1 = 0; var c2 = 0
        for ((x, y) in loop) {
            val d0 = distToSegment(x, y, v0.first, v0.second, v1.first, v1.second)
            val d1 = distToSegment(x, y, v1.first, v1.second, v2.first, v2.second)
            val d2 = distToSegment(x, y, v2.first, v2.second, v0.first, v0.second)
            val d = minOf(d0, d1, d2)
            sumT += d
            when {
                d == d0 -> c0++
                d == d1 -> c1++
                else -> c2++
            }
        }
        val minEdge = (loop.size * 0.10f).toInt().coerceAtLeast(4)
        triEdges = (if (c0 >= minEdge) 1 else 0) + (if (c1 >= minEdge) 1 else 0) + (if (c2 >= minEdge) 1 else 0)
        triErr = (sumT / loop.size) / inR
    }

    // 5. Pick the best matching shape.
    val rectOk = bestRect.rectSides == 4 && bestRect.rectErr < 0.165f
    val ellOk = bestEll.ellipseErr < 0.175f
    val triOk = triEdges == 3 && triErr < 0.145f

    if (triOk && (!rectOk || triErr < bestRect.rectErr - 0.01f) && (!ellOk || triErr < bestEll.ellipseErr - 0.01f)) {
        val verts = floatArrayOf(v0.first, v0.second, v1.first, v1.second, v2.first, v2.second)
        return EditableShape(Tool.POLYGON, mx, my, 0f, 0f, 0f, p, verts = verts)
    }

    val pickRect = when {
        rectOk && !ellOk -> true
        !rectOk && ellOk -> false
        rectOk && ellOk -> {
            if (abs(bestRect.rectErr - bestEll.ellipseErr) < 0.025f) {
                // Area ratio tie-breaker: ideal ellipse = pi/4 (~0.785), ideal rectangle = 1.00.
                val fillRatio = polyArea / (4f * bestRect.rx * bestRect.ry).coerceAtLeast(1f)
                fillRatio > 0.86f
            } else bestRect.rectErr < bestEll.ellipseErr
        }
        else -> return null
    }

    val axisSnap = Math.toRadians(7.0).toFloat()
    return if (pickRect) {
        var rx = bestRect.rx
        var ry = bestRect.ry
        val ang = if (abs(bestRect.angle) < axisSnap) 0f else bestRect.angle
        // Snap nearly-square rectangles to a clean square.
        if (minOf(rx, ry) / maxOf(rx, ry) >= 0.89f) {
            val r = (rx + ry) / 2f; rx = r; ry = r
        }
        EditableShape(Tool.RECT, bestRect.cx, bestRect.cy, rx, ry, ang, p)
    } else {
        var rx = bestEll.rx
        var ry = bestEll.ry
        var ang = if (abs(bestEll.angle) < axisSnap) 0f else bestEll.angle
        // Snap nearly-circular ellipses to a perfect circle.
        if (minOf(rx, ry) / maxOf(rx, ry) >= 0.87f) {
            val r = (rx + ry) / 2f; rx = r; ry = r; ang = 0f
        }
        EditableShape(Tool.ELLIPSE, bestEll.cx, bestEll.cy, rx, ry, ang, p)
    }
}

fun recognizeShape(pts: List<PaintView.Point>): List<PaintView.Point>? = recognizeShapeSpec(pts)?.points()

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

// Flood fill from (x, y) that can be asked for any tolerance again and again (dragging it live). Every pixel gets the
// smallest tolerance that reaches it: the lowest "highest color difference on the way" over all paths from the start.
// The fill for a tolerance is then every pixel up to it. Pixels wait in one stack per tolerance, so a higher one only
// goes on where the last one stopped and a lower one costs no new search. The first area takes up to four times as long
// as floodFill, which gives the same pixels; every further one a fraction of it. px: the image's pixels (w × h). Touches only
// its own fields and px, so it runs on any thread, one call at a time.
class Flood(private val px: IntArray, private val w: Int, private val h: Int, x: Int, y: Int) {
    // The pixels filled: a w × h mask (opaque black or 0) with its place in the picture.
    class Area(val left: Int, val top: Int, val w: Int, val h: Int, val px: IntArray) {
        fun bitmap(): Bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).extractAlpha()
    }

    private val target = px[y * w + x]
    private val level = ShortArray(w * h) // tolerance (0..255) that reaches the pixel + 1; 0 = not reached so far
    private val stacks = arrayOfNulls<IntArray>(256)
    private val tops = IntArray(256)
    // Bounds of the pixels first reached at each tolerance.
    private val minX = IntArray(256) { w }
    private val minY = IntArray(256) { h }
    private val maxX = IntArray(256) { -1 }
    private val maxY = IntArray(256) { -1 }

    init {
        reach(y * w + x, 0)
    }

    private fun reach(i: Int, from: Int) {
        if (level[i] != 0.toShort()) return
        val c = px[i]
        val v = maxOf(
            maxOf(from, abs((c ushr 24) - (target ushr 24))),
            abs((c shr 16 and 255) - (target shr 16 and 255)),
            maxOf(abs((c shr 8 and 255) - (target shr 8 and 255)), abs((c and 255) - (target and 255))),
        )
        level[i] = (v + 1).toShort()
        val s = stacks[v] ?: IntArray(256).also { stacks[v] = it }
        val n = tops[v]++
        (if (n < s.size) s else s.copyOf(n * 2).also { stacks[v] = it })[n] = i
    }

    // Pixels connected to the start whose color is within tolerance (0..1, per channel) of it, grown by 1 px so
    // anti-aliased edges get covered too, cropped to their bounds.
    fun area(tolerance: Float): Area {
        val tol = (tolerance * 255).roundToInt().coerceIn(0, 255)
        for (v in 0..tol) {
            // Neighbors land in this stack or a later one, never an earlier one.
            while (tops[v] > 0) {
                val i = stacks[v]!![--tops[v]]
                val yy = i / w
                val xx = i - yy * w
                if (xx < minX[v]) minX[v] = xx
                if (xx > maxX[v]) maxX[v] = xx
                if (yy < minY[v]) minY[v] = yy
                if (yy > maxY[v]) maxY[v] = yy
                if (xx > 0) reach(i - 1, v)
                if (xx < w - 1) reach(i + 1, v)
                if (yy > 0) reach(i - w, v)
                if (yy < h - 1) reach(i + w, v)
            }
            stacks[v] = null
        }
        return grown(w, h, (0..tol).minOf { minX[it] }, (0..tol).minOf { minY[it] }, (0..tol).maxOf { maxX[it] }, (0..tol).maxOf { maxY[it] }) {
            level[it].toInt() in 1..tol + 1
        }
    }
}

// The pixels that are `on` (all within these bounds) grown by 1 px, cropped.
private inline fun grown(w: Int, h: Int, minX: Int, minY: Int, maxX: Int, maxY: Int, on: (Int) -> Boolean): Flood.Area {
    val left = maxOf(minX - 1, 0)
    val top = maxOf(minY - 1, 0)
    val bw = minOf(maxX + 1, w - 1) - left + 1
    val bh = minOf(maxY + 1, h - 1) - top + 1
    val out = IntArray(bw * bh)
    for (j in 0 until bh) for (i in 0 until bw) {
        val gx = left + i
        val gy = top + j
        val g = gy * w + gx
        if (on(g) || (gx > 0 && on(g - 1)) || (gx < w - 1 && on(g + 1)) || (gy > 0 && on(g - w)) || (gy < h - 1 && on(g + w))) {
            out[j * bw + i] = 0xFF000000.toInt()
        }
    }
    return Flood.Area(left, top, bw, bh, out)
}

// Largest gap gapFill can close, in px.
const val MAX_FILL_GAP = 40

// Flood fill that doesn't run out through holes in the lines up to `gap` px wide. Like a ball rolling through the
// area: it reaches what it can without coming closer to a line than half the gap. Everything else (corners, the holes
// themselves) goes to the area it is nearest to, so in a hole the fill meets the outside in the middle. A start closer to
// a line than that begins at the nearest place where the ball fits; where there is none, smaller gaps are closed.
// Like floodFill otherwise: tolerance as there, grown by 1 px, touches only its arguments.
fun gapFill(px: IntArray, w: Int, h: Int, x: Int, y: Int, tolerance: Float, gap: Int): Flood.Area {
    val start = y * w + x
    val target = px[start]
    val tol = (tolerance * 255).roundToInt()
    fun near(c: Int) = abs((c ushr 24) - (target ushr 24)) <= tol &&
        abs((c shr 16 and 255) - (target shr 16 and 255)) <= tol &&
        abs((c shr 8 and 255) - (target shr 8 and 255)) <= tol &&
        abs((c and 255) - (target and 255)) <= tol
    // Distance to the nearest pixel that isn't near, 3 per step and 4 per diagonal one, up to FAR. The picture's edge
    // is no line.
    val far = 127
    val d = ByteArray(w * h) { if (near(px[it])) far.toByte() else 0 }
    for (yy in 0 until h) for (xx in 0 until w) {
        val i = yy * w + xx
        var v = d[i].toInt()
        if (v == 0) continue
        if (xx > 0) v = minOf(v, d[i - 1] + 3)
        if (yy > 0) {
            v = minOf(v, d[i - w] + 3)
            if (xx > 0) v = minOf(v, d[i - w - 1] + 4)
            if (xx < w - 1) v = minOf(v, d[i - w + 1] + 4)
        }
        d[i] = v.toByte()
    }
    for (yy in h - 1 downTo 0) for (xx in w - 1 downTo 0) {
        val i = yy * w + xx
        var v = d[i].toInt()
        if (v == 0) continue
        if (xx < w - 1) v = minOf(v, d[i + 1] + 3)
        if (yy < h - 1) {
            v = minOf(v, d[i + w] + 3)
            if (xx < w - 1) v = minOf(v, d[i + w + 1] + 4)
            if (xx > 0) v = minOf(v, d[i + w - 1] + 4)
        }
        d[i] = v.toByte()
    }
    // First in, first out, so areas grow evenly. from: labels as they were set before.
    val label = ByteArray(w * h)
    var queue = IntArray(4096)
    var head = 0
    var tail = 0
    fun put(i: Int) {
        if (tail == queue.size) {
            // Room at the front again, or a bigger one.
            val next = if (head > queue.size / 2) queue else IntArray(queue.size * 2)
            System.arraycopy(queue, head, next, 0, tail - head)
            queue = next
            tail -= head
            head = 0
        }
        queue[tail++] = i
    }
    // Spreads the labels of the pixels in the queue over unlabeled neighbors with a distance over `above`, at most
    // `around` px away from the start; stops at the first with a distance over `until`.
    fun spread(above: Int, around: Int = Int.MAX_VALUE, until: Int = Int.MAX_VALUE): Int {
        while (head < tail) {
            val i = queue[head++]
            if (d[i] > until) return i
            val xx = i % w
            fun step(j: Int) {
                if (label[j] == 0.toByte() && d[j] > above && abs(j % w - x) <= around && abs(j / w - y) <= around) {
                    label[j] = label[i]
                    put(j)
                }
            }
            if (xx > 0) step(i - 1)
            if (xx < w - 1) step(i + 1)
            if (i >= w) step(i - w)
            if (i < w * (h - 1)) step(i + w)
        }
        return -1
    }
    fun begin(i: Int) {
        head = 0
        tail = 0
        label[i] = 1
        put(i)
    }
    var reach = 3 * ((minOf(gap, MAX_FILL_GAP) + 1) / 2)
    begin(start)
    var seed = spread(0, around = reach, until = reach)
    label.fill(0)
    if (seed < 0) {
        reach = minOf(reach, d[start] - 1)
        seed = start
    }
    begin(seed)
    spread(reach)
    // Every other place where the ball fits is outside.
    for (i in label.indices) if (label[i] == 0.toByte() && d[i] > reach) label[i] = 2
    head = 0
    tail = 0
    for (i in label.indices) if (label[i] != 0.toByte()) {
        val xx = i % w
        fun open(j: Int) = label[j] == 0.toByte() && d[j] > 0
        if ((xx > 0 && open(i - 1)) || (xx < w - 1 && open(i + 1)) || (i >= w && open(i - w)) || (i < w * (h - 1) && open(i + w))) put(i)
    }
    spread(0)
    label[start] = 1
    var minX = x
    var maxX = x
    var minY = y
    var maxY = y
    for (i in label.indices) if (label[i] == 1.toByte()) {
        minX = minOf(minX, i % w)
        maxX = maxOf(maxX, i % w)
        minY = minOf(minY, i / w)
        maxY = maxOf(maxY, i / w)
    }
    return grown(w, h, minX, minY, maxX, maxY) { label[it] == 1.toByte() }
}

enum class TextAlign(val label: String) {
    LEFT("Links"),
    CENTER("Zentriert"),
    RIGHT("Rechts");

    fun toLayoutAlignment(): Layout.Alignment = when (this) {
        LEFT -> Layout.Alignment.ALIGN_NORMAL
        CENTER -> Layout.Alignment.ALIGN_CENTER
        RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
    }
}

fun textStyle(bold: Boolean, italic: Boolean): Int = when {
    bold && italic -> Typeface.BOLD_ITALIC
    bold -> Typeface.BOLD
    italic -> Typeface.ITALIC
    else -> Typeface.NORMAL
}

// Safe file name for an imported .ttf / .otf font stored in filesDir/fonts/.
fun sanitizeFontFileName(raw: String): String {
    val trimmed = raw.trim().substringAfterLast('/').substringAfterLast('\\')
    val ext = trimmed.substringAfterLast('.', "").lowercase().takeIf { it == "ttf" || it == "otf" } ?: "ttf"
    val base = trimmed.substringBeforeLast('.', trimmed)
        .replace(Regex("[^A-Za-z0-9._ -]"), "_")
        .trim(' ', '.', '_')
        .take(48)
        .ifEmpty { "Schrift_${System.currentTimeMillis()}" }
    return "$base.$ext"
}

// Whether a name (from a backup, so untrusted) is a plain font file name as sanitizeFontFileName makes them.
fun isFontFile(name: String) = Regex("""[A-Za-z0-9_-][A-Za-z0-9._ -]{0,60}\.(ttf|otf)""").matches(name)

// What a text layer was made of, so the text can be edited again: textBitmap's input, its size (w × h, margin pad)
// and where it sits in the document (matrix, from that bitmap into the document).
data class TextSpec(
    val text: String, val size: Float, val color: Int, val family: String, val bold: Boolean,
    val pad: Int, val w: Int, val h: Int, val matrix: Matrix,
    val italic: Boolean = false,
    val align: TextAlign = TextAlign.LEFT,
    val lineSpacing: Float = 1.0f,
    val letterSpacing: Float = 0.0f,
)

fun textName(text: String) = "Text: ${text.lines().first().take(16)}"

// Text (may have several lines) as a bitmap, with a margin for glyphs that reach past their advance (italic/cursive).
// pad = that margin; the text's top-left is at (pad, pad).
fun textBitmap(
    text: String, size: Float, color: Int, typeface: Typeface,
    align: TextAlign = TextAlign.LEFT,
    lineSpacing: Float = 1.0f,
    letterSpacing: Float = 0.0f,
): Pair<Bitmap, Int> {
    val cleanLine = lineSpacing.coerceIn(0.6f, 3.0f)
    val cleanLetter = letterSpacing.coerceIn(-0.15f, 0.8f)
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = size
        this.typeface = typeface
        this.letterSpacing = cleanLetter
    }
    val w = ceil(text.lines().maxOf { Layout.getDesiredWidth(it, paint) }).toInt().coerceIn(1, 8192)
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, w)
        .setAlignment(align.toLayoutAlignment())
        .setLineSpacing(0f, cleanLine)
        .build()
    val pad = maxOf(4, (size / 3f).toInt())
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

// Gradient from color to transparent (spec == null) or multi-stop gradient (spec != null):
// linear along the drag, radial around the start, or sweep around the start beginning in the drag direction.
fun gradientShader(tool: Tool, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, spec: GradSpec? = null): Shader {
    val colors = spec?.colorsArray() ?: intArrayOf(color, color and 0x00FFFFFF)
    val positions = spec?.positionsArray()
    return when (tool) {
        Tool.RADIAL -> RadialGradient(x0, y0, maxOf(1f, hypot(x1 - x0, y1 - y0)), colors, positions, Shader.TileMode.CLAMP)
        Tool.SWEEP -> SweepGradient(x0, y0, colors, positions).apply {
            setLocalMatrix(Matrix().apply { setRotate(Math.toDegrees(atan2(y1 - y0, x1 - x0).toDouble()).toFloat(), x0, y0) })
        }
        else -> LinearGradient(x0, y0, x1, y1, colors, positions, Shader.TileMode.CLAMP)
    }
}
