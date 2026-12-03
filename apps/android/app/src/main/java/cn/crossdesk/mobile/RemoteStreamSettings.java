package cn.crossdesk.mobile;

import org.json.JSONObject;

/** Negotiated custom bitrate for an interactive stream. Successful ACKs alone commit preference. */
final class RemoteStreamSettings {
    boolean supported, pending, active;
    int bitrate, appliedBitrate;
    long request;
    RemoteVideoSettings.Values video;
    boolean audio;
    void capabilities(JSONObject info){supported=info.optBoolean("supports_deskhub_preview",false)&&info.optBoolean("supports_deskhub_bandwidth",false);}
    boolean valid(int megabits){return megabits>=0&&megabits<=100;}
    void begin(long id,int megabits,RemoteVideoSettings.Values values,boolean enabled){request=id;bitrate=megabits;video=values;audio=enabled;pending=true;}
    boolean receive(JSONObject message){
        Object rawId=message.opt("request_id"),rawAccepted=message.opt("accepted");
        if(!(rawId instanceof Integer)&&!(rawId instanceof Long)||!(rawAccepted instanceof Boolean))return false;
        if(!"deskhub_preview_status".equals(message.optString("type"))||((Number)rawId).longValue()!=request||!pending)return false;
        pending=false;
        if(Boolean.TRUE.equals(rawAccepted)){active=true;appliedBitrate=bitrate;return true;}
        bitrate=appliedBitrate;return false;
    }
    void expire(long id){if(pending&&request==id){pending=false;bitrate=appliedBitrate;}}
}
