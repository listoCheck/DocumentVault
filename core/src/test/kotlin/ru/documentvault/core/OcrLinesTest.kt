package ru.documentvault.core

import ru.documentvault.ocr.OcrLines
import kotlin.test.*

class OcrLinesTest {
    @Test fun `joins neighbours with different word heights into reading order`() {
        val lines = OcrLines.group(listOf(
            OcrLines.Box("мир", 65.0, 12.0, 105.0, 32.0),
            OcrLines.Box("Привет", 10.0, 10.0, 55.0, 34.0),
            OcrLines.Box("строка", 10.0, 50.0, 95.0, 74.0)))
        assertEquals(listOf("Привет мир", "строка"), lines.map { it.text })
        assertEquals(10.0, lines[0].left); assertEquals(105.0, lines[0].right)
        assertEquals(10.0, lines[0].top); assertEquals(34.0, lines[0].bottom)
    }
    @Test fun `keeps distant columns and consecutive rows separate and ignores empty boxes`() {
        val lines = OcrLines.group(listOf(
            OcrLines.Box("left", 10.0, 10.0, 70.0, 30.0),
            OcrLines.Box("right", 200.0, 10.0, 260.0, 30.0),
            OcrLines.Box("below", 10.0, 34.0, 70.0, 54.0),
            OcrLines.Box("", 70.0, 10.0, 200.0, 30.0),
            OcrLines.Box("bad", Double.NaN, 10.0, 20.0, 30.0)))
        assertEquals(listOf("left", "right", "below"), lines.map { it.text })
    }
}
