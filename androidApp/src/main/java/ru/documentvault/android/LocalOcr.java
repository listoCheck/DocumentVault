package ru.documentvault.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.os.ParcelFileDescriptor;
import com.googlecode.tesseract.android.TessBaseAPI;
import org.opencv.android.OpenCVLoader;
import org.opencv.android.Utils;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import ru.documentvault.ocr.ChartHeading;
import ru.documentvault.ocr.ChartLabels;
import ru.documentvault.ocr.OcrWordFilter;
import ru.documentvault.ocr.PhotoAnalysis;
import ru.documentvault.ocr.PhotoTransform;
import ru.documentvault.ocr.PhotoWords;

/** Local OCR. Temporary PDF copies stay in the app-private cache. */
public final class LocalOcr {
    public interface Progress { void onPage(int current, int total); }
    public static final class ImageResult {
        public final String text; public final org.json.JSONObject layout; public final boolean cropped;
        ImageResult(String text, org.json.JSONObject layout, boolean cropped) { this.text = text; this.layout = layout; this.cropped = cropped; }
    }
    private LocalOcr() { }
    public static String recognize(Context context, byte[] input) throws Exception { return recognizeImage(context, input).text; }
    static Bitmap decodeImage(byte[] input) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options(); bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(input, 0, input.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IllegalArgumentException("Неподдерживаемое изображение");
        BitmapFactory.Options options = new BitmapFactory.Options();
        int sample = 1; while (((long) Math.max(bounds.outWidth, bounds.outHeight) + sample - 1) / sample > 3000) sample *= 2;
        options.inSampleSize = sample;
        Bitmap decoded = BitmapFactory.decodeByteArray(input, 0, input.length, options);
        if (decoded == null) throw new IllegalArgumentException("Не удалось открыть изображение");
        Bitmap bitmap;
        try { bitmap = orientBitmap(decoded, readOrientation(input)); }
        catch (Throwable error) { decoded.recycle(); throw error; }
        if (bitmap != decoded) decoded.recycle();
        return bitmap;
    }
    public static ImageResult recognizeImage(Context context, byte[] input) throws Exception { return recognizeImage(context, input, true); }
    public static ImageResult recognizeImage(Context context, byte[] input, boolean detectPage) throws Exception {
        File root = prepareModels(context);
        Bitmap page = decodeImage(input);
        TessBaseAPI tess = new TessBaseAPI();
        try {
            float[] corners = null;
            if (detectPage) {
                DocumentScan.Result scan = DocumentScan.scanForOcr(page, null);
                corners = scan.corners;
                if (scan.image != page) {
                    page.recycle();
                    page = scan.image;
                }
            }
            PhotoAnalysis analysis = analyze(page);
            PhotoTransform transform = new PhotoTransform(page.getWidth(), page.getHeight(), analysis.skewDegrees());
            if (transform.angle != 0) {
                Bitmap rotated = deskew(page, transform);
                page.recycle();
                page = rotated;
                analysis = analyze(page);
            }
            if (!tess.init(root.getAbsolutePath(), "rus+eng")) throw new IllegalStateException("Не удалось запустить OCR");
            PhotoWords found = new PhotoWords();
            readPass(tess, page, analysis, found, analysis.uneven, false);
            if (!found.reliable(analysis)) {
                readPass(tess, page, analysis, found, !analysis.uneven, false);
                if (analysis.colorGraphics && !found.reliable(analysis)) readPass(tess, page, analysis, found, true, true);
                if (!analysis.colorGraphics && !found.reliable(analysis))
                    readWords(tess, page, page, found, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT, false);
            }
            if (analysis.colorGraphics && !found.full()) readChartLabels(tess, page, found, root);
            return result(found, transform, corners);
        } finally { tess.recycle(); page.recycle(); }
    }

