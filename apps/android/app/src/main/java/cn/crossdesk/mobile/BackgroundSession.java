package cn.crossdesk.mobile;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.UUID;

/** Main-thread session state; never retains a stopped Activity or its Views. */
final class BackgroundSession implements NativeSession.Listener {
    final Context context;
    final NativeSession session;
    // Own the identity connection only while the Activity is stopped.
    NativeSession signaling;
    final String token = UUID.randomUUID().toString();
    final String host, remote;
    final int port;
    NativeSession.Listener view;
    String identity = "", platform = "", clipboard = "", fileStatus = "", endReason = "";
    JSONArray displays = new JSONArray();
    RemoteVideoSettings videoSettings;
    RemoteDisplayResolutions displayResolutions=new RemoteDisplayResolutions();
    // Shared with the foreground Activity, so an ACK received during detachment
    // commits the same pending request rather than disappearing with its Views.
    RemoteStreamSettings streamSettings=new RemoteStreamSettings();
    java.util.Set<String> systemOperations=new java.util.HashSet<>();
    long extensionRequest=100000;
    boolean systemStateRequested;
    java.util.Map<Long,String> pendingSystemActions=new java.util.HashMap<>();
    java.util.Map<Long,Boolean> pendingSystemValues=new java.util.HashMap<>();
    int signalState, selectedDisplay, width, height;
    boolean muted, remoteServiceAvailable, background, ended;
    boolean autoLandscape;
    File receivedFile;
    final java.util.ArrayList<JSONObject> pendingQuickApps=new java.util.ArrayList<>();
    java.util.Map<Long,String> pendingQuickAppOps=new java.util.HashMap<>();
    java.util.Map<Long,AccountApi.Device> pendingQuickCatalogDevices=new java.util.HashMap<>();

