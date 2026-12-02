# Panduan Handoff & Pemeliharaan (`AGENT_HANDOFF.md`) - Ferric (`v0.1.4`)

- **Versi Dokumen:** 3.0.0 (`v0.1.4` Terpadu Desktop + Android)
- **Tanggal Pembaruan:** 2 Desember 2026
- **Repositori:** `https://github.com/Raflyf/Ferric.git` (branch `main`)
- **Rilis Terakhir:** `v0.1.4` (`versionCode = 5`, tag `v0.1.4`, commit `13d4c53`)
- **Lokasi Data Runtime:**
  - Windows Binary: `%LOCALAPPDATA%\Programs\Ferric\ferric.exe`
  - Windows DB & Cache: `%LOCALAPPDATA%\LivelyDesk\Ferric\data\ferric.db`
  - Android Package ID: `dev.livelydesk.ferric` (release) / `dev.livelydesk.ferric.debug` (debug)

---

## 1. Status Proyek Saat Ini

Ferric `v0.1.4` telah dirilis melalui pipeline terpadu GitHub Actions (`.github/workflows/release.yml`), menghasilkan paket Windows (`ferricsetup-v0.1.4.msi`, `Ferric-v0.1.4-windows-x86_64.zip`), dua varian APK Android ter-sign keystore produksi (`ferric-v0.1.4-android-arm64-v8a.apk`, `ferric-v0.1.4-android-universal.apk`), dan manifes `SHA256SUMS.txt` terpadu.

---

## 2. Peta Dokumen & Berkas Kunci

### Dokumen Hidup
- [README.md](../README.md) — ringkasan fitur, arsitektur monorepo, tautan rilis, dan perintah build.
- [CHANGELOG.md](../CHANGELOG.md) — catatan rilis `v0.1.0` hingga `v0.1.4`.
- [PRD.md](./PRD.md) — cakupan fitur lintas platform, skema SQLite (11 tabel), dan jaminan keamanan.
- [DESIGN.md](./DESIGN.md) — sistem tema 4 preset, WCAG adaptive contrast, Desktop Makepad UI, Android Liquid Glass / Share Studio, dan shortcut keyboard.
- [SYNC_AND_AUDIO_SPEC.md](./SYNC_AND_AUDIO_SPEC.md) — spesifikasi mesin audio (`ferric-audio`), providers (`ferric-providers`), controller (`ferric-controller`), security, dan `ferric-sync` (TOFU X25519 + Relay + QR).
- [RESEARCH_AND_RE_FINDINGS.md](./RESEARCH_AND_RE_FINDINGS.md) — dasar pemilihan stack dan pelajaran teknis Win32, Android, Audio, dan Connect.

### Kode Sumber Utama
| Area | Berkas Penting | Tanggung Jawab |
| :--- | :--- | :--- |
| **Shared Core** | `crates/ferric-core/src/{db.rs, secrets.rs, errors.rs, theme.rs, queue.rs, collections.rs}` | SQLite WAL + DPAPI/Keystore secret wrapping, redaksi error, tema & antrean |
| **Audio Engine** | `crates/ferric-audio/src/{engine.rs, dsp.rs, android_oboe.rs, content.rs}` | Dual-deck playback, 256-tap sinc resampler + TPDF dither, `DirectForm1<f64>` EQ, limiter, Oboe `=0.6.1`, WAV clip export |
| **Providers** | `crates/ferric-providers/src/{ytmusic.rs, lyrics.rs, spotify_web.rs, oauth.rs, subsonic.rs, updater.rs, local_scanner.rs}` | Home/Radio/Browse, lirik 4-tahap + auto-heal, OAuth PKCE, Subsonic HTTPS, verifikasi update |
| **Ferric Connect** | `crates/ferric-sync/src/{crypto.rs, session.rs, relay.rs, lan.rs, qr.rs, lib.rs}` | TOFU 1-klik (`X25519` per-device `K_pair`), LAN UDP/TCP AEAD, MQTT-over-WSS Relay, QR payload |
| **Controller & FFI** | `crates/ferric-controller/src/*`, `crates/ferric-mobile-ffi/src/*` | Orkestrasi headless lintas layar & binding Kotlin UniFFI `0.33.0` |
| **Windows Desktop** | `apps/ferric-desktop/src/{main.rs, app.rs, shell.rs, smtc.rs, artwork.rs, video_player.rs, widgets.rs}`, `installer/Ferric.wxs` | Makepad DX11 UI, Win32 Acrylic/Tray/SMTC/Discord RPC, WebView2 sandbox, WiX MSI |
| **Android App** | `apps/ferric-android/app/src/main/kotlin/dev/livelydesk/ferric/*` | Compose UI, `FerricPlaybackService` (Media3 + `WidgetActionAuth`), `KeystoreVault`, `ConnectSheet` (+ Code Scanner), `ShareCardSheet`, `FerricWidgets` |

