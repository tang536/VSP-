package com.vsp.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

 
               
  
                                         
                                         
                               
 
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
