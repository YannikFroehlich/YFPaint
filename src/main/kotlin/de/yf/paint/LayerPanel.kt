package de.yf.paint

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlin.math.abs
import kotlin.math.roundToInt

// The layer panel: rows, dragging, menus for layers, groups and several picked layers, layer effects.

internal fun MainActivity.drawLayerThumb(l: PaintView.Layer, iv: ImageView, thumb: Bitmap) {
    thumb.eraseColor(Color.TRANSPARENT)
    thumbRect.set(0, 0, thumb.width, thumb.height)
    Canvas(thumb).drawBitmap(l.bitmap, null, thumbRect, thumbPaint)
    iv.setImageBitmap(thumb)
    iv.invalidate()
    layerThumbGen[l] = l.bitmap.generationId
}

internal fun MainActivity.layerRowKey(l: PaintView.Layer, i: Int) = listOf<Any?>(
    i, i == paintView.active, l.name, l.opacity, l.blend, l.visible, l.lockAlpha, l.reference, l.clip,
    l.group != null, l.mask != null, paintView.editMask && i == paintView.active,
    l.adjust?.kind, l.effects?.active == true, paintView.paper, paintView.docW, paintView.docH, picked?.contains(l),
)

internal fun MainActivity.groupRowKey(g: PaintView.Group) = listOf<Any?>(
    g.name, paintView.layers.count { it.group === g }, g.opacity, g.blend, g.passThrough, g.visible, g.collapsed,
    g.collapsed && paintView.layers.getOrNull(paintView.active)?.group === g,
    picked?.let { p -> paintView.layers.all { it.group !== g || it in p } },
)

internal fun MainActivity.pickLayers(on: Boolean) {
    picked = if (on) linkedSetOf(paintView.layers[paintView.active]) else null
    paintView.onChange()
}

// Adds these layers, or takes them out if they are all ticked already.
internal fun MainActivity.togglePicked(ls: List<PaintView.Layer>) {
    val p = picked ?: return
    if (p.containsAll(ls)) p.removeAll(ls.toSet()) else p.addAll(ls)
    paintView.onChange()
}

internal fun MainActivity.fillLayerHeader(row: LinearLayout) {
    val p = picked
    val key = p?.size ?: -1
    if (row.tag == key) return
    row.tag = key
    row.removeAllViews()
    row.addView(uiText(if (p == null) "Ebenen" else "${p.size} ausgewählt", 14f, TEXT, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    if (p == null) {
        row.addView(iconButton(R.drawable.ic_select_all, "Mehrere Ebenen auswählen", 36) { pickLayers(true) })
        row.addView(iconButton(R.drawable.ic_plus, "Neue Ebene", 36) { paintView.addLayer(); paintView.onChange() })
    } else {
        row.addView(iconButton(R.drawable.ic_more, "Mit den ausgewählten Ebenen", 36) { pickedMenu(it) })
        row.addView(iconButton(R.drawable.ic_x, "Auswahl beenden", 36) { pickLayers(false) })
    }
}

internal fun MainActivity.pickedMenu(anchor: View) {
    val pv = paintView
    val ls = pv.layers.filter { it in picked.orEmpty() }
    if (ls.isEmpty()) return note("Erst Ebenen antippen")
    // These end the picking: the layers are gone or somewhere else then.
    fun last(label: String, icon: Int, danger: Boolean = false, action: () -> Unit) = Tile(label, icon, danger = danger) {
        picked = null
        action()
    }
    gridMenu(anchor, listOf((if (ls.size == 1) "1 Ebene" else "${ls.size} Ebenen") to listOfNotNull(
        last("Gruppieren", R.drawable.ic_folder) { pv.groupLayers(ls) },
        last("Zu einer Ebene vereinen", R.drawable.ic_merge) { changeCanvas { pv.mergeLayers(ls) } }.takeIf { ls.size > 1 },
        last("Transformieren", R.drawable.ic_move) { pv.startTransform(TransformKind.FREE, only = ls) },
        Tile("Ein- oder ausblenden", R.drawable.ic_eye) { pv.toggleLayers(ls) },
        last("Löschen", R.drawable.ic_trash, danger = true) { if (!pv.deleteLayers(ls)) note("Eine Ebene muss bleiben") },
    )))
}

internal fun MainActivity.refreshLayers() {
    if (!hasLayerPanel || !layersOpen || paintView.docW == 0 || draggingRow) return
    // A new list (first opening, or the UI was built again) or a closed panel opening: fill without row transitions.
    val transition = layerList.layoutTransition
    val opening = layerPanel.visibility != View.VISIBLE
    if (layerList.childCount == 0 || opening) {
        layerList.layoutTransition = null
    }
    if (layerList.childCount == 0) {
        layerRows.clear()
        layerRowKeys.clear()
        layerThumbs.clear()
        layerThumbGen.clear()
        layerList.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((10 * dp).toInt(), 0, 0, (4 * dp).toInt())
        })
    }
    val layers = paintView.layers
    picked?.retainAll(layers.toSet()) // undone or deleted meanwhile
    fillLayerHeader(layerList.getChildAt(0) as LinearLayout)
    val keys = ArrayList<Any>()
    for (i in layers.indices.reversed()) {
        val g = layers[i].group
        if (g != null && layers.getOrNull(i + 1)?.group !== g) keys += g
        if (g == null || !g.collapsed) keys += layers[i]
    }
    val keySet = keys.toSet()
    layerRows.keys.filter { it !in keySet }.forEach { removed ->
        layerList.removeView(layerRows.remove(removed))
        layerRowKeys.remove(removed)
        if (removed is PaintView.Layer) {
            layerThumbs.remove(removed)
            layerThumbGen.remove(removed)
        }
    }
    var staleThumb = false
    val rows = keys.mapIndexed { k, key ->
        val row = layerRows.getOrPut(key) {
            LinearLayout(this).also { layerList.addView(it, minOf(k + 1, layerList.childCount)) }
        }
        if (key is PaintView.Group) {
            val rk = groupRowKey(key)
            if (layerRowKeys[key] != rk) {
                layerRowKeys[key] = rk
                fillGroupRow(row, key)
            }
        } else {
            val l = key as PaintView.Layer
            val i = layers.indexOf(l)
            val rk = layerRowKey(l, i)
            if (layerRowKeys[l] != rk) {
                layerRowKeys[l] = rk
                fillLayerRow(row, i)
            } else if (layerThumbGen[l] != l.bitmap.generationId) {
                if (opening) layerThumbs[l]?.let { drawLayerThumb(l, it.first, it.second) }
                else staleThumb = true
            }
        }
        row
    }
    if ((1 until layerList.childCount).map { layerList.getChildAt(it) } != rows) rows.forEach { layerList.bringChildToFront(it) }
    layerList.layoutTransition = transition
    if (staleThumb) {
        layerPanel.removeCallbacks(refreshThumbs)
        layerPanel.postDelayed(refreshThumbs, 120L)
    }
}

