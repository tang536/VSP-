package com.vsp.app;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.FrameLayout;

 
                     

                                               
                                       
                          
 
public class RatioFrameLayout extends FrameLayout {

    public RatioFrameLayout(Context context) {
        super(context);
    }

    public RatioFrameLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public RatioFrameLayout(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED || width <= 0) {
            super.onMeasure(widthSpec, heightSpec);
            width = getMeasuredWidth();
        }
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY));
    }
}
