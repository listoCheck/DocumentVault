package ru.documentvault.desktop

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO

internal object DocumentThumbnail {
    private const val EDGE = 112
    fun create(name: String, bytes: ByteArray): String = try {
        val image = if (name.endsWith(".pdf", true)) {
            org.apache.pdfbox.Loader.loadPDF(bytes).use { pdf ->
                val box = pdf.getPage(0).cropBox
                org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImage(0, EDGE / maxOf(box.width, box.height))
            }
        } else {
            val source = LocalOcr.decodeImage(bytes)
            LocalOcr.orientImage(source, LocalOcr.readOrientation(bytes)).also { if (it !== source) source.flush() }
        }
        val scale = EDGE.toDouble() / maxOf(image.width, image.height)
        val out = BufferedImage(maxOf(1, (image.width * scale).toInt()), maxOf(1, (image.height * scale).toInt()), BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            g.drawImage(image, 0, 0, out.width, out.height, java.awt.Color.WHITE, null)
        } finally { g.dispose(); image.flush() }
        ByteArrayOutputStream().use { ImageIO.write(out, "jpg", it); Base64.getEncoder().encodeToString(it.toByteArray()) }
    } catch (_: Exception) { "" }
}
