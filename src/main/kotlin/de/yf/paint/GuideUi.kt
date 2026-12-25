package de.yf.paint

import android.content.Intent
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import kotlin.math.hypot
import kotlin.math.roundToInt

// Guides, grid, navigator and reference picture.

// Perspective/isometric guides, drawing grid, snapping, Navigator preview, reference picture.
internal fun MainActivity.guideMenu(anchor: View) {
    val pv = paintView
    val g = pv.guide
    val gr = pv.grid
    val guideIcons = mapOf(
        GuideType.ONE to R.drawable.ic_persp1, GuideType.TWO to R.drawable.ic_persp2,
        GuideType.THREE to R.drawable.ic_persp3, GuideType.ISO to R.drawable.ic_iso,
    )
    gridMenu(anchor, listOfNotNull(
        // The guide shown is selected; tapping it again switches guides off.
        "Hilfslinien" to listOf(Tile("Lineal", R.drawable.ic_ruler, selected = pv.ruler != null) { pv.toggleRuler(); pv.onChange() }) +
            GuideType.entries.map { t ->
                Tile(t.label, guideIcons.getValue(t), selected = g?.type == t) {
                    pv.guide = if (g?.type == t) null else Guide.default(t, pv.docW, pv.docH)
                    pv.onEdit()
                }
            },
        ("Perspektive" to listOf(
            Tile("Punkte verschieben", R.drawable.ic_move) { pv.startGuideEdit() },
            Tile("Pinsel rastet ein", R.drawable.ic_magnet, selected = pv.snap) { pv.snap = !pv.snap },
            Tile("Aus", R.drawable.ic_x) { pv.guide = null; pv.onEdit() },
        )).takeIf { g != null },
        "Zeichenraster" to GridType.entries.map { gt ->
            Tile(gt.label.replace("Quadratraster", "Quadrat\u00ADraster"), R.drawable.ic_grid, selected = gr?.type == gt) {
                pv.grid = if (gr?.type == gt) null else (gr?.copy(type = gt) ?: DrawingGrid(type = gt))
                pv.onEdit()
            }
        } + listOfNotNull(
            Tile("Raster-Optionen…", R.drawable.ic_sliders) { gridOptionsDialog() }.takeIf { gr != null },
        ),
        "Ansicht & Referenz" to listOfNotNull(
            Tile("Tonwert-\u00ADCheck", R.drawable.ic_eye, selected = pv.grayscalePreview) {
                pv.grayscalePreview = !pv.grayscalePreview
                note(if (pv.grayscalePreview) "Tonwert-Check an (Graustufen)" else "Tonwert-Check aus")
            },
            Tile("Navigator-Vorschau", R.drawable.ic_navigator, selected = navigatorOpen) {
                setNavigatorOpen(!navigatorOpen)
            },
            Tile("Referenzbild öffnen", R.drawable.ic_image) {
                startActivityForResult(
                    Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
                    REQ_REFERENCE,
                )
            },
            // The reference picture itself, as the picture of the tile that closes it.
            refBitmap?.let { b ->
                Tile("Referenz schließen", picture = b) {
                    paintView.reference = null
                    syncReferenceView(null)
                    paintView.onEdit()
                }
            },
        ),
    ))
}

