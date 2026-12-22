# Karaoke GLNG

### Karaoke GLNG TV + Karaoke GLNG Remote

Fork pribadi dari [khaliefk/karaoke](https://github.com/khaliefk/karaoke) (B.O.K), lisensi MIT, Copyright (c) 2026 Khalief Alwi. Lihat `LICENSE`.

Dua aplikasi Android untuk karaoke di rumah. TV menampilkan video dan suara. HP jadi remote.

- **Karaoke GLNG TV**: layar display di TV. Video karaoke tampil fullscreen, suara keluar dari TV. Layar tunggu berisi QR dan kode 6 digit.
- **Karaoke GLNG Remote**: remote di HP. Cari lagu, pilih lagu, antrean, putar, jeda, lanjut, sebelumnya, berikutnya, putar ulang, dan volume. HP tidak memutar suara/video.

## Perubahan pada sumber v2.7.1 (271)

Perbaikan Mode HP: halaman Mode HP kini disajikan dari server lokal `http://localhost` di HP (seperti TV), bukan `file:///android_asset`, karena embed YouTube menolak origin `file://` sehingga video tidak bisa dimuat pada tes fisik v2.7.0. Kode error player kini ditampilkan pada pesan gagal.

## Perubahan pada sumber v2.7.0 (270)

Mode Karaoke HP saja di APK Remote yang sama: pilih "Karaoke di HP saja" di layar awal, video dan antrean diputar langsung di HP tanpa TV/pairing. Pencarian tetap Invidious, kualitas adaptif 1080p → 720p → 480p, tanpa mikrofon. Mode Remote TV tetap seperti sebelumnya.

## Perubahan pada sumber v2.6.0 (260)

Logo G dan tema Navy tersedia di TV dan Remote. Pilihan tema HP juga meliputi Sistem, Terang, AMOLED dan Kontras tinggi. Tidak ada fitur mikrofon HP.

## Uji lokal

1. Gunakan [petunjuk build lokal](docs/build-apk.md). `version.json` mengikuti kode sumber v2.6.0 (260). Kedua APK resmi di `apks/` masih v2.5.1 (251).
2. Setelah build berhasil, pasang `build/uji/karaoke-tv-uji.apk` di TV dan `build/uji/karaoke-remote-uji.apk` di HP. Keduanya bertanda **(Uji)** dan menyimpan data terpisah dari aplikasi lama.
3. Tutup aplikasi TV lama dan buka pasangan **(Uji)**. Halaman Remote berasal dari APK TV, jadi kedua aplikasi perlu memakai build yang sama.

Gunakan jaringan rumah tepercaya dan lewati pembaruan saat uji lokal.

## Favorit dan Riwayat

Ketuk bintang untuk menyimpan favorit. Tab **Favorit** juga menampilkan 50 lagu terakhir. Ketuk judul atau **+** untuk memasukkan lagu ke Pilihan. HP menyimpan Pilihan, Favorit dan Riwayat secara lokal.

## Cara pakai

1. HP dan TV harus di WiFi rumah yang sama. TV juga butuh internet untuk video.
2. Buka **Karaoke GLNG TV** di TV. Muncul QR besar dan kode 6 digit.
3. Buka **Karaoke GLNG Remote** di HP, scan QR di TV atau masukkan IP TV dan kode manual (port boleh ditambah, misalnya `192.168.1.20:8082`).
4. Ketuk judul atau **+** untuk mengumpulkan lagu. Buka **Pilihan**, isi nama penyanyi jika ingin, lalu ketuk **Kirim & Putar**. Nama ini berlaku untuk seluruh kiriman. Lagu pertama mulai jika TV kosong. Jika TV sedang memutar lagu atau dijeda, lagu baru masuk di belakang antrean.
5. Lagu keluar dari Pilihan setelah TV mengonfirmasi penerimaan. TV menolak ID video yang sedang diputar atau mengantre dan menampung maksimal 100 lagu menunggu. Hapus Pilihan dan Kosongkan Antrean TV meminta konfirmasi terpisah.
6. Ketika koneksi terputus, Remote mencoba tersambung otomatis memakai token sesi yang berlaku 12 jam. Masa tunggu kode lama 60 detik. Untuk ganti TV pilih **Putuskan**, lalu **QR atau kode baru**. Jika IP TV berubah, sambungkan kembali dengan alamat baru.
7. Jika YouTube gagal, tekan putar untuk mencoba lagi atau pilih lagu berikutnya. Jika proses TV terhenti, buka kembali TV untuk memulihkan sesi streaming terakhir. Posisi disimpan per 15 detik dan dibuang setelah 12 jam atau saat keluar dari TV.

## Izin — mana yang opsional

- **Kamera (HP)**: hanya untuk scan QR. Tolak saja kalau mau masukkan kode manual.
- **Baterai HP** dapat diatur dari layar sambung jika ponsel sering menghentikan Remote saat layar mati.
- **Media audio/video (TV)**: hanya untuk file lagu lokal di TV. Tolak kalau hanya streaming.
- **Install paket**: hanya untuk update dari dalam aplikasi. Periksa sumber dan dialognya sebelum setuju.

## Anti-lag jaringan

- Kualitas adaptif meminta 1080p setiap awal lagu, lalu 720p dan 480p setiap empat detik buffering berkelanjutan. YouTube menentukan kualitas akhir. Perubahan kualitas tidak memuat ulang video atau mengubah penayangan iklan.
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

Aplikasi memeriksa `version.json` di `galangbaelah/karaoke-glng`. Kolom `remote` dan `tv` tetap kosong sampai APK v2.6.0 bertanda tangan resmi tersedia. Selama kedua kolom kosong, aplikasi tidak menawarkan unduhan otomatis.

## Lisensi

MIT. Bebas dipakai, diubah, dan disebar ulang, asalkan mencantumkan nama pemegang hak cipta dan teks lisensinya. Rincian ada di `LICENSE`. Konten video/lagu tetap tunduk pada hak cipta dan ketentuan layanan sumbernya.
