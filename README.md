<p align="center">
  <img src="assets/brand/ferric.png" width="96" height="96" alt="Ferric logo">
</p>

<h1 align="center">Ferric</h1>
<p align="center">
  <strong>Local-first music player for Windows and Android forged on a shared Rust audio core.</strong><br>
  Lossless local playback, two-way Spotify &amp; YouTube Music sync, OpenSubsonic servers, default Crystal Liquid Glass UI &amp; custom photo backdrops, 6-tier Streak Flames, Ferric Social &amp; Jam, Year in Sound Recap, 3D Share Studio, and E2EE cross-device Connect.
</p>

<p align="center">
  <a href="https://github.com/Raflyf/Ferric/releases/tag/v0.1.7"><img src="https://img.shields.io/badge/release-v0.1.7-E86A2C?style=flat-square" alt="Ferric v0.1.7 unified release"></a>
  <a href="https://github.com/Raflyf/Ferric/releases/tag/v0.1.7"><img src="https://img.shields.io/badge/desktop%20%2B%20android-v0.1.7-3DDC84?style=flat-square" alt="Desktop and Android v0.1.7"></a>
  <a href="https://github.com/Raflyf/Ferric/actions/workflows/ci-desktop.yml"><img src="https://img.shields.io/github/actions/workflow/status/Raflyf/Ferric/ci-desktop.yml?branch=main&style=flat-square&label=desktop%20CI" alt="Desktop CI"></a>
  <a href="https://github.com/Raflyf/Ferric/actions/workflows/ci-android.yml"><img src="https://img.shields.io/github/actions/workflow/status/Raflyf/Ferric/ci-android.yml?branch=main&style=flat-square&label=android%20CI" alt="Android CI"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-586575?style=flat-square" alt="MIT license"></a>
</p>

<p align="center">
  <a href="#download"><strong>Download</strong></a>
  &nbsp;&middot;&nbsp; <a href="#android-showcase">Android Showcase</a>
  &nbsp;&middot;&nbsp; <a href="#architecture">Architecture</a>
  &nbsp;&middot;&nbsp; <a href="#capabilities">Capabilities</a>
  &nbsp;&middot;&nbsp; <a href="#minimum-requirements">Requirements</a>
  &nbsp;&middot;&nbsp; <a href="#privacy--signing-notes">Privacy &amp; Security</a>
  &nbsp;&middot;&nbsp; <a href="CHANGELOG.md">Changelog</a>
  &nbsp;&middot;&nbsp; <a href="https://livelydesk.vercel.app/ferric">Website</a>
</p>

---

Ferric pairs a native DirectX 11 desktop client (`makepad-widgets`) and a Jetpack Compose Android client (`Oboe` + AGSL shaders) on top of a single shared Rust engine handling audio decoding, studio DSP, library indexing, streaming sync, and encrypted cross-device playback handoff.

## Desktop Workspace

<p align="center">
  <img src="assets/screenshots/ferric-home-v0.1.5.jpg" width="1100" alt="Ferric Windows desktop workspace showing custom photo backdrop, achromatic Liquid Glass pills and cards, Snowfall ambient FX with player-bar accumulation, synced playlists, Quick Picks, Recommended Stations, and Up Next queue">
</p>

## Android Showcase

