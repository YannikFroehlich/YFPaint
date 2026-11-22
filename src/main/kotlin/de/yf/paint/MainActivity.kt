package de.yf.paint

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.MotionEvent
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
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
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import org.json.JSONArray

private const val REQ_SAVE = 1
private const val REQ_OPEN = 2
private const val REQ_IMPORT = 3
private const val REQ_CAMERA = 4
private const val REQ_REFERENCE = 5
private const val REQ_PSD = 6
private const val REQ_ZIP = 7
private const val REQ_BACKUP = 8
private const val REQ_RESTORE = 9
// Gallery files that go into a backup, relative to the pictures folder. Restore accepts nothing else (no paths
// outside the folder, no other files).
private val BACKUP_NAME = Regex("""\d+(\.yfpaint|\.png|\.name|-frames/\d+\.jpg|-versions/\d+\.(yfpaint|png|name))""")
// Versions: one when you leave a changed picture (other picture, app in background) and at most every
// VERSION_EVERY_MS while painting. The newest MAX_AUTO_VERSIONS automatic ones are kept, named ones until deleted.
private const val VERSION_EVERY_MS = 10 * 60_000L
private const val MAX_AUTO_VERSIONS = 20
// Largest single file a restore writes; anything bigger is not from YF Paint.
private const val MAX_BACKUP_ENTRY = 1L shl 30

private fun pictures(n: Int) = if (n == 1) "1 Bild" else "$n Bilder"
// Gallery thumbnails and timelapse frames: long side in pixels.
private const val THUMB_SIDE = 400
private const val FRAME_SIDE = 1280
// A timelapse frame is taken this long after the last change, so a stroke in progress is never half recorded.
private const val FRAME_DELAY_MS = 400L
// Toolbar shows this many palette colors; the color dialog shows all.
private const val TOOLBAR_SWATCHES = 10
private val FONTS = listOf("Normal" to "sans-serif", "Serif" to "serif", "Mono" to "monospace", "Locker" to "casual", "Schreibschrift" to "cursive")
// Autosave runs this long after the last edit, so a crash loses at most a few seconds of work.
private const val AUTOSAVE_DELAY_MS = 2000L
// Largest canvas: 8192 px per side (the file format's limit) and 16.7 MP (~67 MB per layer).
private const val MAX_SIDE = 8192
private const val MAX_PIXELS = 4096 * 4096
private const val MAX_SIZE = 200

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

// One slider in the brush editor.
private class Param(val label: String, val min: Float, val max: Float, val get: (Brush) -> Float, val set: (Brush, Float) -> Brush)

private val BRUSH_PARAMS = listOf(
    "Kopf" to listOf(
        Param("Härte (Form Rund)", 0f, 1f, { it.hardness }) { b, v -> b.copy(hardness = v) },
        Param("Rundheit", 0.05f, 1f, { it.roundness }) { b, v -> b.copy(roundness = v) },
        Param("Winkel °", 0f, 180f, { it.angle }) { b, v -> b.copy(angle = v) },
        Param("Winkel-Zufall", 0f, 1f, { it.angleJitter }) { b, v -> b.copy(angleJitter = v) },
    ),
    "Strich" to listOf(
        Param("Abstand (0 = glatte Linie, ohne Kopf-Einstellungen)", 0f, 1f, { it.spacing }) { b, v -> b.copy(spacing = v) },
        Param("Streuung", 0f, 2f, { it.scatter }) { b, v -> b.copy(scatter = v) },
        Param("Größe-Zufall", 0f, 1f, { it.sizeJitter }) { b, v -> b.copy(sizeJitter = v) },
    ),
    "Farbe" to listOf(
        Param("Deckkraft", 0.05f, 1f, { it.opacity }) { b, v -> b.copy(opacity = v) },
        Param("Fluss", 0.01f, 1f, { it.flow }) { b, v -> b.copy(flow = v) },
        Param("Fluss-Zufall", 0f, 1f, { it.flowJitter }) { b, v -> b.copy(flowJitter = v) },
        Param("Körnung", 0f, 1f, { it.grain }) { b, v -> b.copy(grain = v) },
        Param("Verwischen (0 = malt Farbe)", 0f, 1f, { it.smudge }) { b, v -> b.copy(smudge = v) },
    ),
    "Dynamik" to listOf(
        Param("Druck → Größe", 0f, 1f, { it.pressureSize }) { b, v -> b.copy(pressureSize = v) },
        Param("Mindestgröße", 0f, 1f, { it.minSize }) { b, v -> b.copy(minSize = v) },
        Param("Druck → Fluss", 0f, 1f, { it.pressureFlow }) { b, v -> b.copy(pressureFlow = v) },
        Param("Neigung → Größe", 0f, 3f, { it.tiltSize }) { b, v -> b.copy(tiltSize = v) },
        Param("Tempo → Größe (links dünner, rechts breiter)", -1f, 1f, { it.velocitySize }) { b, v -> b.copy(velocitySize = v) },
    ),
)

