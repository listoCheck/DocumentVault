package ru.documentvault.ocr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Fuse passes in one coordinate system, before reversing deskew for the overlay. */
public final class PhotoWords {
    public static final class Word {
        public final String text;
        public final int[] box;
        private final float confidence;
        private Word(String text, float confidence, int[] box) {
            this.text = text;
            this.confidence = confidence;
            this.box = box;
        }
        private int height() { return box[3] - box[1]; }
        private double center() { return (box[1] + box[3]) * .5; }
        private int area() { return (box[2] - box[0]) * height(); }
    }

    private final List<Word> words = new ArrayList<>();
    private final List<Word> alternateLabels = new ArrayList<>();
    public boolean full() { return words.size() >= 3000; }

    private static final java.util.regex.Pattern DECIMAL = java.util.regex.Pattern.compile("[0-9]+[.,][0-9]+");

    public void add(String text, float confidence, int[] box) {
        add(text, confidence, box, false);
    }

    public void add(String text, float confidence, int[] box, boolean labels) {
        if (!OcrWordFilter.confident(text, confidence)) return;
        Word next = new Word(text.trim(), confidence, box);
        int duplicate = -1;
        for (int i = 0; i < words.size(); i++) {
            Word old = words.get(i);
            int w = Math.min(old.box[2], box[2]) - Math.max(old.box[0], box[0]);
            if (w <= 0) continue;
            int h = Math.min(old.box[3], box[3]) - Math.max(old.box[1], box[1]);
            // A one-letter preposition can move by half its width between OCR resolutions.
            boolean sameGlyph = next.text.length() == 1 && next.text.equalsIgnoreCase(old.text)
                    && w >= .3 * Math.min(old.box[2] - old.box[0], box[2] - box[0])
                    && h >= .7 * Math.min(old.height(), next.height());
            if (!sameGlyph && w * h < .6 * Math.min(old.area(), next.area())) continue;
            // Do not replace two adjacent words with a merged box while retaining one of them.
            if (duplicate >= 0) return;
            duplicate = i;
        }
        if (duplicate < 0) {
            if (!full()) words.add(next);
            return;
        }
        Word old = words.get(duplicate);
        // Keep weak alternative spellings until we know whether this region contains a chart.
        if (labels && alternateLabels.size() < 64 && next.height() <= 20 && old.confidence < 75
                && confidence >= 50 && confidence >= old.confidence - 15 && next.text.length() >= 4
                && next.text.length() == old.text.length() && !next.text.equalsIgnoreCase(old.text)
                && next.text.chars().allMatch(Character::isLetter) && similarSpelling(next.text, old.text))
            alternateLabels.add(next);
        // A colored shape can swallow the last digit. Prefer a complete decimal actually
        // read on the color-suppressed pass over a clipped prefix or a malformed token.
        if (labels && confidence >= 45 && DECIMAL.matcher(next.text).matches()
                && Math.min(old.area(), next.area()) >= .55 * Math.max(old.area(), next.area())
                && (old.text.contains(",") || old.text.contains("."))
                && (next.text.startsWith(old.text) || confidence >= old.confidence - 8)) {
            words.set(duplicate, next);
            return;
        }
        if (Math.min(old.area(), next.area()) < .45 * Math.max(old.area(), next.area())) {
            if (next.area() > old.area() && next.text.length() > old.text.length()) words.set(duplicate, next);
        } else if (confidence > old.confidence + 5)
            words.set(duplicate, next);
    }

    void replaceHeading(Word original, String text, float confidence) {
        int i = words.indexOf(original);
        if (i >= 0) words.set(i, new Word(text, confidence, original.box));
    }

    Iterable<Word> candidates() { return words; }

    void checkAlternatives(java.util.function.Predicate<String> dictionary) {
        for (Word word : alternateLabels) {
            if (dictionary.test(word.text))
                addChartLabel(word.text, word.confidence, word.box, false, true, false, dictionary);
        }
        alternateLabels.clear();
    }

    /** Replace a single damaged label. A second pass must not overwrite neighbouring prose. */
    void addChartLabel(String text, float confidence, int[] box, boolean number, boolean supported, boolean repeated,
            java.util.function.Predicate<String> dictionary) {
        Word next = new Word(text, confidence, box);
        int match = -1;
        for (int i = 0; i < words.size(); i++) {
            Word old = words.get(i);
            int w = Math.min(old.box[2], box[2]) - Math.max(old.box[0], box[0]);
            int h = Math.min(old.box[3], box[3]) - Math.max(old.box[1], box[1]);
            if (w <= 0 || h <= 0 || w * h < .45 * Math.min(old.area(), next.area())) continue;
            if (match >= 0) return;
            match = i;
        }
        if (match < 0) {
            if (number && !full() && (supported || (confidence >= 82 && DECIMAL.matcher(text).matches())))
                words.add(next);
            return;
        }
        Word old = words.get(match);
        if (old.text.equals(text) || box[2] - box[0] < .45 * (old.box[2] - old.box[0])) return;
        if (number) {
            if (old.text.chars().filter(Character::isLetter).count() > 2) return;
            // Two contrast settings read the same value. Correct only a weak or clipped
            // single-digit disagreement, or a separator without changing any digit.
            boolean consensus = repeated && old.text.length() == text.length()
                    && DECIMAL.matcher(old.text).matches() && DECIMAL.matcher(text).matches()
                    && (old.text.replace('.', ',').equals(text.replace('.', ','))
                        || (confidence >= 90 && confidence > old.confidence && similarSpelling(old.text, text)
                            && (old.confidence < 75 || old.box[2] - old.box[0] < .85 * (box[2] - box[0]))));
            if (supported || consensus
                    || (confidence >= 72 && DECIMAL.matcher(text).matches()
                            && (!DECIMAL.matcher(old.text).matches() || text.startsWith(old.text)))) {
                words.set(match, next);
            }
        } else if (old.text.length() == text.length() && old.text.chars().allMatch(Character::isLetter)
                && similarSpelling(old.text, text)
                && ((confidence >= 65 && confidence >= old.confidence + 8)
                    || (supported && !dictionary.test(old.text))
                    || (supported && confidence >= 85 && confidence > old.confidence && old.text.equalsIgnoreCase(text)))) {
            words.set(match, next);
        }
    }

