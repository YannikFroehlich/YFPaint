package de.yf.paint

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.Space
import android.widget.TextView
import de.yf.paint.MainActivity.ShapeSourceRow
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

// Brush picker, brush editor, tool options and pen calibration.

// One slider in the brush editor. hint: small second line. Shown in percent, or in degrees.
// applies = false dims the row: the setting does nothing for that brush.
internal class Param(
    val label: String,
    val min: Float,
    val max: Float,
    val get: (Brush) -> Float,
    val hint: String = "",
    val degrees: Boolean = false,
    val applies: (Brush) -> Boolean = { true },
    val set: (Brush, Float) -> Brush,
)

// A smooth line (spacing 0) has no stamps; smudge stamps carry paint instead of the tip (StrokeRenderer.stamps).
private val STAMPED: (Brush) -> Boolean = { !it.smooth }
internal val TIPPED: (Brush) -> Boolean = { !it.smooth && it.smudge == 0f }
// Spacing a smooth line gets in the brush editor when a stamp setting changes, so the change shows at once.
internal const val STAMP_SPACING = 0.05f
internal fun withStamps(b: Brush) = if (b.smooth) b.copy(spacing = STAMP_SPACING) else b

// Tabs of the brush editor, each with cards: title and sliders.
internal val BRUSH_PARAMS = listOf(
    "Kopf" to listOf("Form" to listOf(
        Param("Härte", 0f, 1f, { it.hardness }, "Nur bei Form Rund", applies = { !it.smooth && ((it.tip == Tip.ROUND && it.shape == null) || it.smudge > 0f) }) { b, v -> b.copy(hardness = v) },
        Param("Rundheit", 0.05f, 1f, { it.roundness }, applies = TIPPED) { b, v -> b.copy(roundness = v) },
    ), "Ausrichtung" to listOf(
        Param("Winkel", 0f, 180f, { it.angle }, degrees = true, applies = TIPPED) { b, v -> b.copy(angle = v) },
        Param("Winkel-Zufall", 0f, 1f, { it.angleJitter }, applies = TIPPED) { b, v -> b.copy(angleJitter = v) },
    )),
    "Strich" to listOf("Linie" to listOf(
        Param("Glättung", 0f, 1f, { it.smoothing }, "Gleicht Zittern und Wackler aus") { b, v -> b.copy(smoothing = v) },
        Param("Dünner Anfang", 0f, 1f, { it.taperIn }, "Der Strich beginnt spitz und wird bis zur eingestellten Größe dicker", applies = { it.smudge == 0f }) { b, v -> b.copy(taperIn = v) },
        Param("Dünnes Ende", 0f, 1f, { it.taperOut }, "Der Strich läuft zum Stift hin spitz aus", applies = { it.smudge == 0f }) { b, v -> b.copy(taperOut = v) },
    ), "Abdrücke" to listOf(
        Param("Abstand", 0f, 2f, { it.spacing }, "0 = glatte Linie ohne Kopf, am schnellsten") { b, v -> b.copy(spacing = v) },
        Param("Streuung", 0f, 2f, { it.scatter }, applies = STAMPED) { b, v -> b.copy(scatter = v) },
        Param("Größe-Zufall", 0f, 1f, { it.sizeJitter }, applies = STAMPED) { b, v -> b.copy(sizeJitter = v) },
    )),
    "Farbe" to listOf("Auftrag" to listOf(
        Param("Deckkraft", 0.05f, 1f, { it.opacity }, "Des ganzen Strichs") { b, v -> b.copy(opacity = v) },
        Param("Fluss", 0.01f, 1f, { it.flow }, "Je Abdruck, baut sich auf", applies = TIPPED) { b, v -> b.copy(flow = v) },
        Param("Fluss-Zufall", 0f, 1f, { it.flowJitter }, applies = TIPPED) { b, v -> b.copy(flowJitter = v) },
        Param("Farb-Zufall", 0f, 1f, { it.colorJitter }, "Jeder Abdruck in etwas anderer Farbe", applies = TIPPED) { b, v -> b.copy(colorJitter = v) },
    ), "Wirkung" to listOf(
        Param("Farbe mischen", 0f, 1f, { it.mix }, "Nimmt die Farbe auf, über die der Pinsel malt", applies = TIPPED) { b, v -> b.copy(mix = v) },
        Param("Körnung", 0f, 1f, { it.grain }, "Papierstruktur") { b, v -> b.copy(grain = v) },
        Param("Verwischen", 0f, 1f, { it.smudge }, "0 = malt Farbe") { b, v -> b.copy(smudge = v) },
    )),
    // Dimmed while the brush ignores that input (the switch in the card's title, Brush.usePressure …).
    "Dynamik" to listOf("Druck" to listOf(
        Param("Druck → Größe", 0f, 1f, { it.pressureSize }, applies = { it.usePressure }) { b, v -> b.copy(pressureSize = v) },
        Param("Mindestgröße", 0f, 1f, { it.minSize }, "Breite bei leichtestem Druck", applies = { it.usePressure && it.pressureSize > 0f }) { b, v -> b.copy(minSize = v) },
        Param("Druck → Fluss", 0f, 1f, { it.pressureFlow }, applies = { it.usePressure && TIPPED(it) }) { b, v -> b.copy(pressureFlow = v) },
    ), "Neigung" to listOf(
        Param("Neigung → Größe", 0f, 3f, { it.tiltSize }, applies = { it.useTilt }) { b, v -> b.copy(tiltSize = v) },
        Param("Neigung → Fluss", 0f, 1f, { it.tiltFlow }, "Flach gehalten schwächer", applies = { it.useTilt && TIPPED(it) }) { b, v -> b.copy(tiltFlow = v) },
    ), "Tempo" to listOf(
        Param("Tempo → Größe", -1f, 1f, { it.velocitySize }, "Links dünner, rechts breiter", applies = { it.useSpeed }) { b, v -> b.copy(velocitySize = v) },
    )),
)

