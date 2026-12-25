package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import de.yf.paint.PaintView.Clone
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Point
import de.yf.paint.PaintView.Stroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

// PaintView: from pen samples to strokes (brush, smudge, liquify, clone stamp, snapping).

internal fun PaintView.markLive(l: Int, t: Int, r: Int, b: Int) = liveTiles?.mark(l, t, r, b) ?: Unit

// Before a smudge or liquify stroke changes the first pixel of b.
internal fun PaintView.startLive(b: Bitmap) {
    liveTiles = gpu[b]?.takeIf { it.first == b.generationId && isHardwareAccelerated }?.let { LiveTiles(b, it.second) }
}

internal fun PaintView.sendWet() {
    val s = current ?: return
    wet?.add(wetSent, s.points.subList(wetSent, s.points.size), predicted())
    wetSent = settled(s)
}

// Thin ends (Brush.taperIn, taperOut) for a whole open line; closed shapes have no ends. The eraser keeps its width.
// Returns the index of the first point that changed.
internal fun PaintView.taperLine(s: Stroke, drawing: Boolean = false): Int {
    val a = s.points.first()
    val b = s.points.last()
    if (s.erase || (shaped && hypot(b.x - a.x, b.y - a.y) <= 1f)) return s.points.size
    return taper(s.points, s.brush, s.size, drawing)
}

// The first points of a stroke in progress that smoothing won't move anymore.
internal fun PaintView.settled(s: Stroke) = maxOf(0, s.points.size - unsettled(s.brush.smoothing))

// After new points of a stroke this view shows itself: draws those that won't change anymore into `ink`.
// changed = the first point whose width changed with the new ones.
internal fun PaintView.growInk(changed: Int) {
    val s = current ?: return
    if (direct != null) return
    if (ink?.let { changed < it.size } == true) ink = null // rare, see tapered(); starts over
    val n = if (s.erase) s.points.size else tapered(s.points, s.brush, s.size)
    (ink ?: Ink(s, docW, docH, context.mainExecutor).also { ink = it }).grow(s.points, minOf(n, settled(s)))
}

// Predicted pen positions in document coordinates, at the current (smoothed) pressure.
// None past a thin end: they would only add a hairline that vanishes when the pen lifts.
internal fun PaintView.predicted(): List<Point> {
    if ((current?.brush?.taperOut ?: 0f) > 0f) return emptyList()
    val ev = runCatching { predictor.predict() }.getOrNull() ?: return emptyList()
    val out = ArrayList<Point>()
    val k = current?.points?.lastOrNull()?.k ?: 1f
    val i = ev.findPointerIndex(pointerId)
    if (i >= 0) {
        for (h in 0 until ev.historySize) {
            toDoc(ev.getHistoricalX(i, h), ev.getHistoricalY(i, h))
            out.add(Point(pt[0], pt[1], smoothP, lastTilt, smoothV, k))
        }
        toDoc(ev.getX(i), ev.getY(i))
        out.add(Point(pt[0], pt[1], smoothP, lastTilt, smoothV, k))
    }
    ev.recycle()
    return out
}

// The wet layer floats above everything, so it is only exact when nothing changes how the stroke looks
// in the finished picture: no eraser, no layer transparency, no smudge, no color mixing, no symmetry, no filled shape,
// no selection, no blend mode, no locked transparency, no clipping, no visible layer above, no group opacity or blend mode.
// Stroke opacity and grain it applies itself, like drawFinished.
internal fun PaintView.wetExact(s: Stroke): Boolean {
    val idx = layers.indexOf(s.layer)
    if (idx < 0) return false
    val above = layers.subList(idx + 1, layers.size)
    return !grayscalePreview && !s.erase && !s.lockAlpha && s.brush.smudge == 0f && s.brush.mix == 0f && s.clone == null &&
        s.sym == null && !s.fill && s.mask == null && s.layer.mask == null &&
        s.layer.opacity == 1f && !s.layer.clip && s.layer.effects?.active != true &&
        s.layer.blend == BlendMode.SRC_OVER && above.none { it.visible } &&
        s.layer.group.let { it == null || (it.opacity == 1f && it.blend == BlendMode.SRC_OVER) }
}