    BackgroundSession(Context context, NativeSession session, String host, int port, String remote) {
        this.context = context.getApplicationContext();
        this.session = session; this.host = host; this.port = port; this.remote = remote;
    }
    void attach(NativeSession.Listener listener) { view = listener; }
    void detach(NativeSession.Listener listener) { if (view == listener) view = null; }
    void setBackground(boolean value) {
        if (background == value || ended) return;
        background = value;
        // With no visible window, release rendering buffers and stop remote
        // audio. The RTC/control connection and file transfers remain alive.
        if (value) session.surface(null);
        session.control(2, value || muted ? 0 : 1);
        RemoteSessionService.refresh(this);
    }
    void finish(String reason) {
        if (ended) return;
        ended = true; endReason = reason; clipboard = "";
        session.close();
        if (signaling != null) { signaling.close(); signaling = null; }
        RemoteSessionService.release(context, this);
        NativeSession.Listener listener = view; view = null;
        if (listener != null) listener.ended(reason);
    }
    @Override public void ended(String reason) { finish(reason); }
    @Override public void signalingEnded(String reason) {
        signaling = null; signalState = -1; identity = "";
    }
    @Override public void passwordRejected() { finish(L10n.tr("远端访问密码已失效，请重新连接")); }
    @Override public void connected() { /* Already connected before the service takes ownership. */ }
    @Override public void status(String message) { if (view != null) view.status(message); }
    @Override public void signaling(int state, String id) {
        signalState = state; identity = id;
        if (view != null) view.signaling(state, id);
    }
    private void rememberVideo(RemoteVideoSettings.Values values) {
        if (values == null) return;
        context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit()
            .putInt("defaultVideoQuality", values.quality)
            .putInt("defaultCaptureFrameRate", values.frameRate)
            .putInt("videoPreference", values.preference).apply();
    }
    @Override public void data(JSONObject message) {
        // The attached Activity owns ACK matching while visible. In particular,
        // never remove its pending system request before forwarding the reply.
        if (view != null) { view.data(message); return; }
        String type=message.optString("type", "");
        if ("deskhub_preview_status".equals(type)) {
            if (streamSettings.receive(message)) {
                context.getSharedPreferences("remote_session_ui_v1", Context.MODE_PRIVATE).edit()
                    .putInt("customBitrate", streamSettings.appliedBitrate).apply();
                RemoteVideoSettings.Values saved=streamSettings.video;
                if (videoSettings != null && saved != null)
                    videoSettings.selection=videoSettings.applied=saved;
                rememberVideo(saved);
            }
            return;
        }
        if ("automation_result".equals(type)) {
            long id=message.optLong("id", -1);
            String operation=pendingSystemActions.remove(id);
            Boolean enabled=pendingSystemValues.remove(id);
            if (operation == null) return;
            JSONObject result=message.optJSONObject("result");
            if (!message.optBoolean("ok", false) || result == null) return;
            android.content.SharedPreferences.Editor saved=context.getSharedPreferences(
                "remote_session_ui_v1", Context.MODE_PRIVATE).edit();
            if ("status".equals(operation)) {
                if (result.has("lock_on_disconnect"))
                    saved.putBoolean("lock_on_disconnect", result.optBoolean("lock_on_disconnect"));
                if (result.has("speaker_muted_by_remote"))
                    saved.putBoolean("speaker_mute", result.optBoolean("speaker_muted_by_remote"));
                saved.apply();
            } else if (result.optBoolean("accepted", false) && enabled != null &&
                    ("speaker_mute".equals(operation) || "lock_on_disconnect".equals(operation))) {
                saved.putBoolean(operation, enabled);
                if ("speaker_mute".equals(operation)) saved.putBoolean("speakerMutePreference", enabled);
                saved.apply();
            }
            return;
        }
        RemoteDisplayResolutions.Request confirmed=displayResolutions.receive(message);
        if(confirmed!=null)session.rememberDisplayResolution(confirmed.displayKey,confirmed.mode);
        if (message.optInt("type", -1) == 12 && videoSettings != null &&
                !streamSettings.active && !streamSettings.pending) {
            long previous=videoSettings.appliedRequestId;
            videoSettings.receive(message);
            if (videoSettings.appliedRequestId != previous) rememberVideo(videoSettings.applied);
        }
        if (message.optInt("type", -1) == 5) {
            JSONObject service = message.optJSONObject("service_status");
            remoteServiceAvailable = service != null && service.optBoolean("available", false);
        }
        JSONObject info = message.optJSONObject("host_info");
        if (info != null) {
            platform = info.optString("platform", "");
            JSONArray values = info.optJSONArray("displays"); if (values != null) displays = values;
            streamSettings.capabilities(info);
            systemOperations.clear();
            JSONArray operations=info.optJSONArray("supports_system_operations");
            if (info.optInt("system_operations_version", 0) == 1 && operations != null)
                for (int i=0; i<operations.length(); i++) {
                    String operation=operations.optString(i, "");
                    if (!operation.isEmpty()) systemOperations.add(operation);
                }
            if (videoSettings != null) videoSettings.setSupported(info.optBoolean("supports_video_settings", false),info.optBoolean("supports_high_frame_rate",false));
        }
    }
    @Override public void videoSize(int w, int h) {
        width = w; height = h;
        if (view != null) view.videoSize(w, h);
    }
    @Override public void clipboard(String text) { clipboard = text; if (view != null) view.clipboard(text); }
    @Override public void statistics(RemoteNetworkStatistics.Snapshot value) { if (view != null) view.statistics(value); }
    @Override public void fileTransfer(String name, double progress, boolean sending, File received) {
        if (received != null) receivedFile = received;
        fileStatus = progress < 0 ? L10n.format("{0} 传输失败", name) : (sending ? L10n.tr("发送 ") : L10n.tr("接收 ")) + name
                + (progress >= 1 ? L10n.tr(" · 已完成") : " · " + (int)(progress * 100) + "%");
        if (view != null) view.fileTransfer(name, progress, sending, received);
    }
    @Override public void quickApps(JSONObject message) { if (view != null) view.quickApps(message); else deferQuickApps(message); }
    void deferQuickApps(JSONObject message) { if(pendingQuickApps.size()<32)pendingQuickApps.add(message); }
    java.util.List<JSONObject> takePendingQuickApps() { java.util.ArrayList<JSONObject> messages=new java.util.ArrayList<>(pendingQuickApps);pendingQuickApps.clear();return messages; }
    @Override public void controlFeedback(String text) { if (view != null) view.controlFeedback(text); }
    @Override public void displayResolutionFailed(long requestId) { if(view!=null)view.displayResolutionFailed(requestId);else displayResolutions.expire(requestId); }
    @Override public void privacyChanged() { if (view != null) view.privacyChanged(); }
    @Override public void presence(JSONObject message) { if (view != null) view.presence(message); }
    @Override public void announcement(JSONObject message) { if (view != null) view.announcement(message); }
    @Override public void announcementFailed(String id) { if (view != null) view.announcementFailed(id); }
}
