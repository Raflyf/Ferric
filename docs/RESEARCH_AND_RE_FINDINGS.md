# Riset Teknis & Pelajaran Arsitektur (`RESEARCH_AND_RE_FINDINGS.md`)

- **Versi Dokumen:** 3.0.0 (Diperbarui ke Rilis Terpadu `v0.1.4`)
- **Tanggal Pembaruan:** 2 Desember 2026

Dokumen ini merangkum alasan pemilihan arsitektur Rust lintas platform pada **Ferric**, pelajaran implementasi Win32/DX11, Android NDK/Compose/Oboe, keamanan kriptografi Connect, serta patokan performa yang terukur.

---

## 1. Pilihan Stack Teknis Terpadu (`v0.1.4`)

| Komponen | Implementasi di Ferric | Alasan Teknis & Keuntungan Nyata |
| :--- | :--- | :--- |
| **Core & Controller Bersama** | `ferric-core` + `ferric-audio` + `ferric-providers` + `ferric-sync` + `ferric-controller` | Seluruh logika bisnis, SQLite WAL, resolver katalog, DSP, dan state Connect ditulis satu kali dalam Rust (Edition 2024) dan dibagi identik antara Windows & Android. |
| **Desktop Native UI** | `makepad-widgets 1.0.0` + patch lokal `vendor/makepad-platform` | Rendering DirectX 11 native + DirectComposition per-pixel Acrylic tanpa runtime Electron/Chromium; menjaga baseline RAM idle/tray sangat rendah (~7–44 MB pada Windows 11). |
| **Android UI & Bridging** | Jetpack Compose + Coil 3 + AGSL shaders + `uniffi 0.33.0` (`ferric-mobile-ffi`) | UI touch-first responsif dengan refraksi optik *Liquid Glass* (API 33+) dan `LegacyFrostBlur` fallback (API 28–30), terhubung ke core Rust via FFI aman dan 16 KB ELF page-aligned. |
| **Audio Engine & Output** | `symphonia 0.6.1` + `symphonia-opus 0.1.3` + `rubato 5.1.0` + `biquad 0.6.0` + `rtrb 0.4.1` + `cpal` / `oboe =0.6.1` | 100% decoder pure-Rust, EQ 64-bit `DirectForm1<f64>`, resampler 256-tap Blackman-Harris + TPDF dither, output lock-free WASAPI di Windows dan Oboe/AAudio di Android. |
| **Sync & Kriptografi** | `ring 0.17` (X25519) + `chacha20poly1305 0.10` + `rustls 0.23` + `tungstenite 0.30` + `postcard 1.2` | End-to-end encryption LAN & Cloud Relay MQTT-over-WSS tanpa server backend sendiri; isolasi kunci per pasangan perangkat via TOFU 1 klik. |
| **Penyimpanan & Hardening** | `rusqlite 0.43` (`bundled`), DPAPI (`crypt32.dll`), Android Keystore, WebView2/Android WebView terisolasi | Zero-telemetry, kredensial dan kunci `K_pair` terenkripsi per-perangkat dengan kegagalan tertutup (*fail-closed*). |

---

## 2. Pelajaran Teknikal Kunci (Windows & Android)

1. **Cold-Start DWM Acrylic & Adapter DX11 Hemat-RAM (Windows):**
   - `DWMWA_SYSTEMBACKDROP_TYPE` dan `DwmExtendFrameIntoClientArea(-1)` wajib diterapkan di `Win32Window::init` sebelum `CreateTargetForHwnd` / `ShowWindow`, ditambah `dcomp_dev.Commit()`, cache `APPLIED_ACRYLIC_TINT`, dan penerusan `WM_NCACTIVATE` (`LPARAM(-1)`) agar backdrop Acrylic tidak macet solid maupun memicu badai `DwmFlush`.
   - Memilih iGPU di slot `0` tanpa membangunkan dGPU meniadakan ratusan megabyte overhead staging driver diskret.
2. **Zero-Bloat OS Fallback Fonts (Windows):**
   - Slot virtual (`__sys_cjk_jp/kr/cn`, `__sys_thai`) di `cx_native.rs` memuat font sistem Windows ke `Rc<Font>` saat runtime agar aksara CJK/Thai tampil tajam dengan `0` byte penambahan ukuran installer.
3. **Isolasi API Android 9–16 & 16 KB ELF Alignment:**
   - Memisahkan `RuntimeShader`, `RenderEffect`, `Window.setBackgroundBlurRadius`, dan `NsdManager.ServiceInfoCallback` ke objek `@RequiresApi` mencegah error verifikasi ART `NoClassDefFoundError` pada Android 9–12.
   - Kompilasi `cargo-ndk` untuk `arm64-v8a`, `armeabi-v7a`, dan `x86_64` bersama `libjnidispatch.so` wajib lolos verifikasi alignment `16 KB ELF LOAD` dan `zipalign -c -P 16 4` demi kompatibilitas penuh Android 15/16.
4. **Oboe Spatialization Guard & Pin Versi Eksak:**
   - Pinning eksak `oboe = "=0.6.1"` / `oboe-sys = "=0.6.1"` menjaga konsistensi layout struct FFI untuk mengatur `mSpatializationBehavior = Auto` hanya pada backend `AAudio` (bukan `OpenSL ES`).
5. **Invarian Topik Primary Relay Saat Pair Approval / Revoke (`ferric-sync`):**
   - Dalam klien MQTT-over-WSS, perubahan `rooms[0]` memicu reconnect WebSocket agar pesan LWT terbaru terdaftar. Karena itu room discovery (`Spotify`/`YouTubeMusic`/`GuestQr`) wajib selalu diletakkan di awal slice sebelum `TrustedPair` yang terurut deterministik sehingga operasi *Allow* / *Revoke* TOFU berlangsung instan di atas koneksi aktif tanpa putus-sambung atau frame `Hello`/`PairRevoke` terbuang.
6. **Clean MSI Uninstall Tanpa Efek Samping (`Ferric.wxs`):**
   - Custom action bersih uninstall harus dibatasi ketat ke folder milik aplikasi dan dipecah (`CleanCmd1` + `CleanCmd2`) agar tidak melampaui batas properti 255-karakter MSI (`ICE03 = 0`) serta selalu menutup `ferric.exe` di tray lewat `WixQuietExec64CmdLine` sebelum `InstallValidate`.
