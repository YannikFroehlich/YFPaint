package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Test

class FittedRowTest {
    @Test
    fun fittingRowStaysAsItIs() = assertEquals(100 to 40, fitWidths(0, 100, 48, 6, 40, 28))

    @Test
    fun titleGivesWayFirst() = assertEquals(66 to 40, fitWidths(34, 100, 48, 6, 40, 28))

    @Test
    fun thenButtonsShrinkEnough() = assertEquals(48 to 38, fitWidths(60, 100, 48, 6, 40, 28))

    @Test
    fun rowWithoutTitle() = assertEquals(0 to 37, fitWidths(18, 0, 48, 8, 40, 28))

    @Test
    fun buttonsKeepTheirMinimum() = assertEquals(48 to 28, fitWidths(900, 100, 48, 6, 40, 28))
}
