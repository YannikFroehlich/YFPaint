package de.yf.paint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GalleryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun pic(id: Long, name: String? = null, stack: String? = null, modified: Long = id, size: Long = 0) =
        GalleryPicture(id.toString(), name, stack, modified, size)

    private fun ids(entries: List<GalleryEntry>) = entries.map {
        when (it) {
            is GalleryEntry.Picture -> it.picture.id
            is GalleryEntry.Stack -> "[${it.name}: ${it.pictures.joinToString(",") { p -> p.id }}]"
        }
    }

    @Test
    fun sortsByChangeCreationNameAndSize() {
        val all = listOf(
            pic(1, "Zebra", modified = 50, size = 300),
            pic(2, null, modified = 40, size = 900),
            pic(3, "äpfel", modified = 60, size = 100),
            pic(4, "Birne", modified = 10, size = 500),
        )
        assertEquals(listOf("3", "1", "2", "4"), ids(galleryEntries(all, GallerySort.MODIFIED)))
        assertEquals(listOf("4", "3", "2", "1"), ids(galleryEntries(all, GallerySort.CREATED)))
        // German collation: "äpfel" next to "a", unnamed last.
        assertEquals(listOf("3", "4", "1", "2"), ids(galleryEntries(all, GallerySort.NAME)))
        assertEquals(listOf("2", "4", "1", "3"), ids(galleryEntries(all, GallerySort.SIZE)))
    }

    @Test
    fun theOpenPictureLeadsOnlyWhenSortedByChange() {
        val all = listOf(pic(1, "A", modified = 10), pic(2, "B", modified = 20))
        assertEquals(listOf("1", "2"), ids(galleryEntries(all, GallerySort.MODIFIED, pinned = "1")))
        assertEquals(listOf("1", "2"), ids(galleryEntries(all, GallerySort.NAME, pinned = "2")))
    }

    @Test
    fun stacksGroupTheirPicturesAndSortLikeTheirNewest() {
        val all = listOf(
            pic(1, "Skizze 1", stack = "Drache", modified = 10),
            pic(2, "Skizze 2", stack = "Drache", modified = 70),
            pic(3, "Katze", modified = 50),
            pic(4, "Wald", stack = "Natur", modified = 30),
        )
        assertEquals(listOf("[Drache: 2,1]", "3", "[Natur: 4]"), ids(galleryEntries(all, GallerySort.MODIFIED)))
        // By name the stack sorts as "Drache", its pictures by their own names.
        assertEquals(listOf("[Drache: 1,2]", "3", "[Natur: 4]"), ids(galleryEntries(all, GallerySort.NAME)))
        // The open picture brings its stack to the front.
        assertEquals(listOf("[Natur: 4]", "[Drache: 2,1]", "3"), ids(galleryEntries(all, GallerySort.MODIFIED, pinned = "4")))
        // Inside a stack: only its pictures.
        assertEquals(listOf("2", "1"), ids(galleryEntries(all, GallerySort.MODIFIED, stack = "Drache")))
        assertEquals(listOf("1"), ids(galleryEntries(all, GallerySort.MODIFIED, query = "1", stack = "Drache")))
        assertEquals(listOf("Drache", "Natur"), stackNames(all))
    }

    @Test
    fun searchFindsNamesAndStacksFlatIgnoringCaseAndAccents() {
        val all = listOf(
            pic(1, "Rosé Garten", modified = 10),
            pic(2, "Skizze", stack = "Rosen", modified = 20),
            pic(3, "Haus", modified = 30),
            pic(4, null, modified = 40),
        )
        assertEquals(listOf("2", "1"), ids(galleryEntries(all, GallerySort.MODIFIED, query = "ROSE")))
        assertEquals(listOf("1"), ids(galleryEntries(all, GallerySort.MODIFIED, query = "garten rose")))
        assertEquals(emptyList<String>(), ids(galleryEntries(all, GallerySort.MODIFIED, query = "Baum")))
        assertTrue(matchesQuery("Übung", "ubung"))
        assertFalse(matchesQuery(null, "a"))
    }

    @Test
    fun stackFilesRenameMergeAndDissolve() {
        val dir = tmp.newFolder("pictures")
        for (id in listOf("1", "2", "3")) File(dir, "$id.yfpaint").writeText("zip")
        setStack(dir, "1", "  Drache  ")
        setStack(dir, "2", "Drache")
        setStack(dir, "3", "Natur")
        assertEquals("Drache", stackOf(dir, "1"))
        assertEquals(mapOf("1" to "Drache", "2" to "Drache", "3" to "Natur"), listGallery(dir) { null }.associate { it.id to it.stack })

        assertEquals(2, renameStack(dir, "Drache", "Drachen"))
        assertEquals("Drachen", stackOf(dir, "2"))
        // Renaming to an existing stack's name merges them.
        assertEquals(1, renameStack(dir, "Natur", "Drachen"))
        assertEquals(setOf("Drachen"), listGallery(dir) { null }.mapNotNull { it.stack }.toSet())

        assertEquals(3, dissolveStack(dir, "Drachen"))
        assertNull(stackOf(dir, "1"))
        setStack(dir, "1", "X")
        setStack(dir, "1", "   ")
        assertFalse(stackFile(dir, "1").exists())
    }

    @Test
    fun stackGoesToTrashAndBackWithItsPicture() {
        val pictures = tmp.newFolder("pictures")
        val trash = File(tmp.root, "trash")
        File(pictures, "5.yfpaint").writeText("zip")
        setStack(pictures, "5", "Drache")
        assertTrue(movePictureToTrash(pictures, trash, "5", now = 1_000L))
        assertFalse(stackFile(pictures, "5").exists())
        assertEquals("5", restorePictureFromTrash(pictures, trash, "5", now = 2_000L))
        assertEquals("Drache", stackOf(pictures, "5"))
    }

    @Test
    fun hiddenBrokenPicturesComeBackWithoutReplacingAny() {
        val dir = tmp.newFolder("broken")
        File(dir, "5.yfpaint").writeText("new")
        File(dir, "5.yfpaint.defekt").writeText("old")
        File(dir, "9.yfpaint.defekt").writeText("alone")
        unhideBroken(dir)
        assertEquals("new", File(dir, "5.yfpaint").readText())
        assertEquals("old", File(dir, "6.yfpaint").readText())
        assertEquals("alone", File(dir, "9.yfpaint").readText())
    }

    @Test
    fun sizesReadNaturally() {
        assertEquals("900 B", sizeText(900))
        assertEquals("2 KB", sizeText(2048))
        assertEquals("2,5 MB", sizeText(2_621_440))
    }
}
