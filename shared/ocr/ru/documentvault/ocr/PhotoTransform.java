package ru.documentvault.ocr;

/** Centered rotation with a white margin. Map OCR boxes back to the original (or rectified) page. */
public final class PhotoTransform {
    public final int width, height;
    public final double angle, scale;
    private final int originalWidth, originalHeight;

    public PhotoTransform(int w, int h, double skewDegrees) {
        originalWidth = w;
        originalHeight = h;
        angle = -skewDegrees;
        double c = Math.abs(Math.cos(Math.toRadians(angle))), s = Math.abs(Math.sin(Math.toRadians(angle)));
        double rotatedWidth = w * c + h * s, rotatedHeight = h * c + w * s;
        scale = Math.min(1, 3000 / Math.max(rotatedWidth, rotatedHeight));
        width = Math.min(3000, (int) Math.ceil(rotatedWidth * scale));
        height = Math.min(3000, (int) Math.ceil(rotatedHeight * scale));
    }

    public double[] originalBox(int[] box) {
        double c = Math.cos(Math.toRadians(angle)) / scale, s = Math.sin(Math.toRadians(angle)) / scale;
        double x = (box[0] + box[2] - width) * .5, y = (box[1] + box[3] - height) * .5;
        double cx = (x * c + y * s) / originalWidth + .5, cy = (y * c - x * s) / originalHeight + .5;
        double dx = (box[2] - box[0]) * .5, dy = (box[3] - box[1]) * .5;
        double rx = (dx * Math.abs(c) + dy * Math.abs(s)) / originalWidth;
        double ry = (dy * Math.abs(c) + dx * Math.abs(s)) / originalHeight;
        return new double[]{clamp(cx - rx), clamp(cy - ry), clamp(cx + rx), clamp(cy + ry)};
    }
    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }
}
