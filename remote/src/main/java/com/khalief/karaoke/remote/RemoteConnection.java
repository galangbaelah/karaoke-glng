package com.khalief.karaoke.remote;

import android.content.Context;
import android.content.SharedPreferences;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONObject;

import java.net.URI;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * v2.3.0: koneksi WebSocket Remote ke TV dipindah dari WebView ke
 * native. WebView ditidurkan Android saat layar HP mati (timer JS
 * dibekukan), jadi heartbeat/reconnect di app.js berhenti dan
 * pairing lepas sesudah beberapa lagu walau WakeLock/WifiLock jalan.
 * Di sini heartbeat memakai ScheduledExecutorService native di
 * KeepAliveService, tetap jalan saat layar mati.
 *
 * Protokol sama persis dengan jalur web: auth role=phone + code +
 * session, hello, get_state, state, ping/pong. Token sesi disimpan
 * di SharedPreferences per IP TV. Event diteruskan ke UI lewat
 * Listener hanya saat activity foreground; snapshot state terakhir
 * selalu disimpan untuk ditarik UI saat bangun.
 */
public class RemoteConnection {

    public interface Listener {
        /** JSON mentah dari TV (hello/state/dll). */
        void onMessage(String json);
        /** Soket tertutup: code/reason dari server (4001 = auth). */
        void onClosed(int code, String reason);
    }

    private static final long PING_MS = 15000;
    private static final long TIMEOUT_MS = 40000;

    private final Context appCtx;
    private final ScheduledExecutorService exec =
            Executors.newSingleThreadScheduledExecutor();
    private volatile Listener listener;
    private volatile WebSocketClient socket;
    private volatile boolean wantConnected = false;
    private volatile boolean accepted = false;
    private volatile boolean connecting = false;
    private volatile boolean authFailed = false;
    private volatile long lastMsgAt = 0;
    private volatile String lastStateJson = "";
    private volatile String host = "";
    private volatile int httpPort = 8080;
    private volatile String code = "";
    private int reconnectDelayMs = 1000;
    private int authFailCount = 0;
    private ScheduledFuture<?> heartbeatTask;
    private ScheduledFuture<?> reconnectTask;

    public RemoteConnection(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
    }

    public void setListener(Listener l) { listener = l; }
    public String getStateSnapshot() { return lastStateJson; }
    public boolean isAccepted() { return accepted; }

