package ru.documentvault.ocr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/** Locate tiny, isolated labels around a group of decimal values. Work in deskewed pixels. */
public final class ChartLabels {
    private static final int MAX_PIXELS = 1_500_000;
    private static final int MAX_LABELS = 64;
    private static final Pattern DECIMAL = Pattern.compile("-?[0-9]+[.,][0-9]+[.,]?");
    private static final class Box {
        int l, t, r, b, count;
        List<Reading> readings = java.util.Collections.emptyList();
        Box(int l, int t, int r, int b) {
            this.l = l;
            this.t = t;
            this.r = r;
            this.b = b;
            count = r - l;
        }
        void merge(Box x) {
            l = Math.min(l, x.l);
            t = Math.min(t, x.t);
            r = Math.max(r, x.r);
            b = Math.max(b, x.b);
            count += x.count;
        }
        int width() { return r - l; }
        int height() { return b - t; }
    }
    private final List<Box> boxes = new ArrayList<>();
    private ChartHeading heading;
    public ChartHeading heading() { return heading; }
    private final int h;
    private final int pageWidth, pageHeight;
    private ChartLabels(int h, int width, int height) {
        this.h = h;
        pageWidth = width;
        pageHeight = height;
    }

    /** Find a chart and separate colour swatches from legend words with matching page evidence. */
    public static ChartLabels detect(int width, int height, PhotoAnalysis.ReadRow source, PhotoWords words) {
        List<Integer> heights = new ArrayList<>();
        int left = width, top = height, right = 0, bottom = 0;
        for (PhotoWords.Word w : words.candidates()) {
            int[] p = w.box;
            if (p[3] - p[1] > 20 || !DECIMAL.matcher(w.text).matches()) continue;
            heights.add(p[3] - p[1]);
            left = Math.min(left, p[0]);
            top = Math.min(top, p[1]);
            right = Math.max(right, p[2]);
            bottom = Math.max(bottom, p[3]);
        }
        if (heights.size() < 3) return null;
        heights.sort(null);
        int h = heights.get(heights.size() / 2);
        if (h < 5 || right - left < 8 * h || bottom - top < 4 * h) return null;
        int x0 = Math.max(0, left - 10 * h), x1 = Math.min(width, right + 6 * h);
        int y0 = Math.max(0, top - 2 * h), y1 = Math.min(height, bottom + 5 * h);
        if ((long) (x1 - x0) * (y1 - y0) > MAX_PIXELS) return null;
        ChartLabels labels = new ChartLabels(h, width, height);
        labels.find(source, width, x0, y0, x1, y1);
        if (labels.boxes.size() > MAX_LABELS) return null;
        if (labels.boxes.isEmpty()) return null;
        words.checkLegend(source, width, h);
        labels.heading = ChartHeading.find(words, source, width, height, left, top, right, h);
        return labels;
    }

