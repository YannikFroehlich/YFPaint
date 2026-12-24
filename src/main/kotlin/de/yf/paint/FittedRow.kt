package de.yf.paint

import android.content.Context
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout

// Widths of title and buttons (px) that bring a row down by `over`: first the title gives way, down to minTitle, then
// all buttons shrink alike, down to minButton.
internal fun fitWidths(over: Int, title: Int, minTitle: Int, buttons: Int, button: Int, minButton: Int): Pair<Int, Int> {
    if (over <= 0) return title to button
    val cut = minOf(over, maxOf(0, title - minTitle))
    val rest = over - cut
    val each = if (buttons == 0) 0 else (rest + buttons - 1) / buttons
    return title - cut to maxOf(minButton, button - each)
}

// A row of toolbar cards on a phone that always fits the window instead of scrolling. Buttons are the cards' children
// that are `button` px wide. Not clickable, so the gaps between the cards belong to the canvas.
internal class FittedRow(context: Context, private val button: Int, private val title: View?) : LinearLayout(context) {
    private val dp = resources.displayMetrics.density
    private val buttons by lazy {
        (0 until childCount).mapNotNull { getChildAt(it) as? ViewGroup }
            .flatMap { card -> (0 until card.childCount).map { card.getChildAt(it) } }
            .filter { it.layoutParams.width == button }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        setWidths(WRAP_CONTENT, button)
        super.onMeasure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), heightSpec)
        val over = measuredWidth - MeasureSpec.getSize(widthSpec)
        val full = title?.measuredWidth ?: 0
        val (t, b) = fitWidths(over, full, (48 * dp).toInt(), buttons.size, button, (28 * dp).toInt())
        setWidths(if (t < full) t else WRAP_CONTENT, b)
        super.onMeasure(widthSpec, heightSpec)
        // Back to its own width, or a TextView wouldn't ask for a new layout when its text changes.
        title?.layoutParams?.width = WRAP_CONTENT
    }

    // Straight into the layout params: setLayoutParams would request another layout from inside this one.
    private fun setWidths(titleWidth: Int, buttonWidth: Int) {
        title?.layoutParams?.width = titleWidth
        for (b in buttons) b.layoutParams.width = buttonWidth
        for (v in buttons + listOfNotNull(title)) {
            v.forceLayout()
            (v.parent as View).forceLayout()
        }
    }
}
