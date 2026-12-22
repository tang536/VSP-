package com.vsp.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** 圆形确定进度环：全屏 MP4 转换页使用，颜色跟随应用主题。 */
public class Mp4ProgressRingView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final float strokeWidth;

    private int progress = 0;
    private boolean indeterminate = false;
    private float spin = 0f;
    private int trackColor = 0xFF4A4222;
    private int arcColor = 0xFFFFD54D;
    private boolean spinning = false;

    private final Runnable spinRunnable = new Runnable() {
        @Override
        public void run() {
            if (!spinning || !indeterminate) return;
            spin = (spin + 7f) % 360f;
            invalidate();
            postOnAnimation(this);
        }
    };

    public Mp4ProgressRingView(Context context) {
        this(context, null);
    }

    public Mp4ProgressRingView(Context context, AttributeSet attrs) {
        super(context, attrs);
        strokeWidth = 4.5f * context.getResources().getDisplayMetrics().density;
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(strokeWidth);
        trackPaint.setStrokeCap(Paint.Cap.ROUND);
        arcPaint.setStyle(Paint.Style.STROKE);
        arcPaint.setStrokeWidth(strokeWidth);
        arcPaint.setStrokeCap(Paint.Cap.ROUND);
    }

    public void setColors(int arc, int track) {
        arcColor = arc;
        trackColor = track;
        invalidate();
    }

    public void setProgress(int pct) {
        progress = Math.max(0, Math.min(100, pct));
        setIndeterminate(false);
        invalidate();
    }

    public void setIndeterminate(boolean value) {
        if (indeterminate == value) return;
        indeterminate = value;
        spinning = value;
        removeCallbacks(spinRunnable);
        if (value) {
            spin = -90f;
            postOnAnimation(spinRunnable);
        }
        invalidate();
    }

    @Override
    protected void onDetachedFromWindow() {
        spinning = false;
        removeCallbacks(spinRunnable);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float size = Math.min(getWidth(), getHeight());
        if (size <= 0) return;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = size / 2f - strokeWidth / 2f - 1f;
        oval.set(cx - r, cy - r, cx + r, cy + r);

        trackPaint.setColor(trackColor);
        canvas.drawOval(oval, trackPaint);

        arcPaint.setColor(arcColor);
        if (indeterminate) {
            canvas.drawArc(oval, spin, 95f, false, arcPaint);
        } else if (progress > 0) {
            canvas.drawArc(oval, -90f, 360f * progress / 100f, false, arcPaint);
        }
    }
}