// x, y in screen coordinates; speed is measured on screen, so it feels the same at any zoom.
internal fun PaintView.add(x: Float, y: Float, p: Float, tilt: Float, t: Long) {
    if (t > lastT) {
        val speed = hypot(x - lastSX, y - lastSY) / (t - lastT) / VELOCITY_FULL
        smoothV += (speed.coerceIn(0f, 1f) - smoothV) * VELOCITY_SMOOTHING
        lastSX = x
        lastSY = y
        lastT = t
    }
    lastTilt = tilt
    toDoc(x, y)
    alongRuler()
    val g = snapGuide
    if (g != null && current?.points?.isNotEmpty() == true) {
        val dx = pt[0] - startX
        val dy = pt[1] - startY
        if (snapDir == null) {
            // Wait until the pen has moved far enough to tell which guide line it follows.
            if (hypot(dx, dy) * docToScreen.mapRadius(1f) < SNAP_DECIDE_PX) return
            snapDir = g.direction(startX, startY, dx, dy)
        }
        snapDir?.let { d ->
            val t = dx * d.x + dy * d.y
            pt[0] = startX + d.x * t
            pt[1] = startY + d.y * t
        }
    } else if (rulerLine == null && grid?.canSnap == true && current?.points?.isNotEmpty() == true) {
        val dx = pt[0] - startX
        val dy = pt[1] - startY
        if (snapDir == null) {
            if (hypot(dx, dy) * docToScreen.mapRadius(1f) < SNAP_DECIDE_PX) return
            snapDir = if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) PointF(1f, 0f) else PointF(0f, 1f)
        }
        snapDir?.let { d ->
            val t = dx * d.x + dy * d.y
            pt[0] = startX + d.x * t
            pt[1] = startY + d.y * t
        }
    }
    smoothP += (p - smoothP) * PRESSURE_SMOOTHING
    val s = current ?: return
    raw.add(Point(pt[0], pt[1], smoothP, tilt, smoothV))
    smoothLast(raw, s.points, s.brush.smoothing)
}

// Moves pt onto the guide line through (x0, y0) closest to the direction from there to pt.
internal fun PaintView.snapAlong(g: Guide, x0: Float, y0: Float) {
    val dx = pt[0] - x0
    val dy = pt[1] - y0
    val d = g.direction(x0, y0, dx, dy) ?: return
    val t = dx * d.x + dy * d.y
    pt[0] = x0 + d.x * t
    pt[1] = y0 + d.y * t
}

// Moves pt onto the horizontal or vertical axis through (x0, y0) closest to pt (square grid snapping).
internal fun PaintView.snapOrtho(x0: Float, y0: Float) {
    if (kotlin.math.abs(pt[0] - x0) >= kotlin.math.abs(pt[1] - y0)) pt[1] = y0 else pt[0] = x0
}

// Polygon corner at pt; with snapping on a guide, the edge from the corner before follows the guide.
internal fun PaintView.polyCorner(pts: List<Point>): Point {
    val g = guide?.takeIf { snap }
    if (g != null && pts.size >= 2) pts[pts.size - 2].let { snapAlong(g, it.x, it.y) }
    else if (grid?.canSnap == true && pts.size >= 2) pts[pts.size - 2].let { snapOrtho(it.x, it.y) }
    return Point(pt[0], pt[1], 1f)
}