internal fun MainActivity.dragRow(row: LinearLayout, key: Any, menu: () -> Unit) {
    val pv = paintView
    var fingerY = 0f
    var touched = false
    var onMove = {}
    var onDrop = { _: Boolean -> }
    var lifted = false
    row.setOnTouchListener { _, e ->
        fingerY = e.rawY
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> touched = true
            MotionEvent.ACTION_MOVE -> if (lifted) onMove()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touched = false
                if (lifted) {
                    lifted = false
                    onDrop(e.actionMasked == MotionEvent.ACTION_UP)
                }
            }
        }
        lifted // else the row's own click and long press
    }
    row.setOnLongClickListener {
        // Without a finger on it (accessibility) there is nothing to drag.
        if (!touched) {
            menu()
            return@setOnLongClickListener true
        }
        if (draggingRow) return@setOnLongClickListener true
        lifted = true
        draggingRow = true
        layerPanel.requestDisallowInterceptTouchEvent(true)

        val rows = (1 until layerList.childCount).map { layerList.getChildAt(it) }
        val keyOf = layerRows.entries.associate { (k, v) -> v to k }
        val block = rows.filter { v -> v === row || (key is PaintView.Group && (keyOf[v] as? PaintView.Layer)?.group === key) }
        val rest = rows - block.toSet()
        val keys = rest.map { keyOf[it] }
        val moved = pv.layers.filter { it === key || (key is PaintView.Group && it.group === key) }
        val blockH = block.sumOf { it.height }
        // Where the block's top would be in front of each of the other rows and after the last one.
        val slots = rest.runningFold(rows.first().top) { y, v -> y + v.height }
        // The group an unfolded group's header or layer above this place belongs to.
        fun groupAbove(s: Int) = when (val k = keys.getOrNull(s - 1)) {
            is PaintView.Layer -> k.group
            is PaintView.Group -> k.takeIf { !it.collapsed }
            else -> null
        }
        fun inside(s: Int) = groupAbove(s)?.let { (keys.getOrNull(s) as? PaintView.Layer)?.group === it } == true
        val home = rows.indexOf(row)
        val homeGroup = (key as? PaintView.Layer)?.group
        val startY = fingerY
        val startScroll = layerPanel.scrollY
        var slot = home
        var group = homeGroup
        var dragged = false

        fun track() {
            val dy = fingerY - startY + layerPanel.scrollY - startScroll
            if (abs(dy) > ViewConfiguration.get(this).scaledTouchSlop) dragged = true
            if (!dragged) return
            // At least half of the row stays in sight when the finger leaves the panel.
            val y = (row.top + dy)
                .coerceAtMost(layerPanel.scrollY + layerPanel.height - row.height / 2f).coerceAtLeast(layerPanel.scrollY - row.height / 2f)
                .coerceIn(slots.first() - 4 * dp, slots.last() + row.height / 2f)
            for (v in block) v.translationY = y - row.top
            // A group can't go into another one.
            val s = slots.indices.filter { key is PaintView.Layer || !inside(it) }.minBy { abs(slots[it] - y) }
            if (key is PaintView.Layer) {
                // At its old place a layer only changes its group when moved clearly.
                val edge = if (s != home) 0f else if (homeGroup != null) row.height / 4f else -row.height / 4f
                val g = groupAbove(s)?.takeIf { inside(s) || y - slots[s] <= edge }
                if (g !== group) {
                    group = g
                    val shift = (if (g != null) 1 else 0) - (if (homeGroup != null) 1 else 0)
                    row.animate().translationX(shift * 16 * dp).setDuration(Motion.FADE_MS).setInterpolator(Motion.EASE)
                }
            }
            if (s == slot) return
            slot = s
            row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            rest.forEachIndexed { i, v ->
                val top = slots[i] + if (i >= s) blockH else 0
                v.animate().translationY((top - v.top).toFloat()).setDuration(Motion.FADE_MS).setInterpolator(Motion.EASE)
            }
        }
        // Near the panel's edge a long list scrolls.
        val scroller = object : Runnable {
            override fun run() {
                if (!lifted) return
                val at = IntArray(2).also { layerPanel.getLocationOnScreen(it) }
                val edge = 40 * dp
                val over = minOf(0f, fingerY - at[1] - edge) + maxOf(0f, fingerY - at[1] - layerPanel.height + edge)
                if (dragged && over != 0f) {
                    layerPanel.scrollBy(0, (over.coerceIn(-edge, edge) / 4).roundToInt())
                    track()
                }
                layerPanel.postOnAnimation(this)
            }
        }
        onMove = { track() }
        onDrop = { keep ->
            if (!keep) {
                slot = home
                group = homeGroup
            }
            fun settle() {
                val transition = layerList.layoutTransition
                layerList.layoutTransition = null // the rows already are where the new order puts them
                for (v in rows) {
                    v.animate().cancel()
                    v.translationX = 0f
                    v.translationY = 0f
                    v.translationZ = 0f
                    v.scaleX = 1f
                    v.scaleY = 1f
                }
                for (v in block) {
                    v.tag = null // rowBase sets the background again
                    keyOf[v]?.let { layerRowKeys.remove(it) }
                }
                draggingRow = false
                if (dragged && keep) {
                    // The topmost layer further down; a group's row stands for its layers.
                    val below = keys.drop(slot).firstNotNullOfOrNull { k ->
                        k as? PaintView.Layer ?: pv.layers.lastOrNull { it.group === k && it !in moved }
                    }
                    pv.placeLayers(moved, below, if (key is PaintView.Group) key else group)
                }
                refreshLayers()
                layerList.post { layerList.layoutTransition = transition }
                if (!dragged && keep) menu()
            }
            if (!dragged) settle()
            else {
                for (v in block) v.animate().translationY((slots[slot] - row.top).toFloat()).scaleX(1f).scaleY(1f)
                    .setDuration(Motion.EXIT_MS).setInterpolator(Motion.EASE)
                window.decorView.postDelayed({ settle() }, Motion.EXIT_MS) // runs even if the row is gone
            }
        }
        for (v in block) {
            (v.background as GradientDrawable).setColor(RAISED)
            v.isPressed = false
            v.translationZ = 8 * dp
            v.animate().scaleX(1.03f).scaleY(1.03f).setDuration(Motion.FADE_MS).setInterpolator(Motion.EASE)
        }
        layerPanel.postOnAnimation(scroller)
        true // with the usual vibration
    }
}

