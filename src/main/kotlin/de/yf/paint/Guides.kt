package de.yf.paint

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

// Rays drawn from each vanishing point.
private const val RAYS = 36
private val COS30 = sqrt(3f) / 2

enum class GuideType(val label: String, val points: Int) {
    ONE("1-Punkt-Perspektive", 1), TWO("2-Punkt-Perspektive", 2), THREE("3-Punkt-Perspektive", 3), ISO("Isometrisch", 1),
}

// Perspective or isometric guide. pts: the vanishing points as x, y pairs in document coordinates (ISO: grid origin).
// Not in the history: it only changes how the guide looks and where new strokes snap to.
class Guide(val type: GuideType, val pts: FloatArray) {
    fun copy() = Guide(type, pts.copyOf())

    // Lines a snapped stroke starting at (x, y) can follow, as unit vectors (each one stands for both directions).
    fun directions(x: Float, y: Float): List<PointF> {
        val out = ArrayList<PointF>()
        fun dir(dx: Float, dy: Float) {
            val l = hypot(dx, dy)
            if (l > 1e-3f) out.add(PointF(dx / l, dy / l))
        }
        if (type == GuideType.ISO) {
            dir(COS30, 0.5f)
            dir(-COS30, 0.5f)
            dir(0f, 1f)
        } else {
            for (k in 0 until type.points) dir(pts[2 * k] - x, pts[2 * k + 1] - y)
            if (type != GuideType.THREE) dir(0f, 1f)
            if (type == GuideType.ONE) dir(1f, 0f)
        }
        return out
    }

    // The guide line a stroke from (x0, y0) follows when it first moved by (dx, dy): the one closest in angle.
    fun direction(x0: Float, y0: Float, dx: Float, dy: Float) = directions(x0, y0).maxByOrNull { abs(it.x * dx + it.y * dy) }

    // A rectangle on the guide from corner (x0, y0) to the opposite corner (x1, y1): its sides follow two of the
    // guide's line families (in perspective: run towards their vanishing points), as four corners. The two families
    // are the ones that split the diagonal most evenly. null = no pair fits (drag along a guide line).
    fun quad(x0: Float, y0: Float, x1: Float, y1: Float): FloatArray? {
        val da = directions(x0, y0)
        val dc = directions(x1, y1)
        if (da.size != dc.size) return null // a corner sits on a vanishing point
        // Where the line through (px, py) along u meets the line through (qx, qy) along v, as the distance along u.
        fun meet(px: Float, py: Float, u: PointF, qx: Float, qy: Float, v: PointF): Float? {
            val cross = u.x * v.y - u.y * v.x
            if (abs(cross) < 1e-3f) return null
            return ((qx - px) * v.y - (qy - py) * v.x) / cross
        }
        var best: FloatArray? = null
        var bestScore = 0.05f
        for (i in da.indices) for (j in da.indices) {
            if (i >= j) continue
            val s = meet(x0, y0, da[i], x1, y1, dc[j]) ?: continue
            val t = meet(x0, y0, da[j], x1, y1, dc[i]) ?: continue
            val score = minOf(abs(s), abs(t)) / maxOf(abs(s), abs(t), 1e-3f)
            if (score <= bestScore) continue
            bestScore = score
            best = floatArrayOf(x0, y0, x0 + da[i].x * s, y0 + da[i].y * s, x1, y1, x0 + da[j].x * t, y0 + da[j].y * t)
        }
        return best
    }

