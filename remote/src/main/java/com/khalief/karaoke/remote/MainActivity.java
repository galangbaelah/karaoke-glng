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
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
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
    private static final int REQ_MIC = 102;

    private WebView webView;
    private View scanView;
    private TextView scanText;
    private long updateDownloadId = -1;
    private long installLaunchedId = -1;
    private BroadcastReceiver downloadReceiver;
    /* Mic HP (v1.3.0): alamat TV + kode pairing dari QR yang di-scan,
       dipakai MicStreamer untuk sambung WebSocket sendiri ke TV. */
    private String tvIp;
    private String pairCode;
    /* v1.3.9: port aktual TV. Server TV bisa pindah port kalau 8080/8081
       kepakai; QR membawa port HTTP-nya, /api/info membawa port WS-nya. */
    private int tvWsPort;
    private int tvHttpPort;
    private volatile boolean uiForeground = false;
    private int pairingAttempt;
    private boolean pendingMic;
    private int micGeneration;
    private MicStreamer micStreamer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashHandler();
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webview);
        scanView = findViewById(R.id.scan_view);
        scanText = findViewById(R.id.scan_text);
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

        styleNavyPremiumMotion();

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        webView.setWebChromeClient(new WebChromeClient());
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
                /* v2.4.0: JS baru siap sesudah halaman selesai dimuat;
                   dorong status koneksi aktual + minta state segar,
                   supaya titik status tidak merah palsu. */
                RemoteConnection conn = KeepAliveService.connection(MainActivity.this);
                pushNativeEvent(conn.getStatusJson());
                conn.syncNow();
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request,
                                        WebResourceError error) {
                if (request.isForMainFrame() && tvHttpPort <= 0) {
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
        } else {
            showScanView(null);
        }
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
        stopMicStream(); // scan ulang = sesi baru, mic lama harus mati
        micStreamer = null; // v1.3.1: buang streamer lama supaya start
        // berikutnya memakai kode pairing BARU dari QR yang di-scan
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
        stopMicStream();
        final int attempt = ++pairingAttempt;
        final int[] ports = selected == 0 ? HTTP_PORTS : new int[]{selected};
        tvIp = ip;
        pairCode = code;
        tvWsPort = 0;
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
                        tvWsPort = port + 1;
                        /* v2.3.0: koneksi kontrol native mulai sekarang,
                           WebView tinggal UI. */
                        KeepAliveService.connectTv(MainActivity.this, ip, port, code);
                        webView.loadUrl("http://" + ip + ":" + port + "/?mode=phone&code=" + code);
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
            c.setConnectTimeout(800);
            c.setReadTimeout(800);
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
        pairingAttempt++;
        tvWsPort = 0;
        stopMicStream();
        if (message != null) scanText.setText(message);
        applyScanTheme(); // v1.3.8: tema bisa berubah dari halaman web
        webView.setVisibility(View.GONE);
        scanView.setVisibility(View.VISIBLE);
        // v1.4.9: belum tersambung ke TV, penjaga tidak perlu jalan.
        KeepAliveService.stop(this);
    }

    /** v1.3.8: terapkan tema (Sistem/Gelap/Terang) ke layar pilihan.
        Dipanggil tiap kali layar pilihan tampil, supaya pilihan yang
        diubah dari halaman web langsung kebaca di sini. */
    /** Navy Premium: cincin glow logo, animasi masuk halus, dan
        umpan balik tekan (skala 0,97) pada tombol utama/chip. */
    private void styleNavyPremiumMotion() {
        View logo = findViewById(R.id.logo_img);
        if (logo != null) logo.setElevation(dp(8));
        View card = findViewById(R.id.card_view);
        if (card != null) {
            card.setAlpha(0f);
            card.setTranslationY(dp(24));
            card.animate().alpha(1f).translationY(0f).setDuration(320)
                    .setInterpolator(new android.view.animation.DecelerateInterpolator())
                    .start();
        }
        int[] pressIds = {R.id.scan_btn, R.id.manual_btn, R.id.theme_btn, R.id.battery_btn};
        for (int id : pressIds) {
            final View v = findViewById(id);
            if (v == null) continue;
            v.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View view, android.view.MotionEvent e) {
                    if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                        view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(120).start();
                    } else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                            || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                        view.animate().scaleX(1f).scaleY(1f).setDuration(160).start();
                    }
                    return false;
                }
            });
        }
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private GradientDrawable rounded(int fill, int stroke, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp((int) radiusDp));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private GradientDrawable primaryGradient() {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF00CFFF, 0xFF2563EB, 0xFF9333EA});
        g.setShape(GradientDrawable.RECTANGLE);
        g.setCornerRadius(dp(999));
        return g;
    }

    private void applyScanTheme() {
        // Navy Premium: layar sambung selalu navy premium, tidak
        // mengikuti tema terang HP, supaya identitasnya konsisten.
        boolean dark = true;
        TextView title = findViewById(R.id.title_text);
        if (title != null) {
            SpannableString ts = new SpannableString("KARAOKE GLNG");
            ts.setSpan(new ForegroundColorSpan(0xFFFFFFFF), 0, 7, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            title.setText(ts);
            final TextView ft = title;
            title.post(new Runnable() {
                @Override public void run() {
                    float w = ft.getPaint().measureText("KARAOKE GLNG");
                    float start = ft.getPaint().measureText("KARAOKE ");
                    float f = start / w;
                    ft.getPaint().setShader(new LinearGradient(0, 0, w, 0,
                            new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0xFF00CFFF, 0xFF2563EB, 0xFFA855F7},
                            new float[]{0f, f, f + 0.01f, (f + 1f) / 2f, 1f},
                            Shader.TileMode.CLAMP));
                    ft.invalidate();
                }
            });
        }
        TextView subtitle = findViewById(R.id.subtitle_text);
        if (subtitle != null) subtitle.setTextColor(ThemeHelper.muted(dark));
        View card = findViewById(R.id.card_view);
        if (card != null) {
            card.setBackground(rounded(0xE60A1B3D, 0xFF33549B, 28));
            card.setElevation(dp(6));
        }
        if (scanText != null) {
            scanText.setTextColor(0xFFEAF2FF);
            String cur = scanText.getText().toString();
            if (cur.startsWith("Pilih cara sambung")) {
                SpannableString ss = new SpannableString(cur);
                int a = cur.indexOf("scan QR-nya");
                if (a >= 0) ss.setSpan(new ForegroundColorSpan(0xFF00CFFF), a, a + 11, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                int b = cur.indexOf("kode 6 digit");
                if (b >= 0) ss.setSpan(new ForegroundColorSpan(0xFF00CFFF), b, b + 12, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                scanText.setText(ss);
            }
        }
        TextView label = findViewById(R.id.manual_label);
        if (label != null) label.setTextColor(ThemeHelper.muted(dark));
        int[] inputIds = {R.id.manual_ip, R.id.manual_code};
        for (int id : inputIds) {
            EditText et = findViewById(id);
            if (et != null) {
                et.setTextColor(0xFFEAF2FF);
                et.setHintTextColor(0xFF8FA8CF);
                et.setBackground(rounded(0xFF0A1B3D, 0xFF33549B, 999));
                et.setBackgroundTintList(null);
            }
        }
        int[] primaryIds = {R.id.scan_btn, R.id.manual_btn};
        for (int id : primaryIds) {
            Button b = findViewById(id);
            if (b != null) {
                b.setBackground(primaryGradient());
                b.setBackgroundTintList(null);
                b.setTextColor(0xFFFFFFFF);
                b.setElevation(dp(6));
            }
        }
        updateThemeButton();
    }


    /** Toast gaya Navy Premium GLNG, bukan toast bawaan lama. */
    private void showGlngToast(String msg) {
        TextView t = new TextView(this);
        t.setText(msg); t.setTextColor(0xFFEAF2FF); t.setTextSize(15);
        t.setPadding(44, 28, 44, 28);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xFF0A2A66, 0xFF3B1470});
        bg.setCornerRadius(999); bg.setStroke(2, 0xFF38BDF8);
        t.setBackground(bg);
        Toast toast = new Toast(this);
        toast.setView(t); toast.setDuration(Toast.LENGTH_LONG);
        toast.setGravity(android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL, 0, 120);
        toast.show();
    }

    private void updateThemeButton() {
        boolean dark = true; // chip selalu navy premium
        int[] chipIds = {R.id.theme_btn, R.id.battery_btn};
        for (int id : chipIds) {
            Button b = findViewById(id);
            if (b != null) {
                b.setBackground(rounded(0xE60A1B3D, 0xFF33549B, 999));
                b.setBackgroundTintList(null);
                b.setTextColor(0xFFEAF2FF);
                b.setElevation(0);
            }
        }
        Button b = findViewById(R.id.theme_btn);
        if (b != null) b.setText("Tema: " + ThemeHelper.label(ThemeHelper.getTheme(this)) + "  \u2304");
    }

    /** v1.3.8: dialog pilih tema. Pilih langsung tersimpan + diterapkan. */
    private void showThemeDialog() {
        final String[] modes = {ThemeHelper.SYSTEM, ThemeHelper.DARK, ThemeHelper.LIGHT};
        String[] labels = {"Sistem (ikut HP)", "Gelap", "Terang"};
        String cur = ThemeHelper.getTheme(this);
        int checked = 0;
        for (int i = 0; i < modes.length; i++) {
            if (modes[i].equals(cur)) checked = i;
        }
        new AlertDialog.Builder(this, R.style.Theme_Karaoke_Dialog)
                .setTitle("Tema tampilan")
                .setSingleChoiceItems(labels, checked,
                        new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        ThemeHelper.setTheme(MainActivity.this, modes[which]);
                        d.dismiss();
                        applyScanTheme();
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showWebView() {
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
        } else if (requestCode == REQ_MIC) {
            if (!pendingMic) return;
            pendingMic = false;
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startMicStream();
            } else {
                // ditolak: beri tahu halaman web, biar tombol balik OFF
                // dengan pesan sopan. JANGAN crash.
                jsMicState("denied");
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

    @Override
    public void onBackPressed() {
        if (webView.getVisibility() == View.VISIBLE && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onDestroy() {
        stopMicStream();
        // v1.4.9: user sengaja keluar (tombol Keluar / back), matikan
        // penjaga. Kalau activity hancur bukan karena keluar (misal
        // rotasi, yang sudah ditangani configChanges), service jalan
        // terus supaya koneksi tidak putus.
        if (isFinishing()) {
            KeepAliveService.stop(this);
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
        new AlertDialog.Builder(this, R.style.Theme_Karaoke_Dialog)
                .setTitle("Baterai tanpa batas?")
                .setMessage("Supaya remote tidak mati sendiri saat diminimize "
                        + "atau layar HP mati, izinkan aplikasi ini berjalan "
                        + "tanpa batasan baterai. Di layar berikutnya pilih "
                        + "Izinkan.")
                .setPositiveButton("Izinkan", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        openBatterySettings();
                    }
                })
                .setNegativeButton("Nanti", null)
                .show();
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

    /* ---------- Mic HP (v1.3.0) ---------- */

    /** Dipanggil dari halaman web saat user menekan tombol mic ON/OFF. */
    private void setMic(boolean on) {
        if (!on) {
            stopMicStream();
            return;
        }
        if (tvIp == null || pairCode == null || tvWsPort <= 0) {
            jsMicState("error");
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                == PackageManager.PERMISSION_GRANTED) {
            startMicStream();
        } else {
            pendingMic = true;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        }
    }

    /* v1.3.1: SELALU buat MicStreamer baru dengan tvIp/pairCode saat
       ini. Streamer lama menyimpan kode pairing dari QR pertama;
       setelah scan ulang (kode berotasi) kode itu sudah mati dan
       mic tidak akan pernah bisa ON lagi sampai aplikasi di-restart
       (bug v1.3.0). MicStreamer.start() sendiri sudah idempotent. */
    private void startMicStream() {
        stopMicStream();
        final int generation = micGeneration;
        micStreamer = new MicStreamer(tvIp, tvWsPort, pairCode, new MicStreamer.Listener() {
            @Override
            public void onMicState(final String state) {
                runOnUiThread(() -> {
                    if (generation == micGeneration) jsMicState(state);
                });
            }
        });
        micStreamer.start();
    }

    private void stopMicStream() {
        pendingMic = false;
        micGeneration++;
        if (micStreamer != null) micStreamer.stop();
        micStreamer = null;
    }

    /** Teruskan status mic ke halaman web (tombol + pesan). */
    private void jsMicState(final String state) {
        runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (webView == null) return;
                try {
                    webView.evaluateJavascript(
                            "window.__micState && window.__micState('" + state + "')", null);
                } catch (Exception ignored) {}
            }
        });
    }

    /** Dipanggil dari halaman web saat user menekan "Scan Ulang QR TV". */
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

        // Mic mengikuti port koneksi kontrol yang sudah dikonfirmasi TV.
        @JavascriptInterface
        public void connectedPort(final int port) {
            runOnUiThread(() -> {
                for (int http : HTTP_PORTS) {
                    if (port == http + 1) tvWsPort = port;
                }
            });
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

        /** Mic HP on/off (v1.3.0). Berjalan di thread binder, jadi
            dilempar ke UI thread dulu. */
        @JavascriptInterface
        public void setMicOn(final boolean on) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    setMic(on);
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