// Empties a row for filling. It is raised while active; a change fades (tag = whether it was active).
// indent: a layer in a group sits further in.
internal fun MainActivity.rowBase(row: LinearLayout, active: Boolean, indent: Boolean) {
    row.removeAllViews()
    val bg = row.background as? GradientDrawable ?: rounded(Color.TRANSPARENT, 10f).also {
        row.background = it
        row.gravity = Gravity.CENTER_VERTICAL
        row.foreground = highlight(10f)
    }
    row.setPadding(((if (indent) 22 else 6) * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt())
    if (row.tag != active) {
        val clear = RAISED and 0xFFFFFF
        if (row.tag == null) bg.setColor(if (active) RAISED else clear)
        else Motion.fadeColor(if (active) clear else RAISED, if (active) RAISED else clear) { bg.setColor(it) }
        row.tag = active
    }
}

// Layer and group settings go through PaintView.setting: one undo step each, named "<what> · <name>".
internal fun <T> MainActivity.layerSetting(l: PaintView.Layer, what: String, old: T, new: T, set: (T) -> Unit) =
    paintView.setting(l, "$what · ${l.name}", old, new, set)

// A group's step is kept on its first layer (every step belongs to a layer); its label names the group.
internal fun <T> MainActivity.groupSetting(g: PaintView.Group, what: String, old: T, new: T, set: (T) -> Unit) =
    paintView.setting(paintView.layers.first { it.group === g }, "$what · ${g.name}", old, new, set)

// Name, details, eye and ⋯ at the end of a layer's or group's row.
internal fun MainActivity.rowEnd(row: LinearLayout, name: String, details: String, visible: Boolean, toggle: () -> Unit, menu: (View) -> Unit) {
    row.addView(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((10 * dp).toInt(), 0, (4 * dp).toInt(), 0)
        addView(uiText(name, 13f, if (visible) TEXT else MUTED, medium = true).apply {
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(uiText(details, 11f, MUTED).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    row.addView(iconButton(
        if (visible) R.drawable.ic_eye else R.drawable.ic_eye_off,
        (if (visible) "Ausblenden: " else "Einblenden: ") + name,
        36,
    ) { toggle() }.apply { if (!visible) imageTintList = ColorStateList.valueOf(MUTED) })
    row.addView(iconButton(R.drawable.ic_more, "Optionen für $name", 36) { menu(it) }.apply {
        imageTintList = ColorStateList.valueOf(MUTED)
    })
}

// A group's row: tap folds its layers in and out. While folded, it is raised when the active layer is inside.
internal fun MainActivity.fillGroupRow(row: LinearLayout, g: PaintView.Group) {
    val pv = paintView
    val n = pv.layers.count { it.group === g }
    val members = pv.layers.filter { it.group === g }
    rowBase(row, picked?.containsAll(members) ?: (g.collapsed && pv.layers.getOrNull(pv.active)?.group === g), indent = false)
    row.setOnClickListener {
        if (picked != null) return@setOnClickListener togglePicked(members)
        g.collapsed = !g.collapsed
        pv.onEdit()
    }
    dragRow(row, g) { groupMenu(row, g) }
    // Chevron and folder together are as wide as a layer's thumbnail.
    row.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_chevron_down)
        imageTintList = ColorStateList.valueOf(MUTED)
        rotation = if (g.collapsed) -90f else 0f
    }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()))
    row.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_folder)
        imageTintList = ColorStateList.valueOf(if (g.visible) TEXT else MUTED)
        scaleType = ImageView.ScaleType.CENTER
    }, LinearLayout.LayoutParams((28 * dp).toInt(), (36 * dp).toInt()))
    val details = listOfNotNull(
        if (n == 1) "1 Ebene" else "$n Ebenen",
        "${(g.opacity * 100).roundToInt()} %",
        if (g.passThrough) "Hindurchwirken" else blendName(g.blend).takeIf { g.blend != BlendMode.SRC_OVER },
    ).joinToString(" · ")
    rowEnd(row, g.name, details, g.visible, {
        groupSetting(g, if (g.visible) "Ausblenden" else "Einblenden", g.visible, !g.visible) { g.visible = it }
    }) { groupMenu(it, g) }
}

