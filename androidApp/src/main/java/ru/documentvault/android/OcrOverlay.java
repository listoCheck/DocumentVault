package ru.documentvault.android;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.documentvault.ocr.OcrLines;
import ru.documentvault.ocr.OcrTypography;

/** Replaces OCR word regions with a gray background and fitted text. */
final class OcrOverlay {
    private OcrOverlay() { }
    static String correctedLayout(String originalLayout, String corrected) {
        if (originalLayout == null) return null;
        try {
            JSONObject layout = new JSONObject(originalLayout); JSONArray words = layout.getJSONArray("words");
            String trimmed = corrected.trim(); String[] tokens = trimmed.isEmpty() ? new String[0] : trimmed.split("\\s+");
            int visible = 0; for (int i = 0; i < words.length(); i++) if (!words.getJSONArray(i).optString(0, "").isEmpty()) visible++;
            if (tokens.length != visible) return null;
            int tokenIndex = 0; for (int i = 0; i < words.length(); i++) if (!words.getJSONArray(i).optString(0, "").isEmpty()) words.getJSONArray(i).put(0, tokens[tokenIndex++]);
            return layout.toString();
        } catch (org.json.JSONException error) { return null; }
    }
    static final class Rendered {
        final Bitmap image; final JSONObject layout;
        Rendered(Bitmap image, JSONObject layout) { this.image=image; this.layout=layout; }
    }
    static Bitmap render(Bitmap source, JSONObject layout) throws Exception { return renderResult(source, layout).image; }
    static Rendered renderResult(Bitmap source, JSONObject layout) throws Exception {
        Bitmap base=rectify(source, layout), result=null;
        try {
            OcrTypography.Layout plan=plan(layout, base.getWidth(), base.getHeight());
            result=Bitmap.createBitmap(plan.width, plan.height, Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(result); canvas.drawColor(Color.WHITE); canvas.drawBitmap(base,0,0,null); drawOn(canvas,plan);
            return new Rendered(result, selection(plan));
        } catch (Exception error) { if (result != null) result.recycle(); throw error; }
        finally { base.recycle(); }
    }
    static Bitmap rectify(Bitmap source, JSONObject layout) throws Exception {
        if (layout.optInt("version") != 1) throw new IllegalArgumentException("Неизвестный формат распознавания");
        JSONArray cornersJson = layout.optJSONArray("corners"); float[] corners = null;
        if (cornersJson != null && cornersJson.length() == 8) { corners = new float[8]; for (int i = 0; i < 8; i++) corners[i] = (float) cornersJson.getDouble(i); }
        return corners == null ? source.copy(Bitmap.Config.ARGB_8888, true) : DocumentScan.scan(source, corners).image;
    }
    private static Paint textPaint() {
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG); paint.setColor(Color.BLACK);
        paint.setTypeface(android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)); return paint;
    }
    static OcrTypography.Layout plan(JSONObject layout, int width, int height) throws Exception {
        Paint paint=textPaint();
        return OcrTypography.arrange(boxes(layout,width,height),width,height,(value,size) -> {
            paint.setTextSize((float)size); Rect bounds=new Rect(); paint.getTextBounds(value,0,value.length(),bounds);
            return new OcrTypography.Bounds(bounds.left,bounds.top,bounds.width(),bounds.height());
        });
    }
    static void drawOn(Canvas canvas, OcrTypography.Layout plan) {
        Paint background=new Paint(); background.setColor(Color.rgb(224,226,225)); Paint text=textPaint();
        for (int pass=0; pass<2; pass++) for (OcrTypography.Line line : plan.lines) {
            if (plan.keepOriginal(line)) continue;
            float width=(float)(line.right-line.left), height=(float)(line.bottom-line.top);
            canvas.save();
            try {
                canvas.translate((float)line.left, (float)(line.top-line.rise/2));
                canvas.skew(0, (float)line.rise/width);
                if (pass==0) canvas.drawRect(-2,-3,width+2,height+3,background);
                else {
                    canvas.clipRect(0,0,width,height);
                    text.setTextSize((float)line.fontSize);
                    canvas.drawText(line.source.text,(float)(line.drawX-line.left),(float)(line.baseline-line.top),text);
                }
            } finally { canvas.restore(); }
        }
    }
    static JSONObject selection(OcrTypography.Layout plan) throws Exception {
        JSONArray words=new JSONArray(), sizes=new JSONArray(), baselines=new JSONArray(), rises=new JSONArray();
        for (OcrTypography.Line line : plan.lines) {
            words.put(new JSONArray().put(line.source.text).put(line.left/plan.width).put(line.top/plan.height).put(line.right/plan.width).put(line.bottom/plan.height));
            sizes.put(line.fontSize); baselines.put(line.baseline/plan.height); rises.put(line.rise/plan.height);
        }
        return new JSONObject().put("version",1).put("words",words).put("fontSizes",sizes).put("baselines",baselines).put("rises",rises).put("sourceWidth",plan.width).put("sourceHeight",plan.height).put("canvasWidth",plan.width).put("canvasHeight",plan.height);
    }
    private static java.util.List<OcrLines.Box> boxes(JSONObject layout, int width, int height) throws Exception {
        java.util.List<OcrLines.Box> result = new java.util.ArrayList<>();
        JSONArray words = layout.getJSONArray("words");
        for (int i = 0; i < Math.min(words.length(), 3000); i++) {
            JSONArray word = words.optJSONArray(i); if (word == null || word.length() != 5) continue;
            String value = word.optString(0, "").trim(); if (value.isEmpty()) continue;
            if (value.length()>200) value=value.substring(0,200);
            double l = word.optDouble(1, Double.NaN), t = word.optDouble(2, Double.NaN), r = word.optDouble(3, Double.NaN), b = word.optDouble(4, Double.NaN);
            if (!Double.isFinite(l) || !Double.isFinite(t) || !Double.isFinite(r) || !Double.isFinite(b) || l < 0 || t < 0 || r > 1 || b > 1 || r <= l || b <= t) continue;
            result.add(new OcrLines.Box(value, l * width, t * height, r * width, b * height));
        }
        return result;
    }
    static JSONObject lineLayout(JSONObject original, int width, int height) throws Exception { return selection(plan(original,width,height)); }
}
