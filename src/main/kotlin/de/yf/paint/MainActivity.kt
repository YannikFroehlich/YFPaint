package de.yf.paint

import android.app.Activity
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Intent
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.MotionEvent
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.View
import android.view.PixelCopy
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Space
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

internal const val JPEG_QUALITY = 92
internal const val QUICK_SLOTS = 6
internal const val QUICK_SIDE_DP = 200
internal const val REQ_SAVE = 1
internal const val REQ_OPEN = 2
private const val REQ_IMPORT = 3
internal const val REQ_CAMERA = 4
internal const val REQ_REFERENCE = 5
internal const val REQ_PSD = 6
internal const val REQ_ZIP = 7
internal const val REQ_BACKUP = 8
internal const val REQ_RESTORE = 9
internal const val REQ_LIB_EXPORT = 10
internal const val REQ_LIB_IMPORT = 11
private const val REQ_SHAPE_IMAGE = 12
internal const val REQ_FONT = 13
// Gallery files that go into a backup, relative to the pictures folder. Restore accepts nothing else (no paths
// outside the folder, no other files).
// The gallery's order (GallerySort.key) in the tools prefs, and each order's icon in the sort menu.
internal const val GALLERY_SORT_KEY = "gallerySort"
internal val SORT_ICONS = mapOf(
    GallerySort.MODIFIED to R.drawable.ic_history,
    GallerySort.CREATED to R.drawable.ic_file_plus,
    GallerySort.NAME to R.drawable.ic_text,
    GallerySort.SIZE to R.drawable.ic_resize,
)
internal val BACKUP_NAME = Regex("""\d+(\.yfpaint|\.png|\.name|\.stack|-frames/(\d+\.jpg|\.paused)|-versions/\d+\.(yfpaint|png|name))""")
// Imported fonts in a backup (FONT_DIR/<file>), named as sanitizeFontFileName leaves them.
internal const val FONT_DIR = "fonts"
internal const val MAX_FONT_BYTES = 20L * 1024 * 1024
// After a failed autosave the next try comes this much later (it warns again if it fails too).
private const val SAVE_RETRY_MS = 30_000L
// Versions: one when you leave a changed picture (other picture, app in background) and at most every
// VERSION_EVERY_MS while painting. The newest MAX_AUTO_VERSIONS automatic ones are kept, named ones until deleted.
private const val VERSION_EVERY_MS = 10 * 60_000L
internal const val MAX_AUTO_VERSIONS = 20
// Largest single file a restore writes; anything bigger is not from YFPaint.
internal const val MAX_BACKUP_ENTRY = 1L shl 30

// Long side a picture is read at for a brush tip or paper (BrushShape) before it is cut down further.
internal const val SHAPE_SOURCE_SIDE = 1024
internal fun pictures(n: Int) = if (n == 1) "1 Bild" else "$n Bilder"
// Gallery thumbnails and timelapse frames: long side in pixels.
internal const val THUMB_SIDE = 400
private const val FRAME_SIDE = 1280
// A timelapse frame is taken this long after the last change, so a stroke in progress is never half recorded.
private const val FRAME_DELAY_MS = 400L
// Toolbar shows this many palette colors; the color dialog shows all.
internal const val TOOLBAR_SWATCHES = 8
// Colors last painted with: kept, and shown in the rail at most (without the current color and the toolbar swatches).
private const val RECENT_KEPT = 8
internal const val RECENT_SHOWN = 4
// brushSizes key for the eraser; brushes use their name. A brush name can't start with a NUL character.
internal const val ERASER_SIZE_KEY = "\u0000eraser"

internal val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
internal val FONTS = listOf("Normal" to "sans-serif", "Serif" to "serif", "Mono" to "monospace", "Locker" to "casual", "Schreibschrift" to "cursive")
// Autosave runs this long after the last edit, so a crash loses at most a few seconds of work.
private const val AUTOSAVE_DELAY_MS = 2000L
// Largest canvas: 8192 px per side (the file format's limit) and 16.7 MP (~67 MB per layer).
internal const val MAX_SIDE = 8192
internal const val MAX_PIXELS = 4096L * 4096
private const val MAX_SIZE = 200

private val COLORS = intArrayOf(
    Color.BLACK, 0xFFE53935.toInt(), 0xFF1E88E5.toInt(),
    0xFF43A047.toInt(), 0xFFFDD835.toInt(), 0xFF8E24AA.toInt(),
)

internal val BLENDS = listOf(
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

internal fun blendName(b: BlendMode) = BLENDS.firstOrNull { it.second == b }?.first ?: b.name

// One choice in a grid menu (gridMenu): an icon, or a small picture, above its name. selected = the current one
// (or switched on); danger = deletes something, in red.
internal class Tile(
    val label: String,
    val icon: Int = 0,
    val picture: Bitmap? = null,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val action: () -> Unit,
)

// Filters that blur, sharpen or add something, in their own section of the image menu; the rest are adjustments.
internal val FILTER_EFFECTS = listOf(FilterKind.BLUR, FilterKind.SHARPEN, FilterKind.MOTION, FilterKind.NOISE, FilterKind.PIXELATE)

// Settings the filter tiles are shown with, where the defaults would change nothing (or too little to see).
internal val FILTER_DEMO = mapOf(
    FilterKind.BRIGHTNESS to floatArrayOf(35f, 30f),
    FilterKind.HSL to floatArrayOf(120f, 20f, 0f),
    FilterKind.LEVELS to floatArrayOf(80f, 175f, 1f),
    FilterKind.CURVES to floatArrayOf(-64f, 10f, 64f),
    FilterKind.SHARPEN to floatArrayOf(2f, 3f),
    FilterKind.NOISE to floatArrayOf(40f, 1f),
)

// Curve slider 0..100 <-> gamma 1/3..3, 50 = linear.
internal fun gammaOf(progress: Int) = 3f.pow((progress - 50) / 50f)
internal fun progressOf(gamma: Float) = (50 + 50 * ln(gamma) / ln(3f)).roundToInt().coerceIn(0, 100)

internal fun SeekBar.onChange(f: (Int) -> Unit) = setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) = f(p)
    override fun onStartTrackingTouch(sb: SeekBar) {}
    override fun onStopTrackingTouch(sb: SeekBar) {}
})

