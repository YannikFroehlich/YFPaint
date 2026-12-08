package de.yf.paint

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.LayoutTransition
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.StateListAnimator
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.transition.TransitionValues
import android.transition.Visibility
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import java.util.WeakHashMap
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

// Motion shared by the UI: a spring for what appears or moves, a short quick curve for what leaves.
// Everything runs on platform animators, so the system setting "remove animations" switches it all off.
// Dialog cards, notes and the gallery use window animations (res/anim), which can't use Spring; they use
// decelerate_quint.
object Motion {
    const val ENTER_MS = 420L // the spring's settling time; most of the way is done in the first third
    const val EXIT_MS = 140L
    const val FADE_MS = 200L // color changes
    val EXIT = PathInterpolator(0.4f, 0f, 1f, 1f)
    val EASE = PathInterpolator(0.2f, 0f, 0f, 1f)

    // Fades a color, calling set with every step (the first one at once).
    fun fadeColor(from: Int, to: Int, set: (Int) -> Unit) {
        ValueAnimator.ofArgb(from, to).apply {
            duration = FADE_MS
            interpolator = EASE
            addUpdateListener { set(it.animatedValue as Int) }
            start()
        }
    }

    // Children of a container fade and grow in or shrink away, and the others slide to their new places. A new child
    // waits a moment until the others made room, and the others close a gap once the leaving child mostly faded,
    // so they don't overlap. CHANGING is on too, so a child that changes size moves its siblings smoothly; keep the size of
    // children whose text changes often fixed (MATCH_PARENT), or every change starts an animation.
    fun smoothLayout() = LayoutTransition().apply {
        enableTransitionType(LayoutTransition.CHANGING)
        setDuration(300)
        for (t in listOf(
            LayoutTransition.APPEARING, LayoutTransition.DISAPPEARING, LayoutTransition.CHANGE_APPEARING,
            LayoutTransition.CHANGE_DISAPPEARING, LayoutTransition.CHANGING,
        )) {
            setStartDelay(t, 0)
            setInterpolator(t, EASE)
        }
        setStartDelay(LayoutTransition.APPEARING, 100)
        setStartDelay(LayoutTransition.CHANGE_DISAPPEARING, 80)
        setAnimator(LayoutTransition.APPEARING, ObjectAnimator.ofPropertyValuesHolder(
            null as Any?,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.5f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.5f, 1f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0f, 1f),
        ))
        setAnimator(LayoutTransition.DISAPPEARING, ObjectAnimator.ofPropertyValuesHolder(
            null as Any?,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 0.5f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 0.5f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 1f, 0f),
        ))
    }
}

// A damped spring from 0 to 1 as an interpolator, settled (within 0.1 %) at t = 1, so the animator's duration is
// the settling time. damping 0.8 overshoots by 1.5 %: lively, but no visible bounce. Must be below 1.
class Spring(private val damping: Float = 0.8f) : TimeInterpolator {
    private val w = 6.9f / damping // e^(-damping * w) = 0.001
    private val wd = w * sqrt(1 - damping * damping)

    override fun getInterpolation(t: Float) =
        if (t >= 1f) 1f else 1 - exp(-damping * w * t) * (cos(wd * t) + damping * w / wd * sin(wd * t))
}

// Buttons give a little while pressed and spring back on release. The pressed state drives it, so a tap too short
// to show the press still bounces.
fun View.springy(scale: Float = 0.92f) {
    fun to(s: Float, ms: Long, i: TimeInterpolator) = ObjectAnimator.ofPropertyValuesHolder(
        this, PropertyValuesHolder.ofFloat(View.SCALE_X, s), PropertyValuesHolder.ofFloat(View.SCALE_Y, s),
    ).apply {
        duration = ms
        interpolator = i
    }
    stateListAnimator = StateListAnimator().apply {
        addState(intArrayOf(android.R.attr.state_pressed), to(scale, 90, Motion.EASE))
        addState(intArrayOf(), to(1f, Motion.ENTER_MS, Spring()))
    }
}

// Shows a floating view by fading and growing it in with a spring, or hides it by fading it out (then GONE).
// Asking for what it already shows or is on its way to does nothing, so it can be called on every update: restarting
// the spring on every touch move kept it near its start (a spring starts at zero speed), so it hardly showed.
private val revealTarget = WeakHashMap<View, Boolean>()

fun View.reveal(show: Boolean) {
    if (revealTarget.put(this, show) == show) return
    animate().cancel()
    if (show) {
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            alpha = 0f
            scaleX = 0.9f
            scaleY = 0.9f
        }
        animate().withEndAction(null).withLayer().alpha(1f).scaleX(1f).scaleY(1f).setDuration(Motion.ENTER_MS).setInterpolator(Spring())
    } else if (visibility == View.VISIBLE) {
        animate().withLayer().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(Motion.EXIT_MS).setInterpolator(Motion.EXIT)
            .withEndAction { visibility = View.GONE }
    }
}

// Slides a side panel in from the end of the screen with a spring, or out again (then GONE). distance: how far it
// travels, its width plus the margin to the edge.
fun View.slideFromEnd(show: Boolean, distance: Float) {
    animate().cancel()
    if (show) {
        if (visibility != View.VISIBLE) {
            visibility = View.VISIBLE
            translationX = distance
            alpha = 0f
        }
        animate().withEndAction(null).withLayer().translationX(0f).alpha(1f).setDuration(Motion.ENTER_MS).setInterpolator(Spring())
    } else if (visibility == View.VISIBLE) {
        animate().withLayer().translationX(distance).alpha(0f).setDuration(Motion.EXIT_MS + 60).setInterpolator(Motion.EXIT)
            .withEndAction { visibility = View.GONE }
    }
}

