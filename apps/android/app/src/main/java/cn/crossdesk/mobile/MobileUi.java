package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

/**
 * Design tokens and primitives shared by every CrossDesk mobile screen.
 *
 * One system: three grounds, three ink levels, two lines, a single accent and
 * four radii. Screens compose these primitives instead of hard-coding colours,
 * so the whole app moves together.
 */
final class MobileUi {
    // ---- grounds ---------------------------------------------------------
    static final int BACKGROUND=0xFFEFF4F7;
    static final int CARD=0xFFFFFFFF;
    static final int SUNKEN=0xFFF1F2F5;
    // ---- ink -------------------------------------------------------------
    static final int INK=0xFF111318;
    static final int SECONDARY=0xFF6B7280;
    static final int TERTIARY=0xFFA8AEB8;
    static final int INVERSE=0xFFFFFFFF;
    // ---- lines -----------------------------------------------------------
    static final int LINE=0xFFE7EAEE;
    static final int LINE_STRONG=0xFFDDE1E7;
    // ---- accent: the only filled colour in the app -----------------------
    static final int BLUE=0xFF2F6BFF;
    static final int BLUE_PRESS=0xFF2456D8;
    static final int BLUE_WASH=0x142F6BFF;
    // ---- status ----------------------------------------------------------
    static final int GREEN=0xFF16A34A;
    static final int RED=0xFFE5484D;
    static final int AMBER=0xFFB45309;
    // Pale washes for status pills: the tint at 10% over a white card.
    static final int WARN_WASH=0x1AB45309, DANGER_WASH=0x1AE5484D, SUCCESS_WASH=0x1A16A34A;
    // ---- radii -----------------------------------------------------------
    // Reference cards use ~24px radius at 1080w (≈9dp); keep controls slightly rounder.
    static final int RADIUS_CARD=9, RADIUS_TILE=8, RADIUS_CONTROL=10,
            SETTINGS_CARD_RADIUS=9, SEGMENT_HEIGHT=34, SEGMENT_INSET=2;
    // ---- control metrics -------------------------------------------------
    static final int TOUCH=48, ROW=50, FIELD=48, BUTTON=46, TAB=56;
    final Context context;
    private final float scale;
    MobileUi(Context context) { this(context,1f); }
    MobileUi(Context context,float scale) { this.context=context;this.scale=scale; }
    int dp(float value) { return Math.round(value*scale*context.getResources().getDisplayMetrics().density); }
    GradientDrawable background(int color,int radius) {
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(dp(radius));return shape;
    }
    GradientDrawable outlined(int fill,int stroke,int radius) {
        GradientDrawable shape=background(fill,radius);
        shape.setStroke(Math.max(1,dp(.75f)),stroke);return shape;
    }
    void card(View view,int radius) {
        GradientDrawable shape=background(CARD,radius);view.setBackground(shape);view.setClipToOutline(true);
    }
    void sunken(View view,int radius) {
        GradientDrawable shape=background(SUNKEN,radius);view.setBackground(shape);view.setClipToOutline(true);
    }
    FrameLayout shadowCard(View content,int radius) {
        card(content,radius);
        FrameLayout wrapper=new FrameLayout(context);
        wrapper.setClipChildren(false);wrapper.setClipToPadding(false);
        wrapper.addView(content,new FrameLayout.LayoutParams(-1,-2));
        return wrapper;
    }
    LinearLayout column() { LinearLayout v=new LinearLayout(context);v.setOrientation(LinearLayout.VERTICAL);return v; }
    LinearLayout pageColumn(int maxWidth) {
        LinearLayout v=new LinearLayout(context){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                if(maxWidth>0&&MeasureSpec.getSize(widthSpec)>dp(maxWidth))
                    widthSpec=MeasureSpec.makeMeasureSpec(dp(maxWidth),MeasureSpec.EXACTLY);
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        v.setOrientation(LinearLayout.VERTICAL);return v;
    }
    LinearLayout row() { LinearLayout v=new LinearLayout(context);v.setGravity(Gravity.CENTER_VERTICAL);return v; }
    TextView text(String title,int size,boolean bold) {
        TextView v=new TextView(context);v.setText(title);v.setTextSize(size*scale);v.setTextColor(INK);v.setIncludeFontPadding(false);
        if(bold)v.setTypeface(null,Typeface.BOLD);
        else v.setTypeface(Typeface.create("sans-serif",Typeface.NORMAL));
        return v;
    }
    /** Screen title: 28sp, tight tracking, the one heavy text on a page. */
    TextView pageTitle(String title) {
        TextView v=text(title,28,true);v.setLetterSpacing(-.02f);return v;
    }
    /** Group heading inside a page: 15sp, quiet. */
    TextView sectionLabel(String title) {
        TextView v=text(title,15,false);v.setTextColor(SECONDARY);return v;
    }
    /** List row title. */
    TextView rowTitle(String title) {
        TextView v=text(title,17,true);v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return v;
    }
    /** Secondary line under a row title. */
    TextView detail(String title) {
        TextView v=text(title,13,false);v.setTextColor(SECONDARY);return v;
    }
    /** Quiet capsule label, e.g. "在线设备 2". */
    TextView pill(String title,int fill,int color) {
        TextView v=text(title,13,false);v.setTextColor(color);v.setGravity(Gravity.CENTER);
        v.setSingleLine();v.setPadding(dp(12),0,dp(12),0);v.setBackground(background(fill,99));return v;
    }
    TextView action(String title,int color,Runnable click) {
        TextView v=text(title,16,true);v.setGravity(Gravity.CENTER);v.setTextColor(color);
        v.setMinHeight(dp(TOUCH));v.setClickable(true);v.setFocusable(true);v.setOnClickListener(ignored->click.run());
        v.setAccessibilityDelegate(new View.AccessibilityDelegate(){@Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName("android.widget.Button");}});
        return v;
    }
    /** Filled accent button. Callers set width/height. */
    TextView primary(String title,Runnable click) {
        TextView v=action(title,INVERSE,click);
        v.setTextSize(16);v.setMaxLines(2);v.setAutoSizeTextTypeUniformWithConfiguration(12,16,1,android.util.TypedValue.COMPLEX_UNIT_SP);
        v.setBackground(background(BLUE,RADIUS_CONTROL));return v;
    }
    /** Quiet outlined button for the second action on a screen. */
    TextView secondary(String title,Runnable click) {
        TextView v=action(title,INK,click);
        v.setTextSize(15);v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        v.setBackground(outlined(SUNKEN,LINE_STRONG,RADIUS_CONTROL));return v;
    }
    View iconButton(String icon,String label,Runnable click) {
        FrameLayout box=new FrameLayout(context);box.setBackground(background(0x00000000,12));
        Icon glyph=new Icon(context,icon,INK);FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(dp(22),dp(22),Gravity.CENTER);box.addView(glyph,p);
        box.setContentDescription(label);box.setClickable(true);box.setFocusable(true);box.setOnClickListener(v->click.run());return box;
    }
    Icon icon(String name,int color) { return new Icon(context,name,color); }
    /** Real vector icon (Material Design Icons, Apache-2.0); the Canvas set below is legacy. */
    ImageView glyph(String name,int color) {
        ImageView view=new ImageView(context);
        view.setImageResource(iconRes(name));
        view.setColorFilter(color);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }
    static int iconRes(String name) {
        switch (name) {
            case "apps": return R.drawable.ic_device_apps;
            case "windows": return R.drawable.ic_device_windows;
            case "devices": return R.drawable.ic_tab_devices;
            case "assist": return R.drawable.ic_tab_assist;
            case "cloud": return R.drawable.ic_tab_cloud;
            case "person": return R.drawable.ic_person;
            case "transfer": return R.drawable.ic_device_transfer;
            case "restart": return R.drawable.ic_device_restart;
            case "power": return R.drawable.ic_device_power;
            case "terminal": return R.drawable.ic_device_terminal;
            case "image": return R.drawable.ic_device_image;
            case "receive": return R.drawable.ic_device_receive;
            case "video": return R.drawable.ic_device_video;
            case "wake": return R.drawable.ic_device_wake;
            case "drag": return R.drawable.ic_device_drag;
            case "more_vertical": return R.drawable.ic_device_more;
            case "refresh": return R.drawable.ic_refresh;
            case "chevron": return R.drawable.ic_chevron;
            case "chevron_up": return R.drawable.ic_chevron_up;
            case "plus": return R.drawable.ic_plus;
            case "trash": return R.drawable.ic_delete;
            case "shield": return R.drawable.ic_shield;
            case "info": return R.drawable.ic_info;
            case "logout": return R.drawable.ic_logout;
            case "envelope": return R.drawable.ic_bell;
            case "settings": return R.drawable.ic_settings;
            case "display": return R.drawable.ic_monitor;
            case "history": return R.drawable.ic_history;
            case "close": return R.drawable.ic_close;
            default: return R.drawable.ic_monitor;
        }
    }

