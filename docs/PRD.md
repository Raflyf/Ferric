# Product Requirements Document (PRD): Ferric Native Rust Music Player

- **Versi Dokumen:** 3.1.0 (`v0.1.5` Terpadu Desktop + Android)
- **Tanggal Pembaruan:** 26 Desember 2026
- **Status Proyek:** **Rilis Produksi `v0.1.5`** (`versionCode = 6` Android, tag `v0.1.5`) — cakupan fitur, audit keamanan, ketahanan streaming YouTube `VISIONOS 0.1` + rotasi 403 otomatis, PE hardening Windows, 16 KB ELF page alignment Android, penandatanganan keystore rilis Android, serta pipeline CI/CD terpadu (`release.yml`).
- **Target Platform:**
  - **Windows Desktop:** Windows 10/11 (`x86_64`, MSI per-user & Portable ZIP), UI native Rust (`makepad-widgets 1.0.0`, DX11 + DirectComposition), audio `WASAPI` (`cpal 0.18.2`).
  - **Android Mobile:** Android 9.0–16 (`minSdk = 28`, `targetSdk = 35`, `compileSdk = 36`), ABI `arm64-v8a` / `armeabi-v7a` / `x86_64` (`16 KB` ELF page-aligned), UI Jetpack Compose + shader AGSL (`RenderEffect` pada API 33+), audio native `oboe = "=0.6.1"` (`AAudio` / `OpenSL ES`).
- **Dokumen Terkait:** [DESIGN.md](./DESIGN.md), [SYNC_AND_AUDIO_SPEC.md](./SYNC_AND_AUDIO_SPEC.md), [RESEARCH_AND_RE_FINDINGS.md](./RESEARCH_AND_RE_FINDINGS.md), [AGENT_HANDOFF.md](./AGENT_HANDOFF.md)

---

## 1. Visi Produk & Posisi Saat Ini

**Ferric** adalah pemutar musik *local-first* lintas platform berarsitektur **core Rust terpadu** (`Edition 2024`) tanpa Electron maupun shell browser untuk UI utama. Mesin pemutaran lossless/terkompresi, DSP studio, pustaka SQLite WAL, resolver katalog daring, serta transport **Ferric Connect** berenkripsi *end-to-end* dibagi secara identik antara aplikasi desktop Windows dan aplikasi Android melalui orkestrasi `ferric-controller` dan binding UniFFI (`ferric-mobile-ffi`).

Ferric merupakan bagian dari keluarga visual **LivelyDesk**, memakai default tema **AMOLED Black (`#000000`, aksen Burnt Orange `#E86A2C`)**, serta mendukung **Native Windows 11 Acrylic** per-piksel pada desktop dan **Optical Liquid Glass** berbasis AGSL (`LegacyFrostBlur` fallback di Android 9–11) pada Android.

---

## 2. Profil Rilis, Keamanan & Ketahanan Terverifikasi (`v0.1.5`)

| Aspek | Windows Desktop | Android (`v0.1.5`, `versionCode = 6`) |
| :--- | :--- | :--- |
| **Runtime UI & Grafis** | `makepad-widgets 1.0.0` + patch DX11 / DirectComposition hemat-RAM (prioritas iGPU) | Jetpack Compose + Coil 3 + AGSL `RuntimeShader`/`RenderEffect` (API 33+) & `LegacyFrostBlur` (API 28–30) |
| **Mesin Audio** | Dual-Deck `Deck A + Deck B`, `rubato` 256-tap Blackman-Harris sinc, TPDF dither, `DirectForm1<f64>` EQ, `cpal` WASAPI | Mesin Rust yang sama via `oboe = "=0.6.1"` (`SampleRateConversionQuality::Best`), `ContentOpener` FD (`content://`), `SpatializationBehavior::Auto` (AAudio) |
| **Keamanan Kredensial** | Windows DPAPI (`dpapi:v1:` via `crypt32.dll`) + `BCryptGenRandom` | Android Keystore AES-256-GCM fail-closed (`keystore:v1:`, tanpa overwrite saat key error) + `WidgetActionAuth` (token CSPRNG 128-bit) |
| **Packaging & Hardening** | Fat LTO, `strip = "symbols"`, `GUARD_CF`, `CETCOMPAT`, `BREPRO`, nol `.pdb`/path leak (`verify_pe_hardening.py`), MSI clean uninstall | R8 minify+shrink, `libjnidispatch.so` + Rust `.so` 16 KB ELF aligned (`arm64-v8a`, `armeabi-v7a`, `x86_64`), keystore produksi rilis (`FERRIC_KEYSTORE_*`) |
| **Updater & Rilis** | Cek GitHub Release + `SHA256SUMS.txt` + verifikasi ulang SHA-256 anti-TOCTOU sebelum `msiexec.exe` | Unduh APK dalam aplikasi (`InAppApkInstaller`) + verifikasi SHA-256 + luncur installer OS |

