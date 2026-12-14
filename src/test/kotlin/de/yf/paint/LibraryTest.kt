package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryTest {
    private data class Item(val name: String, val value: Int)

    private fun merge(existing: List<Item>, incoming: List<Item>, reserved: Set<String> = emptySet()) =
        mergeByName(existing, incoming, { it.name }, { a, b -> a.value == b.value }, { i, n -> i.copy(name = n) }, reserved)

    @Test
    fun sameNameAndContentIsSkipped() {
        assertEquals(emptyList<Item>(), merge(listOf(Item("Kreide", 1)), listOf(Item("Kreide", 1))))
    }

    @Test
    fun takenNameGetsANumber() {
        val added = merge(listOf(Item("Kreide", 1)), listOf(Item("Kreide", 2), Item("Kreide", 3)))
        assertEquals(listOf(Item("Kreide 2", 2), Item("Kreide 3", 3)), added)
    }

    @Test
    fun reservedPresetNamesAreNotTaken() {
        assertEquals(listOf(Item("Stift 2", 5)), merge(emptyList(), listOf(Item("Stift", 5)), setOf("Stift")))
    }

    @Test
    fun secondImportOfARenamedItemAddsNothing() {
        val existing = listOf(Item("Kreide", 1))
        val first = merge(existing, listOf(Item("Kreide", 2)))
        assertEquals(emptyList<Item>(), merge(existing + first, listOf(Item("Kreide", 2))))
    }

    @Test
    fun blankNamesAreDropped() {
        assertEquals(emptyList<Item>(), merge(emptyList(), listOf(Item("  ", 1))))
    }
}
