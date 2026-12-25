package de.yf.paint

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.app.UiModeManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.MotionEvent
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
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
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Space
import android.widget.Switch
import android.widget.TextView
import androidx.core.content.FileProvider
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

private const val JPEG_QUALITY = 92
private const val QUICK_SLOTS = 6
private const val QUICK_SIDE_DP = 200
private const val REQ_SAVE = 1
private const val REQ_OPEN = 2
private const val REQ_IMPORT = 3
private const val REQ_CAMERA = 4
private const val REQ_REFERENCE = 5
private const val REQ_PSD = 6
private const val REQ_ZIP = 7
private const val REQ_BACKUP = 8
private const val REQ_RESTORE = 9
private const val REQ_LIB_EXPORT = 10
private const val REQ_LIB_IMPORT = 11
private const val REQ_SHAPE_IMAGE = 12
private const val REQ_FONT = 13
// Gallery files that go into a backup, relative to the pictures folder. Restore accepts nothing else (no paths
// outside the folder, no other files).
// The gallery's order (GallerySort.key) in the tools prefs, and each order's icon in the sort menu.
private const val GALLERY_SORT_KEY = "gallerySort"
private val SORT_ICONS = mapOf(
    GallerySort.MODIFIED to R.drawable.ic_history,
    GallerySort.CREATED to R.drawable.ic_file_plus,
    GallerySort.NAME to R.drawable.ic_text,
    GallerySort.SIZE to R.drawable.ic_resize,
)
private val BACKUP_NAME = Regex("""\d+(\.yfpaint|\.png|\.name|\.stack|-frames/(\d+\.jpg|\.paused)|-versions/\d+\.(yfpaint|png|name))""")
// Imported fonts in a backup (FONT_DIR/<file>), named as sanitizeFontFileName leaves them.
private const val FONT_DIR = "fonts"
private const val MAX_FONT_BYTES = 20L * 1024 * 1024
// After a failed autosave the next try comes this much later (it warns again if it fails too).
private const val SAVE_RETRY_MS = 30_000L
// Versions: one when you leave a changed picture (other picture, app in background) and at most every
// VERSION_EVERY_MS while painting. The newest MAX_AUTO_VERSIONS automatic ones are kept, named ones until deleted.
private const val VERSION_EVERY_MS = 10 * 60_000L
private const val MAX_AUTO_VERSIONS = 20
// Largest single file a restore writes; anything bigger is not from YFPaint.
private const val MAX_BACKUP_ENTRY = 1L shl 30

// Long side a picture is read at for a brush tip or paper (BrushShape) before it is cut down further.
private const val SHAPE_SOURCE_SIDE = 1024
private fun pictures(n: Int) = if (n == 1) "1 Bild" else "$n Bilder"
// Gallery thumbnails and timelapse frames: long side in pixels.
private const val THUMB_SIDE = 400
private const val FRAME_SIDE = 1280
// A timelapse frame is taken this long after the last change, so a stroke in progress is never half recorded.
private const val FRAME_DELAY_MS = 400L
// Toolbar shows this many palette colors; the color dialog shows all.
private const val TOOLBAR_SWATCHES = 8
// Colors last painted with: kept, and shown in the rail at most (without the current color and the toolbar swatches).
private const val RECENT_KEPT = 8
private const val RECENT_SHOWN = 4
// brushSizes key for the eraser; brushes use their name. A brush name can't start with a NUL character.
private const val ERASER_SIZE_KEY = "\u0000eraser"

private val MEDIUM: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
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

// One slider in the brush editor. hint: small second line. Shown in percent, or in degrees.
// applies = false dims the row: the setting does nothing for that brush.
private class Param(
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
private val TIPPED: (Brush) -> Boolean = { !it.smooth && it.smudge == 0f }
// Spacing a smooth line gets in the brush editor when a stamp setting changes, so the change shows at once.
private const val STAMP_SPACING = 0.05f
private fun withStamps(b: Brush) = if (b.smooth) b.copy(spacing = STAMP_SPACING) else b

// Tabs of the brush editor, each with cards: title and sliders.
private val BRUSH_PARAMS = listOf(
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

// One choice in a grid menu (gridMenu): an icon, or a small picture, above its name. selected = the current one
// (or switched on); danger = deletes something, in red.
private class Tile(
    val label: String,
    val icon: Int = 0,
    val picture: Bitmap? = null,
    val selected: Boolean = false,
    val danger: Boolean = false,
    val action: () -> Unit,
)

// Filters that blur, sharpen or add something, in their own section of the image menu; the rest are adjustments.
private val FILTER_EFFECTS = listOf(FilterKind.BLUR, FilterKind.SHARPEN, FilterKind.MOTION, FilterKind.NOISE, FilterKind.PIXELATE)

// Settings the filter tiles are shown with, where the defaults would change nothing (or too little to see).
private val FILTER_DEMO = mapOf(
    FilterKind.BRIGHTNESS to floatArrayOf(35f, 30f),
    FilterKind.HSL to floatArrayOf(120f, 20f, 0f),
    FilterKind.LEVELS to floatArrayOf(80f, 175f, 1f),
    FilterKind.CURVES to floatArrayOf(-64f, 10f, 64f),
    FilterKind.SHARPEN to floatArrayOf(2f, 3f),
    FilterKind.NOISE to floatArrayOf(40f, 1f),
)

// Curve slider 0..100 <-> gamma 1/3..3, 50 = linear.
private fun gammaOf(progress: Int) = 3f.pow((progress - 50) / 50f)
private fun progressOf(gamma: Float) = (50 + 50 * ln(gamma) / ln(3f)).roundToInt().coerceIn(0, 100)

private fun SeekBar.onChange(f: (Int) -> Unit) = setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
    override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) = f(p)
    override fun onStartTrackingTouch(sb: SeekBar) {}
    override fun onStopTrackingTouch(sb: SeekBar) {}
})

// Floating Navigator preview canvas: draws the cached small bitmap of the whole picture plus the live viewport
// polygon (from PaintView.viewportInDoc). Zero recompositing on pan/zoom/rotate (120 fps).
private class NavigatorCanvas(
    context: Context,
    private val dp: Float,
    private val accent: Int,
) : View(context) {
    var thumb: Bitmap? = null
    var docW = 1
    var docH = 1
    var viewportProvider: ((FloatArray) -> Unit)? = null
    var onPanToDoc: (Float, Float) -> Unit = { _, _ -> }
    var onPinchWidth: (Float) -> Unit = {}
    var onPinchEnd: () -> Unit = {}

    private val vp = FloatArray(8)
    private val path = android.graphics.Path()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xAA000000.toInt()
        strokeWidth = 3.2f * dp
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = accent
        strokeWidth = 1.8f * dp
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = (accent and 0x00FFFFFF) or 0x1A000000
    }
    private val dst = RectF()
    private var pinchSpan = 0f

    private fun span(e: MotionEvent) = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || docW <= 0 || docH <= 0) return
        dst.set(0f, 0f, w, h)
        thumb?.let { canvas.drawBitmap(it, null, dst, bmpPaint) }
        val prov = viewportProvider ?: return
        prov(vp)
        val sx = w / docW
        val sy = h / docH
        path.reset()
        path.moveTo(vp[0] * sx, vp[1] * sy)
        path.lineTo(vp[2] * sx, vp[3] * sy)
        path.lineTo(vp[4] * sx, vp[5] * sy)
        path.lineTo(vp[6] * sx, vp[7] * sy)
        path.close()
        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, haloPaint)
        canvas.drawPath(path, boxPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pinchSpan = 0f
                if (width > 0 && height > 0) {
                    onPanToDoc((e.x / width).coerceIn(0f, 1f) * docW, (e.y / height).coerceIn(0f, 1f) * docH)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                pinchSpan = span(e)
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinchSpan > 0f && e.pointerCount >= 2) {
                    val s = span(e)
                    if (s > 1f) {
                        onPinchWidth(s / pinchSpan)
                        pinchSpan = s
                    }
                } else if (pinchSpan == 0f && width > 0 && height > 0) {
                    onPanToDoc((e.x / width).coerceIn(0f, 1f) * docW, (e.y / height).coerceIn(0f, 1f) * docH)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pinchSpan > 0f) {
                    pinchSpan = 0f
                    onPinchEnd()
                }
            }
        }
        return true
    }
}

