package ru.documentvault.desktop

import com.fasterxml.jackson.databind.JsonNode
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO

object DocumentExport {
    enum class Format(val extension: String) { PDF("pdf"), PNG("png"), JPG("jpg") }
    fun filename(name: String, format: Format): String = name.substringBeforeLast('.', name).ifBlank { "document" } + "." + format.extension

    fun convert(name: String, content: ByteArray, format: Format, withOcr: Boolean, layout: JsonNode? = null, page: Int = 1): ByteArray {
        require(page in 1..20) { "Укажите страницу от 1 до 20." }
        val isPdf = name.endsWith(".pdf", true)
        if (isPdf && format == Format.PDF && !withOcr) return content.copyOf()
        val input = if (isPdf) Loader.loadPDF(content) else null
        try {
            val count = input?.numberOfPages ?: 1
            require(count in 1..20) { "Поддерживаются PDF не более 20 страниц." }
            require(format == Format.PDF || page <= count) { "В документе только $count стр." }
            PDDocument().use { output ->
                var font: PDType0Font? = null
                val indices = if (format == Format.PDF) 0 until count else (page - 1)..(page - 1)
                for (index in indices) {
                    val image = if (input != null) {
                        val box = input.getPage(index).cropBox
                        PDFRenderer(input).renderImage(index, LocalOcr.pdfScale(box.width, box.height))
                    } else {
                        val decoded = LocalOcr.decodeImage(content)
                        val oriented = LocalOcr.orientImage(decoded, LocalOcr.readOrientation(content))
                        if (oriented !== decoded) decoded.flush()
                        oriented
                    }
                    var overlay: BufferedImage? = null
                    try {
                        val positions = if (withOcr) {
                            if (input == null && layout != null && layout.path("words").size() > 0) layout
                            else LocalOcr.recognizeRaster(image).layout?.takeIf { it.path("words").size() > 0 }
                        } else null
                        val rendered = positions?.let { OcrImageOverlay.renderResult(image, it) }
                        overlay = rendered?.image ?: opaque(image)
                        if (format != Format.PDF) {
                            return ByteArrayOutputStream().use { bytes ->
                                if (format == Format.JPG) {
                                    val writer = ImageIO.getImageWritersByFormatName("jpg").asSequence().firstOrNull() ?: error("Формат JPG недоступен.")
                                    try {
                                        javax.imageio.stream.MemoryCacheImageOutputStream(bytes).use { stream ->
                                            writer.output = stream
                                            val options = writer.defaultWriteParam.apply { compressionMode = javax.imageio.ImageWriteParam.MODE_EXPLICIT; compressionQuality = .95f }
                                            writer.write(null, javax.imageio.IIOImage(overlay, null, null), options)
                                        }
                                    } finally { writer.dispose() }
                                } else check(ImageIO.write(overlay, format.extension, bytes)) { "Формат экспорта недоступен." }
                                bytes.toByteArray()
                            }
                        }
                        val scale = .48f
                        val sheet = PDPage(PDRectangle(overlay.width * scale, overlay.height * scale)); output.addPage(sheet)
                        PDPageContentStream(output, sheet).use { stream ->
                            stream.drawImage(LosslessFactory.createFromImage(output, overlay), 0f, 0f, sheet.mediaBox.width, sheet.mediaBox.height)
                            if (positions != null) {
                                if (font == null) font = loadFont(output)
                                val lines = rendered!!.layout.path("words")
                                for ((lineIndex, line) in lines.withIndex()) {
                                    val value = line[0].asText().replace(Regex("[\\p{Cntrl}]"), " ")
                                    if (value.isBlank()) continue
                                    val l = line[1].floatValue() * sheet.mediaBox.width
                                    val size = rendered.layout.path("fontSizes")[lineIndex].floatValue() * scale
                                    stream.beginText(); stream.setFont(font, size); stream.setRenderingMode(RenderingMode.NEITHER)
                                    val span = (line[3].floatValue() - line[1].floatValue()) * sheet.mediaBox.width
                                    val rise = rendered.layout.path("rises")[lineIndex].floatValue() * sheet.mediaBox.height
                                    val startY = sheet.mediaBox.height * (1 - rendered.layout.path("baselines")[lineIndex].floatValue()) + rise / 2
                                    val advance = font.getStringWidth(value) * size / 1000f
                                    val fit = if (advance > 0) minOf(1f, span / advance) else 1f
                                    stream.setTextMatrix(org.apache.pdfbox.util.Matrix(fit, -fit * rise / span, 0f, 1f, l, startY)); stream.showText(value); stream.endText()
                                }
                            }
                        }
                    } finally { overlay?.flush(); image.flush() }
                }
                return ByteArrayOutputStream().use { bytes -> output.save(bytes); bytes.toByteArray() }
            }
        } finally { input?.close() }
    }
    private fun opaque(source: BufferedImage) = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB).also {
        it.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, it.width, it.height); drawImage(source, 0, 0, null); dispose() }
    }
    private fun loadFont(document: PDDocument): PDType0Font {
        val path = listOf(Path.of(System.getenv("WINDIR") ?: "C:/Windows", "Fonts", "arial.ttf"),
            Path.of("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")).firstOrNull(Files::isRegularFile)
            ?: error("Не найден Unicode-шрифт для текста PDF.")
        return Files.newInputStream(path).use { PDType0Font.load(document, it) }
    }
}
