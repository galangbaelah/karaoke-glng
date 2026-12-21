package com.khalief.karaoke.tv;

import fi.iki.elonen.NanoHTTPD;
import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server karaoke di TV: HTTP port 8080 (UI web + QR + info) dan
 * WebSocket port 8081 (relay perintah HP ke halaman TV dan sebaliknya).
 * Kode ini sengaja bebas dari API Android supaya bisa diuji di JVM biasa.
 */
public class KaraokeServer {

    public interface AssetProvider {
        InputStream open(String path) throws IOException;
    }

    public interface QrProvider {
        byte[] getQrPng() throws Exception;
    }

    /** Mic HP (v1.3.0): suara mentah dari HP diteruskan ke sisi native TV
        untuk diputar via AudioTrack. Server tetap bebas API Android. */
    public interface MicListener {
        void onMicAudio(byte[] data, int length);
        void onMicState(boolean on);
        /** Volume mic 0.0-1.0, berlaku langsung walau mic sedang ON. */
        void onMicVolume(float volume);
    }

    private volatile MicListener micListener;

    public void setMicListener(MicListener l) { micListener = l; }

    public static final int HTTP_PORT = 8080;
    public static final int WS_PORT = 8081;

    /** v1.3.9: pasangan port (HTTP, WS) yang dicoba berurutan. Kalau 8080/8081
        dipakai aplikasi lain di TV, server pindah ke pasangan berikut supaya
        QR tetap muncul, bukan mati diam-diam. */
    public static final int[][] PORT_PAIRS = {{8080, 8081}, {8082, 8083}, {18080, 18081}, {8888, 8889}};

    /* Rotasi kode pairing: selagi tidak ada HP terhubung, kode diganti
       berkala supaya tiap sesi dapat QR baru (minta user 6 Nov 2026).
       Default 30 detik, bisa di-override buat tes:
       -Dkaraoke.code.rotationMs=3000 */
    public static final long CODE_ROTATION_MS = rotationMs();
    public static final long CODE_GRACE_MS = 60000;

    private static long rotationMs() {
        try {
            return Long.parseLong(System.getProperty("karaoke.code.rotationMs", "120000"));
        } catch (Exception e) {
            return 30000;
        }
    }

    public static String newCode() {
        return Integer.toString(100000 + new java.security.SecureRandom().nextInt(900000));
    }

    private volatile String ip;
    public interface IpProvider { String currentIp(); }
    private volatile IpProvider ipProvider;
    public void setIpProvider(IpProvider provider) { ipProvider = provider; }
    private volatile String code;

    /* v2.1.0: cermin statis state pairing untuk layar tunggu native.
       Layar native TIDAK boleh bergantung fetch HTTP /api/info ke
       server sendiri: di TV/emulator lambat fetch itu timeout terus
       dan QR+kode tidak pernah tampil walau server sehat. */
    public static volatile String currentCode = "";
    public static volatile String currentIp = "";
    public static volatile int currentHttpPort = -1;
    public static volatile boolean currentPhoneConnected = false;
    public static volatile long currentCodeChangedAt = 0;
    private volatile String prevCode;
    private volatile long prevCodeUntil;
    private volatile long codeChangedAt;
    /* Sesi pairing (v2.0.8): sesudah auth kode berhasil, HP menerima
       token sesi acak berlaku 12 jam. Reconnect memakai token ini,
       BUKAN kode 6 digit yang berotasi 120 dtk + grace 120 dtk.
       Dulu reconnect lewat ~4 menit ditolak 4001 permanen: pairing
       terasa cuma kuat 5 menitan. */
    static final long SESSION_TTL_MS = 12L * 60 * 60 * 1000;
    private final ConcurrentHashMap<String, Long> sessions = new ConcurrentHashMap<>();
    /* v2.2.1: token sesi disimpan ke file internal TV supaya tahan
       restart proses KaraokeService (START_STICKY). Dulu token hanya
       di RAM: proses direstart OS = semua token hilang, HP reconnect
       ditolak 4001 dan berhenti permanen. */
    private volatile java.io.File sessionStoreFile;