---

## 3. Arsitektur Workspace Monorepo (`Cargo.toml`)

```text
ferric/
├── Cargo.toml                  # Workspace v0.1.5 (Edition 2024, lto="fat", codegen-units=1, strip="symbols", panic="abort")
├── crates/
│   ├── ferric-core/            # db.rs (SQLite WAL), collections.rs, eq.rs, errors.rs, models.rs, queue.rs, secrets.rs, text.rs, theme.rs
│   ├── ferric-audio/           # engine.rs (Dual-Deck A+B + WAV clip export), dsp.rs (f64 EQ, StereoPeakLimiter, soft_limit, BassSwap), content.rs, android_oboe.rs, demo_synth.rs
│   ├── ferric-providers/       # ytmusic.rs, yt_cleaner.rs, lyrics.rs, local_scanner.rs, public_sync.rs, oauth.rs, spotify_web.rs, subsonic.rs, autoeq.rs, resolver.rs, updater.rs
│   ├── ferric-sync/            # crypto.rs (X25519 + ChaCha20-Poly1305), lan.rs (UDP 43821), relay.rs (MQTT-over-WSS), session.rs (TOFU + Connect), qr.rs, lib.rs
│   ├── ferric-controller/      # Orkestrasi lintas platform (home, library, accounts, connect, offline, media_tools)
│   └── ferric-mobile-ffi/      # Bridge UniFFI 0.33.0 (android_jni.rs, m2/m3/m4/m5_types.rs, uniffi_bindgen)
├── apps/
│   ├── ferric-desktop/         # Native Makepad Windows UI, shell Win32, SMTC, Discord RPC, WebView2 sandbox, tray
│   └── ferric-android/         # Aplikasi Android Kotlin/Compose, FerricPlaybackService (Media3), Widgets, Share Studio, Google Code Scanner QR
├── vendor/
│   └── makepad-platform/       # Patch D3D11 hemat-RAM, DirectComposition Acrylic cold-start, font OS CJK/Thai
├── installer/                  # Ferric.wxs (WiX v3 per-user MSI + CleanCmd1/CleanCmd2 clean uninstall)
├── scripts/                    # build-release.ps1, build-android.ps1, Installer.ps1, verify_pe_hardening.py
└── .github/workflows/          # ci-desktop.yml, ci-android.yml, release.yml (unified tag release + SHA256SUMS.txt)
```

---

## 4. Kapabilitas Utama Produk (`v0.1.5`)

1. **Home, Search & Manajemen Pustaka Terpadu:** Rekomendasi *taste-driven*, Filter Mood, `Quick Picks`, stasiun radio algoritmis & Spotify Pathfinder, *instant local search*, impor URL publik Spotify/YouTube, impor `.m3u`/`.m3u8`/`.csv`, sinkronisasi dua arah Spotify & YouTube Music, integrasi OpenSubsonic/Navidrome, serta pemindai folder lokal + SAF `content://` pada Android.
2. **Mesin Audio & EQ Presisi:** Dual-Deck *gapless album lock*, transisi `Bass-Swap 140 Hz` / `S-Curve Velvet` / `Equal-Power`, *ReplayGain* default-off (dengan opsi normalisasi aktif saat diaktifkan), EQ parametrik 10-band (`DirectForm1<f64>`), 24 profil **AutoEq**, impor/ekspor Equalizer APO `.txt`, `StereoPeakLimiter`, dan ekspor klip WAV untuk Share Studio.
3. **Lirik Sinkron & Video Klip HD:** Waterfall 4 tahap (`.lrc` lokal -> embedded tag -> `LRCLIB` -> `Lyrics.ovh`) dengan filter polusi multi-bahasa & auto-heal cache, iluminasi penuh baris lirik, font fallback OS internasional (*zero-bloat* di Desktop), dan mode Video Klip tersinkron dengan audio engine.
4. **Ferric Connect (E2EE + 1-Click TOFU + QR):** Discovery otomatis LAN (`UDP 43821` + mDNS/NSD) maupun lintas internet via *Cloud Relay* MQTT-over-WSS, persetujuan perangkat 1 klik (**Approval Needed**: `Allow`/`Deny`), pertukaran kunci privat per-pasangan via `ring::agreement::X25519` (`TrustedPair` topic terisolasi + daftar **Trusted Devices** dan tombol **Revoke**), toggle **Connect On/Off** persisten, serta **QR Scanner in-app** (Play Services Code Scanner) dan deep-link `ferric://pair` pada Android.
5. **Android Eksklusif (`v0.1.5`):** **Share Studio** (*Photo*, *Video MP4*, *Poster* 9 efek dengan `Card Size 65%–105%` & ML Kit *Behind-Subject*), widget layar utama 3 ukuran terproteksi `WidgetActionAuth`, **Theme Studio** live, **Offline Downloads**, statistik putar `play_history`, dan pembaru APK langsung dalam aplikasi.