internal fun MainActivity.loadCustomBrushes() {
    runCatching {
        val arr = JSONArray(prefs.getString("brushes", "[]"))
        for (i in 0 until arr.length()) customBrushes += Brush.fromJson(arr.getJSONObject(i))
        // A newer version can bring a preset with the name of an own brush: the own one gets a number, since the
        // last brush and the sizes are found by name.
        for (i in customBrushes.indices) {
            val b = customBrushes[i]
            val name = uniqueBrushName(b.name, b)
            if (name == b.name) continue
            customBrushes[i] = b.copy(name = name)
            storeCustomBrushes()
            if (prefs.getString("brush", null) == b.name) prefs.edit().putString("brush", name).apply()
        }
    }.onFailure { Log.w("YFPaint", "custom brushes unreadable", it) }
}

internal fun MainActivity.storeCustomBrushes() =
    prefs.edit().putString("brushes", JSONArray(customBrushes.map { it.toJson() }).toString()).apply()

// Brushes as grids of sample strokes, one per group (Brushes.groups, then own brushes), in a popover below the
// brush button: the groups on the left, the chosen group's brushes on the right. Tap = use it. All grids are
// built at once (hidden ones INVISIBLE, so the card keeps the height of the tallest); a grid draws its previews
// the first time it shows. Opens on the group of the current brush.
internal fun MainActivity.brushPicker(anchor: View) {
    lateinit var pop: PopupWindow
    // Phone: one column of brushes, as wide as the card leaves (popover width minus padding, group list, margins).
    val labelW = ((if (compact) 112 else 168) * dp).toInt()
    val cardW = if (compact) minOf((580 * dp).toInt(), anchor.rootView.width - (32 * dp).toInt()) - labelW - (38 * dp).toInt()
    else (184 * dp).toInt()
    val pw = cardW - (24 * dp).toInt()
    val ph = (28 * dp).toInt()
    val groups = Brushes.groups + listOfNotNull(("Eigene" to customBrushes.toList()).takeIf { customBrushes.isNotEmpty() })
    val grids = FrameLayout(this)
    val gridScroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(grids)
    }
    val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val previews = groups.map { ArrayList<Pair<ImageView, Brush>>() }
    for ((gi, group) in groups.withIndex()) {
        val grid = GridLayout(this).apply { columnCount = if (compact) 1 else 2 }
        for (b in group.second) {
            val selected = b == paintView.brush
            grid.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (9 * dp).toInt())
                background = if (selected) rounded(RAISED, 10f).apply { setStroke((2 * dp).toInt(), ACCENT) }
                else rounded(Color.TRANSPARENT, 10f, BORDER)
                foreground = highlight(10f)
                contentDescription = "Pinsel ${b.name}"
                addView(ImageView(this@brushPicker).also { previews[gi] += it to b }, LinearLayout.LayoutParams(pw, ph))
                addView(uiText(b.name, 12f, if (selected) TEXT else MUTED, medium = true).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, (6 * dp).toInt(), 0, 0)
                })
                setOnClickListener {
                    paintView.brush = b
                    paintView.eraser = false
                    paintView.onChange()
                    pop.dismiss()
                }
            }, GridLayout.LayoutParams().apply {
                width = cardW
                val m = (3 * dp).toInt()
                setMargins(m, m, m, m)
            })
        }
        grids.addView(grid)
        labels.addView(uiText(group.first, 13f, MUTED, medium = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((12 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            foreground = highlight(10f)
        }, LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt()).apply { bottomMargin = (2 * dp).toInt() })
    }
    fun show(i: Int) {
        gridScroll.scrollTo(0, 0)
        for (k in groups.indices) {
            grids.getChildAt(k).visibility = if (k == i) View.VISIBLE else View.INVISIBLE
            (labels.getChildAt(k) as TextView).apply {
                setTextColor(if (k == i) TEXT else MUTED)
                background = if (k == i) rounded(RAISED, 10f) else null
            }
        }
        for ((iv, b) in previews[i]) if (iv.drawable == null) iv.setImageBitmap(brushPreview(b, paintView.curves, pw, ph, TEXT))
    }
    for (k in groups.indices) labels.getChildAt(k).setOnClickListener { show(k) }
    val current = paintView.brush
    show(groups.indexOfFirst { g -> g.second.any { it.name == current.name && it.custom == current.custom } }.coerceAtLeast(0))
    val own = customBrushes.size
    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (12 * dp).toInt()
        setPadding(p, p, p, p)
        addView(LinearLayout(this@brushPicker).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
            addView(uiText("Pinsel", 15f, TEXT, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(uiText("${Brushes.presets.size} Vorlagen" + if (own > 0) " · $own eigene" else "", 12f, MUTED))
        })
        // Groups and grid scroll; header and buttons stay.
        addView(LinearLayout(this@brushPicker).apply {
            addView(ScrollView(this@brushPicker).apply {
                isVerticalScrollBarEnabled = false
                addView(labels)
            }, LinearLayout.LayoutParams(labelW, MATCH_PARENT).apply { marginEnd = (8 * dp).toInt() })
            addView(gridScroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(LinearLayout(this@brushPicker).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (10 * dp).toInt(), 0, 0)
            addView(uiText("Stift kalibrieren", 13f, MUTED, medium = true).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
                foreground = highlight(10f)
                setOnClickListener { pop.dismiss(); calibration() }
            }, LinearLayout.LayoutParams(WRAP_CONTENT, (40 * dp).toInt()))
            addView(Space(this@brushPicker), LinearLayout.LayoutParams(0, 0, 1f))
            addView(pill("Bearbeiten", R.drawable.ic_pencil, primary = true) { pop.dismiss(); brushEditor(paintView.brush) })
        })
    }
    pop = popover(anchor, content, 580)
}