internal fun MainActivity.fillLayerRow(row: LinearLayout, i: Int) {
    val l = paintView.layers[i]
    val tw = (48 * dp).toInt()
    val th = (tw * paintView.docH / paintView.docW).coerceIn(1, 2 * tw)
    rowBase(row, picked?.contains(l) ?: (i == paintView.active), l.group != null)
    row.setOnClickListener {
        if (picked != null) return@setOnClickListener togglePicked(listOf(l))
        paintView.active = i
        paintView.flashLayer(l)
        paintView.onChange()
    }
    dragRow(row, l) { layerMenu(row, i) }
    // Clipped layers are indented under their base with an arrow, like in other painting apps.
    if (l.clip) row.addView(ImageView(this).apply {
        setImageResource(R.drawable.ic_clip)
        imageTintList = ColorStateList.valueOf(MUTED)
        scaleX = 0.7f
        scaleY = 0.7f
    }, LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply { marginEnd = (4 * dp).toInt() })
    val thumb = layerThumbs[l]?.second?.takeIf { it.width == tw && it.height == th }
        ?: Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
    val thumbView = ImageView(this).apply {
        background = rounded(paintView.paper, 5f, BORDER)
        clipToOutline = true
        alpha = if (l.visible) 1f else 0.4f
    }
    drawLayerThumb(l, thumbView, thumb)
    layerThumbs[l] = thumbView to thumb
    row.addView(thumbView, LinearLayout.LayoutParams(tw, th))
    val details = listOfNotNull(
        "${(l.opacity * 100).roundToInt()} %",
        blendName(l.blend).takeIf { l.blend != BlendMode.SRC_OVER },
        "gesperrt".takeIf { l.lockAlpha },
        "Referenz".takeIf { l.reference },
        "Schnittmaske".takeIf { l.clip },
        "Effekte".takeIf { l.effects?.active == true },
        l.mask?.let { if (paintView.editMask && i == paintView.active) "Maske (wird bearbeitet)" else "Maske" },
        l.adjust?.let { "Einstellung: ${it.kind.label}" },
    ).joinToString(" · ")
    rowEnd(row, l.name, details, l.visible, {
        layerSetting(l, if (l.visible) "Ausblenden" else "Einblenden", l.visible, !l.visible) { l.visible = it }
    }) { layerMenu(it, i) }
}

