package ru.documentvault.core

import ru.documentvault.ocr.ChartLabels
import ru.documentvault.ocr.PhotoAnalysis
import ru.documentvault.ocr.PhotoWords
import kotlin.test.*

class ChartLabelsTest {
    // A small axis, two data values and a caption. Leave the top tick unread on the first pass.
    private val boxes = listOf(
        intArrayOf(25, 30, 37, 38), intArrayOf(160, 45, 181, 53),
        intArrayOf(25, 54, 37, 62), intArrayOf(25, 78, 37, 86),
        intArrayOf(220, 90, 241, 98), intArrayOf(150, 110, 183, 118)
    )
    private val rows = PhotoAnalysis.ReadRow { y, pixels ->
        pixels.fill(-1)
        if (y in 56..104) pixels.fill(0xff1967ba.toInt(), 160, 181)
        for ((left, top, right, bottom) in boxes) {
            if (y in top until bottom) pixels.fill(0xff202020.toInt(), left, right)
        }
    }

    private fun original() = PhotoWords().apply {
        add("6,34", 90f, boxes[1])
        add("4,0", 90f, boxes[2])
        add("3,5", 90f, boxes[3])
        add("7,8", 90f, boxes[4])
        add("Длима", 92f, boxes[5])
    }

    private fun ChartLabels.read(index: Int, text: String, confidence: Float = 90f) {
        val x = (index % 4 * 80 + 40) * scale()
        val y = (index / 4 * 19 + 9) * scale()
        val halfWidth = (boxes[index][2] - boxes[index][0]) * scale() / 2
        accept(text, confidence, x - halfWidth, y - 4 * scale(), x + halfWidth, y + 4 * scale())
    }

    @Test fun `ignores paragraphs and a single row of decimals without scanning pixels`() {
        val words = PhotoWords()
        val failOnRead = PhotoAnalysis.ReadRow { _, _ -> fail("unexpected pixel scan") }
        words.add("Текст", 93f, boxes[0])
        assertNull(ChartLabels.detect(320, 180, failOnRead, words))
        for (x in listOf(50, 100, 150)) words.add("0.1", 94f, intArrayOf(x, 30, x + 12, 38))
        assertNull(ChartLabels.detect(320, 180, failOnRead, words))
    }

    @Test fun `recovers an observed tick at the original position and protects complete decimals`() {
        val words = original()
        val labels = assertNotNull(ChartLabels.detect(320, 180, rows, words))
        assertTrue(labels.width() * labels.height() * labels.scale() * labels.scale() <= 1_500_000)
        assertTrue(labels.patches(rows, false).any { it != -1 })
        assertTrue(labels.retry())
        labels.read(0, "9,5", 98f)
        labels.read(0, "4,5", 70f)
        labels.read(1, "6,84", 99f)
        labels.read(2, "4,0")
        labels.read(3, "3,5")
        labels.read(4, "7,89.")
        assertFalse(labels.retry())
        labels.merge(words)
        val result = words.lines().flatten()
        assertContentEquals(boxes[0], result.single { it.text == "4,5" }.box)
        assertContentEquals(boxes[4], result.single { it.text == "7,89" }.box)
        assertEquals(6, result.size)
        assertTrue(result.any { it.text == "6,34" })
    }

    @Test fun `never infers missing ticks or accepts a word across two patches`() {
        val words = original()
        val labels = assertNotNull(ChartLabels.detect(320, 180, rows, words))
        labels.read(0, "4,5", 20f)
        labels.read(2, "4,0")
        labels.read(3, "3,5")
        labels.accept("4,5", 96f, 20, 2, 81 * labels.scale(), 12 * labels.scale())
        labels.merge(words)
        assertEquals(5, words.lines().flatten().size)
    }

    @Test fun `a coloured marker is removed only for an unambiguous series on the page`() {
        fun legend(marker: Boolean, ambiguous: Boolean): String {
            val words = original()
            words.add("xACME-7", 42f, intArrayOf(100, 19, 144, 27))
            words.add("ACME-7.", 90f, intArrayOf(20, 1, 85, 13))
            words.add("ACME-8", 90f, intArrayOf(100, 1, 150, 13))
            if (ambiguous) words.add("ACNE-7", 90f, intArrayOf(180, 1, 230, 13))
            val source = PhotoAnalysis.ReadRow { y, pixels ->
                rows.read(y, pixels)
                if (marker && y in 20..25) pixels.fill(0xff2671ba.toInt(), 100, 106)
            }
            assertNotNull(ChartLabels.detect(320, 180, source, words))
            return words.lines().flatten().single { it.box[1] == 19 }.text
        }
        assertEquals("ACME-7", legend(marker = true, ambiguous = false))
        assertEquals("xACME-7", legend(marker = false, ambiguous = false))
        assertEquals("xACME-7", legend(marker = true, ambiguous = true))
    }

    @Test fun `two readings can fix a clipped last digit but keep an equally legible conflicting value`() {
        fun read(width: Int, confidence: Float, repeats: Int, value: String = "7,81"): String {
            val words = original()
            words.add(value, confidence, intArrayOf(220, 90, 220 + width, 98), true)
            val labels = assertNotNull(ChartLabels.detect(320, 180, rows, words))
            repeat(repeats) { labels.read(4, "7,89", 96f) }
            labels.merge(words)
            return words.lines().flatten().single { it.box[0] == 220 }.text
        }
        assertEquals("7,89", read(17, 91f, 2))
        assertEquals("7,81", read(17, 91f, 1))
        assertEquals("7,81", read(21, 91f, 2))
        assertEquals("7,89", read(21, 95f, 2, "7.89"))
        assertEquals("7.89", read(21, 95f, 1, "7.89"))
    }

    @Test fun `dictionary can recover a weaker alternative from the colour pass`() {
        fun read(known: Set<String>): String {
            val words = PhotoWords()
            words.add("1,1", 90f, boxes[1])
            words.add("2,2", 90f, boxes[2])
            words.add("3,3", 90f, boxes[4])
            words.add("ошипка", 62f, boxes[5])
            words.add("ошибка", 53f, boxes[5], true)
            val labels = assertNotNull(ChartLabels.detect(320, 180, rows, words))
            labels.merge(words) { it in known }
            return words.lines().last().single().text
        }
        assertEquals("ошибка", read(setOf("ошибка")))
        assertEquals("ошипка", read(emptySet()))
        assertEquals("ошипка", read(setOf("ошипка", "ошибка")))
    }

    @Test fun `dictionary can prefer a close observed spelling but cannot insert new words`() {
        val words = original()
        val labels = assertNotNull(ChartLabels.detect(320, 180, rows, words))
        labels.read(5, "Длима", 96f)
        labels.read(5, "Длина", 75f)
        labels.merge(words) { it == "Длина" }
        assertEquals("Длина", words.lines().last().single().text)
        val other = assertNotNull(ChartLabels.detect(320, 180, rows, words))
        other.read(5, "Сумма", 99f)
        other.merge(words) { true }
        assertEquals("Длина", words.lines().last().single().text)
    }
}