// Editing a built-in brush saves a new own brush; editing an own brush overwrites it.
// A card: name and live preview, the settings in tabs, each tab a few boxes of sliders, buttons at the bottom. In a
// wide window name and preview (the brush in three sizes) stand left of the settings, else above them. All tab pages
// are built at once and the hidden ones are only INVISIBLE, so the card keeps the height of the tallest page.
// Stamp settings (head, flow, scatter) do nothing on a smooth line, so changing one there switches it to stamps
// (withStamps) and the change shows at once; those rows look normal. Only rows that do nothing either way
// (Param.applies false even with stamps) are dimmed, not disabled.
internal fun MainActivity.brushEditor(original: Brush) {
    var edited = original
    val dialog = Dialog(this, R.style.YF_Dialog)
    val wide = resources.configuration.screenWidthDp >= 760
    // Above the settings as wide as the card leaves (window minus card margins and padding).
    val pw = if (wide) (264 * dp).toInt() else minOf((456 * dp).toInt(), resources.displayMetrics.widthPixels - (96 * dp).toInt())
    val previews = (if (wide && resources.configuration.screenHeightDp >= 600) listOf(40, 80, 128) else listOf(80))
        .map { ImageView(this) to (it * dp).toInt() }
    val rows = ArrayList<Pair<View, (Brush) -> Boolean>>()
    // Bring each slider to the brush, after a change elsewhere (the spacing after withStamps).
    val refreshers = ArrayList<() -> Unit>()
    var syncing = false
    // Once shown it stays and only changes its text, so the card doesn't jump while a slider is being dragged.
    val smoothNote = uiText("", 12f, MUTED).apply { visibility = View.GONE }
    fun update() {
        for ((v, h) in previews) v.setImageBitmap(brushPreview(edited, paintView.curves, pw, h, TEXT))
        syncing = true
        for (r in refreshers) r()
        syncing = false
        for ((v, applies) in rows) v.alpha = if (applies(edited) || applies(withStamps(edited))) 1f else 0.45f
        if (edited.smooth) {
            smoothNote.text = "Glatte Linie (Abstand 0). Änderst du Form, Kopf, Fluss oder Streuung, malt der " +
                "Pinsel mit Abdrücken (Abstand ${(STAMP_SPACING * 100).roundToInt()} %)."
            smoothNote.visibility = View.VISIBLE
        } else smoothNote.text = "Malt jetzt mit Abdrücken (Abstand ${(edited.spacing * 100).roundToInt()} %). " +
            "Abstand 0 unter „Strich“ macht wieder eine glatte Linie."
    }
    // A changed setting that only works with stamps switches a smooth line to them.
    fun change(b: Brush, applies: (Brush) -> Boolean) {
        edited = if (!applies(b) && applies(withStamps(b))) withStamps(b) else b
        update()
    }
    fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun gap(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }

    val nameIn = EditText(this).apply {
        setText(original.name)
        setSingleLine()
        hint = "Name"
        textSize = 15f
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        background = rounded(RAISED, 10f, BORDER)
        setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
    }

    // A tip or paper from a picture: what the brush has now, and where to take a new one from.
    lateinit var tipMark: () -> Unit
    val shapeRow = ShapeSourceRow(paper = false, { edited.shape }) { s ->
        change(edited.copy(shape = s), TIPPED)
        tipMark()
    }
    val paperRow = ShapeSourceRow(paper = true, { edited.paper }) { s ->
        // A new paper shows at once: without grain it would cut nothing out.
        change(edited.copy(paper = s, grain = if (s != null && edited.grain == 0f) 0.5f else edited.grain)) { true }
    }

    // The tips as small sample strokes.
    val tipRow = LinearLayout(this).apply {
        val tiles = Tip.entries.map { tip ->
            column().apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
                foreground = highlight(10f)
                springy()
                contentDescription = "Form ${tip.label}"
                val sample = Brush("", tip = tip, spacing = if (tip == Tip.SPLATTER) 0.4f else 0.08f, followStroke = tip == Tip.BRISTLE, pressureSize = 0f)
                addView(ImageView(context).apply {
                    setImageBitmap(brushPreview(sample, Curves(), (44 * dp).toInt(), (30 * dp).toInt(), TEXT))
                }, LinearLayout.LayoutParams((44 * dp).toInt(), (30 * dp).toInt()))
                addView(uiText(tip.label, 12f, TEXT).apply { setSingleLine() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (4 * dp).toInt() })
            }
        }
        fun mark() = tiles.forEachIndexed { i, v ->
            v.isSelected = i == edited.tip.ordinal && edited.shape == null
            v.background = rounded(SURFACE, 10f).apply { if (v.isSelected) setStroke((2 * dp).toInt(), ACCENT) }
        }
        tiles.forEachIndexed { i, v ->
            v.setOnClickListener {
                change(edited.copy(tip = Tip.entries[i], shape = null), TIPPED)
                mark()
                shapeRow.refill()
            }
            addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) marginStart = (6 * dp).toInt() })
        }
        mark()
        tipMark = ::mark
    }
    rows += tipRow to TIPPED
    rows += shapeRow.view to TIPPED
    val followRow = switchRow("Winkel folgt der Strichrichtung", edited.followStroke) {
        change(edited.copy(followStroke = it), TIPPED)
    }
    rows += followRow to TIPPED

    // Name and value on one line, the hint below, then the slider. Steps of 1 % or 1°.
    fun sliderRow(p: Param) = column().apply {
        val scale = if (p.degrees) 1f else 100f
        val value = uiText("", 13f, TEXT, medium = true)
        fun show() {
            val v = p.get(edited)
            value.text = if (p.degrees) "${v.roundToInt()}°" else "${(v * 100).roundToInt()} %"
        }
        show()
        addView(LinearLayout(this@brushEditor).apply {
            addView(uiText(p.label, 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(value)
        })
        if (p.hint.isNotEmpty()) addView(uiText(p.hint, 12f, MUTED))
        val bar = modernSlider(
            max = ((p.max - p.min) * scale).roundToInt(),
            progress = ((p.get(edited) - p.min) * scale).roundToInt(),
            origin = (-p.min / (p.max - p.min)).coerceIn(0f, 1f),
            label = p.label,
        ) { if (!syncing) change(p.set(edited, p.min + it / scale), p.applies) }
        addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt()))
        refreshers += {
            show()
            bar.progress = ((p.get(edited) - p.min) * scale).roundToInt()
        }
        rows += this to p.applies
    }

    // Which pen input the brush reacts to: a switch in the title of its box under "Dynamik". Off = as if constant:
    // full pressure, an upright pen, no speed; the amounts below stay for when it's on again.
    fun inputSwitch(label: String, on: Boolean, hint: String, set: (Boolean) -> Brush) = switchRow(label, on, hint) {
        edited = set(it)
        update()
    }
    fun title(card: String) = when (card) {
        "Druck" -> inputSwitch(card, edited.usePressure, "Aus: jeder Strich wie mit vollem Druck") { edited.copy(usePressure = it) }
        "Neigung" -> inputSwitch(card, edited.useTilt, "Aus: wie mit aufrecht gehaltenem Stift") { edited.copy(useTilt = it) }
        "Tempo" -> inputSwitch(card, edited.useSpeed, "Aus: schnelle und langsame Striche gleich") { edited.copy(useSpeed = it) }
        else -> uiText(card, 12f, MUTED, medium = true)
    }

    val pages = BRUSH_PARAMS.mapIndexed { i, (_, cards) ->
        column().apply {
            if (i == 0) addView(smoothNote, gap(12))
            for ((name, params) in cards) addView(column().apply {
                background = rounded(RAISED, 14f)
                setPadding((16 * dp).toInt(), (12 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
                addView(title(name))
                if (name == "Form") {
                    addView(tipRow, gap(8))
                    addView(shapeRow.view, gap(8))
                }
                for (p in params) addView(sliderRow(p), gap(10))
                if (name == "Wirkung") addView(paperRow.view, gap(10))
                if (name == "Ausrichtung") addView(followRow, gap(4))
            }, gap(12))
        }
    }
    val scroll = ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(FrameLayout(this@brushEditor).apply { pages.forEach { addView(it) } })
    }
    fun showTab(n: Int) {
        pages.forEachIndexed { i, v -> v.visibility = if (i == n) View.VISIBLE else View.INVISIBLE }
        scroll.scrollTo(0, 0)
    }
    val tabBar = segmented(BRUSH_PARAMS.map { it.first }, 0) { showTab(it) }

    fun save() {
        val name = uniqueBrushName(nameIn.text.toString().trim().ifEmpty { "Eigener Pinsel" }, original.takeIf { it.custom })
        val saved = edited.copy(name = name, custom = true)
        val i = customBrushes.indexOf(original)
        if (original.custom && i >= 0) customBrushes[i] = saved else customBrushes += saved
        storeCustomBrushes()
        paintView.brush = saved
        paintView.eraser = false
        paintView.onChange()
    }
    fun delete() {
        customBrushes.remove(original)
        storeCustomBrushes()
        if (paintView.brush == original) paintView.brush = Brushes.presets[0]
        paintView.onChange()
    }

    val card = column().apply {
        val p = (20 * dp).toInt()
        setPadding(p, p, p, (16 * dp).toInt())
        val look = column().apply {
            addView(uiText(if (original.custom) "Pinsel bearbeiten" else "Neuer Pinsel", 18f, TEXT, medium = true))
            addView(uiText(
                if (original.custom) "Bisherige Striche behalten ihre Einstellungen."
                else "Aus der Vorlage „${original.name}“, die bleibt unverändert.",
                12f, MUTED,
            ), gap(2))
            addView(nameIn, LinearLayout.LayoutParams(MATCH_PARENT, (44 * dp).toInt()).apply { topMargin = (14 * dp).toInt() })
            addView(column().apply {
                gravity = Gravity.CENTER
                background = rounded(RAISED, 14f)
                setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
                previews.forEachIndexed { i, (v, h) ->
                    addView(v, LinearLayout.LayoutParams(pw, h).apply { if (i > 0) topMargin = (36 * dp).toInt() })
                }
            }, if (wide) LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = (12 * dp).toInt() } else gap(12))
        }
        // The pages shrink and scroll when the window is too low for the tallest one.
        val settings = column().apply {
            addView(tabBar)
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        addView(LinearLayout(this@brushEditor).apply {
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            if (wide) {
                addView(look, LinearLayout.LayoutParams((288 * dp).toInt(), MATCH_PARENT))
                addView(settings, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = (20 * dp).toInt() })
            } else {
                addView(look)
                addView(settings, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = (12 * dp).toInt() })
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(LinearLayout(this@brushEditor).apply {
            gravity = Gravity.CENTER_VERTICAL
            if (original.custom) addView(pill("Löschen", R.drawable.ic_trash, primary = false) { dialog.dismiss(); delete() }.apply {
                setTextColor(DANGER)
                compoundDrawableTintList = ColorStateList.valueOf(DANGER)
                (layoutParams as LinearLayout.LayoutParams).marginStart = 0
            })
            addView(Space(this@brushEditor), LinearLayout.LayoutParams(0, 0, 1f))
            addView(pill("Abbrechen", 0, primary = false) { dialog.dismiss() })
            addView(pill("Speichern", 0, primary = true) { dialog.dismiss(); save() })
        }, gap(12))
    }
    showTab(0)
    update()
    showCard(dialog, card, if (wide) 860 else 560)
}

// At most SHAPE_SOURCE_SIDE on the long side: shapes are tiny, the rest would only cost memory and time.
internal fun MainActivity.scaledForShape(b: Bitmap): Bitmap {
    val s = minOf(1f, SHAPE_SOURCE_SIDE.toFloat() / maxOf(b.width, b.height))
    if (s >= 1f) return b
    return Bitmap.createScaledBitmap(b, maxOf(1, (b.width * s).roundToInt()), maxOf(1, (b.height * s).roundToInt()), true)
}

// A shape for its button: ink in the text color on transparent.
internal fun MainActivity.shapeThumb(s: BrushShape): Bitmap {
    val px = IntArray(s.w * s.h) { ((s.alpha[it].toInt() and 255) shl 24) or (TEXT and 0xFFFFFF) }
    return Bitmap.createBitmap(px, s.w, s.h, Bitmap.Config.ARGB_8888)
}

internal fun MainActivity.uniqueBrushName(name: String, except: Brush?): String {
    val taken = (Brushes.presets + customBrushes).filter { it !== except }.map { it.name }.toSet()
    if (name !in taken) return name
    var n = 2
    while ("$name $n" in taken) n++
    return "$name $n"
}

// Pen response curves for all brushes: pressure, tilt and speed.
internal fun MainActivity.calibration() {
    var cv = paintView.curves
    val pw = (300 * dp).toInt()
    val ph = (64 * dp).toInt()
    val preview = ImageView(this)
    fun update() = preview.setImageBitmap(brushPreview(paintView.brush, cv, pw, ph, TEXT))
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(FrameLayout(this).apply {
        background = rounded(RAISED, 12f, BORDER)
        setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
        addView(preview, FrameLayout.LayoutParams(pw, ph, Gravity.CENTER))
    }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    listOf<Triple<String, (Curves) -> Float, (Curves, Float) -> Curves>>(
        Triple("Druck", { it.pressure }, { c, g -> c.copy(pressure = g) }),
        Triple("Neigung", { it.tilt }, { c, g -> c.copy(tilt = g) }),
        Triple("Tempo", { it.velocity }, { c, g -> c.copy(velocity = g) }),
    ).forEach { (label, get, set) ->
        box.addView(uiText(label, 14f, TEXT, medium = true).apply { setPadding(0, (12 * dp).toInt(), 0, (2 * dp).toInt()) })
        box.addView(modernSlider(max = 100, progress = progressOf(get(cv)), origin = 0.5f, label = label) {
            cv = set(cv, gammaOf(it)); update()
        })
    }
    update()
    cardDialog(
        title = "Stift-Kalibrierung",
        subtitle = "Mitte = gleichmäßig · links empfindlicher · rechts erst bei mehr Druck/Tempo",
        body = box,
        widthDp = 420,
    ) {
        paintView.curves = cv
        true
    }
}

// Settings for fill, clone stamp, shapes and liquify (smoothing is per brush, in the brush editor).
internal fun MainActivity.toolOptions() {
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun slider(label: String, value: Float, text: (Float) -> String = { "${(it * 100).roundToInt()}${Typography.nbsp}%" }, set: (Float) -> Unit) {
        val valText = uiText("", 13f, TEXT, medium = true).apply {
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
        }
        fun show(v: Float) { valText.text = text(v) }
        show(value)
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, 0)
            addView(uiText(label, 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(valText, LinearLayout.LayoutParams((56 * dp).toInt(), WRAP_CONTENT))
        })
        box.addView(modernSlider(max = 100, progress = (value * 100).roundToInt(), label = label) {
            show(it / 100f); set(it / 100f)
        })
    }
    fun gap(v: View) = v.apply { setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt()) }
    slider("Füllen & Zauberstab · Toleranz", paintView.fillTolerance) { paintView.fillTolerance = it }
    slider("Füllen & Zauberstab · Lücken schließen", paintView.fillGap / MAX_FILL_GAP.toFloat(), {
        val px = (it * MAX_FILL_GAP).roundToInt()
        if (px == 0) "Aus" else "$px${Typography.nbsp}px"
    }) { paintView.fillGap = (it * MAX_FILL_GAP).roundToInt() }
    box.addView(gap(switchRow("Bild als Ganzes füllen", paintView.fillAll, "Liest alle sichtbaren Ebenen (Füllen, Zauberstab, Farbbereich), außer eine Ebene ist als Referenz markiert") { paintView.fillAll = it }))
    box.addView(gap(switchRow("Klonstempel · Alle Ebenen", paintView.cloneAll, "Liest alle sichtbaren Ebenen statt nur die aktive") { paintView.cloneAll = it }))
    box.addView(gap(switchRow("Klonstempel · Abstand behalten", paintView.cloneAligned, "Aus: jeder Strich beginnt wieder an der Quelle") { paintView.cloneAligned = it }))
    box.addView(gap(switchRow("Rechteck und Ellipse gefüllt", paintView.shapeFill) { paintView.shapeFill = it }))
    box.addView(uiText("Verflüssigen (Größe = Pinselgröße)", 13f, MUTED, medium = true).apply {
        setPadding(0, (12 * dp).toInt(), 0, (6 * dp).toInt())
    })
    box.addView(segmented(LiquifyMode.entries.map { it.label }, paintView.liquifyMode.ordinal) {
        paintView.liquifyMode = LiquifyMode.entries[it]
    })
    slider("Verflüssigen · Stärke", paintView.liquifyStrength) { paintView.liquifyStrength = it.coerceAtLeast(0.05f) }
    box.addView(uiText(
        "Tipp: Am Ende eines Strichs den Stift kurz ruhig halten macht eine gerade Linie, Ellipse oder ein Rechteck daraus.",
        12f, MUTED,
    ).apply { setPadding(0, (10 * dp).toInt(), 0, 0) })
    cardDialog(title = "Werkzeug-Optionen", body = box, widthDp = 440, okLabel = "Fertig", cancelLabel = null)
}

