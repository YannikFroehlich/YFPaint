package de.yf.paint

import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.TimeInterpolator
import android.graphics.PointF
import android.transition.TransitionValues
import android.transition.Visibility
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

// Motion shared by the UI: a spring for what appears or moves, a short quick curve for what leaves.
// Everything runs on platform animators, so the system setting "remove animations" switches it all off.
// Dialog cards and the gallery use window animations (res/anim), which can't use Spring; they use decelerate_quint.
object Motion {
    const val ENTER_MS = 420L // the spring's settling time; most of the way is done in the first third
    const val EXIT_MS = 140L
    val EXIT = PathInterpolator(0.4f, 0f, 1f, 1f)
}

// A damped spring from 0 to 1 as an interpolator, settled (within 0.1 %) at t = 1, so the animator's duration is
// the settling time. damping 0.8 overshoots by 1.5 %: lively, but no visible bounce. Must be below 1.
class Spring(private val damping: Float = 0.8f) : TimeInterpolator {
    private val w = 6.9f / damping // e^(-damping * w) = 0.001
    private val wd = w * sqrt(1 - damping * damping)

    override fun getInterpolation(t: Float) =
        if (t >= 1f) 1f else 1 - exp(-damping * w * t) * (cos(wd * t) + damping * w / wd * sin(wd * t))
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
