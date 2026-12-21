# Karaoke GLNG — Design System Navy Premium v2.0.5

Mengikuti rekomendasi Agen BangunWeb (sesi hemat 2026-12-18); konsep lama ditinggal total.

## Tokens
- navy-950 #020617 latar, navy-900 #0B1021 kartu, navy-800 #151B2E input/hover, navy-700 #1E293B border/chip
- cyan-400 #22D3EE aksen/glow, blue-500 #3B82F6, violet-500 #8B5CF6, fuchsia-400 #E879F9 mic/favorit
- slate-200/400/500 teks, emerald sukses, amber buffering, rose error
- Gradasi primer 135deg cyan→blue→violet; radius kartu 18 (HP) / 24 (TV); sentuh ≥48px HP, ≥64px TV; fokus TV ring cyan 3px + scale 1,05
- Tipografi Inter UI, Plus Jakarta Sans/Outfit heading (fallback system bila font tidak dibundel)

## Layar
Splash, onboarding 3 halaman + pilih peran, pairing QR/kode, tab bar bawah
(Cari/Playlist/Download/Favorit), kartu lagu, now playing, mic meter,
favorit/riwayat, anti-lag 360/480/720, dialog/scanner/tema
(Sistem/Gelap/Terang/AMOLED/Kontras), TV tunggu QR, overlay lagu auto-hide 5 dtk,
buffering spinner, mini antrean berikutnya.

## Ditunda
Login/cloud sync, lirik berlisensi, efek vokal, YouTube Data API resmi
(perlu API key/kuota), detail lagu/pratinjau. Dilarang: unduh/cache video
offline sebagai fitur baru, bypass iklan, scraping baru.