// Settings dialog for the active drawing grid with live canvas preview.
internal fun MainActivity.gridOptionsDialog() {
    val pv = paintView
    val start = pv.grid ?: DrawingGrid()
    var cur = start
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    if (cur.type == GridType.SQUARE) {
        val spVal = uiText("${cur.spacing.roundToInt()}${Typography.nbsp}px", 13f, TEXT, medium = true).apply {
            gravity = Gravity.END
            fontFeatureSettings = "tnum"
        }
        box.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(uiText("Abstand", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(spVal, LinearLayout.LayoutParams((64 * dp).toInt(), WRAP_CONTENT))
        })
        box.addView(modernSlider(
            min = DrawingGrid.MIN_SPACING.toInt(),
            max = DrawingGrid.MAX_SPACING.toInt(),
            progress = cur.spacing.roundToInt(),
            label = "Raster-Abstand",
        ) { v ->
            spVal.text = "$v${Typography.nbsp}px"
            cur = cur.copy(spacing = v.toFloat())
            pv.grid = cur
        })
    }

    val opVal = uiText("${(cur.opacity * 100).roundToInt()}${Typography.nbsp}%", 13f, TEXT, medium = true).apply {
        gravity = Gravity.END
        fontFeatureSettings = "tnum"
    }
    box.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, (8 * dp).toInt(), 0, 0)
        addView(uiText("Deckkraft", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(opVal, LinearLayout.LayoutParams((56 * dp).toInt(), WRAP_CONTENT))
    })
    box.addView(modernSlider(min = 5, max = 100, progress = (cur.opacity * 100).roundToInt(), label = "Raster-Deckkraft") { v ->
        opVal.text = "$v${Typography.nbsp}%"
        cur = cur.copy(opacity = v / 100f)
        pv.grid = cur
    })

    val colorChip = View(this).apply {
        background = rounded(cur.color, 8f, BORDER)
        contentDescription = "Rasterfarbe"
    }
    box.addView(LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
        addView(uiText("Farbe", 14f, TEXT), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(colorChip, LinearLayout.LayoutParams((44 * dp).toInt(), (28 * dp).toInt()))
        setOnClickListener {
            pickColor(colorChip, cur.color) { picked ->
                cur = cur.copy(color = picked)
                colorChip.background = rounded(picked, 8f, BORDER)
                pv.grid = cur
            }
        }
    })

    if (cur.type == GridType.SQUARE) {
        box.addView(switchRow("Einrasten (waagerecht / senkrecht)", cur.snap, "Pinsel und Linien folgen dem Quadratraster") { on ->
            cur = cur.copy(snap = on)
            pv.grid = cur
        }.apply { setPadding(0, (4 * dp).toInt(), 0, 0) })
    }

    cardDialog(
        title = "Raster · ${cur.type.label}",
        body = box,
        widthDp = 380,
        dim = 0.14f,
        scrollable = false,
        onCancel = { pv.grid = start },
    ) {
        pv.grid = cur
        pv.onEdit()
        true
    }
}

internal fun MainActivity.setNavigatorOpen(open: Boolean) {
    navigatorOpen = open
    prefs.edit().putBoolean("navigatorOpen", open).apply()
    navigatorCard?.visibility = if (open) View.VISIBLE else View.GONE
    if (open) {
        updateNavigatorThumb()
        updateNavigatorViewport()
    }
    paintView.onChange()
}

internal fun MainActivity.scheduleNavigatorThumb() {
    if (!navigatorOpen || paintView.docW <= 0) return
    paintView.removeCallbacks(refreshNavThumb)
    paintView.postDelayed(refreshNavThumb, 180L)
}

internal fun MainActivity.updateNavigatorThumb() {
    if (!navigatorOpen || paintView.docW <= 0 || paintView.docH <= 0) return
    val nc = navigatorCanvas ?: return
    val next = runCatching { paintView.preview(320) }.getOrNull() ?: return
    navigatorThumb?.recycle()
    navigatorThumb = next
    nc.thumb = next
    nc.docW = paintView.docW
    nc.docH = paintView.docH
    sizeNavigatorPreview()
    nc.invalidate()
}

internal fun MainActivity.sizeNavigatorPreview() {
    val nc = navigatorCanvas ?: return
    val w = prefs.getInt("navW", (200 * dp).toInt()).coerceIn((130 * dp).toInt(), (360 * dp).toInt())
    val h = if (paintView.docW > 0) (w * paintView.docH / paintView.docW).coerceIn((64 * dp).toInt(), (280 * dp).toInt()) else (130 * dp).toInt()
    if (nc.layoutParams?.width != w || nc.layoutParams?.height != h) {
        nc.layoutParams = LinearLayout.LayoutParams(w, h)
    }
}

