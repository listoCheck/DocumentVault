package ru.documentvault.ocr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Fit OCR to the source photograph. All coordinates are pixels, never viewport units. */
public final class OcrTypography {
    private OcrTypography() { }
    public static final class Bounds {
        public final double x, y, width, height;
        public Bounds(double x, double y, double width, double height) { this.x=x; this.y=y; this.width=width; this.height=height; }
    }
    public interface Metrics { Bounds measure(String text, double fontSize); }
    public static final class Line {
        public final OcrLines.Box source;
        // Vertical coordinates are evaluated at the horizontal midpoint of the line.
        public final double left, top, right, bottom, fontSize, drawX, baseline, rise;
        Line(OcrLines.Box row, double top, double bottom, double size, Bounds ink, double rise) {
            source=row; left=row.left; right=row.right; this.top=top; this.bottom=bottom;
            this.rise=rise; fontSize=size;
            drawX=left-ink.x; baseline=(top+bottom-ink.height)/2-ink.y;
        }
    }
    public static final class Layout {
        public final int width, height;
        public final List<Line> lines;
        private final double typicalSize;
        Layout(int width, int height, List<Line> lines) {
            this.width=width; this.height=height; this.lines=lines;
            List<Double> sizes=new ArrayList<>();
            for (Line line : lines) sizes.add(line.fontSize);
            Collections.sort(sizes);
            typicalSize=sizes.size()>=10 ? sizes.get(sizes.size()/2) : Double.POSITIVE_INFINITY;
        }
        // OCR can mistake a clipped page edge or a piece of a chart for giant letters.
        // Leave the original pixels visible in those regions without altering the stored OCR.
        public boolean keepOriginal(Line line) {
            if (line.fontSize < typicalSize*2.4) return false;
            boolean clipped = line.top-Math.abs(line.rise)/2 < 1 || line.bottom+Math.abs(line.rise)/2 > height-1;
            return clipped || (line.source.text.length()<=2 && line.source.text.chars().allMatch(Character::isLetter));
        }
    }

    // Stored word boxes are axis aligned, even after the recognition pass deskews the photo.
    // Use spans of several neighbouring words to reduce the effect of descenders and punctuation.
    private static double estimateSlope(List<OcrLines.Box> words) {
        List<Double> samples = new ArrayList<>();
        for (int i=0; i+3<words.size(); i++) {
            OcrLines.Box a=words.get(i), b=words.get(i+3);
            boolean adjacent=true;
            for (int j=i; j<i+3; j++) {
                OcrLines.Box prev=words.get(j), next=words.get(j+1);
                double gap=next.left-prev.right, h=Math.max(prev.height(),next.height());
                if (gap < -h*.5 || gap > 2.5*h) { adjacent=false; break; }
            }
            double dx=(b.left+b.right-a.left-a.right)/2;
            if (!adjacent || dx < 3*Math.max(a.height(),b.height())) continue;
            double slope=(b.center()-a.center())/dx;
            if (Math.abs(slope)<=.35) samples.add(slope);
        }
        if (samples.size()<4) return 0;
        Collections.sort(samples);
        double median=samples.get(samples.size()/2);
        int agree=0;
        for (double s : samples) if (Math.abs(s-median)<.035) agree++;
        return agree*3 >= samples.size()*2 && Math.abs(median)>.003 ? median : 0;
    }

    public static Layout arrange(List<OcrLines.Box> input, int width, int height, Metrics metrics) {
        if (width<=0 || height<=0 || (long)width*height>24000000)
            throw new IllegalArgumentException("Изображение слишком большое для наложения текста.");
        List<OcrLines.Box> words=new ArrayList<>();
        for (OcrLines.Box w : input) {
            if (w!=null && w.text!=null && !w.text.trim().isEmpty() && w.left>=0 && w.top>=0 &&
                    w.right<=width && w.bottom<=height && w.left<w.right && w.top<w.bottom) words.add(w);
        }
        double slope=estimateSlope(words);
        if (slope!=0) {
            for (int i=0;i<words.size();i++) {
                OcrLines.Box w=words.get(i);
                double center=w.center()-slope*(w.left+w.right)/2;
                double h=Math.max(w.height()*.35,w.height()-Math.abs(slope)*(w.right-w.left));
                words.set(i,new OcrLines.Box(w.text,w.left,center-h/2,w.right,center+h/2));
            }
        }
        List<OcrLines.Box> rows=OcrLines.group(words);
        List<Line> lines=new ArrayList<>();
        for (OcrLines.Box row : rows) {
            double top=row.top, bottom=row.bottom;
            // Where consecutive rows overlap, divide the shared strip between their centres.
            for (OcrLines.Box other : rows) {
                if (row==other || other.right<=row.left || other.left>=row.right ||
                        other.top>=bottom || other.bottom<=top) continue;
                double split=(row.center()+other.center())/2;
                if (other.center()<row.center()) top=Math.max(top,split);
                if (other.center()>row.center()) bottom=Math.min(bottom,split);
            }
            double span=row.right-row.left;
            double rise=slope*span, offset=slope*(row.left+row.right)/2;
            top=Math.max(Math.abs(rise)/2,top+offset);
            bottom=Math.min(height-Math.abs(rise)/2,bottom+offset);
            if (bottom<=top) continue;
            Bounds ref=metrics.measure(row.text,100);
            if (!(ref.width>0 && ref.height>0)) continue;
            double size=100*Math.min(span/ref.width,(bottom-top)/ref.height);
            Bounds ink=metrics.measure(row.text,size);
            // Mobile text bounds round to whole pixels. Refit once at the actual size.
            if (ink.width>span || ink.height>bottom-top) {
                size*=Math.min(span/ink.width,(bottom-top)/ink.height);
                ink=metrics.measure(row.text,size);
            }
            lines.add(new Line(row,top,bottom,size,ink,rise));
        }
        return new Layout(width,height,lines);
    }
}