---

## 5. Skema Database SQLite Aktual (`crates/ferric-core/src/db.rs`)

Mode: `WAL`, `synchronous = NORMAL`, `foreign_keys = ON`, `secure_delete = ON`, `journal_size_limit = 16 MiB`, `auto_vacuum = INCREMENTAL`.

| Tabel | Fungsi Aktual (`v0.1.5`) |
| :--- | :--- |
| `tracks` | Metadata lagu lokal, unduhan, liked, dan playlist (codec, sample rate, bit depth, bitrate, ISRC, ID Spotify/YT, thumbnail, `replay_gain_db`, `liked`) |
| `playlists` | Daftar putar lokal & hasil sinkron (`id`, `name`, `source`, `etag`, `description`, `thumbnail_url`, `created_at`, `updated_at`) |
| `playlist_tracks` | Relasi urutan `(playlist_id, position) -> track_id` |
| `music_folders` | Folder lokal yang dipantau/dipindai |
| `app_settings` | JSON `theme`, `eq`, `playback_dsp`, `accounts` (rahasia terenkripsi `dpapi:v1:` / `keystore:v1:`), `connect_enabled`, `updates`, `session_resume`, `discord_rpc`, dan flag migrasi |
| `lyrics_cache` | Cache lirik sinkron `.lrc` offline beserta pemulihan otomatis entri tercemar |
| `track_lyrics_offsets` | Offset waktu lirik per lagu (`offset_ms`) |
| `paired_devices` | Perangkat tepercaya Connect (`device_id`, `device_name`, `device_kind`, `pair_key_enc` terenkripsi DPAPI/Keystore, `trusted_at_utc`) |
| `offline_downloads` | Inventaris trek yang diunduh untuk putar luring Android (`local_path`, `size_bytes`, `codec`, `quality`) |
| `play_history` | Log riwayat pemutaran terverifikasi ambang dengar untuk *Recently Played* dan statistik |
| `recent_track_meta` | Metadata ringan trek daring yang diputar agar *Recents* tetap lengkap tanpa mengotori tabel `tracks` |

---

## 6. Rencana Ke Depan (Roadmap)

### Dukungan iOS (Ditunda / Deferred)
- **Status:** Ditunda sampai tersedia perangkat uji fisik iPhone (atau kontributor/tester iOS) dan lingkungan macOS/Xcode untuk validasi audio, performa Metal/Liquid Glass, dan alur login `WKWebView`.
- **Target Distribusi:** Rilis `.ipa` *unsigned* melalui **GitHub Releases / website resmi** untuk sideload (AltStore, SideStore, Sideloadly, atau sertifikat developer berbayar) — **bukan** App Store.
- **Kesiapan Teknis Saat Ini:**
  - Core Rust (`ferric-core`, `ferric-audio`, `ferric-providers`, `ferric-sync`, `ferric-controller`) sudah lintas platform (`rusqlite` bundled, `rustls`/`ring`, `cpal` CoreAudio untuk non-Android, dual-stack IPv6).
  - `crates/ferric-mobile-ffi` sudah berbasis UniFFI 0.33 dengan kode Android terisolasi di belakang `#[cfg(target_os = "android")]`.
- **Langkah Persiapan Saat Siap Dimulai:**
  1. Tambahkan `staticlib` di `crates/ferric-mobile-ffi/Cargo.toml` + script generate binding Swift dan workflow `ci-ios.yml` (`macos-latest`, `cargo check --target aarch64-apple-ios`).
  2. Tambahkan cabang `#[cfg(target_os = "ios")]` fail-closed di `crates/ferric-core/src/secrets.rs` (adapter Keychain).
  3. Bangun layer UI `apps/ferric-ios/` (SwiftUI/UIKit) beserta adapter `AVAudioSession`, `MPNowPlayingInfoCenter`, `WKWebView`, `Bonjour`, dan `AVPlayer`/export MP4.
