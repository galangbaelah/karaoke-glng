package com.khalief.karaoke.tv;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.ByteArrayOutputStream;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.zip.ZipFile;

/** Sajikan aset APK lewat server produksi untuk tests/browser.py. */
public class BrowserServer {
    private static byte[] qr() throws Exception {
        var bits = new QRCodeWriter().encode("http://192.168.1.20:18080/?mode=phone&code=123456",
                BarcodeFormat.QR_CODE, 512, 512);
        var image = new BufferedImage(512, 512, BufferedImage.TYPE_BYTE_BINARY);
        for (int x=0; x<512; x++) for (int y=0; y<512; y++)
            image.setRGB(x, y, bits.get(x, y) ? 0 : 0xffffff);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    public static void main(String[] args) throws Exception {
        try (ZipFile apk = new ZipFile(args.length == 0 ? "build/uji/karaoke-tv-uji.apk" : args[0])) {
            KaraokeServer.PORT_PAIRS[0] = new int[]{18080, 18081};
            KaraokeServer server = new KaraokeServer("192.168.1.20", "123456",
                    path -> apk.getInputStream(apk.getEntry("assets/" + path)),
                    BrowserServer::qr);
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
