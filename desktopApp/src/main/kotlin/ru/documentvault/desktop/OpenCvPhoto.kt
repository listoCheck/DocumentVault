package ru.documentvault.desktop

import nu.pattern.OpenCV
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.imgproc.Imgproc

/** Contrast stretching on the original 8-bit luminance, with the same rounding on both paths. */
internal object OpenCvPhoto {
    val available by lazy {
        try {
            OpenCV.loadLocally()
            true
        } catch (_: LinkageError) {
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun levels(histogram: IntArray, count: Int): ByteArray {
        fun percentile(target: Int): Int {
            var left = target.coerceAtLeast(1)
            for (i in histogram.indices) {
                left -= histogram[i]
                if (left <= 0) return i
            }
            return 255
        }
        val low = percentile(count / 100)
        val span = percentile(count * 99 / 100) - low
        return ByteArray(256) {
            (if (span < 25) it else ((it - low) * 255 / span).coerceIn(0, 255)).toByte()
        }
    }

    fun stretch(pixels: ByteArray, width: Int, native: Boolean = available) {
        if (!native) {
            val histogram = IntArray(256)
            for (pixel in pixels) histogram[pixel.toInt() and 255]++
            val lut = levels(histogram, pixels.size)
            for (i in pixels.indices) pixels[i] = lut[pixels[i].toInt() and 255]
            return
        }
        val image = Mat(pixels.size / width, width, CvType.CV_8UC1)
        val histogram = Mat()
        val mask = Mat()
        val channel = MatOfInt(0)
        val bins = MatOfInt(256)
        val range = MatOfFloat(0f, 256f)
        val lut = Mat(1, 256, CvType.CV_8UC1)
        try {
            image.put(0, 0, pixels)
            Imgproc.calcHist(listOf(image), channel, mask, histogram, bins, range)
            val counts = FloatArray(256)
            histogram.get(0, 0, counts)
            lut.put(0, 0, levels(IntArray(256) { counts[it].toInt() }, pixels.size))
            Core.LUT(image, lut, image)
            image.get(0, 0, pixels)
        } finally {
            lut.release()
            range.release()
            bins.release()
            channel.release()
            mask.release()
            histogram.release()
            image.release()
        }
    }
}
