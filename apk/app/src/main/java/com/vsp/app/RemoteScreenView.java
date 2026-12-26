package com.vsp.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;

 
                                 
                                        
                                   
 
public final class RemoteScreenView extends View {

    public interface Listener {
        void onPointerDown(float x, float y);

        void onPointerMove(float x, float y);

        void onPointerUp(float x, float y, boolean moved);

                                    
        default void onScroll(float dy) { }

                                
        default void onRightClick(float x, float y) { }

                                
        default void onTap(float x, float y) { }

                                   
        default void onZoomToggleRequest() { }

                                          
        default void onZoomChanged() { }
    }

    private final Paint framePaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
    private final Paint cursorFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint cursorStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path cursorPath = new Path();
    private final RectF drawRect = new RectF();
    private final float density;

    private Bitmap frame;
    private Listener listener;
    private boolean cursorVisible;
    private float cursorX = 0.5f, cursorY = 0.5f;
    private float downX, downY;
    private boolean moved;
    private int surfaceColor = Color.BLACK;
                                                          
    private boolean externalVideo;
    private int externalWidth, externalHeight;

    private final Handler longPressHandler = new Handler(Looper.getMainLooper());
    private boolean pressed, longPressFired, scrolling;
    private float longPressX, longPressY;
    private float scrollLastY;
    private static final long LONG_PRESS_MS = 550;

                                       
    private boolean touchpadMode;
    private boolean dragging;
    private float lastRawX, lastRawY;
    private long lastTapAt;
    private static final float TOUCHPAD_SLOP_DP = 6f;

                   
    private int maxPointers;
    private long multiStartAt;
    private float multiStartX, multiStartY;
    private boolean multiMoved;
    private long lastTwoFingerTapAt;
    private boolean suppressNextUp;
    private static final float MULTI_SLOP_DP = 20f;

                                     
    private float viewScale = 1f;
    private float zoomFocusX, zoomFocusY;
    private float scaleStart = 1f;
    private boolean pinching;
    private final ScaleGestureDetector scaleDetector;

    public RemoteScreenView(Context context) {
        this(context, null);
    }

