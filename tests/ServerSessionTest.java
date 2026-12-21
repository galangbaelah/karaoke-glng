package com.khalief.karaoke.tv;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.URL;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;

// Server HTTP + WS asli, tanpa Android. Batas waktu sesi diuji tanpa tidur 60 detik.
public class ServerSessionTest {
    static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        System.out.println("PASS " + label);
    }

    static class Client extends WebSocketClient {
        final LinkedBlockingQueue<String> inbox = new LinkedBlockingQueue<>();
        Client(KaraokeServer server, String role, boolean mic) throws Exception {
            super(new URI("ws://127.0.0.1:" + server.getWsPort()));
            if (!connectBlocking(3, TimeUnit.SECONDS)) throw new AssertionError("connect");
            send("{\"type\":\"auth\",\"role\":\"" + role + "\",\"code\":\"" + server.getCode()
                    + "\",\"mic\":" + mic + "}");
            String reply = take();
            if (reply == null || !reply.contains("hello")) throw new AssertionError("hello");
        }
        String take() throws Exception { return inbox.poll(2, TimeUnit.SECONDS); }
        public void onMessage(String s) { inbox.add(s); }
        public void onOpen(ServerHandshake h) {}
        public void onClose(int code, String reason, boolean remote) {}
        public void onError(Exception e) { throw new AssertionError(e); }
    }

    public static void main(String[] args) throws Exception {
        KaraokeServer server = new KaraokeServer("127.0.0.1", "123456",
                name -> new ByteArrayInputStream(new byte[0]), () -> new byte[]{1});
        try {
            server.rotateCodeNow();
            check(server.join("123456", false, null), "QR saat rotasi masih bisa dipakai");
            server.phoneDisconnected();
            server.expireSession(System.currentTimeMillis() + 35000);
            check(server.join("123456", false, null), "bisa kembali setelah batas rotasi 30 dtk");
            server.phoneDisconnected();
            server.expireSession(System.currentTimeMillis() + 65000);
            check(!server.checkCode("123456") && !server.join(server.getCode(), true, null),
                    "sesi lama berakhir, mic tidak membuka sesi");

            int port = server.start();
            String base = "http://127.0.0.1:" + port;
            server.setIpProvider(() -> "192.168.1.20");
            for (int i=0; i<100 && server.getIp().equals("127.0.0.1"); i++) Thread.sleep(50);
            check(server.controllerUrl().equals("http://192.168.1.20:" + port
                    + "/?mode=phone&code=" + server.getCode()), "URL QR mengikuti IP jaringan yang baru aktif");
            server.setIpProvider(() -> "192.168.1.30");
            for (int i=0; i<100 && !server.getIp().equals("192.168.1.30"); i++) Thread.sleep(50);
            check(server.controllerUrl().startsWith("http://192.168.1.30:" + port + "/"), "IP berubah tanpa restart");
            // curl, bukan URL.openStream: sandbox VM mencegat TCP antar-proses Java.
            Process curl = new ProcessBuilder("curl", "-s", "--noproxy", "*", base + "/api/info").start();
            String info = new String(curl.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            curl.waitFor();
            check(info.contains("\"wsPort\":" + (port+1)), "port HTTP dan WS cocok");
            Client tv = new Client(server, "tv", false);
            Client first = new Client(server, "phone", false);
            Client second = new Client(server, "phone", false);
            check(tv.take().contains("peer_joined"), "TV mendapat notifikasi HP pertama");
            check(!server.join(server.getCode(), true, null), "mic ditolak saat ada HP");
            second.send("{\"type\":\"ping\"}");
            check(second.take().contains("pong"), "heartbeat lewat WebSocket");
            String token = server.issueSession();
            String code = server.getCode();
            first.closeBlocking();
            second.send("{\"type\":\"get_state\"}");
            check(tv.take().contains("get_state") && server.isPhoneConnected(), "HP lain tetap mengontrol TV");
            second.closeBlocking();
            for (int i=0; i<100 && server.isPhoneConnected(); i++) Thread.sleep(20);
            check(!server.isPhoneConnected(), "HP terakhir putus");
            server.expireSession(System.currentTimeMillis() + 35000);
            check(tv.inbox.isEmpty() && server.getCode().equals(code), "tidak reset saat menunggu HP");
            Client back = new Client(server, "phone", false);
            server.expireSession(System.currentTimeMillis() + 65000);
            check(server.isPhoneConnected() && tv.take().contains("peer_joined"), "reconnect membatalkan reset");
            back.closeBlocking();
            for (int i=0; i<100 && server.isPhoneConnected(); i++) Thread.sleep(20);
            server.expireSession(System.currentTimeMillis() + 65000);
            check(tv.take().contains("peer_left") && !server.checkCode(code), "reset hanya setelah masa sambung ulang habis");
            check(server.join(code, false, token), "token memulihkan sesi setelah kode kedaluwarsa");
            server.phoneDisconnected();
            tv.closeBlocking();
            server.stop();
            server = new KaraokeServer("127.0.0.1", "654321",
                    name -> new ByteArrayInputStream(new byte[0]), () -> new byte[]{1});
            check(server.start() == port, "restart langsung memakai kembali port yang sama");
        } finally {
            server.stop();
        }
    }
}
