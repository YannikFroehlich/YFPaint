package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Test

class GradientsTest {
    @Test
    fun sampleInterpolatesLinearly() {
        val spec = GradSpec(listOf(
            GradStop(0f, 0xFF000000.toInt()),
            GradStop(1f, 0xFFFFFFFF.toInt()),
        ))
        assertEquals(0xFF000000.toInt(), Gradients.sample(spec, 0f))
        assertEquals(0xFFFFFFFF.toInt(), Gradients.sample(spec, 1f))
        val mid = Gradients.sample(spec, 0.5f)
        assertEquals(128, mid shr 16 and 255)
        assertEquals(128, mid shr 8 and 255)
        assertEquals(128, mid and 255)
    }

    @Test
    fun encodeDecodeParamsRoundTrip() {
        val orig = Gradients.PRESETS[0].spec
        val params = Gradients.encodeParams(orig)
        val decoded = Gradients.decodeParams(params)
        assertEquals(orig.normalized.size, decoded.normalized.size)
        orig.normalized.zip(decoded.normalized).forEach { (a, b) ->
            assertEquals(a.pos, b.pos, 1e-5f)
            assertEquals(a.color, b.color)
        }
    }

    @Test
    fun reversedFlipsStopPositions() {
        val spec = GradSpec(listOf(
            GradStop(0.2f, 0xFFFF0000.toInt()),
            GradStop(0.9f, 0xFF0000FF.toInt()),
        ))
        val rev = spec.reversed()
        assertEquals(0.1f, rev.normalized[0].pos, 1e-5f)
        assertEquals(0xFF0000FF.toInt(), rev.normalized[0].color)
        assertEquals(0.8f, rev.normalized[1].pos, 1e-5f)
        assertEquals(0xFFFF0000.toInt(), rev.normalized[1].color)
    }

    @Test
    fun applyLutMapsLuminanceAndPreservesAlpha() {
        val spec = GradSpec(listOf(
            GradStop(0f, 0xFF0000FF.toInt()), // dark -> blue
            GradStop(1f, 0xFFFF0000.toInt()), // bright -> red
        ))
        val lut = Gradients.buildLut256(spec)
        val px = intArrayOf(
            0x00000000,         // transparent stays transparent
            0x80000000.toInt(), // semi-transparent black -> semi-transparent blue
            0xFFFFFFFF.toInt(), // white -> red
        )
        Gradients.applyLut(px, lut)
        assertEquals(0x00000000, px[0])
        assertEquals(0x800000FF.toInt(), px[1])
        assertEquals(0xFFFF0000.toInt(), px[2])
    }
}
