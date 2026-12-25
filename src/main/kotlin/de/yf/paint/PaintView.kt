package de.yf.paint

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.RectF
import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.input.motionprediction.MotionEventPredictor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

// Calibration knobs: 1 = raw input, lower = less jitter.
private const val PRESSURE_SMOOTHING = 0.4f
private const val VELOCITY_SMOOTHING = 0.2f
// Pen speed (screen px per ms) that counts as full speed for velocity dynamics.
private const val VELOCITY_FULL = 4f
private const val MIN_ZOOM = 0.1f
private const val MAX_ZOOM = 16f
// Longest side of the small layer copies for previews; the timelapse frames (FRAME_SIDE) are this big.
private const val SMALL_SIDE = 1280

// Filter adjustments on the GPU (PaintView.filterEffect), one shader for four kinds; blur is a plain RenderEffect.
// kind 0 sharpen (a = sigma, amount), 1 motion blur (a = radius, direction), 2 noise (a = amount, color), 3 pixelate
// (a = block size). Colors are premultiplied, as content.eval gives them. Sharpen and pixelate sample a grid instead
// of every pixel, and noise is a hash, not the CPU filter's random sequence: close to the exported picture, not equal.
private const val FILTER_SHADER = """
uniform shader content;
uniform int kind;
uniform float2 size;
uniform float3 a;
// Hash without sine (Dave Hoskins): sin() of large values striped on the Tab S7+'s GPU.
float hash(float2 p) {
    float3 q = fract(float3(p.xyx) * 0.1031);
    q += dot(q, q.yzx + 33.33);
    return fract((q.x + q.y) * q.z);
}
half4 main(float2 xy) {
    if (kind == 0) {
        half4 o = content.eval(xy);
        if (o.a == 0.0) return o;
        half4 b = half4(0.0);
        float ws = 0.0;
        for (int j = -4; j <= 4; j++) for (int i = -4; i <= 4; i++) {
            float w = exp(-float(i * i + j * j) * 0.195);
            b += content.eval(clamp(xy + float2(float(i), float(j)) * a.x * 0.625, float2(0.5), size - 0.5)) * half(w);
            ws += w;
        }
        b /= half(ws);
        half3 oc = o.rgb / o.a;
        half3 bc = b.a > 0.0 ? b.rgb / b.a : oc;
        return half4(clamp(oc + half(a.y) * (oc - bc), 0.0, 1.0) * o.a, o.a);
    }
    if (kind == 1) {
        float n = min(a.x, 32.0);
        half4 s = half4(0.0);
        for (int i = -32; i <= 32; i++) {
            if (abs(float(i)) <= n) s += content.eval(xy + float2(a.y, a.z) * (float(i) * a.x / n));
        }
        return s / half(2.0 * n + 1.0);
    }
    if (kind == 2) {
        half4 o = content.eval(xy);
        if (o.a == 0.0) return o;
        float2 p = floor(xy);
        float n0 = hash(p) - 0.5;
        float3 n = a.y >= 0.5 ? float3(n0, hash(p + 17.0) - 0.5, hash(p + 41.0) - 0.5) : float3(n0);
        return half4(clamp(o.rgb / o.a + half3(n * a.x), 0.0, 1.0) * o.a, o.a);
    }
    float2 b = floor(xy / a.x) * a.x;
    float n = min(a.x, 8.0);
    half4 s = half4(0.0);
    for (int j = 0; j < 8; j++) for (int i = 0; i < 8; i++) {
        if (float(i) < n && float(j) < n) s += content.eval(min(b + (float2(float(i), float(j)) + 0.5) * a.x / n, size - 0.5));
    }
    return s / half(n * n);
}
"""

// Table adjustment on the GPU: each color (unpremultiplied, like Filters.applyTable) looked up in a 256 × 1 table.
private const val LUT_SHADER = """
uniform shader content;
uniform shader lut;
half4 main(float2 xy) {
    half4 c = content.eval(xy);
    if (c.a == 0.0) return c;
    float3 u = clamp(float3(c.rgb) / float(c.a), 0.0, 1.0);
    half r = lut.eval(float2(floor(u.r * 255.0 + 0.5) + 0.5, 0.5)).r;
    half g = lut.eval(float2(floor(u.g * 255.0 + 0.5) + 0.5, 0.5)).r;
    half b = lut.eval(float2(floor(u.b * 255.0 + 0.5) + 0.5, 0.5)).r;
    return half4(half3(r, g, b) * c.a, c.a);
}
"""

// Gradient Map adjustment on the GPU: maps Rec. 709 luminance (0..255) through a 256 × 1 RGB LUT, preserving alpha.
private const val GRAD_MAP_SHADER = """
uniform shader content;
uniform shader lut;
half4 main(float2 xy) {
    half4 c = content.eval(xy);
    if (c.a == 0.0) return c;
    float3 u = clamp(float3(c.rgb) / float(c.a), 0.0, 1.0);
    float lum = dot(u, float3(0.2126, 0.7152, 0.0722));
    half3 m = lut.eval(float2(floor(lum * 255.0 + 0.5) + 0.5, 0.5)).rgb;
    return half4(m * c.a, c.a);
}
"""
// Layer flash (flashLayer): how long, the glow's color, width (screen px) and strength, and how far the rest of the
// picture fades back meanwhile.
private const val FLASH_MS = 1000L
private const val FLASH_COLOR = 0xFF3D7BFF.toInt()
private const val FLASH_GLOW_PX = 14f
private const val FLASH_GLOW_GAIN = 3f
private const val FLASH_DIM = 0.72f
// Pinching past the zoom limits gets harder (the scale step is raised to this power) and stops at half MIN_ZOOM or
// twice MAX_ZOOM; on release the view springs back inside.
private const val ZOOM_RUBBER = 0.25f
// After two fingers turned the view, it snaps to the nearest right angle when within this many degrees of it.
private const val ROTATE_SNAP_DEG = 5f
// A finger tap (2 fingers = undo, 3 = redo) is shorter than this and does not move.
private const val TAP_MS = 250L
// Three-finger drag (size up/down, opacity left/right): a direction counts once it is this many times the other
// (1.7 = within about 30° of the axis), and the other one may still take over until the drag is this many touch
// slops long. Tuned by feel.
private const val ADJUST_LEAD = 1.7f
private const val ADJUST_SWITCH_SLOPS = 12
// Undo replays ops of a layer worth at most about this much, starting from the newest checkpoint: a plain stroke
// counts 1, slow ops (airbrush, smudge, filter, liquify) scale with their measured render time (PaintView.weight).
private const val CHECKPOINT_EVERY = 25
private const val MS_PER_WEIGHT = 8L
// ponytail: checkpoints are full-size bitmap copies (~18 MB each); fewer per layer = less memory, slower deep undo.
private const val MAX_CHECKPOINTS = 8
// All checkpoints together may take this share of the device's memory, within these limits.
private const val CHECKPOINT_RAM_SHARE = 16
private const val MIN_CHECKPOINT_BYTES = 128L shl 20
private const val MAX_CHECKPOINT_BYTES = 512L shl 20
// Holding the pen still this long at the end of a stroke turns it into a line, ellipse, rectangle or triangle.
private const val SHAPE_HOLD_MS = 450L
// Undo and redo that would take at least this long run on a thread.
private const val SLOW_REPLAY_MS = 100L
// A flood fill (or undo) still running after this long says so in a note.
private const val FILL_NOTE_MS = 300L
// Dragging a fill sideways this far changes its tolerance by 100 %.
private const val FILL_DRAG_DP = 400
// Screen distance within which the pen grabs a transform handle or closes a polygon.
private const val GRAB_PX = 48f
// Screen distance of a shape's rotation handle above its top edge.
private const val SHAPE_ROT_HANDLE_PX = 42f
private const val SHAPE_DRAG_MOVE = -2
// Screen distance the pen moves before a snapping stroke picks the guide line it follows.
private const val SNAP_DECIDE_PX = 12f
// Ruler: width of its band on screen, and how far beyond its edge a stroke may start and still run along it.
private const val RULER_WIDTH_PX = 150f
private const val RULER_REACH_PX = 50f
// While turned, the ruler sticks to multiples of RULER_STEP_DEG (in the picture) within RULER_SNAP_DEG.
private const val RULER_STEP_DEG = 15f
private const val RULER_SNAP_DEG = 2f
// Stylus side button flags reported by standard Android and Samsung One UI S Pen.
private const val SIDE_BUTTON_MASK =
    MotionEvent.BUTTON_STYLUS_PRIMARY or
    MotionEvent.BUTTON_STYLUS_SECONDARY or
    MotionEvent.BUTTON_SECONDARY or
    MotionEvent.BUTTON_TERTIARY

// What dragging one finger does. AUTO: draws until a pen was used, then nothing (palm rejection).
enum class FingerDrag(val label: String) { AUTO("Automatisch"), DRAW("Zeichnen"), PAN("Verschieben"), NONE("Nichts") }

// What the pen's side button does while drawing.
enum class PenButton(val label: String) { ERASE("Radieren"), PICK("Pipette"), MENU("Schnellmenü"), NONE("Nichts") }

class PaintView(context: Context) : View(context) {
    // DRAW: paint with the current tool. SELECT: draw a selection. TRANSFORM: move/distort/warp floating pixels.
    // GUIDE: the pen drags the guide's vanishing points.
    enum class Mode { DRAW, SELECT, TRANSFORM, GUIDE }

    // p = pressure, tilt = pen tilt (0 upright .. 1 flat), v = speed (0 .. 1 at VELOCITY_FULL), all 0..1.
    // k = width factor where the stroke gets thin towards an end (Brush.taperIn, taperOut).
    class Point(val x: Float, val y: Float, val p: Float, val tilt: Float = 0f, val v: Float = 0f, val k: Float = 1f)

    // ponytail: one full-size bitmap per layer (~18 MB at screen size), no layer limit, no tiling.
    // filled: the layer starts with pixels (loaded, duplicated, merged); undo replays the layer's ops on top of them.
    class Layer(var name: String, val bitmap: Bitmap, private val filled: Boolean = false) {
        // The pixels the layer started with, copied right before the first change: a layer that is only looked at
        // needs no copy. Whoever changes the bitmap without going through canvas must read this first.
        val base: Bitmap? by lazy { if (filled) bitmap.copy(Bitmap.Config.ARGB_8888, false) else null }
        val canvas by lazy {
            base
            Canvas(bitmap)
        }
        var visible = true
        var opacity = 1f
        var blend = BlendMode.SRC_OVER
        // Lock transparency: new strokes only paint where the layer already has pixels.
        var lockAlpha = false
        // Reference layer: fill, magic wand and color range read this layer's colors instead of the active layer's
        // (or the whole picture), but still change the active layer. At most one layer is marked; not copied by
        // copyProps, so a duplicate does not become a second reference.
        var reference = false
        // Clipping mask: only visible where the next unclipped layer below has pixels.
        var clip = false
        // Layer mask: the layer shows where the mask's alpha is. The mask is a Layer of its own (not in the layer
        // list), so painting on it, undo and checkpoints work exactly like on a normal layer.
        var mask: Layer? = null
        // Adjustment layer: has no pixels of its own, applies a filter or color adjustment to everything below it.
        var adjust: Adjust? = null
        // Non-destructive layer effects (drop shadow, outline, outer glow). Ignored on adjustment layers.
        var effects: LayerEffects? = null
        // The group this layer is in. Which layers are in which group is part of the layer list's state:
        // Structure ops record it, so only restructure() changes it for layers in the list.
        var group: Group? = null
        // Text layer: the text as placed. Whether it is still editable text depends on the history (textOf()).
        // Not copied by copyProps: a new layer from this one gets textOf() where it still is the same text.
        var text: TextSpec? = null
        // Only on copies made by snapshot(forSave = true): the live bitmap and its generationId when copied, and
        // its PNG if it had not changed since the last save (then bitmap is the live one and must not be read).
        var source: Bitmap? = null
        var sourceGen = 0
        var png: ByteArray? = null

        fun copyProps(from: Layer) = apply {
            visible = from.visible
            opacity = from.opacity
            blend = from.blend
            lockAlpha = from.lockAlpha
            clip = from.clip
            adjust = from.adjust
            effects = from.effects
            group = from.group
        }
    }

    // Layer group: its layers lie next to each other in the list and share this object. It exists as long as it
    // has layers. Like layer settings, its own settings are plain fields; changes go through setting() into the history.
    // ponytail: one level, no groups in groups; nest (a parent per group) if deep layer trees are needed.
    class Group(var name: String) {
        var visible = true
        var opacity = 1f
        var blend = BlendMode.SRC_OVER
        // "Hindurchwirken": the layers act on everything below the group, as if they were not in one. blend is then SRC_OVER.
        var passThrough = false
        var collapsed = false // in the layer panel

        fun copy() = Group(name).also {
            it.visible = visible
            it.opacity = opacity
            it.blend = blend
            it.passThrough = passThrough
            it.collapsed = collapsed
        }
    }

    class Adjust(val kind: FilterKind, val params: FloatArray)

    // Per-project reference image saved inside .yfpaint (position and display width in screen pixels).
    data class ReferenceImage(
        val bitmap: Bitmap,
        val x: Float,
        val y: Float,
        val w: Int,
        val png: ByteArray? = null,
    )

    class Project(
        val w: Int, val h: Int, val layers: List<Layer>, val active: Int, val layerCount: Int,
        val paper: Int = Color.WHITE, val guide: Guide? = null, val ruler: Ruler? = null,
        val grid: DrawingGrid? = null, val reference: ReferenceImage? = null,
    )

    // History entries. Undo replays all ops of a layer, so every op must render the same way every time.
    // mask (where present): the selection when the op was made; the op only changes pixels inside it.
    // batch: ops that were one action on several layers (a transform of a group) share it; undo and redo take them
    // back and bring them back together.
    sealed class Op(val layer: Layer) {
        var batch: Any? = null
        // Measured full render duration in ms (used only for checkpoint weighting, never affects pixels).
        var renderMs: Long = -1L
    }
    // seed: stamp randomness, identical on every replay. lockAlpha, curves, sym: as they were when the stroke was drawn.
    // fill: also fill the area inside the points (filled shapes). outline = false: only the fill (lasso fill).
    // clone: the stroke paints these pixels instead of its color (clone stamp).
    class Stroke(
        layer: Layer, val color: Int, val size: Float, val brush: Brush, val erase: Boolean,
        val seed: Int = Random.nextInt(), val lockAlpha: Boolean = false, val curves: Curves = Curves(),
        val sym: Symmetry? = null, val fill: Boolean = false, val mask: Bitmap? = null, val outline: Boolean = true,
        var clone: Clone? = null,
    ) : Op(layer) {
        val points = ArrayList<Point>()

        fun emptyCopy() = Stroke(layer, color, size, brush, erase, seed, lockAlpha, curves, sym, fill, mask, outline, clone)

        // Same stroke as plain paint: no erasing, no lock, no mask, no smudge (and no opacity/grain when erasing).
        fun plainCopy() = Stroke(
            layer, color, size,
            if (erase) brush.copy(smudge = 0f, opacity = 1f, grain = 0f) else brush.copy(smudge = 0f),
            false, seed, false, curves, sym, fill, outline = outline, clone = clone,
        ).also { it.points.addAll(points) }
    }
    // Clone stamp source: pixels drawn with their top left at (left, top) in the document, under the stroke's shape.
    // While the stroke is drawn, a copy of the whole layer; once it is finished, only what the stroke reaches
    // (cropClone), so replay never reads the layer and the op keeps no full copy.
    class Clone(val pixels: Bitmap, val left: Int, val top: Int)
    class Clear(layer: Layer, val mask: Bitmap? = null) : Op(layer)
    // place: where the pixels inside mask (or the whole of place.r) went.
    class Transform(layer: Layer, val mask: Bitmap?, val place: Placement) : Op(layer)
    // Flood fill: the filled area is computed once and kept as a mask, so replay doesn't depend on other layers.
    class Fill(layer: Layer, val area: Bitmap, val left: Int, val top: Int, val color: Int, val erase: Boolean, val lockAlpha: Boolean) : Op(layer)
    class Gradient(
        layer: Layer, val type: Tool, val x0: Float, val y0: Float, val x1: Float, val y1: Float,
        val color: Int, val erase: Boolean, val lockAlpha: Boolean, val mask: Bitmap? = null,
        val stops: GradSpec? = null,
    ) : Op(layer)
    // A filter applied to the layer's pixels (inside mask, if any). Recomputed from the pixels on replay.
    // result: computed in the background when the filter is first applied, used once by that first render.
    class Filter(layer: Layer, val kind: FilterKind, val params: FloatArray, val mask: Bitmap?) : Op(layer) {
        var result: Bitmap? = null
    }
    // Liquify stroke: the pen points; replay walks them again with the same dabs.
    class Liquify(layer: Layer, val mode: LiquifyMode, val radius: Float, val strength: Float, val mask: Bitmap?) : Op(layer) {
        val points = ArrayList<PointF>()
    }
    // Layer list changes (add, delete, duplicate, merge, reorder, paste). Draws nothing; undo puts the old list back.
    // groupsBefore/After: each layer's group, in list order.
    class Structure(
        layer: Layer, val before: List<Layer>, val after: List<Layer>, val activeBefore: Int, val activeAfter: Int,
        val groupsBefore: List<Group?>, val groupsAfter: List<Group?>,
    ) : Op(layer)
    // The picture cropped, resized, extended or turned: every layer is a new one of the new size, undo puts the old ones
    // back. m: how document points move (guide and ruler go along both ways); scale: the grid.
    // ponytail: each step keeps all layers of the old size alive (as every Structure does with the ones it replaces);
    // write them to a file if memory gets tight.
    class Resize(layer: Layer, val before: Frame, val after: Frame, val m: Matrix, val scale: Float, val label: String) : Op(layer)
    class Frame(val w: Int, val h: Int, val layers: List<Layer>, val active: Int, val groups: List<Group?>, val selMask: Bitmap?)
    // Selection change (new area, all, none, invert, soft edge). Draws nothing; undo puts the old mask back.
    // Masks are never changed in place, so keeping both references is enough.
    // ponytail: each step keeps its document-size mask alive (~5 MB at screen size); crop to bounds if memory gets tight.
    class Select(layer: Layer, val before: Bitmap?, val after: Bitmap?, val label: String) : Op(layer)
    // A layer or group setting (visibility, opacity, blend mode, name, lock, clipping). Draws nothing; set(after)
    // puts the value from after the change back, set(before) the one from before. A group's step names its first layer.
    class Setting(layer: Layer, val label: String, val set: (after: Boolean) -> Unit) : Op(layer)

    // Pixels lifted off their layer, floating until committed.
    // lifted: each layer that moves with its pixels (one, or a whole group or all layers), all in the same place.
    private class Floating(val lifted: List<Pair<Layer, Bitmap>>, val mask: Bitmap?, val place: Placement) {
        fun of(l: Layer) = lifted.firstOrNull { it.first === l }?.second
        fun recycle() = lifted.forEach { it.second.recycle() }
    }

    // Front-buffered layer for the stroke in progress; null = draw it here (slower, but always exact).
    var wet: WetLayer? = null
    private var wetActive = false
    private var wetSent = 0
    // Android 14+: system predictor; before (this tablet, Android 13): Kalman filter from the library.
    private val predictor = MotionEventPredictor.newInstance(this)

    var color = Color.BLACK
    var size = 12f
    // Multiplies the brush's opacity for new strokes and shapes; stored in each stroke's brush (strokeBrush()).
    var opacity = 1f
    var eraser = false
    var brush = Brushes.presets[0]
    var curves = Curves()
    // Next touch picks a color instead of drawing.
    var picking = false
    var tool = Tool.BRUSH
        set(v) {
            if (v != field) polyPts = null
            field = v
            invalidate()
        }
    // Polygon tool: the corners placed so far (document coordinates), kept between touches; the last one follows the
    // pen while it is down. null = no polygon started.
    private var polyPts: ArrayList<Point>? = null
    var fillTolerance = 0.1f
    // Fill and wand: holes in the lines up to this many px don't let the fill out; 0 = off.
    var fillGap = 0
    // Fill, wand, color range: true = the picture as seen (all visible layers), false = the active layer only.
    var fillAll = false
    var shapeFill = false
    // Input settings (MainActivity.settings()).
    var fingerDrag = FingerDrag.AUTO
    var fingerPick = true   // finger long press picks a color, when the finger doesn't draw
    var fingerRotate = true // two fingers also rotate the view (always rotate floating pixels)
    var tapGestures = true  // two-finger tap = undo, three = redo
    var penButton = PenButton.ERASE
    var doubleTapMenu = true // two quick taps with one finger open the quick menu, when the finger doesn't draw
    // Asks for the quick menu at a point of this view.
    var onQuickMenu: (Float, Float) -> Unit = { _, _ -> }
    // End and place of the last single tap with one finger; 0 = none.
    private var lastTapEnd = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var sideButtonHeld = false
    // True while the eraser is selected OR temporarily held via the stylus side button.
    val erasingActive get() = eraser || (sideButtonHeld && penButton == PenButton.ERASE)
    private val clearSideButton = Runnable {
        if (pointerId == -1 && !hovering) setSideButtonHeld(false)
    }

    private fun setSideButtonHeld(held: Boolean) {
        if (sideButtonHeld == held) return
        val wasErasing = erasingActive
        sideButtonHeld = held
        if (erasingActive != wasErasing) {
            onChange()
            invalidate()
        }
    }

