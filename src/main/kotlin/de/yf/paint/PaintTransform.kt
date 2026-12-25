package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import de.yf.paint.PaintView.Floating
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Mode
import de.yf.paint.PaintView.Ruler
import de.yf.paint.PaintView.Transform
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

// PaintView: floating pixels and their handles, guides and the ruler.

// Ruler on (across the middle of the screen, level on screen) or off.
fun PaintView.toggleRuler() {
    ruler = if (ruler != null) null else {
        val p = floatArrayOf(width / 2f, height / 2f, width / 2f + 1f, height / 2f).also { screenToDoc.mapPoints(it) }
        Ruler(p[0], p[1], Math.toDegrees(atan2(p[3] - p[1], p[2] - p[0]).toDouble()).toFloat())
    }
}

// The ruler on screen: its point and the unit direction of its line.
internal fun PaintView.rulerOnScreen(r: Ruler): FloatArray {
    val a = Math.toRadians(r.deg.toDouble())
    val p = floatArrayOf(r.x, r.y, r.x + cos(a).toFloat(), r.y + sin(a).toFloat())
    docToScreen.mapPoints(p)
    val len = hypot(p[2] - p[0], p[3] - p[1])
    return floatArrayOf(p[0], p[1], (p[2] - p[0]) / len, (p[3] - p[1]) / len)
}

// Signed screen distance of (sx, sy) from the ruler's middle line.
internal fun PaintView.rulerDist(r: Ruler, sx: Float, sy: Float): Float {
    val (cx, cy, ux, uy) = rulerOnScreen(r)
    return (sx - cx) * -uy + (sy - cy) * ux
}

// A translucent band across the screen with ticks along both edges; while held, its angle in the picture.
internal fun PaintView.drawRuler(canvas: Canvas, r: Ruler) {
    val (cx, cy, ux, uy) = rulerOnScreen(r)
    val half = RULER_WIDTH_PX / 2
    // Drawn around the point of the line nearest the screen center, long enough to cross the whole screen.
    val mid = (width / 2f - cx) * ux + (height / 2f - cy) * uy
    val reach = hypot(width.toFloat(), height.toFloat())
    canvas.save()
    canvas.translate(cx, cy)
    canvas.rotate(Math.toDegrees(atan2(uy, ux).toDouble()).toFloat())
    canvas.drawRect(mid - reach, -half, mid + reach, half, rulerFill)
    canvas.drawLine(mid - reach, -half, mid + reach, -half, rulerLinePaint)
    canvas.drawLine(mid - reach, half, mid + reach, half, rulerLinePaint)
    val step = 24f
    for (k in ((mid - reach) / step).toInt()..((mid + reach) / step).toInt()) {
        val x = k * step
        val l = if (k % 5 == 0) 22f else 11f
        canvas.drawLine(x, -half, x, -half + l, rulerLinePaint)
        canvas.drawLine(x, half, x, half - l, rulerLinePaint)
    }
    if (rulerGrab) {
        // Counterclockwise from the picture's horizontal, 0..179.
        val deg = ((-r.deg).roundToInt() % 180 + 180) % 180
        canvas.drawText("$deg°", 0f, rulerText.textSize / 3, rulerText)
    }
    canvas.restore()
}

// Moves the ruler by a screen-space matrix (the fingers' move and turn).
internal fun PaintView.moveRuler(r: Ruler, t: Matrix) = r.map(Matrix(docToScreen).apply {
    postConcat(t)
    postConcat(screenToDoc)
})

// The ruler edge a stroke starting at screen point (sx, sy) runs along (the nearer one), or null if too far.
// The stroke's middle runs on the edge.
internal fun PaintView.rulerEdge(sx: Float, sy: Float): FloatArray? {
    val r = ruler ?: return null
    val (cx, cy, ux, uy) = rulerOnScreen(r)
    val d = (sx - cx) * -uy + (sy - cy) * ux
    val half = RULER_WIDTH_PX / 2
    if (abs(d) > half + RULER_REACH_PX) return null
    val side = if (d < 0) -half else half
    val p = floatArrayOf(cx - uy * side, cy + ux * side, cx - uy * side + ux, cy + ux * side + uy)
    screenToDoc.mapPoints(p)
    val len = hypot(p[2] - p[0], p[3] - p[1])
    return floatArrayOf(p[0], p[1], (p[2] - p[0]) / len, (p[3] - p[1]) / len)
}

