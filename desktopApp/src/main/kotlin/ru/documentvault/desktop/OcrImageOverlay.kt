package ru.documentvault.desktop

import com.fasterxml.jackson.databind.JsonNode
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.hypot
import kotlin.math.roundToInt
import ru.documentvault.ocr.OcrLines
import ru.documentvault.ocr.OcrTypography

/** Post-render coordinates are used by selection and PDF export too. */
object OcrImageOverlay {
    data class Rendered(val image: BufferedImage, val layout: JsonNode)
    private fun boxes(layout: JsonNode, width: Int, height: Int) = layout.path("words").take(3000).mapNotNull { word ->
        if (!word.isArray || word.size() != 5 || !word[0].isTextual) return@mapNotNull null
        val xy = DoubleArray(4) { word[it + 1].asDouble(Double.NaN) }
        if (xy.any { !it.isFinite() || it < 0 || it > 1 } || xy[2] <= xy[0] || xy[3] <= xy[1]) return@mapNotNull null
        OcrLines.Box(word[0].asText().take(200), xy[0] * width, xy[1] * height, xy[2] * width, xy[3] * height)
    }
    private fun plan(layout: JsonNode, width: Int, height: Int): OcrTypography.Layout {
        val metrics = BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics()
        metrics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        metrics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        return try {
            OcrTypography.arrange(boxes(layout, width, height), width, height) { text, size ->
                val bounds = Font("SansSerif", Font.PLAIN, 1).deriveFont(size.toFloat()).createGlyphVector(metrics.fontRenderContext, text).visualBounds
                OcrTypography.Bounds(bounds.x, bounds.y, bounds.width, bounds.height)
            }
        } finally { metrics.dispose() }
    }
    private fun selection(plan: OcrTypography.Layout): JsonNode {
        val json = com.fasterxml.jackson.databind.ObjectMapper(); val words = json.createArrayNode(); val sizes = json.createArrayNode(); val baselines = json.createArrayNode(); val rises = json.createArrayNode()
        for (line in plan.lines) {
            words.add(json.createArrayNode().add(line.source.text).add(line.left / plan.width).add(line.top / plan.height).add(line.right / plan.width).add(line.bottom / plan.height))
            sizes.add(line.fontSize); baselines.add(line.baseline / plan.height); rises.add(line.rise / plan.height)
        }
        return json.createObjectNode().put("version", 1).put("sourceWidth",plan.width).put("sourceHeight",plan.height).put("canvasWidth",plan.width).put("canvasHeight",plan.height).also { it.set<JsonNode>("words", words); it.set<JsonNode>("fontSizes", sizes); it.set<JsonNode>("baselines", baselines); it.set<JsonNode>("rises", rises) }
    }
    fun lineLayout(layout: JsonNode, width: Int, height: Int): JsonNode = selection(plan(layout, width, height))
    fun render(source: BufferedImage, layout: JsonNode): BufferedImage = renderResult(source, layout).image
    fun renderResult(source: BufferedImage, layout: JsonNode): Rendered {
        require(layout.path("version").asInt() == 1 && layout.path("words").isArray && layout.path("words").size() > 0) { "Нет координат текста. Распознайте изображение заново." }
        val corners = layout.path("corners")
        val base = if (corners.isArray && corners.size() == 8) rectify(source, DoubleArray(8) { corners[it].asDouble(Double.NaN) }) else source
        try {
            val plan = plan(layout, base.width, base.height)
            val output = BufferedImage(plan.width, plan.height, BufferedImage.TYPE_INT_RGB)
            try {
                val g = output.createGraphics()
                try {
                    g.drawImage(base, 0, 0, null)
                    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                    g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
                    val context = g.fontRenderContext
                    val background = Color(224, 226, 225)
                    // Draw every mask before the text so close lines cannot erase neighbouring glyphs.
                    for (mask in listOf(true, false)) for (line in plan.lines) {
                        if (plan.keepOriginal(line)) continue
                        val pen = g.create() as java.awt.Graphics2D
                        try {
                            val width = line.right - line.left
                            pen.translate(line.left, line.top - line.rise / 2)
                            pen.shear(0.0, line.rise / width)
                            val height = line.bottom - line.top
                            if (mask) {
                                pen.color = background
                                pen.fill(java.awt.geom.Rectangle2D.Double(-2.0, -3.0, width + 4, height + 6))
                            } else {
                                pen.clip(java.awt.geom.Rectangle2D.Double(0.0, 0.0, width, height))
                                pen.color = Color.BLACK
                                val font = Font("SansSerif", Font.PLAIN, 1).deriveFont(line.fontSize.toFloat())
                                pen.drawGlyphVector(font.createGlyphVector(context, line.source.text),
                                    (line.drawX - line.left).toFloat(), (line.baseline - line.top).toFloat())
                            }
                        } finally { pen.dispose() }
                    }
                } finally { g.dispose() }
                return Rendered(output, selection(plan))
            } catch (error: Throwable) { output.flush(); throw error }
        } finally { if (base !== source) base.flush() }
    }
    private fun rectify(source: BufferedImage, p: DoubleArray): BufferedImage {
        require(p.all { it.isFinite() && it in 0.0..1.0 }) { "Повреждены границы документа." }
        val x = DoubleArray(4) { p[it * 2] * source.width }; val y = DoubleArray(4) { p[it * 2 + 1] * source.height }
        fun distance(a: Int, b: Int) = hypot(x[a] - x[b], y[a] - y[b])
        val width = maxOf(distance(0, 1), distance(3, 2)); val height = maxOf(distance(0, 3), distance(1, 2))
        require(width >= 40 && height >= 40) { "Повреждены границы документа." }
        val scale = minOf(1.0, 2400.0 / maxOf(width, height)); val w = (width * scale).roundToInt().coerceAtLeast(1); val h = (height * scale).roundToInt().coerceAtLeast(1)
        val dx1 = x[1] - x[2]; val dx2 = x[3] - x[2]; val dx3 = x[0] - x[1] + x[2] - x[3]
        val dy1 = y[1] - y[2]; val dy2 = y[3] - y[2]; val dy3 = y[0] - y[1] + y[2] - y[3]
        val det = dx1 * dy2 - dx2 * dy1
        require(kotlin.math.abs(det) > 1e-6) { "Повреждены границы документа." }
        val g = (dx3 * dy2 - dx2 * dy3) / det; val h0 = (dx1 * dy3 - dx3 * dy1) / det
        val ax = x[1] - x[0] + g * x[1]; val bx = x[3] - x[0] + h0 * x[3]
        val ay = y[1] - y[0] + g * y[1]; val by = y[3] - y[0] + h0 * y[3]
        val input = source.getRGB(0, 0, source.width, source.height, null, 0, source.width); val out = IntArray(w * h)
        try {
            for (row in 0 until h) for (col in 0 until w) {
                val u = col.toDouble() / (w - 1).coerceAtLeast(1); val v = row.toDouble() / (h - 1).coerceAtLeast(1); val denominator = g * u + h0 * v + 1
                if (!denominator.isFinite() || kotlin.math.abs(denominator) < 1e-8) { out[row * w + col] = -1; continue }
                val sx = ((ax * u + bx * v + x[0]) / denominator).roundToInt().coerceIn(0, source.width - 1)
                val sy = ((ay * u + by * v + y[0]) / denominator).roundToInt().coerceIn(0, source.height - 1)
                out[row * w + col] = input[sy * source.width + sx]
            }
            return BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { it.setRGB(0, 0, w, h, out, 0, w) }
        } finally { input.fill(0); out.fill(0) }
    }
}
