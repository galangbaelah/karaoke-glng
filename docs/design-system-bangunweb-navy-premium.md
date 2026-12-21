# Karaoke GLNG — Sistem Desain "Navy Premium"

## Prinsip visual
- Latar navy gelap, gradasi cyan → biru → ungu, aksen glow seperti mic menyala.
- Tampilan premium, bersih, fokus pada thumbnail lagu dan kontrol besar.
- HP: sentuh, gestur, bottom nav. TV: D-pad focus, readable dari 3 meter.

## 1. Palet Warna

| Token | Hex | Peran |
|-------|-----|-------|
| `--navy-950` | `#020617` | Latar utama / splash / TV fullscreen |
| `--navy-900` | `#0B1021` | Kartu, panel bawah, drawer, input |
| `--navy-800` | `#151B2E` | Hover, divider halus |
| `--navy-700` | `#1E293B` | Border, chip default, track slider |
| `--cyan-400` | `#22D3EE` | Aksen primer, glow, ikon aktif |
| `--blue-500` | `#3B82F6` | Gradien, tombol primer, focus TV |
| `--violet-500` | `#8B5CF6` | Gradien sekunder, highlight antrean |
| `--fuchsia-400` | `#E879F9` | Aksen mic, favorit, "live" |
| `--slate-200` | `#E2E8F0` | Teks primer |
| `--slate-400` | `#94A3B8` | Teks sekunder |
| `--slate-500` | `#64748B` | Placeholder, disabled |
| `--emerald-400` | `#34D399` | Sukses, online, pairing OK |
| `--amber-400` | `#FBBF24` | Peringatan, buffering |
| `--rose-500` | `#F43F5E` | Error, hapus, kode salah |

## 2. Gradasi & Glow

```css
--grad-primary: linear-gradient(135deg, #22D3EE 0%, #3B82F6 50%, #8B5CF6 100%);
--grad-hero: radial-gradient(120% 120% at 80% 0%, rgba(34,211,238,.18), transparent 45%);
--glow-cyan: 0 0 24px rgba(34,211,238,.35);
--glow-mic: 0 0 28px rgba(232,121,249,.45), 0 0 10px rgba(34,211,238,.35);
--focus-ring: 0 0 0 3px rgba(34,211,238,.55);
```

## 3. Tipografi

- Font UI: `Inter` (Google Fonts)
- Font heading/display: `Plus Jakarta Sans` atau `Outfit`
- HP: hero 32–40 px, section 20–24 px, body 16 px, caption 13–14 px
- TV: heading 48–64 px, body 28–32 px, label 24 px, line-height 1.3

## 4. Spacing & Radius

- Grid 4 px.
- HP padding layar: 16 px; TV padding: 48–64 px.
- Card radius HP 16 px, TV 24 px.
- Tombol HP height 56 px radius 12 px; TV height 80 px radius 16 px.
- Target sentuh HP ≥ 48×48 px; TV focus ≥ 64×64 px.

## 5. Komponen Inti

### Tombol
- Primary: gradasi cyan→ungu, teks putih, shadow glow.
- Secondary: bg navy-800, border 1px slate-700.
- Icon button: 48×48 px (HP), 64×64 px (TV), radius 12 px.

### Kartu Lagu
- Thumbnail 4:3 radius 12 px.
- Judul 1 baris, penyieri sekunder, chip kualitas.
- Tombol "+" atau "▶" di kanan.

### Chip
- Tinggi 32 px, radius penuh.
- Aktif: gradasi primer + glow.
- Default: navy-700 + slate-400.

### Slider
- Track navy-700, fill gradasi primer.
- Thumb 20 px dengan glow cyan.

### Tab Bar HP
- 5 item: Beranda, Cari, Antrean, Remote, Akun.
- Aktif: ikon + label cyan.
- Inaktif: slate-500.

### Focus D-Pad TV
- Semua elemen interaktif punya `.focusable`.
- Focus: `outline: 3px solid var(--cyan-400)`, `box-shadow: var(--focus-ring)`, `transform: scale(1.04)`.
- Fokus pertama saat layar muncul di tombol utama.

## 6. State Visual

| State | Kode visual |
|-------|-------------|
| Normal | default |
| Pressed | `transform: scale(0.97)`, `filter: brightness(0.9)` |
| Focus TV | ring cyan + glow + scale 1.04 |
| Disabled | `opacity: 0.45`, no glow |
| Loading | skeleton shimmer, spinner cyan |
| Error | border/text rose-500 |
| Empty | ilustrasi monoline + teks sekunder |
| Offline | banner amber + ikon wifi-off |
| Active Mic | pulsasi glow fuchsia |

## 7. Animasi

- Press: 150 ms ease-out.
- Transisi layar: 250 ms cubic-bezier(0.4,0,0.2,1).
- Sheet/modal: 400 ms cubic-bezier(0.16,1,0.3,1).
- Animasi hanya transform & opacity.
- Reduced motion: matikan parallax, ganti crossfade singkat.

## 8. Tema

- `navy-premium` (default)
- `light` (terang)
- `amoled` (hitam murni + cyan)
- `high-contrast` (border tegas, non-glow)
