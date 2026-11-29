package com.vsp.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/**
 * 已连接设备示意图：电脑画显示器，手机画手机。
 * 纯本地绘制，不依赖图片资源，深色/浅色主题都能跟随。
 */
public final class DeviceGlyphView extends View {

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF body = new RectF();
    private final RectF screen = new RectF();
    private final Path path = new Path();

    private boolean phone;
    private String label = "";
    private String sub = "";
    private int accent = Color.parseColor("#f97316");
    private int line = Color.parseColor("#8b909a");
    private int titleColor = Color.parseColor("#e8eaed");

    public DeviceGlyphView(Context context) {
        this(context, null);
    }

    public DeviceGlyphView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public DeviceGlyphView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(2.2f));
        stroke.setStrokeCap(Paint.Cap.ROUND);
        fill.setStyle(Paint.Style.FILL);
        text.setTextAlign(Paint.Align.CENTER);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    public void setDevice(boolean isPhone, String name, String kindText) {
        phone = isPhone;
        label = name == null ? "" : name;
        sub = kindText == null ? "" : kindText;
        invalidate();
    }

    public void setColors(int accentColor, int lineColor, int titleTextColor) {
        accent = accentColor;
        line = lineColor;
        titleColor = titleTextColor;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 示意图占上半部分，文字在下方
        float labelArea = dp(58);
        float areaW = w;
        float areaH = Math.max(dp(80), h - labelArea);
        float cx = w / 2f;
        float cy = areaH / 2f;

        float unit = Math.min(areaW * 0.62f, areaH * 0.86f);
        if (phone) drawPhone(canvas, cx, cy, unit);
        else drawMonitor(canvas, cx, cy, unit);

        text.setColor(titleColor);
        text.setTextSize(dp(15));
        text.setFakeBoldText(true);
        canvas.drawText(label, cx, areaH + dp(22), text);

        text.setColor(line);
        text.setTextSize(dp(11));
        text.setFakeBoldText(false);
        canvas.drawText(sub, cx, areaH + dp(40), text);
    }

    private void drawMonitor(Canvas canvas, float cx, float cy, float unit) {
        float sw = unit;
        float sh = unit * 0.60f;
        float left = cx - sw / 2f;
        float top = cy - sh / 2f - unit * 0.06f;
        body.set(left, top, left + sw, top + sh);

        fill.setColor(Color.argb(18, Color.red(accent), Color.green(accent), Color.blue(accent)));
        fill.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(body, dp(10), dp(10), fill);

        stroke.setColor(accent);
        canvas.drawRoundRect(body, dp(10), dp(10), stroke);

        // 屏幕内高光
        screen.set(body.left + dp(10), body.top + dp(10), body.right - dp(10), body.bottom - dp(10));
        stroke.setColor(Color.argb(90, Color.red(line), Color.green(line), Color.blue(line)));
        stroke.setStrokeWidth(dp(1.4f));
        canvas.drawRoundRect(screen, dp(4), dp(4), stroke);
        stroke.setStrokeWidth(dp(2.2f));

        // 支架与底座
        float standTop = body.bottom;
        float standBottom = body.bottom + unit * 0.10f;
        float standW = sw * 0.10f;
        stroke.setColor(line);
        canvas.drawLine(cx, standTop, cx, standBottom, stroke);
        float baseW = sw * 0.34f;
        canvas.drawLine(cx - baseW / 2f, standBottom, cx + baseW / 2f, standBottom, stroke);
    }

    private void drawPhone(Canvas canvas, float cx, float cy, float unit) {
        float pw = unit * 0.44f;
        float ph = unit * 0.86f;
        float left = cx - pw / 2f;
        float top = cy - ph / 2f;
        body.set(left, top, left + pw, top + ph);

        fill.setColor(Color.argb(18, Color.red(accent), Color.green(accent), Color.blue(accent)));
        fill.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(body, dp(16), dp(16), fill);

        stroke.setColor(accent);
        canvas.drawRoundRect(body, dp(16), dp(16), stroke);

        // 屏幕
        screen.set(body.left + dp(8), body.top + dp(12), body.right - dp(8), body.bottom - dp(12));
        stroke.setColor(Color.argb(90, Color.red(line), Color.green(line), Color.blue(line)));
        stroke.setStrokeWidth(dp(1.4f));
        canvas.drawRoundRect(screen, dp(10), dp(10), stroke);
        stroke.setStrokeWidth(dp(2.2f));

        // 刘海
        float notchW = pw * 0.34f;
        float notchH = dp(6);
        RectF notch = new RectF(cx - notchW / 2f, body.top + dp(5), cx + notchW / 2f, body.top + dp(5) + notchH);
        fill.setColor(line);
        fill.setStyle(Paint.Style.FILL);
        canvas.drawRoundRect(notch, notchH / 2f, notchH / 2f, fill);

        // 底部指示条
        float barW = pw * 0.30f;
        float barY = body.bottom - dp(6);
        stroke.setColor(line);
        canvas.drawLine(cx - barW / 2f, barY, cx + barW / 2f, barY, stroke);
    }
}