internal fun MainActivity.updateNavigatorViewport() {
    if (!navigatorOpen) return
    navigatorZoomLabel?.text = "${(paintView.currentZoom * 100).roundToInt()}${Typography.nbsp}%"
    navigatorCanvas?.invalidate()
}

// Floating Navigator preview card: header to drag/zoom-fit/close, preview below to inspect & pan/pinch-resize.
internal fun MainActivity.buildNavigatorCard(): LinearLayout {
    val dm = resources.displayMetrics
    val defaultX = maxOf(16 * dp, dm.widthPixels - 236 * dp)
    val defaultY = 76 * dp
    val nc = NavigatorCanvas(this, dp, ACCENT).apply {
        thumb = navigatorThumb
        docW = paintView.docW.coerceAtLeast(1)
        docH = paintView.docH.coerceAtLeast(1)
        viewportProvider = { paintView.viewportInDoc(it) }
        onPanToDoc = { dx, dy -> paintView.centerOnDoc(dx, dy) }
        background = rounded(paintView.paper, 6f, BORDER)
        clipToOutline = true
    }
    val zoomView = uiText("100${Typography.nbsp}%", 11f, ACCENT, medium = true).apply {
        fontFeatureSettings = "tnum"
        setPadding((6 * dp).toInt(), (2 * dp).toInt(), (6 * dp).toInt(), (2 * dp).toInt())
        background = rounded(RAISED, 6f)
        contentDescription = "Ansicht einpassen"
        setOnClickListener { paintView.fit(animate = true) }
    }
    val closeBtn = ImageView(this).apply {
        setImageResource(R.drawable.ic_x)
        imageTintList = ColorStateList.valueOf(MUTED)
        scaleType = ImageView.ScaleType.CENTER
        scaleX = 0.72f
        scaleY = 0.72f
        contentDescription = "Navigator schließen"
        setOnClickListener { setNavigatorOpen(false) }
    }
    val header = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding((6 * dp).toInt(), (2 * dp).toInt(), (2 * dp).toInt(), (4 * dp).toInt())
        addView(uiText("Navigator", 11f, MUTED, medium = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(zoomView)
        addView(closeBtn, LinearLayout.LayoutParams((26 * dp).toInt(), (26 * dp).toInt()).apply { marginStart = (2 * dp).toInt() })
    }
    val card = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(SURFACE, 12f, BORDER)
        elevation = 8 * dp
        val p = (6 * dp).toInt()
        setPadding(p, p, p, p)
        visibility = if (navigatorOpen) View.VISIBLE else View.GONE
        translationX = prefs.getFloat("navX", defaultX).coerceIn(0f, maxOf(0f, dm.widthPixels - 120 * dp))
        translationY = prefs.getFloat("navY", defaultY).coerceIn(0f, maxOf(0f, dm.heightPixels - 120 * dp))
        addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(nc, LinearLayout.LayoutParams(prefs.getInt("navW", (200 * dp).toInt()), (130 * dp).toInt()))
    }
    // Drag the header bar to reposition the Navigator card anywhere on screen.
    var downX = 0f
    var downY = 0f
    var startTx = 0f
    var startTy = 0f
    header.setOnTouchListener { _, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY
                startTx = card.translationX; startTy = card.translationY
            }
            MotionEvent.ACTION_MOVE -> {
                card.translationX = (startTx + e.rawX - downX).coerceIn(0f, maxOf(0f, dm.widthPixels - card.width.toFloat()))
                card.translationY = (startTy + e.rawY - downY).coerceIn(0f, maxOf(0f, dm.heightPixels - card.height.toFloat()))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                prefs.edit().putFloat("navX", card.translationX).putFloat("navY", card.translationY).apply()
            }
        }
        true
    }
    nc.onPinchWidth = { factor ->
        val curW = nc.layoutParams?.width ?: (200 * dp).toInt()
        val nextW = (curW * factor).toInt().coerceIn((130 * dp).toInt(), (360 * dp).toInt())
        prefs.edit().putInt("navW", nextW).apply()
        sizeNavigatorPreview()
    }
    nc.onPinchEnd = {
        card.translationX = card.translationX.coerceIn(0f, maxOf(0f, dm.widthPixels - card.width.toFloat()))
        card.translationY = card.translationY.coerceIn(0f, maxOf(0f, dm.heightPixels - card.height.toFloat()))
        prefs.edit().putFloat("navX", card.translationX).putFloat("navY", card.translationY).apply()
    }
    navigatorCard = card
    navigatorCanvas = nc
    navigatorZoomLabel = zoomView
    sizeNavigatorPreview()
    if (navigatorOpen) paintView.post { updateNavigatorThumb(); updateNavigatorViewport() }
    return card
}

