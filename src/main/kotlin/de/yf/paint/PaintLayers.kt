package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Paint
import de.yf.paint.PaintView.Group
import de.yf.paint.PaintView.Layer
import de.yf.paint.PaintView.Setting
import de.yf.paint.PaintView.Structure

// PaintView: the layer list and groups.

fun PaintView.addLayer() {
    val l = Layer("Ebene ${++layerCount}", Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888))
    if (layers.isEmpty()) {
        layers.add(l)
        active = 0
        invalidate()
        return
    }
    insertAbove(l)
}

fun PaintView.deleteLayer() {
    if (layers.size < 2) return
    restructure(layers.toMutableList().apply { removeAt(active) }, minOf(active, layers.size - 2))
}

fun PaintView.duplicateLayer() {
    commitSelection()
    val l = layers[active]
    val copy = Layer("${l.name} Kopie", l.bitmap.copy(Bitmap.Config.ARGB_8888, true), filled = true)
        .copyProps(l).also { it.text = textOf(l) }
    l.mask?.let { copy.mask = Layer(it.name, it.bitmap.copy(Bitmap.Config.ARGB_8888, true), filled = true) }
    insertAbove(copy)
}

// dir = +1 up, -1 down. At a group's edge the layer first leaves the group, next to a group it first joins it,
// without changing place; so a group's layers always stay together.
fun PaintView.moveLayer(dir: Int) {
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
fun PaintView.placeLayers(moved: List<Layer>, below: Layer?, group: Group?) {
    val rest = layers - moved.toSet()
    if (rest.size + moved.size != layers.size || (below != null && below !in rest)) return // changed meanwhile
    val at = if (below == null) 0 else rest.indexOf(below) + 1
    val list = rest.take(at) + moved + rest.drop(at)
    val groups = list.map { if (it in moved) group else it.group }
    if (list != layers.toList() || groups != layers.map { it.group }) restructure(list, list.indexOf(layers[active]), groups)
}

// The active layer is drawn into the one below, as it looks now. The result keeps the lower layer's name and settings.
fun PaintView.mergeDown() {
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
internal fun PaintView.restructure(after: List<Layer>, activeAfter: Int, groups: List<Group?> = after.map { it.group }) {
    commitSelection()
    val op = Structure(layers[active], layers.toList(), after, active, activeAfter, layers.map { it.group }, groups)
    history.add(op)
    redoStack.clear()
    setLayers(op.after, activeAfter, groups)
    onEdit()
}

internal fun PaintView.setLayers(list: List<Layer>, a: Int, groups: List<Group?>) {
    layers.clear()
    layers.addAll(list)
    list.forEachIndexed { i, l -> l.group = groups[i] }
    active = a
    invalidate()
}

// A new layer goes right above the active one, into the active one's group.
internal fun PaintView.insertAbove(l: Layer) {
    l.group = layers[active].group
    restructure(layers.toMutableList().apply { add(active + 1, l) }, active + 1)
}

internal fun PaintView.regroup(l: Layer, g: Group?) = restructure(layers.toList(), active, layers.map { if (it === l) g else it.group })

internal fun PaintView.members(g: Group) = layers.indexOfFirst { it.group === g }..layers.indexOfLast { it.group === g }

// The active layer in a new group of its own; more layers join it with "up"/"down" or are added into it.
fun PaintView.groupLayer() {
    val l = layers[active]
    if (l.group != null) return
    val n = layers.mapNotNull { it.group }.distinct().size
    regroup(l, Group("Gruppe ${n + 1}"))
}

// The active layer out of its group, placed right above it.
fun PaintView.leaveGroup() {
    val l = layers[active]
    val g = l.group ?: return
    val top = members(g).last
    val list = layers.toMutableList().apply { removeAt(active); add(top, l) }
    restructure(list, top, list.map { if (it === l) null else it.group })
}

// The group's layers stay where they are, without a group.
fun PaintView.ungroup(g: Group) = restructure(layers.toList(), active, layers.map { if (it.group === g) null else it.group })

// The whole group past the layer (or group) above (dir = +1) or below (-1).
fun PaintView.moveGroup(g: Group, dir: Int) {
    val r = members(g)
    val n = layers.getOrNull(if (dir > 0) r.last + 1 else r.first - 1) ?: return
    val other = n.group?.let { members(it) } ?: layers.indexOf(n).let { it..it }
    val (lo, hi) = if (dir > 0) r to other else other to r
    val list = layers.subList(0, lo.first) + layers.slice(hi) + layers.slice(lo) + layers.subList(hi.last + 1, layers.size)
    restructure(list, list.indexOf(layers[active]))
}

fun PaintView.deleteGroup(g: Group) {
    val r = members(g)
    if (r.first == 0 && r.last == layers.lastIndex) return // a picture keeps at least one layer
    val list = layers.filter { it.group !== g }
    restructure(list, (r.first - 1).coerceIn(0, list.lastIndex))
}

// The group composited on its own (also a "Hindurchwirken" one, whose effect on the layers below is lost), as one layer with the group's name, opacity, blend mode and visibility.
fun PaintView.mergeGroup(g: Group) {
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

// The list without `gone`, and where in it something can go in place of the topmost of them: never into the middle
// of a group.
internal fun PaintView.without(gone: List<Layer>): Pair<List<Layer>, Int> {
    val top = layers.indexOfLast { it in gone }
    val rest = layers.filter { it !in gone }
    var at = layers.subList(0, top).count { it !in gone }
    while (at in 1 until rest.size && rest[at].group != null && rest[at - 1].group === rest[at].group) at++
    return rest to at
}

// Into one new group, at the place of the topmost.
fun PaintView.groupLayers(ls: List<Layer>) {
    val picked = layers.filter { it in ls }
    if (picked.isEmpty()) return
    val (rest, at) = without(picked)
    val g = Group("Gruppe ${layers.mapNotNull { it.group }.distinct().size + 1}")
    val list = rest.take(at) + picked + rest.drop(at)
    restructure(list, list.indexOf(layers[active]), list.map { if (it in picked) g else it.group })
}

// As they look together, without the layers between them, into one layer at the place of the topmost. It stays in
// their group if they are all in the same one.
fun PaintView.mergeLayers(ls: List<Layer>) {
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
fun PaintView.deleteLayers(ls: List<Layer>): Boolean {
    val rest = layers.filter { it !in ls }
    if (rest.isEmpty()) return false
    val below = layers.subList(0, active + 1).count { it !in ls }
    restructure(rest, (below - 1).coerceIn(0, rest.lastIndex))
    return true
}

// Hides them all, or shows them all if none is visible.
fun PaintView.toggleLayers(ls: List<Layer>) {
    val picked = layers.filter { it in ls }
    if (picked.isEmpty()) return
    val old = picked.map { it.visible }
    val show = old.none { it }
    setting(picked[0], (if (show) "Einblenden" else "Ausblenden") + " · ${picked.size} Ebenen", old, picked.map { show }) { v ->
        picked.forEachIndexed { i, l -> l.visible = v[i] }
    }
}

fun PaintView.toggleVisible() {
    commitSelection()
    layers[active].visible = !layers[active].visible
    invalidate()
    onEdit()
}

// Changes a layer or group setting as one undo step (nothing if the value stays). The opacity slider shows its
// value live and calls this once at the end with the value it started from.
fun <T> PaintView.setting(layer: Layer, label: String, old: T, new: T, set: (T) -> Unit) {
    if (old == new) return
    commitSelection()
    set(new)
    history.add(Setting(layer, label) { after -> set(if (after) new else old) })
    redoStack.clear()
    invalidate()
    onEdit()
}
