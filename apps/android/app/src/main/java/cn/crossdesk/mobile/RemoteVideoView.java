package cn.crossdesk.mobile;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;

@android.annotation.SuppressLint("ViewConstructor") // Constructed only with a live session, never from XML.
final class RemoteVideoView extends FrameLayout implements SurfaceHolder.Callback {
    private final SurfaceView video;
    private int streamFrameRate = 30;
    private final Cursor cursor;
    /** Narrow input/render boundary; test Views can run without loading the native client. */
    interface InputSession {
        void surface(android.view.Surface surface);
        boolean supportsNativeTouch();
        boolean supportsRelativeMouse();
        void relativePointer(int dx,int dy,int flag,int wheel);
        void pointer(float x,float y,int flag,int wheel);
        boolean viewOnly();
        boolean isViewOnly();
        void touch(float[] points);
        boolean touchFrame(int display,boolean cancel,org.json.JSONArray contacts);
        default boolean touchFrame(int display,boolean cancel,org.json.JSONArray contacts,long generation){return touchFrame(display,cancel,contacts);}
        default long touchGeneration(){return 0;}
        default boolean touchRecoveryPending(){return false;}
    }
    private final InputSession session;
    final RemoteMouseInput mouseInput;
    private final RemoteTouchInput touchInput;
    private boolean tabletTouch=true,lastTouchSupported,widgetCursorVisible;
    java.util.function.IntConsumer videoBottomChanged;
    void widgetAnchor(float px,float py,boolean visible,boolean send,float dy,float bottomClearance){
        widgetCursorVisible=visible;
        if(visible&&send&&!session.viewOnly()&&!pictureInPicture&&viewport.width()>0){
            if(viewport.panForWidget(py,dy,bottomClearance))applyViewport();
            x=viewport.normalizedX(px);y=viewport.normalizedY(py);mouseInput.widgetMove(x,y);
        }
        cursor.invalidate();
    }
    private int touchDisplay;
    private long touchGeneration;
    private boolean view3dEnabled,view3dRightHalf,view3dDisableClicks,lookActive;
    private int view3dMode,lookPointer=-1;
    private float view3dX=1f,view3dY=1f,lookX,lookY;
    void setView3d(boolean enabled,int mode,boolean rightHalf,float sx,float sy,boolean disableClicks){
        releaseMouse();view3dEnabled=enabled;view3dMode=Math.max(0,Math.min(3,mode));view3dRightHalf=rightHalf;
        view3dX=Math.max(.25f,Math.min(3f,sx));view3dY=Math.max(.25f,Math.min(3f,sy));view3dDisableClicks=disableClicks;
    }
    private final Handler touchHandler=new Handler(Looper.getMainLooper());
    private final Runnable touchHeartbeat=new Runnable(){public void run(){
        if(touchGeneration!=session.touchGeneration()||session.touchRecoveryPending()){
            touchGeneration=session.touchGeneration();touchInput.cancel();return;
        }
        if(touchInput.active()) {touchInput.heartbeat();touchHandler.postDelayed(this,400);}
    }};
    void setTouchDisplay(int display){if(touchDisplay!=display){releaseMouse();touchDisplay=display;}}
    void setTabletTouch(boolean enabled){if(tabletTouch!=enabled){releaseMouse();tabletTouch=enabled;cursor.invalidate();}}
    void touchCapabilitiesChanged(){boolean now=session.supportsNativeTouch();if(now!=lastTouchSupported){releaseMouse();lastTouchSupported=now;}cursor.invalidate();}
    Runnable remoteFocusChanged;
    private VirtualMouseBar virtualMouse;
    private boolean mouseBarFollowsPointer;
    private float virtualX = Float.NaN, virtualY, barMaxX, barMaxY;
    private boolean showHardwareCursor;

