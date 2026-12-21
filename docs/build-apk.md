# Build APK Karaoke GLNG

## APK uji lokal

Gunakan JDK 17, Android SDK platform 34, build-tools 34.0.0, Bash, zip, unzip dan utilitas GNU. Jalankan dari akar repo dengan `ANDROID_SDK_ROOT` dan `JAVA_HOME` yang sudah disetel.

```bash
REQUIRE_RELEASE=0 ./build.sh
```

Setelah dua APK lolos pemeriksaan, hasil ada di `build/uji/karaoke-tv-uji.apk` dan `build/uji/karaoke-remote-uji.apk`. Jika build gagal, jangan pakai keluaran dari proses sebelumnya. Skrip mencocokkan `index.html`, `app.js` dan `style.css` dengan `web/` sebelum kompilasi serta sesudah penandatanganan. Salinan sumber ada di `tv/src/main/assets/` dan `remote/src/main/assets/`.

Paket uji memakai akhiran `.uji`, label **(Uji)** dan kunci debug lokal. Instalasi ini punya penyimpanan sendiri. Mesin baru akan membuat kunci berbeda. Android hanya menerima pembaruan untuk paket yang sama dengan tanda tangan yang cocok. Simpan data sebelum mencopot aplikasi.

Build uji membiarkan `apks/` dan `version.json` apa adanya. Isinya masih versi sebelumnya. Untuk uji ini gunakan kedua APK dari `build/uji/`.

## Tes lokal

Jalankan setelah build dari akar repo dengan JDK 17, Node.js 18+, Python 3, Playwright untuk Python dan Chromium. Pastikan port uji 8080/8081, 8082/8083, 18080/18081 dan 8888/8889 tersedia.

```bash
node tools/test-playlist-v141.mjs
node tools/test-wsport-v142.mjs
mkdir -p build/tests
javac -cp 'libs/*' -d build/tests tests/*.java tv/src/main/java/com/khalief/karaoke/tv/KaraokeServer.java
java -cp 'build/tests:libs/*' com.khalief.karaoke.tv.ServerSessionTest
python3 tests/browser.py
```

Tes browser mengambil aset dari APK TV dan menjalankan server HTTP serta WebSocket lokal. Pemutar YouTube, hasil pencarian, gambar QR dan penghubung Android disimulasikan. Tetap uji kamera, audio, WebView dan layanan Android pada perangkat fisik.

## Penilaian jalur build
- `build.sh` adalah jalur yang dipakai upstream: aapt2 -> javac -> d8 -> zipalign -> apksigner, tanpa Gradle. Ia memakai JDK 17 dan Android SDK lokal (platform 34, build-tools 34.0.0) serta JAR di `libs/`. Script tidak mengunduh binary dari internet.
- Gradle juga ada (`settings.gradle`, AGP 8.3.2), tetapi mengunduh dependensi dari google()/mavenCentral() saat build pertama dan belum terverifikasi di fork ini. Untuk rilis pertama, `build.sh` lebih dapat diprediksi.
- Package id rilis tetap `com.khalief.karaoke.tv` / `com.khalief.karaoke.remote`; hanya build uji `build.sh` yang menambah akhiran `.uji`. Mengganti package id membuat aplikasi dianggap baru.
- Ikon biru GLNG berbeda untuk Remote HP dan TV sudah dipasang di mipmap/adaptive icon.

## Keystore sendiri (sekali, simpan di luar repo)
Buat keystore rilis milik sendiri dan simpan backup-nya aman. Kehilangan keystore berarti APK berikutnya tidak bisa menimpa instalasi lama.

```bash
keytool -genkeypair -keystore ~/karaoke-glng-release.keystore \
  -alias karaoke-glng -keyalg RSA -keysize 2048 -validity 10000
printf '%s' 'PASSWORD_KAMU' > ~/.release-keystore-pass
chmod 600 ~/karaoke-glng-release.keystore ~/.release-keystore-pass
```

Jangan commit `*.keystore`, `*.jks`, atau file password. `.gitignore` sudah mengecualikannya.

## Build rilis
```bash
export KARAOKE_DIR="$PWD"
export ANDROID_SDK_ROOT="$HOME/.local/android-sdk"
export JAVA_HOME="$HOME/.local/jdk17"
export RELEASE_KEYSTORE="$HOME/karaoke-glng-release.keystore"
export RELEASE_PASS_FILE="$HOME/.release-keystore-pass"
export RELEASE_ALIAS="karaoke-glng"
export REQUIRE_RELEASE=1
./build.sh
```

`REQUIRE_RELEASE=1` membuat build gagal keras bila keystore rilis tidak ada, supaya tidak diam-diam menghasilkan APK debug. Hasil: `apks/bok-tv.apk` dan `apks/bok-remote.apk`, dan `version.json` ditulis ulang menunjuk fork ini.

## Sebelum rilis
1. Naikkan `versionCode`/`versionName` di kedua AndroidManifest dan build.gradle secara sinkron.
2. Build, lalu uji pasang di TV dan HP sendiri: pairing QR, cari lagu, antrean, kualitas anti-lag, mic bila dipakai.
3. Upload APK dulu, baru push source + `version.json`, supaya update checker tidak menunjuk APK yang belum ada.
4. Catat checksum SHA-256 APK di catatan rilis.
