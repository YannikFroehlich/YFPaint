package de.yf.paint

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Space
import android.widget.Switch
import android.widget.TextView
import kotlin.math.roundToInt
import org.json.JSONArray

// Color dialog, swatches, palettes and gradients.

internal fun MainActivity.storeGradients() {
    prefs.edit().apply {
        putString("customGradients", Gradients.encodeCustom(customGradients))
        val spec = paintView.gradientSpec
        if (spec != null) putString("gradientSpec", Gradients.encodeSpecJson(spec).toString())
        else remove("gradientSpec")
    }.apply()
}

// Small horizontal gradient strip preview (for menu tiles and preset buttons).
internal fun MainActivity.gradientPreview(spec: GradSpec?, activeColor: Int = paintView.color, wDp: Int = 56, hDp: Int = 26): Bitmap {
    val w = (wDp * dp).toInt().coerceAtLeast(16)
    val h = (hDp * dp).toInt().coerceAtLeast(10)
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        val cell = (5 * dp).toInt().coerceAtLeast(3)
        val p = Paint()
        var y = 0
        var row = 0
        while (y < h) {
            var x = 0
            var col = row and 1
            while (x < w) {
                p.color = if ((col and 1) == 0) 0x33888888 else 0x18FFFFFF
                c.drawRect(x.toFloat(), y.toFloat(), (x + cell).toFloat(), (y + cell).toFloat(), p)
                x += cell; col++
            }
            y += cell; row++
        }
        val colors = spec?.colorsArray() ?: intArrayOf(activeColor, activeColor and 0x00FFFFFF)
        val pos = spec?.positionsArray()
        p.shader = LinearGradient(0f, 0f, w.toFloat(), 0f, colors, pos, Shader.TileMode.CLAMP)
        p.color = Color.WHITE
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
    }
}

internal fun MainActivity.gradientToolDialog() {
    val pv = paintView
    gradientEditorDialog(
        title = "Verlauf wählen",
        initial = pv.gradientSpec,
        allowColorFade = true,
        previewWhole = null,
    ) { picked ->
        pv.gradientSpec = picked
        storeGradients()
        if (!pv.tool.gradient) pv.tool = Tool.LINEAR
        pv.cancelSelect()
        pv.onChange()
    }
}

internal fun MainActivity.gradientMapDialog(whole: Boolean, start: GradSpec, onOk: (GradSpec) -> Unit) {
    gradientEditorDialog(
        title = "Verlaufsumsetzung",
        initial = start,
        allowColorFade = false,
        previewWhole = whole,
    ) { picked ->
        if (picked != null) onOk(picked)
    }
}