// Curve slider 0..100 <-> gamma 1/3..3, 50 = linear.
private fun gammaOf(progress: Int) = 3f.pow((progress - 50) / 50f)
private fun progressOf(gamma: Float) = (50 + 50 * ln(gamma) / ln(3f)).roundToInt().coerceIn(0, 100)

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
    // Gallery: every picture is pictures/<id>.yfpaint with a thumbnail <id>.png and timelapse frames in <id>-frames/.
    // The current one is autosaved; its id is in the prefs.
    private val picturesDir by lazy { File(filesDir, "pictures").apply { mkdirs() } }
    private var currentId = ""
    private fun pictureFile(id: String) = File(picturesDir, "$id.yfpaint")
    private fun thumbFile(id: String) = File(picturesDir, "$id.png")
    // A picture's name, if it has one: a small text file next to it, so renaming never rewrites the picture.
    private fun nameFile(id: String) = File(picturesDir, "$id.name")
    private fun nameOf(id: String) = runCatching { nameFile(id).readText().trim().take(100) }.getOrNull()?.ifEmpty { null }
    private fun setName(id: String, name: String?) {
        if (name.isNullOrBlank()) nameFile(id).delete() else nameFile(id).writeText(name.trim().take(100))
    }
    private fun framesDir(id: String) = File(picturesDir, "$id-frames")
    // Earlier states of a picture: <id>-versions/<time>.yfpaint with <time>.png thumbnail and optional <time>.name.
    private fun versionsDir(id: String) = File(picturesDir, "$id-versions")
    private fun newId() = System.currentTimeMillis().toString()
    private fun setCurrent(id: String) {
        currentId = id
        prefs.edit().putString("current", id).apply()
        changedSinceVersion = false
        lastVersionTime = System.currentTimeMillis()
    }
    // UI thread: whether the current picture changed since its last version, and when that version was made.
    private var changedSinceVersion = false
    private var lastVersionTime = System.currentTimeMillis()
    // Timelapse: a small frame of the picture after each change (debounced), written on the save queue.
    private val captureFrame = Runnable {
        if (!restored || paintView.docW == 0) return@Runnable
        val b = paintView.preview(FRAME_SIDE)
        val dir = framesDir(currentId)
        autosaveQueue.execute {
            try {
                dir.mkdirs()
                File(dir, "%06d.jpg".format(dir.list()?.size ?: 0)).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            } catch (e: Throwable) {
                Log.w("YFPaint", "timelapse frame failed", e)
            }
            b.recycle()
        }
    }
    // One thread, saves run in order: an older snapshot can never overwrite a newer one.
    private val autosaveQueue = Executors.newSingleThreadExecutor()
    private var restored = false
    private val prefs by lazy { getSharedPreferences("tools", MODE_PRIVATE) }
    // snapshot() commits a floating selection, so while one floats the save waits instead of interrupting it.
    private val autosaveSoon = object : Runnable {
        override fun run() {
            if (paintView.mode != PaintView.Mode.TRANSFORM) saveAutosave() else paintView.postDelayed(this, AUTOSAVE_DELAY_MS)
        }
    }
    // Saved colors: the toolbar shows the first ones, the color dialog all of them.
    private val palette = ArrayList<Int>()
    private lateinit var swatchBar: LinearLayout
    // Reference picture over the canvas: drag to move, pinch to resize, tap to pick a color from it.
    private lateinit var refView: ImageView
    private var refBitmap: Bitmap? = null
    private val refFile by lazy { File(filesDir, "reference.png") }
    // Camera photo target while the camera app is open.
    // ponytail: lost if Android kills the app while the camera is open; keep it in onSaveInstanceState if that happens.
    private var pendingPhoto: Uri? = null
    private var textSize = 96f
    private var textFont = 0
    private var textBold = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        paintView = PaintView(this)
        dp = resources.displayMetrics.density
        // Last used tools; the eraser always starts off.
        loadCustomBrushes()
        paintView.color = prefs.getInt("color", paintView.color)
        paintView.size = prefs.getFloat("size", paintView.size).coerceIn(1f, MAX_SIZE.toFloat())
        paintView.brush = (Brushes.presets + customBrushes).find { it.name == prefs.getString("brush", null) } ?: paintView.brush
        paintView.curves = Curves(
            prefs.getFloat("curvePressure", 1f), prefs.getFloat("curveTilt", 1f), prefs.getFloat("curveVelocity", 1f),
        )
        paintView.fillTolerance = prefs.getFloat("fillTolerance", paintView.fillTolerance)
        paintView.fillAll = prefs.getBoolean("fillAll", paintView.fillAll)
        paintView.shapeFill = prefs.getBoolean("shapeFill", paintView.shapeFill)
        paintView.smoothing = prefs.getFloat("smoothing", paintView.smoothing)
        paintView.snap = prefs.getBoolean("snap", true)
        palette += runCatching {
            val arr = JSONArray(prefs.getString("palette", null) ?: error("none"))
            List(arr.length()) { arr.getInt(it) or 0xFF000000.toInt() }
        }.getOrElse { COLORS.toList() }
        paintView.onText = { x, y -> textDialog(x, y) }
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
        val toolButton = Button(this)
        val symButton = Button(this)
        val selectButton = Button(this)
        val layerButton = Button(this)
        val guideButton = Button(this)
        swatchBar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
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
            for (k in 0 until swatchBar.childCount) {
                swatchBar.getChildAt(k).alpha = if (!paintView.eraser && palette[k] == paintView.color) 1f else 0.3f
            }
            eraserButton.alpha = if (paintView.eraser) 1f else 0.5f
            pipetteButton.alpha = if (paintView.picking) 1f else 0.5f
            brushButton.text = paintView.brush.name
            toolButton.text = paintView.tool.label
            symButton.text = paintView.symType?.let { if (it == SymType.RADIAL || it == SymType.KALEIDO) "${it.label} ${paintView.symN}" else it.label } ?: "Symmetrie"
            symButton.alpha = if (paintView.symType == null) 0.5f else 1f
            selectButton.text = when (paintView.mode) {
                PaintView.Mode.TRANSFORM -> "Transformieren ▾"
                PaintView.Mode.SELECT -> "Auswahl: ${paintView.selTool.label}"
                PaintView.Mode.DRAW, PaintView.Mode.GUIDE -> "Auswahl"
            }
            selectButton.alpha = if (paintView.mode == PaintView.Mode.DRAW && paintView.selMask == null) 0.5f else 1f
            guideButton.text = if (paintView.mode == PaintView.Mode.GUIDE) "Hilfslinien: Fertig" else paintView.guide?.type?.label ?: "Hilfen"
            guideButton.alpha = if (paintView.guide == null && refBitmap == null) 0.5f else 1f
            // Layers are created at first layout, after onCreate.
            layerButton.text = (paintView.layers.getOrNull(paintView.active)?.name ?: "Ebene 1") +
                if (paintView.editMask && paintView.layers.getOrNull(paintView.active)?.mask != null) " (Maske)" else ""
            refreshLayers()
        }
        paintView.onChange = { refresh() }
        paintView.onEdit = {
            changedSinceVersion = true
            paintView.removeCallbacks(autosaveSoon)
            paintView.postDelayed(autosaveSoon, AUTOSAVE_DELAY_MS)
            paintView.removeCallbacks(captureFrame)
            paintView.postDelayed(captureFrame, FRAME_DELAY_MS)
            refresh()
        }

        colorChip.setOnClickListener {
            pickColor(paintView.color) { paintView.color = it; paintView.eraser = false; refresh() }
        }
        bar.addView(colorChip)
        bar.addView(swatchBar)
        refreshSwatches()
        eraserButton.setOnClickListener { paintView.eraser = !paintView.eraser; refresh() }
        bar.addView(eraserButton)
        // Pipette: the next touch takes the color from the picture. A long finger press does the same anytime.
        pipetteButton.setOnClickListener { paintView.picking = !paintView.picking; refresh() }
        bar.addView(pipetteButton)

        brushButton.setOnClickListener { brushPicker() }
        bar.addView(brushButton)

        // Tool: brush, fill, gradients, shapes; options for all of them.
        toolButton.setOnClickListener {
            menu(toolButton, Tool.entries.map { t -> t.label to { paintView.tool = t } } + ("Optionen…" to { toolOptions() }))
        }
        bar.addView(toolButton)
        symButton.setOnClickListener {
            menu(symButton, listOf<Pair<String, () -> Unit>>("Aus" to { paintView.symType = null }) + SymType.entries.map { s ->
                s.label to {
                    if (s == SymType.RADIAL || s == SymType.KALEIDO) askSegments(s) else paintView.symType = s
                }
            })
        }
        bar.addView(symButton)

        selectButton.setOnClickListener { selectionMenu(selectButton) }
        bar.addView(selectButton)
        guideButton.setOnClickListener {
            if (paintView.mode == PaintView.Mode.GUIDE) {
                paintView.endGuideEdit()
                refresh()
            } else {
                guideMenu(guideButton)
            }
        }
        bar.addView(guideButton)

        bar.addView(SeekBar(this).apply {
            min = 1
            max = MAX_SIZE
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
        // Long press: slider through all undo steps.
        bar.addView(Button(this).apply {
            text = "Undo"
            setOnClickListener { paintView.undo(); refresh() }
            setOnLongClickListener { historySlider(); true }
        })
        button("Redo") { paintView.redo() }
        button("Bild") { anchor -> imageMenu(anchor) }
        button("Einpassen") { paintView.fit() }
        button("Spiegeln") { paintView.flipView() }
        button("Galerie") { gallery() }
        button("Datei") { anchor ->
            menu(anchor, listOf(
                "Neues Bild…" to { newPictureDialog() },
                "Öffnen (.yfpaint, .psd)…" to { openDocument() },
                "Versionen…" to { versionsDialog(currentId) },
                "Papierfarbe…" to { pickColor(paintView.paper) { paintView.paper = it; paintView.onEdit() } },
                "Bild importieren (neue Ebene)…" to {
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
                        REQ_IMPORT,
                    )
                },
                "Foto aufnehmen (neue Ebene)…" to { takePhoto() },
                "Exportieren…" to { exportMenu(anchor) },
                "Galerie sichern (ZIP)…" to {
                    val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.GERMANY).format(java.util.Date())
                    startActivityForResult(
                        Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                            .putExtra(Intent.EXTRA_TITLE, "YFPaint-Galerie-$date.zip"),
                        REQ_BACKUP,
                    )
                },
                "Galerie wiederherstellen…" to {
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                        REQ_RESTORE,
                    )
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
            refView = referenceView()
            addView(FrameLayout(this@MainActivity).apply {
                addView(paintView)
                addView(wet.view)
                addView(refView, FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.START))
                addView(layerPanel, FrameLayout.LayoutParams((280 * dp).toInt(), MATCH_PARENT, Gravity.END))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        })
        thread {
            val b = runCatching { if (refFile.exists()) BitmapFactory.decodeFile(refFile.path) else null }.getOrNull()
            if (b != null) runOnUiThread { showReference(b) }
        }

        // Restore the last picture. Until this is done, onStop must not overwrite the autosave with the empty start canvas.
        // Before the gallery there was one autosave.yfpaint; it becomes the first gallery picture.
        currentId = prefs.getString("current", null) ?: newId().also { id ->
            File(filesDir, "autosave.yfpaint").takeIf { it.exists() }?.renameTo(pictureFile(id))
            setCurrent(id)
        }
        val startFile = pictureFile(currentId)
        thread {
            val result = runCatching { if (startFile.exists()) startFile.inputStream().use { readProject(it) } else null }
            runOnUiThread {
                result.onSuccess { p -> p?.let { paintView.load(it) } }.onFailure {
                    // Keep the broken file aside (not listed in the gallery) instead of overwriting it on the next autosave.
                    startFile.renameTo(File(picturesDir, "$currentId.yfpaint.defekt"))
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
            l.mask?.let { if (paintView.editMask && i == paintView.active) "Maske (wird bearbeitet)" else "Maske" },
            l.adjust?.let { "Einstellung: ${it.kind.label}" },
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
        ) + maskItems(l))
    }

    // Mask entries for a normal layer, "edit settings" for an adjustment layer.
    private fun maskItems(l: PaintView.Layer): List<Pair<String, () -> Unit>> {
        val pv = paintView
        val a = l.adjust
        if (a != null) {
            return if (a.kind.params.isEmpty()) emptyList()
            else listOf("Einstellung bearbeiten…" to { filterDialog(a.kind, whole = true, start = a.params) { pv.setAdjust(l, it) } })
        }
        if (l.mask == null) return listOfNotNull(
            "Maske hinzufügen" to { pv.addMask(fromSelection = false) },
            ("Maske aus Auswahl" to { pv.addMask(fromSelection = true) }).takeIf { pv.selMask != null },
        )
        return listOf(
            (if (pv.editMask) "✓ " else "") + "Maske bearbeiten (Malen zeigt, Radierer verbirgt)" to { pv.editMask = !pv.editMask },
            "Maske anwenden" to { pv.applyMask() },
            "Maske löschen" to { pv.deleteMask() },
        )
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
            text = "Das aktuelle Bild bleibt in der Galerie."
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
                    saveAutosave(leaving = true)
                    paintView.newPicture(w, h, paper)
                    setCurrent(newId())
                    paintView.onEdit()
                    changedSinceVersion = false // no version of the empty canvas
                } catch (e: OutOfMemoryError) {
                    Toast.makeText(this, "Nicht genug Speicher für $w × $h", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private val customBrushes = ArrayList<Brush>()

    private fun loadCustomBrushes() {
        runCatching {
            val arr = JSONArray(prefs.getString("brushes", "[]"))
            for (i in 0 until arr.length()) customBrushes += Brush.fromJson(arr.getJSONObject(i))
        }.onFailure { Log.w("YFPaint", "custom brushes unreadable", it) }
    }

    private fun storeCustomBrushes() =
        prefs.edit().putString("brushes", JSONArray(customBrushes.map { it.toJson() }).toString()).apply()

    // Brush list with a sample stroke each. Tap = use it.
    private fun brushPicker() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val pw = (220 * dp).toInt()
        val ph = (44 * dp).toInt()
        lateinit var dialog: AlertDialog
        for (b in Brushes.presets + customBrushes) {
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding((16 * dp).toInt(), (2 * dp).toInt(), (16 * dp).toInt(), (2 * dp).toInt())
                if (b == paintView.brush) setBackgroundColor(0xFFCFE3FF.toInt())
                addView(ImageView(this@MainActivity).apply {
                    setImageBitmap(brushPreview(b, paintView.curves, pw, ph, Color.BLACK))
                }, LinearLayout.LayoutParams(pw, ph))
                addView(TextView(this@MainActivity).apply {
                    text = if (b.custom) "${b.name} (eigen)" else b.name
                    setPadding((12 * dp).toInt(), 0, 0, 0)
                })
                setOnClickListener {
                    paintView.brush = b
                    paintView.eraser = false
                    paintView.onChange()
                    dialog.dismiss()
                }
            })
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Pinsel")
            .setView(ScrollView(this).apply { addView(list) })
            .setPositiveButton("Bearbeiten…") { _, _ -> brushEditor(paintView.brush) }
            .setNeutralButton("Stift-Kalibrierung…") { _, _ -> calibration() }
            .setNegativeButton("Schließen", null)
            .show()
    }

    // Editing a built-in brush saves a new own brush; editing an own brush overwrites it.
    private fun brushEditor(original: Brush) {
        var edited = original
        val pw = (300 * dp).toInt()
        val ph = (64 * dp).toInt()
        val preview = ImageView(this)
        fun update() = preview.setImageBitmap(brushPreview(edited, paintView.curves, pw, ph, Color.BLACK))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameIn = EditText(this).apply {
            setText(original.name)
            setSingleLine()
            hint = "Name"
        }
        box.addView(nameIn)
        box.addView(preview, LinearLayout.LayoutParams(pw, ph))
        fun header(t: String) = TextView(this).apply {
            text = t
            textSize = 18f
            setPadding(0, (16 * dp).toInt(), 0, (4 * dp).toInt())
        }

        box.addView(header("Form"))
        val tipButtons = ArrayList<Button>()
        fun refreshTips() = tipButtons.forEachIndexed { i, b -> b.alpha = if (Tip.entries[i] == edited.tip) 1f else 0.4f }
        box.addView(LinearLayout(this).apply {
            Tip.entries.forEach { t ->
                val b = Button(this@MainActivity).apply {
                    text = t.label
                    minWidth = 0
                    setOnClickListener { edited = edited.copy(tip = t); refreshTips(); update() }
                }
                tipButtons += b
                addView(b)
            }
        })
        refreshTips()
        box.addView(CheckBox(this).apply {
            text = "Winkel folgt der Strichrichtung"
            isChecked = edited.followStroke
            setOnCheckedChangeListener { _, on -> edited = edited.copy(followStroke = on); update() }
        })

        for ((section, params) in BRUSH_PARAMS) {
            box.addView(header(section))
            for (p in params) {
                val label = TextView(this)
                fun show() { label.text = "${p.label}: ${"%.2f".format(p.get(edited))}" }
                show()
                box.addView(label)
                box.addView(SeekBar(this).apply {
                    max = 100
                    progress = ((p.get(edited) - p.min) / (p.max - p.min) * 100).roundToInt()
                    onChange {
                        edited = p.set(edited, p.min + (p.max - p.min) * it / 100f)
                        show()
                        update()
                    }
                })
            }
        }
        update()

        val builder = AlertDialog.Builder(this)
            .setTitle(if (original.custom) "Pinsel bearbeiten" else "Neuer Pinsel aus „${original.name}“")
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton("Speichern") { _, _ ->
                val name = uniqueBrushName(nameIn.text.toString().trim().ifEmpty { "Eigener Pinsel" }, original.takeIf { it.custom })
                val saved = edited.copy(name = name, custom = true)
                val i = customBrushes.indexOf(original)
                if (original.custom && i >= 0) customBrushes[i] = saved else customBrushes += saved
                storeCustomBrushes()
                paintView.brush = saved
                paintView.eraser = false
                paintView.onChange()
            }
            .setNegativeButton("Abbrechen", null)
        if (original.custom) builder.setNeutralButton("Löschen") { _, _ ->
            customBrushes.remove(original)
            storeCustomBrushes()
            if (paintView.brush == original) paintView.brush = Brushes.presets[0]
            paintView.onChange()
        }
        builder.show()
    }

    private fun uniqueBrushName(name: String, except: Brush?): String {
        val taken = (Brushes.presets + customBrushes).filter { it !== except }.map { it.name }.toSet()
        if (name !in taken) return name
        var n = 2
        while ("$name $n" in taken) n++
        return "$name $n"
    }

    // Pen response curves for all brushes: pressure, tilt and speed.
    private fun calibration() {
        var cv = paintView.curves
        val pw = (300 * dp).toInt()
        val ph = (64 * dp).toInt()
        val preview = ImageView(this)
        fun update() = preview.setImageBitmap(brushPreview(paintView.brush, cv, pw, ph, Color.BLACK))
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = "Mitte = gleichmäßig. Links: reagiert schon bei wenig Druck, Neigung oder Tempo. Rechts: erst bei viel."
        })
        box.addView(preview, LinearLayout.LayoutParams(pw, ph))
        listOf<Triple<String, (Curves) -> Float, (Curves, Float) -> Curves>>(
            Triple("Druck", { it.pressure }, { c, g -> c.copy(pressure = g) }),
            Triple("Neigung", { it.tilt }, { c, g -> c.copy(tilt = g) }),
            Triple("Tempo", { it.velocity }, { c, g -> c.copy(velocity = g) }),
        ).forEach { (label, get, set) ->
            box.addView(TextView(this).apply { text = label; setPadding(0, (12 * dp).toInt(), 0, 0) })
            box.addView(SeekBar(this).apply {
                max = 100
                progress = progressOf(get(cv))
                onChange { cv = set(cv, gammaOf(it)); update() }
            })
        }
        update()
        AlertDialog.Builder(this)
            .setTitle("Stift-Kalibrierung")
            .setView(padded(box))
            .setPositiveButton("OK") { _, _ -> paintView.curves = cv }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // Selection tools and what to do with a selection; while transforming: finish, flip, cancel.
    private fun selectionMenu(anchor: View) {
        val pv = paintView
        if (pv.mode == PaintView.Mode.TRANSFORM) {
            menu(anchor, listOf(
                "Fertig" to { pv.commitSelection() },
                "Horizontal spiegeln" to { pv.flipFloating(true) },
                "Vertikal spiegeln" to { pv.flipFloating(false) },
                "Abbrechen" to { pv.undo() },
            ))
            return
        }
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (pv.mode == PaintView.Mode.SELECT) items += "Auswählen beenden" to { pv.cancelSelect() }
        // Tools in their own menu, so the list fits on screen in landscape too.
        items += "Auswählen…" to {
            val tools = ArrayList<Pair<String, () -> Unit>>()
            SelTool.entries.forEach { t -> tools += t.label to { pv.startSelect(t) } }
            tools += "Verknüpfung: ${pv.selCombine.label}" to {
                pv.selCombine = SelCombine.entries[(pv.selCombine.ordinal + 1) % SelCombine.entries.size]
            }
            tools += "Alles auswählen" to { pv.selectAll() }
            menu(anchor, tools)
        }
        val sel = pv.selMask != null
        if (sel) {
            items += "Auswahl umkehren" to { pv.invertSelection() }
            items += "Weiche Kante…" to { featherDialog() }
            items += "Auswahl aufheben" to { pv.deselect() }
            items += "Auswahl füllen" to { pv.fillSelection() }
            items += "Auswahl leeren" to { pv.clear() }
        }
        val what = if (sel) "" else " (ganze Ebene)"
        TransformKind.entries.forEach { k -> items += k.label + what to { pv.startTransform(k) } }
        items += "Kopieren$what" to { pv.copySelection() }
        items += "Ausschneiden$what" to { pv.cutSelection() }
        if (pv.hasClipboard) items += "Einfügen (neue Ebene)" to { pv.paste() }
        menu(anchor, items)
    }

    private fun featherDialog() {
        val label = TextView(this)
        val bar = SeekBar(this).apply {
            min = 1
            max = 100
            progress = 10
            onChange { label.text = "Radius: $it px" }
        }
        label.text = "Radius: 10 px"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(bar)
        }
        AlertDialog.Builder(this)
            .setTitle("Weiche Kante")
            .setView(padded(box))
            .setPositiveButton("OK") { _, _ -> paintView.featherSelection(bar.progress.toFloat()) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // Adjustments and filters on the active layer (or its mask), adjustment layers, crop and resize.
    private fun imageMenu(anchor: View) {
        val pv = paintView
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (k in FilterKind.entries) items += (k.label + if (k.params.isEmpty()) "" else "…") to {
            if (k.params.isEmpty()) runFilter(k, FloatArray(0)) else filterDialog(k, whole = false, start = k.defaults()) { runFilter(k, it) }
        }
        items += "Einstellungsebene…" to {
            menu(anchor, FilterKind.entries.filter { it.matrix }.map { k ->
                k.label to {
                    if (k.params.isEmpty()) pv.addAdjustment(k, FloatArray(0))
                    else filterDialog(k, whole = true, start = k.defaults()) { pv.addAdjustment(k, it) }
                }
            })
        }
        items += "Auf Auswahl zuschneiden" to {
            if (!pv.cropToSelection()) Toast.makeText(this, "Erst einen Bereich auswählen", Toast.LENGTH_SHORT).show()
        }
        items += "Größe ändern…" to { resizeDialog() }
        menu(anchor, items)
    }

    // A filter on the whole layer can take seconds: it runs in the background behind a modal "please wait" dialog,
    // which also keeps the pen and fingers off the picture until it is done.
    private fun runFilter(kind: FilterKind, params: FloatArray) {
        val wait = AlertDialog.Builder(this)
            .setTitle(kind.label)
            .setView(padded(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, (16 * dp).toInt())
                addView(android.widget.ProgressBar(this@MainActivity))
                addView(TextView(this@MainActivity).apply {
                    text = "Wird berechnet…"
                    setPadding((16 * dp).toInt(), 0, 0, 0)
                })
            }))
            .setCancelable(false)
            .show()
        paintView.applyFilter(kind, params) { error ->
            wait.dismiss()
            if (error != null) Toast.makeText(this, "${kind.label} fehlgeschlagen: ${error.message ?: error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            paintView.onChange()
        }
    }

    // Sliders for the filter's settings with a small preview. whole = preview the whole picture (adjustment layers).
    private fun filterDialog(kind: FilterKind, whole: Boolean, start: FloatArray, onOk: (FloatArray) -> Unit) {
        val values = start.copyOf()
        val src = paintView.previewSource(whole, (320 * dp).toInt())
        val scale = src.width.toFloat() / paintView.docW
        val preview = ImageView(this).apply {
            if (!whole) setBackgroundColor(paintView.paper)
            adjustViewBounds = true
        }
        fun update() {
            val ps = FloatArray(values.size) { i -> if (kind.params[i].spatial) maxOf(1f, values[i] * scale) else values[i] }
            preview.setImageBitmap(Filters.apply(src, kind, ps))
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(preview, LinearLayout.LayoutParams(src.width, src.height))
        kind.params.forEachIndexed { i, p ->
            val label = TextView(this)
            fun show() { label.text = "${p.label}: ${"%.1f".format(values[i])}" }
            show()
            box.addView(label)
            box.addView(SeekBar(this).apply {
                max = 200
                progress = ((values[i] - p.min) / (p.max - p.min) * 200).roundToInt()
                onChange {
                    values[i] = p.min + (p.max - p.min) * it / 200f
                    show()
                    update()
                }
            })
        }
        update()
        AlertDialog.Builder(this)
            .setTitle(kind.label)
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton("OK") { _, _ -> onOk(values) }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    private fun resizeDialog() {
        val pv = paintView
        fun number(v: Int) = EditText(this).apply {
            setText(v.toString())
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val wIn = number(pv.docW)
        val hIn = number(pv.docH)
        val keep = CheckBox(this).apply {
            text = "Seitenverhältnis behalten (Höhe aus der Breite)"
            isChecked = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(this@MainActivity).apply { text = "Alle Ebenen werden skaliert. Der Undo-Verlauf beginnt danach neu." })
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(wIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(TextView(this@MainActivity).apply { text = " × " })
                addView(hIn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
            addView(keep)
        }
        AlertDialog.Builder(this)
            .setTitle("Größe ändern")
            .setView(padded(box))
            .setPositiveButton("OK") { _, _ ->
                val w = wIn.text.toString().toIntOrNull() ?: 0
                val h = if (keep.isChecked) (w.toLong() * pv.docH / pv.docW).toInt() else hIn.text.toString().toIntOrNull() ?: 0
                if (w !in 16..MAX_SIDE || h !in 16..MAX_SIDE || w.toLong() * h > MAX_PIXELS) {
                    Toast.makeText(this, "Seiten 16 bis $MAX_SIDE px, höchstens ${MAX_PIXELS / 1_000_000} Megapixel", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                try {
                    pv.resizeCanvas(w, h)
                } catch (e: OutOfMemoryError) {
                    Toast.makeText(this, "Nicht genug Speicher für $w × $h", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // Settings for fill, shapes and stroke smoothing.
    private fun toolOptions() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun slider(label: String, value: Float, set: (Float) -> Unit) {
            val text = TextView(this)
            fun show(v: Float) { text.text = "$label: ${(v * 100).roundToInt()} %" }
            show(value)
            box.addView(text)
            box.addView(SeekBar(this).apply {
                max = 100
                progress = (value * 100).roundToInt()
                onChange { show(it / 100f); set(it / 100f) }
            })
        }
        slider("Füllen, Zauberstab, Farbbereich: Toleranz", paintView.fillTolerance) { paintView.fillTolerance = it }
        box.addView(CheckBox(this).apply {
            text = "Füllen, Zauberstab, Farbbereich: Bild als Ganzes (alle sichtbaren Ebenen)"
            isChecked = paintView.fillAll
            setOnCheckedChangeListener { _, on -> paintView.fillAll = on }
        })
        box.addView(CheckBox(this).apply {
            text = "Rechteck und Ellipse gefüllt"
            isChecked = paintView.shapeFill
            setOnCheckedChangeListener { _, on -> paintView.shapeFill = on }
        })
        slider("Strich-Glättung", paintView.smoothing) { paintView.smoothing = it }
        box.addView(TextView(this).apply {
            text = "Verflüssigen (Größe = Pinselgröße):"
            setPadding(0, (12 * dp).toInt(), 0, 0)
        })
        box.addView(RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            LiquifyMode.entries.forEachIndexed { i, m -> addView(RadioButton(this@MainActivity).apply { id = i + 1; text = m.label }) }
            check(paintView.liquifyMode.ordinal + 1)
            setOnCheckedChangeListener { _, id -> paintView.liquifyMode = LiquifyMode.entries[id - 1] }
        })
        slider("Verflüssigen: Stärke", paintView.liquifyStrength) { paintView.liquifyStrength = it.coerceAtLeast(0.05f) }
        box.addView(TextView(this).apply {
            text = "Tipp: Am Ende eines Strichs den Stift kurz ruhig halten macht eine gerade Linie, Ellipse oder ein Rechteck daraus."
            setPadding(0, (12 * dp).toInt(), 0, 0)
        })
        AlertDialog.Builder(this).setTitle("Werkzeug-Optionen").setView(padded(box)).setPositiveButton("OK", null).show()
    }

    // Number of segments for radial and kaleidoscope symmetry.
    private fun askSegments(type: SymType) {
        val label = TextView(this)
        val bar = SeekBar(this).apply {
            min = 2
            max = 16
            progress = paintView.symN
            onChange { label.text = "$it Segmente" }
        }
        label.text = "${paintView.symN} Segmente"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(bar)
        }
        AlertDialog.Builder(this)
            .setTitle(type.label)
            .setView(padded(box))
            .setPositiveButton("OK") { _, _ ->
                paintView.symN = bar.progress
                paintView.symType = type
                paintView.onChange()
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // Toolbar swatches = the first palette colors.
    private fun refreshSwatches() {
        swatchBar.removeAllViews()
        for (c in palette.take(TOOLBAR_SWATCHES)) swatchBar.addView(View(this).apply {
            setBackgroundColor(c)
            setOnClickListener { paintView.color = c; paintView.eraser = false; paintView.onChange() }
        }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()).apply { marginEnd = (8 * dp).toInt() })
    }

    private fun storePalette() {
        prefs.edit().putString("palette", JSONArray(palette).toString()).apply()
        refreshSwatches()
        paintView.onChange()
    }

    // Perspective/isometric guides, snapping, reference picture.
    private fun guideMenu(anchor: View) {
        val pv = paintView
        val g = pv.guide
        val items = ArrayList<Pair<String, () -> Unit>>()
        for (t in GuideType.entries) items += (if (g?.type == t) "✓ " else "") + t.label to {
            if (g?.type != t) pv.guide = Guide.default(t, pv.docW, pv.docH)
            pv.onEdit()
        }
        if (g != null) {
            items += "Hilfslinien aus" to { pv.guide = null; pv.onEdit() }
            items += "Punkte verschieben" to { pv.startGuideEdit() }
            items += (if (pv.snap) "✓ " else "") + "Pinsel rastet an Linien ein" to { pv.snap = !pv.snap }
        }
        items += "Referenzbild öffnen…" to {
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
                REQ_REFERENCE,
            )
        }
        if (refBitmap != null) items += "Referenzbild schließen" to {
            showReference(null)
            refFile.delete()
        }
        menu(anchor, items)
    }

    private fun referenceView() = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        elevation = 6 * dp
        visibility = View.GONE
        translationX = 16 * dp
        translationY = 16 * dp
        var downX = 0f
        var downY = 0f
        var startTx = 0f
        var startTy = 0f
        var moved = false
        var pinch = 0f
        var startW = 0
        fun span(e: MotionEvent) = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startTx = v.translationX
                    startTy = v.translationY
                    moved = false
                    pinch = 0f
                }
                MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                    pinch = span(e)
                    startW = v.width
                    moved = true
                }
                MotionEvent.ACTION_MOVE -> if (pinch > 0f && e.pointerCount >= 2) {
                    val b = refBitmap ?: return@setOnTouchListener true
                    val w = (startW * span(e) / pinch).toInt().coerceIn((80 * dp).toInt(), resources.displayMetrics.widthPixels)
                    v.layoutParams = v.layoutParams.apply {
                        width = w
                        height = w * b.height / b.width
                    }
                } else if (pinch == 0f) {
                    if (hypot(e.rawX - downX, e.rawY - downY) > 12 * dp) moved = true
                    if (moved) {
                        v.translationX = startTx + e.rawX - downX
                        v.translationY = startTy + e.rawY - downY
                    }
                }
                MotionEvent.ACTION_UP -> if (!moved) refBitmap?.let { b ->
                    // A tap takes the color under it.
                    val x = (e.x / v.width * b.width).toInt().coerceIn(0, b.width - 1)
                    val y = (e.y / v.height * b.height).toInt().coerceIn(0, b.height - 1)
                    paintView.color = b.getPixel(x, y) or 0xFF000000.toInt()
                    paintView.eraser = false
                    paintView.picking = false
                    paintView.onChange()
                }
            }
            true
        }
    }

    private fun showReference(b: Bitmap?) {
        refBitmap = b
        refView.setImageBitmap(b)
        refView.visibility = if (b == null) View.GONE else View.VISIBLE
        if (b != null) refView.layoutParams = refView.layoutParams.apply {
            width = (240 * dp).toInt()
            height = width * b.height / b.width
        }
        paintView.onChange()
    }

    // Text at document point (x, y): it becomes a new layer in free transform.
    private fun textDialog(x: Float, y: Float) {
        val input = EditText(this).apply {
            hint = "Text"
            minLines = 2
        }
        val sizeLabel = TextView(this)
        fun showSize() { sizeLabel.text = "Größe: ${textSize.roundToInt()} px" }
        showSize()
        val fonts = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        FONTS.forEachIndexed { i, (label, family) ->
            fonts.addView(RadioButton(this).apply {
                id = i + 1
                text = label
                typeface = Typeface.create(family, Typeface.NORMAL)
            })
        }
        fonts.check(textFont + 1)
        val bold = CheckBox(this).apply {
            text = "Fett"
            isChecked = textBold
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(input)
            addView(sizeLabel)
            addView(SeekBar(this@MainActivity).apply {
                min = 8
                max = 400
                progress = textSize.roundToInt()
                onChange { textSize = it.toFloat(); showSize() }
            })
            addView(HorizontalScrollView(this@MainActivity).apply { addView(fonts) })
            addView(bold)
            addView(TextView(this@MainActivity).apply {
                text = "Danach mit dem Stift verschieben, mit zwei Fingern drehen und skalieren, Auswahl ▸ Fertig."
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Text")
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton("OK") { _, _ ->
                val text = input.text.toString().trimEnd()
                textFont = fonts.checkedRadioButtonId - 1
                textBold = bold.isChecked
                if (text.isBlank()) return@setPositiveButton
                try {
                    val face = Typeface.create(FONTS[textFont].second, if (textBold) Typeface.BOLD else Typeface.NORMAL)
                    val (b, pad) = textBitmap(text, textSize, paintView.color, face)
                    paintView.placeImage(b, x - pad, y - pad, "Text: ${text.lines().first().take(16)}")
                    b.recycle()
                } catch (e: Throwable) {
                    Toast.makeText(this, "Text geht nicht: ${e.message ?: e.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Abbrechen", null)
            .show()
    }

    // The camera app writes the photo into a new entry under Pictures/YFPaint; it is imported from there.
    private fun takePhoto() {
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
            Toast.makeText(this, "Keine Kamera-App gefunden", Toast.LENGTH_LONG).show()
        }
    }

    // Image file as a new layer, scaled down to fit the picture, centered, in free transform.
    private fun importImage(uri: Uri, name: String) {
        val w = paintView.docW
        val h = paintView.docH
        background("Importiert: mit dem Stift verschieben, zwei Finger drehen/skalieren, Auswahl ▸ Fertig", "Import fehlgeschlagen") {
            val b = decodeImage(uri, w, h)
            runOnUiThread {
                paintView.placeImage(b, (w - b.width) / 2f, (h - b.height) / 2f, name)
                b.recycle()
            }
        }
    }

    // Decodes at most maxW × maxH (keeping the aspect ratio), so a huge photo never gets allocated at full size.
    // ImageDecoder also applies the EXIF rotation.
    private fun decodeImage(uri: Uri, maxW: Int, maxH: Int): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val s = minOf(1f, maxW.toFloat() / info.size.width, maxH.toFloat() / info.size.height)
            if (s < 1f) d.setTargetSize(maxOf(1, (info.size.width * s).toInt()), maxOf(1, (info.size.height * s).toInt()))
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
            .putFloat("curvePressure", paintView.curves.pressure)
            .putFloat("curveTilt", paintView.curves.tilt)
            .putFloat("curveVelocity", paintView.curves.velocity)
            .putFloat("fillTolerance", paintView.fillTolerance)
            .putBoolean("fillAll", paintView.fillAll)
            .putBoolean("shapeFill", paintView.shapeFill)
            .putFloat("smoothing", paintView.smoothing)
            .putBoolean("snap", paintView.snap)
            .apply()
        paintView.removeCallbacks(autosaveSoon)
        saveAutosave(leaving = true)
    }

    // Saves the current picture and its gallery thumbnail. The id is taken now, so a picture switch right after
    // cannot send this snapshot to the wrong file.
    // leaving: the picture is left (another one opens, the app goes to the background), so a change since the
    // last version becomes a version. versionName: a save point the user asked for; it is always made and kept.
    private fun saveAutosave(leaving: Boolean = false, versionName: String? = null) {
        if (!restored || paintView.layers.isEmpty()) return
        val project = paintView.snapshot()
        val thumb = paintView.preview(THUMB_SIDE)
        val id = currentId
        val now = System.currentTimeMillis()
        val version = versionName != null || changedSinceVersion && (leaving || now - lastVersionTime >= VERSION_EVERY_MS)
        if (version) {
            changedSinceVersion = false
            lastVersionTime = now
        }
        autosaveQueue.execute {
            try {
                // Temp file + rename: a kill mid-write never destroys the last good save.
                val tmp = File(picturesDir, "$id.tmp")
                tmp.outputStream().use { writeProject(it, project) }
                tmp.renameTo(pictureFile(id))
                thumbFile(id).outputStream().use { thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (version) addVersion(id, now, versionName)
            } catch (e: Throwable) {
                Log.w("YFPaint", "autosave failed", e)
            }
            thumb.recycle()
        }
    }

    // Save queue: copies the saved picture into its versions, then drops the oldest automatic ones.
    private fun addVersion(id: String, time: Long, name: String?) {
        val dir = versionsDir(id).apply { mkdirs() }
        val tmp = File(dir, "$time.tmp")
        pictureFile(id).copyTo(tmp, overwrite = true)
        thumbFile(id).takeIf { it.exists() }?.copyTo(File(dir, "$time.png"), overwrite = true)
        if (name != null) File(dir, "$time.name").writeText(name.take(100))
        tmp.renameTo(File(dir, "$time.yfpaint"))
        versionList(id).filter { !File(dir, "${it.nameWithoutExtension}.name").exists() }.drop(MAX_AUTO_VERSIONS).forEach { deleteVersion(it) }
    }

    // A picture's versions, newest first.
    private fun versionList(id: String) = versionsDir(id).listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty()
        .sortedByDescending { it.nameWithoutExtension.toLongOrNull() ?: 0L }

    private fun deleteVersion(v: File) {
        for (ext in listOf("yfpaint", "png", "name")) File(v.parentFile, "${v.nameWithoutExtension}.$ext").delete()
    }

    // Save queue: keeps the picture's saved state as a version unless the newest version was made after the
    // last save (so it is that state), so restoring an older version never loses the current one.
    // (Comparing bytes doesn't work: every save writes new zip timestamps.)
    private fun keepCurrentAsVersion(id: String) {
        val file = pictureFile(id)
        if (!file.exists()) return
        val newest = versionList(id).firstOrNull()
        if (newest != null && newest.lastModified() >= file.lastModified()) return
        addVersion(id, System.currentTimeMillis(), null)
    }

    // Versions of a gallery picture: tap one to restore it (the current state becomes a version first, so this
    // can be undone) or to open it as a new picture.
    private fun versionsDialog(id: String) {
        val versions = versionList(id)
        val format = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: AlertDialog
        fun reopen() = autosaveQueue.execute { runOnUiThread { versionsDialog(id) } }
        for (v in versions) {
            val time = v.nameWithoutExtension.toLongOrNull() ?: 0L
            val nameFile = File(v.parentFile, "${v.nameWithoutExtension}.name")
            val name = runCatching { nameFile.readText().trim() }.getOrNull()?.ifEmpty { null }
            list.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                addView(ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(BitmapFactory.decodeFile(File(v.parentFile, "${v.nameWithoutExtension}.png").path))
                }, LinearLayout.LayoutParams((120 * dp).toInt(), (90 * dp).toInt()))
                addView(TextView(this@MainActivity).apply {
                    text = format.format(java.util.Date(time)) + "\n" +
                        (name ?: "Automatisch") + " · " + "%.1f MB".format(java.util.Locale.GERMANY, v.length() / 1e6)
                    setPadding((16 * dp).toInt(), 0, 0, 0)
                })
                setOnClickListener { row ->
                    menu(row, listOf(
                        "Wiederherstellen" to {
                            dialog.dismiss()
                            restoreVersion(id, v)
                        },
                        "Als neues Bild öffnen" to {
                            dialog.dismiss()
                            val copy = newId()
                            val title = (nameOf(id) ?: "Ohne Namen") + " (" + format.format(java.util.Date(time)) + ")"
                            autosaveQueue.execute {
                                val ok = runCatching {
                                    v.copyTo(pictureFile(copy))
                                    File(v.parentFile, "${v.nameWithoutExtension}.png").takeIf { it.exists() }?.copyTo(thumbFile(copy))
                                    setName(copy, title)
                                }.isSuccess
                                runOnUiThread { if (ok) openPicture(copy) }
                            }
                        },
                        (if (name == null) "Behalten und benennen…" else "Umbenennen…") to {
                            val input = EditText(this@MainActivity).apply {
                                setText(name.orEmpty())
                                hint = "Name"
                                setSingleLine()
                                selectAll()
                            }
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Version benennen")
                                .setView(padded(input))
                                .setPositiveButton("OK") { _, _ ->
                                    dialog.dismiss()
                                    val text = input.text.toString().trim().ifEmpty { "Sicherungspunkt" }
                                    autosaveQueue.execute { runCatching { nameFile.writeText(text.take(100)) } }
                                    reopen()
                                }
                                .setNegativeButton("Abbrechen", null)
                                .show()
                        },
                        "Löschen" to {
                            AlertDialog.Builder(this@MainActivity)
                                .setMessage("Diese Version endgültig löschen?")
                                .setPositiveButton("Löschen") { _, _ ->
                                    dialog.dismiss()
                                    autosaveQueue.execute { deleteVersion(v) }
                                    reopen()
                                }
                                .setNegativeButton("Abbrechen", null)
                                .show()
                        },
                    ))
                }
            })
        }
        if (versions.isEmpty()) list.addView(TextView(this).apply {
            text = "Noch keine Versionen. Sie entstehen, wenn du das Bild verlässt, und alle 10 Minuten beim Malen."
        })
        list.addView(TextView(this).apply {
            text = "Automatische Versionen: die letzten $MAX_AUTO_VERSIONS. Benannte bleiben, bis du sie löschst."
            alpha = 0.6f
            setPadding(0, (12 * dp).toInt(), 0, 0)
        })
        val builder = AlertDialog.Builder(this)
            .setTitle("Versionen: " + (nameOf(id) ?: "Ohne Namen"))
            .setView(ScrollView(this).apply { addView(padded(list)) })
            .setNegativeButton("Schließen", null)
        // A save point can only be made of the picture that is open.
        if (id == currentId) builder.setPositiveButton("Sicherungspunkt…") { _, _ ->
            val input = EditText(this).apply {
                hint = "Name (optional)"
                setSingleLine()
            }
            AlertDialog.Builder(this)
                .setTitle("Sicherungspunkt")
                .setView(padded(input))
                .setPositiveButton("Sichern") { _, _ ->
                    saveAutosave(versionName = input.text.toString().trim().ifEmpty { "Sicherungspunkt" })
                    reopen()
                }
                .setNegativeButton("Abbrechen", null)
                .show()
        }
        dialog = builder.show()
    }

    // Slider through the undo history; the canvas follows live. Abbrechen goes back to where it started.
    // The panel sits at the bottom without dimming, so the picture stays visible.
    private fun historySlider() {
        val start = paintView.historyPos
        val total = paintView.historySize
        if (total == 0) {
            Toast.makeText(this, "Noch keine Schritte", Toast.LENGTH_SHORT).show()
            return
        }
        val label = TextView(this)
        fun show(n: Int) {
            label.text = if (n == 0) "Anfang (0 von $total)" else "Schritt $n von $total: ${paintView.stepLabel(n - 1)}"
        }
        show(start)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label)
            addView(SeekBar(this@MainActivity).apply {
                max = total
                progress = start
                onChange { paintView.goTo(it); show(it) }
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Verlauf")
            .setView(padded(box))
            .setPositiveButton("Fertig", null)
            .setNegativeButton("Abbrechen") { _, _ -> paintView.goTo(start) }
            .setOnCancelListener { paintView.goTo(start) }
            .create().apply {
                window?.setGravity(Gravity.BOTTOM)
                window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                show()
            }
    }

    // Puts a version back. The current state is kept as a version first. An open picture is loaded again and
    // saved; another one just gets the version's files.
    private fun restoreVersion(id: String, v: File) {
        val format = java.text.SimpleDateFormat("dd.MM. HH:mm", java.util.Locale.GERMANY)
        val label = format.format(java.util.Date(v.nameWithoutExtension.toLongOrNull() ?: 0L))
        val open = id == currentId
        // Unchanged since the last save: the file already is the current state, and saving again would
        // make it look newer than its version.
        if (open && changedSinceVersion) {
            paintView.removeCallbacks(autosaveSoon)
            saveAutosave()
        }
        autosaveQueue.execute {
            val result = runCatching {
                keepCurrentAsVersion(id)
                if (open) {
                    v.inputStream().use { readProject(it) }
                } else {
                    val tmp = File(picturesDir, "$id.tmp")
                    v.copyTo(tmp, overwrite = true)
                    tmp.renameTo(pictureFile(id))
                    File(v.parentFile, "${v.nameWithoutExtension}.png").takeIf { it.exists() }?.copyTo(thumbFile(id), overwrite = true)
                    null
                }
            }
            runOnUiThread {
                result.onSuccess { p ->
                    if (p != null && id == currentId) {
                        paintView.load(p)
                        saveAutosave()
                        changedSinceVersion = false
                    }
                    Toast.makeText(this, "Version vom $label wiederhergestellt", Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(this, "Wiederherstellen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // All pictures, newest change first. Tap = open, long press = duplicate or delete.
    private fun gallery() {
        val ids = picturesDir.listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty()
            .sortedByDescending { if (it.nameWithoutExtension == currentId) Long.MAX_VALUE else it.lastModified() }
            .map { it.nameWithoutExtension }
            .ifEmpty { listOf(currentId) }
        val cell = (180 * dp).toInt()
        val perRow = maxOf(2, (resources.displayMetrics.widthPixels * 0.8f / (cell + 16 * dp)).toInt())
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: AlertDialog
        val format = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY)
        ids.chunked(perRow).forEach { rowIds ->
            val row = LinearLayout(this)
            for (id in rowIds) row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt(), (6 * dp).toInt())
                if (id == currentId) setBackgroundColor(0xFFCFE3FF.toInt())
                addView(ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(if (id == currentId) paintView.preview(THUMB_SIDE) else BitmapFactory.decodeFile(thumbFile(id).path))
                }, LinearLayout.LayoutParams(cell, cell))
                addView(TextView(this@MainActivity).apply {
                    text = (nameOf(id) ?: "Ohne Namen") + "\n" +
                        if (id == currentId) "geöffnet" else format.format(java.util.Date(pictureFile(id).lastModified()))
                    maxWidth = cell
                })
                setOnClickListener {
                    dialog.dismiss()
                    openPicture(id)
                }
                setOnLongClickListener { v ->
                    menu(v, listOf(
                        "Umbenennen…" to {
                            val input = EditText(this@MainActivity).apply {
                                setText(nameOf(id).orEmpty())
                                hint = "Name"
                                setSingleLine()
                                selectAll()
                            }
                            AlertDialog.Builder(this@MainActivity)
                                .setTitle("Bild umbenennen")
                                .setView(padded(input))
                                .setPositiveButton("OK") { _, _ ->
                                    dialog.dismiss()
                                    val name = input.text.toString()
                                    autosaveQueue.execute {
                                        runCatching { setName(id, name) }
                                        runOnUiThread { gallery() }
                                    }
                                }
                                .setNegativeButton("Abbrechen", null)
                                .show()
                        },
                        "Versionen…" to {
                            dialog.dismiss()
                            versionsDialog(id)
                        },
                        "Duplizieren" to {
                            dialog.dismiss()
                            if (id == currentId) saveAutosave()
                            val copy = newId()
                            autosaveQueue.execute {
                                runCatching {
                                    pictureFile(id).copyTo(pictureFile(copy))
                                    thumbFile(id).takeIf { it.exists() }?.copyTo(thumbFile(copy))
                                    nameOf(id)?.let { setName(copy, "$it Kopie") }
                                }
                                runOnUiThread { gallery() }
                            }
                        },
                        "Löschen" to {
                            if (id == currentId) {
                                Toast.makeText(this@MainActivity, "Das geöffnete Bild lässt sich nicht löschen. Erst ein anderes öffnen.", Toast.LENGTH_LONG).show()
                            } else {
                                AlertDialog.Builder(this@MainActivity)
                                    .setMessage("Dieses Bild endgültig löschen? Das lässt sich nicht rückgängig machen.")
                                    .setPositiveButton("Löschen") { _, _ ->
                                        dialog.dismiss()
                                        autosaveQueue.execute {
                                            pictureFile(id).delete()
                                            thumbFile(id).delete()
                                            nameFile(id).delete()
                                            framesDir(id).deleteRecursively()
                                            versionsDir(id).deleteRecursively()
                                            runOnUiThread { gallery() }
                                        }
                                    }
                                    .setNegativeButton("Abbrechen", null)
                                    .show()
                            }
                        },
                    ))
                    true
                }
            })
            grid.addView(row)
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Galerie (${pictures(ids.size)})")
            .setView(ScrollView(this).apply { addView(padded(grid)) })
            .setPositiveButton("Neues Bild…") { _, _ -> newPictureDialog() }
            .setNeutralButton("Öffnen…") { _, _ -> openDocument() }
            .setNegativeButton("Schließen", null)
            .show()
    }

    // Opens a gallery picture. The read waits on the save queue, so a save of that picture still pending lands first.
    private fun openPicture(id: String) {
        if (id == currentId) return
        autosaveQueue.execute {
            val result = runCatching { pictureFile(id).inputStream().use { readProject(it) } }
            runOnUiThread {
                result.onSuccess { p ->
                    saveAutosave(leaving = true)
                    setCurrent(id)
                    paintView.load(p)
                }.onFailure {
                    Toast.makeText(this, "Bild lässt sich nicht öffnen: ${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // The whole gallery (pictures, thumbnails, timelapse frames) as one ZIP. Runs on the save queue, after the
    // current picture's save, so the backup has its latest state.
    private fun backupGallery(uri: Uri) {
        saveAutosave()
        autosaveQueue.execute {
            val message = try {
                var n = 0
                contentResolver.openOutputStream(uri, "wt")?.use { out ->
                    java.util.zip.ZipOutputStream(out.buffered()).use { zip ->
                        // The files are PNG/JPEG/zip already; stronger compression only costs time.
                        zip.setLevel(1)
                        for (f in picturesDir.walkTopDown()) {
                            val name = f.relativeTo(picturesDir).invariantSeparatorsPath
                            if (!f.isFile || !BACKUP_NAME.matches(name)) continue
                            if (name.endsWith(".yfpaint")) n++
                            zip.putNextEntry(java.util.zip.ZipEntry(name))
                            f.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                } ?: error("Datei nicht beschreibbar")
                "Galerie gesichert: ${pictures(n)}"
            } catch (e: Throwable) {
                "Sichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }
    }

    // Adds the pictures of a backup ZIP to the gallery. Pictures that are already here (same id, e.g. the backup
    // of this tablet) are skipped, so nothing in the gallery is overwritten. The ZIP is untrusted: only gallery
    // file names are written, each through a temp file, each below MAX_BACKUP_ENTRY.
    private fun restoreGallery(uri: Uri) {
        autosaveQueue.execute {
            val message = try {
                val existing = picturesDir.list().orEmpty().map { it.takeWhile { c -> c.isDigit() } }.toSet()
                var added = 0
                var skipped = 0
                contentResolver.openInputStream(uri)?.use { input ->
                    java.util.zip.ZipInputStream(input.buffered()).use { zip ->
                        for (e in generateSequence { zip.nextEntry }) {
                            val name = e.name
                            if (e.isDirectory || !BACKUP_NAME.matches(name)) continue
                            val isPicture = name.endsWith(".yfpaint")
                            if (name.takeWhile { it.isDigit() } in existing) {
                                if (isPicture) skipped++
                                continue
                            }
                            val target = File(picturesDir, name)
                            target.parentFile?.mkdirs()
                            val part = File(target.path + ".part")
                            try {
                                part.outputStream().use { out ->
                                    val buf = ByteArray(1 shl 16)
                                    var total = 0L
                                    while (true) {
                                        val r = zip.read(buf)
                                        if (r < 0) break
                                        total += r
                                        require(total <= MAX_BACKUP_ENTRY) { "$name ist zu groß" }
                                        out.write(buf, 0, r)
                                    }
                                }
                            } catch (t: Throwable) {
                                part.delete()
                                throw t
                            }
                            part.renameTo(target)
                            if (isPicture) added++
                        }
                    }
                } ?: error("Datei nicht lesbar")
                require(added + skipped > 0) { "keine YF-Paint-Galerie" }
                "${pictures(added)} wiederhergestellt" + if (skipped > 0) ", ${pictures(skipped)} schon vorhanden" else ""
            } catch (e: Throwable) {
                "Wiederherstellen fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { Toast.makeText(this, message, Toast.LENGTH_LONG).show() }
        }
    }

    // A file from outside as a new gallery picture; the current one stays.
    private fun openDocument() = startActivityForResult(
        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
        REQ_OPEN,
    )

    private fun exportMenu(anchor: View) {
        fun create(type: String, name: String, req: Int) = startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type).putExtra(Intent.EXTRA_TITLE, name),
            req,
        )
        fun image(format: Bitmap.CompressFormat, ext: String, mime: String) {
            val bitmap = paintView.export()
            background("Gespeichert in Bilder/YFPaint", "Speichern fehlgeschlagen") { saveImage(bitmap, format, ext, mime) }
        }
        menu(anchor, listOf(
            "PNG (in Bilder/YFPaint)" to { image(Bitmap.CompressFormat.PNG, "png", "image/png") },
            "JPEG (in Bilder/YFPaint)" to { image(Bitmap.CompressFormat.JPEG, "jpg", "image/jpeg") },
            "WebP (in Bilder/YFPaint)" to { image(Bitmap.CompressFormat.WEBP_LOSSLESS, "webp", "image/webp") },
            "PSD (Photoshop, mit Ebenen)…" to { create("image/vnd.adobe.photoshop", "Zeichnung.psd", REQ_PSD) },
            "Ebenen als PNGs (ZIP)…" to { create("application/zip", "Zeichnung-Ebenen.zip", REQ_ZIP) },
            "Projekt (.yfpaint)…" to { create("application/octet-stream", "Zeichnung.yfpaint", REQ_SAVE) },
            "Zeitraffer als Video (in Filme/YFPaint)" to { exportTimelapse() },
        ))
    }

    private fun exportTimelapse() {
        val frames = framesDir(currentId).listFiles()?.sortedBy { it.name }.orEmpty()
        if (frames.size < 2) {
            Toast.makeText(this, "Noch kein Zeitraffer: er wird beim Malen aufgenommen", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, "Zeitraffer wird erstellt (${frames.size} Bilder)…", Toast.LENGTH_SHORT).show()
        background("Zeitraffer gespeichert in Filme/YFPaint", "Video fehlgeschlagen") {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "yfpaint_${System.currentTimeMillis()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/YFPaint")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
            try {
                contentResolver.openFileDescriptor(uri, "rw")?.use { encodeTimelapse(frames, it.fileDescriptor) } ?: error("Datei nicht beschreibbar")
                contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } catch (e: Throwable) {
                contentResolver.delete(uri, null, null)
                throw e
            }
        }
    }

    @Deprecated("Plain Activity result API; no AndroidX in this project.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_CAMERA) {
            val photo = pendingPhoto ?: return
            pendingPhoto = null
            if (resultCode == RESULT_OK) importImage(photo, "Foto") else contentResolver.delete(photo, null, null)
            return
        }
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_SAVE -> {
                val project = paintView.snapshot()
                background("Projekt gespeichert", "Speichern fehlgeschlagen") {
                    contentResolver.openOutputStream(uri, "wt")?.use { writeProject(it, project) } ?: error("Datei nicht beschreibbar")
                }
            }
            // .yfpaint or .psd (told apart by the first bytes), as a new gallery picture.
            REQ_OPEN -> background("Geöffnet als neues Bild in der Galerie", "Öffnen fehlgeschlagen") {
                val project = contentResolver.openInputStream(uri)?.use { raw ->
                    val input = java.io.BufferedInputStream(raw)
                    input.mark(4)
                    val magic = ByteArray(4).also { input.read(it) }
                    input.reset()
                    if (String(magic, Charsets.ISO_8859_1) == "8BPS") readPsd(input) else readProject(input)
                } ?: error("Datei nicht lesbar")
                // The file name (without extension) becomes the picture's name in the gallery.
                val title = runCatching {
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
                    }
                }.getOrNull()
                runOnUiThread {
                    saveAutosave(leaving = true)
                    val id = newId()
                    setCurrent(id)
                    paintView.load(project)
                    paintView.onEdit()
                    autosaveQueue.execute { runCatching { setName(id, title) } }
                }
            }
            REQ_PSD, REQ_ZIP -> {
                val project = paintView.snapshot()
                val merged = paintView.export()
                background("Exportiert", "Export fehlgeschlagen") {
                    contentResolver.openOutputStream(uri, "wt")?.use {
                        if (requestCode == REQ_PSD) writePsd(it, project, merged) else writeLayersZip(it, project, merged)
                    } ?: error("Datei nicht beschreibbar")
                }
            }
            REQ_IMPORT -> importImage(uri, "Import")
            REQ_BACKUP -> backupGallery(uri)
            REQ_RESTORE -> restoreGallery(uri)
            REQ_REFERENCE -> background("Referenzbild geöffnet", "Öffnen fehlgeschlagen") {
                val b = decodeImage(uri, 2048, 2048)
                refFile.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                runOnUiThread { showReference(b) }
            }
        }
    }

    private fun menu(anchor: View, actions: List<Pair<String, () -> Unit>>) = PopupMenu(this, anchor).apply {
        actions.forEachIndexed { id, (title, _) -> menu.add(0, id, id, title) }
        setOnMenuItemClickListener { actions[it.itemId].second(); paintView.onChange(); true }
        show()
    }

    // Color wheel (hue, saturation) with brightness slider, hex field and the palette.
    // Palette: tap = take the color, long press = remove it, + = add the current color.
    private fun pickColor(start: Int, onPick: (Int) -> Unit) {
        val wheel = ColorWheel(this)
        Color.colorToHSV(start, wheel.hsv)
        val old = View(this).apply { setBackgroundColor(start) }
        val new = View(this).apply { setBackgroundColor(start) }
        val hex = EditText(this).apply {
            setSingleLine()
            hint = "#RRGGBB"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val value = SeekBar(this).apply { max = 100 }
        val paletteRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        var syncing = false
        fun color() = Color.HSVToColor(wheel.hsv)
        // Shows the color everywhere except in the view it came from.
        fun show(fromHex: Boolean = false) {
            val c = color()
            new.setBackgroundColor(c)
            wheel.invalidate()
            syncing = true
            value.progress = (wheel.hsv[2] * 100).roundToInt()
            if (!fromHex) hex.setText("#%06X".format(c and 0xFFFFFF))
            syncing = false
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
        fun fillPalette() {
            paletteRow.removeAllViews()
            for (c in palette) paletteRow.addView(View(this).apply {
                setBackgroundColor(c)
                setOnClickListener { set(c) }
                setOnLongClickListener {
                    palette.remove(c)
                    storePalette()
                    fillPalette()
                    true
                }
            }, LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply { marginEnd = (6 * dp).toInt() })
            paletteRow.addView(Button(this).apply {
                text = "+"
                minWidth = 0
                setOnClickListener {
                    val c = color()
                    if (c !in palette) {
                        palette += c
                        storePalette()
                        fillPalette()
                    }
                }
            })
        }
        fillPalette()
        show()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(wheel)
            addView(TextView(this@MainActivity).apply { text = "Helligkeit" }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(value, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            // Old color left, new right, hex field next to them.
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(old, LinearLayout.LayoutParams((48 * dp).toInt(), (36 * dp).toInt()))
                addView(new, LinearLayout.LayoutParams((48 * dp).toInt(), (36 * dp).toInt()))
                addView(hex, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = (12 * dp).toInt() })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(TextView(this@MainActivity).apply {
                text = "Palette (lange drücken entfernt)"
                setPadding(0, (12 * dp).toInt(), 0, 0)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(HorizontalScrollView(this@MainActivity).apply { addView(paletteRow) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        AlertDialog.Builder(this)
            .setTitle("Farbe")
            .setView(ScrollView(this).apply { addView(padded(box)) })
            .setPositiveButton("OK") { _, _ -> onPick(color()) }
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
    // JPEG has no transparency; export() already puts the paper under everything.
    private fun saveImage(bitmap: Bitmap, format: Bitmap.CompressFormat, ext: String, mime: String) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "yfpaint_${System.currentTimeMillis()}.$ext")
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/YFPaint")
        }
        val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        contentResolver.openOutputStream(uri)?.use { bitmap.compress(format, if (format == Bitmap.CompressFormat.JPEG) 92 else 100, it) }
            ?: error("cannot open output stream")
    }
}
