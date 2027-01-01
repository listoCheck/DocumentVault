package ru.documentvault.android;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Read-only lookup for the bundled LSTM dictionaries. Tesseract4Android does not expose
 * TessBaseAPIIsValidWord. Map the existing model files so only visited pages need to be resident.
 * Format: Tesseract src/ccutil/tessdatamanager.h and src/dict/dawg.{h,cpp}.
 */
final class TessWordDictionary implements Predicate<String> {
    private static final int WORD_DAWG = 19, UNICHARSET = 21;
    private static final int HEADER_BYTES = 10;
    private static final Predicate<String> UNKNOWN = word -> false;
    private static File cachedDir;
    private static Predicate<String> cached;

    static synchronized Predicate<String> forModels(File dir) {
        if (!dir.equals(cachedDir)) {
            Predicate<String> russian = open(new File(dir, "rus.traineddata"));
            Predicate<String> english = open(new File(dir, "eng.traineddata"));
            cached = russian.or(english);
            cachedDir = dir;
        }
        return cached;
    }

    static Predicate<String> open(File file) {
        try (FileInputStream input = new FileInputStream(file)) {
            FileChannel channel = input.getChannel();
            long size = channel.size();
            if (size < 4 || size > 64L * 1024 * 1024) return UNKNOWN;
            ByteBuffer data = channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN);
            return new TessWordDictionary(data);
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException ignored) {
            // Optional ranking evidence. A missing or incompatible dictionary must not disable OCR.
            return UNKNOWN;
        }
    }

    private final Map<Character, Integer> letters = new HashMap<>();
    private final ByteBuffer edges;
    private final int bits, count;

    private TessWordDictionary(ByteBuffer data) throws IOException {
        int sections = data.getInt(0);
        if (sections <= UNICHARSET || sections > 64 || 4 + sections * 8 > data.limit())
            throw new IOException("Unexpected traineddata directory");
        ByteBuffer dictionary = section(data, WORD_DAWG, sections);
        if (dictionary.remaining() < HEADER_BYTES || dictionary.getShort() != 42)
            throw new IOException("Unsupported DAWG header");
        int alphabet = dictionary.getInt();
        count = dictionary.getInt();
        if (alphabet < 2 || alphabet > 4096 || count <= 0 || count * 8L != dictionary.remaining())
            throw new IOException("Invalid DAWG size");
        bits = Integer.SIZE - Integer.numberOfLeadingZeros(alphabet - 1);
        edges = dictionary.slice().order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer charset = section(data, UNICHARSET, sections);
        if (charset.remaining() > 512 * 1024) throw new IOException("Oversized character set");
        String[] lines = StandardCharsets.UTF_8.decode(charset).toString().split("\n", alphabet + 2);
        if (lines.length < alphabet + 1 || Integer.parseInt(lines[0].trim()) != alphabet)
            throw new IOException("Character set does not match dictionary");
        for (int id = 0; id < alphabet; id++) {
            String entry = lines[id + 1];
            if (entry.indexOf(' ') == 1) letters.put(entry.charAt(0), id);
        }
    }

    private static ByteBuffer section(ByteBuffer data, int index, int sections) throws IOException {
        long start = data.getLong(4 + index * 8), end = data.limit();
        for (int i = index + 1; i < sections; i++) {
            long next = data.getLong(4 + i * 8);
            if (next >= 0) { end = next; break; }
        }
        if (start < 4 + sections * 8 || start >= end || end > data.limit())
            throw new IOException("Missing traineddata section");
        ByteBuffer part = data.duplicate();
        part.position((int) start);
        part.limit((int) end);
        return part.slice().order(ByteOrder.LITTLE_ENDIAN);
    }

    @Override public boolean test(String word) {
        if (word == null || word.isEmpty() || word.length() > 64) return false;
        return contains(word) || (Character.isUpperCase(word.charAt(0)) && contains(word.toLowerCase(Locale.ROOT)));
    }

    private boolean contains(String word) {
        int node = 0, last = 1 << bits;
        for (int i = 0; i < word.length(); i++) {
            Integer id = letters.get(word.charAt(i));
            if (id == null) return false;
            // Each edge packs a character id, last/direction/word-end flags and the next node.
            long edge;
            int start = node;
            do {
                if (node >= count || node - start >= last) return false;
                edge = edges.getLong(node++ * 8);
                if ((edge & (last - 1)) == id) break;
                if ((edge & last) != 0) return false;
            } while (true);
            if (i == word.length() - 1) return (edge & (4L << bits)) != 0;
            long next = edge >>> (bits + 3);
            if (next == 0 || next >= count) return false;
            node = (int) next;
        }
        return false;
    }
}