    private fun isStylusEvent(e: MotionEvent): Boolean =
        e.isFromSource(InputDevice.SOURCE_STYLUS) ||
            (e.pointerCount > 0 && (e.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS || e.getToolType(0) == MotionEvent.TOOL_TYPE_ERASER))
    var symType: SymType? = null
        set(v) {
            field = v
            invalidate()
        }
    var symN = 6
    // Perspective or isometric guide; with snap on, brush strokes follow its lines.
    var guide: Guide? = null
        set(v) {
            field = v
            if (v == null) endGuideEdit()
            invalidate()
        }
    var grid: DrawingGrid? = null
        set(v) {
            field = v
            invalidate()
        }
    // Called whenever pan/zoom/rotation changes so the floating Navigator preview updates its viewport box at 120 fps.
    var onViewChange: () -> Unit = {}
    val currentZoom: Float get() = docToScreen.mapRadius(1f)
    var snap = true
    // Straight edge over the picture (not part of it, saved with it like the guide): an endless band through (x, y)
    // in document coordinates at angle deg. Two fingers on it move and turn it; brush strokes and lines that start on
    // or near it run along its nearer edge. null = off.
    data class Ruler(var x: Float, var y: Float, var deg: Float)
    var ruler: Ruler? = null
        set(v) {
            field = v
            invalidate()
        }
    // Ruler edge the stroke in progress runs along: a point and unit direction in document coordinates.
    private var rulerLine: FloatArray? = null
    // Two fingers hold the ruler (this gesture moves it, not the view); its unsnapped angle meanwhile.
    private var rulerGrab = false
    private var rulerRaw = 0f
    // Guide of the stroke in progress (null = not snapping) and the line it follows, once its direction is clear.
    private var snapGuide: Guide? = null
    private var snapDir: PointF? = null
    // Text tool: a touch at this document point asks for the text.
    var onText: (Float, Float) -> Unit = { _, _ -> }
    // Non-destructive grayscale preview ("Tonwert-Check") for the on-screen canvas only.
    var grayscalePreview = false
        set(v) {
            if (field == v) return
            field = v
            invalidate()
        }
    private val grayPaint = Paint().apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
    }
    // Optional per-project reference image saved in .yfpaint.
    var reference: ReferenceImage? = null
    var onReferenceChange: (ReferenceImage?) -> Unit = {}
    var liquifyMode = LiquifyMode.PUSH
    var liquifyStrength = 0.5f
    // Paint on the active layer's mask instead of its pixels (paint shows, eraser hides).
    var editMask = false
    private var liquify: Liquify? = null
    private var liquifyWalker: LiquifyWalker? = null
    var paper = Color.WHITE
        set(v) {
            field = v
            invalidate()
        }
    // The selection; painting, filling, clearing and transforming only affect what is inside it. null = everything.
    var selMask: Bitmap? = null
        private set(v) {
            field = v
            invalidate()
            onChange()
        }
    // Shown instead of selMask while a slider changes the selection (soft edge, grow, shrink); not in the history.
    var selPreview: Bitmap? = null
        set(v) {
            field = v
            invalidate()
        }
    var selTool = SelTool.LASSO
        private set
    var selCombine = SelCombine.NEW
    private var clipboard: Pair<Bitmap, Rect>? = null
    val hasClipboard get() = clipboard != null
    // Called when the view changes state on its own (selection made, transform committed, project loaded, color picked).
    var onChange: () -> Unit = {}
    // Called after every change to the picture, so it can be autosaved.
    var onEdit: () -> Unit = {}
    // A stroke, fill or gradient was painted with this color (for the recent colors), just before onEdit.
    var onColorUsed: (Int) -> Unit = {}
    // Three fingers dragged: axis 1 = vertical (dy), 2 = horizontal (dx), screen px from where they started;
    // axis 0 = the gesture ended.
    var onAdjust: (axis: Int, delta: Float) -> Unit = { _, _ -> }
    // A short message for the user: which step undo or redo (button or finger tap) took back or brought back,
    // a fill that takes a while.
    var onNote: (String) -> Unit = {}
    // The fill tolerance (0..1) while a held or dragged fill shows it; null = the fill ended.
    var onFillTolerance: (Float?) -> Unit = {}
    var mode = Mode.DRAW
        private set(v) {
            field = v
            onChange()
        }
    val layers = ArrayList<Layer>() // bottom to top
    var active = 0
        set(v) {
            commitSelection()
            field = v
        }

    // Document size is fixed at first layout; rotation and DeX resizing only change the view transform.
    var docW = 0
        private set
    var docH = 0
        private set
    private val docRect = RectF()
    private var layerCount = 0
    private val history = ArrayList<Op>()
    private val redoStack = ArrayList<Op>()
    private var current: Stroke? = null
    // Gradient being dragged; drawn live, recorded on pen up.
    // gradientSpec == null means active color -> transparent; non-null draws a multi-stop gradient.
    var gradientSpec: GradSpec? = null
    private var preview: Gradient? = null
    // The operation in progress that drawing the picture has to add to its layer, if any.
    private val liveOp: Op?
        get() = current?.takeIf { !wetActive && direct == null } ?: shapeStroke?.takeIf { shapeDrag == -1 } ?: preview ?: filling?.shown
    private var startX = 0f
    private var startY = 0f
    // Unsmoothed points of the brush stroke in progress; its smoothed ones are made from them (smoothLast).
    private val raw = ArrayList<Point>()
    // Hold-to-shape: screen position the pen has been resting at, and whether the stroke became a shape.
    private var holdX = 0f
    private var holdY = 0f
    private var shaped = false
    // Editable anchor-point shape created by holdToShape; stays live after pen up until tapped outside or committed.
    private var shapeEdit: EditableShape? = null
    private var shapeStroke: Stroke? = null
    // -1 = idle, SHAPE_DRAG_MOVE = moving whole shape, >= 0 = dragging handle index.
    private var shapeDrag = -1

    private val shapePreviewPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val shapePreviewPath = Path()

    private fun drawShapePreview(canvas: Canvas, sh: EditableShape, s: Stroke) {
        shapePreviewPath.reset()
        when (sh.tool) {
            Tool.LINE -> {
                shapePreviewPath.moveTo(sh.x0, sh.y0)
                shapePreviewPath.lineTo(sh.x1, sh.y1)
            }
            Tool.RECT, Tool.POLYGON -> {
                val c = sh.corners()
                for (k in c.indices step 2) {
                    if (k == 0) shapePreviewPath.moveTo(c[k], c[k + 1]) else shapePreviewPath.lineTo(c[k], c[k + 1])
                }
                shapePreviewPath.close()
            }
            Tool.ELLIPSE -> {
                val c = cos(sh.angle)
                val sAng = sin(sh.angle)
                val n = 64
                for (i in 0..n) {
                    val a = 2 * PI * i / n
                    val lx = sh.rx * cos(a).toFloat()
                    val ly = sh.ry * sin(a).toFloat()
                    val px = sh.cx + lx * c - ly * sAng
                    val py = sh.cy + lx * sAng + ly * c
                    if (i == 0) shapePreviewPath.moveTo(px, py) else shapePreviewPath.lineTo(px, py)
                }
                shapePreviewPath.close()
            }
            else -> return
        }
        val w = s.brush.width(s.size, Point(0f, 0f, sh.pressure), s.curves).coerceAtLeast(1f)
        shapePreviewPaint.strokeWidth = w
        if (s.erase) {
            shapePreviewPaint.color = paper
            shapePreviewPaint.alpha = 200
        } else {
            shapePreviewPaint.color = s.color
            shapePreviewPaint.alpha = (s.brush.opacity * s.layer.opacity * 255).roundToInt().coerceIn(24, 255)
        }
        val copies = s.sym?.matrices ?: listOf(null)
        for (m in copies) {
            canvas.save()
            if (m != null) canvas.concat(m)
            canvas.drawPath(shapePreviewPath, shapePreviewPaint)
            canvas.restore()
        }
    }

    private fun applyShapePoints(s: Stroke, shape: EditableShape) {
        s.points.clear()
        s.points.addAll(shape.points())
        if (shape.tool == Tool.LINE) taperLine(s)
    }

    fun commitShape() {
        val s = shapeStroke ?: return
        shapeStroke = null
        shapeEdit = null
        shapeDrag = -1
        push(s)
        invalidate()
    }

    private val holdToShape = Runnable {
        val s = current ?: return@Runnable
        // Clone stamp held still where it touched down: a new source there instead of a stroke. No shapes otherwise.
        if (s.clone != null) {
            val p0 = s.points.first()
            if (s.points.all { hypot(it.x - p0.x, it.y - p0.y) * docToScreen.mapRadius(1f) <= slop }) {
                current = null
                ink = null
                pointerId = -1
                setCloneSource(p0.x, p0.y)
            }
            return@Runnable
        }
        if (direct != null || shaped || snapGuide != null || rulerLine != null) return@Runnable
        val spec = recognizeShapeSpec(s.points) ?: return@Runnable
        applyShapePoints(s, spec)
        ink = null
        shapeEdit = spec
        shaped = true
        // The wet layer only knows the freehand points; show the shape through the normal view instead.
        if (wetActive) {
            wetActive = false
            wet?.end()
        }
        invalidate()
    }
    // Clone stamp: the source as set (document coordinates; null = none yet) and, from the first stroke after that on,
    // the offset from where a stroke paints to where it reads, kept for later strokes ("aligned").
    private var cloneSrc: PointF? = null
    private var cloneOffset: IntArray? = null
    private var cloneEnd: PointF? = null // where the last clone stroke ended, for the source mark
    // Clone stamp options (tool options): read the picture as seen (all visible layers, no paper) instead of the
    // active layer; keep the offset for later strokes (false: every stroke starts reading at the source again).
    var cloneAll = false
    var cloneAligned = true
    // Selection being drawn: lasso or polygon points (polygon: the last one follows the pen), rect/ellipse corner.
    private var selPts: ArrayList<Point>? = null
    private var selEndX = 0f
    private var selEndY = 0f
    private var selDragging = false
    private var floating: Floating? = null
    // Transform handle the pen holds; -1 = moving everything.
    private var dragHandle = -1
    private var pointerId = -1
    // The running action (pointerId) comes from a pen, not a finger.
    private var activePen = false
    private var stylusSeen = false
    private val fingerDraws get() = fingerDrag == FingerDrag.DRAW || (fingerDrag == FingerDrag.AUTO && !stylusSeen)
    // One-finger pan (FingerDrag.PAN): its pointer, -1 = none, and where it was.
    private var panId = -1
    private var panX = 0f
    private var panY = 0f
    private var smoothP = 0f
    private var smoothV = 0f
    private var lastTilt = 0f
    private var lastSX = 0f
    private var lastSY = 0f
    private var lastT = 0L
    // Smudge strokes are drawn straight into their layer as they go, since they read its pixels. null = normal stroke.
    private var direct: StrokeRenderer.Smudge? = null
    // How the layer that a smudge or liquify stroke changes gets onto the screen; null = drawn as it is, all of it again
    // in every frame (its GPU copy wasn't there when the stroke started).
    private var liveTiles: LiveTiles? = null
    // The settled start of `current` while this view shows it (not the wet layer, not smudge).
    private var ink: Ink? = null
    private var lastX = 0f
    private var lastY = 0f
    private var hovering = false
    private var hoverX = 0f
    private var hoverY = 0f

    private val docToScreen = Matrix()
    private val screenToDoc = Matrix()
    private val pt = FloatArray(2)
    private var navIds: List<Int>? = null
    // Three-finger adjust (onAdjust): three fingers were down in this touch; its axis (0 = not decided,
    // 1 = vertical, 2 = horizontal); the drag so far (adjDx/adjDy); the fingers it is measured with (null = measure
    // again from the next three) and where their center would have been without the drag (adjX/adjY).
    private var threeSeen = false
    private var adjAxis = 0
    private var adjDx = 0f
    private var adjDy = 0f
    private var adjIds: List<Int>? = null
    private var adjX = 0f
    private var adjY = 0f
    private var lastFx = 0f
    private var lastFy = 0f
    private var lastSpan = 0f
    private var lastAngle = 0f
    // The two-finger gesture moved the view.
    private var navMoved = false
    // Animated view changes (fit, flip, settling after a pinch); any new touch stops it where it is.
    private var viewAnim: ValueAnimator? = null

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var tapStart = 0L
    private var tapFingers = 0
    private var tapMoved = false
    private val tapDown = HashMap<Int, PointF>()
    // Finger long press picks a color (when fingers don't draw, see fingerPick).
    private val longPress = Runnable {
        pickAt(lastX, lastY)
        release()
    }

    private val path = Path()
    private val strokeRenderer = StrokeRenderer().apply { onSmudged = { l, t, r, b -> markLive(l, t, r, b) } }
    private fun markLive(l: Int, t: Int, r: Int, b: Int) = liveTiles?.mark(l, t, r, b) ?: Unit

    // Before a smudge or liquify stroke changes the first pixel of b.
    private fun startLive(b: Bitmap) {
        liveTiles = gpu[b]?.takeIf { it.first == b.generationId && isHardwareAccelerated }?.let { LiveTiles(b, it.second) }
    }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val maskPaint = Paint().apply { blendMode = BlendMode.DST_IN }
    private val dstOutPaint = Paint().apply { blendMode = BlendMode.DST_OUT }
    private val stencilPaint = Paint()
    private val opPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val atopPaint = Paint().apply { blendMode = BlendMode.SRC_ATOP }
    private val selTint = Paint().apply { color = 0x4D2060FF }
    private val rulerFill = Paint().apply { color = 0x73303036 }
    private val rulerLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD0FFFFFF.toInt()
        strokeWidth = 2f
    }
    private val rulerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x9000A0FF.toInt()
    }
    private val perspPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0x60FF6000
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        if (w == 0 || h == 0) return
        if (layers.isEmpty()) {
            docW = w
            docH = h
            docRect.set(0f, 0f, w.toFloat(), h.toFloat())
            addLayer()
        }
        fit()
    }

    // Screen margins (px) the floating toolbars cover; fit() puts the picture in the area between them.
    val fitInsets = Rect()

    // Whole picture in view, no rotation, no flip. animate: glide there (the fit button) instead of jumping (layout).
    // Returns false when the view is already fitted (so the button can tell the user).
    fun fit(animate: Boolean = false): Boolean {
        if (width == 0 || docW == 0) return false // not laid out yet; onSizeChanged fits later
        val r = fitRect(docW, docH)
        val m = Matrix()
        m.setScale(r.width() / docW, r.width() / docW)
        m.postTranslate(r.left, r.top)
        if (animate && viewAnim?.isRunning != true && isAlreadyAt(m)) return false
        if (animate) {
            animateView(m)
            return true
        }
        viewAnim?.cancel()
        docToScreen.set(m)
        matrixChanged()
        return true
    }

    private fun isAlreadyAt(target: Matrix): Boolean {
        val a = FloatArray(9).also { docToScreen.getValues(it) }
        val b = FloatArray(9).also { target.getValues(it) }
        return abs(a[0] - b[0]) < 0.002f && abs(a[1] - b[1]) < 0.002f &&
            abs(a[3] - b[3]) < 0.002f && abs(a[4] - b[4]) < 0.002f &&
            abs(a[2] - b[2]) < 1.5f && abs(a[5] - b[5]) < 1.5f
    }

    // Where fit() puts a picture of this size (or aspect), in view coordinates: as large as fits between the toolbars.
    fun fitRect(w: Int, h: Int): RectF {
        val aw = (width - fitInsets.left - fitInsets.right).coerceAtLeast(1)
        val ah = (height - fitInsets.top - fitInsets.bottom).coerceAtLeast(1)
        val s = minOf(aw.toFloat() / w, ah.toFloat() / h)
        val l = fitInsets.left + (aw - w * s) / 2
        val t = fitInsets.top + (ah - h * s) / 2
        return RectF(l, t, l + w * s, t + h * s)
    }

    // The picture's bounds on screen as the view shows it now (view coordinates; the bounding box when turned).
    fun docOnScreen() = RectF(docRect).also { docToScreen.mapRect(it) }
    // The view's zoom, rotation and mirroring without its pan: maps a direction in the document to one on screen.
    val viewLinear: Matrix
        get() = Matrix(docToScreen).apply {
            val v = FloatArray(9).also { getValues(it) }
            v[Matrix.MTRANS_X] = 0f
            v[Matrix.MTRANS_Y] = 0f
            setValues(v)
        }

    // Mirrors the view only, the picture stays as it is. It turns over like a card, about its own center, so it
    // stays where it is on screen.
    fun flipView() {
        val c = floatArrayOf(docW / 2f, docH / 2f).also { docToScreen.mapPoints(it) }
        animateView(Matrix(docToScreen).apply { postScale(-1f, 1f, c[0], c[1]) })
    }

    // Document polygon currently visible on screen (the 4 screen corners mapped into document coordinates).
    fun viewportInDoc(out: FloatArray = FloatArray(8)): FloatArray {
        out[0] = 0f; out[1] = 0f
        out[2] = width.toFloat(); out[3] = 0f
        out[4] = width.toFloat(); out[5] = height.toFloat()
        out[6] = 0f; out[7] = height.toFloat()
        screenToDoc.mapPoints(out)
        return out
    }

    // Pans the view so document point (dx, dy) sits at the center of the screen (used by Navigator tap/drag).
    fun centerOnDoc(dx: Float, dy: Float) {
        viewAnim?.cancel()
        val p = floatArrayOf(dx, dy)
        docToScreen.mapPoints(p)
        docToScreen.postTranslate(width / 2f - p[0], height / 2f - p[1])
        matrixChanged()
    }

    // Moves the view to `to` with a spring, blending the parts of the two views (Pose).
    private fun animateView(to: Matrix) {
        viewAnim?.cancel()
        val a = Pose(docToScreen)
        val b = Pose(to)
        viewAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Motion.ENTER_MS
            interpolator = Spring()
            addUpdateListener {
                a.blend(b, it.animatedValue as Float, docToScreen)
                matrixChanged()
            }
            start()
        }
    }

    // A view as the screen point of the picture's center, rotation (degrees), scale and mirror (-1 or 1), so two
    // views blend into a natural move: the center goes straight, the scale evenly (in log), the rotation the short
    // way round, and the mirror through 0, where the picture is edge-on like a turning card.
    private inner class Pose(m: Matrix) {
        private val c = floatArrayOf(docW / 2f, docH / 2f).also { m.mapPoints(it) }
        private val v = FloatArray(9).also { m.getValues(it) }
        val deg = Math.toDegrees(atan2(-v[Matrix.MSKEW_X], v[Matrix.MSCALE_Y]).toDouble()).toFloat()
        private val s = hypot(v[Matrix.MSKEW_X], v[Matrix.MSCALE_Y])
        private val mirror = if (v[Matrix.MSCALE_X] * v[Matrix.MSCALE_Y] < v[Matrix.MSKEW_X] * v[Matrix.MSKEW_Y]) -1f else 1f

        fun blend(to: Pose, f: Float, out: Matrix) {
            var turn = (to.deg - deg) % 360f
            if (turn > 180) turn -= 360 else if (turn < -180) turn += 360
            val sc = s * (to.s / s).pow(f)
            out.setTranslate(-docW / 2f, -docH / 2f)
            out.postScale(sc * (mirror + (to.mirror - mirror) * f).coerceIn(-1f, 1f), sc)
            out.postRotate(deg + turn * f)
            out.postTranslate(c[0] + (to.c[0] - c[0]) * f, c[1] + (to.c[1] - c[1]) * f)
        }
    }

    // Two fingers stopped moving the view: back inside the zoom limits, the rotation snapped to a right angle when
    // close to one. No glide after letting go: fingers usually lift while still moving fast, so it stays put.
    private fun endNav() {
        if (navIds == null) return
        navIds = null
        if (rulerGrab) {
            rulerGrab = false
            invalidate()
            return
        }
        if (!navMoved) return
        val target = Matrix(docToScreen)
        val zoom = target.mapRadius(1f)
        val inside = zoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        if (inside != zoom) target.postScale(inside / zoom, inside / zoom, lastFx, lastFy)
        if (fingerRotate) {
            val off = Pose(target).deg.let { it - 90f * (it / 90f).roundToInt() }
            if (abs(off) < ROTATE_SNAP_DEG) target.postRotate(-off, lastFx, lastFy)
        }
        if (target != docToScreen) animateView(target)
    }

    // Finished strokes live in the layer bitmaps; only the active stroke is drawn live,
    // so a layer bitmap is re-uploaded to the GPU once per stroke, not every frame.
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(context.getColor(R.color.bg))
        canvas.save()
        canvas.concat(docToScreen)
        canvas.save()
        canvas.clipRect(docRect)
        hwFrame = canvas.isHardwareAccelerated
        val grayLayer = if (grayscalePreview) canvas.saveLayer(docRect, grayPaint) else -1
        if (hwFrame) compositeScreen(canvas) else composite(canvas, live = true)
        flash?.let { drawFlash(canvas, it) }
        if (grayLayer >= 0) canvas.restoreToCount(grayLayer)
        hwFrame = false
        // Copies of layers that were not drawn (hidden, deleted, undone) go; the GC frees them.
        gpu.keys.retainAll(gpuUsed)
        gpuUsed.clear()
        val zoom = docToScreen.mapRadius(1f)
        // Drawing / composition grid inside the canvas clip (1 batched drawLines call).
        grid?.draw(canvas, perspPaint, docW, docH, zoom)
        // Selection: a blue tint over what is selected.
        (selPreview ?: selMask)?.takeIf { mode != Mode.TRANSFORM }?.let {
            canvas.saveLayer(docRect, null)
            canvas.drawPaint(selTint)
            Masks.keepInside(canvas, it)
            canvas.restore()
        }
        canvas.restore()
        // Guide lines and their points also outside the picture: vanishing points often lie beyond it.
        guide?.let { g ->
            perspPaint.strokeWidth = 1f / zoom
            g.draw(canvas, perspPaint, docW, docH)
            val r = if (mode == Mode.GUIDE) 12f else 6f
            for (k in g.pts.indices step 2) {
                handlePaint.color = Color.WHITE
                canvas.drawCircle(g.pts[k], g.pts[k + 1], (r + 3) / zoom, handlePaint)
                handlePaint.color = 0xFFFF6000.toInt()
                canvas.drawCircle(g.pts[k], g.pts[k + 1], r / zoom, handlePaint)
            }
        }
        selectionOutline()?.let { outline(canvas, it, zoom) }
        // Lasso fill in progress: its line, so it shows also where the fill doesn't (erasing an empty spot).
        current?.takeIf { !it.outline }?.let { outline(canvas, polyPath(it.points), zoom) }
        polyPts?.takeIf { mode == Mode.DRAW }?.let { pts ->
            outline(canvas, Path().apply { pts.forEachIndexed { k, p -> if (k == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) } }, zoom)
        }
        floating?.let { f ->
            outline(canvas, f.place.outline(), zoom)
            val h = f.place.handles(SHAPE_ROT_HANDLE_PX / zoom)
            val knob = if (f.place.kind == TransformKind.FREE) 2 * Placement.ROTATE else -1
            if (knob >= 0) outline(canvas, Path().apply { moveTo(h[8], h[9]); lineTo(h[knob], h[knob + 1]) }, zoom)
            handlePaint.color = Color.WHITE
            for (k in h.indices step 2) canvas.drawCircle(h[k], h[k + 1], 9f / zoom, handlePaint)
            for (k in h.indices step 2) {
                handlePaint.color = if (k == knob) 0xFFFF8800.toInt() else 0xFF2060FF.toInt()
                canvas.drawCircle(h[k], h[k + 1], 6f / zoom, handlePaint)
            }
        }
        shapeEdit?.let { sh ->
            // Fast 1-draw-call GPU vector preview while actively dragging a handle or moving the shape.
            if (shapeDrag != -1) shapeStroke?.let { s ->
                canvas.save()
                canvas.clipRect(docRect)
                drawShapePreview(canvas, sh, s)
                canvas.restore()
            }
            val h = sh.handles(SHAPE_ROT_HANDLE_PX / zoom)
            when (sh.tool) {
                Tool.LINE -> {
                    outline(canvas, Path().apply { moveTo(sh.x0, sh.y0); lineTo(sh.x1, sh.y1) }, zoom)
                    handlePaint.color = Color.WHITE
                    for (k in h.indices step 2) canvas.drawCircle(h[k], h[k + 1], 10f / zoom, handlePaint)
                    handlePaint.color = 0xFF2060FF.toInt()
                    for (k in h.indices step 2) canvas.drawCircle(h[k], h[k + 1], 7f / zoom, handlePaint)
                }
                Tool.POLYGON -> {
                    outline(canvas, Path().apply {
                        for (k in h.indices step 2) if (k == 0) moveTo(h[k], h[k + 1]) else lineTo(h[k], h[k + 1])
                        close()
                    }, zoom)
                    handlePaint.color = Color.WHITE
                    for (k in h.indices step 2) canvas.drawCircle(h[k], h[k + 1], 10f / zoom, handlePaint)
                    handlePaint.color = 0xFF2060FF.toInt()
                    for (k in h.indices step 2) canvas.drawCircle(h[k], h[k + 1], 7f / zoom, handlePaint)
                }
                else -> {
                    val c = sh.corners()
                    outline(canvas, Path().apply {
                        moveTo(c[0], c[1]); lineTo(c[2], c[3]); lineTo(c[4], c[5]); lineTo(c[6], c[7]); close()
                        moveTo(h[8], h[9]); lineTo(h[16], h[17])
                    }, zoom)
                    for (idx in 0..8) {
                        val hx = h[2 * idx]
                        val hy = h[2 * idx + 1]
                        val outerR = (if (idx == 8) 10.5f else if (idx < 4) 9.5f else 7.5f) / zoom
                        val innerR = (if (idx == 8) 7.5f else if (idx < 4) 6.5f else 5f) / zoom
                        handlePaint.color = Color.WHITE
                        canvas.drawCircle(hx, hy, outerR, handlePaint)
                        handlePaint.color = if (idx == 8) 0xFFFF8800.toInt() else 0xFF2060FF.toInt()
                        canvas.drawCircle(hx, hy, innerR, handlePaint)
                    }
                }
            }
        }
        symType?.let { t ->
            // Symmetry guides: mirror axes as lines, radial segments as rays from the center.
            val sym = Symmetry(t, symN, docW / 2f, docH / 2f)
            val len = hypot(docW.toFloat(), docH.toFloat())
            guidePaint.strokeWidth = 1.5f / zoom
            for ((deg, full) in sym.guides) {
                val a = Math.toRadians(deg.toDouble())
                val dx = (cos(a) * len).toFloat()
                val dy = (sin(a) * len).toFloat()
                canvas.drawLine(if (full) sym.cx - dx else sym.cx, if (full) sym.cy - dy else sym.cy, sym.cx + dx, sym.cy + dy, guidePaint)
            }
        }
        // While erasing: how wide it erases right now, so thinner than the size with light pressure. Hovering: the size.
        val erasing = current?.takeIf { it.erase && tool == Tool.BRUSH && !shaped }
        if (erasing != null) {
            val p = erasing.points.last()
            val r = erasing.brush.width(erasing.size, p, erasing.curves) / 2
            outline(canvas, Path().apply { addCircle(p.x, p.y, r, Path.Direction.CW) }, zoom)
        } else if (hovering && mode == Mode.DRAW && !picking && (tool == Tool.BRUSH || tool == Tool.CLONE || tool.shape)) {
            if (erasingActive) {
                outline(canvas, Path().apply { addCircle(hoverX, hoverY, size / 2, Path.Direction.CW) }, zoom)
            } else {
                linePaint.color = color
                linePaint.strokeWidth = 2f / zoom
                canvas.drawCircle(hoverX, hoverY, size / 2, linePaint)
            }
        }
        if (mode == Mode.DRAW && tool == Tool.CLONE && !eraser) cloneMark()?.let { p ->
            // Crosshair in a circle, white under black like the outlines.
            for ((c, w) in listOf(Color.WHITE to 4f, Color.BLACK to 2f)) {
                linePaint.color = c
                linePaint.strokeWidth = w / zoom
                canvas.drawCircle(p.x, p.y, 9f / zoom, linePaint)
                canvas.drawLine(p.x - 16f / zoom, p.y, p.x + 16f / zoom, p.y, linePaint)
                canvas.drawLine(p.x, p.y - 16f / zoom, p.x, p.y + 16f / zoom, linePaint)
            }
        }
        canvas.restore()
        ruler?.let { drawRuler(canvas, it) }
    }

    // Ruler on (across the middle of the screen, level on screen) or off.
    fun toggleRuler() {
        ruler = if (ruler != null) null else {
            val p = floatArrayOf(width / 2f, height / 2f, width / 2f + 1f, height / 2f).also { screenToDoc.mapPoints(it) }
            Ruler(p[0], p[1], Math.toDegrees(atan2(p[3] - p[1], p[2] - p[0]).toDouble()).toFloat())
        }
    }

    // The ruler on screen: its point and the unit direction of its line.
    private fun rulerOnScreen(r: Ruler): FloatArray {
        val a = Math.toRadians(r.deg.toDouble())
        val p = floatArrayOf(r.x, r.y, r.x + cos(a).toFloat(), r.y + sin(a).toFloat())
        docToScreen.mapPoints(p)
        val len = hypot(p[2] - p[0], p[3] - p[1])
        return floatArrayOf(p[0], p[1], (p[2] - p[0]) / len, (p[3] - p[1]) / len)
    }

    // Signed screen distance of (sx, sy) from the ruler's middle line.
    private fun rulerDist(r: Ruler, sx: Float, sy: Float): Float {
        val (cx, cy, ux, uy) = rulerOnScreen(r)
        return (sx - cx) * -uy + (sy - cy) * ux
    }

    // A translucent band across the screen with ticks along both edges; while held, its angle in the picture.
    private fun drawRuler(canvas: Canvas, r: Ruler) {
        val (cx, cy, ux, uy) = rulerOnScreen(r)
        val half = RULER_WIDTH_PX / 2
        // Drawn around the point of the line nearest the screen center, long enough to cross the whole screen.
        val mid = (width / 2f - cx) * ux + (height / 2f - cy) * uy
        val reach = hypot(width.toFloat(), height.toFloat())
        canvas.save()
        canvas.translate(cx, cy)
        canvas.rotate(Math.toDegrees(atan2(uy, ux).toDouble()).toFloat())
        canvas.drawRect(mid - reach, -half, mid + reach, half, rulerFill)
        canvas.drawLine(mid - reach, -half, mid + reach, -half, rulerLinePaint)
        canvas.drawLine(mid - reach, half, mid + reach, half, rulerLinePaint)
        val step = 24f
        for (k in ((mid - reach) / step).toInt()..((mid + reach) / step).toInt()) {
            val x = k * step
            val l = if (k % 5 == 0) 22f else 11f
            canvas.drawLine(x, -half, x, -half + l, rulerLinePaint)
            canvas.drawLine(x, half, x, half - l, rulerLinePaint)
        }
        if (rulerGrab) {
            // Counterclockwise from the picture's horizontal, 0..179.
            val deg = ((-r.deg).roundToInt() % 180 + 180) % 180
            canvas.drawText("$deg°", 0f, rulerText.textSize / 3, rulerText)
        }
        canvas.restore()
    }

    // Moves the ruler by a screen-space matrix (the fingers' move and turn).
    private fun moveRuler(r: Ruler, t: Matrix) = r.map(Matrix(docToScreen).apply {
        postConcat(t)
        postConcat(screenToDoc)
    })

    // Moves the ruler by a document-space matrix.
    private fun Ruler.map(m: Matrix) {
        val a = Math.toRadians(deg.toDouble())
        val p = floatArrayOf(x, y, x + cos(a).toFloat(), y + sin(a).toFloat())
        m.mapPoints(p)
        x = p[0]
        y = p[1]
        deg = Math.toDegrees(atan2(p[3] - p[1], p[2] - p[0]).toDouble()).toFloat()
    }

    // The ruler edge a stroke starting at screen point (sx, sy) runs along (the nearer one), or null if too far.
    // The stroke's middle runs on the edge.
    private fun rulerEdge(sx: Float, sy: Float): FloatArray? {
        val r = ruler ?: return null
        val (cx, cy, ux, uy) = rulerOnScreen(r)
        val d = (sx - cx) * -uy + (sy - cy) * ux
        val half = RULER_WIDTH_PX / 2
        if (abs(d) > half + RULER_REACH_PX) return null
        val side = if (d < 0) -half else half
        val p = floatArrayOf(cx - uy * side, cy + ux * side, cx - uy * side + ux, cy + ux * side + uy)
        screenToDoc.mapPoints(p)
        val len = hypot(p[2] - p[0], p[3] - p[1])
        return floatArrayOf(p[0], p[1], (p[2] - p[0]) / len, (p[3] - p[1]) / len)
    }

    // The selection shape being drawn right now, if any.
    private fun selectionOutline(): Path? {
        if (mode != Mode.SELECT) return null
        return when (selTool) {
            SelTool.RECT, SelTool.ELLIPSE -> if (!selDragging) null else selShapePath()
            SelTool.LASSO, SelTool.POLY -> selPts?.takeIf { it.isNotEmpty() }?.let { pts ->
                Path().apply {
                    moveTo(pts[0].x, pts[0].y)
                    for (p in pts) lineTo(p.x, p.y)
                }
            }
            else -> null
        }
    }

    private fun selShapePath() = Path().apply {
        val r = RectF(minOf(startX, selEndX), minOf(startY, selEndY), maxOf(startX, selEndX), maxOf(startY, selEndY))
        if (selTool == SelTool.ELLIPSE) addOval(r, Path.Direction.CW) else addRect(r, Path.Direction.CW)
    }

    // While the space bar is held, whatever touches the picture moves it.
    var spacePan = false

    // A stroke, fill or drag is under way: nothing may change the picture or the tool under it.
    val busy get() = pointerId != -1

    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Samsung One UI sends custom MotionEvent actions (211-214) when the S Pen side button is held while touching.
        val rawAction = e.actionMasked
        val samsungPenBtn = rawAction in 211..214
        val action = when (rawAction) {
            211 -> MotionEvent.ACTION_DOWN
            212 -> MotionEvent.ACTION_UP
            213 -> MotionEvent.ACTION_MOVE
            214 -> MotionEvent.ACTION_CANCEL
            else -> rawAction
        }
        // record() throws on an event stream it considers inconsistent; a missed prediction is harmless.
        runCatching { predictor.record(e) }
        if (action == MotionEvent.ACTION_DOWN) {
            viewAnim?.cancel()
            flashAnim?.cancel()
        }
        trackTap(e)
        // A pinch cancels a one-finger action that its first finger just started.
        if (twoFingers(e) && !activePen) release()
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val tool = e.getToolType(i)
                if (tool == MotionEvent.TOOL_TYPE_STYLUS || tool == MotionEvent.TOOL_TYPE_ERASER || samsungPenBtn) stylusSeen = true
                removeCallbacks(longPress)
                if (picking && pointerId == -1 && e.pointerCount == 1) {
                    toDoc(e.getX(i), e.getY(i))
                    pickAt(pt[0], pt[1])
                    return true
                }
                val oneFinger = tool == MotionEvent.TOOL_TYPE_FINGER && e.pointerCount == 1 && !samsungPenBtn
                if (oneFinger && !fingerDraws && fingerPick && mode == Mode.DRAW) {
                    toDoc(e.getX(i), e.getY(i))
                    lastX = pt[0]
                    lastY = pt[1]
                    postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                }
                // Any further pointer (second finger, pen) ends a one-finger pan.
                val held = spacePan && e.pointerCount == 1
                panId = if (held || (oneFinger && fingerDrag == FingerDrag.PAN)) e.getPointerId(i) else -1
                panX = e.getX(i)
                panY = e.getY(i)
                if (held) {
                    removeCallbacks(longPress)
                    return true
                }
                // Palm rejection: fingers that don't draw only navigate. AUTO: one finger draws until a pen was used.
                if (pointerId != -1 || (!samsungPenBtn && tool == MotionEvent.TOOL_TYPE_FINGER && (!fingerDraws || navIds != null))) return true
                finishReplay()
                requestUnbufferedDispatch(e)
                pointerId = e.getPointerId(i)
                activePen = samsungPenBtn || tool != MotionEvent.TOOL_TYPE_FINGER
                toDoc(e.getX(i), e.getY(i))
                when (mode) {
                    Mode.DRAW -> {
                        val sh = shapeEdit
                        val ss = shapeStroke
                        if (sh != null && ss != null) {
                            val zoom = docToScreen.mapRadius(1f)
                            val hit = nearestHandle(sh.handles(SHAPE_ROT_HANDLE_PX / zoom), e.getX(i), e.getY(i))
                            if (hit >= 0) {
                                shapeDrag = hit
                                invalidate()
                                return true
                            }
                            if (sh.contains(pt[0], pt[1], GRAB_PX / zoom)) {
                                shapeDrag = SHAPE_DRAG_MOVE
                                lastX = pt[0]
                                lastY = pt[1]
                                invalidate()
                                return true
                            }
                            // Tapped outside the shape: commit it and dismiss handles so the next stroke draws normally.
                            commitShape()
                            pointerId = -1
                            return true
                        }
                        val sideButton = samsungPenBtn || e.buttonState and SIDE_BUTTON_MASK != 0
                        if (activePen) {
                            removeCallbacks(clearSideButton)
                            setSideButtonHeld(sideButton)
                        }
                        if (sideButton && penButton == PenButton.PICK) {
                            pickAt(pt[0], pt[1])
                            pointerId = -1
                            return true
                        }
                        if (sideButton && penButton == PenButton.MENU) {
                            pointerId = -1
                            onQuickMenu(e.getX(i), e.getY(i))
                            return true
                        }
                        val erase = erasingActive || tool == MotionEvent.TOOL_TYPE_ERASER
                        val l = paintTarget()
                        startX = pt[0]
                        startY = pt[1]
                        // this.tool: the local `tool` here is the pointer's tool type.
                        val t = this.tool
                        when {
                            t == Tool.TEXT -> {
                                onText(startX, startY)
                                pointerId = -1
                            }
                            l.adjust != null -> pointerId = -1 // an adjustment layer has no pixels to paint on
                            t == Tool.LIQUIFY -> {
                                val op = Liquify(l, liquifyMode, size, liquifyStrength, selMask)
                                liquify = op
                                l.base // before the walker changes the bitmap
                                startLive(l.bitmap)
                                liquifyWalker = LiquifyWalker(l.bitmap, op.mode, op.radius, op.strength, op.mask, ::markLive)
                                liquifyAdd(pt[0], pt[1])
                            }
                            t == Tool.FILL -> {
                                // Refused (still computing, off the picture): the rest of this touch does nothing.
                                if (!startFill(e.getX(i), pt[0], pt[1], erase, l)) pointerId = -1
                            }
                            t.gradient -> preview = Gradient(l, t, startX, startY, startX, startY, color, erase, l.lockAlpha, selMask, if (erase) null else gradientSpec)
                            t.shape -> {
                                // A line that starts on or near the ruler runs along its edge, like a brush stroke.
                                if (t == Tool.LINE) {
                                    rulerLine = rulerEdge(e.getX(i), e.getY(i))
                                    alongRuler()
                                    startX = pt[0]
                                    startY = pt[1]
                                }
                                current = Stroke(
                                    l, color, size, strokeBrush().copy(smudge = 0f), erase, lockAlpha = l.lockAlpha, curves = curves, sym = currentSym(),
                                    fill = shapeFill && t != Tool.LINE, mask = selMask,
                                ).apply { points.addAll(shapePoints(t, startX, startY, startX, startY, 1f)) }
                            }
                            t == Tool.POLYGON -> polygonDown(e.getX(i), e.getY(i), l, erase)
                            // Only brush opacity and grain matter for a lasso fill; no smudge, which would stamp.
                            t == Tool.LASSO -> current = Stroke(
                                l, color, size, strokeBrush().copy(smudge = 0f), erase, lockAlpha = l.lockAlpha, curves = curves,
                                sym = currentSym(), fill = true, mask = selMask, outline = false,
                            ).apply { points.add(Point(startX, startY, 1f)) }
                            t == Tool.CLONE && !erase -> startClone(e, i, l)
                            else -> startBrush(e, i, l, erase)
                        }
                    }
                    Mode.SELECT -> selectDown(e.getX(i), e.getY(i))
                    Mode.TRANSFORM -> {
                        lastX = pt[0]
                        lastY = pt[1]
                        dragHandle = floating?.place?.let { grabHandle(it, e.getX(i), e.getY(i)) } ?: -1
                    }
                    Mode.GUIDE -> {
                        lastX = pt[0]
                        lastY = pt[1]
                        dragHandle = nearestHandle(guide?.pts, e.getX(i), e.getY(i))
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (tapMoved) removeCallbacks(longPress)
                val j = if (panId != -1 && e.pointerCount == 1) e.findPointerIndex(panId) else -1
                if (j >= 0) {
                    docToScreen.postTranslate(e.getX(j) - panX, e.getY(j) - panY)
                    panX = e.getX(j)
                    panY = e.getY(j)
                    matrixChanged()
                }
                val i = e.findPointerIndex(pointerId)
                if (i < 0) return true
                when (mode) {
                    Mode.DRAW -> when {
                        shapeDrag != -1 -> {
                            val sh = shapeEdit
                            if (sh != null) {
                                toDoc(e.getX(i), e.getY(i))
                                if (shapeDrag == SHAPE_DRAG_MOVE) {
                                    sh.moveBy(pt[0] - lastX, pt[1] - lastY)
                                    lastX = pt[0]
                                    lastY = pt[1]
                                } else {
                                    sh.dragHandle(shapeDrag, pt[0], pt[1])
                                }
                            }
                        }
                        tool == Tool.FILL || filling?.lifted == false -> fillMove(e.getX(i))
                        tool == Tool.LIQUIFY -> {
                            for (h in 0 until e.historySize) {
                                toDoc(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                                liquifyAdd(pt[0], pt[1])
                            }
                            toDoc(e.getX(i), e.getY(i))
                            liquifyAdd(pt[0], pt[1])
                            liveTiles?.update()
                        }
                        tool == Tool.LASSO -> {
                            for (h in 0 until e.historySize) lassoAdd(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                            lassoAdd(e.getX(i), e.getY(i))
                        }
                        tool.gradient -> {
                            toDoc(e.getX(i), e.getY(i))
                            preview = preview?.let { Gradient(it.layer, it.type, startX, startY, pt[0], pt[1], it.color, it.erase, it.lockAlpha, it.mask, it.stops) }
                        }
                        tool.shape -> {
                            toDoc(e.getX(i), e.getY(i))
                            alongRuler()
                            // With snapping on a guide: a line runs along the guide line nearest its direction, a
                            // rectangle or ellipse sits in a rectangle whose sides follow the guide.
                            val g = guide?.takeIf { snap && rulerLine == null }
                            val q = if (tool != Tool.LINE) g?.quad(startX, startY, pt[0], pt[1]) else null
                            if (tool == Tool.LINE) {
                                if (g != null) snapAlong(g, startX, startY)
                                else if (rulerLine == null && grid?.canSnap == true) snapOrtho(startX, startY)
                            }
                            current?.points?.apply {
                                clear()
                                addAll(if (q != null) quadPoints(tool, q, 1f) else shapePoints(tool, startX, startY, pt[0], pt[1], 1f))
                            }
                            if (tool == Tool.LINE) current?.let { taperLine(it) }
                        }
                        tool == Tool.POLYGON -> {
                            toDoc(e.getX(i), e.getY(i))
                            polyPts?.let { it[it.lastIndex] = polyCorner(it) }
                        }
                        else -> {
                            if (shaped) return true // the shape stays as recognized until the pen lifts
                            // Pen moved on: restart the hold-to-shape timer.
                            if (hypot(e.getX(i) - holdX, e.getY(i) - holdY) > slop) {
                                holdX = e.getX(i)
                                holdY = e.getY(i)
                                removeCallbacks(holdToShape)
                                postDelayed(holdToShape, SHAPE_HOLD_MS)
                            }
                            // The pen samples faster than the display refreshes: use the batched points too.
                            for (h in 0 until e.historySize) {
                                add(e.getHistoricalX(i, h), e.getHistoricalY(i, h), e.getHistoricalPressure(i, h), tiltOf(e, i, h), e.getHistoricalEventTime(h))
                            }
                            add(e.getX(i), e.getY(i), e.getPressure(i), tiltOf(e, i, -1), e.eventTime)
                            drawDirect()
                            val changed = current?.let { taperLine(it, drawing = true) } ?: 0
                            wetSent = minOf(wetSent, changed)
                            // The wet layer shows the stroke; redrawing this whole view per move is exactly the latency we skip.
                            if (wetActive) {
                                sendWet()
                                return true
                            }
                            growInk(changed)
                        }
                    }
                    Mode.SELECT -> {
                        toDoc(e.getX(i), e.getY(i))
                        when (selTool) {
                            SelTool.LASSO -> selPts?.add(Point(pt[0], pt[1], 0f))
                            SelTool.POLY -> selPts?.let { it[it.lastIndex] = Point(pt[0], pt[1], 0f) }
                            SelTool.RECT, SelTool.ELLIPSE -> {
                                selEndX = pt[0]
                                selEndY = pt[1]
                            }
                            else -> {}
                        }
                    }
                    Mode.TRANSFORM -> {
                        toDoc(e.getX(i), e.getY(i))
                        floating?.place?.let { if (dragHandle >= 0) it.moveHandle(dragHandle, pt[0] + grabX, pt[1] + grabY) else it.moveAll(pt[0] - lastX, pt[1] - lastY) }
                        lastX = pt[0]
                        lastY = pt[1]
                    }
                    Mode.GUIDE -> {
                        toDoc(e.getX(i), e.getY(i))
                        guide?.pts?.takeIf { dragHandle >= 0 }?.let {
                            it[2 * dragHandle] += pt[0] - lastX
                            it[2 * dragHandle + 1] += pt[1] - lastY
                        }
                        lastX = pt[0]
                        lastY = pt[1]
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                removeCallbacks(longPress)
                if (e.getPointerId(e.actionIndex) == panId) panId = -1
                if (sideButtonHeld && (e.pointerCount == 1 || isStylusEvent(e))) {
                    removeCallbacks(clearSideButton)
                    post(clearSideButton)
                }
                if (e.getPointerId(e.actionIndex) != pointerId) return true
                removeCallbacks(holdToShape)
                if (shapeDrag != -1) {
                    val sh = shapeEdit
                    val ss = shapeStroke
                    if (sh != null && ss != null) applyShapePoints(ss, sh)
                    shapeDrag = -1
                    pointerId = -1
                    invalidate()
                    return true
                }
                // FLAG_CANCELED: the system decided this pointer was a palm after all; release() drops the stroke.
                if (e.flags and MotionEvent.FLAG_CANCELED == 0) {
                    liquify?.let {
                        // Already applied to the layer while the pen moved; just record it.
                        history.add(it)
                        redoStack.clear()
                        checkpoint(it.layer)
                        onEdit()
                        liquify = null
                        liquifyWalker = null
                    }
                    fillUp()
                    preview?.let { if (hypot(it.x1 - it.x0, it.y1 - it.y0) > 2) push(it) }
                    current?.let { s ->
                        if (shaped && shapeEdit != null) {
                            // Keep the recognized shape live with anchor handles until the user taps elsewhere.
                            shapeStroke = s
                        } else {
                            // The ends are thin already, but only now it's clear whether this was a tap.
                            if (tool == Tool.BRUSH && !shaped) taperLine(s)
                            // A lasso needs an area; a tap is no step.
                            if (s.outline || s.points.size >= 3) finishStroke(s)
                        }
                    }
                    if (mode == Mode.SELECT) selectUp()
                    if (mode == Mode.GUIDE && dragHandle >= 0) onEdit() // the guide is saved with the picture
                }
                release()
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                panId = -1
                release()
                if (sideButtonHeld) {
                    removeCallbacks(clearSideButton)
                    post(clearSideButton)
                }
            }
        }
        invalidate()
        return true
    }

    // Two- and three-finger taps: undo and redo. Any pen contact, movement or long hold makes it no tap.
    private fun trackTap(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapStart = e.eventTime
                tapFingers = 0
                tapMoved = false
                tapDown.clear()
            }
            MotionEvent.ACTION_MOVE -> for (i in 0 until e.pointerCount) {
                val d = tapDown[e.getPointerId(i)] ?: continue
                if (hypot(e.getX(i) - d.x, e.getY(i) - d.y) > slop) tapMoved = true
            }
            MotionEvent.ACTION_CANCEL -> tapMoved = true
        }
        if (e.actionMasked == MotionEvent.ACTION_DOWN || e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            val i = e.actionIndex
            if (e.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) tapMoved = true
            tapDown[e.getPointerId(i)] = PointF(e.getX(i), e.getY(i))
            tapFingers = maxOf(tapFingers, e.pointerCount)
        }
        if (e.actionMasked != MotionEvent.ACTION_UP) return
        val tap = !tapMoved && e.eventTime - tapStart < TAP_MS
        // Twice with one finger, where a finger doesn't paint: the quick menu.
        val once = tap && tapFingers == 1 && doubleTapMenu && !fingerDraws && mode == Mode.DRAW && !picking
        if (once && tapStart - lastTapEnd < ViewConfiguration.getDoubleTapTimeout() && hypot(e.x - lastTapX, e.y - lastTapY) < GRAB_PX * 2) {
            lastTapEnd = 0L
            onQuickMenu(e.x, e.y)
            return
        }
        lastTapEnd = if (once) e.eventTime else 0L
        lastTapX = e.x
        lastTapY = e.y
        if (tapGestures && tap) {
            when (tapFingers) {
                2 -> undo()
                3 -> redo()
                else -> return
            }
            onChange()
        }
    }

    // Three-finger axis: past 3 slops, the direction that leads by ADJUST_LEAD; a diagonal drag waits until 8 slops,
    // then the larger one wins. A hand rarely starts straight, so until ADJUST_SWITCH_SLOPS a clear lead of the other
    // direction still switches (the first value goes back to where it started).
    private fun adjustAxis() {
        val ax = abs(adjDx)
        val ay = abs(adjDy)
        val dist = hypot(adjDx, adjDy)
        var lead = if (ay > ADJUST_LEAD * ax) 1 else if (ax > ADJUST_LEAD * ay) 2 else 0
        if (adjAxis == 0 && lead == 0 && dist > 8 * slop) lead = if (ay > ax) 1 else 2
        if (dist > 3 * slop && lead != 0 && lead != adjAxis && (adjAxis == 0 || dist < ADJUST_SWITCH_SLOPS * slop)) {
            if (adjAxis != 0) onAdjust(adjAxis, 0f)
            adjAxis = lead
        }
        if (adjAxis == 1) onAdjust(1, adjDy) else if (adjAxis == 2) onAdjust(2, adjDx)
    }

    // Two fingers: pan/zoom/rotate the view, or move/scale/rotate floating pixels in free transform.
    // Three fingers take over the whole touch (threeSeen) for onAdjust instead, so lifting them unevenly doesn't pan.
    // Blocked while a pen action runs, so a resting palm cannot move anything.
    private fun twoFingers(e: MotionEvent): Boolean {
        val f = (0 until e.pointerCount).filter { e.getToolType(it) == MotionEvent.TOOL_TYPE_FINGER }
        val a0 = e.actionMasked
        if (a0 == MotionEvent.ACTION_DOWN) threeSeen = false
        // The adjust gesture ends only with the touch. A finger that skips while the hand slides (or a palm as a
        // fourth) just pauses it; the next three fingers carry on where it was.
        if (threeSeen && (a0 == MotionEvent.ACTION_UP || a0 == MotionEvent.ACTION_CANCEL)) {
            if (adjAxis != 0) onAdjust(0, 0f)
            adjAxis = 0
        }
        if (f.size < 2 || a0 == MotionEvent.ACTION_CANCEL || (activePen && pointerId != -1)) {
            endNav()
            return false
        }
        if (f.size == 3 && !threeSeen) {
            threeSeen = true
            adjAxis = 0
            adjDx = 0f
            adjDy = 0f
            adjIds = null
        }
        if (threeSeen) {
            endNav()
            if (f.size != 3 || a0 == MotionEvent.ACTION_POINTER_UP) {
                adjIds = null
                return true
            }
            val cx = f.map { e.getX(it) }.average().toFloat()
            val cy = f.map { e.getY(it) }.average().toFloat()
            // Other fingers (or the same ids on new fingers, after a lift): their center differs, so measure from it.
            val ids = f.map { e.getPointerId(it) }
            if (ids != adjIds || a0 == MotionEvent.ACTION_POINTER_DOWN) {
                adjIds = ids
                adjX = cx - adjDx
                adjY = cy - adjDy
            }
            adjDx = cx - adjX
            adjDy = cy - adjY
            if (a0 == MotionEvent.ACTION_MOVE) adjustAxis()
            return true
        }
        // One of the two fingers lifts: the gesture ends here, so the other one doesn't move the view on its own.
        if (a0 == MotionEvent.ACTION_POINTER_UP && navIds?.contains(e.getPointerId(e.actionIndex)) == true) {
            endNav()
            return true
        }
        val (a, b) = f
        val ids = listOf(e.getPointerId(a), e.getPointerId(b))
        val fx = (e.getX(a) + e.getX(b)) / 2
        val fy = (e.getY(a) + e.getY(b)) / 2
        val dx = e.getX(b) - e.getX(a)
        val dy = e.getY(b) - e.getY(a)
        val span = hypot(dx, dy)
        val angle = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
        if (ids != navIds) {
            viewAnim?.cancel()
            val r = ruler
            rulerGrab = r != null && floating == null &&
                abs(rulerDist(r, e.getX(a), e.getY(a))) < RULER_WIDTH_PX / 2 + RULER_REACH_PX &&
                abs(rulerDist(r, e.getX(b), e.getY(b))) < RULER_WIDTH_PX / 2 + RULER_REACH_PX
            if (r != null && rulerGrab) {
                // Its point moves under the fingers (same line), so the angle shows there and it turns about them.
                val (cx, cy, ux, uy) = rulerOnScreen(r)
                val k = (fx - cx) * ux + (fy - cy) * uy
                val p = floatArrayOf(cx + ux * k, cy + uy * k).also { screenToDoc.mapPoints(it) }
                r.x = p[0]
                r.y = p[1]
                rulerRaw = r.deg
                tapMoved = true // letting go is no undo tap
            }
            navMoved = false
        }
        if (ids == navIds && lastSpan > 0) {
            val t = Matrix()
            t.setTranslate(fx - lastFx, fy - lastFy)
            var rot = angle - lastAngle
            if (rot > 180) rot -= 360 else if (rot < -180) rot += 360
            val place = floating?.place?.takeIf { it.kind == TransformKind.FREE }
            val held = ruler?.takeIf { rulerGrab }
            if (held != null) {
                // Moved and turned, not scaled. Turned from the unsnapped angle, then stuck to a step if close.
                t.postRotate(rot, fx, fy)
                held.deg = rulerRaw
                moveRuler(held, t)
                rulerRaw = held.deg
                val near = RULER_STEP_DEG * (held.deg / RULER_STEP_DEG).roundToInt()
                if (abs(held.deg - near) < RULER_SNAP_DEG) held.deg = near
            } else if (place != null) {
                t.postScale(span / lastSpan, span / lastSpan, fx, fy)
                t.postRotate(rot, fx, fy)
                // The gesture is in screen space, the placement matrix in document space.
                place.matrix.postConcat(docToScreen)
                place.matrix.postConcat(t)
                place.matrix.postConcat(screenToDoc)
                place.changed = true
            } else {
                val zoom = docToScreen.mapRadius(1f)
                var r = span / lastSpan
                if ((zoom >= MAX_ZOOM && r > 1) || (zoom <= MIN_ZOOM && r < 1)) r = r.pow(ZOOM_RUBBER)
                val s = (zoom * r).coerceIn(MIN_ZOOM / 2, MAX_ZOOM * 2) / zoom
                t.postScale(s, s, fx, fy)
                if (fingerRotate) t.postRotate(rot, fx, fy)
                docToScreen.postConcat(t)
                matrixChanged()
                navMoved = true
            }
            // onTouchEvent returns before its own invalidate() when no pen action runs.
            invalidate()
        }
        navIds = ids
        lastFx = fx
        lastFy = fy
        lastSpan = span
        lastAngle = angle
        return true
    }

    override fun onHoverEvent(e: MotionEvent): Boolean {
        val exit = e.actionMasked == MotionEvent.ACTION_HOVER_EXIT
        hovering = !exit
        toDoc(e.x, e.y)
        hoverX = pt[0]
        hoverY = pt[1]
        if (isStylusEvent(e)) {
            removeCallbacks(clearSideButton)
            val held = (e.buttonState and SIDE_BUTTON_MASK) != 0 || e.actionMasked in 211..214
            if (exit) {
                // Touching down while holding the button sends HOVER_EXIT right before ACTION_DOWN (or Samsung 211),
                // so wait one frame before clearing when the button was still held.
                if (!held) setSideButtonHeld(false) else post(clearSideButton)
            } else {
                setSideButtonHeld(held)
            }
        }
        invalidate()
        return true
    }

    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_BUTTON_RELEASE -> {
                if (isStylusEvent(e)) {
                    removeCallbacks(clearSideButton)
                    setSideButtonHeld((e.buttonState and SIDE_BUTTON_MASK) != 0)
                    invalidate()
                    return true
                }
            }
        }
        return super.onGenericMotionEvent(e)
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) {
            hovering = false
            spacePan = false
            removeCallbacks(clearSideButton)
            setSideButtonHeld(false)
        }
    }

    // --- Selection ---

    // The next pen touches draw a selection with this tool; when it is done, the view goes back to drawing.
    fun startSelect(t: SelTool) {
        commitSelection()
        selTool = t
        selPts = null
        mode = Mode.SELECT
        invalidate()
    }

    fun cancelSelect() {
        selPts = null
        if (mode == Mode.SELECT) mode = Mode.DRAW
        invalidate()
    }

    // What the pen paints on: the active layer, shown if it was hidden, or its mask while that is edited.
    private fun paintTarget(): Layer {
        val layer = layers[active].also { it.visible = true; it.group?.visible = true }
        return if (editMask) layer.mask ?: layer else layer
    }

    private fun selectDown(sx: Float, sy: Float) {
        when (selTool) {
            SelTool.LASSO -> selPts = arrayListOf(Point(pt[0], pt[1], 0f))
            SelTool.RECT, SelTool.ELLIPSE -> {
                startX = pt[0]
                startY = pt[1]
                selEndX = pt[0]
                selEndY = pt[1]
                selDragging = true
            }
            SelTool.POLY -> {
                val pts = selPts
                // Each touch places a corner; it follows the pen until the pen lifts.
                if (pts == null) {
                    selPts = arrayListOf(Point(pt[0], pt[1], 0f))
                } else {
                    // Touching the first corner closes the polygon (every point so far is a placed corner).
                    val first = floatArrayOf(pts[0].x, pts[0].y).also { docToScreen.mapPoints(it) }
                    if (pts.size >= 3 && hypot(first[0] - sx, first[1] - sy) < GRAB_PX) {
                        finishSelection(Masks.fromPath(docW, docH, polyPath(pts)))
                    } else {
                        pts.add(Point(pt[0], pt[1], 0f))
                    }
                }
            }
            SelTool.WAND -> floodLater(pt[0], pt[1], layers[active]) { r ->
                // Dropped if the selection tool was left meanwhile.
                if (mode == Mode.SELECT) finishSelection(Masks.place(docW, docH, r.first, r.second, r.third))
            }
            SelTool.RANGE -> {
                val (src, exported) = fillSource(layers[active])
                val m = Masks.colorRange(src, pt[0].toInt(), pt[1].toInt(), fillTolerance)
                if (exported) src.recycle()
                if (m != null) finishSelection(m)
            }
        }
    }

    private fun selectUp() {
        when (selTool) {
            SelTool.LASSO -> selPts?.takeIf { it.size >= 3 }?.let { finishSelection(Masks.fromPath(docW, docH, polyPath(it))) }
            SelTool.RECT, SelTool.ELLIPSE -> {
                selDragging = false
                if (hypot(selEndX - startX, selEndY - startY) > 2) finishSelection(Masks.fromPath(docW, docH, selShapePath()))
            }
            else -> {}
        }
    }

    private fun polyPath(pts: List<Point>) = Path().apply {
        moveTo(pts[0].x, pts[0].y)
        for (q in pts) lineTo(q.x, q.y)
        close()
    }

    // New area combined with the current selection (new, add, subtract, intersect). Selecting goes on until
    // cancelSelect(), so several areas can be added one after the other.
    private fun finishSelection(area: Bitmap) {
        select(Masks.combine(selMask, area, selCombine), "Auswahl (${selTool.label})")
        selPts = null
    }

    // Sets the selection as an undo step. Not an edit of the picture (the selection isn't saved), so no onEdit.
    private fun select(m: Bitmap?, label: String) {
        if (m == null && selMask == null) return
        history.add(Select(layers[active], selMask, m, label))
        redoStack.clear()
        selMask = m
    }

    fun selectAll() {
        commitSelection()
        select(Masks.full(docW, docH), "Alles auswählen")
    }

    fun deselect() {
        commitSelection()
        select(null, "Auswahl aufheben")
    }

    fun invertSelection() {
        commitSelection()
        select(Masks.invert(selMask ?: return), "Auswahl umkehren")
    }

    // A selection made from the current one (soft edge, grow, shrink) as an undo step.
    fun changeSelection(m: Bitmap, label: String) {
        commitSelection()
        select(m, label)
    }

    // What is painted on the active layer (its alpha) as a new area, combined like one drawn with a selection tool.
    fun selectLayer() {
        commitSelection()
        select(Masks.combine(selMask, layers[active].bitmap.extractAlpha(), selCombine), "Auswahl aus Ebene")
    }

    // The selected pixels as a new layer above the active one: copied from the active layer, cut out of it, or copied
    // from all visible layers (merged, without the paper). The selection stays.
    // ponytail: cutting is two undo steps (clear, then the new layer); one op for both if that bothers.
    fun selectionToLayer(cut: Boolean = false, merged: Boolean = false) {
        commitSelection()
        val m = selMask ?: return
        val full = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        Canvas(full).apply {
            if (merged) composite(this, live = false, withPaper = false) else drawBitmap(layers[active].bitmap, 0f, 0f, null)
            Masks.keepInside(this, m)
        }
        if (cut) clear()
        insertAbove(Layer("Auswahl ${++layerCount}", full, filled = true))
    }

    fun fillSelection() {
        commitSelection()
        val m = selMask ?: return
        val l = target()
        if (l.adjust != null) return
        push(Fill(l, m, 0, 0, color, false, l.lockAlpha))
    }

    // Selected pixels of the active layer (or the whole layer) to the clipboard. Returns them (the clipboard keeps
    // them, never recycled), so MainActivity can put them on Android's clipboard too; null = nothing to copy.
    fun copySelection(): Bitmap? {
        commitSelection()
        val l = layers[active]
        val m = selMask
        val r = (if (m != null) Masks.bounds(m) else Masks.contentBounds(l.bitmap)) ?: return null
        return Masks.lift(l.bitmap, m, r).also { clipboard = it to r }
    }

    fun cutSelection() = copySelection()?.also { clear() }

    // The active layer's pixels inside the selection (or all it has), cropped, for a brush tip or paper made from
    // them. Unlike copySelection it leaves the clipboard alone. null = nothing there.
    fun liftForShape(): Bitmap? {
        commitSelection()
        val l = layers[active]
        val m = selMask
        val r = (if (m != null) Masks.bounds(m) else Masks.contentBounds(l.bitmap)) ?: return null
        return Masks.lift(l.bitmap, m, r)
    }

    // The clipboard as a new layer above the active one, at the place it was copied from.
    fun paste() {
        commitSelection()
        val (b, r) = clipboard ?: return
        val full = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        Canvas(full).drawBitmap(b, r.left.toFloat(), r.top.toFloat(), null)
        val l = Layer("Eingefügt ${++layerCount}", full, filled = true)
        insertAbove(l)
    }

    // --- Image ---

    // Small copy for filter previews: the whole picture, or just the layer the filter would change.
    fun previewSource(whole: Boolean, maxW: Int): Bitmap {
        finishReplay()
        val src = if (whole) export() else target().bitmap
        val s = minOf(1f, maxW.toFloat() / docW)
        return Bitmap.createScaledBitmap(src, maxOf(1, (docW * s).toInt()), maxOf(1, (docH * s).toInt()), true)
            .also { if (whole) src.recycle() }
    }

    // The layer that painting and filters work on: the active layer, or its mask while the mask is edited.
    fun target(): Layer {
        val l = layers[active]
        return if (editMask) l.mask ?: l else l
    }

    // Computes the filter on a background thread, then records it. The caller keeps input blocked until done()
    // (a modal dialog), so the layer cannot change meanwhile. done(null) = applied, done(error) = nothing changed.
    // ponytail: only the first apply runs in the background; undo/redo replay still filters on the UI thread.
    fun applyFilter(kind: FilterKind, params: FloatArray, done: (Throwable?) -> Unit) {
        commitSelection()
        val l = target()
        if (l.adjust != null) return done(null)
        val op = Filter(l, kind, params.copyOf(), selMask)
        Thread {
            val r = runCatching { Filters.apply(l.bitmap, op.kind, op.params) }
            post {
                r.onSuccess {
                    op.result = it
                    push(op)
                }
                done(r.exceptionOrNull())
            }
        }.start()
    }

    // A color filter as its own layer above the active one: changes everything below it, can be edited or removed.
    fun addAdjustment(kind: FilterKind, params: FloatArray) {
        commitSelection()
        val l = Layer(kind.label, Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)).apply { adjust = Adjust(kind, params.copyOf()) }
        insertAbove(l)
    }

    // Mask and adjustment changes replace the layer with a new one (a Structure op), so undo puts the old one back.
    // An adjustment layer has no pixels, so the new one shares the (empty) bitmap and keeps its mask.
    fun setAdjust(l: Layer, params: FloatArray) {
        val a = l.adjust ?: return
        val i = layers.indexOf(l).takeIf { it >= 0 } ?: return
        val n = Layer(l.name, l.bitmap).copyProps(l).apply {
            adjust = Adjust(a.kind, params.copyOf())
            mask = l.mask
        }
        restructure(layers.toMutableList().apply { set(i, n) }, active)
    }

    // The active layer as a new layer with its current pixels as base (and the given mask), so the old one can
    // come back on undo untouched. A layer that is painted on must never share its bitmap with another; an
    // adjustment layer has no pixels of its own, so it reuses its empty bitmap.
    private fun withMask(l: Layer, mask: Layer?): Layer {
        if (l.adjust != null) return Layer(l.name, l.bitmap).copyProps(l).also { it.mask = mask }
        val px = l.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        return Layer(l.name, px, filled = true).copyProps(l).also {
            it.mask = mask
            it.text = textOf(l)
        }
    }

    // The text of a text layer where it sits now, or null if the layer is no (longer) text: any op on it other than
    // moving it as a whole (free transform without a selection) makes it pixels; undoing that op makes it text again.
    fun textOf(l: Layer): TextSpec? {
        val t = l.text ?: return null
        val m = Matrix(t.matrix)
        for (op in layerOps(l)) {
            if (op !is Transform || op.place.kind != TransformKind.FREE || op.mask != null) return null
            m.postConcat(op.place.matrix)
        }
        return t.copy(matrix = m)
    }

    // The topmost visible text layer under document point (x, y).
    fun textAt(x: Float, y: Float): Layer? = layers.asReversed().firstOrNull { l ->
        val t = textOf(l)?.takeIf { l.visible && l.group?.visible != false } ?: return@firstOrNull false
        val inv = Matrix()
        val p = floatArrayOf(x, y)
        t.matrix.invert(inv) && inv.mapPoints(p).let { p[0] in 0f..t.w.toFloat() && p[1] in 0f..t.h.toFloat() }
    }

    // Text layer l with new text (rendered as b by the caller, with t's size and margin; t.matrix is ignored): a new
    // layer in its place at the same spot, so undo brings the old text back.
    fun editText(l: Layer, t: TextSpec, b: Bitmap) {
        commitSelection()
        val old = textOf(l) ?: return
        val i = layers.indexOf(l).takeIf { it >= 0 } ?: return
        // The text's top-left (pad, pad) in the new bitmap goes where it was in the old one.
        val m = Matrix(old.matrix).apply { preTranslate((old.pad - t.pad).toFloat(), (old.pad - t.pad).toFloat()) }
        val full = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        Canvas(full).drawBitmap(b, m, bitmapPaint)
        val n = Layer(textName(t.text), full, filled = true).copyProps(l).also {
            it.mask = l.mask
            it.text = t.copy(matrix = m)
        }
        restructure(layers.toMutableList().apply { set(i, n) }, i)
    }

    // New mask for the active layer (normal or adjustment): everything shown, or only the selection. Then the mask is edited.
    fun addMask(fromSelection: Boolean) {
        commitSelection()
        val l = layers[active]
        if (l.mask != null) return
        val b = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        val sel = selMask
        if (fromSelection && sel != null) Canvas(b).drawBitmap(sel, 0f, 0f, Paint()) else b.eraseColor(Color.BLACK)
        val n = withMask(l, Layer("Maske", b, filled = true))
        editMask = true
        restructure(layers.toMutableList().apply { set(active, n) }, active)
        onChange()
    }

    fun deleteMask() {
        commitSelection()
        val l = layers[active]
        if (l.mask == null) return
        editMask = false
        restructure(layers.toMutableList().apply { set(active, withMask(l, null)) }, active)
        onChange()
    }

    // Bakes the mask into the pixels. Undoable: the layer is replaced by a new one.
    fun applyMask() {
        commitSelection()
        val l = layers[active]
        if (l.adjust != null) return
        val m = l.mask ?: return
        val b = l.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        Canvas(b).drawBitmap(m.bitmap, 0f, 0f, maskPaint)
        val n = Layer(l.name, b, filled = true).copyProps(l)
        editMask = false
        restructure(layers.toMutableList().apply { set(active, n) }, active)
    }

    // Crop, resize, extend and turn: one undo step each (Resize).
    fun cropToSelection(): Boolean {
        commitSelection()
        val r = selMask?.let { Masks.bounds(it) } ?: return false
        val m = Matrix().apply { setTranslate(-r.left.toFloat(), -r.top.toFloat()) }
        remap("Zuschneiden", r.width(), r.height(), m)
        return true
    }

    // The canvas grows or shrinks around the picture, whose pixels stay as they are. alignX, alignY: where the picture
    // lies in the new canvas, 0 = left or top, 0.5 = middle, 1 = right or bottom.
    fun extendCanvas(w: Int, h: Int, alignX: Float, alignY: Float) =
        remap("Leinwandgröße", w, h, Matrix().apply { setTranslate(((w - docW) * alignX).roundToInt().toFloat(), ((h - docH) * alignY).roundToInt().toFloat()) })

    // By 90°.
    fun turnCanvas(clockwise: Boolean) = remap("Drehen", docH, docW, Matrix().apply {
        setRotate(if (clockwise) 90f else -90f)
        if (clockwise) postTranslate(docH.toFloat(), 0f) else postTranslate(0f, docW.toFloat())
    }, effects = { it.turned(clockwise) })

    fun resizeCanvas(w: Int, h: Int) {
        val k = sqrt((w.toFloat() / docW) * (h.toFloat() / docH))
        remap("Größe ändern", w, h, Matrix().apply { setScale(w.toFloat() / docW, h.toFloat() / docH) }, k, { it.scale(k) }) {
            Bitmap.createScaledBitmap(it, w, h, true)
        }
    }

    // m: how document points move. pixels: a layer's pixels in the new size; as they are, moved by m, if not given.
    // Runs out of memory before anything is changed.
    private fun remap(
        label: String, w: Int, h: Int, m: Matrix, scale: Float = 1f, effects: (LayerEffects) -> LayerEffects = { it },
        pixels: (Bitmap) -> Bitmap = { b -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { Canvas(it).drawBitmap(b, m, null) } },
    ) {
        commitSelection()
        fun changed(b: Bitmap) = pixels(b).let { if (it !== b && it.isMutable) it else it.copy(Bitmap.Config.ARGB_8888, true) }
        val out = layers.map { l ->
            Layer(l.name, changed(l.bitmap), filled = true).copyProps(l).also { n ->
                n.reference = l.reference
                n.effects = l.effects?.let(effects)
                n.text = textOf(l)?.let { it.copy(matrix = Matrix(it.matrix).apply { postConcat(m) }) }
                l.mask?.let { n.mask = Layer(it.name, changed(it.bitmap), filled = true) }
            }
        }
        val groups = layers.map { it.group }
        val op = Resize(
            layers[active], Frame(docW, docH, layers.toList(), active, groups, selMask), Frame(w, h, out, active, groups, null), m, scale, label,
        )
        history.add(op)
        redoStack.clear()
        setFrame(op, after = true)
        onEdit()
    }

    private fun setFrame(op: Resize, after: Boolean) {
        val f = if (after) op.after else op.before
        val m = if (after) op.m else Matrix().also { op.m.invert(it) }
        val k = if (after) op.scale else 1 / op.scale
        viewAnim?.cancel()
        flashAnim?.cancel()
        cancelSelect()
        cloneSrc = null // points into the picture as it was
        cloneOffset = null
        cloneEnd = null
        polyPts = null
        clearStackCaches()
        clearEffectCaches()
        docW = f.w
        docH = f.h
        docRect.set(0f, 0f, f.w.toFloat(), f.h.toFloat())
        selMask = f.selMask
        guide = guide?.copy()?.also { m.mapPoints(it.pts) }
        ruler = ruler?.copy()?.also { it.map(m) }
        if (k != 1f) grid = grid?.scale(k)
        setLayers(f.layers, f.active, f.groups)
        fit()
    }

    // A picture (imported image, text) as a new layer above the active one with its top-left at (x, y), then in free
    // transform so it can be moved, scaled and rotated right away.
    // text: b is this text (its matrix is ignored), so the layer stays editable text.
    fun placeImage(b: Bitmap, x: Float, y: Float, name: String, text: TextSpec? = null) {
        commitSelection()
        val full = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        Canvas(full).drawBitmap(b, x, y, bitmapPaint)
        editMask = false
        insertAbove(Layer(name, full, filled = true).also {
            it.text = text?.copy(matrix = Matrix().apply { setTranslate(x, y) })
        })
        startTransform(TransformKind.FREE, whole = true)
    }

    // --- Guide ---

    fun startGuideEdit() {
        if (guide == null) return
        commitSelection()
        cancelSelect()
        mode = Mode.GUIDE
        invalidate()
    }

    fun endGuideEdit() {
        if (mode == Mode.GUIDE) mode = Mode.DRAW
        invalidate()
    }

    // --- Transform ---

    // Which layers a transform lifts: the active one, its whole group, or all layers (adjustment layers have no pixels).
    var transformScope = TransformScope.LAYER

    // Lifts the selected pixels of the active layer (or all of it) so they can be moved, distorted or warped; with
    // transformScope those of its group or of all layers, which then move as one.
    // whole: only the active layer, all of it even if there is a selection. only: these layers, whatever the scope.
    fun startTransform(kind: TransformKind, whole: Boolean = false, only: List<Layer>? = null) {
        commitSelection()
        cancelSelect()
        val a = layers[active]
        val ls = when {
            only != null -> only
            whole -> listOf(a)
            transformScope == TransformScope.GROUP && a.group != null -> layers.filter { it.group === a.group }
            transformScope == TransformScope.ALL -> layers.toList()
            else -> listOf(a)
        }.filter { it.adjust == null }
        val m = if (whole) null else selMask
        val r = (if (m != null) Masks.bounds(m) else ls.mapNotNull { Masks.contentBounds(it.bitmap) }.reduceOrNull { u, b -> u.apply { union(b) } }) ?: return
        floating = Floating(ls.map { it to Masks.lift(it.bitmap, m, r) }, m, Placement(kind, r))
        mode = Mode.TRANSFORM
        invalidate()
    }

    fun flipFloating(horizontal: Boolean) {
        floating?.place?.flip(horizontal)
        invalidate()
    }

    // Puts floating pixels down where they are; the selection moves along. Several layers: one Transform each,
    // undone together.
    fun commitSelection() {
        finishReplay()
        commitShape()
        val f = floating ?: return
        floating = null
        mode = Mode.DRAW
        if (f.place.changed) {
            val batch = if (f.lifted.size > 1) Any() else null
            for ((l, _) in f.lifted) push(Transform(l, f.mask, f.place.copy()).also { it.batch = batch })
            f.mask?.let { selMask = transformMask(it, f.place) }
        }
        f.recycle()
        invalidate()
    }

    private fun transformMask(m: Bitmap, place: Placement): Bitmap {
        val r = place.r
        val cropped = Bitmap.createBitmap(m, r.left, r.top, r.width(), r.height())
        return Bitmap.createBitmap(docW, docH, Bitmap.Config.ALPHA_8).also { place.draw(Canvas(it), cropped, bitmapPaint) }
    }

    // From the pen to the handle it grabbed, so the handle doesn't jump to the pen.
    private var grabX = 0f
    private var grabY = 0f

    // The transform handle the pen (at pt in the document) grabs, or -1 to move the pixels. On small ones the handles
    // lie close together: inside them they then only take a quarter of the shorter side, so the middle still moves.
    private fun grabHandle(p: Placement, sx: Float, sy: Float): Int {
        val zoom = docToScreen.mapRadius(1f)
        val h = p.handles(SHAPE_ROT_HANDLE_PX / zoom)
        val reach = if (!p.contains(pt[0], pt[1])) GRAB_PX else {
            minOf(GRAB_PX, minOf(hypot(h[2] - h[0], h[3] - h[1]), hypot(h[4] - h[2], h[5] - h[3])) * zoom / 4)
        }
        return nearestHandle(h, sx, sy, reach).also {
            if (it < 0) return@also
            grabX = h[2 * it] - pt[0]
            grabY = h[2 * it + 1] - pt[1]
        }
    }

    // Index of the point in h (x, y pairs in document coordinates) within reach of screen point (sx, sy), or -1.
    private fun nearestHandle(h: FloatArray?, sx: Float, sy: Float, reach: Float = GRAB_PX): Int {
        if (h == null) return -1
        val s = h.copyOf()
        docToScreen.mapPoints(s)
        var best = -1
        var bestD = reach
        for (k in s.indices step 2) {
            val d = hypot(s[k] - sx, s[k + 1] - sy)
            if (d < bestD) {
                bestD = d
                best = k / 2
            }
        }
        return best
    }

    // The picture's color at a document point, as seen (all visible layers on the paper).
    private fun pickAt(x: Float, y: Float) {
        color = docColor(x, y)
        eraser = false
        picking = false
        onChange()
    }

    // The picture's color (paper and all visible layers, opaque) at a document point, clamped to the picture.
    private fun docColor(x: Float, y: Float): Int {
        finishReplay()
        val b = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        Canvas(b).apply {
            translate(-x.coerceIn(0f, docW - 1f), -y.coerceIn(0f, docH - 1f))
            composite(this, live = false)
        }
        return (b.getPixel(0, 0) or 0xFF000000.toInt()).also { b.recycle() }
    }

    // The picture's color at a point in view coordinates, or null off the picture.
    fun colorAt(x: Float, y: Float): Int? {
        toDoc(x, y)
        if (pt[0] < 0 || pt[1] < 0 || pt[0] >= docW || pt[1] >= docH) return null
        return docColor(pt[0], pt[1])
    }

    // --- Layers ---

    fun addLayer() {
        val l = Layer("Ebene ${++layerCount}", Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888))
        if (layers.isEmpty()) {
            layers.add(l)
            active = 0
            invalidate()
            return
        }
        insertAbove(l)
    }

    fun deleteLayer() {
        if (layers.size < 2) return
        restructure(layers.toMutableList().apply { removeAt(active) }, minOf(active, layers.size - 2))
    }

    fun duplicateLayer() {
        commitSelection()
        val l = layers[active]
        val copy = Layer("${l.name} Kopie", l.bitmap.copy(Bitmap.Config.ARGB_8888, true), filled = true)
            .copyProps(l).also { it.text = textOf(l) }
        l.mask?.let { copy.mask = Layer(it.name, it.bitmap.copy(Bitmap.Config.ARGB_8888, true), filled = true) }
        insertAbove(copy)
    }

    // dir = +1 up, -1 down. At a group's edge the layer first leaves the group, next to a group it first joins it,
    // without changing place; so a group's layers always stay together.
    fun moveLayer(dir: Int) {
        val l = layers[active]
        val g = l.group
        val next = layers.getOrNull(active + dir)
        when {
            g != null && next?.group !== g -> regroup(l, null)
            next == null -> {}
            g == null && next.group != null -> regroup(l, next.group)
            else -> restructure(layers.toMutableList().apply { add(active + dir, removeAt(active)) }, active + dir)
        }
    }

    // Puts layers that lie together (bottom to top) right above the layer `below`, null = at the very bottom. group: the
    // group a single layer is in afterwards; the layers of a moved group stay in theirs.
    fun placeLayers(moved: List<Layer>, below: Layer?, group: Group?) {
        val rest = layers - moved.toSet()
        if (rest.size + moved.size != layers.size || (below != null && below !in rest)) return // changed meanwhile
        val at = if (below == null) 0 else rest.indexOf(below) + 1
        val list = rest.take(at) + moved + rest.drop(at)
        val groups = list.map { if (it in moved) group else it.group }
        if (list != layers.toList() || groups != layers.map { it.group }) restructure(list, list.indexOf(layers[active]), groups)
    }

    // The active layer is drawn into the one below, as it looks now. The result keeps the lower layer's name and settings.
    fun mergeDown() {
        if (active == 0) return
        commitSelection()
        val upper = layers[active]
        val lower = layers[active - 1]
        if (lower.adjust != null) return // nothing to merge into
        if (lower.group !== upper.group) return // only within one group (or outside groups)
        val ua = upper.adjust
        // An adjustment merged down is applied to the pixels below, respecting its opacity, blend mode, mask and clip.
        val merged = if (ua != null && upper.visible) {
            val filtered = Filters.apply(lower.bitmap, ua.kind, ua.params)
            if (upper.opacity == 1f && upper.blend == BlendMode.SRC_OVER && upper.mask == null && !upper.clip) {
                filtered
            } else {
                lower.bitmap.copy(Bitmap.Config.ARGB_8888, true).also { dst ->
                    Canvas(dst).apply {
                        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                            alpha = (upper.opacity * 255).toInt()
                            blendMode = upper.blend
                        }
                        saveLayer(null, p)
                        drawBitmap(filtered, 0f, 0f, null)
                        upper.mask?.let { drawBitmap(it.bitmap, 0f, 0f, maskPaint) }
                        if (upper.clip && !lower.clip) drawBitmap(lower.bitmap, 0f, 0f, maskPaint)
                        restore()
                    }
                    filtered.recycle()
                }
            }
        } else {
            lower.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        }
        if (ua == null && upper.visible) Canvas(merged).apply {
            val p = Paint(Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (upper.opacity * 255).toInt()
                blendMode = upper.blend
            }
            val um = upper.mask
            val ufx = upper.effects?.takeIf { it.active }
            if (ufx != null) {
                val src = if (um != null) upper.bitmap.copy(Bitmap.Config.ARGB_8888, true).also {
                    Canvas(it).drawBitmap(um.bitmap, 0f, 0f, maskPaint)
                } else upper.bitmap
                val baked = Effects.renderCpu(src, ufx)
                if (src !== upper.bitmap) src.recycle()
                if (upper.clip && !lower.clip) {
                    saveLayer(null, p)
                    drawBitmap(baked, 0f, 0f, null)
                    drawBitmap(lower.bitmap, 0f, 0f, maskPaint)
                    restore()
                } else {
                    drawBitmap(baked, 0f, 0f, p)
                }
                baked.recycle()
            } else if (upper.clip || um != null) {
                saveLayer(null, p)
                drawBitmap(upper.bitmap, 0f, 0f, null)
                um?.let { drawBitmap(it.bitmap, 0f, 0f, maskPaint) }
                if (upper.clip && !lower.clip) drawBitmap(lower.bitmap, 0f, 0f, maskPaint)
                restore()
            } else {
                drawBitmap(upper.bitmap, 0f, 0f, p)
            }
        }
        val l = Layer(lower.name, merged, filled = true).copyProps(lower).also { it.mask = lower.mask }
        restructure(layers.toMutableList().apply { set(active - 1, l); removeAt(active) }, active - 1)
    }

    // groups: each layer's group after the change (default: as the layers have it now; a new layer's is set before).
    private fun restructure(after: List<Layer>, activeAfter: Int, groups: List<Group?> = after.map { it.group }) {
        commitSelection()
        val op = Structure(layers[active], layers.toList(), after, active, activeAfter, layers.map { it.group }, groups)
        history.add(op)
        redoStack.clear()
        setLayers(op.after, activeAfter, groups)
        onEdit()
    }

    private fun setLayers(list: List<Layer>, a: Int, groups: List<Group?>) {
        layers.clear()
        layers.addAll(list)
        list.forEachIndexed { i, l -> l.group = groups[i] }
        active = a
        invalidate()
    }

    // A new layer goes right above the active one, into the active one's group.
    private fun insertAbove(l: Layer) {
        l.group = layers[active].group
        restructure(layers.toMutableList().apply { add(active + 1, l) }, active + 1)
    }

    // --- Groups ---

    private fun regroup(l: Layer, g: Group?) = restructure(layers.toList(), active, layers.map { if (it === l) g else it.group })

    private fun members(g: Group) = layers.indexOfFirst { it.group === g }..layers.indexOfLast { it.group === g }

    // The active layer in a new group of its own; more layers join it with "up"/"down" or are added into it.
    fun groupLayer() {
        val l = layers[active]
        if (l.group != null) return
        val n = layers.mapNotNull { it.group }.distinct().size
        regroup(l, Group("Gruppe ${n + 1}"))
    }

    // The active layer out of its group, placed right above it.
    fun leaveGroup() {
        val l = layers[active]
        val g = l.group ?: return
        val top = members(g).last
        val list = layers.toMutableList().apply { removeAt(active); add(top, l) }
        restructure(list, top, list.map { if (it === l) null else it.group })
    }

    // The group's layers stay where they are, without a group.
    fun ungroup(g: Group) = restructure(layers.toList(), active, layers.map { if (it.group === g) null else it.group })

    // The whole group past the layer (or group) above (dir = +1) or below (-1).
    fun moveGroup(g: Group, dir: Int) {
        val r = members(g)
        val n = layers.getOrNull(if (dir > 0) r.last + 1 else r.first - 1) ?: return
        val other = n.group?.let { members(it) } ?: layers.indexOf(n).let { it..it }
        val (lo, hi) = if (dir > 0) r to other else other to r
        val list = layers.subList(0, lo.first) + layers.slice(hi) + layers.slice(lo) + layers.subList(hi.last + 1, layers.size)
        restructure(list, list.indexOf(layers[active]))
    }

    fun deleteGroup(g: Group) {
        val r = members(g)
        if (r.first == 0 && r.last == layers.lastIndex) return // a picture keeps at least one layer
        val list = layers.filter { it.group !== g }
        restructure(list, (r.first - 1).coerceIn(0, list.lastIndex))
    }

    // The group composited on its own (also a "Hindurchwirken" one, whose effect on the layers below is lost), as one layer with the group's name, opacity, blend mode and visibility.
    fun mergeGroup(g: Group) {
        commitSelection()
        val r = members(g)
        val b = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        drawLayers(Canvas(b), layers.slice(r), live = false, g)
        val l = Layer(g.name, b, filled = true).apply {
            visible = g.visible
            opacity = g.opacity
            blend = g.blend
        }
        val list = layers.toMutableList().apply { subList(r.first, r.last + 1).clear(); add(r.first, l) }
        restructure(list, r.first)
    }

    // --- Several layers at once (picked in the panel) ---

    // The list without `gone`, and where in it something can go in place of the topmost of them: never into the middle
    // of a group.
    private fun without(gone: List<Layer>): Pair<List<Layer>, Int> {
        val top = layers.indexOfLast { it in gone }
        val rest = layers.filter { it !in gone }
        var at = layers.subList(0, top).count { it !in gone }
        while (at in 1 until rest.size && rest[at].group != null && rest[at - 1].group === rest[at].group) at++
        return rest to at
    }

    // Into one new group, at the place of the topmost.
    fun groupLayers(ls: List<Layer>) {
        val picked = layers.filter { it in ls }
        if (picked.isEmpty()) return
        val (rest, at) = without(picked)
        val g = Group("Gruppe ${layers.mapNotNull { it.group }.distinct().size + 1}")
        val list = rest.take(at) + picked + rest.drop(at)
        restructure(list, list.indexOf(layers[active]), list.map { if (it in picked) g else it.group })
    }

    // As they look together, without the layers between them, into one layer at the place of the topmost. It stays in
    // their group if they are all in the same one.
    fun mergeLayers(ls: List<Layer>) {
        commitSelection()
        val picked = layers.filter { it in ls }
        if (picked.size < 2) return
        val g = picked[0].group.takeIf { g -> picked.all { it.group === g } }
        val b = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        drawLayers(Canvas(b), picked, live = false, g, withPaper = false)
        val (rest, at) = if (g == null) without(picked) else {
            layers.filter { it !in picked } to layers.subList(0, layers.indexOf(picked.last())).count { it !in picked }
        }
        val l = Layer(picked[0].name, b, filled = true).also { it.group = g }
        val list = rest.take(at) + l + rest.drop(at)
        restructure(list, at)
    }

    // A picture keeps at least one layer.
    fun deleteLayers(ls: List<Layer>): Boolean {
        val rest = layers.filter { it !in ls }
        if (rest.isEmpty()) return false
        val below = layers.subList(0, active + 1).count { it !in ls }
        restructure(rest, (below - 1).coerceIn(0, rest.lastIndex))
        return true
    }

    // Hides them all, or shows them all if none is visible.
    fun toggleLayers(ls: List<Layer>) {
        val picked = layers.filter { it in ls }
        if (picked.isEmpty()) return
        val old = picked.map { it.visible }
        val show = old.none { it }
        setting(picked[0], (if (show) "Einblenden" else "Ausblenden") + " · ${picked.size} Ebenen", old, picked.map { show }) { v ->
            picked.forEachIndexed { i, l -> l.visible = v[i] }
        }
    }

    fun toggleVisible() {
        commitSelection()
        layers[active].visible = !layers[active].visible
        invalidate()
        onEdit()
    }

    // --- History ---

    // Changes a layer or group setting as one undo step (nothing if the value stays). The opacity slider shows its
    // value live and calls this once at the end with the value it started from.
    fun <T> setting(layer: Layer, label: String, old: T, new: T, set: (T) -> Unit) {
        if (old == new) return
        commitSelection()
        set(new)
        history.add(Setting(layer, label) { after -> set(if (after) new else old) })
        redoStack.clear()
        invalidate()
        onEdit()
    }

    // Undo, redo and jumps change the layer list and settings at once. The pixels follow on a thread when that takes long
    // (filters, liquify); until then the screen shows the layers as they were, and whatever reads or changes pixels
    // waits for it first (finishReplay, from commitSelection and where a touch starts to paint).
    private class Replay(val layers: Set<Layer>, val thread: Thread, val done: () -> Unit)
    private var replay: Replay? = null
    private val replayNote = Runnable { onNote("Wird berechnet…") }

    private fun replay(layers: Set<Layer>, slow: Boolean, work: () -> Unit, done: () -> Unit) {
        if (!slow) {
            work()
            done()
            return
        }
        lateinit var r: Replay
        r = Replay(layers, Thread {
            work()
            post { if (replay === r) finishReplay() }
        }, done)
        replay = r
        postDelayed(replayNote, FILL_NOTE_MS)
        r.thread.start()
    }

    fun finishReplay() {
        val r = replay ?: return
        r.thread.join()
        replay = null
        removeCallbacks(replayNote)
        r.done()
        invalidate()
    }

    // About how long drawing these ops again takes, in ms. Filters are timed with their result at hand, so they don't count.
    private fun replayMs(ops: List<Op>) = ops.sumOf { if (it is Filter || it is Liquify) SLOW_REPLAY_MS else it.renderMs.coerceAtLeast(0) }

    private fun rebuildAll(layers: Set<Layer>, done: () -> Unit) = replay(
        layers,
        slow = layers.sumOf { l -> layerOps(l).let { ops -> replayMs(ops.drop(checkpoints.lastOrNull { it.layer === l && it.n <= ops.size }?.n ?: 0)) } } >= SLOW_REPLAY_MS,
        work = { layers.forEach(::rebuild) },
        done = done,
    )

    // Draws these ops, which are in the history already, each with its layer's ops up to it.
    private fun redraw(ops: List<Pair<Op, List<Op>>>, done: () -> Unit) = replay(
        ops.map { it.first.layer }.toSet(),
        slow = replayMs(ops.map { it.first }) >= SLOW_REPLAY_MS,
        work = {
            for ((op, before) in ops) {
                saveUndoPatch(op)
                render(op.layer.canvas, op)
                checkpoint(op.layer, before)
            }
        },
        done = done,
    )

    // Undo while pixels float puts them back where they were.
    fun undo() {
        finishReplay()
        val f = floating
        if (f != null) {
            floating = null
            mode = Mode.DRAW
            f.recycle()
            invalidate()
            return
        }
        if (shapeStroke != null || shapeEdit != null) {
            shapeStroke = null
            shapeEdit = null
            shapeDrag = -1
            release()
            invalidate()
            onNote("Form verworfen")
            return
        }
        if (history.isEmpty()) return
        val batch = history.last().batch
        val touched = LinkedHashSet<Layer>()
        var op: Op
        do {
            op = history.removeAt(history.lastIndex)
            redoStack.add(op)
            if (undoState(op) && !restoreUndoPatch(op)) touched += op.layer
        } while (batch != null && history.lastOrNull()?.batch === batch)
        rebuildAll(touched) {
            invalidate()
            if (op !is Select) onEdit()
            onNote("Rückgängig: " + stepLabel(history.size))
        }
    }

    fun redo() {
        commitSelection()
        if (redoStack.isEmpty()) return
        val batch = redoStack.last().batch
        val ops = ArrayList<Pair<Op, List<Op>>>()
        var op: Op
        do {
            op = redoStack.removeAt(redoStack.lastIndex)
            history.add(op)
            if (redoState(op)) ops += op to layerOps(op.layer)
        } while (batch != null && redoStack.lastOrNull()?.batch === batch)
        redraw(ops) {
            invalidate()
            if (op !is Select) onEdit()
            onNote("Wiederholen: " + stepLabel(history.size - 1))
        }
    }

    // What undo and redo change besides layer pixels: the layer list, layer settings and the selection (a transform
    // moved the selection along). Returns whether the op's layer needs its pixels rebuilt or redrawn.
    private fun undoState(op: Op): Boolean = when (op) {
        is Structure -> { setLayers(op.before, op.activeBefore, op.groupsBefore); false }
        is Resize -> { setFrame(op, after = false); false }
        is Select -> { selMask = op.before; false }
        is Setting -> { op.set(false); invalidate(); false }
        is Transform -> { op.mask?.let { selMask = it }; true }
        else -> true
    }

    private fun redoState(op: Op): Boolean = when (op) {
        is Structure -> { setLayers(op.after, op.activeAfter, op.groupsAfter); false }
        is Resize -> { setFrame(op, after = true); false }
        is Select -> { selMask = op.after; false }
        is Setting -> { op.set(true); invalidate(); false }
        is Transform -> { op.mask?.let { selMask = transformMask(it, op.place) }; true }
        else -> true
    }

    // Undo steps for the history slider: position = number of done steps, size = done + undone.
    val historyPos get() = history.size
    val historySize get() = history.size + redoStack.size

    // Name of step i (0 = oldest), done or undone.
    fun stepLabel(i: Int): String {
        val op = if (i < history.size) history[i] else redoStack[redoStack.size - 1 - (i - history.size)]
        val what = when (op) {
            is Stroke -> when {
                op.erase -> "Radieren"
                op.clone != null -> "Klonstempel"
                op.brush.smudge > 0f -> "Wischen"
                !op.outline -> "Lasso-Füllen"
                op.fill -> "Gefüllte Form"
                else -> op.brush.name
            }
            is Clear -> "Leeren"
            is Transform -> "Transformieren"
            is Fill -> "Füllen"
            is Gradient -> "Verlauf"
            is Filter -> op.kind.label
            is Liquify -> "Verflüssigen"
            is Structure -> return "Ebenen geändert"
            is Resize -> return op.label
            is Select -> return op.label
            is Setting -> return op.label
        }
        return "$what · ${if (op.batch != null) "mehrere Ebenen" else op.layer.name}"
    }

    // Jumps to history position n: undoes or redoes as many steps as needed. Each touched layer is rebuilt
    // once at the end instead of once per step.
    // ponytail: counts ops, so it can stop inside a batch (part of a group transform); snap n to batch edges if that confuses.
    fun goTo(n: Int) {
        commitSelection()
        val touched = LinkedHashSet<Layer>()
        while (history.size > n) {
            val op = history.removeAt(history.lastIndex)
            redoStack.add(op)
            dropUndoPatch(op)
            if (undoState(op)) touched += op.layer
        }
        val ops = ArrayList<Pair<Op, List<Op>>>()
        while (history.size < n && redoStack.isNotEmpty()) {
            val op = redoStack.removeAt(redoStack.lastIndex)
            history.add(op)
            if (redoState(op)) ops += op to layerOps(op.layer)
        }
        val done = {
            invalidate()
            onEdit()
        }
        if (touched.isEmpty()) redraw(ops, done) else rebuildAll(touched, done) // back or forth, never both
    }

    // Clears the selection of the active layer (or its mask), or all of it. A history entry, so undo brings it back.
    fun clear() {
        commitSelection()
        val l = target()
        if (l.adjust != null) return
        push(Clear(l, selMask))
    }

    // withPaper = false: transparent where nothing is painted.
    fun export(withPaper: Boolean = true): Bitmap {
        commitSelection()
        return Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888).also { composite(Canvas(it), live = false, withPaper = withPaper) }
    }

    // Small picture as seen, for gallery thumbnails and timelapse frames. Unlike export() it leaves a floating
    // selection alone (it shows where it was lifted from).
    fun preview(maxSide: Int): Bitmap {
        finishReplay()
        val s = minOf(1f, maxSide.toFloat() / maxOf(docW, docH))
        return Bitmap.createBitmap(maxOf(1, (docW * s).toInt()), maxOf(1, (docH * s).toInt()), Bitmap.Config.ARGB_8888).also {
            Canvas(it).apply {
                scale(s, s)
                smallFrame = true
                try {
                    composite(this, live = false)
                } finally {
                    smallFrame = false
                }
            }
            // Small copies of layers that are gone (deleted, undone, another picture) go too.
            val keep = layers.flatMap { l -> listOfNotNull(l.bitmap, l.mask?.bitmap) }.toSet()
            smalls.keys.retainAll(keep)
        }
    }

    // PNGs of the layers (and masks) as last autosaved, by live bitmap: (generationId, bytes). UI thread only.
    private val savedPngs = HashMap<Bitmap, Pair<Int, ByteArray>>()

    fun rememberPng(b: Bitmap, gen: Int, png: ByteArray) {
        savedPngs[b] = gen to png
    }

    // Copies of all layers, safe to write on a background thread while drawing goes on. forSave: layers unchanged
    // since the last autosave are not copied but carry their PNG (Layer.png), so a save copies and encodes only what
    // changed (copying six screen-size layers took ~65 ms on the UI thread).
    fun snapshot(forSave: Boolean = false): Project {
        commitSelection()
        fun copy(l: Layer): Layer {
            val b = l.bitmap
            val gen = b.generationId
            val png = if (forSave) savedPngs[b]?.takeIf { it.first == gen }?.second else null
            return Layer(l.name, if (png != null) b else b.copy(Bitmap.Config.ARGB_8888, false)).also {
                it.source = b
                it.sourceGen = gen
                it.png = png
            }
        }
        val groups = HashMap<Group, Group>() // copies too, the panel changes the live ones
        val copies = layers.map { l ->
            copy(l).copyProps(l).also { n ->
                n.text = textOf(l)
                n.group = l.group?.let { groups.getOrPut(it) { it.copy() } }
                l.mask?.let { n.mask = copy(it) }
            }
        }
        if (forSave) savedPngs.keys.retainAll(layers.flatMap { l -> listOfNotNull(l.bitmap, l.mask?.bitmap) }.toSet())
        return Project(docW, docH, copies, active, layerCount, paper, guide?.copy(), ruler?.copy(), grid, reference?.copy())
    }

    // Starts over with one empty layer.
    fun newPicture(w: Int, h: Int, paper: Int) =
        load(Project(w, h, listOf(Layer("Ebene 1", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))), 0, 1, paper))

    // Replaces the picture. Undo history and selection start empty; loaded pixels are each layer's base.
    fun load(p: Project) {
        finishReplay()
        viewAnim?.cancel()
        flashAnim?.cancel()
        flash = null
        flashGlow = null
        floating?.recycle()
        floating = null
        shapeStroke = null
        shapeEdit = null
        shapeDrag = -1
        selPts = null
        cloneSrc = null // the source belongs to the old picture
        cloneOffset = null
        cloneEnd = null
        polyPts = null
        cancelFill()
        release()
        smalls.clear()
        savedPngs.clear()
        checkpoints.forEach { it.bitmap.recycle() }
        checkpoints.clear()
        clearUndoPatches()
        clearStackCaches()
        clearEffectCaches()
        gpu.clear()
        gpuStale.clear()
        history.clear()
        redoStack.clear()
        layers.clear()
        layers.addAll(p.layers)
        docW = p.w
        docH = p.h
        docRect.set(0f, 0f, p.w.toFloat(), p.h.toFloat())
        layerCount = p.layerCount
        paper = p.paper
        guide = p.guide
        grid = p.grid
        active = p.active
        editMask = false
        ruler = p.ruler
        reference = p.reference
        selMask = null
        mode = Mode.DRAW // also notifies onChange
        onReferenceChange(reference)
        fit()
    }

    private val fullCache = StackCache("full")
    private val belowCache = StackCache("below")
    private val aboveCache = StackCache("above")

    private fun clearStackCaches() {
        fullCache.clear()
        belowCache.clear()
        aboveCache.clear()
    }

    // Flattened GPU texture of a static slice of layers (all layers when idle, or below/above the active layer while
    // drawing off the wet path). Built on the GPU via RenderNode.setUseCompositingLayer, so UI animations, pan/zoom,
    // hover and lower-layer strokes don't re-composite every layer on every frame.
    private inner class StackCache(name: String) {
        private val node = RenderNode(name)
        private var key: List<Any?>? = null
        val active get() = key != null

        fun clear() {
            if (key != null) {
                key = null
                node.discardDisplayList()
                node.setUseCompositingLayer(false, null)
            }
        }

        // Draws `slice` into `canvas` via the cached GPU layer when it has at least two visible layers and all their
        // GPU copies are ready; returns false when it should be drawn directly instead.
        fun draw(canvas: Canvas, slice: List<Layer>, withPaper: Boolean): Boolean {
            if (docW > canvas.maximumBitmapWidth || docH > canvas.maximumBitmapHeight) {
                clear()
                return false
            }
            var visible = 0
            var ready = true
            val k = ArrayList<Any?>(slice.size * 10 + 3)
            k.add(docW); k.add(docH); k.add(if (withPaper) paper else 0)
            for (l in slice) {
                val g = l.group
                if (g != null && !g.visible) continue
                if (!l.visible) continue
                visible++
                val b = l.bitmap
                val m = l.mask?.bitmap
                if (l.adjust == null && gpu[b]?.first != b.generationId) ready = false
                if (m != null && gpu[m]?.first != m.generationId) ready = false
                k.add(l); k.add(b.generationId); k.add(l.opacity); k.add(l.blend); k.add(l.clip)
                k.add(m?.generationId ?: -1)
                k.add(l.adjust?.kind); k.add(l.adjust?.params?.contentHashCode() ?: 0)
                k.add(l.effects)
                k.add(g); if (g != null) { k.add(g.opacity); k.add(g.blend); k.add(g.passThrough) }
            }
            if (visible < 2 || !ready) {
                clear()
                return false
            }
            // Keep the slice's GPU copies alive across frames while the cache serves them.
            for (l in slice) {
                val g = l.group
                if ((g != null && !g.visible) || !l.visible) continue
                if (l.adjust == null) gpuUsed += l.bitmap
                l.mask?.bitmap?.let { gpuUsed += it }
            }
            if (k != key || !node.hasDisplayList()) {
                key = k
                node.setPosition(0, 0, docW, docH)
                node.setUseCompositingLayer(true, null)
                val c = node.beginRecording(docW, docH)
                try {
                    drawLayers(c, slice, live = false, g = null, withPaper = withPaper)
                } finally {
                    node.endRecording()
                }
            }
            canvas.drawRenderNode(node)
            return true
        }
    }

    // Per-layer GPU cache for non-destructive layer effects (drop shadow, outline, outer glow).
    // Flattens the layer + mask + effects into one GPU compositing RenderNode keyed by generationId and effects,
    // so pan/zoom, UI animations, and strokes on other layers draw 1 GPU texture instead of re-running shaders.
    private inner class EffectCache {
        private val node = RenderNode("layerFx")
        private var key: List<Any?>? = null

        fun clear() {
            if (key != null) {
                key = null
                node.discardDisplayList()
                node.setUseCompositingLayer(false, null)
            }
        }

        fun draw(canvas: Canvas, l: Layer, fx: LayerEffects): Boolean {
            if (docW > canvas.maximumBitmapWidth || docH > canvas.maximumBitmapHeight) {
                clear()
                return false
            }
            val b = l.bitmap
            val m = l.mask?.bitmap
            if (gpu[b]?.first != b.generationId || (m != null && gpu[m]?.first != m.generationId)) {
                clear()
                return false
            }
            gpuUsed += b
            if (m != null) gpuUsed += m
            val k = listOf<Any?>(docW, docH, b.generationId, m?.generationId ?: -1, fx)
            if (k != key || !node.hasDisplayList()) {
                key = k
                node.setPosition(0, 0, docW, docH)
                node.setUseCompositingLayer(true, null)
                val c = node.beginRecording(docW, docH)
                try {
                    val srcNode = RenderNode("fxSrc").apply {
                        setPosition(0, 0, docW, docH)
                        setUseCompositingLayer(true, null)
                    }
                    val sc = srcNode.beginRecording(docW, docH)
                    try {
                        drawPixels(sc, b, bitmapPaint)
                        if (m != null) drawPixels(sc, m, maskPaint)
                    } finally {
                        srcNode.endRecording()
                    }
                    recordGpuEffects(c, srcNode, fx)
                } finally {
                    node.endRecording()
                }
            }
            canvas.drawRenderNode(node)
            return true
        }
    }

    private class CpuEffectCache(val key: List<Any?>, val bitmap: Bitmap)
    private val effectCaches = java.util.WeakHashMap<Layer, EffectCache>()
    private val cpuEffectCaches = java.util.WeakHashMap<Layer, CpuEffectCache>()
    private val gpuStrokeEffects = java.util.WeakHashMap<LayerStroke, Pair<Long, RenderEffect>>()
    private val gpuTintBlurEffects = java.util.WeakHashMap<Any, RenderEffect>()

    private fun clearEffectCaches() {
        effectCaches.values.forEach { it.clear() }
        effectCaches.clear()
        cpuEffectCaches.clear()
        gpuStrokeEffects.clear()
        gpuTintBlurEffects.clear()
    }

    private fun cachedStrokeEffect(st: LayerStroke): RenderEffect? {
        val dim = (docW.toLong() shl 32) or (docH.toLong() and 0xFFFFFFFFL)
        gpuStrokeEffects[st]?.takeIf { it.first == dim }?.let { return it.second }
        val fx = Effects.strokeEffect(st, docW, docH) ?: return null
        gpuStrokeEffects[st] = dim to fx
        return fx
    }

    private fun cachedTintBlurEffect(keyObj: Any, color: Int, blur: Float): RenderEffect? {
        gpuTintBlurEffects[keyObj]?.let { return it }
        val fx = Effects.tintBlurEffect(color, blur) ?: return null
        gpuTintBlurEffects[keyObj] = fx
        return fx
    }

    // Draws drop shadow, outer glow, outline, and finally `srcNode` onto hardware canvas `c`.
    private fun recordGpuEffects(c: Canvas, srcNode: RenderNode, fx: LayerEffects) {
        if (fx.shadow.enabled && fx.shadow.opacity > 0f) {
            cachedTintBlurEffect(fx.shadow, fx.shadow.color, fx.shadow.blur)?.let { eff ->
                val n = RenderNode("shadow").apply {
                    setPosition(0, 0, docW, docH)
                    setRenderEffect(eff)
                    alpha = fx.shadow.opacity.coerceIn(0f, 1f)
                }
                val nc = n.beginRecording(docW, docH)
                try {
                    nc.translate(fx.shadow.offsetX, fx.shadow.offsetY)
                    nc.drawRenderNode(srcNode)
                } finally {
                    n.endRecording()
                }
                c.drawRenderNode(n)
            }
        }
        if (fx.glow.enabled && fx.glow.opacity > 0f) {
            cachedTintBlurEffect(fx.glow, fx.glow.color, fx.glow.blur)?.let { eff ->
                val n = RenderNode("glow").apply {
                    setPosition(0, 0, docW, docH)
                    setRenderEffect(eff)
                    alpha = fx.glow.opacity.coerceIn(0f, 1f)
                }
                val nc = n.beginRecording(docW, docH)
                try {
                    nc.drawRenderNode(srcNode)
                } finally {
                    n.endRecording()
                }
                c.drawRenderNode(n)
            }
        }
        if (fx.stroke.enabled && fx.stroke.opacity > 0f) {
            cachedStrokeEffect(fx.stroke)?.let { eff ->
                val n = RenderNode("stroke").apply {
                    setPosition(0, 0, docW, docH)
                    setRenderEffect(eff)
                }
                val nc = n.beginRecording(docW, docH)
                try {
                    nc.drawRenderNode(srcNode)
                } finally {
                    n.endRecording()
                }
                c.drawRenderNode(n)
            }
        }
        c.drawRenderNode(srcNode)
    }

    // Whether `slice` (top-level layers above the active range) can be flattened into one SRC_OVER texture without
    // changing how blend modes or adjustment layers interact with the layers below.
    // `slice` always starts on an unclipped boundary, so clipped layers/adjustments inside it only affect their own base.
    private fun canCacheAbove(slice: List<Layer>): Boolean {
        var i = 0
        while (i < slice.size) {
            val l = slice[i]
            val lg = l.group
            if (lg != null) {
                val end = groupEnd(slice, i)
                if (lg.visible) {
                    if (lg.blend != BlendMode.SRC_OVER) return false
                    if (!isolated(slice, i) && slice.subList(i, end).any { it.visible && (it.adjust != null || it.blend != BlendMode.SRC_OVER) }) return false
                }
                i = end
                continue
            }
            if (l.visible && !l.clip && (l.adjust != null || l.blend != BlendMode.SRC_OVER)) return false
            i++
        }
        return true
    }

    // Screen composite with GPU stack caching: one texture when idle (pan/zoom, hover, UI animations), or at most
    // below + active + above when painting/erasing off the wet path on a multi-layer picture.
    private fun compositeScreen(canvas: Canvas) {
        if (floating != null || layers.size < 2) {
            clearStackCaches()
            composite(canvas, live = true)
            return
        }
        val cur = liveOp
        val liveLayer = when {
            liquify != null -> liquify!!.layer
            direct != null -> current?.layer
            cur != null -> layers.firstOrNull { it === cur.layer || it.mask === cur.layer }
            else -> null
        }
        // Split around the live stroke's layer (or active layer while idle) so below/above stay warm across strokes,
        // pen-ups, pan/zoom, hover and UI animations without rebuilding on every stroke.
        val splitTarget = liveLayer ?: layers.getOrNull(active)
        val idx = if (splitTarget != null) layers.indexOf(splitTarget) else -1
        if (idx < 0) {
            clearStackCaches()
            composite(canvas, live = true)
            return
        }
        // [midStart, midEnd): a clean top-level part (whole group, clipping base with everything clipped to it).
        val span = clipSpan(layers, idx)
        val midStart = span.first
        val midEnd = span.last + 1
        // A visible unclipped top-level adjustment layer at or above midStart wraps everything below it: cache the
        // whole picture while idle, or draw uncached while painting live. Clipped adjustments stay inside their group.
        for (i in midStart until layers.size) {
            val l = layers[i]
            if (l.adjust != null && l.shownIn(null) && !isolated(layers, i) && !isClippedAdjust(layers, i)) {
                belowCache.clear()
                aboveCache.clear()
                if (liveLayer != null || !fullCache.draw(canvas, layers, withPaper = true)) composite(canvas, live = true)
                return
            }
        }
        fullCache.clear()
        val below = layers.subList(0, midStart)
        if (!belowCache.draw(canvas, below, withPaper = true)) {
            drawLayers(canvas, below, live = false, g = null, withPaper = true)
        }
        drawLayers(canvas, layers.subList(midStart, midEnd), live = true, g = null, withPaper = false)
        val above = layers.subList(midEnd, layers.size)
        if (above.isNotEmpty()) {
            if (!canCacheAbove(above) || !aboveCache.draw(canvas, above, withPaper = false)) {
                aboveCache.clear()
                drawLayers(canvas, above, live = false, g = null, withPaper = false)
            }
        } else {
            aboveCache.clear()
        }
    }

    // Paper, then every visible layer with its opacity, blend mode, clipping, mask and effects.
    // live = also the stroke or gradient in progress and floating pixels.
    // Adjustment layers: unclipped ones open up front (topmost outermost) and close where they sit, applying to paper
    // and everything below; clipped ones wrap only their clipping group.
    // Groups: each is drawn into an offscreen layer with the group's opacity and blend mode, so blend modes,
    // clipping and adjustments inside a group only reach the group's own layers. The layers of a "Hindurchwirken" group
    // (not isolated()) are drawn like layers outside groups; only clipping still stays inside the group.
    private fun composite(canvas: Canvas, live: Boolean, withPaper: Boolean = true) = drawLayers(canvas, layers, live, null, withPaper)

    // What a clipping mask clips to: a pixel layer, or all layers of a group.
    private class ClipBase(val layers: List<Layer>, val group: Group?, val visible: Boolean)

    // Keeps only what lies inside the base, in the offscreen layer just being drawn. A group's shape is what its layers
    // make together, without the group's own opacity (a layer's own opacity doesn't count either).
    private fun clipToBase(canvas: Canvas, base: ClipBase, live: Boolean) {
        if (base.group != null) {
            canvas.saveLayer(docRect, maskPaint)
            drawLayers(canvas, base.layers, live, base.group)
            canvas.restore()
            return
        }
        val l = base.layers[0]
        drawPixels(canvas, l.bitmap, maskPaint)
        l.mask?.let { drawPixels(canvas, it.bitmap, maskPaint) }
    }

    // Draws a single pixel layer (with optional floating selection, live stroke, mask, clipTo, and layer effects).
    private fun drawSingleLayer(
        canvas: Canvas, l: Layer, opacity: Float, clipTo: ClipBase?, cur: Op?, live: Boolean, blendOverride: BlendMode? = null,
    ) {
        val m = l.mask
        val fx = l.effects?.takeIf { it.active }
        val liveOp = cur?.takeIf { live && (it.layer === l || (m != null && it.layer === m)) }
        val fl = floating?.takeIf { live && it.of(l) != null }
        val blend = blendOverride ?: l.blend
        layerPaint.alpha = (opacity * 255).toInt()
        layerPaint.blendMode = blend
        if (fx != null) {
            drawLayerWithEffects(canvas, l, opacity, fx, liveOp, fl, clipTo, live, blend)
            return
        }
        if (liveOp == null && fl == null && clipTo == null && m == null) {
            drawPixels(canvas, l.bitmap, layerPaint)
            return
        }
        // Offscreen layer: the eraser cuts only into this layer, and opacity/blend apply to the result.
        canvas.saveLayer(docRect, layerPaint)
        drawLayerContent(canvas, l, m, liveOp, fl)
        clipTo?.let { clipToBase(canvas, it, live) }
        canvas.restore()
    }

    // Draws a layer's pixels + floating selection + live stroke + mask (without opacity/blend/clipping).
    private fun drawLayerContent(canvas: Canvas, l: Layer, m: Layer?, liveOp: Op?, fl: Floating?) {
        drawPixels(canvas, l.bitmap, bitmapPaint)
        if (fl != null) {
            if (fl.mask != null) {
                canvas.drawBitmap(fl.mask, 0f, 0f, dstOutPaint)
            } else {
                canvas.save()
                canvas.clipRect(fl.place.r)
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                canvas.restore()
            }
            fl.place.draw(canvas, fl.of(l)!!, bitmapPaint)
        }
        if (liveOp != null && liveOp.layer === l) render(canvas, liveOp, ink)
        if (m != null) {
            if (liveOp != null && liveOp.layer === m) {
                canvas.saveLayer(docRect, maskPaint)
                drawPixels(canvas, m.bitmap, bitmapPaint)
                render(canvas, liveOp, ink)
                canvas.restore()
            } else {
                drawPixels(canvas, m.bitmap, maskPaint)
            }
        }
    }

    // Draws a layer with non-destructive effects: cached GPU RenderNode on screen, or CPU renderer for export/previews/API < 31/33.
    private fun drawLayerWithEffects(
        canvas: Canvas, l: Layer, opacity: Float, fx: LayerEffects, liveOp: Op?, fl: Floating?, clipTo: ClipBase?, live: Boolean, blend: BlendMode,
    ) {
        val m = l.mask
        val needLayer = opacity < 1f || blend != BlendMode.SRC_OVER || clipTo != null
        if (canvas.isHardwareAccelerated && hwFrame && Effects.canUseGpu(fx)) {
            if (needLayer) canvas.saveLayer(docRect, layerPaint)
            val cache = effectCaches.getOrPut(l) { EffectCache() }
            if (liveOp != null || fl != null || !cache.draw(canvas, l, fx)) {
                val srcNode = RenderNode("fxSrcLive").apply {
                    setPosition(0, 0, docW, docH)
                    setUseCompositingLayer(true, null)
                }
                val sc = srcNode.beginRecording(docW, docH)
                try {
                    drawLayerContent(sc, l, m, liveOp, fl)
                } finally {
                    srcNode.endRecording()
                }
                recordGpuEffects(canvas, srcNode, fx)
            }
            clipTo?.let { clipToBase(canvas, it, live) }
            if (needLayer) canvas.restore()
            return
        }
        // Software / older API path: render at preview scale when smallFrame, cache static frames in cpuEffectCaches.
        val k = if (smallFrame) minOf(1f, SMALL_SIDE.toFloat() / maxOf(docW, docH)) else 1f
        val staticKey = if (liveOp == null && fl == null) {
            listOf<Any?>(k, docW, docH, l.bitmap.generationId, m?.bitmap?.generationId ?: -1, fx)
        } else null
        val kept = if (staticKey != null) cpuEffectCaches[l]?.takeIf { it.key == staticKey }?.bitmap else null
        val rendered = kept ?: run {
            val bw = maxOf(1, (docW * k).roundToInt())
            val bh = maxOf(1, (docH * k).roundToInt())
            val src = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val wasHw = hwFrame
            hwFrame = false
            try {
                Canvas(src).apply {
                    scale(bw.toFloat() / docW, bh.toFloat() / docH)
                    drawLayerContent(this, l, m, liveOp, fl)
                }
            } finally {
                hwFrame = wasHw
            }
            val out = Effects.renderCpu(src, fx, k)
            src.recycle()
            if (staticKey != null) cpuEffectCaches[l] = CpuEffectCache(staticKey, out)
            out
        }
        if (needLayer) {
            canvas.saveLayer(docRect, layerPaint)
            canvas.drawBitmap(if (staticKey != null && hwFrame) shown(rendered) else rendered, null, docRect, bitmapPaint)
            clipTo?.let { clipToBase(canvas, it, live) }
            canvas.restore()
        } else {
            canvas.drawBitmap(if (staticKey != null && hwFrame) shown(rendered) else rendered, null, docRect, layerPaint)
        }
        if (staticKey == null) rendered.recycle()
    }

    // The layers of one level: the whole list (g = null, on the paper) or the layers of group g.
    private fun drawLayers(target: Canvas, list: List<Layer>, live: Boolean, g: Group?, withPaper: Boolean = true) {
        // Where drawing goes now: an open adjustment may draw what lies below it somewhere else first.
        var canvas = target
        val cur = liveOp
        val closes = ArrayList<() -> Canvas>()
        for (i in list.indices.reversed()) {
            val a = list[i]
            if (a.adjust != null && a.shownIn(g) && (a.group === g || !isolated(list, i)) && !isClippedAdjust(list, i)) {
                val (inner, close) = openAdjust(canvas, a, list, g, live, withPaper, clipBase = null, cur = cur)
                closes += close
                canvas = inner
            }
        }
        if (g == null && withPaper) canvas.drawColor(paper)
        var base: ClipBase? = null // bottom layer (or group) of the current clipping group
        var baseGroup: Group? = null // the group whose layers can clip to it
        var i = 0
        while (i < list.size) {
            val l = list[i]
            val alone = l.group !== g && isolated(list, i) // a group composited on its own, drawn as one piece
            val end = if (alone) groupEnd(list, i) else i + 1
            if (!alone && l.adjust != null) {
                if (l.shownIn(g)) canvas = closes.removeAt(closes.lastIndex)()
                i = end
                continue
            }
            if (alone || !l.clip) {
                val b = ClipBase(list.subList(i, end), l.group.takeIf { alone }, if (alone) l.group!!.visible else l.shownIn(g))
                base = b
                baseGroup = if (alone) g else l.group
                // Any visible clipped adjustment layer above this base?
                var clipEnd = end
                var hasClippedAdjust = false
                while (clipEnd < list.size && list[clipEnd].group === baseGroup && list[clipEnd].clip) {
                    if (list[clipEnd].adjust != null && list[clipEnd].shownIn(g)) hasClippedAdjust = true
                    clipEnd++
                }
                fun drawBase(c: Canvas, blend: BlendMode?) {
                    if (b.group == null) return drawSingleLayer(c, l, l.opacityIn(g), clipTo = null, cur = cur, live = live, blendOverride = blend)
                    c.saveLayer(docRect, Paint().apply { alpha = (b.group.opacity * 255).toInt(); blendMode = blend ?: b.group.blend })
                    drawLayers(c, b.layers, live, b.group)
                    c.restore()
                }
                if (hasClippedAdjust) {
                    if (b.visible) {
                        // Composite the whole clipping group into its own offscreen layer so clipped adjustments
                        // affect only this base and its clipped layers, not the paper or layers below.
                        canvas.saveLayer(docRect, Paint().apply { blendMode = b.group?.blend ?: l.blend })
                        val slice = list.subList(i, clipEnd)
                        var gc = canvas
                        val clipCloses = ArrayList<() -> Canvas>()
                        for (k in slice.indices.reversed()) {
                            val ca = slice[k]
                            if (k >= end - i && ca.adjust != null && ca.shownIn(g)) {
                                val (inner, close) = openAdjust(gc, ca, slice, g, live, withPaper = false, clipBase = b, cur = cur)
                                clipCloses += close
                                gc = inner
                            }
                        }
                        drawBase(gc, BlendMode.SRC_OVER)
                        for (k in end - i until slice.size) {
                            val cl = slice[k]
                            if (!cl.shownIn(g)) continue
                            if (cl.adjust != null) gc = clipCloses.removeAt(clipCloses.lastIndex)()
                            else drawSingleLayer(gc, cl, cl.opacityIn(g), clipTo = b, cur = cur, live = live)
                        }
                        canvas.restore()
                    }
                    i = clipEnd
                    continue
                }
                if (b.visible) drawBase(canvas, null)
            } else {
                val clipTo = base.takeIf { baseGroup === l.group }
                if (l.shownIn(g) && clipTo?.visible != false) drawSingleLayer(canvas, l, l.opacityIn(g), clipTo = clipTo, cur = cur, live = live)
            }
            i = end
        }
    }

    // Applies an adjustment layer's mask (including live mask stroke) and optional clipping base inside an open saveLayer.
    private fun applyAdjustMasks(canvas: Canvas, a: Layer, clipBase: ClipBase?, liveMaskOp: Op?, live: Boolean) {
        val m = a.mask
        if (m != null) {
            if (liveMaskOp != null) {
                canvas.saveLayer(docRect, maskPaint)
                drawPixels(canvas, m.bitmap, bitmapPaint)
                render(canvas, liveMaskOp, ink)
                canvas.restore()
            } else {
                drawPixels(canvas, m.bitmap, maskPaint)
            }
        }
        clipBase?.let { clipToBase(canvas, it, live) }
    }

    // An adjustment layer's effect on what lies below it: opened before that is drawn, closed (the returned function,
    // which gives back the parent canvas) where the adjustment layer sits.
    // Fast path (opacity = 1, SRC_OVER, no mask, not clipped): applies directly with zero extra pass.
    // Composited path (opacity < 1, blend != SRC_OVER, mask or clip): records what lies below ONCE into a GPU
    // compositing RenderNode (or one CPU bitmap), draws the unfiltered result, then composites the filtered result
    // on top with opacity, blend mode, mask and clipping base.
    private fun openAdjust(
        parent: Canvas, a: Layer, list: List<Layer>, g: Group?, live: Boolean, withPaper: Boolean,
        clipBase: ClipBase? = null, cur: Op? = null,
    ): Pair<Canvas, () -> Canvas> {
        val adj = a.adjust!!
        val table = Filters.table(adj.kind, adj.params)
        val colorLut = Filters.colorLut(adj.kind, adj.params)
        val isLut = table != null || colorLut != null
        val liveMaskOp = cur?.takeIf { live && a.mask != null && it.layer === a.mask }
        val opacity = a.opacityIn(g)
        val needsComp = opacity < 1f || a.blend != BlendMode.SRC_OVER || a.mask != null || clipBase != null
        if (!isLut && !adj.kind.matrix) return openFilter(parent, a, list, g, live, withPaper, clipBase, liveMaskOp, needsComp)
        fun gpuLut(): RenderEffect = if (table != null) lutEffect(adj, table) else gradMapEffect(adj, colorLut!!)
        fun applyCpuLut(b: Bitmap) {
            if (table != null) Filters.applyTable(b, table) else Filters.applyColorLut(b, colorLut!!)
        }
        if (!needsComp) {
            if (!isLut) {
                parent.saveLayer(docRect, Paint().apply { colorFilter = ColorMatrixColorFilter(Filters.colorMatrix(adj.kind, adj.params)) })
                return parent to { parent.restore(); parent }
            }
            if (parent.isHardwareAccelerated && Build.VERSION.SDK_INT >= 33) {
                val node = RenderNode("adjust").apply { setPosition(0, 0, docW, docH) }
                return node.beginRecording(docW, docH) to {
                    node.endRecording()
                    node.setRenderEffect(gpuLut())
                    parent.drawRenderNode(node)
                    parent
                }
            }
            val r = Rect()
            if (!parent.getClipBounds(r) || !r.intersect(0, 0, docW, docH)) r.setEmpty()
            val k = if (smallFrame) minOf(1f, SMALL_SIDE.toFloat() / maxOf(docW, docH)) else 1f
            val b = Bitmap.createBitmap(maxOf(1, ceil(r.width() * k).toInt()), maxOf(1, ceil(r.height() * k).toInt()), Bitmap.Config.ARGB_8888)
            val wasHw = hwFrame
            hwFrame = false
            return Canvas(b).apply { scale(k, k); translate(-r.left.toFloat(), -r.top.toFloat()) } to {
                hwFrame = wasHw
                applyCpuLut(b)
                parent.drawBitmap(b, null, RectF(r), bitmapPaint)
                parent
            }
        }
        // Composited GPU path: record below-content ONCE into a compositing RenderNode, then draw raw + filtered.
        if (parent.isHardwareAccelerated && (!isLut || Build.VERSION.SDK_INT >= 33)) {
            val srcNode = RenderNode("adjSrc").apply { setPosition(0, 0, docW, docH) }
            return srcNode.beginRecording(docW, docH) to {
                srcNode.endRecording()
                srcNode.setUseCompositingLayer(true, null)
                parent.drawRenderNode(srcNode)
                parent.saveLayer(docRect, Paint().apply {
                    alpha = (opacity * 255).toInt()
                    blendMode = a.blend
                })
                if (!isLut) {
                    parent.saveLayer(docRect, Paint().apply {
                        colorFilter = ColorMatrixColorFilter(Filters.colorMatrix(adj.kind, adj.params))
                    })
                    parent.drawRenderNode(srcNode)
                    parent.restore()
                } else {
                    val fxNode = RenderNode("adjLut").apply {
                        setPosition(0, 0, docW, docH)
                        setRenderEffect(gpuLut())
                    }
                    val fc = fxNode.beginRecording(docW, docH)
                    try {
                        fc.drawRenderNode(srcNode)
                    } finally {
                        fxNode.endRecording()
                    }
                    parent.drawRenderNode(fxNode)
                }
                applyAdjustMasks(parent, a, clipBase, liveMaskOp, live)
                parent.restore()
                parent
            }
        }
        // Composited CPU path (export, previews, color pick, or table/gradient-map adjustment on Android < 13).
        val r = Rect()
        if (!parent.getClipBounds(r) || !r.intersect(0, 0, docW, docH)) r.setEmpty()
        val k = if (smallFrame) minOf(1f, SMALL_SIDE.toFloat() / maxOf(docW, docH)) else 1f
        val bw = maxOf(1, ceil(r.width() * k).toInt())
        val bh = maxOf(1, ceil(r.height() * k).toInt())
        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val wasHw = hwFrame
        hwFrame = false
        return Canvas(b).apply { scale(k, k); translate(-r.left.toFloat(), -r.top.toFloat()) } to {
            hwFrame = wasHw
            val dst = RectF(r)
            parent.drawBitmap(b, null, dst, bitmapPaint)
            parent.saveLayer(docRect, Paint().apply {
                alpha = (opacity * 255).toInt()
                blendMode = a.blend
            })
            if (!isLut) {
                parent.drawBitmap(b, null, dst, Paint(Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(Filters.colorMatrix(adj.kind, adj.params))
                })
            } else {
                applyCpuLut(b)
                parent.drawBitmap(b, null, dst, bitmapPaint)
            }
            applyAdjustMasks(parent, a, clipBase, liveMaskOp, live)
            parent.restore()
            b.recycle()
            parent
        }
    }

    // Filter kinds (blur, sharpen, motion blur, noise, pixelate) need the pixels around each pixel. On screen they run
    // on the GPU (filterEffect: a RenderEffect on a RenderNode, like the table kinds), close to but not exactly the CPU
    // filter. Elsewhere (export, previews, color pick, older Android) the whole picture below is filtered on the CPU
    // (Filters.apply, the same as the filter on a layer; ~1.4 s for 4.8 MP blur on a Tab S7+, 0.25 s at preview size).
    // That result is kept per adjustment with a stamp of everything below it and made again only when the stamp
    // changes. While something below is being drawn (a stroke, a shape, a floating selection) it is made at preview
    // size and not kept.
    private class FilterCache(val stamp: List<Any?>, val bitmap: Bitmap)
    private val filterCaches = java.util.WeakHashMap<Adjust, FilterCache>()

    private fun openFilter(
        parent: Canvas, a: Layer, list: List<Layer>, g: Group?, live: Boolean, withPaper: Boolean,
        clipBase: ClipBase?, liveMaskOp: Op?, needsComp: Boolean,
    ): Pair<Canvas, () -> Canvas> {
        val opacity = a.opacityIn(g)
        val adj = a.adjust!!
        if (parent.isHardwareAccelerated) filterEffect(adj)?.let { fx ->
            if (!needsComp) {
                val node = RenderNode("filter").apply { setPosition(0, 0, docW, docH) }
                return node.beginRecording(docW, docH) to {
                    node.endRecording()
                    node.setRenderEffect(fx)
                    parent.drawRenderNode(node)
                    parent
                }
            }
            val srcNode = RenderNode("filterSrc").apply { setPosition(0, 0, docW, docH) }
            return srcNode.beginRecording(docW, docH) to {
                srcNode.endRecording()
                srcNode.setUseCompositingLayer(true, null)
                parent.drawRenderNode(srcNode)
                parent.saveLayer(docRect, Paint().apply {
                    alpha = (opacity * 255).toInt()
                    blendMode = a.blend
                })
                val fxNode = RenderNode("filterFx").apply {
                    setPosition(0, 0, docW, docH)
                    setRenderEffect(fx)
                }
                val fc = fxNode.beginRecording(docW, docH)
                try {
                    fc.drawRenderNode(srcNode)
                } finally {
                    fxNode.endRecording()
                }
                parent.drawRenderNode(fxNode)
                applyAdjustMasks(parent, a, clipBase, liveMaskOp, live)
                parent.restore()
                parent
            }
        }
        val below = list.subList(0, list.indexOf(a))
        val liveLayer = if (live) (current ?: shapeStroke ?: preview ?: filling?.shown)?.layer ?: liquify?.layer else null
        val drawing = live && below.any { l -> (liveLayer != null && (liveLayer === l || liveLayer === l.mask)) || floating?.of(l) != null }
        val small = smallFrame || drawing
        val k = if (small) minOf(1f, SMALL_SIDE.toFloat() / maxOf(docW, docH)) else 1f
        val stamp = if (drawing) null else listOf<Any?>(k, docW, docH, if (g == null && withPaper) paper else null) + below.flatMap { l ->
            listOf(l, l.bitmap.generationId, l.visible, l.opacity, l.blend, l.clip, l.mask?.bitmap?.generationId, l.adjust, l.effects,
                l.group, l.group?.visible, l.group?.opacity, l.group?.blend, l.group?.passThrough)
        }
        val kept = filterCaches[adj]?.takeIf { stamp != null && it.stamp == stamp }
        if (kept != null && !needsComp) {
            // What lies below is recorded into a list that is never drawn.
            val node = RenderNode(null)
            return node.beginRecording() to {
                node.endRecording()
                parent.drawBitmap(shown(kept.bitmap), null, docRect, bitmapPaint) // may be preview size
                parent
            }
        }
        val b = Bitmap.createBitmap(maxOf(1, (docW * k).roundToInt()), maxOf(1, (docH * k).roundToInt()), Bitmap.Config.ARGB_8888)
        val wasHw = hwFrame
        val wasSmall = smallFrame
        hwFrame = false // a software canvas can't draw the GPU copies
        smallFrame = small // the small copies of the layers at preview size
        return Canvas(b).apply { scale(b.width.toFloat() / docW, b.height.toFloat() / docH) } to {
            hwFrame = wasHw
            smallFrame = wasSmall
            val out: Bitmap = kept?.bitmap ?: run {
                val p = FloatArray(adj.params.size) { i -> adj.params[i] * if (adj.kind.params[i].spatial) k else 1f }
                Filters.apply(b, adj.kind, p).also { if (stamp != null) filterCaches[adj] = FilterCache(stamp, it) }
            }
            if (!needsComp) {
                b.recycle()
                if (stamp != null) parent.drawBitmap(shown(out), null, docRect, bitmapPaint)
                else {
                    parent.drawBitmap(out, null, docRect, bitmapPaint)
                    if (kept == null) out.recycle()
                }
            } else {
                parent.drawBitmap(b, null, docRect, bitmapPaint)
                b.recycle()
                parent.saveLayer(docRect, Paint().apply {
                    alpha = (opacity * 255).toInt()
                    blendMode = a.blend
                })
                parent.drawBitmap(if (stamp != null) shown(out) else out, null, docRect, bitmapPaint)
                applyAdjustMasks(parent, a, clipBase, liveMaskOp, live)
                parent.restore()
                if (stamp == null && kept == null) out.recycle()
            }
            parent
        }
    }

    private val filterEffects = java.util.WeakHashMap<Adjust, RenderEffect>()

    // A filter kind on the GPU, or null where there is none (blur needs Android 12, the shaders Android 13).
    private fun filterEffect(adj: Adjust): RenderEffect? {
        filterEffects[adj]?.let { return it }
        val p = adj.params
        // The CPU blur is three box blurs of radius r: a Gaussian with sigma = sqrt(r(r+1)). RenderEffect takes a
        // "radius" it turns into sigma = 0.57735 radius + 0.5 (Skia's convertRadiusToSigma).
        fun radius(r: Float) = r.roundToInt().let { maxOf(0f, (sqrt(it * (it + 1f)) - 0.5f) / 0.57735f) }
        val fx = when {
            adj.kind == FilterKind.BLUR && Build.VERSION.SDK_INT >= 31 ->
                radius(p[0]).let { RenderEffect.createBlurEffect(it, it, Shader.TileMode.CLAMP) }
            Build.VERSION.SDK_INT < 33 -> null
            else -> RuntimeShader(FILTER_SHADER).let { s ->
                s.setIntUniform("kind", adj.kind.ordinal - FilterKind.SHARPEN.ordinal)
                s.setFloatUniform("size", docW.toFloat(), docH.toFloat())
                when (adj.kind) {
                    FilterKind.SHARPEN -> s.setFloatUniform("a", sqrt(p[0].roundToInt().let { it * (it + 1f) }), p[1], 0f)
                    FilterKind.MOTION -> {
                        val t = p[1] * PI.toFloat() / 180f
                        s.setFloatUniform("a", (p[0] / 2).roundToInt().coerceAtLeast(1).toFloat(), cos(t), sin(t))
                    }
                    FilterKind.NOISE -> s.setFloatUniform("a", p[0] / 100f, p[1], 0f)
                    FilterKind.PIXELATE -> s.setFloatUniform("a", p[0].roundToInt().coerceAtLeast(1).toFloat(), 0f, 0f)
                    else -> return null
                }
                RenderEffect.createRuntimeShaderEffect(s, "content")
            }
        } ?: return null
        filterEffects[adj] = fx
        return fx
    }

    // One RenderEffect per adjustment (an Adjust never changes; editing one makes a new one), so the shader is
    // compiled once, not every frame.
    private val lutEffects = java.util.WeakHashMap<Adjust, RenderEffect>()

    private fun lutEffect(adj: Adjust, table: IntArray): RenderEffect = lutEffects.getOrPut(adj) {
        val lut = Bitmap.createBitmap(IntArray(256) { Color.rgb(table[it], table[it], table[it]) }, 256, 1, Bitmap.Config.ARGB_8888)
        val shader = RuntimeShader(LUT_SHADER).apply {
            setInputShader("lut", BitmapShader(lut, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_NEAREST
            })
        }
        RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    private fun gradMapEffect(adj: Adjust, colors: IntArray): RenderEffect = lutEffects.getOrPut(adj) {
        val lut = Bitmap.createBitmap(colors, 256, 1, Bitmap.Config.ARGB_8888)
        val shader = RuntimeShader(GRAD_MAP_SHADER).apply {
            setInputShader("lut", BitmapShader(lut, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_NEAREST
            })
        }
        RenderEffect.createRuntimeShaderEffect(shader, "content")
    }

    // Layer flash: after a layer is picked in the panel, the rest of the picture fades back towards the paper while the
    // layer stays in its own colors with a soft blue glow around everything on it, then all fades back. Only drawn on
    // screen, nothing in the document changes; a touch ends it.
    private var flash: Layer? = null
    private var flashAnim: ValueAnimator? = null
    private var flashK = 0f // 0..1, how strongly the flash shows now
    private var flashGlow: RenderNode? = null // the layer tinted and blurred, recorded at the flash's first frame
    private val flashPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val flashTint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = PorterDuffColorFilter(FLASH_COLOR, PorterDuff.Mode.SRC_IN)
    }

    fun flashLayer(l: Layer) {
        flashAnim?.cancel()
        if (l.adjust != null) return // no pixels of its own
        flash = l
        flashAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FLASH_MS
            addUpdateListener {
                // Eases in over the first 15 %, holds, then eases out from 35 % on.
                val t = it.animatedFraction
                flashK = when {
                    t < 0.15f -> 1 - (1 - t / 0.15f).let { u -> u * u * u }
                    t < 0.35f -> 1f
                    else -> (1 - (t - 0.35f) / 0.65f).let { u -> u * u * (3 - 2 * u) }
                }
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    flash = null
                    flashGlow = null
                    invalidate()
                }
            })
            start()
        }
    }

    private fun drawFlash(canvas: Canvas, l: Layer) {
        val k = flashK
        canvas.drawColor((((255 * FLASH_DIM * k).toInt()) shl 24) or (paper and 0xFFFFFF))
        // Glow: blurred, then its alpha raised so thin lines still get a visible halo (hardware canvas only).
        if (canvas.isHardwareAccelerated && Build.VERSION.SDK_INT >= 31) {
            val glow = flashGlow ?: RenderNode("flash").also { n ->
                val r = FLASH_GLOW_PX / docToScreen.mapRadius(1f)
                val gain = ColorMatrixColorFilter(ColorMatrix().apply { setScale(1f, 1f, 1f, FLASH_GLOW_GAIN) })
                n.setPosition(0, 0, docW, docH)
                n.setRenderEffect(RenderEffect.createColorFilterEffect(gain, RenderEffect.createBlurEffect(r, r, Shader.TileMode.DECAL)))
                n.beginRecording(docW, docH).drawBitmap(shown(l.bitmap), 0f, 0f, flashTint)
                n.endRecording()
                flashGlow = n
            }
            glow.setAlpha(k)
            canvas.drawRenderNode(glow)
        }
        flashPaint.alpha = (255 * k).toInt()
        drawPixels(canvas, l.bitmap, flashPaint)
    }

    // GPU copies of the layer bitmaps for the screen. HWUI uploads a mutable bitmap again in every frame that draws
    // it (each draw makes a new image of it), so every visible layer cost a full upload per frame (~2.5 ms at screen
    // size) whenever the view redrew: strokes off the wet path, zoom, pan, hover. A HARDWARE copy stays on the GPU and
    // is made again only when the layer's pixels changed (generationId), right after the frame that found it stale
    // (that frame draws the layer itself). Copies are dropped, not recycled: a frame still being drawn may use them.
    // An immutable software copy instead also avoids the uploads but tripled the GPU time per frame.
    private val gpu = HashMap<Bitmap, Pair<Int, Bitmap>>()
    private val gpuUsed = HashSet<Bitmap>()
    private var hwFrame = false // composite() is drawing to the screen

    // Small copies of the layers (longest side SMALL_SIDE) for preview() and the panel's thumbnails, made again only
    // when a layer's pixels changed. preview() composites these instead of the full layers (a timelapse frame of six
    // layers took ~45 ms on the UI thread after every stroke). Blending scaled layers differs from scaling the blended
    // picture by less than a thumbnail shows.
    private val smalls = HashMap<Bitmap, Pair<Int, Bitmap>>()
    private var smallFrame = false // composite() is drawing a preview

    fun small(b: Bitmap): Bitmap {
        val gen = b.generationId
        smalls[b]?.let { (g, s) -> if (g == gen) return s }
        val k = SMALL_SIDE.toFloat() / maxOf(b.width, b.height)
        val s = if (k >= 1f) b else Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).roundToInt()), maxOf(1, (b.height * k).roundToInt()), true)
        smalls[b] = gen to s
        return s
    }

    // A layer's (or mask's) pixels over the whole document, from its GPU copy or small copy where one is used.
    private fun drawPixels(canvas: Canvas, b: Bitmap, paint: Paint?) {
        if (hwFrame) liveTiles?.takeIf { it.layer === b }?.let { return it.draw(canvas, paint) }
        val s = shown(b)
        if (s.width == b.width && s.height == b.height) canvas.drawBitmap(s, 0f, 0f, paint) else canvas.drawBitmap(s, null, docRect, paint)
    }

    private fun shown(b: Bitmap): Bitmap {
        if (smallFrame) return small(b)
        if (!hwFrame) return b
        // Smudge and liquify change their layer in every frame: a copy per frame would only cost more.
        val live = (if (direct != null) current?.layer else liquify?.layer)?.bitmap
        if (b === live) return b
        gpuUsed += b
        // Being drawn again on a thread: what was there before, until it is done.
        if (replay?.layers?.any { it.bitmap === b } == true) return gpu[b]?.second ?: b
        gpu[b]?.let { (g, copy) -> if (g == b.generationId) return copy }
        // The copy is made after this frame: made during onDraw, it left the whole window black in release builds.
        if (gpuStale.add(b)) {
            removeCallbacks(makeGpuCopies)
            post(makeGpuCopies)
        }
        return b
    }

    private val gpuStale = LinkedHashSet<Bitmap>()
    private val makeGpuCopies = Runnable {
        for (b in gpuStale) if (!b.isRecycled) b.copy(Bitmap.Config.HARDWARE, false)?.let { gpu[b] = b.generationId to it }
        gpuStale.clear()
        invalidate()
    }

    // White under black, visible on any background at any zoom.
    private fun outline(canvas: Canvas, p: Path, zoom: Float) {
        linePaint.color = Color.WHITE
        linePaint.strokeWidth = 4f / zoom
        canvas.drawPath(p, linePaint)
        linePaint.color = Color.BLACK
        linePaint.strokeWidth = 2f / zoom
        canvas.drawPath(p, linePaint)
    }

    // Also ends the wet stroke: a finished stroke was pushed into its layer before; the wet layer moves off screen in the frame that shows it.
    // A stroke still in `current` was not finished (palm, pinch, cancel); a smudge stroke is taken out of its layer again.
    private fun release() {
        val c = current
        if (direct != null && c != null) rebuild(c.layer)
        // An unfinished liquify stroke is already in the layer too.
        liquify?.let { rebuild(it.layer) }
        liquify = null
        liquifyWalker = null
        direct = null
        liveTiles = null
        current = null
        ink = null
        preview = null
        if (filling?.lifted == false) cancelFill() // a lifted one is only still computing
        snapGuide = null
        rulerLine = null
        shaped = false
        if (shapeDrag != -1) shapeEdit?.let { sh -> shapeStroke?.let { ss -> applyShapePoints(ss, sh) } }
        shapeDrag = -1
        if (shapeStroke == null) shapeEdit = null
        invalidate()
        selDragging = false
        if (selTool == SelTool.LASSO) selPts = null // a polygon keeps its corners between touches
        removeCallbacks(holdToShape)
        pointerId = -1
        if (wetActive) {
            wetActive = false
            wet?.end()
        }
    }

    private fun sendWet() {
        val s = current ?: return
        wet?.add(wetSent, s.points.subList(wetSent, s.points.size), predicted())
        wetSent = settled(s)
    }

    // Thin ends (Brush.taperIn, taperOut) for a whole open line; closed shapes have no ends. The eraser keeps its width.
    // Returns the index of the first point that changed.
    private fun taperLine(s: Stroke, drawing: Boolean = false): Int {
        val a = s.points.first()
        val b = s.points.last()
        if (s.erase || (shaped && hypot(b.x - a.x, b.y - a.y) <= 1f)) return s.points.size
        return taper(s.points, s.brush, s.size, drawing)
    }

    // The first points of a stroke in progress that smoothing won't move anymore.
    private fun settled(s: Stroke) = maxOf(0, s.points.size - unsettled(s.brush.smoothing))

    // After new points of a stroke this view shows itself: draws those that won't change anymore into `ink`.
    // changed = the first point whose width changed with the new ones.
    private fun growInk(changed: Int) {
        val s = current ?: return
        if (direct != null) return
        if (ink?.let { changed < it.size } == true) ink = null // rare, see tapered(); starts over
        val n = if (s.erase) s.points.size else tapered(s.points, s.brush, s.size)
        (ink ?: Ink(s, docW, docH, context.mainExecutor).also { ink = it }).grow(s.points, minOf(n, settled(s)))
    }

    // Predicted pen positions in document coordinates, at the current (smoothed) pressure.
    // None past a thin end: they would only add a hairline that vanishes when the pen lifts.
    private fun predicted(): List<Point> {
        if ((current?.brush?.taperOut ?: 0f) > 0f) return emptyList()
        val ev = runCatching { predictor.predict() }.getOrNull() ?: return emptyList()
        val out = ArrayList<Point>()
        val k = current?.points?.lastOrNull()?.k ?: 1f
        val i = ev.findPointerIndex(pointerId)
        if (i >= 0) {
            for (h in 0 until ev.historySize) {
                toDoc(ev.getHistoricalX(i, h), ev.getHistoricalY(i, h))
                out.add(Point(pt[0], pt[1], smoothP, lastTilt, smoothV, k))
            }
            toDoc(ev.getX(i), ev.getY(i))
            out.add(Point(pt[0], pt[1], smoothP, lastTilt, smoothV, k))
        }
        ev.recycle()
        return out
    }

    // The wet layer floats above everything, so it is only exact when nothing changes how the stroke looks
    // in the finished picture: no eraser, no layer transparency, no smudge, no color mixing, no symmetry, no filled shape,
    // no selection, no blend mode, no locked transparency, no clipping, no visible layer above, no group opacity or blend mode.
    // Stroke opacity and grain it applies itself, like drawFinished.
    private fun wetExact(s: Stroke): Boolean {
        val idx = layers.indexOf(s.layer)
        if (idx < 0) return false
        val above = layers.subList(idx + 1, layers.size)
        return !grayscalePreview && !s.erase && !s.lockAlpha && s.brush.smudge == 0f && s.brush.mix == 0f && s.clone == null &&
            s.sym == null && !s.fill && s.mask == null && s.layer.mask == null &&
            s.layer.opacity == 1f && !s.layer.clip && s.layer.effects?.active != true &&
            s.layer.blend == BlendMode.SRC_OVER && above.none { it.visible } &&
            s.layer.group.let { it == null || (it.opacity == 1f && it.blend == BlendMode.SRC_OVER) }
    }

    private fun push(op: Op) {
        history.add(op)
        redoStack.clear()
        saveUndoPatch(op)
        render(op.layer.canvas, op)
        checkpoint(op.layer)
        invalidate()
        // Painted with a color (smudge strokes and liquify are recorded elsewhere and carry none).
        when (op) {
            is Stroke -> if (!op.erase && op.clone == null) onColorUsed(op.color)
            is Fill -> if (!op.erase) onColorUsed(op.color)
            is Gradient -> if (!op.erase) onColorUsed(op.color)
            else -> {}
        }
        onEdit()
    }

    private fun matrixChanged() {
        docToScreen.invert(screenToDoc)
        invalidate()
        onViewChange()
    }

    private fun toDoc(x: Float, y: Float) {
        pt[0] = x
        pt[1] = y
        screenToDoc.mapPoints(pt)
    }

    // x, y in screen coordinates; speed is measured on screen, so it feels the same at any zoom.
    private fun add(x: Float, y: Float, p: Float, tilt: Float, t: Long) {
        if (t > lastT) {
            val speed = hypot(x - lastSX, y - lastSY) / (t - lastT) / VELOCITY_FULL
            smoothV += (speed.coerceIn(0f, 1f) - smoothV) * VELOCITY_SMOOTHING
            lastSX = x
            lastSY = y
            lastT = t
        }
        lastTilt = tilt
        toDoc(x, y)
        alongRuler()
        val g = snapGuide
        if (g != null && current?.points?.isNotEmpty() == true) {
            val dx = pt[0] - startX
            val dy = pt[1] - startY
            if (snapDir == null) {
                // Wait until the pen has moved far enough to tell which guide line it follows.
                if (hypot(dx, dy) * docToScreen.mapRadius(1f) < SNAP_DECIDE_PX) return
                snapDir = g.direction(startX, startY, dx, dy)
            }
            snapDir?.let { d ->
                val t = dx * d.x + dy * d.y
                pt[0] = startX + d.x * t
                pt[1] = startY + d.y * t
            }
        } else if (rulerLine == null && grid?.canSnap == true && current?.points?.isNotEmpty() == true) {
            val dx = pt[0] - startX
            val dy = pt[1] - startY
            if (snapDir == null) {
                if (hypot(dx, dy) * docToScreen.mapRadius(1f) < SNAP_DECIDE_PX) return
                snapDir = if (kotlin.math.abs(dx) >= kotlin.math.abs(dy)) PointF(1f, 0f) else PointF(0f, 1f)
            }
            snapDir?.let { d ->
                val t = dx * d.x + dy * d.y
                pt[0] = startX + d.x * t
                pt[1] = startY + d.y * t
            }
        }
        smoothP += (p - smoothP) * PRESSURE_SMOOTHING
        val s = current ?: return
        raw.add(Point(pt[0], pt[1], smoothP, tilt, smoothV))
        smoothLast(raw, s.points, s.brush.smoothing)
    }

    // Moves pt onto the guide line through (x0, y0) closest to the direction from there to pt.
    private fun snapAlong(g: Guide, x0: Float, y0: Float) {
        val dx = pt[0] - x0
        val dy = pt[1] - y0
        val d = g.direction(x0, y0, dx, dy) ?: return
        val t = dx * d.x + dy * d.y
        pt[0] = x0 + d.x * t
        pt[1] = y0 + d.y * t
    }

    // Moves pt onto the horizontal or vertical axis through (x0, y0) closest to pt (square grid snapping).
    private fun snapOrtho(x0: Float, y0: Float) {
        if (kotlin.math.abs(pt[0] - x0) >= kotlin.math.abs(pt[1] - y0)) pt[1] = y0 else pt[0] = x0
    }

    // Polygon corner at pt; with snapping on a guide, the edge from the corner before follows the guide.
    private fun polyCorner(pts: List<Point>): Point {
        val g = guide?.takeIf { snap }
        if (g != null && pts.size >= 2) pts[pts.size - 2].let { snapAlong(g, it.x, it.y) }
        else if (grid?.canSnap == true && pts.size >= 2) pts[pts.size - 2].let { snapOrtho(it.x, it.y) }
        return Point(pt[0], pt[1], 1f)
    }

    // Polygon tool: each touch places a corner (the pen can still drag it). Touching the first corner closes the
    // polygon (filled if shapes are filled), touching the last one again ends it open; either draws it as one stroke.
    private fun polygonDown(sx: Float, sy: Float, l: Layer, erase: Boolean) {
        val pts = polyPts ?: arrayListOf<Point>().also { polyPts = it }
        fun near(p: Point) = floatArrayOf(p.x, p.y).also { docToScreen.mapPoints(it) }.let { hypot(it[0] - sx, it[1] - sy) < GRAB_PX }
        val closed = pts.size >= 3 && near(pts[0])
        if (closed || (pts.size >= 2 && near(pts.last()))) {
            polyPts = null
            pointerId = -1
            val c = FloatArray(pts.size * 2).also { for ((k, p) in pts.withIndex()) { it[2 * k] = p.x; it[2 * k + 1] = p.y } }
            finishStroke(Stroke(
                l, color, size, strokeBrush().copy(smudge = 0f), erase, lockAlpha = l.lockAlpha, curves = curves, sym = currentSym(),
                fill = shapeFill && closed, mask = selMask,
            ).apply { points.addAll(polyPoints(c, closed, 1f)) })
            return
        }
        pts.add(Point(pt[0], pt[1], 1f))
        pts[pts.lastIndex] = polyCorner(pts)
    }

    // Moves pt onto the ruler edge of the stroke in progress, if it runs along one.
    private fun alongRuler() {
        val l = rulerLine ?: return
        val k = (pt[0] - l[0]) * l[2] + (pt[1] - l[1]) * l[3]
        pt[0] = l[0] + l[2] * k
        pt[1] = l[1] + l[3] * k
    }

    private fun currentSym() = symType?.let { Symmetry(it, symN, docW / 2f, docH / 2f) }

    private fun lassoAdd(x: Float, y: Float) {
        toDoc(x, y)
        current?.points?.add(Point(pt[0], pt[1], 1f))
    }

    private fun liquifyAdd(x: Float, y: Float) {
        liquify?.points?.add(PointF(x, y))
        liquifyWalker?.add(x, y)
        invalidate()
    }

    // The brush a new stroke keeps: the current one with `opacity` applied (a copy, so replay stays the same).
    private fun strokeBrush() = if (opacity < 1f) brush.copy(opacity = brush.opacity * opacity) else brush

    // Clone stamp: the first touch sets the source. After that a stroke paints the layer's own pixels from the
    // source, at the offset the first stroke set. Holding the pen still where it touched down sets a new source
    // (holdToShape).
    private fun startClone(e: MotionEvent, i: Int, l: Layer) {
        val src = cloneSrc
        if (src == null) {
            setCloneSource(startX, startY)
            pointerId = -1
            return
        }
        val o = cloneOffset ?: intArrayOf((src.x - startX).roundToInt(), (src.y - startY).roundToInt()).also { cloneOffset = it }
        // The layer (or the picture) as the stroke starts, so the stroke never reads what it paints itself.
        // Immutable: the view uploads it once while the stroke is shown live.
        // ponytail: cloneAll composites every layer at pen down (tens of ms on big pictures); crop to the reach of
        // the brush around the source if that lags.
        val px = if (cloneAll) {
            val all = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
            composite(Canvas(all), live = false, withPaper = false)
            all.copy(Bitmap.Config.ARGB_8888, false).also { all.recycle() }
        } else {
            l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        }
        startBrush(e, i, l, erase = false, clone = Clone(px, -o[0], -o[1]))
    }

    private fun setCloneSource(x: Float, y: Float) {
        cloneSrc = PointF(x, y)
        cloneOffset = null
        cloneEnd = null
        onNote("Quelle gesetzt")
        invalidate()
    }

    // Where the clone stamp reads now: the source as set until the first stroke, then the pen (or the hovering pen,
    // or where the last stroke ended) plus the offset.
    private fun cloneMark(): PointF? {
        val src = cloneSrc ?: return null
        val o = cloneOffset ?: return src
        val at = current?.takeIf { it.clone != null }?.points?.lastOrNull()?.let { PointF(it.x, it.y) }
            ?: PointF(hoverX, hoverY).takeIf { hovering } ?: cloneEnd ?: return src
        return PointF(at.x + o[0], at.y + o[1])
    }

    // The source pixels the finished clone stroke can reach (its points grown by its reach), so the op keeps no copy
    // of the whole layer. Nothing in reach (the source lies off the layer): one transparent pixel, which paints nothing.
    private fun cropClone(s: Stroke, c: Clone): Clone {
        val m = StrokeRenderer.reach(s)
        val r = RectF(s.points[0].x, s.points[0].y, s.points[0].x, s.points[0].y)
        for (p in s.points) r.union(p.x, p.y)
        r.inset(-m, -m)
        val left = maxOf(floor(r.left).toInt() - c.left, 0)
        val top = maxOf(floor(r.top).toInt() - c.top, 0)
        val right = minOf(ceil(r.right).toInt() - c.left, c.pixels.width)
        val bottom = minOf(ceil(r.bottom).toInt() - c.top, c.pixels.height)
        if (right <= left || bottom <= top) return Clone(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888), 0, 0)
        return Clone(Bitmap.createBitmap(c.pixels, left, top, right - left, bottom - top), c.left + left, c.top + top)
    }

    private fun startBrush(e: MotionEvent, i: Int, l: Layer, erase: Boolean, clone: Clone? = null) {
        val smudge = brush.smudge > 0f && !erase && clone == null
        // The clone stamp reads one offset, so it has no symmetric copies; its brush only gives the shape, so no
        // smudge either.
        val s = Stroke(
            l, color, size, if (clone != null) strokeBrush().copy(smudge = 0f, mix = 0f) else strokeBrush(), erase,
            lockAlpha = l.lockAlpha, curves = curves, sym = if (clone != null) null else currentSym(),
            mask = selMask, clone = clone,
        )
        current = s
        ink = null
        raw.clear()
        // On or near the ruler the stroke runs along its edge; guides don't apply then.
        rulerLine = rulerEdge(e.getX(i), e.getY(i))
        snapGuide = guide?.takeIf { snap && rulerLine == null }
        snapDir = null
        smoothP = e.getPressure(i)
        smoothV = 0f
        lastSX = e.getX(i)
        lastSY = e.getY(i)
        lastT = e.eventTime
        add(e.getX(i), e.getY(i), e.getPressure(i), tiltOf(e, i, -1), e.eventTime)
        shaped = false
        if (shapeDrag != -1) shapeEdit?.let { sh -> shapeStroke?.let { ss -> applyShapePoints(ss, sh) } }
        shapeDrag = -1
        if (shapeStroke == null) shapeEdit = null
        holdX = e.getX(i)
        holdY = e.getY(i)
        postDelayed(holdToShape, SHAPE_HOLD_MS)
        if (smudge) {
            l.canvas // its base, before the pixels change
            startLive(l.bitmap)
            direct = StrokeRenderer.Smudge(s)
            drawDirect()
        }
        taperLine(s, drawing = true)
        wet?.takeIf { wetExact(s) }?.let {
            it.begin(s, docToScreen, docRect)
            wetActive = true
            wetSent = 0
            sendWet()
        }
    }

    // A fill from the touch to its end: shown at once with fillTolerance, which a sideways drag changes (right = more),
    // recorded as one Fill when the pen lifts. Color, selection and lock are taken at the touch. The work runs on a
    // thread, one tolerance at a time, always going on to the newest.
    private inner class LiveFill(val layer: Layer, val erase: Boolean, val px: IntArray, val x: Int, val y: Int, var anchorX: Float) {
        val color = this@PaintView.color
        val mask = selMask
        val lockAlpha = layer.lockAlpha
        val from = fillTolerance
        var flood: Flood? = null // only touched by the running thread
        var dragging = false
        var busy = false
        var lifted = false
        var shown: Fill? = null
    }

    private var filling: LiveFill? = null
    private val showTolerance = Runnable { onFillTolerance(fillTolerance) }

    // Whether a color dropped on the picture fills there (dropping from the color chip, MainActivity).
    val canDropFill get() = mode == Mode.DRAW && tool == Tool.FILL

    // A color dropped at screen point (sx, sy). It fills even with the eraser on. fillMove and fillUp go on with it.
    fun dropFill(sx: Float, sy: Float): Boolean {
        if (!canDropFill || pointerId != -1) return false
        commitShape()
        val l = paintTarget()
        toDoc(sx, sy)
        return l.adjust == null && startFill(sx, pt[0], pt[1], erase = false, l)
    }

    private fun startFill(sx: Float, x: Float, y: Float, erase: Boolean, l: Layer): Boolean {
        if (flooding || filling != null || x < 0 || y < 0 || x >= docW || y >= docH) return false
        val px = fillPixels(l) ?: return false
        val f = LiveFill(l, erase, px, x.toInt(), y.toInt(), sx)
        filling = f
        postDelayed(showTolerance, SHAPE_HOLD_MS)
        runFill(f)
        return true
    }

    // Shows the fill with the current tolerance, then again while that changed meanwhile.
    // A tap needs one fill only (floodFill, the fastest for one); Flood is for the ones after it.
    private fun runFill(f: LiveFill) {
        val first = f.shown == null
        val tol = fillTolerance
        val gap = fillGap
        f.busy = true
        val slow = Runnable { onNote("Wird berechnet…") }
        postDelayed(slow, FILL_NOTE_MS)
        val w = docW
        val h = docH
        Thread {
            val r = runCatching {
                val (b, left, top) = if (gap > 0) {
                    gapFill(f.px, w, h, f.x, f.y, tol, gap).let { Triple(it.bitmap(), it.left, it.top) }
                } else if (first) floodFill(f.px, w, h, f.x, f.y, tol)!! else {
                    val flood = f.flood ?: Flood(f.px, w, h, f.x, f.y).also { f.flood = it }
                    flood.area(tol).let { Triple(it.bitmap(), it.left, it.top) }
                }
                Fill(f.layer, f.mask?.let { Masks.intersect(b, left, top, it) } ?: b, left, top, f.color, f.erase, f.lockAlpha)
            }
            post {
                removeCallbacks(slow)
                f.busy = false
                if (filling !== f) return@post // cancelled, or another picture
                r.onSuccess { f.shown = it }.onFailure {
                    onNote("Füllen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}")
                    cancelFill()
                    return@post
                }
                when {
                    fillTolerance != tol -> runFill(f)
                    f.lifted -> commitFill(f)
                }
                invalidate()
            }
        }.start()
    }

    fun fillMove(sx: Float) {
        val f = filling?.takeIf { !it.lifted } ?: return
        if (!f.dragging) {
            val d = sx - f.anchorX
            if (abs(d) <= slop) return
            f.dragging = true
            f.anchorX += if (d > 0) slop else -slop
        }
        // Whole percents: fine enough, and fewer fills to compute.
        fillTolerance = ((f.from + (sx - f.anchorX) / (FILL_DRAG_DP * resources.displayMetrics.density)) * 100)
            .roundToInt().coerceIn(0, 100) / 100f
        removeCallbacks(showTolerance)
        onFillTolerance(fillTolerance)
        if (!f.busy) runFill(f)
    }

    fun fillUp() {
        val f = filling?.takeIf { !it.lifted } ?: return
        f.lifted = true
        endTolerance()
        if (!f.busy) commitFill(f)
    }

    // Takes back a fill whose touch turned out to be none (pinch, palm); also its tolerance.
    fun cancelFill() {
        val f = filling ?: return
        filling = null
        fillTolerance = f.from
        endTolerance()
        invalidate()
    }

    private fun endTolerance() {
        removeCallbacks(showTolerance)
        onFillTolerance(null)
    }

    private fun commitFill(f: LiveFill) {
        val op = f.shown
        filling = null
        if (op == null || layers.none { it === f.layer || it.mask === f.layer }) return
        // Floating pixels go down first, so the fill lands after the transform in the history as on screen.
        commitSelection()
        push(op)
    }

    private var flooding = false

    // The layer marked as reference, if any (adjustment layers have no pixels to read).
    val referenceLayer: Layer? get() = layers.firstOrNull { it.reference && it.adjust == null }

    // Where fill, magic wand and color range read colors for target: the reference layer, else the whole picture
    // ("Bild als Ganzes füllen") or the target itself. exported = the bitmap is a fresh copy the caller recycles.
    // A layer mask being painted keeps reading itself: its alpha has nothing to do with the reference's lines.
    private fun fillSource(target: Layer): Pair<Bitmap, Boolean> {
        val ref = referenceLayer
        if (ref != null && layers.any { it === target }) return ref.bitmap to false
        return if (fillAll) export() to true else target.bitmap to false
    }

    // The pixels a fill for l reads, or null (and a note) without the memory for them. Read on the UI thread: drawing
    // goes on meanwhile and must not change them under the fill.
    private fun fillPixels(l: Layer): IntArray? {
        val (src, exported) = fillSource(l)
        val w = src.width
        val h = src.height
        return try {
            IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        } catch (e: OutOfMemoryError) {
            onNote("Zu wenig Speicher zum Füllen")
            null
        } finally {
            if (exported) src.recycle()
        }
    }

    // Flood fill for the magic wand: runs on a thread, and apply() gets the result back on the UI thread, unless
    // layer l is gone by then (deleted, other picture). One at a time; taps meanwhile are ignored. A fill that takes
    // a while shows a note.
    private fun floodLater(x: Float, y: Float, l: Layer, apply: (Triple<Bitmap, Int, Int>) -> Unit) {
        if (flooding || filling != null || x < 0 || y < 0 || x >= docW || y >= docH) return
        val px = fillPixels(l) ?: return
        val w = docW
        val h = docH
        val tol = fillTolerance
        val gap = fillGap
        flooding = true
        val slow = Runnable { onNote("Wird berechnet…") }
        postDelayed(slow, FILL_NOTE_MS)
        Thread {
            val r = runCatching {
                if (gap == 0) floodFill(px, w, h, x.toInt(), y.toInt(), tol)
                else gapFill(px, w, h, x.toInt(), y.toInt(), tol, gap).let { Triple(it.bitmap(), it.left, it.top) }
            }
            post {
                removeCallbacks(slow)
                flooding = false
                r.exceptionOrNull()?.let { onNote("Füllen fehlgeschlagen: ${it.message ?: it.javaClass.simpleName}") }
                val m = r.getOrNull() ?: return@post
                if (layers.any { it === l || it.mask === l }) apply(m)
            }
        }.start()
    }

    // Pen tilt as 0 (upright) .. 1 (flat). h = history index, -1 = current sample. Fingers report 0.
    private fun tiltOf(e: MotionEvent, i: Int, h: Int): Float {
        val rad = if (h < 0) e.getAxisValue(MotionEvent.AXIS_TILT, i) else e.getHistoricalAxisValue(MotionEvent.AXIS_TILT, i, h)
        return (rad / (PI / 2).toFloat()).coerceIn(0f, 1f)
    }

    // Smudged pixels can't be taken back, so points that may still move wait (finishStroke draws the last ones).
    private fun drawDirect() {
        val d = direct ?: return
        strokeRenderer.smudgeMore(d, complete = false, limit = settled(d.stroke))
        liveTiles?.update()
    }

    private fun finishStroke(s: Stroke) {
        s.clone?.let { c ->
            s.clone = cropClone(s, c)
            s.points.lastOrNull()?.let { cloneEnd = PointF(it.x, it.y) }
            if (!cloneAligned) cloneOffset = null // the next stroke reads from the source again
        }
        val d = direct
        if (d == null) {
            push(s)
        } else {
            // Already in the layer up to the last point; draw the rest and record it.
            strokeRenderer.smudgeMore(d, complete = true)
            history.add(s)
            redoStack.clear()
            checkpoint(s.layer)
            invalidate()
            onEdit()
        }
        current = null
    }

    private fun layerOps(l: Layer) = history.filter { it.layer === l && it !is Structure && it !is Resize && it !is Select && it !is Setting }

    // Pixels of a layer after its first n ops. All layers' checkpoints, oldest first; those of one layer have rising n.
    private class Checkpoint(val layer: Layer, val n: Int, val bitmap: Bitmap)
    private val checkpoints = ArrayList<Checkpoint>()
    // Cropped pixels of op.layer right before op was drawn: lets undo restore a stroke/fill in ~1 ms without
    // replaying earlier strokes (PAINT-19). Shares the checkpointBytes memory budget with checkpoints.
    private class UndoPatch(val op: Op, val layer: Layer, val left: Int, val top: Int, val bitmap: Bitmap)
    private val undoPatches = ArrayList<UndoPatch>()
    private val patchRestorePaint = Paint().apply { blendMode = BlendMode.SRC }
    private val patchBounds = RectF()
    private val checkpointBytes by lazy {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        (info.totalMem / CHECKPOINT_RAM_SHARE).coerceIn(MIN_CHECKPOINT_BYTES, MAX_CHECKPOINT_BYTES)
    }

    private fun undoMemoryBytes(): Long =
        checkpoints.sumOf { it.bitmap.allocationByteCount.toLong() } +
            undoPatches.sumOf { it.bitmap.allocationByteCount.toLong() }

    private fun trimUndoMemory() {
        while (undoMemoryBytes() > checkpointBytes) {
            val redundantCp = checkpoints.firstOrNull { c -> checkpoints.last { it.layer === c.layer } !== c }
            if (redundantCp != null) {
                checkpoints.remove(redundantCp)
                redundantCp.bitmap.recycle()
                continue
            }
            if (undoPatches.size > 1) {
                undoPatches.removeAt(0).bitmap.recycle()
                continue
            }
            if (checkpoints.size > 1) {
                checkpoints.removeAt(0).bitmap.recycle()
                continue
            }
            break
        }
    }

    // Saves the cropped layer pixels that op is about to overwrite so undo can restore them directly.
    private fun saveUndoPatch(op: Op) {
        val bmp = op.layer.bitmap
        val l: Int
        val t: Int
        val r: Int
        val b: Int
        when (op) {
            is Stroke -> {
                if (op.brush.smudge > 0f && !op.erase) return
                StrokeRenderer.strokeBounds(op, patchBounds)
                if (patchBounds.isEmpty) return
                l = floor(patchBounds.left - 2f).toInt().coerceIn(0, bmp.width)
                t = floor(patchBounds.top - 2f).toInt().coerceIn(0, bmp.height)
                r = ceil(patchBounds.right + 2f).toInt().coerceIn(0, bmp.width)
                b = ceil(patchBounds.bottom + 2f).toInt().coerceIn(0, bmp.height)
            }
            is Fill -> {
                l = op.left.coerceIn(0, bmp.width)
                t = op.top.coerceIn(0, bmp.height)
                r = (op.left + op.area.width).coerceIn(0, bmp.width)
                b = (op.top + op.area.height).coerceIn(0, bmp.height)
            }
            else -> return
        }
        val rw = r - l
        val rh = b - t
        if (rw <= 0 || rh <= 0) return
        val copy = try {
            Bitmap.createBitmap(bmp, l, t, rw, rh)
        } catch (_: OutOfMemoryError) {
            null
        } ?: return
        undoPatches.add(UndoPatch(op, op.layer, l, t, copy))
        trimUndoMemory()
    }

    private fun restoreUndoPatch(op: Op): Boolean {
        val idx = undoPatches.indexOfLast { it.op === op && it.layer === op.layer }
        if (idx < 0) return false
        val patch = undoPatches.removeAt(idx)
        val count = layerOps(op.layer).size
        checkpoints.removeAll { c -> (c.layer === op.layer && c.n > count).also { if (it) c.bitmap.recycle() } }
        op.layer.canvas.drawBitmap(patch.bitmap, patch.left.toFloat(), patch.top.toFloat(), patchRestorePaint)
        patch.bitmap.recycle()
        invalidate()
        return true
    }

    private fun dropUndoPatch(op: Op) {
        val idx = undoPatches.indexOfLast { it.op === op }
        if (idx >= 0) undoPatches.removeAt(idx).bitmap.recycle()
    }

    private fun clearUndoPatches() {
        undoPatches.forEach { it.bitmap.recycle() }
        undoPatches.clear()
    }

    // How long an op takes to replay, in plain strokes, roughly. Filters, liquify and slow brush strokes (e.g.
    // large airbrush) scale up so checkpoints land right after them.
    private fun weight(op: Op) = when {
        op is Filter || op is Liquify -> CHECKPOINT_EVERY
        op.renderMs >= 0L -> weightFromRenderMs(op.renderMs, MS_PER_WEIGHT, CHECKPOINT_EVERY)
        op is Stroke && op.brush.smudge > 0f && !op.erase -> CHECKPOINT_EVERY / 5
        else -> 1
    }

    // After an op is drawn into its layer: keeps a copy of the pixels if replaying from the last one got slow.
    // ops = the layer's ops drawn so far.
    private fun checkpoint(l: Layer, ops: List<Op> = layerOps(l)) {
        val last = checkpoints.lastOrNull { it.layer === l }?.n ?: 0
        if (ops.subList(last, ops.size).sumOf { weight(it) } < CHECKPOINT_EVERY) return
        saveCheckpoint(l, ops.size)
    }

    private fun saveCheckpoint(l: Layer, n: Int) {
        val b = try {
            l.bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } catch (_: OutOfMemoryError) {
            null // undo is slower without it, nothing else
        } ?: return
        checkpoints.add(Checkpoint(l, n, b))
        checkpoints.filter { it.layer === l }.dropLast(MAX_CHECKPOINTS).forEach { c ->
            checkpoints.remove(c)
            c.bitmap.recycle()
        }
        trimUndoMemory()
    }

    // Undo fallback: start from the newest checkpoint that is still in the history (or the base), replay the ops after it.
    private fun rebuild(l: Layer) {
        val ops = layerOps(l)
        val opSet = ops.toHashSet()
        undoPatches.removeAll { p -> (p.layer === l && p.op !in opSet).also { if (it) p.bitmap.recycle() } }
        checkpoints.removeAll { c -> (c.layer === l && c.n > ops.size).also { if (it) c.bitmap.recycle() } }
        val canvas = l.canvas // makes l.base, so before erasing
        l.bitmap.eraseColor(Color.TRANSPARENT)
        val cp = checkpoints.lastOrNull { it.layer === l }
        val start = cp?.n ?: 0
        (cp?.bitmap ?: l.base)?.let { canvas.drawBitmap(it, 0f, 0f, null) }
        // Plan checkpoint positions upfront so a long replay of heavy ops only allocates the last MAX_CHECKPOINTS copies.
        val planned = planCheckpoints(ops, start)
        for (i in start until ops.size) {
            render(canvas, ops[i])
            if (i in planned) saveCheckpoint(l, i + 1)
        }
    }

    private fun planCheckpoints(ops: List<Op>, start: Int): Set<Int> =
        planCheckpointIndices(ops.map(::weight), start, CHECKPOINT_EVERY, MAX_CHECKPOINTS)

    // An op limited to a selection is drawn as plain paint into an offscreen layer, cut to the mask, and then put
    // on the layer in one go: normally, with SRC_ATOP for locked transparency, or with DST_OUT to erase.
    // Smudge strokes apply their mask and lock themselves, pixel by pixel.
    // ink: the start of op already drawn, for the stroke in progress.
    private fun render(canvas: Canvas, op: Op, ink: Ink? = null) {
        val t0 = if (ink == null) System.nanoTime() else 0L
        val mask = when (op) {
            is Stroke -> op.mask.takeIf { op.brush.smudge == 0f || op.erase }
            is Gradient -> op.mask
            else -> null
        }
        if (mask == null) {
            draw(canvas, op, plain = false, ink)
        } else {
            val erase = op is Stroke && op.erase || op is Gradient && op.erase
            val lock = op is Stroke && op.lockAlpha || op is Gradient && op.lockAlpha
            stencilPaint.blendMode = when {
                erase -> BlendMode.DST_OUT
                lock -> BlendMode.SRC_ATOP
                else -> BlendMode.SRC_OVER
            }
            canvas.saveLayer(null, stencilPaint)
            draw(canvas, op, plain = true, ink)
            Masks.keepInside(canvas, mask)
            canvas.restore()
        }
        if (ink == null) op.renderMs = (System.nanoTime() - t0) / 1_000_000L
    }

    // plain: ignore erase and lock (the caller applies them).
    private fun draw(canvas: Canvas, op: Op, plain: Boolean, ink: Ink?) {
        when (op) {
            is Clear -> if (op.mask == null) {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            } else {
                canvas.drawBitmap(op.mask, 0f, 0f, dstOutPaint)
            }
            is Transform -> {
                val r = op.place.r
                val lifted = Masks.lift(op.layer.bitmap, op.mask, r)
                if (op.mask != null) {
                    canvas.drawBitmap(op.mask, 0f, 0f, dstOutPaint)
                } else {
                    canvas.save()
                    canvas.clipRect(r)
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    canvas.restore()
                }
                op.place.draw(canvas, lifted, bitmapPaint)
                lifted.recycle()
            }
            is Stroke -> strokeRenderer.drawFinished(canvas, if (plain) op.plainCopy() else op, ink)
            is Fill -> {
                opPaint.shader = null
                opPaint.color = op.color
                opPaint.blendMode = if (op.erase) BlendMode.DST_OUT else BlendMode.SRC_OVER
                val atop = op.lockAlpha && !op.erase
                if (atop) canvas.saveLayer(null, atopPaint)
                canvas.drawBitmap(op.area, op.left.toFloat(), op.top.toFloat(), opPaint)
                if (atop) canvas.restore()
            }
            is Gradient -> {
                opPaint.shader = gradientShader(op.type, op.x0, op.y0, op.x1, op.y1, op.color, op.stops)
                opPaint.blendMode = if (op.erase && !plain) BlendMode.DST_OUT else BlendMode.SRC_OVER
                val atop = op.lockAlpha && !op.erase && !plain
                if (atop) canvas.saveLayer(null, atopPaint)
                canvas.drawPaint(opPaint)
                if (atop) canvas.restore()
                opPaint.shader = null
            }
            is Filter -> {
                val out = op.result ?: Filters.apply(op.layer.bitmap, op.kind, op.params)
                op.result = null
                if (op.mask == null) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    canvas.drawBitmap(out, 0f, 0f, null)
                } else {
                    // Inside the selection the filtered pixels, outside the old ones (soft edges blend).
                    canvas.drawBitmap(op.mask, 0f, 0f, dstOutPaint)
                    canvas.saveLayer(null, null)
                    canvas.drawBitmap(out, 0f, 0f, null)
                    Masks.keepInside(canvas, op.mask)
                    canvas.restore()
                }
                out.recycle()
            }
            is Liquify -> {
                // Works on the layer bitmap directly, like smudge; canvas is that layer's canvas.
                val w = LiquifyWalker(op.layer.bitmap, op.mode, op.radius, op.strength, op.mask)
                for (p in op.points) w.add(p.x, p.y)
            }
            is Structure, is Resize, is Select, is Setting -> {}
        }
    }
}
