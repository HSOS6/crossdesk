package cn.crossdesk.mobile;

/** Fractional relative deltas, independent of any absolute cursor/desktop edge. */
final class RemoteRelativeMotion {
    interface Sender { void move(int dx,int dy); }
    private final Sender sender;
    private double remainderX,remainderY;
    RemoteRelativeMotion(Sender sender){this.sender=sender;}
    void reset(){remainderX=remainderY=0;}
    void move(float dx,float dy){
        if(!Float.isFinite(dx)||!Float.isFinite(dy))return;
        // Reject abnormal samples; legitimate large deltas are split, never
        // saturated or latest-wins. Bound work per UI event to sixteen frames.
        if(Math.abs(dx)>32767*16f||Math.abs(dy)>32767*16f)return;
        double x=dx+remainderX,y=dy+remainderY;
        int ix=(int)x,iy=(int)y;remainderX=x-ix;remainderY=y-iy;
        while(ix!=0||iy!=0){
            int sx=Math.max(-32767,Math.min(32767,ix));
            int sy=Math.max(-32767,Math.min(32767,iy));
            sender.move(sx,sy);ix-=sx;iy-=sy;
        }
    }
}
