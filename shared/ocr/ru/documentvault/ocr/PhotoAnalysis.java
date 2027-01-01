package ru.documentvault.ocr;

import java.util.Arrays;

/** Sampling and projection profiles shared by Android and desktop. No full-size pixel buffers. */
public final class PhotoAnalysis {
    public interface ReadRow { void read(int y, int[] pixels); }
    public interface WriteRow { void write(int y, int[] pixels); }

    private final int width, height, step, columns, rows;
    private final int[] edges;
    private final int count;
    private final int[] paper;
    private final int tile;
    public final boolean uneven, colorGraphics;

    public PhotoAnalysis(int width, int height, ReadRow source) {
        this.width = width;
        this.height = height;
        step = Math.max(1, (Math.max(width, height) + 999) / 1000);
        tile = Math.max(24, Math.max(width, height) / 28);
        columns = (width + tile - 1) / tile;
        rows = (height + tile - 1) / tile;
        paper = new int[columns * rows];
        int[] line = new int[width], prev = new int[width];
        int[][] hist = new int[columns][256];
        edges = new int[Math.min(24000, width * height)];
        int seen = 0, dark = 0, colored = 0, samples = 0;
        // Fixed seed keeps reservoir sampling reproducible when the edge budget fills up.
        java.util.Random sample = new java.util.Random(42);
        for (int row = 0; row < rows; row++) {
            for (int[] h : hist) Arrays.fill(h, 0);
            int end = Math.min(height, (row + 1) * tile);
            for (int y = row * tile; y < end; y += step) {
                source.read(y, line);
                for (int x = 0; x < width; x += step) {
                    int value = gray(line[x]);
                    samples++;
                    if (saturated(line[x])) colored++;
                    hist[x / tile][value]++;
                    // A darkening transition votes for a text line. Sample across the entire page.
                    if (prev[x] - value >= 24) {
                        seen++;
                        int slot = seen <= edges.length ? seen - 1 : sample.nextInt(seen);
                        if (slot < edges.length) edges[slot] = y * width + x;
                    }
                    prev[x] = value;
                }
            }
            for (int col = 0; col < columns; col++) {
                int total = 0;
                for (int n : hist[col]) total += n;
                int p = 255, target = total / 5;
                while (p > 0 && target >= hist[col][p]) {
                    target -= hist[col][p];
                    p--;
                }
                paper[row * columns + col] = p;
                if (p < 195) dark++;
            }
        }
        count = Math.min(seen, edges.length);
        uneven = dark * 10 > paper.length;
        colorGraphics = colored > samples * .01;
    }

    public double skewDegrees() {
        if (count < 100 || width < 80 || height < 40) return 0;
        int[] bins = new int[(height + width) / step + 3];
        long initial = score(0, bins), best = initial;
        double angle = 0;
        for (int a = -12; a <= 12; a++) {
            long value = score(a, bins);
            if (value > best) { best = value; angle = a; }
        }
        double coarse = angle;
        for (int i = -4; i <= 4; i++) {
            double a = coarse + i * .2;
            long value = score(a, bins);
            if (value > best) { best = value; angle = a; }
        }
        return best > initial * 1.18 && Math.abs(angle) >= .6 ? angle : 0;
    }

    private long score(double angle, int[] bins) {
        Arrays.fill(bins, 0);
        double slope = Math.tan(Math.toRadians(angle));
        long sum = 0;
        for (int i = 0; i < count; i++) {
            int x = edges[i] % width, y = edges[i] / width;
            int bin = (int) ((y + width * .5 - x * slope) / step);
            sum += bins[bin]++; // number of pairs aligned on the same projected row
        }
        return sum;
    }

    /** Check for missing fields even when Tesseract is confident about the words it did find. */
    public boolean covered(Iterable<int[]> boxes) {
        if (count == 0) return false;
        int stride = (width + step - 1) / step;
        boolean[] mask = new boolean[stride * ((height + step - 1) / step)];
        for (int[] b : boxes) {
            int start = Math.max(0, b[0] / step - 1), end = Math.min(stride, b[2] / step + 2);
            int last = Math.min((height - 1) / step, b[3] / step + 1);
            for (int y = Math.max(0, b[1] / step - 1); y <= last; y++)
                Arrays.fill(mask, y * stride + start, y * stride + end, true);
        }
        int hits = 0;
        for (int i = 0; i < count; i++)
            if (mask[edges[i] / width / step * stride + edges[i] % width / step]) hits++;
        return hits >= count * .96;
    }

    /** Interpolate local paper brightness. Preserve antialiasing and avoid tile seams. */
    public void normalize(ReadRow source, WriteRow dest) {
        normalize(source, dest, false);
    }

    public void normalize(ReadRow source, WriteRow dest, boolean suppressColor) {
        int[] line = new int[width];
        double[] background = new double[columns];
        for (int y = 0; y < height; y++) {
            source.read(y, line);
            double v = Math.max(0, (y + .5) / tile - .5);
            int a = (int) v, b = Math.min(rows - 1, a + 1);
            for (int i = 0; i < columns; i++)
                background[i] = paper[a * columns + i] * (1 - (v - a)) + paper[b * columns + i] * (v - a);
            for (int x = 0; x < width; x++) {
                // Sparse pass only: separate labels from touching colored bars or stamps.
                if (suppressColor && saturated(line[x])) {
                    line[x] = 0xfffafafa;
                    continue;
                }
                double u = Math.max(0, (x + .5) / tile - .5);
                int l = (int) u, r = Math.min(columns - 1, l + 1);
                double light = background[l] + (background[r] - background[l]) * (u - l);
                int value = (int) (250 - (light - gray(line[x])) * Math.min(4, 410 / Math.max(1, light)));
                line[x] = 0xff000000 | Math.min(255, Math.max(0, value)) * 0x010101;
            }
            dest.write(y, line);
        }
    }

    private static boolean saturated(int p) {
        int r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
        return Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 24;
    }

    private static int gray(int p) {
        int value = ((p >> 16 & 255) * 299 + (p >> 8 & 255) * 587 + (p & 255) * 114) / 1000;
        return 255 - (255 - value) * (p >>> 24) / 255;
    }
}
