package cn.crossdesk.mobile;

/** Shared button ownership and cursor position for the video surface and mouse bar. */
final class RemoteMouseInput {
    interface Sender { void send(float x, float y, int flag, int wheel); }
    interface RelativeMotion { void move(float dx, float dy); }
    RelativeMotion relativeMotion;
    private final Sender sender;
    // Optional absolute transport for the floating widget, even in native-relative mode.
    Sender widgetSender;
    private float x = .5f, y = .5f;
    private boolean gestureLeft, virtualLeft, virtualRight, virtualMiddle;
    private final boolean[] mappedButtons=new boolean[3],lookButtons=new boolean[3];
    private int hardwareButtons;
    void lookButton(int button,boolean down){
        if(button<0||button>2||lookButtons[button]==down)return;
        int previous=buttons();
        lookButtons[button]=down;revision++;
        sendChanges(previous,false);
    }
    void mapped(int flag,int wheel){
        if(flag==7){scroll(wheel);return;}
        if(flag<1||flag>6)return;
        int index=(flag-1)/2;boolean down=(flag&1)==1;
        if(mappedButtons[index]==down)return;
        int previous=buttons();
        mappedButtons[index]=down;revision++;
        sendChanges(previous,false);
    }
    private long revision;
    Runnable didCancel, aimVirtualPointer;
    float viewportWidth, viewportHeight;

    RemoteMouseInput(Sender sender) { this.sender = sender; }
    boolean hasVirtualButton() { return virtualLeft || virtualRight || virtualMiddle||mappedButtons[0]||mappedButtons[1]||mappedButtons[2]||lookButtons[0]||lookButtons[1]||lookButtons[2]; }
    long revision() { return revision; }
    void syncPosition(float x,float y){
        if(!Float.isFinite(x)||!Float.isFinite(y))return;
        this.x=Math.max(0,Math.min(1,x));this.y=Math.max(0,Math.min(1,y));
    }
    /** One owner bitmask across hardware, gestures, virtual, mapped and look buttons. */
    private int buttons() {
        return hardwareButtons
            |(gestureLeft||virtualLeft||mappedButtons[0]||lookButtons[0]?1:0)
            |(virtualRight||mappedButtons[1]||lookButtons[1]?2:0)
            |(virtualMiddle||mappedButtons[2]||lookButtons[2]?4:0);
    }
    private void sendChanges(int previous,boolean widget) {
        int current=buttons();
        for(int i=0;i<3;i++){
            int bit=1<<i;
            if(((previous^current)&bit)==0)continue;
            int flag=2*i+((current&bit)!=0?1:2);
            if(widget)sendWidget(flag,0);else send(flag,0);
        }
    }
    private void sendChanges(int previous) { sendChanges(previous,false); }
    void hardwareButtons(int mask) {
        int previous=buttons();
        hardwareButtons=mask&7;
        sendChanges(previous);
    }
    void move(float x, float y) {
        syncPosition(x,y);send(0, 0);
    }
    void widgetMove(float x,float y) {
        if(!Float.isFinite(x)||!Float.isFinite(y))return;
        syncPosition(x,y);sendWidget(0,0);
    }
    void widgetScroll(int direction) {
        if(direction!=0)sendWidget(7,direction>0?1:-1);
    }
    void drag(float dx, float dy) {
        if (hasVirtualButton()) moveBy(dx,dy);
    }
    void moveBy(float dx,float dy){
        if(viewportWidth<=0||viewportHeight<=0||!Float.isFinite(dx)||!Float.isFinite(dy)||(dx==0&&dy==0))return;
        if(relativeMotion!=null)relativeMotion.move(dx,dy);
        else move(x+dx/viewportWidth,y+dy/viewportHeight);
    }
    void gestureLeft(boolean down) {
        if (down && hasVirtualButton()) return;
        if (gestureLeft == down) return;
        int previous = buttons();
        gestureLeft = down;
        sendChanges(previous);
    }
    void click(int down, int up) {
        if (hasVirtualButton() || (buttons() & (1 << ((down - 1) / 2))) != 0) return;
        send(down, 0); send(up, 0);
    }
    void virtualButton(boolean left, boolean down) {
        if ((left ? virtualLeft : virtualRight) == down) return;
        if (down) {
            gestureLeft(false);
            revision++;
        }
        if (aimVirtualPointer != null) aimVirtualPointer.run();
        int previous = buttons();
        if (left) virtualLeft = down; else virtualRight = down;
        sendChanges(previous,true);
    }
    void virtualMiddle(boolean down){
        if(virtualMiddle==down)return;
        if(down){gestureLeft(false);revision++;}
        int previous=buttons();
        virtualMiddle=down;
        sendChanges(previous,true);
    }
    void scroll(int direction) {
        if (direction == 0) return;
        if (aimVirtualPointer != null) aimVirtualPointer.run();
        send(7, direction > 0 ? 1 : -1);
    }
    void hardwareScroll(int dx, int dy) {
        if (dx != 0) send(8, dx);
        if (dy != 0) send(7, dy);
    }
    void releaseAll() {
        hardwareButtons(0);
        gestureLeft(false);
        virtualButton(true, false);
        virtualButton(false, false);
        virtualMiddle(false);
        for(int i=0;i<3;i++){mapped(i*2+2,0);lookButton(i,false);}
        revision++;
        if (didCancel != null) didCancel.run();
    }
    private void sendWidget(int flag,int wheel) { (widgetSender!=null?widgetSender:sender).send(x,y,flag,wheel); }
    private void send(int flag, int wheel) { sender.send(x, y, flag, wheel); }
}
