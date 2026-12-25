package de.yf.paint

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt

// The building blocks of the interface: buttons, chips, sliders, switches, cards, popovers and menus.

// Building blocks of the floating toolbars, layer panel and gallery.
internal fun MainActivity.rounded(color: Int, radius: Float, stroke: Int = 0) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius * dp
    if (stroke != 0) setStroke(dp.toInt().coerceAtLeast(1), stroke)
}

// Touch feedback over a view (its background shows the state): a soft tint while pressed that fades out on
// release, instead of the Material ripple.
internal fun MainActivity.highlight(radius: Float) = StateListDrawable().apply {
    setExitFadeDuration(300)
    addState(intArrayOf(android.R.attr.state_pressed), rounded((TEXT and 0xFFFFFF) or 0x1F000000, radius))
}

// A toolbar card. Clickable, so touches between its buttons never reach the canvas.
internal fun MainActivity.island() = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    val p = (4 * dp).toInt()
    setPadding(p, p, p, p)
    background = rounded(SURFACE, 14f, BORDER)
    elevation = 8 * dp
    isClickable = true
}

internal fun MainActivity.divider(vertical: Boolean = false) = View(this).apply {
    setBackgroundColor(BORDER)
    val line = dp.toInt().coerceAtLeast(1)
    val gap = (if (vertical) 6 else 4) * dp
    layoutParams = if (vertical) {
        LinearLayout.LayoutParams((24 * dp).toInt(), line).apply { topMargin = gap.toInt(); bottomMargin = gap.toInt() }
    } else {
        LinearLayout.LayoutParams(line, (24 * dp).toInt()).apply { marginStart = gap.toInt(); marginEnd = gap.toInt() }
    }
}

// Square icon button (size in dp); the label is its tooltip (long press) and content description.
internal fun MainActivity.iconButton(icon: Int, label: String, size: Int = if (compact) 40 else 44, onClick: (View) -> Unit = {}) = ImageView(this).apply {
    setImageResource(icon)
    scaleType = ImageView.ScaleType.CENTER
    imageTintList = ColorStateList.valueOf(ICON)
    contentDescription = label
    tooltipText = label
    foreground = highlight(10f)
    springy()
    layoutParams = LinearLayout.LayoutParams((size * dp).toInt(), (size * dp).toInt()).apply {
        marginStart = ((if (compact) 1 else 2) * dp).toInt()
        marginEnd = marginStart
    }
    setOnClickListener(onClick)
}

// Icon + text button, 44 dp high.
internal fun MainActivity.chip(icon: Int, label: String) = uiText(label, 14f, TEXT, medium = true).apply {
    gravity = Gravity.CENTER_VERTICAL
    setSingleLine()
    setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
    compoundDrawablePadding = (8 * dp).toInt()
    compoundDrawableTintList = ColorStateList.valueOf(TEXT)
    setPadding((12 * dp).toInt(), 0, (14 * dp).toInt(), 0)
    foreground = highlight(10f)
    springy(0.95f)
    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (44 * dp).toInt()).apply {
        marginStart = (2 * dp).toInt()
        marginEnd = (2 * dp).toInt()
    }
}

// Gallery header button: accent (primary) or outlined.
internal fun MainActivity.pill(label: String, icon: Int, primary: Boolean, onClick: (View) -> Unit) = chip(icon, label).apply {
    val fg = if (primary) ON_ACCENT else TEXT
    setTextColor(fg)
    compoundDrawableTintList = ColorStateList.valueOf(fg)
    background = if (primary) rounded(ACCENT, 10f) else rounded(Color.TRANSPARENT, 10f, BORDER)
    layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (44 * dp).toInt()).apply { marginStart = (8 * dp).toInt() }
    setOnClickListener(onClick)
}

internal fun MainActivity.setActive(v: View, state: Int, pilled: Boolean = false) {
    val key = if (pilled && state == 2) 3 else state
    val old = activeStates.put(v, key) ?: key
    if (old == key && v.background != null) return
    val bg = v.background as? GradientDrawable ?: rounded(Color.TRANSPARENT, 10f).also { v.background = it }
    fun fill(k: Int) = when (k) {
        2 -> ACCENT
        1 -> RAISED
        else -> Color.TRANSPARENT
    }
    fun icon(k: Int) = if (k >= 2) ON_ACCENT else ICON
    // From or to the clear version of the other color, so it doesn't fade through black.
    val (a, b) = fill(old) to fill(key)
    Motion.fadeColor(if (a == 0) b and 0xFFFFFF else a, if (b == 0) a and 0xFFFFFF else b) { bg.setColor(it) }
    Motion.fadeColor(icon(old), icon(key)) {
        if (v is ImageView) v.imageTintList = ColorStateList.valueOf(it)
        if (v is TextView) v.compoundDrawableTintList = ColorStateList.valueOf(it)
    }
    if (v is TextView) Motion.fadeColor(if (old >= 2) ON_ACCENT else TEXT, if (key >= 2) ON_ACCENT else TEXT) { v.setTextColor(it) }
}

