package com.khalief.karaoke.tv;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.Base64;
import java.util.zip.ZipFile;

/** Sajikan aset APK lewat server produksi untuk tests/browser.py. */
public class BrowserServer {
    public static void main(String[] args) throws Exception {
        try (ZipFile apk = new ZipFile("build/uji/karaoke-tv-uji.apk")) {
            KaraokeServer.PORT_PAIRS[0] = new int[]{18080, 18081};
            KaraokeServer server = new KaraokeServer("192.168.1.20", "123456",
                    path -> apk.getInputStream(apk.getEntry("assets/" + path)),
                    () -> Base64.getDecoder().decode(
                            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="));
            try {
                System.out.println(server.start());
                BufferedReader commands = new BufferedReader(new InputStreamReader(System.in));
                String cmd;
                while ((cmd = commands.readLine()) != null) {
                    if ("expire".equals(cmd)) server.expireSession(System.currentTimeMillis() + 65000);
                }
            } finally {
                server.stop();
            }
        }
    }
}
