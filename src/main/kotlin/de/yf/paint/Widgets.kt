package de.yf.paint

import android.content.Context
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

// Views and drawables of our own that the interface uses: navigator, gradient bar, slider, dial, brush preview, color
// loupe.

// Floating Navigator preview canvas: draws the cached small bitmap of the whole picture plus the live viewport
// polygon (from PaintView.viewportInDoc). Zero recompositing on pan/zoom/rotate (120 fps).
internal class NavigatorCanvas(
    context: Context,
    private val dp: Float,
    private val accent: Int,
) : View(context) {
    var thumb: Bitmap? = null
    var docW = 1
    var docH = 1
    var viewportProvider: ((FloatArray) -> Unit)? = null
    var onPanToDoc: (Float, Float) -> Unit = { _, _ -> }
    var onPinchWidth: (Float) -> Unit = {}
    var onPinchEnd: () -> Unit = {}

    private val vp = FloatArray(8)
    private val path = android.graphics.Path()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xAA000000.toInt()
        strokeWidth = 3.2f * dp
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = accent
        strokeWidth = 1.8f * dp
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = (accent and 0x00FFFFFF) or 0x1A000000
    }
    private val dst = RectF()
    private var pinchSpan = 0f

    private fun span(e: MotionEvent) = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || docW <= 0 || docH <= 0) return
        dst.set(0f, 0f, w, h)
        thumb?.let { canvas.drawBitmap(it, null, dst, bmpPaint) }
        val prov = viewportProvider ?: return
        prov(vp)
        val sx = w / docW
        val sy = h / docH
        path.reset()
        path.moveTo(vp[0] * sx, vp[1] * sy)
        path.lineTo(vp[2] * sx, vp[3] * sy)
        path.lineTo(vp[4] * sx, vp[5] * sy)
        path.lineTo(vp[6] * sx, vp[7] * sy)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, haloPaint)
        canvas.drawPath(path, boxPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinchSpan = 0f
                if (width > 0 && height > 0) {
                    onPanToDoc((e.x / width).coerceIn(0f, 1f) * docW, (e.y / height).coerceIn(0f, 1f) * docH)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                pinchSpan = span(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinchSpan > 0f && e.pointerCount >= 2) {
                    val s = span(e)
                    if (s > 1f) {
                        onPinchWidth(s / pinchSpan)
                        pinchSpan = s
                    }
                } else if (pinchSpan == 0f && width > 0 && height > 0) {
                    onPanToDoc((e.x / width).coerceIn(0f, 1f) * docW, (e.y / height).coerceIn(0f, 1f) * docH)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pinchSpan > 0f) {
                    pinchSpan = 0f
                    onPinchEnd()
                }
            }
        }
        return true
    }
}