// Options for layer i as a grid (gridMenu); it becomes the active layer first, since the PaintView actions work
// on the active one. Switches (lock, clipping, editing the mask) show as selected tiles while on.
internal fun MainActivity.layerMenu(anchor: View, i: Int) {
    val pv = paintView
    pv.active = i
    val l = pv.layers[i]
    val last = pv.layers.lastIndex
    gridMenu(anchor, listOfNotNull(
        "Ebene" to listOfNotNull(
            Tile("Umbenennen", R.drawable.ic_pencil) {
                rename("Ebene umbenennen", l.name) { layerSetting(l, "Umbenennen in „$it“", l.name, it) { n -> l.name = n } }
            },
            Tile("Duplizieren", R.drawable.ic_copy) { pv.duplicateLayer() },
            Tile("Auswählen", R.drawable.ic_lasso) { pv.selectLayer() }.takeIf { l.adjust == null },
            // At a group's edge, up/down first takes the layer out of the group.
            Tile("Nach oben", R.drawable.ic_arrow_up) { pv.moveLayer(1) }.takeIf { i < last || l.group != null },
            Tile("Nach unten", R.drawable.ic_arrow_down) { pv.moveLayer(-1) }.takeIf { i > 0 || l.group != null },
            Tile("Mit unterer vereinen", R.drawable.ic_merge) { pv.mergeDown() }.takeIf { i > 0 && pv.layers[i - 1].group === l.group },
            if (l.group == null) Tile("Neue Gruppe", R.drawable.ic_folder) { pv.groupLayer() }
            else Tile("Aus Gruppe lösen", R.drawable.ic_folder) { pv.leaveGroup() },
            Tile("Leeren", R.drawable.ic_eraser) { pv.clear() },
            Tile("Löschen", R.drawable.ic_trash, danger = true) { pv.deleteLayer() }.takeIf { last > 0 },
        ),
        "Darstellung" to lookTiles(anchor, l) + listOfNotNull(
            Tile("Effekte", R.drawable.ic_fx, selected = l.effects?.active == true) {
                effectsDialog(l)
            }.takeIf { l.adjust == null },
            Tile("Transparenz sperren", R.drawable.ic_lock, selected = l.lockAlpha) {
                layerSetting(l, if (l.lockAlpha) "Transparenz entsperren" else "Transparenz sperren", l.lockAlpha, !l.lockAlpha) { l.lockAlpha = it }
            }.takeIf { l.adjust == null },
            // Only one reference: marking this layer unmarks the old one in the same undo step.
            Tile("Als Referenz", R.drawable.ic_wand, selected = l.reference) {
                val prev = pv.layers.firstOrNull { it.reference && it !== l }
                layerSetting(l, if (l.reference) "Referenz aus" else "Als Referenz", l.reference, !l.reference) {
                    l.reference = it
                    if (prev != null) prev.reference = !it
                }
                if (l.reference) note("Füllen und Zauberstab folgen jetzt den Linien von „${l.name}“")
            }.takeIf { l.adjust == null },
            Tile("Schnittmaske", R.drawable.ic_clip, selected = l.clip) {
                layerSetting(l, if (l.clip) "Schnittmaske aus" else "Schnittmaske an", l.clip, !l.clip) { l.clip = it }
            },
        ),
        l.adjust?.takeIf { it.kind.params.isNotEmpty() || it.kind == FilterKind.GRADIENT_MAP }?.let { a ->
            "Einstellung" to listOf(Tile("Einstellung bearbeiten", R.drawable.ic_sliders) {
                if (a.kind == FilterKind.GRADIENT_MAP) {
                    gradientMapDialog(whole = true, start = Gradients.decodeParams(a.params)) {
                        pv.setAdjust(l, Gradients.encodeParams(it))
                    }
                } else {
                    filterDialog(a.kind, whole = true, start = a.params) { pv.setAdjust(l, it) }
                }
            })
        },
        "Maske" to maskTiles(l),
    ))
}

