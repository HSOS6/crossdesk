package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PathEffect;
import android.graphics.DashPathEffect;
import android.graphics.RectF;
import android.util.TypedValue;
import android.widget.FrameLayout;

/** Rounded dashed container used by the empty quick-launch area. */
final class DashedPanel extends FrameLayout {
    private final Paint border=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float stroke,radius,inset;
    DashedPanel(Context context){
        super(context);
        float density=context.getResources().getDisplayMetrics().density;
        stroke=1.2f*density;radius=11f*density;inset=stroke/2;
        setWillNotDraw(false);
        border.setStyle(Paint.Style.STROKE);border.setStrokeWidth(stroke);
        border.setColor(0xFFCCD1D5);
        PathEffect dash=new DashPathEffect(new float[]{5f*density,4f*density},0);
        border.setPathEffect(dash);
    }
    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        RectF box=new RectF(inset,inset,getWidth()-inset,getHeight()-inset);
        canvas.drawRoundRect(box,radius,radius,border);
    }
}