    private final GestureDetector gestures;
    private final int dragSlop;
    private final float pinchSlop;
    private final RemoteViewport viewport = new RemoteViewport();
    private final RemoteViewport pictureInPictureViewport = new RemoteViewport();
    private boolean pictureInPicture;
    private boolean pinchEnabled=true, rightHalfTouch, clicksEnabled=true, blockedTouchSequence;
    private float sensitivityX=1f,sensitivityY=1f, pendingViewportScale=Float.NaN;
    private int frameWidth = 16, frameHeight = 9;
    private float x = .5f, y = .5f, scrollY;
    private boolean dragging, twoFinger, relative, pinching, viewportPanActive;
    private float lastX,lastY,twoFingerX,twoFingerY;
    private float pinchSpan;
    private long touchRevision;
    private boolean suppressPointerGesture, hardwarePointer,hasCursorSequence;
    private int cursorSequence;
    void cursorState(org.json.JSONObject message,int selectedDisplay){
        org.json.JSONObject state=message.optJSONObject("cursor_state");if(state==null)return;
        int display=state.optInt("display_id",-1);if(display>=0&&display!=selectedDisplay)return;
        int sequence=(int)state.optLong("seq",0);
        if(hasCursorSequence&&(sequence-cursorSequence)<=0)return;
        cursorSequence=sequence;hasCursorSequence=true;
        if(nativeRelative()&&state.optBoolean("position_valid",false)&&state.optBoolean("position_update",true)){
            double nextX=state.optDouble("x",Double.NaN),nextY=state.optDouble("y",Double.NaN);
            if(Double.isFinite(nextX)&&Double.isFinite(nextY)){x=(float)Math.max(0,Math.min(1,nextX));y=(float)Math.max(0,Math.min(1,nextY));mouseInput.syncPosition(x,y);}
        }
        cursor.invalidate();
    }
    private final RemoteRelativeMotion relativeMotion;
    private boolean nativeRelative(){return relative&&!hardwarePointer&&session.supportsRelativeMouse();}
    void setRelative(boolean value) { releaseMouse(); relative=value; hardwarePointer=false;relativeMotion.reset();if(!value){pendingViewportScale=Float.NaN;viewport.reset();applyViewport();}cursor.invalidate(); }
    void setPinchEnabled(boolean value){pinchEnabled=value;if(!value){pinching=false;resetViewport();}}
    void setRightHalfTouch(boolean value){rightHalfTouch=value;releaseMouse();}
    void setSensitivity(float x,float y){sensitivityX=Math.max(.25f,Math.min(3f,x));sensitivityY=Math.max(.25f,Math.min(3f,y));}
    void setClicksEnabled(boolean value){clicksEnabled=value;if(!value)releaseMouse();}
    private static final int NO_MOUSE = Integer.MIN_VALUE;
    private int hardwareDragDevice = NO_MOUSE;
    private enum TrackpadPress { NONE, PENDING, DRAGGING }
    private TrackpadPress trackpadPress = TrackpadPress.NONE;
    private float trackpadDownX, trackpadDownY;
    private int buttonsMissingFromState;
    private float wheelX, wheelY;
    private boolean gameMode, nativeTouch;
    private final java.util.Set<Integer> contacts = new java.util.HashSet<>();

    void positionMouseBar(VirtualMouseBar bar, float maxX, float maxY) {
        if (bar == null && virtualMouse == null) return;
        virtualMouse = bar;
        barMaxX = Math.max(0, maxX);
        barMaxY = Math.max(0, maxY);
        if (bar == null) viewport.constrainOffset();
        applyViewport();
    }

    private void aimMouseBar() {
        if (virtualMouse != null && !Float.isNaN(virtualX)) {
            showHardwareCursor = false;
            if (x != virtualX || y != virtualY) mouseInput.move(virtualX, virtualY);
            cursor.invalidate();
        }
    }

    void moveMouseBar(float dx, float dy) {
        if (virtualMouse == null || viewport.width() <= 0 || viewport.height() <= 0) return;
        virtualX = Math.max(0, Math.min(1, virtualX + dx / viewport.width()));
        virtualY = Math.max(0, Math.min(1, virtualY + dy / viewport.height()));
        applyViewport();
        aimMouseBar();
    }

