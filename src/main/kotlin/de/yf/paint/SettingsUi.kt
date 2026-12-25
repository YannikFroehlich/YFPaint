package de.yf.paint

import android.app.Dialog
import android.app.UiModeManager
import android.os.Build
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import de.yf.paint.MainActivity.Quick
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// App settings and the quick menu.

// The places from the top, clockwise.
internal fun MainActivity.quickSlots(): MutableList<Quick> {
    val saved = prefs.getString("quickMenu", null)?.split(',').orEmpty()
    return MutableList(QUICK_SLOTS) { i -> Quick.entries.find { it.name == saved.getOrNull(i) } ?: Quick.entries[i] }
}

// Around a point of the picture view: a tap on a place does it, one beside them closes the menu.
internal fun MainActivity.quickMenu(x: Float, y: Float) {
    lateinit var pop: PopupWindow
    val side = (QUICK_SIDE_DP * dp).toInt()
    val button = 52
    val ring = FrameLayout(this).apply {
        quickSlots().forEachIndexed { i, q ->
            val a = 2 * Math.PI * i / QUICK_SLOTS
            val r = (side - button * dp) / 2
            addView(iconButton(q.icon, q.label, button) {
                pop.dismiss()
                q.run(this@quickMenu)
                paintView.onChange()
            }.apply {
                background = rounded(SURFACE, button / 2f, BORDER)
                elevation = 6 * dp
            }, FrameLayout.LayoutParams((button * dp).toInt(), (button * dp).toInt()).apply {
                leftMargin = (r + r * sin(a)).roundToInt()
                topMargin = (r - r * cos(a)).roundToInt()
            })
        }
        setOnClickListener { pop.dismiss() }
    }
    val at = IntArray(2).also { paintView.getLocationInWindow(it) }
    pop = PopupWindow(ring, side, side, true).apply {
        animationStyle = 0
        enterTransition = Pop()
        exitTransition = Pop()
        showAtLocation(
            paintView, Gravity.NO_GRAVITY,
            (at[0] + x.toInt() - side / 2).coerceIn(0, maxOf(0, paintView.rootView.width - side)),
            (at[1] + y.toInt() - side / 2).coerceIn(0, maxOf(0, paintView.rootView.height - side)),
        )
    }
}

// Which action sits on which place: a tap on one picks another.
internal fun MainActivity.quickMenuDialog() {
    val slots = quickSlots()
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    fun fill() {
        box.removeAllViews()
        slots.forEachIndexed { i, q ->
            box.addView(uiText("${i + 1}. ${q.label}", 15f, TEXT).apply {
                gravity = Gravity.CENTER_VERTICAL
                setCompoundDrawablesRelativeWithIntrinsicBounds(menuIcon(q.icon), null, null, null)
                compoundDrawablePadding = (12 * dp).toInt()
                foreground = highlight(8f)
                setPadding((8 * dp).toInt(), 0, (8 * dp).toInt(), 0)
                setOnClickListener { row ->
                    gridMenu(row, listOf("Platz ${i + 1}" to Quick.entries.map { o ->
                        Tile(o.label, o.icon, selected = o == q) {
                            slots[i] = o
                            prefs.edit().putString("quickMenu", slots.joinToString(",") { it.name }).apply()
                            fill()
                        }
                    }))
                }
            }, LinearLayout.LayoutParams(MATCH_PARENT, (48 * dp).toInt()))
        }
    }
    fill()
    cardDialog(
        title = "Schnellmenü belegen",
        subtitle = "Platz 1 liegt oben, die anderen folgen im Uhrzeigersinn.",
        body = box, widthDp = 420, okLabel = "Fertig", cancelLabel = null,
    )
}

// Goes on with this tool; ends selecting.
internal fun MainActivity.useTool(t: Tool, eraser: Boolean = false, picking: Boolean = false) {
    paintView.cancelSelect()
    paintView.tool = t
    paintView.eraser = eraser
    paintView.picking = picking
}

