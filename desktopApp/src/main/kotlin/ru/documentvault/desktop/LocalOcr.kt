package ru.documentvault.desktop

import net.sourceforge.tess4j.Tesseract
import com.drew.imaging.ImageMetadataReader
import com.drew.imaging.ImageProcessingException
import com.drew.metadata.exif.ExifIFD0Directory
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.io.ByteArrayInputStream
import java.io.IOException
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream
import ru.documentvault.ocr.ChartHeading
import ru.documentvault.ocr.ChartLabels
import ru.documentvault.ocr.OcrWordFilter
import ru.documentvault.ocr.PhotoAnalysis
import ru.documentvault.ocr.PhotoTransform
import ru.documentvault.ocr.PhotoWords
import net.sourceforge.tess4j.ITessAPI

object LocalOcr {
    data class Result(val text: String, val layout: com.fasterxml.jackson.databind.node.ObjectNode?)
    fun recognize(name: String, data: ByteArray): String = recognizeDetailed(name, data).text
    // Tess4J normally reloads both languages for each getWords call. Keep a single native
    // handle for the page and clear only the raster between passes.
    private class PageOcr : Tesseract() {
        private var active = false
        override fun init() {
            if (!active) {
                super.init()
                active = true
            }
        }
        override fun setPageSegMode(mode: Int) {
            super.setPageSegMode(mode)
            if (active) api.TessBaseAPISetPageSegMode(handle, mode)
        }
        override fun dispose() {
            if (active) api.TessBaseAPIClear(handle)
        }
        fun knownWord(text: String) = active && api.TessBaseAPIIsValidWord(handle, text) > 0
        fun release() {
            if (active) super.dispose()
            active = false
        }
    }

    private fun createTesseract(): PageOcr {
        val tessdata = (System.getenv("VAULT_TESSDATA")?.let { Path.of(it) }
            ?: listOf(Path.of("tessdata"), Path.of("..", "tessdata")).firstOrNull { Files.exists(it.resolve("rus.traineddata")) })
            ?: error("Не найдены языковые модели tessdata. Укажите VAULT_TESSDATA.")
        require(Files.exists(tessdata.resolve("eng.traineddata")) && Files.exists(tessdata.resolve("rus.traineddata"))) { "Нужны модели rus.traineddata и eng.traineddata." }
        return PageOcr().apply { setDatapath(tessdata.toAbsolutePath().normalize().toString()); setLanguage("rus+eng") }
    }
    fun recognizeDetailed(name: String, data: ByteArray): Result {
        if (name.endsWith(".pdf", ignoreCase = true)) {
            Loader.loadPDF(data).use { pdf ->
                require(pdf.numberOfPages in 1..20) { "Поддерживаются PDF не более 20 страниц." }
                val renderer = PDFRenderer(pdf)
                val stripper = PDFTextStripper().apply { sortByPosition = true }
                var tesseract: PageOcr? = null
                val text = (0 until pdf.numberOfPages).joinToString("\n") { page ->
                    stripper.startPage = page + 1; stripper.endPage = page + 1
                    val embedded = stripper.getText(pdf).trim()
                    val resources = pdf.getPage(page).resources
                    // XObjects may contain scanned content, including images inside forms.
                    val hasExternalContent = resources != null && resources.xObjectNames.iterator().hasNext()
                    if (embedded.any(Char::isLetterOrDigit) && !hasExternalContent) embedded else {
                        val box = pdf.getPage(page).cropBox
                        val image = renderer.renderImage(page, pdfScale(box.width, box.height), ImageType.RGB)
                        try { recognizeRaster(image, tesseract ?: createTesseract().also { tesseract = it }).text } finally { image.flush() }
                    }
                }
                return Result(text, null)
            }
        }
        val tesseract = createTesseract()
        val image = decodeImage(data)
        var oriented: BufferedImage? = null
        return try {
            oriented = orientImage(image, readOrientation(data))
            recognizeRaster(oriented, tesseract)
        } finally { if (oriented !== image) oriented?.flush(); image.flush() }
    }

    private fun BufferedImage.rows() = PhotoAnalysis.ReadRow { y, pixels ->
        getRGB(0, y, width, 1, pixels, 0, width)
    }

