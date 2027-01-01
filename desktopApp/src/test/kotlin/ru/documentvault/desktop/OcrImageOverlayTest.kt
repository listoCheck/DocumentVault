package ru.documentvault.desktop

import com.fasterxml.jackson.databind.ObjectMapper
import java.awt.Color
import java.awt.image.BufferedImage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OcrImageOverlayTest {
    private val json = ObjectMapper()
    @Test fun `partial lines copy and highlight in both directions`() {
        val layer = OcrTextSelection(json.readTree("""{"words":[["Строка текста",0.1,0.2,0.9,0.25],["цифры 123",0.1,0.4,0.8,0.45]],"rises":[0.1,0]}"""))
        assertEquals("рока тек", layer.text(0, 0, 2, 9))
        assertEquals("рока тек", layer.text(0, 0, 9, 2))
        assertEquals("текста\nциф", layer.text(1, 0, 2, 7))
        val part = layer.selected(0, 0, 2, 3).single()
        assertTrue(part.left > .1 && part.right < .9 && part.rise in .001..0.09)
        assertEquals(2, layer.character(0, part.left + .00001))
        val unicode = ru.documentvault.ocr.TextSpan("е\u0308🚀б") { 1.0 }
        assertEquals("е\u0308", unicode.slice(0, 0))
        assertEquals("🚀", unicode.slice(1, 1))
    }

    @Test fun `covers the interword gap and exposes one selection box per line`() {
        val source = BufferedImage(600, 200, BufferedImage.TYPE_INT_RGB)
        source.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 600, 200); dispose() }
        val layout = json.readTree("""{"version":1,"words":[["HELLO",0.05,0.2,0.22,0.4],["WORLD",0.24,0.23,0.43,0.39],["NEXT",0.05,0.6,0.22,0.8]]}""")
        val result = OcrImageOverlay.render(source, layout)
        try {
            assertEquals(Color(224,226,225).rgb, result.getRGB(138, 38))
            assertEquals(Color.WHITE.rgb, result.getRGB(138, 100))
            val lines = OcrImageOverlay.lineLayout(layout, 600, 200)
            assertEquals(2, lines.path("words").size())
            assertEquals("HELLO WORLD", lines.path("words")[0][0].asText())
            assertEquals(3, layout.path("words").size())
        } finally { result.flush(); source.flush() }
    }
    @Test fun `fits each row independently without spilling into the margins`() {
        val source = BufferedImage(600, 400, BufferedImage.TYPE_INT_RGB)
        source.createGraphics().also { it.color = Color.WHITE; it.fillRect(0, 0, 600, 400); it.dispose() }
        val layout = json.readTree("""{"version":1,"words":[["AAA",0.05,0.1,0.25,0.24],["AAA",0.05,0.4,0.25,0.62],["AAA",0.05,0.74,0.25,0.98]]}""")
        val result = OcrImageOverlay.render(source, layout)
        try {
            val heights = listOf(0 until 130, 140 until 270, 280 until 400).map { ys ->
                val rows = ys.filter { y -> (30 until 150).any { x -> (result.getRGB(x, y) and 0xffffff) < 0x404040 } }
                assertTrue(rows.isNotEmpty()); rows.last() - rows.first()
            }
            // All three labels have the same text and available width. Width limits the font size.
            assertTrue(heights.all { it in 30..56 } && heights.max() - heights.min() <= 2)
            for (y in 0 until result.height) {
                val ink = (0 until result.width).filter { x -> (result.getRGB(x,y) and 0xffffff) < 0x404040 }
                if (ink.isNotEmpty()) assertTrue(ink.first() >= 30 && ink.last() < 150)
            }
            assertEquals(600, result.width)
            assertEquals(400, result.height)
        } finally { source.flush(); result.flush() }
    }
    @Test fun `long edits stay inside the original photo and remain selectable in full`() {
        val source=BufferedImage(200,140,BufferedImage.TYPE_INT_RGB)
        source.createGraphics().apply { color=Color.WHITE; fillRect(0,0,200,140); dispose() }
        val layout=json.readTree("""{"version":1,"words":[["ABCDEFGHIJKLMNO",0.1,0.2,0.25,0.6]]}""")
        val result=OcrImageOverlay.renderResult(source,layout)
        try {
            assertEquals(source.width, result.image.width)
            assertEquals(source.height, result.image.height)
            val selection = OcrTextSelection(result.layout)
            assertEquals("ABCDEFGHIJKLMNO", selection.text(0,0))
            assertEquals(0, selection.hit(.2,.35))
            assertEquals(-1, selection.hit(.26,.35))
            val ink = (0 until result.image.width).filter { x ->
                (0 until result.image.height).any { y -> (result.image.getRGB(x,y) and 0xffffff)<0x999999 }
            }
            assertTrue(ink.isNotEmpty() && ink.all { it in 20 until 50 })
        } finally { source.flush(); result.image.flush() }
    }
    @Test fun `renders gray cover and fitted text in supplied word bounds`() {
        val source = BufferedImage(400, 200, BufferedImage.TYPE_INT_RGB)
        source.createGraphics().also { it.color = Color.WHITE; it.fillRect(0, 0, 400, 200); it.color = Color.BLACK; it.fillRect(40, 40, 240, 50); it.dispose() }
        val layout = json.readTree("""{"version":1,"words":[["DOCUMENT",0.1,0.2,0.7,0.45],["bad",-1,0,1,1]]}""")
        val out = OcrImageOverlay.render(source, layout)
        try {
            assertEquals(Color(224, 226, 225).rgb, out.getRGB(38, 38))
            assertEquals(Color.WHITE.rgb, out.getRGB(5, 5))
            assertTrue((40 until 280).any { x -> (40 until 90).any { y -> (out.getRGB(x, y) and 0x00ffffff) < 0x00303030 } })
        } finally { source.flush(); out.flush() }
    }
    @Test fun `preserves uncertain words and matches glyph height to the original region`() {
        val source = BufferedImage(500, 220, BufferedImage.TYPE_INT_RGB)
        source.createGraphics().also { it.color = Color.WHITE; it.fillRect(0, 0, 500, 220); it.color = Color.BLACK; it.fillRect(20, 40, 180, 50); it.fillRect(260, 140, 100, 30); it.dispose() }
        val layout = json.readTree("""{"version":1,"words":[["DOCUMENT",0.04,0.18,0.40,0.41],["",0.52,0.64,0.72,0.78]]}""")
        val output = OcrImageOverlay.render(source, layout)
        try {
            assertEquals(Color.BLACK.rgb, output.getRGB(280, 150))
            val rows = (39 until 90).filter { y -> (20 until 200).any { x -> (output.getRGB(x, y) and 0xffffff) < 0x303030 } }
            assertTrue(rows.isNotEmpty() && rows.last() - rows.first() >= 10, "Uniform fitted text should remain readable: $rows")
        } finally { source.flush(); output.flush() }
    }
    @Test fun `rectifies perspective using android corner coordinates`() {
        val source = BufferedImage(300, 250, BufferedImage.TYPE_INT_RGB)
        source.createGraphics().also { it.color = Color.WHITE; it.fillRect(0, 0, 300, 250); it.dispose() }
        val layout = json.readTree("""{"version":1,"corners":[0.1,0.1,0.9,0.15,0.8,0.9,0.2,0.85],"words":[["WORD",0.1,0.2,0.5,0.4]]}""")
        val out = OcrImageOverlay.render(source, layout)
        try { assertTrue(out.width in 200..245); assertTrue(out.height in 180..230); assertTrue(((out.width * .1).toInt() until (out.width * .5).toInt()).any { x -> ((out.height * .2).toInt() until (out.height * .4).toInt()).any { y -> out.getRGB(x, y) == Color(224,226,225).rgb } }) }
        finally { source.flush(); out.flush() }
    }
    @Test fun `selection follows a slanted baseline at both ends`() {
        val selection = OcrTextSelection(json.readTree("""{"words":[["текст",0.1,0.2,0.9,0.25]],"rises":[0.2]}"""))
        assertEquals(0, selection.hit(.11,.13))
        assertEquals(0, selection.hit(.89,.32))
        assertEquals(-1, selection.hit(.89,.13))
    }
    @Test fun `rejects unsupported layout`() {
        val source = BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB)
        try { kotlin.test.assertFailsWith<IllegalArgumentException> { OcrImageOverlay.render(source, json.readTree("""{"version":0,"words":[]}""")) } } finally { source.flush() }
    }
}
