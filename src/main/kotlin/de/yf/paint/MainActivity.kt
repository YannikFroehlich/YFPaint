package de.yf.paint

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.roundToInt

private const val REQ_SAVE = 1
private const val REQ_OPEN = 2
// Autosave runs this long after the last edit, so a crash loses at most a few seconds of work.
private const val AUTOSAVE_DELAY_MS = 2000L
// Largest canvas: 8192 px per side (the file format's limit) and 16.7 MP (~67 MB per layer).
private const val MAX_SIDE = 8192
private const val MAX_PIXELS = 4096 * 4096

private val COLORS = intArrayOf(
    Color.BLACK, 0xFFE53935.toInt(), 0xFF1E88E5.toInt(),
    0xFF43A047.toInt(), 0xFFFDD835.toInt(), 0xFF8E24AA.toInt(),
)

private val BLENDS = listOf(
    "Normal" to BlendMode.SRC_OVER,
    "Multiplizieren" to BlendMode.MULTIPLY,
    "Abdunkeln" to BlendMode.DARKEN,
    "Farbig nachbelichten" to BlendMode.COLOR_BURN,
    "Aufhellen" to BlendMode.LIGHTEN,
    "Negativ multiplizieren" to BlendMode.SCREEN,
    "Farbig abwedeln" to BlendMode.COLOR_DODGE,
    "Addieren" to BlendMode.PLUS,
    "Ineinanderkopieren" to BlendMode.OVERLAY,
    "Weiches Licht" to BlendMode.SOFT_LIGHT,
    "Hartes Licht" to BlendMode.HARD_LIGHT,
    "Differenz" to BlendMode.DIFFERENCE,
    "Ausschluss" to BlendMode.EXCLUSION,
    "Farbton" to BlendMode.HUE,
    "Sättigung" to BlendMode.SATURATION,
    "Farbe" to BlendMode.COLOR,
    "Luminanz" to BlendMode.LUMINOSITY,
)

private fun blendName(b: BlendMode) = BLENDS.firstOrNull { it.second == b }?.first ?: b.name

private fun SeekBar.onChange(f: (Int) -> Unit) = setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) = f(p)
    override fun onStartTrackingTouch(sb: SeekBar) {}
    override fun onStopTrackingTouch(sb: SeekBar) {}
})

class MainActivity : Activity() {
    private lateinit var paintView: PaintView
    private lateinit var layerPanel: ScrollView
    private lateinit var layerList: LinearLayout
    private var dp = 1f
    private val autosave by lazy { File(filesDir, "autosave.yfpaint") }
    // One thread, saves run in order: an older snapshot can never overwrite a newer one.
    private val autosaveQueue = Executors.newSingleThreadExecutor()
    private var restored = false
    private val prefs by lazy { getSharedPreferences("tools", MODE_PRIVATE) }
    // snapshot() commits a floating selection, so while one floats the save waits instead of interrupting it.
    private val autosaveSoon = object : Runnable {
        override fun run() {
            if (paintView.mode == PaintView.Mode.DRAW) saveAutosave() else paintView.postDelayed(this, AUTOSAVE_DELAY_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paintView = PaintView(this)
        dp = resources.displayMetrics.density
        // Last used tools; the eraser always starts off.
        paintView.color = prefs.getInt("color", paintView.color)
        paintView.size = prefs.getFloat("size", paintView.size).coerceIn(1f, 100f)
        paintView.brush = Brush.entries.find { it.name == prefs.getString("brush", null) } ?: paintView.brush
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
        }

        // Round chip = current color, tap opens the color picker. Squares = quick presets.
        val colorChip = View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 20 * dp
                setStroke((2 * dp).toInt(), Color.DKGRAY)
            }
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
                .apply { marginEnd = (16 * dp).toInt() }
        }
        val eraserButton = Button(this).apply { text = "Radierer" }
        val pipetteButton = Button(this).apply { text = "Pipette" }
        val brushButton = Button(this)
        val selectButton = Button(this)
        val layerButton = Button(this)
        val swatches = COLORS.map { c ->
            View(this).apply {
                setBackgroundColor(c)
                layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
                    .apply { marginEnd = (8 * dp).toInt() }
            }
        }
        layerList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Layer panel over the right edge of the canvas; clickable, so touches on it never reach the canvas.
        layerPanel = ScrollView(this).apply {
            addView(layerList)
            setBackgroundColor(0xF2FAFAFA.toInt())
            elevation = 8 * dp
            isClickable = true
            visibility = View.GONE
        }
        fun refresh() {
            (colorChip.background as GradientDrawable).setColor(paintView.color)
            swatches.forEachIndexed { i, v -> v.alpha = if (!paintView.eraser && COLORS[i] == paintView.color) 1f else 0.3f }
            eraserButton.alpha = if (paintView.eraser) 1f else 0.5f
            pipetteButton.alpha = if (paintView.picking) 1f else 0.5f
            brushButton.text = paintView.brush.label
            selectButton.text = if (paintView.mode == PaintView.Mode.TRANSFORM) "Fertig" else "Auswahl"
            selectButton.alpha = if (paintView.mode == PaintView.Mode.DRAW) 0.5f else 1f
            // Layers are created at first layout, after onCreate.
            layerButton.text = paintView.layers.getOrNull(paintView.active)?.name ?: "Ebene 1"
            refreshLayers()
        }
        paintView.onChange = { refresh() }
        paintView.onEdit = {
            paintView.removeCallbacks(autosaveSoon)
            paintView.postDelayed(autosaveSoon, AUTOSAVE_DELAY_MS)
            refresh()
        }

