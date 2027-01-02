package ru.documentvault.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Sequential processing keeps at most one decoded original alive. */
public final class UploadBatch {
    public enum Result { COMPLETE, NO_METADATA, NO_OCR }
    public interface Upload<T> { Result send(T file) throws Exception; }
    public static <T> String run(List<T> files, Upload<T> upload, Consumer<String> progress) {
        int sent = 0, missing = 0, noOcr = 0, index = 0;
        List<Integer> failed = new ArrayList<>();
        for (T file : files) {
            if (Thread.currentThread().isInterrupted()) break;
            progress.accept("Файл " + (++index) + " из " + files.size() + " · Шифрование и загрузка…");
            try {
                Result result = upload.send(file);
                sent++;
                if (result == Result.NO_METADATA) missing++;
                if (result == Result.NO_OCR) noOcr++;
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt(); break;
            } catch (Exception error) { failed.add(index); }
        }
        return "Загружено: " + sent + " из " + files.size() + "."
            + (failed.isEmpty() ? "" : " Ошибки у файлов № " + failed + ".")
            + (missing == 0 ? "" : " Без метаданных: " + missing + ".")
            + (noOcr == 0 ? "" : " Без распознавания: " + noOcr + ".");
    }
}
