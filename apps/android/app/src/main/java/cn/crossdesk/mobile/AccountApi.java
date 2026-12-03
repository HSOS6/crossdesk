package cn.crossdesk.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Client for the self-hosted CrossDesk account service.
 *
 * Requests run on one worker thread; every result is delivered on the main
 * thread. The bearer token lives in the Keystore-backed SecretStore, the
 * remaining session fields (name, expiry, base URL) in preferences. Nothing
 * here touches views, so callbacks own the UI update.
 */
final class AccountApi {
    // Same origin as the web client and the signaling proxy, so one certificate
    // covers the page, the account API and the WebSocket.
    static final String DEFAULT_BASE = "https://desk.xinjianya.top";
    private static final String SCOPE = "account-session:v1";

    static final class Device {
        final String id, note, name;
        final boolean online;
        final long lastSeen;

        Device(String id, String note, String name, boolean online, long lastSeen) {
            this.id = id; this.note = note; this.name = name;
            this.online = online; this.lastSeen = lastSeen;
        }

        /** 账号里改过的名字优先，其次是设备自己上报的名字。 */
        String displayName() {
            if (!note.isEmpty()) return note;
            if (!name.isEmpty()) return name;
            return id;
        }
    }

    interface Callback { void done(boolean ok, String error); }

    interface DevicesCallback { void done(boolean ok, String error, List<Device> devices); }

    private final SecretStore secrets;
    private final SharedPreferences preferences;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final List<Device> devices = new ArrayList<>();
    private String username = "", token = "";

    AccountApi(Context context) {
        Context app = context.getApplicationContext();
        secrets = new SecretStore(app);
        preferences = app.getSharedPreferences("account", Context.MODE_PRIVATE);
        username = preferences.getString("username", "");
        try {
            token = secrets.get(SCOPE);
        } catch (Exception error) {
            token = "";
        }
        long expires = preferences.getLong("expiresAt", 0);
        if (!token.isEmpty() && expires > 0 && System.currentTimeMillis() / 1000 >= expires) {
            forget();
        }
        if (token.isEmpty()) username = "";
    }

    boolean signedIn() { return !token.isEmpty(); }

    String username() { return username; }

    String baseUrl() { return preferences.getString("base", DEFAULT_BASE); }

    void baseUrl(String value) {
        String next = value == null ? DEFAULT_BASE : value.trim();
        if (next.isEmpty()) next = DEFAULT_BASE;
        while (next.endsWith("/")) next = next.substring(0, next.length() - 1);
        preferences.edit().putString("base", next).apply();
    }

    List<Device> devices() {
        synchronized (devices) { return new ArrayList<>(devices); }
    }

    int onlineCount() {
        int count = 0;
        synchronized (devices) {
            for (Device device : devices) if (device.online) count++;
        }
        return count;
    }

    void forget() {
        token = ""; username = ""; devices.clear();
        try {
            secrets.remove(SCOPE);
        } catch (Exception ignored) {
        }
        preferences.edit().remove("username").remove("expiresAt").apply();
    }

    void login(String user, String password, Callback callback) {
        authenticate("/api/login", user, password, callback);
    }

    void register(String user, String password, Callback callback) {
        authenticate("/api/register", user, password, callback);
    }

