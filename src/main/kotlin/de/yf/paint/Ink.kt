package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import java.util.concurrent.Executor
import java.util.concurrent.Executors

// The start of a stroke in progress that won't change anymore, already drawn, so a frame only has to draw the end.
// Only for strokes PaintView shows itself (off the wet path). It is plain paint with all symmetric copies; opacity,
// grain, lock and selection come on top in every frame, as for a whole stroke. The finished stroke is drawn into its
// layer from scratch, so nothing here reaches the picture.
// An eraser without a selection cuts into opaque tiles instead, and the layer keeps what they keep: its faint stamps add
// up differently as paint, in 8 bit, and the picture would change visibly when the pen lifts.
// Drawn on a thread of its own in tiles: only the touched ones exist, and only the changed ones go to the GPU again.
// Until a piece is done, frames draw a longer end themselves.
// main: runs on the UI thread. worker: only replaced in tests.
class Ink(
    s: PaintView.Stroke, private val docW: Int, private val docH: Int,
    private val main: Executor, private val worker: Executor = thread,
) {
    private class Tile(val rect: RectF, val bitmap: Bitmap) {
        val canvas = Canvas(bitmap).apply { translate(-rect.left, -rect.top) }
        var gpu: Bitmap? = null
        var changed = false
    }

    // What a frame draws: the tiles, and how far the stroke is in them.
    private class Done(val cursor: StrokeRenderer.Cursor, val tiles: List<Pair<RectF, Bitmap>>)

    // UI thread only.
    private var done: Done? = null
    private var busy = false
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    // So many of the stroke's points went in here and must not change anymore.
    var size = 0
        private set

    // Where the rest of the stroke starts; null = nothing drawn yet.
    val cursor get() = done?.cursor

    private val erase = s.erase && s.mask == null

    // Worker only, from here on.
    private val stroke = if (erase) s.emptyCopy() else s.plainCopy().apply { points.clear() }
    private val drawn = StrokeRenderer.Cursor(stroke)
    private val renderer = StrokeRenderer()
    private val reach = StrokeRenderer.reach(s)
    private val matrices = s.sym?.matrices ?: listOf(Matrix())
    private val tiles = HashMap<Int, Tile>()

    init {
        if (erase) paint.blendMode = BlendMode.DST_IN
    }

    // The first `settled` of pts won't change anymore: draw them here too, if there are enough new ones.
    fun grow(pts: List<PaintView.Point>, settled: Int) {
        if (busy || settled - size < CHUNK) return
        busy = true
        val more = pts.subList(size, settled).toList()
        size = settled
        worker.execute {
            val d = try {
                add(more)
            } catch (e: OutOfMemoryError) {
                return@execute // stays busy: the frames draw the rest of the stroke
            }
            main.execute {
                done = d
                busy = false
            }
        }
    }

    private fun add(more: List<PaintView.Point>): Done {
        stroke.points.addAll(more)
        if (matrices.size > 1 && stroke.brush.colorful && !stroke.erase) {
            for (k in drawn.next + 1..stroke.points.size) addTo(k)
        } else {
            addTo(stroke.points.size)
        }
        for (t in tiles.values) if (t.changed) {
            // The old copy is dropped, not recycled: a frame still being drawn may use it.
            t.gpu = t.bitmap.copy(Bitmap.Config.HARDWARE, false) ?: t.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            t.changed = false
        }
        return Done(StrokeRenderer.Cursor(stroke, drawn), tiles.values.mapNotNull { t -> t.gpu?.let { t.rect to it } })
    }

    // Draws the stroke's first `limit` points, as far as they aren't yet, in all copies.
    private fun addTo(limit: Int) {
        // A curve reaches back to the middle between the two points before it.
        val from = maxOf(0, drawn.next - 2)
        val area = RectF()
        for ((i, p) in stroke.points.subList(from, limit).withIndex()) {
            if (i == 0) area.set(p.x, p.y, p.x, p.y) else area.union(p.x, p.y)
        }
        area.inset(-reach, -reach)
        val r = RectF()
        val cull = RectF()
        val inverse = Matrix()
        for (m in matrices) {
            m.mapRect(r, area)
            m.invert(inverse)
            if (!r.intersect(0f, 0f, docW.toFloat(), docH.toFloat())) continue
            for (ty in (r.top / TILE).toInt()..((r.bottom - 0.01f) / TILE).toInt()) {
                for (tx in (r.left / TILE).toInt()..((r.right - 0.01f) / TILE).toInt()) {
                    val t = tiles.getOrPut(ty * COLUMNS + tx) { tile(tx * TILE, ty * TILE) }
                    inverse.mapRect(cull, t.rect)
                    cull.inset(-1f, -1f)
                    t.canvas.save()
                    t.canvas.concat(m)
                    renderer.drawMore(t.canvas, StrokeRenderer.Cursor(stroke, drawn), complete = false, limit = limit, cull = cull)
                    t.canvas.restore()
                    t.changed = true
                }
            }
        }
        // Moves the cursor on without drawing: nothing lies in this rect.
        renderer.drawMore(Canvas(), drawn, complete = false, limit = limit, cull = NOWHERE)
    }

    fun draw(canvas: Canvas) {
        done?.tiles?.forEach { (r, b) ->
            // A software canvas (tests) can't draw hardware bitmaps.
            canvas.drawBitmap(if (canvas.isHardwareAccelerated) b else b.copy(Bitmap.Config.ARGB_8888, false), r.left, r.top, paint)
        }
    }

    private fun tile(x: Int, y: Int): Tile {
        val w = minOf(TILE, docW - x)
        val h = minOf(TILE, docH - y)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (erase) b.eraseColor(Color.BLACK)
        return Tile(RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat()), b)
    }

    private companion object {
        const val TILE = 512
        const val COLUMNS = 1 shl 12 // more than any picture has
        // Fewest points to draw at once. Smaller = less for the frames to draw, but tiles go to the GPU more often.
        const val CHUNK = 16
        val NOWHERE = RectF(-2e9f, -2e9f, -1.9e9f, -1.9e9f)
        val thread: Executor = Executors.newSingleThreadExecutor { Thread(it, "ink").apply { isDaemon = true } }
    }
}