<table>
  <tr>
    <td align="center" width="25%">
      <img src="assets/screenshots/android-home-v0.1.5.jpg" width="220" alt="Ferric Android Home with custom photo backdrop, Snowfall FX, Social and Connect pills, mood filters, Quick Picks, mini-player, and Liquid Glass bottom dock">
      <br><sub><strong>Home &amp; Liquid Glass Dock</strong><br>Custom backdrop, Snowfall FX, Social &amp; Connect pills, Quick Picks</sub>
    </td>
    <td align="center" width="25%">
      <img src="assets/screenshots/android-player-v0.1.5.jpg" width="220" alt="Ferric Android Full Player with Audio and Video switcher, cover-matched backdrop, Snowfall accumulation, playback speed control, and Wi-Fi Connect route">
      <br><sub><strong>Now Playing &amp; Video Switch</strong><br>Cover-matched backdrop, Audio/Video toggle, speed &amp; Connect route</sub>
    </td>
    <td align="center" width="25%">
      <img src="assets/screenshots/android-share-studio-v0.1.5.jpg" width="220" alt="Ferric Android Lyric Video Studio in Video mode showing Liquid Glass refraction preview card, style presets, Frame Overlay pills, Card Size slider, Custom BG, and MP4 export buttons">
      <br><sub><strong>Share Studio (Photo · Video · Poster)</strong><br>Liquid Glass lyric video card, frame overlays, Card Size &amp; MP4 export</sub>
    </td>
    <td align="center" width="25%">
      <img src="assets/screenshots/android-you-v0.1.5.jpg" width="220" alt="Ferric Android You Hub displaying YouTube Music, Spotify, OpenSubsonic, Ferric Social, Ferric Connect, Equalizer and Audio DSP, Theme Studio, History, Recap, and v0.1.5 info">
      <br><sub><strong>You Hub · Accounts &amp; Studio</strong><br>Streaming sync, Social &amp; Connect, DSP, Theme Studio &amp; Recap stats</sub>
    </td>
  </tr>
</table>

<p align="center">
  <sub><em>Previews captured on v0.1.5. Album artwork, photography, and track metadata shown in previews belong to their respective owners and are not bundled with Ferric.</em></sub>
</p>

## Capabilities

<table>
  <tr>
    <td valign="top" width="50%">
      <h3>Audio Core &amp; Studio DSP</h3>
      <ul>
        <li><strong>Dual-Deck Gapless Engine:</strong> Pre-buffered transitions over <code>WASAPI</code> (Windows, hot-switchable outputs) and <code>Oboe</code> (Android) with <code>Bass-Swap 140Hz</code>, <code>S-Curve Velvet</code>, and <code>Equal-Power</code> crossfades.</li>
        <li><strong>Format Coverage &amp; Quality Switching:</strong> Lossless &amp; compressed decoding for <code>FLAC</code>, <code>MP3</code>, <code>AAC-LC</code>/<code>M4A</code>, <code>ALAC</code>, <code>Opus</code>, <code>Ogg Vorbis</code>, <code>WAV</code>, and <code>AIFF</code>, with live streaming quality switching (playable Opus <code>Low</code> through <code>Best</code>) and codec/bitrate readout on both platforms.</li>
        <li><strong>10-Band EQ &amp; AutoEq:</strong> Real-time frequency response curve plot, searchable headphone profiles, APO preset import/export, preamp trim, playback speed, and loudness normalization (<code>REPLAYGAIN_TRACK_GAIN</code> + YouTube Music <code>loudnessDb</code>).</li>
      </ul>
      <h3>Optical Liquid Glass, Backdrops &amp; Ambient FX</h3>
      <ul>
        <li><strong>Unified Crystal Refraction:</strong> Pure achromatic full-dome Liquid Glass refraction across both Windows Desktop (DirectX 11) and Android (1:1 GPU pre-blur + zero-FBO AGSL shaders on Android 13+, with automatic frosted glass fallback on Android 9–12).</li>
        <li><strong>Custom Photo Backdrops &amp; Adaptive Themes:</strong> Use your own photo behind Liquid Glass on Windows and Android with live zoom, pan, dim, and blur framing, alongside cover-derived adaptive palettes, AMOLED Black, Warm Cream, and Native Windows Acrylic.</li>
        <li><strong>Seasonal Ambient Particles:</strong> 7 native-VSync ambient effects (<code>Snowfall</code>, <code>Sakura Petals</code>, <code>Autumn Maple</code>, <code>Shooting Stars</code>, <code>Fireflies</code>, <code>Gentle Rain</code>, <code>Soft Bokeh</code>) with calendar-aware auto mode, interactive UI ledge accumulation, and tap/cursor scatter.</li>
        <li><strong>Reconfigurable Android Widgets:</strong> Small, Medium, and Large home widgets supporting <code>Glass</code>, <code>Clear glass</code>, <code>Dark</code>, <code>Light</code>, and cover-synced palettes with persistent last-played continuity.</li>
      </ul>
    </td>
    <td valign="top" width="50%">
      <h3>Accounts, Library &amp; Smart Radio</h3>
      <ul>
        <li><strong>Two-Way Cloud Sync:</strong> Sign in once to synchronize Liked Songs, create/rename/delete playlists, and keep changes mirrored across Spotify (Free &amp; Premium) and YouTube Music, with seamless background token renewal.</li>
        <li><strong>Self-Hosted &amp; Local Libraries:</strong> Full OpenSubsonic / Navidrome streaming plus SQLite-indexed local music folders with zero-allocation instant search and normalized album/artist grouping.</li>
        <li><strong>Personalized Up Next:</strong> Habit-weighted Radio sequencing with strict studio track matching, locale cohesion, recent-track cooldowns, and single-track autoplay continuation.</li>
      </ul>
      <h3>Social, Year in Sound, Share Studio &amp; Connect</h3>
      <ul>
        <li><strong>Ferric Social &amp; Jam:</strong> Public <code>@handle</code> profiles, live online/<em>Listening Now</em> Friend Activity with filtering &amp; 1-tap Play Along, Spotify friend chat/invite actions, DMs &amp; group chats with Song Drops, <strong>Ferric Blend</strong> taste mixes, and synchronized <strong>Ferric Jam</strong> rooms.</li>
        <li><strong>Year in Sound &amp; 6-Tier Streak Flames:</strong> Cinematic multi-slide listening recap with interactive Top Song Quiz, monthly listening charts, Sound Eras, Wrapped Club, animated 6-tier Streak Flames (<code>1d–1000d</code>), portable backup, and <code>1080x1920</code> PNG Recap Poster export.</li>
        <li><strong>3D Share Studio:</strong> Export crystal <code>PNG</code> lyric cards, beat-synced <code>H.264/AAC MP4</code> lyric clips (<code>9:16</code> &amp; <code>1:1</code>), and multi-card 3D Posters with perspective tilt/rotation, 8 responsive templates, 9 editorial overlays, and on-device <em>Behind Subject</em> depth layering.</li>
        <li><strong>Ferric Connect (E2EE):</strong> Bidirectional queue, like, and live speaker handoff between Windows and Android via LAN discovery or ChaCha20-Poly1305 encrypted WebSocket relay with 1-click TOFU Device Approval and QR pairing.</li>
      </ul>
    </td>
  </tr>
