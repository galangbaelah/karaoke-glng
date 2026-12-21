package com.khalief.karaoke.tv;

import android.graphics.Bitmap;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.ByteArrayOutputStream;

/** Bikin QR code dari teks URL controller. */
public class QrCode {

    /** v2.1.0: bitmap QR digambar bulk lewat setPixels. Cara lama
        setPixel satu-satu 512x512 di TV/emulator lambat bisa makan
        puluhan detik, sehingga kotak QR di layar tunggu kosong putih
        karena fetch /qr.png keburu timeout dan tidak pernah diulang. */
    public static Bitmap makeBitmap(String text, int size) throws WriterException {
        QRCodeWriter writer = new QRCodeWriter();
        BitMatrix matrix = writer.encode(text, BarcodeFormat.QR_CODE, size, size);
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            int row = y * size;
            for (int x = 0; x < size; x++) {
                pixels[row + x] = matrix.get(x, y) ? 0xFF000000 : 0xFFFFFFFF;
            }
        }
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, size, 0, 0, size, size);
        return bmp;
    }

    public static byte[] makePng(String text, int size) throws WriterException {
        Bitmap bmp = makeBitmap(text, size);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        bmp.recycle();
        return out.toByteArray();
    }
}
