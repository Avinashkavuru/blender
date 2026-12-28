package org.blender.blender;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

import com.google.mlkit.vision.digitalink.Ink;

import java.util.ArrayList;
import java.util.List;

/**
 * V11 Spacious High-Contrast Handwriting Surface with CLEAR VISIBLE EDGE BORDER.
 * 100% of the bordered rectangle is active touchable writing space (zero dead zones!).
 * Border glows sky-blue when ready and golden-amber while actively drawing.
 */
public final class BFInkCanvasView extends View {
    public interface StrokeListener {
        void onStrokeStarted();
        void onStrokeFinished(Ink inkSnapshot);
    }

    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cornerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guidePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hintPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF boxRect = new RectF();
    private final List<Path> paths = new ArrayList<>();
    private final List<Ink.Stroke> completedStrokes = new ArrayList<>();

    private final float density;
    private Path currentPath;
    private Ink.Stroke.Builder currentStrokeBuilder;
    private StrokeListener strokeListener;
    private boolean activelyDrawing = false;
    private String hintText = "Handwrite here! (G, S, R, SX1.5, SZ5, Ctrl+R)";

    public BFInkCanvasView(Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;

        bgPaint.setColor(Color.parseColor("#1B2130"));
        bgPaint.setStyle(Paint.Style.FILL);

        borderPaint.setColor(Color.parseColor("#38BDF8"));
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(2.4f * density);

        cornerPaint.setColor(Color.parseColor("#7DD3FC"));
        cornerPaint.setStyle(Paint.Style.STROKE);
        cornerPaint.setStrokeWidth(3.6f * density);
        cornerPaint.setStrokeCap(Paint.Cap.ROUND);

        strokePaint.setColor(Color.parseColor("#FFD54F"));
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(6.8f * density);
        strokePaint.setStrokeCap(Paint.Cap.ROUND);
        strokePaint.setStrokeJoin(Paint.Join.ROUND);

        guidePaint.setColor(Color.parseColor("#2E3A50"));
        guidePaint.setStrokeWidth(1.4f * density);

        hintPaint.setColor(Color.parseColor("#8B99B0"));
        hintPaint.setTextSize(14f * density);
        hintPaint.setTextAlign(Paint.Align.CENTER);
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
        activelyDrawing = false;
        invalidate();
    }

    public boolean hasStrokes() {
        return !completedStrokes.isEmpty() || currentPath != null;
    }

    public Ink getInkSnapshot() {
        if (completedStrokes.isEmpty()) {
            return null;
        }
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
        if (w <= 2f || h <= 2f) return;

        float inset = 2.0f * density;
        float radius = 9.0f * density;
        boxRect.set(inset, inset, w - inset, h - inset);

        // Distinct inner canvas background + crisp bright border showing EXACT active writing bounds!
        canvas.drawRoundRect(boxRect, radius, radius, bgPaint);
        borderPaint.setColor(Color.parseColor(activelyDrawing ? "#FFD54F" : "#38BDF8"));
        canvas.drawRoundRect(boxRect, radius, radius, borderPaint);

        // Subtle high-visibility corner ticks so low-vision users immediately spot the writing edge
        float tick = 14f * density;
        float l = inset + 2f * density;
        float t = inset + 2f * density;
        float r = w - inset - 2f * density;
        float b = h - inset - 2f * density;
        cornerPaint.setColor(Color.parseColor(activelyDrawing ? "#FFE082" : "#7DD3FC"));
        // Top-left & Top-right
        canvas.drawLine(l, t + tick, l, t, cornerPaint);
        canvas.drawLine(l, t, l + tick, t, cornerPaint);
        canvas.drawLine(r - tick, t, r, t, cornerPaint);
        canvas.drawLine(r, t, r, t + tick, cornerPaint);
        // Bottom-left & Bottom-right
        canvas.drawLine(l, b - tick, l, b, cornerPaint);
        canvas.drawLine(l, b, l + tick, b, cornerPaint);
        canvas.drawLine(r - tick, b, r, b, cornerPaint);
        canvas.drawLine(r, b, r, b - tick, cornerPaint);

        // Subtle writing baseline
        canvas.drawLine(w * 0.05f, h * 0.78f, w * 0.95f, h * 0.78f, guidePaint);

        if (paths.isEmpty() && currentPath == null && hintText != null) {
            canvas.drawText(hintText, w * 0.5f, h * 0.53f, hintPaint);
        }
        for (Path p : paths) {
            canvas.drawPath(p, strokePaint);
        }
        if (currentPath != null) {
            canvas.drawPath(currentPath, strokePaint);
        }
    }

    private float clampX(float x) {
        return Math.max(0f, Math.min(x, getWidth()));
    }

    private float clampY(float y) {
        return Math.max(0f, Math.min(y, getHeight()));
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        float x = clampX(event.getX());
        float y = clampY(event.getY());
        long t = event.getEventTime();

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                activelyDrawing = true;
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
                        float hx = clampX(event.getHistoricalX(i));
                        float hy = clampY(event.getHistoricalY(i));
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
                activelyDrawing = false;
                if (currentPath != null && currentStrokeBuilder != null) {
                    currentPath.lineTo(x, y);
                    currentStrokeBuilder.addPoint(Ink.Point.create(x, y, t));
                    paths.add(currentPath);
                    completedStrokes.add(currentStrokeBuilder.build());
                    currentPath = null;
                    currentStrokeBuilder = null;
                    invalidate();
                    if (strokeListener != null) {
                        Ink snap = getInkSnapshot();
                        if (snap != null) {
                            strokeListener.onStrokeFinished(snap);
                        }
                    }
                }
                return true;
        }
        return super.onTouchEvent(event);
    }
}
