package de.yf.paint

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

// Undo in the real window, and times for undo and for long strokes off the wet path (instrumentation status "perf").
// Replaces the open picture.
// Only run it on an emulator (see CLAUDE.md).
class ViewTest {
    private val ins = InstrumentationRegistry.getInstrumentation()

    private fun report(text: String) = ins.sendStatus(0, Bundle().apply { putString("perf", text) })

    private fun find(v: View): PaintView? = v as? PaintView
        ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }

    private fun <T> ui(f: () -> T): T {
        var r: Result<T>? = null
        ins.runOnMainSync { r = runCatching(f) }
        return r!!.getOrThrow()
    }

    private fun open(): Pair<MainActivity, PaintView> {
        val a = ins.startActivitySync(
            Intent(ins.targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        val pv = ui { find(a.window.decorView)!! }
        for (i in 0..100) if (ui { pv.docW } == 0) SystemClock.sleep(50)
        SystemClock.sleep(1500)
        ui { pv.newPicture(pv.docW, pv.docH, -1) }
        return a to pv
    }

    private fun pen(action: Int, down: Long, t: Long, pts: List<Pair<Float, Float>>): MotionEvent {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS })
        fun at(p: Pair<Float, Float>) = arrayOf(MotionEvent.PointerCoords().apply { x = p.first; y = p.second; pressure = 0.6f; size = 1f })
        val e = MotionEvent.obtain(down, t - 4L * (pts.size - 1), action, 1, props, at(pts[0]), 0, 0, 1f, 1f, 1, 0, InputDevice.SOURCE_STYLUS, 0)
        for (k in 1 until pts.size) e.addBatch(t - 4L * (pts.size - 1 - k), at(pts[k]), 0)
        return e
    }

    // Four pen samples per frame (240 Hz) along a scribble over the picture that hold-to-shape recognizes as nothing.
    private fun stroke(a: MainActivity, pv: PaintView, name: String, frames: Int = 300, log: Boolean = true, beforeUp: (() -> Unit)? = null, setup: () -> Unit) {
        val times = ArrayList<Long>()
        val lock = Any()
        val listener = Window.OnFrameMetricsAvailableListener { _, m, _ ->
            synchronized(lock) { times += m.getMetric(FrameMetrics.DRAW_DURATION) + m.getMetric(FrameMetrics.SYNC_DURATION) + m.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION) }
        }
        val done = CountDownLatch(1)
        var worst = 0L
        var touch = 0L
        var up = 0L
        ui {
            setup()
            a.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
            val down = SystemClock.uptimeMillis()
            fun p(k: Int): Pair<Float, Float> {
                val t = k * 0.02f + 0.3f
                return pv.width * (0.58f + 0.3f * sin(3 * t)) to pv.height * (0.5f + 0.2f * sin(2.3f * t))
            }
            pen(MotionEvent.ACTION_DOWN, down, down, listOf(p(0))).let { pv.dispatchTouchEvent(it); it.recycle() }
            var f = 0
            var held = false
            Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(n: Long) {
                    if (f < frames) {
                        val t0 = System.nanoTime()
                        pen(MotionEvent.ACTION_MOVE, down, down + 16L * (f + 1), (1..4).map { p(f * 4 + it) }).let { pv.dispatchTouchEvent(it); it.recycle() }
                        val d = System.nanoTime() - t0
                        touch += d
                        worst = maxOf(worst, d)
                        f++
                        Choreographer.getInstance().postFrameCallback(this)
                    } else if (beforeUp != null && !held) {
                        // The pen rests while the test thread looks at the screen, then goes on from there.
                        held = true
                        val next = this
                        Thread {
                            SystemClock.sleep(600)
                            beforeUp()
                            Handler(Looper.getMainLooper()).post { Choreographer.getInstance().postFrameCallback(next) }
                        }.start()
                    } else {
                        val t0 = System.nanoTime()
                        pen(MotionEvent.ACTION_UP, down, down + 16L * (f + 1), listOf(p(f * 4))).let { pv.dispatchTouchEvent(it); it.recycle() }
                        up = System.nanoTime() - t0
                        done.countDown()
                    }
                }
            })
        }
        check(done.await(300, TimeUnit.SECONDS))
        SystemClock.sleep(500)
        ui { a.window.removeOnFrameMetricsAvailableListener(listener) }
        val t = synchronized(lock) { times.toList() }
        fun ms(l: List<Long>) = "%.1f".format(l.average() / 1e6)
        val n = t.size / 5
        if (log) report("$name: frame first fifth ${ms(t.take(n))} ms, last fifth ${ms(t.takeLast(n))} ms (${t.size} frames), touch avg ${"%.2f".format(touch / 1e6 / frames)} max ${"%.1f".format(worst / 1e6)} ms, pen up ${"%.0f".format(up / 1e6)} ms")
    }

    // Dropping a dragged layer or group: order, groups, the active layer, and one undo step each.
    @Test
    fun placeLayers() {
        val (a, pv) = open()
        ui {
            repeat(3) { pv.addLayer() }
            pv.layers.forEachIndexed { i, l -> l.name = "$i" }
            fun state() = pv.layers.joinToString(" ") { it.name + if (it.group != null) "g" else "" } + " active " + pv.layers[pv.active].name
            val (l0, l1, l2, l3) = pv.layers.toList()
            pv.active = 1
            pv.groupLayer()
            val g = l1.group!!
            assertEquals("0 1g 2 3 active 1", state())
            pv.placeLayers(listOf(l3), l0, g)
            assertEquals("0 3g 1g 2 active 1", state())
            pv.placeLayers(listOf(l3, l1), l2, g)
            assertEquals("0 2 3g 1g active 1", state())
            pv.placeLayers(listOf(l1), null, null)
            assertEquals("1 0 2 3g active 1", state())
            pv.placeLayers(listOf(l1), null, null) // where it is: no step
            pv.undo()
            assertEquals("0 2 3g 1g active 1", state())
            pv.undo()
            assertEquals("0 3g 1g 2 active 1", state())
            pv.undo()
            assertEquals("0 1g 2 3 active 1", state())
        }
        ui { a.finish() }
    }

    // Group, merge, hide and delete several layers at once: right list, right look, exact undo and redo.
    @Test
    fun severalLayers() {
        val (a, pv) = open()
        ui {
            fun layer(name: String, c: Int, x: Int) = PaintView.Layer(name, Bitmap.createBitmap(40, 10, Bitmap.Config.ARGB_8888).also {
                Canvas(it).drawRect(x.toFloat(), 0f, x + 10f, 10f, Paint().apply { color = c })
            }, filled = true)
            pv.load(PaintView.Project(40, 10, listOf(layer("0", Color.RED, 0), layer("1", Color.GREEN, 10), layer("2", Color.BLUE, 20), layer("3", Color.BLACK, 30)), 1, 4))
            val (l0, l1, l2, l3) = pv.layers.toList()
            fun state() = pv.layers.joinToString(" ") { it.name + (if (it.group != null) "g" else "") + (if (it.visible) "" else "-") } + " active " + pv.layers[pv.active].name
            fun step(expected: String, act: () -> Unit) {
                val before = state()
                act()
                assertEquals(expected, state())
                pv.undo()
                pv.finishReplay()
                assertEquals(before, state())
                pv.redo()
                pv.finishReplay()
                assertEquals(expected, state())
            }
            step("1 0g 2g 3 active 1") { pv.groupLayers(listOf(l2, l0)) }
            step("1 0g- 2g- 3 active 1") { pv.toggleLayers(listOf(l0, l2)) }
            step("1 0g 2g 3 active 1") { pv.toggleLayers(listOf(l0, l2)) }
            step("1 2g 3 active 1") { pv.deleteLayers(listOf(l0)) }
            pv.undo()
            assertEquals("1 0g 2g 3 active 1", state())
            // One of a group and one below: goes beside the group, never into it.
            pv.mergeLayers(listOf(l1, l0))
            assertEquals("1 2g 3 active 1", state())
            val m = pv.layers[0].bitmap
            assertEquals(listOf(Color.RED, Color.GREEN, 0, 0), listOf(5, 15, 25, 35).map { m.getPixel(it, 5) })
            pv.undo()
            assertEquals("1 0g 2g 3 active 1", state())
            pv.mergeLayers(listOf(l0, l2))
            assertEquals("1 0g 3 active 0", state())
            pv.undo()
            // The middle one of a group and the lowest layer: above the whole group.
            pv.groupLayers(listOf(l0, l2, l3))
            assertEquals("1 0g 2g 3g active 1", state())
            pv.mergeLayers(listOf(l1, l2))
            assertEquals("0g 3g 1 active 1", state())
            assertTrue(!pv.deleteLayers(pv.layers.toList()))
        }
        ui { a.finish() }
    }

    @Test
    fun longStrokes() {
        val (a, pv) = open()
        fun brush(name: String) = Brushes.presets.first { it.name == name }
        fun reset() {
            pv.newPicture(pv.docW, pv.docH, -1)
            pv.eraser = false
            pv.symType = null
            pv.size = 40f
            pv.opacity = 1f
            pv.brush = Brushes.presets[0]
        }
        stroke(a, pv, "eraser") { reset(); pv.eraser = true }
        stroke(a, pv, "Tusche below a layer") { reset(); pv.addLayer(); pv.active = 0; pv.brush = brush("Tusche") }
        stroke(a, pv, "Airbrush mirrored") { reset(); pv.symType = SymType.MIRROR_VH; pv.brush = brush("Airbrush"); pv.size = 120f }
        fun halfBlue() {
            pv.changeSelection(Bitmap.createBitmap(pv.docW, pv.docH, Bitmap.Config.ALPHA_8).also { Canvas(it).drawRect(0f, 0f, pv.docW / 2f, pv.docH.toFloat(), Paint()) }, "")
            pv.color = Color.BLUE
            pv.fillSelection()
            pv.deselect()
        }
        ui { reset(); halfBlue() }
        SystemClock.sleep(500) // until its GPU copy is there
        stroke(a, pv, "smudge") { pv.brush = brush("Verwischen"); pv.size = 80f }
        stroke(a, pv, "liquify") { pv.tool = Tool.LIQUIFY; pv.size = 120f }
        ui { pv.tool = Tool.BRUSH }
        stroke(a, pv, "kaleidoscope") { reset(); pv.symType = SymType.KALEIDO; pv.symN = 6 }
        ui { reset() }
    }

    // How long a fill with gap closing takes on a picture of the usual size.
    @Test
    fun gapFillTime() {
        val px = IntArray(1752 * 2800) { if (it % 1752 % 400 == 0 || it / 1752 % 700 == 0) Color.BLACK else 0 }
        val times = (1..5).map { val t = System.nanoTime(); gapFill(px, 1752, 2800, 200, 300, 0.1f, 38); (System.nanoTime() - t) / 1_000_000 }
        report("gap fill: $times ms")
    }

    @Test
    fun undo() {
        val (a, pv) = open()
        fun short() = stroke(a, pv, "-", 8, false) {}
        ui { pv.eraser = false; pv.size = 30f }
        short()
        repeat(4) {
            val l = CountDownLatch(1)
            ui { pv.applyFilter(FilterKind.BLUR, floatArrayOf(8f)) { l.countDown() } }
            l.await()
        }
        repeat(3) { short() }
        val steps = (1..6).map { ui { val t = System.nanoTime(); pv.undo(); (System.nanoTime() - t) / 1_000_000 } }
        report("undo after 4 blurs: $steps ms")
    }

    // The middle of the screen, where the strokes are.
    private fun screen(): IntArray {
        val b = ins.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        val w = b.width / 2
        val h = b.height * 2 / 5
        return IntArray(w * h).also { b.getPixels(it, 0, w, b.width * 2 / 5, b.height * 3 / 10, w, h) }
    }

    // A long stroke must look the same on the screen right before and right after the pen lifts.
    @Test
    fun penUpChangesNothing() {
        val (a, pv) = open()
        fun look(name: String, setup: () -> Unit) {
            var before = IntArray(0)
            ui {
                pv.newPicture(1080, 2200, -1)
                pv.eraser = false
                pv.symType = null
                pv.size = 60f
                pv.opacity = 1f
                pv.color = 0xFF1E88E5.toInt()
                pv.brush = Brushes.presets[0]
                pv.changeSelection(Bitmap.createBitmap(1080, 2200, Bitmap.Config.ALPHA_8).apply { eraseColor(Color.BLACK) }, "")
                pv.fillSelection()
                pv.deselect()
                pv.color = 0xFFE53935.toInt()
            }
            SystemClock.sleep(500)
            val empty = screen()
            stroke(a, pv, name, 150, false, { before = screen() }, setup)
            val after = screen()
            fun differ(x: IntArray, y: IntArray) = x.indices.count { i -> (0..16 step 8).any { abs((x[i] shr it and 255) - (y[i] shr it and 255)) > 40 } } * 100f / x.size
            report("$name: stroke covers ${differ(empty, after)} %, pen up changes ${differ(before, after)} %")
            assertTrue("$name is visible", differ(empty, after) > 3)
            assertTrue("$name changes when the pen lifts", differ(before, after) < 0.5f)
        }
        // Left half, with the selection's edge through the strokes.
        fun half() = pv.changeSelection(
            Bitmap.createBitmap(1080, 2200, Bitmap.Config.ALPHA_8).also { Canvas(it).drawRect(0f, 0f, 600f, 2200f, Paint()) }, "",
        )
        fun brush(name: String) = Brushes.presets.first { it.name == name }
        look("eraser") { pv.eraser = true }
        look("soft eraser") { pv.eraser = true; pv.brush = brush("Weicher Pinsel") }
        look("eraser in a selection") { half(); pv.eraser = true }
        look("chalk in a selection") { half(); pv.brush = brush("Kreide") }
        look("marker mirrored") { pv.symType = SymType.MIRROR_V; pv.brush = brush("Marker") }
        look("thin ends, kaleidoscope") { pv.symType = SymType.KALEIDO; pv.symN = 3; pv.size = 20f; pv.brush = brush("Manga-Feder") }
        fun halfRed() { half(); pv.fillSelection(); pv.deselect() }
        look("smudge mirrored") { halfRed(); pv.symType = SymType.MIRROR_H; pv.brush = brush("Farbe ziehen") }
        look("liquify") { halfRed(); pv.tool = Tool.LIQUIFY }
        look("color mixing") { pv.tool = Tool.BRUSH; halfRed(); pv.color = Color.YELLOW; pv.brush = brush("Mischpinsel") }
        look("eraser on a layer mask") { pv.addMask(false); pv.eraser = true }
        ui { pv.newPicture(1080, 1920, -1) }
    }

    private fun pixels(l: PaintView.Layer) = l.bitmap.run { IntArray(width * height).also { getPixels(it, 0, width, 0, 0, width, height) }.contentHashCode() }

    // Two layers that start with pixels, painted in turn with everything that is slow to replay. Every undo and redo
    // must bring back exactly the pixels from before, also where checkpoints no longer fit into memory.
    private fun undoExact(w: Int, h: Int, rounds: Int) {
        val (a, pv) = open()
        fun short() = stroke(a, pv, "-", 8, false) {}
        ui {
            fun layer(c: Int) = PaintView.Layer("", Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }, filled = true)
            pv.load(PaintView.Project(w, h, listOf(layer(-1), layer(0xFF00AA00.toInt()), layer(0x40FF0000)), 1, 3))
            pv.eraser = false
            pv.symType = null
            pv.size = w / 20f
        }
        val states = ArrayList<List<Int>>()
        fun state() = ui { pv.finishReplay(); pv.layers.map(::pixels) }
        val start = ui { pv.historyPos }
        states += state()
        fun step(f: () -> Unit) {
            f()
            states += state()
        }
        fun filter(k: Float) {
            val l = CountDownLatch(1)
            ui { pv.applyFilter(FilterKind.BLUR, floatArrayOf(k)) { l.countDown() } }
            l.await()
        }
        repeat(rounds) { r ->
            for (layer in 1..2) {
                ui { pv.active = layer; pv.brush = Brushes.presets.first { it.name == "Kohle" } }
                step { short() }
                step { filter(3f + r) }
                ui { pv.eraser = true }
                step { short() }
                ui { pv.eraser = false; pv.brush = Brushes.presets.first { it.smudge > 0f } }
                step { short() }
                ui { pv.symType = SymType.MIRROR_VH }
                step { short() }
                ui { pv.symType = null; pv.tool = Tool.LIQUIFY }
                step { short() }
                ui { pv.tool = Tool.BRUSH; pv.brush = Brushes.presets.first { it.name == "Mischpinsel" }.copy(colorJitter = 0.3f) }
                step { short() }
            }
        }
        assertEquals("every step is in the history", start + states.size - 1, ui { pv.historyPos })
        assertTrue("strokes change pixels", states.toSet().size == states.size)
        for (i in states.size - 2 downTo 0) {
            ui { pv.undo() }
            assertEquals("undo to step $i", states[i], state())
        }
        for (i in 1 until states.size) {
            ui { pv.redo() }
            assertEquals("redo to step $i", states[i], state())
        }
        ui { pv.goTo(start + 7) }
        assertEquals("jump to step 7", states[7], state())
        ui { pv.newPicture(1080, 1920, -1) }
    }

    // "Hindurchwirken" lets blend modes and adjustments in a group reach the layers below it, and a layer clipped to a
    // group shows only where the group has pixels.
    @Test
    fun groupsPassThroughAndClip() {
        val (a, pv) = open()
        ui {
            fun layer(c: Int, w: Int = 40) = PaintView.Layer("", Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888).also { b ->
                Canvas(b).apply { clipRect(0, 0, w, 40); drawColor(c) }
            }, filled = true)
            fun at(x: Int) = pv.export().getPixel(x, 20)
            fun near(what: String, want: Int, got: Int) =
                assertTrue("$what: ${Integer.toHexString(got)}", (0..16 step 8).all { abs((want shr it and 255) - (got shr it and 255)) <= 2 })
            val g = PaintView.Group("G")
            val gray = 0xFF808080.toInt()
            val shade = layer(gray, 20).apply { group = g; blend = BlendMode.MULTIPLY }
            fun show(vararg l: PaintView.Layer) = pv.load(PaintView.Project(40, 40, l.toList(), 0, l.size))
            show(layer(gray), shade)
            near("isolated", gray, at(5))
            g.passThrough = true
            near("multiplied with the layer below", 0xFF404040.toInt(), at(5))
            g.opacity = 0.5f
            near("half of it", 0xFF606060.toInt(), at(5))
            g.opacity = 1f
            val invert = PaintView.Layer("", Bitmap.createBitmap(40, 40, Bitmap.Config.ARGB_8888)).apply {
                adjust = PaintView.Adjust(FilterKind.INVERT, FilterKind.INVERT.defaults())
            }
            show(layer(Color.RED), layer(Color.BLUE, 20).apply { group = g }, invert.apply { group = g })
            near("adjustment on the layer below", Color.CYAN, at(30))
            g.passThrough = false
            near("adjustment inside only", Color.RED, at(30))
            near("adjustment on its group", Color.YELLOW, at(5))
            invert.group = null
            invert.clip = true
            near("adjustment clipped to the group", Color.YELLOW, at(5))
            near("and to nothing else", Color.RED, at(30))
            show(layer(Color.RED), layer(gray, 10).apply { group = g }, layer(gray, 20).apply { group = g }, layer(Color.BLUE).apply { clip = true })
            near("clipped to all layers of the group", Color.BLUE, at(15))
            near("nothing beside the group", Color.RED, at(30))
            g.visible = false
            near("hidden with its group", Color.RED, at(15))
            pv.newPicture(1080, 1920, -1)
        }
        ui { a.finish() }
    }

    // Turning, extending and cropping are undo steps: size, pixels and the steps before and after them.
    @Test
    fun canvasSteps() {
        val (a, pv) = open()
        ui {
            val b = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888).apply { setPixel(3, 5, Color.RED) }
            pv.load(PaintView.Project(40, 60, listOf(PaintView.Layer("", b, filled = true)), 0, 1))
            fun red(): String {
                val l = pv.layers[0].bitmap
                assertEquals("${pv.docW} x ${pv.docH}", "${l.width} x ${l.height}")
                val at = (0 until l.width * l.height).filter { l.getPixel(it % l.width, it / l.width) == Color.RED }
                return "${pv.docW}x${pv.docH} " + at.joinToString { "${it % l.width},${it / l.width}" }
            }
            val steps = ArrayList<String>()
            fun step(want: String, f: () -> Unit) {
                f()
                assertEquals(want, red())
                steps += want
            }
            step("40x60 3,5") {}
            step("60x40 54,3") { pv.turnCanvas(clockwise = true) }
            step("80x50 64,8") { pv.extendCanvas(80, 50, 0.5f, 0.5f) }
            step("50x80 8,15") { pv.turnCanvas(clockwise = false) }
            step("80x80 38,15") { pv.extendCanvas(80, 80, 1f, 0f) }
            for (s in steps.dropLast(1).reversed()) {
                pv.undo()
                assertEquals(s, red())
            }
            for (s in steps.drop(1)) {
                pv.redo()
                assertEquals(s, red())
            }
            // Painted before and after a step, then back to the start in one jump.
            pv.goTo(0)
            assertEquals(steps[0], red())
            pv.selectAll()
            pv.color = Color.BLUE
            pv.fillSelection()
            pv.turnCanvas(clockwise = true)
            pv.clear()
            assertEquals(0, pv.layers[0].bitmap.getPixel(9, 9))
            pv.goTo(0)
            assertEquals(steps[0], red())
            pv.goTo(pv.historySize)
            pv.undo()
            assertEquals(Color.BLUE, pv.layers[0].bitmap.getPixel(9, 9))
            assertEquals("60 x 40", "${pv.docW} x ${pv.docH}")
            pv.newPicture(1080, 1920, -1)
        }
        ui { a.finish() }
    }

    @Test
    fun freeTransformHandles() {
        fun Placement.at(i: Int) = handles(10f).let { "${it[2 * i].roundToInt()},${it[2 * i + 1].roundToInt()}" }
        val p = Placement(TransformKind.FREE, Rect(0, 0, 100, 50))
        assertEquals("50,-10", p.at(Placement.ROTATE))
        p.moveHandle(2, 200f, 100f) // a corner keeps the proportions, the opposite one stays
        assertEquals("0,0 200,100", p.at(0) + " " + p.at(2))
        p.moveHandle(7, 100f, 0f) // the left side stretches
        assertEquals("100,0 200,100", p.at(0) + " " + p.at(2))
        p.moveHandle(Placement.ROTATE, 500f, 51f) // up points right now, stuck to the angle
        assertEquals("200,0 100,100", p.at(0) + " " + p.at(2))
        assertEquals("210,50", p.at(Placement.ROTATE))
        p.moveHandle(4, 260f, 50f) // the (former) top side, now on the right
        assertEquals("260,0 100,100", p.at(0) + " " + p.at(2))
        p.moveHandle(4, 0f, 50f) // never through the opposite side
        assertEquals("104,0 100,100", p.at(0) + " " + p.at(2))
        assertTrue(p.contains(102f, 50f) && !p.contains(110f, 50f))
    }

    @Test
    fun undoExactSmall() = undoExact(1000, 1400, 3)

    // 48 MB per layer copy.
    @Test
    fun undoExactLarge() = undoExact(3000, 4000, 2)
}