// App settings: what fingers and the pen's side button do, pen calibration, light or dark. Every change applies
// and is saved at once. over: a dialog under this one (the gallery), closed too when the design changes.
internal fun MainActivity.settings(over: Dialog? = null) {
    val dialog = Dialog(this, R.style.YF_Dialog)
    val pv = paintView
    fun gap(top: Int) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = (top * dp).toInt() }
    fun section(title: String) = uiText(title.uppercase(), 11f, MUTED, medium = true).apply { letterSpacing = 0.08f }
    val fingerHint = uiText("", 12f, MUTED)
    fun showFingerHint() {
        fingerHint.text = when (pv.fingerDrag) {
            FingerDrag.AUTO -> "Malt, bis der Stift einmal benutzt wurde. Danach malt nur noch der Stift."
            FingerDrag.DRAW -> "Finger malen wie der Stift. Dann kann auch der Handballen malen."
            FingerDrag.PAN -> "Ein Finger verschiebt das Bild, gemalt wird nur mit dem Stift."
            FingerDrag.NONE -> "Ein Finger macht nichts, gemalt wird nur mit dem Stift."
        }
    }
    showFingerHint()

    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(section("Finger"), gap(20))
        addView(uiText("Mit einem Finger ziehen", 14f, TEXT), gap(10))
        addView(segmented(FingerDrag.entries.map { it.label }, pv.fingerDrag.ordinal) {
            pv.fingerDrag = FingerDrag.entries[it]
            prefs.edit().putString("fingerDrag", pv.fingerDrag.name).apply()
            showFingerHint()
        }, gap(8))
        addView(fingerHint, gap(6))
        addView(switchRow("Lange drücken nimmt die Farbe auf", pv.fingerPick, "Wenn ein Finger nicht malt") {
            pv.fingerPick = it
            prefs.edit().putBoolean("fingerPick", it).apply()
        }, gap(14))
        addView(switchRow("Mit zwei Fingern drehen", pv.fingerRotate, "Verschieben und Zoomen gehen immer") {
            pv.fingerRotate = it
            prefs.edit().putBoolean("fingerRotate", it).apply()
        }, gap(12))
        addView(switchRow("Mit zwei Fingern tippen: Rückgängig", pv.tapGestures, "Mit drei Fingern: Wiederholen") {
            pv.tapGestures = it
            prefs.edit().putBoolean("tapGestures", it).apply()
        }, gap(12))
        addView(switchRow("Doppelt tippen: Schnellmenü", pv.doubleTapMenu, "Wenn ein Finger nicht malt") {
            pv.doubleTapMenu = it
            prefs.edit().putBoolean("doubleTapMenu", it).apply()
        }, gap(12))
        addView(LinearLayout(this@settings).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@settings).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText("Schnellmenü", 14f, TEXT))
                addView(uiText("$QUICK_SLOTS Plätze rund um Stift oder Finger, frei belegbar", 12f, MUTED))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(pill("Belegen", R.drawable.ic_grid, primary = false) { quickMenuDialog() })
        }, gap(14))

        addView(section("Stift"), gap(24))
        addView(uiText("Seitentaste beim Malen", 14f, TEXT), gap(10))
        addView(segmented(PenButton.entries.map { it.label }, pv.penButton.ordinal) {
            pv.penButton = PenButton.entries[it]
            prefs.edit().putString("penButton", pv.penButton.name).apply()
        }, gap(8))
        addView(LinearLayout(this@settings).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(LinearLayout(this@settings).apply {
                orientation = LinearLayout.VERTICAL
                addView(uiText("Kalibrierung", 14f, TEXT))
                addView(uiText("Wie Druck, Neigung und Tempo wirken, für alle Pinsel", 12f, MUTED))
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(pill("Kalibrieren", R.drawable.ic_sliders, primary = false) { dialog.dismiss(); calibration() })
        }, gap(14))

        // Light or dark for this app only (Android 12+); the system keeps the choice, our prefs only mark it.
        if (Build.VERSION.SDK_INT >= 31) {
            val modes = listOf(UiModeManager.MODE_NIGHT_AUTO, UiModeManager.MODE_NIGHT_NO, UiModeManager.MODE_NIGHT_YES)
            val chosen = prefs.getInt("nightMode", UiModeManager.MODE_NIGHT_AUTO)
            addView(section("Design"), gap(24))
            addView(segmented(listOf("Wie Android", "Hell", "Dunkel"), modes.indexOf(chosen).coerceAtLeast(0)) {
                if (modes[it] == chosen) return@segmented
                prefs.edit().putInt("nightMode", modes[it]).apply()
                // Open cards keep their colors, so close them; the toolbars are rebuilt (onConfigurationChanged).
                dialog.dismiss()
                over?.dismiss()
                getSystemService(UiModeManager::class.java).setApplicationNightMode(modes[it])
            }, gap(10))
        }
        setPadding(0, 0, 0, (8 * dp).toInt())
    }

    showCard(dialog, LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val p = (20 * dp).toInt()
        setPadding(p, p, p, (16 * dp).toInt())
        addView(uiText("Einstellungen", 18f, TEXT, medium = true))
        addView(uiText("Änderungen gelten sofort und bleiben gespeichert.", 12f, MUTED), gap(2))
        // Shrinks and scrolls when the window is too low.
        addView(ScrollView(this@settings).apply {
            isVerticalScrollBarEnabled = false
            addView(box)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        addView(LinearLayout(this@settings).apply {
            gravity = Gravity.END
            addView(pill("Fertig", 0, primary = true) { dialog.dismiss() })
        }, gap(12))
    }, 560)
}