// Modern multi-stop gradient editor used both for the gradient tool (with optional color->transparent mode)
// and for Gradient Map (with live filtered preview of the layer or whole canvas).
internal fun MainActivity.gradientEditorDialog(
    title: String,
    initial: GradSpec?,
    allowColorFade: Boolean,
    previewWhole: Boolean?,
    onOk: (GradSpec?) -> Unit,
) {
    val opaqueOnly = previewWhole != null
    var colorFade = allowColorFade && initial == null
    val startSpec = (initial ?: Gradients.PRESETS[0].spec).normalized.map { st ->
        if (opaqueOnly) st.copy(color = st.color or 0xFF000000.toInt()) else st
    }

    val bar = GradientBar(this, dp, BORDER, ACCENT, opaqueOnly).apply {
        stops = startSpec.toMutableList()
        selected = 0
    }

    val previewSrc = previewWhole?.let { paintView.previewSource(it, (300 * dp).toInt()) }
    val previewView = previewSrc?.let {
        ImageView(this).apply {
            adjustViewBounds = true
            background = rounded(if (previewWhole == true) RAISED else paintView.paper, 10f, BORDER)
            clipToOutline = true
        }
    }

    val stopColorChip = View(this).apply {
        background = rounded(bar.stops[0].color or 0xFF000000.toInt(), 8f, BORDER)
        contentDescription = "Stop-Farbe wählen"
    }
    val stopPosLabel = uiText("", 13f, MUTED, medium = true).apply { fontFeatureSettings = "tnum" }
    val alphaLabel = uiText("", 13f, TEXT, medium = true).apply {
        gravity = Gravity.END
        fontFeatureSettings = "tnum"
    }
    var syncingAlpha = false
    val alphaSlider = modernSlider(max = 100, progress = 100, label = "Stop-Deckkraft") { p ->
        if (!syncingAlpha && bar.selected in bar.stops.indices) {
            val st = bar.stops[bar.selected]
            val a = (p * 255 / 100f).roundToInt().coerceIn(0, 255)
            bar.stops[bar.selected] = st.copy(color = (a shl 24) or (st.color and 0x00FFFFFF))
            alphaLabel.text = "$p${Typography.nbsp}%"
            bar.invalidate()
        }
    }
    val deleteStopBtn = iconButton(R.drawable.ic_trash, "Stop löschen", 36) {}
    val reverseBtn = iconButton(R.drawable.ic_swap, "Verlauf umkehren", 36) {}
    val savePresetBtn = iconButton(R.drawable.ic_plus, "Als Vorlage speichern", 36) {}

    fun currentSpec(): GradSpec = GradSpec(bar.stops.map { st ->
        if (opaqueOnly) st.copy(color = st.color or 0xFF000000.toInt()) else st
    })

    fun updatePreview() {
        val src = previewSrc ?: return
        val pv = previewView ?: return
        val lut = Gradients.buildLut256(currentSpec())
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        Filters.applyColorLut(out, lut)
        pv.setImageBitmap(out)
    }

    fun syncStopUi() {
        val idx = bar.selected.coerceIn(0, bar.stops.lastIndex)
        bar.selected = idx
        val st = bar.stops[idx]
        stopColorChip.background = rounded(st.color or 0xFF000000.toInt(), 8f, BORDER)
        stopPosLabel.text = "Stop ${idx + 1}/${bar.stops.size} · ${(st.pos * 100).roundToInt()}${Typography.nbsp}%"
        deleteStopBtn.isEnabled = bar.stops.size > 2
        deleteStopBtn.alpha = if (bar.stops.size > 2) 1f else 0.35f
        if (!opaqueOnly) {
            val pct = ((st.color ushr 24) * 100 / 255f).roundToInt().coerceIn(0, 100)
            syncingAlpha = true
            alphaSlider.progress = pct
            alphaLabel.text = "$pct${Typography.nbsp}%"
            syncingAlpha = false
        }
        updatePreview()
    }

    fun pickSelectedColor(anchor: View) {
        val idx = bar.selected.takeIf { it in bar.stops.indices } ?: return
        val st = bar.stops[idx]
        val keepAlpha = if (opaqueOnly) 0xFF000000.toInt() else (st.color and 0xFF000000.toInt())
        pickColor(anchor, st.color or 0xFF000000.toInt()) { c ->
            bar.stops[idx] = bar.stops[idx].copy(color = keepAlpha or (c and 0x00FFFFFF))
            bar.invalidate()
            syncStopUi()
        }
    }

    val presetGrid = GridLayout(this).apply { columnCount = 2 }
    val editorSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    var fadeSwitch: Switch? = null
    fun syncModeVisibility() {
        editorSection.alpha = if (colorFade) 0.45f else 1f
        fadeSwitch?.let { if (it.isChecked != colorFade) it.isChecked = colorFade }
    }

    bar.onChanged = {
        if (colorFade) {
            colorFade = false
            syncModeVisibility()
        }
        syncStopUi()
    }
    bar.onPickColor = { pickSelectedColor(stopColorChip) }
    stopColorChip.setOnClickListener { pickSelectedColor(it) }
    deleteStopBtn.setOnClickListener {
        if (bar.stops.size > 2 && bar.selected in bar.stops.indices) {
            bar.stops.removeAt(bar.selected)
            bar.selected = bar.selected.coerceAtMost(bar.stops.lastIndex)
            bar.invalidate()
            syncStopUi()
        }
    }
    reverseBtn.setOnClickListener {
        bar.stops = currentSpec().reversed().normalized.toMutableList()
        bar.selected = bar.selected.coerceIn(0, bar.stops.lastIndex)
        bar.invalidate()
        syncStopUi()
    }

    lateinit var fillPresets: () -> Unit
    fillPresets = {
        presetGrid.removeAllViews()
        val all = Gradients.PRESETS + customGradients
        val pad = (4 * dp).toInt()
        for (g in all) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(RAISED, 10f, BORDER)
                foreground = highlight(10f)
                springy(0.96f)
                val p = (6 * dp).toInt()
                setPadding(p, p, p, p)
                addView(ImageView(this@gradientEditorDialog).apply {
                    setImageBitmap(gradientPreview(g.spec, wDp = 140, hDp = 22))
                    scaleType = ImageView.ScaleType.FIT_XY
                    background = rounded(Color.TRANSPARENT, 6f)
                    clipToOutline = true
                }, LinearLayout.LayoutParams(MATCH_PARENT, (22 * dp).toInt()))
                addView(uiText(g.name, 12f, TEXT, medium = true).apply {
                    setSingleLine()
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding((2 * dp).toInt(), (4 * dp).toInt(), 0, 0)
                })
                setOnClickListener {
                    colorFade = false
                    bar.stops = g.spec.normalized.map { st ->
                        if (opaqueOnly) st.copy(color = st.color or 0xFF000000.toInt()) else st
                    }.toMutableList()
                    bar.selected = 0
                    bar.invalidate()
                    syncModeVisibility()
                    syncStopUi()
                }
                if (g.custom) {
                    setOnLongClickListener {
                        confirmCard("Vorlage löschen", "Verlauf „${g.name}“ löschen?", "Löschen") {
                            customGradients.remove(g)
                            storeGradients()
                            fillPresets()
                        }
                        true
                    }
                }
            }
            presetGrid.addView(card, GridLayout.LayoutParams().apply {
                width = 0
                height = WRAP_CONTENT
                columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                setMargins(pad, pad, pad, pad)
            })
        }
    }

    savePresetBtn.setOnClickListener {
        promptCard("Verlauf speichern", hint = "Name der Vorlage") { name ->
            customGradients += NamedGradient(name, currentSpec(), custom = true)
            storeGradients()
            fillPresets()
            note("Verlauf „$name“ gespeichert")
        }
    }

    val stopControls = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(stopColorChip, LinearLayout.LayoutParams((36 * dp).toInt(), (28 * dp).toInt()))
        addView(stopPosLabel, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = (10 * dp).toInt() })
        addView(reverseBtn)
        addView(savePresetBtn)
        addView(deleteStopBtn)
    }
    editorSection.apply {
        addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(uiText("Tippen fügt Stop hinzu · Ziehen verschiebt · Gewählten Stop tippen für Farbe", 11f, MUTED).apply {
            setPadding(0, (2 * dp).toInt(), 0, (8 * dp).toInt())
        })
        addView(stopControls)
        if (!opaqueOnly) {
            addView(LinearLayout(this@gradientEditorDialog).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, 0)
                addView(uiText("Stop-Deckkraft", 13f, MUTED), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(alphaLabel, LinearLayout.LayoutParams((52 * dp).toInt(), WRAP_CONTENT))
            })
            addView(alphaSlider, LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt()))
        }
    }

    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    previewView?.let { pv ->
        box.addView(pv, LinearLayout.LayoutParams(previewSrc!!.width, previewSrc.height).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = (10 * dp).toInt()
        })
    }
    if (allowColorFade) {
        val fadeRow = switchRow("Aktuelle Farbe → Transparent", colorFade, "Aus: mehrfarbiger Verlauf unten") { on ->
            colorFade = on
            syncModeVisibility()
        }.apply { setPadding(0, 0, 0, (10 * dp).toInt()) }
        fadeSwitch = fadeRow.getChildAt(1) as? Switch
        box.addView(fadeRow)
    }
    box.addView(editorSection)
    box.addView(uiText("Vorlagen (eigene lange drücken zum Löschen)", 12f, MUTED).apply {
        setPadding(0, (12 * dp).toInt(), 0, (4 * dp).toInt())
    })
    box.addView(presetGrid)

    fillPresets()
    syncModeVisibility()
    syncStopUi()

    cardDialog(title = title, body = box, widthDp = 420) {
        onOk(if (colorFade) null else currentSpec())
        true
    }
}

