# Spesifikasi Teknis Implementasi: Audio, Radio, Keamanan & Ferric Connect (`SYNC_AND_AUDIO_SPEC.md`)

- **Versi Dokumen:** 3.1.0 (`v0.1.5`)
- **Tanggal Pembaruan:** 26 Desember 2026

Dokumen ini mencatat kontrak teknis aktual di `ferric-core`, `ferric-audio`, `ferric-providers`, `ferric-sync`, `ferric-controller`, `ferric-mobile-ffi`, `apps/ferric-desktop`, dan `apps/ferric-android`.

---

## 1. Engine Audio Lintas Platform (`crates/ferric-audio`)

Implementasi berada di `crates/ferric-audio/src/{engine.rs, dsp.rs, android_oboe.rs, content.rs, demo_synth.rs}`.

### 1.1 Pipeline Thread Bebas Lock
```mermaid
flowchart LR
    Src["File Lokal / ContentOpener FD /\nStream Cache"] --> DeckA["Deck A (Aktif)\nsymphonia 0.6.1 + opus 0.1.3"]
    Src --> DeckB["Deck B (Pre-Buffer)\nNext Track Queue"]
    DeckA --> Trim["Silence Trim & Gapless Album Lock"]
    DeckB --> Trim
    Trim --> XFade["BassSwapMixer (140 Hz) /\nS-Curve Velvet / Equal-Power"]
    XFade --> Resamp["rubato 5.1.0\n256-tap Blackman-Harris Sinc"]
    Resamp --> DSP["DirectForm1<f64> 10-Band EQ ->\nStereoPeakLimiter (0.96) ->\nsoft_limit (0.985) + TPDF Dither"]
    DSP --> Ring["rtrb 0.4.1 (Epoch-Tagged SPSC)"]
    Ring --> OutWin["Windows: cpal 0.18.2 (WASAPI)"]
    Ring --> OutAnd["Android: oboe =0.6.1\n(AAudio Spatialization::Auto / OpenSL ES)"]
```

### 1.2 Kontrak Audio & Kualitas DSP (`v0.1.4`)
- **Resampling & Kuantisasi:** Resampler asinkron `rubato` menggunakan jendela **256-tap `BlackmanHarris`** (`SincInterpolationParameters::new(256, WindowFunction::BlackmanHarris)`) ditambah **1-LSB TPDF dither** untuk keluaran bersih bebas distorsi kuantisasi.
- **10-Band Parametric EQ & Limiter (`dsp.rs`):** Filter `DirectForm1<f64>` presisi 64-bit, `fast-skip` pita flat (`0` CPU saat band = `0 dB`), dilindungi **`StereoPeakLimiter`** (threshold `0.96`, attack ~0.4 ms, release ~85 ms) di depan **`soft_limit`** C1-continuous (`threshold 0.985`), serta firewall `!s.is_finite()` di akumulator `auto_rg_linear`.
- **ReplayGain Default-Off:** Normalisasi ReplayGain default **mati (`off`)** dengan migrasi satu kali `v0.1.4`; saat diaktifkan manual, tersedia penyesuaian gain berbasis tag `REPLAYGAIN_TRACK_GAIN` / metadata `loudnessDb`.
- **Oboe Android (`android_oboe.rs`):** Pin eksak `oboe = "=0.6.1"` & `oboe-sys = "=0.6.1"`, `SampleRateConversionQuality::Best`, serta set `SpatializationBehavior::Auto` khusus ketika backend != `AudioApi::OpenSLES` agar efek spasial sistem (Dolby Atmos) bekerja normal.
- **ContentOpener Bridge (`content.rs`):** Dekoder membuka URI Scoped Storage (`content://`) di Android melalui file descriptor callback `ContentOpener` secara aman.
- **Seek & Clip Export:** `export_audio_clip_wav` memvalidasi direktori induk, melakukan seek presisi dengan penolakan deviasi >12 dtk, dan menghasilkan potongan WAV untuk Share Studio Video.

---

## 2. Smart Radio, Lirik, Katalog & Keamanan (`crates/ferric-providers` + `ferric-core`)

- **Radio Multi-Artis & Genre (`ytmusic.rs`):** Ekspansi dua lompatan (`RDAMVM{vid}`), seleksi stream format menyingkirkan trek multi-channel & *auto-dubbed*, batas 1 lagu/artis, koherensi locale, serta prioritas kategori resmi `FEmusic_moods_and_genres_category` di Browse All.
- **Waterfall Lirik 4 Tahap & Auto-Heal (`lyrics.rs`):** Lokal `.lrc` -> embedded tag `lofty` -> `LRCLIB` -> `Lyrics.ovh`, dengan skor penalti polusi multi-bahasa / mojibake dan pemulihan otomatis cache `lyrics_cache`.
- **Artwork & Cache:** Resolusi sampul `w600` (`maxresdefault.jpg` / `hqdefault.jpg` untuk YouTube), cropping letterbox 4:3, serta sidecar `.rg` ikut dihapus atomik saat cache audio dieviksi.
- **Keamanan Kredensial & Updater:**
  - `secrets.rs` / `KeystoreVault.kt`: DPAPI `dpapi:v1:` pada Windows; Keystore AES-256-GCM pada Android dengan `allowRecreateOnCorruption = false` saat `decrypt()` sehingga key error gagal-tertutup (`UnrecoverableKeyException`).
  - `errors.rs` / `subsonic.rs`: Redaksi menyeluruh query string `?` dan path internal termasuk `/data/user/`.
  - `updater.rs`: Verifikasi SHA-256 (`SHA256SUMS.txt` + payload MSI/APK), pemilihan ABI Android `.first().is_some_and("arm64-v8a")` (memastikan perangkat `x86_64` menerima APK `universal`), dan cek ulang anti-TOCTOU sebelum meluncurkan `msiexec.exe`.

