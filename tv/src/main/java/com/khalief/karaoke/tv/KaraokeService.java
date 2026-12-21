package com.khalief.karaoke.tv;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import java.io.InputStream;

/**
 * Foreground service: menjalankan server HTTP + WebSocket selama TV app hidup,
 * supaya HP tetap bisa terhubung walau layar TV idle.
 */
public class KaraokeService extends Service {

    private static final String CHANNEL_ID = "karaoke_tv";
    private static final int NOTIF_ID = 1;

    /** v1.3.9: port HTTP aktual yang dipakai server (bisa pindah kalau 8080
        kepakai) dan alasan terakhir kalau server gagal jalan. Dibaca layar
        TV (MainActivity) supaya URL polling dan pesan error selalu benar. */
    public static volatile int httpPort = -1;
    public static volatile String lastError = null;

    private volatile KaraokeServer server;
    private android.os.PowerManager.WakeLock wakeLock;
    private android.net.wifi.WifiManager.WifiLock wifiLock;
    private MicPlayer micPlayer;
    private volatile Thread retryThread;
    private volatile boolean destroyed = false;

    /** Promosi foreground segera; builder tanpa channel di Android 7
        (Notification.Builder(context, channel) baru ada di API 26). */
    private void promoteForeground() {
        createChannel();
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        Notification notif = builder.setContentTitle("Karaoke GLNG TV berjalan")
                .setContentText("Buka HP, scan QR di TV untuk mulai karaoke")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setOngoing(true)
                .build();
        startForeground(NOTIF_ID, notif);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        promoteForeground();
        /* v2.2.1: CPU + WiFi tetap menyala selama server jalan.
           Dulu TV tidak memegang lock apa pun, jadi Doze/WiFi sleep
           bisa membekukan server di tengah lagu. */
        android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "KaraokeTV:Server");
            wakeLock.setReferenceCounted(false);
            try { wakeLock.acquire(); } catch (Exception ignored) {}
        }
        android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                getApplicationContext().getSystemService(WIFI_SERVICE);
        if (wm != null) {
            int mode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                    ? android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wm.createWifiLock(mode, "KaraokeTV:Wifi");
            wifiLock.setReferenceCounted(false);
            try { wifiLock.acquire(); } catch (Exception ignored) {}
        }
        destroyed = false;

        KaraokeServer.AssetProvider assets = new KaraokeServer.AssetProvider() {
            @Override
            public InputStream open(String path) throws java.io.IOException {
                return getAssets().open(path);
            }
        };
        KaraokeServer.QrProvider qr = new KaraokeServer.QrProvider() {
            private String cachedUrl;
            private byte[] cachedPng;

            @Override
            public synchronized byte[] getQrPng() throws Exception {
                /* v2.1.0: cache per URL controller. Kode berotasi tiap
                   120 dtk, jadi cache hanya dipakai selama URL sama;
                   menggambar ulang tiap request /qr.png di TV lambat
                   membuat QR kosong putih karena timeout. */
                String url = server.controllerUrl();
                if (cachedPng == null || !url.equals(cachedUrl)) {
                    cachedPng = QrCode.makePng(url, 384);
                    cachedUrl = url;
                }
                return cachedPng;
            }
        };

        server = null;
        /* Mic HP (v1.3.0): suara mentah dari HP diputar via AudioTrack
           low-latency. Kalau mic tidak pernah dipakai, MicPlayer cuma
           menunggu dan tidak membuat AudioTrack. */
        micPlayer = new MicPlayer();
        startServerWithRetry(assets, qr);
    }

    /** v1.3.9: coba nyalakan server sampai 3x (jeda 2 detik). Dulu sekali
        gagal langsung stopSelf diam-diam, layar TV stuck di QR kosong.
        Kalau tetap gagal, simpan alasannya supaya layar TV bisa
        menampilkan pesan yang jelas, lalu matikan service. */
    private void startServerWithRetry(final KaraokeServer.AssetProvider assets,
                                      final KaraokeServer.QrProvider qr) {
        httpPort = -1;
        lastError = null;
        retryThread = new Thread(new Runnable() {
            @Override public void run() {
                for (int attempt = 1; attempt <= 3; attempt++) {
                    /* v1.4.2: jangan nyalakan server kalau service sudah
                       dimatikan. Dulu thread ini bisa jalan terus dan
                       menyalakan server bocor di service yang sudah mati;
                       server itu lalu menahan port 8080/8081 sehingga
                       server baru jatuh ke port cadangan. */
                    if (destroyed) return;
                    String ip = NetworkUtil.getLocalIpAddress(KaraokeService.this);
                    KaraokeServer s = new KaraokeServer(ip == null ? "127.0.0.1" : ip,
                            KaraokeServer.newCode(), assets, qr);
                    s.setIpProvider(() -> NetworkUtil.getLocalIpAddress(KaraokeService.this));
                    s.setMicListener(micPlayer);
                    s.setSessionStoreFile(new java.io.File(getFilesDir(), "sessions.properties"));
                    server = s;
                    try {
                        int port = s.start();
                        /* Service sempat dimatikan saat start jalan:
                           matikan lagi server yang barusan nyala. */
                        if (destroyed) {
                            try { s.stop(); } catch (Exception ignored) {}
                            return;
                        }
                        lastError = null;
                        httpPort = port;
                        return;
                    } catch (Exception e) {
                        lastError = shortReason(e);
                        try { s.stop(); } catch (Exception ignored) {}
                        if (attempt < 3) {
                            try { Thread.sleep(2000); } catch (InterruptedException ie) { return; }
                        }
                    }
                }
                stopSelf();
            }
        });
        retryThread.start();
    }

    private static String shortReason(Exception e) {
        String m = e.getMessage();
        if (m == null || m.length() == 0) m = e.toString();
        if (m.indexOf("EADDRINUSE") >= 0 || m.indexOf("Address already in use") >= 0) {
            return "port dipakai aplikasi lain";
        }
        if (m.length() > 80) m = m.substring(0, 80);
        return m;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        promoteForeground();
        // Activity baru memakai server yang sama agar HP tidak kehilangan koneksi.
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (retryThread != null) retryThread.interrupt();
        httpPort = -1;
        if (micPlayer != null) {
            micPlayer.destroy();
            micPlayer = null;
        }
        if (server != null) server.stop();
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) {}
        }
        if (wifiLock != null && wifiLock.isHeld()) {
            try { wifiLock.release(); } catch (Exception ignored) {}
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Karaoke for TV",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Server karaoke lokal di TV");
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }
}
