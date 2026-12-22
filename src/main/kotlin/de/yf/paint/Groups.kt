package de.yf.paint

// How groups and clipping masks fit together in a layer list (bottom first). Only looks at the layers' settings; the
// drawing is in PaintView.drawLayers.

// Index after the last layer of the group that list[i] is in (i + 1 without a group).
fun groupEnd(list: List<PaintView.Layer>, i: Int): Int {
    val g = list[i].group ?: return i + 1
    var end = i + 1
    while (end < list.size && list[end].group === g) end++
    return end
}

// Whether the group of list[i] is composited on its own. "Hindurchwirken" is not, unless a visible layer or adjustment
// is clipped to the group: that needs the group's own result, so it then counts as "Normal", as in Photoshop.
fun isolated(list: List<PaintView.Layer>, i: Int): Boolean {
    val g = list[i].group ?: return false
    if (!g.passThrough) return true
    var k = groupEnd(list, i)
    // An unclipped adjustment doesn't end a clipping group.
    while (k < list.size && list[k].group == null && (list[k].clip || list[k].adjust != null)) {
        if (list[k].clip && list[k].visible) return true
        k++
    }
    return false
}

// Whether list[i] is a clipped adjustment that has something to clip to right below it: an unclipped pixel layer in the
// same group (or outside groups), or, outside groups, a whole group.
fun isClippedAdjust(list: List<PaintView.Layer>, i: Int): Boolean {
    val l = list[i]
    if (l.adjust == null || !l.clip) return false
    for (k in i - 1 downTo 0) {
        val b = list[k]
        if (b.group !== l.group) return l.group == null
        if (!b.clip) return b.adjust == null
    }
    return false
}

// The part of the list around list[i] that must be drawn together: its whole group and everything clipped to the same
// base, that base (a layer or a group) included.
fun clipSpan(list: List<PaintView.Layer>, i: Int): IntRange {
    fun chained(k: Int) = list[k].group == null && (list[k].clip || list[k].adjust != null)
    var start = i
    while (start > 0 && chained(start)) start--
    val g = list[start].group
    while (g != null && start > 0 && list[start - 1].group === g) start--
    var end = groupEnd(list, i)
    while (end < list.size && chained(end)) end++
    return start until end
}

// Whether a layer shows, and how strongly, where the layers of `level` are drawn (null = the picture itself). A layer
// of a "Hindurchwirken" group is drawn right into the picture and brings its group's settings along.
// ponytail: the group's opacity goes onto each of its layers, so overlapping layers in a half transparent group show
// through each other; exact would be fading between the picture before and after the group, which draws it all twice.
fun PaintView.Layer.shownIn(level: PaintView.Group?) = visible && (group === level || group?.visible != false)

fun PaintView.Layer.opacityIn(level: PaintView.Group?) = if (group === level) opacity else opacity * (group?.opacity ?: 1f)
