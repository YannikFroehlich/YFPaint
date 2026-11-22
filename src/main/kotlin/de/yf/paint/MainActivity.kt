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
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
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

private val COLORS = intArrayOf(
    Color.BLACK, 0xFFE53935.toInt(), 0xFF1E88E5.toInt(),
    0xFF43A047.toInt(), 0xFFFDD835.toInt(), 0xFF8E24AA.toInt(),
)

private val BLENDS = listOf(
    "Normal" to BlendMode.SRC_OVER,
    "Multiplizieren" to BlendMode.MULTIPLY,
    "Negativ multiplizieren" to BlendMode.SCREEN,
    "Ineinanderkopieren" to BlendMode.OVERLAY,
    "Addieren" to BlendMode.PLUS,
)

private fun SeekBar.onChange(f: (Int) -> Unit) = setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) = f(p)
    override fun onStartTrackingTouch(sb: SeekBar) {}
    override fun onStopTrackingTouch(sb: SeekBar) {}
})

class MainActivity : Activity() {
    private lateinit var paintView: PaintView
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
        paintView.onEdit = {
            paintView.removeCallbacks(autosaveSoon)
            paintView.postDelayed(autosaveSoon, AUTOSAVE_DELAY_MS)
        }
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
        fun refresh() {
            (colorChip.background as GradientDrawable).setColor(paintView.color)
            swatches.forEachIndexed { i, v -> v.alpha = if (!paintView.eraser && COLORS[i] == paintView.color) 1f else 0.3f }
            eraserButton.alpha = if (paintView.eraser) 1f else 0.5f
            brushButton.text = paintView.brush.label
            selectButton.text = if (paintView.mode == PaintView.Mode.TRANSFORM) "Fertig" else "Auswahl"
            selectButton.alpha = if (paintView.mode == PaintView.Mode.DRAW) 0.5f else 1f
            // Layers are created at first layout, after onCreate.
            layerButton.text = paintView.layers.getOrNull(paintView.active)?.name ?: "Ebene 1"
        }
        paintView.onChange = { refresh() }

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

        // Layer menu: layers top to bottom (tap = select), then actions on the active layer.
        layerButton.setOnClickListener {
            val actions = ArrayList<Pair<String, () -> Unit>>()
            for (i in paintView.layers.indices.reversed()) {
                val l = paintView.layers[i]
                val label = (if (i == paintView.active) "▶ " else "     ") + l.name + if (l.visible) "" else " (aus)"
                actions += label to { paintView.active = i }
            }
            val l = paintView.layers[paintView.active]
            actions += "Neue Ebene" to { paintView.addLayer() }
            actions += "Deckkraft: ${(l.opacity * 100).roundToInt()} %" to {
                val slider = SeekBar(this).apply {
                    setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (16 * dp).toInt())
                    max = 100
                    progress = (l.opacity * 100).roundToInt()
                    onChange { l.opacity = it / 100f; paintView.invalidate(); paintView.onEdit() }
                }
                AlertDialog.Builder(this).setTitle("Deckkraft ${l.name}").setView(slider).setPositiveButton("OK", null).show()
            }
            actions += "Modus: ${BLENDS.first { it.second == l.blend }.first}" to {
                AlertDialog.Builder(this)
                    .setTitle("Modus ${l.name}")
                    .setItems(BLENDS.map { it.first }.toTypedArray()) { _, which -> l.blend = BLENDS[which].second; paintView.invalidate(); paintView.onEdit() }
                    .show()
            }
            actions += "Ein-/Ausblenden" to { paintView.toggleVisible() }
            actions += "Ebene leeren" to { paintView.clear() }
            if (paintView.layers.size > 1) actions += "Ebene löschen…" to {
                AlertDialog.Builder(this)
                    .setMessage("${l.name} löschen? Das lässt sich nicht rückgängig machen.")
                    .setPositiveButton("Löschen") { _, _ -> paintView.deleteLayer(); refresh() }
                    .setNegativeButton("Abbrechen", null)
                    .show()
            }
            menu(layerButton, actions)
        }
        bar.addView(layerButton)

        fun button(label: String, action: (Button) -> Unit) =
            bar.addView(Button(this).apply { text = label; setOnClickListener { action(this); refresh() } })
        button("Undo") { paintView.undo() }
        button("Redo") { paintView.redo() }
        button("Einpassen") { paintView.fit() }
        button("Datei") { anchor ->
            menu(anchor, listOf(
                "Neues Bild…" to {
                    AlertDialog.Builder(this)
                        .setMessage("Neues Bild anfangen? Das aktuelle Bild geht verloren, wenn du es nicht als Projekt gespeichert hast.")
                        .setPositiveButton("Neues Bild") { _, _ -> paintView.newPicture() }
                        .setNegativeButton("Abbrechen", null)
                        .show()
                },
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