    private static int gray(int color) {
        return ((color >> 16 & 255) + 2 * (color >> 8 & 255) + (color & 255)) / 4;
    }
    private void find(PhotoAnalysis.ReadRow source, int width, int left, int top, int right, int bottom) {
        // Link neighbouring dark runs. The reference is local so shadows and paper tint cancel out.
        int[] row = new int[width];
        List<Box> active = new ArrayList<>();
        int[][] previous = new int[h + 2][width];
        int[] light = new int[width];
        for (int y = Math.max(0, top - h - 2); y <= bottom; y++) {
            if (y < bottom) source.read(y, row);
            for (int i = active.size() - 1; i >= 0; i--) {
                Box box = active.get(i);
                if (y < bottom && box.b >= y) continue;
                active.remove(i);
                if (box.height() >= 2 && box.height() <= h * 1.6 && box.width() <= h * 10 && box.count >= 3)
                    boxes.add(box);
            }
            if (boxes.size() > 2000 || active.size() > 500) {
                boxes.clear();
                return;
            }
            if (y == bottom) break;
            int[] old = previous[y % previous.length];
            int start = -1;
            for (int x = left; x <= right; x++) {
                boolean ink = false;
                if (x < right) {
                    int p = row[x], v = gray(p), r = p >> 16 & 255, g = p >> 8 & 255, b = p & 255;
                    int last = old[x];
                    old[x] = v;
                    if (v >= light[x])
                        light[x] = v;
                    else if (last == light[x]) {
                        light[x] = v;
                        for (int[] scan : previous) light[x] = Math.max(light[x], scan[x]);
                    }
                    ink = y >= top && light[x] - v >= 48
                            && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 45;
                }
                if (ink) {
                    if (start < 0) start = x;
                    continue;
                }
                if (start < 0) continue;
                Box run = new Box(start, y, x, y + 1);
                for (int i = active.size() - 1; i >= 0; i--) {
                    Box other = active.get(i);
                    if (other.r < start || other.l > x) continue;
                    run.merge(other);
                    active.remove(i);
                }
                active.add(run);
                start = -1;
            }
        }
        boxes.sort(Comparator.comparingInt(box -> box.l));
        for (int i = 0; i < boxes.size(); i++) {
            Box a = boxes.get(i);
            for (int j = i + 1; j < boxes.size();) {
                Box b = boxes.get(j);
                if (b.l - a.r > Math.max(2, h / 4)) break;
                if (Math.min(a.b, b.b) > Math.max(a.t, b.t)
                        && Math.max(a.b, b.b) - Math.min(a.t, b.t) <= h * 1.65) {
                    a.merge(b);
                    boxes.remove(j);
                } else
                    j++;
            }
        }
        boxes.removeIf(b -> b.height() < h * .53 || b.width() < 2 || b.width() > h * 8 || b.count < h * .9);
        boxes.sort(Comparator.comparingInt(b -> b.t));
    }
    // Give each small region its own white margin, then read the whole sheet in one call.
    // The local column reference retains a dark digit printed over a coloured bar.
    public int width() { return 4 * 10 * h; }
    public int height() { return (2 * h + 3) * ((boxes.size() + 3) / 4); }
    public int scale() {
        int preferred = Math.min(5, Math.round(42f / h));
        return Math.min(preferred, (int) Math.sqrt((double) MAX_PIXELS / (width() * height())));
    }
    public boolean retry() {
        if (h > 9) return false;
        for (Box box : boxes)
            if (box.width() <= 2 * h && box.readings.isEmpty()) return true;
        return false;
    }
    public int[] patches(PhotoAnalysis.ReadRow source, boolean soft) {
        int[] pixels = new int[pageWidth];
        int cw = 10 * h, ch = 2 * h + 3;
        int width = width(), height = height();
        int[] result = new int[width * height];
        Arrays.fill(result, -1);
        for (int index = 0; index < boxes.size(); index++) {
            Box b = boxes.get(index);
            int l = Math.max(0, b.l - 2), r = Math.min(pageWidth, b.r + 2);
            int t = Math.max(0, b.t - 1), bottom = Math.min(pageHeight, b.b + 1);
            int dx = (index % 4) * cw + (cw - r + l) / 2, dy = (index / 4) * ch + (ch - bottom + t) / 2;
            int[] white = new int[r - l];
            int[] data = new int[(r - l) * (bottom - t)];
            int saturated = 0;
            for (int y = Math.max(0, t - h / 2); y < bottom; y++) {
                source.read(y, pixels);
                for (int x = l; x < r; x++) {
                    int p = pixels[x];
                    white[x - l] = Math.max(white[x - l], gray(p));
                    if (y >= t) data[(y - t) * (r - l) + (x - l)] = p;
                    if (y >= b.t && y < b.b && x >= b.l && x < b.r
                            && Math.abs((p >> 16 & 255) - (p & 255)) > 38)
                        saturated++;
                }
            }
            if (saturated * 3 > b.width() * b.height()) continue;
            int[] whites = white.clone();
            Arrays.sort(whites);
            int bg = whites[whites.length / 2];
            for (int y = t; y < bottom; y++)
                for (int x = l; x < r; x++) {
                    int v = gray(data[(y - t) * (r - l) + (x - l)]);
                    int ink = Math.min(bg, white[x - l] + 8) - v;
                    int val = Math.max(0, Math.min(255, 255 - (soft ? (ink - 10) * 2 : (ink - 20) * 4)));
                    result[(dy + y - t) * width + dx + x - l] = 0xff000000 | val * 0x010101;
                }
        }
        return result;
    }

