# Design System & Visual Direction (`DESIGN.md`) - Ferric (`v0.1.4`)

- **Versi Dokumen:** 4.0.0 (Diselaraskan dengan Implementasi Desktop + Android `v0.1.4`)
- **Tanggal Pembaruan:** 2 Desember 2026
- **Implementasi Sumber:**
  - Desktop: `crates/ferric-core/src/theme.rs`, `apps/ferric-desktop/src/{app.rs, theme.rs, widgets.rs, track_list.rs, shell.rs}`
  - Android: `apps/ferric-android/.../ui/{theme/FerricLiquidGlass.kt, theme/LegacyFrostBlur.kt, theme/CoverShadeExtractor.kt, components/AuroraBackdrop.kt, screens/*.kt, widget/FerricWidgets.kt}`
- **Ikon Produk Resmi:** **Ferric Oxide Cassette** di `assets/brand/` (`ferric.svg`, `ferric.png`, `ferric.ico`, `ferric-icon-mono.svg`).

---

## 1. Sistem Tema Terpadu (Desktop & Android)

Seluruh preset tema didefinisikan bersama di `crates/ferric-core/src/theme.rs` dan kompatibel lintas platform melalui ekspor/impor `.ferric-theme.json`:

| Preset | Canvas | Surface | Aksen Default | Catatan Perilaku |
| :--- | :--- | :--- | :--- | :--- |
| **`AMOLED Black` (Default)** | `#000000` | `#09090D` | `#E86A2C` (Ferric Burnt Orange) | Kontras > 19:1 (WCAG AAA), hemat baterai OLED, *Adaptive Artwork Accent* aktif bawaan |
| **`Native Acrylic` / `Liquid Glass`** | `#0B0C11` *(alpha)* | `#11131B` *(kaca)* | `#E86A2C` (+ Adaptive) | Windows 11 DWM Acrylic DirectComposition sejak *cold start*; Android optical refraction AGSL (API 33+) / `LegacyFrostBlur` (API 28–30) |
| **`Obsidian Studio`** | `#0D0E12` | `#14151C` | `#E86A2C` (+ Adaptive) | Mode gelap studio kontras lembut tanpa transparansi OS |
| **`Warm Cream Light`** | `#F3EEE3` | `#EAE3D4` | `#D9541E` (Burnt Orange) | Mode terang kertas hangat LivelyDesk-family |

### Kontras Adaptif WCAG 2.1 & Pewarnaan Sampul
- **WCAG 2.1 Adaptive Ink (`ThemeConfig::adaptive_palette`):** Evaluasi otomatis rasio kontras (`>= 4.5:1`) di setiap pergantian latar, tint Acrylic, atau *CoverShade* agar teks dan ikon selalu terbaca.
- **Desktop Adaptive Acrylic Tint & Settings Sync:** Slider tint dan `Adaptive Acrylic Tint` memodulasi seluruh panel utama, modal popup, 23 kartu Settings, baris Queue (`q_now_row`), serta grafik 10-band Equalizer (`FerricEqGraph`) agar menyatu saat memakai `Native Acrylic`.
- **Android `AuroraBackdrop`, `FerricLiquidGlass` & `LegacyFrostBlur`:**
  - `CoverShadeExtractor` menghasilkan palet adaptif berbasis sampul aktif dengan throttling komposisi (`compositionLocalOf` dan `derivedStateOf`).
  - Lensa navigasi bawah (`Navigation Pill`) menerapkan refraksi optik 3D di kondisi idle maupun saat digeser/ditahan tanpa menutupi ikon.
  - `@RequiresApi` mengisolasi pemanggilan `RuntimeShader` / `RenderEffect` (API 31+/33+) agar perangkat Android 9–12 berjalan bebas crash `NoClassDefFoundError`.

---

## 2. Permukaan & Komponen Utama per Platform