    private static PhotoAnalysis.ReadRow rows(Bitmap page) {
        int w = page.getWidth();
        return (y, pixels) -> page.getPixels(pixels, 0, w, 0, y, w, 1);
    }

    private static PhotoAnalysis analyze(Bitmap page) {
        return new PhotoAnalysis(page.getWidth(), page.getHeight(), rows(page));
    }

    // Bilinear filtering twice (deskew, then enlargement) blurs strokes only a pixel wide.
    // Use the existing OpenCV runtime on small pages. Keep the Canvas fallback for large scans.
    private static boolean cubic(Bitmap source, Bitmap output, PhotoTransform rotation) {
        if ((long) source.getWidth() * source.getHeight() > 2_000_000L) return false;
        Mat rgba = null, gray = null, target = null, matrix = null;
        try {
            if (!OpenCVLoader.initLocal()) return false;
            rgba = new Mat();
            target = new Mat();
            Utils.bitmapToMat(source, rgba);
            Size size = new Size(output.getWidth(), output.getHeight());
            if (rotation == null) {
                gray = new Mat();
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY);
                rgba.release();
                rgba = null;
                Imgproc.resize(gray, target, size, 0, 0, Imgproc.INTER_CUBIC);
            } else {
                double cx = (source.getWidth() - 1) * .5, cy = (source.getHeight() - 1) * .5;
                matrix = Imgproc.getRotationMatrix2D(
                        new Point(cx, cy), -rotation.angle, rotation.scale);
                matrix.put(0, 2, matrix.get(0, 2)[0] + (size.width - 1) * .5 - cx);
                matrix.put(1, 2, matrix.get(1, 2)[0] + (size.height - 1) * .5 - cy);
                Imgproc.warpAffine(rgba, target, matrix, size,
                        Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT,
                        Scalar.all(255));
            }
            Utils.matToBitmap(target, output);
            return true;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        } finally {
            if (matrix != null) matrix.release();
            if (target != null) target.release();
            if (gray != null) gray.release();
            if (rgba != null) rgba.release();
        }
    }

    private static Bitmap deskew(Bitmap source, PhotoTransform transform) {
        Bitmap result = Bitmap.createBitmap(transform.width, transform.height, Bitmap.Config.ARGB_8888);
        if (!source.hasAlpha() && cubic(source, result, transform)) {
            result.setHasAlpha(false);
            return result;
        }
        android.graphics.Canvas canvas = new android.graphics.Canvas(result);
        canvas.drawColor(Color.WHITE);
        canvas.translate(transform.width / 2f, transform.height / 2f);
        canvas.rotate((float) transform.angle);
        canvas.scale((float) transform.scale, (float) transform.scale);
        canvas.drawBitmap(source, -source.getWidth() / 2f, -source.getHeight() / 2f,
                new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG));
        return result;
    }

    private static void readPass(TessBaseAPI tess, Bitmap page, PhotoAnalysis analysis, PhotoWords found,
                                 boolean normalize, boolean labels) {
        int w = page.getWidth(), h = page.getHeight();
        Bitmap scan = page;
        try {
            if (normalize) {
                Bitmap output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                scan = output;
                analysis.normalize(rows(page), (y, pixels) -> output.setPixels(pixels, 0, w, 0, y, w, 1), labels);
            }
            boolean smallGraphics = analysis.colorGraphics && (long) w * h <= 2_000_000L;
            int target = smallGraphics ? (labels ? 3000 : 2400) : (labels ? 2400 : 1600);
            if (Math.max(w, h) < target || (!normalize && page.hasAlpha())) {
                Bitmap scaled = prepareImage(scan, target, smallGraphics && (normalize || !scan.hasAlpha()));
                if (scan != page) scan.recycle();
                scan = scaled;
            }
            readWords(tess, scan, page, found, labels ? TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT : TessBaseAPI.PageSegMode.PSM_AUTO, labels);
            if (!labels && !analysis.colorGraphics && normalize != analysis.uneven && !found.reliable(analysis))
                readWords(tess, scan, page, found, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT, false);
        } finally { if (scan != page) scan.recycle(); }
    }

    private static void readChartLabels(TessBaseAPI tess, Bitmap page, PhotoWords found, File root) {
        PhotoAnalysis.ReadRow rows = rows(page);
        ChartLabels labels = ChartLabels.detect(page.getWidth(), page.getHeight(), rows, found);
        if (labels == null || labels.scale() < 2) return;
        int w = labels.width(), h = labels.height(), scale = labels.scale();
        Bitmap sheet = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Bitmap enlarged = null;
        try {
            enlarged = Bitmap.createBitmap(w * scale, h * scale, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas canvas = new android.graphics.Canvas(enlarged);
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
            android.graphics.Rect target = new android.graphics.Rect(0, 0, w * scale, h * scale);
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK);
            for (int pass = 0; pass < 2; pass++) {
                sheet.setPixels(labels.patches(rows, pass == 1), 0, w, 0, 0, w, h);
                if (!cubic(sheet, enlarged, null)) canvas.drawBitmap(sheet, null, target, paint);
                if (!readChartWords(tess, enlarged, labels::accept)) break;
                if (!labels.retry()) break;
            }
            labels.merge(found, TessWordDictionary.forModels(new File(root, "tessdata")));
        } finally {
            if (enlarged != null) enlarged.recycle();
            sheet.recycle();
        }

        ChartHeading heading = labels.heading();
        if (heading == null) return;
        Bitmap source = Bitmap.createBitmap(heading.pixels, heading.width, heading.height, Bitmap.Config.ARGB_8888);
        Bitmap line = null;
        try {
            line = Bitmap.createScaledBitmap(source, heading.width * ChartHeading.SCALE,
                    heading.height * ChartHeading.SCALE, true);
            tess.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE);
            readChartWords(tess, line, (text, confidence, l, t, r, b) ->
                    heading.confirm(found, text, confidence, l, t, r, b));
        } finally {
            if (line != null) line.recycle();
            source.recycle();
        }
    }

    private interface ChartWord {
        void accept(String text, float confidence, int l, int t, int r, int b);
    }

    private static boolean readChartWords(TessBaseAPI tess, Bitmap bitmap, ChartWord sink) {
        tess.setImage(bitmap);
        tess.getUTF8Text();
        com.googlecode.tesseract.android.ResultIterator it = tess.getResultIterator();
        if (it == null) return false;
        try {
            it.begin();
            int level = TessBaseAPI.PageIteratorLevel.RIL_WORD;
            do {
                int[] b = it.getBoundingBox(level);
                if (b != null && b.length == 4)
                    sink.accept(it.getUTF8Text(level), it.confidence(level), b[0], b[1], b[2], b[3]);
            } while (it.next(level));
            return true;
        } finally { it.delete(); }
    }

    private static ImageResult result(PhotoWords found, PhotoTransform transform, float[] corners) throws org.json.JSONException {
        StringBuilder clean = new StringBuilder();
        org.json.JSONArray words = new org.json.JSONArray();
        for (java.util.List<PhotoWords.Word> line : found.lines()) {
            if (clean.length() > 0) clean.append('\n');
            boolean first = true;
            for (PhotoWords.Word word : line) {
                if (!first) clean.append(' ');
                first = false;
                clean.append(word.text);
                org.json.JSONArray entry = new org.json.JSONArray().put(word.text);
                for (double coordinate : transform.originalBox(word.box)) entry.put(coordinate);
                words.put(entry);
            }
        }
        org.json.JSONObject layout = new org.json.JSONObject().put("version", 1).put("words", words);
        if (corners != null) {
            org.json.JSONArray values = new org.json.JSONArray();
            for (float v : corners) values.put((double) v);
            layout.put("corners", values);
        }
        return new ImageResult(clean.toString(), layout, corners != null);
    }

    // Read each word in one JNI call. The evidence filter also samples a six-pixel margin.
    private static final class WordPixels implements java.util.function.IntBinaryOperator {
        final Bitmap page;
        final int[] buffer = new int[65536];
        int left, top, width, height;
        WordPixels(Bitmap page) { this.page = page; }
        void select(int[] box) {
            left = Math.max(0, box[0] - 6);
            top = Math.max(0, box[1] - 6);
            width = Math.min(page.getWidth(), box[2] + 6) - left;
            height = Math.min(page.getHeight(), box[3] + 6) - top;
            if (width * height > buffer.length) width = 0;
            else page.getPixels(buffer, 0, width, left, top, width, height);
        }
        public int applyAsInt(int x, int y) {
            return width == 0 ? page.getPixel(x, y) : buffer[(y - top) * width + x - left];
        }
    }

    private static void readWords(TessBaseAPI tess, Bitmap image, Bitmap page, PhotoWords found, int mode, boolean labels) {
        tess.setPageSegMode(mode);
        tess.setImage(image);
        tess.getUTF8Text();
        com.googlecode.tesseract.android.ResultIterator it = tess.getResultIterator();
        if (it == null) return;
        int w = page.getWidth(), h = page.getHeight();
        WordPixels pixels = new WordPixels(page);
        try {
            it.begin();
            int level = TessBaseAPI.PageIteratorLevel.RIL_WORD;
            do {
                String value = it.getUTF8Text(level);
                int[] raw = it.getBoundingBox(level);
                if (value == null || raw == null || raw.length != 4 || raw[0] < 0 || raw[1] < 0 ||
                        raw[2] <= raw[0] || raw[3] <= raw[1] || raw[2] > image.getWidth() || raw[3] > image.getHeight()) continue;
                int[] box = {raw[0] * w / image.getWidth(), raw[1] * h / image.getHeight(),
                        (int) Math.ceil((double) raw[2] * w / image.getWidth()),
                        (int) Math.ceil((double) raw[3] * h / image.getHeight())};
                float confidence = it.confidence(level);
                if (!OcrWordFilter.confident(value, confidence)) continue;
                pixels.select(box);
                if (!OcrWordFilter.keep(value, confidence, w, h, box[0], box[1], box[2], box[3], pixels)) continue;
                if (!ColoredInk.mostlyBlue(w, h, box, pixels)) found.add(value, confidence, box, labels);
            } while (!found.full() && it.next(level));
        } finally { it.delete(); }
    }

    private static int readOrientation(byte[] input) {
        try (ByteArrayInputStream stream = new ByteArrayInputStream(input)) {
            return new ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        } catch (IOException error) {
            return ExifInterface.ORIENTATION_NORMAL;
        }
    }

    static Bitmap orientBitmap(Bitmap bitmap, int orientation) {
        Matrix matrix = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_180: matrix.setRotate(180); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: matrix.setRotate(90); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_90: matrix.setRotate(90); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: matrix.setRotate(270); matrix.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_ROTATE_270: matrix.setRotate(270); break;
            default: return bitmap;
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), matrix, true);
    }

    public static String recognizePdf(Context context, byte[] input) throws Exception { return recognizePdf(context, input, null); }
    public static String recognizePdf(Context context, byte[] input, Progress progress) throws Exception {
        File directory = new File(context.getCacheDir(), "ocr-pdf");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Не удалось подготовить PDF");
        File temporary = File.createTempFile("document-", ".pdf", directory);
        TessBaseAPI tess = null;
        try {
            try (FileOutputStream output = new FileOutputStream(temporary)) { output.write(input); }
            StringBuilder result = new StringBuilder();
            PdfTextLayer.init(context);
            com.tom_roush.pdfbox.pdmodel.PDDocument parsed;
            try { parsed = com.tom_roush.pdfbox.pdmodel.PDDocument.load(temporary); } catch (Exception ignored) { parsed = null; }
            try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(temporary, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer pdf = new PdfRenderer(descriptor);
                 com.tom_roush.pdfbox.pdmodel.PDDocument textPdf = parsed) {
                if (pdf.getPageCount() < 1 || pdf.getPageCount() > 20) throw new IllegalArgumentException("Поддерживаются PDF не более 20 страниц");
                for (int index = 0; index < pdf.getPageCount(); index++) {
                    if (progress != null) progress.onPage(index + 1, pdf.getPageCount());
                    String embedded = ""; boolean external = true;
                    try {
                        if (textPdf == null) throw new IllegalStateException("No PDF text parser");
                        embedded = PdfTextLayer.text(textPdf, index);
                        com.tom_roush.pdfbox.pdmodel.PDResources resources = textPdf.getPage(index).getResources();
                        external = resources != null && resources.getXObjectNames().iterator().hasNext();
                    } catch (Exception ignored) { }
                    if (!external && embedded.codePoints().anyMatch(Character::isLetterOrDigit)) { result.append(embedded).append('\n'); continue; }
                    if (tess == null) { tess = new TessBaseAPI(); if (!tess.init(prepareModels(context).getAbsolutePath(), "rus+eng")) throw new IllegalStateException("Не удалось запустить OCR"); }
                    try (PdfRenderer.Page page = pdf.openPage(index)) {
                        float scale = Math.min(2f, 3000f / Math.max(page.getWidth(), page.getHeight()));
                        int width = Math.max(1, Math.round(page.getWidth() * scale));
                        int height = Math.max(1, Math.round(page.getHeight() * scale));
                        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                        try {
                            bitmap.eraseColor(Color.WHITE);
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            Bitmap prepared = prepareImage(bitmap, 1600);
                            String text;
                            try { recognizeBest(tess, prepared); text = cleanRecognizedText(tess, bitmap, prepared.getWidth(), prepared.getHeight()); } finally { prepared.recycle(); }
                            if (text != null) result.append(text).append('\n');
                        } finally { bitmap.recycle(); }
                    }
                }
            }
            return result.toString();
        } finally { if (tess != null) tess.recycle(); temporary.delete(); }
    }

    private static String cleanRecognizedText(TessBaseAPI tess, Bitmap original, int scanWidth, int scanHeight) {
        StringBuilder text = new StringBuilder();
        com.googlecode.tesseract.android.ResultIterator it = tess.getResultIterator();
        if (it == null) return "";
        try {
            it.begin(); int level = TessBaseAPI.PageIteratorLevel.RIL_WORD;
            do {
                String word = it.getUTF8Text(level);
                if (word == null || word.trim().isEmpty() || !keepWord(word, it.confidence(level))) continue;
                int[] box = it.getBoundingBox(level);
                if (box == null || box.length != 4 || box[0] < 0 || box[1] < 0 || box[2] > scanWidth || box[3] > scanHeight) continue;
                int left = (int) ((long) box[0] * original.getWidth() / scanWidth);
                int top = (int) ((long) box[1] * original.getHeight() / scanHeight);
                int right = (int) Math.ceil((double) box[2] * original.getWidth() / scanWidth);
                int bottom = (int) Math.ceil((double) box[3] * original.getHeight() / scanHeight);
                if (!OcrWordFilter.keep(word, it.confidence(level), original.getWidth(), original.getHeight(), left, top, right, bottom, original::getPixel)) continue;
                if (text.length() > 0) text.append(it.isAtBeginningOf(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE) ? '\n' : ' ');
                text.append(word.trim());
            } while (it.next(level));
            return text.toString();
        } finally { it.delete(); }
    }
    private static boolean keepWord(String word, float confidence) {
        return OcrWordFilter.confident(word, confidence);
    }
    /** Compare the regular scan with an adaptive threshold for uneven illumination. */
    private static String recognizeBest(TessBaseAPI tess, Bitmap input) {
        tess.setImage(input); String original = tess.getUTF8Text(); int originalConfidence = tess.meanConfidence();
        if (originalConfidence >= 80 || input.getWidth() < 50 || input.getHeight() < 50) return original;
        Bitmap binary = null; org.opencv.core.Mat rgba = null, gray = null;
        try {
            if (!org.opencv.android.OpenCVLoader.initLocal()) return original;
            rgba = new org.opencv.core.Mat(); gray = new org.opencv.core.Mat();
            org.opencv.android.Utils.bitmapToMat(input, rgba);
            org.opencv.imgproc.Imgproc.cvtColor(rgba, gray, org.opencv.imgproc.Imgproc.COLOR_RGBA2GRAY);
            org.opencv.imgproc.Imgproc.adaptiveThreshold(gray, gray, 255, org.opencv.imgproc.Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C, org.opencv.imgproc.Imgproc.THRESH_BINARY, 31, 15);
            binary = Bitmap.createBitmap(input.getWidth(), input.getHeight(), Bitmap.Config.ARGB_8888);
            org.opencv.android.Utils.matToBitmap(gray, binary);
            tess.setImage(binary); String alternative = tess.getUTF8Text(); int confidence = tess.meanConfidence();
            int originalLength = original == null ? 0 : original.trim().length();
            int alternativeLength = alternative == null ? 0 : alternative.trim().length();
            if (confidence > originalConfidence + 3 && alternativeLength >= originalLength * 0.8) return alternative;
            tess.setImage(input); return tess.getUTF8Text();
        } catch (RuntimeException | LinkageError ignored) {
            tess.setImage(input); return tess.getUTF8Text();
        } finally { if (rgba != null) rgba.release(); if (gray != null) gray.release(); if (binary != null) binary.recycle(); }
    }
    private static Bitmap prepareImage(Bitmap source, int target) {
        return prepareImage(source, target, false);
    }

    private static Bitmap prepareImage(Bitmap source, int target, boolean sharpen) {
        float scale = Math.min(2f, Math.max(1f, (float) target / Math.max(source.getWidth(), source.getHeight())));
        if (sharpen) {
            double maxScale = Math.sqrt(4_800_000.0 / ((long) source.getWidth() * source.getHeight()));
            scale = Math.min(scale, (float) maxScale);
        }
        Bitmap result = Bitmap.createBitmap(Math.max(1, Math.round(source.getWidth() * scale)), Math.max(1, Math.round(source.getHeight() * scale)), Bitmap.Config.ARGB_8888);
        if (sharpen && scale > 1f && cubic(source, result, null)) return result;
        android.graphics.Canvas canvas = new android.graphics.Canvas(result); canvas.drawColor(Color.WHITE);
        android.graphics.ColorMatrix grayscale = new android.graphics.ColorMatrix(); grayscale.setSaturation(0f);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG); paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(grayscale));
        canvas.drawBitmap(source, null, new android.graphics.Rect(0, 0, result.getWidth(), result.getHeight()), paint);
        return result;
    }

    private static File prepareModels(Context context) throws Exception {
        File root = new File(context.getFilesDir(), "ocr");
        File data = new File(root, "tessdata");
        if (!data.isDirectory() && !data.mkdirs()) throw new IllegalStateException("Не удалось подготовить языковые модели");
        for (String language : new String[]{"rus", "eng"}) {
            File dest = new File(data, language + ".traineddata");
            if (!dest.isFile() || dest.length() == 0) {
                File temp = new File(data, language + ".tmp");
                try (InputStream in = context.getAssets().open("tessdata/" + language + ".traineddata"); FileOutputStream out = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[8192]; int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                }
                if (!temp.renameTo(dest)) { temp.delete(); throw new IllegalStateException("Не удалось сохранить языковые модели"); }
            }
        }
        return root;
    }
}
