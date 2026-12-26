package com.vsp.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.annotation.NonNull;

 
                    
  
                                           
                                       
                                            
                                              
 
public final class DeviceGlyphView extends View {

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF frame = new RectF();

    private boolean phone;
    private int accent = Color.parseColor("#FFC400");
    private int line = Color.parseColor("#9B9B93");

    public DeviceGlyphView(Context context) {
        this(context, null);
    }

    public DeviceGlyphView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public DeviceGlyphView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        fill.setStyle(Paint.Style.FILL);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

                                        
    public void setDevice(boolean isPhone, String name, String kindText) {
        phone = isPhone;
        invalidate();
    }

    public void setColors(int accentColor, int lineColor, int titleTextColor) {
        accent = accentColor;
        line = lineColor;
        invalidate();
    }

    private void computeFrame() {
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) {
            frame.setEmpty();
            return;
        }
        float pad = dp(2);
        float maxW = Math.max(0, w - pad * 2f);
        float maxH = Math.max(0, h - pad * 2f);
        
        
        float fw = maxW;
        float fh = fw * 9f / 16f;
        if (fh > maxH) {
            fh = maxH;
            fw = fh * 16f / 9f;
        }
        float cx = w / 2f, cy = h / 2f;
        frame.set(cx - fw / 2f, cy - fh / 2f, cx + fw / 2f, cy + fh / 2f);
    }

                                   
    public void getScreenRect(RectF out) {
        if (out == null) return;
        computeFrame();
        if (frame.isEmpty()) {
            out.setEmpty();
            return;
        }
        out.set(frame);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        computeFrame();
        if (frame.isEmpty()) return;

        float radius = dp(14);
        
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xFF141412);
        canvas.drawRoundRect(frame, radius, radius, fill);

        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(dp(1.2f));
        stroke.setColor(Color.argb(90, Color.red(accent), Color.green(accent), Color.blue(accent)));
        canvas.drawRoundRect(frame, radius, radius, stroke);

        
        RectF inner = new RectF(frame);
        inner.inset(dp(8), dp(8));
        stroke.setStrokeWidth(dp(0.8f));
        stroke.setColor(Color.argb(30, Color.red(line), Color.green(line), Color.blue(line)));
        canvas.drawRoundRect(inner, radius - dp(4), radius - dp(4), stroke);

        
        float len = Math.min(dp(26), Math.min(frame.width(), frame.height()) * 0.16f);
        float inset = dp(2);
        float left = frame.left + inset, top = frame.top + inset;
        float right = frame.right - inset, bottom = frame.bottom - inset;
        stroke.setStrokeWidth(dp(3));
        stroke.setColor(accent);

        
        canvas.drawLine(left, top, left + len, top, stroke);
        canvas.drawLine(left, top, left, top + len, stroke);
        
        canvas.drawLine(right - len, top, right, top, stroke);
        canvas.drawLine(right, top, right, top + len, stroke);
        
        canvas.drawLine(left, bottom - len, left, bottom, stroke);
        canvas.drawLine(left, bottom, left + len, bottom, stroke);
        
        canvas.drawLine(right, bottom - len, right, bottom, stroke);
        canvas.drawLine(right - len, bottom, right, bottom, stroke);
    }
}