### A. Windows Desktop (`apps/ferric-desktop`)
- **Shell 3-Pane Borderless:** Top Chrome (`36px`, pencarian inline `Ctrl+K`, tombol Connect & status pending approval, Settings), Sidebar kiri (`Home`, `Search`, `Recents`, `LIBRARY`, `PINNED`), Stage utama, Sidebar kanan (`Queue` dengan `Refresh`, `Lyrics`), dan Bottom Bar `74px` zoom-safe (`65%–140%`).
- **60 FPS Fullscreen Lyrics (`F` / `F11`):** Transisi buka/tutup 2-fase (`fs_reveal_t`), iluminasi penuh seragam di seluruh baris lirik aktif, tombol `Like` interaktif `#F43F5E`, dan *Cover <-> Video Morph* (`fs_video_morph_t`) dengan kliping `CreateRoundRectRgn` `16px`.
- **Zero-Bloat OS Fallback Fonts:** Slot virtual `__sys_cjk_jp/kr/cn` dan `__sys_thai` memuat font sistem Windows ke `Rc<Font>` pada runtime tanpa membengkakkan ukuran installer.
- **Settings > Connect (`v0.1.4`):** Toggle `Connect On/Off`, daftar **Approval Needed** (*Allow* / *Deny*), daftar **Trusted Devices** (fingerprint 4-karakter + status Online/Offline + *Revoke*), serta QR Code `ferric://pair`.

### B. Android (`apps/ferric-android`)
- **Navigasi & Full Player (`FullPlayerScreen.kt`):**
  - Tab utama `Home`, `Search`, `Library`, dan `You`, dengan Mini-Player swipeable di atas pill navigasi optik.
  - `FullPlayerScreen` menggabungkan tombol rute output speaker + indikator status Ferric Connect / lencana `Approve (N)` di samping slider volume (menghindari ikon Connect ganda di bar kontrol bawah), disertai switch `Audio`/`Video`, lirik interaktif, dan tombol unduh luring langsung.
- **Connect Sheet (`ConnectSheet.kt`):** Panel tunggal untuk toggle Connect, daftar *Approval Needed* + *Trusted Devices* (*Revoke*), pemilihan speaker aktif, serta tombol **Scan QR** / **Scan Desktop QR Code** via Google Play Services Code Scanner (dan *deep-link* kamera bawaan `ferric://pair`).
- **Share Studio (`ShareCardSheet.kt`, `ShareCollageEditor.kt`):** Ekspor kartu lirik `Photo`, klip audio+lirik `Video MP4` (`9:16` / `1:1`), dan `Poster` multi-kartu (9 efek atmosfer, slider `Card Size 65%–105%`, serta segmentasi subjek ML Kit dengan 6 gaya garis/cahaya *Behind-Subject*).
- **Theme Studio, Equalizer & Home Widgets:** Editor tema live (`ThemeStudioSheet.kt`), kurva EQ 10-band + AutoEq (`EqualizerSheet.kt`), serta widget `Compact`, `Square`, dan `Liquid Glass` (`FerricWidgets.kt`).

---

## 3. Pintasan Keyboard Desktop (`apps/ferric-desktop/src/app.rs`)

| Pintasan | Aksi |
| :--- | :--- |
| `Space` | Play / Pause (di luar kolom input teks) |
| `Left` / `Right` | Seek mundur / maju 5 detik |
| `Shift + Left` / `Shift + Right` | Lagu sebelumnya / berikutnya |
| `Ctrl + Up` / `Ctrl + Down` | Naikkan / turunkan volume 5% (mendukung scroll wheel di area volume) |
| `M` | Mute / Unmute |
| `S` / `R` / `L` | Toggle Shuffle / siklus Repeat (`Off -> All -> One`) / Like lagu aktif |
| `F` / `F11` | Buka / tutup Fullscreen Lyrics Mode |
| `Q` / `Ctrl + Q` | Tampilkan / sembunyikan Sidebar Kanan (`Queue`) |
| `Ctrl + L` | Buka / toggle tab `Lyrics` |
| `Ctrl + K` / `Ctrl + F` | Fokus pencarian inline / buka halaman Search |
| `Ctrl + ,` / `Ctrl + E` | Buka Settings / langsung ke tab Equalizer |
| `Alt + Left` / `Alt + Right` | Navigasi Riwayat Halaman Mundur / Maju |
| `Ctrl + -` / `Ctrl + +` / `Ctrl + 0` | Perkecil / perbesar / reset UI Zoom (`65%–140%`) |
| `Esc` | Tutup modal / video klip / Fullscreen Lyrics |
