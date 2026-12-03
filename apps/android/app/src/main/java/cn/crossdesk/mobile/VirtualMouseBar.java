package cn.crossdesk.mobile;

import android.annotation.SuppressLint;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

/** Split-touch mouse whose cursor tip is the view's top-left viewport anchor. */
@SuppressLint("ViewConstructor")
final class VirtualMouseBar extends FrameLayout {
    static final int WIDTH_DP=224, HEIGHT_DP=196, COLLAPSED_DP=48;
    interface MovementListener { void move(float dx,float dy); }
    // Compatibility only. The middle button is deliberately NOT a drag handle.
    final FrameLayout dragHandle;
    private static final int LEFT=0,RIGHT=1,WHEEL=2,PAD=3,MIDDLE=4;
    private static final int BODY_X=32,BODY_Y=22;
    // Vertical gap the pointer tip keeps above the bar while docked (RemoteVideoView.applyViewport).
    final int pointerLift;
    private final RemoteMouseInput input;
    private final MobileUi ui;
    private final Face face;
    private final View[] regions=new View[5];
    private final View close,collapsedIcon;
    private MovementListener movementListener;
    private Runnable closeAction,sizeChanged;
    private boolean collapsed;
    private int generation;

    VirtualMouseBar(MobileUi ui,RemoteMouseInput input){
        super(ui.context);this.ui=ui;this.input=input;
        pointerLift=ui.dp(24);
        setMotionEventSplittingEnabled(true);setClipChildren(false);
        setContentDescription(L10n.tr("虚拟鼠标"));
        face=new Face(ui);addAt(face,BODY_X,BODY_Y,154,166);
        region(LEFT,BODY_X,BODY_Y,77,96,"鼠标左键，按住并移动虚拟鼠标拖拽");
        region(RIGHT,BODY_X+77,BODY_Y,77,96,"鼠标右键，按住并移动虚拟鼠标拖拽");
        region(PAD,BODY_X,BODY_Y+96,154,70,"移动整个虚拟鼠标");
        region(WHEEL,BODY_X+55,BODY_Y+11,44,58,"滚轮：上下滑动滚动");
        region(MIDDLE,BODY_X+55,BODY_Y+76,44,40,"鼠标中键，按住，松开释放");
        dragHandle=new FrameLayout(ui.context);dragHandle.setVisibility(GONE);addAt(dragHandle,0,0,0,0);
        close=new View(ui.context);close.setContentDescription(L10n.tr("收起虚拟鼠标"));close.setClickable(true);close.setFocusable(true);
        close.setOnClickListener(v->{setCollapsed(true);if(closeAction!=null)closeAction.run();});addAt(close,190,14,34,40);
        collapsedIcon=new View(ui.context);collapsedIcon.setContentDescription(L10n.tr("展开虚拟鼠标，可拖动"));collapsedIcon.setClickable(true);collapsedIcon.setFocusable(true);
        collapsedIcon.setOnClickListener(v->setCollapsed(false));installCollapsedTouch();addAt(collapsedIcon,0,0,COLLAPSED_DP,COLLAPSED_DP);collapsedIcon.setVisibility(GONE);
        input.didCancel=this::resetTouches;
    }
    /** All movement is screen-pixel delta. Host moves this view, then maps anchor to viewport.
     * When collapsed the host must ONLY reposition the icon, never send remote movement. */
    void setMovementListener(MovementListener listener){movementListener=listener;}
    void setOnSizeChangedListener(Runnable listener){sizeChanged=listener;}
    void onClose(Runnable action){closeAction=action;}
    boolean isCollapsed(){return collapsed;}
    int desiredWidth(){return ui.dp(collapsed?COLLAPSED_DP:WIDTH_DP);}
    int desiredHeight(){return ui.dp(collapsed?COLLAPSED_DP:HEIGHT_DP);}
    float anchorX(){return 0;}
    float anchorY(){return 0;}
    void setCollapsed(boolean value){
        if(collapsed==value)return;
        cancelInput();collapsed=value;
        face.setVisibility(value?GONE:VISIBLE);
        for(View region:regions)region.setVisibility(value?GONE:VISIBLE);
        close.setVisibility(value?GONE:VISIBLE);collapsedIcon.setVisibility(value?VISIBLE:GONE);
        requestLayout();invalidate();if(sizeChanged!=null)sizeChanged.run();
    }
    private void alignAnchor(){if(movementListener!=null)movementListener.move(0,0);}
    private void requestMovement(float dx,float dy){
        if(Float.isFinite(dx)&&Float.isFinite(dy)&&(dx!=0||dy!=0)&&movementListener!=null)movementListener.move(dx,dy);
    }
    private void addAt(View view,int x,int y,int width,int height){
        LayoutParams p=new LayoutParams(ui.dp(width),ui.dp(height),Gravity.TOP|Gravity.LEFT);p.leftMargin=ui.dp(x);p.topMargin=ui.dp(y);addView(view,p);
    }
    @SuppressLint("ClickableViewAccessibility")
    private void region(int kind,int x,int y,int width,int height,String label){
        View target=new View(ui.context){
            @Override public boolean dispatchTouchEvent(MotionEvent event){
                if(event.getActionMasked()==MotionEvent.ACTION_DOWN&&!insideBody(getLeft()+event.getX(),getTop()+event.getY()))return false;
                return super.dispatchTouchEvent(event);
            }
        };regions[kind]=target;target.setContentDescription(L10n.tr(label));target.setClickable(true);target.setFocusable(true);
        target.setOnClickListener(v->{
            if(collapsed)return;
            alignAnchor();
            if(kind==LEFT||kind==RIGHT){input.virtualButton(kind==LEFT,true);input.virtualButton(kind==LEFT,false);}
            else if(kind==MIDDLE){input.virtualMiddle(true);input.virtualMiddle(false);}
        });
        if(kind==WHEEL)target.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);info.setScrollable(true);
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);
                info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
            }
            @Override public boolean performAccessibilityAction(View host,int action,android.os.Bundle args){
                if(!collapsed&&(action==android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD||action==android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)){alignAnchor();input.widgetScroll(action==android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD?-1:1);return true;}
                return super.performAccessibilityAction(host,action,args);
            }
        });
        target.setOnTouchListener(new View.OnTouchListener(){
            int pointer=-1,startedGeneration;float lastX,lastY,remainder;
            @Override public boolean onTouch(View v,MotionEvent event){
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){
                    if(collapsed)return false;
                    pointer=event.getPointerId(0);startedGeneration=generation;lastX=event.getRawX();lastY=event.getRawY();remainder=0;
                    face.active[kind]=true;face.invalidate();
                    if(kind!=PAD)alignAnchor();
                    if(kind==LEFT||kind==RIGHT)input.virtualButton(kind==LEFT,true);
                    else if(kind==MIDDLE)input.virtualMiddle(true);
                    return true;
                }
                if(startedGeneration!=generation||pointer<0)return true;
                if(action==MotionEvent.ACTION_MOVE){
                    int p=event.findPointerIndex(pointer);if(p<0)return true;
                    // Screen coordinates stay stable when another finger moves the whole view.
                    float px=event.getRawX()+event.getX(p)-event.getX(),py=event.getRawY()+event.getY(p)-event.getY();
                    float dx=px-lastX,dy=py-lastY;lastX=px;lastY=py;
                    if(kind==PAD||kind==LEFT||kind==RIGHT)requestMovement(dx,dy);
                    else if(kind==WHEEL){
                        remainder+=dy;float step=Math.max(1,ui.dp(10));int ticks=(int)(remainder/step);
                        for(int i=0;i<Math.min(Math.abs(ticks),32);i++)input.widgetScroll(ticks>0?-1:1);
                        remainder-=ticks*step;
                    }
                    // MIDDLE owns down/up only, never movement or a panel drag.
                }
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||(action==MotionEvent.ACTION_POINTER_UP&&event.getPointerId(event.getActionIndex())==pointer)){
                    if(kind==LEFT||kind==RIGHT)input.virtualButton(kind==LEFT,false);
                    else if(kind==MIDDLE)input.virtualMiddle(false);
                    pointer=-1;remainder=0;face.active[kind]=false;face.invalidate();
                }
                return true;
            }
        });addAt(target,x,y,width,height);
    }
    @SuppressLint("ClickableViewAccessibility")
    private void installCollapsedTouch(){
        collapsedIcon.setOnTouchListener(new View.OnTouchListener(){
            int pointer=-1,startedGeneration;float lastX,lastY,startX,startY;boolean dragged;
            final int slop=ViewConfiguration.get(ui.context).getScaledTouchSlop();
            @Override public boolean onTouch(View v,MotionEvent event){
                int action=event.getActionMasked();
                if(action==MotionEvent.ACTION_DOWN){
                    pointer=event.getPointerId(0);startedGeneration=generation;lastX=startX=event.getRawX();lastY=startY=event.getRawY();dragged=false;return true;
                }
                if(pointer<0||startedGeneration!=generation)return true;
                int p=event.findPointerIndex(pointer);
                if(action==MotionEvent.ACTION_MOVE&&p>=0){
                    float x=event.getRawX()+event.getX(p)-event.getX(),y=event.getRawY()+event.getY(p)-event.getY();
                    if(!dragged&&Math.hypot(x-startX,y-startY)>slop)dragged=true;
                    if(dragged){requestMovement(x-lastX,y-lastY);lastX=x;lastY=y;}
                }
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||(action==MotionEvent.ACTION_POINTER_UP&&event.getPointerId(event.getActionIndex())==pointer)){
                    boolean click=action==MotionEvent.ACTION_UP&&!dragged;
                    pointer=-1;if(click)v.performClick();
                }
                return true;
            }
        });
    }
    void cancelInput(){input.releaseAll();}
    private void resetTouches(){generation++;for(int i=0;i<face.active.length;i++)face.active[i]=false;face.invalidate();}
    private static final class Face extends View {
        final boolean[] active=new boolean[5];
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outline=new Path();
        Face(MobileUi ui){super(ui.context);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        private void stroke(Canvas c,RectF rect,float radius){paint.setStyle(Paint.Style.STROKE);paint.setColor(0xFF979D9E);paint.setStrokeWidth(2.5f);c.drawRoundRect(rect,radius,radius,paint);}
        private void line(Canvas c,float x1,float y1,float x2,float y2){c.drawLine(x1,y1,x2,y2,paint);}
        @Override protected void onDraw(Canvas c){
            super.onDraw(c);c.save();c.scale(getWidth()/154f,getHeight()/166f);
            RectF shell=new RectF(1.5f,1.5f,152.5f,164.5f);outline.reset();outline.addRoundRect(shell,55,55,Path.Direction.CW);
            paint.setStyle(Paint.Style.FILL);paint.setColor(0xE6DBEAFE);c.drawPath(outline,paint);
            c.save();c.clipPath(outline);paint.setColor(0xFFB4D3FA);
            if(active[LEFT])c.drawRect(0,0,77,96,paint);if(active[RIGHT])c.drawRect(77,0,154,96,paint);if(active[PAD])c.drawRect(0,96,154,166,paint);c.restore();
            stroke(c,shell,55);line(c,77,2,77,96);line(c,2,96,152,96);
            RectF wheel=new RectF(59,16,95,65),middle=new RectF(59,78,95,115);
            paint.setStyle(Paint.Style.FILL);paint.setColor(active[WHEEL]?0xFFB4D3FA:0xFFDBEAFE);c.drawRoundRect(wheel,11,11,paint);stroke(c,wheel,11);
            paint.setStyle(Paint.Style.FILL);paint.setColor(0xFF929A9F);Path triangle=new Path();triangle.moveTo(77,28);triangle.lineTo(72,35);triangle.lineTo(82,35);triangle.close();c.drawPath(triangle,paint);triangle.reset();triangle.moveTo(77,53);triangle.lineTo(72,46);triangle.lineTo(82,46);triangle.close();c.drawPath(triangle,paint);
            paint.setColor(active[MIDDLE]?0xFFB4D3FA:0xFFDBEAFE);c.drawRoundRect(middle,10,10,paint);stroke(c,middle,10);paint.setStrokeCap(Paint.Cap.ROUND);line(c,70,91,84,91);line(c,70,103,84,103);c.restore();
        }
    }
    private boolean insideBody(float px,float py){
        float scaleX=ui.dp(154)/154f,scaleY=ui.dp(166)/166f;
        float bx=(px-ui.dp(BODY_X))/scaleX-1.5f,by=(py-ui.dp(BODY_Y))/scaleY-1.5f,w=151,h=163,r=55;
        if(bx<0||by<0||bx>w||by>h)return false;
        float cx=Math.max(r,Math.min(w-r,bx)),cy=Math.max(r,Math.min(h-r,by));return Math.hypot(bx-cx,by-cy)<=r;
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        if(event.getActionMasked()==MotionEvent.ACTION_DOWN&&!collapsed){
            float x=event.getX(),y=event.getY();
            boolean onClose=x>=close.getLeft()&&x<=close.getRight()&&y>=close.getTop()&&y<=close.getBottom();
            if(!onClose&&!insideBody(event.getX(),event.getY()))return false;
        }
        return super.dispatchTouchEvent(event);
    }
    @Override protected void dispatchDraw(Canvas c){
        super.dispatchDraw(c);c.save();
        c.scale(desiredWidth()/(float)(collapsed?COLLAPSED_DP:WIDTH_DP),desiredHeight()/(float)(collapsed?COLLAPSED_DP:HEIGHT_DP));
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        if(collapsed){
            p.setColor(0xDFDBEAFE);c.drawRoundRect(new RectF(1,1,47,47),14,14,p);
            p.setColor(0xFF737D86);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2);c.drawRoundRect(new RectF(14,8,34,40),10,10,p);c.drawLine(24,9,24,24,p);c.drawLine(15,24,33,24,p);
        }else{
            // The tip at (0,0) is fixed to the view, not a free cursor inside a panel.
            Path cursor=new Path();cursor.moveTo(0,0);cursor.lineTo(0,23);cursor.lineTo(6,17);cursor.lineTo(11,27);cursor.lineTo(16,24);cursor.lineTo(11,15);cursor.lineTo(20,15);cursor.close();
            p.setColor(0xFFFFFFFF);c.drawPath(cursor,p);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.4f);p.setColor(0xFF747B85);c.drawPath(cursor,p);
            p.setStyle(Paint.Style.FILL);p.setColor(0xB34B5968);c.drawCircle(207,32,17,p);p.setColor(0xFFFFFFFF);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(2.3f);p.setStrokeCap(Paint.Cap.ROUND);c.drawLine(201,26,213,38,p);c.drawLine(213,26,201,38,p);
        }
        c.restore();
    }
    @Override protected void onDetachedFromWindow(){cancelInput();super.onDetachedFromWindow();}
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(!focused)cancelInput();}
}