// Makes v a round color swatch; the selected one gets an accent ring, which grows in and shrinks away when that
// changes.
internal fun MainActivity.setSwatch(v: View, c: Int, selected: Boolean) {
    val d = v.background as? GradientDrawable
    if (d != null && v.isSelected == selected) return
    v.isSelected = selected
    val bg = d ?: GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(c)
    }.also { v.background = it }
    val thin = dp.coerceAtLeast(1f)
    fun ring(t: Float) = bg.setStroke((thin + (3 * dp - thin) * t).roundToInt(), ArgbEvaluator().evaluate(t, BORDER, ACCENT) as Int)
    if (d == null) return ring(if (selected) 1f else 0f)
    ValueAnimator.ofFloat(0f, 1f).apply {
        duration = Motion.FADE_MS
        interpolator = Motion.EASE
        addUpdateListener { ring(if (selected) it.animatedFraction else 1 - it.animatedFraction) }
        start()
    }
}

internal fun MainActivity.toolIcon(t: Tool) = when (t) {
    Tool.BRUSH -> R.drawable.ic_shapes // the tool button while the brush is the tool (the brush has its own chip)
    Tool.FILL -> R.drawable.ic_fill
    Tool.LINEAR -> R.drawable.ic_gradient_linear
    Tool.RADIAL -> R.drawable.ic_gradient_radial
    Tool.SWEEP -> R.drawable.ic_gradient_sweep
    Tool.LINE -> R.drawable.ic_line
    Tool.RECT -> R.drawable.ic_rect
    Tool.ELLIPSE -> R.drawable.ic_ellipse
    Tool.POLYGON -> R.drawable.ic_polygon
    Tool.LASSO -> R.drawable.ic_lasso_fill
    Tool.LIQUIFY -> R.drawable.ic_liquify
    Tool.CLONE -> R.drawable.ic_clone
    Tool.TEXT -> R.drawable.ic_text
}

internal fun MainActivity.uiText(text: String, size: Float, color: Int, medium: Boolean = false) = TextView(this).apply {
    this.text = text
    textSize = size
    setTextColor(color)
    if (medium) typeface = MEDIUM
}

// One choice of several side by side; the accent slides to the chosen one.
internal fun MainActivity.segmented(labels: List<String>, selected: Int, onPick: (Int) -> Unit) = LinearLayout(this).apply {
    background = rounded(RAISED, 10f)
    val pill = SlidingPill(ACCENT, 8 * dp).also { it.attach(this) }
    val p = (3 * dp).toInt()
    setPadding(p, p, p, p)
    val items = labels.map { uiText(it, 13f, TEXT, medium = true) }
    fun mark(n: Int) {
        items.forEachIndexed { i, v ->
            val c = if (i == n) ON_ACCENT else TEXT
            if (v.currentTextColor != c) Motion.fadeColor(v.currentTextColor, c) { v.setTextColor(it) }
        }
        pill.moveTo(items[n])
    }
    items.forEachIndexed { i, v ->
        v.gravity = Gravity.CENTER
        v.setSingleLine()
        v.foreground = highlight(8f)
        v.setOnClickListener { mark(i); onPick(i) }
        addView(v, LinearLayout.LayoutParams(0, (34 * dp).toInt(), 1f))
    }
    mark(selected)
}

// Unified modern slider used across the whole app: thick rounded pill track, accent fill from `origin`,
// optional center tick for bipolar ranges, and an elevated ring thumb with a glow halo while dragged.
internal fun MainActivity.modernSlider(
    max: Int = 100,
    min: Int = 0,
    progress: Int = min,
    origin: Float = 0f,
    label: String = "",
    gradStart: Int? = null,
    gradEnd: Int? = null,
    onValue: (Int) -> Unit = {},
): SeekBar {
    val r = (14 * dp).toInt()
    val track = SliderTrack(
        back = (MUTED and 0x00FFFFFF) or 0x38000000,
        border = (BORDER and 0x00FFFFFF) or 0x99000000.toInt(),
        fill = ACCENT,
        tick = (TEXT and 0x00FFFFFF) or 0x66000000,
        origin = origin,
        height = 9 * dp,
        over = 11 * dp,
        gradStart = gradStart,
        gradEnd = gradEnd,
    )
    return SeekBar(this).apply {
        // Before min/max/progress: setting progressDrawable resets the drawn level.
        progressDrawable = track
        thumb = SliderThumb(dp, SURFACE, ACCENT)
        thumbOffset = r
        splitTrack = false
        background = null
        setPadding(r, 0, r, 0)
        if (min != 0) this.min = min
        this.max = max
        this.progress = progress.coerceIn(min, max)
        if (label.isNotEmpty()) contentDescription = label
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt())
        onChange(onValue)
    }
}

