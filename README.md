# Karaoke GLNG

### Karaoke GLNG TV + Karaoke GLNG Remote

Fork pribadi dari [khaliefk/karaoke](https://github.com/khaliefk/karaoke) (B.O.K), lisensi MIT, Copyright (c) 2026 Khalief Alwi. Lihat `LICENSE`.

Dua aplikasi Android untuk karaoke di rumah. TV menampilkan video dan suara. HP jadi remote.

- **Karaoke GLNG TV**: layar display di TV. Video karaoke tampil fullscreen, suara keluar dari TV. Layar tunggu berisi QR dan kode 6 digit.
- **Karaoke GLNG Remote**: remote di HP. Cari lagu, pilih lagu, antrean, putar, jeda, lanjut, sebelumnya, berikutnya, putar ulang, dan volume. HP tidak memutar suara/video.

## Pasang

Versi rilis saat ini **v2.2.1 (221)**. APK rilis ada di `apks/` dan `version.json` menunjuk ke file yang sama:

- `apks/bok-tv.apk` — Karaoke GLNG TV, 1.201.855 byte, SHA-256 `539552155dde38683010a29432046a9d3d5a9e7288e2f32d5859e57b0798026d`.
- `apks/bok-remote.apk` — Karaoke GLNG Remote, 653.502 byte, SHA-256 `5636f6bc8880ab2fa98ed28dd525dce11b957fe26b9c96ac5ff719fb554f5d7b`.

Pasang APK TV di TV dan APK Remote di HP. Keduanya bertanda tangan keystore rilis yang sama dengan versi sebelumnya, jadi bisa menimpa instalasi lama tanpa menghapus data.

File `apks/karaoke-tv-debug.apk` dan `apks/karaoke-remote-debug.apk` adalah build debug lama yang masih disimpan sebagai arsip; jangan dipasang untuk pemakaian.

Untuk build sendiri dari source, gunakan [petunjuk build lokal](docs/build-apk.md). Build uji bertanda **(Uji)** menyimpan data terpisah dari aplikasi rilis. Halaman Remote berasal dari APK TV, jadi kedua aplikasi perlu memakai build yang sama. Gunakan jaringan rumah tepercaya dan lewati pembaruan saat uji lokal.

## Favorit dan Riwayat

Ketuk ☆ di hasil pencarian, playlist, atau lagu yang sedang diputar untuk menyimpan favorit. Tab ⭐ Favorit berisi daftar Favorit dan Riwayat (maks 50 lagu terakhir). Ketuk lagu untuk memutar, ketuk + untuk antrean, ✕ untuk menghapus satu, dan Bersihkan untuk mengosongkan riwayat. Semua tersimpan lokal di HP Remote saja, tanpa akun.

## Cara pakai

1. HP dan TV harus di WiFi rumah yang sama. TV juga butuh internet untuk video.
2. Buka **Karaoke GLNG TV** di TV. Muncul QR besar dan kode 6 digit.
3. Buka **Karaoke GLNG Remote** di HP, scan QR di TV atau masukkan IP TV dan kode manual (port boleh ditambah, misalnya `192.168.1.20:8082`).
4. Cari lagu di HP, ketuk untuk langsung putar atau tombol + untuk antrean.
5. TV mempertahankan sesi selama 60 detik setelah mendeteksi HP terakhir terputus. Remote mencoba tersambung otomatis. Setelah memilih **Putus**, ketuk **Sambungkan lagi** untuk kembali. Mic harus dinyalakan ulang. Jika alamat TV berubah atau kode kedaluwarsa, pilih **QR atau kode baru**.
6. **Kosongkan antrean TV** mempertahankan playlist HP. **Hapus simpanan playlist** meminta konfirmasi dan hanya menghapus playlist HP. **Putar playlist** mengganti antrean TV dengan pilihan di HP.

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

Update checker menunjuk `version.json` di fork `galangbaelah/karaoke-glng`, bukan upstream. Isinya sinkron dengan rilis v2.2.1 (221): field `tv` dan `remote` menunjuk `apks/bok-tv.apk` dan `apks/bok-remote.apk` di branch `main`. Tetap periksa dialog update sebelum memasang.

## Lisensi

MIT. Bebas dipakai, diubah, dan disebar ulang, asalkan mencantumkan nama pemegang hak cipta dan teks lisensinya. Rincian ada di `LICENSE`. Konten video/lagu tetap tunduk pada hak cipta dan ketentuan layanan sumbernya.
