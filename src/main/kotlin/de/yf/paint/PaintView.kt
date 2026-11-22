package de.yf.paint

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.input.motionprediction.MotionEventPredictor
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

// Calibration knob: 1 = raw pressure, lower = less width jitter.
private const val PRESSURE_SMOOTHING = 0.4f
private const val MIN_ZOOM = 0.1f
private const val MAX_ZOOM = 16f

class PaintView(context: Context) : View(context) {
    enum class Mode { DRAW, LASSO, TRANSFORM }

    class Point(val x: Float, val y: Float, val p: Float)

    // ponytail: one full-size bitmap per layer (~18 MB at screen size), no layer limit, no tiling.
    // base: pixels loaded from a project file; undo replays the layer's ops on top of it.
    class Layer(val name: String, val bitmap: Bitmap, val base: Bitmap? = null) {
        val canvas by lazy { Canvas(bitmap) }
        var visible = true
        var opacity = 1f
        var blend = BlendMode.SRC_OVER
    }

    class Project(val w: Int, val h: Int, val layers: List<Layer>, val active: Int, val layerCount: Int)

    // History entries. Undo replays all ops of a layer, so every op must render the same way every time.
    sealed class Op(val layer: Layer)
    // seed: stamp rotation, identical on every replay
    class Stroke(
        layer: Layer, val color: Int, val size: Float, val brush: Brush, val erase: Boolean,
        val seed: Int = Random.nextInt(),
    ) : Op(layer) {
        val points = ArrayList<Point>()
    }
    class Clear(layer: Layer) : Op(layer)
    class Transform(layer: Layer, val path: Path, val matrix: Matrix) : Op(layer)

    // Lasso content lifted off its layer, floating until committed.
    private class Selection(val layer: Layer, val path: Path, val lifted: Bitmap) {
        val matrix = Matrix()
    }

    // Front-buffered layer for the stroke in progress; null = draw it here (slower, but always exact).
    var wet: WetLayer? = null
    private var wetActive = false
    private var wetSent = 0
    // Android 14+: system predictor; before (this tablet, Android 13): Kalman filter from the library.
    private val predictor = MotionEventPredictor.newInstance(this)

    var color = Color.BLACK
    var size = 12f
    var eraser = false
    var brush = Brush.PEN
    // Called when the view changes state on its own (lasso closed, selection committed, project loaded).
    var onChange: () -> Unit = {}
    // Called after every change to the picture, so it can be autosaved.
    var onEdit: () -> Unit = {}
    var mode = Mode.DRAW
        private set(v) {
            field = v
            onChange()
        }
    val layers = ArrayList<Layer>() // bottom to top
    var active = 0
        set(v) {
            commitSelection()
            field = v
        }

    // Document size is fixed at first layout; rotation and DeX resizing only change the view transform.
    private var docW = 0
    private var docH = 0
    private val docRect = RectF()
    private var layerCount = 0
    private val history = ArrayList<Op>()
    private val redoStack = ArrayList<Op>()
    private var current: Stroke? = null
    private var lasso: ArrayList<Point>? = null
    private var selection: Selection? = null
    private var pointerId = -1
    private var stylusSeen = false
    private var smoothP = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var hovering = false
    private var hoverX = 0f
    private var hoverY = 0f

    private val docToScreen = Matrix()
    private val screenToDoc = Matrix()
    private val pt = FloatArray(2)
    private var navIds: List<Int>? = null
    private var lastFx = 0f
    private var lastFy = 0f
    private var lastSpan = 0f
    private var lastAngle = 0f

