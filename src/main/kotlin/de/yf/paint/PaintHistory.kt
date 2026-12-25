package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PorterDuff
import de.yf.paint.PaintView.Checkpoint
import de.yf.paint.PaintView.Clear
import de.yf.paint.PaintView.Fill
import de.yf.paint.PaintView.Filter
import de.yf.paint.PaintView.Gradient
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Liquify
import de.yf.paint.PaintView.Mode
import de.yf.paint.PaintView.Op
import de.yf.paint.PaintView.Replay
import de.yf.paint.PaintView.Resize
import de.yf.paint.PaintView.Select
import de.yf.paint.PaintView.Setting
import de.yf.paint.PaintView.Stroke
import de.yf.paint.PaintView.Structure
import de.yf.paint.PaintView.Transform
import de.yf.paint.PaintView.UndoPatch
import kotlin.math.ceil
import kotlin.math.floor

// PaintView: undo, redo, checkpoints and drawing an op into its layer.

internal fun PaintView.replay(layers: Set<Layer>, slow: Boolean, work: () -> Unit, done: () -> Unit) {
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

fun PaintView.finishReplay() {
    val r = replay ?: return
    r.thread.join()
    replay = null
    removeCallbacks(replayNote)
    r.done()
    invalidate()
}

// About how long drawing these ops again takes, in ms. Filters are timed with their result at hand, so they don't count.
internal fun PaintView.replayMs(ops: List<Op>) = ops.sumOf { if (it is Filter || it is Liquify) SLOW_REPLAY_MS else it.renderMs.coerceAtLeast(0) }

internal fun PaintView.rebuildAll(layers: Set<Layer>, done: () -> Unit) = replay(
    layers,
    slow = layers.sumOf { l -> layerOps(l).let { ops -> replayMs(ops.drop(checkpoints.lastOrNull { it.layer === l && it.n <= ops.size }?.n ?: 0)) } } >= SLOW_REPLAY_MS,
    work = { layers.forEach(::rebuild) },
    done = done,
)

// Draws these ops, which are in the history already, each with its layer's ops up to it.
internal fun PaintView.redraw(ops: List<Pair<Op, List<Op>>>, done: () -> Unit) = replay(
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
fun PaintView.undo() {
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

fun PaintView.redo() {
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
internal fun PaintView.undoState(op: Op): Boolean = when (op) {
    is Structure -> { setLayers(op.before, op.activeBefore, op.groupsBefore); false }
    is Resize -> { setFrame(op, after = false); false }
    is Select -> { selMask = op.before; false }
    is Setting -> { op.set(false); invalidate(); false }
    is Transform -> { op.mask?.let { selMask = it }; true }
    else -> true
}

internal fun PaintView.redoState(op: Op): Boolean = when (op) {
    is Structure -> { setLayers(op.after, op.activeAfter, op.groupsAfter); false }
    is Resize -> { setFrame(op, after = true); false }
    is Select -> { selMask = op.after; false }
    is Setting -> { op.set(true); invalidate(); false }
    is Transform -> { op.mask?.let { selMask = transformMask(it, op.place) }; true }
    else -> true
}

// Name of step i (0 = oldest), done or undone.
fun PaintView.stepLabel(i: Int): String {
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
fun PaintView.goTo(n: Int) {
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

internal fun PaintView.push(op: Op) {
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

internal fun PaintView.layerOps(l: Layer) = history.filter { it.layer === l && it !is Structure && it !is Resize && it !is Select && it !is Setting }

internal fun PaintView.undoMemoryBytes(): Long =
    checkpoints.sumOf { it.bitmap.allocationByteCount.toLong() } +
        undoPatches.sumOf { it.bitmap.allocationByteCount.toLong() }

internal fun PaintView.trimUndoMemory() {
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
internal fun PaintView.saveUndoPatch(op: Op) {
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

internal fun PaintView.restoreUndoPatch(op: Op): Boolean {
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

internal fun PaintView.dropUndoPatch(op: Op) {
    val idx = undoPatches.indexOfLast { it.op === op }
    if (idx >= 0) undoPatches.removeAt(idx).bitmap.recycle()
}

internal fun PaintView.clearUndoPatches() {
    undoPatches.forEach { it.bitmap.recycle() }
    undoPatches.clear()
}

// How long an op takes to replay, in plain strokes, roughly. Filters, liquify and slow brush strokes (e.g.
// large airbrush) scale up so checkpoints land right after them.
internal fun PaintView.weight(op: Op) = when {
    op is Filter || op is Liquify -> CHECKPOINT_EVERY
    op.renderMs >= 0L -> weightFromRenderMs(op.renderMs, MS_PER_WEIGHT, CHECKPOINT_EVERY)
    op is Stroke && op.brush.smudge > 0f && !op.erase -> CHECKPOINT_EVERY / 5
    else -> 1
}

// After an op is drawn into its layer: keeps a copy of the pixels if replaying from the last one got slow.
// ops = the layer's ops drawn so far.
internal fun PaintView.checkpoint(l: Layer, ops: List<Op> = layerOps(l)) {
    val last = checkpoints.lastOrNull { it.layer === l }?.n ?: 0
    if (ops.subList(last, ops.size).sumOf { weight(it) } < CHECKPOINT_EVERY) return
    saveCheckpoint(l, ops.size)
}

internal fun PaintView.saveCheckpoint(l: Layer, n: Int) {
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
internal fun PaintView.rebuild(l: Layer) {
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

internal fun PaintView.planCheckpoints(ops: List<Op>, start: Int): Set<Int> =
    planCheckpointIndices(ops.map(::weight), start, CHECKPOINT_EVERY, MAX_CHECKPOINTS)

// An op limited to a selection is drawn as plain paint into an offscreen layer, cut to the mask, and then put
// on the layer in one go: normally, with SRC_ATOP for locked transparency, or with DST_OUT to erase.
// Smudge strokes apply their mask and lock themselves, pixel by pixel.
// ink: the start of op already drawn, for the stroke in progress.
internal fun PaintView.render(canvas: Canvas, op: Op, ink: Ink? = null) {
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
internal fun PaintView.draw(canvas: Canvas, op: Op, plain: Boolean, ink: Ink?) {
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