</table>

## Architecture

Ferric isolates platform rendering from core audio, networking, and persistence in a single Cargo workspace:

```text
  apps/ferric-desktop (Makepad DX11)        apps/ferric-android (Compose + AGSL + Oboe)
                 \                                          /
                  \------> crates/ferric-controller <------/  (via UniFFI in ferric-mobile-ffi)
                            /          |          \
               crates/ferric-audio  ferric-providers  crates/ferric-sync
                            \          |          /
                             > crates/ferric-core <
```

| Crate / App | Responsibility |
| :--- | :--- |
| `crates/ferric-core` | Track/playlist/queue models, SQLite storage, DPAPI/Keystore secret wrappers, text matching, theming math |
| `crates/ferric-audio` | Dual-deck decoder (`Symphonia`), `rubato` resampling, biquad 10-band EQ, `ReplayGain`, crossfade, WAV clip export |
| `crates/ferric-providers` | Spotify &amp; YouTube Music clients, OpenSubsonic, `LRCLIB`, local folder scanner, release updater |
| `crates/ferric-sync` | LAN beacon + ChaCha20-Poly1305 E2EE relay transport, Reed-Solomon QR pairing, playback clock skew normalization |
| `crates/ferric-controller` | Cross-platform playback orchestration, Radio &amp; Up Next sequencing, Connect handoff, offline download manager |
| `crates/ferric-mobile-ffi` | UniFFI bindings bridging `ferric-controller` to Kotlin (`16 KB` ELF page-aligned for `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86`) |

## Download

