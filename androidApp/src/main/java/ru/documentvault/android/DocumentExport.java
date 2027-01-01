package ru.documentvault.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.os.ParcelFileDescriptor;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.Arrays;
import java.util.Locale;

final class DocumentExport {
    enum Format {
        PDF("pdf", "application/pdf"), PNG("png", "image/png"), JPG("jpg", "image/jpeg");
        final String extension, mime;
        Format(String extension, String mime) { this.extension = extension; this.mime = mime; }
    }
    private DocumentExport() { }
    static String filename(String name, Format format) {
        int dot = name.lastIndexOf('.'); String stem = dot > 0 ? name.substring(0, dot) : name;
        return (stem.trim().isEmpty() ? "document" : stem) + "." + format.extension;
    }
    static byte[] convert(Context context, String name, byte[] content, Format format, boolean withOcr, JSONObject layout, int selectedPage) throws Exception {
        if (selectedPage < 1 || selectedPage > 20) throw new IllegalArgumentException("Укажите страницу от 1 до 20.");
        boolean isPdf = name.toLowerCase(Locale.ROOT).endsWith(".pdf");
        if (isPdf && format == Format.PDF && !withOcr) return content.clone();
        File temporary = null; ParcelFileDescriptor descriptor = null; PdfRenderer input = null;
        PdfDocument output = new PdfDocument();
        try {
            if (isPdf) {
                temporary = File.createTempFile("export-", ".pdf", context.getCacheDir());
                try (FileOutputStream file = new FileOutputStream(temporary)) { file.write(content); }
                descriptor = ParcelFileDescriptor.open(temporary, ParcelFileDescriptor.MODE_READ_ONLY); input = new PdfRenderer(descriptor);
            }
            int count = input == null ? 1 : input.getPageCount();
            if (count < 1 || count > 20) throw new IllegalArgumentException("Поддерживаются PDF не более 20 страниц.");
            if (format != Format.PDF && selectedPage > count) throw new IllegalArgumentException("В документе только " + count + " стр.");
            int first = format == Format.PDF ? 0 : selectedPage - 1, last = format == Format.PDF ? count : selectedPage;
            for (int index = first; index < last; index++) {
                Bitmap image;
                if (input == null) image = LocalOcr.decodeImage(content);
                else try (PdfRenderer.Page page = input.openPage(index)) {
                    float scale = Math.min(2f, 2400f / Math.max(page.getWidth(), page.getHeight()));
                    image = Bitmap.createBitmap(Math.max(1, Math.round(page.getWidth() * scale)), Math.max(1, Math.round(page.getHeight() * scale)), Bitmap.Config.ARGB_8888);
                    image.eraseColor(Color.WHITE); page.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                }
                Bitmap rendered = null;
                try {
                    JSONObject positions = null;
                    if (withOcr) {
                        if (input == null && layout != null && layout.optJSONArray("words") != null && layout.optJSONArray("words").length() > 0) positions = layout;
                        else {
                            ByteArrayOutputStream scan = new ByteArrayOutputStream(); image.compress(Bitmap.CompressFormat.PNG, 100, scan);
                            byte[] bytes = scan.toByteArray();
                            try { positions = LocalOcr.recognizeImage(context, bytes, false).layout; }
                            finally { Arrays.fill(bytes, (byte) 0); }
                            if (positions.optJSONArray("words") == null || positions.optJSONArray("words").length() == 0) positions = null;
                        }
                    }
                    if (format == Format.PDF) {
                        rendered = positions == null ? opaque(image) : OcrOverlay.rectify(image, positions);
                        ru.documentvault.ocr.OcrTypography.Layout typography = positions == null ? null : OcrOverlay.plan(positions, rendered.getWidth(), rendered.getHeight());
                        float scale = .48f;
                        int width = typography == null ? rendered.getWidth() : typography.width, height = typography == null ? rendered.getHeight() : typography.height;
                        PdfDocument.Page page = output.startPage(new PdfDocument.PageInfo.Builder(Math.max(1, Math.round(width * scale)), Math.max(1, Math.round(height * scale)), index + 1).create());
                        try {
                            Canvas canvas = page.getCanvas(); canvas.drawColor(Color.WHITE); canvas.scale(scale, scale);
                            canvas.drawBitmap(rendered, 0, 0, new Paint(Paint.FILTER_BITMAP_FLAG));
                            if (typography != null) OcrOverlay.drawOn(canvas, typography);
                        } finally { output.finishPage(page); }
                    } else {
                        rendered = positions == null ? opaque(image) : OcrOverlay.render(image, positions);
                        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                        if (!rendered.compress(format == Format.PNG ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, bytes)) throw new IllegalStateException("Не удалось сохранить изображение.");
                        return bytes.toByteArray();
                    }
                } finally { if (rendered != null) rendered.recycle(); image.recycle(); }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(); output.writeTo(bytes); return bytes.toByteArray();
        } finally {
            output.close();
            if (input != null) input.close();
            if (descriptor != null) descriptor.close();
            if (temporary != null) temporary.delete();
        }
    }
    private static Bitmap opaque(Bitmap source) {
        Bitmap result = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(result); canvas.drawColor(Color.WHITE); canvas.drawBitmap(source, 0, 0, null); return result;
    }
}