    boolean nativeTouchEnabled() { return nativeTouch; }
    void setNativeTouch(boolean enabled) {
        boolean active = enabled && session.supportsNativeTouch();
        if (active == nativeTouch) return;
        releaseMouse();
        nativeTouch = active;
        showHardwareCursor = false;
        cursor.invalidate();
    }
    private void cancelContacts() {
        if (contacts.isEmpty()) return;
        contacts.clear();
        session.touch(new float[0]);
    }
    private void nativeTouch(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { cancelContacts(); return; }
        float[] frame = new float[4 * Math.min(event.getPointerCount(), 10)];
        int size = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) continue;
            int id = event.getPointerId(i);
            float px = event.getX(i), py = event.getY(i);
            int phase = 1;
            if (action != MotionEvent.ACTION_MOVE) {
                if (i != event.getActionIndex()) continue;
                if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
                    if (!viewport.contains(px, py) || contacts.size() >= 10 || !contacts.add(id)) continue;
                    if (contacts.size() == 1 && remoteFocusChanged != null) remoteFocusChanged.run();
                    phase = 0;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
                    phase = 2;
                } else continue;
            }
            if (!contacts.contains(id)) continue;
            frame[size++] = id;
            frame[size++] = phase;
            frame[size++] = viewport.normalizedX(px);
            frame[size++] = viewport.normalizedY(py);
            if (phase == 2) contacts.remove(id);
        }
        if (size > 0) session.touch(size == frame.length ? frame : java.util.Arrays.copyOf(frame, size));
    }
    void refreshCursorVisibility() {
        boolean hide = pictureInPicture || (gameMode && session.supportsRelativeMouse());
        cursor.setVisibility(hide ? GONE : VISIBLE);
    }
    void setGameMode(boolean active) {
        releaseMouse();
        gameMode = active;
        refreshCursorVisibility();
    }
    void setMouseBarFollowsPointer(boolean value) { mouseBarFollowsPointer = value; }
    void setFixedPicture(boolean value) { viewport.setFixedPicture(value); }
    void setPictureInPicture(boolean value) {
        if(pictureInPicture==value)return;
        releaseMouse();pictureInPicture=value;refreshCursorVisibility();fit();
    }
    Rect pictureInPictureBounds() {
        Rect bounds=new Rect();video.getGlobalVisibleRect(bounds);return bounds;
    }
    void releaseMouse() {
        clearHardwarePress();
        wheelX = wheelY = 0;
        cancelContacts();
        mouseInput.releaseAll();lookActive=false;lookPointer=-1;touchInput.cancel();touchHandler.removeCallbacks(touchHeartbeat);relativeMotion.reset(); dragging=false;twoFinger=false;pinching=false;viewportPanActive=false;suppressPointerGesture=true;
    }
    private boolean trueTouch(){return !relative&&tabletTouch&&session.supportsNativeTouch()&&!session.viewOnly();}
    private boolean suppressPointerGesture() {
        return suppressPointerGesture || mouseInput.hasVirtualButton() || touchRevision != mouseInput.revision();
    }
    RemoteVideoView(Context context, NativeSession session) {
        this(context,new InputSession() {
            @Override public void surface(android.view.Surface surface){session.surface(surface);}
            @Override public boolean supportsNativeTouch(){return session.supportsNativeTouch();}
            @Override public boolean supportsRelativeMouse(){return session.supportsRelativeMouse();}
            @Override public void relativePointer(int dx,int dy,int flag,int wheel){session.relativePointer(dx,dy,flag,wheel);}
            @Override public void pointer(float x,float y,int flag,int wheel){session.pointer(x,y,flag,wheel);}
            @Override public boolean viewOnly(){return session.viewOnly();}
            @Override public boolean isViewOnly(){return session.isViewOnly();}
            @Override public void touch(float[] points){session.touch(points);}
            @Override public boolean touchFrame(int display,boolean cancel,org.json.JSONArray contacts){return session.touchFrame(display,cancel,contacts);}
            @Override public boolean touchFrame(int display,boolean cancel,org.json.JSONArray contacts,long generation){return session.touchFrame(display,cancel,contacts,generation);}
            @Override public long touchGeneration(){return session.touchGeneration();}
            @Override public boolean touchRecoveryPending(){return session.touchRecoveryPending();}
        });
    }
    RemoteVideoView(Context context, InputSession session) {
        super(context); this.session = session;
        relativeMotion=new RemoteRelativeMotion((dx,dy)->session.relativePointer(dx,dy,0,0));
        mouseInput = new RemoteMouseInput(this::sendMouse);
        mouseInput.widgetSender=(px,py,flag,wheel)->{
            if((flag==1||flag==3||flag==5)&&remoteFocusChanged!=null)remoteFocusChanged.run();
            session.pointer(px,py,flag,wheel);
        };
        touchInput = new RemoteTouchInput((cancel,contacts)->session.touchFrame(touchDisplay,cancel,contacts,touchGeneration));
        mouseInput.relativeMotion = this::moveRelative;
        setBackgroundColor(Color.BLACK);
        video = new SurfaceView(context); video.getHolder().addCallback(this);
        addView(video, new LayoutParams(1, 1, android.view.Gravity.CENTER));
        mouseInput.aimVirtualPointer = this::aimMouseBar;
        cursor = new Cursor(context);
        // Keep input in container coordinates so transforms never move its hit area.
        addView(cursor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) {
                // Moving the bar can pan the video. Resolve an absolute tap once,
                // when the detector distinguishes it from a drag or long press.
                if (!relative && virtualMouse != null && !mouseInput.hasVirtualButton()) {
                    return viewport.contains(e.getX(), e.getY());
                }
                return point(e);
            }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (!twoFinger && !suppressPointerGesture() && point(e)) cursor.performClick(); return true;
            }
            @Override public void onLongPress(MotionEvent e) { if (!twoFinger && !dragging && !suppressPointerGesture() && point(e)) click(3, 4); }
            @Override public boolean onScroll(MotionEvent first, MotionEvent current, float dx, float dy) {
                if (twoFinger) return true;
                if (!usesRelativeMotion(current) && !dragging && !suppressPointerGesture()) {
                    if (!point(first)) return true;
                    mouseInput.gestureLeft(true); dragging = true;
                }
                point(current);
                return true;
            }
        });
        // Let the remote desktop detect double-clicks; the default listener consumes the second tap.
        gestures.setOnDoubleTapListener(null);
        // Detect a change in finger spacing even when the fingers start close together.
        dragSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        pinchSlop = dragSlop * .5f;
        cursor.setOnGenericMotionListener((v, event) -> {
            if (isMouse(event)) return hardwareMouse(event);
            if (!point(event)) return true;
            if (event.getActionMasked() == MotionEvent.ACTION_SCROLL) {
                float delta = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                if (delta != 0) mouseInput.scroll(delta > 0 ? 1 : -1);
            }
            return true;
        });
        setContentDescription(L10n.tr("远程桌面：轻触点击，拖动移动，长按右键，双指捏合缩放，放大后双指拖动画面，原始比例下双指上下滑动滚动"));
    }
    void setStreamFrameRate(int fps) {
        streamFrameRate = fps;
        applySurfaceFrameRate();
    }
    private void applySurfaceFrameRate() {
        // Surface.setFrameRate was added in API 30; SurfaceView itself has no
        // setFrameRate method. Keep the request on the actual decoder Surface,
        // and reapply it when SurfaceView recreates that Surface.
        if (android.os.Build.VERSION.SDK_INT < 30 || video == null) return;
        android.view.Surface surface = video.getHolder().getSurface();
        if (surface == null || !surface.isValid()) return;
        float rate = streamFrameRate > 60 ? streamFrameRate : 0f;
        surface.setFrameRate(rate, rate == 0f
                ? android.view.Surface.FRAME_RATE_COMPATIBILITY_DEFAULT
                : android.view.Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
    }
    void videoSize(int width, int height) {
        if (width <= 0 || height <= 0) return;
        if(frameWidth!=width||frameHeight!=height)releaseMouse();
        frameWidth = width; frameHeight = height; fit();
    }
    void resetViewport() { releaseMouse(); viewport.reset(); applyViewport(); }
    void setViewportScale(float scale){
        if(!relative||!Float.isFinite(scale))return;pendingViewportScale=Math.max(1f,Math.min(3f,scale));
        if(viewport.baseWidth()==0)return;
        releaseMouse();viewport.reset();viewport.zoomBy(pendingViewportScale,getWidth()/2f,getHeight()/2f);pendingViewportScale=Float.NaN;applyViewport();
    }
    void setKeyboardInset(int inset) {
        if (viewport.setKeyboardInset(inset)) {releaseMouse();applyViewport();}
    }
    static Rect previewCrop(int width,int height){
        int w=width,h=height;
        if((long)width*RemotePreviewStore.HEIGHT>(long)height*RemotePreviewStore.WIDTH)w=Math.max(1,height*RemotePreviewStore.WIDTH/RemotePreviewStore.HEIGHT);
        else h=Math.max(1,width*RemotePreviewStore.HEIGHT/RemotePreviewStore.WIDTH);
        return new Rect((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2);
    }
    void capturePreview(java.util.function.Consumer<Bitmap> completion){
        // Copy only the decoded-video Surface, excluding cursor, controls, keyboard and black margins.
        if(!isAttachedToWindow()||!video.getHolder().getSurface().isValid()){completion.accept(null);return;}
        Bitmap image=Bitmap.createBitmap(RemotePreviewStore.WIDTH,RemotePreviewStore.HEIGHT,Bitmap.Config.ARGB_8888);
        try{
            PixelCopy.request(video.getHolder().getSurface(),previewCrop(frameWidth,frameHeight),image,result->{
                if(result==PixelCopy.SUCCESS)completion.accept(image);else{image.recycle();completion.accept(null);}
            },new Handler(Looper.getMainLooper()));
        }catch(IllegalArgumentException error){image.recycle();completion.accept(null);}
    }
    private void fit() {
        if (getWidth() == 0 || getHeight() == 0) return;
        RemoteViewport active=pictureInPicture?pictureInPictureViewport:viewport;
        active.fit(getWidth(), getHeight(), frameWidth, frameHeight);
        if(!pictureInPicture&&Float.isFinite(pendingViewportScale)){active.reset();active.zoomBy(pendingViewportScale,getWidth()/2f,getHeight()/2f);pendingViewportScale=Float.NaN;}
        video.setLayoutParams(new LayoutParams(active.baseWidth(),active.baseHeight(),android.view.Gravity.CENTER));
        applyViewport();
    }
    private void applyViewport() {
        // Transform the existing Surface without enlarging its decoder buffers.
        RemoteViewport active=pictureInPicture?pictureInPictureViewport:viewport;
        if (virtualMouse != null && !pictureInPicture && active.width() > 0) {
            float lift = virtualMouse.pointerLift;
            float tipMaxY = Math.max(0, barMaxY - lift);
            if (Float.isNaN(virtualX)) {
                float density = getResources().getDisplayMetrics().density;
                virtualX = active.normalizedX(barMaxX - 8 * density);
                virtualY = active.normalizedY(tipMaxY - 16 * density);
            }
            if (!active.fixedPicture()) {
                float maxPointerX = mouseBarFollowsPointer ? barMaxX : getWidth() - 1;
                float maxPointerY = mouseBarFollowsPointer ? tipMaxY : barMaxY + virtualMouse.getLayoutParams().height;
                active.fitMouseBar(virtualX, virtualY, maxPointerX, maxPointerY);
            }
            float barX = mouseBarFollowsPointer ? active.left() + virtualX * active.width() : barMaxX;
            float tipY = active.top() + virtualY * active.height();
            float barY = mouseBarFollowsPointer ? tipY + lift : barMaxY;
            if (mouseBarFollowsPointer && active.fixedPicture()) {
                // Dock the keys above the pointer when they no longer fit below it.
                // Only the bar is constrained. The remote hotspot can reach every pixel.
                float above = tipY - lift - virtualMouse.getLayoutParams().height;
                if (barY > barMaxY && above >= 0) barY = above;
                barX = Math.max(0, Math.min(barMaxX, barX));
                barY = Math.max(0, Math.min(barMaxY, barY));
            }
            virtualMouse.setTranslationX(barX);
            virtualMouse.setTranslationY(barY);
        }
        video.setScaleX(active.scale()); video.setScaleY(active.scale());
        video.setTranslationX(active.offsetX()); video.setTranslationY(active.offsetY());
        mouseInput.viewportWidth = active.width(); mouseInput.viewportHeight = active.height();
        if (videoBottomChanged != null) videoBottomChanged.accept(Math.round(active.top() + active.height()));
        cursor.invalidate();
    }
    private void sendMouse(float x, float y, int flag, int wheel) {
        if(!nativeRelative()){this.x = x; this.y = y;}
        if((flag==1||flag==3||flag==5)&&remoteFocusChanged!=null)remoteFocusChanged.run();
        // Relative clicks/wheels must not re-position to a stale local cursor.
        if(nativeRelative()){if(flag!=0)session.relativePointer(0,0,flag,wheel);}
        else session.pointer(x,y,flag,wheel);
        cursor.invalidate();
    }
    @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) { if(touchInput!=null)releaseMouse();post(this::fit); }
    private void moveRelative(float dx, float dy) {
        if (pictureInPicture || viewport.width() <= 0 || viewport.height() <= 0) return;
        if (!Float.isFinite(dx) || !Float.isFinite(dy) || (dx == 0 && dy == 0)) return;
        if (virtualMouse != null) { moveMouseBar(dx, dy); return; }
        if(nativeRelative()){
            relativeMotion.move(dx*sensitivityX*frameWidth/viewport.width(),dy*sensitivityY*frameHeight/viewport.height());
            return;
        }
        float nextX = Math.max(0, Math.min(1, x + dx*sensitivityX / viewport.width()));
        float nextY = Math.max(0, Math.min(1, y + dy*sensitivityY / viewport.height()));
        viewport.panForPointer(nextX, nextY, y, dy, 18 * getResources().getDisplayMetrics().density);
        applyViewport();
        mouseInput.move(nextX, nextY);
    }
    private boolean usesRelativeMotion(MotionEvent event) {
        return relative && !isMouse(event);
    }
    private void pointerTool(MotionEvent e){
        boolean hardware=e.getToolType(0)==MotionEvent.TOOL_TYPE_MOUSE;
        if(hardwarePointer!=hardware){releaseMouse();hardwarePointer=hardware;}
    }
    private boolean point(MotionEvent e) {
        pointerTool(e);
        if (gameMode) return false;
        boolean hardware = isMouse(e);
        boolean touchpad = usesRelativeMotion(e) || (!hardware && mouseInput.hasVirtualButton());
        float px=e.getX(),py=e.getY();
        if (!touchpad && !viewport.contains(px,py)) return false;
        showHardwareCursor = hardware;
        if(touchpad){
            if(e.getActionMasked()==MotionEvent.ACTION_MOVE){
                moveRelative(px-lastX,py-lastY);
                lastX=px;lastY=py;
                return true;
            }
        }else{
            int action = e.getActionMasked();
            if ((action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_HOVER_MOVE) &&
                    (px != lastX || py != lastY) &&
                    viewport.panForAbsolutePointer(px, py, 18 * getResources().getDisplayMetrics().density)) {
                applyViewport();
            }
            float targetX = viewport.normalizedX(px);
            float targetY = viewport.normalizedY(py);
            if (virtualMouse != null && !hardware) {
                virtualX = targetX;
                virtualY = targetY;
                applyViewport();
            } else {
                x = targetX;
                y = targetY;
            }
        }
        lastX=px;lastY=py;
        if (virtualMouse != null && !hardware) { aimMouseBar(); return true; }
        mouseInput.move(x,y); cursor.invalidate();
        return true;
    }
    private void click(int down, int up) { mouseInput.click(down,up); }
    private boolean isMouse(MotionEvent event) {
        return event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE ||
            event.isFromSource(android.view.InputDevice.SOURCE_MOUSE);
    }

    void inputDeviceRemoved(int id) {
        if (hardwareDragDevice == id) {
            mouseInput.hardwareButtons(0);
            clearHardwarePress();
        }
    }

    private void clearHardwarePress() {
        hardwareDragDevice = NO_MOUSE;
        trackpadPress = TrackpadPress.NONE;
        buttonsMissingFromState = 0;
    }

    private void pressTrackpadPrimary() {
        float startX = viewport.normalizedX(trackpadDownX);
        float startY = viewport.normalizedY(trackpadDownY);
        if (x != startX || y != startY) mouseInput.move(startX, startY);
        mouseInput.hardwareButtons(MotionEvent.BUTTON_PRIMARY);
    }

    private boolean hardwareMouse(MotionEvent event) {
        if (session.isViewOnly() || pictureInPicture || gameMode || !hasWindowFocus()) return false;
        int action = event.getActionMasked();
        int device = event.getDeviceId();
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP) {
            if (hardwareDragDevice == device) {
                if (action == MotionEvent.ACTION_UP) {
                    if (trackpadPress == TrackpadPress.PENDING) pressTrackpadPrimary();
                    point(event);
                }
                mouseInput.hardwareButtons(0);
                clearHardwarePress();
            }
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE && hardwareDragDevice == device &&
                trackpadPress != TrackpadPress.NONE && event.getButtonState() == 0) {
            if (trackpadPress == TrackpadPress.PENDING) {
                if (Math.hypot(event.getX() - trackpadDownX, event.getY() - trackpadDownY) <= dragSlop) return true;
                pressTrackpadPrimary();
                trackpadPress = TrackpadPress.DRAGGING;
            }
            point(event);
            return true;
        }
        boolean inside = point(event);
        if (action == MotionEvent.ACTION_SCROLL && inside) {
            wheelX += event.getAxisValue(MotionEvent.AXIS_HSCROLL);
            wheelY += event.getAxisValue(MotionEvent.AXIS_VSCROLL);
            int dx = (int) wheelX, dy = (int) wheelY;
            mouseInput.hardwareScroll(dx, dy);
            wheelX -= dx;
            wheelY -= dy;
        } else if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS ||
                   action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_BUTTON_RELEASE) {
            if (inside && (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_BUTTON_PRESS)) {
                if (hardwareDragDevice != device) {
                    mouseInput.hardwareButtons(0);
                    clearHardwarePress();
                }
                hardwareDragDevice = device;
                // A buttonless DOWN can precede either a tap or an explicit secondary press.
                if (action == MotionEvent.ACTION_DOWN && event.getButtonState() == 0) {
                    trackpadDownX = event.getX();
                    trackpadDownY = event.getY();
                    trackpadPress = TrackpadPress.PENDING;
                    return true;
                }
            }
            if (hardwareDragDevice == device) {
                trackpadPress = TrackpadPress.NONE;
                int buttons = event.getButtonState();
                if (action == MotionEvent.ACTION_BUTTON_PRESS) {
                    buttonsMissingFromState |= event.getActionButton() & ~buttons;
                } else if (action == MotionEvent.ACTION_BUTTON_RELEASE) {
                    buttonsMissingFromState &= ~event.getActionButton();
                    buttons &= ~event.getActionButton();
                }
                buttons |= buttonsMissingFromState;
                buttons &= MotionEvent.BUTTON_PRIMARY | MotionEvent.BUTTON_SECONDARY | MotionEvent.BUTTON_TERTIARY;
                mouseInput.hardwareButtons(buttons);
                if (buttons == 0) clearHardwarePress();
            }
        }
        return true;
    }
    private boolean touch(MotionEvent e) {
        if (isMouse(e)) return hardwareMouse(e);
        if (!session.isViewOnly() && !pictureInPicture && !gameMode && nativeTouchEnabled() && session.supportsNativeTouch()
                && e.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
            if (showHardwareCursor) {
                showHardwareCursor = false;
                cursor.invalidate();
            }
            nativeTouch(e);
            return true;
        }
        int action = e.getActionMasked();
        long generation=session.touchGeneration();
        if(touchGeneration!=generation){
            touchGeneration=generation;releaseMouse();blockedTouchSequence=true;
        }
        if(trueTouch()&&session.touchRecoveryPending()){
            touchInput.cancel();touchHandler.removeCallbacks(touchHeartbeat);blockedTouchSequence=true;return true;
        }
        if(action==MotionEvent.ACTION_DOWN){
            blockedTouchSequence=!clicksEnabled||(rightHalfTouch&&e.getX()<getWidth()/2f);
            if(blockedTouchSequence)return true;
        }else if(blockedTouchSequence){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)blockedTouchSequence=false;
            return true;
        }
        if(view3dEnabled&&relative&&e.getToolType(0)!=MotionEvent.TOOL_TYPE_MOUSE&&!session.viewOnly()){
            if(action==MotionEvent.ACTION_POINTER_DOWN&&lookActive){
                if(view3dMode>0)mouseInput.lookButton(view3dMode-1,false);lookActive=false;lookPointer=-1;relativeMotion.reset();
            }
            if(action==MotionEvent.ACTION_DOWN){
                pointerTool(e);
                lookActive=(!view3dRightHalf||e.getX()>=getWidth()/2f)&&viewport.contains(e.getX(),e.getY());
                if(lookActive){lookPointer=e.getPointerId(0);lookX=e.getX();lookY=e.getY();if(view3dMode>0)mouseInput.lookButton(view3dMode-1,true);}
            }
            if(lookActive){
                int index=e.findPointerIndex(lookPointer);
                if(action==MotionEvent.ACTION_MOVE&&index>=0){
                    float dx=(e.getX(index)-lookX)*view3dX,dy=(e.getY(index)-lookY)*view3dY;
                    if(session.supportsRelativeMouse())relativeMotion.move(dx*frameWidth/Math.max(1,viewport.width()),dy*frameHeight/Math.max(1,viewport.height()));
                    else moveRelative(dx,dy);
                    lookX=e.getX(index);lookY=e.getY(index);
                }
                if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_UP&&e.getPointerId(e.getActionIndex())==lookPointer){
                    if(view3dMode>0)mouseInput.lookButton(view3dMode-1,false);lookActive=false;lookPointer=-1;relativeMotion.reset();
                }
                return true;
            }
            if(view3dDisableClicks&&e.getPointerCount()==1&&!twoFinger)return true;
        }
        // A touch contact is never fed into the mouse GestureDetector: remote
        // pinch/rotate stays a complete PT_TOUCH frame rather than local zoom.
        if(trueTouch()&&e.getToolType(0)!=MotionEvent.TOOL_TYPE_MOUSE){
            if(action==MotionEvent.ACTION_POINTER_DOWN&&rightHalfTouch&&e.getX(e.getActionIndex())<getWidth()/2f){
                touchInput.cancel();blockedTouchSequence=true;return true;
            }
            if(action==MotionEvent.ACTION_DOWN&&remoteFocusChanged!=null)remoteFocusChanged.run();
            touchInput.event(e,viewport);
            touchHandler.removeCallbacks(touchHeartbeat);
            if(touchInput.active())touchHandler.postDelayed(touchHeartbeat,400);
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            pointerTool(e);
            twoFinger = pinching = viewportPanActive = false;
            touchRevision = mouseInput.revision();
            suppressPointerGesture = mouseInput.hasVirtualButton();
            if(rightHalfTouch&&e.getX()<getWidth()/2f)return true;
        }
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            if(rightHalfTouch&&e.getX(e.getActionIndex())<getWidth()/2f)return true;
            if (dragging) { mouseInput.gestureLeft(false); dragging = false; }
            twoFinger = true;
            MotionEvent cancel = MotionEvent.obtain(e); cancel.setAction(MotionEvent.ACTION_CANCEL);
            gestures.onTouchEvent(cancel); cancel.recycle();
        }
        if (twoFinger && e.getPointerCount() >= 2 && (action == MotionEvent.ACTION_MOVE ||
                action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
            updateTwoFingers(e);
        } else if (!twoFinger && !session.isViewOnly()) {
            gestures.onTouchEvent(e);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (dragging) mouseInput.gestureLeft(false);
            dragging = false;
            viewport.finishGesture(); applyViewport();
            viewportPanActive = false;
        }
        return true;
    }
    private void updateTwoFingers(MotionEvent event) {
        int action = event.getActionMasked();
        int lifted = action == MotionEvent.ACTION_POINTER_UP ? event.getActionIndex() : -1;
        int count = event.getPointerCount() - (lifted >= 0 ? 1 : 0);
        float focusX = 0, focusY = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            focusX += event.getX(i);
            focusY += event.getY(i);
        }
        focusX /= count;
        focusY /= count;
        float radiusSum = 0;
        for (int i = 0; i < event.getPointerCount(); i++) {
            if (i == lifted) continue;
            radiusSum += (float) Math.hypot(event.getX(i) - focusX, event.getY(i) - focusY);
        }
        float span = Math.max(pinchSlop, 2 * radiusSum / count);
        boolean canMoveViewport = relative && !mouseInput.hasVirtualButton() && viewport.width() > 0;
        if (action == MotionEvent.ACTION_MOVE && canMoveViewport) {
            moveTwoFingers(focusX, focusY, span);
        } else {
            // A change of contacts establishes a new baseline without moving the image.
            pinchSpan = span;
            pinching = pinching && count >= 2 && canMoveViewport;
            viewportPanActive = viewport.isZoomed() && viewport.contains(focusX, focusY);
            scrollY = focusY;
        }
        twoFingerX = focusX;
        twoFingerY = focusY;
    }
    private void moveTwoFingers(float focusX, float focusY, float span) {
        // Accumulate small span changes until the pinch threshold is crossed.
        if (pinchEnabled && Math.abs(span - pinchSpan) >= pinchSlop) pinching = true;
        float tipX = viewport.left() + virtualX * viewport.width();
        float tipY = viewport.top() + virtualY * viewport.height();
        if (pinching) {
            viewport.zoomBy(span / pinchSpan, twoFingerX, twoFingerY);
            pinchSpan = span;
        }
        if (pinching || viewport.isZoomed()) {
            // Pinches can start in the letterbox. A pan alone starts over the image.
            if (pinching || viewportPanActive || viewport.contains(focusX, focusY)) {
                viewportPanActive = true;
                viewport.panBy(focusX - twoFingerX, focusY - twoFingerY);
                if (virtualMouse != null) {
                    virtualX = viewport.normalizedX(tipX);
                    virtualY = viewport.normalizedY(tipY);
                }
                applyViewport();
            }
        } else if (!session.isViewOnly() && viewport.contains(focusX, focusY)) {
            float delta = focusY - scrollY;
            if (Math.abs(delta) > 16 * getResources().getDisplayMetrics().density) {
                mouseInput.scroll(delta > 0 ? 1 : -1);
                scrollY = focusY;
            }
        }
    }
    @Override public boolean performClick() { super.performClick(); return true; }
    @Override public void surfaceCreated(SurfaceHolder holder) { applySurfaceFrameRate(); session.surface(holder.getSurface()); }
    @Override public void surfaceChanged(SurfaceHolder holder,int format,int width,int height) { }
    @Override public void surfaceDestroyed(SurfaceHolder holder) { releaseMouse(); session.surface(null); }
    @Override protected void onDetachedFromWindow() { releaseMouse(); super.onDetachedFromWindow(); }
    private final class Cursor extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final float arrowWidth = 12, arrowHeight = 15;
        Cursor(Context context) {
            super(context); setClickable(true); setContentDescription(L10n.tr("远程桌面触控区域"));
            // Match the iOS RemoteCursorArrowShape in density-independent units.
            arrow.moveTo(arrowWidth*.08f,arrowHeight*.04f);
            arrow.lineTo(arrowWidth*.08f,arrowHeight*.78f);
            arrow.lineTo(arrowWidth*.34f,arrowHeight*.60f);
            arrow.lineTo(arrowWidth*.55f,arrowHeight*.94f);
            arrow.lineTo(arrowWidth*.73f,arrowHeight*.84f);
            arrow.lineTo(arrowWidth*.52f,arrowHeight*.51f);
            arrow.lineTo(arrowWidth*.88f,arrowHeight*.49f);
            arrow.close();
        }
        // GestureDetector calls performClick only after resolving tap vs drag/long press.
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        @Override public boolean onTouchEvent(MotionEvent event) { return touch(event); }
        @Override public boolean performClick() { super.performClick(); aimMouseBar(); click(1, 2); return true; }
        @Override protected void onDraw(Canvas canvas) {
            // This arrow is the Android pointer-mode locator, not a replica of the
            // host's cursor visibility. Windows can suppress its cursor after touch
            // input; retaining that hidden state must not strand the user when the
            // virtual mouse is collapsed. Host feedback still supplies position.
            if(widgetCursorVisible||trueTouch())return;
            if (session.isViewOnly() || (nativeTouch && !gameMode && !showHardwareCursor)) return;
            int saved=canvas.save();
            canvas.translate(viewport.left()+x*viewport.width(),viewport.top()+y*viewport.height());
            float density=getResources().getDisplayMetrics().density;canvas.scale(density,density);
            // Anchor the arrow tip to the same normalized coordinate sent to the desktop.
            canvas.translate(-arrowWidth*.08f,-arrowHeight*.04f);
            paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.75f);paint.setColor(Color.BLACK);canvas.drawPath(arrow,paint);
            paint.setStyle(Paint.Style.FILL);paint.setColor(Color.WHITE);canvas.drawPath(arrow,paint);
            canvas.restoreToCount(saved);
        }
    }
}
