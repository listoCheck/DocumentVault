package ru.documentvault.ocr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** View-only line grouping; coordinates must use the same pixel scale on both axes. */
public final class OcrLines {
    private OcrLines() { }
    public static final class Box {
        public final String text;
        public final double left, top, right, bottom;
        public Box(String text, double left, double top, double right, double bottom) {
            this.text = text; this.left = left; this.top = top; this.right = right; this.bottom = bottom;
        }
        public double height() { return bottom - top; }
        public double center() { return (top + bottom) / 2; }
    }
    private static final class Row {
        final List<Box> words = new ArrayList<>();
        double center, height;
        void add(Box word) {
            words.add(word);
            center += (word.center()-center)/words.size();
            height += (word.height()-height)/words.size();
        }
    }
    public static List<Box> group(List<Box> input) {
        List<Box> words = new ArrayList<>();
        for (Box word : input) if (word != null && word.text != null && !word.text.trim().isEmpty()
                && Double.isFinite(word.left) && Double.isFinite(word.top) && Double.isFinite(word.right)
                && Double.isFinite(word.bottom) && word.right > word.left && word.bottom > word.top) words.add(word);
        words.sort(Comparator.comparingDouble(Box::center).thenComparingDouble(w -> w.left));
        List<Row> rows = new ArrayList<>();
        for (Box word : words) {
            Row best = null; double distance = Double.MAX_VALUE;
            for (Row row : rows) {
                double delta = Math.abs(row.center-word.center());
                // Compare with the running centre, not the topmost word of a printed line.
                if (delta <= .55*Math.max(row.height,word.height()) &&
                        delta <= .42*(row.height+word.height()) && delta<distance) {
                    best=row; distance=delta;
                }
            }
            if (best == null) { best = new Row(); rows.add(best); }
            best.add(word);
        }
        List<Box> result = new ArrayList<>();
        for (Row group : rows) {
            List<Box> row=group.words;
            row.sort(Comparator.comparingDouble(w -> w.left));
            Box line = null, previous = null;
            for (Box word : row) {
                // Large gaps identify separate fields/columns rather than a single sentence.
                if (line == null || word.left - previous.right > 2.5 * Math.min(previous.height(), word.height())) {
                    if (line != null) result.add(line);
                    line = word;
                } else line = new Box(line.text + " " + word.text.trim(), Math.min(line.left, word.left),
                        Math.min(line.top, word.top), Math.max(line.right, word.right), Math.max(line.bottom, word.bottom));
                previous = word;
            }
            if (line != null) result.add(line);
        }
        return result;
    }
}
