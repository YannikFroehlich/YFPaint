package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import de.yf.paint.PaintView.Adjust
import de.yf.paint.PaintView.Clear
import de.yf.paint.PaintView.Filter
import de.yf.paint.PaintView.Frame
import de.yf.paint.PaintView.Group
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Project
import de.yf.paint.PaintView.Resize
import de.yf.paint.PaintView.Structure
import de.yf.paint.PaintView.Transform
import kotlin.math.roundToInt
import kotlin.math.sqrt

// PaintView: filters, adjustments, masks, canvas size, placed images, reading the finished picture.

// Small copy for filter previews: the whole picture, or just the layer the filter would change.
fun PaintView.previewSource(whole: Boolean, maxW: Int): Bitmap {
    finishReplay()
    val src = if (whole) export() else target().bitmap
    val s = minOf(1f, maxW.toFloat() / docW)
    return Bitmap.createScaledBitmap(src, maxOf(1, (docW * s).toInt()), maxOf(1, (docH * s).toInt()), true)
        .also { if (whole) src.recycle() }
}

// The layer that painting and filters work on: the active layer, or its mask while the mask is edited.
fun PaintView.target(): Layer {
    val l = layers[active]
    return if (editMask) l.mask ?: l else l
}

// Computes the filter on a background thread, then records it. The caller keeps input blocked until done()
// (a modal dialog), so the layer cannot change meanwhile. done(null) = applied, done(error) = nothing changed.
// ponytail: only the first apply runs in the background; undo/redo replay still filters on the UI thread.
fun PaintView.applyFilter(kind: FilterKind, params: FloatArray, done: (Throwable?) -> Unit) {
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
fun PaintView.addAdjustment(kind: FilterKind, params: FloatArray) {
    commitSelection()
    val l = Layer(kind.label, Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)).apply { adjust = Adjust(kind, params.copyOf()) }
    insertAbove(l)
}