// Interactive multi-stop gradient bar: renders checkerboard + live LinearGradient with draggable circular handles.
// Tap empty space to insert a stop (interpolated color), drag a handle to move it, tap the selected handle to pick color.
private class GradientBar(
    context: Context,
    private val dp: Float,
    private val border: Int,
    private val accent: Int,
    private val opaqueOnly: Boolean,
) : View(context) {
    var stops: MutableList<GradStop> = mutableListOf(
        GradStop(0f, 0xFF000000.toInt()),
        GradStop(1f, 0xFFFFFFFF.toInt()),
    )
    var selected = 0
    var onChanged: () -> Unit = {}
    var onPickColor: (Int) -> Unit = {}

    private val padX = 14f * dp
    private val barH = 26f * dp
    private val handleR = 11f * dp
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val checkDark = Paint().apply { color = 0x22888888 }
    private val checkLight = Paint().apply { color = 0x11FFFFFF }
    private val rect = RectF()
    private val clipPath = android.graphics.Path()
    private var dragging = -1
    private var downX = 0f
    private var moved = false
    private var wasSelected = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    private fun barLeft() = padX
    private fun barRight() = maxOf(padX + 1f, width - padX)
    private fun xOf(pos: Float) = barLeft() + (barRight() - barLeft()) * pos.coerceIn(0f, 1f)
    private fun posOf(x: Float) = ((x - barLeft()) / (barRight() - barLeft())).coerceIn(0f, 1f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (56 * dp).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val left = barLeft()
        val right = barRight()
        val top = 4f * dp
        val bottom = top + barH
        rect.set(left, top, right, bottom)
        val r = 8f * dp

        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
        canvas.clipPath(clipPath)
        val cell = 6f * dp
        var y = top
        var row = 0
        while (y < bottom) {
            var x = left
            var col = row and 1
            while (x < right) {
                canvas.drawRect(x, y, x + cell, y + cell, if ((col and 1) == 0) checkDark else checkLight)
                x += cell; col++
            }
            y += cell; row++
        }
        val spec = GradSpec(stops)
        paint.shader = LinearGradient(left, 0f, right, 0f, spec.colorsArray(), spec.positionsArray(), Shader.TileMode.CLAMP)
        paint.color = Color.WHITE
        canvas.drawRect(rect, paint)
        paint.shader = null
        canvas.restore()

        strokePaint.color = border
        strokePaint.strokeWidth = 1f * dp
        canvas.drawRoundRect(rect, r, r, strokePaint)

        // Draw handles along the bottom edge of the bar (selected handle last, on top).
        val hy = bottom + 11f * dp
        fun drawHandle(idx: Int) {
            val st = stops[idx]
            val hx = xOf(st.pos)
            val isSel = idx == selected
            // Connector stem up to the bar.
            paint.color = if (isSel) accent else border
            canvas.drawRect(hx - 1f * dp, bottom, hx + 1f * dp, hy - handleR + 2f * dp, paint)
            // Soft shadow.
            paint.color = 0x33000000
            canvas.drawCircle(hx, hy + 1.2f * dp, handleR, paint)
            // Fill with stop color (opaque preview).
            paint.color = st.color or 0xFF000000.toInt()
            canvas.drawCircle(hx, hy, handleR - 1.5f * dp, paint)
            // Outer ring.
            strokePaint.color = if (isSel) accent else Color.WHITE
            strokePaint.strokeWidth = (if (isSel) 2.8f else 2f) * dp
            canvas.drawCircle(hx, hy, handleR - strokePaint.strokeWidth / 2f, strokePaint)
        }
        for (i in stops.indices) if (i != selected) drawHandle(i)
        if (selected in stops.indices) drawHandle(selected)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x
                moved = false
                // Find closest handle within generous touch radius (22 dp).
                var best = -1
                var bestD = 22f * dp
                stops.forEachIndexed { i, st ->
                    val d = kotlin.math.abs(e.x - xOf(st.pos))
                    if (d < bestD) { bestD = d; best = i }
                }
                if (best >= 0) {
                    wasSelected = best == selected
                    selected = best
                    dragging = best
                    invalidate()
                    onChanged()
                } else if (stops.size < Gradients.MAX_STOPS) {
                    val p = posOf(e.x)
                    var c = Gradients.sample(GradSpec(stops), p)
                    if (opaqueOnly) c = c or 0xFF000000.toInt()
                    stops.add(GradStop(p, c))
                    selected = stops.lastIndex
                    dragging = selected
                    wasSelected = false
                    invalidate()
                    onChanged()
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (dragging in stops.indices) {
                    if (!moved && kotlin.math.abs(e.x - downX) > slop * 0.5f) moved = true
                    if (moved) {
                        val st = stops[dragging]
                        stops[dragging] = st.copy(pos = posOf(e.x))
                        invalidate()
                        onChanged()
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (e.actionMasked == MotionEvent.ACTION_UP && !moved && wasSelected && dragging in stops.indices) {
                    onPickColor(dragging)
                }
                dragging = -1
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}

// Track of a slider: modern pill track...
// to the thumb, optional center zero-tick for bipolar ranges, and optional gradient (color picker brightness).
private class SliderTrack(
    private val back: Int,
    private val border: Int,
    private val fill: Int,
    private val tick: Int,
    private val origin: Float,
    private val height: Float,
    private val over: Float,
    private var gradStart: Int? = null,
    private var gradEnd: Int? = null,
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var gradShader: Shader? = null
    private var gradLeft = Float.NaN
    private var gradRight = Float.NaN

    fun setGradient(start: Int, end: Int) {
        if (gradStart == start && gradEnd == end) return
        gradStart = start
        gradEnd = end
        gradShader = null
        invalidateSelf()
    }

    override fun onLevelChange(level: Int): Boolean {
        invalidateSelf()
        return true
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cy = b.exactCenterY()
        val top = cy - height / 2
        val bottom = top + height
        val left = b.left - over
        val right = b.right + over
        val radius = height / 2

        val gs = gradStart
        val ge = gradEnd
        if (gs != null && ge != null) {
            if (gradShader == null || gradLeft != left || gradRight != right) {
                gradLeft = left
                gradRight = right
                gradShader = LinearGradient(left, 0f, right, 0f, gs, ge, Shader.TileMode.CLAMP)
            }
            paint.shader = gradShader
            paint.color = Color.WHITE
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
            paint.shader = null
        } else {
            paint.color = back
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
            val zero = if (origin <= 0f) left else b.left + b.width() * origin
            val at = b.left + b.width() * level / 10000f
            if (origin in 0.01f..0.99f) {
                paint.color = tick
                val tw = maxOf(1.5f, height * 0.22f)
                val th = height * 1.45f
                canvas.drawRoundRect(zero - tw / 2, cy - th / 2, zero + tw / 2, cy + th / 2, tw / 2, tw / 2, paint)
            }
            val f0 = minOf(zero, at)
            val f1 = maxOf(zero, at)
            if (f1 - f0 > 0.5f) {
                paint.color = fill
                canvas.drawRoundRect(f0, top, f1, bottom, radius, radius, paint)
            }
        }
        strokePaint.color = border
        strokePaint.strokeWidth = maxOf(1f, height * 0.12f)
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, strokePaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// Elevated circular knob with crisp accent ring, subtle drop shadow, and a glowing press halo while dragged.
private class SliderThumb(
    private val dp: Float,
    private val core: Int,
    private val ring: Int,
) : Drawable() {
    private val box = (28 * dp).toInt()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private var pressed = false

    override fun isStateful() = true

    override fun onStateChange(state: IntArray): Boolean {
        val p = android.R.attr.state_pressed in state
        if (p == pressed) return false
        pressed = p
        invalidateSelf()
        return true
    }

    override fun getIntrinsicWidth() = box
    override fun getIntrinsicHeight() = box

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        if (pressed) {
            fillPaint.color = (ring and 0x00FFFFFF) or 0x38000000
            canvas.drawCircle(cx, cy, 13.5f * dp, fillPaint)
        }
        // Soft elevation shadow below the knob.
        fillPaint.color = 0x33000000
        canvas.drawCircle(cx, cy + 1.2f * dp, (if (pressed) 10.6f else 9.6f) * dp, fillPaint)
        val r = (if (pressed) 10.2f else 9.2f) * dp
        fillPaint.color = core
        canvas.drawCircle(cx, cy, r, fillPaint)
        ringPaint.color = ring
        ringPaint.strokeWidth = (if (pressed) 3.0f else 2.5f) * dp
        canvas.drawCircle(cx, cy, r - ringPaint.strokeWidth / 2, ringPaint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(filter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

// Size or opacity in the rail: a round button like the color chip that shows its value inside (level 0..1: size as
// a dot that grows, opacity as a pie slice). Dragging up or down on it changes the value (onDrag: px moved down since
// the drag began, null = let go); a tap without dragging clicks it.
private class Dial(
    context: Context, private val pie: Boolean, private val ring: Int, ink: Int, private val track: Int,
    private val onDrag: (Float?) -> Unit,
) : View(context) {
    var level = 0f
        set(v) {
            if (field != v) invalidate()
            field = v
        }
    // Color of the dot or slice (opacity: the current color).
    var ink = ink
        set(v) {
            if (field != v) invalidate()
            field = v
        }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downY = 0f
    private var dragging = false

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(cx, cy) - d / 2
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = d
        paint.color = ring
        c.drawCircle(cx, cy, r, paint)
        paint.style = Paint.Style.FILL
        val inner = r - 4 * d
        if (pie) {
            paint.color = track
            c.drawCircle(cx, cy, inner, paint)
            paint.color = ink
            c.drawArc(cx - inner, cy - inner, cx + inner, cy + inner, -90f, 360f * level, true, paint)
        } else {
            paint.color = ink
            c.drawCircle(cx, cy, maxOf(1.5f * d, inner * level), paint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downY = e.rawY
                dragging = false
                isPressed = true
                // The rail scrolls when the window is short; this drag belongs to the dial.
                parent.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                // Measured from where the drag began, so the value doesn't jump by the slop.
                if (!dragging && abs(e.rawY - downY) > slop) {
                    dragging = true
                    downY = e.rawY
                }
                if (dragging) onDrag(e.rawY - downY)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isPressed = false
                if (dragging) onDrag(null) else if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
            }
        }
        return true
    }
}

// The brush in the middle of the window while size or opacity change (three fingers or a dial): one dab as the
// brush paints it at full pressure, through the view's zoom, rotation and mirroring, so the picture below shows
// through. Smooth brushes are a hard disc; stamped ones show their tip (hardness, grain, chalk, splatter) with its
// roundness and angle, and paper grain cut out like in a finished stroke. opacity = brush opacity × the opacity
// setting, the most a stroke builds up to. Flow, jitter and scatter are left out: they only show over many stamps.
// A dark and a light ring at the brush width keep it visible on any color; the eraser (color null) and smudge
// brushes, which paint no color, only have the rings. Lies over the canvas and takes no touches.
private class BrushPreview(context: Context) : View(context) {
    private var size = 0f
    private val view = Matrix()
    private var brush = Brush("")
    private var color: Int? = null
    private var opacity = 1f
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()
    // Tips.grain is shared with the renderer: only read here, its scale comes from the canvas.
    private val grainPaint = Paint().apply {
        shader = Tips.grain
        blendMode = BlendMode.DST_OUT
    }

    // size in document px; view = PaintView.viewLinear.
    fun show(size: Float, view: Matrix, brush: Brush, color: Int?, opacity: Float) {
        this.size = size
        this.view.set(view)
        this.brush = brush
        this.color = color
        this.opacity = opacity
        invalidate()
    }

    // Dab and rings overlap, but fading them without an offscreen layer looks the same and skips a full-window
    // layer per frame.
    override fun hasOverlappingRendering() = false

    override fun onDraw(c: Canvas) {
        val d = resources.displayMetrics.density
        val cx = width / 2f
        val cy = height / 2f
        val r = size * view.mapRadius(1f) / 2
        val b = brush
        val col = color
        if (col != null && b.smudge == 0f && r > 0f) {
            val grain = b.grain > 0f
            // Like drawFinished: grain is cut out of the whole dab once, inside a layer over its bounds.
            if (grain) c.saveLayer(cx - r, cy - r, cx + r, cy + r, null)
            paint.style = Paint.Style.FILL
            paint.color = col or 0xFF000000.toInt()
            paint.alpha = (255 * opacity).roundToInt()
            if (b.smooth) c.drawCircle(cx, cy, r, paint)
            else {
                // The stamp's own matrix (StrokeRenderer.stamp), in document px, then through the view.
                val tip = Tips.of(b)
                matrix.setTranslate(-tip.width / 2f, -tip.height / 2f)
                matrix.postScale(size / tip.width, size * b.roundness / tip.height)
                matrix.postRotate(b.angle)
                matrix.postConcat(view)
                matrix.postTranslate(cx, cy)
                c.drawBitmap(tip, matrix, paint)
            }
            if (grain) {
                grainPaint.shader = Tips.grainOf(b)
                grainPaint.alpha = (b.grain * 255).toInt()
                c.translate(cx, cy)
                c.concat(view)
                c.drawPaint(grainPaint)
                c.restore()
            }
        }
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3 * d
        paint.color = 0x66000000
        c.drawCircle(cx, cy, r, paint)
        paint.strokeWidth = d
        paint.color = 0xE6FFFFFF.toInt()
        c.drawCircle(cx, cy, r, paint)
    }
}

private fun Animator.then(f: () -> Unit) = apply {
    addListener(object : AnimatorListenerAdapter() {
        override fun onAnimationEnd(a: Animator) = f()
    })
}

// A color dragged from the chip with the fill tool shows its fill after resting this long on the picture.
private const val DROP_REST_MS = 400L

// The ring that follows the pen while a color is dragged from the color chip onto the picture: top half the color
// under the pen (null off the picture or back on the rail, then the current one), bottom half the current color, a
// small ring marks the point it reads. It springs open from the pen (start), the top half fades between colors
// (move), and it shrinks away (cancel) or turns into a drop that flies in an arc to the chip and splashes there
// (land). Lies over everything and takes no touches. Platform animators only, so "remove animations" skips it all.
private class ColorLoupe(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private var px = 0f
    private var py = 0f
    private var current = 0
    // Color in the top half, fading towards target.
    private var top = 0
    private var target = 0
    // Ring size: 0 = gone, 1 = full; the opening spring overshoots a little.
    private var k = 0f
    private var dropX = 0f
    private var dropY = 0f
    private var dropR = 0f
    private var dropColor = 0
    private var splashX = 0f
    private var splashY = 0f
    private var splashR = 0f
    private var splashA = 0f
    private var anim: Animator? = null
    private var fade: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val oval = RectF()

    private fun animator(ms: Long, interpolator: TimeInterpolator, step: (Float) -> Unit) =
        ValueAnimator.ofFloat(0f, 1f).also {
            it.duration = ms
            it.interpolator = interpolator
            it.addUpdateListener { a ->
                step(a.animatedValue as Float)
                invalidate()
            }
        }

    // Ends the running animation at once, so a landing drop still arrives (onLanded runs). A finished one is left
    // alone: end() on a finished ValueAnimator plays it to its end again, listeners and all, which hid the loupe.
    private fun finish() {
        anim?.takeIf { it.isStarted }?.end()
        anim = null
    }

    private fun run(a: Animator) {
        finish()
        anim = a
        a.start()
    }

    fun start(x: Float, y: Float, current: Int) {
        finish()
        px = x
        py = y
        this.current = current
        top = current
        target = current
        dropR = 0f
        splashA = 0f
        alpha = 1f
        visibility = VISIBLE
        run(animator(Motion.ENTER_MS, Spring(0.55f)) { k = it })
    }

    fun move(x: Float, y: Float, picked: Int?) {
        px = x
        py = y
        val t = picked ?: current
        if (t != target) {
            target = t
            fade?.cancel()
            fade = ValueAnimator.ofArgb(top, t).apply {
                duration = 120
                interpolator = Motion.EASE
                addUpdateListener {
                    top = it.animatedValue as Int
                    invalidate()
                }
                start()
            }
        }
        invalidate()
    }

    fun cancel() {
        val k0 = k
        run(animator(Motion.EXIT_MS + 60, Motion.EXIT) {
            k = k0 * (1 - it)
            alpha = 1 - it
        }.then { visibility = GONE })
    }

    // The ring closes into a drop of the picked color, which flies in an arc to the chip (center cx, cy, radius
    // chipR), growing to its size; onLanded runs when it gets there, then a ring of the color spreads from the chip.
    fun land(picked: Int, cx: Float, cy: Float, chipR: Float, onLanded: () -> Unit) {
        fade?.takeIf { it.isStarted }?.end()
        val x0 = px
        val y0 = py
        val k0 = k
        val r0 = 10 * d
        // Control point above the middle: the drop rises a little and falls onto the chip.
        val ctrlX = (x0 + cx) / 2
        val ctrlY = minOf(y0, cy) - 0.3f * hypot(cx - x0, cy - y0)
        dropColor = picked
        dropX = x0
        dropY = y0
        splashX = cx
        splashY = cy
        // One animator in three parts (close 160 ms, fly 420 ms, splash 380 ms), so ending it early (a new drag,
        // animations off) still lands the drop: onLanded runs exactly once.
        val closeEnd = 160f / 960
        val flyEnd = 580f / 960
        var landed = false
        fun landNow() {
            if (landed) return
            landed = true
            k = 0f
            dropR = 0f
            onLanded()
        }
        run(animator(960, LinearInterpolator()) { t ->
            when {
                t < closeEnd -> {
                    val p = Motion.EXIT.getInterpolation(t / closeEnd)
                    k = k0 * (1 - p)
                    dropR = r0 * p
                }
                t < flyEnd -> {
                    k = 0f
                    val p = Motion.EASE.getInterpolation((t - closeEnd) / (flyEnd - closeEnd))
                    val u = 1 - p
                    dropX = u * u * x0 + 2 * u * p * ctrlX + p * p * cx
                    dropY = u * u * y0 + 2 * u * p * ctrlY + p * p * cy
                    dropR = r0 + (chipR - r0) * p
                }
                else -> {
                    landNow()
                    val p = Motion.EASE.getInterpolation((t - flyEnd) / (1 - flyEnd))
                    splashR = chipR * (1 + 1.2f * p)
                    splashA = 1 - p
                }
            }
        }.then {
            landNow()
            splashA = 0f
            visibility = GONE
        })
    }

    override fun hasOverlappingRendering() = false

    // A dark and a light line, so an edge shows on any color.
    private fun outline(c: Canvas, x: Float, y: Float, r: Float) {
        paint.style = Paint.Style.STROKE
        for ((width, color) in listOf(2.5f * d to 0x66000000, d to 0xE6FFFFFF.toInt())) {
            paint.strokeWidth = width
            paint.color = color
            c.drawCircle(x, y, r, paint)
        }
    }

    override fun onDraw(c: Canvas) {
        if (k > 0f) {
            val r = 40 * d * k
            val w = 14 * d * k
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = w
            oval.set(px - r, py - r, px + r, py + r)
            paint.color = top or 0xFF000000.toInt()
            c.drawArc(oval, 180f, 180f, false, paint)
            paint.color = current or 0xFF000000.toInt()
            c.drawArc(oval, 0f, 180f, false, paint)
            outline(c, px, py, r - w / 2)
            outline(c, px, py, r + w / 2)
            outline(c, px, py, 4 * d * k)
        }
        if (dropR > 0f) {
            paint.style = Paint.Style.FILL
            paint.color = dropColor or 0xFF000000.toInt()
            c.drawCircle(dropX, dropY, dropR, paint)
            outline(c, dropX, dropY, dropR)
        }
        if (splashA > 0f) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 6 * d * splashA
            paint.color = dropColor or 0xFF000000.toInt()
            paint.alpha = (255 * splashA).roundToInt()
            c.drawCircle(splashX, splashY, splashR, paint)
        }
    }
}

class MainActivity : Activity() {
    private lateinit var paintView: PaintView
    private lateinit var layerPanel: ScrollView
    private lateinit var layerList: LinearLayout
    // The layer panel is open (or opening); while it slides out it is still visible but no longer open.
    private var layersOpen = false
    private var dp = 1f
    // UI colors from res/values(-night)/colors.xml, read on use, so the toolbars follow the dark mode setting.
    // One accent: the current tool or mode and main actions.
    private val BG get() = getColor(R.color.bg)
    private val SURFACE get() = getColor(R.color.surface)
    private val RAISED get() = getColor(R.color.raised)
    private val BORDER get() = getColor(R.color.border)
    private val TEXT get() = getColor(R.color.text)
    private val ICON get() = getColor(R.color.icon)
    private val MUTED get() = getColor(R.color.muted)
    private val ACCENT get() = getColor(R.color.accent)
    private val ON_ACCENT get() = getColor(R.color.on_accent)
    private val DANGER get() = getColor(R.color.danger)
    private fun night() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    // Phone: smaller buttons. Read when the UI is built; onConfigurationChanged rebuilds it when this changes (a
    // foldable opened or closed, a DeX window resized past the line).
    private val compact get() = resources.configuration.smallestScreenWidthDp < 600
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
    private val picturesDir by lazy { File(filesDir, "pictures").apply { mkdirs() } }
    private val trashDir by lazy { File(filesDir, "trash").apply { mkdirs() } }
    private var currentId = ""
    // An empty canvas that is no gallery picture yet (first start, open picture deleted): not saved or listed until edited.
    private var blank = false
    private fun pictureFile(id: String) = File(picturesDir, "$id.yfpaint")
    private fun thumbFile(id: String) = File(picturesDir, "$id.png")
    // A picture's name, if it has one: a small text file next to it, so renaming never rewrites the picture.
    private fun nameFile(id: String) = File(picturesDir, "$id.name")
    private fun nameOf(id: String) = runCatching { nameFile(id).readText().trim().take(100) }.getOrNull()?.ifEmpty { null }
    private fun setName(id: String, name: String?) {
        if (name.isNullOrBlank()) nameFile(id).delete() else nameFile(id).writeText(name.trim().take(100))
    }
    private fun framesDir(id: String) = File(picturesDir, "$id-frames")
    private fun timelapsePausedFile(id: String) = File(framesDir(id), ".paused")
    private fun isTimelapsePaused(id: String) = timelapsePausedFile(id).exists()
    private fun setTimelapsePaused(id: String, paused: Boolean) {
        val f = timelapsePausedFile(id)
        if (paused) {
            f.parentFile?.mkdirs()
            runCatching { f.writeText("1") }
        } else {
            f.delete()
        }
    }
    private fun timelapseFrames(id: String): List<File> =
        framesDir(id).listFiles { f -> f.isFile && f.name.endsWith(".jpg", ignoreCase = true) }
            ?.sortedBy { it.name }.orEmpty()
    // Earlier states of a picture: <id>-versions/<time>.yfpaint with <time>.png thumbnail and optional <time>.name.
    private fun versionsDir(id: String) = File(picturesDir, "$id-versions")
    private fun newId() = System.currentTimeMillis().toString()
    private fun setCurrent(id: String) {
        currentId = id
        blank = false
        prefs.edit().putString("current", id).apply()
        changedSinceVersion = false
        lastVersionTime = System.currentTimeMillis()
        showTitle()
    }
    // UI thread: whether the current picture changed since its last version, and when that version was made.
    private var changedSinceVersion = false
    private var lastVersionTime = System.currentTimeMillis()
    // Timelapse: a small frame of the picture after each change (debounced), written on the save queue.
    private val captureFrame = Runnable {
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
    private val autosaveQueue = Executors.newSingleThreadExecutor()
    private var restored = false
    private var incoming: Intent? = null // pictures shared to YFPaint or a file opened with it, waiting for takeIncoming()
    private val prefs by lazy { getSharedPreferences("tools", MODE_PRIVATE) }
    // snapshot() commits a floating selection, so while one floats the save waits instead of interrupting it.
    private val autosaveSoon = object : Runnable {
        override fun run() {
            if (paintView.mode != PaintView.Mode.TRANSFORM) saveAutosave() else paintView.postDelayed(this, AUTOSAVE_DELAY_MS)
        }
    }
    // Saved named palettes: the toolbar shows the active palette's first colors, the color dialog shows all.
    private val palettes = ArrayList<NamedPalette>()
    private var activePalette = 0
    private var harmonyKind = HarmonyKind.COMPLEMENT
    private val palette: MutableList<Int> get() = palettes[activePalette].colors
    private val customGradients = ArrayList<NamedGradient>()
    private lateinit var swatchBar: LinearLayout
    // Colors last painted with, newest first (prefs "recentColors"); recentBar shows recentShown of them.
    private val recentColors = ArrayList<Int>()
    private lateinit var recentBar: LinearLayout
    private lateinit var recentDivider: View
    private var recentShown = emptyList<Int>()
    // Size and opacity last used per brush name and for the eraser (prefs "brushSizes", "brushOpacities").
    // sizeKey: what the current values belong to.
    private val brushSizes = HashMap<String, Float>()
    private val brushOpacities = HashMap<String, Float>()
    private var sizeKey = ""
    // Size or opacity while three fingers change it (PaintView.onAdjust).
    private lateinit var hud: TextView
    private lateinit var titleView: TextView
    // Reference picture over the canvas: drag to move, pinch to resize, tap to pick a color from it.
    private lateinit var refView: ImageView
    private var refBitmap: Bitmap? = null
    // Floating Navigator preview card: shows the whole picture + live viewport polygon, tap/drag to pan, pinch to resize.
    private var navigatorOpen = false
    private var navigatorCard: LinearLayout? = null
    private var navigatorCanvas: NavigatorCanvas? = null
    private var navigatorZoomLabel: TextView? = null
    private var navigatorThumb: Bitmap? = null
    private val refreshNavThumb = Runnable { updateNavigatorThumb() }
    // Camera photo target while the camera app is open.
    // ponytail: lost if Android kills the app while the camera is open; keep it in onSaveInstanceState if that happens.
    private var pendingPhoto: Uri? = null
    private val fontsDir by lazy { File(filesDir, FONT_DIR).apply { mkdirs() } }
    private var pendingFontImport: ((String) -> Unit)? = null
    private var textSize = 96f
    private var textFamily = "sans-serif"
    private var textBold = false
    private var textItalic = false
    private var textAlign = TextAlign.LEFT
    private var textLineSpacing = 1.0f
    private var textLetterSpacing = 0.0f

    private fun availableFonts(): List<Pair<String, String>> {
        val custom = fontsDir.listFiles { f ->
            f.isFile && (f.name.endsWith(".ttf", ignoreCase = true) || f.name.endsWith(".otf", ignoreCase = true))
        }?.sortedBy { it.name.lowercase() }?.map { f ->
            f.nameWithoutExtension.replace('_', ' ').take(18) to "file:${f.name}"
        }.orEmpty()
        return FONTS + custom
    }

    private fun resolveTypeface(family: String, bold: Boolean, italic: Boolean): Typeface {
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

    // The picture's name as a file name, without extension.
    private fun fileName() = (nameOf(currentId) ?: "Zeichnung").replace(Regex("[^\\p{L}\\p{N} _-]"), "_").take(60)

    // The picture as PNG to another app (chat, mail, Drive) through the share sheet. The file lies in the cache and is
    // handed out by FileProvider (androidx.core, which graphics-core brings along); sharing the same name again
    // replaces it.
    private fun sharePicture() {
        val bitmap = paintView.export()
        val name = fileName()
        thread {
            val result = runCatching {
                val file = File(File(cacheDir, "share").apply { mkdirs() }, "$name.png")
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                FileProvider.getUriForFile(this, "$packageName.share", file)
            }
            bitmap.recycle()
            runOnUiThread {
                result.onSuccess { uri ->
                    // ClipData carries the read grant through the chooser and gives the share sheet its preview.
                    val send = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    send.clipData = ClipData.newRawUri(name, uri)
                    startActivity(Intent.createChooser(send, null))
                }.onFailure { note("Teilen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", long = true) }
            }
        }
    }

    // Copied pixels also go to Android's clipboard, as a PNG in cache/share/ handed out by the FileProvider (the
    // clipboard grants read access to the app that pastes). One file, overwritten by each copy.
    private val clipFile get() = File(File(cacheDir, "share").apply { mkdirs() }, "Zwischenablage.png")
    private val clipUri get() = FileProvider.getUriForFile(this, "$packageName.share", clipFile)
    private val clipboard get() = getSystemService(ClipboardManager::class.java)

    private fun copyToSystem(b: Bitmap) {
        thread {
            val ok = runCatching { clipFile.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }.isSuccess
            runOnUiThread { if (ok) clipboard.setPrimaryClip(ClipData.newUri(contentResolver, "YFPaint", clipUri)) }
        }
    }

    private fun clipHasImage() = clipboard.primaryClipDescription?.hasMimeType("image/*") == true

    // Our own copy goes back where it was copied from; a picture another app copied is imported like a file.
    private fun pasteClip() {
        val uri = clipboard.primaryClip?.takeIf { it.description.hasMimeType("image/*") }?.getItemAt(0)?.uri
        if (uri == null || (uri == clipUri && paintView.hasClipboard)) return paintView.paste()
        importImage(uri, "Eingefügt")
    }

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

    // Building blocks of the floating toolbars, layer panel and gallery.
    private fun rounded(color: Int, radius: Float, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius * dp
        if (stroke != 0) setStroke(dp.toInt().coerceAtLeast(1), stroke)
    }

    // Touch feedback over a view (its background shows the state): a soft tint while pressed that fades out on
    // release, instead of the Material ripple.
    private fun highlight(radius: Float) = StateListDrawable().apply {
        setExitFadeDuration(300)
        addState(intArrayOf(android.R.attr.state_pressed), rounded((TEXT and 0xFFFFFF) or 0x1F000000, radius))
    }

    // A toolbar card. Clickable, so touches between its buttons never reach the canvas.
    private fun island() = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        val p = (4 * dp).toInt()
        setPadding(p, p, p, p)
        background = rounded(SURFACE, 14f, BORDER)
        elevation = 8 * dp
        isClickable = true
    }

    private fun divider(vertical: Boolean = false) = View(this).apply {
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
    private fun iconButton(icon: Int, label: String, size: Int = if (compact) 40 else 44, onClick: (View) -> Unit = {}) = ImageView(this).apply {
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
    private fun chip(icon: Int, label: String) = uiText(label, 14f, TEXT, medium = true).apply {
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
    private fun pill(label: String, icon: Int, primary: Boolean, onClick: (View) -> Unit) = chip(icon, label).apply {
        val fg = if (primary) ON_ACCENT else TEXT
        setTextColor(fg)
        compoundDrawableTintList = ColorStateList.valueOf(fg)
        background = if (primary) rounded(ACCENT, 10f) else rounded(Color.TRANSPARENT, 10f, BORDER)
        layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (44 * dp).toInt()).apply { marginStart = (8 * dp).toInt() }
        setOnClickListener(onClick)
    }

    // 0 = normal, 1 = switched on (raised), 2 = the current tool or mode (accent). pilled: a SlidingPill behind the
    // row draws the accent instead of the button. A change fades background and icon color; the same state again
    // changes nothing.
    private val activeStates = WeakHashMap<View, Int>()

    private fun setActive(v: View, state: Int, pilled: Boolean = false) {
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
    private fun setSwatch(v: View, c: Int, selected: Boolean) {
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

    private fun toolIcon(t: Tool) = when (t) {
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

    private fun uiText(text: String, size: Float, color: Int, medium: Boolean = false) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (medium) typeface = MEDIUM
    }

    // One choice of several side by side; the accent slides to the chosen one.
    private fun segmented(labels: List<String>, selected: Int, onPick: (Int) -> Unit) = LinearLayout(this).apply {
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
    private fun modernSlider(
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
    private fun switchRow(label: String, on: Boolean, hint: String = "", onChange: (Boolean) -> Unit): LinearLayout {
        val sw = Switch(this).apply {
            isChecked = on
            contentDescription = label
            setOnCheckedChangeListener { _, v -> onChange(v) }
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText(label, 14f, TEXT))
                if (hint.isNotEmpty()) addView(uiText(hint, 12f, MUTED))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(sw)
            setOnClickListener { sw.toggle() }
        }
    }

    // Short messages in a pill below the toolbars, a toast in the app's look. It is a window of its own, so it also
    // shows over the gallery and other dialogs, and it comes and goes with the card animation. A new one replaces it.
    private var noteView: View? = null
    private val hideNote = Runnable {
        noteView?.let { runCatching { windowManager.removeView(it) } }
        noteView = null
    }

    private fun note(text: String, long: Boolean = false) {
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

    // Shows a card dialog (YF.Dialog: rounded surface with a 16 dp inset), widthDp wide at most.
    private fun showCard(dialog: Dialog, content: View, widthDp: Int) {
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setContentView(content)
        dialog.window?.apply {
            setLayout(minOf((widthDp * dp).toInt(), resources.displayMetrics.widthPixels), WRAP_CONTENT)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        dialog.show()
    }

    // Styled text field for card dialogs.
    private fun cardField(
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
    private fun cardDialog(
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
            val bodyView: View = if (scrollable) ScrollView(this@MainActivity).apply {
                isVerticalScrollBarEnabled = false
                addView(body)
            } else body
            addView(bodyView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                if (title.isNotEmpty() || subtitle.isNotEmpty()) topMargin = (14 * dp).toInt()
            })
            if (cancelLabel != null || okLabel != null) {
                addView(LinearLayout(this@MainActivity).apply {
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
    private fun promptCard(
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
    private fun confirmCard(title: String, message: String, okLabel: String, danger: Boolean = true, onOk: () -> Unit) {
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

    // Layers top to bottom, a group's row above its layers (left out while the group is folded). Tap = select (on a
    // group: fold in or out), eye = show/hide, ⋯ or long press = options, hold and drag = move (dragRow).
    // Every layer and group keeps its row (layerRows), so the list's layout transition animates rows that come and go,
    // and rows that move: they are put in order with bringChildToFront, which the transition sees as a layout change
    // (CHANGING, the rows slide) instead of a removal and an addition.
    // Only rebuilds a row when its own text/settings/index changed; pixel edits repaint only that layer's small
    // thumbnail (debounced while sketching rapidly) so an open panel doesn't stall pen-up.
    private val layerRows = HashMap<Any, LinearLayout>() // key: a Layer or a Group
    private val layerRowKeys = HashMap<Any, List<Any?>>()
    private val layerThumbs = HashMap<PaintView.Layer, Pair<ImageView, Bitmap>>()
    private val layerThumbGen = HashMap<PaintView.Layer, Int>()
    private val thumbPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val thumbRect = Rect()
    private val refreshThumbs = Runnable {
        if (!::layerPanel.isInitialized || !layersOpen || draggingRow) return@Runnable
        for ((l, pair) in layerThumbs) {
            if (layerThumbGen[l] != l.bitmap.generationId) drawLayerThumb(l, pair.first, pair.second)
        }
    }

    private fun drawLayerThumb(l: PaintView.Layer, iv: ImageView, thumb: Bitmap) {
        thumb.eraseColor(Color.TRANSPARENT)
        thumbRect.set(0, 0, thumb.width, thumb.height)
        Canvas(thumb).drawBitmap(l.bitmap, null, thumbRect, thumbPaint)
        iv.setImageBitmap(thumb)
        iv.invalidate()
        layerThumbGen[l] = l.bitmap.generationId
    }

    private fun layerRowKey(l: PaintView.Layer, i: Int) = listOf<Any?>(
        i, i == paintView.active, l.name, l.opacity, l.blend, l.visible, l.lockAlpha, l.reference, l.clip,
        l.group != null, l.mask != null, paintView.editMask && i == paintView.active,
        l.adjust?.kind, l.effects?.active == true, paintView.paper, paintView.docW, paintView.docH, picked?.contains(l),
    )

    private fun groupRowKey(g: PaintView.Group) = listOf<Any?>(
        g.name, paintView.layers.count { it.group === g }, g.opacity, g.blend, g.passThrough, g.visible, g.collapsed,
        g.collapsed && paintView.layers.getOrNull(paintView.active)?.group === g,
        picked?.let { p -> paintView.layers.all { it.group !== g || it in p } },
    )

    // Layers ticked in the panel to do something with all of them; null = the panel picks the active layer as usual.
    private var picked: LinkedHashSet<PaintView.Layer>? = null

    private fun pickLayers(on: Boolean) {
        picked = if (on) linkedSetOf(paintView.layers[paintView.active]) else null
        paintView.onChange()
    }

    // Adds these layers, or takes them out if they are all ticked already.
    private fun togglePicked(ls: List<PaintView.Layer>) {
        val p = picked ?: return
        if (p.containsAll(ls)) p.removeAll(ls.toSet()) else p.addAll(ls)
        paintView.onChange()
    }

    private fun fillLayerHeader(row: LinearLayout) {
        val p = picked
        val key = p?.size ?: -1
        if (row.tag == key) return
        row.tag = key
        row.removeAllViews()
        row.addView(uiText(if (p == null) "Ebenen" else "${p.size} ausgewählt", 14f, TEXT, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (p == null) {
            row.addView(iconButton(R.drawable.ic_select_all, "Mehrere Ebenen auswählen", 36) { pickLayers(true) })
            row.addView(iconButton(R.drawable.ic_plus, "Neue Ebene", 36) { paintView.addLayer(); paintView.onChange() })
        } else {
            row.addView(iconButton(R.drawable.ic_more, "Mit den ausgewählten Ebenen", 36) { pickedMenu(it) })
            row.addView(iconButton(R.drawable.ic_x, "Auswahl beenden", 36) { pickLayers(false) })
        }
    }

    private fun pickedMenu(anchor: View) {
        val pv = paintView
        val ls = pv.layers.filter { it in picked.orEmpty() }
        if (ls.isEmpty()) return note("Erst Ebenen antippen")
        // These end the picking: the layers are gone or somewhere else then.
        fun last(label: String, icon: Int, danger: Boolean = false, action: () -> Unit) = Tile(label, icon, danger = danger) {
            picked = null
            action()
        }
        gridMenu(anchor, listOf((if (ls.size == 1) "1 Ebene" else "${ls.size} Ebenen") to listOfNotNull(
            last("Gruppieren", R.drawable.ic_folder) { pv.groupLayers(ls) },
            last("Zu einer Ebene vereinen", R.drawable.ic_merge) { changeCanvas { pv.mergeLayers(ls) } }.takeIf { ls.size > 1 },
            last("Transformieren", R.drawable.ic_move) { pv.startTransform(TransformKind.FREE, only = ls) },
            Tile("Ein- oder ausblenden", R.drawable.ic_eye) { pv.toggleLayers(ls) },
            last("Löschen", R.drawable.ic_trash, danger = true) { if (!pv.deleteLayers(ls)) note("Eine Ebene muss bleiben") },
        )))
    }

    private fun refreshLayers() {
        if (!::layerPanel.isInitialized || !layersOpen || paintView.docW == 0 || draggingRow) return
        // A new list (first opening, or the UI was built again) or a closed panel opening: fill without row transitions.
        val transition = layerList.layoutTransition
        val opening = layerPanel.visibility != View.VISIBLE
        if (layerList.childCount == 0 || opening) {
            layerList.layoutTransition = null
        }
        if (layerList.childCount == 0) {
            layerRows.clear()
            layerRowKeys.clear()
            layerThumbs.clear()
            layerThumbGen.clear()
            layerList.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding((10 * dp).toInt(), 0, 0, (4 * dp).toInt())
            })
        }
        val layers = paintView.layers
        picked?.retainAll(layers.toSet()) // undone or deleted meanwhile
        fillLayerHeader(layerList.getChildAt(0) as LinearLayout)
        val keys = ArrayList<Any>()
        for (i in layers.indices.reversed()) {
            val g = layers[i].group
            if (g != null && layers.getOrNull(i + 1)?.group !== g) keys += g
            if (g == null || !g.collapsed) keys += layers[i]
        }
        val keySet = keys.toSet()
        layerRows.keys.filter { it !in keySet }.forEach { removed ->
            layerList.removeView(layerRows.remove(removed))
            layerRowKeys.remove(removed)
            if (removed is PaintView.Layer) {
                layerThumbs.remove(removed)
                layerThumbGen.remove(removed)
            }
        }
        var staleThumb = false
        val rows = keys.mapIndexed { k, key ->
            val row = layerRows.getOrPut(key) {
                LinearLayout(this).also { layerList.addView(it, minOf(k + 1, layerList.childCount)) }
            }
            if (key is PaintView.Group) {
                val rk = groupRowKey(key)
                if (layerRowKeys[key] != rk) {
                    layerRowKeys[key] = rk
                    fillGroupRow(row, key)
                }
            } else {
                val l = key as PaintView.Layer
                val i = layers.indexOf(l)
                val rk = layerRowKey(l, i)
                if (layerRowKeys[l] != rk) {
                    layerRowKeys[l] = rk
                    fillLayerRow(row, i)
                } else if (layerThumbGen[l] != l.bitmap.generationId) {
                    if (opening) layerThumbs[l]?.let { drawLayerThumb(l, it.first, it.second) }
                    else staleThumb = true
                }
            }
            row
        }
        if ((1 until layerList.childCount).map { layerList.getChildAt(it) } != rows) rows.forEach { layerList.bringChildToFront(it) }
        layerList.layoutTransition = transition
        if (staleThumb) {
            layerPanel.removeCallbacks(refreshThumbs)
            layerPanel.postDelayed(refreshThumbs, 120L)
        }
    }

    // Holding a row lifts it, a group's with the rows of its layers; dragging moves it past the others, which make room.
    // Released where it was lifted, it opens its menu. A layer can go into an unfolded group and out again: below the
    // group's last layer, a bit higher is inside and a bit lower outside, and the row is indented while inside. Nothing
    // changes in the picture until the row is dropped, and that is one undo step. key: the row's Layer or Group.
    private var draggingRow = false // the rows aren't refilled meanwhile

    private fun dragRow(row: LinearLayout, key: Any, menu: () -> Unit) {
        val pv = paintView
        var fingerY = 0f
        var touched = false
        var onMove = {}
        var onDrop = { _: Boolean -> }
        var lifted = false
        row.setOnTouchListener { _, e ->
            fingerY = e.rawY
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> touched = true
                MotionEvent.ACTION_MOVE -> if (lifted) onMove()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touched = false
                    if (lifted) {
                        lifted = false
                        onDrop(e.actionMasked == MotionEvent.ACTION_UP)
                    }
                }
            }
            lifted // else the row's own click and long press
        }
        row.setOnLongClickListener {
            // Without a finger on it (accessibility) there is nothing to drag.
            if (!touched) {
                menu()
                return@setOnLongClickListener true
            }
            if (draggingRow) return@setOnLongClickListener true
            lifted = true
            draggingRow = true
            layerPanel.requestDisallowInterceptTouchEvent(true)

            val rows = (1 until layerList.childCount).map { layerList.getChildAt(it) }
            val keyOf = layerRows.entries.associate { (k, v) -> v to k }
            val block = rows.filter { v -> v === row || (key is PaintView.Group && (keyOf[v] as? PaintView.Layer)?.group === key) }
            val rest = rows - block.toSet()
            val keys = rest.map { keyOf[it] }
            val moved = pv.layers.filter { it === key || (key is PaintView.Group && it.group === key) }
            val blockH = block.sumOf { it.height }
            // Where the block's top would be in front of each of the other rows and after the last one.
            val slots = rest.runningFold(rows.first().top) { y, v -> y + v.height }
            // The group an unfolded group's header or layer above this place belongs to.
            fun groupAbove(s: Int) = when (val k = keys.getOrNull(s - 1)) {
                is PaintView.Layer -> k.group
                is PaintView.Group -> k.takeIf { !it.collapsed }
                else -> null
            }
            fun inside(s: Int) = groupAbove(s)?.let { (keys.getOrNull(s) as? PaintView.Layer)?.group === it } == true
            val home = rows.indexOf(row)
            val homeGroup = (key as? PaintView.Layer)?.group
            val startY = fingerY
            val startScroll = layerPanel.scrollY
            var slot = home
            var group = homeGroup
            var dragged = false

            fun track() {
                val dy = fingerY - startY + layerPanel.scrollY - startScroll
                if (abs(dy) > ViewConfiguration.get(this).scaledTouchSlop) dragged = true
                if (!dragged) return
                // At least half of the row stays in sight when the finger leaves the panel.
                val y = (row.top + dy)
                    .coerceAtMost(layerPanel.scrollY + layerPanel.height - row.height / 2f).coerceAtLeast(layerPanel.scrollY - row.height / 2f)
                    .coerceIn(slots.first() - 4 * dp, slots.last() + row.height / 2f)
                for (v in block) v.translationY = y - row.top
                // A group can't go into another one.
                val s = slots.indices.filter { key is PaintView.Layer || !inside(it) }.minBy { abs(slots[it] - y) }
                if (key is PaintView.Layer) {
                    // At its old place a layer only changes its group when moved clearly.
                    val edge = if (s != home) 0f else if (homeGroup != null) row.height / 4f else -row.height / 4f
                    val g = groupAbove(s)?.takeIf { inside(s) || y - slots[s] <= edge }
                    if (g !== group) {
                        group = g
                        val shift = (if (g != null) 1 else 0) - (if (homeGroup != null) 1 else 0)
                        row.animate().translationX(shift * 16 * dp).setDuration(Motion.FADE_MS).setInterpolator(Motion.EASE)
                    }
                }
                if (s == slot) return
                slot = s
                row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                rest.forEachIndexed { i, v ->
                    val top = slots[i] + if (i >= s) blockH else 0
                    v.animate().translationY((top - v.top).toFloat()).setDuration(Motion.FADE_MS).setInterpolator(Motion.EASE)
                }
            }
            // Near the panel's edge a long list scrolls.
            val scroller = object : Runnable {
                override fun run() {
                    if (!lifted) return
                    val at = IntArray(2).also { layerPanel.getLocationOnScreen(it) }
                    val edge = 40 * dp
                    val over = minOf(0f, fingerY - at[1] - edge) + maxOf(0f, fingerY - at[1] - layerPanel.height + edge)
                    if (dragged && over != 0f) {
                        layerPanel.scrollBy(0, (over.coerceIn(-edge, edge) / 4).roundToInt())
                        track()
                    }
                    layerPanel.postOnAnimation(this)
                }
            }
            onMove = { track() }
            onDrop = { keep ->
                if (!keep) {
                    slot = home
                    group = homeGroup
                }
                fun settle() {
                    val transition = layerList.layoutTransition
                    layerList.layoutTransition = null // the rows already are where the new order puts them
                    for (v in rows) {
                        v.animate().cancel()
                        v.translationX = 0f
                        v.translationY = 0f
                        v.translationZ = 0f
                        v.scaleX = 1f
                        v.scaleY = 1f
                    }
                    for (v in block) {
                        v.tag = null // rowBase sets the background again
                        keyOf[v]?.let { layerRowKeys.remove(it) }
                    }
                    draggingRow = false
                    if (dragged && keep) {
                        // The topmost layer further down; a group's row stands for its layers.
                        val below = keys.drop(slot).firstNotNullOfOrNull { k ->
                            k as? PaintView.Layer ?: pv.layers.lastOrNull { it.group === k && it !in moved }
                        }
                        pv.placeLayers(moved, below, if (key is PaintView.Group) key else group)
                    }
                    refreshLayers()
                    layerList.post { layerList.layoutTransition = transition }
                    if (!dragged && keep) menu()
                }
                if (!dragged) settle()
                else {
                    for (v in block) v.animate().translationY((slots[slot] - row.top).toFloat()).scaleX(1f).scaleY(1f)
                        .setDuration(Motion.EXIT_MS).setInterpolator(Motion.EASE)
                    window.decorView.postDelayed({ settle() }, Motion.EXIT_MS) // runs even if the row is gone
                }
            }
            for (v in block) {
                (v.background as GradientDrawable).setColor(RAISED)
                v.isPressed = false
                v.translationZ = 8 * dp
                v.animate().scaleX(1.03f).scaleY(1.03f).setDuration(Motion.FADE_MS).setInterpolator(Motion.EASE)
            }
            layerPanel.postOnAnimation(scroller)
            true // with the usual vibration
        }
    }

    // Empties a row for filling. It is raised while active; a change fades (tag = whether it was active).
    // indent: a layer in a group sits further in.
    private fun rowBase(row: LinearLayout, active: Boolean, indent: Boolean) {
        row.removeAllViews()
        val bg = row.background as? GradientDrawable ?: rounded(Color.TRANSPARENT, 10f).also {
            row.background = it
            row.gravity = Gravity.CENTER_VERTICAL
            row.foreground = highlight(10f)
        }
        row.setPadding(((if (indent) 22 else 6) * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt())
        if (row.tag != active) {
            val clear = RAISED and 0xFFFFFF
            if (row.tag == null) bg.setColor(if (active) RAISED else clear)
            else Motion.fadeColor(if (active) clear else RAISED, if (active) RAISED else clear) { bg.setColor(it) }
            row.tag = active
        }
    }

    // Layer and group settings go through PaintView.setting: one undo step each, named "<what> · <name>".
    private fun <T> layerSetting(l: PaintView.Layer, what: String, old: T, new: T, set: (T) -> Unit) =
        paintView.setting(l, "$what · ${l.name}", old, new, set)

    // A group's step is kept on its first layer (every step belongs to a layer); its label names the group.
    private fun <T> groupSetting(g: PaintView.Group, what: String, old: T, new: T, set: (T) -> Unit) =
        paintView.setting(paintView.layers.first { it.group === g }, "$what · ${g.name}", old, new, set)

    // Name, details, eye and ⋯ at the end of a layer's or group's row.
    private fun rowEnd(row: LinearLayout, name: String, details: String, visible: Boolean, toggle: () -> Unit, menu: (View) -> Unit) {
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((10 * dp).toInt(), 0, (4 * dp).toInt(), 0)
            addView(uiText(name, 13f, if (visible) TEXT else MUTED, medium = true).apply {
                setSingleLine()
                ellipsize = TextUtils.TruncateAt.END
            })
            addView(uiText(details, 11f, MUTED).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        row.addView(iconButton(
            if (visible) R.drawable.ic_eye else R.drawable.ic_eye_off,
            (if (visible) "Ausblenden: " else "Einblenden: ") + name,
            36,
        ) { toggle() }.apply { if (!visible) imageTintList = ColorStateList.valueOf(MUTED) })
        row.addView(iconButton(R.drawable.ic_more, "Optionen für $name", 36) { menu(it) }.apply {
            imageTintList = ColorStateList.valueOf(MUTED)
        })
    }

    // A group's row: tap folds its layers in and out. While folded, it is raised when the active layer is inside.
    private fun fillGroupRow(row: LinearLayout, g: PaintView.Group) {
        val pv = paintView
        val n = pv.layers.count { it.group === g }
        val members = pv.layers.filter { it.group === g }
        rowBase(row, picked?.containsAll(members) ?: (g.collapsed && pv.layers.getOrNull(pv.active)?.group === g), indent = false)
        row.setOnClickListener {
            if (picked != null) return@setOnClickListener togglePicked(members)
            g.collapsed = !g.collapsed
            pv.onEdit()
        }
        dragRow(row, g) { groupMenu(row, g) }
        // Chevron and folder together are as wide as a layer's thumbnail.
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_chevron_down)
            imageTintList = ColorStateList.valueOf(MUTED)
            rotation = if (g.collapsed) -90f else 0f
        }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
        row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_folder)
            imageTintList = ColorStateList.valueOf(if (g.visible) TEXT else MUTED)
            scaleType = ImageView.ScaleType.CENTER
        }, LinearLayout.LayoutParams((28 * dp).toInt(), (36 * dp).toInt()))
        val details = listOfNotNull(
            if (n == 1) "1 Ebene" else "$n Ebenen",
            "${(g.opacity * 100).roundToInt()} %",
            if (g.passThrough) "Hindurchwirken" else blendName(g.blend).takeIf { g.blend != BlendMode.SRC_OVER },
        ).joinToString(" · ")
        rowEnd(row, g.name, details, g.visible, {
            groupSetting(g, if (g.visible) "Ausblenden" else "Einblenden", g.visible, !g.visible) { g.visible = it }
        }) { groupMenu(it, g) }
    }

    private fun fillLayerRow(row: LinearLayout, i: Int) {
        val l = paintView.layers[i]
        val tw = (48 * dp).toInt()
        val th = (tw * paintView.docH / paintView.docW).coerceIn(1, 2 * tw)
        rowBase(row, picked?.contains(l) ?: (i == paintView.active), l.group != null)
        row.setOnClickListener {
            if (picked != null) return@setOnClickListener togglePicked(listOf(l))
            paintView.active = i
            paintView.flashLayer(l)
            paintView.onChange()
        }
        dragRow(row, l) { layerMenu(row, i) }
        // Clipped layers are indented under their base with an arrow, like in other painting apps.
        if (l.clip) row.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_clip)
            imageTintList = ColorStateList.valueOf(MUTED)
            scaleX = 0.7f
            scaleY = 0.7f
        }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply { marginEnd = (4 * dp).toInt() })
        val thumb = layerThumbs[l]?.second?.takeIf { it.width == tw && it.height == th }
            ?: Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val thumbView = ImageView(this).apply {
            background = rounded(paintView.paper, 5f, BORDER)
            clipToOutline = true
            alpha = if (l.visible) 1f else 0.4f
        }
        drawLayerThumb(l, thumbView, thumb)
        layerThumbs[l] = thumbView to thumb
        row.addView(thumbView, LinearLayout.LayoutParams(tw, th))
        val details = listOfNotNull(
            "${(l.opacity * 100).roundToInt()} %",
            blendName(l.blend).takeIf { l.blend != BlendMode.SRC_OVER },
            "gesperrt".takeIf { l.lockAlpha },
            "Referenz".takeIf { l.reference },
            "Schnittmaske".takeIf { l.clip },
            "Effekte".takeIf { l.effects?.active == true },
            l.mask?.let { if (paintView.editMask && i == paintView.active) "Maske (wird bearbeitet)" else "Maske" },
            l.adjust?.let { "Einstellung: ${it.kind.label}" },
        ).joinToString(" · ")
        rowEnd(row, l.name, details, l.visible, {
            layerSetting(l, if (l.visible) "Ausblenden" else "Einblenden", l.visible, !l.visible) { l.visible = it }
        }) { layerMenu(it, i) }
    }

    // Options for layer i as a grid (gridMenu); it becomes the active layer first, since the PaintView actions work
    // on the active one. Switches (lock, clipping, editing the mask) show as selected tiles while on.
    private fun layerMenu(anchor: View, i: Int) {
        val pv = paintView
        pv.active = i
        val l = pv.layers[i]
        val last = pv.layers.lastIndex
        gridMenu(anchor, listOfNotNull(
            "Ebene" to listOfNotNull(
                Tile("Umbenennen", R.drawable.ic_pencil) {
                    rename("Ebene umbenennen", l.name) { layerSetting(l, "Umbenennen in „$it“", l.name, it) { n -> l.name = n } }
                },
                Tile("Duplizieren", R.drawable.ic_copy) { pv.duplicateLayer() },
                Tile("Auswählen", R.drawable.ic_lasso) { pv.selectLayer() }.takeIf { l.adjust == null },
                // At a group's edge, up/down first takes the layer out of the group.
                Tile("Nach oben", R.drawable.ic_arrow_up) { pv.moveLayer(1) }.takeIf { i < last || l.group != null },
                Tile("Nach unten", R.drawable.ic_arrow_down) { pv.moveLayer(-1) }.takeIf { i > 0 || l.group != null },
                Tile("Mit unterer vereinen", R.drawable.ic_merge) { pv.mergeDown() }.takeIf { i > 0 && pv.layers[i - 1].group === l.group },
                if (l.group == null) Tile("Neue Gruppe", R.drawable.ic_folder) { pv.groupLayer() }
                else Tile("Aus Gruppe lösen", R.drawable.ic_folder) { pv.leaveGroup() },
                Tile("Leeren", R.drawable.ic_eraser) { pv.clear() },
                Tile("Löschen", R.drawable.ic_trash, danger = true) { pv.deleteLayer() }.takeIf { last > 0 },
            ),
            "Darstellung" to lookTiles(anchor, l) + listOfNotNull(
                Tile("Effekte", R.drawable.ic_fx, selected = l.effects?.active == true) {
                    effectsDialog(l)
                }.takeIf { l.adjust == null },
                Tile("Transparenz sperren", R.drawable.ic_lock, selected = l.lockAlpha) {
                    layerSetting(l, if (l.lockAlpha) "Transparenz entsperren" else "Transparenz sperren", l.lockAlpha, !l.lockAlpha) { l.lockAlpha = it }
                }.takeIf { l.adjust == null },
                // Only one reference: marking this layer unmarks the old one in the same undo step.
                Tile("Als Referenz", R.drawable.ic_wand, selected = l.reference) {
                    val prev = pv.layers.firstOrNull { it.reference && it !== l }
                    layerSetting(l, if (l.reference) "Referenz aus" else "Als Referenz", l.reference, !l.reference) {
                        l.reference = it
                        if (prev != null) prev.reference = !it
                    }
                    if (l.reference) note("Füllen und Zauberstab folgen jetzt den Linien von „${l.name}“")
                }.takeIf { l.adjust == null },
                Tile("Schnittmaske", R.drawable.ic_clip, selected = l.clip) {
                    layerSetting(l, if (l.clip) "Schnittmaske aus" else "Schnittmaske an", l.clip, !l.clip) { l.clip = it }
                },
            ),
            l.adjust?.takeIf { it.kind.params.isNotEmpty() || it.kind == FilterKind.GRADIENT_MAP }?.let { a ->
                "Einstellung" to listOf(Tile("Einstellung bearbeiten", R.drawable.ic_sliders) {
                    if (a.kind == FilterKind.GRADIENT_MAP) {
                        gradientMapDialog(whole = true, start = Gradients.decodeParams(a.params)) {
                            pv.setAdjust(l, Gradients.encodeParams(it))
                        }
                    } else {
                        filterDialog(a.kind, whole = true, start = a.params) { pv.setAdjust(l, it) }
                    }
                })
            },
            "Maske" to maskTiles(l),
        ))
    }

    // Mask tiles for normal and adjustment layers ("Maske anwenden" is only for pixel layers).
    private fun maskTiles(l: PaintView.Layer): List<Tile> {
        val pv = paintView
        if (l.mask == null) return listOfNotNull(
            Tile("Maske hinzufügen", R.drawable.ic_mask) { pv.addMask(fromSelection = false) },
            Tile("Maske aus Auswahl", R.drawable.ic_lasso) { pv.addMask(fromSelection = true) }.takeIf { pv.selMask != null },
        )
        // Editing the mask: painting shows the layer there, the eraser hides it.
        return listOfNotNull(
            Tile("Maske bearbeiten", R.drawable.ic_brush, selected = pv.editMask) { pv.editMask = !pv.editMask },
            Tile("Maske anwenden", R.drawable.ic_check) { pv.applyMask() }.takeIf { l.adjust == null },
            Tile("Maske löschen", R.drawable.ic_trash, danger = true) { pv.deleteMask() },
        )
    }

    // Non-destructive layer effects dialog (drop shadow, outline, outer glow) with live preview on the canvas
    // and one undo step when confirmed.
    private fun effectsDialog(l: PaintView.Layer) {
        val pv = paintView
        val start = l.effects
        var cur = start ?: LayerEffects()
        var applied = false

        fun preview() {
            l.effects = cur.takeIf { it.active }
            pv.invalidate()
        }

        val dialog = Dialog(this, R.style.YF_Dialog)
        val pages = ArrayList<View>(3)
        var tab = when {
            cur.shadow.enabled -> 0
            cur.stroke.enabled -> 1
            cur.glow.enabled -> 2
            else -> 0
        }

        fun colorRow(label: String, initial: Int, onColor: (Int) -> Unit): LinearLayout {
            var c = initial
            val chip = View(this).apply {
                background = rounded(c, 8f, BORDER)
                contentDescription = label
            }
            return LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                addView(uiText(label, 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(chip, LinearLayout.LayoutParams((44 * dp).toInt(), (28 * dp).toInt()))
                setOnClickListener {
                    pickColor(chip, c) { picked ->
                        c = picked
                        chip.background = rounded(c, 8f, BORDER)
                        onColor(c)
                    }
                }
            }
        }

        fun sliderRow(label: String, min: Float, max: Float, startVal: Float, unit: String, set: (Float) -> Unit): LinearLayout {
            val value = uiText("", 13f, TEXT, medium = true).apply {
                gravity = Gravity.END
                fontFeatureSettings = "tnum"
            }
            fun show(v: Float) {
                value.text = if (unit == "%") "${(v * 100).roundToInt()}${Typography.nbsp}%" else "${v.roundToInt()}${Typography.nbsp}$unit"
            }
            show(startVal)
            val steps = 200
            val origin = if (min < 0f && max > 0f) (-min / (max - min)).coerceIn(0f, 1f) else 0f
            val bar = modernSlider(
                max = steps,
                progress = ((startVal - min) / (max - min) * steps).roundToInt().coerceIn(0, steps),
                origin = origin,
                label = label,
            ) { p ->
                val v = min + (max - min) * p / steps
                show(v)
                set(v)
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(uiText(label, 13f, MUTED), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(value, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
                })
                addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt()))
            }
        }

        fun effectPage(toggleLabel: String, enabled: Boolean, onToggle: (Boolean) -> Unit, controls: LinearLayout.() -> Unit): LinearLayout {
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                alpha = if (enabled) 1f else 0.45f
                controls()
            }
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(switchRow(toggleLabel, enabled) { on ->
                    body.alpha = if (on) 1f else 0.45f
                    onToggle(on)
                })
                addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
            }
        }

        pages += effectPage("Schlagschatten aktiv", cur.shadow.enabled, { on ->
            cur = cur.copy(shadow = cur.shadow.copy(enabled = on)); preview()
        }) {
            addView(colorRow("Farbe", cur.shadow.color) { c -> cur = cur.copy(shadow = cur.shadow.copy(color = c)); preview() })
            addView(sliderRow("Deckkraft", 0f, 1f, cur.shadow.opacity, "%") { v -> cur = cur.copy(shadow = cur.shadow.copy(opacity = v)); preview() })
            addView(sliderRow("Weichzeichnen", 0f, LayerEffects.MAX_SHADOW_BLUR, cur.shadow.blur, "px") { v -> cur = cur.copy(shadow = cur.shadow.copy(blur = v)); preview() })
            addView(sliderRow("Versatz X", -LayerEffects.MAX_SHADOW_OFFSET, LayerEffects.MAX_SHADOW_OFFSET, cur.shadow.offsetX, "px") { v -> cur = cur.copy(shadow = cur.shadow.copy(offsetX = v)); preview() })
            addView(sliderRow("Versatz Y", -LayerEffects.MAX_SHADOW_OFFSET, LayerEffects.MAX_SHADOW_OFFSET, cur.shadow.offsetY, "px") { v -> cur = cur.copy(shadow = cur.shadow.copy(offsetY = v)); preview() })
        }

        pages += effectPage("Kontur aktiv", cur.stroke.enabled, { on ->
            cur = cur.copy(stroke = cur.stroke.copy(enabled = on)); preview()
        }) {
            addView(colorRow("Farbe", cur.stroke.color) { c -> cur = cur.copy(stroke = cur.stroke.copy(color = c)); preview() })
            addView(sliderRow("Breite", 1f, LayerEffects.MAX_STROKE_WIDTH, cur.stroke.width, "px") { v -> cur = cur.copy(stroke = cur.stroke.copy(width = v)); preview() })
            addView(sliderRow("Deckkraft", 0f, 1f, cur.stroke.opacity, "%") { v -> cur = cur.copy(stroke = cur.stroke.copy(opacity = v)); preview() })
        }

        pages += effectPage("Schein nach außen aktiv", cur.glow.enabled, { on ->
            cur = cur.copy(glow = cur.glow.copy(enabled = on)); preview()
        }) {
            addView(colorRow("Farbe", cur.glow.color) { c -> cur = cur.copy(glow = cur.glow.copy(color = c)); preview() })
            addView(sliderRow("Deckkraft", 0f, 1f, cur.glow.opacity, "%") { v -> cur = cur.copy(glow = cur.glow.copy(opacity = v)); preview() })
            addView(sliderRow("Weichzeichnen", 1f, LayerEffects.MAX_GLOW_BLUR, cur.glow.blur, "px") { v -> cur = cur.copy(glow = cur.glow.copy(blur = v)); preview() })
        }

        val pageHost = FrameLayout(this).apply {
            pages.forEachIndexed { idx, p ->
                p.visibility = if (idx == tab) View.VISIBLE else View.INVISIBLE
                addView(p, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        val tabs = segmented(listOf("Schatten", "Kontur", "Schein"), tab) { picked ->
            tab = picked
            pages.forEachIndexed { idx, p -> p.visibility = if (idx == tab) View.VISIBLE else View.INVISIBLE }
        }

        val actions = LinearLayout(this).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            addView(pill("Abbrechen", 0, primary = false) { dialog.dismiss() })
            addView(pill("OK", R.drawable.ic_check, primary = true) {
                applied = true
                val next = cur.takeIf { it.active }
                layerSetting(l, "Effekte", start, next) { l.effects = it }
                dialog.dismiss()
            })
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18 * dp).toInt()
            setPadding(p, p, p, p)
            addView(uiText("Effekte · ${l.name}", 16f, TEXT, medium = true))
            addView(tabs, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = (12 * dp).toInt()
                bottomMargin = (12 * dp).toInt()
            })
            addView(ScrollView(this@MainActivity).apply { addView(pageHost) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
            addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (14 * dp).toInt() })
        }

        dialog.setOnDismissListener {
            if (!applied) {
                l.effects = start
                pv.invalidate()
            }
        }
        showCard(dialog, content, 400)
        dialog.window?.setDimAmount(0.18f)
    }

    // Options for a group, like layerMenu.
    private fun groupMenu(anchor: View, g: PaintView.Group) {
        val pv = paintView
        val r = pv.layers.indexOfFirst { it.group === g }..pv.layers.indexOfLast { it.group === g }
        gridMenu(anchor, listOf(
            "Gruppe" to listOfNotNull(
                Tile("Umbenennen", R.drawable.ic_pencil) {
                    rename("Gruppe umbenennen", g.name) { groupSetting(g, "Umbenennen in „$it“", g.name, it) { n -> g.name = n } }
                },
                Tile("Nach oben", R.drawable.ic_arrow_up) { pv.moveGroup(g, 1) }.takeIf { r.last < pv.layers.lastIndex },
                Tile("Nach unten", R.drawable.ic_arrow_down) { pv.moveGroup(g, -1) }.takeIf { r.first > 0 },
                Tile("Zu einer Ebene vereinen", R.drawable.ic_merge) { pv.mergeGroup(g) },
                Tile("Auflösen", R.drawable.ic_layers) { pv.ungroup(g) },
                Tile("Löschen", R.drawable.ic_trash, danger = true) { pv.deleteGroup(g) }
                    .takeIf { r.first > 0 || r.last < pv.layers.lastIndex },
            ),
            "Darstellung" to lookTiles(anchor, pv.layers[r.first], g),
        ))
    }

    // Opacity and blend mode tiles of layer l, or of group g when it is given (l is then its first layer).
    private fun lookTiles(anchor: View, l: PaintView.Layer, g: PaintView.Group? = null): List<Tile> {
        val pv = paintView
        val name = g?.name ?: l.name
        val opacity = g?.opacity ?: l.opacity
        val blend = g?.blend ?: l.blend
        val setOpacity: (Float) -> Unit = { if (g != null) g.opacity = it else l.opacity = it }
        // A group's "Hindurchwirken" and its blend mode are one choice.
        val pass = g?.passThrough == true
        val setMode: (Pair<Boolean, BlendMode>) -> Unit = { (p, b) ->
            if (g != null) {
                g.passThrough = p
                g.blend = b
            } else l.blend = b
        }
        fun <T> step(what: String, old: T, new: T, set: (T) -> Unit) =
            if (g != null) groupSetting(g, what, old, new, set) else layerSetting(l, what, old, new, set)
        return listOf(
            // No-break space: the "%" stays with its number when the label wraps.
            Tile("Deckkraft ${(opacity * 100).roundToInt()}${Typography.nbsp}%", R.drawable.ic_opacity) {
                // Slider with the value beside it, updated while dragging; fixed width so the slider doesn't jump.
                val value = uiText("", 16f, TEXT, medium = true).apply {
                    gravity = Gravity.END
                    fontFeatureSettings = "tnum"
                }
                fun show(p: Int) { value.text = "$p${Typography.nbsp}%" }
                // Shown live while dragging, one undo step when the dialog closes.
                val start = g?.opacity ?: l.opacity
                var now = start
                show((start * 100).roundToInt())
                val row = LinearLayout(this).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    addView(modernSlider(
                        max = 100,
                        progress = (start * 100).roundToInt(),
                        label = "Deckkraft $name",
                    ) { show(it); now = it / 100f; setOpacity(now); pv.invalidate() },
                        LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
                    addView(value, LinearLayout.LayoutParams((56 * dp).toInt(), WRAP_CONTENT))
                }
                cardDialog(
                    title = "Deckkraft · $name",
                    body = row,
                    widthDp = 380,
                    bottom = true,
                    dim = 0.12f,
                    scrollable = false,
                    onCancel = { setOpacity(start); pv.invalidate() },
                ) {
                    step("Deckkraft ${(now * 100).roundToInt()}${Typography.nbsp}%", start, now, setOpacity)
                    true
                }
            },
            Tile("Modus: ${if (pass) "Hindurch${Char(0xAD)}wirken" else blendName(blend)}", R.drawable.ic_blend) {
                val through = Tile("Hindurch${Char(0xAD)}wirken", R.drawable.ic_layers, selected = pass) {
                    step("Modus Hindurchwirken", pass to blend, true to BlendMode.SRC_OVER, setMode)
                }.takeIf { g != null }
                gridMenu(anchor, listOf("Modus" to listOfNotNull(through) + BLENDS.map { (label, mode) ->
                    // Soft hyphen: the automatic one splits "Ineinanderko-pieren".
                    Tile(label.replace("Ineinanderkopieren", "Ineinander${Char(0xAD)}kopieren"), picture = blendSample(mode), selected = !pass && blend == mode) {
                        step("Modus $label", pass to blend, false to mode, setMode)
                    }
                }))
            },
        )
    }

    private fun rename(title: String, name: String, set: (String) -> Unit) =
        promptCard(title, initial = name) { set(it); paintView.onEdit() }

    // Canvas size (presets or custom) and paper color. Replaces the current picture.
    private fun newPictureDialog() {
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
        class PresetPreview(val preset: CanvasPreset) : View(this@MainActivity) {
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
                val sw = View(this@MainActivity).apply {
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
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(menuIcon(R.drawable.ic_pipette, ICON))
            }, LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply { marginStart = (8 * dp).toInt() })
            setOnClickListener { pickColor(it, paper) { paper = it; syncPaper() } }
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(section("Vorlagen"), gap(16))
            addView(presetGrid, gap(8))

            addView(section("Eigene Größe"), gap(18))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(this@MainActivity).apply {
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
                addView(LinearLayout(this@MainActivity).apply {
                    addView(customColorBtn)
                }, gap(10))
            } else {
                addView(LinearLayout(this@MainActivity).apply {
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
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(FrameLayout(this@MainActivity).apply {
                    background = rounded(RAISED, 10f, BORDER)
                    addView(ImageView(this@MainActivity).apply {
                        setImageDrawable(menuIcon(R.drawable.ic_file_plus, ACCENT))
                    }, FrameLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt(), Gravity.CENTER))
                }, LinearLayout.LayoutParams((38 * dp).toInt(), (38 * dp).toInt()).apply { marginEnd = (12 * dp).toInt() })
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(uiText("Neues Bild", 18f, TEXT, medium = true))
                    addView(uiText("Das aktuelle Bild bleibt in der Galerie.", 12f, MUTED))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            })
            addView(ScrollView(this@MainActivity).apply {
                isVerticalScrollBarEnabled = false
                addView(box)
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(LinearLayout(this@MainActivity).apply {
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

    private val customBrushes = ArrayList<Brush>()

    private fun loadCustomBrushes() {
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

    private fun storeCustomBrushes() =
        prefs.edit().putString("brushes", JSONArray(customBrushes.map { it.toJson() }).toString()).apply()

    // Brushes as grids of sample strokes, one per group (Brushes.groups, then own brushes), in a popover below the
    // brush button: the groups on the left, the chosen group's brushes on the right. Tap = use it. All grids are
    // built at once (hidden ones INVISIBLE, so the card keeps the height of the tallest); a grid draws its previews
    // the first time it shows. Opens on the group of the current brush.
    private fun brushPicker(anchor: View) {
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
                    addView(ImageView(this@MainActivity).also { previews[gi] += it to b }, LinearLayout.LayoutParams(pw, ph))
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
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding((4 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt(), (8 * dp).toInt())
                addView(uiText("Pinsel", 15f, TEXT, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(uiText("${Brushes.presets.size} Vorlagen" + if (own > 0) " · $own eigene" else "", 12f, MUTED))
            })
            // Groups and grid scroll; header and buttons stay.
            addView(LinearLayout(this@MainActivity).apply {
                addView(ScrollView(this@MainActivity).apply {
                    isVerticalScrollBarEnabled = false
                    addView(labels)
                }, LinearLayout.LayoutParams(labelW, MATCH_PARENT).apply { marginEnd = (8 * dp).toInt() })
                addView(gridScroll, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, 0)
                addView(uiText("Stift kalibrieren", 13f, MUTED, medium = true).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
                    foreground = highlight(10f)
                    setOnClickListener { pop.dismiss(); calibration() }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, (40 * dp).toInt()))
                addView(Space(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f))
                addView(pill("Bearbeiten", R.drawable.ic_pencil, primary = true) { pop.dismiss(); brushEditor(paintView.brush) })
            })
        }
        pop = popover(anchor, content, 580)
    }

    // A card that opens at its button: below it, or beside it (beside = true, for the color rail). Tap outside or
    // Back closes it. Taller than the window allows, it is moved up (beside) or cut to fit, so long content scrolls
    // inside itself. It grows out of the button (Pop) and shrinks back when it closes.
    private fun popover(anchor: View, content: View, widthDp: Int, beside: Boolean = false): PopupWindow {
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

    // Editing a built-in brush saves a new own brush; editing an own brush overwrites it.
    // A card: name and live preview, the settings in tabs, each tab a few boxes of sliders, buttons at the bottom. In a
    // wide window name and preview (the brush in three sizes) stand left of the settings, else above them. All tab pages
    // are built at once and the hidden ones are only INVISIBLE, so the card keeps the height of the tallest page.
    // Stamp settings (head, flow, scatter) do nothing on a smooth line, so changing one there switches it to stamps
    // (withStamps) and the change shows at once; those rows look normal. Only rows that do nothing either way
    // (Param.applies false even with stamps) are dimmed, not disabled.
    private fun brushEditor(original: Brush) {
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
            addView(LinearLayout(this@MainActivity).apply {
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
            addView(FrameLayout(this@MainActivity).apply { pages.forEach { addView(it) } })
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
            addView(LinearLayout(this@MainActivity).apply {
                orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
                if (wide) {
                    addView(look, LinearLayout.LayoutParams((288 * dp).toInt(), MATCH_PARENT))
                    addView(settings, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = (20 * dp).toInt() })
                } else {
                    addView(look)
                    addView(settings, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { topMargin = (12 * dp).toInt() })
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                if (original.custom) addView(pill("Löschen", R.drawable.ic_trash, primary = false) { dialog.dismiss(); delete() }.apply {
                    setTextColor(DANGER)
                    compoundDrawableTintList = ColorStateList.valueOf(DANGER)
                    (layoutParams as LinearLayout.LayoutParams).marginStart = 0
                })
                addView(Space(this@MainActivity), LinearLayout.LayoutParams(0, 0, 1f))
                addView(pill("Abbrechen", 0, primary = false) { dialog.dismiss() })
                addView(pill("Speichern", 0, primary = true) { dialog.dismiss(); save() })
            }, gap(12))
        }
        showTab(0)
        update()
        showCard(dialog, card, if (wide) 860 else 560)
    }

    // What a place in the quick menu can do.
    private enum class Quick(val label: String, val icon: Int, val run: MainActivity.() -> Unit) {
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

    // The places from the top, clockwise.
    private fun quickSlots(): MutableList<Quick> {
        val saved = prefs.getString("quickMenu", null)?.split(',').orEmpty()
        return MutableList(QUICK_SLOTS) { i -> Quick.entries.find { it.name == saved.getOrNull(i) } ?: Quick.entries[i] }
    }

    // Around a point of the picture view: a tap on a place does it, one beside them closes the menu.
    private fun quickMenu(x: Float, y: Float) {
        lateinit var pop: PopupWindow
        val side = (QUICK_SIDE_DP * dp).toInt()
        val button = 52
        val ring = FrameLayout(this).apply {
            quickSlots().forEachIndexed { i, q ->
                val a = 2 * Math.PI * i / QUICK_SLOTS
                val r = (side - button * dp) / 2
                addView(iconButton(q.icon, q.label, button) {
                    pop.dismiss()
                    q.run(this@MainActivity)
                    paintView.onChange()
                }.apply {
                    background = rounded(SURFACE, button / 2f, BORDER)
                    elevation = 6 * dp
                }, FrameLayout.LayoutParams((button * dp).toInt(), (button * dp).toInt()).apply {
                    leftMargin = (r + r * sin(a)).roundToInt()
                    topMargin = (r - r * cos(a)).roundToInt()
                })
            }
            setOnClickListener { pop.dismiss() }
        }
        val at = IntArray(2).also { paintView.getLocationInWindow(it) }
        pop = PopupWindow(ring, side, side, true).apply {
            animationStyle = 0
            enterTransition = Pop()
            exitTransition = Pop()
            showAtLocation(
                paintView, Gravity.NO_GRAVITY,
                (at[0] + x.toInt() - side / 2).coerceIn(0, maxOf(0, paintView.rootView.width - side)),
                (at[1] + y.toInt() - side / 2).coerceIn(0, maxOf(0, paintView.rootView.height - side)),
            )
        }
    }

    // Which action sits on which place: a tap on one picks another.
    private fun quickMenuDialog() {
        val slots = quickSlots()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fill() {
            box.removeAllViews()
            slots.forEachIndexed { i, q ->
                box.addView(uiText("${i + 1}. ${q.label}", 15f, TEXT).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setCompoundDrawablesRelativeWithIntrinsicBounds(menuIcon(q.icon), null, null, null)
                    compoundDrawablePadding = (12 * dp).toInt()
                    foreground = highlight(8f)
                    setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
                    setOnClickListener { row ->
                        gridMenu(row, listOf("Platz ${i + 1}" to Quick.entries.map { o ->
                            Tile(o.label, o.icon, selected = o == q) {
                                slots[i] = o
                                prefs.edit().putString("quickMenu", slots.joinToString(",") { it.name }).apply()
                                fill()
                            }
                        }))
                    }
                }, LinearLayout.LayoutParams(MATCH_PARENT, (48 * dp).toInt()))
            }
        }
        fill()
        cardDialog(
            title = "Schnellmenü belegen",
            subtitle = "Platz 1 liegt oben, die anderen folgen im Uhrzeigersinn.",
            body = box, widthDp = 420, okLabel = "Fertig", cancelLabel = null,
        )
    }

    // Goes on with this tool; ends selecting.
    private fun useTool(t: Tool, eraser: Boolean = false, picking: Boolean = false) {
        paintView.cancelSelect()
        paintView.tool = t
        paintView.eraser = eraser
        paintView.picking = picking
    }

    // App settings: what fingers and the pen's side button do, pen calibration, light or dark. Every change applies
    // and is saved at once. over: a dialog under this one (the gallery), closed too when the design changes.
    private fun settings(over: Dialog? = null) {
        val dialog = Dialog(this, R.style.YF_Dialog)
        val pv = paintView
        fun gap(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }
        fun section(title: String) = uiText(title.uppercase(), 11f, MUTED, medium = true).apply { letterSpacing = 0.08f }
        val fingerHint = uiText("", 12f, MUTED)
        fun showFingerHint() {
            fingerHint.text = when (pv.fingerDrag) {
                FingerDrag.AUTO -> "Malt, bis der Stift einmal benutzt wurde. Danach malt nur noch der Stift."
                FingerDrag.DRAW -> "Finger malen wie der Stift. Dann kann auch der Handballen malen."
                FingerDrag.PAN -> "Ein Finger verschiebt das Bild, gemalt wird nur mit dem Stift."
                FingerDrag.NONE -> "Ein Finger macht nichts, gemalt wird nur mit dem Stift."
            }
        }
        showFingerHint()

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(section("Finger"), gap(20))
            addView(uiText("Mit einem Finger ziehen", 14f, TEXT), gap(10))
            addView(segmented(FingerDrag.entries.map { it.label }, pv.fingerDrag.ordinal) {
                pv.fingerDrag = FingerDrag.entries[it]
                prefs.edit().putString("fingerDrag", pv.fingerDrag.name).apply()
                showFingerHint()
            }, gap(8))
            addView(fingerHint, gap(6))
            addView(switchRow("Lange drücken nimmt die Farbe auf", pv.fingerPick, "Wenn ein Finger nicht malt") {
                pv.fingerPick = it
                prefs.edit().putBoolean("fingerPick", it).apply()
            }, gap(14))
            addView(switchRow("Mit zwei Fingern drehen", pv.fingerRotate, "Verschieben und Zoomen gehen immer") {
                pv.fingerRotate = it
                prefs.edit().putBoolean("fingerRotate", it).apply()
            }, gap(12))
            addView(switchRow("Mit zwei Fingern tippen: Rückgängig", pv.tapGestures, "Mit drei Fingern: Wiederholen") {
                pv.tapGestures = it
                prefs.edit().putBoolean("tapGestures", it).apply()
            }, gap(12))
            addView(switchRow("Doppelt tippen: Schnellmenü", pv.doubleTapMenu, "Wenn ein Finger nicht malt") {
                pv.doubleTapMenu = it
                prefs.edit().putBoolean("doubleTapMenu", it).apply()
            }, gap(12))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(uiText("Schnellmenü", 14f, TEXT))
                    addView(uiText("$QUICK_SLOTS Plätze rund um Stift oder Finger, frei belegbar", 12f, MUTED))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pill("Belegen", R.drawable.ic_grid, primary = false) { quickMenuDialog() })
            }, gap(14))

            addView(section("Stift"), gap(24))
            addView(uiText("Seitentaste beim Malen", 14f, TEXT), gap(10))
            addView(segmented(PenButton.entries.map { it.label }, pv.penButton.ordinal) {
                pv.penButton = PenButton.entries[it]
                prefs.edit().putString("penButton", pv.penButton.name).apply()
            }, gap(8))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(uiText("Kalibrierung", 14f, TEXT))
                    addView(uiText("Wie Druck, Neigung und Tempo wirken, für alle Pinsel", 12f, MUTED))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(pill("Kalibrieren", R.drawable.ic_sliders, primary = false) { dialog.dismiss(); calibration() })
            }, gap(14))

            // Light or dark for this app only (Android 12+); the system keeps the choice, our prefs only mark it.
            if (Build.VERSION.SDK_INT >= 31) {
                val modes = listOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES)
                val chosen = prefs.getInt("nightMode", UiModeManager.MODE_NIGHT_AUTO)
                addView(section("Design"), gap(24))
                addView(segmented(listOf("Wie Android", "Hell", "Dunkel"), modes.indexOf(chosen).coerceAtLeast(0)) {
                    if (modes[it] == chosen) return@segmented
                    prefs.edit().putInt("nightMode", modes[it]).apply()
                    // Open cards keep their colors, so close them; the toolbars are rebuilt (onConfigurationChanged).
                    dialog.dismiss()
                    over?.dismiss()
                    getSystemService(UiModeManager::class.java).setApplicationNightMode(modes[it])
                }, gap(10))
            }
            setPadding(0, 0, 0, (8 * dp).toInt())
        }

        showCard(dialog, LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * dp).toInt()
            setPadding(p, p, p, (16 * dp).toInt())
            addView(uiText("Einstellungen", 18f, TEXT, medium = true))
            addView(uiText("Änderungen gelten sofort und bleiben gespeichert.", 12f, MUTED), gap(2))
            // Shrinks and scrolls when the window is too low.
            addView(ScrollView(this@MainActivity).apply {
                isVerticalScrollBarEnabled = false
                addView(box)
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.END
                addView(pill("Fertig", 0, primary = true) { dialog.dismiss() })
            }, gap(12))
        }, 560)
    }

    // Waits for the picture picked for a brush tip or paper (REQ_SHAPE_IMAGE).
    private var pendingShapeImage: ((Bitmap) -> Unit)? = null

    // In the brush editor: the tip (or paper) the brush has from a picture, if any, and buttons to make one from a
    // picture file, the selection or the active layer. set gets the new shape, or null for the built-in one.
    private inner class ShapeSourceRow(val paper: Boolean, val current: () -> BrushShape?, val set: (BrushShape?) -> Unit) {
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

    // At most SHAPE_SOURCE_SIDE on the long side: shapes are tiny, the rest would only cost memory and time.
    private fun scaledForShape(b: Bitmap): Bitmap {
        val s = minOf(1f, SHAPE_SOURCE_SIDE.toFloat() / maxOf(b.width, b.height))
        if (s >= 1f) return b
        return Bitmap.createScaledBitmap(b, maxOf(1, (b.width * s).roundToInt()), maxOf(1, (b.height * s).roundToInt()), true)
    }

    // A shape for its button: ink in the text color on transparent.
    private fun shapeThumb(s: BrushShape): Bitmap {
        val px = IntArray(s.w * s.h) { ((s.alpha[it].toInt() and 255) shl 24) or (TEXT and 0xFFFFFF) }
        return Bitmap.createBitmap(px, s.w, s.h, Bitmap.Config.ARGB_8888)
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

    // Selection tools and what to do with a selection; while transforming: finish, flip, cancel.
    private fun selectionMenu(anchor: View) {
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

    private fun featherDialog() = selectionSlider("Weiche Kante", 10) { m, r -> Masks.feather(m, r.toFloat()) }

    // The distance map is made once per dialog (at its first value); the slider then only thresholds it.
    private fun growDialog(grow: Boolean) {
        var d: IntArray? = null
        selectionSlider(if (grow) "Erweitern" else "Verkleinern", 10) { m, r ->
            val dist = d ?: Masks.distance(m, toInside = grow).also { d = it }
            Masks.grow(m, dist, if (grow) r.toFloat() else -r.toFloat())
        }
    }

    // A slider (0..100 px) that changes the selection, shown on the picture while it moves (PaintView.selPreview) and
    // kept on OK as one undo step. The card sits at the bottom without dimming, so the picture stays visible. Each
    // value is computed at most once per frame, from the latest one.
    private fun selectionSlider(title: String, start: Int, make: (Bitmap, Int) -> Bitmap) {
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
    private fun imageMenu(anchor: View) {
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

    // A small landscape (sky, sun, hills) the filter tiles are shown on: colors, light and dark, soft and hard edges.
    private val sampleScene: Bitmap by lazy {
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
    private val filterSamples = HashMap<FilterKind, Bitmap>()
    private val blendSamples = HashMap<BlendMode, Bitmap>()

    // A blend mode tile: a magenta-to-cyan disc drawn in that mode over the sample landscape.
    private fun blendSample(mode: BlendMode) = blendSamples.getOrPut(mode) {
        sampleScene.copy(Bitmap.Config.ARGB_8888, true).also { b ->
            val w = b.width.toFloat()
            val h = b.height.toFloat()
            Canvas(b).drawCircle(w * 0.42f, h * 0.55f, h * 0.42f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(w * 0.15f, 0f, w * 0.7f, 0f, 0xFFE040FB.toInt(), 0xFF00BCD4.toInt(), Shader.TileMode.CLAMP)
                blendMode = mode
            })
        }
    }

    // A plain color as a tile picture (the paper color in the file menu).
    private fun swatch(color: Int) = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(color or 0xFF000000.toInt()) }

    private fun filterSample(k: FilterKind) = filterSamples.getOrPut(k) {
        Filters.apply(sampleScene, k, FILTER_DEMO[k] ?: k.defaults())
    }

    // A filter on the whole layer can take seconds: it runs in the background behind a modal "please wait" dialog,
    // which also keeps the pen and fingers off the picture until it is done.
    private fun runFilter(kind: FilterKind, params: FloatArray) {
        val wait = cardDialog(
            title = kind.label,
            body = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(android.widget.ProgressBar(this@MainActivity).apply {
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
    private fun filterDialog(kind: FilterKind, whole: Boolean, start: FloatArray, onOk: (FloatArray) -> Unit) {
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

    private fun storeGradients() {
        prefs.edit().apply {
            putString("customGradients", Gradients.encodeCustom(customGradients))
            val spec = paintView.gradientSpec
            if (spec != null) putString("gradientSpec", Gradients.encodeSpecJson(spec).toString())
            else remove("gradientSpec")
        }.apply()
    }

    // Small horizontal gradient strip preview (for menu tiles and preset buttons).
    private fun gradientPreview(spec: GradSpec?, activeColor: Int = paintView.color, wDp: Int = 56, hDp: Int = 26): Bitmap {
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

    private fun gradientToolDialog() {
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

    private fun gradientMapDialog(whole: Boolean, start: GradSpec, onOk: (GradSpec) -> Unit) {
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
    private fun gradientEditorDialog(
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
                    addView(ImageView(this@MainActivity).apply {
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
                addView(LinearLayout(this@MainActivity).apply {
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

    private fun resizeDialog() {
        val pv = paintView
        val wIn = cardField(pv.docW.toString(), "Breite", InputType.TYPE_CLASS_NUMBER)
        val hIn = cardField(pv.docH.toString(), "Höhe", InputType.TYPE_CLASS_NUMBER)
        var keepRatio = true
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(LinearLayout(this@MainActivity).apply {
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

    private fun sizeAllowed(w: Int, h: Int): Boolean {
        val ok = w in 16..MAX_SIDE && h in 16..MAX_SIDE && w.toLong() * h <= MAX_PIXELS
        if (!ok) note("Seiten 16 bis $MAX_SIDE px, höchstens ${MAX_PIXELS / 1_000_000} Megapixel", long = true)
        return ok
    }

    // Every layer is made anew (and the old ones stay for undo): without the memory for that nothing changes.
    private fun changeCanvas(change: () -> Unit): Boolean = try {
        change()
        true
    } catch (e: OutOfMemoryError) {
        note("Nicht genug Speicher", long = true)
        false
    }

    // More (or less) room around the picture, without scaling it.
    private fun extendDialog() {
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
                addView(LinearLayout(this@MainActivity).apply {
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

    // Settings for fill, clone stamp, shapes and liquify (smoothing is per brush, in the brush editor).
    private fun toolOptions() {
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
    private fun askSegments(type: SymType) {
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

    // Toolbar swatches = the first palette colors.
    private fun refreshSwatches() {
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

    private fun storePalette() {
        prefs.edit()
            .putString("palettes", Palettes.encode(palettes))
            .putInt("activePalette", activePalette)
            .putString("palette", JSONArray(palette).toString())
            .apply()
        refreshSwatches()
        paintView.onChange()
    }

    // Small horizontal strip showing a palette's colors for its tile in the palette menu.
    private fun palettePreview(colors: List<Int>): Bitmap {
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
    private fun extractPaletteFrom(src: Bitmap, baseName: String, after: () -> Unit) {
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
    private fun refreshRecent() {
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

    // Every brush, and the eraser, keeps its own size and opacity: when the current one changes, the values it had
    // last come back (a brush without any keeps the current ones).
    private fun followBrush() {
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

    // Perspective/isometric guides, drawing grid, snapping, Navigator preview, reference picture.
    private fun guideMenu(anchor: View) {
        val pv = paintView
        val g = pv.guide
        val gr = pv.grid
        val guideIcons = mapOf(
            GuideType.ONE to R.drawable.ic_persp1, GuideType.TWO to R.drawable.ic_persp2,
            GuideType.THREE to R.drawable.ic_persp3, GuideType.ISO to R.drawable.ic_iso,
        )
        gridMenu(anchor, listOfNotNull(
            // The guide shown is selected; tapping it again switches guides off.
            "Hilfslinien" to listOf(Tile("Lineal", R.drawable.ic_ruler, selected = pv.ruler != null) { pv.toggleRuler(); pv.onChange() }) +
                GuideType.entries.map { t ->
                    Tile(t.label, guideIcons.getValue(t), selected = g?.type == t) {
                        pv.guide = if (g?.type == t) null else Guide.default(t, pv.docW, pv.docH)
                        pv.onEdit()
                    }
                },
            ("Perspektive" to listOf(
                Tile("Punkte verschieben", R.drawable.ic_move) { pv.startGuideEdit() },
                Tile("Pinsel rastet ein", R.drawable.ic_magnet, selected = pv.snap) { pv.snap = !pv.snap },
                Tile("Aus", R.drawable.ic_x) { pv.guide = null; pv.onEdit() },
            )).takeIf { g != null },
            "Zeichenraster" to GridType.entries.map { gt ->
                Tile(gt.label.replace("Quadratraster", "Quadrat\u00ADraster"), R.drawable.ic_grid, selected = gr?.type == gt) {
                    pv.grid = if (gr?.type == gt) null else (gr?.copy(type = gt) ?: DrawingGrid(type = gt))
                    pv.onEdit()
                }
            } + listOfNotNull(
                Tile("Raster-Optionen…", R.drawable.ic_sliders) { gridOptionsDialog() }.takeIf { gr != null },
            ),
            "Ansicht & Referenz" to listOfNotNull(
                Tile("Tonwert-\u00ADCheck", R.drawable.ic_eye, selected = pv.grayscalePreview) {
                    pv.grayscalePreview = !pv.grayscalePreview
                    note(if (pv.grayscalePreview) "Tonwert-Check an (Graustufen)" else "Tonwert-Check aus")
                },
                Tile("Navigator-Vorschau", R.drawable.ic_navigator, selected = navigatorOpen) {
                    setNavigatorOpen(!navigatorOpen)
                },
                Tile("Referenzbild öffnen", R.drawable.ic_image) {
                    startActivityForResult(
                        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
                        REQ_REFERENCE,
                    )
                },
                // The reference picture itself, as the picture of the tile that closes it.
                refBitmap?.let { b ->
                    Tile("Referenz schließen", picture = b) {
                        paintView.reference = null
                        syncReferenceView(null)
                        paintView.onEdit()
                    }
                },
            ),
        ))
    }

    // Settings dialog for the active drawing grid with live canvas preview.
    private fun gridOptionsDialog() {
        val pv = paintView
        val start = pv.grid ?: DrawingGrid()
        var cur = start
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        if (cur.type == GridType.SQUARE) {
            val spVal = uiText("${cur.spacing.roundToInt()}${Typography.nbsp}px", 13f, TEXT, medium = true).apply {
                gravity = Gravity.END
                fontFeatureSettings = "tnum"
            }
            box.addView(LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(uiText("Abstand", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(spVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
            })
            box.addView(modernSlider(
                min = DrawingGrid.MIN_SPACING.toInt(),
                max = DrawingGrid.MAX_SPACING.toInt(),
                progress = cur.spacing.roundToInt(),
                label = "Raster-Abstand",
            ) { v ->
                spVal.text = "$v${Typography.nbsp}px"
                cur = cur.copy(spacing = v.toFloat())
                pv.grid = cur
            })
        }

        val opVal = uiText("${(cur.opacity * 100).roundToInt()}${Typography.nbsp}%", 13f, TEXT, medium = true).apply {
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
        }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, 0)
            addView(uiText("Deckkraft", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(opVal, LinearLayout.LayoutParams((56 * dp).toInt(), WRAP_CONTENT))
        })
        box.addView(modernSlider(min = 5, max = 100, progress = (cur.opacity * 100).roundToInt(), label = "Raster-Deckkraft") { v ->
            opVal.text = "$v${Typography.nbsp}%"
            cur = cur.copy(opacity = v / 100f)
            pv.grid = cur
        })

        val colorChip = View(this).apply {
            background = rounded(cur.color, 8f, BORDER)
            contentDescription = "Rasterfarbe"
        }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
            addView(uiText("Farbe", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(colorChip, LinearLayout.LayoutParams((44 * dp).toInt(), (28 * dp).toInt()))
            setOnClickListener {
                pickColor(colorChip, cur.color) { picked ->
                    cur = cur.copy(color = picked)
                    colorChip.background = rounded(picked, 8f, BORDER)
                    pv.grid = cur
                }
            }
        })

        if (cur.type == GridType.SQUARE) {
            box.addView(switchRow("Einrasten (waagerecht / senkrecht)", cur.snap, "Pinsel und Linien folgen dem Quadratraster") { on ->
                cur = cur.copy(snap = on)
                pv.grid = cur
            }.apply { setPadding(0, (4 * dp).toInt(), 0, 0) })
        }

        cardDialog(
            title = "Raster · ${cur.type.label}",
            body = box,
            widthDp = 380,
            dim = 0.14f,
            scrollable = false,
            onCancel = { pv.grid = start },
        ) {
            pv.grid = cur
            pv.onEdit()
            true
        }
    }

    private fun setNavigatorOpen(open: Boolean) {
        navigatorOpen = open
        prefs.edit().putBoolean("navigatorOpen", open).apply()
        navigatorCard?.visibility = if (open) View.VISIBLE else View.GONE
        if (open) {
            updateNavigatorThumb()
            updateNavigatorViewport()
        }
        paintView.onChange()
    }

    private fun scheduleNavigatorThumb() {
        if (!navigatorOpen || paintView.docW <= 0) return
        paintView.removeCallbacks(refreshNavThumb)
        paintView.postDelayed(refreshNavThumb, 180L)
    }

    private fun updateNavigatorThumb() {
        if (!navigatorOpen || paintView.docW <= 0 || paintView.docH <= 0) return
        val nc = navigatorCanvas ?: return
        val next = runCatching { paintView.preview(320) }.getOrNull() ?: return
        navigatorThumb?.recycle()
        navigatorThumb = next
        nc.thumb = next
        nc.docW = paintView.docW
        nc.docH = paintView.docH
        sizeNavigatorPreview()
        nc.invalidate()
    }

    private fun sizeNavigatorPreview() {
        val nc = navigatorCanvas ?: return
        val w = prefs.getInt("navW", (200 * dp).toInt()).coerceIn((130 * dp).toInt(), (360 * dp).toInt())
        val h = if (paintView.docW > 0) (w * paintView.docH / paintView.docW).coerceIn((64 * dp).toInt(), (280 * dp).toInt()) else (130 * dp).toInt()
        if (nc.layoutParams?.width != w || nc.layoutParams?.height != h) {
            nc.layoutParams = LinearLayout.LayoutParams(w, h)
        }
    }

    private fun updateNavigatorViewport() {
        if (!navigatorOpen) return
        navigatorZoomLabel?.text = "${(paintView.currentZoom * 100).roundToInt()}${Typography.nbsp}%"
        navigatorCanvas?.invalidate()
    }

    // Floating Navigator preview card: header to drag/zoom-fit/close, preview below to inspect & pan/pinch-resize.
    private fun buildNavigatorCard(): LinearLayout {
        val dm = resources.displayMetrics
        val defaultX = maxOf(16 * dp, dm.widthPixels - 236 * dp)
        val defaultY = 76 * dp
        val nc = NavigatorCanvas(this, dp, ACCENT).apply {
            thumb = navigatorThumb
            docW = paintView.docW.coerceAtLeast(1)
            docH = paintView.docH.coerceAtLeast(1)
            viewportProvider = { paintView.viewportInDoc(it) }
            onPanToDoc = { dx, dy -> paintView.centerOnDoc(dx, dy) }
            background = rounded(paintView.paper, 6f, BORDER)
            clipToOutline = true
        }
        val zoomView = uiText("100${Typography.nbsp}%", 11f, ACCENT, medium = true).apply {
            fontFeatureSettings = "tnum"
            setPadding((6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
            background = rounded(RAISED, 6f)
            contentDescription = "Ansicht einpassen"
            setOnClickListener { paintView.fit(animate = true) }
        }
        val closeBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_x)
            imageTintList = ColorStateList.valueOf(MUTED)
            scaleType = ImageView.ScaleType.CENTER
            scaleX = 0.72f
            scaleY = 0.72f
            contentDescription = "Navigator schließen"
            setOnClickListener { setNavigatorOpen(false) }
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((6 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
            addView(uiText("Navigator", 11f, MUTED, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(zoomView)
            addView(closeBtn, LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()).apply { marginStart = (2 * dp).toInt() })
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(SURFACE, 12f, BORDER)
            elevation = 8 * dp
            val p = (6 * dp).toInt()
            setPadding(p, p, p, p)
            visibility = if (navigatorOpen) View.VISIBLE else View.GONE
            translationX = prefs.getFloat("navX", defaultX).coerceIn(0f, maxOf(0f, dm.widthPixels - 120 * dp))
            translationY = prefs.getFloat("navY", defaultY).coerceIn(0f, maxOf(0f, dm.heightPixels - 120 * dp))
            addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(nc, LinearLayout.LayoutParams(prefs.getInt("navW", (200 * dp).toInt()), (130 * dp).toInt()))
        }
        // Drag the header bar to reposition the Navigator card anywhere on screen.
        var downX = 0f
        var downY = 0f
        var startTx = 0f
        var startTy = 0f
        header.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startTx = card.translationX; startTy = card.translationY
                }
                MotionEvent.ACTION_MOVE -> {
                    card.translationX = (startTx + e.rawX - downX).coerceIn(0f, maxOf(0f, dm.widthPixels - card.width.toFloat()))
                    card.translationY = (startTy + e.rawY - downY).coerceIn(0f, maxOf(0f, dm.heightPixels - card.height.toFloat()))
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putFloat("navX", card.translationX).putFloat("navY", card.translationY).apply()
                }
            }
            true
        }
        nc.onPinchWidth = { factor ->
            val curW = nc.layoutParams?.width ?: (200 * dp).toInt()
            val nextW = (curW * factor).toInt().coerceIn((130 * dp).toInt(), (360 * dp).toInt())
            prefs.edit().putInt("navW", nextW).apply()
            sizeNavigatorPreview()
        }
        nc.onPinchEnd = {
            card.translationX = card.translationX.coerceIn(0f, maxOf(0f, dm.widthPixels - card.width.toFloat()))
            card.translationY = card.translationY.coerceIn(0f, maxOf(0f, dm.heightPixels - card.height.toFloat()))
            prefs.edit().putFloat("navX", card.translationX).putFloat("navY", card.translationY).apply()
        }
        navigatorCard = card
        navigatorCanvas = nc
        navigatorZoomLabel = zoomView
        sizeNavigatorPreview()
        if (navigatorOpen) paintView.post { updateNavigatorThumb(); updateNavigatorViewport() }
        return card
    }

    private fun referenceView() = ImageView(this).apply {
        scaleType = ImageView.ScaleType.FIT_XY
        elevation = 6 * dp
        visibility = View.GONE
        // Where it was left (prefs refX, refY), at first below the toolbars, right of the color rail.
        translationX = prefs.getFloat("refX", 88 * dp)
        translationY = prefs.getFloat("refY", 76 * dp)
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
                MotionEvent.ACTION_UP -> if (moved) {
                    prefs.edit().putFloat("refX", v.translationX).putFloat("refY", v.translationY)
                        .putInt("refW", v.layoutParams.width).apply()
                    paintView.reference?.let { cur ->
                        paintView.reference = cur.copy(x = v.translationX, y = v.translationY, w = v.layoutParams.width)
                        paintView.onEdit()
                    }
                } else refBitmap?.let { b ->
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

    private fun syncReferenceView(ref: PaintView.ReferenceImage?) {
        val b = ref?.bitmap
        refBitmap = b
        refView.setImageBitmap(b)
        refView.visibility = if (b == null) View.GONE else View.VISIBLE
        if (ref != null && b != null) {
            val dm = resources.displayMetrics
            val w = ref.w.coerceIn((80 * dp).toInt(), maxOf((80 * dp).toInt(), dm.widthPixels))
            refView.layoutParams = refView.layoutParams.apply {
                width = w
                height = maxOf(1, w * b.height / b.width)
            }
            refView.translationX = ref.x.coerceIn(0f, maxOf(0f, dm.widthPixels - 80 * dp))
            refView.translationY = ref.y.coerceIn(0f, maxOf(0f, dm.heightPixels - 80 * dp))
        }
        paintView.onChange()
    }

    // Text at document point (x, y): it becomes a new layer in free transform. On a text layer that is still text,
    // its text is edited instead, in its place.
    private fun textDialog(x: Float, y: Float, draftText: String? = null) {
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
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (12 * dp).toInt(), 0, 0)
                addView(uiText("Größe", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(sizeVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
            })
            addView(modernSlider(min = 8, max = 400, progress = textSize.roundToInt(), label = "Textgröße") {
                textSize = it.toFloat(); showSize()
            })
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (8 * dp).toInt(), 0, (6 * dp).toInt())
                addView(uiText("Schriftart", 13f, MUTED, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(importFontBtn)
            })
            addView(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(segmented(fonts.map { it.first }, chosenFont) { chosenFont = it })
            })
            addView(uiText("Ausrichtung", 13f, MUTED, medium = true).apply { setPadding(0, (10 * dp).toInt(), 0, (6 * dp).toInt()) })
            addView(segmented(TextAlign.entries.map { it.label }, chosenAlign.ordinal) { chosenAlign = TextAlign.entries[it] })
            addView(switchRow("Fett", chosenBold) { chosenBold = it }.apply { setPadding(0, (8 * dp).toInt(), 0, (2 * dp).toInt()) })
            addView(switchRow("Kursiv", chosenItalic) { chosenItalic = it }.apply { setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt()) })
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (6 * dp).toInt(), 0, 0)
                addView(uiText("Zeilenabstand", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(lineVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
            })
            addView(modernSlider(min = 70, max = 220, progress = (chosenLine * 100).roundToInt(), label = "Zeilenabstand") {
                chosenLine = it / 100f; showLine()
            })
            addView(LinearLayout(this@MainActivity).apply {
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
            note("Keine Kamera-App gefunden", long = true)
        }
    }

    // Image file as a new layer, scaled down to fit the picture, centered, in free transform.
    private fun importImage(uri: Uri, name: String) = importImages(listOf(uri), name)

    // Each picture as a layer of its own, the first one at the bottom. The last one is in free transform.
    private fun importImages(uris: List<Uri>, name: String) {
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
    private fun saveAutosave(leaving: Boolean = false, versionName: String? = null) {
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

    // Save queue: copies the saved picture into its versions, then drops the oldest automatic ones.
    // preserve: optional version file being restored right now that must not be pruned.
    private fun addVersion(id: String, time: Long, name: String?, preserve: File? = null) {
        val dir = versionsDir(id).apply { mkdirs() }
        val tmp = File(dir, "$time.tmp")
        pictureFile(id).copyTo(tmp, overwrite = true)
        thumbFile(id).takeIf { it.exists() }?.copyTo(File(dir, "$time.png"), overwrite = true)
        if (name != null) File(dir, "$time.name").writeText(name.take(100))
        tmp.renameTo(File(dir, "$time.yfpaint"))
        versionList(id)
            .filter { !File(dir, "${it.nameWithoutExtension}.name").exists() }
            .drop(MAX_AUTO_VERSIONS)
            .filter { preserve == null || it.name != preserve.name }
            .forEach { deleteVersion(it) }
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
    private fun keepCurrentAsVersion(id: String, preserve: File? = null) {
        val file = pictureFile(id)
        if (!file.exists()) return
        val newest = versionList(id).firstOrNull()
        if (newest != null && newest.lastModified() >= file.lastModified()) return
        addVersion(id, System.currentTimeMillis(), null, preserve)
    }

    // Versions of a gallery picture: tap one to restore it (the current state becomes a version first, so this
    // can be undone) or to open it as a new picture.
    private fun versionsDialog(id: String) {
        val versions = versionList(id)
        val format = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: Dialog
        fun reopen() = autosaveQueue.execute { runOnUiThread { if (!isFinishing && !isDestroyed) versionsDialog(id) } }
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
                    gridMenu(row, listOf("Version" to listOf(
                        Tile("Wieder\u00ADherstellen", R.drawable.ic_history) {
                            dialog.dismiss()
                            restoreVersion(id, v)
                        },
                        Tile("Als neues Bild öffnen", R.drawable.ic_file_plus) {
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
                        Tile(if (name == null) "Behalten und benennen" else "Umbenennen", R.drawable.ic_pencil) {
                            promptCard("Version benennen", initial = name.orEmpty(), allowEmpty = true) { entered ->
                                dialog.dismiss()
                                val text = entered.ifEmpty { "Sicherungspunkt" }
                                autosaveQueue.execute { runCatching { nameFile.writeText(text.take(100)) } }
                                reopen()
                            }
                        },
                        Tile("Löschen", R.drawable.ic_trash, danger = true) {
                            confirmCard("Version löschen", "Diese Version endgültig löschen?", "Löschen") {
                                dialog.dismiss()
                                autosaveQueue.execute { deleteVersion(v) }
                                reopen()
                            }
                        },
                    )))
                }
            })
        }
        if (versions.isEmpty()) list.addView(uiText(
            "Noch keine Versionen. Sie entstehen, wenn du das Bild verlässt, und alle 10 Minuten beim Malen.",
            14f, MUTED,
        ))
        list.addView(uiText(
            "Automatische Versionen: die letzten $MAX_AUTO_VERSIONS. Benannte bleiben, bis du sie löschst.",
            12f, MUTED,
        ).apply { setPadding(0, (12 * dp).toInt(), 0, 0) })
        dialog = cardDialog(
            title = "Versionen · " + (nameOf(id) ?: "Ohne Namen"),
            body = list,
            widthDp = 440,
            okLabel = if (id == currentId) "Sicherungspunkt…" else null,
            okIcon = R.drawable.ic_plus,
            cancelLabel = "Schließen",
            onOk = if (id == currentId) ({
                promptCard("Sicherungspunkt", hint = "Name (optional)", okLabel = "Sichern", allowEmpty = true) { entered ->
                    saveAutosave(versionName = entered.ifEmpty { "Sicherungspunkt" })
                    reopen()
                }
                true
            }) else null,
        )
    }

    // Slider through the undo history; the canvas follows live. Abbrechen goes back to where it started.
    // The panel sits at the bottom without dimming, so the picture stays visible.
    private fun historySlider() {
        val start = paintView.historyPos
        val total = paintView.historySize
        if (total == 0) {
            note("Noch keine Schritte")
            return
        }
        val label = uiText("", 14f, TEXT, medium = true)
        fun show(n: Int) {
            label.text = if (n == 0) "Anfang (0 von $total)" else "Schritt $n von $total · ${paintView.stepLabel(n - 1)}"
        }
        show(start)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = (4 * dp).toInt() })
            addView(modernSlider(max = total, progress = start, label = "Verlauf") {
                paintView.goTo(it); show(it)
            })
        }
        cardDialog(
            title = "Verlauf",
            body = box,
            widthDp = 440,
            okLabel = "Fertig",
            bottom = true,
            dim = 0f,
            scrollable = false,
            onCancel = { paintView.goTo(start) },
        )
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
                keepCurrentAsVersion(id, preserve = v)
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
                        blank = false
                        saveAutosave()
                        changedSinceVersion = false
                    }
                    note("Version vom $label wiederhergestellt", long = true)
                }.onFailure {
                    note("Wiederherstellen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", long = true)
                }
            }
        }
    }

    // Main menu: all pictures, newest change first, full screen. Tap = open (the open one: back to it),
    // ⋯ or long press = rename, versions, duplicate, delete (moves to trash for TRASH_RETENTION_DAYS). Back closes it
    // (or leaves the trash view back to the gallery).
    private fun gallery() {
        var showingTrash = false
        var trashCount = 0
        // The stack being looked into (null = the gallery itself), the search text and the order.
        var openStack: String? = null
        var query = ""
        var sort = GallerySort.of(prefs.getString(GALLERY_SORT_KEY, null))
        lateinit var setTrashMode: (Boolean) -> Unit
        lateinit var showStack: (String?) -> Unit
        // Back leaves the trash or a stack before it closes the gallery.
        fun inSubView() = showingTrash || openStack != null
        fun leaveSubView() = if (showingTrash) setTrashMode(false) else showStack(null)
        val dialog = object : Dialog(this, R.style.YF_Gallery) {
            @Suppress("DEPRECATION")
            override fun onBackPressed() {
                if (inSubView()) leaveSubView() else super.onBackPressed()
            }
        }
        val backCallback = if (Build.VERSION.SDK_INT >= 33) android.window.OnBackInvokedCallback { leaveSubView() } else null
        var backRegistered = false
        fun syncBackCallback() {
            if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
                if (inSubView() && !backRegistered) {
                    dialog.onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback
                    )
                    backRegistered = true
                } else if (!inSubView() && backRegistered) {
                    dialog.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
                    backRegistered = false
                }
            }
        }
        dialog.setOnDismissListener {
            if (Build.VERSION.SDK_INT >= 33 && backCallback != null && backRegistered) {
                runCatching { dialog.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback) }
                backRegistered = false
            }
        }
        val metrics = resources.displayMetrics
        val wideHeader = metrics.widthPixels / dp >= 900
        val cols = if (wideHeader) 3 else 2
        val side = ((if (compact) 16 else 40) * dp).toInt()
        val gap = ((if (compact) 16 else 24) * dp).toInt()
        val cellW = (metrics.widthPixels - 2 * side - (cols - 1) * gap) / cols
        // All cards are children of one grid (half the gap as margin on each side), so its layout transition lets
        // them come, go and move up into a gap.
        val grid = GridLayout(this).apply { columnCount = cols }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(grid)
        }
        val title = uiText("Galerie", 28f, TEXT, medium = true).apply {
            letterSpacing = -0.02f
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        }
        val count = uiText("", 13f, MUTED).apply {
            if (!wideHeader) setPadding(0, (2 * dp).toInt(), 0, 0) else setPadding((14 * dp).toInt(), 0, 0, 0)
        }
        val cards = HashMap<String, View>()
        // Stack cards show their pictures' count and first thumbnail: a card whose stack changed is made again.
        val stackSigs = HashMap<String, String>()
        lateinit var fill: (String?) -> Unit
        val trashBtn = pill("Papierkorb", R.drawable.ic_trash, primary = false) { setTrashMode(true) }
        val galleryBtn = pill("Galerie", R.drawable.ic_image, primary = false) { leaveSubView() }.apply { visibility = View.GONE }
        val stackMoreBtn = iconButton(R.drawable.ic_more, "Stapel umbenennen oder auflösen") { anchor ->
            openStack?.let { stackMenu(anchor, it) { renamedTo -> showStack(renamedTo) } }
        }.apply {
            background = rounded(Color.TRANSPARENT, 10f, BORDER)
            layoutParams = LinearLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply { marginStart = (8 * dp).toInt() }
            visibility = View.GONE
        }
        // Empties the grid at once (no transition), for a different view or order.
        fun resetGrid() {
            val transition = grid.layoutTransition
            grid.layoutTransition = null
            cards.clear()
            stackSigs.clear()
            grid.removeAllViews()
            scroll.scrollTo(0, 0)
            fill(null)
            grid.post { grid.layoutTransition = transition ?: Motion.smoothLayout() }
        }
        lateinit var sortBtn: TextView
        sortBtn = pill(sort.label, R.drawable.ic_chevron_down, primary = false) { anchor ->
            gridMenu(anchor, listOf("Sortieren nach" to GallerySort.entries.map { option ->
                Tile(option.label, SORT_ICONS.getValue(option), selected = option == sort) {
                    if (option != sort) {
                        sort = option
                        prefs.edit().putString(GALLERY_SORT_KEY, option.key).apply()
                        sortBtn.text = option.label
                        resetGrid()
                    }
                }
            }), columns = 4)
        }.apply {
            contentDescription = "Sortieren: ${sort.label}"
            layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (44 * dp).toInt()).apply { marginStart = (10 * dp).toInt() }
        }
        val clearSearch = iconButton(R.drawable.ic_x, "Suche leeren", 36).apply {
            imageTintList = ColorStateList.valueOf(MUTED)
            visibility = View.GONE
        }
        val search = EditText(this).apply {
            hint = "Bilder und Stapel suchen"
            setHintTextColor(MUTED)
            setTextColor(TEXT)
            textSize = 15f
            setSingleLine()
            background = null
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setPadding((8 * dp).toInt(), 0, 0, 0)
            setOnEditorActionListener { v, _, _ ->
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                    .hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            }
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(t: android.text.Editable?) {
                    val q = t?.toString().orEmpty()
                    if (q == query) return
                    query = q
                    clearSearch.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
                    fill(null)
                }
            })
        }
        clearSearch.setOnClickListener { search.setText("") }
        // Search field (a rounded box with the magnifier) and the order, above the grid.
        val controls = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, ((if (compact) 14 else 20) * dp).toInt())
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(RAISED, 10f, BORDER)
                setPadding((12 * dp).toInt(), 0, (4 * dp).toInt(), 0)
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.ic_search)
                    imageTintList = ColorStateList.valueOf(MUTED)
                }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
                addView(search, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                addView(clearSearch)
            }, LinearLayout.LayoutParams(0, (44 * dp).toInt(), 1f))
            addView(sortBtn)
        }
        val emptyBtn = pill(if (!wideHeader) "Papierkorb leeren" else "Leeren", R.drawable.ic_trash, primary = false) {
            confirmCard(
                "Papierkorb leeren",
                "Alle ${pictures(trashCount)} im Papierkorb endgültig löschen? Das lässt sich nicht rückgängig machen.",
                "Leeren",
            ) {
                autosaveQueue.execute {
                    emptyTrash(trashDir)
                    runOnUiThread {
                        if (dialog.isShowing) fill(null)
                        note("Papierkorb geleert")
                    }
                }
            }
        }.apply {
            setTextColor(DANGER)
            compoundDrawableTintList = ColorStateList.valueOf(DANGER)
            background = rounded(Color.TRANSPARENT, 10f, DANGER)
            visibility = View.GONE
            if (!wideHeader) layoutParams = LinearLayout.LayoutParams(WRAP_CONTENT, (40 * dp).toInt()).apply { topMargin = (10 * dp).toInt() }
        }
        setTrashMode = { trash ->
            if (showingTrash != trash) {
                showingTrash = trash
                syncBackCallback()
                resetGrid()
            }
        }
        showStack = { stack ->
            if (openStack != stack) {
                openStack = stack
                syncBackCallback()
                resetGrid()
            }
        }
        // The pictures, the open one first, then the newest (or trashed pictures, newest deleted first).
        // Cards of pictures that stay are kept; renamed: that card is made again in place, without animation.
        fill = fill@{ renamed ->
            val trashed = listTrash(trashDir)
            trashCount = trashed.size
            trashBtn.text = if (trashCount > 0) "Papierkorb ($trashCount)" else "Papierkorb"
            trashBtn.visibility = if (inSubView()) View.GONE else View.VISIBLE
            galleryBtn.visibility = if (inSubView()) View.VISIBLE else View.GONE
            emptyBtn.visibility = if (showingTrash && trashCount > 0) View.VISIBLE else View.GONE
            stackMoreBtn.visibility = if (!showingTrash && openStack != null) View.VISIBLE else View.GONE
            controls.visibility = if (showingTrash) View.GONE else View.VISIBLE
            title.text = if (showingTrash) "Papierkorb" else openStack ?: "Galerie"
            fun params() = GridLayout.LayoutParams().apply {
                width = cellW
                setMargins(gap / 2, 0, gap / 2, (28 * dp).toInt())
            }
            if (!showingTrash) {
                val saved = listGallery(picturesDir, ::nameOf)
                // A new picture may not be saved yet.
                val all = if (blank || saved.any { it.id == currentId }) saved
                else saved + GalleryPicture(currentId, nameOf(currentId), stackOf(picturesDir, currentId), System.currentTimeMillis(), 0L)
                // A stack whose last picture left it is gone: back to the gallery.
                if (openStack != null && all.none { it.stack == openStack }) {
                    openStack = null
                    syncBackCallback()
                    return@fill resetGrid()
                }
                val entries = galleryEntries(all, sort, query, openStack, pinned = currentId.takeIf { !blank })
                fun keyOf(e: GalleryEntry) = when (e) {
                    is GalleryEntry.Picture -> e.picture.id
                    is GalleryEntry.Stack -> "stack:" + e.name
                }
                fun sigOf(e: GalleryEntry.Stack) = "${e.pictures.size}:${e.pictures.first().id}:${e.pictures.any { it.id == currentId }}"
                fun newCard(e: GalleryEntry): View = when (e) {
                    is GalleryEntry.Picture -> pictureCard(e.picture.id, cellW * 10 / 16, dialog, fill, detailOf(e.picture, sort, showStack = query.isNotBlank() && openStack == null))
                    is GalleryEntry.Stack -> stackCard(e, cellW * 10 / 16, open = { showStack(e.name) }) { anchor ->
                        stackMenu(anchor, e.name) { fill(null) }
                    }.also { stackSigs[keyOf(e)] = sigOf(e) }
                }.also { cards[keyOf(e)] = it }
                // Cards that must show something new are made again in place, without animation.
                val stale = listOfNotNull(renamed) + entries.filterIsInstance<GalleryEntry.Stack>()
                    .filter { keyOf(it) in cards && stackSigs[keyOf(it)] != sigOf(it) }.map { keyOf(it) }
                for (key in stale) {
                    val old = cards.remove(key) ?: continue
                    val entry = entries.firstOrNull { keyOf(it) == key } ?: continue
                    val transition = grid.layoutTransition
                    grid.layoutTransition = null
                    val i = grid.indexOfChild(old)
                    grid.removeViewAt(i)
                    grid.addView(newCard(entry), i, params())
                    grid.layoutTransition = transition
                }
                val keys = entries.map { keyOf(it) }.toSet()
                cards.keys.filter { it !in keys }.forEach { grid.removeView(cards.remove(it)); stackSigs.remove(it) }
                val order = entries.mapIndexed { k, e -> cards[keyOf(e)] ?: newCard(e).also { grid.addView(it, minOf(k, grid.childCount), params()) } }
                if ((0 until grid.childCount).map { grid.getChildAt(it) } != order) order.forEach { grid.bringChildToFront(it) }
                val shown = entries.sumOf { if (it is GalleryEntry.Stack) it.pictures.size else 1 }
                count.text = when {
                    all.isEmpty() -> "Keine Bilder"
                    query.isNotBlank() -> if (shown == 0) "Nichts gefunden" else "${pictures(shown)} gefunden"
                    openStack != null -> "Stapel · ${pictures(shown)}"
                    else -> "${pictures(all.size)} · alles automatisch gespeichert"
                }
            } else {
                val ids = trashed.map { it.id }
                val byId = trashed.associateBy { it.id }
                fun newCard(id: String) = trashedCard(byId.getValue(id), cellW * 10 / 16, fill).also { cards[id] = it }
                cards.keys.filter { it !in ids }.forEach { grid.removeView(cards.remove(it)) }
                val order = ids.mapIndexed { k, id -> cards[id] ?: newCard(id).also { grid.addView(it, minOf(k, grid.childCount), params()) } }
                if ((0 until grid.childCount).map { grid.getChildAt(it) } != order) order.forEach { grid.bringChildToFront(it) }
                count.text = if (trashed.isEmpty()) {
                    "Papierkorb ist leer · gelöschte Bilder bleiben $TRASH_RETENTION_DAYS Tage"
                } else {
                    "${pictures(trashed.size)} · nach $TRASH_RETENTION_DAYS Tagen automatisch gelöscht"
                }
            }
        }
        fill(null)
        autosaveQueue.execute {
            if (runCatching { purgeExpiredTrash(trashDir) }.getOrDefault(0) > 0) {
                runOnUiThread { if (dialog.isShowing) fill(null) }
            }
        }
        val wordmark = SpannableString("YFPaint").apply { setSpan(StyleSpan(Typeface.BOLD), 0, 2, 0) }
        // fitsSystemWindows replaces a view's padding with the insets, so it sits on a wrapper around the padded column.
        dialog.setContentView(FrameLayout(this).apply { fitsSystemWindows = true }.also { it.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, ((if (compact) 16 else 28) * dp).toInt(), side, 0)
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.logo)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "YFPaint"
                }, LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt()))
                // Phone: no room for the wordmark, and "Öffnen" is an icon.
                addView(uiText("", 22f, TEXT).apply {
                    if (!compact) text = wordmark
                    letterSpacing = -0.02f
                    setPadding((12 * dp).toInt(), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (compact) addView(iconButton(R.drawable.ic_folder, "Öffnen") { dialog.dismiss(); openDocument() }.apply {
                    background = rounded(Color.TRANSPARENT, 10f, BORDER)
                })
                else addView(pill("Öffnen", R.drawable.ic_folder, primary = false) { dialog.dismiss(); openDocument() })
                addView(iconButton(R.drawable.ic_settings, "Einstellungen") { settings(over = dialog) }.apply {
                    background = rounded(Color.TRANSPARENT, 10f, BORDER)
                    layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { marginStart = (8 * dp).toInt(); marginEnd = 0 }
                })
                addView(iconButton(R.drawable.ic_archive, "Galerie sichern oder wiederherstellen") { anchor ->
                    gridMenu(anchor, listOf(
                        "Galerie" to listOf(
                            Tile("Sichern (ZIP)", R.drawable.ic_archive) { dialog.dismiss(); requestBackup() },
                            Tile("Wieder\u00ADherstellen", R.drawable.ic_archive_restore) { dialog.dismiss(); requestRestore() },
                        ),
                        "Pinsel und Paletten" to libraryTiles { dialog.dismiss() },
                    ), columns = 2)
                }.apply {
                    background = rounded(Color.TRANSPARENT, 10f, BORDER)
                    layoutParams = (layoutParams as LinearLayout.LayoutParams).apply { marginStart = (8 * dp).toInt(); marginEnd = 0 }
                })
                addView(pill("Neues Bild", R.drawable.ic_plus, primary = true) { dialog.dismiss(); newPictureDialog() })
            })
            if (!wideHeader) {
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(0, ((if (compact) 20 else 28) * dp).toInt(), 0, (16 * dp).toInt())
                    addView(LinearLayout(this@MainActivity).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                        addView(trashBtn)
                        addView(galleryBtn)
                        addView(stackMoreBtn)
                    })
                    addView(count)
                    addView(emptyBtn)
                })
                addView(controls)
            } else {
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (28 * dp).toInt(), 0, (20 * dp).toInt())
                    // Title and count share a baseline (LinearLayout aligns baselines by default).
                    addView(LinearLayout(this@MainActivity).apply {
                        addView(title)
                        addView(count)
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    addView(trashBtn)
                    addView(galleryBtn)
                    addView(stackMoreBtn)
                    addView(emptyBtn)
                })
                addView(controls)
            }
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                // The cards' half-gap margins reach into the side padding.
                marginStart = -gap / 2
                marginEnd = -gap / 2
            })
        }) })
        dialog.show()
        // The cards come in one after another; from then on the grid animates changes.
        for (k in 0 until grid.childCount) grid.getChildAt(k).apply {
            alpha = 0f
            translationY = 24 * dp
            animate().alpha(1f).translationY(0f).setStartDelay(80L + 40L * minOf(k, 8))
                .setDuration(Motion.ENTER_MS).setInterpolator(Spring())
        }
        grid.post { grid.layoutTransition = Motion.smoothLayout() }
    }

    // Opens a picture from its gallery card. The gallery goes at once; the card's picture flies to where the picture
    // will be on the canvas (the fit for its aspect, or where the open one is now) while the gallery's backdrop fades,
    // and stays until the picture is loaded, then fades into it. Without animations or a thumbnail it just opens.
    private fun flyOpen(id: String, image: ImageView, dialog: Dialog) {
        val bmp = (image.drawable as? BitmapDrawable)?.bitmap
        if (bmp == null || !ValueAnimator.areAnimatorsEnabled() || paintView.width == 0) {
            dialog.dismiss()
            openPicture(id)
            return
        }
        val decor = window.decorView
        val origin = IntArray(2).also { decor.getLocationOnScreen(it) }
        val card = IntArray(2).also { image.getLocationOnScreen(it) }.let {
            RectF(0f, 0f, image.width.toFloat(), image.height.toFloat()).apply { offset((it[0] - origin[0]).toFloat(), (it[1] - origin[1]).toFloat()) }
        }
        val target = (if (id == currentId) paintView.docOnScreen() else paintView.fitRect(bmp.width, bmp.height)).apply {
            val p = IntArray(2).also { paintView.getLocationOnScreen(it) }
            offset((p[0] - origin[0]).toFloat(), (p[1] - origin[1]).toFloat())
        }
        val backdrop = ColorDrawable(BG).apply { setBounds(0, 0, decor.width, decor.height) }
        val flyer = Flyer(bmp, card, 14 * dp, target).apply { setBounds(0, 0, decor.width, decor.height) }
        decor.overlay.add(backdrop)
        decor.overlay.add(flyer)
        // The gallery goes at once: its window's exit animation would fade it over the flight. The new window
        // animation reaches the window manager with the gallery's next frame, so it closes one frame after that.
        dialog.window?.setWindowAnimations(0)
        dialog.window?.decorView?.let { d -> d.postOnAnimation { d.postOnAnimation { dialog.dismiss() } } }
        var landed = false
        var loaded = false
        fun finish() {
            if (!landed || !loaded) return
            ValueAnimator.ofInt(255, 0).apply {
                duration = Motion.FADE_MS
                addUpdateListener { flyer.alpha = it.animatedValue as Int }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(a: Animator) {
                        decor.overlay.remove(flyer)
                        decor.overlay.remove(backdrop)
                    }
                })
                start()
            }
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.ENTER_MS + 80
            interpolator = Spring()
            addUpdateListener { flyer.f = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: Animator) {
                    landed = true
                    finish()
                }
            })
            start()
        }
        ValueAnimator.ofInt(255, 0).apply {
            duration = 300
            interpolator = Motion.EASE
            addUpdateListener { backdrop.alpha = it.animatedValue as Int }
            start()
        }
        openPicture(id) {
            loaded = true
            finish()
        }
    }

    // One gallery picture: thumbnail (cropped to the card), name and last change. The open one has an accent frame.
    // refill: shows the gallery's changes (see gallery()), with the id of a renamed picture.
    private fun pictureCard(id: String, thumbH: Int, dialog: Dialog, refill: (String?) -> Unit, detail: String? = null): View {
        val open = id == currentId
        val name = nameOf(id)
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(if (open) paintView.preview(THUMB_SIDE) else BitmapFactory.decodeFile(thumbFile(id).path))
        }
        val thumb = FrameLayout(this).apply {
            background = rounded(Color.WHITE, 14f, BORDER)
            clipToOutline = true
            foreground = if (open) GradientDrawable().apply {
                cornerRadius = 14 * dp
                setStroke((3 * dp).toInt(), ACCENT)
            } else highlight(14f)
            addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            if (open) addView(uiText("Geöffnet", 11f, ON_ACCENT).apply {
                typeface = Typeface.DEFAULT_BOLD
                background = rounded(ACCENT, 7f)
                setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                leftMargin = (12 * dp).toInt()
                topMargin = (12 * dp).toInt()
            })
            contentDescription = if (open) "${name ?: "Bild"} weiterzeichnen" else "${name ?: "Bild ohne Namen"} öffnen"
            setOnClickListener { flyOpen(id, image, dialog) }
            setOnLongClickListener { pictureMenu(it, id, dialog, refill); true }
            springy(0.97f)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(thumb, LinearLayout.LayoutParams(MATCH_PARENT, thumbH))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, 0)
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(uiText(name ?: "Ohne Namen", 14f, if (name != null) TEXT else MUTED, medium = true).apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(uiText(if (open) "Wird bearbeitet" else detail ?: whenText(pictureFile(id).lastModified()), 12f, MUTED).apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(iconButton(R.drawable.ic_more, "Optionen für ${name ?: "Bild"}", 36) { pictureMenu(it, id, dialog, refill) }.apply {
                    imageTintList = ColorStateList.valueOf(MUTED)
                })
            })
        }
    }

    // Rename, duplicate and delete change the open gallery in place (refill), so the cards animate.
    private fun pictureMenu(anchor: View, id: String, dialog: Dialog, refill: (String?) -> Unit) = gridMenu(anchor, listOf("Bild" to listOf(
        Tile("Umbenennen", R.drawable.ic_pencil) { renamePicture(id) { refill(id) } },
        Tile(if (stackOf(picturesDir, id) == null) "In Stapel" else "Stapel ändern", R.drawable.ic_stack) { stackChooser(anchor, id, refill) },
        Tile("Versionen", R.drawable.ic_history) {
            dialog.dismiss()
            versionsDialog(id)
        },
        Tile("Duplizieren", R.drawable.ic_copy) {
            if (id == currentId) saveAutosave()
            val copy = newId()
            autosaveQueue.execute {
                runCatching {
                    pictureFile(id).copyTo(pictureFile(copy))
                    thumbFile(id).takeIf { it.exists() }?.copyTo(thumbFile(copy))
                    nameOf(id)?.let { setName(copy, "$it Kopie") }
                    stackOf(picturesDir, id)?.let { setStack(picturesDir, copy, it) }
                }
                runOnUiThread { refill(null) }
            }
        },
        Tile("Löschen", R.drawable.ic_trash, danger = true) {
            if (id == currentId) {
                saveAutosave()
                if (!blankCanvas()) return@Tile
            }
            autosaveQueue.execute {
                val moved = movePictureToTrash(picturesDir, trashDir, id)
                runOnUiThread {
                    refill(null)
                    if (moved) note("In den Papierkorb verschoben")
                }
            }
        },
    )))

    // One trashed picture: thumbnail, name and days remaining before automatic permanent deletion.
    private fun trashedCard(item: TrashedPicture, thumbH: Int, refill: (String?) -> Unit): View {
        val name = trashNameOf(trashDir, item.id)
        val daysText = if (item.daysLeft <= 1) "Noch 1 Tag" else "Noch ${item.daysLeft} Tage"
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(BitmapFactory.decodeFile(trashThumbFile(trashDir, item.id).path))
        }
        val thumb = FrameLayout(this).apply {
            background = rounded(Color.WHITE, 14f, BORDER)
            clipToOutline = true
            foreground = highlight(14f)
            addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            contentDescription = "Optionen für gelöschtes Bild ${name ?: "ohne Namen"}"
            setOnClickListener { trashPictureMenu(it, item.id, refill) }
            setOnLongClickListener { trashPictureMenu(it, item.id, refill); true }
            springy(0.97f)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(thumb, LinearLayout.LayoutParams(MATCH_PARENT, thumbH))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, 0)
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(uiText(name ?: "Ohne Namen", 14f, if (name != null) TEXT else MUTED, medium = true).apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(uiText(daysText, 12f, MUTED))
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(iconButton(R.drawable.ic_more, "Optionen für ${name ?: "Bild"}", 36) { trashPictureMenu(it, item.id, refill) }.apply {
                    imageTintList = ColorStateList.valueOf(MUTED)
                })
            })
        }
    }

    private fun trashPictureMenu(anchor: View, id: String, refill: (String?) -> Unit) = gridMenu(anchor, listOf("Papierkorb" to listOf(
        Tile("Wieder\u00ADherstellen", R.drawable.ic_archive_restore) {
            autosaveQueue.execute {
                val restoredId = restorePictureFromTrash(picturesDir, trashDir, id)
                runOnUiThread {
                    if (restoredId != null) {
                        refill(null)
                        note("Bild wiederhergestellt")
                    } else {
                        note("Wiederherstellen fehlgeschlagen")
                    }
                }
            }
        },
        Tile("Endgültig löschen", R.drawable.ic_trash, danger = true) {
            confirmCard(
                "Bild endgültig löschen",
                "Dieses Bild endgültig löschen? Das lässt sich nicht rückgängig machen.",
                "Löschen",
            ) {
                autosaveQueue.execute {
                    deleteTrashedPicture(trashDir, id)
                    runOnUiThread {
                        refill(null)
                        note("Bild endgültig gelöscht")
                    }
                }
            }
        },
    )), columns = 2)

    // A picture card's second line for the gallery's order: when it was made, its file size, or its last change.
    // showStack: searching lists pictures out of their stacks, so the card names its stack.
    private fun detailOf(p: GalleryPicture, sort: GallerySort, showStack: Boolean): String {
        val text = when (sort) {
            GallerySort.CREATED -> "Erstellt ${whenText(p.created)}"
            GallerySort.SIZE -> "${sizeText(p.size)} · ${whenText(p.modified)}"
            else -> whenText(p.modified)
        }
        return if (showStack && p.stack != null) "${p.stack} · $text" else text
    }

    // A stack in the gallery: its first picture with two sheets peeking out behind it, its name and size.
    // Tap = look into it; ⋯ or long press = rename or dissolve.
    private fun stackCard(stack: GalleryEntry.Stack, thumbH: Int, open: () -> Unit, menu: (View) -> Unit): View {
        val first = stack.pictures.first()
        val peek = (10 * dp).toInt()
        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageBitmap(if (first.id == currentId && !blank) paintView.preview(THUMB_SIDE) else BitmapFactory.decodeFile(thumbFile(first.id).path))
        }
        val sheets = FrameLayout(this).apply {
            for ((inset, top) in listOf(16 to 0, 8 to peek / 2)) addView(View(this@MainActivity).apply {
                background = rounded(RAISED, 14f, BORDER)
            }, FrameLayout.LayoutParams(MATCH_PARENT, thumbH - peek).apply {
                leftMargin = (inset * dp).toInt()
                rightMargin = (inset * dp).toInt()
                topMargin = top
            })
            addView(FrameLayout(this@MainActivity).apply {
                background = rounded(Color.WHITE, 14f, BORDER)
                clipToOutline = true
                foreground = highlight(14f)
                addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(uiText(pictures(stack.pictures.size), 11f, TEXT).apply {
                    typeface = Typeface.DEFAULT_BOLD
                    background = rounded(SURFACE, 7f, BORDER)
                    setPadding((9 * dp).toInt(), (5 * dp).toInt(), (9 * dp).toInt(), (5 * dp).toInt())
                }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                    leftMargin = (12 * dp).toInt()
                    topMargin = (12 * dp).toInt()
                })
                contentDescription = "Stapel ${stack.name} öffnen, ${pictures(stack.pictures.size)}"
                setOnClickListener { open() }
                setOnLongClickListener { menu(it); true }
                springy(0.97f)
            }, FrameLayout.LayoutParams(MATCH_PARENT, thumbH - peek).apply { topMargin = peek })
        }
        val holdsOpen = !blank && stack.pictures.any { it.id == currentId }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sheets, LinearLayout.LayoutParams(MATCH_PARENT, thumbH))
            addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, (10 * dp).toInt(), 0, 0)
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(uiText(stack.name, 14f, TEXT, medium = true).apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(uiText(if (holdsOpen) "Stapel · mit dem geöffneten Bild" else "Stapel · ${whenText(stack.pictures.maxOf { it.modified })}", 12f, MUTED).apply {
                        setSingleLine()
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(iconButton(R.drawable.ic_more, "Optionen für Stapel ${stack.name}", 36) { menu(it) }.apply {
                    imageTintList = ColorStateList.valueOf(MUTED)
                })
            })
        }
    }

    // Puts a picture into a stack: an existing one, a new one, or out of its stack. Runs on the save queue, after a
    // pending save of that picture.
    private fun stackChooser(anchor: View, id: String, refill: (String?) -> Unit) {
        val current = stackOf(picturesDir, id)
        fun move(stack: String?) {
            autosaveQueue.execute {
                runCatching { setStack(picturesDir, id, stack) }
                runOnUiThread {
                    refill(null)
                    note(if (stack == null) "Aus dem Stapel genommen" else "In „${cleanStackName(stack)}“ gelegt")
                }
            }
        }
        val stacks = stackNames(listGallery(picturesDir) { null })
        val footer = listOfNotNull(
            Tile("Neuer Stapel", R.drawable.ic_plus) {
                promptCard("Neuer Stapel", hint = "Name des Stapels", okLabel = "Anlegen") { move(it) }
            },
            current?.let { Tile("Aus Stapel nehmen", R.drawable.ic_x) { move(null) } },
        )
        val sections = if (stacks.isEmpty()) emptyList()
        else listOf("In Stapel legen" to stacks.map { name -> Tile(name, R.drawable.ic_stack, selected = name == current) { if (name != current) move(name) } })
        gridMenu(anchor, sections, footer = footer, columns = 4)
    }

    // Rename (to another stack's name: merges them) or dissolve a stack; its pictures stay in the gallery.
    // changed: gets the stack's new name, or null once it is dissolved.
    private fun stackMenu(anchor: View, stack: String, changed: (String?) -> Unit) = gridMenu(anchor, listOf("Stapel" to listOf(
        Tile("Umbenennen", R.drawable.ic_pencil) {
            promptCard("Stapel umbenennen", initial = stack, hint = "Name des Stapels") { name ->
                val target = cleanStackName(name) ?: return@promptCard
                autosaveQueue.execute {
                    runCatching { renameStack(picturesDir, stack, target) }
                    runOnUiThread { changed(target) }
                }
            }
        },
        Tile("Auflösen", R.drawable.ic_x) {
            autosaveQueue.execute {
                runCatching { dissolveStack(picturesDir, stack) }
                runOnUiThread {
                    changed(null)
                    note("Stapel „$stack“ aufgelöst")
                }
            }
        },
    )), columns = 2)

    // The open picture is being deleted: an empty canvas takes its place, without saving the picture again.
    private fun blankCanvas(): Boolean {
        try {
            paintView.newPicture(paintView.width, paintView.height, Color.WHITE)
        } catch (e: OutOfMemoryError) {
            note("Nicht genug Speicher")
            return false
        }
        paintView.removeCallbacks(autosaveSoon)
        paintView.removeCallbacks(captureFrame)
        setCurrent(newId())
        blank = true
        return true
    }

    // The name is written on the save queue, after any pending save of that picture.
    private fun renamePicture(id: String, after: () -> Unit) {
        promptCard("Bild umbenennen", initial = nameOf(id).orEmpty(), allowEmpty = true) { name ->
            // A named canvas is a picture.
            if (id == currentId && blank) {
                blank = false
                saveAutosave()
            }
            autosaveQueue.execute {
                runCatching { setName(id, name) }
                runOnUiThread {
                    if (id == currentId) showTitle()
                    after()
                }
            }
        }
    }

    // The open picture's name in the toolbar.
    private fun showTitle() {
        if (::titleView.isInitialized) titleView.text = nameOf(currentId) ?: "Ohne Namen"
    }

    // "Heute, 14:05", "Gestern, 09:30", else the date.
    private fun whenText(t: Long): String {
        val day = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.GERMANY)
        val now = System.currentTimeMillis()
        val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY).format(java.util.Date(t))
        return when (day.format(java.util.Date(t))) {
            day.format(java.util.Date(now)) -> "Heute, $time"
            day.format(java.util.Date(now - 86_400_000L)) -> "Gestern, $time"
            else -> java.text.SimpleDateFormat("dd.MM.yyyy, HH:mm", java.util.Locale.GERMANY).format(java.util.Date(t))
        }
    }

    private fun requestBackup() {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.GERMANY).format(java.util.Date())
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, "YFPaint-Galerie-$date.zip"),
            REQ_BACKUP,
        )
    }

    // Own brushes, palettes and gradients as a file (Library), for another device. before: e.g. closes the gallery.
    private fun libraryTiles(before: () -> Unit) = listOf(
        Tile("Exportieren", R.drawable.ic_upload) {
            before()
            val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.GERMANY).format(java.util.Date())
            startActivityForResult(
                Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                    .putExtra(Intent.EXTRA_TITLE, "YFPaint-Pinsel-$date.json"),
                REQ_LIB_EXPORT,
            )
        },
        Tile("Importieren", R.drawable.ic_archive_restore) {
            before()
            startActivityForResult(
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
                REQ_LIB_IMPORT,
            )
        },
    )

    private fun currentLibrary() = Library(
        customBrushes.toList(),
        palettes.map { NamedPalette(it.name, it.colors.toMutableList()) },
        customGradients.toList(),
    )

    // Adds what a library brings and isn't here yet (mergeByName) and says what came in. UI thread.
    private fun mergeLibrary(lib: Library): String {
        val brushes = mergeByName(customBrushes, lib.brushes, { it.name }, { a, b -> a.copy(name = "") == b.copy(name = "") },
            { b, n -> b.copy(name = n) }, Brushes.presets.map { it.name }.toSet())
        val pals = mergeByName(palettes, lib.palettes, { it.name }, { a, b -> a.colors == b.colors },
            { p, n -> NamedPalette(n, p.colors.toMutableList()) })
        val grads = mergeByName(customGradients, lib.gradients, { it.name }, { a, b -> a.spec.normalized == b.spec.normalized },
            { g, n -> g.copy(name = n) }, Gradients.PRESETS.map { it.name }.toSet())
        if (brushes.isNotEmpty()) { customBrushes += brushes; storeCustomBrushes() }
        if (pals.isNotEmpty()) { palettes += pals; storePalette() }
        if (grads.isNotEmpty()) { customGradients += grads; storeGradients() }
        val parts = listOfNotNull(
            brushes.size.takeIf { it > 0 }?.let { "$it Pinsel" },
            pals.size.takeIf { it > 0 }?.let { if (it == 1) "1 Palette" else "$it Paletten" },
            grads.size.takeIf { it > 0 }?.let { if (it == 1) "1 Verlauf" else "$it Verläufe" },
        )
        return if (parts.isEmpty()) "Pinsel und Paletten: nichts Neues" else "Neu: " + parts.joinToString(", ")
    }

    private fun exportLibrary(uri: Uri) {
        val text = currentLibrary().encode()
        background("Pinsel und Paletten exportiert", "Exportieren fehlgeschlagen") {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) } ?: error("Datei nicht beschreibbar")
        }
    }

    private fun importLibrary(uri: Uri) {
        thread {
            val lib = runCatching {
                val bytes = contentResolver.openInputStream(uri)?.use { readLimited(it, Library.MAX_BYTES) } ?: error("Datei nicht lesbar")
                Library.decode(String(bytes))
            }
            runOnUiThread {
                lib.onSuccess { note(mergeLibrary(it), long = true) }
                    .onFailure { note("Importieren fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}", long = true) }
            }
        }
    }

    // Stores a font once Android can load it.
    private fun keepFont(bytes: ByteArray, dest: File) {
        val tmp = File(fontsDir, "${dest.name}.tmp")
        try {
            tmp.writeBytes(bytes)
            Typeface.createFromFile(tmp)
            check(tmp.renameTo(dest)) { "Schrift nicht gespeichert" }
        } finally {
            tmp.delete()
        }
    }

    // The rest of input, at most max bytes (else it throws): for small untrusted files.
    private fun readLimited(input: java.io.InputStream, max: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        var total = 0L
        while (true) {
            val r = input.read(buf)
            if (r < 0) break
            total += r
            require(total <= max) { "Datei ist zu groß" }
            out.write(buf, 0, r)
        }
        return out.toByteArray()
    }

    private fun requestRestore() = startActivityForResult(
        Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),
        REQ_RESTORE,
    )

    // Opens a gallery picture. The read waits on the save queue, so a save of that picture still pending lands first.
    // done: runs on the UI thread once the picture is shown (or could not be read).
    private fun openPicture(id: String, done: () -> Unit = {}) {
        if (id == currentId) return done()
        autosaveQueue.execute {
            val result = runCatching { pictureFile(id).inputStream().use { readProject(it) } }
            runOnUiThread {
                result.onSuccess { p ->
                    paintView.removeCallbacks(autosaveSoon)
                    paintView.removeCallbacks(captureFrame)
                    saveAutosave(leaving = true)
                    setCurrent(id)
                    paintView.load(p)
                }.onFailure {
                    note("Bild lässt sich nicht öffnen: ${it.message ?: it.javaClass.simpleName}", long = true)
                }
                done()
            }
        }
    }

    // The whole gallery (pictures, thumbnails, timelapse frames) as one ZIP. Runs on the save queue, after the
    // current picture's save, so the backup has its latest state.
    private fun backupGallery(uri: Uri) {
        saveAutosave()
        val library = currentLibrary().takeIf { !it.isEmpty }?.encode()
        autosaveQueue.execute {
            val message = try {
                var n = 0
                contentResolver.openOutputStream(uri, "wt")?.use { out ->
                    java.util.zip.ZipOutputStream(out.buffered()).use { zip ->
                        // The files are PNG/JPEG/zip already; stronger compression only costs time.
                        zip.setLevel(1)
                        if (library != null) {
                            zip.putNextEntry(java.util.zip.ZipEntry(Library.LIBRARY_ENTRY))
                            zip.write(library.toByteArray())
                            zip.closeEntry()
                        }
                        for (f in picturesDir.walkTopDown()) {
                            val name = f.relativeTo(picturesDir).invariantSeparatorsPath
                            if (!f.isFile || !BACKUP_NAME.matches(name)) continue
                            if (name.endsWith(".yfpaint")) n++
                            zip.putNextEntry(java.util.zip.ZipEntry(name))
                            f.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                        // Text layers name their font file; without it the text would come back in another font.
                        for (f in fontsDir.listFiles { f -> isFontFile(f.name) }.orEmpty()) {
                            zip.putNextEntry(java.util.zip.ZipEntry("$FONT_DIR/${f.name}"))
                            f.inputStream().use { it.copyTo(zip) }
                            zip.closeEntry()
                        }
                    }
                } ?: error("Datei nicht beschreibbar")
                "Galerie gesichert: ${pictures(n)}"
            } catch (e: Throwable) {
                "Sichern fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
            }
            runOnUiThread { note(message, long = true) }
        }
    }

    // Adds the pictures of a backup ZIP to the gallery. Pictures that are already here (same id, e.g. the backup
    // of this tablet) are skipped, so nothing in the gallery is overwritten. The ZIP is untrusted: only gallery
    // file names are written, each through a temp file, each below MAX_BACKUP_ENTRY.
    private fun restoreGallery(uri: Uri) {
        autosaveQueue.execute {
            var library: Library? = null
            val message = try {
                val existing = picturesDir.listFiles { f -> f.name.endsWith(".yfpaint") }.orEmpty()
                    .map { it.nameWithoutExtension }.toSet()
                var added = 0
                var skipped = 0
                contentResolver.openInputStream(uri)?.use { input ->
                    java.util.zip.ZipInputStream(input.buffered()).use { zip ->
                        for (e in generateSequence { zip.nextEntry }) {
                            val name = e.name
                            if (name == Library.LIBRARY_ENTRY) {
                                // Broken or too large: the pictures still come back.
                                library = runCatching { Library.decode(String(readLimited(zip, Library.MAX_BYTES))) }.getOrNull()
                                continue
                            }
                            if (name.startsWith("$FONT_DIR/")) {
                                // A font that is here already stays; a broken one is skipped, the pictures still come back.
                                val font = name.removePrefix("$FONT_DIR/")
                                val dest = File(fontsDir, font)
                                if (isFontFile(font) && !dest.exists()) runCatching { keepFont(readLimited(zip, MAX_FONT_BYTES), dest) }
                                continue
                            }
                            if (e.isDirectory || !BACKUP_NAME.matches(name)) continue
                            val isPicture = name.endsWith(".yfpaint") && '/' !in name // not its versions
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
                library = null
                "Wiederherstellen fehlgeschlagen: ${e.message ?: e.javaClass.simpleName}"
            }
            val lib = library
            runOnUiThread {
                // Own brushes and palettes of the backup are merged like an import (nothing replaced).
                val extra = lib?.let { mergeLibrary(it).takeUnless { m -> m.endsWith("nichts Neues") } }
                note(listOfNotNull(message, extra).joinToString(" · "), long = true)
            }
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
        val name = fileName()
        gridMenu(anchor, listOf(
            "Bild (in Bilder/YFPaint)" to ImageType.entries.map { t -> Tile(t.label, R.drawable.ic_image) { exportImage(t) } } +
                Tile("Mit Optionen…", R.drawable.ic_settings) { exportDialog() },
            "Mit Ebenen" to listOf(
                Tile("PSD (Photoshop)", R.drawable.ic_layers) { create("image/vnd.adobe.photoshop", "$name.psd", REQ_PSD) },
                Tile("Ebenen als PNGs (ZIP)", R.drawable.ic_archive) { create("application/zip", "$name-Ebenen.zip", REQ_ZIP) },
                Tile("Projekt (.yfpaint)", R.drawable.ic_file) { create("application/octet-stream", "$name.yfpaint", REQ_SAVE) },
            ),
            "Video (in Filme/YFPaint)" to listOf(Tile("Zeitraffer", R.drawable.ic_video) { timelapseDialog() }),
        ))
    }

    private enum class ImageType(val label: String, val format: Bitmap.CompressFormat, val ext: String, val mime: String) {
        PNG("PNG", Bitmap.CompressFormat.PNG, "png", "image/png"),
        JPEG("JPEG", Bitmap.CompressFormat.JPEG, "jpg", "image/jpeg"),
        WEBP("WebP", Bitmap.CompressFormat.WEBP_LOSSLESS, "webp", "image/webp"),
    }

    // paper = false: transparent where nothing is painted (JPEG can't). percent: size of the picture.
    private fun exportImage(t: ImageType, paper: Boolean = true, percent: Int = 100, quality: Int = JPEG_QUALITY) {
        val name = fileName()
        val full = paintView.export(paper || t == ImageType.JPEG)
        background("Gespeichert in Bilder/YFPaint", "Speichern fehlgeschlagen") {
            val b = if (percent == 100) full else {
                Bitmap.createScaledBitmap(full, scaled(full.width, percent), scaled(full.height, percent), true)
            }
            saveImage(b, name, t, quality)
        }
    }

    private fun scaled(side: Int, percent: Int) = (side * percent / 100f).roundToInt().coerceAtLeast(1)

    // Format, transparency, JPEG quality and size; kept for the next time.
    private fun exportDialog() {
        val pv = paintView
        var type = ImageType.entries.find { it.name == prefs.getString("exportType", null) } ?: ImageType.PNG
        var clear = prefs.getBoolean("exportClear", true)
        var quality = prefs.getInt("exportQuality", JPEG_QUALITY).coerceIn(10, 100)
        var percent = prefs.getInt("exportPercent", 100).coerceIn(10, 100)
        val gap = (12 * dp).toInt()
        val qualityLabel = uiText("", 13f, MUTED).apply { setPadding(0, gap, 0, 0) }
        val sizeLabel = uiText("", 13f, MUTED).apply { setPadding(0, gap, 0, 0) }
        fun show() {
            qualityLabel.text = "Qualität $quality %"
            sizeLabel.text = "Größe $percent % · ${scaled(pv.docW, percent)} × ${scaled(pv.docH, percent)} px"
        }
        show()
        val clearRow = switchRow("Durchsichtiger Hintergrund", clear, "Ohne die Papierfarbe") { clear = it }.apply { setPadding(0, gap, 0, 0) }
        val qualitySlider = modernSlider(max = 100, min = 10, progress = quality, label = "JPEG-Qualität") { quality = it; show() }
        fun forType() {
            val jpeg = type == ImageType.JPEG
            clearRow.visibility = if (jpeg) View.GONE else View.VISIBLE
            qualityLabel.visibility = if (jpeg) View.VISIBLE else View.GONE
            qualitySlider.visibility = qualityLabel.visibility
        }
        forType()
        cardDialog(
            title = "Bild exportieren",
            subtitle = "„${fileName()}“ in Bilder/YFPaint",
            body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(segmented(ImageType.entries.map { it.label }, type.ordinal) { type = ImageType.entries[it]; forType() })
                addView(clearRow)
                addView(qualityLabel)
                addView(qualitySlider)
                addView(sizeLabel)
                addView(modernSlider(max = 100, min = 10, progress = percent, label = "Größe in Prozent") { percent = it; show() })
            },
            widthDp = 380,
            okLabel = "Exportieren",
        ) {
            prefs.edit().putString("exportType", type.name).putBoolean("exportClear", clear)
                .putInt("exportQuality", quality).putInt("exportPercent", percent).apply()
            exportImage(type, paper = !clear, percent = percent, quality = quality)
            true
        }
    }

    private fun timelapseDialog() {
        val id = currentId
        val frames = timelapseFrames(id)
        var currentIndex = frames.lastIndex.coerceAtLeast(0)
        var playing = false
        var shownBitmap: Bitmap? = null
        val handler = android.os.Handler(mainLooper)
        val preview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = GradientDrawable().apply {
                setColor(BG)
                cornerRadius = 12 * dp
            }
            clipToOutline = true
        }
        val statusLabel = uiText("", 12f, MUTED).apply { fontFeatureSettings = "tnum" }
        val totalBytes = frames.sumOf { it.length() }
        val sizeText = when {
            totalBytes >= 1_048_576L -> "%.1f MB".format(totalBytes / 1_048_576.0)
            totalBytes >= 1024L -> "${totalBytes / 1024L} KB"
            else -> "$totalBytes B"
        }
        fun showFrame(index: Int) {
            if (frames.isEmpty()) {
                preview.setImageBitmap(null)
                statusLabel.text = "Noch keine Einzelbilder aufgenommen"
                return
            }
            val i = index.coerceIn(0, frames.lastIndex)
            currentIndex = i
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            val next = runCatching { BitmapFactory.decodeFile(frames[i].path, opts) }.getOrNull()
            if (next != null) {
                preview.setImageBitmap(next)
                shownBitmap?.recycle()
                shownBitmap = next
            }
            val secs = (frames.size / 30.0) + 2.0
            statusLabel.text = "Bild ${i + 1} / ${frames.size}  •  ~%.1f s  •  $sizeText".format(secs)
        }
        var scrubber: View? = null
        var updatingSlider = false
        var setScrubberProgress: (Int) -> Unit = {}
        lateinit var playBtn: TextView
        val tick = object : Runnable {
            override fun run() {
                if (!playing || frames.size < 2) return
                val next = if (currentIndex >= frames.lastIndex) 0 else currentIndex + 1
                showFrame(next)
                setScrubberProgress(next)
                handler.postDelayed(this, 80L)
            }
        }
        fun stopPlayback() {
            playing = false
            handler.removeCallbacks(tick)
            playBtn.text = "Abspielen"
        }
        fun startPlayback() {
            if (frames.size < 2) return
            if (currentIndex >= frames.lastIndex) {
                currentIndex = 0
                showFrame(0)
                setScrubberProgress(0)
            }
            playing = true
            playBtn.text = "Pause"
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, 80L)
        }
        playBtn = chip(R.drawable.ic_video, "Abspielen").apply {
            isEnabled = frames.size >= 2
            alpha = if (frames.size >= 2) 1f else 0.45f
            setOnClickListener {
                if (playing) stopPlayback() else startPlayback()
            }
        }
        if (frames.size >= 2) {
            val slider = modernSlider(min = 0, max = frames.lastIndex, progress = currentIndex, label = "Zeitraffer-Vorschau") { pos ->
                if (updatingSlider) return@modernSlider
                if (playing) stopPlayback()
                showFrame(pos)
            }
            scrubber = slider
            setScrubberProgress = { pos ->
                updatingSlider = true
                slider.progress = pos
                updatingSlider = false
            }
        }
        lateinit var dlg: Dialog
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (frames.isNotEmpty()) {
                addView(preview, LinearLayout.LayoutParams(MATCH_PARENT, (220 * dp).toInt()))
                addView(LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, (10 * dp).toInt(), 0, (4 * dp).toInt())
                    addView(playBtn)
                    addView(statusLabel.apply { setPadding((12 * dp).toInt(), 0, 0, 0) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                })
                scrubber?.let { addView(it) }
            } else {
                addView(statusLabel.apply { setPadding(0, (4 * dp).toInt(), 0, (8 * dp).toInt()) })
            }
            addView(switchRow("Aufnahme für dieses Bild pausieren", isTimelapsePaused(id)) { paused ->
                setTimelapsePaused(id, paused)
                note(if (paused) "Zeitraffer-Aufnahme pausiert" else "Zeitraffer-Aufnahme aktiv")
            }.apply { setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt()) })
            if (frames.size >= 2) {
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                    addView(chip(R.drawable.ic_video, "Volle Länge").apply {
                        setOnClickListener {
                            stopPlayback()
                            dlg.dismiss()
                            exportTimelapse(targetSeconds = null)
                        }
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginEnd = (6 * dp).toInt() })
                    addView(chip(R.drawable.ic_video, "30-Sek.-Export").apply {
                        setOnClickListener {
                            stopPlayback()
                            dlg.dismiss()
                            exportTimelapse(targetSeconds = 30)
                        }
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = (6 * dp).toInt() })
                })
            }
            if (frames.isNotEmpty()) {
                addView(chip(R.drawable.ic_trash, "Aufgenommene Frames löschen ($sizeText)").apply {
                    setTextColor(DANGER)
                    compoundDrawableTintList = ColorStateList.valueOf(DANGER)
                    setOnClickListener {
                        stopPlayback()
                        confirmCard(
                            title = "Zeitraffer-Frames löschen?",
                            message = "Alle ${frames.size} Einzelbilder ($sizeText) dieses Projekts werden entfernt. Das Bild selbst bleibt unverändert.",
                            okLabel = "Löschen",
                            danger = true,
                        ) {
                            dlg.dismiss()
                            autosaveQueue.execute {
                                frames.forEach { it.delete() }
                                runOnUiThread { note("Zeitraffer-Frames gelöscht") }
                            }
                        }
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (8 * dp).toInt() }
                })
            }
        }
        showFrame(currentIndex)
        dlg = cardDialog(
            title = "Zeitraffer",
            body = box,
            widthDp = 460,
            okLabel = null,
            cancelLabel = "Schließen",
            onCancel = {
                stopPlayback()
                shownBitmap?.recycle()
                shownBitmap = null
            },
        )
        dlg.setOnDismissListener {
            stopPlayback()
            shownBitmap?.recycle()
            shownBitmap = null
        }
        if (frames.size >= 2) startPlayback()
    }

    private fun exportTimelapse(targetSeconds: Int? = null) {
        val frames = timelapseFrames(currentId)
        if (frames.size < 2) {
            note("Noch kein Zeitraffer: er wird beim Malen aufgenommen", long = true)
            return
        }
        val selected = selectTimelapseFrames(frames, targetSeconds)
        val suffix = if (targetSeconds != null) " (${targetSeconds}s-Kurzfassung, ${selected.size} Bilder)" else " (${frames.size} Bilder)"
        note("Zeitraffer wird erstellt$suffix…")
        background("Zeitraffer gespeichert in Filme/YFPaint", "Video fehlgeschlagen") {
            val name = if (targetSeconds != null) "yfpaint_${targetSeconds}s_${System.currentTimeMillis()}.mp4" else "yfpaint_${System.currentTimeMillis()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/YFPaint")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
            try {
                contentResolver.openFileDescriptor(uri, "rw")?.use { encodeTimelapse(frames, it.fileDescriptor, targetSeconds) } ?: error("Datei nicht beschreibbar")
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

    // Every menu: choices as a grid of tiles in titled sections, in a card below its button, or above it when there
    // is no room below; it grows out of the button (Pop) and scrolls when the window is too short. Left edges
    // aligned, or right edges near the window's right edge. As many columns as fit (dialogs are narrower), at most
    // `columns`. footer: plain rows below the grid, for things that open a dialog. A tap runs the choice while the
    // card closes.
    private fun gridMenu(anchor: View, sections: List<Pair<String, List<Tile>>>, footer: List<Tile> = emptyList(), columns: Int = 4) {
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
                addView(GridLayout(this@MainActivity).apply {
                    columnCount = cols
                    for (t in tiles) addView(tileView(t) { tap(t) }, GridLayout.LayoutParams().apply {
                        width = tileW
                        height = tileH
                    })
                })
            }
            if (footer.isNotEmpty()) addView(View(this@MainActivity).apply { setBackgroundColor(BORDER) },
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
    private fun tileView(t: Tile, onTap: () -> Unit) = LinearLayout(this).apply {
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
    private fun menuIcon(res: Int, color: Int = MUTED) = getDrawable(res)!!.mutate().apply { setTint(color) }

    // Color wheel (hue, saturation), brightness, old and new color, hex field and the palette, in a popover at its
    // button. Every change applies at once (onPick); "Alt" goes back to the color it started with.
    // Palette: tap = take the color, long press = remove it, + = add the current color.
    private fun pickColor(anchor: View, start: Int, beside: Boolean = false, onPick: (Int) -> Unit) {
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
            addView(LinearLayout(this@MainActivity).apply {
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
            addView(LinearLayout(this@MainActivity).apply {
                background = rounded(Color.TRANSPARENT, 8f)
                clipToOutline = true
                addView(old, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                addView(new, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, (30 * dp).toInt()).apply { topMargin = (10 * dp).toInt() })
            addView(uiText("Farbharmonie", 12f, MUTED), gapAbove((12 * dp).toInt()))
            addView(HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
                addView(harmonyChips)
            }, gapAbove((5 * dp).toInt()))
            addView(harmonyRow, gapAbove((6 * dp).toInt()))
            addView(LinearLayout(this@MainActivity).apply {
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

    // .yfpaint or .psd (told apart by the first bytes), as a new gallery picture.
    private fun openFile(uri: Uri) = background("Geöffnet als neues Bild in der Galerie", "Öffnen fehlgeschlagen") {
        val project = contentResolver.openInputStream(uri)?.use { raw ->
            val input = java.io.BufferedInputStream(raw)
            input.mark(4)
            val magic = ByteArray(4).also { input.read(it) }
            input.reset()
            if (String(magic, Charsets.ISO_8859_1) == "8BPS") readPsd(input) else readProject(input)
        } ?: error("Datei nicht lesbar")
        // The file name (without extension) becomes the picture's name in the gallery.
        val title = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
            }
        }.getOrNull()
        runOnUiThread {
            saveAutosave(leaving = true)
            val id = newId()
            setCurrent(id)
            paintView.load(project)
            paintView.onEdit()
            autosaveQueue.execute {
                runCatching { setName(id, title) }
                runOnUiThread { if (id == currentId) showTitle() }
            }
        }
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
            runOnUiThread { note(message, long = true) }
        }
    }

    // Pictures/YFPaint via MediaStore; needs no storage permission on Android 10+.
    // JPEG has no transparency; export() already puts the paper under everything.
    private fun saveImage(bitmap: Bitmap, name: String, type: ImageType, quality: Int) {
        fun insert(name: String) = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "$name.${type.ext}")
            put(MediaStore.Images.Media.MIME_TYPE, type.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/YFPaint")
        })
        // MediaStore numbers a name that is taken ("Drache (2).png"), but gives up after some 30 of them.
        val uri = runCatching { insert(name) }.getOrNull() ?: insert("$name ${System.currentTimeMillis()}") ?: error("MediaStore insert failed")
        try {
            val out = contentResolver.openOutputStream(uri) ?: error("cannot open output stream")
            check(out.use { bitmap.compress(type.format, if (type == ImageType.JPEG) quality else 100, it) }) { "cannot write" }
        } catch (e: Throwable) {
            contentResolver.delete(uri, null, null) // no half picture in the gallery app
            throw e
        }
    }
}