// Number of segments for radial and kaleidoscope symmetry.
internal fun MainActivity.askSegments(type: SymType) {
    val label = uiText("${paintView.symN} Segmente", 15f, TEXT, medium = true).apply {
        fontFeatureSettings = "tnum"
    }
    val bar = modernSlider(min = 2, max = 16, progress = paintView.symN, label = "Segmente") {
        label.text = "$it Segmente"
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = (6 * dp).toInt() })
        addView(bar)
    }
    cardDialog(title = type.label, body = box, widthDp = 360, scrollable = false) {
        paintView.symN = bar.progress
        paintView.symType = type
        paintView.onChange()
        true
    }
}

// Every brush, and the eraser, keeps its own size and opacity: when the current one changes, the values it had
// last come back (a brush without any keeps the current ones).
internal fun MainActivity.followBrush() {
    val key = if (paintView.erasingActive) ERASER_SIZE_KEY else paintView.brush.name
    if (key == sizeKey) return
    brushSizes[sizeKey] = paintView.size
    brushOpacities[sizeKey] = paintView.opacity
    sizeKey = key
    brushSizes[key]?.let { paintView.size = it }
    brushOpacities[key]?.let { paintView.opacity = it }
    prefs.edit()
        .putString("brushSizes", JSONObject(brushSizes as Map<*, *>).toString())
        .putString("brushOpacities", JSONObject(brushOpacities as Map<*, *>).toString())
        .apply()
}
