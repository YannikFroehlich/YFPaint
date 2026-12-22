package de.yf.paint

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupsTest {
    // android.jar's Bitmap can't be created in a unit test; these functions never look at it.
    private val bitmap = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").run {
        isAccessible = true
        (get(null) as sun.misc.Unsafe).allocateInstance(Bitmap::class.java) as Bitmap
    }

    private val g = PaintView.Group("G")

    // One layer per word: g = in the group, c = clipped, a = adjustment, h = hidden, - = none of these.
    private fun list(s: String) = s.split(" ").map { w ->
        PaintView.Layer(w, bitmap).apply {
            if ('g' in w) group = g
            clip = 'c' in w
            visible = 'h' !in w
            if ('a' in w) adjust = PaintView.Adjust(FilterKind.entries[0], floatArrayOf())
        }
    }

    @Test
    fun passThroughOnlyWithoutSomethingClippedToTheGroup() {
        assertEquals(true, isolated(list("- g g -"), 1))
        g.passThrough = true
        assertEquals(false, isolated(list("- g g -"), 1))
        assertEquals(false, isolated(list("- g gc - c"), 1))
        assertEquals(true, isolated(list("- g g c"), 1))
        assertEquals(true, isolated(list("- g g ca"), 2))
        assertEquals(true, isolated(list("- g g a c"), 1))
        assertEquals(false, isolated(list("- g g ch"), 1)) // hidden: nothing is clipped
    }

    @Test
    fun clippedAdjustmentFindsItsBase() {
        assertEquals(true, isClippedAdjust(list("- c ca"), 2))
        assertEquals(true, isClippedAdjust(list("g g ca"), 2)) // the group
        assertEquals(true, isClippedAdjust(list("g g c ca"), 3))
        assertEquals(false, isClippedAdjust(list("- gca g"), 1)) // clipping stays inside the group
        assertEquals(false, isClippedAdjust(list("ca -"), 0))
        assertEquals(false, isClippedAdjust(list("- a ca"), 2)) // on an adjustment
        assertEquals(false, isClippedAdjust(list("- a"), 1))
    }

    @Test
    fun clipSpanKeepsAGroupAndItsClippedLayersTogether() {
        val l = list("- g g c c - c -")
        for (i in 1..4) assertEquals("layer $i", 1..4, clipSpan(l, i))
        for (i in 5..6) assertEquals("layer $i", 5..6, clipSpan(l, i))
        assertEquals(0..0, clipSpan(l, 0))
        assertEquals(7..7, clipSpan(l, 7))
    }

    @Test
    fun passThroughLayersBringTheGroupsSettings() {
        val l = list("g").single().apply { opacity = 0.5f }
        g.opacity = 0.5f
        assertEquals(0.25f, l.opacityIn(null), 0f)
        assertEquals(0.5f, l.opacityIn(g), 0f)
        g.visible = false
        assertEquals(false, l.shownIn(null))
        assertEquals(true, l.shownIn(g))
    }
}
