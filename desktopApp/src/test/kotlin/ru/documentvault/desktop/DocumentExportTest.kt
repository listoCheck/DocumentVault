package ru.documentvault.desktop

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.text.PDFTextStripper
import java.awt.Color
import java.awt.Font
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*

class DocumentExportTest {
    private val layout = ObjectMapper().readTree("""{"version":1,"words":[["Номер",0.1,0.2,0.36,0.4],["документа",0.38,0.2,0.85,0.4]]}""")
    private fun image(): ByteArray {
        val image = BufferedImage(800, 400, BufferedImage.TYPE_INT_ARGB)
        image.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 800, 400); color = Color.BLACK; font = Font("Arial", Font.PLAIN, 48); drawString("DOCUMENT 2030", 80, 140); dispose() }
        return try { ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray() } finally { image.flush() }
    }
    @Test fun `png becomes a pdf with visible overlay and selectable Cyrillic text`() {
        val bytes = DocumentExport.convert("original.png", image(), DocumentExport.Format.PDF, true, layout)
        Loader.loadPDF(bytes).use { pdf ->
            assertEquals(1, pdf.numberOfPages)
            assertTrue(PDFTextStripper().getText(pdf).contains("Номер документа"))
            assertEquals(384f, pdf.getPage(0).mediaBox.width, .01f)
            assertEquals(192f, pdf.getPage(0).mediaBox.height, .01f)
            val raster = org.apache.pdfbox.rendering.PDFRenderer(pdf).renderImageWithDPI(0, 150f)
            try { assertTrue(raster.getRGB(80, 82) != Color.WHITE.rgb) } finally { raster.flush() }
        }
        val target = java.nio.file.Path.of("build", "export-test.pdf"); java.nio.file.Files.createDirectories(target.parent); java.nio.file.Files.write(target, bytes)
    }
    @Test fun `encodes actual PNG and JPG images with and without OCR`() {
        for (format in listOf(DocumentExport.Format.PNG, DocumentExport.Format.JPG)) for (ocr in listOf(false, true)) {
            val bytes = DocumentExport.convert("scan.png", image(), format, ocr, layout)
            if (format == DocumentExport.Format.PNG) assertEquals(0x89, bytes[0].toInt() and 255) else assertEquals(0xff, bytes[0].toInt() and 255)
            val decoded = ImageIO.read(ByteArrayInputStream(bytes))
            try { assertEquals(800, decoded.width); assertEquals(400, decoded.height); assertTrue((decoded.getRGB(5, 5) and 0xffffff) > 0xf0f0f0) }
            finally { decoded.flush() }
        }
    }
    @Test fun `PDF copy preserves all pages and PNG exports selected page`() {
        val content = ByteArrayOutputStream()
        PDDocument().use { pdf -> pdf.addPage(PDPage(PDRectangle(200f, 100f))); pdf.addPage(PDPage(PDRectangle(300f, 200f))); pdf.save(content) }
        val original = content.toByteArray()
        assertContentEquals(original, DocumentExport.convert("input.pdf", original, DocumentExport.Format.PDF, false))
        Loader.loadPDF(DocumentExport.convert("input.pdf", original, DocumentExport.Format.PDF, true)).use { assertEquals(2, it.numberOfPages) }
        val png = DocumentExport.convert("input.pdf", original, DocumentExport.Format.PNG, false, page = 2)
        val image = ImageIO.read(ByteArrayInputStream(png))
        try { assertEquals(1.5, image.width.toDouble() / image.height, .01) } finally { image.flush() }
        assertFails { DocumentExport.convert("input.pdf", original, DocumentExport.Format.JPG, false, page = 3) }
    }
    @Test fun `missing OCR coordinates are generated locally for image export`() {
        val bytes = DocumentExport.convert("scan.png", image(), DocumentExport.Format.PDF, true)
        Loader.loadPDF(bytes).use { assertTrue(PDFTextStripper().getText(it).contains("DOCUMENT", true)) }
    }
}