// Label (and optional hint below) with a switch at the end; tapping the row toggles it.
internal fun MainActivity.switchRow(label: String, on: Boolean, hint: String = "", onChange: (Boolean) -> Unit): LinearLayout {
    val sw = Switch(this).apply {
        isChecked = on
        contentDescription = label
        setOnCheckedChangeListener { _, v -> onChange(v) }
    }
    return LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(LinearLayout(this@switchRow).apply {
            orientation = LinearLayout.VERTICAL
            addView(uiText(label, 14f, TEXT))
            if (hint.isNotEmpty()) addView(uiText(hint, 12f, MUTED))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(sw)
        setOnClickListener { sw.toggle() }
    }
}

// Shows a card dialog (YF.Dialog: rounded surface with a 16 dp inset), widthDp wide at most.
internal fun MainActivity.showCard(dialog: Dialog, content: View, widthDp: Int) {
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    dialog.setContentView(content)
    dialog.window?.apply {
        setLayout(minOf((widthDp * dp).toInt(), resources.displayMetrics.widthPixels), WRAP_CONTENT)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    dialog.show()
}

// Styled text field for card dialogs.
internal fun MainActivity.cardField(
    initial: String = "",
    hint: String = "",
    inputType: Int = InputType.TYPE_CLASS_TEXT,
    singleLine: Boolean = true,
) = EditText(this).apply {
    this.inputType = inputType
    this.hint = hint
    setHintTextColor(MUTED)
    setTextColor(TEXT)
    textSize = 15f
    background = rounded(RAISED, 10f, BORDER)
    val px = (12 * dp).toInt()
    val py = (10 * dp).toInt()
    setPadding(px, py, px, py)
    if (singleLine) setSingleLine() else minLines = 2
    if (initial.isNotEmpty()) {
        setText(initial)
        if (singleLine) selectAll()
    }
}

// Unified modern card dialog replacing stock AlertDialogs everywhere in the app.
internal fun MainActivity.cardDialog(
    title: String,
    body: View,
    widthDp: Int = 400,
    subtitle: String = "",
    okLabel: String? = "OK",
    okIcon: Int = R.drawable.ic_check,
    dangerOk: Boolean = false,
    cancelLabel: String? = "Abbrechen",
    bottom: Boolean = false,
    dim: Float? = null,
    cancelable: Boolean = true,
    scrollable: Boolean = true,
    onCancel: (() -> Unit)? = null,
    onOk: ((Dialog) -> Boolean)? = null,
): Dialog {
    val dialog = Dialog(this, R.style.YF_Dialog)
    dialog.setCancelable(cancelable)
    dialog.setCanceledOnTouchOutside(cancelable)
    var confirmed = false
    val root = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (20 * dp).toInt()
        setPadding(p, p, p, p)
        if (title.isNotEmpty()) addView(uiText(title, 17f, TEXT, medium = true))
        if (subtitle.isNotEmpty()) addView(uiText(subtitle, 12f, MUTED).apply {
            setPadding(0, (2 * dp).toInt(), 0, 0)
        })
        val bodyView: View = if (scrollable) ScrollView(this@cardDialog).apply {
            isVerticalScrollBarEnabled = false
            addView(body)
        } else body
        addView(bodyView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
            if (title.isNotEmpty() || subtitle.isNotEmpty()) topMargin = (14 * dp).toInt()
        })
        if (cancelLabel != null || okLabel != null) {
            addView(LinearLayout(this@cardDialog).apply {
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                if (cancelLabel != null) addView(pill(cancelLabel, 0, primary = false) { dialog.dismiss() })
                if (okLabel != null) {
                    val okBtn = pill(okLabel, okIcon, primary = !dangerOk) {
                        if (onOk == null || onOk(dialog)) {
                            confirmed = true
                            dialog.dismiss()
                        }
                    }
                    if (dangerOk) {
                        okBtn.background = rounded(DANGER, 10f)
                        okBtn.setTextColor(Color.WHITE)
                        okBtn.compoundDrawableTintList = ColorStateList.valueOf(Color.WHITE)
                    }
                    addView(okBtn)
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (16 * dp).toInt() })
        }
    }
    dialog.setOnDismissListener { if (!confirmed) onCancel?.invoke() }
    showCard(dialog, root, widthDp)
    dialog.window?.apply {
        if (bottom) setGravity(Gravity.BOTTOM)
        if (dim != null) {
            if (dim <= 0f) clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            else setDimAmount(dim)
        }
    }
    return dialog
}

// Modern single-line text prompt card.
internal fun MainActivity.promptCard(
    title: String,
    initial: String = "",
    hint: String = "Name",
    okLabel: String = "OK",
    allowEmpty: Boolean = false,
    onOk: (String) -> Unit,
) {
    val input = cardField(initial, hint)
    cardDialog(title, input, widthDp = 360, okLabel = okLabel, scrollable = false) {
        val v = input.text.toString().trim()
        if (!allowEmpty && v.isEmpty()) return@cardDialog false
        onOk(v)
        true
    }
}

// Modern confirmation card (e.g. permanent delete).
internal fun MainActivity.confirmCard(title: String, message: String, okLabel: String, danger: Boolean = true, onOk: () -> Unit) {
    cardDialog(
        title = title,
        body = uiText(message, 14f, MUTED),
        widthDp = 360,
        okLabel = okLabel,
        okIcon = if (danger) R.drawable.ic_trash else R.drawable.ic_check,
        dangerOk = danger,
        scrollable = false,
    ) {
        onOk()
        true
    }
}

internal fun MainActivity.rename(title: String, name: String, set: (String) -> Unit) =
    promptCard(title, initial = name) { set(it); paintView.onEdit() }

// A card that opens at its button: below it, or beside it (beside = true, for the color rail). Tap outside or
// Back closes it. Taller than the window allows, it is moved up (beside) or cut to fit, so long content scrolls
// inside itself. It grows out of the button (Pop) and shrinks back when it closes.
internal fun MainActivity.popover(anchor: View, content: View, widthDp: Int, beside: Boolean = false): PopupWindow {
    val gap = (8 * dp).toInt()
    val margin = (16 * dp).toInt()
    val frame = android.graphics.Rect().also { window.decorView.getWindowVisibleDisplayFrame(it) }
    val windowW = frame.width().coerceAtLeast(1)
    val windowH = frame.height().coerceAtLeast(1)
    // Never wider than the window (phone).
    val w = minOf((widthDp * dp).toInt(), (windowW - 2 * margin).coerceAtLeast(1))
    content.measure(
        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
    )
    val at = IntArray(2).also { anchor.getLocationOnScreen(it) }
    // Below the button it starts at its left edge; either way moved left if it would leave the window.
    val x = (if (beside) at[0] + anchor.width + gap else at[0])
        .coerceAtMost(frame.right - w - margin).coerceAtLeast(frame.left + margin)
    val below = at[1] + anchor.height + gap
    val roomBelow = frame.bottom - below - margin
    val roomAbove = at[1] - frame.top - gap - margin
    // A button near the bottom (phone tool row) opens it above when there is more room there.
    val above = !beside && content.measuredHeight > roomBelow && roomAbove > roomBelow
    val h = when {
        beside -> minOf(content.measuredHeight, windowH - 2 * margin)
        above -> minOf(content.measuredHeight, roomAbove)
        else -> minOf(content.measuredHeight, roomBelow)
    }.coerceAtLeast(1)
    val y = when {
        beside -> at[1].coerceAtMost(frame.bottom - h - margin).coerceAtLeast(frame.top + margin)
        above -> at[1] - gap - h
        else -> below
    }
    return PopupWindow(content, w, h, true).apply {
        setBackgroundDrawable(rounded(SURFACE, 16f, BORDER))
        elevation = 12 * dp
        PointF(at[0] + anchor.width / 2f - x, at[1] + anchor.height / 2f - y).let {
            enterTransition = Pop(it)
            exitTransition = Pop(it)
        }
        showAtLocation(anchor, Gravity.TOP or Gravity.START, x, y)
    }
}

// A plain color as a tile picture (the paper color in the file menu).
internal fun MainActivity.swatch(color: Int) = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(color or 0xFF000000.toInt()) }

