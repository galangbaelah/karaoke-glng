# Karaoke Glng

### Karaoke Glng TV + Karaoke Glng Remote

Fork pribadi dari [khaliefk/karaoke](https://github.com/khaliefk/karaoke) (B.O.K), lisensi MIT, Copyright (c) 2026 Khalief Alwi. Lihat `LICENSE`.

Dua aplikasi Android untuk karaoke di rumah. TV menampilkan video dan suara. HP jadi remote.

- **Karaoke Glng TV**: layar display di TV. Video karaoke tampil fullscreen, suara keluar dari TV. Layar tunggu berisi QR dan kode 6 digit.
- **Karaoke Glng Remote**: remote di HP. Cari lagu, pilih lagu, antrean, putar, jeda, lanjut, sebelumnya, berikutnya, putar ulang, dan volume. HP tidak memutar suara/video.

## Cara pasang

1. Ambil APK hanya dari repo fork ini (`apks/bok-tv.apk` untuk TV, `apks/bok-remote.apk` untuk HP) atau rilis fork ini.
2. Izinkan sementara pemasangan dari sumber tidak dikenal untuk file manager/browser yang dipakai, lalu pasang APK-nya.
3. Sesudah selesai, matikan lagi izin install aplikasi tak dikenal itu.

Catatan: APK yang ada di fork saat ini masih hasil build upstream. Build rilis versi Karaoke Glng dengan keystore sendiri adalah langkah berikutnya; periksa dialog update sebelum menyetujui pemasangan apa pun.

## Favorit dan Riwayat

Ketuk ☆ di hasil pencarian, playlist, atau lagu yang sedang diputar untuk menyimpan favorit. Tab ⭐ Favorit berisi daftar Favorit dan Riwayat (maks 50 lagu terakhir). Ketuk lagu untuk memutar, ketuk + untuk antrean, ✕ untuk menghapus satu, dan Bersihkan untuk mengosongkan riwayat. Semua tersimpan lokal di HP Remote saja, tanpa akun.

## Cara pakai

1. HP dan TV harus di WiFi rumah yang sama. TV juga butuh internet untuk video.
2. Buka **Karaoke Glng TV** di TV. Muncul QR besar dan kode 6 digit.
3. Buka **Karaoke Glng Remote** di HP, scan QR di TV atau masukkan kode manual.
4. Cari lagu di HP, ketuk untuk langsung putar atau tombol + untuk antrean.
5. Kontrol jeda/lanjut/volume dari HP. Kalau koneksi putus, scan ulang QR TV.

## Izin — mana yang opsional

- **Kamera (HP)**: hanya untuk scan QR. Tolak saja kalau mau masukkan kode manual.
- **Mic (HP)**: hanya kalau mau menyanyi lewat mic HP. Tolak kalau pakai mic wireless di TV.
- **Media audio/video (TV)**: hanya untuk file lagu lokal di TV. Tolak kalau hanya streaming.
- **Install paket**: hanya untuk update dari dalam aplikasi. Periksa sumber dan dialognya sebelum setuju.

## Anti-lag jaringan

- Di Remote, pilih **Kualitas anti-lag**: Hemat 360p untuk WiFi lemot, **Seimbang 480p** (default, teks karaoke tetap terbaca), Jernih 720p, atau Auto YouTube. Ini saran kualitas ke player; YouTube bisa mengabaikannya.
- TV sedekat mungkin ke router, pakai **5GHz** bila TV dan router mendukung, hindari channel WiFi yang bertabrakan dengan tetangga.
- Bila DNS bawaan ISP lemot, set DNS di router ke **1.1.1.1** dan **1.0.0.1**.
- Antrean berikutnya di-prefetch ringan (koneksi + thumbnail), bukan diunduh videonya.
- Lagu yang sering diputar bisa diunduh ke TV dari tab Download agar tidak streaming ulang.

## Keamanan jaringan

- Pakai hanya di **WiFi rumah tepercaya**. Jangan pakai WiFi publik/tamu bersama orang tak dikenal.
- **Jangan port-forward port 8080/8081** ke internet.
- Server TV berjalan di jaringan lokal tanpa enkripsi; tutup aplikasi TV saat tidak karaoke.
- Kode pairing hanya tampil di layar TV dan berganti berkala; kode salah 5 kali mengunci perangkat itu 60 detik.
- Pencarian lagu memakai instance Invidious pihak ketiga; operatornya bisa melihat IP dan kata pencarian.

## Update

Update checker versi ini menunjuk `version.json` dan APK di fork `galangbaelah/karaoke-glng`, bukan upstream. Tetap periksa dialog update sebelum memasang.

## Lisensi

MIT. Bebas dipakai, diubah, dan disebar ulang, asalkan mencantumkan nama pemegang hak cipta dan teks lisensinya. Rincian ada di `LICENSE`. Konten video/lagu tetap tunduk pada hak cipta dan ketentuan layanan sumbernya.