class MainActivity : Activity() {
    internal lateinit var paintView: PaintView
    internal lateinit var layerPanel: ScrollView
    internal val hasLayerPanel get() = ::layerPanel.isInitialized
    internal lateinit var layerList: LinearLayout
    // The layer panel is open (or opening); while it slides out it is still visible but no longer open.
    internal var layersOpen = false
    internal var dp = 1f
    // UI colors from res/values(-night)/colors.xml, read on use, so the toolbars follow the dark mode setting.
    // One accent: the current tool or mode and main actions.
    internal val BG get() = getColor(R.color.bg)
    internal val SURFACE get() = getColor(R.color.surface)
    internal val RAISED get() = getColor(R.color.raised)
    internal val BORDER get() = getColor(R.color.border)
    internal val TEXT get() = getColor(R.color.text)
    internal val ICON get() = getColor(R.color.icon)
    internal val MUTED get() = getColor(R.color.muted)
    internal val ACCENT get() = getColor(R.color.accent)
    internal val ON_ACCENT get() = getColor(R.color.on_accent)
    internal val DANGER get() = getColor(R.color.danger)
    private fun night() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    // Phone: smaller buttons. Read when the UI is built; onConfigurationChanged rebuilds it when this changes (a
    // foldable opened or closed, a DeX window resized past the line).
    internal val compact get() = resources.configuration.smallestScreenWidthDp < 600
    // Phone upright: the drawing tools get a second row at the bottom. Lying (landscape), the window is too low for
    // two rows, so they join the top row as on a tablet.
    private val toolsBelow get() = compact && resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
    // Dark mode the toolbars were built for; onConfigurationChanged rebuilds them when it changes.
    private var builtNight = false
    // Layout the toolbars were built for (compact, toolsBelow); onConfigurationChanged rebuilds them when it changes.
    private var builtLayout = listOf<Boolean>()
    private fun layoutKey() = listOf(compact, toolsBelow)
    private lateinit var wet: WetLayer
    // Gallery: every picture is pictures/<id>.yfpaint with a thumbnail <id>.png and timelapse frames in <id>-frames/.
    // The current one is autosaved; its id is in the prefs.
    internal val picturesDir by lazy { File(filesDir, "pictures").apply { mkdirs() } }
    internal val trashDir by lazy { File(filesDir, "trash").apply { mkdirs() } }
    internal var currentId = ""
    // An empty canvas that is no gallery picture yet (first start, open picture deleted): not saved or listed until edited.
    internal var blank = false
    internal fun pictureFile(id: String) = File(picturesDir, "$id.yfpaint")
    internal fun thumbFile(id: String) = File(picturesDir, "$id.png")
    // A picture's name, if it has one: a small text file next to it, so renaming never rewrites the picture.
    internal fun nameFile(id: String) = File(picturesDir, "$id.name")
    internal fun nameOf(id: String) = runCatching { nameFile(id).readText().trim().take(100) }.getOrNull()?.ifEmpty { null }
    internal fun setName(id: String, name: String?) {
        if (name.isNullOrBlank()) nameFile(id).delete() else nameFile(id).writeText(name.trim().take(100))
    }
    private fun framesDir(id: String) = File(picturesDir, "$id-frames")
    private fun timelapsePausedFile(id: String) = File(framesDir(id), ".paused")
    internal fun isTimelapsePaused(id: String) = timelapsePausedFile(id).exists()
    internal fun setTimelapsePaused(id: String, paused: Boolean) {
        val f = timelapsePausedFile(id)
        if (paused) {
            f.parentFile?.mkdirs()
            runCatching { f.writeText("1") }
        } else {
            f.delete()
        }
    }
    internal fun timelapseFrames(id: String): List<File> =
        framesDir(id).listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
            ?.sortedBy { it.name }.orEmpty()
    // Earlier states of a picture: <id>-versions/<time>.yfpaint with <time>.png thumbnail and optional <time>.name.
    internal fun versionsDir(id: String) = File(picturesDir, "$id-versions")
    internal fun newId() = System.currentTimeMillis().toString()
    internal fun setCurrent(id: String) {
        currentId = id
        blank = false
        prefs.edit().putString("current", id).apply()
        changedSinceVersion = false
        lastVersionTime = System.currentTimeMillis()
        showTitle()
    }
    // UI thread: whether the current picture changed since its last version, and when that version was made.
    internal var changedSinceVersion = false
    private var lastVersionTime = System.currentTimeMillis()
    // Timelapse: a small frame of the picture after each change (debounced), written on the save queue.
    internal val captureFrame = Runnable {
        if (!restored || paintView.docW == 0 || isTimelapsePaused(currentId)) return@Runnable
        val b = paintView.preview(FRAME_SIDE)
        val id = currentId
        val dir = framesDir(id)
        autosaveQueue.execute {
            try {
                if (!isTimelapsePaused(id)) {
                    dir.mkdirs()
                    val next = (dir.listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
                        ?.mapNotNull { it.nameWithoutExtension.toIntOrNull() }?.maxOrNull() ?: -1) + 1
                    File(dir, "%06d.jpg".format(next)).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                }
            } catch (e: Throwable) {
                Log.w("YFPaint", "timelapse frame failed", e)
            }
            b.recycle()
        }
    }
    // One thread, saves run in order: an older snapshot can never overwrite a newer one.
    internal val autosaveQueue = Executors.newSingleThreadExecutor()
    internal var restored = false
    private var incoming: Intent? = null // pictures shared to YFPaint or a file opened with it, waiting for takeIncoming()
    internal var galleryDialog: Dialog? = null
    internal val prefs by lazy { getSharedPreferences("tools", MODE_PRIVATE) }
    // snapshot() commits a floating selection, so while one floats the save waits instead of interrupting it.
    internal val autosaveSoon = object : Runnable {
        override fun run() {
            if (paintView.mode != PaintView.Mode.TRANSFORM) saveAutosave() else paintView.postDelayed(this, AUTOSAVE_DELAY_MS)
        }
    }
    // Saved named palettes: the toolbar shows the active palette's first colors, the color dialog shows all.
    internal val palettes = ArrayList<NamedPalette>()
    internal var activePalette = 0
    internal var harmonyKind = HarmonyKind.COMPLEMENT
    internal val palette: MutableList<Int> get() = palettes[activePalette].colors
    internal val customGradients = ArrayList<NamedGradient>()
    internal lateinit var swatchBar: LinearLayout
    // Colors last painted with, newest first (prefs "recentColors"); recentBar shows recentShown of them.
    internal val recentColors = ArrayList<Int>()
    internal lateinit var recentBar: LinearLayout
    internal lateinit var recentDivider: View
    internal var recentShown = emptyList<Int>()
    // Size and opacity last used per brush name and for the eraser (prefs "brushSizes", "brushOpacities").
    // sizeKey: what the current values belong to.
    internal val brushSizes = HashMap<String, Float>()
    internal val brushOpacities = HashMap<String, Float>()
    internal var sizeKey = ""
    // Size or opacity while three fingers change it (PaintView.onAdjust).
    private lateinit var hud: TextView
    private lateinit var titleView: TextView
    // Reference picture over the canvas: drag to move, pinch to resize, tap to pick a color from it.
    internal lateinit var refView: ImageView
    internal var refBitmap: Bitmap? = null
    // Floating Navigator preview card: shows the whole picture + live viewport polygon, tap/drag to pan, pinch to resize.
    internal var navigatorOpen = false
    internal var navigatorCard: LinearLayout? = null
    internal var navigatorCanvas: NavigatorCanvas? = null
    internal var navigatorZoomLabel: TextView? = null
    internal var navigatorThumb: Bitmap? = null
    internal val refreshNavThumb = Runnable { updateNavigatorThumb() }
    // Camera photo target while the camera app is open.
    // ponytail: lost if Android kills the app while the camera is open; keep it in onSaveInstanceState if that happens.
    internal var pendingPhoto: Uri? = null
    internal val fontsDir by lazy { File(filesDir, FONT_DIR).apply { mkdirs() } }
    internal var pendingFontImport: ((String) -> Unit)? = null
    internal var textSize = 96f
    internal var textFamily = "sans-serif"
    internal var textBold = false
    internal var textItalic = false
    internal var textAlign = TextAlign.LEFT
    internal var textLineSpacing = 1.0f
    internal var textLetterSpacing = 0.0f
    private var fullscreen = false
    private var applyFullscreen: (Boolean) -> Unit = {}
    private var fullscreenBackRegistered = false
    private val fullscreenBackCallback by lazy {
        if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { setFullscreen(false) } else null
    }

