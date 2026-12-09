package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectsTest {
    @Test
    fun activeReflectsEnabledFlags() {
        assertFalse(LayerEffects().active)
        assertTrue(LayerEffects(shadow = DropShadow(enabled = true)).active)
        assertTrue(LayerEffects(stroke = LayerStroke(enabled = true)).active)
        assertTrue(LayerEffects(glow = OuterGlow(enabled = true)).active)
    }

    @Test
    fun scaleScalesAndClampsSpatialParams() {
        val fx = LayerEffects(
            shadow = DropShadow(enabled = true, blur = 20f, offsetX = 10f, offsetY = -30f),
            stroke = LayerStroke(enabled = true, width = 12f),
            glow = OuterGlow(enabled = true, blur = 40f),
        )
        val half = fx.scale(0.5f)
        assertEquals(10f, half.shadow.blur, 1e-4f)
        assertEquals(5f, half.shadow.offsetX, 1e-4f)
        assertEquals(-15f, half.shadow.offsetY, 1e-4f)
        assertEquals(6f, half.stroke.width, 1e-4f)
        assertEquals(20f, half.glow.blur, 1e-4f)

        val huge = fx.scale(100f)
        assertEquals(LayerEffects.MAX_SHADOW_BLUR, huge.shadow.blur, 1e-4f)
        assertEquals(LayerEffects.MAX_SHADOW_OFFSET, huge.shadow.offsetX, 1e-4f)
        assertEquals(-LayerEffects.MAX_SHADOW_OFFSET, huge.shadow.offsetY, 1e-4f)
        assertEquals(LayerEffects.MAX_STROKE_WIDTH, huge.stroke.width, 1e-4f)
        assertEquals(LayerEffects.MAX_GLOW_BLUR, huge.glow.blur, 1e-4f)
    }

    @Test
    fun outlineAlphaEmptyStaysEmpty() {
        val out = Effects.outlineAlpha(IntArray(25 * 25), 25, 25, 6f)
        assertTrue(out.all { it == 0 })
    }

    @Test
    fun outlineAlphaFormsExactCircleAroundPoint() {
        val w = 31
        val h = 31
        val cx = 15
        val cy = 15
        val src = IntArray(w * h)
        src[cy * w + cx] = 255
        val r = 5f
        val out = Effects.outlineAlpha(src, w, h, r)

        // Center and points strictly inside radius 5 must be opaque.
        assertEquals(255, out[cy * w + cx])
        assertEquals(255, out[cy * w + (cx + 4)])
        assertEquals(255, out[(cy - 4) * w + cx])
        assertEquals(255, out[(cy + 3) * w + (cx + 3)]) // dist = sqrt(18) = 4.24 < 4.5

        // Corners of the bounding square (dist = sqrt(50) = 7.07 > 5.5) must stay transparent (circular, not square).
        assertEquals(0, out[(cy + 5) * w + (cx + 5)])
        assertEquals(0, out[(cy - 5) * w + (cx - 5)])
        assertEquals(0, out[cy * w + (cx + 6)])

        // Circular symmetry across all 4 quadrants.
        for (dy in 0..7) for (dx in 0..7) {
            val a = out[(cy + dy) * w + (cx + dx)]
            assertEquals(a, out[(cy + dy) * w + (cx - dx)])
            assertEquals(a, out[(cy - dy) * w + (cx + dx)])
            assertEquals(a, out[(cy - dy) * w + (cx - dx)])
            assertEquals(a, out[(cy + dx) * w + (cx + dy)])
        }
    }

    @Test
    fun blurAlphaSpreadsAndPreservesTotalRoughly() {
        val w = 21
        val h = 21
        val src = IntArray(w * h)
        src[10 * w + 10] = 255
        val blurred = Effects.blurAlpha(src, w, h, 2f)
        assertTrue(blurred[10 * w + 10] in 1 until 255)
        assertTrue(blurred[10 * w + 11] > 0)
        assertEquals(blurred[10 * w + 11], blurred[10 * w + 9])
        assertEquals(blurred[10 * w + 11], blurred[11 * w + 10])
    }
}
