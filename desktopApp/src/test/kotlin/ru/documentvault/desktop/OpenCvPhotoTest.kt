package ru.documentvault.desktop

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertTrue

class OpenCvPhotoTest {
    @Test fun `native stretch matches fallback including clipping and near uniform pages`() {
        if (System.getProperty("os.name").startsWith("Windows") && System.getProperty("os.arch") == "amd64")
            assertTrue(OpenCvPhoto.available, "OpenCV failed to load on Windows x64")
        for (original in listOf(
            ByteArray(257 * 97) { (it % 256).toByte() },
            ByteArray(721 * 31) { (180 + it % 24).toByte() },
            ByteArray(721 * 31) { if (it < 10) 0 else (40 + it % 151).toByte() }
        )) {
            val reference = original.copyOf()
            OpenCvPhoto.stretch(reference, 1, native = false)
            val actual = original.copyOf()
            OpenCvPhoto.stretch(actual, if (original.size == 257 * 97) 257 else 721)
            assertContentEquals(reference, actual)
            if (original[0] == 180.toByte()) assertContentEquals(original, actual)
        }
    }

    @Test fun `percentile levels discard isolated outliers and truncate intermediate values`() {
        val pixels = ByteArray(200) { 140.toByte() }
        pixels[0] = 0
        pixels[1] = 40
        pixels[2] = 90
        pixels[199] = 255.toByte()
        val expected = ByteArray(200) { 255.toByte() }.apply {
            this[0] = 0
            this[1] = 0
            this[2] = 127
        }
        OpenCvPhoto.stretch(pixels, 20)
        assertContentEquals(expected, pixels)
    }
}