    fun draw(canvas: Canvas, paint: Paint, w: Int, h: Int) {
        val len = 3 * hypot(w.toFloat(), h.toFloat())
        if (type == GuideType.ISO) {
            // Three families of parallel lines whose normals are 120° apart: they meet in a triangle grid.
            val step = maxOf(w, h) / 20f
            val cx = w / 2f
            val cy = h / 2f
            for (d in directions(0f, 0f)) {
                val nx = -d.y
                val ny = d.x
                val o = nx * pts[0] + ny * pts[1]
                val cs = floatArrayOf(0f, nx * w, ny * h, nx * w + ny * h)
                for (k in floor((cs.min() - o) / step).toInt()..ceil((cs.max() - o) / step).toInt()) {
                    val t = o + k * step - (nx * cx + ny * cy)
                    val px = cx + nx * t
                    val py = cy + ny * t
                    canvas.drawLine(px - d.x * len, py - d.y * len, px + d.x * len, py + d.y * len, paint)
                }
            }
            return
        }
        for (k in 0 until type.points) {
            val x = pts[2 * k]
            val y = pts[2 * k + 1]
            for (r in 0 until RAYS) {
                val a = 2 * PI * r / RAYS
                canvas.drawLine(x, y, x + (cos(a) * len).toFloat(), y + (sin(a) * len).toFloat(), paint)
            }
        }
        // Horizon: through the vanishing point, or through the first two.
        val dx = if (type == GuideType.ONE) 1f else pts[2] - pts[0]
        val dy = if (type == GuideType.ONE) 0f else pts[3] - pts[1]
        val l = hypot(dx, dy).takeIf { it > 1e-3f } ?: return
        canvas.drawLine(pts[0] - dx / l * len, pts[1] - dy / l * len, pts[0] + dx / l * len, pts[1] + dy / l * len, paint)
    }

        companion object {
        fun default(type: GuideType, w: Int, h: Int): Guide {
            val y = h * 0.45f
            return Guide(type, when (type) {
                GuideType.ONE -> floatArrayOf(w / 2f, y)
                GuideType.TWO -> floatArrayOf(w * 0.1f, y, w * 0.9f, y)
                GuideType.THREE -> floatArrayOf(w * 0.1f, y, w * 0.9f, y, w / 2f, h * 0.95f)
                GuideType.ISO -> floatArrayOf(w / 2f, h / 2f)
            })
        }
    }
}

enum class GridType(val label: String) {
    SQUARE("Quadratraster"),
    THIRDS("Drittelregel"),
    GOLDEN("Goldener Schnitt"),
    DIAGONAL("Diagonalen"),
}

// Drawing / composition grid overlay on the canvas. Pure line-segment geometry so it renders in one batched
// Canvas.drawLines() call (< 0.1 ms) and is unit-testable on the JVM.
data class DrawingGrid(
    val type: GridType = GridType.SQUARE,
    val spacing: Float = 80f,     // 16..512 px (SQUARE only)
    val opacity: Float = 0.35f,   // 0.05..1f
    val color: Int = 0xFF3D7BFF.toInt(),
    val snap: Boolean = false,    // horizontal/vertical snapping (SQUARE only)
) {
    val canSnap: Boolean get() = type == GridType.SQUARE && snap

    fun scale(k: Float): DrawingGrid = copy(spacing = (spacing * k).coerceIn(MIN_SPACING, MAX_SPACING))

    // Computes batched line segments [x0, y0, x1, y1, ...] in document coordinates.
    // Doubles visual spacing when zoomed far out so dense square grids stay crisp and fast.
    fun lineSegments(w: Int, h: Int, zoom: Float = 1f): FloatArray {
        val fw = w.toFloat()
        val fh = h.toFloat()
        return when (type) {
            GridType.SQUARE -> {
                var step = spacing.coerceIn(MIN_SPACING, MAX_SPACING)
                val z = zoom.coerceAtLeast(0.05f)
                while (step * z < 10f && step < maxOf(fw, fh)) step *= 2f
                val nx = (fw / step).toInt()
                val ny = (fh / step).toInt()
                val out = FloatArray((nx + ny) * 4)
                var k = 0
                for (i in 1..nx) {
                    val x = i * step
                    if (x < fw) {
                        out[k++] = x; out[k++] = 0f; out[k++] = x; out[k++] = fh
                    }
                }
                for (j in 1..ny) {
                    val y = j * step
                    if (y < fh) {
                        out[k++] = 0f; out[k++] = y; out[k++] = fw; out[k++] = y
                    }
                }
                if (k == out.size) out else out.copyOf(k)
            }
            GridType.THIRDS -> floatArrayOf(
                fw / 3f, 0f, fw / 3f, fh,
                fw * 2f / 3f, 0f, fw * 2f / 3f, fh,
                0f, fh / 3f, fw, fh / 3f,
                0f, fh * 2f / 3f, fw, fh * 2f / 3f,
            )
            GridType.GOLDEN -> {
                val a = 0.381966f
                val b = 1f - a
                floatArrayOf(
                    fw * a, 0f, fw * a, fh,
                    fw * b, 0f, fw * b, fh,
                    0f, fh * a, fw, fh * a,
                    0f, fh * b, fw, fh * b,
                )
            }
            GridType.DIAGONAL -> floatArrayOf(
                0f, 0f, fw, fh,
                fw, 0f, 0f, fh,
                fw / 2f, 0f, fw / 2f, fh,
                0f, fh / 2f, fw, fh / 2f,
            )
        }
    }

    fun draw(canvas: Canvas, paint: Paint, w: Int, h: Int, zoom: Float) {
        val prevColor = paint.color
        val prevWidth = paint.strokeWidth
        val a = (opacity.coerceIn(0.05f, 1f) * 255f).toInt()
        paint.color = (a shl 24) or (color and 0x00FFFFFF)
        paint.strokeWidth = 1f / zoom
        val segs = lineSegments(w, h, zoom)
        if (segs.isNotEmpty()) canvas.drawLines(segs, paint)
        paint.color = prevColor
        paint.strokeWidth = prevWidth
    }

    companion object {
        const val MIN_SPACING = 16f
        const val MAX_SPACING = 512f
    }
}