// Mask tiles for normal and adjustment layers ("Maske anwenden" is only for pixel layers).
internal fun MainActivity.maskTiles(l: PaintView.Layer): List<Tile> {
    val pv = paintView
    if (l.mask == null) return listOfNotNull(
        Tile("Maske hinzufügen", R.drawable.ic_mask) { pv.addMask(fromSelection = false) },
        Tile("Maske aus Auswahl", R.drawable.ic_lasso) { pv.addMask(fromSelection = true) }.takeIf { pv.selMask != null },
    )
    // Editing the mask: painting shows the layer there, the eraser hides it.
    return listOfNotNull(
        Tile("Maske bearbeiten", R.drawable.ic_brush, selected = pv.editMask) { pv.editMask = !pv.editMask },
        Tile("Maske anwenden", R.drawable.ic_check) { pv.applyMask() }.takeIf { l.adjust == null },
        Tile("Maske löschen", R.drawable.ic_trash, danger = true) { pv.deleteMask() },
    )
}

// Non-destructive layer effects dialog (drop shadow, outline, outer glow) with live preview on the canvas
// and one undo step when confirmed.
internal fun MainActivity.effectsDialog(l: PaintView.Layer) {
    val pv = paintView
    val start = l.effects
    var cur = start ?: LayerEffects()
    var applied = false

    fun preview() {
        l.effects = cur.takeIf { it.active }
        pv.invalidate()
    }

    val dialog = Dialog(this, R.style.YF_Dialog)
    val pages = ArrayList<View>(3)
    var tab = when {
        cur.shadow.enabled -> 0
        cur.stroke.enabled -> 1
        cur.glow.enabled -> 2
        else -> 0
    }

    fun colorRow(label: String, initial: Int, onColor: (Int) -> Unit): LinearLayout {
        var c = initial
        val chip = View(this).apply {
            background = rounded(c, 8f, BORDER)
            contentDescription = label
        }
        return LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
            addView(uiText(label, 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(chip, LinearLayout.LayoutParams((44 * dp).toInt(), (28 * dp).toInt()))
            setOnClickListener {
                pickColor(chip, c) { picked ->
                    c = picked
                    chip.background = rounded(c, 8f, BORDER)
                    onColor(c)
                }
            }
        }
    }

    fun sliderRow(label: String, min: Float, max: Float, startVal: Float, unit: String, set: (Float) -> Unit): LinearLayout {
        val value = uiText("", 13f, TEXT, medium = true).apply {
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
        }
        fun show(v: Float) {
            value.text = if (unit == "%") "${(v * 100).roundToInt()}${Typography.nbsp}%" else "${v.roundToInt()}${Typography.nbsp}$unit"
        }
        show(startVal)
        val steps = 200
        val origin = if (min < 0f && max > 0f) (-min / (max - min)).coerceIn(0f, 1f) else 0f
        val bar = modernSlider(
            max = steps,
            progress = ((startVal - min) / (max - min) * steps).roundToInt().coerceIn(0, steps),
            origin = origin,
            label = label,
        ) { p ->
            val v = min + (max - min) * p / steps
            show(v)
            set(v)
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            addView(LinearLayout(this@effectsDialog).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(uiText(label, 13f, MUTED), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(value, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
            })
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, (40 * dp).toInt()))
        }
    }

    fun effectPage(toggleLabel: String, enabled: Boolean, onToggle: (Boolean) -> Unit, controls: LinearLayout.() -> Unit): LinearLayout {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            alpha = if (enabled) 1f else 0.45f
            controls()
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(switchRow(toggleLabel, enabled) { on ->
                body.alpha = if (on) 1f else 0.45f
                onToggle(on)
            })
            addView(body, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (6 * dp).toInt() })
        }
    }

    pages += effectPage("Schlagschatten aktiv", cur.shadow.enabled, { on ->
        cur = cur.copy(shadow = cur.shadow.copy(enabled = on)); preview()
    }) {
        addView(colorRow("Farbe", cur.shadow.color) { c -> cur = cur.copy(shadow = cur.shadow.copy(color = c)); preview() })
        addView(sliderRow("Deckkraft", 0f, 1f, cur.shadow.opacity, "%") { v -> cur = cur.copy(shadow = cur.shadow.copy(opacity = v)); preview() })
        addView(sliderRow("Weichzeichnen", 0f, LayerEffects.MAX_SHADOW_BLUR, cur.shadow.blur, "px") { v -> cur = cur.copy(shadow = cur.shadow.copy(blur = v)); preview() })
        addView(sliderRow("Versatz X", -LayerEffects.MAX_SHADOW_OFFSET, LayerEffects.MAX_SHADOW_OFFSET, cur.shadow.offsetX, "px") { v -> cur = cur.copy(shadow = cur.shadow.copy(offsetX = v)); preview() })
        addView(sliderRow("Versatz Y", -LayerEffects.MAX_SHADOW_OFFSET, LayerEffects.MAX_SHADOW_OFFSET, cur.shadow.offsetY, "px") { v -> cur = cur.copy(shadow = cur.shadow.copy(offsetY = v)); preview() })
    }

    pages += effectPage("Kontur aktiv", cur.stroke.enabled, { on ->
        cur = cur.copy(stroke = cur.stroke.copy(enabled = on)); preview()
    }) {
        addView(colorRow("Farbe", cur.stroke.color) { c -> cur = cur.copy(stroke = cur.stroke.copy(color = c)); preview() })
        addView(sliderRow("Breite", 1f, LayerEffects.MAX_STROKE_WIDTH, cur.stroke.width, "px") { v -> cur = cur.copy(stroke = cur.stroke.copy(width = v)); preview() })
        addView(sliderRow("Deckkraft", 0f, 1f, cur.stroke.opacity, "%") { v -> cur = cur.copy(stroke = cur.stroke.copy(opacity = v)); preview() })
    }

    pages += effectPage("Schein nach außen aktiv", cur.glow.enabled, { on ->
        cur = cur.copy(glow = cur.glow.copy(enabled = on)); preview()
    }) {
        addView(colorRow("Farbe", cur.glow.color) { c -> cur = cur.copy(glow = cur.glow.copy(color = c)); preview() })
        addView(sliderRow("Deckkraft", 0f, 1f, cur.glow.opacity, "%") { v -> cur = cur.copy(glow = cur.glow.copy(opacity = v)); preview() })
        addView(sliderRow("Weichzeichnen", 1f, LayerEffects.MAX_GLOW_BLUR, cur.glow.blur, "px") { v -> cur = cur.copy(glow = cur.glow.copy(blur = v)); preview() })
    }

    val pageHost = FrameLayout(this).apply {
        pages.forEachIndexed { idx, p ->
            p.visibility = if (idx == tab) View.VISIBLE else View.INVISIBLE
            addView(p, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
    val tabs = segmented(listOf("Schatten", "Kontur", "Schein"), tab) { picked ->
        tab = picked
        pages.forEachIndexed { idx, p -> p.visibility = if (idx == tab) View.VISIBLE else View.INVISIBLE }
    }

    val actions = LinearLayout(this).apply {
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        addView(pill("Abbrechen", 0, primary = false) { dialog.dismiss() })
        addView(pill("OK", R.drawable.ic_check, primary = true) {
            applied = true
            val next = cur.takeIf { it.active }
            layerSetting(l, "Effekte", start, next) { l.effects = it }
            dialog.dismiss()
        })
    }

    val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (18 * dp).toInt()
        setPadding(p, p, p, p)
        addView(uiText("Effekte · ${l.name}", 16f, TEXT, medium = true))
        addView(tabs, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = (12 * dp).toInt()
            bottomMargin = (12 * dp).toInt()
        })
        addView(ScrollView(this@effectsDialog).apply { addView(pageHost) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f))
        addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (14 * dp).toInt() })
    }

    dialog.setOnDismissListener {
        if (!applied) {
            l.effects = start
            pv.invalidate()
        }
    }
    showCard(dialog, content, 400)
    dialog.window?.setDimAmount(0.18f)
}

