package ru.documentvault.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.function.Predicate;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Opt-in: provide the chart fixture in the isolated test app's private cache, never in the APK. */
@RunWith(AndroidJUnit4.class)
public final class DeviceChartOcrTest {
    @Test public void recognizeChart() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String id = InstrumentationRegistry.getArguments().getString("chartFixture", "");
        assumeTrue(context.getPackageName().endsWith(".testing") && (id.equals("front") || id.equals("tilted")));
        File dir = new File(context.getCacheDir(), "chart-check");
        File input = new File(dir, id + ".jpg");
        byte[] bytes = Files.readAllBytes(input.toPath());
        long start = SystemClock.elapsedRealtime();
        LocalOcr.ImageResult result = LocalOcr.recognizeImage(context, bytes);
        long elapsed = SystemClock.elapsedRealtime() - start;
        Files.write(new File(dir, id + ".json").toPath(), result.layout.toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(dir, id + ".txt").toPath(), result.text.getBytes(StandardCharsets.UTF_8));
        Files.write(new File(dir, id + ".ms").toPath(), Long.toString(elapsed).getBytes(StandardCharsets.US_ASCII));
        Bitmap source = LocalOcr.decodeImage(bytes);
        try {
            Bitmap overlay = OcrOverlay.render(source, result.layout);
            try (FileOutputStream stream = new FileOutputStream(new File(dir, id + ".png"))) {
                assertTrue(overlay.compress(Bitmap.CompressFormat.PNG, 100, stream));
            } finally { overlay.recycle(); }
        } finally { source.recycle(); }

        Predicate<String> dictionary = TessWordDictionary.forModels(new File(context.getFilesDir(), "ocr/tessdata"));
        assertTrue(dictionary.test("Загрузка"));
        assertFalse(dictionary.test("Загрузма"));
        assertTrue(dictionary.test("diagram"));
        assertFalse(dictionary.test("diagrxm"));
        JSONArray words = result.layout.getJSONArray("words");
        for (int i = 0; i < words.length(); i++) {
            JSONArray w = words.getJSONArray(i);
            assertTrue(w.getDouble(1) >= 0 && w.getDouble(1) < w.getDouble(3) && w.getDouble(3) <= 1);
            assertTrue(w.getDouble(2) >= 0 && w.getDouble(2) < w.getDouble(4) && w.getDouble(4) <= 1);
        }
        assertTrue("Heading must end in Latin b", result.text.contains("Изменение распределения b"));
        String folded = result.text.toLowerCase(java.util.Locale.ROOT);
        for (String name : new String[]{"загрузка", "длина очереди", "число заявок", "время ожидания", "время пребывания"})
            assertTrue("Missing category: " + name, folded.contains(name));
        java.util.Set<String> tokens = new java.util.HashSet<>();
        for (int i = 0; i < words.length(); i++) tokens.add(words.getJSONArray(i).getString(0));
        for (String expected : new String[]{"1,2", "1", "0,8", "0,6", "0,4", "0,2", "0", "0,356", "0,354",
                "0,196", "0,349", "0,552", "0,703", "0,275", "0,493", "0,775", "0,993"})
            assertTrue("Missing chart number: " + expected, tokens.contains(expected));
    }
}