    private static boolean similarSpelling(String a, String b) {
        int changes = 0;
        for (int i = 0; i < a.length(); i++) {
            if (Character.toLowerCase(a.charAt(i)) != Character.toLowerCase(b.charAt(i))) changes++;
        }
        return changes <= 1;
    }

    private static final java.util.regex.Pattern SERIES =
            java.util.regex.Pattern.compile("(\\p{L}{4,20})([-–]?[0-9]+)[.,]?");

    // A coloured key joined to a series name can look like one or two extra letters.
    // Require both a swatch inside the box and a unique, larger occurrence on this page.
    void checkLegend(PhotoAnalysis.ReadRow source, int width, int labelHeight) {
        List<Word> references = new ArrayList<>();
        for (Word word : words) {
            if (word.confidence >= 55 && SERIES.matcher(word.text).matches()) references.add(word);
        }
        if (references.isEmpty() || references.size() > 64) return;
        int[] pixels = new int[width];
        for (int i = 0; i < words.size(); i++) {
            Word label = words.get(i);
            if (label.height() > labelHeight * 1.5 || label.confidence >= 75) continue;
            java.util.regex.Matcher key = SERIES.matcher(label.text);
            if (!key.matches()) continue;
            int[] p = label.box;
            int end = Math.min(p[2], p[0] + label.height());
            int colored = 0, last = p[0];
            for (int y = p[1]; y < p[3]; y++) {
                source.read(y, pixels);
                for (int x = p[0]; x < end; x++) {
                    int rgb = pixels[x], r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255;
                    if (Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) > 24) {
                        colored++;
                        last = Math.max(last, x);
                    }
                }
            }
            if (colored < Math.max(4, label.area() / 60) || last + 1 >= p[2]) continue;
            String match = null;
            for (Word other : references) {
                if (other.height() <= label.height()) continue;
                java.util.regex.Matcher ref = SERIES.matcher(other.text);
                if (!ref.matches() || !key.group(2).equals(ref.group(2))) continue;
                int extra = key.group(1).length() - ref.group(1).length();
                if (extra < 1 || extra > 2
                        || !similarSpelling(
                                visualKey(key.group(1).substring(extra)), visualKey(ref.group(1))))
                    continue;
                String name = ref.group(1) + ref.group(2);
                if (match != null && !match.equals(name)) {
                    match = null;
                    break;
                }
                match = name;
            }
            if (match != null)
                words.set(i, new Word(match, label.confidence, new int[] {last + 1, p[1], p[2], p[3]}));
        }
    }

    private static String visualKey(String text) {
        StringBuilder key = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = Character.toUpperCase(text.charAt(i));
            int pos = "АВЕКМНОРСТУХ".indexOf(c);
            key.append(pos < 0 ? c : "ABEKMHOPCTYX".charAt(pos));
        }
        return key.toString();
    }

    public boolean reliable(PhotoAnalysis page) {
        if (words.isEmpty()) return false;
        double total = 0;
        List<int[]> boxes = new ArrayList<>();
        for (Word word : words) {
            // A short label has little language context. Cyrillic/Latin lookalikes can score ~90.
            if (word.confidence < (words.size() < 4 ? 93 : 65)) return false;
            total += word.confidence;
            boxes.add(word.box);
        }
        return total >= words.size() * 87 && page.covered(boxes);
    }

    public List<List<Word>> lines() {
        // A photographed line can still drift several pixels from left to right after deskew.
        // Compare with the nearest preceding word, not the highest letter on the entire line.
        words.sort(Comparator.comparingInt(w -> w.box[0]));
        List<List<Word>> lines = new ArrayList<>();
        for (Word word : words) {
            List<Word> best = null;
            double distance = Double.MAX_VALUE;
            for (List<Word> line : lines) {
                Word anchor = line.get(line.size() - 1);
                double delta = Math.abs(anchor.center() - word.center());
                double overlap = Math.min(anchor.box[3], word.box[3]) - Math.max(anchor.box[1], word.box[1]);
                if (overlap >= .3 * Math.min(anchor.height(), word.height())
                        && delta <= .62 * Math.max(anchor.height(), word.height()) && delta < distance) {
                    best = line;
                    distance = delta;
                }
            }
            if (best == null) { best = new ArrayList<>(); lines.add(best); }
            best.add(word);
        }
        lines.sort(Comparator.comparingDouble(line -> line.get(line.size() / 2).center()));
        return lines;
    }
}
