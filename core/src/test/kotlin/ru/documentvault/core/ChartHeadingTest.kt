package ru.documentvault.core

import ru.documentvault.ocr.ChartHeading
import ru.documentvault.ocr.ChartLabels
import ru.documentvault.ocr.PhotoAnalysis
import ru.documentvault.ocr.PhotoWords
import kotlin.test.*

class ChartHeadingTest {
    private val suffix = intArrayOf(154, 26, 162, 36)
    private fun chart(read: String, printed: Char, prefix: String = "Параметр"): Pair<PhotoWords, ChartHeading?> {
        val words = PhotoWords()
        words.add(prefix, 92f, intArrayOf(70, 26, 150, 36))
        words.add(read, 94f, suffix)
        val anchors = listOf(intArrayOf(25, 70, 44, 80), intArrayOf(120, 100, 139, 110),
            intArrayOf(200, 130, 219, 140))
        anchors.forEachIndexed { index, box -> words.add("0,$index", 91f, box) }
        val rows = PhotoAnalysis.ReadRow { y, row ->
            row.fill(-1)
            for ((l, t, r, b) in anchors) if (y in t until b) row.fill(0xff333333.toInt(), l, r)
            val dy = y - suffix[1]
            if (dy in 0..9) {
                val ink = 0xff202020.toInt()
                if (printed == 'b' || dy < 5) row.fill(ink, 154, 156)
                if (printed == '5' && dy == 0 || dy == 4 || dy == 9) row.fill(ink, 154, 161)
                if (dy in 5..8) row.fill(ink, 160, 162)
            }
        }
        return words to assertNotNull(ChartLabels.detect(270, 180, rows, words)).heading()
    }

    private fun ChartHeading.read(words: PhotoWords, text: String, confidence: Float = 90f, dx: Int = 0) {
        val scale = ChartHeading.SCALE
        confirm(words, text, confidence, (94 + dx) * scale, 10 * scale, (102 + dx) * scale, 20 * scale)
    }

    @Test fun `requires agreement of shape and a confident reading at the same position`() {
        val (words, heading) = chart("5", 'b')
        assertNotNull(heading)
        heading.read(words, "b", 50f)
        heading.read(words, "b", dx = -20)
        heading.read(words, "6")
        assertEquals("5", words.lines().first().last().text)
        heading.read(words, "b")
        val label = words.lines().first().last()
        assertEquals("b", label.text)
        assertContentEquals(suffix, label.box)
    }

    @Test fun `leaves real digits and longer numbers alone`() {
        assertNull(chart("5", '5').second)
        assertNull(chart("b", 'b').second)
        assertNull(chart("15", 'b').second)
        assertNull(chart("5", 'b', "42").second)
    }

    @Test fun `a broad top bar and open lower left support the reverse correction`() {
        val (words, heading) = chart("b", '5')
        assertNotNull(heading).read(words, "5")
        assertEquals("5", words.lines().first().last().text)
    }
}
