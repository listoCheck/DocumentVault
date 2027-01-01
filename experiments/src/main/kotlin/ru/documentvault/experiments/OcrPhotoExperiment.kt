package ru.documentvault.experiments

import ru.documentvault.desktop.LocalOcr
import java.awt.Color
import java.awt.Font
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Locale
import javax.imageio.ImageIO

// Fixed synthetic fixtures for regression testing. No user files or network access.
private data class Page(val name: String, val angle: Double, val shadow: Boolean, val fontSize: Int = 26)

private val contract = listOf(
    "ДОГОВОР 123456", "Дата выдачи 15.10.2025", "Документ действует до 31.12.2030",
    "Место выдачи Москва", "Registration number 754203", "Сумма платежа 4500 рублей",
    "Срок хранения документов 5 лет", "Проверка текста и данных"
)

private val receipt = listOf(
    "Квитанция об оплате услуг", "Номер заказа 84721", "Оплачено 07.04.2026",
    "Получатель ООО Пример", "Сумма 1870 рублей 50 копеек", "Customer service",
    "Сохраните чек до конца месяца", "Спасибо за покупку"
)

private fun render(page: Page, lines: List<String>, font: String): ByteArray {
    val image = BufferedImage(1000, 810, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
        g.paint = if (page.shadow) GradientPaint(80f, 0f, Color(75, 75, 75), 780f, 0f, Color.WHITE) else Color.WHITE
        g.fillRect(0, 0, image.width, image.height)
        g.rotate(Math.toRadians(page.angle), 500.0, 405.0)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = Font(font, Font.PLAIN, page.fontSize)
        g.color = if (page.shadow) Color(40, 40, 40) else Color.BLACK
        lines.forEachIndexed { i, line -> g.drawString(line, 115, 150 + 67 * i) }
    } finally { g.dispose() }
    return ByteArrayOutputStream().also { check(ImageIO.write(image, "jpg", it)) }.toByteArray()
}

fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("large"))) {
        checkLargePhoto()
        return
    }
    require(args.isEmpty()) { "Usage: ocrPhotos [large]" }
    measure("Arial", contract, listOf(
        Page("clean", 0.0, false), Page("shadow", 0.0, true), Page("small", 0.0, false, 16),
        Page("right", 5.0, false), Page("left", -7.0, false), Page("slight", 2.0, true),
        Page("small-shadow", -4.0, true, 18), Page("steep", 10.0, true)
    ))
    measure("Times New Roman", receipt, listOf(
        Page("flat", 0.0, false, 31), Page("faint", 0.0, true, 24),
        Page("tilt", -3.3, false, 23), Page("tilt-shadow", 6.7, true, 29),
        Page("small-tilt", 1.5, false, 19), Page("steep-shadow", -9.5, true, 28)
    ))
}

private fun measure(font: String, lines: List<String>, pages: List<Page>) {
    println("Synthetic document font: $font")
    val reference = lines.joinToString("\n")
    var total = OcrCounts(0, 0, 0, 0)
    var elapsed = 0L
    for (page in pages) {
        val jpeg = render(page, lines, font)
        val start = System.nanoTime()
        val text = LocalOcr.recognize("synthetic.jpg", jpeg)
        val nanos = System.nanoTime() - start
        val counts = OcrMetrics.compare(reference, text)
        total += counts
        elapsed += nanos
        println("${page.name}: ${counts.characterErrors} character errors, ${counts.wordErrors} word errors, ${nanos / 1_000_000} ms")
        if (System.getenv("OCR_SHOW_SYNTHETIC") == "1") println(text)
    }
    println(total)
    println(String.format(Locale.ROOT, "Synthetic JPEGs: %d, CER=%.4f WER=%.4f mean=%.3f s",
        pages.size, total.characterErrors.toDouble() / total.referenceCharacters,
        total.wordErrors.toDouble() / total.referenceWords, elapsed / 1e9 / pages.size))
}

/** Run with gradlew.bat :experiments:ocrPhotos --args=large. JVM heap excludes native OCR memory. */
private fun checkLargePhoto() {
    val image = BufferedImage(2200, 3000, BufferedImage.TYPE_INT_RGB)
    val g = image.createGraphics()
    try {
        g.paint = GradientPaint(0f, 0f, Color(105, 105, 105), 2200f, 800f, Color.WHITE)
        g.fillRect(0, 0, image.width, image.height)
        g.color = Color.BLACK
        g.rotate(Math.toRadians(-5.0), 1100.0, 1500.0)
        g.font = Font("Arial", Font.PLAIN, 48)
        g.drawString("Invoice number 123456", 350, 560)
        g.drawString("Payment date 15.10.2025", 350, 1300)
        g.drawString("Total 1400", 350, 2550)
    } finally { g.dispose() }
    val jpeg = ByteArrayOutputStream().also { check(ImageIO.write(image, "jpg", it)) }.toByteArray()
    image.flush()
    val result = LocalOcr.recognize("large.jpg", jpeg)
    check(listOf("123456", "15.10.2025", "1400").all { it in result }) { result }
    println("2200 x 3000 JPEG: all three fields found. JVM heap limit ${Runtime.getRuntime().maxMemory() / 1048576} MiB.")
}
