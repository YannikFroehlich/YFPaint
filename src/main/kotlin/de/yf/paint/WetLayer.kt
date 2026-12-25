package de.yf.paint

import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import androidx.graphics.lowlatency.LowLatencyCanvasView

// Draws the stroke in progress into a front-buffered layer above the canvas. Front-buffered pixels
// reach the display on its next refresh instead of waiting 2–3 frames in the normal render queue.
// When the stroke ends, PaintView draws it into its layer; this layer moves off screen in that same frame (end()).
//
// The front buffer keeps whatever was drawn. Each frame wipes the area that changed (last frame's predicted tail,
// the new ink, the new tail; rounded out to whole screen pixels) and redraws all ink inside it from the first point,
// then the predicted tail. Like drawFinished, that happens in one layer that gets the stroke's opacity and paper
// grain, so overlapping stamps don't darken and the stroke looks as it will in the picture.
//
// Drawing runs on LowLatencyCanvasView's render thread: all state below is only touched there,
// the UI thread hands over data through view.execute { }.
class WetLayer(context: Context) {
    val view = LowLatencyCanvasView(context)

    private val renderer = StrokeRenderer()
    private var stroke: PaintView.Stroke? = null
    private var shown = 0 // points of the stroke that the last frame drew
    private val prediction = ArrayList<PaintView.Point>()
    private val predDoc = RectF()  // area of the drawn prediction and of replaced points, document coordinates; empty = nothing to wipe
    private val changed = RectF()  // area to redraw this frame, document coordinates
    private val area = Rect()      // the same, rounded out to whole screen pixels
    private val cull = RectF()     // area mapped back to document coordinates
    private val docToScreen = Matrix()
    private val screenToDoc = Matrix()
    private val docRect = RectF()
    private val layerPaint = Paint()
    private val grainPaint = Paint().apply {
        shader = Tips.grain
        blendMode = BlendMode.DST_OUT
    }
    // The renderer merges queued requests into one frame but still calls draw once per request.
    // Everything handed over before the frame is already applied, so only the first call has work to do.
    private var dirty = false
    private var stale = false // UI thread: the last stroke's ink is still in the (off screen) buffer

    init {
        view.setRenderCallback(object : LowLatencyCanvasView.Callback {
            // Initial draw and after returning from background: start over from the stroke's first point.
            override fun onRedrawRequested(canvas: Canvas, width: Int, height: Int) {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                shown = 0
                predDoc.setEmpty()
                dirty = true
                draw(canvas)
            }

            override fun onDrawFrontBufferedLayer(canvas: Canvas, width: Int, height: Int) = draw(canvas)
        })
    }

    private fun draw(canvas: Canvas) {
        val s = stroke ?: return
        if (!dirty) return
        dirty = false
        val pts = s.points
        if (pts.isEmpty()) return
        val reach = StrokeRenderer.reach(s)

        // Smooth brushes draw segment i only once point i+1 is there, so the last ink can change from point size-2 on.
        changed.set(predDoc)
        grow(changed, pts.subList(maxOf(shown - 2, 0), pts.size), reach)
        grow(changed, prediction, reach)
        shown = pts.size
        cull.set(changed)
        docToScreen.mapRect(cull)
        cull.roundOut(area)
        cull.set(area)
        screenToDoc.mapRect(cull)

        val b = s.brush
        val faded = b.opacity < 1f
        val grain = b.grain > 0f
        canvas.save()
        canvas.clipRect(area)
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        if (faded || grain) {
            layerPaint.alpha = if (faded) (b.opacity * 255).toInt() else 255
            canvas.saveLayer(RectF(area), layerPaint)
        }
        canvas.concat(docToScreen)
        canvas.clipRect(docRect)
        // ponytail: walks the whole stroke to redraw a small rect, O(n) per frame; index segments by area if long strokes lag.
        val c = StrokeRenderer.Cursor(s)
        renderer.drawMore(canvas, c, complete = false, cull = cull)

        // Prediction: continue from the last real point(s) as if the stroke ended at the predicted point.
        predDoc.setEmpty()
        if (prediction.isNotEmpty()) {
            val start = maxOf(c.next - 1, 0)
            val tail = s.emptyCopy()
            tail.points.addAll(pts.subList(start, pts.size))
            tail.points.addAll(prediction)
            val tc = StrokeRenderer.Cursor(tail, c) // with its randomness, so the tail's stamps look like the real ones
            tc.next = c.next - start
            renderer.drawMore(canvas, tc, complete = true)
            grow(predDoc, tail.points, reach)
        }
        if (grain) {
            grainPaint.shader = Tips.grainOf(b)
            grainPaint.alpha = (b.grain * 255).toInt()
            canvas.drawRect(cull, grainPaint)
        }
        if (faded || grain) canvas.restore()
        canvas.restore()
    }

    // r grown to cover ink around these points (r may start empty).
    private fun grow(r: RectF, points: List<PaintView.Point>, reach: Float) {
        for (p in points) r.union(p.x - reach, p.y - reach, p.x + reach, p.y + reach)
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
            stroke = copy
            shown = 0
            prediction.clear()
            predDoc.setEmpty()
            docToScreen.set(m)
            docToScreen.invert(screenToDoc)
            docRect.set(r)
        }
    }

    // points replace the stroke's points from index `from` on: smoothing still moves the last ones (PaintView.settled).
    fun add(from: Int, points: List<PaintView.Point>, predicted: List<PaintView.Point>) {
        val pts = points.toList()
        val pred = predicted.toList()
        view.execute {
            stroke?.let { s ->
                val old = s.points.subList(from, s.points.size)
                grow(predDoc, old, StrokeRenderer.reach(s))
                old.clear()
                s.points.addAll(pts)
                shown = minOf(shown, from)
            }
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
            stroke = null
            prediction.clear()
            predDoc.setEmpty()
        }
        view.translationX = view.width.toFloat()
        view.translationY = view.height.toFloat()
        stale = true
    }
}
