package ru.documentvault.core

import ru.documentvault.ocr.PhotoAnalysis
import ru.documentvault.ocr.PhotoTransform
import ru.documentvault.ocr.PhotoWords
import kotlin.math.roundToInt
import kotlin.math.tan
import kotlin.test.*

class PhotoAnalysisTest {
    private fun stripes(angle: Double) = PhotoAnalysis(800, 480) { y, row ->
        val slope = tan(Math.toRadians(angle))
        for (x in row.indices) {
            val v = y - (x * slope).roundToInt()
            row[x] = if (x in 50..749 && x % 9 < 5 && v in 120..355 && v % 50 < 12) 0xff111111.toInt() else -1
        }
    }

    @Test fun detectsBothDirectionsAndLeavesFlatPagesAlone() {
        for (degrees in listOf(-9.0, -2.4, 0.0, 4.8, 11.0)) {
            assertEquals(degrees, stripes(degrees).skewDegrees(), .3)
        }
        assertEquals(0.0, PhotoAnalysis(200, 100) { _, row -> row.fill(-1) }.skewDegrees())
    }

    @Test fun restoresOriginalCoordinatesWithAndWithoutRotation() {
        val straight = PhotoTransform(800, 400, 0.0)
        val original = straight.originalBox(intArrayOf(80, 100, 400, 300))
        listOf(.1, .25, .5, .75).forEachIndexed { i, v -> assertEquals(v, original[i], 1e-6) }
        for (angle in listOf(-10.0, 10.0)) {
            val t = PhotoTransform(3000, 2400, angle)
            assertTrue(t.width <= 3000 && t.height <= 3000)
            val x = t.width / 2 + 600
            val y = t.height / 2
            val b = t.originalBox(intArrayOf(x - 50, y - 10, x + 50, y + 10))
            assertTrue(b[0] > .65 && b[2] < 1)
            assertTrue(if (angle > 0) b[1] > .5 else b[3] < .5)
            assertTrue(t.originalBox(intArrayOf(0, 0, t.width, t.height)).all { it in 0.0..1.0 })
        }
    }

    @Test fun doesNotSkipUncoveredFieldsAndDoesNotDuplicateFusedWords() {
        val page = stripes(0.0)
        val found = PhotoWords()
        found.add("A", 96f, intArrayOf(50, 150, 350, 162))
        found.add("B", 97f, intArrayOf(360, 150, 750, 162))
        found.add("AB", 100f, intArrayOf(50, 150, 750, 162))
        assertFalse(found.reliable(page))
        assertEquals(listOf("A", "B"), found.lines().single().map { it.text })
        for (y in 200..350 step 50) found.add("line", 96f, intArrayOf(50, y, 750, y + 12))
        assertTrue(found.reliable(page))
        assertEquals(5, found.lines().size)
    }

    @Test fun followsALocallySlopingLineAndMergesShiftedPrepositions() {
        val words = PhotoWords()
        words.add("подтвердить", 97f, intArrayOf(20, 15, 90, 26))
        words.add("мысль", 98f, intArrayOf(95, 13, 150, 22))
        words.add("о", 95f, intArrayOf(155, 10, 163, 20))
        words.add("о", 91f, intArrayOf(159, 10, 167, 20))
        words.add("том", 98f, intArrayOf(172, 8, 200, 17))
        words.add("Далее", 98f, intArrayOf(20, 30, 66, 42))
        assertEquals(listOf("подтвердить мысль о том", "Далее"),
            words.lines().map { row -> row.joinToString(" ") { it.text } })
    }

    @Test fun acceptsAnObservedDecimalExtensionButDoesNotReplaceAnUnrelatedNumber() {
        val words = PhotoWords()
        words.add("1,23", 94f, intArrayOf(0, 10, 30, 18))
        words.add("1,234", 75f, intArrayOf(0, 10, 36, 18), true)
        words.add("9,981", 49f, intArrayOf(0, 10, 36, 18), true)
        assertEquals("1,234", words.lines().single().single().text)
    }

    @Test fun suppressesColorOnlyOnTheSupplementaryPass() {
        val source = PhotoAnalysis.ReadRow { _, row ->
            row.fill(-1)
            for (x in 10..19) row[x] = 0xff345698.toInt()
            row[34] = 0xff111111.toInt()
        }
        val page = PhotoAnalysis(80, 50, source)
        assertTrue(page.colorGraphics)
        for (labels in listOf(false, true)) page.normalize(source, { _, row ->
            assertEquals(labels, (row[15] and 255) > 230)
            assertTrue((row[34] and 255) < 50)
        }, labels)
    }

    @Test fun normalizesShadowsWithoutLosingFaintInkOrTransparentPaper() {
        val source = PhotoAnalysis.ReadRow { y, row ->
            for (x in row.indices) {
                val shade = 70 + x / 3 - if (y in 24..26) 32 else 0
                row[x] = if (x >= 500) 0 else 0xff000000.toInt() or (shade * 0x010101)
            }
        }
        val page = PhotoAnalysis(541, 53, source)
        assertTrue(page.uneven)
        page.normalize(source) { y, pixels ->
            for (x in listOf(60, 240, 400)) {
                val value = pixels[x] and 255
                if (y == 25) assertTrue(value < 205) else if (y == 10) assertTrue(value > 225)
            }
            assertTrue(pixels.last() and 255 > 240)
        }
    }
}