// Options for a group, like layerMenu.
internal fun MainActivity.groupMenu(anchor: View, g: PaintView.Group) {
    val pv = paintView
    val r = pv.layers.indexOfFirst { it.group === g }..pv.layers.indexOfLast { it.group === g }
    gridMenu(anchor, listOf(
        "Gruppe" to listOfNotNull(
            Tile("Umbenennen", R.drawable.ic_pencil) {
                rename("Gruppe umbenennen", g.name) { groupSetting(g, "Umbenennen in „$it“", g.name, it) { n -> g.name = n } }
            },
            Tile("Nach oben", R.drawable.ic_arrow_up) { pv.moveGroup(g, 1) }.takeIf { r.last < pv.layers.lastIndex },
            Tile("Nach unten", R.drawable.ic_arrow_down) { pv.moveGroup(g, -1) }.takeIf { r.first > 0 },
            Tile("Zu einer Ebene vereinen", R.drawable.ic_merge) { pv.mergeGroup(g) },
            Tile("Auflösen", R.drawable.ic_layers) { pv.ungroup(g) },
            Tile("Löschen", R.drawable.ic_trash, danger = true) { pv.deleteGroup(g) }
                .takeIf { r.first > 0 || r.last < pv.layers.lastIndex },
        ),
        "Darstellung" to lookTiles(anchor, pv.layers[r.first], g),
    ))
}