// Popovers and menus grow out of the button that opened them and shrink back towards it when they close.
// PopupWindow runs this on its content (enterTransition, exitTransition) and removes the window only when the exit
// has finished. pivot: the button's center relative to the popup; null = the anchor bounds PopupWindow hands over
// as epicenter (drop-downs only). Clamped to the popup's edges.
class Pop(private val pivot: PointF? = null) : Visibility() {
    override fun onAppear(root: ViewGroup, view: View, start: TransitionValues?, end: TransitionValues?) = animate(view, true)

    override fun onDisappear(root: ViewGroup, view: View, start: TransitionValues?, end: TransitionValues?) = animate(view, false)

    private fun animate(view: View, appear: Boolean): Animator {
        val c = pivot ?: epicenter?.let { PointF(it.exactCenterX(), it.exactCenterY()) } ?: PointF(view.width / 2f, 0f)
        view.pivotX = c.x.coerceIn(0f, view.width.toFloat())
        view.pivotY = c.y.coerceIn(0f, view.height.toFloat())
        return if (appear) AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofPropertyValuesHolder(
                    view,
                    PropertyValuesHolder.ofFloat(View.SCALE_X, 0.88f, 1f),
                    PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.88f, 1f),
                ).apply {
                    duration = Motion.ENTER_MS
                    interpolator = Spring()
                },
                ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f).apply { duration = Motion.ENTER_MS / 3 },
            )
        } else ObjectAnimator.ofPropertyValuesHolder( // from where it is, in case it closes while still opening
            view,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 0.94f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.94f),
            PropertyValuesHolder.ofFloat(View.ALPHA, 0f),
        ).apply {
            duration = Motion.EXIT_MS
            interpolator = Motion.EXIT
        }
    }
}

// A picture flying from its gallery card to its place on the canvas (an overlay drawable, f = 0..1 and beyond for
// the spring). At the start it looks like the card: the bitmap cropped to the card's rounded rect (like
// CENTER_CROP); on the way the crop opens up and the corners straighten until the whole picture fills target.
class Flyer(private val bmp: Bitmap, private val card: RectF, private val radius: Float, private val target: RectF) : Drawable() {
    var f = 0f
        set(v) {
            field = v
            invalidateSelf()
        }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val start = RectF() // the whole bitmap, scaled to cover the card
    private val img = RectF()
    private val clip = RectF()
    private val path = Path()

    init {
        val s = maxOf(card.width() / bmp.width, card.height() / bmp.height)
        start.set(card.centerX() - bmp.width * s / 2, card.centerY() - bmp.height * s / 2,
            card.centerX() + bmp.width * s / 2, card.centerY() + bmp.height * s / 2)
    }

    private fun blend(a: RectF, b: RectF, out: RectF) = out.set(
        a.left + (b.left - a.left) * f, a.top + (b.top - a.top) * f,
        a.right + (b.right - a.right) * f, a.bottom + (b.bottom - a.bottom) * f,
    )

    override fun draw(canvas: Canvas) {
        blend(start, target, img)
        blend(card, target, clip)
        val r = radius * (1 - f).coerceIn(0f, 1f)
        path.reset()
        path.addRoundRect(clip, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(path)
        canvas.drawBitmap(bmp, null, img, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// The accent behind the selected child of a row (the current tool, the chosen segment). It slides to the next one
// with a spring, like the iOS segmented control, grows in where nothing was selected and fades out when nothing is.
// attach() makes it a layer over the row's background; on every layout of the row it snaps to the target, whose
// size may have changed (a longer brush name), unless it is moving.
class SlidingPill(color: Int, private val radius: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        alpha = 0
    }
    private val rect = RectF()
    private val from = RectF()
    private var target: View? = null
    private var row: View? = null
    private var anim: ValueAnimator? = null

    fun attach(row: View) {
        this.row = row
        row.background = LayerDrawable(arrayOf(row.background, this))
        row.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (anim?.isRunning != true) snap() }
    }

    fun moveTo(v: View?) {
        if (v == target) return
        val wasShown = target != null && paint.alpha > 0
        val startAlpha = paint.alpha
        target = v
        anim?.cancel()
        if (row?.isLaidOut != true || v?.isLaidOut == false) return snap()
        from.set(rect)
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (v == null) Motion.EXIT_MS else Motion.ENTER_MS
            interpolator = if (v == null) Motion.EXIT else Spring()
            addUpdateListener {
                val f = it.animatedValue as Float
                when {
                    v == null -> paint.alpha = (startAlpha * (1 - f)).toInt().coerceIn(0, 255)
                    wasShown -> {
                        rect.set(
                            from.left + (v.left - from.left) * f, from.top + (v.top - from.top) * f,
                            from.right + (v.right - from.right) * f, from.bottom + (v.bottom - from.bottom) * f,
                        )
                        if (startAlpha < 255) paint.alpha = (startAlpha + (255 - startAlpha) * (f * 2.5f).coerceIn(0f, 1f)).toInt()
                    }
                    else -> {
                        val s = 0.7f + 0.3f * f
                        val cx = (v.left + v.right) / 2f
                        val cy = (v.top + v.bottom) / 2f
                        rect.set(cx - v.width * s / 2, cy - v.height * s / 2, cx + v.width * s / 2, cy + v.height * s / 2)
                        paint.alpha = (255 * f * 2.5f).toInt().coerceIn(0, 255)
                    }
                }
                invalidateSelf()
            }
            start()
        }
    }

    private fun snap() {
        target?.let { rect.set(it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) }
        paint.alpha = if (target != null) 255 else 0
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        if (paint.alpha > 0) canvas.drawRoundRect(rect, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {}

    override fun setColorFilter(colorFilter: ColorFilter?) {}

    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}
