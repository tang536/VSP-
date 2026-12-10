package com.vsp.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

/**
 * 16:9 远控画面容器。
 *
 * <p>竖屏内嵌远控时，画面区域不再铺满整页再上下留黑，而是像目标检测工作台的
 * 摄像头区域一样保持 16:9：宽度跟随设备页，高度按 9/16 计算并居中。
 * 这样画面本身没有黑边，红色 X 也可以彻底拿掉。</p>
 */
public class SixteenNineFrameLayout extends FrameLayout {

    public SixteenNineFrameLayout(Context context) {
        super(context);
    }

    public SixteenNineFrameLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public SixteenNineFrameLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED || width <= 0) {
            super.onMeasure(widthSpec, heightSpec);
            width = getMeasuredWidth();
        }
        int height = Math.round(width * 9f / 16f);
        int available = MeasureSpec.getSize(heightSpec);
        if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED && height > available) {
            height = available;
        }
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }
}
