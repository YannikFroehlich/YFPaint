package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TrashTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun createPicture(picturesDir: File, id: String, name: String? = null) {
        picturesDir.mkdirs()
        File(picturesDir, "$id.yfpaint").writeText("zip-$id")
        File(picturesDir, "$id.png").writeText("thumb-$id")
        if (name != null) File(picturesDir, "$id.name").writeText(name)
        File(picturesDir, "$id-frames").apply { mkdirs(); File(this, "000000.jpg").writeText("frame") }
        File(picturesDir, "$id-versions").apply { mkdirs(); File(this, "1.yfpaint").writeText("v1") }
    }

    @Test
    fun moveToTrashAndRestorePreservesAllFiles() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        createPicture(pictures, "1000", "Landschaft")

        val t0 = 1_700_000_000_000L
        assertTrue(movePictureToTrash(pictures, trash, "1000", now = t0))
        assertFalse(File(pictures, "1000.yfpaint").exists())
        assertFalse(File(pictures, "1000-frames").exists())
        assertFalse(File(pictures, "1000-versions").exists())

        val listed = listTrash(trash, now = t0)
        assertEquals(1, listed.size)
        assertEquals("1000", listed[0].id)
        assertEquals(30, listed[0].daysLeft)
        assertEquals("Landschaft", trashNameOf(trash, "1000"))

        val restoredId = restorePictureFromTrash(pictures, trash, "1000", now = t0 + 1000)
        assertEquals("1000", restoredId)
        assertTrue(File(pictures, "1000.yfpaint").exists())
        assertTrue(File(pictures, "1000.png").exists())
        assertEquals("Landschaft", File(pictures, "1000.name").readText())
        assertTrue(File(pictures, "1000-frames/000000.jpg").exists())
        assertTrue(File(pictures, "1000-versions/1.yfpaint").exists())
        assertTrue(listTrash(trash, now = t0 + 1000).isEmpty())
        assertFalse(File(trash, "1000.deleted").exists())
    }

    @Test
    fun restoreAvoidsOverwritingExistingId() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        createPicture(pictures, "2000", "Alt")
        val t0 = 1_700_000_000_000L
        assertTrue(movePictureToTrash(pictures, trash, "2000", now = t0))

        // Another picture with the same id appears (e.g. from backup restore).
        createPicture(pictures, "2000", "Neu")

        val restoredId = restorePictureFromTrash(pictures, trash, "2000", now = t0 + 5000)
        assertNotNull(restoredId)
        assertNotEquals("2000", restoredId)
        assertEquals("Neu", File(pictures, "2000.name").readText())
        assertEquals("Alt", File(pictures, "$restoredId.name").readText())
        assertTrue(File(pictures, "$restoredId-versions/1.yfpaint").exists())
    }

    @Test
    fun trashingDuplicateIdPreservesEarlierTrashedPicture() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        createPicture(pictures, "3000", "Erstes")
        val t0 = 1_700_000_000_000L
        assertTrue(movePictureToTrash(pictures, trash, "3000", now = t0))

        // Same id reappears without a name (e.g., backup restore + cleared name) and is trashed again.
        createPicture(pictures, "3000", name = null)
        assertTrue(movePictureToTrash(pictures, trash, "3000", now = t0 + 1000))

        val listed = listTrash(trash, now = t0 + 2000)
        assertEquals(2, listed.size)
        val names = listed.map { trashNameOf(trash, it.id) }.toSet()
        assertEquals(setOf("Erstes", null), names)
    }

    @Test
    fun purgeDeletesOnlyPicturesOlderThan30Days() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        createPicture(pictures, "100", "Alt")
        createPicture(pictures, "200", "Frisch")

        val t0 = 1_700_000_000_000L
        movePictureToTrash(pictures, trash, "100", now = t0)
        movePictureToTrash(pictures, trash, "200", now = t0 + 5 * TRASH_DAY_MS)

        // After 29 days + 23 hours: both still present, older one has 1 day left.
        val almost30 = t0 + 30 * TRASH_DAY_MS - 3_600_000L
        assertEquals(0, purgeExpiredTrash(trash, now = almost30))
        val before = listTrash(trash, now = almost30)
        assertEquals(listOf("200", "100"), before.map { it.id })
        assertEquals(1, before.first { it.id == "100" }.daysLeft)
        assertEquals(6, before.first { it.id == "200" }.daysLeft)

        // At exactly 30 days: older one is purged, newer one stays.
        val at30 = t0 + 30 * TRASH_DAY_MS
        assertEquals(1, purgeExpiredTrash(trash, now = at30))
        assertFalse(File(trash, "100.yfpaint").exists())
        assertFalse(File(trash, "100.deleted").exists())
        assertFalse(File(trash, "100-versions").exists())
        assertTrue(File(trash, "200.yfpaint").exists())
        assertEquals(listOf("200"), listTrash(trash, now = at30).map { it.id })
    }

    @Test
    fun emptyTrashRemovesAllTrashedPictures() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        createPicture(pictures, "1")
        createPicture(pictures, "2")
        movePictureToTrash(pictures, trash, "1", now = 1000L)
        movePictureToTrash(pictures, trash, "2", now = 2000L)

        assertEquals(2, emptyTrash(trash))
        assertTrue(listTrash(trash, now = 3000L).isEmpty())
        assertTrue(trash.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun missingPictureReturnsFalseOrNull() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        assertFalse(movePictureToTrash(pictures, trash, "missing"))
        assertNull(restorePictureFromTrash(pictures, trash, "missing"))
    }
}
