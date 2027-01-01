package ru.documentvault.core

import ru.documentvault.ocr.OcrWordFilter
import kotlin.random.Random
import kotlin.test.*

class OcrWordFilterTest {
    private fun gray(v: Int) = (0xff000000L or (v.toLong() shl 16) or (v.toLong() shl 8) or v.toLong()).toInt()
    @Test fun `white paper smooth shadows compression and independent grain are not text`() {
        val random = Random(42)
        for (pixels in listOf(
            IntArray(120 * 60) { gray(255) },
            IntArray(120 * 60) { gray(218 + it % 120 / 4) },
            IntArray(120 * 60) { gray(248 + random.nextInt(8)) },
            IntArray(120 * 60) { gray(235 + random.nextInt(21)) }
        )) assertFalse(OcrWordFilter.keep("1234", 95f, 120, 60, 10, 10, 110, 50) { x, y -> pixels[y * 120 + x] })
    }
    @Test fun `original pixel evidence is required even if processed pass has high confidence`() {
        assertFalse(OcrWordFilter.keep("ДОКУМЕНТ", 99f, 120, 60, 10, 10, 110, 50) { _, _ -> -1 })
        assertFalse(OcrWordFilter.keep("12", 99f, 120, 60, 10, 10, 110, 50) { x, y -> if (x in 59..61 && y in 29..31) gray(0) else -1 })
    }
    @Test fun `real connected strokes survive black faint and dim lighting`() {
        for ((paper, ink) in listOf(255 to 0, 250 to 225, 100 to 65)) {
            assertTrue(OcrWordFilter.keep("ABC123", 72f, 120, 60, 10, 10, 110, 50) { x, y ->
                gray(if (x % 15 in 2..4 || (y in 15..17 && x % 15 in 2..11)) ink else paper)
            }, "paper=$paper ink=$ink")
        }
    }
    @Test fun `digits cannot bypass confidence and punctuation and tiny boxes are rejected`() {
        assertFalse(OcrWordFilter.confident("12345", 0f))
        assertFalse(OcrWordFilter.confident("8", 40f))
        assertFalse(OcrWordFilter.confident("..|", 95f))
        assertFalse(OcrWordFilter.confident("text", Float.NaN))
        assertTrue(OcrWordFilter.confident("2030-12-31", 80f))
        assertFalse(OcrWordFilter.keep("1", 90f, 50, 50, 2, 2, 40, 4) { _, _ -> gray(0) })
    }
}