internal fun MainActivity.padded(v: View) = FrameLayout(this).apply {
    setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), 0)
    addView(v)
}

// Every menu: choices as a grid of tiles in titled sections, in a card below its button, or above it when there
// is no room below; it grows out of the button (Pop) and scrolls when the window is too short. Left edges
// aligned, or right edges near the window's right edge. As many columns as fit (dialogs are narrower), at most
// `columns`. footer: plain rows below the grid, for things that open a dialog. A tap runs the choice while the
// card closes.
internal fun MainActivity.gridMenu(anchor: View, sections: List<Pair<String, List<Tile>>>, footer: List<Tile> = emptyList(), columns: Int = 4) {
    lateinit var pop: PopupWindow
    val rootW = anchor.rootView.width
    val cols = columns.coerceAtMost(((rootW / dp - 24 - 32) / 92).toInt()).coerceAtLeast(2)
    val tileW = (92 * dp).toInt()
    val pad = (12 * dp).toInt()
    fun tap(t: Tile) {
        pop.dismiss()
        t.action()
        paintView.onChange()
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(pad, (4 * dp).toInt(), pad, pad)
        for ((title, tiles) in sections) {
            addView(uiText(title.uppercase(), 11f, MUTED, medium = true).apply {
                letterSpacing = 0.08f
                setPadding((6 * dp).toInt(), (12 * dp).toInt(), 0, (6 * dp).toInt())
            })
            // One height per section, so tiles with one or two lines of text line up.
            val tileH = ((if (tiles.any { it.picture != null }) 106 else 84) * dp).toInt()
            addView(GridLayout(this@gridMenu).apply {
                columnCount = cols
                for (t in tiles) addView(tileView(t) { tap(t) }, GridLayout.LayoutParams().apply {
                    width = tileW
                    height = tileH
                })
            })
        }
        if (footer.isNotEmpty()) addView(View(this@gridMenu).apply { setBackgroundColor(BORDER) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp.toInt().coerceAtLeast(1)).apply { topMargin = (8 * dp).toInt() })
        for (t in footer) addView(uiText(t.label, 15f, TEXT).apply {
            gravity = Gravity.CENTER_VERTICAL
            setCompoundDrawablesRelativeWithIntrinsicBounds(menuIcon(t.icon), null, null, null)
            compoundDrawablePadding = (12 * dp).toInt()
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            foreground = highlight(8f)
            setOnClickListener { tap(t) }
        }, LinearLayout.LayoutParams(MATCH_PARENT, (44 * dp).toInt()).apply { topMargin = (6 * dp).toInt() })
    }
    val w = ((cols * 92 + 24) * dp).toInt()
    box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
    val gap = (6 * dp).toInt()
    pop = PopupWindow(ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(box)
    }, w, 0, true).apply {
        setBackgroundDrawable(rounded(SURFACE, 16f, BORDER))
        elevation = 12 * dp
        animationStyle = 0 // no default drop-down window animation under the transition
        enterTransition = Pop()
        exitTransition = Pop()
        height = minOf(box.measuredHeight, getMaxAvailableHeight(anchor, gap))
        val x = IntArray(2).also { anchor.getLocationInWindow(it) }[0]
        showAsDropDown(anchor, 0, gap, if (x + w <= rootW - 16 * dp) Gravity.START else Gravity.END)
    }
}