// Interactive multi-stop gradient bar: renders checkerboard + live LinearGradient with draggable circular handles.
// Tap empty space to insert a stop (interpolated color), drag a handle to move it, tap the selected handle to pick color.
internal class GradientBar(
    context: Context,
    private val dp: Float,
    private val border: Int,
    private val accent: Int,
    private val opaqueOnly: Boolean,
) : View(context) {
    var stops: MutableList<GradStop> = mutableListOf(
        GradStop(0f, 0xFF000000.toInt()),
        GradStop(1f, 0xFFFFFFFF.toInt()),
    )
    var selected = 0
    var onChanged: () -> Unit = {}
    var onPickColor: (Int) -> Unit = {}

    private val padX = 14f * dp
    private val barH = 26f * dp
    private val handleR = 11f * dp
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val checkDark = Paint().apply { color = 0x22888888 }
    private val checkLight = Paint().apply { color = 0x11FFFFFF }
    private val rect = RectF()
    private val clipPath = android.graphics.Path()
    private var dragging = -1
    private var downX = 0f
    private var moved = false
    private var wasSelected = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private fun barLeft() = padX
    private fun barRight() = maxOf(padX + 1f, width - padX)
    private fun xOf(pos: Float) = barLeft() + (barRight() - barLeft()) * pos.coerceIn(0f, 1f)
    private fun posOf(x: Float) = ((x - barLeft()) / (barRight() - barLeft())).coerceIn(0f, 1f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (56 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val left = barLeft()
        val right = barRight()
        val top = 4f * dp
        val bottom = top + barH
        rect.set(left, top, right, bottom)
        val r = 8f * dp

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        canvas.clipPath(clipPath)
        val cell = 6f * dp
        var y = top
        var row = 0
        while (y < bottom) {
            var x = left
            var col = row and 1
            while (x < right) {
                canvas.drawRect(x, y, x + cell, y + cell, if ((col and 1) == 0) checkDark else checkLight)
                x += cell; col++
            }
            y += cell; row++
        }
        val spec = GradSpec(stops)
        paint.shader = LinearGradient(left, 0f, right, 0f, spec.colorsArray(), spec.positionsArray(), Shader.TileMode.CLAMP)
        paint.color = Color.WHITE
        canvas.drawRect(rect, paint)
        paint.shader = null
        canvas.restore()

        strokePaint.color = border
        strokePaint.strokeWidth = 1f * dp
        canvas.drawRoundRect(rect, r, r, strokePaint)

        // Draw handles along the bottom edge of the bar (selected handle last, on top).
        val hy = bottom + 11f * dp
        fun drawHandle(idx: Int) {
            val st = stops[idx]
            val hx = xOf(st.pos)
            val isSel = idx == selected
            // Connector stem up to the bar.
            paint.color = if (isSel) accent else border
            canvas.drawRect(hx - 1f * dp, bottom, hx + 1f * dp, hy - handleR + 2f * dp, paint)
            // Soft shadow.
            paint.color = 0x33000000
            canvas.drawCircle(hx, hy + 1.2f * dp, handleR, paint)
            // Fill with stop color (opaque preview).
            paint.color = st.color or 0xFF000000.toInt()
            canvas.drawCircle(hx, hy, handleR - 1.5f * dp, paint)
            // Outer ring.
            strokePaint.color = if (isSel) accent else Color.WHITE
            strokePaint.strokeWidth = (if (isSel) 2.8f else 2f) * dp
            canvas.drawCircle(hx, hy, handleR - strokePaint.strokeWidth / 2f, strokePaint)
        }
        for (i in stops.indices) if (i != selected) drawHandle(i)
        if (selected in stops.indices) drawHandle(selected)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x
                moved = false
                // Find closest handle within generous touch radius (22 dp).
                var best = -1
                var bestD = 22f * dp
                stops.forEachIndexed { i, st ->
                    val d = kotlin.math.abs(e.x - xOf(st.pos))
                    if (d < bestD) { bestD = d; best = i }
                }
                if (best >= 0) {
                    wasSelected = best == selected
                    selected = best
                    dragging = best
                    invalidate()
                    onChanged()
                } else if (stops.size < Gradients.MAX_STOPS) {
                    val p = posOf(e.x)
                    var c = Gradients.sample(GradSpec(stops), p)
                    if (opaqueOnly) c = c or 0xFF000000.toInt()
                    stops.add(GradStop(p, c))
                    selected = stops.lastIndex
                    dragging = selected
                    wasSelected = false
                    invalidate()
                    onChanged()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging in stops.indices) {
                    if (!moved && kotlin.math.abs(e.x - downX) > slop * 0.5f) moved = true
                    if (moved) {
                        val st = stops[dragging]
                        stops[dragging] = st.copy(pos = posOf(e.x))
                        invalidate()
                        onChanged()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (e.actionMasked == MotionEvent.ACTION_UP && !moved && wasSelected && dragging in stops.indices) {
                    onPickColor(dragging)
                }
                dragging = -1
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}

// Track of a slider: modern pill track...
// to the thumb, optional center zero-tick for bipolar ranges, and optional gradient (color picker brightness).
internal class SliderTrack(
    private val back: Int,
    private val border: Int,
    private val fill: Int,
    private val tick: Int,
    private val origin: Float,
    private val height: Float,
    private val over: Float,
    private var gradStart: Int? = null,
    private var gradEnd: Int? = null,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var gradShader: Shader? = null
    private var gradLeft = Float.NaN
    private var gradRight = Float.NaN

    fun setGradient(start: Int, end: Int) {
        if (gradStart == start && gradEnd == end) return
        gradStart = start
        gradEnd = end
        gradShader = null
        invalidateSelf()
    }

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cy = b.exactCenterY()
        val top = cy - height / 2
        val bottom = top + height
        val left = b.left - over
        val right = b.right + over
        val radius = height / 2

        val gs = gradStart
        val ge = gradEnd
        if (gs != null && ge != null) {
            if (gradShader == null || gradLeft != left || gradRight != right) {
                gradLeft = left
                gradRight = right
                gradShader = LinearGradient(left, 0f, right, 0f, gs, ge, Shader.TileMode.CLAMP)
            }
            paint.shader = gradShader
            paint.color = Color.WHITE
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
            paint.shader = null
        } else {
            paint.color = back
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
            val zero = if (origin <= 0f) left else b.left + b.width() * origin
            val at = b.left + b.width() * level / 10000f
            if (origin in 0.01f..0.99f) {
                paint.color = tick
                val tw = maxOf(1.5f, height * 0.22f)
                val th = height * 1.45f
                canvas.drawRoundRect(zero - tw / 2, cy - th / 2, zero + tw / 2, cy + th / 2, tw / 2, tw / 2, paint)
            }
            val f0 = minOf(zero, at)
            val f1 = maxOf(zero, at)
            if (f1 - f0 > 0.5f) {
                paint.color = fill
                canvas.drawRoundRect(f0, top, f1, bottom, radius, radius, paint)
            }
        }
        strokePaint.color = border
        strokePaint.strokeWidth = maxOf(1f, height * 0.12f)
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, strokePaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// Elevated circular knob with crisp accent ring, subtle drop shadow, and a glowing press halo while dragged.
internal class SliderThumb(
    private val dp: Float,
    private val core: Int,
    private val ring: Int,
) : Drawable() {
    private val box = (28 * dp).toInt()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var pressed = false

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val p = android.R.attr.state_pressed in state
        if (p == pressed) return false
        pressed = p
        invalidateSelf()
        return true
    }

    override fun getIntrinsicWidth() = box
    override fun getIntrinsicHeight() = box

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        if (pressed) {
            fillPaint.color = (ring and 0x00FFFFFF) or 0x38000000
            canvas.drawCircle(cx, cy, 13.5f * dp, fillPaint)
        }
        // Soft elevation shadow below the knob.
        fillPaint.color = 0x33000000
        canvas.drawCircle(cx, cy + 1.2f * dp, (if (pressed) 10.6f else 9.6f) * dp, fillPaint)
        val r = (if (pressed) 10.2f else 9.2f) * dp
        fillPaint.color = core
        canvas.drawCircle(cx, cy, r, fillPaint)
        ringPaint.color = ring
        ringPaint.strokeWidth = (if (pressed) 3.0f else 2.5f) * dp
        canvas.drawCircle(cx, cy, r - ringPaint.strokeWidth / 2, ringPaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// Size or opacity in the rail: a round button like the color chip that shows its value inside (level 0..1: size as
// a dot that grows, opacity as a pie slice). Dragging up or down on it changes the value (onDrag: px moved down since
// the drag began, null = let go); a tap without dragging clicks it.
internal class Dial(
    context: Context, private val pie: Boolean, private val ring: Int, ink: Int, private val track: Int,
    private val onDrag: (Float?) -> Unit,
) : View(context) {
    var level = 0f
        set(v) {
            if (field != v) invalidate()
            field = v
        }
    // Color of the dot or slice (opacity: the current color).
    var ink = ink
        set(v) {
            if (field != v) invalidate()
            field = v
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var dragging = false

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - d / 2
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = ring
        c.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.FILL
        val inner = r - 4 * d
        if (pie) {
            paint.color = track
            c.drawCircle(cx, cy, inner, paint)
            paint.color = ink
            c.drawArc(cx - inner, cy - inner, cx + inner, cy + inner, -90f, 360f * level, true, paint)
        } else {
            paint.color = ink
            c.drawCircle(cx, cy, maxOf(1.5f * d, inner * level), paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = e.rawY
                dragging = false
                isPressed = true
                // The rail scrolls when the window is short; this drag belongs to the dial.
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                // Measured from where the drag began, so the value doesn't jump by the slop.
                if (!dragging && abs(e.rawY - downY) > slop) {
                    dragging = true
                    downY = e.rawY
                }
                if (dragging) onDrag(e.rawY - downY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                if (dragging) onDrag(null) else if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }
}

// The brush in the middle of the window while size or opacity change (three fingers or a dial): one dab as the
// brush paints it at full pressure, through the view's zoom, rotation and mirroring, so the picture below shows
// through. Smooth brushes are a hard disc; stamped ones show their tip (hardness, grain, chalk, splatter) with its
// roundness and angle, and paper grain cut out like in a finished stroke. opacity = brush opacity × the opacity
// setting, the most a stroke builds up to. Flow, jitter and scatter are left out: they only show over many stamps.
// A dark and a light ring at the brush width keep it visible on any color; the eraser (color null) and smudge
// brushes, which paint no color, only have the rings. Lies over the canvas and takes no touches.
internal class BrushPreview(context: Context) : View(context) {
    private var size = 0f
    private val view = Matrix()
    private var brush = Brush("")
    private var color: Int? = null
    private var opacity = 1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    // Tips.grain is shared with the renderer: only read here, its scale comes from the canvas.
    private val grainPaint = Paint().apply {
        shader = Tips.grain
        blendMode = BlendMode.DST_OUT
    }

    // size in document px; view = PaintView.viewLinear.
    fun show(size: Float, view: Matrix, brush: Brush, color: Int?, opacity: Float) {
        this.size = size
        this.view.set(view)
        this.brush = brush
        this.color = color
        this.opacity = opacity
        invalidate()
    }

    // Dab and rings overlap, but fading them without an offscreen layer looks the same and skips a full-window
    // layer per frame.
    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = size * view.mapRadius(1f) / 2
        val b = brush
        val col = color
        if (col != null && b.smudge == 0f && r > 0f) {
            val grain = b.grain > 0f
            // Like drawFinished: grain is cut out of the whole dab once, inside a layer over its bounds.
            if (grain) c.saveLayer(cx - r, cy - r, cx + r, cy + r, null)
            paint.style = Paint.Style.FILL
            paint.color = col or 0xFF000000.toInt()
            paint.alpha = (255 * opacity).roundToInt()
            if (b.smooth) c.drawCircle(cx, cy, r, paint)
            else {
                // The stamp's own matrix (StrokeRenderer.stamp), in document px, then through the view.
                val tip = Tips.of(b)
                matrix.setTranslate(-tip.width / 2f, -tip.height / 2f)
                matrix.postScale(size / tip.width, size * b.roundness / tip.height)
                matrix.postRotate(b.angle)
                matrix.postConcat(view)
                matrix.postTranslate(cx, cy)
                c.drawBitmap(tip, matrix, paint)
            }
            if (grain) {
                grainPaint.shader = Tips.grainOf(b)
                grainPaint.alpha = (b.grain * 255).toInt()
                c.translate(cx, cy)
                c.concat(view)
                c.drawPaint(grainPaint)
                c.restore()
            }
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3 * d
        paint.color = 0x66000000
        c.drawCircle(cx, cy, r, paint)
        paint.strokeWidth = d
        paint.color = 0xE6FFFFFF.toInt()
        c.drawCircle(cx, cy, r, paint)
    }
}

internal fun Animator.then(f: () -> Unit) = apply {
    addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(a: Animator) = f()
    })
}

// A color dragged from the chip with the fill tool shows its fill after resting this long on the picture.
internal const val DROP_REST_MS = 400L

// The ring that follows the pen while a color is dragged from the color chip onto the picture: top half the color
// under the pen (null off the picture or back on the rail, then the current one), bottom half the current color, a
// small ring marks the point it reads. It springs open from the pen (start), the top half fades between colors
// (move), and it shrinks away (cancel) or turns into a drop that flies in an arc to the chip and splashes there
// (land). Lies over everything and takes no touches. Platform animators only, so "remove animations" skips it all.
internal class ColorLoupe(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private var px = 0f
    private var py = 0f
    private var current = 0
    // Color in the top half, fading towards target.
    private var top = 0
    private var target = 0
    // Ring size: 0 = gone, 1 = full; the opening spring overshoots a little.
    private var k = 0f
    private var dropX = 0f
    private var dropY = 0f
    private var dropR = 0f
    private var dropColor = 0
    private var splashX = 0f
    private var splashY = 0f
    private var splashR = 0f
    private var splashA = 0f
    private var anim: Animator? = null
    private var fade: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()

    private fun animator(ms: Long, interpolator: TimeInterpolator, step: (Float) -> Unit) =
        ValueAnimator.ofFloat(0f, 1f).also {
            it.duration = ms
            it.interpolator = interpolator
            it.addUpdateListener { a ->
                step(a.animatedValue as Float)
                invalidate()
            }
        }

    // Ends the running animation at once, so a landing drop still arrives (onLanded runs). A finished one is left
    // alone: end() on a finished ValueAnimator plays it to its end again, listeners and all, which hid the loupe.
    private fun finish() {
        anim?.takeIf { it.isStarted }?.end()
        anim = null
    }

    private fun run(a: Animator) {
        finish()
        anim = a
        a.start()
    }

    fun start(x: Float, y: Float, current: Int) {
        finish()
        px = x
        py = y
        this.current = current
        top = current
        target = current
        dropR = 0f
        splashA = 0f
        alpha = 1f
        visibility = VISIBLE
        run(animator(Motion.ENTER_MS, Spring(0.55f)) { k = it })
    }

    fun move(x: Float, y: Float, picked: Int?) {
        px = x
        py = y
        val t = picked ?: current
        if (t != target) {
            target = t
            fade?.cancel()
            fade = ValueAnimator.ofArgb(top, t).apply {
                duration = 120
                interpolator = Motion.EASE
                addUpdateListener {
                    top = it.animatedValue as Int
                    invalidate()
                }
                start()
            }
        }
        invalidate()
    }

    fun cancel() {
        val k0 = k
        run(animator(Motion.EXIT_MS + 60, Motion.EXIT) {
            k = k0 * (1 - it)
            alpha = 1 - it
        }.then { visibility = GONE })
    }

    // The ring closes into a drop of the picked color, which flies in an arc to the chip (center cx, cy, radius
    // chipR), growing to its size; onLanded runs when it gets there, then a ring of the color spreads from the chip.
    fun land(picked: Int, cx: Float, cy: Float, chipR: Float, onLanded: () -> Unit) {
        fade?.takeIf { it.isStarted }?.end()
        val x0 = px
        val y0 = py
        val k0 = k
        val r0 = 10 * d
        // Control point above the middle: the drop rises a little and falls onto the chip.
        val ctrlX = (x0 + cx) / 2
        val ctrlY = minOf(y0, cy) - 0.3f * hypot(cx - x0, cy - y0)
        dropColor = picked
        dropX = x0
        dropY = y0
        splashX = cx
        splashY = cy
        // One animator in three parts (close 160 ms, fly 420 ms, splash 380 ms), so ending it early (a new drag,
        // animations off) still lands the drop: onLanded runs exactly once.
        val closeEnd = 160f / 960
        val flyEnd = 580f / 960
        var landed = false
        fun landNow() {
            if (landed) return
            landed = true
            k = 0f
            dropR = 0f
            onLanded()
        }
        run(animator(960, LinearInterpolator()) { t ->
            when {
                t < closeEnd -> {
                    val p = Motion.EXIT.getInterpolation(t / closeEnd)
                    k = k0 * (1 - p)
                    dropR = r0 * p
                }
                t < flyEnd -> {
                    k = 0f
                    val p = Motion.EASE.getInterpolation((t - closeEnd) / (flyEnd - closeEnd))
                    val u = 1 - p
                    dropX = u * u * x0 + 2 * u * p * ctrlX + p * p * cx
                    dropY = u * u * y0 + 2 * u * p * ctrlY + p * p * cy
                    dropR = r0 + (chipR - r0) * p
                }
                else -> {
                    landNow()
                    val p = Motion.EASE.getInterpolation((t - flyEnd) / (1 - flyEnd))
                    splashR = chipR * (1 + 1.2f * p)
                    splashA = 1 - p
                }
            }
        }.then {
            landNow()
            splashA = 0f
            visibility = GONE
        })
    }

    override fun hasOverlappingRendering() = false

    // A dark and a light line, so an edge shows on any color.
    private fun outline(c: Canvas, x: Float, y: Float, r: Float) {
        paint.style = Paint.Style.STROKE
        for ((width, color) in listOf(2.5f * d to 0x66000000, d to 0xE6FFFFFF.toInt())) {
            paint.strokeWidth = width
            paint.color = color
            c.drawCircle(x, y, r, paint)
        }
    }

    override fun onDraw(c: Canvas) {
        if (k > 0f) {
            val r = 40 * d * k
            val w = 14 * d * k
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = w
            oval.set(px - r, py - r, px + r, py + r)
            paint.color = top or 0xFF000000.toInt()
            c.drawArc(oval, 180f, 180f, false, paint)
            paint.color = current or 0xFF000000.toInt()
            c.drawArc(oval, 0f, 180f, false, paint)
            outline(c, px, py, r - w / 2)
            outline(c, px, py, r + w / 2)
            outline(c, px, py, 4 * d * k)
        }
        if (dropR > 0f) {
            paint.style = Paint.Style.FILL
            paint.color = dropColor or 0xFF000000.toInt()
            c.drawCircle(dropX, dropY, dropR, paint)
            outline(c, dropX, dropY, dropR)
        }
        if (splashA > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6 * d * splashA
            paint.color = dropColor or 0xFF000000.toInt()
            paint.alpha = (255 * splashA).roundToInt()
            c.drawCircle(splashX, splashY, splashR, paint)
        }
    }
}
