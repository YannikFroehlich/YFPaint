package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Test

class UndoPlanTest {
    @Test
    fun slowAirbrushRenderTimeScalesUpWeight() {
        assertEquals(1, weightFromRenderMs(0L, 8L, 25))
        assertEquals(1, weightFromRenderMs(7L, 8L, 25))
        assertEquals(5, weightFromRenderMs(40L, 8L, 25))
        assertEquals(25, weightFromRenderMs(200L, 8L, 25))
        assertEquals(25, weightFromRenderMs(1200L, 8L, 25))
    }

    @Test
    fun planCheckpointIndicesCapsToLatestMaxCount() {
        // 15 heavy airbrush strokes (each worth a full checkpoint): only the last 8 should be snapshotted during replay.
        val heavy = List(15) { 25 }
        val planned = planCheckpointIndices(heavy, start = 0, threshold = 25, maxCount = 8)
        assertEquals((7..14).toSet(), planned)
    }

    @Test
    fun planCheckpointIndicesGroupsLightStrokes() {
        val light = List(60) { 1 }
        val planned = planCheckpointIndices(light, start = 0, threshold = 25, maxCount = 8)
        assertEquals(setOf(24, 49), planned)
    }
}