// One tile of a grid menu: icon or picture, the name below in up to two lines (hyphenated); the selected one in
// the accent. It springs when pressed, like the buttons.
internal fun MainActivity.tileView(t: Tile, onTap: () -> Unit) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER_HORIZONTAL
    setPadding((6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt())
    if (t.selected) background = rounded(ACCENT, 12f)
    foreground = highlight(12f)
    springy()
    contentDescription = t.label.replace("\u00AD", "")
    setOnClickListener { onTap() }
    if (t.picture != null) addView(ImageView(context).apply {
        setImageBitmap(t.picture)
        scaleType = ImageView.ScaleType.CENTER_CROP
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 8 * dp)
        }
        clipToOutline = true
    }, LinearLayout.LayoutParams((76 * dp).toInt(), (48 * dp).toInt()))
    else addView(ImageView(context).apply {
        setImageDrawable(menuIcon(t.icon, if (t.selected) ON_ACCENT else if (t.danger) DANGER else ICON))
    }, LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()))
    addView(uiText(t.label, 12f, if (t.selected) ON_ACCENT else if (t.danger) DANGER else TEXT).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NORMAL
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
}

// A line icon for a menu, in the muted color (or the given one).
internal fun MainActivity.menuIcon(res: Int, color: Int = MUTED) = getDrawable(res)!!.mutate().apply { setTint(color) }
