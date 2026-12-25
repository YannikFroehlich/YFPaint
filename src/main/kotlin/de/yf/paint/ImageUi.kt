package de.yf.paint

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.io.File
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread
import kotlin.math.roundToInt

// Menus and dialogs that work on the picture: new picture, selection, canvas, filters, text and imported images.

internal fun MainActivity.availableFonts(): List<Pair<String, String>> {
    val custom = fontsDir.listFiles { f ->
        f.isFile && (f.name.endsWith(".ttf", ignoreCase = true) || f.name.endsWith(".otf", ignoreCase = true))
    }?.sortedBy { it.name.lowercase() }?.map { f ->
        f.nameWithoutExtension.replace('_', ' ').take(18) to "file:${f.name}"
    }.orEmpty()
    return FONTS + custom
}

internal fun MainActivity.resolveTypeface(family: String, bold: Boolean, italic: Boolean): Typeface {
    val style = textStyle(bold, italic)
    if (family.startsWith("file:")) {
        val file = File(fontsDir, family.removePrefix("file:"))
        if (file.isFile) {
            runCatching { return Typeface.create(Typeface.createFromFile(file), style) }
        }
        return Typeface.create("sans-serif", style)
    }
    return Typeface.create(family, style)
}

internal fun MainActivity.copyToSystem(b: Bitmap) {
    thread {
        val ok = runCatching { clipFile.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }.isSuccess
        runOnUiThread { if (ok) clipboard.setPrimaryClip(ClipData.newUri(contentResolver, "YFPaint", clipUri)) }
    }
}

internal fun MainActivity.clipHasImage() = clipboard.primaryClipDescription?.hasMimeType("image/*") == true

// Our own copy goes back where it was copied from; a picture another app copied is imported like a file.
internal fun MainActivity.pasteClip() {
    val uri = clipboard.primaryClip?.takeIf { it.description.hasMimeType("image/*") }?.getItemAt(0)?.uri
    if (uri == null || (uri == clipUri && paintView.hasClipboard)) return paintView.paste()
    importImage(uri, "Eingefügt")
}