    private fun setFullscreen(on: Boolean) {
        if (fullscreen == on) return
        fullscreen = on
        if (Build.VERSION.SDK_INT >= 33) {
            fullscreenBackCallback?.let { cb ->
                if (on && !fullscreenBackRegistered) {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb
                    )
                    fullscreenBackRegistered = true
                } else if (!on && fullscreenBackRegistered) {
                    onBackInvokedDispatcher.unregisterOnBackInvokedCallback(cb)
                    fullscreenBackRegistered = false
                }
            }
        }
        applyFullscreen(true)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (fullscreen) setFullscreen(false) else super.onBackPressed()
    }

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
        paintView.fillGap = prefs.getInt("fillGap", 0).coerceIn(0, MAX_FILL_GAP)
        paintView.fillAll = prefs.getBoolean("fillAll", paintView.fillAll)
        paintView.cloneAll = prefs.getBoolean("cloneAll", paintView.cloneAll)
        paintView.cloneAligned = prefs.getBoolean("cloneAligned", paintView.cloneAligned)
        paintView.shapeFill = prefs.getBoolean("shapeFill", paintView.shapeFill)
        paintView.snap = prefs.getBoolean("snap", true)
        paintView.fingerDrag = FingerDrag.entries.find { it.name == prefs.getString("fingerDrag", null) } ?: paintView.fingerDrag
        paintView.fingerPick = prefs.getBoolean("fingerPick", paintView.fingerPick)
        paintView.fingerRotate = prefs.getBoolean("fingerRotate", paintView.fingerRotate)
        paintView.tapGestures = prefs.getBoolean("tapGestures", paintView.tapGestures)
        paintView.doubleTapMenu = prefs.getBoolean("doubleTapMenu", paintView.doubleTapMenu)
        paintView.onQuickMenu = { x, y -> quickMenu(x, y) }
        paintView.penButton = PenButton.entries.find { it.name == prefs.getString("penButton", null) } ?: paintView.penButton
        val loadedPalettes = runCatching {
            val raw = prefs.getString("palettes", null) ?: error("none")
            Palettes.decode(raw).takeIf { it.isNotEmpty() } ?: error("empty")
        }.getOrElse {
            val legacy = runCatching {
                val arr = JSONArray(prefs.getString("palette", null) ?: error("none"))
                List(arr.length()) { arr.getInt(it) or 0xFF000000.toInt() }
            }.getOrElse { COLORS.toList() }
            Palettes.defaultPalettes(legacy)
        }
        palettes += loadedPalettes
        activePalette = prefs.getInt("activePalette", 0).coerceIn(0, palettes.lastIndex)
        harmonyKind = HarmonyKind.entries.find { it.name == prefs.getString("harmonyKind", null) } ?: HarmonyKind.COMPLEMENT
        runCatching {
            prefs.getString("customGradients", null)?.let { customGradients += Gradients.decodeCustom(it) }
            prefs.getString("gradientSpec", null)?.let { paintView.gradientSpec = Gradients.decodeSpecJson(JSONArray(it)) }
        }
        runCatching {
            val arr = JSONArray(prefs.getString("recentColors", "[]"))
            for (i in 0 until arr.length()) recentColors += arr.getInt(i) or 0xFF000000.toInt()
            val sizes = JSONObject(prefs.getString("brushSizes", "{}")!!)
            for (k in sizes.keys()) brushSizes[k] = sizes.getDouble(k).toFloat().coerceIn(1f, MAX_SIZE.toFloat())
            val opacities = JSONObject(prefs.getString("brushOpacities", "{}")!!)
            for (k in opacities.keys()) brushOpacities[k] = opacities.getDouble(k).toFloat().coerceIn(0.05f, 1f)
        }
        paintView.opacity = prefs.getFloat("opacity", 1f).coerceIn(0.05f, 1f)
        sizeKey = paintView.brush.name
        paintView.onColorUsed = { c ->
            if (recentColors.firstOrNull() != c) {
                recentColors.remove(c)
                recentColors.add(0, c)
                while (recentColors.size > RECENT_KEPT) recentColors.removeAt(recentColors.lastIndex)
                prefs.edit().putString("recentColors", JSONArray(recentColors).toString()).apply()
            }
        }
        paintView.onText = { x, y -> textDialog(x, y) }
        paintView.onReferenceChange = { ref -> syncReferenceView(ref) }
        navigatorOpen = prefs.getBoolean("navigatorOpen", false)
        wet = WetLayer(this)
        paintView.wet = wet
        refView = referenceView()
        buildUi()

        // Restore the last picture. Until this is done, onStop must not overwrite the autosave with the empty start canvas.
        // Before the gallery there was one autosave.yfpaint; it becomes the first gallery picture.
        currentId = prefs.getString("current", null) ?: newId().also { id ->
            File(filesDir, "autosave.yfpaint").takeIf { it.exists() }?.renameTo(pictureFile(id))
            setCurrent(id)
        }
        showTitle()
        val startFile = pictureFile(currentId)
        blank = !startFile.exists()
        thread {
            val result = runCatching { if (startFile.exists()) startFile.inputStream().use { readProject(it) } else null }
            runOnUiThread {
                result.onSuccess { p -> p?.let { paintView.load(it) } }.onFailure {
                    // Broken, or only too big for the memory free right now: the file stays in the gallery, and the
                    // empty start canvas gets an id of its own, so autosave can't overwrite it.
                    val failed = currentId
                    setCurrent(newId())
                    blank = true
                    if (versionList(failed).isEmpty()) {
                        note("Letztes Bild konnte nicht geladen werden. Es liegt weiter in der Galerie.", long = true)
                    } else {
                        cardDialog(
                            title = "Bild nicht geladen",
                            body = uiText(
                                "„${nameOf(failed) ?: "Ohne Namen"}“ ließ sich nicht öffnen (${it.message ?: it.javaClass.simpleName}). " +
                                    "Es liegt weiter in der Galerie. Du kannst auch eine frühere Version öffnen.",
                                14f, MUTED,
                            ),
                            okLabel = "Versionen",
                            okIcon = R.drawable.ic_history,
                            cancelLabel = "Schließen",
                        ) { versionsDialog(failed); true }
                    }
                }
                restored = true
                takeIncoming()
            }
        }
        autosaveQueue.execute {
            runCatching { purgeExpiredTrash(trashDir) }
            // Up to 1.6.1 a picture that failed to load was hidden as <id>.yfpaint.defekt: back into the gallery.
            runCatching { unhideBroken(picturesDir) }
        }
        // Recreated, or reopened from recents with the share that started it: that picture came in already.
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) incoming = intent
    }

    // singleTask: a picture shared from another app comes here, to the running instance, not to a second one.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        incoming = intent
        takeIncoming()
    }

    // Pictures another app shared to YFPaint ("Teilen"): each a new layer in the open picture, like "Bild importieren".
    // A .yfpaint or .psd opened from a file manager: a new gallery picture. Both once the last picture is restored
    // (which calls this again) and laid out.
    @Suppress("DEPRECATION") // getParcelableExtra(String, Class) needs API 33
    private fun takeIncoming() {
        val i = incoming ?: return
        if (!restored) return
        if (paintView.docW == 0) {
            paintView.post { takeIncoming() }
            return
        }
        incoming = null
        // The result is on the canvas, which an open gallery would hide.
        if (i.action != Intent.ACTION_MAIN) galleryDialog?.dismiss()
        when (i.action) {
            Intent.ACTION_SEND -> i.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { importImages(listOf(it), "Geteilt") }
            Intent.ACTION_SEND_MULTIPLE -> importImages(i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty(), "Geteilt")
            Intent.ACTION_VIEW -> i.data?.let { openFile(it) }
        }
    }

    // Shortcuts for a hardware keyboard. Here and not in onKeyDown, so a focused button doesn't take the space bar.
    // Dialogs and menus have windows of their own; what is typed there never comes here.
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val plain = !e.isCtrlPressed && !e.isAltPressed && !e.isMetaPressed
        if (e.keyCode == KeyEvent.KEYCODE_SPACE && (plain || e.action == KeyEvent.ACTION_UP)) {
            paintView.spacePan = e.action == KeyEvent.ACTION_DOWN
            return true
        }
        if (e.action == KeyEvent.ACTION_DOWN && restored && !paintView.busy && shortcut(e, plain)) {
            paintView.onChange()
            return true
        }
        return super.dispatchKeyEvent(e)
    }

    private fun shortcut(e: KeyEvent, plain: Boolean): Boolean {
        val pv = paintView
        // By character: on many keyboards the brackets need AltGr.
        when (e.unicodeChar.toChar()) {
            '[' -> { pv.size = minOf(pv.size / 1.1f, pv.size - 1).coerceAtLeast(1f); return true }
            ']' -> { pv.size = maxOf(pv.size * 1.1f, pv.size + 1).coerceAtMost(MAX_SIZE.toFloat()); return true }
        }
        if (e.isCtrlPressed && !e.isAltPressed) {
            when {
                e.keyCode == KeyEvent.KEYCODE_Z && !e.isShiftPressed -> pv.undo()
                e.keyCode == KeyEvent.KEYCODE_Z || e.keyCode == KeyEvent.KEYCODE_Y -> pv.redo()
                else -> return false
            }
            return true
        }
        if (!plain || e.repeatCount > 0) return false
        when (e.keyCode) {
            KeyEvent.KEYCODE_B -> useTool(Tool.BRUSH)
            KeyEvent.KEYCODE_E -> useTool(pv.tool, eraser = true)
            KeyEvent.KEYCODE_G -> useTool(Tool.FILL)
            KeyEvent.KEYCODE_I -> useTool(pv.tool, eraser = pv.eraser, picking = true)
            KeyEvent.KEYCODE_L -> pv.startSelect(SelTool.LASSO)
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> pv.fit(animate = true)
            KeyEvent.KEYCODE_F -> setFullscreen(!fullscreen)
            else -> return false
        }
        return true
    }

    // Android's own list of an app's shortcuts (Meta + /).
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>, menu: Menu?, deviceId: Int) {
        val ctrl = KeyEvent.META_CTRL_ON
        data += KeyboardShortcutGroup("YFPaint", listOf(
            KeyboardShortcutInfo("Rückgängig", KeyEvent.KEYCODE_Z, ctrl),
            KeyboardShortcutInfo("Wiederholen", KeyEvent.KEYCODE_Z, ctrl or KeyEvent.META_SHIFT_ON),
            KeyboardShortcutInfo("Pinsel", KeyEvent.KEYCODE_B, 0),
            KeyboardShortcutInfo("Radierer", KeyEvent.KEYCODE_E, 0),
            KeyboardShortcutInfo("Füllen", KeyEvent.KEYCODE_G, 0),
            KeyboardShortcutInfo("Pipette", KeyEvent.KEYCODE_I, 0),
            KeyboardShortcutInfo("Lasso-Auswahl", KeyEvent.KEYCODE_L, 0),
            KeyboardShortcutInfo("Pinsel kleiner", '[', 0),
            KeyboardShortcutInfo("Pinsel größer", ']', 0),
            KeyboardShortcutInfo("Bild verschieben (halten)", KeyEvent.KEYCODE_SPACE, 0),
            KeyboardShortcutInfo("Einpassen", KeyEvent.KEYCODE_0, 0),
            KeyboardShortcutInfo("Vollbild", KeyEvent.KEYCODE_F, 0),
        ))
    }

    // Copied pixels also go to Android's clipboard, as a PNG in cache/share/ handed out by the FileProvider (the
    // clipboard grants read access to the app that pastes). One file, overwritten by each copy.
    internal val clipFile get() = File(File(cacheDir, "share").apply { mkdirs() }, "Zwischenablage.png")
    internal val clipUri get() = FileProvider.getUriForFile(this, "$packageName.share", clipFile)
    internal val clipboard get() = getSystemService(ClipboardManager::class.java)

    // Dark mode switched (system setting or the gallery's design menu): same picture and undo history, new toolbars.
    // A dark mode switch builds the UI again. The old look lies over the new one as a picture and fades out, so the
    // colors blend instead of jumping. The picture is a PixelCopy of the window as shown (a software draw of the views
    // fails on the hardware-only canvas overlay); the rebuild waits for it, a frame at most.
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Folded, unfolded or turned: new toolbars at once, without the crossfade (the old picture has another size).
        if (layoutKey() != builtLayout) return buildUi()
        if (night() == builtNight) return
        val decor = window.decorView
        if (!hasWindowFocus() || decor.width == 0 || !ValueAnimator.areAnimatorsEnabled()) return buildUi()
        val old = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(window, old, { result ->
                if (isFinishing || isDestroyed) return@request old.recycle()
                // A second switch before the copy came back was built already.
                if (night() == builtNight) return@request old.recycle()
                buildUi()
                if (result != PixelCopy.SUCCESS) return@request old.recycle()
                fadeOut(old)
            }, Handler(Looper.getMainLooper()))
        } catch (_: Throwable) {
            old.recycle()
            buildUi()
        }
    }

    private fun fadeOut(old: Bitmap) {
        val decor = window.decorView
        val shot = BitmapDrawable(resources, old).apply { setBounds(0, 0, old.width, old.height) }
        decor.overlay.add(shot)
        ValueAnimator.ofInt(255, 0).apply {
            duration = 350
            interpolator = Motion.EASE
            addUpdateListener { shot.alpha = it.animatedValue as Int }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    decor.overlay.remove(shot)
                    old.recycle()
                }
            })
            start()
        }
    }

    // Toolbars, rail and layer panel over the canvas. Called again when dark mode changes: the picture view, the
    // wet layer and the reference picture are kept and moved into the new layout.
    private fun buildUi() {
        builtNight = night()
        builtLayout = layoutKey()
        window.setBackgroundDrawable(ColorDrawable(BG))
        window.statusBarColor = BG
        window.navigationBarColor = BG
        val lightBars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        // decorView (not window.insetsController, which throws before setContentView created the decor).
        window.decorView.windowInsetsController?.setSystemBarsAppearance(if (builtNight) 0 else lightBars, lightBars)
        // Floating toolbars over the canvas: picture (left), drawing tools (middle), history, view and layers (right),
        // and a rail with color, palette, size and opacity along the left edge.
        val colorChip = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setStroke(dp.toInt().coerceAtLeast(1), BORDER)
            }
            foreground = highlight(20f)
            springy()
            contentDescription = "Farbe wählen"
            tooltipText = "Farbe (auf das Bild ziehen: Farbe aufnehmen)"
        }
        val brushChip = chip(R.drawable.ic_brush, paintView.brush.name).apply {
            // Phone: icon only, as big as the other buttons; the brush name is in its description.
            if (compact) {
                text = ""
                compoundDrawablePadding = 0
                setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
                layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()).apply {
                    marginStart = dp.toInt()
                    marginEnd = dp.toInt()
                }
            }
        }
        val eraserButton = iconButton(R.drawable.ic_eraser, "Radierer")
        val pipetteButton = iconButton(R.drawable.ic_pipette, "Pipette")
        val toolButton = iconButton(R.drawable.ic_shapes, "Werkzeug")
        val selectButton = iconButton(R.drawable.ic_lasso, "Auswahl")
        val symButton = iconButton(R.drawable.ic_symmetry, "Symmetrie")
        val guideButton = iconButton(R.drawable.ic_guides, "Hilfslinien und Referenzbild")
        val imageButton = iconButton(R.drawable.ic_sliders, "Bild: Filter und Anpassungen")
        val layerButton = iconButton(R.drawable.ic_layers, "Ebenen")
        titleView = uiText("", 14f, TEXT, medium = true).apply {
            gravity = Gravity.CENTER_VERTICAL
            maxWidth = (220 * dp).toInt()
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            // Phone: no chevron, the name needs the room.
            setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (compact) 0 else R.drawable.ic_chevron_down, 0)
            compoundDrawablePadding = (6 * dp).toInt()
            compoundDrawableTintList = ColorStateList.valueOf(MUTED)
            val side = ((if (compact) 6 else 10) * dp).toInt()
            setPadding(side, 0, side, 0)
            foreground = highlight(10f)
            springy(0.95f)
            tooltipText = "Datei"
        }
        swatchBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        recentBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutTransition = Motion.smoothLayout()
        }
        recentDivider = divider(vertical = true).apply { visibility = View.GONE }
        recentShown = emptyList()
        layerList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (6 * dp).toInt()
            setPadding(p, p, p, p)
            clipToPadding = false // a lifted row is a bit wider (dragRow)
            layoutTransition = Motion.smoothLayout()
        }
        // Layer panel: a card over the right edge of the canvas; clickable, so touches on it never reach the canvas.
        layerPanel = ScrollView(this).apply {
            addView(layerList)
            background = rounded(SURFACE, 16f, BORDER)
            clipToOutline = true
            elevation = 8 * dp
            isClickable = true
            isVerticalScrollBarEnabled = false
            visibility = if (layersOpen) View.VISIBLE else View.GONE
        }
        // Size and opacity: round dials under the palette, the number below each. Dragging up on one = more; it goes
        // through onAdjust like the three-finger drag, at twice the speed. Tap on opacity = back to 100 %.
        fun dial(pie: Boolean, tip: String, axis: Int, sign: Float) = Dial(this, pie, BORDER, TEXT, BORDER) { dy ->
            paintView.onAdjust(if (dy == null) 0 else axis, sign * 2 * (dy ?: 0f))
        }.apply {
            foreground = highlight(20f)
            springy()
            tooltipText = tip
        }
        val sizeDial = dial(false, "Größe (nach oben oder unten ziehen)", 1, 1f)
        sizeDial.setOnClickListener { note("Größe: nach oben oder unten ziehen") }
        val opacityDial = dial(true, "Deckkraft (ziehen, antippen = 100 %)", 2, -1f)
        opacityDial.setOnClickListener {
            if (paintView.opacity < 1f) {
                paintView.opacity = 1f
                paintView.onChange()
            } else note("Deckkraft: nach oben oder unten ziehen")
        }
        fun dialLabel() = uiText("", 11f, MUTED, medium = true).apply {
            gravity = Gravity.CENTER
            setSingleLine()
            setPadding(0, (2 * dp).toInt(), 0, (6 * dp).toInt())
        }
        val sizeLabel = dialLabel()
        val opacityLabel = dialLabel()
        // Shows size or opacity while three fingers change it.
        hud = uiText("", 15f, TEXT, medium = true).apply {
            background = rounded(SURFACE, 12f, BORDER)
            elevation = 8 * dp
            setPadding((16 * dp).toInt(), (10 * dp).toInt(), (16 * dp).toInt(), (10 * dp).toInt())
            visibility = View.GONE
        }
        val brushPreview = BrushPreview(this).apply { visibility = View.GONE }
        // While a color picked by dragging flies back to the chip, the chip keeps showing the old one.
        var chipHeld: Int? = null
        val toolPill = SlidingPill(ACCENT, 10 * dp)
        // While selecting: how new areas combine, the most used actions and "Fertig", in a card at the bottom. Filled
        // again when selecting starts or the combination was changed elsewhere (the selection menu).
        val selectBar = island().apply { visibility = View.GONE }
        var barCombine: SelCombine? = null
        fun fillSelectBar() {
            val pv = paintView
            barCombine = pv.selCombine
            selectBar.removeAllViews()
            selectBar.addView(iconButton(R.drawable.ic_more, "Auswahl-Menü") { selectionMenu(it) })
            val combine = segmented(SelCombine.entries.map { it.short }, pv.selCombine.ordinal) {
                pv.selCombine = SelCombine.entries[it]
                barCombine = pv.selCombine
            }
            for (k in 0 until combine.childCount) combine.getChildAt(k).apply {
                contentDescription = SelCombine.entries[k].label
                tooltipText = SelCombine.entries[k].label
            }
            selectBar.addView(combine, LinearLayout.LayoutParams(((if (compact) 160 else 200) * dp).toInt(), WRAP_CONTENT).apply {
                marginStart = (4 * dp).toInt()
                marginEnd = (4 * dp).toInt()
            })
            // Phone: no room for more than the combination and "Fertig"; the rest is in the menu.
            if (!compact) {
                selectBar.addView(divider())
                selectBar.addView(iconButton(R.drawable.ic_swap, "Umkehren") { pv.invertSelection() })
                selectBar.addView(iconButton(R.drawable.ic_feather, "Weiche Kante") { featherDialog() })
                selectBar.addView(iconButton(R.drawable.ic_x, "Auswahl aufheben") { pv.deselect() })
            }
            selectBar.addView(pill("Fertig", R.drawable.ic_check, primary = true) { pv.cancelSelect() })
        }
        // Accent = the current tool or mode, raised = switched on (symmetry, selection, guides, layer panel).
        fun refresh() {
            val pv = paintView
            followBrush()
            // The dot grows with the logarithm of the size, so small brushes still differ visibly.
            val px = pv.size.roundToInt()
            sizeDial.level = ln(pv.size.coerceAtLeast(1f)) / ln(MAX_SIZE.toFloat())
            sizeLabel.text = "$px px"
            sizeDial.contentDescription = "Pinselgröße $px px, nach oben oder unten ziehen"
            val pct = (pv.opacity * 100).roundToInt()
            opacityDial.level = pv.opacity
            // The slice in the current color, so it doesn't look like the size dot; the eraser has none.
            opacityDial.ink = if (pv.erasingActive) TEXT else pv.color or 0xFF000000.toInt()
            opacityLabel.text = "$pct %"
            opacityDial.contentDescription = "Deckkraft $pct %, nach oben oder unten ziehen, antippen für 100 %"
            refreshRecent()
            (colorChip.background as GradientDrawable).setColor(chipHeld ?: pv.color)
            for (k in 0 until swatchBar.childCount) {
                setSwatch(swatchBar.getChildAt(k), palette[k], !pv.erasingActive && palette[k] == pv.color)
            }
            if (!compact) brushChip.text = pv.brush.name
            brushChip.contentDescription = "Pinsel: ${pv.brush.name}"
            toolButton.setImageResource(toolIcon(pv.tool))
            toolButton.contentDescription = "Werkzeug: ${pv.tool.label}"
            symButton.contentDescription = pv.symType?.let {
                "Symmetrie: ${it.label}" + if (it == SymType.RADIAL || it == SymType.KALEIDO) " ${pv.symN}" else ""
            } ?: "Symmetrie"
            setActive(symButton, if (pv.symType != null) 1 else 0)
            selectButton.contentDescription = when (pv.mode) {
                PaintView.Mode.TRANSFORM -> "Transformieren"
                PaintView.Mode.SELECT -> "Auswahl: ${pv.selTool.label}"
                PaintView.Mode.DRAW, PaintView.Mode.GUIDE -> "Auswahl"
            }
            val selectState = when {
                pv.mode == PaintView.Mode.SELECT || pv.mode == PaintView.Mode.TRANSFORM -> 2
                pv.selMask != null -> 1
                else -> 0
            }
            guideButton.contentDescription = if (pv.mode == PaintView.Mode.GUIDE) "Hilfslinien: Fertig" else pv.guide?.type?.label ?: "Hilfslinien und Referenzbild"
            val guideState = when {
                pv.mode == PaintView.Mode.GUIDE -> 2
                pv.guide != null || pv.ruler != null || pv.grid != null || refBitmap != null || navigatorOpen -> 1
                else -> 0
            }
            // One accent slides between the drawing tools (toolPill); a second one at the same time (guides being
            // edited while a fill tool is on, say) sits on its own button. While selecting, the pen selects, so the
            // accent is on the selection button alone.
            val selecting = pv.mode == PaintView.Mode.SELECT
            if (selecting && (selectBar.childCount == 0 || barCombine != pv.selCombine)) fillSelectBar()
            selectBar.reveal(selecting && !fullscreen)
            val tools = listOf(
                brushChip to if (!selecting && pv.tool == Tool.BRUSH && !pv.erasingActive && !pv.picking) 2 else 0,
                eraserButton to if (!selecting && pv.erasingActive) 2 else 0,
                pipetteButton to if (!selecting && pv.picking) 2 else 0,
                toolButton to if (!selecting && pv.tool != Tool.BRUSH) 2 else 0,
                selectButton to selectState,
                guideButton to guideState,
            )
            val lead = tools.firstOrNull { it.second == 2 }?.first
            for ((v, state) in tools) setActive(v, state, pilled = v == lead)
            toolPill.moveTo(lead)
            // Layers are created at first layout, after onCreate.
            layerButton.contentDescription = "Ebenen: " + (pv.layers.getOrNull(pv.active)?.name ?: "Ebene 1") +
                if (pv.editMask && pv.layers.getOrNull(pv.active)?.mask != null) " (Maske)" else ""
            setActive(layerButton, if (layersOpen) 1 else 0)
            refreshLayers()
        }
        paintView.onChange = {
            refresh()
            scheduleNavigatorThumb()
        }
        paintView.onViewChange = { updateNavigatorViewport() }
        // Three-finger drag: up = bigger, down = smaller (double or half every 150 dp); right = more opaque, left = less
        // (100 % over 400 dp). Measured from the values when the gesture started.
        var adjustFrom: Pair<Float, Float>? = null
        paintView.onNote = { note(it) }
        paintView.onFillTolerance = { t ->
            if (t != null) hud.text = "Toleranz ${(t * 100).roundToInt()} %"
            hud.reveal(t != null)
        }
        paintView.onAdjust = { axis, delta ->
            val pv = paintView
            val (size0, opacity0) = adjustFrom ?: (pv.size to pv.opacity).also { adjustFrom = it }
            when (axis) {
                1 -> pv.size = (size0 * 2f.pow(-delta / (150 * dp))).coerceIn(1f, MAX_SIZE.toFloat())
                2 -> pv.opacity = (opacity0 + delta / (400 * dp)).coerceIn(0.05f, 1f)
                else -> adjustFrom = null
            }
            if (axis != 0) {
                hud.text = if (axis == 1) "Größe ${pv.size.roundToInt()} px" else "Deckkraft ${(pv.opacity * 100).roundToInt()} %"
                brushPreview.show(pv.size, pv.viewLinear, pv.brush, if (pv.erasingActive) null else pv.color, pv.opacity * pv.brush.opacity)
            }
            hud.reveal(axis != 0)
            brushPreview.reveal(axis != 0)
            refresh()
        }
        paintView.onEdit = {
            blank = false
            changedSinceVersion = true
            paintView.removeCallbacks(autosaveSoon)
            paintView.postDelayed(autosaveSoon, AUTOSAVE_DELAY_MS)
            paintView.removeCallbacks(captureFrame)
            paintView.postDelayed(captureFrame, FRAME_DELAY_MS)
            scheduleNavigatorThumb()
            refresh()
        }

        colorChip.setOnClickListener {
            pickColor(colorChip, paintView.color, beside = true) { paintView.color = it; paintView.eraser = false; refresh() }
        }
        refreshSwatches()
        // First tap goes back to the brush; while it is the tool, a tap picks another brush. Long press always picks
        // (also for shapes, which draw with the brush).
        brushChip.setOnClickListener {
            val pv = paintView
            if (pv.mode != PaintView.Mode.SELECT && pv.tool == Tool.BRUSH && !pv.eraser && !pv.picking) brushPicker(brushChip)
            else {
                pv.cancelSelect()
                pv.tool = Tool.BRUSH
                pv.eraser = false
                pv.picking = false
                refresh()
            }
        }
        brushChip.setOnLongClickListener { brushPicker(brushChip); true }
        // While selecting, eraser, pipette and tools end it and switch on rather than toggle.
        eraserButton.setOnClickListener {
            val pv = paintView
            pv.eraser = !pv.eraser || pv.mode == PaintView.Mode.SELECT
            pv.cancelSelect()
            refresh()
        }
        // Pipette: the next touch takes the color from the picture. A long finger press does the same anytime.
        pipetteButton.setOnClickListener {
            val pv = paintView
            pv.picking = !pv.picking || pv.mode == PaintView.Mode.SELECT
            pv.cancelSelect()
            refresh()
        }
        // Tool: brush, fill, gradients, shapes; options for all of them.
        toolButton.setOnClickListener {
            val pv = paintView
            fun tile(t: Tool) = Tile(t.label, if (t == Tool.BRUSH) R.drawable.ic_brush else toolIcon(t), selected = pv.tool == t) {
                pv.tool = t
                pv.cancelSelect()
                if (t == Tool.CLONE) note("Klonstempel: antippen setzt die Quelle, Stift ruhig halten eine neue", long = true)
            }
            gridMenu(toolButton, listOf(
                "Malen" to listOf(Tool.BRUSH, Tool.FILL, Tool.CLONE, Tool.LIQUIFY, Tool.TEXT).map(::tile),
                "Verläufe" to listOf(Tool.LINEAR, Tool.RADIAL, Tool.SWEEP).map(::tile) + listOf(
                    Tile("Verlauf wählen", picture = gradientPreview(pv.gradientSpec, pv.color), selected = pv.gradientSpec != null) {
                        gradientToolDialog()
                    },
                ),
                "Formen" to listOf(Tool.LINE, Tool.RECT, Tool.ELLIPSE, Tool.POLYGON, Tool.LASSO).map(::tile),
            ), footer = listOf(Tile("Optionen…", R.drawable.ic_settings) { toolOptions() }))
        }
        symButton.setOnClickListener {
            val pv = paintView
            val icons = mapOf(
                SymType.MIRROR_V to R.drawable.ic_sym_v, SymType.MIRROR_H to R.drawable.ic_sym_h,
                SymType.MIRROR_VH to R.drawable.ic_sym_vh, SymType.RADIAL to R.drawable.ic_sym_radial,
                SymType.KALEIDO to R.drawable.ic_sym_kaleido,
            )
            gridMenu(symButton, listOf("Symmetrie" to listOf(Tile("Aus", R.drawable.ic_x, selected = pv.symType == null) { pv.symType = null }) +
                SymType.entries.map { s ->
                    // Radial and kaleidoscope ask for the number of segments.
                    val n = if (pv.symType == s && (s == SymType.RADIAL || s == SymType.KALEIDO)) " (${pv.symN})" else ""
                    Tile(s.label + n, icons.getValue(s), selected = pv.symType == s) {
                        if (s == SymType.RADIAL || s == SymType.KALEIDO) askSegments(s) else pv.symType = s
                    }
                }), columns = 3)
        }
        selectButton.setOnClickListener { selectionMenu(selectButton) }
        guideButton.setOnClickListener {
            if (paintView.mode == PaintView.Mode.GUIDE) {
                paintView.endGuideEdit()
                refresh()
            } else {
                guideMenu(guideButton)
            }
        }
        imageButton.setOnClickListener { imageMenu(imageButton) }
        layerButton.setOnClickListener {
            layersOpen = !layersOpen
            refresh()
            layerPanel.slideFromEnd(layersOpen, (288 + 16) * dp)
        }
        // Long press: slider through all undo steps.
        val undoButton = iconButton(R.drawable.ic_undo, "Rückgängig (lange drücken: Verlauf)") { paintView.undo(); refresh() }
        undoButton.setOnLongClickListener { historySlider(); true }
        val redoButton = iconButton(R.drawable.ic_redo, "Wiederholen") { paintView.redo(); refresh() }
        val fitButton = iconButton(R.drawable.ic_fit, "Einpassen (lange drücken: Ansicht spiegeln)") {
            if (!paintView.fit(animate = true)) note("Bereits eingepasst")
        }
        // Long press flips too; on a phone that is the only way, there is no room for the flip button.
        fitButton.setOnLongClickListener { paintView.flipView(); true }
        val flipButton = iconButton(R.drawable.ic_flip, "Ansicht spiegeln") { paintView.flipView() }
        val fullscreenButton = iconButton(R.drawable.ic_fullscreen, "Vollbild") { setFullscreen(true) }
        // Logo = main menu (the gallery).
        val logoButton = ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.CENTER
            foreground = highlight(10f)
            springy()
            contentDescription = "YFPaint: Galerie"
            tooltipText = "Galerie"
            setOnClickListener { gallery() }
        }
        // Picture name = file menu.
        titleView.setOnClickListener { anchor ->
            gridMenu(anchor, listOf(
                "Bild" to listOf(
                    Tile("Umbenennen", R.drawable.ic_pencil) { renamePicture(currentId) {} },
                    Tile("Neues Bild", R.drawable.ic_file_plus) { newPictureDialog() },
                    Tile("Öffnen (.yfpaint, .psd)", R.drawable.ic_folder) { openDocument() },
                    Tile("Versionen", R.drawable.ic_history) { versionsDialog(currentId) },
                    // The paper color itself as the picture.
                    Tile("Papierfarbe", picture = swatch(paintView.paper)) {
                        pickColor(anchor, paintView.paper) { paintView.paper = it; paintView.onEdit() }
                    },
                ),
                "Importieren und exportieren" to listOf(
                    Tile("Bild importieren", R.drawable.ic_image_plus) {
                        startActivityForResult(
                            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
                            REQ_IMPORT,
                        )
                    },
                    Tile("Foto aufnehmen", R.drawable.ic_camera) { takePhoto() },
                    Tile("Exportieren", R.drawable.ic_upload) { exportMenu(anchor) },
                    Tile("Teilen", R.drawable.ic_share) { sharePicture() },
                ),
                "Galerie" to listOf(
                    Tile("Sichern (ZIP)", R.drawable.ic_archive) { requestBackup() },
                    Tile("Wieder\u00ADherstellen", R.drawable.ic_archive_restore) { requestRestore() },
                ),
                "Pinsel und Paletten" to libraryTiles {},
            ), footer = listOf(Tile("Einstellungen…", R.drawable.ic_settings) { settings() }))
        }
        refresh()

        showTitle()
        paintView.invalidate()

        val bar = ((if (compact) 40 else 44) * dp).toInt()
        val left = island().apply {
            addView(logoButton, LinearLayout.LayoutParams(bar, bar))
            addView(divider())
            addView(titleView, LinearLayout.LayoutParams(WRAP_CONTENT, bar))
        }
        val middle = island().apply {
            addView(brushChip)
            addView(eraserButton)
            addView(pipetteButton)
            addView(divider())
            addView(toolButton)
            addView(selectButton)
            addView(symButton)
            addView(guideButton)
            addView(divider())
            addView(imageButton)
        }
        toolPill.attach(middle)
        val right = island().apply {
            addView(undoButton)
            addView(redoButton)
            addView(divider())
            addView(fitButton)
            if (!compact) addView(flipButton)
            addView(fullscreenButton)
            addView(divider())
            addView(layerButton)
        }
        val margin = ((if (compact) 8 else 16) * dp).toInt()
        val gap = ((if (compact) 8 else 12) * dp).toInt()
        // Tablet: scrolls sideways only when the toolbars don't fit (portrait, small DeX window). Otherwise it
        // ignores touches, so the gaps between the toolbars still belong to the canvas.
        fun scroller(row: View) = object : HorizontalScrollView(this) {
            override fun onTouchEvent(e: MotionEvent) = (canScrollHorizontally(1) || canScrollHorizontally(-1)) && super.onTouchEvent(e)

            // Buttons show their press at once unless the row can scroll.
            override fun shouldDelayChildPressedState() = canScrollHorizontally(1) || canScrollHorizontally(-1)
        }.apply {
            isFillViewport = true
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        // Phone: the rows never scroll; the picture name is cut and buttons get narrower until they fit.
        val topRow = (if (compact) FittedRow(this, bar, titleView) else LinearLayout(this)).apply {
            setPadding(margin, gap, margin, gap)
            addView(left)
            addView(Space(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f).apply { marginStart = gap })
            // Phone upright: the drawing tools get their own row at the bottom.
            if (!toolsBelow) {
                addView(middle)
                addView(Space(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f).apply { marginEnd = gap })
            }
            addView(right)
        }
        val top = if (compact) topRow else scroller(topRow)
        val bottom = if (toolsBelow) FittedRow(this, bar, null).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(margin, gap, margin, gap)
            addView(middle)
        } else null
        // Toolbar row height: island = button + 2 × 4 dp padding.
        val rowH = 2 * gap + bar + (8 * dp).toInt()
        // Color, recent colors, palette, size and opacity. The card scrolls if the window is too short for it. Its
        // column animates changes (a new recent color).
        val rail = object : ScrollView(this) {
            override fun shouldDelayChildPressedState() = canScrollVertically(1) || canScrollVertically(-1)
        }.apply {
            background = rounded(SURFACE, 16f, BORDER)
            clipToOutline = true
            elevation = 8 * dp
            isClickable = true
            isVerticalScrollBarEnabled = false
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((8 * dp).toInt(), (8 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt())
                // The color chip pops bigger when a picked color lands (and buttons spring); the padding has room.
                clipToPadding = false
                layoutTransition = Motion.smoothLayout()
                addView(colorChip, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
                addView(divider(vertical = true))
                addView(recentBar)
                addView(recentDivider)
                addView(swatchBar)
                addView(divider(vertical = true))
                // Labels full width, so a new number doesn't change their size (which the layout transition would animate).
                addView(sizeDial, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
                addView(sizeLabel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(opacityDial, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
                addView(opacityLabel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            })
        }

        // Drag from the color chip onto the picture (pen or finger): the loupe follows, letting go takes the color
        // under it, like the pipette. Letting go back on the rail or off the picture changes nothing. A tap still
        // opens the color picker: the touch only becomes a drag once it leaves the slop, then the chip's own press
        // is cancelled so no click follows.
        val loupe = ColorLoupe(this).apply { visibility = View.GONE }
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val viewAt = IntArray(2)
        val railAt = IntArray(2)
        val chipAt = IntArray(2)
        var dragging = false
        var downX = 0f
        var downY = 0f
        // With the fill tool the chip drops its color instead (ColorDrop): letting go fills the area there. Resting
        // on the picture shows the fill already, then dragging sideways changes its tolerance (PaintView.fillMove).
        var dropping = false
        var filling = false
        var restX = 0f
        var restY = 0f
        val rested = Runnable {
            filling = paintView.dropFill(restX, restY)
            if (filling) loupe.cancel()
        }
        colorChip.setOnTouchListener { v, e ->
            // Loupe and picture share the window's content frame, so view coordinates are the same for both.
            paintView.getLocationOnScreen(viewAt)
            val x = e.rawX - viewAt[0]
            val y = e.rawY - viewAt[1]
            rail.getLocationOnScreen(railAt)
            val onRail = e.rawX < railAt[0] + rail.width && e.rawY >= railAt[1] && e.rawY < railAt[1] + rail.height
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    downX = e.rawX
                    downY = e.rawY
                    // The rail scrolls when the window is short; a drag from the chip is the loupe's.
                    v.parent.requestDisallowInterceptTouchEvent(true)
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && hypot(e.rawX - downX, e.rawY - downY) > slop) {
                        dragging = true
                        MotionEvent.obtain(e).apply { action = MotionEvent.ACTION_CANCEL }.also { v.onTouchEvent(it) }.recycle()
                        dropping = paintView.canDropFill
                        filling = false
                        restX = Float.NaN
                        loupe.start(x, y, paintView.color)
                    }
                    if (dragging && dropping) {
                        if (filling) paintView.fillMove(x)
                        else {
                            loupe.move(x, y, null)
                            if (onRail || !(hypot(x - restX, y - restY) <= slop)) { // also true for the first point (NaN)
                                restX = x
                                restY = y
                                paintView.removeCallbacks(rested)
                                if (!onRail) paintView.postDelayed(rested, DROP_REST_MS)
                            }
                        }
                    } else if (dragging) loupe.move(x, y, if (onRail) null else paintView.colorAt(x, y))
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val was = dragging
                    if (dragging && dropping) {
                        dragging = false
                        paintView.removeCallbacks(rested)
                        val up = e.actionMasked == MotionEvent.ACTION_UP
                        if (!filling) {
                            loupe.cancel()
                            if (up && !onRail) filling = paintView.dropFill(x, y)
                        }
                        if (filling) if (up) paintView.fillUp() else paintView.cancelFill()
                    } else if (dragging) {
                        dragging = false
                        val picked = if (e.actionMasked == MotionEvent.ACTION_UP && !onRail) paintView.colorAt(x, y) else null
                        if (picked == null) loupe.cancel()
                        else {
                            // The color counts at once; only the chip waits for the drop to land, then pops.
                            val old = paintView.color
                            paintView.color = picked
                            paintView.eraser = false
                            paintView.picking = false
                            chipHeld = old
                            refresh()
                            colorChip.getLocationOnScreen(chipAt)
                            val r = colorChip.width / 2f
                            loupe.land(picked, chipAt[0] - viewAt[0] + r, chipAt[1] - viewAt[1] + r, r) {
                                chipHeld = null
                                refresh()
                                colorChip.scaleX = 1.2f
                                colorChip.scaleY = 1.2f
                                colorChip.animate().scaleX(1f).scaleY(1f).setDuration(Motion.ENTER_MS).setInterpolator(Spring(0.45f))
                            }
                        }
                    }
                    was
                }
                else -> dragging
            }
        }

        // The picture fits between the toolbars: rail on the left (40 dp + 2 × 8 dp padding), toolbar row on top and,
        // on a phone, the tools row at the bottom.
        val belowTop = rowH
        val aboveBottom = if (toolsBelow) rowH else margin
        val normalLeft = 2 * margin + (56 * dp).toInt()
        val exitFullscreen = island().apply {
            background = rounded((SURFACE and 0xFFFFFF) or 0xCC000000.toInt(), 16f, BORDER)
            visibility = View.GONE
            addView(iconButton(R.drawable.ic_fullscreen_exit, "Vollbild beenden") { setFullscreen(false) })
        }
        applyFullscreen = { animate ->
            val showBars = !fullscreen
            if (fullscreen) paintView.fitInsets.set(0, 0, 0, 0) else paintView.fitInsets.set(normalLeft, belowTop, margin, aboveBottom)
            if (animate) {
                top.reveal(showBars)
                rail.reveal(showBars)
                bottom?.reveal(showBars)
                exitFullscreen.reveal(fullscreen)
                if (layersOpen) layerPanel.slideFromEnd(showBars, (288 + 16) * dp)
                if (paintView.mode == PaintView.Mode.SELECT) selectBar.reveal(showBars)
            } else {
                val vis = if (showBars) View.VISIBLE else View.GONE
                top.visibility = vis
                rail.visibility = vis
                bottom?.visibility = vis
                exitFullscreen.visibility = if (fullscreen) View.VISIBLE else View.GONE
                layerPanel.visibility = if (layersOpen && showBars) View.VISIBLE else View.GONE
            }
            window.insetsController?.let { ic ->
                if (fullscreen) {
                    ic.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    ic.hide(WindowInsets.Type.systemBars())
                } else {
                    ic.show(WindowInsets.Type.systemBars())
                }
            }
            if (animate) paintView.post { paintView.fit(animate = true) }
        }
        paintView.fitInsets.set(normalLeft, belowTop, margin, aboveBottom)
        val nav = buildNavigatorCard()
        // A rebuild first takes the kept views out of the old layout.
        for (v in listOf(paintView, wet.view, refView)) (v.parent as? ViewGroup)?.removeView(v)
        setContentView(FrameLayout(this).apply {
            fitsSystemWindows = true
            addView(paintView)
            // Wet layer lies exactly over the canvas; it ignores touches, so they reach the PaintView below. It sits in
            // a frame of its own: LowLatencyCanvasView (graphics-core 1.0.4) lays its SurfaceView out at its own
            // position in the parent, so away from 0,0 (edge-to-edge, below the status bar) the live stroke showed
            // that far off the pen. In the frame its position is always 0,0.
            addView(FrameLayout(this@MainActivity).apply { addView(wet.view) })
            addView(refView, refView.layoutParams ?: FrameLayout.LayoutParams(0, 0, Gravity.TOP or Gravity.START))
            addView(nav, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START))
            // Under the toolbars, so a big brush doesn't cover them.
            addView(brushPreview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(rail, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.START or Gravity.CENTER_VERTICAL).apply {
                leftMargin = margin
                topMargin = belowTop
                bottomMargin = aboveBottom
            })
            addView(layerPanel, FrameLayout.LayoutParams((288 * dp).toInt(), WRAP_CONTENT, Gravity.END or Gravity.TOP).apply {
                topMargin = belowTop
                rightMargin = margin
                bottomMargin = aboveBottom
            })
            addView(top, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP))
            bottom?.let { addView(it, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM)) }
            addView(exitFullscreen, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                topMargin = gap
                rightMargin = margin
            })
            addView(selectBar, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = aboveBottom + margin
            })
            addView(hud, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = belowTop
            })
            // Over everything, so it stays visible over toolbars and panel.
            addView(loupe, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        })
        if (fullscreen) applyFullscreen(false)
    }

    // 0 = normal, 1 = switched on (raised), 2 = the current tool or mode (accent). pilled: a SlidingPill behind the
    // row draws the accent instead of the button. A change fades background and icon color; the same state again
    // changes nothing.
    internal val activeStates = WeakHashMap<View, Int>()

    // Short messages in a pill below the toolbars, a toast in the app's look. It is a window of its own, so it also
    // shows over the gallery and other dialogs, and it comes and goes with the card animation. A new one replaces it.
    private var noteView: View? = null
    private val hideNote = Runnable {
        noteView?.let { runCatching { windowManager.removeView(it) } }
        noteView = null
    }

    internal fun note(text: String, long: Boolean = false) {
        if (isFinishing || isDestroyed) return
        window.decorView.removeCallbacks(hideNote)
        // One already showing just takes the new text (quick undos would otherwise flicker in and out).
        (noteView as? ViewGroup)?.let {
            (it.getChildAt(0) as TextView).text = text
            window.decorView.postDelayed(hideNote, if (long) 3500 else 2000)
            return
        }
        val pad = (12 * dp).toInt() // room for the shadow
        val v = FrameLayout(this).apply {
            setPadding(pad, pad, pad, pad)
            addView(uiText(text, 14f, TEXT, medium = true).apply {
                gravity = Gravity.CENTER
                maxWidth = (520 * dp).toInt()
                background = rounded(SURFACE, 22f, BORDER)
                elevation = 6 * dp
                setPadding((18 * dp).toInt(), (11 * dp).toInt(), (18 * dp).toInt(), (11 * dp).toInt())
            })
        }
        windowManager.addView(v, WindowManager.LayoutParams(
            WRAP_CONTENT, WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (76 * dp).toInt() - pad // where the three-finger HUD sits, below the toolbars
            windowAnimations = R.style.YF_CardAnimation
        })
        noteView = v
        window.decorView.postDelayed(hideNote, if (long) 3500 else 2000)
    }

    override fun onDestroy() {
        window.decorView.removeCallbacks(hideNote)
        noteView?.let { runCatching { windowManager.removeViewImmediate(it) } }
        noteView = null
        super.onDestroy()
    }

    // Layers top to bottom, a group's row above its layers (left out while the group is folded). Tap = select (on a
    // group: fold in or out), eye = show/hide, ⋯ or long press = options, hold and drag = move (dragRow).
    // Every layer and group keeps its row (layerRows), so the list's layout transition animates rows that come and go,
    // and rows that move: they are put in order with bringChildToFront, which the transition sees as a layout change
    // (CHANGING, the rows slide) instead of a removal and an addition.
    // Only rebuilds a row when its own text/settings/index changed; pixel edits repaint only that layer's small
    // thumbnail (debounced while sketching rapidly) so an open panel doesn't stall pen-up.
    internal val layerRows = HashMap<Any, LinearLayout>() // key: a Layer or a Group
    internal val layerRowKeys = HashMap<Any, List<Any?>>()
    internal val layerThumbs = HashMap<PaintView.Layer, Pair<ImageView, Bitmap>>()
    internal val layerThumbGen = HashMap<PaintView.Layer, Int>()
    internal val thumbPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    internal val thumbRect = Rect()
    internal val refreshThumbs = Runnable {
        if (!::layerPanel.isInitialized || !layersOpen || draggingRow) return@Runnable
        for ((l, pair) in layerThumbs) {
            if (layerThumbGen[l] != l.bitmap.generationId) drawLayerThumb(l, pair.first, pair.second)
        }
    }

    // Layers ticked in the panel to do something with all of them; null = the panel picks the active layer as usual.
    internal var picked: LinkedHashSet<PaintView.Layer>? = null

    // Holding a row lifts it, a group's with the rows of its layers; dragging moves it past the others, which make room.
    // Released where it was lifted, it opens its menu. A layer can go into an unfolded group and out again: below the
    // group's last layer, a bit higher is inside and a bit lower outside, and the row is indented while inside. Nothing
    // changes in the picture until the row is dropped, and that is one undo step. key: the row's Layer or Group.
    internal var draggingRow = false // the rows aren't refilled meanwhile

    internal val customBrushes = ArrayList<Brush>()

    // What a place in the quick menu can do.
    internal enum class Quick(val label: String, val icon: Int, val run: MainActivity.() -> Unit) {
        FLIP("Ansicht spiegeln", R.drawable.ic_flip, { paintView.flipView() }),
        NEW_LAYER("Neue Ebene", R.drawable.ic_plus, { paintView.addLayer() }),
        INVERT("Auswahl umkehren", R.drawable.ic_swap, { paintView.invertSelection() }),
        PICK("Pipette", R.drawable.ic_pipette, { useTool(paintView.tool, picking = true) }),
        ERASER("Radierer", R.drawable.ic_eraser, { useTool(paintView.tool, eraser = !paintView.eraser) }),
        FIT("Einpassen", R.drawable.ic_fit, { paintView.fit(animate = true) }),
        UNDO("Rückgängig", R.drawable.ic_undo, { paintView.undo() }),
        REDO("Wiederholen", R.drawable.ic_redo, { paintView.redo() }),
        BRUSH("Pinsel", R.drawable.ic_brush, { useTool(Tool.BRUSH) }),
        FILL("Füllen", R.drawable.ic_fill, { useTool(Tool.FILL) }),
        LASSO("Lasso-Auswahl", R.drawable.ic_lasso, { paintView.startSelect(SelTool.LASSO) }),
        DESELECT("Auswahl aufheben", R.drawable.ic_x, { paintView.deselect() }),
        TRANSFORM("Transformieren", R.drawable.ic_move, { paintView.startTransform(TransformKind.FREE) }),
        DUPLICATE("Ebene duplizieren", R.drawable.ic_copy, { paintView.duplicateLayer() }),
        MERGE("Nach unten vereinen", R.drawable.ic_merge, { paintView.mergeDown() }),
        GRAY("Tonwert-Check", R.drawable.ic_eye, { paintView.grayscalePreview = !paintView.grayscalePreview }),
        FULLSCREEN("Vollbild", R.drawable.ic_fullscreen, { setFullscreen(!fullscreen) }),
    }

    // Waits for the picture picked for a brush tip or paper (REQ_SHAPE_IMAGE).
    private var pendingShapeImage: ((Bitmap) -> Unit)? = null

    // In the brush editor: the tip (or paper) the brush has from a picture, if any, and buttons to make one from a
    // picture file, the selection or the active layer. set gets the new shape, or null for the built-in one.
    internal inner class ShapeSourceRow(val paper: Boolean, val current: () -> BrushShape?, val set: (BrushShape?) -> Unit) {
        val view = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }

        fun refill() {
            view.removeAllViews()
            val s = current()
            view.addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (s != null) {
                    addView(ImageView(context).apply {
                        setImageBitmap(shapeThumb(s))
                        background = rounded(SURFACE, 8f, ACCENT)
                        contentDescription = if (paper) "Eigenes Papier" else "Eigene Form"
                    }, LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply { marginEnd = (8 * dp).toInt() })
                }
                addView(uiText(
                    when {
                        paper && s != null -> "Eigenes Papier"
                        paper -> "Papier: Standard"
                        s != null -> "Eigene Form"
                        else -> "Form aus einem Bild"
                    }, 13f, if (s != null) TEXT else MUTED,
                ), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (s != null) addView(iconButton(R.drawable.ic_x, if (paper) "Standard-Papier" else "Eigene Form entfernen") { set(null); refill() })
            })
            val fromPicture = paintView.selMask != null
            view.addView(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(LinearLayout(this@MainActivity).apply {
                    addView(pill("Aus Bild…", R.drawable.ic_image, primary = false) {
                        pendingShapeImage = { b -> make(b, recycle = true) }
                        startActivityForResult(
                            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
                            REQ_SHAPE_IMAGE,
                        )
                    })
                    addView(pill(if (fromPicture) "Aus Auswahl" else "Aus Ebene", if (fromPicture) R.drawable.ic_lasso else R.drawable.ic_layers, primary = false) {
                        val b = paintView.liftForShape()
                        if (b == null) note(if (fromPicture) "Die Auswahl ist leer" else "Die Ebene ist leer")
                        else make(b, recycle = true)
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = (8 * dp).toInt() })
                })
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
        }

        // Pixels → shape off the UI thread (a big layer takes a moment), then into the brush.
        private fun make(b: Bitmap, recycle: Boolean) {
            val small = scaledForShape(b)
            if (recycle && small !== b) b.recycle()
            thread {
                val r = runCatching {
                    val w = small.width
                    val h = small.height
                    val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
                    small.recycle()
                    if (paper) BrushShape.paper(px, w, h) else BrushShape.tip(px, w, h)
                }
                runOnUiThread {
                    val s = r.getOrNull()
                    when {
                        r.isFailure -> note("Fehlgeschlagen: ${r.exceptionOrNull()?.message}")
                        s == null -> note(if (paper) "Im Bild ist keine Struktur zu erkennen" else "Im Bild ist nichts zu erkennen")
                        else -> {
                            set(s)
                            refill()
                        }
                    }
                }
            }
        }

        init { refill() }
    }

    // A small landscape (sky, sun, hills) the filter tiles are shown on: colors, light and dark, soft and hard edges.
    internal val sampleScene: Bitmap by lazy {
        val w = (76 * dp).toInt()
        val h = (48 * dp).toInt()
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = LinearGradient(0f, 0f, 0f, h * 0.75f, 0xFF3A7BD5.toInt(), 0xFFF6A35C.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
            p.shader = null
            p.color = 0xFFFFE066.toInt()
            c.drawCircle(w * 0.68f, h * 0.4f, h * 0.16f, p)
            p.color = 0xFF43A047.toInt()
            c.drawOval(-w * 0.25f, h * 0.6f, w * 0.7f, h * 1.5f, p)
            p.color = 0xFF1B5E20.toInt()
            c.drawOval(w * 0.4f, h * 0.72f, w * 1.3f, h * 1.6f, p)
            p.color = 0xFFE53935.toInt()
            c.drawCircle(w * 0.22f, h * 0.78f, h * 0.06f, p)
        }
    }
    internal val filterSamples = HashMap<FilterKind, Bitmap>()
    internal val blendSamples = HashMap<BlendMode, Bitmap>()

    // Also save when the app leaves the screen; Android may kill it any time after onStop.
    override fun onStop() {
        super.onStop()
        if (sizeKey.isNotEmpty()) {
            brushSizes[sizeKey] = paintView.size
            brushOpacities[sizeKey] = paintView.opacity
        }
        val brushSize = brushSizes[paintView.brush.name] ?: paintView.size
        val brushOpacity = brushOpacities[paintView.brush.name] ?: paintView.opacity
        prefs.edit()
            .putInt("color", paintView.color)
            .putFloat("size", brushSize)
            .putFloat("opacity", brushOpacity)
            .putString("brush", paintView.brush.name)
            .putString("brushSizes", JSONObject(brushSizes as Map<*, *>).toString())
            .putString("brushOpacities", JSONObject(brushOpacities as Map<*, *>).toString())
            .putFloat("curvePressure", paintView.curves.pressure)
            .putFloat("curveTilt", paintView.curves.tilt)
            .putFloat("curveVelocity", paintView.curves.velocity)
            .putFloat("fillTolerance", paintView.fillTolerance)
            .putInt("fillGap", paintView.fillGap)
            .putBoolean("fillAll", paintView.fillAll)
            .putBoolean("cloneAll", paintView.cloneAll)
            .putBoolean("cloneAligned", paintView.cloneAligned)
            .putBoolean("shapeFill", paintView.shapeFill)
            .putBoolean("snap", paintView.snap)
            .apply()
        paintView.removeCallbacks(autosaveSoon)
        saveAutosave(leaving = true)
    }

    // Saves the current picture and its gallery thumbnail. The id is taken now, so a picture switch right after
    // cannot send this snapshot to the wrong file.
    // leaving: the picture is left (another one opens, the app goes to the background), so a change since the
    // last version becomes a version. versionName: a save point the user asked for; it is always made and kept.
    internal fun saveAutosave(leaving: Boolean = false, versionName: String? = null) {
        if (versionName != null) blank = false
        if (!restored || blank || paintView.layers.isEmpty()) return
        val project = paintView.snapshot(forSave = true)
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
                tmp.outputStream().use {
                    // Encoded layers are kept, so the next save only encodes what changed after this one.
                    writeProject(it, project) { l, png ->
                        val b = l.source ?: return@writeProject
                        val gen = l.sourceGen
                        paintView.post { paintView.rememberPng(b, gen, png) }
                    }
                }
                check(tmp.renameTo(pictureFile(id))) { "Datei nicht ersetzbar" }
                thumbFile(id).outputStream().use { thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (version) addVersion(id, now, versionName)
            } catch (e: Throwable) {
                Log.w("YFPaint", "autosave failed", e)
                File(picturesDir, "$id.tmp").delete()
                runOnUiThread { saveFailed(id, version, e) }
            }
            thumb.recycle()
        }
    }

    // The last good save is still there, but new strokes are not: say so, and try again until it works.
    private fun saveFailed(id: String, version: Boolean, e: Throwable) {
        if (isFinishing || isDestroyed) return
        val full = picturesDir.usableSpace < 50_000_000L
        note(if (full) "Nicht gespeichert: Speicher voll. Bitte Platz schaffen." else "Nicht gespeichert: ${e.message ?: e.javaClass.simpleName}", long = true)
        if (id != currentId) return
        if (version) changedSinceVersion = true
        paintView.removeCallbacks(autosaveSoon)
        paintView.postDelayed(autosaveSoon, SAVE_RETRY_MS)
    }

    // The open picture's name in the toolbar.
    internal fun showTitle() {
        if (::titleView.isInitialized) titleView.text = nameOf(currentId) ?: "Ohne Namen"
    }

    internal enum class ImageType(val label: String, val format: Bitmap.CompressFormat, val ext: String, val mime: String) {
        PNG("PNG", Bitmap.CompressFormat.PNG, "png", "image/png"),
        JPEG("JPEG", Bitmap.CompressFormat.JPEG, "jpg", "image/jpeg"),
        WEBP("WebP", Bitmap.CompressFormat.WEBP_LOSSLESS, "webp", "image/webp"),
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
            REQ_OPEN -> openFile(uri)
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
            REQ_LIB_EXPORT -> exportLibrary(uri)
            REQ_LIB_IMPORT -> importLibrary(uri)
            REQ_SHAPE_IMAGE -> pendingShapeImage?.let { done ->
                pendingShapeImage = null
                background("Bild gelesen", "Bild lässt sich nicht lesen") {
                    val b = decodeImage(uri, SHAPE_SOURCE_SIDE, SHAPE_SOURCE_SIDE)
                    runOnUiThread { done(b) }
                }
            }
            REQ_REFERENCE -> background("Referenzbild geöffnet", "Öffnen fehlgeschlagen") {
                val b = decodeImage(uri, 2048, 2048)
                val png = java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
                val ref = PaintView.ReferenceImage(
                    bitmap = b,
                    x = prefs.getFloat("refX", 88 * dp),
                    y = prefs.getFloat("refY", 76 * dp),
                    w = prefs.getInt("refW", (240 * dp).toInt()),
                    png = png,
                )
                runOnUiThread {
                    paintView.reference = ref
                    syncReferenceView(ref)
                    paintView.onEdit()
                }
            }
            REQ_FONT -> {
                val cb = pendingFontImport
                pendingFontImport = null
                background("Schriftart importiert", "Schriftart ungültig") {
                    val rawName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    } ?: "Schrift.ttf"
                    val fileName = sanitizeFontFileName(rawName)
                    val dest = File(fontsDir, fileName)
                    val tmp = File(fontsDir, "$fileName.tmp")
                    try {
                        contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { out -> input.copyTo(out) }
                        } ?: error("Datei nicht lesbar")
                        require(tmp.length() in 1..MAX_FONT_BYTES) { "Schriftdatei zu groß" }
                        // Validate that Android can load the font before keeping it.
                        Typeface.createFromFile(tmp)
                        if (!tmp.renameTo(dest)) {
                            tmp.copyTo(dest, overwrite = true)
                            tmp.delete()
                        }
                    } catch (e: Throwable) {
                        tmp.delete()
                        throw e
                    }
                    runOnUiThread { cb?.invoke("file:$fileName") }
                }
            }
        }
    }

    // Slow file work runs off the UI thread; the result shows as a toast.
    // Throwable, not Exception: a huge or broken file can run out of memory, and the current picture must stay untouched.
    internal fun background(done: String, failed: String, work: () -> Unit) {
        thread {
            val message = try {
                work()
                done
            } catch (e: Throwable) {
                "$failed: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { note(message, long = true) }
        }
    }
}