    private void authenticate(String path, String user, String password, Callback callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("username", user.trim());
            body.put("password", password);
        } catch (Exception error) {
            deliver(callback, false, "invalid_request");
            return;
        }
        request("POST", path, body.toString(), true, response -> {
            if (!response.ok) return response;
            String issued = response.json == null ? "" : response.json.optString("token", "");
            if (issued.isEmpty()) {
                response.ok = false;
                response.error = "invalid_response";
                return response;
            }
            token = issued;
            username = response.json.optString("username", user.trim());
            long expires = response.json.optLong("expires_at", 0);
            try {
                secrets.put(SCOPE, issued);
            } catch (Exception ignored) {
            }
            preferences.edit().putString("username", username).putLong("expiresAt", expires).apply();
            return response;
        }, (response, devicesLoaded) -> {
            deliver(callback, response.ok, response.error);
            if (response.ok) refreshDevices(null);
        });
    }

    void logout(Callback callback) {
        if (!signedIn()) {
            deliver(callback, true, "");
            return;
        }
        request("POST", "/api/logout", "", false, response -> response, (response, ignored) -> {
            forget();
            deliver(callback, true, "");
        });
    }

    void refreshDevices(DevicesCallback callback) {
        if (!signedIn()) {
            devices.clear();
            if (callback != null) main.post(() -> callback.done(false, "signed_out", new ArrayList<>()));
            return;
        }
        request("GET", "/api/devices", null, false, response -> {
            if (!response.ok) return response;
            List<Device> parsed = new ArrayList<>();
            JSONArray list = response.json == null ? null : response.json.optJSONArray("devices");
            if (list == null) return response;
            for (int i = 0; i < list.length(); i++) {
                JSONObject entry = list.optJSONObject(i);
                if (entry == null) continue;
                String id = entry.optString("id", "");
                if (id.isEmpty()) continue;
                parsed.add(new Device(id, entry.optString("note", ""),
                        entry.optString("name", ""),
                        entry.optBoolean("online", false), entry.optLong("last_seen", 0)));
            }
            response.devices = parsed;
            return response;
        }, (response, ignored) -> {
            if (response.ok && response.devices != null) {
                synchronized (devices) {
                    devices.clear();
                    devices.addAll(response.devices);
                }
            }
            if (response.httpStatus == 401) forget();
            List<Device> snapshot = devices();
            main.post(() -> {
                if (callback != null) callback.done(response.ok, response.error, snapshot);
            });
        });
    }

    /** 把本机名字推给账号服务；不需要登录，设备不一定属于任何账号。 */
    void announce(String deviceId, String name) {
        if (deviceId == null || deviceId.isEmpty()) return;
        JSONObject body = new JSONObject();
        try {
            body.put("device_id", deviceId);
            body.put("name", name == null ? "" : name);
        } catch (Exception error) {
            return;
        }
        request("POST", "/api/devices/announce", body.toString(), true,
                response -> response, (response, ignored) -> { });
    }

    void addDevice(String deviceId, String note, Callback callback) {
        if (!signedIn()) {
            deliver(callback, false, "signed_out");
            return;
        }
        JSONObject body = new JSONObject();
        try {
            body.put("device_id", deviceId);
            body.put("note", note == null ? "" : note);
        } catch (Exception error) {
            deliver(callback, false, "invalid_request");
            return;
        }
        request("POST", "/api/devices", body.toString(), false, response -> response, (response, ignored) -> {
            if (response.httpStatus == 401) forget();
            deliver(callback, response.ok, response.error);
            if (response.ok) refreshDevices(null);
        });
    }

    void removeDevice(String deviceId, Callback callback) {        if (!signedIn() || deviceId == null || deviceId.isEmpty()) {
            deliver(callback, false, "invalid_request");
            return;
        }
        request("DELETE", "/api/devices/" + deviceId, null, false, response -> response, (response, ignored) -> {
            if (response.ok) {
                devices.removeIf(device -> device.id.equals(deviceId));
            }
            if (response.httpStatus == 401) forget();
            deliver(callback, response.ok, response.error);
        });
    }

    // ---- transport -------------------------------------------------------

    private static final class Response {
        boolean ok;
        String error = "";
        int httpStatus;
        JSONObject json;
        List<Device> devices;
    }

    private interface Transform { Response apply(Response response); }

    private interface Finish { void done(Response response, List<Device> devices); }

    private void request(String method, String path, String body, boolean anonymous,
                         Transform transform, Finish finish) {
        String base = baseUrl();
        String bearer = token;
        worker.execute(() -> {
            Response response = new Response();
            try {
                HttpURLConnection connection = (HttpURLConnection) new URL(base + path).openConnection();
                connection.setRequestMethod(method);
                connection.setConnectTimeout(8000);
                connection.setReadTimeout(10000);
                connection.setRequestProperty("Accept", "application/json");
                if (!anonymous && !bearer.isEmpty())
                    connection.setRequestProperty("Authorization", "Bearer " + bearer);
                if (body != null) {
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    connection.setDoOutput(true);
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                    connection.setFixedLengthStreamingMode(payload.length);
                    try (OutputStream out = connection.getOutputStream()) {
                        out.write(payload);
                    }
                }
                response.httpStatus = connection.getResponseCode();
                InputStream stream = response.httpStatus >= 400 ? connection.getErrorStream() : connection.getInputStream();
                String text = stream == null ? "" : read(stream);
                connection.disconnect();
                if (!text.isEmpty()) {
                    try {
                        response.json = new JSONObject(text);
                    } catch (Exception ignored) {
                        response.json = null;
                    }
                }
                response.ok = response.httpStatus >= 200 && response.httpStatus < 300;
                if (!response.ok) {
                    String code = response.json == null ? "" : response.json.optString("error", "");
                    response.error = code.isEmpty() ? "http_" + response.httpStatus : code;
                }
            } catch (javax.net.ssl.SSLException error) {
                response.ok = false;
                response.error = "tls";
            } catch (Exception error) {
                response.ok = false;
                response.error = "network";
            }
            Response transformed;
            try {
                transformed = transform == null ? response : transform.apply(response);
            } catch (Exception error) {
                response.ok = false;
                response.error = "invalid_response";
                transformed = response;
            }
            Response result = transformed;
            finish.done(result, result.devices);
        });
    }

    private static String read(InputStream stream) throws Exception {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[8192];
        for (int read = stream.read(chunk); read > 0; read = stream.read(chunk))
            buffer.write(chunk, 0, read);
        stream.close();
        return buffer.toString("UTF-8");
    }

    private void deliver(Callback callback, boolean ok, String error) {
        if (callback == null) return;
        main.post(() -> callback.done(ok, error == null ? "" : error));
    }

    void close() { worker.shutdownNow(); }
}