---

## 3. Invarian Kritis (Jangan Dilanggar Saat Mengubah Kode)

1. **Invarian Urutan Relay Room (`crates/ferric-sync/src/session.rs`):** `sync_relay_rooms()` **wajib** menempatkan `Spotify` / `YouTubeMusic` / `GuestQr` di depan sebelum `TrustedPair` terurut agar `rooms[0]` (LWT topic) tidak berotasi saat perangkat di-*Allow* atau di-*Revoke*.
2. **Fail-Closed Crypto & Secrets (`crates/ferric-core`, `KeystoreVault.kt`, `FerricPlaybackService.kt`):** Jalur dekripsi `KeystoreVault` (`allowRecreateOnCorruption = false`) maupun token `WidgetActionAuth` (`MessageDigest.isEqual`) tidak boleh menimpa kunci lama atau menerima intent tanpa otentikasi token.
3. **Oboe Exact Pin & Guard OpenSL ES (`Cargo.toml`, `android_oboe.rs`):** Pertahankan `oboe = "=0.6.1"` & `oboe-sys = "=0.6.1"` serta guard `api != AudioApi::OpenSLES` sebelum menulis `mSpatializationBehavior`.
4. **Cold-Start DWM Acrylic & Zero-Bloat OS Fonts (`shell.rs`, `vendor/makepad-platform`):** Pertahankan urutan DWM sebelum `CreateTargetForHwnd`, cache `APPLIED_ACRYLIC_TINT`, jalur non-blur tanpa badai `DwmFlush`, serta font virtual `__sys_*`.
5. **Android API 28–36 Compatibility & 16 KB ELF Alignment:** Isolasi kelas API 31+/33+ di objek `@RequiresApi`; pastikan semua `.so` 64-bit hasil merge (`arm64-v8a` & `x86_64`, termasuk `libjnidispatch.so`) lulus cek 16 KB ELF + `zipalign -c -P 16 4`.
6. **MSI Clean Uninstall (`installer/Ferric.wxs`):** Pertahankan target `WixQuietExec64CmdLine` pada `SetForceCloseFerricCmd`, pemisahan `CleanCmd1` + `CleanCmd2` (`ICE03 = 0`), dan larangan penghapusan direktori umum di luar milik Ferric.
7. **Aturan Rilis & Penghapusan Berkas:** Jangan membuat/push tag `v*` tanpa persetujuan pengguna; `release.yml` menolak APK Android yang ditandatangani sertifikat debug (`FERRIC_KEYSTORE_*` wajib tersedia di GitHub Secrets). Gunakan `safe-delete.ps1` (Recycle Bin) saat membersihkan berkas lokal.

---

## 4. Alur Build & Verifikasi Standar

1. **Verifikasi Rust Workspace + Build Desktop Windows + MSI:**
   ```powershell
   cargo fmt --all -- --check
   cargo clippy --workspace --all-targets --locked -- -D warnings
   cargo test --workspace --locked
   powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build-release.ps1
   python .\scripts\verify_pe_hardening.py C:\Users\$env:USERNAME\AppData\Local\CargoTarget\release\ferric.exe
   powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\Installer.ps1
   ```
2. **Build Dual-APK Android + Uji Unit & Lint (`arm64-v8a`, `armeabi-v7a`, `x86_64`):**
   ```powershell
   # Sertakan -AllowDebugSigning HANYA untuk verifikasi perangkat debug lokal
   powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\build-android.ps1
   ```
3. **CI/CD GitHub Actions:**
   - `.github/workflows/ci-desktop.yml` & `.github/workflows/ci-android.yml` berjalan otomatis pada perubahan kode di branch `main` / PR (`docs/**` dan `**.md` ada di `paths-ignore`).
   - `.github/workflows/release.yml` berjalan pada tag `v*` untuk memvalidasi kecocokan versi `Cargo.toml`, `build.gradle.kts`, dan `CHANGELOG.md`, membuild kedua platform, memverifikasi PE & 16 KB ELF + APK signing, lalu memublikasikan rilis terpadu dengan `SHA256SUMS.txt`.
