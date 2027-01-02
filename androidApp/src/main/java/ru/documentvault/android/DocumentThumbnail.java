package ru.documentvault.android;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.ByteArrayOutputStream;
import android.util.Base64;

final class DocumentThumbnail {
    private static final int EDGE = 112;
    static String create(String name, byte[] bytes) {
        Bitmap source = null, small = null;
        try {
            if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
                try (com.tom_roush.pdfbox.pdmodel.PDDocument pdf = com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes)) {
                    com.tom_roush.pdfbox.pdmodel.common.PDRectangle box = pdf.getPage(0).getCropBox();
                    source = new com.tom_roush.pdfbox.rendering.PDFRenderer(pdf).renderImage(0, EDGE / Math.max(box.getWidth(), box.getHeight()));
                }
            } else {
                BitmapFactory.Options opts = new BitmapFactory.Options();
                opts.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                opts.inJustDecodeBounds = false;
                opts.inSampleSize = Math.max(1, Math.max(opts.outWidth, opts.outHeight) / EDGE);
                source = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
                if (source != null) {
                    Bitmap oriented = LocalOcr.orientBitmap(source, LocalOcr.readOrientation(bytes));
                    if (source != oriented) source.recycle();
                    source = oriented;
                }
            }
            if (source == null) return "";
            double factor = (double)EDGE / Math.max(source.getWidth(), source.getHeight());
            small = Bitmap.createScaledBitmap(source, Math.max(1, (int)(source.getWidth()*factor)),
                Math.max(1, (int)(source.getHeight()*factor)), true);
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 77, buffer);
            return Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP);
        } catch (Exception ignored) { return ""; }
        finally {
            if (small != null && small != source) small.recycle();
            if (source != null) source.recycle();
        }
    }

    static Bitmap decode(String value) {
        if (value == null || value.isEmpty() || value.length() > 32768) return null;
        try {
            byte[] data = Base64.decode(value, Base64.NO_WRAP);
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, opts);
            if (opts.outWidth > EDGE || opts.outHeight > EDGE) return null;
            return BitmapFactory.decodeByteArray(data, 0, data.length);
        } catch (IllegalArgumentException ignored) { return null; }
    }
}