fun PaintView.startGuideEdit() {
    if (guide == null) return
    commitSelection()
    cancelSelect()
    mode = Mode.GUIDE
    invalidate()
}

fun PaintView.endGuideEdit() {
    if (mode == Mode.GUIDE) mode = Mode.DRAW
    invalidate()
}

// Lifts the selected pixels of the active layer (or all of it) so they can be moved, distorted or warped; with
// transformScope those of its group or of all layers, which then move as one.
// whole: only the active layer, all of it even if there is a selection. only: these layers, whatever the scope.
fun PaintView.startTransform(kind: TransformKind, whole: Boolean = false, only: List<Layer>? = null) {
    commitSelection()
    cancelSelect()
    val a = layers[active]
    val ls = when {
        only != null -> only
        whole -> listOf(a)
        transformScope == TransformScope.GROUP && a.group != null -> layers.filter { it.group === a.group }
        transformScope == TransformScope.ALL -> layers.toList()
        else -> listOf(a)
    }.filter { it.adjust == null }
    val m = if (whole) null else selMask
    val r = (if (m != null) Masks.bounds(m) else ls.mapNotNull { Masks.contentBounds(it.bitmap) }.reduceOrNull { u, b -> u.apply { union(b) } }) ?: return
    floating = Floating(ls.map { it to Masks.lift(it.bitmap, m, r) }, m, Placement(kind, r))
    mode = Mode.TRANSFORM
    invalidate()
}

fun PaintView.flipFloating(horizontal: Boolean) {
    floating?.place?.flip(horizontal)
    invalidate()
}

// Puts floating pixels down where they are; the selection moves along. Several layers: one Transform each,
// undone together.
fun PaintView.commitSelection() {
    finishReplay()
    commitShape()
    val f = floating ?: return
    floating = null
    mode = Mode.DRAW
    if (f.place.changed) {
        val batch = if (f.lifted.size > 1) Any() else null
        for ((l, _) in f.lifted) push(Transform(l, f.mask, f.place.copy()).also { it.batch = batch })
        f.mask?.let { selMask = transformMask(it, f.place) }
    }
    f.recycle()
    invalidate()
}

internal fun PaintView.transformMask(m: Bitmap, place: Placement): Bitmap {
    val r = place.r
    val cropped = Bitmap.createBitmap(m, r.left, r.top, r.width(), r.height())
    return Bitmap.createBitmap(docW, docH, Bitmap.Config.ALPHA_8).also { place.draw(Canvas(it), cropped, bitmapPaint) }
}

// The transform handle the pen (at pt in the document) grabs, or -1 to move the pixels. On small ones the handles
// lie close together: inside them they then only take a quarter of the shorter side, so the middle still moves.
internal fun PaintView.grabHandle(p: Placement, sx: Float, sy: Float): Int {
    val zoom = docToScreen.mapRadius(1f)
    val h = p.handles(SHAPE_ROT_HANDLE_PX / zoom)
    val reach = if (!p.contains(pt[0], pt[1])) GRAB_PX else {
        minOf(GRAB_PX, minOf(hypot(h[2] - h[0], h[3] - h[1]), hypot(h[4] - h[2], h[5] - h[3])) * zoom / 4)
    }
    return nearestHandle(h, sx, sy, reach).also {
        if (it < 0) return@also
        grabX = h[2 * it] - pt[0]
        grabY = h[2 * it + 1] - pt[1]
    }
}

// Index of the point in h (x, y pairs in document coordinates) within reach of screen point (sx, sy), or -1.
internal fun PaintView.nearestHandle(h: FloatArray?, sx: Float, sy: Float, reach: Float = GRAB_PX): Int {
    if (h == null) return -1
    val s = h.copyOf()
    docToScreen.mapPoints(s)
    var best = -1
    var bestD = reach
    for (k in s.indices step 2) {
        val d = hypot(s[k] - sx, s[k + 1] - sy)
        if (d < bestD) {
            bestD = d
            best = k / 2
        }
    }
    return best
}
