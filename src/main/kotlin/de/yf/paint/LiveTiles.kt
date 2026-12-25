package de.yf.paint

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect

// The layer a smudge or liquify stroke is working on, for the screen. Such a stroke changes the layer's own pixels all
// the time, and drawing a changed bitmap sends all of it to the GPU again in every frame. So the layer is drawn in
// tiles: from the GPU copy made before the stroke, or, where the stroke has been, from a new GPU copy of just that tile.
// base: the GPU copy of `layer` as it was when the stroke started. UI thread only.
class LiveTiles(val layer: Bitmap, private val base: Bitmap) {
    private val columns = (layer.width + TILE - 1) / TILE
    private val rows = (layer.height + TILE - 1) / TILE
    private val tiles = arrayOfNulls<Bitmap>(columns * rows)
    private val dirty = HashSet<Int>()
    private val r = Rect()

    // These pixels (left, top, right, bottom) changed.
    fun mark(l: Int, t: Int, right: Int, bottom: Int) {
        for (y in t / TILE..(bottom - 1) / TILE) for (x in l / TILE..(right - 1) / TILE) dirty += y * columns + x
    }

    // Copies the changed tiles. Not while a frame is being drawn: hardware copies made there can blacken the window.
    fun update() {
        for (i in dirty) {
            place(i)
            val part = Bitmap.createBitmap(layer, r.left, r.top, r.width(), r.height())
            // The old copy is dropped, not recycled: a frame still being drawn may use it.
            tiles[i] = part.copy(Bitmap.Config.HARDWARE, false) ?: part
        }
        dirty.clear()
    }

    fun draw(canvas: Canvas, paint: Paint?) {
        for (i in tiles.indices) {
            place(i)
            val t = tiles[i]
            if (t != null) canvas.drawBitmap(t, r.left.toFloat(), r.top.toFloat(), paint) else canvas.drawBitmap(base, r, r, paint)
        }
    }

    private fun place(i: Int) {
        val x = i % columns * TILE
        val y = i / columns * TILE
        r.set(x, y, minOf(x + TILE, layer.width), minOf(y + TILE, layer.height))
    }

    private companion object {
        const val TILE = 256
    }
}
