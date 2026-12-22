package com.khalief.karaoke.remote;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.content.pm.ActivityInfo;
import android.widget.FrameLayout;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.ScrollView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;

import org.json.JSONObject;

/**
 * Activity HP: scan QR di TV, lalu tampilkan remote karaoke di WebView.
 * HP murni remote: tidak ada suara dan tidak ada video di sini.
 * Semua kontrol (cari, antrean, play/pause, volume) ada di halaman web,
 * activity ini hanya menyediakan kamera + WebView + jembatan scan ulang.
 */
public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 100;
    private static final int REQ_SCAN = 101;

    private WebView webView;
    private View scanView;
    private TextView scanText;
    private long updateDownloadId = -1;
    private long installLaunchedId = -1;
    private BroadcastReceiver downloadReceiver;
    private boolean hpMode = false;
    private ServerSocket hpServer;
    private int hpPort = 0;
    private int hpLoadRetries = 0;
    private String tvIp;
    private String pairCode;
    /* v1.3.9: port aktual TV. Server TV bisa pindah port kalau 8080/8081
       kepakai; QR membawa port HTTP-nya, /api/info membawa port WS-nya. */
    private int tvHttpPort;
    private volatile boolean uiForeground = false;
    private int pairingAttempt;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private int prevOrientation;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashHandler();
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webview);
        scanView = findViewById(R.id.scan_view);
        scanText = findViewById(R.id.scan_text);
        Button hpBtn = findViewById(R.id.hp_btn);
        hpBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { startHpMode(); }
        });
        Button scanBtn = findViewById(R.id.scan_btn);
        scanBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        });

        // v1.3.5: entri kode manual (IP + kode 6 digit dari layar TV).
        final EditText manualIp = findViewById(R.id.manual_ip);
        final EditText manualCode = findViewById(R.id.manual_code);
        Button manualBtn = findViewById(R.id.manual_btn);
        manualBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                connectManual(manualIp.getText().toString().trim(),
                        manualCode.getText().toString().trim());
            }
        });

        // v1.3.8: tema tampilan (Sistem/Gelap/Terang).
        Button themeBtn = findViewById(R.id.theme_btn);
        themeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showThemeDialog();
            }
        });

        // v1.4.9: tombol "Jaga tetap hidup" di layar scan: buka lagi
        // dialog baterai tanpa batas + autostart kalau tadi dilewati
        // atau mau diubah.
        Button keepAliveBtn = findViewById(R.id.battery_btn);
        keepAliveBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showKeepAliveDialog();
            }
        });

        manualCode.setOnEditorActionListener((v, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            manualBtn.performClick();
            return true;
        });
        webView.setBackgroundColor(0xFF081327);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        // Embed YouTube (Mode HP) butuh cookie pihak ketiga di WebView,
        // kalau tidak player bisa menolak memuat video.
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.setAcceptCookie(true);
            cm.setAcceptThirdPartyCookies(webView, true);
        } catch (Exception ignored) {}
        // v2.7.2: fullscreen video Mode HP. WebChromeClient polos tidak
        // menangani onShowCustomView, jadi tombol fullscreen player
        // YouTube tidak melakukan apa-apa (tes fisik v2.7.1).
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) { callback.onCustomViewHidden(); return; }
                customView = view;
                customViewCallback = callback;
                prevOrientation = getRequestedOrientation();
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                decor.addView(customView, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                webView.setVisibility(View.GONE);
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                getWindow().getDecorView().setSystemUiVisibility(
                        View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            }
            @Override public void onHideCustomView() { exitFullscreen(); }
        });
        webView.addJavascriptInterface(new JsBridge(), "Android");

        // Download update selesai -> buka installer sistem.
        // v1.3.2: receiver ini cuma cadangan. Jalur utama adalah polling
        // dari halaman web (getUpdateProgress) yang memanggil installUpdate()
        // begitu status done. Semua jalan keluar yang sama:
        // launchInstallForDownload(), sekali per download, dan halaman web
        // selalu diberi tahu hasilnya supaya dialog bisa menampilkan
        // tombol Pasang kalau installer gagal kebuka sendiri.
        downloadReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ctx, Intent intent) {
                long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
                if (id != updateDownloadId) return;
                int status = queryDownloadStatus(id);
                if (status == DownloadManager.STATUS_SUCCESSFUL) {
                    if (launchInstallForDownload(id, false)) {
                        notifyJsUpdateState("installed");
                    } else {
                        notifyJsUpdateState("installFailed");
                    }
                } else if (status == DownloadManager.STATUS_FAILED) {
                    notifyJsUpdateState("failed");
                }
            }
        };
        // Android 13+ (targetSdk 34): registerReceiver wajib bawa flag
        // RECEIVER_EXPORTED / RECEIVER_NOT_EXPORTED, kalau tidak aplikasi
        // crash di onCreate (SecurityException). Broadcast download ini
        // datang dari sistem, jadi NOT_EXPORTED sudah cukup.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(downloadReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE), Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(downloadReceiver, new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE));
        }
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                // Tombol Kembali tidak boleh menghidupkan sesi TV lama setelah scan ulang.
                if (url != null && url.startsWith("http://")) view.clearHistory();
                if (hpMode) hpLoadRetries = 0;
                /* v2.4.0: JS baru siap sesudah halaman selesai dimuat;
                   dorong status koneksi aktual + minta state segar,
                   supaya titik status tidak merah palsu. */
                if (!hpMode) {
                    RemoteConnection conn = KeepAliveService.connection(MainActivity.this);
                    pushNativeEvent(conn.getStatusJson());
                    conn.syncNow();
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame() && hpMode) {
                    // Halaman Mode HP dari server lokal: coba muat ulang
                    // terbatas, jangan hijack ke sesi TV / layar scan.
                    if (hpLoadRetries < 3) {
                        hpLoadRetries++;
                        view.postDelayed(() -> { if (hpMode && !isFinishing()) startHpMode(); }, 1000);
                    }
                } else if (request.isForMainFrame() && tvHttpPort > 0) {
                    final int attempt = pairingAttempt;
                    view.postDelayed(() -> {
                        if (attempt == pairingAttempt && !isFinishing() && !isDestroyed()) loadRemote();
                    }, 4000);
                } else if (request.isForMainFrame()) {
                    /* v2.3.0: sesudah pernah tersambung, error muat
                       WebView tidak boleh mematikan koneksi native. */
                    showScanView("Tidak bisa terhubung ke TV. "
                            + "Pastikan HP dan TV di WiFi yang sama, lalu scan ulang.");
                }
            }
        });

        // v1.3.7: JANGAN langsung buka kamera saat aplikasi dibuka.
        // Tampilkan layar pilihan: scan QR atau masukkan kode manual
        // (kode tampil di layar TV). User yang memilih.
        // Kalau peluncuran sebelumnya crash, tampilkan jejaknya dulu
        // (bisa di-screenshot); layar pilihan muncul setelah dialog
        // ditutup.
        final String lastCrash = getSharedPreferences("karaoke", MODE_PRIVATE)
                .getString("last_crash", null);
        if (lastCrash != null) {
            getSharedPreferences("karaoke", MODE_PRIVATE).edit()
                    .remove("last_crash").commit();
            showCrashDialog(lastCrash);
        } else if ("hp".equals(getSharedPreferences("karaoke", MODE_PRIVATE).getString("last_mode", ""))) {
            startHpMode();
        } else {
            SharedPreferences session = getSharedPreferences("karaoke_sessions", MODE_PRIVATE);
            String active = session.getString("activeTv", "");
            if (isValidIp(active) && session.contains("session-" + active)) {
                tvIp = active;
                tvHttpPort = session.getInt("activePort", 8080);
                pairCode = "";
                showWebView();
                KeepAliveService.connection(this).restore();
                loadRemote();
            } else showScanView(null);
        }
    }

    /** Mode HP saja: video + antrean jalan di HP tanpa TV/pairing.
        v2.7.1: halaman disajikan server lokal http://localhost, BUKAN
        file:///android_asset. Embed YouTube menolak origin file://
        (tes fisik v2.7.0: "Video tidak bisa dimuat / pemutaran
        tertunda"), sedangkan TV terbukti jalan dari http://localhost.
        Port tetap diutamakan supaya origin (localStorage Favorit/
        antrean) stabil antar peluncuran. */
    private void startHpMode() {
        hpMode = true;
        pairingAttempt++;
        getSharedPreferences("karaoke", MODE_PRIVATE).edit().putString("last_mode", "hp").commit();
        KeepAliveService.disconnectTv(this);
        KeepAliveService.stop(this);
        scanView.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        int port = ensureHpServer();
        if (port > 0) webView.loadUrl("http://localhost:" + port + "/?mode=hp");
        else webView.loadUrl("file:///android_asset/index.html?mode=hp");
    }

    /** Server aset mini khusus Mode HP: hanya 127.0.0.1, hanya daftar
        putih aset web, tanpa API. */
    private synchronized int ensureHpServer() {
        if (hpServer != null && !hpServer.isClosed()) return hpPort;
        int[] ports = {18080, 18081, 18082, 18083, 18084, 0};
        for (int want : ports) {
            try {
                hpServer = new ServerSocket(want, 16, InetAddress.getByName("127.0.0.1"));
                hpPort = hpServer.getLocalPort();
                final ServerSocket server = hpServer;
                Thread t = new Thread(() -> {
                    while (!server.isClosed()) {
                        try {
                            Socket c = server.accept();
                            new Thread(() -> serveHpAsset(c)).start();
                        } catch (Exception e) {
                            if (server.isClosed()) break;
                        }
                    }
                });
                t.setDaemon(true);
                t.start();
                return hpPort;
            } catch (Exception ignored) {}
        }
        hpServer = null;
        hpPort = 0;
        return 0;
    }

    private void serveHpAsset(Socket c) {
        try {
            c.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(c.getInputStream(), "UTF-8"));
            String line = in.readLine();
            String path = "/";
            if (line != null) {
                String[] parts = line.split(" ");
                if (parts.length >= 2) path = parts[1];
            }
            while ((line = in.readLine()) != null && !line.isEmpty()) {}
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            String asset = null;
            String mime = "application/octet-stream";
            if (path.equals("/") || path.equals("/index.html")) { asset = "index.html"; mime = "text/html; charset=utf-8"; }
            else if (path.equals("/app.js")) { asset = "app.js"; mime = "text/javascript; charset=utf-8"; }
            else if (path.equals("/style.css")) { asset = "style.css"; mime = "text/css; charset=utf-8"; }
            else if (path.equals("/logo-kg.png")) { asset = "logo-kg.png"; mime = "image/png"; }
            else if (path.equals("/manrope.ttf")) { asset = "manrope.ttf"; mime = "font/ttf"; }
            OutputStream out = c.getOutputStream();
            if (asset == null) {
                byte[] body = "404".getBytes("UTF-8");
                out.write(("HTTP/1.1 404 Not Found\r\nContent-Length: " + body.length
                        + "\r\nConnection: close\r\n\r\n").getBytes("UTF-8"));
                out.write(body);
            } else {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                try (InputStream a = getAssets().open(asset)) {
                    byte[] chunk = new byte[8192];
                    int n;
                    while ((n = a.read(chunk)) > 0) buf.write(chunk, 0, n);
                }
                byte[] body = buf.toByteArray();
                out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + mime
                        + "\r\nContent-Length: " + body.length
                        + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n")
                        .getBytes("UTF-8"));
                out.write(body);
            }
            out.flush();
        } catch (Exception ignored) {
        } finally {
            try { c.close(); } catch (Exception ignored) {}
        }
    }

    private void loadRemote() {
        webView.loadUrl("http://" + tvIp + ":" + tvHttpPort + "/?mode=phone&code=" + pairCode);
    }

    /** v1.3.6: tangkap crash tak terduga, simpan jejak stack trace-nya
        supaya di peluncuran berikutnya bisa ditampilkan dan di-screenshot
        (bukan hilang tanpa kabar). Dipasang sekali per proses. */
    private static boolean crashHandlerInstalled = false;

    private void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Context appCtx = getApplicationContext();
        final Thread.UncaughtExceptionHandler def =
                Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(
                new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    StringWriter sw = new StringWriter();
                    e.printStackTrace(new PrintWriter(sw));
                    String trace = sw.toString();
                    if (trace.length() > 1500) trace = trace.substring(0, 1500);
                    appCtx.getSharedPreferences("karaoke", MODE_PRIVATE).edit()
                            .putString("last_crash", trace).commit();
                } catch (Exception ignored) {}
                if (def != null) def.uncaughtException(t, e);
            }
        });
    }

    /** v1.3.6: tampilkan jejak crash terakhir dalam dialog yang bisa
        di-screenshot, untuk melacak kenapa aplikasi FC di HP tertentu. */
    private void showCrashDialog(String trace) {
        TextView tv = new TextView(this);
        tv.setText(trace);
        tv.setTextSize(11);
        tv.setPadding(24, 16, 24, 16);
        ScrollView sv = new ScrollView(this);
        sv.addView(tv);
        new AlertDialog.Builder(this, R.style.Theme_Karaoke_Dialog)
                .setTitle("Aplikasi sempat berhenti")
                .setMessage("Screenshot layar ini dan kirim ke pengembang "
                        + "supaya bisa diperbaiki:")
                .setView(sv)
                .setPositiveButton("Tutup", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        // v1.3.7: kembali ke layar pilihan, jangan
                        // langsung buka kamera.
                        showScanView(null);
                    }
                })
                .show();
    }

    /** v1.3.7: tombol "Scan QR TV". Minta izin kamera dulu kalau belum
        ada; kalau sudah ada, langsung buka scanner. */
    private void startScan() {
        if (checkSelfPermission(Manifest.permission.CAMERA)
                == PackageManager.PERMISSION_GRANTED) {
            launchScanner();
        } else {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    private void launchScanner() {
        Intent i = new Intent(this, ScannerActivity.class);
        startActivityForResult(i, REQ_SCAN);
    }

    /** v1.3.5: sambung tanpa kamera. IP + kode dibaca user dari layar TV
        (layar tunggu native v1.3.4 menampilkannya), URL yang dibangun
        sama persis dengan isi QR. */
    /* v1.3.9: server TV bisa pindah port HTTP kalau 8080 kepakai. Coba tiap
       port kandidat sampai satu menjawab /api/info, lalu muat URL itu. */
    private static final int[] HTTP_PORTS = {8080, 8082, 18080, 8888};

    private void connectManual(String address, final String code) {
        String[] parts = address.split(":", -1);
        final String ip = parts[0];
        int selected = 0;
        if (parts.length > 1) {
            for (int p : HTTP_PORTS) {
                if (parts.length == 2 && parts[1].equals(String.valueOf(p))) selected = p;
            }
            if (selected == 0) {
                Toast.makeText(this, "Gunakan port yang tertera di TV.", Toast.LENGTH_LONG).show();
                return;
            }
        }
        if (!isValidIp(ip) || code == null || !code.matches("[0-9]{6}")) {
            showGlngToast("IP atau kode tidak valid. IP dan kode ada di layar TV.");
            return;
        }
        hpMode = false;
        getSharedPreferences("karaoke", MODE_PRIVATE).edit().putString("last_mode", "tv").commit();
        final int attempt = ++pairingAttempt;
        final int[] ports = selected == 0 ? HTTP_PORTS : new int[]{selected};
        tvIp = ip;
        pairCode = code;
        showWebView();
        new Thread(new Runnable() {
            @Override public void run() {
                int foundPort = -1;
                for (int p : ports) {
                    int ws = probeInfoPort(ip, p);
                    if (ws > 0) { foundPort = p; break; }
                }
                final int port = foundPort;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (attempt != pairingAttempt || isFinishing() || isDestroyed()) return;
                        if (port < 0) {
                            showScanView("TV tidak ditemukan. Periksa Wi-Fi dan IP, atau masukkan IP:port sesuai layar TV.");
                            return;
                        }
                        tvHttpPort = port;
                        /* v2.3.0: koneksi kontrol native mulai sekarang,
                           WebView tinggal UI. */
                        KeepAliveService.connectTv(MainActivity.this, ip, port, code);
                        loadRemote();
                    }
                });
            }
        }).start();
    }

    /** Tanya /api/info di satu port. Mengembalikan wsPort kalau server
        menjawab, -1 kalau tidak. */
    private static int probeInfoPort(String ip, int port) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://" + ip + ":" + port + "/api/info").openConnection();
            c.setConnectTimeout(2000);
            c.setReadTimeout(3500);
            c.setRequestMethod("GET");
            if (c.getResponseCode() != 200) return -1;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            JSONObject info = new JSONObject(new String(out.toByteArray(), "UTF-8"));
            int ws = info.optInt("wsPort", -1);
            return ws == port + 1 && info.has("phoneConnected") ? ws : -1;
        } catch (Exception e) {
            return -1;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static boolean isValidIp(String ip) {
        if (ip == null) return false;
        String[] parts = ip.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.length() == 0 || p.length() > 3) return false;
            for (int i = 0; i < p.length(); i++) {
                if (p.charAt(i) < '0' || p.charAt(i) > '9') return false;
            }
            if (p.length() > 1 && p.startsWith("0")) return false;
            try {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        int first = Integer.parseInt(parts[0]), second = Integer.parseInt(parts[1]);
        return first == 10 || (first == 192 && second == 168)
                || (first == 172 && second >= 16 && second <= 31);
    }

    private void showScanView(String message) {
        hpMode = false;
        getSharedPreferences("karaoke", MODE_PRIVATE).edit().putString("last_mode", "").commit();
        pairingAttempt++;
        tvHttpPort = 0;
        if (message != null) scanText.setText(message);
        applyScanTheme(); // v1.3.8: tema bisa berubah dari halaman web
        webView.setVisibility(View.GONE);
        scanView.setVisibility(View.VISIBLE);
        // v1.4.9: belum tersambung ke TV, penjaga tidak perlu jalan.
        KeepAliveService.disconnectTv(this);
        KeepAliveService.stop(this);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable rounded(int fill, int edge, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setStroke(dp(1), edge);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private android.graphics.Typeface headingFont;

    private void applyScanTheme() {
        String mode = ThemeHelper.getTheme(this);
        boolean dark = ThemeHelper.isDark(this);
        boolean high = "contrast".equals(mode);
        int bg = ThemeHelper.isSpecial(mode) ? 0xFF000000 : dark ? 0xFF081327 : 0xFFF3F6F8;
        int ink = dark ? 0xFFF5FAFF : 0xFF081327;
        int soft = high ? ink : dark ? 0xFFB3C3D9 : 0xFF45576B;
        int accent = high ? 0xFFFFEA74 : dark ? 0xFF5CEBC7 : 0xFF006651;
        int surface = dark ? 0xFF13233D : 0xFFFFFFFF;
        int line = high ? ink : dark ? 0xFF455B76 : 0xFF95A9BD;
        scanView.setBackgroundColor(bg);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        if (headingFont == null) headingFont = android.graphics.Typeface.createFromAsset(getAssets(), "manrope.ttf");
        for (int id : new int[]{R.id.brand, R.id.heading, R.id.manual_label, R.id.kicker}) {
            TextView v = findViewById(id);
            v.setTypeface(headingFont);
            v.setTextColor(id == R.id.kicker ? accent : ink);
        }
        scanText.setTextColor(soft);
        for (int id : new int[]{R.id.manual_ip, R.id.manual_code}) {
            EditText field = findViewById(id);
            field.setTextColor(ink);
            field.setHintTextColor(soft);
            field.setBackground(rounded(surface, field.hasFocus() ? accent : line, 12));
            field.setOnFocusChangeListener((v, focus) ->
                    v.setBackground(rounded(surface, focus ? accent : line, 12)));
        }
        for (int id : new int[]{R.id.scan_btn, R.id.hp_btn, R.id.manual_btn, R.id.theme_btn, R.id.battery_btn}) {
            Button b = findViewById(id);
            boolean primary = id == R.id.scan_btn;
            int fg = primary ? bg : id == R.id.battery_btn ? soft : ink;
            int fill = primary ? accent : id == R.id.battery_btn ? bg : surface;
            b.setTypeface(headingFont);
            b.setTextColor(fg);
            b.setBackground(new android.graphics.drawable.RippleDrawable(ColorStateList.valueOf(0x335CEBC7),
                    rounded(fill, (id == R.id.manual_btn || id == R.id.hp_btn) ? accent : fill, 14), null));
            if (primary) b.setCompoundDrawableTintList(ColorStateList.valueOf(fg));
            if (id == R.id.theme_btn) b.setText("Tema · " + ThemeHelper.label(mode));
        }
    }

    private void showGlngToast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private void showThemeDialog() {
        String[] modes = {"system", "dark", "light", "amoled", "contrast"};
        String[] labels = {"Sistem · ikuti HP", "Navy", "Terang", "AMOLED", "Kontras tinggi"};
        int checked = java.util.Arrays.asList(modes).indexOf(ThemeHelper.getTheme(this));
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.Theme_Karaoke_Dialog)
                .setTitle("Tema tampilan")
                .setSingleChoiceItems(labels, checked, (d, index) -> {
                    ThemeHelper.setTheme(this, modes[index]);
                    applyScanTheme();
                    d.dismiss();
                })
                .setNegativeButton("Batal", null).show();
        dialog.getWindow().setBackgroundDrawable(rounded(0xFF13233D, 0xFF354C66, 20));
    }

    private void showWebView() {
        android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)
                getSystemService(INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(scanView.getWindowToken(), 0);
        scanView.setVisibility(View.GONE);
        webView.setVisibility(View.VISIBLE);
        // v1.4.9: mulai jaga koneksi + tawarkan baterai tanpa batas.
        KeepAliveService.start(this);
        maybePromptBattery();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_CAMERA) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchScanner();
            } else {
                showGlngToast("Izin kamera dibutuhkan untuk scan QR. "
                        + "Bisa pakai kode manual di bawah.");
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_SCAN && resultCode == RESULT_OK && data != null) {
            String url = data.getStringExtra("url");
            try {
                Uri u = Uri.parse(url == null ? "" : url);
                if ("http".equals(u.getScheme()) && "phone".equals(u.getQueryParameter("mode"))
                        && isValidIp(u.getHost()) && u.getPort() > 0) {
                    connectManual(u.getHost() + ":" + u.getPort(), u.getQueryParameter("code"));
                    return;
                }
            } catch (IllegalArgumentException ignored) {}
            showScanView("QR tidak sesuai. Scan QR pairing TV atau masukkan IP dan kode.");
            return;
        }
        if (requestCode == REQ_SCAN && resultCode == RESULT_CANCELED && data != null
                && "camera".equals(data.getStringExtra("error"))) {
            // v1.3.5: kamera gagal total setelah 3x coba. Arahkan user
            // ke entri kode manual di bawah, jangan dibiarkan bingung.
            showScanView("Kamera tidak bisa dibuka di HP ini. "
                    + "Masukkan IP TV dan kode 6 digit di bawah.");
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onResume() {
        super.onResume();
        uiForeground = true;
        if (hpMode) return;
        RemoteConnection conn = KeepAliveService.connection(this);
        conn.setListener(new RemoteConnection.Listener() {
            @Override public void onMessage(String json) { pushNativeEvent(json); }
            @Override public void onClosed(int code, String reason) {
                pushNativeEvent("{\"type\":\"_closed\",\"code\":" + code
                        + ",\"reason\":" + JSONObject.quote(reason) + "}");
            }
        });
        /* v2.4.0: status utuh (connected/connecting/authFailed +
           snapshot), bukan snapshot saja. */
        pushNativeEvent(conn.getStatusJson());
        conn.syncNow();
    }

    @Override
    protected void onPause() {
        uiForeground = false;
        KeepAliveService.connection(this).setListener(null);
        super.onPause();
    }

    /** Teruskan event native ke UI; hanya saat foreground. */
    private void pushNativeEvent(final String json) {
        if (!uiForeground || json == null) return;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (!uiForeground || webView == null) return;
                try {
                    webView.evaluateJavascript(
                            "window.__nativeWsEvent && window.__nativeWsEvent("
                                    + JSONObject.quote(json) + ")", null);
                } catch (Exception ignored) {}
            }
        });
    }

    private void exitFullscreen() {
        if (customView == null) return;
        FrameLayout decor = (FrameLayout) getWindow().getDecorView();
        decor.removeView(customView);
        customView = null;
        webView.setVisibility(View.VISIBLE);
        setRequestedOrientation(prevOrientation);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        if (customViewCallback != null) {
            customViewCallback.onCustomViewHidden();
            customViewCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (customView != null) { exitFullscreen(); return; }
        if (webView.getVisibility() != View.VISIBLE) { finish(); return; }
        webView.evaluateJavascript("window.dismissDialog && window.dismissDialog()", result -> {
            if (!isDestroyed() && !"true".equals(result)) leaveRemote();
        });
    }

    private void leaveRemote() {
        if (hpMode) { webView.stopLoading(); webView.loadUrl("about:blank"); showScanView(null); }
        else if (webView.getVisibility() == View.VISIBLE && !KeepAliveService.connection(this).isAccepted()) {
            KeepAliveService.disconnectTv(this);
            webView.stopLoading();
            showScanView(null);
        } else if (webView.getVisibility() == View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        // v1.4.9: user sengaja keluar (tombol Keluar / back), matikan
        // penjaga. Kalau activity hancur bukan karena keluar (misal
        // rotasi, yang sudah ditangani configChanges), service jalan
        // terus supaya koneksi tidak putus.
        if (isFinishing()) {
            KeepAliveService.disconnectTv(this);
            KeepAliveService.stop(this);
            try { if (hpServer != null) hpServer.close(); } catch (Exception ignored) {}
        }
        if (downloadReceiver != null) {
            try { unregisterReceiver(downloadReceiver); } catch (Exception e) {}
            downloadReceiver = null;
        }
        if (webView != null) webView.destroy();
        super.onDestroy();
    }

    /* ---------- v1.4.9: jaga remote tetap hidup ---------- */

    /** Tawarkan "baterai tanpa batas" sekali, setelah remote pertama
        kali tersambung ke TV. Tanpa ini, Doze + optimasi baterai
        bisa tetap membekukan koneksi walau foreground service jalan.
        Dialog sistem yang muncul sesudahnya yang menentukan; kalau
        user memilih "Nanti", tombol "Jaga tetap hidup" di layar scan
        bisa membukanya lagi. */
    private void maybePromptBattery() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        if (pm == null || pm.isIgnoringBatteryOptimizations(getPackageName())) return;
        SharedPreferences prefs = getSharedPreferences("karaoke", MODE_PRIVATE);
        if (prefs.getBoolean("battery_prompted", false)) return;
        prefs.edit().putBoolean("battery_prompted", true).apply();
        AlertDialog dialog = new AlertDialog.Builder(this, R.style.Theme_Karaoke_Dialog)
                .setTitle("Tetap terhubung?")
                .setMessage("Jika HP sering putus saat layar mati, izinkan Remote berjalan di latar belakang. Baterai bisa lebih cepat habis. Pengaturan ini bisa diubah nanti.")
                .setPositiveButton("Izinkan", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        openBatterySettings();
                    }
                })
                .setNegativeButton("Nanti", null)
                .show();
        dialog.getWindow().setBackgroundDrawable(rounded(0xFF13233D, 0xFF354C66, 20));
    }

    /** Layar sistem "optimasi baterai" untuk aplikasi ini. */
    private void openBatterySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(
                        Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {}
        }
    }

    /** Dialog dari tombol "Jaga tetap hidup" di layar scan. Dua
        langkah yang bikin remote awet: baterai tanpa batas, dan
        (khusus Xiaomi/Redmi/POCO) Autostart supaya sistem tidak
        mematikan aplikasi saat layar mati. */
    private void showKeepAliveDialog() {
        final boolean xiaomi = isXiaomi();
        final String[] items = xiaomi
                ? new String[]{"Baterai tanpa batas",
                        "Autostart (Xiaomi/POCO)", "Tutup"}
                : new String[]{"Baterai tanpa batas", "Tutup"};
        new AlertDialog.Builder(this, R.style.Theme_Karaoke_Dialog)
                .setTitle("Jaga remote tetap hidup")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String item = items[which];
                        if (item.startsWith("Baterai")) {
                            openBatterySettings();
                        } else if (item.startsWith("Autostart")) {
                            openAutostartSettings();
                        }
                    }
                })
                .show();
    }

    /** HP Xiaomi/Redmi/POCO? Merek ini yang punya layar Autostart
        sendiri dan paling agresif membunuh aplikasi latar belakang. */
    private static boolean isXiaomi() {
        String m = Build.MANUFACTURER;
        if (m == null) return false;
        m = m.toLowerCase();
        return m.contains("xiaomi") || m.contains("redmi") || m.contains("poco");
    }

    /** Layar Autostart MIUI. Kalau komponennya tidak ada (ROM lain /
        MIUI versi lain), jatuh ke detail aplikasi di Pengaturan. */
    private void openAutostartSettings() {
        try {
            Intent i = new Intent();
            i.setComponent(new ComponentName("com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"));
            startActivity(i);
            return;
        } catch (Exception ignored) {}
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception ignored) {}
    }

    private class JsBridge {
        private boolean collectionKey(String key) {
            return "karaokePlaylist.v1".equals(key) || "karaokeFavorit.v1".equals(key)
                    || "karaokeRiwayat.v1".equals(key);
        }

        @JavascriptInterface
        public String readCollection(String key) {
            if (!collectionKey(key)) return null;
            return getSharedPreferences("collections", MODE_PRIVATE).getString(key, null);
        }

        @JavascriptInterface
        public void saveCollection(String key, String json) {
            if (!collectionKey(key) || json == null) return;
            getSharedPreferences("collections", MODE_PRIVATE).edit().putString(key, json).apply();
        }

        /* v2.3.0 bridge koneksi native. */
        @JavascriptInterface
        public boolean nativeSend(String json) {
            return KeepAliveService.connection(MainActivity.this).send(json);
        }

        @JavascriptInterface
        public String nativeGetState() {
            return KeepAliveService.connection(MainActivity.this).getStatusJson();
        }

        @JavascriptInterface
        public void nativeReconnect() {
            if (tvIp != null && tvHttpPort > 0) {
                KeepAliveService.connectTv(MainActivity.this, tvIp, tvHttpPort, pairCode);
            }
        }

        @JavascriptInterface
        public void nativeDisconnect() {
            KeepAliveService.disconnectTv(MainActivity.this);
        }

        @JavascriptInterface
        public void rescan() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    KeepAliveService.disconnectTv(MainActivity.this);
                    webView.loadUrl("about:blank");
                    showScanView("Scan QR pairing atau masukkan IP dan kode dari TV.");
                }
            });
        }

        /** Dipanggil dari halaman web saat user menekan "Keluar". */
        @JavascriptInterface
        public void exitApp() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    finish();
                }
            });
        }

        /** Versi terinstall, dipakai halaman web untuk bandingkan dengan version.json. */
        @JavascriptInterface
        public int getVersionCode() {
            return getAppVersionCode();
        }

        @JavascriptInterface
        public String getVersionName() {
            return getAppVersionName();
        }

        /** v1.3.8: tema tampilan (system/dark/light) untuk halaman web,
            dibaca dari SharedPreferences supaya sama dengan layar
            pilihan native. */
        @JavascriptInterface
        public boolean isDarkTheme() {
            return ThemeHelper.isDark(MainActivity.this);
        }

        @JavascriptInterface
        public String getTheme() {
            return ThemeHelper.getTheme(MainActivity.this);
        }

        /** v1.3.8: simpan pilihan tema dari halaman web. Layar pilihan
            native membacanya lagi tiap kali tampil. */
        @JavascriptInterface
        public void setTheme(final String mode) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    ThemeHelper.setTheme(MainActivity.this, mode);
                    applyScanTheme();
                }
            });
        }

        /** Boleh install dari sumber tak dikenal? (Android 8+: toggle di Pengaturan) */
        @JavascriptInterface
        public boolean canInstallUnknown() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                return getPackageManager().canRequestPackageInstalls();
            }
            return true;
        }

        /** Buka halaman Pengaturan "install dari sumber tak dikenal" untuk aplikasi ini. */
        @JavascriptInterface
        public void openInstallSettings() {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(i);
                    }
                }
            });
        }

        /** Download APK update lalu buka installer sistem ("Pasang"). */
        @JavascriptInterface
        public void startUpdate(final String url) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                            && !getPackageManager().canRequestPackageInstalls()) {
                        openInstallSettings();
                        return;
                    }
                    startUpdateDownload(url);
                }
            });
        }

        /** Progress download update untuk halaman web, format JSON:
            {"state":"idle|downloading|done|failed","downloaded":0,"total":0} */
        @JavascriptInterface
        public String getUpdateProgress() {
            String s = "idle";
            long downloaded = 0;
            long total = 0;
            if (updateDownloadId >= 0) {
                DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm != null) {
                    DownloadManager.Query q = new DownloadManager.Query();
                    q.setFilterById(updateDownloadId);
                    android.database.Cursor c = null;
                    try {
                        c = dm.query(q);
                        if (c != null && c.moveToFirst()) {
                            int status = c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS));
                            downloaded = c.getLong(c.getColumnIndex(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
                            total = c.getLong(c.getColumnIndex(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
                            if (status == DownloadManager.STATUS_SUCCESSFUL) s = "done";
                            else if (status == DownloadManager.STATUS_FAILED) s = "failed";
                            else s = "downloading";
                        }
                    } catch (Exception e) {
                    } finally {
                        if (c != null) c.close();
                    }
                }
            }
            return "{\"state\":\"" + s + "\",\"downloaded\":" + downloaded + ",\"total\":" + total + "}";
        }

        /** Buka installer untuk APK update yang sudah selesai di-download.
            force=false dipakai jalur otomatis (sekali per download);
            force=true dipakai tombol Pasang (boleh coba lagi). */
        @JavascriptInterface
        public boolean installUpdate(boolean force) {
            return launchInstallForDownload(updateDownloadId, force);
        }
    }

    /** Status download update, atau -1 kalau tidak ada catatannya. */
    private int queryDownloadStatus(long id) {
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null || id < 0) return -1;
        DownloadManager.Query q = new DownloadManager.Query();
        q.setFilterById(id);
        android.database.Cursor c = null;
        try {
            c = dm.query(q);
            if (c != null && c.moveToFirst()) {
                return c.getInt(c.getColumnIndex(DownloadManager.COLUMN_STATUS));
            }
        } catch (Exception e) {
        } finally {
            if (c != null) c.close();
        }
        return -1;
    }

    /** Buka installer sistem untuk APK update yang sudah selesai di-download.
        Mengembalikan true kalau intent installer berhasil dilempar. Kalau
        gagal (misal URI tidak ketemu atau tidak ada activity yang menangani),
        mengembalikan false supaya halaman web bisa menampilkan tombol Pasang
        dan user tidak dibiarkan menunggu tanpa kabar. */
    private boolean launchInstallForDownload(long id, boolean force) {
        if (id < 0) return false;
        if (!force && id == installLaunchedId) return true;
        if (queryDownloadStatus(id) != DownloadManager.STATUS_SUCCESSFUL) return false;
        DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
        if (dm == null) return false;
        Uri uri = dm.getUriForDownloadedFile(id);
        if (uri == null) return false;
        try {
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(uri, "application/vnd.android.package-archive");
            install.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(install);
            installLaunchedId = id;
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Teruskan status update ke halaman web (dialog progress). */
    private void notifyJsUpdateState(final String state) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                try {
                    webView.evaluateJavascript(
                            "window.__updateState && window.__updateState('" + state + "')", null);
                } catch (Exception ignored) {}
            }
        });
    }

    private int getAppVersionCode() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return (int) getPackageManager().getPackageInfo(getPackageName(),
                        PackageManager.PackageInfoFlags.of(0)).getLongVersionCode();
            }
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode;
        } catch (Exception e) {
            return 0;
        }
    }

    private String getAppVersionName() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return getPackageManager().getPackageInfo(getPackageName(),
                        PackageManager.PackageInfoFlags.of(0)).versionName;
            }
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "";
        }
    }

    private void startUpdateDownload(String url) {
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return;
            DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
            req.setTitle("Karaoke GLNG update");
            req.setDescription("Mengunduh update...");
            req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            req.setDestinationInExternalFilesDir(this, Environment.DIRECTORY_DOWNLOADS, "karaoke-update.apk");
            req.setMimeType("application/vnd.android.package-archive");
            req.setAllowedOverRoaming(false);
            installLaunchedId = -1;
            updateDownloadId = dm.enqueue(req);
        } catch (Exception e) {
            // gagal mulai download: user bisa coba lagi dari tombol Update
        }
    }
}