// Mask and adjustment changes replace the layer with a new one (a Structure op), so undo puts the old one back.
// An adjustment layer has no pixels, so the new one shares the (empty) bitmap and keeps its mask.
fun PaintView.setAdjust(l: Layer, params: FloatArray) {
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
internal fun PaintView.withMask(l: Layer, mask: Layer?): Layer {
    if (l.adjust != null) return Layer(l.name, l.bitmap).copyProps(l).also { it.mask = mask }
    val px = l.bitmap.copy(Bitmap.Config.ARGB_8888, true)
    return Layer(l.name, px, filled = true).copyProps(l).also {
        it.mask = mask
        it.text = textOf(l)
    }
}

// The text of a text layer where it sits now, or null if the layer is no (longer) text: any op on it other than
// moving it as a whole (free transform without a selection) makes it pixels; undoing that op makes it text again.
fun PaintView.textOf(l: Layer): TextSpec? {
    val t = l.text ?: return null
    val m = Matrix(t.matrix)
    for (op in layerOps(l)) {
        if (op !is Transform || op.place.kind != TransformKind.FREE || op.mask != null) return null
        m.postConcat(op.place.matrix)
    }
    return t.copy(matrix = m)
}

// The topmost visible text layer under document point (x, y).
fun PaintView.textAt(x: Float, y: Float): Layer? = layers.asReversed().firstOrNull { l ->
    val t = textOf(l)?.takeIf { l.visible && l.group?.visible != false } ?: return@firstOrNull false
    val inv = Matrix()
    val p = floatArrayOf(x, y)
    t.matrix.invert(inv) && inv.mapPoints(p).let { p[0] in 0f..t.w.toFloat() && p[1] in 0f..t.h.toFloat() }
}

// Text layer l with new text (rendered as b by the caller, with t's size and margin; t.matrix is ignored): a new
// layer in its place at the same spot, so undo brings the old text back.
fun PaintView.editText(l: Layer, t: TextSpec, b: Bitmap) {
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
fun PaintView.addMask(fromSelection: Boolean) {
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

fun PaintView.deleteMask() {
    commitSelection()
    val l = layers[active]
    if (l.mask == null) return
    editMask = false
    restructure(layers.toMutableList().apply { set(active, withMask(l, null)) }, active)
    onChange()
}

// Bakes the mask into the pixels. Undoable: the layer is replaced by a new one.
fun PaintView.applyMask() {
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
fun PaintView.cropToSelection(): Boolean {
    commitSelection()
    val r = selMask?.let { Masks.bounds(it) } ?: return false
    val m = Matrix().apply { setTranslate(-r.left.toFloat(), -r.top.toFloat()) }
    remap("Zuschneiden", r.width(), r.height(), m)
    return true
}

// The canvas grows or shrinks around the picture, whose pixels stay as they are. alignX, alignY: where the picture
// lies in the new canvas, 0 = left or top, 0.5 = middle, 1 = right or bottom.
fun PaintView.extendCanvas(w: Int, h: Int, alignX: Float, alignY: Float) =
    remap("Leinwandgröße", w, h, Matrix().apply { setTranslate(((w - docW) * alignX).roundToInt().toFloat(), ((h - docH) * alignY).roundToInt().toFloat()) })

// By 90°.
fun PaintView.turnCanvas(clockwise: Boolean) = remap("Drehen", docH, docW, Matrix().apply {
    setRotate(if (clockwise) 90f else -90f)
    if (clockwise) postTranslate(docH.toFloat(), 0f) else postTranslate(0f, docW.toFloat())
}, effects = { it.turned(clockwise) })

fun PaintView.resizeCanvas(w: Int, h: Int) {
    val k = sqrt((w.toFloat() / docW) * (h.toFloat() / docH))
    remap("Größe ändern", w, h, Matrix().apply { setScale(w.toFloat() / docW, h.toFloat() / docH) }, k, { it.scale(k) }) {
        Bitmap.createScaledBitmap(it, w, h, true)
    }
}

// m: how document points move. pixels: a layer's pixels in the new size; as they are, moved by m, if not given.
// Runs out of memory before anything is changed.
internal fun PaintView.remap(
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

internal fun PaintView.setFrame(op: Resize, after: Boolean) {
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
fun PaintView.placeImage(b: Bitmap, x: Float, y: Float, name: String, text: TextSpec? = null) {
    commitSelection()
    val full = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
    Canvas(full).drawBitmap(b, x, y, bitmapPaint)
    editMask = false
    insertAbove(Layer(name, full, filled = true).also {
        it.text = text?.copy(matrix = Matrix().apply { setTranslate(x, y) })
    })
    startTransform(TransformKind.FREE, whole = true)
}

// Clears the selection of the active layer (or its mask), or all of it. A history entry, so undo brings it back.
fun PaintView.clear() {
    commitSelection()
    val l = target()
    if (l.adjust != null) return
    push(Clear(l, selMask))
}

// withPaper = false: transparent where nothing is painted.
fun PaintView.export(withPaper: Boolean = true): Bitmap {
    commitSelection()
    return Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888).also { composite(Canvas(it), live = false, withPaper = withPaper) }
}

// Small picture as seen, for gallery thumbnails and timelapse frames. Unlike export() it leaves a floating
// selection alone (it shows where it was lifted from).
fun PaintView.preview(maxSide: Int): Bitmap {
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

fun PaintView.rememberPng(b: Bitmap, gen: Int, png: ByteArray) {
    savedPngs[b] = gen to png
}

// Copies of all layers, safe to write on a background thread while drawing goes on. forSave: layers unchanged
// since the last autosave are not copied but carry their PNG (Layer.png), so a save copies and encodes only what
// changed (copying six screen-size layers took ~65 ms on the UI thread).
fun PaintView.snapshot(forSave: Boolean = false): Project {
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
fun PaintView.newPicture(w: Int, h: Int, paper: Int) =
    load(Project(w, h, listOf(Layer("Ebene 1", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))), 0, 1, paper))
