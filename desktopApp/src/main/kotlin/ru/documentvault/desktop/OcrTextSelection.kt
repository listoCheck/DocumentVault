package ru.documentvault.desktop

import com.fasterxml.jackson.databind.JsonNode

/** Coordinates are normalized against the displayed (possibly rectified) page. */
internal class OcrTextSelection(layout: JsonNode) {
    data class Word(val text: String, val left: Double, val top: Double, val right: Double, val bottom: Double, val rise: Double = 0.0)
    val words = layout.path("words").take(3000).mapIndexedNotNull { index, value ->
        if (!value.isArray || value.size() != 5 || !value[0].isTextual || value[0].asText().isBlank()) return@mapIndexedNotNull null
        val p = DoubleArray(4) { value[it + 1].asDouble(Double.NaN) }
        if (p.any { !it.isFinite() || it !in 0.0..1.0 } || p[2] <= p[0] || p[3] <= p[1]) null
        else {
            val rise = layout.path("rises").path(index).asDouble(0.0)
            val limit = 2 * minOf(p[1], 1 - p[3])
            Word(value[0].asText(), p[0], p[1], p[2], p[3], if (rise.isFinite()) rise.coerceIn(-limit, limit) else 0.0)
        }
    }
    private val font = java.awt.Font("Arial", java.awt.Font.PLAIN, 64)
    private val context = java.awt.font.FontRenderContext(null, true, true)
    private val spans = mutableMapOf<Int, ru.documentvault.ocr.TextSpan>()
    private fun span(i: Int) = spans.getOrPut(i) {
        ru.documentvault.ocr.TextSpan(words[i].text) { font.getStringBounds(it, context).width }
    }
    fun character(i: Int, x: Double): Int = words[i].let { span(i).hit((x - it.left) / (it.right - it.left)) }
    fun wordRange(i: Int, at: Int): IntRange {
        val s = span(i)
        var a = at; var b = at
        if (s.slice(at, at).isNotBlank()) {
            while (a > 0 && s.slice(a - 1, a - 1).isNotBlank()) a--
            while (b < s.last() && s.slice(b + 1, b + 1).isNotBlank()) b++
        }
        return a..b
    }

    private fun Word.offset(x: Double) = rise * ((x.coerceIn(left, right) - left) / (right - left) - .5)
    fun hit(x: Double, y: Double): Int = words.indexOfFirst { x in it.left..it.right && y - it.offset(x) in it.top..it.bottom }
    fun nearest(x: Double, y: Double): Int = words.indices.minByOrNull { i ->
        val w = words[i]
        val dx = x - x.coerceIn(w.left, w.right)
        val dy = y - w.offset(x) - (w.top + w.bottom) / 2
        dx * dx + dy * dy
    } ?: -1
    fun selected(start: Int, end: Int, anchor: Int = -1, focus: Int = -1): List<Word> {
        if (start !in words.indices || end !in words.indices) return emptyList()
        val reverse = start > end || (start == end && anchor > focus)
        val lo = minOf(start, end)
        val hi = maxOf(start, end)
        return (lo..hi).map { i ->
            val w = words[i]
            if ((i != lo && i != hi) || anchor < 0 || focus < 0) w else {
                val s = span(i)
                val a = if (i != lo) 0 else if (reverse) focus else anchor
                val b = if (i != hi) s.last() else if (reverse) anchor else focus
                val l = s.edge(a); val r = s.edge(b + 1)
                val dy = w.rise * ((l + r) / 2 - .5)
                Word(s.slice(a, b), w.left + l * (w.right - w.left), w.top + dy,
                    w.left + r * (w.right - w.left), w.bottom + dy, w.rise * (r - l))
            }
        }
    }
    fun text(start: Int, end: Int, anchor: Int = -1, focus: Int = -1): String {
        val selected = selected(start, end, anchor, focus); val result = StringBuilder()
        selected.forEachIndexed { index, word ->
            if (index > 0) {
                val previous = selected[index - 1]
                result.append(if (kotlin.math.abs((previous.top + previous.bottom) - (word.top + word.bottom)) > maxOf(previous.bottom - previous.top, word.bottom - word.top)) '\n' else ' ')
            }
            result.append(word.text)
        }
        return result.toString()
    }
}
