package de.yf.paint

import android.graphics.Bitmap
import de.yf.paint.PaintView.Fill
import de.yf.paint.PaintView.Floating
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.LiveFill
import kotlin.math.abs
import kotlin.math.roundToInt

// PaintView: flood fill.

// A color dropped at screen point (sx, sy). It fills even with the eraser on. fillMove and fillUp go on with it.
fun PaintView.dropFill(sx: Float, sy: Float): Boolean {
    if (!canDropFill || pointerId != -1) return false
    commitShape()
    val l = paintTarget()
    toDoc(sx, sy)
    return l.adjust == null && startFill(sx, pt[0], pt[1], erase = false, l)
}

internal fun PaintView.startFill(sx: Float, x: Float, y: Float, erase: Boolean, l: Layer): Boolean {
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
internal fun PaintView.runFill(f: LiveFill) {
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

fun PaintView.fillMove(sx: Float) {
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

fun PaintView.fillUp() {
    val f = filling?.takeIf { !it.lifted } ?: return
    f.lifted = true
    endTolerance()
    if (!f.busy) commitFill(f)
}

// Takes back a fill whose touch turned out to be none (pinch, palm); also its tolerance.
fun PaintView.cancelFill() {
    val f = filling ?: return
    filling = null
    fillTolerance = f.from
    endTolerance()
    invalidate()
}

internal fun PaintView.endTolerance() {
    removeCallbacks(showTolerance)
    onFillTolerance(null)
}

internal fun PaintView.commitFill(f: LiveFill) {
    val op = f.shown
    filling = null
    if (op == null || layers.none { it === f.layer || it.mask === f.layer }) return
    // Floating pixels go down first, so the fill lands after the transform in the history as on screen.
    commitSelection()
    push(op)
}

// Where fill, magic wand and color range read colors for target: the reference layer, else the whole picture
// ("Bild als Ganzes füllen") or the target itself. exported = the bitmap is a fresh copy the caller recycles.
// A layer mask being painted keeps reading itself: its alpha has nothing to do with the reference's lines.
internal fun PaintView.fillSource(target: Layer): Pair<Bitmap, Boolean> {
    val ref = referenceLayer
    if (ref != null && layers.any { it === target }) return ref.bitmap to false
    return if (fillAll) export() to true else target.bitmap to false
}

// The pixels a fill for l reads, or null (and a note) without the memory for them. Read on the UI thread: drawing
// goes on meanwhile and must not change them under the fill.
internal fun PaintView.fillPixels(l: Layer): IntArray? {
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
internal fun PaintView.floodLater(x: Float, y: Float, l: Layer, apply: (Triple<Bitmap, Int, Int>) -> Unit) {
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
