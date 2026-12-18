# Build APK Karaoke Glng

## Penilaian jalur build
- `build.sh` adalah jalur yang dipakai upstream: aapt2 -> javac -> d8 -> zipalign -> apksigner, tanpa Gradle. Ia memakai JDK 17 dan Android SDK lokal (platform 34, build-tools 34.0.0) serta JAR di `libs/`. Script tidak mengunduh binary dari internet.
- Gradle juga ada (`settings.gradle`, AGP 8.3.2), tetapi mengunduh dependensi dari google()/mavenCentral() saat build pertama dan belum terverifikasi di fork ini. Untuk rilis pertama, `build.sh` lebih dapat diprediksi.
- Package id masih `com.khalief.karaoke.tv` / `com.khalief.karaoke.remote`. Menggantinya membuat aplikasi dianggap baru (tidak bisa upgrade menimpa, data lama tidak ikut). Keputusan ganti package id belum diambil.
- Ikon biru GLNG tersimpan di luar repo dan belum dipasang; pasang hanya atas izin pemilik.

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