// Toolbar swatches = the first palette colors.
internal fun MainActivity.refreshSwatches() {
    swatchBar.removeAllViews()
    for (c in palette.take(TOOLBAR_SWATCHES)) swatchBar.addView(View(this).apply {
        setSwatch(this, c, false)
        springy()
        contentDescription = "Farbe #%06X".format(c and 0xFFFFFF)
        setOnClickListener { paintView.color = c; paintView.eraser = false; paintView.onChange() }
    }, LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()).apply {
        topMargin = (4 * dp).toInt()
        bottomMargin = (4 * dp).toInt()
    })
}

internal fun MainActivity.storePalette() {
    prefs.edit()
        .putString("palettes", Palettes.encode(palettes))
        .putInt("activePalette", activePalette)
        .putString("palette", JSONArray(palette).toString())
        .apply()
    refreshSwatches()
    paintView.onChange()
}

// Small horizontal strip showing a palette's colors for its tile in the palette menu.
internal fun MainActivity.palettePreview(colors: List<Int>): Bitmap {
    val w = (48 * dp).toInt().coerceAtLeast(16)
    val h = (24 * dp).toInt().coerceAtLeast(8)
    return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        val shown = colors.take(6)
        if (shown.isEmpty()) {
            c.drawColor(RAISED)
        } else {
            val sw = w.toFloat() / shown.size
            val p = Paint()
            shown.forEachIndexed { i, col ->
                p.color = col or 0xFF000000.toInt()
                c.drawRect(i * sw, 0f, (i + 1) * sw + 0.5f, h.toFloat(), p)
            }
        }
    }
}