// Color wheel: hue around the circle, saturation from the center out, brightness (hsv[2]) from a separate slider.
class ColorWheel(context: Context) : View(context) {
    val hsv = floatArrayOf(0f, 0f, 1f)
    var onPick: () -> Unit = {}
    private val wheel = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * resources.displayMetrics.density
    }
    private var cx = 0f
    private var cy = 0f
    private var r = 1f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val s = minOf(MeasureSpec.getSize(widthMeasureSpec), (260 * resources.displayMetrics.density).toInt())
        setMeasuredDimension(s, s)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        cx = w / 2f
        cy = h / 2f
        r = maxOf(1f, minOf(cx, cy) - 8 * resources.displayMetrics.density)
        val hues = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
        // White in the middle fading out over the hues: exactly HSV saturation at full brightness.
        wheel.shader = ComposeShader(
            SweepGradient(cx, cy, hues, null),
            RadialGradient(cx, cy, r, Color.WHITE, 0x00FFFFFF, Shader.TileMode.CLAMP),
            PorterDuff.Mode.SRC_OVER,
        )
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawCircle(cx, cy, r, wheel)
        dark.color = Color.argb(((1 - hsv[2]) * 255).toInt(), 0, 0, 0)
        canvas.drawCircle(cx, cy, r, dark)
        val a = Math.toRadians(hsv[0].toDouble())
        val x = cx + (cos(a) * hsv[1] * r).toFloat()
        val y = cy + (sin(a) * hsv[1] * r).toFloat()
        val k = resources.displayMetrics.density
        ring.color = Color.WHITE
        canvas.drawCircle(x, y, 9 * k, ring)
        ring.color = Color.BLACK
        canvas.drawCircle(x, y, 6 * k, ring)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // The dialog scrolls; keep the drag on the wheel.
        parent?.requestDisallowInterceptTouchEvent(true)
        // From black the wheel shows nothing; picking a hue then means a visible color.
        if (e.actionMasked == MotionEvent.ACTION_DOWN && hsv[2] < 0.05f) hsv[2] = 1f
        val dx = e.x - cx
        val dy = e.y - cy
        hsv[0] = ((Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() + 360f) % 360f)
        hsv[1] = (hypot(dx, dy) / r).coerceIn(0f, 1f)
        invalidate()
        onPick()
        return true
    }
}