    private fun deskew(source: BufferedImage, transform: PhotoTransform): BufferedImage {
        if (transform.angle == 0.0 && !source.colorModel.hasAlpha()) return source
        val output = BufferedImage(transform.width, transform.height, BufferedImage.TYPE_INT_RGB)
        val g = output.createGraphics()
        try {
            g.color = java.awt.Color.WHITE
            g.fillRect(0, 0, output.width, output.height)
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.translate(output.width / 2.0, output.height / 2.0)
            g.rotate(Math.toRadians(transform.angle))
            g.scale(transform.scale, transform.scale)
            g.translate(-source.width / 2.0, -source.height / 2.0)
            g.drawImage(source, 0, 0, null)
        } finally { g.dispose() }
        return output
    }

    private fun recognizeRaster(oriented: BufferedImage, tesseract: PageOcr): Result {
        val initial = PhotoAnalysis(oriented.width, oriented.height, oriented.rows())
        val transform = PhotoTransform(oriented.width, oriented.height, initial.skewDegrees())
        val page = deskew(oriented, transform)
        val found = PhotoWords()
        try {
            val analysis = if (page === oriented) initial else PhotoAnalysis(page.width, page.height, page.rows())
            fun read(scan: BufferedImage, mode: Int, labels: Boolean = false) {
                tesseract.setPageSegMode(mode)
                // Tess4J copies the input raster twice. Use one byte per pixel on large pages.
                val input = if (scan.width * scan.height > LARGE_PAGE && scan.type != BufferedImage.TYPE_BYTE_GRAY)
                    grayCopy(scan) else scan
                val candidates = try { tesseract.getWords(input, ITessAPI.TessPageIteratorLevel.RIL_WORD) }
                    finally { if (input !== scan) input.flush() }
                for (word in candidates) {
                    val value = word.text?.trim() ?: continue
                    val raw = word.boundingBox ?: continue
                    val x = raw.x * page.width / scan.width
                    val y = raw.y * page.height / scan.height
                    val right = kotlin.math.ceil(raw.maxX * page.width / scan.width).toInt()
                    val bottom = kotlin.math.ceil(raw.maxY * page.height / scan.height).toInt()
                    if (!OcrWordFilter.keep(value, word.confidence, page.width, page.height,
                            x, y, right, bottom, page::getRGB)) continue
                    if (ColoredInk.mostlyBlue(page, java.awt.Rectangle(x, y, right - x, bottom - y))) continue
                    found.add(value, word.confidence, intArrayOf(x, y, right, bottom), labels)
                    if (found.full()) break
                }
            }
            fun processed(normalize: Boolean, labels: Boolean = false) {
                val processed = if (normalize) normalizeLighting(page, analysis, labels) else enhanceContrast(page)
                val enlarged = enlargeForOcr(processed, if (labels && transform.angle != 0.0) 3000 else 2400)
                try {
                    read(enlarged, if (labels) ITessAPI.TessPageSegMode.PSM_SPARSE_TEXT else ITessAPI.TessPageSegMode.PSM_AUTO, labels)
                    if (!labels && !analysis.colorGraphics && normalize != analysis.uneven && !found.reliable(analysis))
                        read(enlarged, ITessAPI.TessPageSegMode.PSM_SPARSE_TEXT)
                } finally {
                    if (enlarged !== processed) enlarged.flush()
                    processed.flush()
                }
            }
            if (analysis.uneven) processed(normalize = true)
            else read(page, ITessAPI.TessPageSegMode.PSM_AUTO)
            if (!found.reliable(analysis)) {
                processed(normalize = !analysis.uneven)
                if (analysis.colorGraphics && !found.reliable(analysis)) processed(normalize = true, labels = true)
                if (!analysis.colorGraphics && !found.reliable(analysis)) read(page, ITessAPI.TessPageSegMode.PSM_SPARSE_TEXT)
            }
            if (analysis.colorGraphics && !found.full()) readChartLabels(page, tesseract, found)
        } finally {
            tesseract.release()
            if (page !== oriented) page.flush()
        }

        val layout = com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("version", 1)
        val words = layout.putArray("words")
        val text = found.lines().joinToString("\n") { line ->
            line.joinToString(" ") { word ->
                val entry = words.addArray().add(word.text)
                transform.originalBox(word.box).forEach { entry.add(it) }
                word.text
            }
        }
        return Result(text, layout)
    }
    private fun readChartLabels(page: BufferedImage, tess: PageOcr, found: PhotoWords) {
        val rows = page.rows()
        val labels = ChartLabels.detect(page.width, page.height, rows, found) ?: return
        val scale = labels.scale()
        if (scale < 2) return
        val sheet = BufferedImage(labels.width(), labels.height(), BufferedImage.TYPE_INT_RGB)
        val enlarged = BufferedImage(sheet.width * scale, sheet.height * scale, BufferedImage.TYPE_BYTE_GRAY)
        try {
            tess.setPageSegMode(ITessAPI.TessPageSegMode.PSM_SINGLE_BLOCK)
            for (soft in listOf(false, true)) {
                sheet.setRGB(0, 0, sheet.width, sheet.height, labels.patches(rows, soft), 0, sheet.width)
                val g = enlarged.createGraphics()
                try {
                    g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                    g.drawImage(sheet, 0, 0, enlarged.width, enlarged.height, null)
                } finally { g.dispose() }
                for (word in tess.getWords(enlarged, ITessAPI.TessPageIteratorLevel.RIL_WORD)) {
                    val b = word.boundingBox ?: continue
                    labels.accept(word.text, word.confidence, b.x, b.y, b.x + b.width, b.y + b.height)
                }
                if (!labels.retry()) break
            }
            labels.merge(found, tess::knownWord)
        } finally { enlarged.flush(); sheet.flush() }

        val heading = labels.heading() ?: return
        val source = BufferedImage(heading.width, heading.height, BufferedImage.TYPE_INT_RGB)
        val line = BufferedImage(heading.width * ChartHeading.SCALE, heading.height * ChartHeading.SCALE,
            BufferedImage.TYPE_BYTE_GRAY)
        try {
            source.setRGB(0, 0, heading.width, heading.height, heading.pixels, 0, heading.width)
            val g = line.createGraphics()
            try {
                g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
                g.drawImage(source, 0, 0, line.width, line.height, null)
            } finally { g.dispose() }
            tess.setPageSegMode(ITessAPI.TessPageSegMode.PSM_SINGLE_LINE)
            for (word in tess.getWords(line, ITessAPI.TessPageIteratorLevel.RIL_WORD)) {
                val b = word.boundingBox ?: continue
                heading.confirm(found, word.text, word.confidence, b.x, b.y, b.x + b.width, b.y + b.height)
            }
        } finally { line.flush(); source.flush() }
    }