// Extracts up to 8 representative colors from a bitmap into a new named palette and selects it.
internal fun MainActivity.extractPaletteFrom(src: Bitmap, baseName: String, after: () -> Unit) {
    val s = minOf(1f, 64f / maxOf(src.width, src.height))
    val w = maxOf(1, (src.width * s).roundToInt())
    val h = maxOf(1, (src.height * s).roundToInt())
    val small = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
    val px = IntArray(w * h)
    small.getPixels(px, 0, w, 0, 0, w, h)
    if (small !== src) small.recycle()
    val colors = Palettes.extractFromPixels(px, count = 8)
    if (colors.isEmpty()) {
        note("Keine Farben zum Extrahieren gefunden")
        return
    }
    var name = baseName
    var n = 2
    while (palettes.any { it.name == name }) name = "$baseName ${n++}"
    palettes += NamedPalette(name, colors.toMutableList())
    activePalette = palettes.lastIndex
    storePalette()
    after()
    note("Palette „$name“ erstellt (${colors.size} Farben)")
}

// Recent colors in the rail, above the palette: up to RECENT_SHOWN that aren't toolbar swatches already, with a
// divider below. Painting moves a color to the top; picking one doesn't reorder them. The current one gets the ring.
// Swatches of colors that stay are kept (tag = color), so the bar's layout transition fades in only the new one and
// slides the others down.
internal fun MainActivity.refreshRecent() {
    val toolbar = palette.take(TOOLBAR_SWATCHES)
    val shown = recentColors.filter { it !in toolbar }.take(RECENT_SHOWN)
    if (shown != recentShown) {
        recentShown = shown
        shown.forEachIndexed { i, c ->
            if (recentBar.getChildAt(i)?.tag == c) return@forEachIndexed
            (0 until recentBar.childCount).map { recentBar.getChildAt(it) }.find { it.tag == c }?.let { recentBar.removeView(it) }
            recentBar.addView(View(this).apply {
                tag = c
                contentDescription = "Zuletzt benutzt: #%06X".format(c and 0xFFFFFF)
                tooltipText = "Zuletzt benutzt"
                springy()
                setOnClickListener { paintView.color = c; paintView.eraser = false; paintView.onChange() }
            }, i, LinearLayout.LayoutParams((22 * dp).toInt(), (22 * dp).toInt()).apply {
                topMargin = (4 * dp).toInt()
                bottomMargin = (4 * dp).toInt()
            })
        }
        while (recentBar.childCount > shown.size) recentBar.removeViewAt(shown.size)
        recentDivider.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
    }
    shown.forEachIndexed { i, c -> setSwatch(recentBar.getChildAt(i), c, !paintView.erasingActive && c == paintView.color) }
}

