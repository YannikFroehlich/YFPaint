package de.yf.paint

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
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
import android.graphics.RectF
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.input.motionprediction.MotionEventPredictor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

// Calibration knobs: 1 = raw input, lower = less jitter.
internal const val PRESSURE_SMOOTHING = 0.4f
internal const val VELOCITY_SMOOTHING = 0.2f
// Pen speed (screen px per ms) that counts as full speed for velocity dynamics.
internal const val VELOCITY_FULL = 4f
private const val MIN_ZOOM = 0.1f
private const val MAX_ZOOM = 16f
// Longest side of the small layer copies for previews; the timelapse frames (FRAME_SIDE) are this big.
internal const val SMALL_SIDE = 1280

// Filter adjustments on the GPU (PaintView.filterEffect), one shader for four kinds; blur is a plain RenderEffect.
// kind 0 sharpen (a = sigma, amount), 1 motion blur (a = radius, direction), 2 noise (a = amount, color), 3 pixelate
// (a = block size). Colors are premultiplied, as content.eval gives them. Sharpen and pixelate sample a grid instead
// of every pixel, and noise is a hash, not the CPU filter's random sequence: close to the exported picture, not equal.
internal const val FILTER_SHADER = """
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
internal const val LUT_SHADER = """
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
internal const val GRAD_MAP_SHADER = """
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
internal const val FLASH_MS = 1000L
private const val FLASH_COLOR = 0xFF3D7BFF.toInt()
internal const val FLASH_GLOW_PX = 14f
internal const val FLASH_GLOW_GAIN = 3f
internal const val FLASH_DIM = 0.72f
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
internal const val CHECKPOINT_EVERY = 25
internal const val MS_PER_WEIGHT = 8L
// ponytail: checkpoints are full-size bitmap copies (~18 MB each); fewer per layer = less memory, slower deep undo.
internal const val MAX_CHECKPOINTS = 8
// All checkpoints together may take this share of the device's memory, within these limits.
private const val CHECKPOINT_RAM_SHARE = 16
private const val MIN_CHECKPOINT_BYTES = 128L shl 20
private const val MAX_CHECKPOINT_BYTES = 512L shl 20
// Holding the pen still this long at the end of a stroke turns it into a line, ellipse, rectangle or triangle.
internal const val SHAPE_HOLD_MS = 450L
// Undo and redo that would take at least this long run on a thread.
internal const val SLOW_REPLAY_MS = 100L
// A flood fill (or undo) still running after this long says so in a note.
internal const val FILL_NOTE_MS = 300L
// Dragging a fill sideways this far changes its tolerance by 100 %.
internal const val FILL_DRAG_DP = 400
// Screen distance within which the pen grabs a transform handle or closes a polygon.
internal const val GRAB_PX = 48f
// Screen distance of a shape's rotation handle above its top edge.
internal const val SHAPE_ROT_HANDLE_PX = 42f
private const val SHAPE_DRAG_MOVE = -2
// Screen distance the pen moves before a snapping stroke picks the guide line it follows.
internal const val SNAP_DECIDE_PX = 12f
// Ruler: width of its band on screen, and how far beyond its edge a stroke may start and still run along it.
internal const val RULER_WIDTH_PX = 150f
internal const val RULER_REACH_PX = 50f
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
    internal class Floating(val lifted: List<Pair<Layer, Bitmap>>, val mask: Bitmap?, val place: Placement) {
        fun of(l: Layer) = lifted.firstOrNull { it.first === l }?.second
        fun recycle() = lifted.forEach { it.second.recycle() }
    }

    // Front-buffered layer for the stroke in progress; null = draw it here (slower, but always exact).
    var wet: WetLayer? = null
    internal var wetActive = false
    internal var wetSent = 0
    // Android 14+: system predictor; before (this tablet, Android 13): Kalman filter from the library.
    internal val predictor = MotionEventPredictor.newInstance(this)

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
    internal var polyPts: ArrayList<Point>? = null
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
    internal var rulerLine: FloatArray? = null
    // Two fingers hold the ruler (this gesture moves it, not the view); its unsnapped angle meanwhile.
    internal var rulerGrab = false
    private var rulerRaw = 0f
    // Guide of the stroke in progress (null = not snapping) and the line it follows, once its direction is clear.
    internal var snapGuide: Guide? = null
    internal var snapDir: PointF? = null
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
    internal var liquify: Liquify? = null
    internal var liquifyWalker: LiquifyWalker? = null
    var paper = Color.WHITE
        set(v) {
            field = v
            invalidate()
        }
    // The selection; painting, filling, clearing and transforming only affect what is inside it. null = everything.
    var selMask: Bitmap? = null
        internal set(v) {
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
        internal set
    var selCombine = SelCombine.NEW
    internal var clipboard: Pair<Bitmap, Rect>? = null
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
        internal set(v) {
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
        internal set
    var docH = 0
        internal set
    internal val docRect = RectF()
    internal var layerCount = 0
    internal val history = ArrayList<Op>()
    internal val redoStack = ArrayList<Op>()
    internal var current: Stroke? = null
    // Gradient being dragged; drawn live, recorded on pen up.
    // gradientSpec == null means active color -> transparent; non-null draws a multi-stop gradient.
    var gradientSpec: GradSpec? = null
    internal var preview: Gradient? = null
    // The operation in progress that drawing the picture has to add to its layer, if any.
    internal val liveOp: Op?
        get() = current?.takeIf { !wetActive && direct == null } ?: shapeStroke?.takeIf { shapeDrag == -1 } ?: preview ?: filling?.shown
    internal var startX = 0f
    internal var startY = 0f
    // Unsmoothed points of the brush stroke in progress; its smoothed ones are made from them (smoothLast).
    internal val raw = ArrayList<Point>()
    // Hold-to-shape: screen position the pen has been resting at, and whether the stroke became a shape.
    internal var holdX = 0f
    internal var holdY = 0f
    internal var shaped = false
    // Editable anchor-point shape created by holdToShape; stays live after pen up until tapped outside or committed.
    internal var shapeEdit: EditableShape? = null
    internal var shapeStroke: Stroke? = null
    // -1 = idle, SHAPE_DRAG_MOVE = moving whole shape, >= 0 = dragging handle index.
    internal var shapeDrag = -1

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

    internal fun applyShapePoints(s: Stroke, shape: EditableShape) {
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

    internal val holdToShape = Runnable {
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
    internal var cloneSrc: PointF? = null
    internal var cloneOffset: IntArray? = null
    internal var cloneEnd: PointF? = null // where the last clone stroke ended, for the source mark
    // Clone stamp options (tool options): read the picture as seen (all visible layers, no paper) instead of the
    // active layer; keep the offset for later strokes (false: every stroke starts reading at the source again).
    var cloneAll = false
    var cloneAligned = true
    // Selection being drawn: lasso or polygon points (polygon: the last one follows the pen), rect/ellipse corner.
    internal var selPts: ArrayList<Point>? = null
    internal var selEndX = 0f
    internal var selEndY = 0f
    internal var selDragging = false
    internal var floating: Floating? = null
    // Transform handle the pen holds; -1 = moving everything.
    private var dragHandle = -1
    internal var pointerId = -1
    // The running action (pointerId) comes from a pen, not a finger.
    private var activePen = false
    private var stylusSeen = false
    private val fingerDraws get() = fingerDrag == FingerDrag.DRAW || (fingerDrag == FingerDrag.AUTO && !stylusSeen)
    // One-finger pan (FingerDrag.PAN): its pointer, -1 = none, and where it was.
    private var panId = -1
    private var panX = 0f
    private var panY = 0f
    internal var smoothP = 0f
    internal var smoothV = 0f
    internal var lastTilt = 0f
    internal var lastSX = 0f
    internal var lastSY = 0f
    internal var lastT = 0L
    // Smudge strokes are drawn straight into their layer as they go, since they read its pixels. null = normal stroke.
    internal var direct: StrokeRenderer.Smudge? = null
    // How the layer that a smudge or liquify stroke changes gets onto the screen; null = drawn as it is, all of it again
    // in every frame (its GPU copy wasn't there when the stroke started).
    internal var liveTiles: LiveTiles? = null
    // The settled start of `current` while this view shows it (not the wet layer, not smudge).
    internal var ink: Ink? = null
    private var lastX = 0f
    private var lastY = 0f
    internal var hovering = false
    internal var hoverX = 0f
    internal var hoverY = 0f

    internal val docToScreen = Matrix()
    internal val screenToDoc = Matrix()
    internal val pt = FloatArray(2)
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
    internal var viewAnim: ValueAnimator? = null

    internal val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var tapStart = 0L
    private var tapFingers = 0
    private var tapMoved = false
    private val tapDown = HashMap<Int, PointF>()
    // Finger long press picks a color (when fingers don't draw, see fingerPick).
    private val longPress = Runnable {
        pickAt(lastX, lastY)
        release()
    }

    internal val path = Path()
    internal val strokeRenderer = StrokeRenderer().apply { onSmudged = { l, t, r, b -> markLive(l, t, r, b) } }
    internal val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    internal val layerPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    internal val maskPaint = Paint().apply { blendMode = BlendMode.DST_IN }
    internal val dstOutPaint = Paint().apply { blendMode = BlendMode.DST_OUT }
    internal val stencilPaint = Paint()
    internal val opPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    internal val atopPaint = Paint().apply { blendMode = BlendMode.SRC_ATOP }
    private val selTint = Paint().apply { color = 0x4D2060FF }
    internal val rulerFill = Paint().apply { color = 0x73303036 }
    internal val rulerLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xD0FFFFFF.toInt()
        strokeWidth = 2f
    }
    internal val rulerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
    internal val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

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

    // Moves the ruler by a document-space matrix.
    internal fun Ruler.map(m: Matrix) {
        val a = Math.toRadians(deg.toDouble())
        val p = floatArrayOf(x, y, x + cos(a).toFloat(), y + sin(a).toFloat())
        m.mapPoints(p)
        x = p[0]
        y = p[1]
        deg = Math.toDegrees(atan2(p[3] - p[1], p[2] - p[0]).toDouble()).toFloat()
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

    // What the pen paints on: the active layer, shown if it was hidden, or its mask while that is edited.
    internal fun paintTarget(): Layer {
        val layer = layers[active].also { it.visible = true; it.group?.visible = true }
        return if (editMask) layer.mask ?: layer else layer
    }

    // Which layers a transform lifts: the active one, its whole group, or all layers (adjustment layers have no pixels).
    var transformScope = TransformScope.LAYER

    // From the pen to the handle it grabbed, so the handle doesn't jump to the pen.
    internal var grabX = 0f
    internal var grabY = 0f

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

    // Undo, redo and jumps change the layer list and settings at once. The pixels follow on a thread when that takes long
    // (filters, liquify); until then the screen shows the layers as they were, and whatever reads or changes pixels
    // waits for it first (finishReplay, from commitSelection and where a touch starts to paint).
    internal class Replay(val layers: Set<Layer>, val thread: Thread, val done: () -> Unit)
    internal var replay: Replay? = null
    internal val replayNote = Runnable { onNote("Wird berechnet…") }

    // Undo steps for the history slider: position = number of done steps, size = done + undone.
    val historyPos get() = history.size
    val historySize get() = history.size + redoStack.size

    // PNGs of the layers (and masks) as last autosaved, by live bitmap: (generationId, bytes). UI thread only.
    internal val savedPngs = HashMap<Bitmap, Pair<Int, ByteArray>>()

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

    internal val fullCache = StackCache("full")
    internal val belowCache = StackCache("below")
    internal val aboveCache = StackCache("above")

    // Flattened GPU texture of a static slice of layers (all layers when idle, or below/above the active layer while
    // drawing off the wet path). Built on the GPU via RenderNode.setUseCompositingLayer, so UI animations, pan/zoom,
    // hover and lower-layer strokes don't re-composite every layer on every frame.
    internal inner class StackCache(name: String) {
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
    internal inner class EffectCache {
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

    internal class CpuEffectCache(val key: List<Any?>, val bitmap: Bitmap)
    internal val effectCaches = java.util.WeakHashMap<Layer, EffectCache>()
    internal val cpuEffectCaches = java.util.WeakHashMap<Layer, CpuEffectCache>()
    internal val gpuStrokeEffects = java.util.WeakHashMap<LayerStroke, Pair<Long, RenderEffect>>()
    internal val gpuTintBlurEffects = java.util.WeakHashMap<Any, RenderEffect>()

    // What a clipping mask clips to: a pixel layer, or all layers of a group.
    internal class ClipBase(val layers: List<Layer>, val group: Group?, val visible: Boolean)

    // Filter kinds (blur, sharpen, motion blur, noise, pixelate) need the pixels around each pixel. On screen they run
    // on the GPU (filterEffect: a RenderEffect on a RenderNode, like the table kinds), close to but not exactly the CPU
    // filter. Elsewhere (export, previews, color pick, older Android) the whole picture below is filtered on the CPU
    // (Filters.apply, the same as the filter on a layer; ~1.4 s for 4.8 MP blur on a Tab S7+, 0.25 s at preview size).
    // That result is kept per adjustment with a stamp of everything below it and made again only when the stamp
    // changes. While something below is being drawn (a stroke, a shape, a floating selection) it is made at preview
    // size and not kept.
    internal class FilterCache(val stamp: List<Any?>, val bitmap: Bitmap)
    internal val filterCaches = java.util.WeakHashMap<Adjust, FilterCache>()

    internal val filterEffects = java.util.WeakHashMap<Adjust, RenderEffect>()

    // One RenderEffect per adjustment (an Adjust never changes; editing one makes a new one), so the shader is
    // compiled once, not every frame.
    internal val lutEffects = java.util.WeakHashMap<Adjust, RenderEffect>()

    // Layer flash: after a layer is picked in the panel, the rest of the picture fades back towards the paper while the
    // layer stays in its own colors with a soft blue glow around everything on it, then all fades back. Only drawn on
    // screen, nothing in the document changes; a touch ends it.
    internal var flash: Layer? = null
    internal var flashAnim: ValueAnimator? = null
    internal var flashK = 0f // 0..1, how strongly the flash shows now
    internal var flashGlow: RenderNode? = null // the layer tinted and blurred, recorded at the flash's first frame
    internal val flashPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    internal val flashTint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = PorterDuffColorFilter(FLASH_COLOR, PorterDuff.Mode.SRC_IN)
    }

    // GPU copies of the layer bitmaps for the screen. HWUI uploads a mutable bitmap again in every frame that draws
    // it (each draw makes a new image of it), so every visible layer cost a full upload per frame (~2.5 ms at screen
    // size) whenever the view redrew: strokes off the wet path, zoom, pan, hover. A HARDWARE copy stays on the GPU and
    // is made again only when the layer's pixels changed (generationId), right after the frame that found it stale
    // (that frame draws the layer itself). Copies are dropped, not recycled: a frame still being drawn may use them.
    // An immutable software copy instead also avoids the uploads but tripled the GPU time per frame.
    internal val gpu = HashMap<Bitmap, Pair<Int, Bitmap>>()
    internal val gpuUsed = HashSet<Bitmap>()
    internal var hwFrame = false // composite() is drawing to the screen

    // Small copies of the layers (longest side SMALL_SIDE) for preview() and the panel's thumbnails, made again only
    // when a layer's pixels changed. preview() composites these instead of the full layers (a timelapse frame of six
    // layers took ~45 ms on the UI thread after every stroke). Blending scaled layers differs from scaling the blended
    // picture by less than a thumbnail shows.
    internal val smalls = HashMap<Bitmap, Pair<Int, Bitmap>>()
    internal var smallFrame = false // composite() is drawing a preview

    internal val gpuStale = LinkedHashSet<Bitmap>()
    internal val makeGpuCopies = Runnable {
        for (b in gpuStale) if (!b.isRecycled) b.copy(Bitmap.Config.HARDWARE, false)?.let { gpu[b] = b.generationId to it }
        gpuStale.clear()
        invalidate()
    }

    // Also ends the wet stroke: a finished stroke was pushed into its layer before; the wet layer moves off screen in the frame that shows it.
    // A stroke still in `current` was not finished (palm, pinch, cancel); a smudge stroke is taken out of its layer again.
    internal fun release() {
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

    private fun matrixChanged() {
        docToScreen.invert(screenToDoc)
        invalidate()
        onViewChange()
    }

    internal fun toDoc(x: Float, y: Float) {
        pt[0] = x
        pt[1] = y
        screenToDoc.mapPoints(pt)
    }

    // A fill from the touch to its end: shown at once with fillTolerance, which a sideways drag changes (right = more),
    // recorded as one Fill when the pen lifts. Color, selection and lock are taken at the touch. The work runs on a
    // thread, one tolerance at a time, always going on to the newest.
    internal inner class LiveFill(val layer: Layer, val erase: Boolean, val px: IntArray, val x: Int, val y: Int, var anchorX: Float) {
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

    internal var filling: LiveFill? = null
    internal val showTolerance = Runnable { onFillTolerance(fillTolerance) }

    // Whether a color dropped on the picture fills there (dropping from the color chip, MainActivity).
    val canDropFill get() = mode == Mode.DRAW && tool == Tool.FILL

    internal var flooding = false

    // The layer marked as reference, if any (adjustment layers have no pixels to read).
    val referenceLayer: Layer? get() = layers.firstOrNull { it.reference && it.adjust == null }

    // Pixels of a layer after its first n ops. All layers' checkpoints, oldest first; those of one layer have rising n.
    internal class Checkpoint(val layer: Layer, val n: Int, val bitmap: Bitmap)
    internal val checkpoints = ArrayList<Checkpoint>()
    // Cropped pixels of op.layer right before op was drawn: lets undo restore a stroke/fill in ~1 ms without
    // replaying earlier strokes (PAINT-19). Shares the checkpointBytes memory budget with checkpoints.
    internal class UndoPatch(val op: Op, val layer: Layer, val left: Int, val top: Int, val bitmap: Bitmap)
    internal val undoPatches = ArrayList<UndoPatch>()
    internal val patchRestorePaint = Paint().apply { blendMode = BlendMode.SRC }
    internal val patchBounds = RectF()
    internal val checkpointBytes by lazy {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        (info.totalMem / CHECKPOINT_RAM_SHARE).coerceIn(MIN_CHECKPOINT_BYTES, MAX_CHECKPOINT_BYTES)
    }
}
