package cn.crossdesk.mobile;

import android.view.MotionEvent;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;

/** Complete touch frames. Pointer IDs, not pointer indices, survive contact changes. */
final class RemoteTouchInput {
    interface Sender { boolean send(boolean cancel,JSONArray contacts); }
    private final Sender sender;
    private final LinkedHashMap<Integer,int[]> active=new LinkedHashMap<>();
    private boolean blocked;
    RemoteTouchInput(Sender sender){this.sender=sender;}
    boolean active(){return !active.isEmpty();}
    void cancel(){
        if(active())sender.send(true,new JSONArray());
        active.clear();blocked=true;
    }
    void heartbeat(){if(active())send(-1,-1);}
    boolean event(MotionEvent event,RemoteViewport viewport){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){if(active())cancel();blocked=false;}
        if(action==MotionEvent.ACTION_CANCEL){cancel();return true;}
        if(blocked)return true;
        if(event.getPointerCount()>10){cancel();return true;}
        if(action!=MotionEvent.ACTION_DOWN&&action!=MotionEvent.ACTION_POINTER_DOWN&&action!=MotionEvent.ACTION_MOVE&&action!=MotionEvent.ACTION_UP&&action!=MotionEvent.ACTION_POINTER_UP)return true;
        int changed=event.getPointerId(event.getActionIndex());
        boolean down=action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_POINTER_DOWN;
        boolean up=action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_POINTER_UP;
        if(down){
            int index=event.getActionIndex();
            if(changed<0||changed>31||active.containsKey(changed)||!viewport.contains(event.getX(index),event.getY(index))){cancel();return true;}
            active.put(changed,new int[2]);
        }
        if(active.isEmpty()){blocked=true;return true;}
        for(var entry:active.entrySet()){
            int index=event.findPointerIndex(entry.getKey());if(index<0){cancel();return true;}
            float x=event.getX(index),y=event.getY(index);if(!Float.isFinite(x)||!Float.isFinite(y)){cancel();return true;}
            entry.getValue()[0]=Math.round(viewport.normalizedX(x)*65535);entry.getValue()[1]=Math.round(viewport.normalizedY(y)*65535);
        }
        send(down?changed:-1,up?changed:-1);
        if(up)active.remove(changed);
        return true;
    }
    private void send(int down,int up){
        try{
            JSONArray frame=new JSONArray();
            for(var entry:active.entrySet()){
                int id=entry.getKey();int[] p=entry.getValue();
                frame.put(new JSONObject().put("id",id).put("phase",id==down?0:id==up?2:1).put("x",p[0]).put("y",p[1]));
            }
            if(!sender.send(false,frame)){active.clear();blocked=true;}
        }catch(org.json.JSONException impossible){cancel();}
    }
}
