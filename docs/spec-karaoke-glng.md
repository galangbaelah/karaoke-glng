# Karaoke Glng — Spec Kit ringkas

## Constitution
- Fork pribadi dari khaliefk/karaoke (MIT, Copyright Khalief Alwi). Lisensi dan atribusi upstream dipertahankan.
- Keamanan dulu: hanya WiFi rumah tepercaya, jangan port-forward 8080/8081, izin sensitif opsional dan dijelaskan.
- Update hanya dari fork ini, bukan APK upstream, kecuali pengguna menyetujui eksplisit.

## Spec
- Nama tampilan: Karaoke Glng TV dan Karaoke Glng Remote.
- Fungsi tetap: TV menampilkan video/suara, HP remote cari lagu/antrean/kontrol/volume.
- README versi kita: cara pasang, cara pakai, izin opsional, peringatan jaringan.
- Update checker menunjuk version.json dan APK di fork galangbaelah/karaoke-glng.

## Plan
- Rebrand string aplikasi dan web UI tanpa mengubah package id (agar upgrade tetap mulus).
- Ganti UPDATE_URL, version.json, dan URL hasil build.sh ke fork.
- Tanpa menjalankan APK/script build; verifikasi statis teks saja.

## Tasks
- [x] Spec/plan/tasks
- [x] Rebrand nama tampilan
- [x] README + peringatan keamanan/izin
- [x] Update checker ke fork
- [ ] Build APK rilis dengan keystore sendiri dan uji di TV/HP pengguna
- [ ] Ikon/nama package sendiri bila ingin pisah total dari upstream
