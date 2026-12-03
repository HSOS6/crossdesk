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
    void lookButton(int button,boolean down){
        if(button<0||button>2||lookButtons[button]==down)return;
        boolean held=button==0?(gestureLeft||virtualLeft||mappedButtons[0]):button==1?(virtualRight||mappedButtons[1]):(virtualMiddle||mappedButtons[2]);
        lookButtons[button]=down;revision++;if(!held)send(button*2+(down?1:2),0);
    }
    void mapped(int flag,int wheel){
        if(flag==7){scroll(wheel);return;}
        if(flag<1||flag>6)return;
        int index=(flag-1)/2;boolean down=(flag&1)==1;
        if(mappedButtons[index]==down)return;
        boolean other=index==0?(gestureLeft||virtualLeft):index==1?virtualRight:virtualMiddle;
        mappedButtons[index]=down;revision++;
        if(!other&&!lookButtons[index])send(flag,0);
    }
    private long revision;
    Runnable didCancel;
    float viewportWidth, viewportHeight;

    RemoteMouseInput(Sender sender) { this.sender = sender; }
    boolean hasVirtualButton() { return virtualLeft || virtualRight || virtualMiddle||mappedButtons[0]||mappedButtons[1]||mappedButtons[2]||lookButtons[0]||lookButtons[1]||lookButtons[2]; }
    long revision() { return revision; }
    void syncPosition(float x,float y){
        if(!Float.isFinite(x)||!Float.isFinite(y))return;
        this.x=Math.max(0,Math.min(1,x));this.y=Math.max(0,Math.min(1,y));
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
        gestureLeft = down;
        if(!mappedButtons[0]&&!virtualLeft&&!lookButtons[0])send(down ? 1 : 2, 0);
    }
    void click(int down, int up) {
        if (hasVirtualButton()) return;
        send(down, 0); send(up, 0);
    }
    void virtualButton(boolean left, boolean down) {
        if ((left ? virtualLeft : virtualRight) == down) return;
        if (down) {
            gestureLeft(false);
            revision++;
        }
        if (left) virtualLeft = down; else virtualRight = down;
        if(!mappedButtons[left?0:1]&&!lookButtons[left?0:1])sendWidget(left ? (down ? 1 : 2) : (down ? 3 : 4), 0);
    }
    void virtualMiddle(boolean down){
        if(virtualMiddle==down)return;
        if(down){gestureLeft(false);revision++;}
        virtualMiddle=down;if(!mappedButtons[2]&&!lookButtons[2])sendWidget(down?5:6,0);
    }
    void scroll(int direction) {
        if (direction != 0) send(7, direction > 0 ? 1 : -1);
    }
    void releaseAll() {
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
