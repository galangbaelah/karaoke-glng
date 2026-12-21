# Panduan Migrasi UI Karaoke GLNG ke Navy Premium

## 1. Struktur Repo yang Ditemukan

```
karaoke-glng/
├── apks/                 # APK hasil build
├── docs/                 # Dokumentasi
├── libs/                 # JAR: WebSocket, QR, nanohttpd, slf4j
├── remote/               # Aplikasi HP Remote (Android)
│   └── src/main/
│       ├── java/com/khalief/karaoke/remote/
│       │   ├── MainActivity.java          # WebView + native bridge
│       │   ├── ScannerActivity.java       # QR scanner
│       │   ├── MicStreamer.java           # Mic streaming ke TV
│       │   ├── KeepAliveService.java
│       │   └── ThemeHelper.java
│       ├── res/
│       │   ├── layout/activity_main.xml   # Layar pairing native
│       │   ├── values/colors.xml
│       │   ├── values/themes.xml
│       │   └── drawable/ic_launcher_foreground.xml
│       └── AndroidManifest.xml
├── tv/                   # Aplikasi TV Android
│   └── src/main/
│       ├── java/com/khalief/karaoke/tv/
│       │   ├── MainActivity.java          # WebView TV fullscreen
│       │   ├── KaraokeServer.java         # WebSocket + HTTP server
│       │   ├── KaraokeService.java
│       │   ├── LocalPlayer.java           # Pemutar file lokal
│       │   ├── MicPlayer.java
│       │   ├── VideoDownloader.java
│       │   ├── NetworkUtil.java
│       │   └── QrCode.java
│       ├── res/
│       │   ├── values/colors.xml
│       │   ├── values/themes.xml
│       │   └── mipmap-*/
│       └── AndroidManifest.xml
├── tools/
├── web/                  # UI utama (web-based)
│   ├── index.html
│   ├── style.css
│   └── app.js
├── build.gradle
├── settings.gradle
└── README.md
```

**Kesimpulan penting:** UI seluruhnya berbasis WebView yang memuat `web/index.html`. Baik HP maupun TV memakai HTML/CSS/JS yang sama, dibedakan dengan parameter URL `mode=phone` atau `mode=tv`. Layar pairing HP memang native (`activity_main.xml`), sisanya adalah web.

## 2. File yang Diubah / Dibuat / Dihapus

### Web
| File | Aksi | Alasan |
|------|------|--------|
| `web/style.css` | Ganti/timpa | Desain ulang total ke Navy Premium |
| `web/index.html` | Update class/ID sesuai mapping | Struktur baru, komponen baru |
| `web/app.js` | Jangan ubah logika | Hanya tambah class binding jika perlu |

### Remote HP Native
| File | Aksi | Alasan |
|------|------|--------|
| `remote/src/main/res/layout/activity_main.xml` | Ganti | Pairing screen Navy Premium |
| `remote/src/main/res/values/colors.xml` | Ganti | Palet Navy Premium |
| `remote/src/main/res/values/themes.xml` | Ganti | Tema navy fullscreen |
| `remote/src/main/res/drawable/btn_primary_gradient.xml` | Buat | Tombol gradasi cyan-biru-ungu |
| `remote/src/main/res/drawable/card_navy.xml` | Buat | Card dengan border navy |
| `remote/src/main/res/drawable/bg_navy_glow.xml` | Buat | Background glow radial |
| `remote/src/main/res/drawable/ic_qr_scan.xml` | Buat | Ikon QR (vector) |
| `remote/src/main/res/drawable/ic_palette.xml` | Buat | Ikon tema (vector) |
| `remote/src/main/res/drawable/ic_battery.xml` | Buat | Ikon baterai (vector) |
| `remote/src/main/java/.../MainActivity.java` | Update ID binding | Samakan ID view dengan layout baru |

### TV Native
| File | Aksi | Alasan |
|------|------|--------|
| `tv/src/main/res/values/colors.xml` | Ganti | Palet Navy Premium |
| `tv/src/main/res/values/themes.xml` | Ganti | Fullscreen navy |
| `tv/src/main/java/.../MainActivity.java` | Tidak perlu ubah | WebView memuat web/ yang sudah diupdate |

## 3. Mapping Class/ID Umum dari app.js

Karena app.js mengikat ke ID/class tertentu, saat mengganti HTML/CSS pastikan ID ini tetap ada (atau update app.js secara minimal):

| Elemen | ID/Class yang umum | Tindakan |
|--------|--------------------|----------|
| Container TV | `#tvView` | Pertahankan, styling baru |
| Container HP | `#phoneView` | Pertahankan, styling baru |
| Layar tunggu TV | `#tvWaitScreen` atau `.wait-screen` | Pertahankan |
| QR TV | `#tvQrCode` | Pertahankan |
| Kode pairing TV | `#tvPairCode` | Pertahankan, gunakan class `.tv-code` |
| Pemutar video | `#player`, `#ytplayer` | Pertahankan |
| Overlay TV | `#tvOverlay` | Tambah class `.tv-overlay` |
| Pencarian HP | `#searchInput` | Pertahankan |
| Hasil pencarian | `#searchResults` | Tambah class `.song-card` per item |
| Antrean HP | `#queueList` | Tambah class `.song-card` per item |
| Tombol play/pause | `#playBtn`, `#pauseBtn` | Tambah class `.btn-icon` |
| Slider volume | `#volumeSlider` | Tambah class `.slider` |
| Slider progress | `#progressSlider` | Tambah class `.slider` |
| Mikrofon | `#micBtn` | Tambah class `.mic-active` saat aktif |
| Dialog | `.modal`, `#modalBackdrop` | Gunakan class `.modal-backdrop` dan `.modal` |

