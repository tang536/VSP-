package com.vsp.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.View;

 
                                     
                                    
 
public final class DownloadProgressView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final float density;

    private int progress = 0;
    private boolean paused = false;

    public DownloadProgressView(Context context) {
        this(context, null);
    }

    public DownloadProgressView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public DownloadProgressView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(Math.max(1.5f, 2.2f * density));
        trackPaint.setColor(0x33000000);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(Math.max(1.5f, 2.2f * density));
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setColor(0xFF1C1C1A);
        textPaint.setColor(0xFF1C1C1A);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.DEFAULT_BOLD);
        textPaint.setTextSize(8.8f * density);
    }

    public void setProgress(int value) {
        int next = Math.max(0, Math.min(100, value));
        if (next == progress) return;
        progress = next;
        invalidate();
    }

    public int getProgress() {
        return progress;
    }

                                  
    public void setPaused(boolean value) {
        if (paused == value) return;
        paused = value;
        invalidate();
    }

    public boolean isPaused() {
        return paused;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float stroke = Math.max(1.5f, 2.2f * density);
        float radius = Math.min(getWidth(), getHeight()) / 2f - stroke;
        if (radius <= 0) return;
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius);
        canvas.drawCircle(cx, cy, radius, trackPaint);
        if (progress > 0) {
            canvas.drawArc(oval, -90f, 360f * progress / 100f, false, arcPaint);
        }
        
        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float baseline = cy - (fm.ascent + fm.descent) / 2f;
        canvas.drawText(paused ? "▶" : progress + "%", cx, baseline, textPaint);
    }
}
