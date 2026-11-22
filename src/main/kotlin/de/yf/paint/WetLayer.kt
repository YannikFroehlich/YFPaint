package de.yf.paint

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import androidx.graphics.lowlatency.LowLatencyCanvasView

// Draws the stroke in progress into a front-buffered layer above the canvas. Front-buffered pixels
// reach the display on its next refresh instead of waiting 2–3 frames in the normal render queue.
// When the stroke ends, PaintView draws it into its layer; this layer moves off screen in that same frame (end()).
//
// On top of the real ink it draws a short predicted tail. The front buffer keeps whatever was drawn,
// so each frame first wipes last frame's prediction (a pixel-aligned rect) and redraws the real ink
// inside that rect, which gives exactly the pixels from before.
//
// Drawing runs on LowLatencyCanvasView's render thread: all state below is only touched there,
// the UI thread hands over data through view.execute { }.
class WetLayer(context: Context) {
    val view = LowLatencyCanvasView(context)

    private val renderer = StrokeRenderer()
    private var cursor: StrokeRenderer.Cursor? = null
    private val prediction = ArrayList<PaintView.Point>()
    private val predDoc = RectF()   // area of the drawn prediction, document coordinates
    private val predScreen = Rect() // same area, rounded out to whole screen pixels; empty = nothing to wipe
    private val docToScreen = Matrix()
    private val screenToDoc = Matrix()
    private val docRect = RectF()
    // The renderer merges queued requests into one frame but still calls draw once per request.
    // Everything handed over before the frame is already applied, so only the first call has work to do.
    private var dirty = false
    private var stale = false // UI thread: the last stroke's ink is still in the (off screen) buffer

    init {
        view.setRenderCallback(object : LowLatencyCanvasView.Callback {
            // Initial draw and after returning from background: start over from the stroke's first point.
            override fun onRedrawRequested(canvas: Canvas, width: Int, height: Int) {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                cursor = cursor?.let { StrokeRenderer.Cursor(it.stroke) }
                predScreen.setEmpty()
                dirty = true
                draw(canvas)
            }

            override fun onDrawFrontBufferedLayer(canvas: Canvas, width: Int, height: Int) = draw(canvas)
        })
    }

    private fun draw(canvas: Canvas) {
        val c = cursor ?: return
        if (!dirty) return
        dirty = false
        val s = c.stroke

        if (!predScreen.isEmpty) {
            canvas.save()
            canvas.clipRect(predScreen)
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            canvas.concat(docToScreen)
            canvas.clipRect(docRect)
            // ponytail: walks the whole stroke to redraw a small rect, O(n) per frame; index segments by area if long strokes lag.
            renderer.drawMore(canvas, StrokeRenderer.Cursor(s), complete = false, limit = c.next, cull = predDoc)
            canvas.restore()
            predScreen.setEmpty()
        }

        canvas.save()
        canvas.concat(docToScreen)
        canvas.clipRect(docRect)
        renderer.drawMore(canvas, c, complete = false)

        // Prediction: continue from the last real point(s) as if the stroke ended at the predicted point.
        if (prediction.isNotEmpty()) {
            val start = maxOf(c.next - 1, 0)
            val tail = s.emptyCopy()
            tail.points.addAll(s.points.subList(start, s.points.size))
            tail.points.addAll(prediction)
            val tc = StrokeRenderer.Cursor(tail)
            tc.next = c.next - start
            tc.walked = c.walked
            renderer.drawMore(canvas, tc, complete = true)

            predDoc.set(tail.points[0].x, tail.points[0].y, tail.points[0].x, tail.points[0].y)
            for (p in tail.points) predDoc.union(p.x, p.y)
            predDoc.inset(-s.size - 1, -s.size - 1) // width is at most size; 1 extra for anti-aliasing
            val r = RectF(predDoc)
            docToScreen.mapRect(r)
            r.roundOut(predScreen)
            // Cull the restore with exactly the area that gets wiped, rounding included.
            predDoc.set(predScreen)
            screenToDoc.mapRect(predDoc)
        }
        canvas.restore()
    }

    // UI thread. The render thread gets its own copy of the stroke, the points are immutable and shared.
    fun begin(s: PaintView.Stroke, toScreen: Matrix, rect: RectF) {
        val copy = s.emptyCopy()
        val m = Matrix(toScreen)
        val r = RectF(rect)
        // Wipe the last stroke while the overlay is still off screen (see end()), then bring it back.
        if (stale) {
            stale = false
            view.clear()
        }
        view.translationX = 0f
        view.translationY = 0f
        view.execute {
            cursor = StrokeRenderer.Cursor(copy)
            prediction.clear()
            predScreen.setEmpty()
            docToScreen.set(m)
            docToScreen.invert(screenToDoc)
            docRect.set(r)
        }
    }

    fun add(points: List<PaintView.Point>, predicted: List<PaintView.Point>) {
        val pts = points.toList()
        val pred = predicted.toList()
        view.execute {
            cursor?.stroke?.points?.addAll(pts)
            prediction.clear()
            prediction.addAll(pred)
            dirty = true
        }
        view.renderFrontBufferedLayer()
    }

    // UI thread. Clearing the front buffer shows on the display at once, but the finished stroke in
    // PaintView's layer only after the normal render queue (several frames with a big texture upload),
    // so clearing here made the whole stroke blink out. Instead the overlay is moved off screen: a View
    // property, so it changes in the same frame that shows the stroke in the layer, however late that is.
    // The SurfaceView inside follows its parent's position in sync. The ink is wiped at the next begin().
    fun end() {
        view.execute {
            cursor = null
            prediction.clear()
            predScreen.setEmpty()
        }
        view.translationX = view.width.toFloat()
        view.translationY = view.height.toFloat()
        stale = true
    }
}
