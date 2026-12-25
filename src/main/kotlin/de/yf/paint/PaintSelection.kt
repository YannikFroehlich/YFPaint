package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.RectF
import de.yf.paint.PaintView.Fill
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Mode
import de.yf.paint.PaintView.Point
import de.yf.paint.PaintView.Select
import kotlin.math.hypot

// PaintView: drawing and changing the selection, clipboard.

// The selection shape being drawn right now, if any.
internal fun PaintView.selectionOutline(): Path? {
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

internal fun PaintView.selShapePath() = Path().apply {
    val r = RectF(minOf(startX, selEndX), minOf(startY, selEndY), maxOf(startX, selEndX), maxOf(startY, selEndY))
    if (selTool == SelTool.ELLIPSE) addOval(r, Path.Direction.CW) else addRect(r, Path.Direction.CW)
}

// The next pen touches draw a selection with this tool; when it is done, the view goes back to drawing.
fun PaintView.startSelect(t: SelTool) {
    commitSelection()
    selTool = t
    selPts = null
    mode = Mode.SELECT
    invalidate()
}

fun PaintView.cancelSelect() {
    selPts = null
    if (mode == Mode.SELECT) mode = Mode.DRAW
    invalidate()
}

internal fun PaintView.selectDown(sx: Float, sy: Float) {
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

internal fun PaintView.selectUp() {
    when (selTool) {
        SelTool.LASSO -> selPts?.takeIf { it.size >= 3 }?.let { finishSelection(Masks.fromPath(docW, docH, polyPath(it))) }
        SelTool.RECT, SelTool.ELLIPSE -> {
            selDragging = false
            if (hypot(selEndX - startX, selEndY - startY) > 2) finishSelection(Masks.fromPath(docW, docH, selShapePath()))
        }
        else -> {}
    }
}

internal fun PaintView.polyPath(pts: List<Point>) = Path().apply {
    moveTo(pts[0].x, pts[0].y)
    for (q in pts) lineTo(q.x, q.y)
    close()
}

// New area combined with the current selection (new, add, subtract, intersect). Selecting goes on until
// cancelSelect(), so several areas can be added one after the other.
internal fun PaintView.finishSelection(area: Bitmap) {
    select(Masks.combine(selMask, area, selCombine), "Auswahl (${selTool.label})")
    selPts = null
}

// Sets the selection as an undo step. Not an edit of the picture (the selection isn't saved), so no onEdit.
internal fun PaintView.select(m: Bitmap?, label: String) {
    if (m == null && selMask == null) return
    history.add(Select(layers[active], selMask, m, label))
    redoStack.clear()
    selMask = m
}

fun PaintView.selectAll() {
    commitSelection()
    select(Masks.full(docW, docH), "Alles auswählen")
}

fun PaintView.deselect() {
    commitSelection()
    select(null, "Auswahl aufheben")
}

fun PaintView.invertSelection() {
    commitSelection()
    select(Masks.invert(selMask ?: return), "Auswahl umkehren")
}

// A selection made from the current one (soft edge, grow, shrink) as an undo step.
fun PaintView.changeSelection(m: Bitmap, label: String) {
    commitSelection()
    select(m, label)
}

// What is painted on the active layer (its alpha) as a new area, combined like one drawn with a selection tool.
fun PaintView.selectLayer() {
    commitSelection()
    select(Masks.combine(selMask, layers[active].bitmap.extractAlpha(), selCombine), "Auswahl aus Ebene")
}

// The selected pixels as a new layer above the active one: copied from the active layer, cut out of it, or copied
// from all visible layers (merged, without the paper). The selection stays.
// ponytail: cutting is two undo steps (clear, then the new layer); one op for both if that bothers.
fun PaintView.selectionToLayer(cut: Boolean = false, merged: Boolean = false) {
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

fun PaintView.fillSelection() {
    commitSelection()
    val m = selMask ?: return
    val l = target()
    if (l.adjust != null) return
    push(Fill(l, m, 0, 0, color, false, l.lockAlpha))
}

// Selected pixels of the active layer (or the whole layer) to the clipboard. Returns them (the clipboard keeps
// them, never recycled), so MainActivity can put them on Android's clipboard too; null = nothing to copy.
fun PaintView.copySelection(): Bitmap? {
    commitSelection()
    val l = layers[active]
    val m = selMask
    val r = (if (m != null) Masks.bounds(m) else Masks.contentBounds(l.bitmap)) ?: return null
    return Masks.lift(l.bitmap, m, r).also { clipboard = it to r }
}

fun PaintView.cutSelection() = copySelection()?.also { clear() }

// The active layer's pixels inside the selection (or all it has), cropped, for a brush tip or paper made from
// them. Unlike copySelection it leaves the clipboard alone. null = nothing there.
fun PaintView.liftForShape(): Bitmap? {
    commitSelection()
    val l = layers[active]
    val m = selMask
    val r = (if (m != null) Masks.bounds(m) else Masks.contentBounds(l.bitmap)) ?: return null
    return Masks.lift(l.bitmap, m, r)
}

// The clipboard as a new layer above the active one, at the place it was copied from.
fun PaintView.paste() {
    commitSelection()
    val (b, r) = clipboard ?: return
    val full = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
    Canvas(full).drawBitmap(b, r.left.toFloat(), r.top.toFloat(), null)
    val l = Layer("Eingefügt ${++layerCount}", full, filled = true)
    insertAbove(l)
}