// Opacity and blend mode tiles of layer l, or of group g when it is given (l is then its first layer).
internal fun MainActivity.lookTiles(anchor: View, l: PaintView.Layer, g: PaintView.Group? = null): List<Tile> {
    val pv = paintView
    val name = g?.name ?: l.name
    val opacity = g?.opacity ?: l.opacity
    val blend = g?.blend ?: l.blend
    val setOpacity: (Float) -> Unit = { if (g != null) g.opacity = it else l.opacity = it }
    // A group's "Hindurchwirken" and its blend mode are one choice.
    val pass = g?.passThrough == true
    val setMode: (Pair<Boolean, BlendMode>) -> Unit = { (p, b) ->
        if (g != null) {
            g.passThrough = p
            g.blend = b
        } else l.blend = b
    }
    fun <T> step(what: String, old: T, new: T, set: (T) -> Unit) =
        if (g != null) groupSetting(g, what, old, new, set) else layerSetting(l, what, old, new, set)
    return listOf(
        // No-break space: the "%" stays with its number when the label wraps.
        Tile("Deckkraft ${(opacity * 100).roundToInt()}${Typography.nbsp}%", R.drawable.ic_opacity) {
            // Slider with the value beside it, updated while dragging; fixed width so the slider doesn't jump.
            val value = uiText("", 16f, TEXT, medium = true).apply {
                gravity = Gravity.END
                fontFeatureSettings = "tnum"
            }
            fun show(p: Int) { value.text = "$p${Typography.nbsp}%" }
            // Shown live while dragging, one undo step when the dialog closes.
            val start = g?.opacity ?: l.opacity
            var now = start
            show((start * 100).roundToInt())
            val row = LinearLayout(this).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(modernSlider(
                    max = 100,
                    progress = (start * 100).roundToInt(),
                    label = "Deckkraft $name",
                ) { show(it); now = it / 100f; setOpacity(now); pv.invalidate() },
                    LinearLayout.LayoutParams(0, (40 * dp).toInt(), 1f))
                addView(value, LinearLayout.LayoutParams((56 * dp).toInt(), WRAP_CONTENT))
            }
            cardDialog(
                title = "Deckkraft · $name",
                body = row,
                widthDp = 380,
                bottom = true,
                dim = 0.12f,
                scrollable = false,
                onCancel = { setOpacity(start); pv.invalidate() },
            ) {
                step("Deckkraft ${(now * 100).roundToInt()}${Typography.nbsp}%", start, now, setOpacity)
                true
            }
        },
        Tile("Modus: ${if (pass) "Hindurch${Char(0xAD)}wirken" else blendName(blend)}", R.drawable.ic_blend) {
            val through = Tile("Hindurch${Char(0xAD)}wirken", R.drawable.ic_layers, selected = pass) {
                step("Modus Hindurchwirken", pass to blend, true to BlendMode.SRC_OVER, setMode)
            }.takeIf { g != null }
            gridMenu(anchor, listOf("Modus" to listOfNotNull(through) + BLENDS.map { (label, mode) ->
                // Soft hyphen: the automatic one splits "Ineinanderko-pieren".
                Tile(label.replace("Ineinanderkopieren", "Ineinander${Char(0xAD)}kopieren"), picture = blendSample(mode), selected = !pass && blend == mode) {
                    step("Modus $label", pass to blend, false to mode, setMode)
                }
            }))
        },
    )
}

// A blend mode tile: a magenta-to-cyan disc drawn in that mode over the sample landscape.
internal fun MainActivity.blendSample(mode: BlendMode) = blendSamples.getOrPut(mode) {
    sampleScene.copy(Bitmap.Config.ARGB_8888, true).also { b ->
        val w = b.width.toFloat()
        val h = b.height.toFloat()
        Canvas(b).drawCircle(w * 0.42f, h * 0.55f, h * 0.42f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(w * 0.15f, 0f, w * 0.7f, 0f, 0xFFE040FB.toInt(), 0xFF00BCD4.toInt(), Shader.TileMode.CLAMP)
            blendMode = mode
        })
    }
}