    public RemoteScreenView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RemoteScreenView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        cursorFill.setColor(Color.WHITE);
        cursorFill.setStyle(Paint.Style.FILL);
        cursorStroke.setColor(0xCC000000);
        cursorStroke.setStyle(Paint.Style.STROKE);
        cursorStroke.setStrokeWidth(Math.max(1f, density));
        setFocusable(true);
        setClickable(true);
        buildCursorPath();
        scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                scaleStart = viewScale;
                zoomFocusX = detector.getFocusX();
                zoomFocusY = detector.getFocusY();
                return true;
            }
            @Override public boolean onScale(ScaleGestureDetector detector) {
                float target = Math.max(1f, Math.min(4f, scaleStart * detector.getScaleFactor()));
                if (Math.abs(target - viewScale) > 0.01f) {
                    if (Math.abs(target - scaleStart) > 0.04f) pinching = true;
                    viewScale = target;
                    invalidate();
                    notifyZoomChanged();
                }
                return true;
            }
        });
    }

    public float getZoomLevel() { return viewScale; }

    public float getZoomFocusX() { return zoomFocusX; }

    public float getZoomFocusY() { return zoomFocusY; }

    private void notifyZoomChanged() {
        Listener l = listener;
        if (l != null) {
            try { l.onZoomChanged(); } catch (Throwable ignored) { }
        }
    }

    public void setZoomLevel(float scale) {
        if (drawRect.isEmpty()) updateDrawRect();
        setZoomLevel(scale, drawRect.centerX(), drawRect.centerY());
    }

    public void setZoomLevel(float scale, float focusX, float focusY) {
        viewScale = Math.max(1f, Math.min(4f, scale));
        zoomFocusX = focusX;
        zoomFocusY = focusY;
        if (viewScale <= 1.01f) {
            viewScale = 1f;
            if (!drawRect.isEmpty()) {
                zoomFocusX = drawRect.centerX();
                zoomFocusY = drawRect.centerY();
            }
        }
        invalidate();
        notifyZoomChanged();
    }

                                     
    private void buildCursorPath() {
        float s = Math.max(12f, 17f * density) / 17f;
        cursorPath.reset();
        cursorPath.moveTo(0, 0);
        cursorPath.lineTo(0, 17 * s);
        cursorPath.lineTo(4.3f * s, 13.2f * s);
        cursorPath.lineTo(7.1f * s, 20.5f * s);
        cursorPath.lineTo(10.2f * s, 19.1f * s);
        cursorPath.lineTo(7.3f * s, 12.4f * s);
        cursorPath.lineTo(12.2f * s, 12.4f * s);
        cursorPath.close();
    }

                                 
    private void scheduleLongPress() {
        longPressHandler.removeCallbacksAndMessages(null);
        longPressHandler.postDelayed(() -> {
            if (!pressed || moved || scrolling || longPressFired || listener == null) return;
            longPressFired = true;
            listener.onRightClick(longPressX, longPressY);
        }, LONG_PRESS_MS);
    }

    private void cancelLongPressTimer() {
        longPressHandler.removeCallbacksAndMessages(null);
    }

    private float averageY(MotionEvent e) {
        float sum = 0f;
        for (int i = 0; i < e.getPointerCount(); i++) sum += e.getY(i);
        return sum / Math.max(1, e.getPointerCount());
    }

    private float averageX(MotionEvent e) {
        float sum = 0f;
        for (int i = 0; i < e.getPointerCount(); i++) sum += e.getX(i);
        return sum / Math.max(1, e.getPointerCount());
    }

    private void resetMultiGesture() {
        maxPointers = 0;
        multiMoved = false;
        suppressNextUp = false;
    }

    public void setFrame(Bitmap bmp) {
        frame = bmp;
        invalidate();
    }

                                     
    public void setSurfaceColor(int color) {
        surfaceColor = color;
        invalidate();
    }

                                                         
    public void setExternalVideo(boolean enabled) {
        if (externalVideo == enabled) {
            if (enabled) invalidate();
            return;
        }
        externalVideo = enabled;
        if (!enabled) {
            externalWidth = 0;
            externalHeight = 0;
        }
        invalidate();
    }

                                               
    public void setVideoSize(int width, int height) {
        externalWidth = Math.max(0, width);
        externalHeight = Math.max(0, height);
        invalidate();
    }

    public void setTouchpadMode(boolean enabled) {
        touchpadMode = enabled;
    }

    public void setListener(Listener l) {
        listener = l;
    }

    public void setCursorVisible(boolean visible) {
        cursorVisible = visible;
        invalidate();
    }

    public void resetCursor() {
        cursorX = 0.5f;
        cursorY = 0.5f;
        invalidate();
    }

    private void updateDrawRect() {
        if (getWidth() <= 0 || getHeight() <= 0) {
            drawRect.setEmpty();
            return;
        }
        int srcW, srcH;
        if (externalVideo) {
            srcW = externalWidth;
            srcH = externalHeight;
        } else {
            if (frame == null || frame.isRecycled()) {
                drawRect.setEmpty();
                return;
            }
            srcW = frame.getWidth();
            srcH = frame.getHeight();
        }
        if (srcW <= 0 || srcH <= 0) {
            drawRect.setEmpty();
            return;
        }
        float vw = getWidth(), vh = getHeight();
        float scale = Math.min(vw / srcW, vh / srcH);
        float w = srcW * scale, h = srcH * scale;
        drawRect.set((vw - w) / 2f, (vh - h) / 2f, (vw + w) / 2f, (vh + h) / 2f);
        if (!externalVideo) {
            
            framePaint.setFilterBitmap(Math.abs(scale - 1f) > 0.001f);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!externalVideo) {
            canvas.drawColor(surfaceColor);
            if (frame == null || frame.isRecycled()) return;
        }
        updateDrawRect();
        if (drawRect.isEmpty()) return;
        if (!externalVideo) {
            canvas.save();
            canvas.clipRect(drawRect);
            if (viewScale > 1.001f) canvas.scale(viewScale, viewScale, zoomFocusX, zoomFocusY);
            canvas.drawBitmap(frame, null, drawRect, framePaint);
            if (!cursorVisible) {
                canvas.restore();
                return;
            }
        } else {
            if (!cursorVisible) return;
            canvas.save();
            canvas.clipRect(drawRect);
            if (viewScale > 1.001f) canvas.scale(viewScale, viewScale, zoomFocusX, zoomFocusY);
        }

        float cx = drawRect.left + cursorX * drawRect.width();
        float cy = drawRect.top + cursorY * drawRect.height();
        
        float maxX = Math.max(drawRect.left, drawRect.right - 13 * density);
        float maxY = Math.max(drawRect.top, drawRect.bottom - 21 * density);
        cx = Math.max(drawRect.left, Math.min(cx, maxX));
        cy = Math.max(drawRect.top, Math.min(cy, maxY));
        canvas.save();
        canvas.translate(cx, cy);
        canvas.drawPath(cursorPath, cursorFill);
        canvas.drawPath(cursorPath, cursorStroke);
        canvas.restore();
        canvas.restore();
    }

    private float normalizeX(float viewX) {
        float sx = zoomFocusX + (viewX - zoomFocusX) / Math.max(0.01f, viewScale);
        return Math.max(0f, Math.min(1f, (sx - drawRect.left) / Math.max(1f, drawRect.width())));
    }

    private float normalizeY(float viewY) {
        float sy = zoomFocusY + (viewY - zoomFocusY) / Math.max(0.01f, viewScale);
        return Math.max(0f, Math.min(1f, (sy - drawRect.top) / Math.max(1f, drawRect.height())));
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (listener == null) return false;
        if (!externalVideo && frame == null) return false;
        if (drawRect.isEmpty()) updateDrawRect();
        if (drawRect.isEmpty()) return false;

        if (e.getPointerCount() >= 2) scaleDetector.onTouchEvent(e);
        if (pinching) {
            cancelLongPressTimer();
            pressed = false;
            if (e.getActionMasked() == MotionEvent.ACTION_UP
                    || e.getActionMasked() == MotionEvent.ACTION_CANCEL) pinching = false;
            return true;
        }

        float x = normalizeX(e.getX());
        float y = normalizeY(e.getY());
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                longPressFired = false;
                scrolling = false;
                dragging = false;
                maxPointers = 1;
                multiMoved = false;
                suppressNextUp = false;
                downX = x;
                downY = y;
                longPressX = x;
                longPressY = y;
                moved = false;
                cursorVisible = true;
                invalidate();
                if (touchpadMode) {
                    lastRawX = e.getX();
                    lastRawY = e.getY();
                    longPressX = cursorX;
                    longPressY = cursorY;
                    
                    if (SystemClock.uptimeMillis() - lastTapAt < 320) {
                        dragging = true;
                        listener.onPointerDown(cursorX, cursorY);
                    } else {
                        scheduleLongPress();
                    }
                    return true;
                }
                cursorX = x;
                cursorY = y;
                listener.onPointerDown(x, y);
                scheduleLongPress();
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                cancelLongPressTimer();
                maxPointers = Math.max(maxPointers, e.getPointerCount());
                if (e.getPointerCount() >= 2) {
                    multiStartAt = SystemClock.uptimeMillis();
                    multiStartX = averageX(e);
                    multiStartY = averageY(e);
                    multiMoved = false;
                }
                if (!scrolling) {
                    
                    scrolling = true;
                    scrollLastY = averageY(e);
                    if (dragging) {
                        dragging = false;
                        listener.onPointerUp(cursorX, cursorY, true);
                    } else if (!touchpadMode) {
                        listener.onPointerUp(cursorX, cursorY, true);
                    }
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (e.getPointerCount() >= 2 && !multiMoved) {
                    float avgX = averageX(e), avgY = averageY(e);
                    if (Math.hypot(avgX - multiStartX, avgY - multiStartY) > MULTI_SLOP_DP * density) {
                        multiMoved = true;
                    }
                }
                if (scrolling || e.getPointerCount() >= 2) {
                    if (!scrolling) {
                        scrolling = true;
                        scrollLastY = averageY(e);
                        if (dragging) {
                            dragging = false;
                            listener.onPointerUp(cursorX, cursorY, true);
                        } else if (!touchpadMode) {
                            listener.onPointerUp(cursorX, cursorY, true);
                        }
                    }
                    float avgY = averageY(e);
                    float dy = (scrollLastY - avgY) / Math.max(1f, drawRect.height() * viewScale);
                    scrollLastY = avgY;
                    if (Math.abs(dy) > 0.0005f) listener.onScroll(dy);
                    return true;
                }
                if (touchpadMode) {
                    float rawDx = e.getX() - lastRawX;
                    float rawDy = e.getY() - lastRawY;
                    lastRawX = e.getX();
                    lastRawY = e.getY();
                    float dx = rawDx / Math.max(1f, drawRect.width() * viewScale);
                    float dy = rawDy / Math.max(1f, drawRect.height() * viewScale);
                    cursorX = Math.max(0f, Math.min(1f, cursorX + dx));
                    cursorY = Math.max(0f, Math.min(1f, cursorY + dy));
                    if (!moved && Math.hypot(rawDx, rawDy) > TOUCHPAD_SLOP_DP * density) {
                        moved = true;
                        cancelLongPressTimer();
                    }
                    if (moved || dragging) listener.onPointerMove(cursorX, cursorY);
                    invalidate();
                    return true;
                }
                if (Math.abs(x - downX) > 0.012f || Math.abs(y - downY) > 0.012f) {
                    if (!moved) cancelLongPressTimer();
                    moved = true;
                }
                cursorX = x;
                cursorY = y;
                invalidate();
                listener.onPointerMove(x, y);
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                long multiDuration = SystemClock.uptimeMillis() - multiStartAt;
                if (maxPointers == 2 && !multiMoved && multiDuration < 320) {
                    
                    suppressNextUp = true;
                    long now = SystemClock.uptimeMillis();
                    if (now - lastTwoFingerTapAt < 360) {
                        listener.onZoomToggleRequest();
                        lastTwoFingerTapAt = 0;
                    } else {
                        lastTwoFingerTapAt = now;
                    }
                }
                return true;

            case MotionEvent.ACTION_UP:
                if (suppressNextUp) {
                    resetMultiGesture();
                    return true;
                }
                cancelLongPressTimer();
                pressed = false;
                if (longPressFired) {
                    longPressFired = false;
                    performClick();
                    return true;
                }
                if (scrolling) {
                    scrolling = false;
                    performClick();
                    return true;
                }
                if (touchpadMode) {
                    if (dragging) {
                        dragging = false;
                        listener.onPointerUp(cursorX, cursorY, true);
                    } else if (!moved) {
                        listener.onTap(cursorX, cursorY);
                        lastTapAt = SystemClock.uptimeMillis();
                    }
                    performClick();
                    return true;
                }
                cursorX = x;
                cursorY = y;
                invalidate();
                listener.onPointerUp(x, y, moved);
                performClick();
                return true;

            case MotionEvent.ACTION_CANCEL:
                cancelLongPressTimer();
                pressed = false;
                scrolling = false;
                longPressFired = false;
                resetMultiGesture();
                if (dragging) {
                    dragging = false;
                    listener.onPointerUp(cursorX, cursorY, true);
                }
                if (touchpadMode) {
                    performClick();
                    return true;
                }
                cursorX = x;
                cursorY = y;
                invalidate();
                listener.onPointerUp(x, y, true);
                return true;

            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelLongPressTimer();
        super.onDetachedFromWindow();
    }
}

