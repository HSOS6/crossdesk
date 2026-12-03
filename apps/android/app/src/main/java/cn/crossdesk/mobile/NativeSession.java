package cn.crossdesk.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.Surface;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;

final class NativeSession implements AutoCloseable {
    static final int MAX_CLIPBOARD_BYTES = 128 * 1024;
    static { System.loadLibrary("crossdesk_android"); }
    interface Listener {
        void status(String message);
        void connected();
        void ended(String reason);
        void data(JSONObject message);
        void videoSize(int width, int height);
        void clipboard(String text);
        void statistics(RemoteNetworkStatistics.Snapshot value);
        default void fileTransfer(String name,double progress,boolean sending,File received) { }
        default void controlFeedback(String message) { }
        default void quickApps(org.json.JSONObject message) { }
        default void privacyChanged() { }
        default void displayResolutionFailed(long requestId) { }
        default void signaling(int state, String deviceId) { }
        default void signalingEnded(String reason) { ended(reason); }
        default void presence(JSONObject message) { }
        default void announcement(JSONObject message) { }
        default void announcementFailed(String requestId) { }
        default void hostKeyChanged(String expected, String observed) { ended(L10n.tr("直连证书无效")); }
        default void passwordRejected() { ended(L10n.tr("远端密码错误")); }
    }
    // Serializes all peer creation/API calls/destruction, including across activities.
    private static final ExecutorService RTC = Executors.newSingleThreadExecutor(r -> new Thread(r, "CrossDesk RTC"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context context;
    private volatile Listener listener;
    private final SecretStore secrets;
    private final RemoteResolutionStore resolutionStore;
    private final String host, scope;
    private final boolean direct;
    private final String remote;
    private String password, identity = "";
    String expectedKey = "", verifiedKey = "";
    boolean savedCredential;
    private final int port;
    private long handle;
    private boolean remoteUnresponsive;
    void verifySignaling() {
        execute(() -> { if (!closed && handle != 0) nVerifySignaling(handle); });
    }
    private boolean signalReady, joining, started;
    private volatile boolean connected, supportsTextInput, supportsNativeTouch;
    private volatile boolean supportsPreview, supportsPreviewResolution, supportsPreviewBandwidth;
    private volatile boolean supportsRelativeMouse;
    private final RemoteTouchRecovery touchRecovery=new RemoteTouchRecovery();
    private long touchRecoveryThrough;
    private volatile int touchDisplay;
    private volatile java.util.Set<String> systemOperations=java.util.Collections.emptySet();
    // Checked on submission so releases queued before switching retain their RTC order.
    boolean isViewOnly() { return viewOnly; }
    void setViewOnly(boolean value) { viewOnly = value; }
    final RemotePrivacyScreen privacyScreen = new RemotePrivacyScreen();
    private int signalState;
    private volatile long signalGeneration;
    private boolean presenceRequested;
    private volatile boolean closed;
    private Surface surface;
    private volatile AudioPlayer audio;
    private volatile boolean audioEnabled=true, viewOnly;
    // Sequence and enqueue order are shared by UI changes and background audio.
    private final Object streamLock=new Object();
    private long streamRequestId,streamSubmittedId,streamAppliedId;
    private StreamArguments streamApplied;
    private final java.util.LinkedHashMap<Long,StreamArguments> streamPending=new java.util.LinkedHashMap<>();
    private static final class StreamArguments {
        final int fps,quality,frameRate,preference,width,height,bitrate;
        final boolean audio;
        StreamArguments(int fps,int quality,int frameRate,int preference,boolean audio,int width,int height,int bitrate){
            this.fps=fps;this.quality=quality;this.frameRate=frameRate;this.preference=preference;
            this.audio=audio;this.width=width;this.height=height;this.bitrate=bitrate;
        }
    }
    final TerminalSession terminal = new TerminalSession(request -> {
        if(closed||!connected)return false;
        if(viewOnly){terminalFailure(request.optLong("id"));return true;}
        sendExtended(request,()->terminalFailure(request.optLong("id")));return true;
    });
    private void terminalFailure(long id){
        try { terminal.receive(new JSONObject().put("type","automation_result").put("version",1)
            .put("id",id).put("ok",false).put("error",viewOnly?"VIEW_ONLY":"SEND_FAILED"),android.os.SystemClock.elapsedRealtime()); }
        catch(org.json.JSONException ignored) { }
    }
    boolean toolOnly;
    private long quickAppRequestId=0x50000000L;
    private final java.util.HashMap<Long,String> pendingQuickAppOperations=new java.util.HashMap<>();
    private final java.util.HashMap<Long,Runnable> quickAppTimeouts=new java.util.HashMap<>();
    long appsRequest(boolean list,String appId){
        if(closed||!connected||viewOnly||!list&&!(appId!=null&&appId.matches("qa-[0-9a-f]{32}")))return 0;
        long id=nextRequestId();if(!validRequestId(id))return 0;
        try{
            String operation=list?"list":"launch";
            JSONObject args=new JSONObject().put("operation",operation);if(!list)args.put("app_id",appId);
            JSONObject request=new JSONObject().put("type","automation").put("version",1).put("id",id).put("method","apps").put("arguments",args);
            Runnable timeout=()->quickAppFailure(id,"REQUEST_EXPIRED");
            synchronized(this){pendingQuickAppOperations.put(id,operation);quickAppTimeouts.put(id,timeout);}
            main.postDelayed(timeout,15000);
            sendExtended(request,()->quickAppFailure(id,"SEND_FAILED"));return id;
        }catch(Exception error){return 0;}
    }
    private void quickAppFailure(long id,String error){
        String operation=quickAppOperation(id);if(operation.isEmpty())return;
        JSONObject failure=new JSONObject();try{failure.put("type","automation_result").put("version",1).put("id",id).put("ok",false).put("error",error).put("operation",operation);}catch(org.json.JSONException ignored){}
        listener.quickApps(failure);
    }
    synchronized String quickAppOperation(long id){
        String operation=pendingQuickAppOperations.remove(id);Runnable timeout=quickAppTimeouts.remove(id);
        if(timeout!=null)main.removeCallbacks(timeout);return operation==null?"":operation;
    }
    private synchronized long nextRequestId(){quickAppRequestId=(quickAppRequestId+1)&0xffffffffL;if(quickAppRequestId==0)quickAppRequestId=1;return quickAppRequestId;}
    private final Runnable terminalTick=new Runnable(){public void run(){
        if(closed)return;terminal.tick(android.os.SystemClock.elapsedRealtime());main.postDelayed(this,100);
    }};
    private final SessionDocuments documents;
    private boolean sendingFile;
    private final Runnable fileTick=new Runnable(){public void run(){
        execute(()->{boolean sending=connected&&handle!=0&&nPumpFiles(handle);if(!closed)main.postDelayed(this,sending?10:1000);});
    }};
    private final RemoteNetworkStatistics networkStatistics=new RemoteNetworkStatistics();
    private final Runnable statisticsTick=new Runnable(){public void run(){
        if(closed)return;
        privacyScreen.tick(android.os.SystemClock.elapsedRealtime());
        listener.privacyChanged();
        listener.statistics(networkStatistics.snapshot(RemoteNetworkStatistics.now()));
        if(!closed)main.postDelayed(this,1000);
    }};
    private final Runnable timeout;

    NativeSession(Context context, String host, int port, String remote, String password, Listener listener) {
        this.context = context.getApplicationContext(); this.listener = listener;
        this.host = host; this.port = port; this.remote = remote; this.password = password;
        timeout = () -> fail(remote.isEmpty() ? L10n.tr("服务器连接超时，请检查服务器地址和网络")
                : L10n.tr("连接超时，请检查设备 ID、服务器及远端在线状态"));
        direct = remote.contains(":");
        scope = host.toLowerCase(java.util.Locale.ROOT) + ":" + port;
        secrets = new SecretStore(this.context);
        resolutionStore = new RemoteResolutionStore(this.context);
        documents = new SessionDocuments(this.context);
    }
    void start() {
        if (started || closed) return;
        started = true;
        main.postDelayed(timeout, 40000);
        execute(() -> {
            try {
                boolean controllerOnly = !remote.isEmpty();
                identity = controllerOnly ? "" : secrets.get(scope);
                String certificates = controllerOnly ? "" : exportTrust().getAbsolutePath();
                File logs = new File(context.getNoBackupFilesDir(), "logs");
                if (!logs.isDirectory() && !logs.mkdirs()) throw new IllegalStateException("Log directory unavailable");
                handle = nCreate(this, host, port, identity, logs.getAbsolutePath(), certificates, trustKey(context), controllerOnly);
                if (handle == 0) { fail(L10n.tr("原生连接初始化失败")); return; }
                nFileDirectory(handle,new File(documents.directory,"received").getAbsolutePath());
                if (direct) join("");
                if (surface != null && surface.isValid()) nSurface(handle, surface);
            } catch (Exception error) { fail(L10n.tr("安全存储或证书初始化失败，请重试或清除应用数据")); }
        });
    }
    void connectAs(String deviceId) {
        if (!direct && !remote.isEmpty() && !deviceId.isEmpty()) execute(() -> join(deviceId));
    }
    boolean isClosed() { return closed; }
    // Called only on RTC, shared by every foreground/background session and UI export.
    // This key belongs to the installation, not to a signaling server or login ID.
    private static String trustKey(Context context) throws Exception {
        SecretStore store = new SecretStore(context);
        var preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE);
        String seed = store.get("device-trust:v1");
        if (seed.isEmpty()) {
            if (preferences.getBoolean("deviceTrustInitialized", false))
                throw new IllegalStateException("Device signing identity missing");
            seed = nGenerateTrustKey();
            if (seed == null) throw new IllegalStateException("Device signing identity unavailable");
            store.put("device-trust:v1", seed);
        }
        if (!preferences.edit().putBoolean("deviceTrustInitialized", true).commit())
            throw new IllegalStateException("Device signing identity marker unavailable");
        return seed;
    }
    static void pairingInfo(Context context, String deviceId, java.util.function.Consumer<JSONObject> completed) {
        Context app = context.getApplicationContext();
        RTC.execute(() -> {
            JSONObject info = null;
            try { info = new JSONObject(nTrustInfo(trustKey(app), deviceId.split("@", 2)[0])); }
            catch (Exception ignored) { }
            JSONObject result = info;
            new Handler(Looper.getMainLooper()).post(() -> completed.accept(result));
        });
    }
    // UI callbacks run on the main thread. A service-owned state can replace
    // the Activity listener without recreating either native peer.
    void setListener(Listener value) { listener = java.util.Objects.requireNonNull(value); }
    private void publishSignaling() {
        int state = signalState;
        // Only expose the public device ID, never the identity's @password suffix.
        String deviceId = identity.split("@", 2)[0];
        ui(() -> listener.signaling(state, deviceId));
    }
    // Reuse the system trust export only within this process, for at most five
    // minutes. Never reuse a previous-process file or bypass TLS verification.
    private static long trustExportAt;
    private File exportTrust() throws Exception {
        File output = new File(context.getNoBackupFilesDir(), "trusted-roots.pem");
        long now = android.os.SystemClock.elapsedRealtime();
        if (trustExportAt > 0 && now - trustExportAt < 300000 && output.isFile() && output.length() > 0) return output;
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        StringBuilder pem = new StringBuilder();
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager trust) {
                for (X509Certificate certificate : trust.getAcceptedIssuers()) {
                    pem.append("-----BEGIN CERTIFICATE-----\n")
                            .append(Base64.encodeToString(certificate.getEncoded(), Base64.NO_WRAP))
                            .append("\n-----END CERTIFICATE-----\n");
                }
            }
        }
        if (pem.length() == 0) throw new IllegalStateException("Empty Android trust store");
        Files.write(output.toPath(), pem.toString().getBytes(StandardCharsets.US_ASCII));
        trustExportAt = now;
        return output;
    }
    private void execute(Runnable task) { RTC.execute(() -> { if (!closed) task.run(); }); }
    private void ui(Runnable task) { main.post(() -> { if (!closed) task.run(); }); }
    private void fail(String reason) {
        ui(() -> {
            if (remote.isEmpty()) listener.signalingEnded(reason);
            else listener.ended(reason);
            close();
        });
    }
    private void join(String deviceId) {
        if (handle == 0 || joining) return;
        joining = true;
        if (!nConnect(handle, deviceId, remote, password, expectedKey, savedCredential)) fail(L10n.tr("无法发起远程连接"));
        password = "";
    }
    // Called on arbitrary native callback threads; borrowed payloads were copied by JNI.
    @SuppressWarnings("unused") private void onNativeEvent(int type, byte[] bytes) {
        execute(() -> {
            String value = new String(bytes, StandardCharsets.UTF_8);
            try {
                if (type == 3) {
                    if (value.contains("@")) {
                        identity = value;
                        secrets.put(scope, identity);
                    } else if (!identity.startsWith(value + "@")) identity = value;
                    publishSignaling(); return;
                }
                if (type == 6) {
                    if (!viewOnly) ui(() -> { if (!viewOnly) listener.clipboard(value); });
                    return;
                }
                JSONObject event = new JSONObject(value);
                if (type == 1) {
                    int status = event.getInt("status");
                    if (!event.getBoolean("controller")) {
                        long generation=event.optLong("generation");
                        if(signalGeneration!=generation){signalGeneration=generation;presenceRequested=false;}
                        signalState = status;
                        signalReady = status == 1;
                        if (signalReady && remote.isEmpty()) main.removeCallbacks(timeout);
                        publishSignaling();
                    }
                    if (connected) return; // ICE and media have an independent lifetime.
                    if (status == 6) fail(L10n.tr("服务器 TLS 证书校验失败"));
                    else if (status == 2) fail(L10n.tr("服务器登录失败，请检查服务器地址和网络"));
                    else if (status >= 3 && connected) {
                        // Signaling can reconnect independently from the existing ICE/media session.
                        // MiniRTC re-reports authorized tickets/routes after login; do not tear down
                        // a live terminal or desktop just because WSS temporarily dropped.
                        ui(() -> listener.status(L10n.tr("信令暂时中断，正在恢复；远程会话保持中")));
                    } else if (!remote.isEmpty() && (status == 0 || status == 4)) ui(() -> listener.status(L10n.tr("正在连接信令服务器…")));
                } else if (type == 11 && !connected && remote.equals(event.optString("transmission_id"))) {
                    remoteUnresponsive = "REMOTE_UNRESPONSIVE".equals(event.optString("error_code"));
                    if (!remoteUnresponsive) {
                        String progress = "checking".equals(event.optString("status"))
                            ? L10n.tr("正在确认设备状态…") : L10n.tr("正在建立远程连接");
                        ui(() -> listener.status(progress));
                    }
                } else if (type == 2) {
                    int status = event.getInt("status");
                    String detail = event.optString("detail");
                    if (direct && detail.startsWith("HostKeyChanged:")) {
                        ui(() -> { listener.hostKeyChanged(expectedKey,detail.substring(15)); close(); });
                        return;
                    }
                    if (status == 1) {
                        if (connected) return; // Repeated transport readiness is the same desktop session.
                        verifiedKey = detail;
                        connected = true; main.removeCallbacks(timeout);
                        nReady(handle,toolOnly?null:resolutionStore.load(host,port,remote).toString().getBytes(StandardCharsets.UTF_8));
                        if(!toolOnly){audio = new AudioPlayer();audio.setEnabled(audioEnabled);}
                        nControl(handle, 2, !toolOnly&&audioEnabled?1:0);
                        ui(() -> { listener.connected(); if(!closed){statisticsTick.run();fileTick.run();
                            if(toolOnly){terminal.connected(android.os.SystemClock.elapsedRealtime());terminalTick.run();}
                        } });
                    } else if (status == 0 || status == 2) ui(() -> listener.status(L10n.tr("正在建立安全连接…")));
                    else if (status == 6) ui(() -> { listener.passwordRejected(); close(); });
                    else {
                        String[] reasons = {"", "", "", L10n.tr("连接已断开"), L10n.tr("连接失败"), L10n.tr("远端已关闭连接"),
                                L10n.tr("远端密码错误"), L10n.tr("找不到该设备 ID"), L10n.tr("远端当前不可用")};
                        if (remoteUnresponsive && status == 8) fail(L10n.tr("对端未响应，请确认设备在线后重试。"));
                        else if (direct && status == 4) {
                            String[] lines = (detail.isEmpty() ? "IP 直连失败，请检查电脑的直连地址和网络。" : detail).split("\n");
                            for (int i = 0; i < lines.length; i++) lines[i] = L10n.tr(lines[i]);
                            fail(String.join("\n", lines));
                        }
                        else fail(status >= 0 && status < reasons.length ? reasons[status] : L10n.tr("连接已结束"));
                    }
                } else if (type == 4) {
                    if("relative_input_error".equals(event.optString("type"))){fail(L10n.tr("相对鼠标发送失败，连接已停止，请重新连接"));return;}
                    if("touch_input_error".equals(event.optString("type"))){fail(L10n.tr("触控帧发送失败，连接已停止，请重新连接"));return;}
                    if("touch_input_status".equals(event.optString("type"))){
                        long seq=event.optLong("seq",0);boolean accepted=event.optBoolean("accepted",false);
                        boolean recovered=touchRecovery.ack(seq,accepted);
                        android.util.Log.i("CrossDeskTouch","status seq="+seq+" accepted="+accepted+" route="+event.optString("route","unknown")+" win32="+event.optLong("win32_error",0)+" recovery="+touchRecovery.pending());
                        boolean obsolete=touchRecoveryThrough!=0&&(int)(seq-touchRecoveryThrough)<=0;
                        if(!accepted&&!obsolete&&touchRecovery.begin()){
                            // Do not turn a rejected gesture into permanent capability loss.
                            // Block old queued frames and wait for a real, seq-matched cancel ACK.
                            long barrier=nTouchBarrier(handle,touchDisplay);touchRecovery.barrier(barrier);
                            if(barrier!=0)touchRecoveryThrough=barrier;
                            String error=event.optString("error")+" · seq="+seq+" · "+event.optString("route","unknown")+" · Win32="+event.optLong("win32_error",0);
                            ui(()->listener.controlFeedback(L10n.tr("远端触控输入失败")+": "+error+"；正在确认手势释放"));
                            long generation=touchRecovery.generation();
                            main.postDelayed(()->{if(!closed&&touchRecovery.pending()&&touchRecovery.generation()==generation)listener.controlFeedback("触控释放未获确认，请重新连接；不会继续注入触控");},3000);
                        }
                        if(recovered)ui(()->listener.controlFeedback("触控手势已安全释放，请重新落指操作"));
                        event.put("touch_recovery_pending",touchRecovery.pending());
                    }
                    if("deskhub_preview_status".equals(event.optString("type")))streamSettingsAcknowledged(event);
                    if(event.optInt("type",-1)==14){
                        networkStatistics.receiveRemoteEncoder(event.getJSONObject("video_codec").getString("encoder"));
                        return;
                    }
                    JSONObject info=event.optJSONObject("host_info");
                    if(info!=null){
                        supportsTextInput=info.optBoolean("supports_text_input",false);
                        supportsNativeTouch=info.optBoolean("supports_native_touch",false);
                        supportsRelativeMouse=info.optBoolean("supports_relative_mouse",false);
                        // Keep the legacy extended-touch advertisement for old peers;
                        // the merged wire prefers supports_native_touch.
                        Object touchVersion=info.opt("touch_input_version"),touchMaximum=info.opt("max_touch_contacts");
                        boolean legacyTouch=Boolean.TRUE.equals(info.opt("supports_touch_input"))
                            &&(touchVersion instanceof Integer||touchVersion instanceof Long)&&((Number)touchVersion).longValue()==1
                            &&(touchMaximum instanceof Integer||touchMaximum instanceof Long)&&((Number)touchMaximum).longValue()>=10;
                        boolean touchCap=supportsNativeTouch||legacyTouch;
                        boolean lostTouch=touchRecovery.enabled()&&!touchCap;
                        touchRecovery.advertised(touchCap);
                        if(lostTouch)touchFrame(touchDisplay,true,new JSONArray());
                        supportsPreview=info.optBoolean("supports_deskhub_preview",false);
                        supportsPreviewResolution=info.optBoolean("supports_deskhub_resolution",false);
                        supportsPreviewBandwidth=info.optBoolean("supports_deskhub_bandwidth",false);
                        java.util.Set<String> operations=new java.util.HashSet<>();
                        JSONArray advertised=info.optJSONArray("supports_system_operations");
                        if(info.optInt("system_operations_version",0)==1&&advertised!=null)
                            for(int i=0;i<advertised.length();i++){
                                String operation=advertised.optString(i,"");
                                if(validSystemOperation(operation))operations.add(operation);
                            }
                        systemOperations=java.util.Collections.unmodifiableSet(operations);
                    }
                    ui(() -> {
                        if(event.optInt("type",-1)==10){
                            privacyScreen.receive(event,android.os.SystemClock.elapsedRealtime());
                            listener.privacyChanged();
                        } else if(event.optInt("type",-1)==5){
                            JSONObject service=event.optJSONObject("service_status");
                            privacyScreen.setInteractiveStage(service==null?"":service.optString("interactive_stage",""));
                            listener.privacyChanged();
                        }
                        if(toolOnly&&"automation_result".equals(event.optString("type"))){
                            long requestId=event.optLong("id",-1);String appOperation=quickAppOperation(requestId);
                            if(!appOperation.isEmpty()){try{event.put("operation",appOperation);}catch(org.json.JSONException ignored){}listener.quickApps(event);return;}
                        }
                        if(toolOnly){
                            terminal.receive(event,android.os.SystemClock.elapsedRealtime());
                            if(event.optJSONObject("host_info")!=null&&supportsPreview)
                                streamSettings(0,1,30,0,false,0,0,0,nextStreamRequestId());
                        }
                        listener.data(event);
                    });
                }
                else if (type == 5) {
                    int width = event.getInt("width"), height = event.getInt("height");
                    ui(() -> listener.videoSize(width, height));
                } else if (type == 7) networkStatistics.receive(new RemoteNetworkStatistics.Report(event),RemoteNetworkStatistics.now());
                else if (type == 8 && signalReady) ui(() -> listener.announcement(event));
                else if (type == 9 && signalReady && presenceRequested) {
                    long generation=event.optLong("generation");
                    if(generation==signalGeneration)ui(()->{if(generation==signalGeneration)listener.presence(event);});
                } else if(type==10){
                    String name=event.getString("name"),path=event.optString("path");
                    double progress=event.getDouble("progress");boolean sending=event.getBoolean("sending");
                    ui(()->{if(sending&&(progress<0||progress>=1))sendingFile=false;
                        listener.fileTransfer(name,progress,sending,path.isEmpty()?null:new File(path));});
                }
            } catch (Exception error) {
                if (type == 3) fail(L10n.tr("设备身份保存失败，请检查安全存储"));
            }
        });
    }
    @SuppressWarnings("unused") private void onNativeAudio(byte[] pcm) {
        AudioPlayer player = audio;
        if (!closed && player != null) player.offer(pcm);
    }
    @SuppressWarnings("unused") private void onNativeVideoFrame(long id,double latency,int width,int height){
        if(!closed)networkStatistics.frame(id,latency,width,height,RemoteNetworkStatistics.now());
    }
    boolean supportsSystemAction(String operation){return systemOperations.contains(operation);}
    boolean supportsStreamSettings(){return supportsPreview;}
    boolean supportsStreamResolution(){return supportsPreview&&supportsPreviewResolution;}
    boolean supportsStreamBitrate(){return supportsPreview&&supportsPreviewBandwidth;}
    private static boolean validRequestId(long id){return id>0&&id<=0xffffffffL;}
    private static boolean validSystemOperation(String operation){
        return "status".equals(operation)||"lock".equals(operation)||"send_sas".equals(operation)
            ||"reboot".equals(operation)||"shutdown".equals(operation)||"speaker_mute".equals(operation)
            ||"lock_on_disconnect".equals(operation);
    }
    /** Returns queued, not remote success; automation_result is delivered to Listener.data. */
    boolean systemAction(String operation,boolean enabled,boolean restoreOnDisconnect,long requestId){
        if(closed||!connected||!validRequestId(requestId)||!validSystemOperation(operation)
                ||(!"status".equals(operation)&&viewOnly)||!supportsSystemAction(operation))return false;
        try{
            JSONObject arguments=new JSONObject().put("operation",operation);
            if("speaker_mute".equals(operation))arguments.put("enabled",enabled).put("restore_on_disconnect",restoreOnDisconnect);
            else if("lock_on_disconnect".equals(operation))arguments.put("enabled",enabled);
            JSONObject request=new JSONObject().put("type","automation").put("version",1).put("id",requestId)
                .put("method","system").put("arguments",arguments);
            sendExtended(request,()->extendedFailure("automation_result",requestId));return true;
        }catch(org.json.JSONException impossible){return false;}
    }
    boolean systemAction(String operation,boolean enabled,long requestId){return systemAction(operation,enabled,true,requestId);}
    boolean querySystemCapabilities(long requestId){
        if(closed||!connected||!validRequestId(requestId))return false;
        try{
            sendExtended(new JSONObject().put("type","automation").put("version",1).put("id",requestId)
                .put("method","capabilities"),()->extendedFailure("automation_result",requestId));return true;
        }catch(org.json.JSONException impossible){return false;}
    }
    /** One sequence for foreground stream changes and internal background audio refreshes. */
    long nextStreamRequestId(){
        synchronized(streamLock){streamRequestId=(streamRequestId+1)&0xffffffffL;if(streamRequestId==0)streamRequestId=1;return streamRequestId;}
    }
    /** Existing v2 subscription; caller handles ACK/persistence, IDs come from nextStreamRequestId. */
    boolean streamSettings(int fps,int quality,int frameRate,int preference,boolean audio,
            int width,int height,int bitrate,long requestId){
        synchronized(streamLock){
            boolean dimensions=width==0&&height==0||width>=2&&height>=2&&width<=16384&&height<=16384;
            if(closed||!connected||!supportsPreview||!validRequestId(requestId)||!dimensions
                    ||(fps!=0&&fps!=1&&fps!=8&&fps!=15&&fps!=60)||quality<0||quality>2
                    ||(frameRate!=30&&frameRate!=60)||preference<0||preference>2||bitrate<0||bitrate>100000000
                    ||((width!=0||height!=0)&&!supportsPreviewResolution)||(bitrate!=0&&!supportsPreviewBandwidth)
                    ||(streamSubmittedId!=0&&(int)(requestId-streamSubmittedId)<=0))return false;
            try{
                JSONObject request=new JSONObject().put("type","deskhub_preview").put("version",2).put("request_id",requestId)
                    .put("fps",fps).put("quality",quality).put("frame_rate",frameRate).put("preference",preference)
                    .put("audio",audio).put("width",width).put("height",height);
                if(supportsPreviewBandwidth)request.put("max_bitrate_bps",bitrate);
                byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
                StreamArguments current=new StreamArguments(fps,quality,frameRate,preference,audio,width,height,bitrate);
                // A queued request is not an applied subscription. Audio-only
                // refreshes must never recycle a rejected/expired video choice.
                streamPending.put(requestId,current);streamSubmittedId=requestId;
                while(streamPending.size()>32)streamPending.remove(streamPending.keySet().iterator().next());
                main.postDelayed(()->streamSettingsExpired(requestId),5000);
                if(streamRequestId==0||(int)(requestId-streamRequestId)>0)streamRequestId=requestId;
                audioEnabled=audio;AudioPlayer player=this.audio;if(player!=null)player.setEnabled(audio);
                execute(()->{
                    if(!connected||!nExtendedControl(handle,bytes)){
                        streamSettingsExpired(requestId);
                        ui(()->extendedFailure("deskhub_preview_status",requestId));
                    }
                });return true;
            }catch(org.json.JSONException impossible){return false;}
        }
    }
    void streamSettingsExpired(long requestId){synchronized(streamLock){streamPending.remove(requestId);}}
    private void streamSettingsAcknowledged(JSONObject reply){
        Object rawId=reply.opt("request_id"),rawAccepted=reply.opt("accepted");
        if(!(rawId instanceof Integer)&&!(rawId instanceof Long)||!(rawAccepted instanceof Boolean))return;
        long requestId=((Number)rawId).longValue();if(!validRequestId(requestId))return;
        synchronized(streamLock){
            StreamArguments confirmed=streamPending.remove(requestId);
            if(confirmed==null||!Boolean.TRUE.equals(rawAccepted))return;
            if(streamAppliedId==0||(int)(requestId-streamAppliedId)>0){
                streamApplied=confirmed;streamAppliedId=requestId;
                // Backgrounding before the very first subscription ACK used
                // legacy audio; correct that race only once its real config is known.
                if(requestId==streamSubmittedId&&confirmed.audio!=audioEnabled)control(2,audioEnabled?1:0);
            }
        }
    }
    private void sendExtended(JSONObject request,Runnable failed){
        byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
        boolean readOnly="capabilities".equals(request.optString("method"))
            ||"status".equals(request.optJSONObject("arguments")==null?"":request.optJSONObject("arguments").optString("operation"))
            ||"deskhub_preview".equals(request.optString("type"));
        execute(()->{if(!connected||(!readOnly&&viewOnly)||!nExtendedControl(handle,bytes))ui(failed);});
    }
    private void extendedFailure(String type,long requestId){
        try{
            JSONObject reply=new JSONObject().put("type",type).put("version",type.equals("automation_result")?1:2);
            if(type.equals("automation_result"))reply.put("id",requestId).put("ok",false).put("error","SEND_FAILED");
            else reply.put("request_id",requestId).put("accepted",false);
            listener.data(reply);
        }catch(org.json.JSONException ignored){ }
    }
    void videoSettings(RemoteVideoSettings.Values settings,long requestId){
        if(!settings.valid()||requestId<0||requestId>0xffffffffL)return;
        execute(()->{if(connected&&!nVideoSettings(handle,settings.quality,settings.frameRate,settings.preference,requestId))ui(()->listener.data(settings.status(requestId,false)));});
    }
    void displayResolution(RemoteDisplayResolutions.Request request){
        execute(()->{if(viewOnly||!connected||!nDisplayResolution(handle,request.displayId,request.displayKey,request.mode.width,request.mode.height,request.id))ui(()->listener.displayResolutionFailed(request.id));});
    }
    void rememberDisplayResolution(RemoteDisplayResolutions.Display display){
        if(!closed&&connected)resolutionStore.remember(host,port,remote,display);
    }
    void announcementRequest(JSONObject request,String requestId){
        byte[] bytes=request.toString().getBytes(StandardCharsets.UTF_8);
        execute(()->{if(!signalReady||identity.isEmpty()||!nAnnouncementRequest(handle,bytes))ui(()->listener.announcementFailed(requestId));});
    }
    void presenceRequest(JSONArray ids){
        // Own the caller's list before crossing to the serialized RTC executor.
        String devices=ids.toString();
        execute(()->{
            if(!signalReady||identity.isEmpty())return;
            try{
                JSONObject request=new JSONObject().put("type","recent_connections_presence")
                    .put("user_id",identity.split("@",2)[0]).put("devices",new JSONArray(devices)).put("subscribe",true);
                if(nPresenceRequest(handle,request.toString().getBytes(StandardCharsets.UTF_8)))presenceRequested=true;
            }catch(org.json.JSONException ignored){ }
        });
    }
    void surface(Surface value) { execute(() -> { surface = value; if (handle != 0) nSurface(handle, value); }); }
    void pointer(float x, float y, int flag, int wheel) { execute(() -> { boolean release=flag==2||flag==4||flag==6; if (connected && (!viewOnly || release)) nPointer(handle, x, y, flag, wheel); }); }
    void pointerRelative(int flag, float dx, float dy, int wheel) {
        if (viewOnly) return;
        execute(() -> {
            if (connected && supportsRelativeMouse) nPointerRelative(handle, flag, dx, dy, wheel);
        });
    }
    static native String gameLayout(byte[] request);
    boolean supportsNativeTouch() { return supportsNativeTouch; }
    boolean touchRecoveryPending(){return touchRecovery.pending();}
    long touchGeneration(){return touchRecovery.generation();}
    /** Copies a complete frame before crossing the ordered RTC executor. */
    boolean touchFrame(int displayId,boolean cancel,JSONArray contacts){
        return touchFrame(displayId,cancel,contacts,touchRecovery.generation());
    }
    boolean touchFrame(int displayId,boolean cancel,JSONArray contacts,long generation){
        if(generation!=touchRecovery.generation())return false;
        if(closed||!connected||displayId<0||displayId>7||contacts==null
                ||(cancel?contacts.length()!=0:contacts.length()==0||contacts.length()>10)
                ||(!cancel&&(!touchRecovery.enabled()||viewOnly)))return false;
        // A dedicated force-cancel barrier is already in flight.
        if(touchRecovery.pending())return cancel;
        try{
            JSONArray copy=new JSONArray();long seen=0;
            for(int i=0;i<contacts.length();i++){
                JSONObject contact=contacts.optJSONObject(i);if(contact==null||contact.length()!=4)return false;
                for(String key:new String[]{"id","phase","x","y"}){
                    Object value=contact.opt(key);if(!(value instanceof Integer)&&!(value instanceof Long))return false;
                }
                long id=contact.getLong("id"),phase=contact.getLong("phase"),x=contact.getLong("x"),y=contact.getLong("y");
                if(id<0||id>31||phase<0||phase>2||x<0||x>65535||y<0||y>65535||(seen&(1L<<id))!=0)return false;
                seen|=1L<<id;
                copy.put(new JSONObject().put("id",id).put("phase",phase).put("x",x).put("y",y));
            }
            byte[] bytes=copy.toString().getBytes(StandardCharsets.UTF_8);touchDisplay=displayId;
            execute(()->{
                if(!connected||touchRecovery.pending()||generation!=touchRecovery.generation())return;
                // A transition may have happened after enqueue. Replace a stale
                // input frame with release, never strand an accepted DOWN.
                boolean release=cancel||!supportsNativeTouch||viewOnly;
                byte[] payload=release?"[]".getBytes(StandardCharsets.UTF_8):bytes;
                if(!nTouchFrame(handle,displayId,release,payload))fail(L10n.tr("触控帧发送失败，连接已停止，请重新连接"));
            });return true;
        }catch(org.json.JSONException invalid){return false;}
    }
    boolean supportsRelativeMouse(){return supportsRelativeMouse;}
    void relativePointer(int dx,int dy,int flag,int wheel){
        if(dx < -32767 || dx > 32767 || dy < -32767 || dy > 32767 || flag < 0 || flag > 8 || wheel < -120 || wheel > 120)return;
        execute(()->{boolean release=flag==2||flag==4||flag==6;
            if(connected&&(supportsRelativeMouse||release)&&(!viewOnly||release))nRelativePointer(handle,dx,dy,flag,wheel);
        });
    }
    void touch(float[] points) {
        if (viewOnly) return;
        execute(() -> { if (connected && supportsNativeTouch) nTouch(handle, touchDisplay, points); });
    }
    void gameInput(int control, float x, float y, int binding) {
        if (viewOnly) return;
        execute(() -> {
            if (connected && (control != 2 || supportsRelativeMouse))
                nGameInput(handle, control, x, y, binding, supportsRelativeMouse);
        });
    }
    void key(int code, boolean down) { execute(() -> { if (connected && (!viewOnly || !down)) nKey(handle, code, down); }); }
    void viewOnly(boolean value) { viewOnly=value;if(value)touchFrame(touchDisplay,true,new JSONArray()); }
    boolean viewOnly() { return viewOnly; }
    void audioEnabled(boolean value) { audioEnabled=value; control(2,value?1:0); }
    void chord(int code,int[] modifiers) {
        if(closed||!connected||viewOnly)return;
        int[] keys=RemoteShortcuts.normalize(modifiers);
        execute(()->{
            if(!connected||viewOnly)return;
            try{for(int modifier:keys)nKey(handle,modifier,true);nKey(handle,code,true);}
            finally{nKey(handle,code,false);for(int i=keys.length-1;i>=0;i--)nKey(handle,keys[i],false);}
        });
    }
    void chord(int code, int[] addedModifiers, boolean releaseKey) {
        if (viewOnly || closed || !connected) return;
        execute(() -> {
            if (!connected) return;
            try {
                for (int modifier : addedModifiers) nKey(handle, modifier, true);
                nKey(handle, code, true);
            } finally {
                if (releaseKey) nKey(handle, code, false);
                for (int i = addedModifiers.length - 1; i >= 0; i--) nKey(handle, addedModifiers[i], false);
            }
        });
    }
    boolean textEdit(int deletions,String text) {
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
        boolean unicode=supportsTextInput;
        if(viewOnly||closed||!connected||deletions<0||deletions>4096||bytes.length>16*1024||text.indexOf('\0')>=0)return false;
        if(!unicode)for(char ch:text.toCharArray())if(KeyMap.ascii(ch)==0)return false;
        // Validate the entire edit before deleting anything. One RTC task preserves order.
        execute(()->{
            if(!connected||viewOnly)return;
            for(int i=0;i<deletions;i++){nKey(handle,8,true);nKey(handle,8,false);}
            if(unicode){if(bytes.length>0)nText(handle,bytes);}
            else for(char ch:text.toCharArray()){
                int code=KeyMap.ascii(ch);boolean shift=(code&0x100)!=0;
                if(shift)nKey(handle,16,true);nKey(handle,code&255,true);nKey(handle,code&255,false);if(shift)nKey(handle,16,false);
            }
        });
        return true;
    }
    void control(int type, int value) {
        if(type==2){
            synchronized(streamLock){
                audioEnabled=value!=0;AudioPlayer player=audio;if(player!=null)player.setEnabled(audioEnabled);
                StreamArguments current=streamApplied;
                if(current!=null&&connected&&supportsPreview){
                    // A negotiated subscription owns sender audio; the legacy
                    // audio_capture message is ignored by subscribed hosts.
                    streamSettings(current.fps,current.quality,current.frameRate,current.preference,audioEnabled,
                        current.width,current.height,current.bitrate,nextStreamRequestId());
                    return;
                }
                // Enqueue while holding the same lock as subscriptions so a
                // later initial subscription cannot overtake this transition.
                execute(()->{if(connected)nControl(handle,2,value);});return;
            }
        }
        execute(() -> { if (connected && (!viewOnly || type==4)){nControl(handle, type, value);if(type==4){touchDisplay=value;networkStatistics.resetVideo();}} });
    }
    void lockPrivacy() { if(!viewOnly)sendPrivacy(true); }
    void togglePrivacy() { if(!viewOnly)sendPrivacy(false); }
    private void sendPrivacy(boolean lock) {
        if (viewOnly || closed || !connected) return;
        boolean enable=!privacyScreen.active();
        long request=privacyScreen.begin(android.os.SystemClock.elapsedRealtime(),lock);
        if(request<0)return;
        listener.privacyChanged();
        execute(()->{if(connected&&!viewOnly&&!nPrivacy(handle,lock?3:enable?1:2,true))ui(()->{
            privacyScreen.failed(request);listener.privacyChanged();
        });});
    }
    void sendClipboard(byte[] bytes) {
        if(viewOnly)return;
        execute(() -> {
            boolean sent = connected && !viewOnly && nClipboard(handle, bytes);
            ui(() -> listener.controlFeedback(sent ? L10n.tr("已发送，请在远端粘贴") : L10n.tr("指令发送失败，请重试")));
        });
    }
    void secureAttention(){if(viewOnly)return;execute(()->{
        boolean sent=connected&&!viewOnly&&nSecureAttention(handle);
        ui(()->listener.controlFeedback(sent?L10n.tr("已发送 Ctrl+Alt+Del"):L10n.tr("指令发送失败，请重试")));
    });}
    void sendFile(android.net.Uri uri){
        if(closed||viewOnly)return;
        if(sendingFile){listener.controlFeedback(L10n.tr("请等待当前文件发送完成"));return;}
        sendingFile=true;listener.fileTransfer(L10n.tr("正在读取所选文件…"),0,true,null);
        documents.prepare(uri,new SessionDocuments.Prepared(){
            public void ready(File file,String name){execute(()->{
                if(!connected||viewOnly||!nSendFile(handle,file.getAbsolutePath(),name.getBytes(StandardCharsets.UTF_8))){
                    file.delete();ui(()->{sendingFile=false;listener.fileTransfer(name,-1,true,null);});
                }
            });}
            public void failed(){ui(()->{sendingFile=false;listener.fileTransfer(L10n.tr("所选文件（无法读取或空间不足）"),-1,true,null);});}
        });
    }
    void saveFile(File file,android.net.Uri destination){
        if(closed)return;
        documents.save(file,destination,success->ui(()->listener.controlFeedback(success?L10n.tr("文件已保存"):L10n.tr("文件保存失败，请重试"))));
    }
    @Override public void close() {
        if (closed) return;
        closed = true; main.removeCallbacks(timeout);main.removeCallbacks(statisticsTick);main.removeCallbacks(fileTick);
        main.removeCallbacks(terminalTick);terminal.disconnected();terminal.changed=()->{};
        synchronized(this){for(Runnable pending:quickAppTimeouts.values())main.removeCallbacks(pending);quickAppTimeouts.clear();pendingQuickAppOperations.clear();}
        RTC.execute(() -> {
            main.removeCallbacks(timeout);
            if (audio != null) { audio.close(); audio = null; }
            password = "";
            if (handle != 0) { nDestroy(handle); handle = 0; }
            documents.close();
            surface = null;
        });
    }
    static native boolean nValidAppVersion(String version);
    static native boolean nHasAppUpdate(String version, byte[] releaseJson);
    static native String nCheckMobileUpdate(String version, byte[] releaseJson);
    private static native long nCreate(NativeSession owner, String host, int port, String identity, String logs, String roots, String trustKey, boolean controllerOnly);
    private static native String nGenerateTrustKey();
    private static native String nTrustInfo(String seed, String deviceId);
    static native String directEndpoint(String input);
    static native boolean isDomainEndpoint(String input);
    private static native boolean nConnect(long handle, String identity, String remote, String password, String expectedKey, boolean saved);
    private static native void nReady(long handle,byte[] displayResolutions);
    private static native void nTouch(long handle, int display, float[] points);
    private static native void nPointer(long handle, float x, float y, int flag, int wheel);
    private static native void nRelativePointer(long handle,int dx,int dy,int flag,int wheel);
    private static native boolean nTouchFrame(long handle,int displayId,boolean cancel,byte[] contacts);
    private static native long nTouchBarrier(long handle,int displayId);
    private static native void nGameInput(long handle, int control, float x, float y, int binding, boolean relative);
    private static native void nPointerRelative(long handle,int flag,float dx,float dy,int wheel);
    private static native void nKey(long handle, int code, boolean down);
    private static native void nText(long handle,byte[] text);
    private static native void nControl(long handle, int type, int value);
    private static native boolean nDisplayResolution(long handle,int displayId,String displayKey,int width,int height,long requestId);
    private static native boolean nVideoSettings(long handle,int quality,int frameRate,int preference,long requestId);
    private static native boolean nExtendedControl(long handle,byte[] request);
    private static native boolean nAnnouncementRequest(long handle,byte[] data);
    private static native boolean nPresenceRequest(long handle,byte[] data);
    private static native boolean nClipboard(long handle, byte[] data);
    private static native boolean nSecureAttention(long handle);
    private static native boolean nPrivacy(long handle,int flag,boolean blockLocalInput);
    private static native void nFileDirectory(long handle,String directory);
    private static native boolean nSendFile(long handle,String path,byte[] name);
    private static native boolean nPumpFiles(long handle);
    private static native void nSurface(long handle, Surface surface);
    private static native void nVerifySignaling(long handle);
    private static native void nDestroy(long handle);
}