    private static final Pattern NUMBER = Pattern.compile("-?[0-9]+(?:[.,][0-9]+)?");
    private static final class Reading {
        final String text;
        final float confidence;
        final boolean number;
        Reading(String text, float confidence, boolean number) {
            this.text = text;
            this.confidence = confidence;
            this.number = number;
        }
    }

    /** Map a word in the enlarged sheet to its original connected ink, never to the page margin. */
    public void accept(String value, float confidence, int left, int top, int right, int bottom) {
        if (value == null || !Float.isFinite(confidence) || confidence < 55 || left < 0 || top < 0
                || right <= left || bottom <= top || right > width() * scale() || bottom > height() * scale())
            return;
        int cw = 10 * h * scale(), ch = (2 * h + 3) * scale();
        if (left / cw != (right - 1) / cw || top / ch != (bottom - 1) / ch) return;
        int index = top / ch * 4 + left / cw;
        if (index >= boxes.size()) return;
        Box box = boxes.get(index);
        if (right - left < box.width() * scale() * .6 || bottom - top < box.height() * scale() * .55) return;
        String text = value.trim();
        if (DECIMAL.matcher(text).matches() && (text.endsWith(".") || text.endsWith(",")))
            text = text.substring(0, text.length() - 1);
        boolean number = NUMBER.matcher(text).matches();
        if (!number && (text.length() < 3 || !text.codePoints().allMatch(Character::isLetter))) return;
        if (box.readings.isEmpty()) box.readings = new ArrayList<>(2);
        box.readings.add(new Reading(text, confidence, number));
    }

    // Only rank numbers actually returned by OCR. Never manufacture a missing tick from a sequence.
    private boolean onScale(Box box, Reading candidate) {
        if (!candidate.number || box.width() > 2 * h) return false;
        double value = Double.parseDouble(candidate.text.replace(',', '.'));
        for (Box a : boxes) {
            if (a == box || Math.abs(a.r - box.r) > h || Math.abs(a.t - box.t) < h) continue;
            for (Box b : boxes) {
                if (b == box || b == a || Math.abs(b.r - box.r) > h
                        || Math.abs(b.t - 2 * a.t + box.t) > h * .6)
                    continue;
                for (Reading x : a.readings)
                    for (Reading y : b.readings)
                        if (x.number && y.number) {
                            double v = Double.parseDouble(x.text.replace(',', '.'));
                            double w = Double.parseDouble(y.text.replace(',', '.'));
                            if (v != w && Math.abs(2 * v - w - value) < 1e-6) return true;
                        }
            }
        }
        return false;
    }

    public void merge(PhotoWords words) { merge(words, text -> false); }

    public void merge(PhotoWords words, java.util.function.Predicate<String> dictionary) {
        words.checkAlternatives(dictionary);
        for (Box b : boxes) {
            Reading best = null;
            boolean preferred = false;
            for (Reading candidate : b.readings) {
                boolean supported = candidate.number
                        ? onScale(b, candidate)
                        : candidate.confidence >= 65 && dictionary.test(candidate.text);
                if (best == null || (supported && !preferred)
                        || (supported == preferred && candidate.confidence > best.confidence)) {
                    best = candidate;
                    preferred = supported;
                }
            }
            if (best == null) continue;
            boolean repeated = b.readings.size() >= 2 && b.readings.get(0).text.equals(b.readings.get(1).text);
            words.addChartLabel(best.text, best.confidence, new int[] {b.l, b.t, b.r, b.b}, best.number,
                    preferred, repeated, dictionary);
        }
    }
}
