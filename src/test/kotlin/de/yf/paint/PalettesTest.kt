package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PalettesTest {
    @Test
    fun harmonyAnglesAreExact() {
        val red = 0xFFFF0000.toInt() // hue = 0°
        val comp = Palettes.harmony(red, HarmonyKind.COMPLEMENT)
        assertEquals(2, comp.size)
        assertEquals(red, comp[0])
        assertEquals(0xFF00FFFF.toInt(), comp[1]) // cyan = 180°

        val triad = Palettes.harmony(red, HarmonyKind.TRIAD)
        assertEquals(3, triad.size)
        assertEquals(red, triad[0])
        assertEquals(0xFF00FF00.toInt(), triad[1]) // green = 120°
        assertEquals(0xFF0000FF.toInt(), triad[2]) // blue = 240°

        val analog = Palettes.harmony(red, HarmonyKind.ANALOG)
        assertEquals(3, analog.size)
        assertEquals(red, analog[1])

        val tetrad = Palettes.harmony(red, HarmonyKind.TETRAD)
        assertEquals(4, tetrad.size)
        assertEquals(red, tetrad[0])
    }

    @Test
    fun extractFindsDominantColorsAndSkipsTransparent() {
        val red = 0xFFE02020.toInt()
        val blue = 0xFF2040E0.toInt()
        val green = 0xFF20C040.toInt()
        val px = IntArray(400) { i ->
            when {
                i < 100 -> 0x00000000 // transparent: ignored
                i < 200 -> red
                i < 300 -> blue
                else -> green
            }
        }
        val extracted = Palettes.extractFromPixels(px, count = 8)
        assertEquals(3, extracted.size)
        assertTrue(red in extracted)
        assertTrue(blue in extracted)
        assertTrue(green in extracted)
    }

    @Test
    fun extractEmptyWhenAllTransparent() {
        assertTrue(Palettes.extractFromPixels(IntArray(64), count = 8).isEmpty())
    }
}