// Polygon tool: each touch places a corner (the pen can still drag it). Touching the first corner closes the
// polygon (filled if shapes are filled), touching the last one again ends it open; either draws it as one stroke.
internal fun PaintView.polygonDown(sx: Float, sy: Float, l: Layer, erase: Boolean) {
    val pts = polyPts ?: arrayListOf<Point>().also { polyPts = it }
    fun near(p: Point) = floatArrayOf(p.x, p.y).also { docToScreen.mapPoints(it) }.let { hypot(it[0] - sx, it[1] - sy) < GRAB_PX }
    val closed = pts.size >= 3 && near(pts[0])
    if (closed || (pts.size >= 2 && near(pts.last()))) {
        polyPts = null
        pointerId = -1
        val c = FloatArray(pts.size * 2).also { for ((k, p) in pts.withIndex()) { it[2 * k] = p.x; it[2 * k + 1] = p.y } }
        finishStroke(Stroke(
            l, color, size, strokeBrush().copy(smudge = 0f), erase, lockAlpha = l.lockAlpha, curves = curves, sym = currentSym(),
            fill = shapeFill && closed, mask = selMask,
        ).apply { points.addAll(polyPoints(c, closed, 1f)) })
        return
    }
    pts.add(Point(pt[0], pt[1], 1f))
    pts[pts.lastIndex] = polyCorner(pts)
}

// Moves pt onto the ruler edge of the stroke in progress, if it runs along one.
internal fun PaintView.alongRuler() {
    val l = rulerLine ?: return
    val k = (pt[0] - l[0]) * l[2] + (pt[1] - l[1]) * l[3]
    pt[0] = l[0] + l[2] * k
    pt[1] = l[1] + l[3] * k
}

internal fun PaintView.currentSym() = symType?.let { Symmetry(it, symN, docW / 2f, docH / 2f) }

internal fun PaintView.lassoAdd(x: Float, y: Float) {
    toDoc(x, y)
    current?.points?.add(Point(pt[0], pt[1], 1f))
}

internal fun PaintView.liquifyAdd(x: Float, y: Float) {
    liquify?.points?.add(PointF(x, y))
    liquifyWalker?.add(x, y)
    invalidate()
}

// The brush a new stroke keeps: the current one with `opacity` applied (a copy, so replay stays the same).
internal fun PaintView.strokeBrush() = if (opacity < 1f) brush.copy(opacity = brush.opacity * opacity) else brush

// Clone stamp: the first touch sets the source. After that a stroke paints the layer's own pixels from the
// source, at the offset the first stroke set. Holding the pen still where it touched down sets a new source
// (holdToShape).
internal fun PaintView.startClone(e: MotionEvent, i: Int, l: Layer) {
    val src = cloneSrc
    if (src == null) {
        setCloneSource(startX, startY)
        pointerId = -1
        return
    }
    val o = cloneOffset ?: intArrayOf((src.x - startX).roundToInt(), (src.y - startY).roundToInt()).also { cloneOffset = it }
    // The layer (or the picture) as the stroke starts, so the stroke never reads what it paints itself.
    // Immutable: the view uploads it once while the stroke is shown live.
    // ponytail: cloneAll composites every layer at pen down (tens of ms on big pictures); crop to the reach of
    // the brush around the source if that lags.
    val px = if (cloneAll) {
        val all = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        composite(Canvas(all), live = false, withPaper = false)
        all.copy(Bitmap.Config.ARGB_8888, false).also { all.recycle() }
    } else {
        l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
    }
    startBrush(e, i, l, erase = false, clone = Clone(px, -o[0], -o[1]))
}

internal fun PaintView.setCloneSource(x: Float, y: Float) {
    cloneSrc = PointF(x, y)
    cloneOffset = null
    cloneEnd = null
    onNote("Quelle gesetzt")
    invalidate()
}

// Where the clone stamp reads now: the source as set until the first stroke, then the pen (or the hovering pen,
// or where the last stroke ended) plus the offset.
internal fun PaintView.cloneMark(): PointF? {
    val src = cloneSrc ?: return null
    val o = cloneOffset ?: return src
    val at = current?.takeIf { it.clone != null }?.points?.lastOrNull()?.let { PointF(it.x, it.y) }
        ?: PointF(hoverX, hoverY).takeIf { hovering } ?: cloneEnd ?: return src
    return PointF(at.x + o[0], at.y + o[1])
}

