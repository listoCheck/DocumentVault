package ru.documentvault.ocr;

import java.util.function.IntBinaryOperator;

/** Shared pixel evidence check. Always inspect the original image, never a thresholded OCR pass. */
public final class OcrWordFilter {
    private OcrWordFilter() { }

    public static boolean confident(String word, float confidence) {
        if (word == null || !Float.isFinite(confidence)) return false;
        long letters = word.codePoints().filter(Character::isLetterOrDigit).count();
        return letters > 0 && confidence >= (letters == 1 ? 50f : 30f);
    }

    public static boolean keep(String word, float confidence, int width, int height,
                               int left, int top, int right, int bottom, IntBinaryOperator pixel) {
        if (!confident(word, confidence) || left < 0 || top < 0 || right > width || bottom > height
                || right - left < 2 || bottom - top < 5) return false;
        int pad = Math.max(2, Math.min(6, (bottom - top) / 8));
        int x0 = Math.max(0, left - pad), y0 = Math.max(0, top - pad);
        int x1 = Math.min(width, right + pad), y1 = Math.min(height, bottom + pad);
        // Cap work for large, malformed or page-sized boxes without allocating a page mask.
        int step = Math.max(1, (int) Math.ceil(Math.sqrt((x1 - x0) * (double) (y1 - y0) / 40000.0)));
        int[] histogram = new int[256]; int samples = 0;
        for (int y = y0; y < y1; y += step) for (int x = x0; x < x1; x += step) {
            histogram[gray(pixel.applyAsInt(x, y))]++; samples++;
        }
        int background = percentile(histogram, samples, 90);
        int contrast = background - percentile(histogram, samples, 10);
        if (contrast < 12) return false; // White paper, JPEG ripple and smooth lighting are not glyphs.
        int threshold = background - Math.max(10, contrast / 4);
        int edgeThreshold = Math.max(10, contrast / 5);
        int ink = 0, edges = 0, coherent = 0, inside = 0;
        int minX = right, minY = bottom, maxX = left, maxY = top;
        for (int y = top; y < bottom; y += step) for (int x = left; x < right; x += step) {
            int value = gray(pixel.applyAsInt(x, y)); inside++;
            if (value > threshold) continue;
            ink++; minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            int neighbours = 0;
            if (x > 0 && gray(pixel.applyAsInt(x - 1, y)) <= threshold) neighbours++;
            if (x + 1 < width && gray(pixel.applyAsInt(x + 1, y)) <= threshold) neighbours++;
            if (y > 0 && gray(pixel.applyAsInt(x, y - 1)) <= threshold) neighbours++;
            if (y + 1 < height && gray(pixel.applyAsInt(x, y + 1)) <= threshold) neighbours++;
            if (neighbours >= 2) coherent++;
            if ((x > 0 && Math.abs(value - gray(pixel.applyAsInt(x - 1, y))) >= edgeThreshold)
                    || (x + 1 < width && Math.abs(value - gray(pixel.applyAsInt(x + 1, y))) >= edgeThreshold)
                    || (y > 0 && Math.abs(value - gray(pixel.applyAsInt(x, y - 1))) >= edgeThreshold)
                    || (y + 1 < height && Math.abs(value - gray(pixel.applyAsInt(x, y + 1))) >= edgeThreshold)) edges++;
        }
        return ink >= Math.max(6, inside * 0.015) && ink <= inside * 0.85
                && edges >= Math.max(4, inside * 0.008)
                && coherent >= ink * 0.6
                && maxX - minX + step >= (right - left) * 0.25
                && maxY - minY + step >= (bottom - top) * 0.35;
    }

    private static int percentile(int[] histogram, int samples, int percent) {
        int target = Math.max(1, (samples * percent + 99) / 100), count = 0;
        for (int i = 0; i < histogram.length; i++) { count += histogram[i]; if (count >= target) return i; }
        return 255;
    }
    private static int gray(int argb) {
        int alpha = argb >>> 24;
        int value = (((argb >>> 16) & 255) * 299 + ((argb >>> 8) & 255) * 587 + (argb & 255) * 114) / 1000;
        return (value * alpha + 255 * (255 - alpha)) / 255;
    }
}