## 4. Langkah Penerapan

### 4.1 Backup
```bash
cp web/style.css web/style.css.bak
cp web/index.html web/index.html.bak
cp remote/src/main/res/layout/activity_main.xml remote/src/main/res/layout/activity_main.xml.bak
```

### 4.2 Terapkan CSS
1. Ganti isi `web/style.css` dengan `web/style-navy-premium.css` yang sudah dibuat.
2. Pastikan `index.html` memuat font Google:
   ```html
   <link href="https://fonts.googleapis.com/css2?family=Inter:wght@400;500;600;700;800&family=Plus+Jakarta+Sans:wght@600;700;800&display=swap" rel="stylesheet">
   ```

### 4.3 Update index.html
- Tambahkan class `.card`, `.song-card`, `.btn-primary`, `.btn-secondary`, `.btn-icon`, `.chip`, `.slider`, `.tab-bar`, `.focusable` pada elemen yang sesuai.
- Pastikan TV overlay memakai struktur: `.tv-overlay` > header (judul/penyanyi) + `.tv-controls` + `.tv-next-up`.
- Pastikan dialog memakai `.modal-backdrop` > `.modal`.

### 4.4 Terapkan Native Remote
1. Ganti `remote/src/main/res/values/colors.xml` dengan `colors_navy.xml`.
2. Ganti `remote/src/main/res/values/themes.xml` dengan `themes_navy.xml`.
3. Ganti `remote/src/main/res/layout/activity_main.xml` dengan `activity_main_navy.xml`.
4. Tambahkan drawable: `btn_primary_gradient.xml`, `card_navy.xml`, `bg_navy_glow.xml`.
5. Buat ikon vector sederhana: `ic_qr_scan.xml`, `ic_palette.xml`, `ic_battery.xml` (atau hapus atribut `app:icon` dari layout).
6. Update `MainActivity.java` jika ID tombol berbeda. ID yang dipakai layout baru: `R.id.btn_scan_qr`, `R.id.manual_ip`, `R.id.manual_code`, `R.id.btn_connect`, `R.id.btn_theme`, `R.id.btn_keep_alive`, `R.id.webview`, `R.id.scan_view`.

### 4.5 Terapkan Native TV
1. Ganti `tv/src/main/res/values/colors.xml` dengan `colors_navy.xml`.
2. Ganti `tv/src/main/res/values/themes.xml` dengan `themes_navy.xml`.
3. Tidak perlu ubah Java karena TV hanya WebView fullscreen.

## 5. Verifikasi Build & Run

### Build Web
1. Buka `web/index.html` di browser desktop & mobile.
2. Tambahkan query `?mode=tv` dan `?mode=phone` untuk cek dua mode.
3. Periksa:
   - Tidak ada overflow horizontal di mobile.
   - Tombol mudah disentuh (≥48×48 px).
   - Warna gradasi cyan→biru→ungu muncul.
   - Focus ring terlihat saat navigasi keyboard/TAB.

### Build Remote HP
```bash
./gradlew :remote:assembleDebug
```
- Install APK: `adb install -r remote/build/outputs/apk/debug/remote-debug.apk`
- Buka aplikasi, pastikan layar pairing tampil dengan latar navy gelap dan tombol gradasi.
- Pastikan tombol "Sambungkan" tidak crash. Jika crash, cek ID binding di `MainActivity.java`.

### Build TV
```bash
./gradlew :tv:assembleDebug
```
- Install ke Android TV: `adb install -r tv/build/outputs/apk/debug/tv-debug.apk`
- Jalankan, pastikan layar idle/QR muncul dengan tema navy.
- Pair dengan HP, cek kontrol play/pause/volume/antrean.

## 6. Periksa Fungsi yang Wajib Tetap

- Pairing QR + kode 6 digit
- Pencarian via Invidious
- Antrean, favorit, riwayat
- Play/pause/next/volume
- Pilihan kualitas 360/480/720p
- Mic HP
- File lokal + transpose

Jangan ubah logika WebSocket, API endpoint, protokol pairing, atau struktur data antrean. Fokus hanya pada visual/class CSS.

## 7. Catatan Penting

- **Unduh video/cache lagu**: fitur ini sudah ada di upstream, tetapi berisiko melanggar YouTube ToS. Pertimbangkan untuk menonaktifkannya di produksi.
- **Lirik**: jika ingin ditambahkan, gunakan penyedia lisensi resmi.
- **Aksesibilitas**: aktifkan TalkBack/Voice Assistant, pastikan semua tombol punya content description.