    internal fun recognizeRaster(image: BufferedImage): Result = recognizeRaster(image, createTesseract())

    internal fun enlargeForOcr(source: BufferedImage, target: Int = 2400): BufferedImage {
        val scale = minOf(2.0, target.toDouble() / maxOf(source.width, source.height))
        if (scale < 1.1) return source
        val result = BufferedImage((source.width * scale).toInt(), (source.height * scale).toInt(), BufferedImage.TYPE_INT_RGB)
        val g = result.createGraphics()
        try { g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC); g.drawImage(source, 0, 0, result.width, result.height, null) } finally { g.dispose() }
        return result
    }
    private const val LARGE_PAGE = 2_000_000

    private fun grayCopy(source: BufferedImage): BufferedImage {
        val result = BufferedImage(source.width, source.height, BufferedImage.TYPE_BYTE_GRAY)
        val row = IntArray(source.width)
        for (y in 0 until source.height) {
            source.getRGB(0, y, source.width, 1, row, 0, source.width)
            for (x in row.indices) row[x] = gray(row[x])
            result.raster.setSamples(0, y, row.size, 1, 0, row)
        }
        return result
    }

    private fun gray(p: Int) = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000

    private fun grayTarget(source: BufferedImage) = BufferedImage(source.width, source.height,
        if (source.width * source.height > LARGE_PAGE) BufferedImage.TYPE_BYTE_GRAY else BufferedImage.TYPE_INT_RGB)

    private fun BufferedImage.writeGray(y: Int, argb: IntArray) {
        // setRGB would apply an sRGB transfer curve. Keep the actual luminance bytes for OCR.
        if (type == BufferedImage.TYPE_BYTE_GRAY) {
            for (x in argb.indices) argb[x] = argb[x] and 255
            raster.setSamples(0, y, width, 1, 0, argb)
        } else setRGB(0, y, width, 1, argb, 0, width)
    }

    private fun normalizeLighting(source: BufferedImage, analysis: PhotoAnalysis, labels: Boolean): BufferedImage {
        val result = grayTarget(source)
        analysis.normalize(source.rows(), { y, pixels -> result.writeGray(y, pixels) }, labels)
        return result
    }
    internal fun enhanceContrast(source: BufferedImage): BufferedImage {
        val width = source.width
        val height = source.height
        val pixels = IntArray(width)
        val histogram = IntArray(256)
        for (y in 0 until height) {
            source.getRGB(0, y, width, 1, pixels, 0, width)
            for (p in pixels) histogram[gray(p)]++
        }
        fun percentile(target: Int): Int {
            var total = 0
            for (i in histogram.indices) {
                total += histogram[i]
                if (total >= target) return i
            }
            return 255
        }
        val low = percentile((width * height / 100).coerceAtLeast(1))
        val high = percentile((width * height * 99 / 100).coerceAtLeast(1))
        val span = high - low
        val result = grayTarget(source)
        for (y in 0 until height) {
            source.getRGB(0, y, width, 1, pixels, 0, width)
            for (x in pixels.indices) {
                val gray = gray(pixels[x])
                val value = if (span < 25) gray else ((gray - low) * 255 / span).coerceIn(0, 255)
                pixels[x] = -0x1000000 or (value * 0x010101)
            }
            result.writeGray(y, pixels)
        }
        return result
    }

    internal fun pdfScale(width: Float, height: Float): Float {
        require(width.isFinite() && height.isFinite() && width > 0 && height > 0) { "Некорректный размер страницы PDF." }
        return minOf(150f / 72f, 3000f / maxOf(width, height))
    }

    internal fun decodeImage(data: ByteArray): BufferedImage {
        val input = MemoryCacheImageInputStream(ByteArrayInputStream(data))
        input.use {
            val readers = ImageIO.getImageReaders(input)
            require(readers.hasNext()) { "Неподдерживаемый формат изображения." }
            val reader = readers.next()
            try {
                reader.setInput(input, true, true)
                val width = reader.getWidth(0); val height = reader.getHeight(0)
                require(width > 0 && height > 0) { "Некорректный размер изображения." }
                var sample = 1
                val longest = maxOf(width, height).toLong()
                while ((longest + sample - 1) / sample > 3000) sample *= 2
                val params = reader.defaultReadParam
                params.setSourceSubsampling(sample, sample, 0, 0)
                return reader.read(0, params) ?: error("Не удалось открыть изображение.")
            } finally { reader.dispose() }
        }
    }

    internal fun readOrientation(data: ByteArray): Int = try {
        ImageMetadataReader.readMetadata(ByteArrayInputStream(data))
            .getFirstDirectoryOfType(ExifIFD0Directory::class.java)?.getInteger(ExifIFD0Directory.TAG_ORIENTATION) ?: 1
    } catch (_: ImageProcessingException) { 1 } catch (_: IOException) { 1 }

    internal fun orientImage(image: BufferedImage, orientation: Int): BufferedImage {
        val width = image.width.toDouble(); val height = image.height.toDouble()
        val transform = when (orientation) {
            2 -> AffineTransform(-1.0, 0.0, 0.0, 1.0, width, 0.0)
            3 -> AffineTransform(-1.0, 0.0, 0.0, -1.0, width, height)
            4 -> AffineTransform(1.0, 0.0, 0.0, -1.0, 0.0, height)
            5 -> AffineTransform(0.0, 1.0, 1.0, 0.0, 0.0, 0.0)
            6 -> AffineTransform(0.0, 1.0, -1.0, 0.0, height, 0.0)
            7 -> AffineTransform(0.0, -1.0, -1.0, 0.0, height, width)
            8 -> AffineTransform(0.0, -1.0, 1.0, 0.0, 0.0, width)
            else -> return image
        }
        val result = if (orientation in 5..8) BufferedImage(image.height, image.width, BufferedImage.TYPE_INT_ARGB)
            else BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_ARGB)
        val graphics = result.createGraphics()
        try { graphics.drawImage(image, transform, null) } finally { graphics.dispose() }
        return result
    }
}