    public void setSessionStoreFile(java.io.File file) {
        this.sessionStoreFile = file;
        loadSessions();
    }

    private synchronized void loadSessions() {
        java.io.File f = sessionStoreFile;
        if (f == null || !f.isFile()) return;
        java.util.Properties props = new java.util.Properties();
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            props.load(in);
            long now = System.currentTimeMillis();
            for (String token : props.stringPropertyNames()) {
                try {
                    long until = Long.parseLong(props.getProperty(token));
                    if (token.length() >= 32 && until > now) sessions.put(token, until);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    private synchronized void saveSessions() {
        java.io.File f = sessionStoreFile;
        if (f == null) return;
        java.util.Properties props = new java.util.Properties();
        long now = System.currentTimeMillis();
        for (java.util.Map.Entry<String, Long> e : sessions.entrySet()) {
            if (e.getValue() != null && e.getValue() > now) {
                props.setProperty(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            props.store(out, "Karaoke GLNG active sessions");
        } catch (Exception ignored) {}
    }

    String issueSession() {
        byte[] b = new byte[24];
        new java.security.SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        String token = sb.toString();
        sessions.put(token, System.currentTimeMillis() + SESSION_TTL_MS);
        saveSessions();
        return token;
    }

    boolean checkSession(String token) {
        if (token == null || token.length() < 32) return false;
        Long until = sessions.get(token);
        if (until == null) return false;
        if (System.currentTimeMillis() > until) { sessions.remove(token); saveSessions(); return false; }
        sessions.put(token, System.currentTimeMillis() + SESSION_TTL_MS); // geser kedaluwarsa
        saveSessions();
        return true;
    }

    // Hanya koneksi kontrol dihitung. Soket audio tidak memperpanjang sesi.
    private int phoneCount;
    private long reconnectUntil;
    private int sessionEpoch;
    private long nextIpCheck;
    private final java.util.concurrent.ScheduledExecutorService rotator;
    private final AssetProvider assets;
    private final QrProvider qr;
    private KaraokeHttpServer http;
    private KaraokeWsServer ws;
    private int httpPort = -1;
    private int wsPort = -1;

    public KaraokeServer(String ip, String code, AssetProvider assets, QrProvider qr) {
        this.ip = ip;
        this.code = code;
        currentCode = code;
        currentIp = ip;
        currentCodeChangedAt = System.currentTimeMillis();
        this.assets = assets;
        this.qr = qr;
        this.codeChangedAt = System.currentTimeMillis();
        java.util.concurrent.ThreadFactory daemon = new java.util.concurrent.ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "karaoke-code-rotation");
                t.setDaemon(true);
                return t;
            }
        };
        this.rotator = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(daemon);
        this.rotator.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() { rotationTick(); }
        }, 1, 1, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Coba tiap pasangan port sampai satu berhasil. Mengembalikan port HTTP
        yang dipakai. Kalau semua gagal, lempar IOException terakhir. */
    public int start() throws IOException {
        IOException last = null;
        for (int[] pair : PORT_PAIRS) {
            int hp = pair[0];
            int wp = pair[1];
            if (!portFree(hp) || !portFree(wp)) continue;
            KaraokeHttpServer h = new KaraokeHttpServer(hp, assets, qr, this);
            KaraokeWsServer w = new KaraokeWsServer(new InetSocketAddress(wp), this);
            try {
                h.start();
            } catch (IOException e) {
                last = e;
                try { h.stop(); } catch (Exception ignored) {}
                continue;
            }
            w.start();
            if (!w.waitStarted(2000)) {
                last = w.startError != null
                        ? new IOException(w.startError.getMessage())
                        : new IOException("websocket tidak bisa jalan di port " + wp);
                try { h.stop(); } catch (Exception ignored) {}
                try { w.stop(100); } catch (Exception ignored) {}
                continue;
            }
            http = h;
            ws = w;
            httpPort = hp;
            wsPort = wp;
            currentHttpPort = hp;
            currentCode = code;
            currentIp = ip;
            return httpPort;
        }
        if (last != null) throw last;
        throw new IOException("semua port dicoba sudah dipakai");
    }

    public int getHttpPort() { return httpPort; }
    public int getWsPort() { return wsPort; }

    /** Cek cepat apakah port TCP bebas (bind lalu lepas). */
    private static boolean portFree(int port) {
        ServerSocket s = null;
        try {
            s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(port));
            return true;
        } catch (IOException e) {
            return false;
        } finally {
            if (s != null) {
                try { s.close(); } catch (IOException ignored) {}
            }
        }
    }

    public void stop() {
        try { rotator.shutdownNow(); } catch (Exception ignored) {}
        try { if (http != null) http.stop(); } catch (Exception ignored) {}
        try { if (ws != null) ws.stop(1000); } catch (Exception ignored) {}
    }

    public String getCode() { return code; }
    public String getIp() { return ip; }

    public synchronized boolean isPhoneConnected() { return phoneCount > 0; }

    /** Sisa detik sampai kode diganti; -1 kalau rotasi dijeda (HP terhubung). */
    public synchronized int getCodeExpiresIn() {
        if (phoneCount > 0 || reconnectUntil > 0) return -1;
        long left = CODE_ROTATION_MS - (System.currentTimeMillis() - codeChangedAt);
        return (int) Math.max(0, left / 1000);
    }

    /** Kode yang diterima saat auth: kode aktif, atau kode lama yang masih
        dalam masa tenggang (HP yang scan tepat sebelum rotasi tetap bisa masuk). */
    public synchronized boolean checkCode(String got) {
        if (got == null) return false;
        if (got.equals(code)) return true;
        return prevCode != null && got.equals(prevCode)
                && System.currentTimeMillis() < prevCodeUntil;
    }

    /* Batas percobaan auth per alamat IP: 5x gagal berturut-turut
       mengunci IP itu 60 detik. Tanpa ini perangkat iseng di WiFi yang
       sama bisa menebak kode 6 digit tanpa henti. */
    private static final int AUTH_MAX_FAILS = 5;
    private static final long AUTH_BLOCK_MS = 60000;
    private static final long AUTH_MIN_GAP_MS = 400;
    private final ConcurrentHashMap<String, long[]> authFails = new ConcurrentHashMap<>();

    /** true kalau IP ini sedang dikunci atau mencoba terlalu cepat. */
    synchronized boolean authBlocked(String ip) {
        long[] st = authFails.get(ip);
        if (st == null) return false;
        long now = System.currentTimeMillis();
        if (now < st[1]) return true;
        return now - st[2] < AUTH_MIN_GAP_MS;
    }

    synchronized void authFailed(String ip) {
        long now = System.currentTimeMillis();
        long[] st = authFails.get(ip);
        if (st == null) {
            st = new long[3];
            authFails.put(ip, st);
        }
        st[0]++;
        st[2] = now;
        if (st[0] >= AUTH_MAX_FAILS) {
            st[0] = 0;
            st[1] = now + AUTH_BLOCK_MS;
        }
    }

    synchronized void authSucceeded(String ip) {
        authFails.remove(ip);
    }

    /* Batas laju proxy pencarian: 30 permintaan per menit per IP. */
    private static final int SEARCH_MAX_PER_MIN = 30;
    private final ConcurrentHashMap<String, java.util.ArrayDeque<Long>> searchHits =
            new ConcurrentHashMap<>();

    synchronized boolean searchAllowed(String ip) {
        long now = System.currentTimeMillis();
        java.util.ArrayDeque<Long> dq = searchHits.get(ip);
        if (dq == null) {
            dq = new java.util.ArrayDeque<>();
            searchHits.put(ip, dq);
        }
        while (!dq.isEmpty() && now - dq.peekFirst() > 60000) dq.pollFirst();
        if (dq.size() >= SEARCH_MAX_PER_MIN) return false;
        dq.addLast(now);
        return true;
    }

    public synchronized void rotateCodeNow() {
        prevCode = code;
        prevCodeUntil = System.currentTimeMillis() + CODE_GRACE_MS;
        do { code = newCode(); } while (code.equals(prevCode));
        codeChangedAt = System.currentTimeMillis();
        currentCode = code;
        currentCodeChangedAt = codeChangedAt;
    }

    private void rotationTick() {
        try {
            long now = System.currentTimeMillis();
            IpProvider provider = ipProvider;
            if (provider != null && now >= nextIpCheck) {
                nextIpCheck = now + 3000;
                String current = provider.currentIp();
                ip = current == null ? "127.0.0.1" : current;
            }
            expireSession(System.currentTimeMillis());
        } catch (Exception ignored) {}
    }

    synchronized void expireSession(long now) {
        if (phoneCount > 0) return;
        if (reconnectUntil != 0) {
            if (now < reconnectUntil) return;
            reconnectUntil = 0;
            rotateCodeNow();
            prevCode = null;
            sessionEpoch++;
            if (ws != null) ws.sendToTv("{\"type\":\"peer_left\",\"epoch\":" + sessionEpoch + "}");
        } else if (now - codeChangedAt >= CODE_ROTATION_MS) {
            rotateCodeNow();
        }
    }

    synchronized boolean join(String got, boolean mic, String sess) {
        expireSession(System.currentTimeMillis());
        if ((!checkCode(got) && !checkSession(sess)) || (mic && phoneCount == 0)) return false;
        if (!mic) {
            // QR yang dipindai persis saat rotasi tetap berlaku untuk sesi ini.
            if (got != null && got.equals(prevCode)) prevCodeUntil = Long.MAX_VALUE;
            phoneCount++;
            reconnectUntil = 0;
            currentPhoneConnected = true;
            if (phoneCount == 1 && ws != null) ws.sendToTv("{\"type\":\"peer_joined\"}");
        }
        return true;
    }

    synchronized void phoneDisconnected() {
        if (phoneCount > 0 && --phoneCount == 0) {
            reconnectUntil = System.currentTimeMillis() + CODE_GRACE_MS;
            currentPhoneConnected = false;
        }
    }

    public String controllerUrl() {
        int p = httpPort > 0 ? httpPort : HTTP_PORT;
        return "http://" + ip + ":" + p + "/?mode=phone&code=" + code;
    }

    /** Info buat halaman web dan aplikasi remote. Kode pairing dan IP
        hanya disertakan untuk pemanggil dari TV itu sendiri (loopback):
        kode itu rahasia yang hanya boleh terlihat di layar TV. Klien di
        jaringan lokal cuma menerima port WS dan status koneksi. */
    public synchronized String infoJson(boolean includeCode) {
        int wp = wsPort > 0 ? wsPort : WS_PORT;
        StringBuilder b = new StringBuilder("{");
        if (includeCode) {
            b.append("\"code\":\"").append(code).append("\",\"ip\":\"").append(ip).append("\",")
                    .append("\"epoch\":").append(sessionEpoch).append(",")
                    .append("\"reconnectIn\":").append(Math.max(0, (reconnectUntil - System.currentTimeMillis() + 999) / 1000)).append(",");
        }
        b.append("\"wsPort\":").append(wp)
                .append(",\"phoneConnected\":").append(isPhoneConnected())
                .append(",\"codeExpiresIn\":").append(getCodeExpiresIn()).append("}");
        return b.toString();
    }

    static boolean isLoopback(String ip) {
        return ip != null && (ip.equals("127.0.0.1") || ip.equals("::1")
                || ip.startsWith("127.") || ip.equals("0:0:0:0:0:0:0:1"));
    }

    /** Host tujuan boleh HTTP polos hanya kalau alamat lokal/privat.
        Ke internet wajib HTTPS. */
    static boolean cleartextAllowed(String host) {
        if (host == null) return false;
        if (isLoopback(host) || host.equals("localhost")) return true;
        if (host.startsWith("192.168.") || host.startsWith("10.")) return true;
        if (host.startsWith("172.")) {
            String[] p = host.split("\\.");
            if (p.length == 4) {
                try {
                    int second = Integer.parseInt(p[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {}
            }
        }
        return false;
    }

    /* ---------- HTTP ---------- */

    static class KaraokeHttpServer extends NanoHTTPD {
        private final AssetProvider assets;
        private final QrProvider qr;
        private final KaraokeServer parent;

        KaraokeHttpServer(int port, AssetProvider assets, QrProvider qr, KaraokeServer parent) {
            super(port);
            this.assets = assets;
            this.qr = qr;
            this.parent = parent;
        }

        @Override
        public Response serve(IHTTPSession session) {
            String uri = session.getUri();
            if (uri.equals("/") || uri.equals("/index.html")) {
                return serveAsset("index.html", "text/html");
            }
            if (uri.equals("/app.js")) {
                return serveAsset("app.js", "text/javascript");
            }
            if (uri.equals("/style.css")) {
                return serveAsset("style.css", "text/css");
            }
            if (uri.equals("/logo-kg.png")) {
                return serveAsset("logo-kg.png", "image/png");
            }
            if (uri.equals("/qr.png")) {
                /* QR berisi alamat + kode pairing: hanya untuk layar TV
                   sendiri, bukan untuk perangkat lain di WiFi. */
                if (!isLoopback(session.getRemoteIpAddress())) {
                    return newFixedLengthResponse(Response.Status.FORBIDDEN,
                            "text/plain", "forbidden");
                }
                try {
                    byte[] png = qr.getQrPng();
                    return newFixedLengthResponse(Response.Status.OK, "image/png",
                            new ByteArrayInputStream(png), png.length);
                } catch (Exception e) {
                    return newFixedLengthResponse(Response.Status.INTERNAL_ERROR,
                            "text/plain", "qr error: " + e.getMessage());
                }
            }
            if (uri.equals("/api/info")) {
                return newFixedLengthResponse(Response.Status.OK,
                        "application/json",
                        parent.infoJson(isLoopback(session.getRemoteIpAddress())));
            }
            if (uri.equals("/api/search")) {
                if (!parent.searchAllowed(session.getRemoteIpAddress())) {
                    return newFixedLengthResponse(Response.Status.TOO_MANY_REQUESTS,
                            "application/json", "[]");
                }
                return searchProxy(session);
            }
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found");
        }

        /* Proxy pencarian: HP cuma manggil server TV (same-origin, bebas CORS),
           server TV yang fetch ke instance Invidious. Instance publik sering
           mati / matikan API-nya, jadi dicoba berantai dan jawabannya divalidasi
           (harus JSON array berisi videoId, bukan halaman HTML error).
           Daftar host bisa di-override buat tes lokal:
           -Dkaraoke.search.hosts=http://127.0.0.1:18080,https://... */
        private static final String[] SEARCH_HOSTS = searchHosts();

        private static String[] searchHosts() {
            String prop = System.getProperty("karaoke.search.hosts");
            if (prop != null && !prop.trim().isEmpty()) {
                return prop.trim().split("\\s*,\\s*");
            }
            return new String[] {
                "https://yt.chocolatemoo53.com",
                "https://invidious.materialio.us"
            };
        }

        private Response searchProxy(IHTTPSession session) {
            String q = null;
            try {
                java.util.List<String> vals = session.getParameters().get("q");
                if (vals != null && !vals.isEmpty()) q = vals.get(0);
            } catch (Exception ignored) {}
            if (q == null || q.trim().isEmpty()) {
                return newFixedLengthResponse(Response.Status.OK,
                        "application/json", "[]");
            }
            String query;
            try {
                query = java.net.URLEncoder.encode(q.trim(), "UTF-8");
            } catch (Exception e) {
                return newFixedLengthResponse(Response.Status.OK,
                        "application/json", "[]");
            }
            for (String host : SEARCH_HOSTS) {
                String body = fetchJson(host + "/api/v1/search?q=" + query + "&type=video");
                if (body != null) {
                    return newFixedLengthResponse(Response.Status.OK,
                            "application/json", body);
                }
            }
            return newFixedLengthResponse(Response.Status.OK,
                    "application/json", "[]");
        }

        private String fetchJson(String urlStr) {
            java.net.HttpURLConnection conn = null;
            try {
                java.net.URL url = new java.net.URL(urlStr);
                if ("http".equals(url.getProtocol()) && !cleartextAllowed(url.getHost())) {
                    return null;
                }
                conn = (java.net.HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(3000);
                conn.setReadTimeout(5000);
                conn.setRequestMethod("GET");
                conn.setRequestProperty("User-Agent", "KaraokeRemote/1.0");
                conn.setRequestProperty("Accept", "application/json");
                if (conn.getResponseCode() != 200) return null;
                java.io.InputStream in = conn.getInputStream();
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n, total = 0;
                while ((n = in.read(buf)) != -1) {
                    total += n;
                    if (total > 2 * 1024 * 1024) return null;
                    out.write(buf, 0, n);
                }
                String body = out.toString("UTF-8").trim();
                if (!body.startsWith("[")) return null;
                if (body.indexOf("\"videoId\"") < 0) return null;
                return body;
            } catch (Exception e) {
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        private Response serveAsset(String name, String mime) {
            try {
                InputStream in = assets.open(name);
                Response r = newChunkedResponse(Response.Status.OK, mime, in);
                /* v1.4.2: jangan biarkan WebView menyimpan file web lama.
                   Sesudah TV update, halaman baru harus dapat file baru,
                   bukan cache dari server lama. */
                r.addHeader("Cache-Control", "no-store");
                return r;
            } catch (IOException e) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND,
                        "text/plain", "missing asset: " + name);
            }
        }
    }

    /* ---------- WebSocket relay ---------- */

    static class KaraokeWsServer extends WebSocketServer {
        private final KaraokeServer parent;
        private final Set<WebSocket> authed =
                Collections.newSetFromMap(new ConcurrentHashMap<WebSocket, Boolean>());
        private final Map<WebSocket, String> roles = new ConcurrentHashMap<>();
        /* v1.3.9: penanda hasil start. Java-WebSocket tidak melempar saat
           bind gagal, melainkan memanggil onError tanpa koneksi. start()
           di luar memakai dua flag ini untuk tahu apakah server WS
           benar-benar listen. */
        volatile boolean startedOk = false;
        volatile Exception startError = null;

        /** Tunggu sampai onStart terpanggil (server WS benar-benar listen),
            atau sampai onError tanpa koneksi (gagal bind). */
        boolean waitStarted(long timeoutMs) {
            long end = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < end) {
                if (startedOk) return true;
                if (startError != null) return false;
                try { Thread.sleep(50); } catch (InterruptedException e) { return false; }
            }
            return startedOk;
        }
        /* Koneksi mic native HP (auth dengan "mic":true): ditandai supaya
           saat koneksi ini putus, TV tahu mic berhenti walau UI HP masih
           terhubung. */
        private final Set<WebSocket> micConns =
                Collections.newSetFromMap(new ConcurrentHashMap<WebSocket, Boolean>());

        KaraokeWsServer(InetSocketAddress addr, KaraokeServer parent) {
            super(addr);
            this.parent = parent;
            // Seperti NanoHTTPD, izinkan restart segera setelah koneksi masuk TIME_WAIT.
            setReuseAddr(true);
            setConnectionLostTimeout(35); // v2.2.1: toleransi jitter WiFi/layar HP mati
        }

        /** Kirim pesan ke semua halaman TV yang sudah auth. */
        void sendToTv(String message) {
            for (WebSocket c : getConnections()) {
                if (authed.contains(c) && "tv".equals(roles.get(c)) && c.isOpen()) {
                    try { c.send(message); } catch (Exception ignored) {}
                }
            }
        }

        private static String remoteIp(WebSocket conn) {
            try {
                java.net.InetSocketAddress a = conn.getRemoteSocketAddress();
                if (a != null && a.getAddress() != null) return a.getAddress().getHostAddress();
            } catch (Exception ignored) {}
            return "";
        }

        @Override
        public void onOpen(WebSocket conn, ClientHandshake handshake) {
            // klien wajib kirim {type:"auth", ...} dulu, kalau tidak pesannya dibuang
        }

        @Override
        public synchronized void onClose(WebSocket conn, int code, String reason, boolean remote) {
            forget(conn);
        }

        private void forget(WebSocket conn) {
            String role = roles.remove(conn);
            authed.remove(conn);
            /* Koneksi mic putus (HP mati / stream dimatikan): matikan
               pemutaran mic di TV + hilangkan indikator di layar TV.
               v1.3.1: hanya kalau tidak ada lagi koneksi mic lain -
               kalau HP baru saja auth mic pengganti, jangan kirim
               mic-off palsu yang mematikan mic yang baru jalan. */
            if (micConns.remove(conn) && micConns.isEmpty()) {
                MicListener l = parent.micListener;
                if (l != null) {
                    try { l.onMicState(false); } catch (Exception ignored) {}
                }
                sendToTv("{\"type\":\"mic\",\"on\":false}");
            }
            if ("phone".equals(role)) {
                parent.phoneDisconnected();
                if (!parent.isPhoneConnected()) {
                    for (WebSocket mic : micConns) mic.close(4000, "controller disconnected");
                }
            }
        }

        @Override
        public synchronized void onMessage(WebSocket conn, String message) {
            if (!conn.isOpen()) return;
            if (!authed.contains(conn)) {
                String type = jsonField(message, "type");
                if (!"auth".equals(type)) {
                    conn.close(4001, "auth required");
                    return;
                }
                String role = jsonField(message, "role");
                String remoteIp = remoteIp(conn);
                if ("tv".equals(role)) {
                    /* Peran TV hanya untuk halaman TV di perangkat ini
                       sendiri. Tanpa pemeriksaan ini, perangkat lain di
                       WiFi bisa mengaku sebagai TV dan mengendalikan
                       pemutaran tanpa kode pairing. */
                    if (!isLoopback(remoteIp)) {
                        conn.close(4001, "tv role is local only");
                        return;
                    }
                    synchronized (parent) {
                        authed.add(conn);
                        roles.put(conn, "tv");
                        conn.send("{\"type\":\"hello\",\"ok\":true,\"epoch\":" + parent.sessionEpoch + "}");
                    }
                    return;
                }
                if ("phone".equals(role)) {
                    String got = jsonField(message, "code");
                    String sess = jsonField(message, "session");
                    /* v2.0.9: token sesi valid tidak boleh ikut terblokir
                       rate-limit kode. Dulu authBlocked dicek duluan, jadi
                       HP yang sudah pairing bisa ditolak 4001 dan client
                       berhenti reconnect permanen. */
                    if (!parent.checkSession(sess) && parent.authBlocked(remoteIp)) {
                        conn.close(4001, "too many attempts");
                        return;
                    }
                    boolean mic = Boolean.TRUE.equals(jsonBool(message, "mic"));
                    if (parent.join(got, mic, sess)) {
                        parent.authSucceeded(remoteIp);
                        authed.add(conn);
                        roles.put(conn, mic ? "mic" : "phone");
                        if (mic) {
                            micConns.add(conn);
                            /* Hanya satu HP dalam satu sesi: koneksi mic
                               lama yang masih tercatat (mis. soket
                               setengah mati) dibuang supaya tidak
                               menyangkut saat HP sambung ulang mic. */
                            for (WebSocket old : new java.util.ArrayList<>(micConns)) {
                                if (old != conn && old.isOpen()) {
                                    try { old.close(4000, "mic replaced"); }
                                    catch (Exception ignored) {}
                                }
                            }
                        }
                        String token = parent.checkSession(sess) ? sess : parent.issueSession();
                        conn.send("{\"type\":\"hello\",\"ok\":true,\"epoch\":" + parent.sessionEpoch + ",\"session\":\"" + token + "\"}");
                    } else {
                        parent.authFailed(remoteIp);
                        conn.close(4001, "bad code");
                    }
                    return;
                }
                conn.close(4001, "bad auth");
                return;
            }
            /* Heartbeat (v2.0.8): ping klien dijawab pong, tidak di-relay.
               Menjaga NAT/WiFi tidak membunuh soket idle dan HP bisa
               mendeteksi koneksi setengah mati lalu reconnect. */
            if ("ping".equals(jsonField(message, "type"))) {
                try { conn.send("{\"type\":\"pong\"}"); } catch (Exception ignored) {}
                return;
            }
            /* Mic HP on/off: beri tahu sisi native TV (putar/berhenti
               AudioTrack) lalu teruskan ke halaman TV untuk indikator. */
            if ("mic".equals(jsonField(message, "type"))) {
                Boolean on = jsonBool(message, "on");
                if (on != null && parent.micListener != null) {
                    try { parent.micListener.onMicState(on); } catch (Exception ignored) {}
                }
            }
            /* Volume mic (0-100): beri tahu sisi native TV, diterapkan
               sebagai gain AudioTrack mic, berlaku langsung saat mic ON. */
            if ("mic_vol".equals(jsonField(message, "type"))) {
                Integer v = jsonInt(message, "value");
                if (v != null && parent.micListener != null) {
                    float vol = Math.max(0, Math.min(100, v)) / 100f;
                    try { parent.micListener.onMicVolume(vol); } catch (Exception ignored) {}
                }
            }
            // relay ke semua klien lain yang sudah auth
            Collection<WebSocket> all = getConnections();
            for (WebSocket c : all) {
                if (c != conn && authed.contains(c) && c.isOpen()) {
                    c.send(message);
                }
            }
        }

        /* Frame biner dari HP: suara mic mentah (PCM 16-bit mono 16kHz,
           10ms per frame). Diteruskan ke sisi native TV saja, TIDAK
           di-relay ke halaman web (halaman cuma butuh indikator on/off). */
        @Override
        public void onMessage(WebSocket conn, ByteBuffer bytes) {
            if (!authed.contains(conn)) return;
            if (!"mic".equals(roles.get(conn)) || !parent.isPhoneConnected()) return;
            if (!micConns.contains(conn)) return; // hanya koneksi mic
            MicListener l = parent.micListener;
            if (l == null) return;
            byte[] data = new byte[bytes.remaining()];
            bytes.get(data);
            try { l.onMicAudio(data, data.length); } catch (Exception ignored) {}
        }

        @Override
        public void onError(WebSocket conn, Exception ex) {
            // v1.3.9: error tanpa koneksi = gagal start (mis. port sudah
            // dipakai). Simpan supaya start() di luar bisa pindah port.
            if (conn == null) {
                startError = ex;
                return;
            }
            // onClose dapat menyusul. Menghapus peran dua kali tidak mengurangi jumlah HP lagi.
            synchronized (this) { forget(conn); }
            conn.close();
        }

        @Override
        public void onStart() {
            // server WS jalan
            startedOk = true;
        }
    }

    /** Ambil nilai field string sederhana dari JSON datar. Cukup untuk pesan auth. */
    static String jsonField(String json, String name) {
        if (json == null) return null;
        String key = "\"" + name + "\"";
        int i = json.indexOf(key);
        if (i < 0) return null;
        int c = json.indexOf(':', i + key.length());
        if (c < 0) return null;
        int q1 = json.indexOf('"', c);
        if (q1 < 0) return null;
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return null;
        return json.substring(q1 + 1, q2);
    }

    /** Ambil nilai field boolean sederhana dari JSON datar ("on":true). */
    static Boolean jsonBool(String json, String name) {
        if (json == null) return null;
        String key = "\"" + name + "\"";
        int i = json.indexOf(key);
        if (i < 0) return null;
        int c = json.indexOf(':', i + key.length());
        if (c < 0) return null;
        int j = c + 1;
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
        if (json.startsWith("true", j)) return Boolean.TRUE;
        if (json.startsWith("false", j)) return Boolean.FALSE;
        return null;
    }

    /** Ambil nilai field angka bulat dari JSON datar ("value":75). */
    static Integer jsonInt(String json, String name) {
        if (json == null) return null;
        String key = "\"" + name + "\"";
        int i = json.indexOf(key);
        if (i < 0) return null;
        int c = json.indexOf(':', i + key.length());
        if (c < 0) return null;
        int j = c + 1;
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) j++;
        int k = j;
        if (k < json.length() && json.charAt(k) == '-') k++;
        while (k < json.length() && Character.isDigit(json.charAt(k))) k++;
        if (k == j) return null;
        try { return Integer.parseInt(json.substring(j, k)); }
        catch (Exception e) { return null; }
    }
}
