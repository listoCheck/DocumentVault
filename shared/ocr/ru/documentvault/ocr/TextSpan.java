package ru.documentvault.ocr;

import java.text.BreakIterator;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.ToDoubleFunction;

/** Map a normalized position in a text box to complete Unicode characters. */
public final class TextSpan {
    private final String text;
    private final int[] offsets;
    private final double[] edges;

    public TextSpan(String text, ToDoubleFunction<String> measure) {
        this.text = text;
        BreakIterator chars = BreakIterator.getCharacterInstance(Locale.ROOT);
        chars.setText(text);
        int[] boundaries = new int[text.length()+1];
        int n = 0;
        for (int i = chars.first(); i != BreakIterator.DONE; i = chars.next()) boundaries[n++] = i;
        offsets = Arrays.copyOf(boundaries, n);
        edges = new double[n];
        for (int i = 1; i < n; i++)
            edges[i] = edges[i-1] + Math.max(.01, measure.applyAsDouble(text.substring(offsets[i-1], offsets[i])));
        for (int i = 1; i < n; i++) edges[i] /= edges[n-1];
    }
    public int hit(double x) {
        int i = Arrays.binarySearch(edges, x);
        return Math.max(0, Math.min(last(), i >= 0 ? i : -i-2));
    }
    public int last() { return edges.length-2; }
    public double edge(int i) { return edges[i]; }
    public String slice(int first, int last) { return text.substring(offsets[first], offsets[last+1]); }
}
