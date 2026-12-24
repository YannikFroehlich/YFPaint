package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrushPresetsTest {
    // The last brush, sizes and imports find a brush by its name.
    @Test
    fun namesAreUnique() {
        val twice = Brushes.presets.groupingBy { it.name }.eachCount().filter { it.value > 1 }.keys
        assertEquals(emptySet<String>(), twice)
        assertEquals("the default brush stays", "Stift", Brushes.presets[0].name)
    }

    // Smooth lines ignore the head, so such a setting there would be a mistake.
    @Test
    fun smoothPresetsSetNothingInVain() {
        for (b in Brushes.presets.filter { it.smooth }) assertTrue(
            b.name,
            b.tip == Tip.ROUND && b.flow == 1f && b.roundness == 1f && b.scatter == 0f && b.sizeJitter == 0f && b.pressureFlow == 0f,
        )
    }
}
