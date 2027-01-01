package ru.documentvault.android;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.ByteArrayOutputStream;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class DeviceExportTest {
    private Context context() { return InstrumentationRegistry.getInstrumentation().getTargetContext(); }
    private JSONObject layout() throws Exception { return new JSONObject("{\"version\":1,\"words\":[[\"Номер\",0.1,0.2,0.36,0.4],[\"документа\",0.38,0.2,0.85,0.4]]}"); }
    private byte[] image() {
        Bitmap bitmap = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888); bitmap.eraseColor(Color.WHITE);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG); paint.setColor(Color.BLACK); paint.setTextSize(48);
        new Canvas(bitmap).drawText("DOCUMENT 2030", 80, 140, paint);
        try { ByteArrayOutputStream bytes = new ByteArrayOutputStream(); bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes); return bytes.toByteArray(); }
        finally { bitmap.recycle(); }
    }
    @Test public void pngBecomesPdfWithSelectableCyrillicText() throws Exception {
        byte[] result = DocumentExport.convert(context(), "scan.png", image(), DocumentExport.Format.PDF, true, layout(), 1);
        PdfTextLayer.init(context());
        try (com.tom_roush.pdfbox.pdmodel.PDDocument pdf = com.tom_roush.pdfbox.pdmodel.PDDocument.load(result)) {
            assertEquals(1, pdf.getNumberOfPages());
            String text = new com.tom_roush.pdfbox.text.PDFTextStripper().getText(pdf);
            assertTrue(text, text.contains("Номер документа"));
            assertEquals(384f,pdf.getPage(0).getMediaBox().getWidth(),.01f);
            assertEquals(192f,pdf.getPage(0).getMediaBox().getHeight(),.01f);
        }
    }
    @Test public void exportsRealImagesWithAndWithoutOcr() throws Exception {
        for (DocumentExport.Format format : new DocumentExport.Format[]{DocumentExport.Format.PNG, DocumentExport.Format.JPG}) for (boolean ocr : new boolean[]{false, true}) {
            byte[] bytes = DocumentExport.convert(context(), "scan.png", image(), format, ocr, layout(), 1);
            assertEquals(format == DocumentExport.Format.PNG ? 0x89 : 0xff, bytes[0] & 255);
            Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
            try { assertEquals(800, decoded.getWidth());assertEquals(400, decoded.getHeight()); assertTrue(Color.red(decoded.getPixel(5, 5)) > 240); }
            finally { decoded.recycle(); }
        }
    }
    @Test public void preservesPdfAndExportsSelectedPageAsImage() throws Exception {
        android.graphics.pdf.PdfDocument source = new android.graphics.pdf.PdfDocument();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            source.finishPage(source.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(200, 100, 1).create()));
            source.finishPage(source.startPage(new android.graphics.pdf.PdfDocument.PageInfo.Builder(300, 200, 2).create()));
            source.writeTo(bytes);
        } finally { source.close(); }
        byte[] original = bytes.toByteArray();
        assertArrayEquals(original, DocumentExport.convert(context(), "input.pdf", original, DocumentExport.Format.PDF, false, null, 1));
        byte[] allPages = DocumentExport.convert(context(), "input.pdf", original, DocumentExport.Format.PDF, true, null, 1);
        PdfTextLayer.init(context());
        try (com.tom_roush.pdfbox.pdmodel.PDDocument pdf = com.tom_roush.pdfbox.pdmodel.PDDocument.load(allPages)) { assertEquals(2, pdf.getNumberOfPages()); }
        byte[] png = DocumentExport.convert(context(), "input.pdf", original, DocumentExport.Format.PNG, false, null, 2);
        Bitmap decoded = BitmapFactory.decodeByteArray(png, 0, png.length);
        try { assertEquals(1.5, decoded.getWidth() / (double) decoded.getHeight(), .02); } finally { decoded.recycle(); }
        try { DocumentExport.convert(context(), "input.pdf", original, DocumentExport.Format.PNG, false, null, 3); fail("Missing page must fail"); }
        catch (IllegalArgumentException expected) { }
    }
    @Test public void missingCoordinatesRunLocalOcrBeforeExport() throws Exception {
        byte[] result = DocumentExport.convert(context(), "scan.png", image(), DocumentExport.Format.PDF, true, null, 1);
        PdfTextLayer.init(context());
        try (com.tom_roush.pdfbox.pdmodel.PDDocument pdf = com.tom_roush.pdfbox.pdmodel.PDDocument.load(result)) {
            assertTrue(new com.tom_roush.pdfbox.text.PDFTextStripper().getText(pdf).contains("DOCUMENT"));
        }
    }
}