---

## 3. Orkestrasi Lintas Platform (`ferric-controller`, `ferric-mobile-ffi`, Desktop & Android)

- **`crates/ferric-controller`:** Mengelola playback loop bebas deadlock (`monitor_loop` memutus lost-wakeup, melepaskan `self.state` sebelum `is_controlling_remote()`, memadukan `Drop` ke `shutdown()`), antrean dengan preservasi riwayat sesi, `Refresh Up Next` lokal & remote, pencatat `ActivePlayTracker` ke `play_history`, serta pengunduh luring.
- **`crates/ferric-mobile-ffi`:** Mengekspos API UniFFI `0.33.0`, melindungi `ndk_context::initialize_android_context` dengan `std::panic::catch_unwind`, dan dikompilasi untuk `arm64-v8a`, `armeabi-v7a`, dan `x86_64` dengan alignment `16 KB` ELF.
- **Android Hardening (`apps/ferric-android`):** `WidgetActionAuth` (token CSPRNG 128-bit terverifikasi `MessageDigest.isEqual`) pada intent kontrol playback/widget; allowlist ketat `LoginHostAllowlist.kt` + `WebCookieCleaner`; `stopWithTask="true"` dengan shutdown bersih di `onTaskRemoved` (`FerricPlaybackService.kt`); `CoroutineUtils` `runCatchingCancelSafe`; serta penandaan `ClipDescription.EXTRA_IS_SENSITIVE` saat menyalin URI pairing.
- **Windows Desktop (`apps/ferric-desktop` + `installer/Ferric.wxs`):** Subclass borderless (`shell.rs`) dengan `APPLIED_ACRYLIC_TINT` anti-storm DWM, strip `\\?\UNC\` & `\\?\`, SMTC terpadu lokal+remote (`smtc.rs`), hardened PE (`GUARD_CF`, `CETCOMPAT`, `BREPRO`, nol PDB/path leak), serta WiX clean uninstall `CleanCmd1` + `CleanCmd2` (`ICE03 = 0`) yang menutup proses tray via `WixQuietExec64CmdLine` sebelum upgrade/hapus.

---

## 4. Ferric Connect (`crates/ferric-sync`) — Arsitektur Produksi `v0.1.4`

### 4.1 Transport Terpadu (LAN + Cloud Relay E2EE)
- **Discovery & Transport LAN (`lan.rs` + `session.rs`):** Beacon UDP `43821`, mDNS/NSD (`ConnectNsdHelper.kt` pada Android), koneksi TCP terenkripsi AEAD `ChaCha20-Poly1305` dengan batas framing `read_encrypted_frame_with_idle_timeout()`, serta EWMA clock sync `i128` ter-clamp (`Pong`).
- **Cloud Relay (`relay.rs`):** Klien WebSocket TLS (`rustls` + MQTT v3.1.1) menuju broker relay publik (`DEFAULT_RELAY_BROKERS`) memakai payload terenkripsi `FCR2` (`ChaCha20-Poly1305` + *epoch salt* + counter monotonic + *replay guard*).

### 4.2 1-Click TOFU Device Approval & Isolasi `K_pair` (`crypto.rs`, `session.rs`, `db.rs`)
1. **Discovery Publik Terbatas:** Perangkat pada akun Spotify/YTM yang sama muncul di daftar **Approval Needed** pada channel discovery (`Spotify` / `YouTubeMusic`). Perangkat belum tepercaya **diblokir keras** dari mengirim perintah remote, state, maupun antrean, serta hanya memicu 1x balasan `Hello` pada *pending peer* baru (`upsert_pending_peer`) untuk penemuan timbal balik cepat.
2. **Pertukaran Kunci X25519 Tanpa PIN:** Saat pengguna mengklik **Allow**, kedua perangkat menjalankan negosiasi `ring::agreement::X25519` (`EphemeralPairKey`) + konfirmasi HMAC (`compute_pair_confirm_mac`) untuk menurunkan kunci privat 256-bit `K_pair` khusus pasangan perangkat tersebut.
3. **Channel Privat `TrustedPair` & Persistensi Terenkripsi:** Kunci `K_pair` disimpan terenkripsi (`dpapi:v1:` / `keystore:v1:`) di tabel `paired_devices`, lalu seluruh playback, antrean, remote control, dan `PairRevoke` berjalan eksklusif melalui topik MQTT/LAN privat milik pasangan (`RelayRoomSpec::for_trusted_peer`).
4. **Invarian Primary Room MQTT:** `sync_relay_rooms()` selalu meletakkan room discovery (`Spotify`, `YouTubeMusic`, `GuestQr`) di indeks `0` sebelum daftar `TrustedPair` yang diurutkan deterministik agar penambahan atau pencabutan (*Revoke*) perangkat tidak memutus sesi WebSocket MQTT yang sedang aktif.
5. **QR Pairing & Deep-Link:** `QrMatrix` di Desktop menghasilkan URI `ferric://pair?...` yang dapat dipindai langsung di Android lewat Google Play Services Code Scanner (`ConnectSheet.kt`) maupun kamera bawaan OS via intent deep-link (`MainActivity.kt`), sementara `ActiveSpeakerLease` menengahi otoritas pemutaran antar perangkat.

### 4.3 Peta Pengembangan Lanjutan (Pasca-`v0.1.4`)
- Streaming file FLAC lokal mentah langsung PC <-> HP tanpa kecocokan katalog daring (`P2P local stream`).
- Dukungan Android Auto / Wear OS / kontrol perangkat sekunder tambahan.
