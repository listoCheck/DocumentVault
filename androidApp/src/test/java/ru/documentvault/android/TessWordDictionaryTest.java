package ru.documentvault.android;

import static org.junit.Assert.*;
import java.io.File;
import java.nio.file.Files;
import java.util.function.Predicate;
import ru.documentvault.ocr.ChartLabels;
import ru.documentvault.ocr.PhotoWords;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class TessWordDictionaryTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private final File models = new File("src/main/assets/tessdata");

    @Test public void looksUpCompleteWordsInBothBundledModels() {
        Predicate<String> dictionary = TessWordDictionary.forModels(models);
        assertSame(dictionary, TessWordDictionary.forModels(models));
        for (String word : new String[]{"Загрузка", "загрузка", "Длина", "очереди", "diagram", "Time", "SEARCH"})
            assertTrue(word, dictionary.test(word));
        for (String unknown : new String[]{"Загрузма", "загрузк", "загрузкаа", "diagrxm", "0,523", "b5", ""})
            assertFalse(unknown, dictionary.test(unknown));
        assertFalse(dictionary.test(null));
    }

    @Test public void realDictionaryBreaksATieBetweenObservedLabels() {
        PhotoWords words = new PhotoWords();
        words.add("0,8", 95f, new int[]{20, 20, 34, 28});
        words.add("0,6", 95f, new int[]{90, 50, 104, 58});
        words.add("0,4", 95f, new int[]{160, 80, 174, 88});
        words.add("Загрузма", 93f, new int[]{60, 100, 103, 108});
        ChartLabels labels = ChartLabels.detect(200, 150, (y, pixels) -> {
            java.util.Arrays.fill(pixels, -1);
            if (y >= 100 && y < 108) java.util.Arrays.fill(pixels, 60, 103, 0xff222222);
        }, words);
        assertNotNull(labels);
        int k = labels.scale();
        labels.accept("Загрузма", 93f, 18*k, 5*k, 61*k, 13*k);
        labels.accept("Загрузка", 78f, 18*k, 5*k, 61*k, 13*k);
        labels.merge(words, TessWordDictionary.forModels(models));
        assertEquals("Загрузка", words.lines().get(3).get(0).text);
    }

    @Test public void unavailableAndTruncatedModelsDoNotBlockRecognition() throws Exception {
        File dir = temp.newFolder();
        File broken = new File(dir, "rus.traineddata");
        Files.write(broken.toPath(), new byte[]{24, 0, 0, 0, 42});
        assertFalse(TessWordDictionary.forModels(dir).test("Загрузка"));
        assertFalse(TessWordDictionary.open(new File(dir, "missing")).test("diagram"));
        assertTrue(TessWordDictionary.forModels(models).test("Загрузка"));
    }
}