    /* v2.4.0: status koneksi utuh buat UI (3 warna jujur).
       Dulu UI cuma menerima snapshot state; kalau snapshot kosong/
       terlambat, titik tetap merah padahal pairing jalan. */
    public String getStatusJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("type", "_status");
            o.put("connected", accepted && !lastStateJson.isEmpty());
            o.put("connecting", connecting || (accepted && lastStateJson.isEmpty()));
            o.put("authFailed", authFailed);
            if (accepted && lastStateJson != null && lastStateJson.length() > 0) {
                o.put("state", new JSONObject(lastStateJson));
            }
            return o.toString();
        } catch (Exception e) {
            return "{\"type\":\"_status\",\"connected\":false,"
                    + "\"connecting\":true,\"authFailed\":false}";
        }
    }

    /* Minta state segar ke TV sekarang (UI bangun / halaman siap). */
    public void syncNow() {
        if (accepted) send("{\"type\":\"sync\"}");
    }

    private SharedPreferences prefs() {
        return appCtx.getSharedPreferences("karaoke_sessions", Context.MODE_PRIVATE);
    }
    private String sessionGet() {
        return prefs().getString("session-" + host, "");
    }
    private void sessionSet(String t) {
        if (t != null && t.length() > 0) {
            prefs().edit().putString("session-" + host, t).apply();
        }
    }
    private void sessionClear() {
        prefs().edit().remove("session-" + host).apply();
    }

    /** Mulai/segarkan koneksi ke TV. Aman dipanggil berulang. */
    public synchronized void connect(String ip, int port, String pairCode) {
        // WebView may retry on page load, resume and network changes.
        // Never replace a healthy socket or reset its retry backoff here.
        if (wantConnected && host.equals(ip) && httpPort == port && (code.equals(pairCode) || (accepted && "".equals(pairCode)))) {
            if (socket != null && android.os.SystemClock.elapsedRealtime() - lastMsgAt > TIMEOUT_MS) {
                expireSocket(socket);
            } else syncNow();
            return;
        }
        cancelTasks();
        lastStateJson = "";
        host = ip == null ? "" : ip;
        httpPort = port > 0 ? port : 8080;
        code = pairCode == null ? "" : pairCode;
        wantConnected = true;
        authFailed = false;
        authFailCount = 0;
        reconnectDelayMs = 1000;
        openSocket();
    }

    public synchronized void restore() {
        if (wantConnected) return;
        String ip = prefs().getString("activeTv", "");
        if (!ip.isEmpty() && prefs().contains("session-" + ip)) {
            connect(ip, prefs().getInt("activePort", 8080), "");
        }
    }

    public synchronized void disconnect() {
        prefs().edit().remove("activeTv").remove("activePort").apply();
        lastStateJson = "";
        wantConnected = false;
        cancelTasks();
        closeSocket();
        accepted = false;
        connecting = false;
    }

    /** Kirim JSON dari UI. False kalau soket belum siap. */
    public boolean send(String json) {
        WebSocketClient s = socket;
        if (s == null || !s.isOpen() || json == null) return false;
        try { s.send(json); return true; } catch (Exception e) { return false; }
    }

    private void cancelTasks() {
        if (heartbeatTask != null) { heartbeatTask.cancel(false); heartbeatTask = null; }
        if (reconnectTask != null) { reconnectTask.cancel(false); reconnectTask = null; }
    }

    private void closeSocket() {
        WebSocketClient s = socket;
        socket = null;
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    private synchronized void openSocket() {
        if (!wantConnected || host.length() == 0) return;
        closeSocket();
        accepted = false;
        lastStateJson = "";
        connecting = true;
        final int wsPort = httpPort + 1;
        WebSocketClient client;
        try {
            client = new WebSocketClient(new URI("ws://" + host + ":" + wsPort)) {
                @Override public void onOpen(ServerHandshake h) {
                    synchronized (RemoteConnection.this) {
                        if (socket != this || !wantConnected) { close(); return; }
                        lastMsgAt = android.os.SystemClock.elapsedRealtime();
                        authenticate();
                    }
                }
                private void authenticate() {
                    try {
                        JSONObject auth = new JSONObject();
                        auth.put("type", "auth");
                        auth.put("role", "phone");
                        auth.put("code", code);
                        auth.put("session", sessionGet());
                        send(auth.toString());
                    } catch (Exception ignored) {}
                }
                @Override public void onMessage(String message) {
                    synchronized (RemoteConnection.this) {
                        if (socket != this || !wantConnected) return;
                        lastMsgAt = android.os.SystemClock.elapsedRealtime();
                        handleMessage(message);
                    }
                }
                @Override public void onClose(int c, String reason, boolean remote) {
                    handleClose(this, c, reason == null ? "" : reason);
                }
                @Override public void onError(Exception ex) {
                    // onClose menyusul; reconnect dijadwalkan di sana.
                }
            };
        } catch (Exception e) {
            scheduleReconnect();
            return;
        }
        socket = client;
        try { client.connect(); } catch (Exception e) { scheduleReconnect(); }
        startHeartbeat();
    }

    private void handleMessage(String message) {
        try {
            JSONObject msg = new JSONObject(message);
            String type = msg.optString("type", "");
            if ("pong".equals(type)) return;
            if ("hello".equals(type) && msg.optBoolean("ok", false)) {
                accepted = true;
                connecting = false;
                authFailed = false;
                authFailCount = 0;
                reconnectDelayMs = 1000;
                String session = msg.optString("session", "");
                if (session.length() > 0) {
                    sessionSet(session);
                    prefs().edit().putString("activeTv", host).putInt("activePort", httpPort).apply();
                }
                send("{\"type\":\"get_state\"}");
            }
            if ("state".equals(type)) lastStateJson = message;
        } catch (Exception ignored) {}
        Listener l = listener;
        if (l != null) l.onMessage(message);
    }

    private synchronized void handleClose(WebSocketClient from, int c, String reason) {
        if (from != socket) return;
        socket = null;
        accepted = false;
        connecting = wantConnected;
        Listener l = listener;
        if (l != null) l.onClosed(c, reason);
        if (!wantConnected) return;
        if (c == 4001 && "too many attempts".equals(reason)) {
            scheduleReconnectAfter(65000);
            return;
        }
        if (c == 4001) {
            authFailCount++;
            if (authFailCount <= 3) {
                scheduleReconnectAfter(5000);
            } else {
                sessionClear();
                wantConnected = false; // UI minta scan ulang
                connecting = false;
                authFailed = true;
            }
            return;
        }
        scheduleReconnect();
    }

    private void scheduleReconnect() {
        int d = reconnectDelayMs;
        reconnectDelayMs = Math.min(15000, reconnectDelayMs * 2);
        scheduleReconnectAfter(d);
    }

    private synchronized void scheduleReconnectAfter(long delayMs) {
        if (reconnectTask != null && !reconnectTask.isDone()) return;
        reconnectTask = exec.schedule(new Runnable() {
            @Override public void run() {
                synchronized (RemoteConnection.this) {
                    reconnectTask = null;
                    if (wantConnected) openSocket();
                }
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private synchronized void expireSocket(WebSocketClient stale) {
        if (socket != stale || android.os.SystemClock.elapsedRealtime() - lastMsgAt <= TIMEOUT_MS) return;
        // A blackholed TCP connection may never finish a close handshake.
        handleClose(stale, 1006, "heartbeat timeout");
        try { stale.closeConnection(1006, "heartbeat timeout"); } catch (Exception ignored) {}
    }

    private void startHeartbeat() {
        if (heartbeatTask != null) heartbeatTask.cancel(false);
        lastMsgAt = android.os.SystemClock.elapsedRealtime();
        heartbeatTask = exec.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                WebSocketClient s = socket;
                if (s == null || !wantConnected) return;
                long idle = android.os.SystemClock.elapsedRealtime() - lastMsgAt;
                if (idle > TIMEOUT_MS) {
                    expireSocket(s);
                    return;
                }
                if (s.isOpen()) {
                    try { s.send("{\"type\":\"ping\"}"); } catch (Exception ignored) {}
                    if (accepted) {
                        try { s.send("{\"type\":\"sync\"}"); } catch (Exception ignored) {}
                    }
                }
            }
        }, PING_MS, PING_MS, TimeUnit.MILLISECONDS);
    }
}
