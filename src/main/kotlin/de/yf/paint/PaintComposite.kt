package de.yf.paint

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import de.yf.paint.PaintView.Adjust
import de.yf.paint.PaintView.ClipBase
import de.yf.paint.PaintView.CpuEffectCache
import de.yf.paint.PaintView.EffectCache
import de.yf.paint.PaintView.FilterCache
import de.yf.paint.PaintView.Floating
import de.yf.paint.PaintView.Group
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Mode
import de.yf.paint.PaintView.Op
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// PaintView: putting the layers together for the screen and for export.

internal fun PaintView.clearStackCaches() {
    fullCache.clear()
    belowCache.clear()
    aboveCache.clear()
}

internal fun PaintView.clearEffectCaches() {
    effectCaches.values.forEach { it.clear() }
    effectCaches.clear()
    cpuEffectCaches.clear()
    gpuStrokeEffects.clear()
    gpuTintBlurEffects.clear()
}

internal fun PaintView.cachedStrokeEffect(st: LayerStroke): RenderEffect? {
    val dim = (docW.toLong() shl 32) or (docH.toLong() and 0xFFFFFFFFL)
    gpuStrokeEffects[st]?.takeIf { it.first == dim }?.let { return it.second }
    val fx = Effects.strokeEffect(st, docW, docH) ?: return null
    gpuStrokeEffects[st] = dim to fx
    return fx
}

internal fun PaintView.cachedTintBlurEffect(keyObj: Any, color: Int, blur: Float): RenderEffect? {
    gpuTintBlurEffects[keyObj]?.let { return it }
    val fx = Effects.tintBlurEffect(color, blur) ?: return null
    gpuTintBlurEffects[keyObj] = fx
    return fx
}

// Draws drop shadow, outer glow, outline, and finally `srcNode` onto hardware canvas `c`.
internal fun PaintView.recordGpuEffects(c: Canvas, srcNode: RenderNode, fx: LayerEffects) {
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
internal fun PaintView.canCacheAbove(slice: List<Layer>): Boolean {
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
internal fun PaintView.compositeScreen(canvas: Canvas) {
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
internal fun PaintView.composite(canvas: Canvas, live: Boolean, withPaper: Boolean = true) = drawLayers(canvas, layers, live, null, withPaper)

// Keeps only what lies inside the base, in the offscreen layer just being drawn. A group's shape is what its layers
// make together, without the group's own opacity (a layer's own opacity doesn't count either).
internal fun PaintView.clipToBase(canvas: Canvas, base: ClipBase, live: Boolean) {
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
internal fun PaintView.drawSingleLayer(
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
internal fun PaintView.drawLayerContent(canvas: Canvas, l: Layer, m: Layer?, liveOp: Op?, fl: Floating?) {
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
internal fun PaintView.drawLayerWithEffects(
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
internal fun PaintView.drawLayers(target: Canvas, list: List<Layer>, live: Boolean, g: Group?, withPaper: Boolean = true) {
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
internal fun PaintView.applyAdjustMasks(canvas: Canvas, a: Layer, clipBase: ClipBase?, liveMaskOp: Op?, live: Boolean) {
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
internal fun PaintView.openAdjust(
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

internal fun PaintView.openFilter(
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

// A filter kind on the GPU, or null where there is none (blur needs Android 12, the shaders Android 13).
internal fun PaintView.filterEffect(adj: Adjust): RenderEffect? {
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

internal fun PaintView.lutEffect(adj: Adjust, table: IntArray): RenderEffect = lutEffects.getOrPut(adj) {
    val lut = Bitmap.createBitmap(IntArray(256) { Color.rgb(table[it], table[it], table[it]) }, 256, 1, Bitmap.Config.ARGB_8888)
    val shader = RuntimeShader(LUT_SHADER).apply {
        setInputShader("lut", BitmapShader(lut, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_NEAREST
        })
    }
    RenderEffect.createRuntimeShaderEffect(shader, "content")
}

internal fun PaintView.gradMapEffect(adj: Adjust, colors: IntArray): RenderEffect = lutEffects.getOrPut(adj) {
    val lut = Bitmap.createBitmap(colors, 256, 1, Bitmap.Config.ARGB_8888)
    val shader = RuntimeShader(GRAD_MAP_SHADER).apply {
        setInputShader("lut", BitmapShader(lut, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_NEAREST
        })
    }
    RenderEffect.createRuntimeShaderEffect(shader, "content")
}

fun PaintView.flashLayer(l: Layer) {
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

internal fun PaintView.drawFlash(canvas: Canvas, l: Layer) {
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

fun PaintView.small(b: Bitmap): Bitmap {
    val gen = b.generationId
    smalls[b]?.let { (g, s) -> if (g == gen) return s }
    val k = SMALL_SIDE.toFloat() / maxOf(b.width, b.height)
    val s = if (k >= 1f) b else Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).roundToInt()), maxOf(1, (b.height * k).roundToInt()), true)
    smalls[b] = gen to s
    return s
}

// A layer's (or mask's) pixels over the whole document, from its GPU copy or small copy where one is used.
internal fun PaintView.drawPixels(canvas: Canvas, b: Bitmap, paint: Paint?) {
    if (hwFrame) liveTiles?.takeIf { it.layer === b }?.let { return it.draw(canvas, paint) }
    val s = shown(b)
    if (s.width == b.width && s.height == b.height) canvas.drawBitmap(s, 0f, 0f, paint) else canvas.drawBitmap(s, null, docRect, paint)
}

internal fun PaintView.shown(b: Bitmap): Bitmap {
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

// White under black, visible on any background at any zoom.
internal fun PaintView.outline(canvas: Canvas, p: Path, zoom: Float) {
    linePaint.color = Color.WHITE
    linePaint.strokeWidth = 4f / zoom
    canvas.drawPath(p, linePaint)
    linePaint.color = Color.BLACK
    linePaint.strokeWidth = 2f / zoom
    canvas.drawPath(p, linePaint)
}
