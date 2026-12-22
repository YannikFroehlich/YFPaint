package de.yf.paint

import android.graphics.Bitmap
import android.graphics.BlendMode
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

// Groups survive a PSD round trip: membership, name, visibility, opacity, blend mode and collapsed.
class PsdTest {
    @Test
    fun groupsRoundTrip() {
        fun layer(name: String, color: Int) = PaintView.Layer(name, Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
        val g = PaintView.Group("Köpfe").apply { opacity = 0.5f; blend = BlendMode.MULTIPLY; visible = false; collapsed = true }
        val a = layer("Unten", Color.RED)
        val b = layer("In Gruppe 1", Color.GREEN).apply { group = g; opacity = 0.8f }
        val c = layer("In Gruppe 2", Color.BLUE).apply { group = g }
        val d = layer("Oben", Color.BLACK)
        val p = PaintView.Project(40, 30, listOf(a, b, c, d), 3, 4)
        val out = ByteArrayOutputStream()
        writePsd(out, p, Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888))
        val back = readPsd(ByteArrayInputStream(out.toByteArray())).layers
        assertEquals(listOf("Papier", "Unten", "In Gruppe 1", "In Gruppe 2", "Oben"), back.map { it.name })
        assertNull(back[1].group)
        assertNull(back[4].group)
        val bg = back[2].group!!
        assertSame(bg, back[3].group)
        assertEquals("Köpfe", bg.name)
        assertEquals(0.5f, bg.opacity, 0.01f)
        assertEquals(BlendMode.MULTIPLY, bg.blend)
        assertEquals(false, bg.visible)
        assertEquals(true, bg.collapsed)
        assertEquals(false, bg.passThrough)
        assertEquals(0.8f, back[2].opacity, 0.01f)
        assertEquals(Color.GREEN, back[2].bitmap.getPixel(5, 5))

        g.passThrough = true
        g.blend = BlendMode.SRC_OVER
        out.reset()
        writePsd(out, p, Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888))
        val through = readPsd(ByteArrayInputStream(out.toByteArray())).layers[2].group!!
        assertEquals(true, through.passThrough)
        assertEquals(BlendMode.SRC_OVER, through.blend)
    }
}