internal fun MainActivity.referenceView() = ImageView(this).apply {
    scaleType = ImageView.ScaleType.FIT_XY
    elevation = 6 * dp
    visibility = View.GONE
    // Where it was left (prefs refX, refY), at first below the toolbars, right of the color rail.
    translationX = prefs.getFloat("refX", 88 * dp)
    translationY = prefs.getFloat("refY", 76 * dp)
    var downX = 0f
    var downY = 0f
    var startTx = 0f
    var startTy = 0f
    var moved = false
    var pinch = 0f
    var startW = 0
    fun span(e: MotionEvent) = hypot(e.getRawX(0) - e.getRawX(1), e.getRawY(0) - e.getRawY(1))
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX
                downY = e.rawY
                startTx = v.translationX
                startTy = v.translationY
                moved = false
                pinch = 0f
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                pinch = span(e)
                startW = v.width
                moved = true
            }
            MotionEvent.ACTION_MOVE -> if (pinch > 0f && e.pointerCount >= 2) {
                val b = refBitmap ?: return@setOnTouchListener true
                val w = (startW * span(e) / pinch).toInt().coerceIn((80 * dp).toInt(), resources.displayMetrics.widthPixels)
                v.layoutParams = v.layoutParams.apply {
                    width = w
                    height = w * b.height / b.width
                }
            } else if (pinch == 0f) {
                if (hypot(e.rawX - downX, e.rawY - downY) > 12 * dp) moved = true
                if (moved) {
                    v.translationX = startTx + e.rawX - downX
                    v.translationY = startTy + e.rawY - downY
                }
            }
            MotionEvent.ACTION_UP -> if (moved) {
                prefs.edit().putFloat("refX", v.translationX).putFloat("refY", v.translationY)
                    .putInt("refW", v.layoutParams.width).apply()
                paintView.reference?.let { cur ->
                    paintView.reference = cur.copy(x = v.translationX, y = v.translationY, w = v.layoutParams.width)
                    paintView.onEdit()
                }
            } else refBitmap?.let { b ->
                // A tap takes the color under it.
                val x = (e.x / v.width * b.width).toInt().coerceIn(0, b.width - 1)
                val y = (e.y / v.height * b.height).toInt().coerceIn(0, b.height - 1)
                paintView.color = b.getPixel(x, y) or 0xFF000000.toInt()
                paintView.eraser = false
                paintView.picking = false
                paintView.onChange()
            }
        }
        true
    }
}

internal fun MainActivity.syncReferenceView(ref: PaintView.ReferenceImage?) {
    val b = ref?.bitmap
    refBitmap = b
    refView.setImageBitmap(b)
    refView.visibility = if (b == null) View.GONE else View.VISIBLE
    if (ref != null && b != null) {
        val dm = resources.displayMetrics
        val w = ref.w.coerceIn((80 * dp).toInt(), maxOf((80 * dp).toInt(), dm.widthPixels))
        refView.layoutParams = refView.layoutParams.apply {
            width = w
            height = maxOf(1, w * b.height / b.width)
        }
        refView.translationX = ref.x.coerceIn(0f, maxOf(0f, dm.widthPixels - 80 * dp))
        refView.translationY = ref.y.coerceIn(0f, maxOf(0f, dm.heightPixels - 80 * dp))
    }
    paintView.onChange()
}
