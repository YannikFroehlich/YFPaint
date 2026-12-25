package de.yf.paint

import android.graphics.Typeface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TextAndTimelapseTest {

    @Test
    fun textStyleCombinesBoldAndItalic() {
        assertEquals(Typeface.NORMAL, textStyle(bold = false, italic = false))
        assertEquals(Typeface.BOLD, textStyle(bold = true, italic = false))
        assertEquals(Typeface.ITALIC, textStyle(bold = false, italic = true))
        assertEquals(Typeface.BOLD_ITALIC, textStyle(bold = true, italic = true))
    }

    @Test
    fun sanitizeFontFileNameKeepsValidExtensionAndStripsPaths() {
        assertEquals("MyFont-Regular.ttf", sanitizeFontFileName("/storage/emulated/0/Download/MyFont-Regular.ttf"))
        assertEquals("Display_Font.otf", sanitizeFontFileName("C:\\Fonts\\Display:Font.OTF"))
        assertEquals("name.ttf", sanitizeFontFileName("weird/name.exe"))
        assertTrue(sanitizeFontFileName("...").endsWith(".ttf"))
        for (raw in listOf("MyFont-Regular.ttf", "Display:Font.OTF", "...", "ä ö.ttf")) assertTrue(raw, isFontFile(sanitizeFontFileName(raw)))
        for (bad in listOf("../a.ttf", "a/b.ttf", "a\\b.otf", ".ttf", "a.ttf.tmp", "a.png")) assertTrue(bad, !isFontFile(bad))
    }

    @Test
    fun selectTimelapseFramesReturnsAllWhenNoTargetOrShortEnough() {
        val frames = (0 until 120).toList()
        assertEquals(frames, selectTimelapseFrames(frames, targetSeconds = null))
        assertEquals(frames, selectTimelapseFrames(frames, targetSeconds = 30))
    }

    @Test
    fun selectTimelapseFramesCaps30SecondCutPreservingEndpoints() {
        val frames = (0 until 2500).toList()
        val picked = selectTimelapseFrames(frames, targetSeconds = 30, fps = 30, holdFrames = 60)
        // 30s * 30fps - 60 hold frames = 840 unique frames
        assertEquals(840, picked.size)
        assertEquals(0, picked.first())
        assertEquals(2499, picked.last())
        // Strictly monotonic non-decreasing order
        for (i in 1 until picked.size) {
            assertTrue("frame $i should be > frame ${i - 1}", picked[i] > picked[i - 1])
        }
    }

    @Test
    fun selectTimelapseFramesHandlesTinyInputs() {
        assertEquals(emptyList<Int>(), selectTimelapseFrames(emptyList<Int>(), targetSeconds = 30))
        assertEquals(listOf(1), selectTimelapseFrames(listOf(1), targetSeconds = 30))
        assertEquals(listOf(1, 2), selectTimelapseFrames(listOf(1, 2), targetSeconds = 30))
    }
}
