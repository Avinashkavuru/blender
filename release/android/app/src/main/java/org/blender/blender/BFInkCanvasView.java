package org.blender.blender;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

import com.google.mlkit.vision.digitalink.Ink;

import java.util.ArrayList;
import java.util.List;

/**
 * Smooth, high-contrast handwriting surface that records Google ML Kit Ink strokes.
 * Designed for low-vision visibility (thick golden-yellow ink on deep charcoal).
 */
public final class BFInkCanvasView extends View {
    public interface StrokeListener {
        void onStrokeStarted();
        void onStrokeFinished(Ink inkSnapshot);
    }

    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<Path> paths = new ArrayList<>();
    private final List<Ink.Stroke> completedStrokes = new ArrayList<>();

    private Path currentPath;
    private Ink.Stroke.Builder currentStrokeBuilder;
    private StrokeListener strokeListener;
    private String hintText = "Write shortcuts: G, S, R, SX1.5, RZ45, Ctrl+R...";

    public BFInkCanvasView(Context context) {
        super(context);
        float d = context.getResources().getDisplayMetrics().density;

        strokePaint.setColor(Color.parseColor("#FFD54F"));
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(7.5f * d);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        guidePaint.setColor(Color.parseColor("#3A4252"));
        guidePaint.setStrokeWidth(1.5f * d);

        hintPaint.setColor(Color.parseColor("#7D889B"));
        hintPaint.setTextSize(15f * d);
        hintPaint.setTextAlign(Paint.Align.CENTER);

        setBackgroundColor(Color.parseColor("#161920"));
    }

    public void setStrokeListener(StrokeListener listener) {
        this.strokeListener = listener;
    }

    public void setHintText(String text) {
        this.hintText = text;
        invalidate();
    }

    public void clearInk() {
        paths.clear();
        completedStrokes.clear();
        currentPath = null;
        currentStrokeBuilder = null;
        invalidate();
    }

    public boolean hasStrokes() {
        return !completedStrokes.isEmpty();
    }

    private Ink buildInk() {
        Ink.Builder b = Ink.builder();
        for (Ink.Stroke s : completedStrokes) {
            b.addStroke(s);
        }
        return b.build();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        // Subtle baseline guide
        canvas.drawLine(w * 0.06f, h * 0.78f, w * 0.94f, h * 0.78f, guidePaint);
        if (paths.isEmpty() && currentPath == null && hintText != null) {
            canvas.drawText(hintText, w * 0.5f, h * 0.52f, hintPaint);
        }
        for (Path p : paths) {
            canvas.drawPath(p, strokePaint);
        }
        if (currentPath != null) {
            canvas.drawPath(currentPath, strokePaint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = event.getX();
        float y = event.getY();
        long t = event.getEventTime();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                currentPath = new Path();
                currentPath.moveTo(x, y);
                currentStrokeBuilder = Ink.Stroke.builder();
                currentStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                if (strokeListener != null) {
                    strokeListener.onStrokeStarted();
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE:
                if (currentPath != null && currentStrokeBuilder != null) {
                    int hist = event.getHistorySize();
                    for (int i = 0; i < hist; i++) {
                        float hx = event.getHistoricalX(i);
                        float hy = event.getHistoricalY(i);
                        long ht = event.getHistoricalEventTime(i);
                        currentPath.lineTo(hx, hy);
                        currentStrokeBuilder.addPoint(Ink.Point.create(hx, hy, ht));
                    }
                    currentPath.lineTo(x, y);
                    currentStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                    invalidate();
                }
                return true;

            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (currentPath != null && currentStrokeBuilder != null) {
                    currentPath.lineTo(x, y);
                    currentStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                    paths.add(currentPath);
                    completedStrokes.add(currentStrokeBuilder.build());
                    currentPath = null;
                    currentStrokeBuilder = null;
                    invalidate();
                    if (strokeListener != null) {
                        strokeListener.onStrokeFinished(buildInk());
                    }
                }
                return true;
        }
        return super.onTouchEvent(event);
    }
}
