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

/**
 * 远控画面：始终按远端屏幕的原始比例完整显示，不做拉伸或裁切。
 * 触摸坐标换算成远端屏幕的归一化坐标（0~1），与 /input 协议一致；
 * 指针由本机立即绘制，不等网络回包，所以移动时不会有“拖影”滞后。
 */
public final class RemoteScreenView extends View {

    public interface Listener {
        void onPointerDown(float x, float y);

        void onPointerMove(float x, float y);

        void onPointerUp(float x, float y, boolean moved);

        /** 双指上下滑动时滚动对方窗口，dy>0 表示向上滚。 */
        default void onScroll(float dy) { }

        /** 长按约 550ms 触发右键，不移动光标。 */
        default void onRightClick(float x, float y) { }

        /** 触控板模式下的轻点，直接合成一次左键点击。 */
        default void onTap(float x, float y) { }

        /** 双指双击：1x/2x 快速缩放，不占用浮层按钮。 */
        default void onZoomToggleRequest() { }

        /** 画面缩放变化（捏合/按钮/同步），供外置纹理画面同步变换矩阵。 */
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
    /** 外置 TextureView 硬件解码画面模式：本视图透明，不再绘制底色/位图，只负责手势坐标和指针。 */
    private boolean externalVideo;
    private int externalWidth, externalHeight;

    private final Handler longPressHandler = new Handler(Looper.getMainLooper());
    private boolean pressed, longPressFired, scrolling;
    private float longPressX, longPressY;
    private float scrollLastY;
    private static final long LONG_PRESS_MS = 550;

    /** 触控板模式：相对位移移动远端指针，轻点左键、长按右键、双指滚动。 */
    private boolean touchpadMode;
    private boolean dragging;
    private float lastRawX, lastRawY;
    private long lastTapAt;
    private static final float TOUCHPAD_SLOP_DP = 6f;

    /** 多指手势：双指双击缩放。 */
    private int maxPointers;
    private long multiStartAt;
    private float multiStartX, multiStartY;
    private boolean multiMoved;
    private long lastTwoFingerTapAt;
    private boolean suppressNextUp;
    private static final float MULTI_SLOP_DP = 20f;

    /** 画面缩放：双指捏合 1x~4x，双击在 1x/2x 间切换。 */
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

    /** 鼠标箭头按屏幕密度缩放，形状固定，避免每次绘制重新计算路径。 */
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

    /** 长按不动才触发右键；开始拖动或第二根手指落下会取消。 */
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

    /** 画面四周的底色：竖屏内嵌跟设备页深色底板一致，全屏仍用纯黑。 */
    public void setSurfaceColor(int color) {
        surfaceColor = color;
        invalidate();
    }

    /** 切换到外置硬件解码画面：底色和位图都交给下层的 TextureView，本视图保持透明只画鼠标指针。 */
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

    /** 外置画面的原始视频尺寸（不是视图尺寸），用于按原始比例计算黑边和触摸归一化坐标。 */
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
            // 1:1 显示时不启用双线性过滤：少一次采样，文字边缘也更锐利。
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
        // 让箭头整体留在画面内，靠近右/下边缘时指针头仍可见。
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
                    // 双击后按住可以拖拽：第二下按下时立刻按住左键。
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
                    // 第二根手指落下：先松开已经按下的左键，再进入双指滚动。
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
                    // 双指轻点不产生点击；320ms 内再来一次就是双指双击，切换 1x/2x。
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