// The source pixels the finished clone stroke can reach (its points grown by its reach), so the op keeps no copy
// of the whole layer. Nothing in reach (the source lies off the layer): one transparent pixel, which paints nothing.
internal fun PaintView.cropClone(s: Stroke, c: Clone): Clone {
    val m = StrokeRenderer.reach(s)
    val r = RectF(s.points[0].x, s.points[0].y, s.points[0].x, s.points[0].y)
    for (p in s.points) r.union(p.x, p.y)
    r.inset(-m, -m)
    val left = maxOf(floor(r.left).toInt() - c.left, 0)
    val top = maxOf(floor(r.top).toInt() - c.top, 0)
    val right = minOf(ceil(r.right).toInt() - c.left, c.pixels.width)
    val bottom = minOf(ceil(r.bottom).toInt() - c.top, c.pixels.height)
    if (right <= left || bottom <= top) return Clone(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), 0, 0)
    return Clone(Bitmap.createBitmap(c.pixels, left, top, right - left, bottom - top), c.left + left, c.top + top)
}

internal fun PaintView.startBrush(e: MotionEvent, i: Int, l: Layer, erase: Boolean, clone: Clone? = null) {
    val smudge = brush.smudge > 0f && !erase && clone == null
    // The clone stamp reads one offset, so it has no symmetric copies; its brush only gives the shape, so no
    // smudge either.
    val s = Stroke(
        l, color, size, if (clone != null) strokeBrush().copy(smudge = 0f, mix = 0f) else strokeBrush(), erase,
        lockAlpha = l.lockAlpha, curves = curves, sym = if (clone != null) null else currentSym(),
        mask = selMask, clone = clone,
    )
    current = s
    ink = null
    raw.clear()
    // On or near the ruler the stroke runs along its edge; guides don't apply then.
    rulerLine = rulerEdge(e.getX(i), e.getY(i))
    snapGuide = guide?.takeIf { snap && rulerLine == null }
    snapDir = null
    smoothP = e.getPressure(i)
    smoothV = 0f
    lastSX = e.getX(i)
    lastSY = e.getY(i)
    lastT = e.eventTime
    add(e.getX(i), e.getY(i), e.getPressure(i), tiltOf(e, i, -1), e.eventTime)
    shaped = false
    if (shapeDrag != -1) shapeEdit?.let { sh -> shapeStroke?.let { ss -> applyShapePoints(ss, sh) } }
    shapeDrag = -1
    if (shapeStroke == null) shapeEdit = null
    holdX = e.getX(i)
    holdY = e.getY(i)
    postDelayed(holdToShape, SHAPE_HOLD_MS)
    if (smudge) {
        l.canvas // its base, before the pixels change
        startLive(l.bitmap)
        direct = StrokeRenderer.Smudge(s)
        drawDirect()
    }
    taperLine(s, drawing = true)
    wet?.takeIf { wetExact(s) }?.let {
        it.begin(s, docToScreen, docRect)
        wetActive = true
        wetSent = 0
        sendWet()
    }
}

// Pen tilt as 0 (upright) .. 1 (flat). h = history index, -1 = current sample. Fingers report 0.
internal fun PaintView.tiltOf(e: MotionEvent, i: Int, h: Int): Float {
    val rad = if (h < 0) e.getAxisValue(MotionEvent.AXIS_TILT, i) else e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h)
    return (rad / (PI / 2).toFloat()).coerceIn(0f, 1f)
}

// Smudged pixels can't be taken back, so points that may still move wait (finishStroke draws the last ones).
internal fun PaintView.drawDirect() {
    val d = direct ?: return
    strokeRenderer.smudgeMore(d, complete = false, limit = settled(d.stroke))
    liveTiles?.update()
}

internal fun PaintView.finishStroke(s: Stroke) {
    s.clone?.let { c ->
        s.clone = cropClone(s, c)
        s.points.lastOrNull()?.let { cloneEnd = PointF(it.x, it.y) }
        if (!cloneAligned) cloneOffset = null // the next stroke reads from the source again
    }
    val d = direct
    if (d == null) {
        push(s)
    } else {
        // Already in the layer up to the last point; draw the rest and record it.
        strokeRenderer.smudgeMore(d, complete = true)
        history.add(s)
        redoStack.clear()
        checkpoint(s.layer)
        invalidate()
        onEdit()
    }
    current = null
}
