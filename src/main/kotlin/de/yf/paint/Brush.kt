package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.random.Random

// Calibration knobs: tune by feel on the real device.
private const val MIN_WIDTH = 0.15f     // width at zero pressure, as fraction of brush size
private const val PRESSURE_GAMMA = 1.0f // >1 = softer start, <1 = gets thick faster

// spacing: distance between stamps as fraction of the stroke width (0 = smooth path, no stamps).
// flow: opacity of a single stamp; overlapping stamps build up.
// opacity: opacity of the whole stroke, applied once, so overlaps inside one stroke don't darken.
enum class Brush(val label: String, val spacing: Float, val flow: Float, val opacity: Float) {
    PEN("Stift", 0f, 1f, 1f),
    MARKER("Marker", 0f, 1f, 0.5f),
    PENCIL("Bleistift", 0.3f, 0.5f, 1f),
    AIRBRUSH("Airbrush", 0.08f, 0.08f, 1f);

    // Stamp tip as alpha mask, drawn in the paint color. null = smooth path brush.
    val tip: Bitmap? by lazy {
        when (this) {
            PENCIL -> tip(64) { d, r -> if (d < 1 && r.nextFloat() < 0.45f) r.nextFloat() else 0f }
            AIRBRUSH -> tip(128) { d, _ -> 1 - d * d }
            else -> null
        }
    }
}

// alpha(d, random): d = distance from the tip center, 0..1 at the rim.
private fun tip(n: Int, alpha: (Float, Random) -> Float): Bitmap {
    val r = Random(1)
    val px = IntArray(n * n) { i ->
        val d = hypot(i % n - n / 2f + 0.5f, i / n - n / 2f + 0.5f) / (n / 2f)
        (alpha(d, r).coerceIn(0f, 1f) * 255).toInt() shl 24
    }
    return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).extractAlpha()
}

// Draws strokes. One instance per thread: it owns its scratch Paint/Path/Matrix.
// Drawing a stroke in pieces through a Cursor gives exactly the same pixels as drawing it at once,
// which lets the wet layer draw only what is new while PaintView draws finished strokes whole.
class StrokeRenderer {
    class Cursor(val stroke: PaintView.Stroke) {
        var next = 0      // next point index to draw
        var walked = 0f   // stamp brushes: distance since the last stamp
        val rnd = Random(stroke.seed)
    }

    private val path = Path()
    private val matrix = Matrix()
    private val eraseMode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val stampPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(canvas: Canvas, s: PaintView.Stroke) = drawMore(canvas, Cursor(s), complete = true)

    // complete = no more points will come, so the end of the stroke can be drawn too.
    // limit = stop when the cursor reaches this point index, to redraw exactly what an earlier cursor drew.
    // cull = skip drawing (but keep walking, so stamps stay identical) whatever lies outside this rect.
    fun drawMore(canvas: Canvas, c: Cursor, complete: Boolean, limit: Int = Int.MAX_VALUE, cull: RectF? = null) {
        if (c.stroke.points.isEmpty()) return
        val tip = c.stroke.brush.tip
        if (tip != null) stamps(canvas, c, tip, limit, cull) else smooth(canvas, c, complete, limit, cull)
    }

    // Quadratic curve from midpoint to midpoint, each input point is the control point.
    // Segment i needs point i+1, so the last one waits until the stroke is complete.
    private fun smooth(canvas: Canvas, c: Cursor, complete: Boolean, limit: Int, cull: RectF?) {
        val s = c.stroke
        val pts = s.points
        paint.color = s.color
        paint.xfermode = if (s.erase) eraseMode else null
        if (pts.size == 1) {
            if (complete && c.next == 0 && limit > 0) {
                paint.strokeWidth = width(s.size, pts[0].p)
                canvas.drawPoint(pts[0].x, pts[0].y, paint)
                c.next = 1
            }
            return
        }
        val end = minOf(if (complete) pts.size else pts.size - 1, limit)
        while (c.next < end) {
            val i = c.next++
            val prev = pts[maxOf(i - 1, 0)]
            val cur = pts[i]
            val next = pts[minOf(i + 1, pts.lastIndex)]
            val w = width(s.size, cur.p)
            if (cull != null && !cull.intersects(
                    minOf(prev.x, cur.x, next.x) - w, minOf(prev.y, cur.y, next.y) - w,
                    maxOf(prev.x, cur.x, next.x) + w, maxOf(prev.y, cur.y, next.y) + w,
                )
            ) continue
            path.reset()
            path.moveTo((prev.x + cur.x) / 2, (prev.y + cur.y) / 2)
            path.quadTo(cur.x, cur.y, (cur.x + next.x) / 2, (cur.y + next.y) / 2)
            paint.strokeWidth = w
            canvas.drawPath(path, paint)
        }
    }

    // The tip is placed every spacing × width along the stroke, randomly rotated.
    // ponytail: walks straight lines between input points (dense for a pen); smooth the curve if sparse input looks jagged.
    private fun stamps(canvas: Canvas, c: Cursor, tip: Bitmap, limit: Int, cull: RectF?) {
        val s = c.stroke
        val pts = s.points
        stampPaint.color = s.color
        stampPaint.alpha = (s.brush.flow * 255).toInt().coerceAtLeast(1)
        stampPaint.xfermode = if (s.erase) eraseMode else null
        if (c.next == 0 && limit > 0) {
            stamp(canvas, c, tip, pts[0].x, pts[0].y, pts[0].p, cull)
            c.next = 1
        }
        while (c.next < minOf(pts.size, limit)) {
            val a = pts[c.next - 1]
            val b = pts[c.next++]
            val len = hypot(b.x - a.x, b.y - a.y)
            var t = 0f
            while (true) {
                val need = maxOf(1f, width(s.size, a.p) * s.brush.spacing) - c.walked
                if (t + need > len) {
                    c.walked += len - t
                    break
                }
                t += need
                c.walked = 0f
                val f = t / len
                stamp(canvas, c, tip, a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f, a.p + (b.p - a.p) * f, cull)
            }
        }
    }

    private fun stamp(canvas: Canvas, c: Cursor, tip: Bitmap, x: Float, y: Float, p: Float, cull: RectF?) {
        val angle = c.rnd.nextFloat() * 360f // always drawn from rnd, culled or not, so later stamps keep their rotation
        val w = width(c.stroke.size, p)
        if (cull != null && !cull.intersects(x - w, y - w, x + w, y + w)) return
        val scale = w / tip.width
        matrix.setRotate(angle, tip.width / 2f, tip.height / 2f)
        matrix.postTranslate(x - tip.width / 2f, y - tip.height / 2f)
        matrix.postScale(scale, scale, x, y)
        canvas.drawBitmap(tip, matrix, stampPaint)
    }

    private fun width(size: Float, p: Float) =
        size * (MIN_WIDTH + (1 - MIN_WIDTH) * p.coerceIn(0f, 1f).pow(PRESSURE_GAMMA))
}