    void gap(LinearLayout parent,int height){parent.addView(new View(context),new LinearLayout.LayoutParams(1,dp(height)));}
    View hairline(){View line=new View(context);line.setBackgroundColor(LINE);return line;}
    void divider(LinearLayout parent){parent.addView(hairline(),new LinearLayout.LayoutParams(-1,Math.max(1,dp(.6f))));}
    LinearLayout.LayoutParams size(int width,int height){return new LinearLayout.LayoutParams(width<0?width:dp(width),height<0?height:dp(height));}
    @android.annotation.SuppressLint("ViewConstructor") // Programmatic icon primitive, not inflated from XML.
    static final class Icon extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG); private String name;
        Icon(Context context,String name,int color){super(context);this.name=name;paint.setColor(color);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        void setName(String value){if(name.equals(value))return;name=value;invalidate();}
        void tint(int color){paint.setColor(color);invalidate();}
        @Override protected void onDraw(Canvas c){
            c.save();c.scale(getWidth()/24f,getHeight()/24f);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.7f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
            switch(name){
                case "settings":
                    Path gear=new Path();
                    float[] toothAngles={-17,-10,10,17};
                    for(int tooth=0;tooth<8;tooth++){
                        for(int corner=0;corner<4;corner++){
                            double angle=Math.toRadians(tooth*45-90+toothAngles[corner]);
                            float radius=corner==0||corner==3?7.5f:10f;
                            float x=12+radius*(float)Math.cos(angle),y=12+radius*(float)Math.sin(angle);
                            if(tooth==0&&corner==0)gear.moveTo(x,y);else gear.lineTo(x,y);
                        }
                    }
                    gear.close();c.drawPath(gear,paint);c.drawCircle(12,12,3.2f,paint);break;
                case "envelope":
                    c.drawRoundRect(2,5,22,19,2,2,paint);path(c,3,6,12,13,21,6);break;
                case "history":
                    c.drawArc(4,4,21,21,215,315,false,paint);path(c,3,4,3,10,9,10);path(c,12,7,12,13,16,15);break;
                case "person":
                    c.drawCircle(12,7.6f,3.7f,paint);
                    Path shoulders=new Path();shoulders.moveTo(4.5f,20.4f);
                    shoulders.cubicTo(4.5f,15.8f,8,13.9f,12,13.9f);
                    shoulders.cubicTo(16,13.9f,19.5f,15.8f,19.5f,20.4f);c.drawPath(shoulders,paint);break;
                case "devices":c.drawRoundRect(2,4,15,12,2,2,paint);c.drawRoundRect(9,10,22,20,2,2,paint);break;
                case "assist":c.drawRoundRect(2,4,18,16,2,2,paint);path(c,10,17,10,21);path(c,6,21,14,21);path(c,14,11,22,15,18,17,19,21);break;
                case "plus":path(c,12,5,12,19);path(c,5,12,19,12);break;
                case "trash":path(c,4,7,20,7);path(c,9.5f,7,9.5f,4,14.5f,4,14.5f,7);path(c,6,7,7,20,17,20,18,7);path(c,10.5f,11,10.5f,17);path(c,13.5f,11,13.5f,17);break;
                case "shield":{
                    Path shield=new Path();shield.moveTo(12,3);shield.lineTo(20,6);shield.lineTo(20,12);
                    shield.cubicTo(20,16.6f,16.8f,19.4f,12,21);shield.cubicTo(7.2f,19.4f,4,16.6f,4,12);
                    shield.lineTo(4,6);shield.close();c.drawPath(shield,paint);break;}
                case "info":c.drawCircle(12,12,9,paint);path(c,12,11,12,17);c.drawPoint(12,7.6f,paint);break;
                case "logout":path(c,15,4,6,4,6,20,15,20);path(c,11,12,21,12);path(c,17,8,21,12,17,16);break;
                case "check":path(c,5,13,10,18,19,6);break;
                case "chevron":path(c,9,5,16,12,9,19);break;
                case "dot":c.drawCircle(12,12,4,paint);break;
                case "back":path(c,15,4,7,12,15,20);break;
                case "refresh":c.drawArc(4,4,20,20,35,310,false,paint);path(c,20,3,20,9,14,9);break;
                case "close":path(c,6,6,18,18);path(c,18,6,6,18);break;
                case "arrow":path(c,4,12,20,12);path(c,14,6,20,12,14,18);break;
                case "keyboard_hide":
                    c.drawRoundRect(2,2,22,16,2,2,paint);for(int y=6;y<=9;y+=3)for(int x=6;x<=18;x+=4)c.drawPoint(x,y,paint);c.drawLine(7,13,17,13,paint);path(c,7,20,12,23,17,20);break;
                case "gamepad":
                    path(c,2,16,4,7,7,5,17,5,20,7,22,16,20,19,17,18,14,15,10,15,7,18,4,19,2,16);
                    path(c,6,10,10,10);path(c,8,8,8,12);c.drawPoint(15,11,paint);c.drawPoint(18,9,paint);break;
                case "keyboard":
                    c.drawRoundRect(2,5,22,19,3,3,paint);for(int y=9;y<=12;y+=3)for(int x=6;x<=18;x+=4)c.drawPoint(x,y,paint);c.drawLine(7,16,17,16,paint);break;
                case "chat":c.drawCircle(12,12,9,paint);c.drawCircle(8.5f,12,1.3f,paint);c.drawCircle(12,12,1.3f,paint);c.drawCircle(15.5f,12,1.3f,paint);path(c,8,19,6,23,12,20);break;
                case "display":c.drawRoundRect(2,3,22,17,2,2,paint);path(c,12,17,12,21);path(c,7,21,17,21);break;
                case "monitor_eye":
                    paint.setStrokeWidth(2);
                    c.drawRoundRect(2,3,22,17,2,2,paint);
                    path(c,12,17,12,21);
                    path(c,8,21,16,21);
                    Path eye = new Path();
                    eye.setFillType(Path.FillType.EVEN_ODD);
                    eye.moveTo(5,10);
                    eye.quadTo(12,2,19,10);
                    eye.quadTo(12,18,5,10);
                    eye.close();
                    eye.addCircle(12,10,2.3f,Path.Direction.CCW);
                    eye.addCircle(12,10,1,Path.Direction.CW);
                    paint.setStyle(Paint.Style.FILL);
                    c.drawPath(eye,paint);
                    break;
                case "sliders":
                    for(int y=6;y<=18;y+=6){c.drawLine(3,y,21,y,paint);c.drawCircle(y==12?15:8,y,2,paint);}break;
                case "audio":path(c,3,9,7,9,12,4,12,20,7,15,3,15,3,9);c.drawArc(10,5,21,19,-65,130,false,paint);break;
                case "mouse":c.drawRoundRect(5,2,19,22,7,7,paint);path(c,12,3,12,10);break;
                case "folder":path(c,2,19,2,5,9,5,12,8,22,8,22,19,2,19);break;
                case "restart":c.drawArc(4,4,20,20,38,300,false,paint);path(c,3,4,3,10,9,10);break;
                case "terminal":c.drawRoundRect(2,4,22,20,3,3,paint);path(c,6,9,9,12,6,15);path(c,12,15,18,15);break;
                case "port":c.drawRoundRect(3,5,9,19,3,3,paint);c.drawRoundRect(15,5,21,19,3,3,paint);path(c,9,12,15,12);path(c,12,9,15,12,12,15);break;
                case "video":c.drawRoundRect(3,5,21,19,3,3,paint);Path play=new Path();play.moveTo(10,8);play.lineTo(16,12);play.lineTo(10,16);play.close();c.drawPath(play,paint);break;
                case "wake":c.drawRoundRect(3,5,17,19,3,3,paint);c.drawArc(17,6,23,14,-70,140,false,paint);path(c,18,15,21,15);break;
                case "apps":c.drawRoundRect(3,3,10,10,1,1,paint);c.drawRoundRect(14,3,21,10,1,1,paint);c.drawRoundRect(3,14,10,21,1,1,paint);c.drawRoundRect(14,14,21,21,1,1,paint);break;
                case "more_vertical":c.drawCircle(12,5,1.7f,paint);c.drawCircle(12,12,1.7f,paint);c.drawCircle(12,19,1.7f,paint);break;
                case "drag":for(int y=7;y<=17;y+=5)for(int x=7;x<=17;x+=5)c.drawCircle(x,y,1.2f,paint);break;
                case "chart":path(c,3,3,3,21,22,21);path(c,7,17,7,13);path(c,12,17,12,8);path(c,18,17,18,4);break;
                case "lock":c.drawRoundRect(5,10,19,22,2,2,paint);c.drawArc(8,2,16,15,180,180,false,paint);c.drawPoint(12,16,paint);break;
                case "key":
                    paint.setStyle(Paint.Style.FILL);c.drawCircle(7,8,5,paint);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(4);path(c,10,11,19,20);path(c,15,16,18,13);path(c,18,19,21,16);
                    paint.setStyle(Paint.Style.FILL);int keyColor=paint.getColor();paint.setColor(Color.WHITE);c.drawCircle(6,7,1.5f,paint);paint.setColor(keyColor);break;
                case "unlock":c.drawRoundRect(5,10,19,22,2,2,paint);c.drawArc(8,2,16,15,180,150,false,paint);c.drawPoint(12,16,paint);break;
                case "clipboard":c.drawRoundRect(4,4,20,22,2,2,paint);c.drawRoundRect(8,2,16,7,2,2,paint);break;
                case "eye":path(c,2,12,6,7,12,5,18,7,22,12,18,17,12,19,6,17,2,12);c.drawCircle(12,12,3,paint);break;
                case "eye_off":
                    Path hiddenEye=new Path();
                    hiddenEye.moveTo(10,5);hiddenEye.cubicTo(15,4,19,8,22,12);
                    hiddenEye.quadTo(20.4f,14.7f,18,17);
                    hiddenEye.moveTo(6,6);hiddenEye.quadTo(3.5f,8.5f,2,12);
                    hiddenEye.cubicTo(7,20,13,21,18,17);
                    hiddenEye.moveTo(10,10);hiddenEye.cubicTo(8,13,11,16,14,14);
                    c.drawPath(hiddenEye,paint);path(c,3,3,21,21);break;
                default:c.drawCircle(12,12,9,paint);path(c,12,10,12,17);c.drawPoint(12,6,paint);
            }c.restore();
        }
        private void path(Canvas c,float... values){Path p=new Path();p.moveTo(values[0],values[1]);for(int i=2;i<values.length;i+=2)p.lineTo(values[i],values[i+1]);c.drawPath(p,paint);}
    }
}