    private val path = Path()
    private val strokeRenderer = StrokeRenderer()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        if (layers.isEmpty()) {
            docW = w
            docH = h
            docRect.set(0f, 0f, w.toFloat(), h.toFloat())
            addLayer()
        }
        fit()
    }

    fun fit() {
        if (width == 0 || docW == 0) return // not laid out yet; onSizeChanged fits later
        val s = minOf(width.toFloat() / docW, height.toFloat() / docH)
        docToScreen.setScale(s, s)
        docToScreen.postTranslate((width - docW * s) / 2, (height - docH * s) / 2)
        matrixChanged()
    }

    // Finished strokes live in the layer bitmaps; only the active stroke is drawn live,
    // so a layer bitmap is re-uploaded to the GPU once per stroke, not every frame.
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.LTGRAY)
        canvas.save()
        canvas.concat(docToScreen)
        canvas.clipRect(docRect)
        composite(canvas, live = true)
        val zoom = docToScreen.mapRadius(1f)
        selection?.let {
            path.set(it.path)
            path.transform(it.matrix)
            outline(canvas, path, zoom)
        }
        lasso?.let { pts ->
            path.reset()
            path.moveTo(pts[0].x, pts[0].y)
            for (p in pts) path.lineTo(p.x, p.y)
            outline(canvas, path, zoom)
        }
        if (hovering && mode == Mode.DRAW) {
            linePaint.color = if (eraser) Color.GRAY else color
            linePaint.strokeWidth = 2f / zoom
            canvas.drawCircle(hoverX, hoverY, size / 2, linePaint)
        }
        canvas.restore()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // record() throws on an event stream it considers inconsistent; a missed prediction is harmless.
        runCatching { predictor.record(e) }
        // A pinch cancels a one-finger action that its first finger just started.
        if (twoFingers(e) && !stylusSeen) release()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val tool = e.getToolType(i)
                if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER) stylusSeen = true
                // Palm rejection: once a pen was used, fingers only navigate. Without a pen (emulator, phone) one finger acts.
                if (pointerId != -1 || (tool == MotionEvent.TOOL_TYPE_FINGER && (stylusSeen || navIds != null))) return true
                requestUnbufferedDispatch(e)
                pointerId = e.getPointerId(i)
                toDoc(e.getX(i), e.getY(i))
                when (mode) {
                    Mode.DRAW -> {
                        val sideButton = e.buttonState and (MotionEvent.BUTTON_STYLUS_PRIMARY or MotionEvent.BUTTON_SECONDARY) != 0
                        val erase = eraser || sideButton || tool == MotionEvent.TOOL_TYPE_ERASER
                        val s = Stroke(layers[active].also { it.visible = true }, color, size, brush, erase)
                        current = s
                        smoothP = e.getPressure(i)
                        add(e.getX(i), e.getY(i), e.getPressure(i))
                        wet?.takeIf { wetExact(s) }?.let {
                            it.begin(s, docToScreen, docRect)
                            wetActive = true
                            wetSent = 0
                            sendWet()
                        }
                    }
                    Mode.LASSO -> lasso = arrayListOf(Point(pt[0], pt[1], 0f))
                    Mode.TRANSFORM -> {
                        lastX = pt[0]
                        lastY = pt[1]
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(pointerId)
                if (i < 0) return true
                when (mode) {
                    // The pen samples faster than the display refreshes: use the batched points too.
                    Mode.DRAW -> {
                        for (h in 0 until e.historySize) add(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h))
                        add(e.getX(i), e.getY(i), e.getPressure(i))
                        // The wet layer shows the stroke; redrawing this whole view per move is exactly the latency we skip.
                        if (wetActive) {
                            sendWet()
                            return true
                        }
                    }
                    Mode.LASSO -> {
                        toDoc(e.getX(i), e.getY(i))
                        lasso?.add(Point(pt[0], pt[1], 0f))
                    }
                    Mode.TRANSFORM -> {
                        toDoc(e.getX(i), e.getY(i))
                        selection?.matrix?.postTranslate(pt[0] - lastX, pt[1] - lastY)
                        lastX = pt[0]
                        lastY = pt[1]
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (e.getPointerId(e.actionIndex) != pointerId) return true
                // FLAG_CANCELED: the system decided this pointer was a palm after all.
                if (e.flags and MotionEvent.FLAG_CANCELED != 0) current = null
                current?.let { push(it) }
                lasso?.let { closeLasso(it) }
                release()
            }
            MotionEvent.ACTION_CANCEL -> release()
        }
        invalidate()
        return true
    }

    // Two fingers: pan/zoom the view, or move/scale/rotate a floating selection.
    // Blocked while a pen action runs, so a resting palm cannot move anything.
    private fun twoFingers(e: MotionEvent): Boolean {
        val f = (0 until e.pointerCount).filter { e.getToolType(it) == MotionEvent.TOOL_TYPE_FINGER }
        if (f.size < 2 || e.actionMasked == MotionEvent.ACTION_CANCEL || (stylusSeen && pointerId != -1)) {
            navIds = null
            return false
        }
        val (a, b) = f
        val ids = listOf(e.getPointerId(a), e.getPointerId(b))
        val fx = (e.getX(a) + e.getX(b)) / 2
        val fy = (e.getY(a) + e.getY(b)) / 2
        val dx = e.getX(b) - e.getX(a)
        val dy = e.getY(b) - e.getY(a)
        val span = hypot(dx, dy)
        val angle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        if (ids == navIds && lastSpan > 0) {
            val t = Matrix()
            t.setTranslate(fx - lastFx, fy - lastFy)
            val sel = selection
            if (sel != null) {
                var rot = angle - lastAngle
                if (rot > 180) rot -= 360 else if (rot < -180) rot += 360
                t.postScale(span / lastSpan, span / lastSpan, fx, fy)
                t.postRotate(rot, fx, fy)
                // The gesture is in screen space, the selection matrix in document space.
                sel.matrix.postConcat(docToScreen)
                sel.matrix.postConcat(t)
                sel.matrix.postConcat(screenToDoc)
            } else {
                val zoom = docToScreen.mapRadius(1f)
                val s = (zoom * span / lastSpan).coerceIn(MIN_ZOOM, MAX_ZOOM) / zoom
                t.postScale(s, s, fx, fy)
                docToScreen.postConcat(t)
                matrixChanged()
            }
        }
        navIds = ids
        lastFx = fx
        lastFy = fy
        lastSpan = span
        lastAngle = angle
        return true
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        hovering = e.actionMasked != MotionEvent.ACTION_HOVER_EXIT
        toDoc(e.x, e.y)
        hoverX = pt[0]
        hoverY = pt[1]
        invalidate()
        return true
    }

    // DRAW -> LASSO -> (lasso drawn) TRANSFORM -> commit -> DRAW
    fun toggleSelect() {
        when (mode) {
            Mode.DRAW -> mode = Mode.LASSO
            Mode.LASSO -> mode = Mode.DRAW
            Mode.TRANSFORM -> commitSelection()
        }
        release()
        invalidate()
    }

    fun commitSelection() {
        val s = selection ?: return
        selection = null
        mode = Mode.DRAW
        if (!s.matrix.isIdentity) push(Transform(s.layer, s.path, s.matrix))
        s.lifted.recycle()
        invalidate()
    }

    fun addLayer() {
        val i = if (layers.isEmpty()) 0 else active + 1
        layers.add(i, Layer("Ebene ${++layerCount}", Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)))
        active = i
        invalidate()
    }

    // Deleting drops the layer's ops from undo/redo too; the caller asks for confirmation.
    fun deleteLayer() {
        commitSelection()
        if (layers.size < 2) return
        val l = layers.removeAt(active)
        history.removeAll { it.layer === l }
        redoStack.removeAll { it.layer === l }
        active = minOf(active, layers.lastIndex)
        invalidate()
        onEdit()
    }

    fun toggleVisible() {
        commitSelection()
        layers[active].visible = !layers[active].visible
        invalidate()
        onEdit()
    }

    // Undo while a selection floats puts it back where it was.
    fun undo() {
        val s = selection
        if (s != null) {
            selection = null
            mode = Mode.DRAW
            s.lifted.recycle()
            invalidate()
            return
        }
        if (history.isEmpty()) return
        val op = history.removeAt(history.lastIndex)
        redoStack.add(op)
        rebuild(op.layer)
        onEdit()
    }

    fun redo() {
        commitSelection()
        if (redoStack.isEmpty()) return
        val op = redoStack.removeAt(redoStack.lastIndex)
        history.add(op)
        render(op.layer.canvas, op)
        invalidate()
        onEdit()
    }

    // Clearing is a history entry, so undo brings the layer back.
    fun clear() {
        commitSelection()
        push(Clear(layers[active]))
    }

    fun export(): Bitmap {
        commitSelection()
        return Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888).also { composite(Canvas(it), live = false) }
    }

    // Copies of all layers, safe to write on a background thread while drawing goes on.
    fun snapshot(): Project {
        commitSelection()
        val copies = layers.map { l ->
            Layer(l.name, l.bitmap.copy(Bitmap.Config.ARGB_8888, false)).also {
                it.visible = l.visible
                it.opacity = l.opacity
                it.blend = l.blend
            }
        }
        return Project(docW, docH, copies, active, layerCount)
    }

    // Starts over with one empty layer at the current view size.
    fun newPicture() =
        load(Project(width, height, listOf(Layer("Ebene 1", Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888))), 0, 1))

    // Replaces the picture. Undo history starts empty; loaded pixels are each layer's base.
    fun load(p: Project) {
        selection?.lifted?.recycle()
        selection = null
        release()
        history.clear()
        redoStack.clear()
        layers.clear()
        layers.addAll(p.layers)
        docW = p.w
        docH = p.h
        docRect.set(0f, 0f, p.w.toFloat(), p.h.toFloat())
        layerCount = p.layerCount
        active = p.active
        mode = Mode.DRAW // also notifies onChange
        fit()
    }

    // White paper, then every visible layer with its opacity and blend mode.
    // live = also the stroke in progress and the floating selection.
    private fun composite(canvas: Canvas, live: Boolean) {
        canvas.drawColor(Color.WHITE)
        for (l in layers) {
            if (!l.visible) continue
            val stroke = current?.takeIf { live && !wetActive && it.layer === l }
            val sel = selection?.takeIf { live && it.layer === l }
            layerPaint.alpha = (l.opacity * 255).toInt()
            layerPaint.blendMode = l.blend
            if (stroke == null && sel == null) {
                canvas.drawBitmap(l.bitmap, 0f, 0f, layerPaint)
                continue
            }
            // Offscreen layer: the eraser cuts only into this layer, and opacity/blend apply to the result.
            canvas.saveLayer(docRect, layerPaint)
            if (sel != null) {
                canvas.save()
                canvas.clipOutPath(sel.path)
                canvas.drawBitmap(l.bitmap, 0f, 0f, bitmapPaint)
                canvas.restore()
                canvas.drawBitmap(sel.lifted, sel.matrix, bitmapPaint)
            } else {
                canvas.drawBitmap(l.bitmap, 0f, 0f, bitmapPaint)
            }
            stroke?.let { render(canvas, it) }
            canvas.restore()
        }
    }

    // White under black, visible on any background at any zoom.
    private fun outline(canvas: Canvas, p: Path, zoom: Float) {
        linePaint.color = Color.WHITE
        linePaint.strokeWidth = 4f / zoom
        canvas.drawPath(p, linePaint)
        linePaint.color = Color.BLACK
        linePaint.strokeWidth = 2f / zoom
        canvas.drawPath(p, linePaint)
    }

    private fun closeLasso(pts: List<Point>) {
        if (pts.size < 3) return
        val p = Path().apply {
            moveTo(pts[0].x, pts[0].y)
            for (q in pts) lineTo(q.x, q.y)
            close()
        }
        val l = layers[active]
        selection = Selection(l, p, lift(l, p))
        mode = Mode.TRANSFORM
    }

    // Copy of the layer content inside the path.
    private fun lift(l: Layer, p: Path): Bitmap =
        Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                clipPath(p)
                drawBitmap(l.bitmap, 0f, 0f, null)
            }
        }

    // Also ends the wet stroke: a finished stroke was pushed into its layer before, so both show up in the same frame.
    private fun release() {
        current = null
        lasso = null
        pointerId = -1
        if (wetActive) {
            wetActive = false
            wet?.end()
        }
    }

    private fun sendWet() {
        val pts = current?.points ?: return
        wet?.add(pts.subList(wetSent, pts.size), predicted())
        wetSent = pts.size
    }

    // Predicted pen positions in document coordinates, at the current (smoothed) pressure.
    private fun predicted(): List<Point> {
        val ev = runCatching { predictor.predict() }.getOrNull() ?: return emptyList()
        val out = ArrayList<Point>()
        val i = ev.findPointerIndex(pointerId)
        if (i >= 0) {
            for (h in 0 until ev.historySize) {
                toDoc(ev.getHistoricalX(i, h), ev.getHistoricalY(i, h))
                out.add(Point(pt[0], pt[1], smoothP))
            }
            toDoc(ev.getX(i), ev.getY(i))
            out.add(Point(pt[0], pt[1], smoothP))
        }
        ev.recycle()
        return out
    }

    // The wet layer floats above everything, so it is only exact when nothing changes how the stroke looks
    // in the finished picture: no eraser, no stroke or layer transparency, no blend mode, no visible layer above.
    private fun wetExact(s: Stroke): Boolean {
        val above = layers.subList(layers.indexOf(s.layer) + 1, layers.size)
        return !s.erase && s.brush.opacity == 1f && s.layer.opacity == 1f &&
            s.layer.blend == BlendMode.SRC_OVER && above.none { it.visible }
    }

    private fun push(op: Op) {
        history.add(op)
        redoStack.clear()
        render(op.layer.canvas, op)
        invalidate()
        onEdit()
    }

    private fun matrixChanged() {
        docToScreen.invert(screenToDoc)
        invalidate()
    }

    private fun toDoc(x: Float, y: Float) {
        pt[0] = x
        pt[1] = y
        screenToDoc.mapPoints(pt)
    }

    private fun add(x: Float, y: Float, p: Float) {
        toDoc(x, y)
        smoothP += (p - smoothP) * PRESSURE_SMOOTHING
        current?.points?.add(Point(pt[0], pt[1], smoothP))
    }

    // ponytail: undo replays all ops of that layer, O(n). Add checkpoint bitmaps every ~50 ops if undo gets slow.
    private fun rebuild(l: Layer) {
        l.bitmap.eraseColor(Color.TRANSPARENT)
        l.base?.let { l.canvas.drawBitmap(it, 0f, 0f, null) }
        for (op in history) if (op.layer === l) render(l.canvas, op)
        invalidate()
    }

    private fun render(canvas: Canvas, op: Op) {
        when (op) {
            is Clear -> canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            is Transform -> {
                val lifted = lift(op.layer, op.path)
                canvas.save()
                canvas.clipPath(op.path)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvas.restore()
                canvas.drawBitmap(lifted, op.matrix, bitmapPaint)
                lifted.recycle()
            }
            is Stroke -> {
                // Stroke opacity (marker) is applied once to the finished stroke, so overlaps inside it don't darken.
                val faded = op.brush.opacity < 1f && !op.erase
                if (faded) canvas.saveLayerAlpha(docRect, (op.brush.opacity * 255).toInt())
                strokeRenderer.draw(canvas, op)
                if (faded) canvas.restore()
            }
        }
    }
}