| Platform | Release | Package | Notes |
| :--- | :--- | :--- | :--- |
| **Windows Installer** | `v0.1.7` | [ferricsetup-v0.1.7.msi](<https://github.com/Raflyf/Ferric/releases/download/v0.1.7/ferricsetup-v0.1.7.msi>) | Per-user MSI installer (no admin required) |
| **Windows Portable** | `v0.1.7` | [Ferric-v0.1.7-windows-x86_64.zip](<https://github.com/Raflyf/Ferric/releases/download/v0.1.7/Ferric-v0.1.7-windows-x86_64.zip>) | Standalone portable archive |
| **Android (`arm64-v8a`)** | `v0.1.7` | [ferric-v0.1.7-android-arm64-v8a.apk](<https://github.com/Raflyf/Ferric/releases/download/v0.1.7/ferric-v0.1.7-android-arm64-v8a.apk>) | Recommended for modern 64-bit ARM devices (`DT_ANDROID_RELR`, 16 KB aligned) |
| **Android (Universal)** | `v0.1.7` | [ferric-v0.1.7-android-universal.apk](<https://github.com/Raflyf/Ferric/releases/download/v0.1.7/ferric-v0.1.7-android-universal.apk>) | Bundles `arm64-v8a`, `armeabi-v7a`, `x86_64`, and `x86` |

Every release includes a unified CI-generated `SHA256SUMS.txt` manifest: [Ferric v0.1.7](<https://github.com/Raflyf/Ferric/releases/tag/v0.1.7>) &middot; [All Releases](<https://github.com/Raflyf/Ferric/releases>) &middot; [Issue Tracker](<https://github.com/Raflyf/Ferric/issues>).

## Minimum Requirements

| Component | Windows Desktop | Android |
| :--- | :--- | :--- |
| **OS Version** | Windows 10 or Windows 11 (Native Acrylic optimized for Windows 11) | Android 9.0 (API 28) or higher (AGSL optics enabled on Android 13+) |
| **CPU Architecture** | 64-bit (`x86_64`) | `arm64-v8a`, `armeabi-v7a`, `x86_64`, or `x86` |
| **Graphics / UI** | DirectX 11 compatible GPU (Liquid Glass refraction &amp; seasonal shaders) | OpenGL ES / Jetpack Compose (full-dome AGSL on API 33+, frosted fallback on API 28–32) |
| **Audio Output** | Windows Audio (`WASAPI`) | Android Audio (`Oboe` / `AudioTrack`) |
| **Account Sign-In** | Microsoft Edge WebView2 Runtime (built into Windows 11) | Android System WebView |
| **Privileges** | Standard user account (per-user install) | Standard APK install permission |
| **Network** | Optional for local playback; required for streaming, lyrics, and cloud Connect | Optional for local playback; required for streaming, lyrics, and cloud Connect |

## Privacy &amp; Signing Notes

- **Local-First, Zero Analytics:** Ferric sends no telemetry or usage analytics to developer servers. Library databases, caches, and credentials remain strictly on-device (`DPAPI` on Windows, Android `Keystore` on Android).
- **Reproducible CI Releases &amp; Signing:** Release binaries for both Windows Desktop and Android are built in parallel under a single unified tag in [release.yml](.github/workflows/release.yml) with merged `SHA256SUMS.txt` manifests. Android release APKs are release-signed; Windows `v0.1.7` binaries are currently unsigned (SmartScreen may show an unknown-publisher notice on first launch).

## Build from Source

<details>
<summary>Windows Desktop &amp; Android build commands</summary>

```powershell
# Verify formatting, lints, and Rust workspace tests
cargo fmt --all -- --check
cargo clippy --workspace --all-targets --locked -- -D warnings
cargo test --workspace --locked

# Build hardened Windows release binary
.\scripts\build-release.ps1

# Build Android native libraries + release dual APKs (requires Android SDK, NDK, cargo-ndk)
.\scripts\build-android.ps1
```

Full changelog across Desktop and Android is tracked in [CHANGELOG.md](CHANGELOG.md).

</details>

## Support &amp; License

Part of [LivelyDesk](<https://livelydesk.vercel.app>) &middot; [Ferric Project Page](<https://livelydesk.vercel.app/ferric>).  
Optional support: [Buy me a coffee](<https://yapp.ink/raflyf>) &middot; [Saweria](<https://saweria.co/BuyMatcha>).

Licensed under the [MIT License](LICENSE) &copy; Rafly Firmansyah.