        colorChip.setOnClickListener {
            pickColor(paintView.color) { paintView.color = it; paintView.eraser = false; refresh() }
        }
        bar.addView(colorChip)
        swatches.forEachIndexed { i, v ->
            v.setOnClickListener { paintView.color = COLORS[i]; paintView.eraser = false; refresh() }
            bar.addView(v)
        }
        eraserButton.setOnClickListener { paintView.eraser = !paintView.eraser; refresh() }
        bar.addView(eraserButton)
        // Pipette: the next touch takes the color from the picture. A long finger press does the same anytime.
        pipetteButton.setOnClickListener { paintView.picking = !paintView.picking; refresh() }
        bar.addView(pipetteButton)

        brushButton.setOnClickListener { menu(brushButton, Brush.entries.map { b -> b.label to { paintView.brush = b } }) }
        bar.addView(brushButton)

        // Auswahl: draw a lasso, then drag to move, two fingers to scale/rotate, "Fertig" to apply, Undo to cancel.
        selectButton.setOnClickListener { paintView.toggleSelect(); refresh() }
        bar.addView(selectButton)

        bar.addView(SeekBar(this).apply {
            min = 1
            max = 100
            progress = paintView.size.toInt()
            onChange { paintView.size = it.toFloat() }
        }, LinearLayout.LayoutParams((160 * dp).toInt(), WRAP_CONTENT))

        layerButton.setOnClickListener {
            layerPanel.visibility = if (layerPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            refreshLayers()
        }
        bar.addView(layerButton)

        fun button(label: String, action: (Button) -> Unit) =
            bar.addView(Button(this).apply { text = label; setOnClickListener { action(this); refresh() } })
        button("Undo") { paintView.undo() }
        button("Redo") { paintView.redo() }
        button("Einpassen") { paintView.fit() }
        button("Spiegeln") { paintView.flipView() }
        button("Datei") { anchor ->
            menu(anchor, listOf(
                "Neues Bild…" to { newPictureDialog() },
                "Papierfarbe…" to { pickColor(paintView.paper) { paintView.paper = it; paintView.onEdit() } },
                "Projekt speichern…" to {
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/octet-stream")
                            .putExtra(Intent.EXTRA_TITLE, "Zeichnung.yfpaint"),
                        REQ_SAVE,
                    )
                },
                "Projekt öffnen…" to {
                    AlertDialog.Builder(this)
                        .setMessage("Das aktuelle Bild wird ersetzt. Nicht gespeicherte Änderungen gehen verloren.")
                        .setPositiveButton("Öffnen") { _, _ ->
                            startActivityForResult(
                                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                                REQ_OPEN,
                            )
                        }
                        .setNegativeButton("Abbrechen", null)
                        .show()
                },
                "Als Bild speichern (PNG)" to {
                    val bitmap = paintView.export()
                    background("Gespeichert in Bilder/YFPaint", "Speichern fehlgeschlagen") { savePng(bitmap) }
                },
            ))
        }
        refresh()