// Canvas size (presets or custom) and paper color. Replaces the current picture.
internal fun MainActivity.newPictureDialog() {
    val dialog = Dialog(this, R.style.YF_Dialog)
    val screenW = paintView.width.coerceAtLeast(16)
    val screenH = paintView.height.coerceAtLeast(16)
    data class CanvasPreset(val title: String, val w: Int, val h: Int, val kind: String)
    val presets = listOf(
        CanvasPreset("Bildschirm", screenW, screenH, "screen"),
        CanvasPreset("Quadrat", 2048, 2048, "square"),
        CanvasPreset("A4 hoch", 2480, 3508, "paper"),
        CanvasPreset("A4 quer", 3508, 2480, "paper"),
        CanvasPreset("Full HD", 1920, 1080, "HD"),
        CanvasPreset("4K", 3840, 2160, "4K"),
    )
    val paperPresets = listOf(
        "Weiß" to 0xFFFFFFFF.toInt(),
        "Creme" to 0xFFFAF6EE.toInt(),
        "Hellgrau" to 0xFFE8E6E1.toInt(),
        "Kraftpapier" to 0xFFD6C5A9.toInt(),
        "Grau" to 0xFF4A4D52.toInt(),
        "Anthrazit" to 0xFF1E2024.toInt(),
        "Schwarz" to 0xFF000000.toInt(),
    )
    var paper = paintView.paper
    var syncingInputs = false
    var selectedPreset = 0

    fun gap(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }
    fun section(label: String) = uiText(label.uppercase(), 11f, MUTED, medium = true).apply { letterSpacing = 0.08f }
    fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    // Proportional mini-canvas preview that updates with the chosen paper color and selection state.
    class PresetPreview(val preset: CanvasPreset) : View(this@newPictureDialog) {
        var chosen = false
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = MEDIUM
        }
        override fun onDraw(c: Canvas) {
            val pad = 4 * dp
            val maxW = (width - 2 * pad).coerceAtLeast(1f)
            val maxH = (height - 2 * pad).coerceAtLeast(1f)
            val ratio = preset.w.toFloat() / preset.h.toFloat()
            val rw: Float
            val rh: Float
            if (maxW / maxH > ratio) {
                rh = maxH
                rw = (rh * ratio).coerceAtLeast(12 * dp)
            } else {
                rw = maxW
                rh = (rw / ratio).coerceAtLeast(12 * dp)
            }
            val l = (width - rw) / 2f
            val t = (height - rh) / 2f
            val r = l + rw
            val b = t + rh
            val rad = 3 * dp
            if (preset.kind == "screen") {
                strokePaint.strokeWidth = 1.2f * dp
                strokePaint.color = if (chosen) ACCENT else MUTED
                strokePaint.alpha = if (chosen) 180 else 110
                val bezel = 2.5f * dp
                c.drawRoundRect(l - bezel, t - bezel, r + bezel, b + bezel, rad + bezel * 0.5f, rad + bezel * 0.5f, strokePaint)
                strokePaint.alpha = 255
            }
            fillPaint.color = paper
            c.drawRoundRect(l, t, r, b, rad, rad, fillPaint)
            strokePaint.strokeWidth = (if (chosen) 2f else 1.2f) * dp
            strokePaint.color = if (chosen) ACCENT else BORDER
            c.drawRoundRect(l, t, r, b, rad, rad, strokePaint)
            val ink = if (Color.luminance(paper) > 0.5f) 0x88202226.toInt() else 0xAAFFFFFF.toInt()
            if (preset.kind == "paper") {
                val fold = 6 * dp
                strokePaint.strokeWidth = 1.1f * dp
                strokePaint.color = ink
                c.drawLine(r - fold, t, r - fold, t + fold, strokePaint)
                c.drawLine(r - fold, t + fold, r, t + fold, strokePaint)
            } else if (preset.kind == "HD" || preset.kind == "4K") {
                badgePaint.textSize = 9.5f * dp
                badgePaint.color = ink
                val fm = badgePaint.fontMetrics
                c.drawText(preset.kind, width / 2f, height / 2f - (fm.ascent + fm.descent) / 2f, badgePaint)
            }
        }
    }

    val previews = ArrayList<PresetPreview>()
    val presetCards = ArrayList<LinearLayout>()
    val sizeInfo = uiText("", 12f, MUTED)

    fun sizeInput(hintText: String) = EditText(this).apply {
        hint = hintText
        inputType = InputType.TYPE_CLASS_NUMBER
        setSingleLine()
        textSize = 14f
        setTextColor(TEXT)
        setHintTextColor(MUTED)
        gravity = Gravity.CENTER
        background = rounded(RAISED, 10f, BORDER)
        setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt())
    }
    val wIn = sizeInput("Breite")
    val hIn = sizeInput("Höhe")

    fun updatePresetCards() {
        presetCards.forEachIndexed { i, card ->
            val active = i == selectedPreset
            previews[i].chosen = active
            previews[i].invalidate()
            card.background = if (active) rounded((ACCENT and 0xFFFFFF) or 0x1A000000, 12f).apply {
                setStroke((2 * dp).toInt().coerceAtLeast(1), ACCENT)
            } else rounded(RAISED, 12f, BORDER)
        }
    }

    fun updateSizeInfo() {
        val w = wIn.text.toString().toIntOrNull() ?: 0
        val h = hIn.text.toString().toIntOrNull() ?: 0
        selectedPreset = presets.indexOfFirst { it.w == w && it.h == h }
        updatePresetCards()
        if (w in 16..MAX_SIDE && h in 16..MAX_SIDE && w.toLong() * h <= MAX_PIXELS) {
            val mp = w.toLong() * h / 1_000_000.0
            val mpText = if (mp < 0.1) "< 0,1 MP" else "%.1f MP".format(java.util.Locale.GERMANY, mp)
            val g = gcd(w, h)
            val ratioText = if (w / g <= 32 && h / g <= 32) " · ${w / g}:${h / g}" else ""
            sizeInfo.setTextColor(MUTED)
            sizeInfo.text = "$mpText$ratioText"
        } else {
            sizeInfo.setTextColor(DANGER)
            sizeInfo.text = "Seiten 16 bis $MAX_SIDE px, höchstens ${MAX_PIXELS / 1_000_000} Megapixel"
        }
    }

    fun applyPreset(i: Int) {
        val p = presets[i]
        syncingInputs = true
        wIn.setText(p.w.toString())
        hIn.setText(p.h.toString())
        syncingInputs = false
        updateSizeInfo()
    }

    val inputWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (!syncingInputs) updateSizeInfo()
        }
    }
    wIn.addTextChangedListener(inputWatcher)
    hIn.addTextChangedListener(inputWatcher)

    val cols = if (compact) 2 else 3
    val presetGrid = GridLayout(this).apply { columnCount = cols }
    val cardGap = (8 * dp).toInt()
    presets.forEachIndexed { i, p ->
        val preview = PresetPreview(p).also { previews += it }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt())
            foreground = highlight(12f)
            springy(0.96f)
            contentDescription = "${p.title} (${p.w} × ${p.h})"
            addView(preview, LinearLayout.LayoutParams((52 * dp).toInt(), (36 * dp).toInt()))
            addView(uiText(p.title, 13f, TEXT, medium = true).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, (6 * dp).toInt(), 0, 0)
            })
            addView(uiText("${p.w} × ${p.h}", 11f, MUTED).apply { setSingleLine() })
            setOnClickListener { applyPreset(i) }
        }
        presetCards += card
        presetGrid.addView(card, GridLayout.LayoutParams(
            GridLayout.spec(i / cols),
            GridLayout.spec(i % cols, 1f),
        ).apply {
            width = 0
            setMargins(if (i % cols == 0) 0 else cardGap / 2, if (i < cols) 0 else cardGap, if (i % cols == cols - 1) 0 else cardGap / 2, 0)
        })
    }

    val paperSwatches = ArrayList<Pair<Int, View>>()
    val customSwatchDot = View(this)
    val customColorHex = uiText("", 12f, TEXT, medium = true)
    lateinit var syncPaper: () -> Unit
    syncPaper = {
        paperSwatches.forEach { (c, v) -> setSwatch(v, c, c == paper) }
        customSwatchDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(paper)
            setStroke(dp.toInt().coerceAtLeast(1), BORDER)
        }
        customColorHex.text = "#%06X".format(paper and 0xFFFFFF)
        previews.forEach { it.invalidate() }
    }

    val swatchRow = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        val sz = ((if (compact) 30 else 32) * dp).toInt()
        val sp = ((if (compact) 8 else 10) * dp).toInt()
        paperPresets.forEachIndexed { i, (label, c) ->
            val sw = View(this@newPictureDialog).apply {
                springy()
                contentDescription = "Papierfarbe $label"
                setOnClickListener { paper = c; syncPaper() }
            }
            paperSwatches += c to sw
            addView(sw, LinearLayout.LayoutParams(sz, sz).apply { if (i > 0) marginStart = sp })
        }
    }
    val customColorBtn = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(Color.TRANSPARENT, 10f, BORDER)
        foreground = highlight(10f)
        springy(0.95f)
        setPadding((10 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
        contentDescription = "Eigene Papierfarbe wählen"
        addView(customSwatchDot, LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()))
        addView(customColorHex, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() })
        addView(ImageView(this@newPictureDialog).apply {
            setImageDrawable(menuIcon(R.drawable.ic_pipette, ICON))
        }, LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply { marginStart = (8 * dp).toInt() })
        setOnClickListener { pickColor(it, paper) { paper = it; syncPaper() } }
    }

    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(section("Vorlagen"), gap(16))
        addView(presetGrid, gap(8))

        addView(section("Eigene Größe"), gap(18))
        addView(LinearLayout(this@newPictureDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(ImageView(this@newPictureDialog).apply {
                setImageDrawable(menuIcon(R.drawable.ic_resize, MUTED))
            }, LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()).apply { marginEnd = (10 * dp).toInt() })
            addView(wIn, LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
            addView(uiText("×", 15f, MUTED, medium = true).apply {
                setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            })
            addView(hIn, LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
            addView(iconButton(R.drawable.ic_swap, "Breite und Höhe tauschen", 40) {
                val w = wIn.text.toString()
                val h = hIn.text.toString()
                syncingInputs = true
                wIn.setText(h)
                hIn.setText(w)
                syncingInputs = false
                updateSizeInfo()
            }.apply {
                background = rounded(Color.TRANSPARENT, 10f, BORDER)
                layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { marginStart = (8 * dp).toInt(); marginEnd = 0 }
            })
        }, gap(8))
        addView(sizeInfo, gap(6))

        addView(section("Papierfarbe"), gap(18))
        if (compact) {
            addView(swatchRow, gap(10))
            addView(LinearLayout(this@newPictureDialog).apply {
                addView(customColorBtn)
            }, gap(10))
        } else {
            addView(LinearLayout(this@newPictureDialog).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(swatchRow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(customColorBtn)
            }, gap(10))
        }
        setPadding(0, 0, 0, (6 * dp).toInt())
    }

    applyPreset(0)
    syncPaper()

    showCard(dialog, LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (20 * dp).toInt()
        setPadding(p, p, p, (16 * dp).toInt())
        addView(LinearLayout(this@newPictureDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(FrameLayout(this@newPictureDialog).apply {
                background = rounded(RAISED, 10f, BORDER)
                addView(ImageView(this@newPictureDialog).apply {
                    setImageDrawable(menuIcon(R.drawable.ic_file_plus, ACCENT))
                }, FrameLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt(), Gravity.CENTER))
            }, LinearLayout.LayoutParams((38 * dp).toInt(), (38 * dp).toInt()).apply { marginEnd = (12 * dp).toInt() })
            addView(LinearLayout(this@newPictureDialog).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText("Neues Bild", 18f, TEXT, medium = true))
                addView(uiText("Das aktuelle Bild bleibt in der Galerie.", 12f, MUTED))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        addView(ScrollView(this@newPictureDialog).apply {
            isVerticalScrollBarEnabled = false
            addView(box)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(LinearLayout(this@newPictureDialog).apply {
            gravity = Gravity.END
            addView(pill("Abbrechen", 0, primary = false) { dialog.dismiss() })
            addView(pill("Erstellen", R.drawable.ic_plus, primary = true) {
                val w = wIn.text.toString().toIntOrNull() ?: 0
                val h = hIn.text.toString().toIntOrNull() ?: 0
                if (w !in 16..MAX_SIDE || h !in 16..MAX_SIDE || w.toLong() * h > MAX_PIXELS) {
                    note("Seiten 16 bis $MAX_SIDE px, höchstens ${MAX_PIXELS / 1_000_000} Megapixel", long = true)
                    return@pill
                }
                try {
                    saveAutosave(leaving = true)
                    paintView.newPicture(w, h, paper)
                    setCurrent(newId())
                    paintView.onEdit()
                    changedSinceVersion = false // no version of the empty canvas
                    dialog.dismiss()
                } catch (e: OutOfMemoryError) {
                    note("Nicht genug Speicher für $w × $h", long = true)
                }
            })
        }, gap(14))
    }, 560)
}

// Selection tools and what to do with a selection; while transforming: finish, flip, cancel.
internal fun MainActivity.selectionMenu(anchor: View) {
    val pv = paintView
    if (pv.mode == PaintView.Mode.TRANSFORM) {
        gridMenu(anchor, listOf("Transformieren" to listOf(
            Tile("Fertig", R.drawable.ic_check) { pv.commitSelection() },
            Tile("Horizontal spiegeln", R.drawable.ic_flip) { pv.flipFloating(true) },
            Tile("Vertikal spiegeln", R.drawable.ic_flip_v) { pv.flipFloating(false) },
            Tile("Abbrechen", R.drawable.ic_x) { pv.undo() },
        )))
        return
    }
    val selIcons = mapOf(
        SelTool.LASSO to R.drawable.ic_lasso, SelTool.RECT to R.drawable.ic_rect, SelTool.ELLIPSE to R.drawable.ic_ellipse,
        SelTool.POLY to R.drawable.ic_polygon, SelTool.WAND to R.drawable.ic_wand, SelTool.RANGE to R.drawable.ic_pipette,
    )
    val combineIcons = mapOf(
        SelCombine.NEW to R.drawable.ic_select_all, SelCombine.ADD to R.drawable.ic_plus,
        SelCombine.SUBTRACT to R.drawable.ic_minus, SelCombine.INTERSECT to R.drawable.ic_intersect,
    )
    val selecting = pv.mode == PaintView.Mode.SELECT
    val sel = pv.selMask != null
    val what = if (sel) "" else " (ganze Ebene)"
    gridMenu(anchor, listOfNotNull(
        // The tool being drawn with is selected; tapping it again ends selecting.
        "Auswählen" to SelTool.entries.map { t ->
            val on = selecting && pv.selTool == t
            Tile(t.label, selIcons.getValue(t), selected = on) { if (on) pv.cancelSelect() else pv.startSelect(t) }
        } + listOfNotNull(
            Tile("Alles", R.drawable.ic_select_all) { pv.selectAll() },
            Tile("Aktive Ebene", R.drawable.ic_layers) { pv.selectLayer() }.takeIf { pv.layers[pv.active].adjust == null },
        ),
        "Neue Auswahl" to SelCombine.entries.map { c ->
            Tile(c.label, combineIcons.getValue(c), selected = pv.selCombine == c) { pv.selCombine = c }
        },
        ("Auswahl" to listOf(
            Tile("Umkehren", R.drawable.ic_swap) { pv.invertSelection() },
            Tile("Weiche Kante", R.drawable.ic_feather) { featherDialog() },
            Tile("Erweitern", R.drawable.ic_grow) { growDialog(true) },
            Tile("Verkleinern", R.drawable.ic_shrink) { growDialog(false) },
            Tile("Aufheben", R.drawable.ic_x) { pv.deselect() },
            Tile("Füllen", R.drawable.ic_fill) { pv.fillSelection() },
            Tile("Leeren", R.drawable.ic_eraser) { pv.clear() },
        )).takeIf { sel },
        ("Als neue Ebene" to listOf(
            Tile("Kopieren", R.drawable.ic_copy) { pv.selectionToLayer() },
            Tile("Ausschneiden", R.drawable.ic_scissors) { pv.selectionToLayer(cut = true) },
            Tile("Alle Ebenen kopieren", R.drawable.ic_layers) { pv.selectionToLayer(merged = true) },
        )).takeIf { sel },
        // Which layers transform, distort and warp lift (copy and cut stay with the active layer).
        ("Transformieren für" to listOfNotNull(
            Tile(TransformScope.LAYER.label, R.drawable.ic_image,selected = pv.transformScope == TransformScope.LAYER) { pv.transformScope = TransformScope.LAYER },
            Tile(TransformScope.GROUP.label, R.drawable.ic_folder, selected = pv.transformScope == TransformScope.GROUP) { pv.transformScope = TransformScope.GROUP }
                .takeIf { pv.layers[pv.active].group != null },
            Tile(TransformScope.ALL.label, R.drawable.ic_layers, selected = pv.transformScope == TransformScope.ALL) { pv.transformScope = TransformScope.ALL },
        )).takeIf { pv.layers.size > 1 },
        ("Bearbeiten" + what) to listOfNotNull(
            Tile(TransformKind.FREE.label, R.drawable.ic_move) { pv.startTransform(TransformKind.FREE) },
            Tile(TransformKind.DISTORT.label, R.drawable.ic_distort) { pv.startTransform(TransformKind.DISTORT) },
            Tile(TransformKind.WARP.label, R.drawable.ic_warp) { pv.startTransform(TransformKind.WARP) },
            Tile("Kopieren", R.drawable.ic_copy) { pv.copySelection()?.let { copyToSystem(it) } },
            Tile("Ausschneiden", R.drawable.ic_scissors) { pv.cutSelection()?.let { copyToSystem(it) } },
            Tile("Einfügen (neue Ebene)", R.drawable.ic_clipboard) { pasteClip() }.takeIf { pv.hasClipboard || clipHasImage() },
        ),
    ))
}

internal fun MainActivity.featherDialog() = selectionSlider("Weiche Kante", 10) { m, r -> Masks.feather(m, r.toFloat()) }

// The distance map is made once per dialog (at its first value); the slider then only thresholds it.
internal fun MainActivity.growDialog(grow: Boolean) {
    var d: IntArray? = null
    selectionSlider(if (grow) "Erweitern" else "Verkleinern", 10) { m, r ->
        val dist = d ?: Masks.distance(m, toInside = grow).also { d = it }
        Masks.grow(m, dist, if (grow) r.toFloat() else -r.toFloat())
    }
}

// A slider (0..100 px) that changes the selection, shown on the picture while it moves (PaintView.selPreview) and
// kept on OK as one undo step. The card sits at the bottom without dimming, so the picture stays visible. Each
// value is computed at most once per frame, from the latest one.
internal fun MainActivity.selectionSlider(title: String, start: Int, make: (Bitmap, Int) -> Bitmap) {
    val pv = paintView
    pv.commitSelection()
    val base = pv.selMask ?: return
    var value = start
    var done = -1
    var shown = base
    val update = Runnable {
        if (value != done) {
            shown = if (value == 0) base else make(base, value)
            done = value
            pv.selPreview = shown
        }
    }
    val label = uiText("", 16f, TEXT, medium = true).apply {
        gravity = Gravity.END
        fontFeatureSettings = "tnum"
    }
    fun show(v: Int) { label.text = "$v${Typography.nbsp}px" }
    show(start)
    val row = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(modernSlider(max = 100, progress = start, label = title) {
            value = it
            show(it)
            pv.removeCallbacks(update)
            pv.post(update)
        }, LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
        addView(label, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
    }
    cardDialog(
        title = title,
        body = row,
        widthDp = 400,
        bottom = true,
        dim = 0f,
        scrollable = false,
        onCancel = {
            pv.removeCallbacks(update)
            pv.selPreview = null
        },
    ) {
        pv.removeCallbacks(update)
        update.run()
        if (shown !== base) pv.changeSelection(shown, title)
        pv.selPreview = null
        true
    }
    update.run()
}

// Adjustments and filters on the active layer (or its mask), adjustment layers, crop and resize. Each filter
// tile shows what it does to a small sample picture.
internal fun MainActivity.imageMenu(anchor: View) {
    val pv = paintView
    // Soft hyphens for long German names so tiles break cleanly.
    fun filterLabel(k: FilterKind) = k.label
        .replace("Bewegungsunschärfe", "Bewegungs\u00ADunschärfe")
        .replace("Verlaufsumsetzung", "Verlaufs\u00ADumsetzung")
    fun filterTile(k: FilterKind) = Tile(filterLabel(k), picture = filterSample(k)) {
        when {
            k == FilterKind.GRADIENT_MAP -> gradientMapDialog(whole = false, start = Gradients.PRESETS[0].spec) {
                runFilter(k, Gradients.encodeParams(it))
            }
            k.params.isEmpty() -> runFilter(k, FloatArray(0))
            else -> filterDialog(k, whole = false, start = k.defaults()) { runFilter(k, it) }
        }
    }
    gridMenu(anchor, listOf(
        "Anpassungen" to FilterKind.entries.filter { it !in FILTER_EFFECTS }.map(::filterTile),
        "Filter" to FILTER_EFFECTS.map(::filterTile),
        "Bild" to listOf(
            Tile("Einstellungs\u00ADebene", R.drawable.ic_layers) { // soft hyphen: breaks there in the tile
                gridMenu(anchor, listOf("Neue Einstellungsebene" to FilterKind.entries.map { k ->
                    Tile(filterLabel(k), picture = filterSample(k)) {
                        when {
                            k == FilterKind.GRADIENT_MAP -> gradientMapDialog(whole = true, start = Gradients.PRESETS[0].spec) {
                                pv.addAdjustment(k, Gradients.encodeParams(it))
                            }
                            k.params.isEmpty() -> pv.addAdjustment(k, FloatArray(0))
                            else -> filterDialog(k, whole = true, start = k.defaults()) { pv.addAdjustment(k, it) }
                        }
                    }
                }))
            },
            Tile("Auf Auswahl zuschneiden", R.drawable.ic_crop) {
                changeCanvas { if (!pv.cropToSelection()) note("Erst einen Bereich auswählen") }
            },
            Tile("Größe ändern", R.drawable.ic_resize) { resizeDialog() },
            Tile("Leinwand erweitern", R.drawable.ic_grow) { extendDialog() },
            Tile("Nach rechts drehen", R.drawable.ic_rotate_right) { changeCanvas { pv.turnCanvas(clockwise = true) } },
            Tile("Nach links drehen", R.drawable.ic_rotate_left) { changeCanvas { pv.turnCanvas(clockwise = false) } },
        ),
    ))
}

internal fun MainActivity.filterSample(k: FilterKind) = filterSamples.getOrPut(k) {
    Filters.apply(sampleScene, k, FILTER_DEMO[k] ?: k.defaults())
}

// A filter on the whole layer can take seconds: it runs in the background behind a modal "please wait" dialog,
// which also keeps the pen and fingers off the picture until it is done.
internal fun MainActivity.runFilter(kind: FilterKind, params: FloatArray) {
    val wait = cardDialog(
        title = kind.label,
        body = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(android.widget.ProgressBar(this@runFilter).apply {
                indeterminateTintList = ColorStateList.valueOf(ACCENT)
            })
            addView(uiText("Wird berechnet…", 14f, MUTED).apply { setPadding((16 * dp).toInt(), 0, 0, 0) })
        },
        widthDp = 320,
        okLabel = null,
        cancelLabel = null,
        cancelable = false,
        scrollable = false,
    )
    paintView.applyFilter(kind, params) { error ->
        runCatching { if (wait.isShowing) wait.dismiss() }
        if (isFinishing || isDestroyed) return@applyFilter
        if (error != null) note("${kind.label} fehlgeschlagen: ${error.message ?: error.javaClass.simpleName}", long = true)
        paintView.onChange()
    }
}

// Sliders for the filter's settings with a small preview. whole = preview the whole picture (adjustment layers).
internal fun MainActivity.filterDialog(kind: FilterKind, whole: Boolean, start: FloatArray, onOk: (FloatArray) -> Unit) {
    val values = start.copyOf()
    val src = paintView.previewSource(whole, (320 * dp).toInt())
    val scale = src.width.toFloat() / paintView.docW
    val preview = ImageView(this).apply {
        if (!whole) setBackgroundColor(paintView.paper)
        adjustViewBounds = true
        background = rounded(if (whole) RAISED else paintView.paper, 10f, BORDER)
        clipToOutline = true
    }
    fun update() {
        val ps = FloatArray(values.size) { i -> if (kind.params[i].spatial) maxOf(1f, values[i] * scale) else values[i] }
        preview.setImageBitmap(Filters.apply(src, kind, ps))
    }
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    box.addView(preview, LinearLayout.LayoutParams(src.width, src.height).apply {
        gravity = Gravity.CENTER_HORIZONTAL
        bottomMargin = (10 * dp).toInt()
    })
    kind.params.forEachIndexed { i, p ->
        val valueView = uiText("", 13f, TEXT, medium = true).apply {
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
        }
        fun show() { valueView.text = "%.1f".format(values[i]) }
        show()
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, 0)
            addView(uiText(p.label, 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(valueView, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
        })
        box.addView(modernSlider(
            max = 200,
            progress = ((values[i] - p.min) / (p.max - p.min) * 200).roundToInt(),
            origin = if (p.min < 0f && p.max > 0f) (-p.min / (p.max - p.min)).coerceIn(0f, 1f) else 0f,
            label = p.label,
        ) {
            values[i] = p.min + (p.max - p.min) * it / 200f
            show()
            update()
        })
    }
    update()
    cardDialog(title = kind.label, body = box, widthDp = 420) {
        onOk(values)
        true
    }
}

internal fun MainActivity.resizeDialog() {
    val pv = paintView
    val wIn = cardField(pv.docW.toString(), "Breite", InputType.TYPE_CLASS_NUMBER)
    val hIn = cardField(pv.docH.toString(), "Höhe", InputType.TYPE_CLASS_NUMBER)
    var keepRatio = true
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(LinearLayout(this@resizeDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(wIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(uiText(" × ", 16f, MUTED))
            addView(hIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        addView(switchRow("Seitenverhältnis behalten", keepRatio, "Höhe automatisch aus der Breite berechnen") {
            keepRatio = it
        }.apply { setPadding(0, (12 * dp).toInt(), 0, 0) })
    }
    cardDialog(
        title = "Größe ändern",
        subtitle = "Alle Ebenen werden skaliert.",
        body = box,
        widthDp = 380,
        scrollable = false,
    ) {
        val w = wIn.text.toString().toIntOrNull() ?: 0
        val h = if (keepRatio) (w.toLong() * pv.docH / pv.docW).toInt() else hIn.text.toString().toIntOrNull() ?: 0
        sizeAllowed(w, h) && changeCanvas { pv.resizeCanvas(w, h) }
    }
}

internal fun MainActivity.sizeAllowed(w: Int, h: Int): Boolean {
    val ok = w in 16..MAX_SIDE && h in 16..MAX_SIDE && w.toLong() * h <= MAX_PIXELS
    if (!ok) note("Seiten 16 bis $MAX_SIDE px, höchstens ${MAX_PIXELS / 1_000_000} Megapixel", long = true)
    return ok
}

// Every layer is made anew (and the old ones stay for undo): without the memory for that nothing changes.
internal fun MainActivity.changeCanvas(change: () -> Unit): Boolean = try {
    change()
    true
} catch (e: OutOfMemoryError) {
    note("Nicht genug Speicher", long = true)
    false
}

// More (or less) room around the picture, without scaling it.
internal fun MainActivity.extendDialog() {
    val pv = paintView
    val wIn = cardField(pv.docW.toString(), "Breite", InputType.TYPE_CLASS_NUMBER)
    val hIn = cardField(pv.docH.toString(), "Höhe", InputType.TYPE_CLASS_NUMBER)
    var x = 1
    var y = 1
    cardDialog(
        title = "Leinwand erweitern",
        subtitle = "Das Bild bleibt gleich groß. Kleinere Werte schneiden ab.",
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@extendDialog).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(wIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(uiText(" × ", 16f, MUTED))
                addView(hIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
            addView(uiText("Das Bild liegt", 13f, MUTED).apply { setPadding(0, (12 * dp).toInt(), 0, (6 * dp).toInt()) })
            addView(segmented(listOf("Links", "Mitte", "Rechts"), x) { x = it })
            addView(segmented(listOf("Oben", "Mitte", "Unten"), y) { y = it },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() })
        },
        widthDp = 380,
    ) {
        val w = wIn.text.toString().toIntOrNull() ?: 0
        val h = hIn.text.toString().toIntOrNull() ?: 0
        sizeAllowed(w, h) && changeCanvas { pv.extendCanvas(w, h, x / 2f, y / 2f) }
    }
}

// Text at document point (x, y): it becomes a new layer in free transform. On a text layer that is still text,
// its text is edited instead, in its place.
internal fun MainActivity.textDialog(x: Float, y: Float, draftText: String? = null) {
    val editing = paintView.textAt(x, y)
    val old = editing?.let { paintView.textOf(it) }
    if (old != null && draftText == null) {
        textSize = old.size
        textFamily = old.family
        textBold = old.bold
        textItalic = old.italic
        textAlign = old.align
        textLineSpacing = old.lineSpacing
        textLetterSpacing = old.letterSpacing
    }
    val fonts = availableFonts()
    var chosenFont = fonts.indexOfFirst { it.second == textFamily }.coerceAtLeast(0)
    var chosenBold = textBold
    var chosenItalic = textItalic
    var chosenAlign = textAlign
    var chosenLine = textLineSpacing
    var chosenLetter = textLetterSpacing
    val input = cardField(draftText ?: old?.text.orEmpty(), "Text eingeben…", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, singleLine = false)
    // Editing keeps the text's color unless asked; the color may have changed since it was placed.
    var useCurrentColor = false
    val recolorRow = if (old != null && old.color != paintView.color) {
        switchRow("Aktuelle Farbe nehmen", false) { useCurrentColor = it }
    } else null
    fun valueLabel() = uiText("", 13f, TEXT, medium = true).apply {
        gravity = Gravity.END
        fontFeatureSettings = "tnum"
    }
    val sizeVal = valueLabel()
    fun showSize() { sizeVal.text = "${textSize.roundToInt()}${Typography.nbsp}px" }
    showSize()
    val lineVal = valueLabel()
    fun showLine() { lineVal.text = "${(chosenLine * 100).roundToInt()}${Typography.nbsp}%" }
    showLine()
    val letterVal = valueLabel()
    fun showLetter() {
        val pct = (chosenLetter * 100).roundToInt()
        letterVal.text = "${if (pct > 0) "+" else ""}$pct${Typography.nbsp}%"
    }
    showLetter()
    lateinit var dlg: Dialog
    val importFontBtn = chip(R.drawable.ic_plus, "Schrift (.ttf/.otf)").apply {
        setOnClickListener {
            val curText = input.text.toString()
            textFamily = fonts[chosenFont].second
            textBold = chosenBold
            textItalic = chosenItalic
            textAlign = chosenAlign
            textLineSpacing = chosenLine
            textLetterSpacing = chosenLetter
            pendingFontImport = { newFamily ->
                textFamily = newFamily
                textDialog(x, y, draftText = curText)
            }
            dlg.dismiss()
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").apply {
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/x-font-opentype", "application/octet-stream"))
                },
                REQ_FONT,
            )
        }
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(input)
        addView(LinearLayout(this@textDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (12 * dp).toInt(), 0, 0)
            addView(uiText("Größe", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(sizeVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
        })
        addView(modernSlider(min = 8, max = 400, progress = textSize.roundToInt(), label = "Textgröße") {
            textSize = it.toFloat(); showSize()
        })
        addView(LinearLayout(this@textDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
            addView(uiText("Schriftart", 13f, MUTED, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(importFontBtn)
        })
        addView(HorizontalScrollView(this@textDialog).apply {
            isHorizontalScrollBarEnabled = false
            addView(segmented(fonts.map { it.first }, chosenFont) { chosenFont = it })
        })
        addView(uiText("Ausrichtung", 13f, MUTED, medium = true).apply { setPadding(0, (10 * dp).toInt(), 0, (6 * dp).toInt()) })
        addView(segmented(TextAlign.entries.map { it.label }, chosenAlign.ordinal) { chosenAlign = TextAlign.entries[it] })
        addView(switchRow("Fett", chosenBold) { chosenBold = it }.apply { setPadding(0, (8 * dp).toInt(), 0, (2 * dp).toInt()) })
        addView(switchRow("Kursiv", chosenItalic) { chosenItalic = it }.apply { setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt()) })
        addView(LinearLayout(this@textDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, 0)
            addView(uiText("Zeilenabstand", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(lineVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
        })
        addView(modernSlider(min = 70, max = 220, progress = (chosenLine * 100).roundToInt(), label = "Zeilenabstand") {
            chosenLine = it / 100f; showLine()
        })
        addView(LinearLayout(this@textDialog).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, 0)
            addView(uiText("Buchstabenabstand", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(letterVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
        })
        addView(modernSlider(min = -10, max = 50, progress = (chosenLetter * 100).roundToInt(), label = "Buchstabenabstand") {
            chosenLetter = it / 100f; showLetter()
        })
        recolorRow?.let { addView(it.apply { setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt()) }) }
        if (old == null) addView(uiText(
            "Danach mit dem Stift verschieben, mit zwei Fingern drehen und skalieren, Auswahl ▸ Fertig. " +
                "Später mit dem Text-Werkzeug darauf tippen, um ihn zu ändern.",
            12f, MUTED,
        ).apply { setPadding(0, (8 * dp).toInt(), 0, 0) })
    }
    dlg = cardDialog(title = if (old != null) "Text ändern" else "Text", body = box, widthDp = 440) {
        val text = input.text.toString().trimEnd()
        textFamily = fonts[chosenFont].second
        textBold = chosenBold
        textItalic = chosenItalic
        textAlign = chosenAlign
        textLineSpacing = chosenLine
        textLetterSpacing = chosenLetter
        if (text.isBlank()) return@cardDialog true
        try {
            val color = if (old != null && !useCurrentColor) old.color else paintView.color
            val tf = resolveTypeface(textFamily, textBold, textItalic)
            val (b, pad) = textBitmap(text, textSize, color, tf, textAlign, textLineSpacing, textLetterSpacing)
            val spec = TextSpec(
                text, textSize, color, textFamily, textBold, pad, b.width, b.height, Matrix(),
                italic = textItalic, align = textAlign, lineSpacing = textLineSpacing, letterSpacing = textLetterSpacing,
            )
            if (editing != null) paintView.editText(editing, spec, b) else paintView.placeImage(b, x - pad, y - pad, textName(text), spec)
            b.recycle()
        } catch (e: Throwable) {
            note("Text geht nicht: ${e.message ?: e.javaClass.simpleName}", long = true)
        }
        true
    }
}

// The camera app writes the photo into a new entry under Pictures/YFPaint; it is imported from there.
internal fun MainActivity.takePhoto() {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "yfpaint_foto_${System.currentTimeMillis()}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/YFPaint")
    }
    val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return
    pendingPhoto = uri
    try {
        startActivityForResult(
            Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                .putExtra(MediaStore.EXTRA_OUTPUT, uri)
                .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION),
            REQ_CAMERA,
        )
    } catch (e: ActivityNotFoundException) {
        contentResolver.delete(uri, null, null)
        pendingPhoto = null
        note("Keine Kamera-App gefunden", long = true)
    }
}

// Image file as a new layer, scaled down to fit the picture, centered, in free transform.
internal fun MainActivity.importImage(uri: Uri, name: String) = importImages(listOf(uri), name)

// Each picture as a layer of its own, the first one at the bottom. The last one is in free transform.
internal fun MainActivity.importImages(uris: List<Uri>, name: String) {
    if (uris.isEmpty()) return
    val w = paintView.docW
    val h = paintView.docH
    val done = if (uris.size == 1) "Importiert" else "${uris.size} Bilder als Ebenen importiert"
    background("$done: mit dem Stift verschieben, zwei Finger drehen/skalieren, Auswahl ▸ Fertig", "Import fehlgeschlagen") {
        uris.forEachIndexed { k, uri ->
            val b = decodeImage(uri, w, h)
            // One after the other: the next picture is only read once this one is in, and stops here without memory for it.
            val placed = FutureTask {
                paintView.placeImage(b, (w - b.width) / 2f, (h - b.height) / 2f, if (uris.size == 1) name else "$name ${k + 1}")
                b.recycle()
            }
            runOnUiThread(placed)
            try {
                placed.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }
}

// Decodes at most maxW × maxH (keeping the aspect ratio), so a huge photo never gets allocated at full size.
// ImageDecoder also applies the EXIF rotation.
internal fun MainActivity.decodeImage(uri: Uri, maxW: Int, maxH: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val s = minOf(1f, maxW.toFloat() / info.size.width, maxH.toFloat() / info.size.height)
        if (s < 1f) d.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
    }

// Stores a font once Android can load it.
internal fun MainActivity.keepFont(bytes: ByteArray, dest: File) {
    val tmp = File(fontsDir, "${dest.name}.tmp")
    try {
        tmp.writeBytes(bytes)
        Typeface.createFromFile(tmp)
        check(tmp.renameTo(dest)) { "Schrift nicht gespeichert" }
    } finally {
        tmp.delete()
    }
}
