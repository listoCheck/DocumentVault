package ru.documentvault.ocr;

import java.util.List;

/** A single ambiguous suffix of a chart heading. Axes, data labels and multi-digit tokens are excluded. */
public final class ChartHeading {
    public static final int SCALE = 4;
    public final int width, height;
    public final int[] pixels;
    private final PhotoWords.Word original;
    private final String expected;
    private final int left, top;

    static ChartHeading find(PhotoWords words, PhotoAnalysis.ReadRow rows, int pageWidth, int pageHeight,
                             int chartLeft, int chartTop, int chartRight, int labelHeight) {
        // Only group the page when there is a possible 5/b directly above the data region.
        int pad = labelHeight, minY = chartTop - 10 * labelHeight;
        boolean possible = false;
        for (PhotoWords.Word target : words.candidates()) {
            if ((target.text.equals("5") || target.text.equals("b"))
                    && target.box[1] >= minY && target.box[3] <= chartTop) {
                possible = true;
                break;
            }
        }
        if (!possible) return null;
        for (List<PhotoWords.Word> line : words.lines()) {
            if (line.size() < 2 || line.size() > 12) continue;
            PhotoWords.Word suffix = line.get(line.size() - 1);
            PhotoWords.Word before = line.get(line.size() - 2);
            int[] p = suffix.box;
            if (!(suffix.text.equals("5") || suffix.text.equals("b")) || p[1] < minY || p[3] > chartTop
                    || p[0] < chartLeft || p[2] > chartRight || p[3] - p[1] < 8 || p[2] - p[0] < 5
                    || before.text.length() < 3 || !before.text.chars().allMatch(Character::isLetter)
                    || p[0] - before.box[2] > 2 * pad) continue;
            int y0 = p[1], y1 = p[3];
            for (PhotoWords.Word word : line) {
                y0 = Math.min(y0, word.box[1]);
                y1 = Math.max(y1, word.box[3]);
            }
            int left = Math.max(0, line.get(0).box[0] - pad), right = Math.min(pageWidth, p[2] + pad);
            int top = Math.max(0, y0 - pad), bottom = Math.min(pageHeight, y1 + pad);
            if (y1 - y0 > pad * 3 || (right - left) * (bottom - top) > 32000) continue;
            ChartHeading heading = new ChartHeading(rows, pageWidth, suffix, left, top, right, bottom);
            if (heading.expected != null && !heading.expected.equals(suffix.text)) return heading;
        }
        return null;
    }

    private ChartHeading(PhotoAnalysis.ReadRow rows, int pageWidth, PhotoWords.Word suffix,
                         int left, int top, int right, int bottom) {
        this.left = left;
        this.top = top;
        original = suffix;
        width = right - left;
        height = bottom - top;
        pixels = new int[width * height];
        int[] row = new int[pageWidth], histogram = new int[256];
        for (int y = top; y < bottom; y++) {
            rows.read(y, row);
            for (int x = left; x < right; x++) {
                int rgb = row[x];
                int gray = ((rgb >> 16 & 255) + 2 * (rgb >> 8 & 255) + (rgb & 255)) / 4;
                pixels[(y - top) * width + x - left] = gray;
                histogram[gray]++;
            }
        }
        int white = 255, remaining = pixels.length / 5;
        while (white > 0 && remaining >= histogram[white]) remaining -= histogram[white--];
        for (int i = 0; i < pixels.length; i++) {
            int value = Math.min(255, Math.max(0, 250 - 2 * (white - pixels[i])));
            pixels[i] = 0xff000000 | value * 0x010101;
        }
        expected = shape(suffix.box);
    }

    private String shape(int[] box) {
        // A lowercase b has a narrow ascender and a continuous left stem. A 5 has a broad
        // top bar and opens on the lower left. Demand evidence for both distinguishing features.
        int w = box[2] - box[0], h = box[3] - box[1];
        int topWidth = 0, stem = 0, lowerStem = 0;
        for (int y = 0; y < h; y++) {
            int ink = 0;
            boolean leftInk = false;
            for (int x = 0; x < w; x++) {
                if ((pixels[(box[1] - top + y) * width + box[0] - left + x] & 255) >= 175) continue;
                ink++;
                if (x * 2 < w) leftInk = true;
            }
            if (y < h / 4) topWidth = Math.max(topWidth, ink);
            if (leftInk) {
                stem++;
                if (y >= h / 2 && y < h * 4 / 5) lowerStem++;
            }
        }
        if (topWidth > 0 && topWidth <= w * .45 && stem >= h * .8 && lowerStem >= h * .2) return "b";
        if (topWidth >= w * .6 && lowerStem <= h * .1) return "5";
        return null;
    }

    /** Require an independent reading at the same location. Keep the original overlay bounds. */
    public void confirm(PhotoWords words, String text, float confidence, int x0, int y0, int x1, int y1) {
        if (text == null || !expected.equals(text.trim()) || !Float.isFinite(confidence) || confidence < 80
                || x0 < 0 || y0 < 0 || x1 <= x0 || y1 <= y0 || x1 > width * SCALE || y1 > height * SCALE) return;
        int[] p = original.box;
        double x = left + (x0 + x1) / (2.0 * SCALE), y = top + (y0 + y1) / (2.0 * SCALE);
        if (x >= p[0] && x < p[2] && y >= p[1] && y < p[3]) words.replaceHeading(original, expected, confidence);
    }
}