        // Toolbar scrolls sideways when it doesn't fit (portrait, small DeX window).
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            addView(HorizontalScrollView(this@MainActivity).apply { addView(bar) })
            // Wet layer lies exactly over the canvas; it ignores touches, so they reach the PaintView below.
            val wet = WetLayer(this@MainActivity)
            paintView.wet = wet
            addView(FrameLayout(this@MainActivity).apply {
                addView(paintView)
                addView(wet.view)
                addView(layerPanel, FrameLayout.LayoutParams((280 * dp).toInt(), MATCH_PARENT, Gravity.END))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })

        // Restore the last picture. Until this is done, onStop must not overwrite the autosave with the empty start canvas.
        thread {
            val result = runCatching { if (autosave.exists()) autosave.inputStream().use { readProject(it) } else null }
            runOnUiThread {
                result.onSuccess { p -> p?.let { paintView.load(it) } }.onFailure {
                    // Keep the broken file aside instead of overwriting it on the next autosave.
                    autosave.renameTo(File(filesDir, "autosave-defekt.yfpaint"))
                    Toast.makeText(this, "Letztes Bild konnte nicht geladen werden", Toast.LENGTH_LONG).show()
                }
                restored = true
            }
        }
    }

    // Layers top to bottom. Tap = select, eye = show/hide, ⋯ or long press = options.
    // ponytail: rebuilds all rows and thumbnails on every change while open; recycle rows if many layers lag.
    private fun refreshLayers() {
        if (!::layerPanel.isInitialized || layerPanel.visibility != View.VISIBLE || paintView.docW == 0) return
        layerList.removeAllViews()
        layerList.addView(Button(this).apply {
            text = "+ Neue Ebene"
            setOnClickListener { paintView.addLayer(); paintView.onChange() }
        })
        for (i in paintView.layers.indices.reversed()) layerList.addView(layerRow(i))
    }

    private fun layerRow(i: Int): View {
        val l = paintView.layers[i]
        val tw = (64 * dp).toInt()
        val th = (tw * paintView.docH / paintView.docW).coerceIn(1, 2 * tw)
        val row = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            // Clipped layers are indented under their base, like in other painting apps.
            setPadding(((if (l.clip) 28 else 8) * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt())
            if (i == paintView.active) setBackgroundColor(0xFFCFE3FF.toInt())
            setOnClickListener { paintView.active = i; paintView.onChange() }
            setOnLongClickListener { layerMenu(it, i); true }
        }
        row.addView(ImageView(this).apply {
            setImageBitmap(Bitmap.createScaledBitmap(l.bitmap, tw, th, true))
            setBackgroundColor(paintView.paper)
            alpha = if (l.visible) 1f else 0.35f
        }, LinearLayout.LayoutParams(tw, th))
        val details = listOfNotNull(
            "${(l.opacity * 100).roundToInt()} %",
            blendName(l.blend).takeIf { l.blend != BlendMode.SRC_OVER },
            "gesperrt".takeIf { l.lockAlpha },
            "Schnittmaske".takeIf { l.clip },
        ).joinToString(" · ")
        row.addView(TextView(this).apply {
            text = "${l.name}\n$details"
            setPadding((8 * dp).toInt(), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = if (l.visible) "An" else "Aus"
            minWidth = 0
            setOnClickListener {
                paintView.commitSelection()
                l.visible = !l.visible
                paintView.invalidate()
                paintView.onEdit()
            }
        }, LinearLayout.LayoutParams((56 * dp).toInt(), WRAP_CONTENT))
        row.addView(Button(this).apply {
            text = "⋯"
            minWidth = 0
            setOnClickListener { layerMenu(it, i) }
        }, LinearLayout.LayoutParams((48 * dp).toInt(), WRAP_CONTENT))
        return row
    }

    // Options for layer i; it becomes the active layer first, since the PaintView actions work on the active one.
    private fun layerMenu(anchor: View, i: Int) {
        paintView.active = i
        val l = paintView.layers[i]
        val last = paintView.layers.lastIndex
        menu(anchor, listOfNotNull<Pair<String, () -> Unit>>(
            "Umbenennen…" to { rename(l) },
            "Duplizieren" to { paintView.duplicateLayer() },
            ("Nach oben" to { paintView.moveLayer(1) }).takeIf { i < last },
            ("Nach unten" to { paintView.moveLayer(-1) }).takeIf { i > 0 },
            ("Mit unterer zusammenführen" to { paintView.mergeDown() }).takeIf { i > 0 },
            "Deckkraft: ${(l.opacity * 100).roundToInt()} %" to {
                val slider = SeekBar(this).apply {
                    setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt())
                    max = 100
                    progress = (l.opacity * 100).roundToInt()
                    onChange { l.opacity = it / 100f; paintView.invalidate(); paintView.onEdit() }
                }
                AlertDialog.Builder(this).setTitle("Deckkraft ${l.name}").setView(slider).setPositiveButton("OK", null).show()
            },
            "Modus: ${blendName(l.blend)}" to {
                AlertDialog.Builder(this)
                    .setTitle("Modus ${l.name}")
                    .setItems(BLENDS.map { it.first }.toTypedArray()) { _, which ->
                        l.blend = BLENDS[which].second
                        paintView.invalidate()
                        paintView.onEdit()
                    }
                    .show()
            },
            (if (l.lockAlpha) "✓ " else "") + "Transparenz sperren" to { l.lockAlpha = !l.lockAlpha; paintView.onEdit() },
            (if (l.clip) "✓ " else "") + "Schnittmaske (an Ebene darunter)" to { l.clip = !l.clip; paintView.invalidate(); paintView.onEdit() },
            "Ebene leeren" to { paintView.clear() },
            ("Ebene löschen" to { paintView.deleteLayer() }).takeIf { last > 0 },
        ))
    }

    private fun rename(l: PaintView.Layer) {
        val input = EditText(this).apply {
            setText(l.name)
            setSingleLine()
            selectAll()
        }
        AlertDialog.Builder(this)
            .setTitle("Ebene umbenennen")
            .setView(padded(input))
            .setPositiveButton("OK") { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { l.name = it; paintView.onEdit() }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // Canvas size (presets or custom) and paper color. Replaces the current picture.
    private fun newPictureDialog() {
        val presets = listOf(
            "Bildschirm (${paintView.width} × ${paintView.height})" to (paintView.width to paintView.height),
            "Quadrat (2048 × 2048)" to (2048 to 2048),
            "A4 hoch, 300 dpi (2480 × 3508)" to (2480 to 3508),
            "A4 quer, 300 dpi (3508 × 2480)" to (3508 to 2480),
            "Full HD (1920 × 1080)" to (1920 to 1080),
            "4K (3840 × 2160)" to (3840 to 2160),
        )
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = "Das aktuelle Bild wird ersetzt. Was nicht als Projekt gespeichert ist, geht verloren."
        })
        val group = RadioGroup(this)
        presets.forEachIndexed { i, (label, _) -> group.addView(RadioButton(this).apply { id = i + 1; text = label }) }
        val customId = presets.size + 1
        group.addView(RadioButton(this).apply { id = customId; text = "Eigene Größe" })
        group.check(1)
        box.addView(group)
        fun number(hint: String) = EditText(this).apply {
            this.hint = hint
            inputType = InputType.TYPE_CLASS_NUMBER
            setOnFocusChangeListener { _, focused -> if (focused) group.check(customId) }
        }
        val wIn = number("Breite")
        val hIn = number("Höhe")
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(wIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply { text = " × " })
            addView(hIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        })
        var paper = paintView.paper
        val paperButton = Button(this).apply { text = "Papierfarbe" }
        fun showPaper() {
            paperButton.setBackgroundColor(paper)
            paperButton.setTextColor(if (Color.luminance(paper) > 0.5f) Color.BLACK else Color.WHITE)
        }
        showPaper()
        paperButton.setOnClickListener { pickColor(paper) { paper = it; showPaper() } }
        box.addView(paperButton)

        AlertDialog.Builder(this)
            .setTitle("Neues Bild")
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton("Erstellen") { _, _ ->
                val (w, h) = if (group.checkedRadioButtonId == customId) {
                    (wIn.text.toString().toIntOrNull() ?: 0) to (hIn.text.toString().toIntOrNull() ?: 0)
                } else {
                    presets[group.checkedRadioButtonId - 1].second
                }
                if (w !in 16..MAX_SIDE || h !in 16..MAX_SIDE || w.toLong() * h > MAX_PIXELS) {
                    Toast.makeText(this, "Seiten 16 bis $MAX_SIDE px, höchstens ${MAX_PIXELS / 1_000_000} Megapixel", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                try {
                    paintView.newPicture(w, h, paper)
                    paintView.onEdit()
                } catch (e: OutOfMemoryError) {
                    Toast.makeText(this, "Nicht genug Speicher für $w × $h", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun padded(v: View) = FrameLayout(this).apply {
        setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), 0)
        addView(v)
    }

    // Also save when the app leaves the screen; Android may kill it any time after onStop.
    override fun onStop() {
        super.onStop()
        prefs.edit()
            .putInt("color", paintView.color)
            .putFloat("size", paintView.size)
            .putString("brush", paintView.brush.name)
            .apply()
        paintView.removeCallbacks(autosaveSoon)
        saveAutosave()
    }

    private fun saveAutosave() {
        if (!restored || paintView.layers.isEmpty()) return
        val project = paintView.snapshot()
        autosaveQueue.execute {
            try {
                // Temp file + rename: a kill mid-write never destroys the last good autosave.
                val tmp = File(filesDir, "autosave.tmp")
                tmp.outputStream().use { writeProject(it, project) }
                tmp.renameTo(autosave)
            } catch (e: Throwable) {
                Log.w("YFPaint", "autosave failed", e)
            }
        }
    }

    @Deprecated("Plain Activity result API; no AndroidX in this project.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_SAVE -> {
                val project = paintView.snapshot()
                background("Projekt gespeichert", "Speichern fehlgeschlagen") {
                    contentResolver.openOutputStream(uri, "wt")?.use { writeProject(it, project) } ?: error("Datei nicht beschreibbar")
                }
            }
            REQ_OPEN -> background("Projekt geöffnet", "Öffnen fehlgeschlagen") {
                val project = contentResolver.openInputStream(uri)?.use { readProject(it) } ?: error("Datei nicht lesbar")
                runOnUiThread { paintView.load(project) }
            }
        }
    }

    private fun menu(anchor: View, actions: List<Pair<String, () -> Unit>>) = PopupMenu(this, anchor).apply {
        actions.forEachIndexed { id, (title, _) -> menu.add(0, id, id, title) }
        setOnMenuItemClickListener { actions[it.itemId].second(); paintView.onChange(); true }
        show()
    }

    // HSV picker: hue, saturation, brightness sliders with a live preview.
    private fun pickColor(start: Int, onPick: (Int) -> Unit) {
        val hsv = FloatArray(3).also { Color.colorToHSV(start, it) }
        val preview = View(this).apply { setBackgroundColor(start) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), 0)
            addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, (48 * dp).toInt()))
        }
        listOf("Farbton" to 360, "Sättigung" to 100, "Helligkeit" to 100).forEachIndexed { i, (label, max) ->
            box.addView(TextView(this).apply { text = label; setPadding(0, (16 * dp).toInt(), 0, 0) })
            box.addView(SeekBar(this).apply {
                this.max = max
                progress = if (i == 0) hsv[0].roundToInt() else (hsv[i] * 100).roundToInt()
                onChange {
                    hsv[i] = if (i == 0) it.toFloat() else it / 100f
                    preview.setBackgroundColor(Color.HSVToColor(hsv))
                }
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Farbe")
            .setView(box)
            .setPositiveButton("OK") { _, _ -> onPick(Color.HSVToColor(hsv)) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // Slow file work runs off the UI thread; the result shows as a toast.
    // Throwable, not Exception: a huge or broken file can run out of memory, and the current picture must stay untouched.
    private fun background(done: String, failed: String, work: () -> Unit) {
        thread {
            val message = try {
                work()
                done
            } catch (e: Throwable) {
                "$failed: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }
    }

    // Pictures/YFPaint via MediaStore; needs no storage permission on Android 10+.
    private fun savePng(bitmap: Bitmap) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "yfpaint_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/YFPaint")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        contentResolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: error("cannot open output stream")
    }
}