// Color wheel (hue, saturation), brightness, old and new color, hex field and the palette, in a popover at its
// button. Every change applies at once (onPick); "Alt" goes back to the color it started with.
// Palette: tap = take the color, long press = remove it, + = add the current color.
internal fun MainActivity.pickColor(anchor: View, start: Int, beside: Boolean = false, onPick: (Int) -> Unit) {
    val wheel = ColorWheel(this)
    Color.colorToHSV(start, wheel.hsv)
    fun onColor(c: Int) = if (Color.luminance(c) > 0.5f) Color.BLACK else Color.WHITE
    fun colorLabel(label: String, c: Int) = uiText(label, 11f, onColor(c), medium = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding((10 * dp).toInt(), 0, 0, 0)
        setBackgroundColor(c)
    }
    val old = colorLabel("Alt", start)
    val new = colorLabel("Neu", start)
    val hex = EditText(this).apply {
        setSingleLine()
        hint = "#RRGGBB"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        textSize = 13f
        setTextColor(TEXT)
        background = rounded(RAISED, 8f, BORDER)
        setPadding((10 * dp).toInt(), 0, (10 * dp).toInt(), 0)
    }
    val valueLabel = uiText("", 12f, MUTED)
    val value = modernSlider(
        max = 100,
        progress = (wheel.hsv[2] * 100).roundToInt(),
        label = "Helligkeit",
        gradStart = Color.BLACK,
        gradEnd = Color.HSVToColor(floatArrayOf(wheel.hsv[0], wheel.hsv[1], 1f)),
    )
    val valueTrack = value.progressDrawable as SliderTrack
    val paletteGrid = GridLayout(this).apply { columnCount = 8 }
    val harmonyRow = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, (4 * dp).toInt(), 0, 0)
    }
    val paletteBtn = uiText("", 13f, TEXT, medium = true).apply {
        gravity = Gravity.CENTER_VERTICAL
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.END
        background = rounded(RAISED, 8f, BORDER)
        foreground = highlight(8f)
        springy(0.95f)
        setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_chevron_down, 0)
        compoundDrawablePadding = (4 * dp).toInt()
        compoundDrawableTintList = ColorStateList.valueOf(MUTED)
        setPadding((10 * dp).toInt(), (5 * dp).toInt(), (6 * dp).toInt(), (5 * dp).toInt())
    }
    var syncing = false
    var applied = start
    fun color() = Color.HSVToColor(wheel.hsv)
    lateinit var fillHarmony: () -> Unit
    lateinit var fillPalette: () -> Unit
    // Shows the color everywhere except in the view it came from, and applies it.
    fun show(fromHex: Boolean = false) {
        val c = color()
        new.setBackgroundColor(c)
        new.setTextColor(onColor(c))
        wheel.invalidate()
        valueTrack.setGradient(Color.BLACK, Color.HSVToColor(floatArrayOf(wheel.hsv[0], wheel.hsv[1], 1f)))
        syncing = true
        value.progress = (wheel.hsv[2] * 100).roundToInt()
        valueLabel.text = "Helligkeit · ${value.progress} %"
        if (!fromHex) hex.setText("#%06X".format(c and 0xFFFFFF))
        syncing = false
        fillHarmony()
        if (c != applied) {
            applied = c
            onPick(c)
        }
    }
    fun set(c: Int) {
        Color.colorToHSV(c, wheel.hsv)
        show()
    }
    wheel.onPick = { show() }
    value.onChange {
        if (!syncing) {
            wheel.hsv[2] = it / 100f
            show()
        }
    }
    hex.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (syncing) return
            val t = s.toString().trim().removePrefix("#")
            val c = t.takeIf { it.length == 6 }?.toIntOrNull(16) ?: return
            Color.colorToHSV(c or 0xFF000000.toInt(), wheel.hsv)
            show(fromHex = true)
        }
    })
    old.setOnClickListener { set(start) }
    fun cell() = GridLayout.LayoutParams().apply {
        width = (26 * dp).toInt()
        height = (26 * dp).toInt()
        val m = (3 * dp).toInt()
        setMargins(m, m, m, m)
    }
    fun plusSwatch(desc: String, onClick: () -> Unit) = ImageView(this).apply {
        setImageResource(R.drawable.ic_plus)
        imageTintList = ColorStateList.valueOf(MUTED)
        scaleType = ImageView.ScaleType.CENTER
        scaleX = 0.7f
        scaleY = 0.7f
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setStroke(dp.toInt().coerceAtLeast(1), MUTED, 3 * dp, 3 * dp)
        }
        contentDescription = desc
        setOnClickListener { onClick() }
    }
    fillHarmony = {
        harmonyRow.removeAllViews()
        val cur = color()
        val hs = Palettes.harmony(cur, harmonyKind)
        for (hc in hs) harmonyRow.addView(View(this).apply {
            setSwatch(this, hc, hc == cur)
            springy()
            contentDescription = "Harmonie #%06X".format(hc and 0xFFFFFF)
            setOnClickListener { set(hc) }
        }, LinearLayout.LayoutParams((28 * dp).toInt(), (28 * dp).toInt()).apply { marginEnd = (8 * dp).toInt() })
        harmonyRow.addView(Space(this), LinearLayout.LayoutParams(0, 0, 1f))
        harmonyRow.addView(plusSwatch("Harmonie in Palette übernehmen") {
            var added = 0
            for (hc in hs) if (hc !in palette) { palette += hc; added++ }
            if (added > 0) {
                storePalette()
                fillPalette()
                note("$added Harmonie-Farben übernommen")
            }
        }, LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()))
    }
    fillPalette = {
        paletteBtn.text = palettes[activePalette].name
        paletteGrid.removeAllViews()
        for (c in palette) paletteGrid.addView(View(this).apply {
            setSwatch(this, c, false)
            springy()
            contentDescription = "Farbe #%06X".format(c and 0xFFFFFF)
            setOnClickListener { set(c) }
            setOnLongClickListener {
                palette.remove(c)
                storePalette()
                fillPalette()
                true
            }
        }, cell())
        paletteGrid.addView(plusSwatch("Aktuelle Farbe zur Palette hinzufügen") {
            val c = color()
            if (c !in palette) {
                palette += c
                storePalette()
                fillPalette()
            }
        }, cell())
    }
    paletteBtn.setOnClickListener { v ->
        gridMenu(v, listOf(
            "Paletten" to palettes.mapIndexed { idx, p ->
                Tile(p.name, picture = palettePreview(p.colors), selected = idx == activePalette) {
                    activePalette = idx
                    storePalette()
                    fillPalette()
                }
            },
            "Verwalten" to listOfNotNull(
                Tile("Neue Palette", R.drawable.ic_plus) {
                    promptCard("Neue Palette", hint = "Name") { entered ->
                        palettes += NamedPalette(entered, mutableListOf(color()))
                        activePalette = palettes.lastIndex
                        storePalette()
                        fillPalette()
                    }
                },
                Tile("Aus Bild", R.drawable.ic_image) {
                    val b = paintView.preview(64)
                    extractPaletteFrom(b, nameOf(currentId)?.take(24) ?: "Bild") { fillPalette() }
                    b.recycle()
                },
                refBitmap?.takeIf { refView.visibility == View.VISIBLE }?.let { rb ->
                    Tile("Aus Referenz", R.drawable.ic_guides) {
                        extractPaletteFrom(rb, "Referenz") { fillPalette() }
                    }
                },
                Tile("Umbenennen", R.drawable.ic_pencil) {
                    promptCard("Palette umbenennen", initial = palettes[activePalette].name) { entered ->
                        palettes[activePalette].name = entered
                        storePalette()
                        fillPalette()
                    }
                },
                Tile("Löschen", R.drawable.ic_trash, danger = true) {
                    val delName = palettes[activePalette].name
                    confirmCard("Palette löschen", "Palette „$delName“ endgültig löschen?", "Löschen") {
                        palettes.removeAt(activePalette)
                        activePalette = activePalette.coerceAtMost(palettes.lastIndex)
                        storePalette()
                        fillPalette()
                    }
                }.takeIf { palettes.size > 1 },
            ),
        ))
    }
    val harmonyChips = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    val chipViews = ArrayList<TextView>(HarmonyKind.entries.size)
    fun syncHarmonyChips() {
        chipViews.forEachIndexed { idx, tv ->
            val sel = HarmonyKind.entries[idx] == harmonyKind
            tv.background = if (sel) rounded(ACCENT, 8f) else rounded(RAISED, 8f, BORDER)
            tv.setTextColor(if (sel) ON_ACCENT else TEXT)
        }
    }
    HarmonyKind.entries.forEach { hk ->
        val tv = uiText(hk.shortLabel, 11f, TEXT, medium = true).apply {
            setPadding((8 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt(), (4 * dp).toInt())
            springy(0.95f)
            setOnClickListener {
                harmonyKind = hk
                prefs.edit().putString("harmonyKind", hk.name).apply()
                syncHarmonyChips()
                fillHarmony()
            }
        }
        chipViews += tv
        harmonyChips.addView(tv, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = (5 * dp).toInt() })
    }
    syncHarmonyChips()
    fillPalette()
    show()
    fun gapAbove(px: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = px }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (14 * dp).toInt()
        setPadding(p, p, p, p)
        addView(LinearLayout(this@pickColor).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(uiText("Farbe", 15f, TEXT, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(uiText("Hex", 12f, MUTED).apply { setPadding(0, 0, (8 * dp).toInt(), 0) })
            addView(hex, LinearLayout.LayoutParams((96 * dp).toInt(), (32 * dp).toInt()))
        })
        addView(wheel, LinearLayout.LayoutParams((232 * dp).toInt(), (232 * dp).toInt()).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = (14 * dp).toInt()
        })
        addView(valueLabel, gapAbove((12 * dp).toInt()))
        addView(value, LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt()))
        // Old color left, new right; tap the old one to go back to it.
        addView(LinearLayout(this@pickColor).apply {
            background = rounded(Color.TRANSPARENT, 8f)
            clipToOutline = true
            addView(old, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(new, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }, LinearLayout.LayoutParams(MATCH_PARENT, (30 * dp).toInt()).apply { topMargin = (10 * dp).toInt() })
        addView(uiText("Farbharmonie", 12f, MUTED), gapAbove((12 * dp).toInt()))
        addView(HorizontalScrollView(this@pickColor).apply {
            isHorizontalScrollBarEnabled = false
            addView(harmonyChips)
        }, gapAbove((5 * dp).toInt()))
        addView(harmonyRow, gapAbove((6 * dp).toInt()))
        addView(LinearLayout(this@pickColor).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(paletteBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(uiText("lange drücken entfernt", 11f, MUTED).apply {
                gravity = Gravity.END
                setPadding((8 * dp).toInt(), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }, gapAbove((12 * dp).toInt()))
        addView(paletteGrid, gapAbove((6 * dp).toInt()))
    }
    popover(anchor, ScrollView(this).apply {
        isVerticalScrollBarEnabled = false
        addView(box)
    }, 312, beside)
}
