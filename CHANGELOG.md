# Changelog

All notable changes to Ferric are documented in this file.

---

## v0.1.7 (2026-12-30)

Unified Windows Desktop, Android, and Supabase reliability release fixing `Low` quality playback and live Android quality switching, hardening Android 9/10 `DT_ANDROID_RELR` loading and 60 FPS backdrop rendering, upgrading Social presence and Spotify/YTM playlist sync, and refining Liquid Glass and equalizer visuals.

### Highlights

- **Audio Quality & Reliable Playback (Desktop & Android):** Filtered unsupported HE-AAC streams (`itag 139`, `mp4a.40.5`) so `Low` selects playable Opus (`250`/`249`) with `AAC-LC` fallback and `esds` cache self-healing, merged `seek_ms` atomically into `LoadAndPlayTrack` with split load/seek errors (no spurious `Seek failed` toasts), and added immediate live reload + bitrate badge + tap-to-EQ on Android quality changes.
- **Social Presence, Playlist Sync & Supabase Hardening:** Added silent live Social presence updates and Facebook-hosted Spotify avatar allowlisting, tightened Spotify/YTM playlist order alignment, duplicate-save detection, and track matching, and deployed additive Supabase migrations (`idx_ferric_presence_updated_at` and atomic `ferric_retire_guest_social_account` RPC).
- **Liquid Glass, Equalizer & Android Motion:** Isolated Full Player and Recap glass backdrops on Desktop so popups never bleed through to Home, fixed cover equalizer freezing on pause across mini-player/queue/Home/TrackList, removed the center equalizer overlay from Recap hero & Top Artist covers, and added directional transitions to Android Library tabs and Search `Online / Device` switching.

### Key Fixes & Performance

- **Android 9/10 Compatibility & High-Res Wallpapers:** Switched release `.so` relocations to `DT_ANDROID_RELR` (`-Wl,--use-android-relr-tags`) with an automatic `llvm-readelf` gate, and isolated Coil `memoryCacheKey` tiers so custom wallpapers always decode at full resolution.
- **GPU/Memory Efficiency:** Eliminated Android's ~9×/sec `ImageReader-1220x2712` backdrop readback loop and Desktop's `LIQUID_GLASS_OCCLUDERS` leak, keeping playback smooth at steady 60+ FPS with minimal jank and lower memory usage.

---

## v0.1.6 (2026-12-30)

Unified Windows Desktop and Android polish, social, streak, and stability release making Crystal Liquid Glass the default first-run experience, introducing 6-tier interactive Streak Flames, upgrading Ferric Social presence and Spotify friend discovery, hardening cloud playlist sync, and tightening CPU, RAM, and GPU efficiency across both platforms.

### Highlights

- **Liquid Glass Default & Visual Consistency (Desktop & Android):** Set crystal Liquid Glass as the default first-run theme across Desktop and Android with real-time theme/backdrop refraction updates, true edge-to-edge Full-Bleed player artwork, matching Liquid Glass refraction on pop-up cards, Android home-screen widgets, and Share Studio Poster preview/export, plus smooth launch-splash return after long Android background resumes.
- **6-Tier Interactive Streak Flames (Desktop & Android):** Animated multi-tier listening streak flames (`1d`, `10d`, `50d`, `100d`, `500d`, `1000d`) with milestone-only celebration popups, locked mystery future tiers, real playback-based tracking, and synchronized counts across Cloud, LAN Connect, and backup restore.
- **Ferric Social Presence, Filtering & Spotify Messaging (Desktop & Android):** Live online/offline & *Listening To* status on Discover cards, sorting/filtering by Online, Offline, and Platform, automatic Spotify/YouTube Music account profile name sync without duplicate guest entries, direct Chat / Invite actions on Spotify friend profiles, and smooth Social tab transitions on Desktop.
- **Reliable Save Playlist & Two-Way Cloud Sync:** Fixed Spotify rate-limit & duplicate-save bugs when saving playlists/albums, added Save Playlist on Android, added >100-track YouTube Music playlist sync pagination and two-way Spotify/YTM deduplication, and protected imported public playlists from unintended remote modifications.

### Key Fixes & Performance

- **Real-Time Controls & Smoother Motion:** Fixed laggy Android page transitions and delayed slider dragging across Volume, Equalizer, and Theme Studio, restored full Desktop seasonal snow/ambient rendering across Social, Recap, and Streak modals, and stabilized centered Desktop top-bar search layout across maximize/restore.
- **Stability, Security & Resource Efficiency:** Fixed Desktop DX11 VRAM reclamation and clean shutdown on Alt+F4 / Taskbar Close / Windows shutdown, eliminated Android narrow-widget layout crashes and Spotify login/logout token races, hardened portable `.ferric-theme.json` export/import against local path leaks, and reduced idle CPU/GPU wakeups while keeping Liquid Glass optics unchanged.

---

## v0.1.5 (2026-12-28)

Unified Windows Desktop and Android release bringing iOS 26-style crystal Liquid Glass and custom photo backdrops to both platforms, Ferric Social & Jam, Year in Sound Annual Recap, 3D Share Studio upgrades, Seasonal Ambient Effects, permanent YouTube `HTTP 403` fixes, and 120 FPS performance tuning.

### Highlights

- **Unified Crystal Liquid Glass & Custom Photo Backdrops (Desktop & Android):** Pure achromatic full-dome Liquid Glass refraction across Windows Desktop (DirectX 11) and Android (1:1 GPU pre-blur + zero-FBO AGSL on Android 13+, frosted fallback on Android 9–12), plus Custom Background Photos with live zoom, pan, dim, and blur framing.
- **Ferric Social, Blend & Jam (Desktop & Android):** Public `@handle` profiles & Spotify social lookup, live Friend Activity (*Listening Now*) with 1-tap Play Along, DMs / Group Chats / Song Drops, **Ferric Blend** taste mixes, and synchronized **Ferric Jam** listening rooms.
- **Year in Sound — Annual Recap (Desktop & Android):** Spotify Wrapped-style interactive listening recap with kinetic visual chapters, Top Song Quiz, monthly listening charts, Sound Eras, Wrapped Club, Streaks, shareable `1080x1920` PNG Recap Poster export, and cross-device cloud / Connect / portable JSON history sync.
- **Seasonal Ambient Effects (Desktop & Android):** 7 native-VSync particle effects (`Snowfall`, `Sakura Petals`, `Autumn Maple`, `Shooting Stars`, `Fireflies`, `Gentle Rain`, `Soft Bokeh`) with auto-season mode, interactive UI ledge accumulation, and tap/cursor scatter.
- **3D Share Studio Overhaul (Android):** 3D horizontal/vertical perspective card tilt with pixel-accurate Liquid Glass preview-to-export parity, 8 responsive multi-card Poster templates (1–5 cards), upgraded multi-stage *Behind Subject* depth layering, and 9 editorial frame overlays.

### Key Fixes & Performance

- **Permanent YouTube `HTTP 403` & Exact Track Matching:** Eliminated YouTube `HTTP 403` stream failures across devices, added strict studio track scoring (preventing mismatched remixes/covers/wrong songs), normalized album/artist grouping, and defaulted Music Video playback to `1080p`.
- **Smooth Audio & Playback Continuity:** Fixed Android playback speed resampler stutter (`1.1x–1.5x` and return to `1.0x`), clean headset/Bluetooth unplug pause, seamless silent Spotify token renewal, Desktop audio quality switcher, and preserved friend profile navigation on playlist back.
- **120 FPS Rendering & Lower Overhead:** Isolated Android `RenderNode`s and cached snow ledges for steady 120 FPS seasonal motion and zero-jank dock collapse morphs, fixed Desktop small-pill click handling & bottom scroll clearance, and preserved Desktop snow accumulation instantly across minimize/restore.

---

## v0.1.4 (2026-12-02)

Unified Windows Desktop and Android release strengthening playback quality & reliability, Connect speaker handoff continuity, Share Studio creativity, high-resolution artwork, liquid glass/acrylic theming, and resource efficiency.

### Added

- **Connect Off, 1-Click TOFU Device Approval, Android QR Scan & Unified Release Pipeline:** Added persistent `Connect On / Off` toggles, 1-click TOFU *Device Approval* with X25519 per-device E2EE key isolation (stored encrypted via Windows DPAPI / Android Keystore) and *Trusted Devices* revocation across Windows Desktop and Android, in-app Android QR scanning (Google Code Scanner, no camera permission required) + `ferric://pair` system camera deep-link, unified both platforms under single `v*` release tags, and added a Desktop Subsonic `Disconnect` control plus automatic Android `ConnectivityManager.NetworkCallback` reconnect on network changes.
- **Android In-App APK Updates:** Download and SHA-256 verify Android release APKs directly inside the app with live progress and one-tap package installer launch instead of redirecting to a GitHub release page in an external browser.
- **Share Studio Customization & Subject Effects:** Added adjustable `Card Size` (`65%–105%`) for Photo & Video share cards with pixel-accurate Liquid Glass scaling, improved ML Kit Behind-Subject segmentation accuracy (`enableMultipleSubjects` + morphological/component filtering), added 6 Behind-Subject outline/glow/sticker/chroma styles, and expanded Poster overlays to 9 effects (`Stars`, `Hearts`, `Embers`, `Bokeh`, `Leaks`, `Prism`, `Grain`, `Beams`, `Confetti`).
- **Queue History, Refresh Queue & Full Player Offline Download:** Preserved played track history in Android Queue alongside `Refresh Up Next` on both platforms, and added direct offline download/status actions on the Android Full Player.

### Fixed & Improved

- **High-Precision Audio Engine & Default-Off ReplayGain:** Disabled `ReplayGain` loudness normalization by default with a one-time v0.1.4 migration while enabling genuine loudness scaling when opted in, upgraded the 10-band EQ to 64-bit `DirectForm1<f64>`, added 256-tap Blackman-Harris sinc resampling with TPDF dither & stereo-linked peak limiting, tuned Android Oboe to `SampleRateConversionQuality::Best`, and excluded multi-channel/auto-dubbed tracks during stream format selection.
- **High-Resolution Covers & Eager Prefetch:** Raised cover resolution (`w600`, `maxresdefault.jpg` / `hqdefault.jpg` upgrades for cached `mqdefault.jpg` artwork, 4:3 YouTube letterbox cropping, and multi-tier Android `w120..w1200` buckets), increased desktop artwork workers (`1 -> 3`), fixed Detail/Album/Artist/Playlist cover key resolution, and eliminated blurry buffering flashes in Desktop Lyrics mode.
- **Playback, Lifecycle & Connect Handoff Continuity:** Fixed swipe-from-Recents and cold widget Play/Next/Prev recovery on Android via Foreground Service dispatch and resume candidate resolution, fixed LAN-to-Relay failover frame delivery and tie-breaking, synchronized non-active speaker guards, and preserved real peer names on LWT failover toasts.
- **Desktop Acrylic EQ, Lyrics Heart & Android Liquid Glass Polish:** Integrated Desktop 10-band EQ graph (`FerricEqGraph`) and sliders into Native Acrylic & adaptive cover tinting, fixed Desktop fullscreen Lyrics `Like` button red heart feedback (`#F43F5E`), added 3D optical Liquid Glass refraction to both idle and held Android Navigation Bar pill states without hiding icons, eliminated Android 10 Full-Player pill dark flash & Android 12 emulator `RenderEffect` backdrop freezes, and humanized offline/network error popups.
- **CPU, RAM & GPU Efficiency:** Added dynamic DSP spectrum gating, ~18 FPS ambient backdrop drift, zero-clone Desktop library view filtering & O(1) recent lookup, throttled Theme Studio live previews (`compositionLocalOf`), trimmed Coil 3 memory budgets on UI hide, and adaptive Connect accept/backoff wakeup intervals.

---

## Android v0.1.3 (2026-11-30)

### Fixed

- **Android 9–12 Startup Crash & API-Gated Rendering (Critical):** Isolated `RuntimeShader`, `RenderEffect`, `Window.setBackgroundBlurRadius`, `NsdManager.ServiceInfoCallback`, and widget `setViewLayoutWidth`/`setViewLayoutHeight` calls behind explicit `@RequiresApi` Kotlin bridge objects (replacing nullable `RuntimeShader?` locals that triggered `NoClassDefFoundError` during ART verification on Android 9–12 devices) and preserved bridge methods in R8 keep rules.
- **Android 9–11 Frosted Glass & Share Backdrop Fallback:** Added `LegacyFrostBlur` downscaled software blur and Frosted Acrylic panel fills for `SDK_INT < S` so floating navigation bars, bottom sheets, update dialogs, Full Player backdrops, and Share Studio (`Photo` / `Video` / `Poster`) cards render crisp translucent frost instead of flat see-through panels.
- **Audio Distortion & Clipping (`ReplayGain` Overdrive / Underrun Smoothing):** Disabled `ReplayGain` auto-boost by default, clamped stream loudness adjustments strictly to negative-only headroom (`-12 dB` to `0 dB`) so quiet tracks are never pushed into saturation, raised the DSP `soft_limit` saturation ceiling from `0.92` to `0.985`, and added smooth exponential decay on audio buffer underruns across `cpal` and Android `Oboe` outputs to prevent audible clicks.
- **Swipe-from-Recents Process Termination:** Marked `FerricPlaybackService` with `android:stopWithTask="true"` and ensured `onTaskRemoved` pauses playback, releases audio focus and `MediaSession`, removes the foreground notification, shuts down the playback store, and stops the service cleanly while keeping normal Home/app-switch background playback intact.

---

## v0.1.3 (2026-11-28)

### Added

- **Synchronized Connect Queue, Like & Handoff Continuity (Desktop & Android):** Mirrored like state, `Play Next`, `Add to Queue`, queue item removal, shuffled queue windows, and `Clear Up Next` actions bidirectionally over Ferric Connect, preserved live playback position and paused state across rapid speaker handoffs without audio bleed, and added version 1..=10 multi-group Reed-Solomon QR pairing support.

### Fixed

- **Ferric Connect Failover, Shuffle Parity & Desktop UI Sync:** Drained queued `SyncFrame::Goodbye` frames on relay shutdown, aligned `RELAY_PEER_TTL` (`35s`) above background heartbeat (`15s`), fixed remote shuffle/repeat mutations and unshuffled `JumpToQueueIndex` regressions, preserved paused-seek Connect snapshots, synced Desktop cards/buttons (`FerricCard`, `FerricBtn`, `FerricChipBtn`) to active Solid/Acrylic/Adaptive theme tokens, and fixed bottom-bar Copy Link clipping.

### Security & Hardening

- Scrubbed `AccountSettings`/`SubsonicCredentials` secrets on drop, enforced PE hardening flags and stripped host path references in release binaries, and separated Android APK update discovery (`android-v*` / `.apk` assets) from Desktop installers.

---

## Android v0.1.2 (2026-11-29)

### Fixed

- **Poster `Behind Subject` Force-Close (Critical):** Hardened `SubjectCutoutHelper` so ML Kit Subject Segmentation client creation, model download fallback, and mask decoding are fully guarded (a null SDK component after R8 shrinking no longer crashes the app), automatically falls back to the bundled Selfie Segmentation model, and shows a gentle `Behind Subject couldn't detect a subject in this photo` message instead of closing the app; added ML Kit/R8 keep rules and guarded the Poster editor extraction pipeline against `Throwable`.
- **Realtime Widget Clock & Desktop Handoff Progress:** The elapsed-time counter on the Liquid Glass widget is now a launcher-native `Chronometer` that ticks every second on its own (no more 3-second jumps), re-anchoring only on seek, play/pause, or track change; widget progress now advances every second while the screen is on, follows live Ferric Connect playback from Windows even while Ferric is in the background (drift-corrected anchor instead of stale raw snapshots), and skips bitmap redraws while the screen is off to save battery.

### Improved

- **HD Song Covers Without Frame Drops:** Added resolution-aware Google artwork bucketing (`w226` to `w1200`) so small list thumbnails stay light while Full Player, Home tiles, Share Studio, Poster backdrops, and exported cards request crisp `w544` to `w1200` covers.

---

## Android v0.1.1 (2026-11-29)

### Added

- **Share Card Customization & Smooth Pill-Matched Liquid Glass:** Aligned Share Card optical Liquid Glass (`Photo`, `Video`, `Poster`) in both live preview and exported PNG/MP4 renders to match the main Navigation Pill's smooth meniscus distortion without diagonal `"X"` crease lines; moved the `[outline cassette vector] FERRIC` watermark outside the card to bottom-center with a crisp Toggle (`Watermark On` / `Watermark Off`); and added `Custom BG` photo picker support (with `Use Cover` reset) across `Liquid Glass` and `Adaptive` Share Card styles.
- **Synced Lyric Video Clip Export (`MP4`) & Live Audio Preview:** Added a full-screen `Video` mode inside Share Studio exporting H.264/AAC `.mp4` clips with synced audio (`10s–60s` per-second duration slider + start verse picker), real audio clip playback during preview (`MediaPlayer` synced to the active lyric timeline), responsive full-line verse scaling in `9:16` without ellipsis truncation, automatic clean `Lyric Card` layout on `1:1 Square` (omitting playback controls so lyrics never submerge), `Custom BG` gallery backdrop, and outside outline watermark toggle.
- **Full-Screen Multi-Card Music Poster Studio & Subject Depth Layering:** Added interactive full-screen multi-card collage creation allowing 1–5 customizable Liquid Glass/AMOLED/Adaptive music cards (`Player`, `Lyrics`, `Compact` variants) with free touch drag, pinch zoom, 2-finger twist rotation, on-device ML Kit Subject Segmentation depth layering (placing selected cards naturally behind people or objects on gallery photos via `Behind Subject` / `In Front`), per-card synced/custom lyrics picker for `Lyrics` cards, `Darken` & `Blur` background sliders, layout presets, sparkles toggle, `"First 5"` shortcut, searchable song selector, and `"Create Poster"` entry points in both Share Studio and playlist/album detail screens.

- **Share Studio Liquid Glass Segmented Switcher, Photo Card Playback & Portrait Silhouette, Precision Audio Timeline Scrubber, 3D Poster Cards, Vector Overlays, Smooth Transitions & Adjustable Backdrop Framing (`0.1.1`):** Upgraded the Share Studio `Photo | Video | Poster` top bar to optical Liquid Glass (`HERO_LENS` with live animated pill slider) and added consistent directional slide+fade transitions across `Photo`, `Video`, and `Poster` modes (locking header height, isolating per-mode `LayerBackdrop` captures, deferring/offloading `MediaPlayer` setup and release to background threads, and locking all Share Studio bottom docks to a uniform `348dp` height); upgraded the Video Timeline Scrubber with an organic 64-bar SplitMix64 waveform, damped precision bracket drag, `-1s`/`+1s` steppers, and `< >` plus expandable horizontal synced-lyric cue chips aligned accurately to the selected verse start (`ShareLyricsChoreographer.evaluateAt`); auto-loaded synced track lyrics immediately upon entering Share Studio; enlarged playback progress bars, timestamps, transport icons, and added a bottom speaker volume slider across Photo, Video (`9:16` and `1:1`), and Poster `Player` cards; enabled `Player + Lyrics` in `1:1` Video and eliminated mid-slide lyric wrap jitter using invariant bold layout with GPU scale/opacity focus choreography; defaulted Poster `Behind Subject` depth layering to `Off`, added custom non-emoji vector frame effects (`Stars`, `Hearts`, `Embers`, `Bokeh`), locked Poster background cover selection across card z-order/drag operations with explicit `Use Card Cover` / `Use as BG` / `Reset` controls, and added expandable keyboard-safe Lyrics & Songs pickers with touch drag/pinch backdrop panning and `Photo Zoom`.
- **Uniform Fixed-Height Studio Equalizer Modal (`0.1.1`):** Locked the `Studio Equalizer` modal panel to a consistent responsive height across `Equalizer`, `AutoEq`, and `DSP & Mix` tabs with pinned top tab navigation and smooth directional slide transitions.

### Fixed

- **Audio Volume Consistency, Cold-Start Home Scroll, First Tab-Switch Warmup & Live Navigation Pill Backdrop (`0.1.1`):** Parsed YouTube Music `loudnessDb` and local `REPLAYGAIN_TRACK_GAIN` metadata into `ReplayGain` gain stages and cleared sticky Android AudioFocus ducking on focus regain/transient transitions so song playback stays consistent; pre-warmed AGSL Liquid Glass shaders and initialized Coil's `DiskLruCache` off-thread in `FerricApp.onCreate` to prevent cold scroll monitor contention; pre-mounted and offscreen-measured `Search`, `Library`, and `You` tabs during the launch splash so first tab switches and initial Home scrolls run smoothly without cold composition stalls; and kept live `backdropState` capture active across tab transitions so the floating Navigation Pill refracts incoming tabs instantaneously without old-tab carryover.
- **Full-Player Top Bar Liquid Glass Backdrop, Poster Tool Dock & Export Stability:** Fixed `AuroraBackdrop`'s downscaled offscreen layer culling bug so the `Audio | Video` pill and Theme Palette button keep crisp translucent optical Liquid Glass in Lyrics and Video modes instead of turning black; wrapped `ShareCollageEditor` tool tab contents inside a proper `Column` container to eliminate control overlap; and prevented `Canvas: trying to use a recycled bitmap` crashes during Poster/Card export and preview by isolating offscreen Coil fetches and removing premature `.recycle()` calls on shared/Compose bitmaps.
- **Search Playback Queue & Personalized Radio Sequencing:** Playing a track from online or device search now plays only the selected song and automatically builds Up Next via personalized Radio + User Taste recommendations instead of queueing unrelated search results; upgraded `FerricController` recommendation scoring with persisted `play_history` + session play counts, locale-cohesive personal habit bridge seeding for single-track playback, recent-track cooldowns, and local-song Radio auto-extension parity across Android and Desktop.

---

## Android v0.1.0 (Initial Android Release) (2026-11-28)

### Added

- **Overhanging Optical Convex Magnifier Pill & Reconfigurable Glass Widgets:** Added an optical 3D convex magnifying lens bottom navigation pill with balanced edge-to-center crystal refraction and prism dispersion, plus `FerricWidgetConfigActivity` (`android:configure`, reconfigurable) supporting `Glass`, `Clear glass`, `Dark`, `Light`, `Cover colour`, dynamic "From the cover" accent extraction across chromatic and monochrome artwork, refined cassette fallback cover rendering, persistent last-played track display after stop or app close, spacious evenly distributed transport controls paired with true Small/Medium/Large cover, typography, and control sizing, and an amber dual-tone flame streak badge pill.
- **Standalone About Sheet & Theme-Synced Startup Update Popup:** Separated `About` from `Settings` into a dedicated Liquid Glass sheet with Android-scoped GitHub release checks, `Notify on app launch` toggle, `Raflyf/Ferric` & `livelydesk.vercel.app/ferric` links, changelog/issue shortcuts, creator support links, a compact `You` hub, and an in-window theme-synced startup update dialog (`FerricUpdateDialogOverlay`) with per-version skip persistence.

### Fixed & Hardening

- **Rich `MediaStyle` Notification, Service Lifecycle & Player Polish:** Bound `MediaSession` directly in `FerricPlaybackService`, eliminated `ForegroundServiceDidNotStartInTimeException` races and bare non-MediaStyle overwrites, added shared `fullPlayerBackdrop` capture, fixed Warm Cream Light contrast and `ShareCardSheet` storage permissions on Android 9, stripped debug/verbose logging in R8 release builds, and enforced release keystore checks in CI.
- **60 FPS Playback, Smooth 720p/1080p Video Sync, Responsive EQ Sliders & Full-Surface Optical Liquid Glass:** Replaced dual-layer downsampled backdrop blurring with a single-pass padded `RenderEffect` optical chain (`ColorMatrixColorFilter` saturation -> 1:1 `BlurEffect` -> full-surface AGSL convex lens refraction + smooth square/sheet diagonal normals + symmetrical prism dispersion + specular rim) matched to convex crystal optics across the Navigation Pill, sliding magnifier bubble, compact orb, Mini-Player, Snackbar, Bottom Sheets, dialogs, and Full Player chrome without partial transparency flicker; added bounded 2 MiB ranged HTTP video streaming (`ChunkedVideoDataSource`) and micro-rate clock steering to eliminate 720p/1080p CDN throttling and keyframe re-seek stutters; added precomputed zero-allocation `EqCurveMath` evaluation and conflict-free immediate vertical fader tracking in `EqualizerSheet`; eliminated `FerricPlaybackService.onStartCommand` self-retrigger loops; isolated `MiniProgressBar` GPU transforms and `0.25x` static `AuroraBackdrop` caching; bounded `sample_library_pool_bounded` and avoided redundant string/telemetry atomic reads in Rust; and aligned simultaneous non-bouncing `FERRIC_MOTION_MS` tab transitions.

---

## v0.1.2 (2026-11-27)

### Added

- **Two-Way Cloud Account Playlist & Like Sync (Spotify & YouTube Music):** Creating playlists (`+ Create`, `Save Playlist`, `Save Queue`, Track Menu `+ Create`), adding or removing tracks, renaming or deleting playlists, deduplicating Spotify playlists, and toggling Liked Songs now synchronize automatically back to your signed-in Spotify or YouTube Music account so changes persist across sign-outs, uninstalls, and other devices. Existing local playlists can also be pushed to your signed-in account with one click via **Sync to Account**.
- **WASAPI Audio Output Device Selector + Live Hot-Switch:** Choose `System Default` or switch live between headphones, speakers, USB DACs, and Bluetooth outputs inside **Settings > Playback** (`Refresh`, cycle button, and device chips) without restarting playback or losing song position, with automatic fallback to `System Default` if a device is disconnected.
- **Discord Rich Presence Listen Button:** Added an optional **Show Listen Button** toggle inside **Settings > Integrations** (enabled by default, automatically omitted under **Hide Track Details**) that attaches a `Listen on Spotify` or `Listen on YouTube Music` link button verified against a strict HTTPS allowlist.
- **Right Sidebar Queue Tools & Clickable Bottom-Bar Artist:** Save the active song and upcoming queue straight to a playlist (`Save Queue`) or copy the queue tracklist (`Copy Queue`), and click the artist name in the bottom player bar to open the artist detail page or search.
- **Playlist Detail Sort, Deduplicate & Filtered Playback:** Playlist Detail **Play**, **Shuffle**, and **+ Queue** now follow active text filtering and sort order, alongside dedicated **Sort** (`Original`, `Title`, `Artist`, `Duration`) and O(N) **Deduplicate** controls.
- **Expanded Powerbar (`Ctrl+P`) & Shortcut Documentation:** Added `Copy Song Link`, `Copy Playlist Link`, `Save Queue`, and `About & Updates` quick actions plus `Ctrl+Shift+C` shortcut documentation in **Settings > Storage**.

### Improved

- **Workspace-Wide Zero-Allocation Search, Filter & Sort:** Added a shared `ferric_core::text` module (`find_ascii_icase`, `contains_ascii_icase`, `starts_with_ascii_icase`, `ends_with_ascii_icase`, `cmp_ascii_icase`) and replaced temporary `.to_ascii_lowercase()` heap allocations across library filters, instant search, playlist/album/artist sorting, AutoEq lookup, lyrics scoring, Spotify/YouTube parsers, updater host checks, and WASAPI device sorting, paired with O(1) `HashMap` lookup for `Recent` sorting.
- **Debounced Session State Persistence & Flush Guarantees:** Coalesced rapid volume slider, wheel, mute, shuffle, and repeat writes into a 400 ms debounce window while guaranteeing immediate SQLite flush on minimize, hide-to-tray, updater launch, tray quit, and app exit (`Drop`).
- **Paused Fullscreen Lyrics Idle CPU/GPU Reduction:** Stopped 60 FPS hover redraws on paused ambient backdrops, flattened the visualizer once when pausing, and skipped redundant seek slider/lyrics UI updates when paused with unchanged timestamps.

---

## v0.1.1 (2026-11-27)

### Added

- **Settings > About Tab:** Dedicated About page displaying Ferric's version, SHA-256 verified Software Updates controls (`Check for Updates`, startup auto-check toggle, release notes), project links (LivelyDesk website, GitHub, Changelog, Issues, MIT License), optional support links (Buy Me a Coffee, Saweria), engine/privacy summary, and one-click `Copy System Info`.
- **Unified Spotify Sign-In:** Consolidated Spotify integration in `Settings > Accounts` into a single **Spotify Account (Free & Premium)** sign-in card and unified `Spotify` playlist filter, removing the redundant Premium-only OAuth card.

### Improved

- **Sub-100 MB Memory Architecture:** Re-architected artwork caching, GPU texture lifecycles, SQLite memory limits, and shared HTTP/TLS connection pools so Ferric stays under 100 MB Private Working Set across idle, active streaming playback, Fullscreen Lyrics, and system tray residency.
- **Zero Per-Track RAM Growth:** Eliminated memory creep across song transitions (both while open and minimized to the system tray) by clearing hidden cover textures, trimming swapchain buffers when hidden, and compacting Makepad font/glyph caches cleanly.
- **Home, Quick Picks & Recommended Stations Refresh:** Replaced static ordering with weighted multi-locale rotation and recent-impression exclusion so clicking Refresh deals genuinely fresh songs, albums, and radio stations.
- **Rust Hot-Path & Allocation Audit:** Eliminated per-frame heap allocations in track list rendering, audio decoding, locale detection, and radio filtering; streamed Subsonic responses without intermediate JSON DOM trees; and enabled stricter workspace Clippy performance lints.

### Fixed

- Fixed SMTC cover staging reading full artwork files into UI-thread memory and added exponential backoff on systems where Windows SMTC activation is unavailable.
- Fixed Discord Rich Presence timestamp boundary jitter that caused redundant IPC roundtrips, skipped snapshot building when RPC is disabled, and bounded the background IPC channel.
- Fixed concurrent WebView2 script execution during Spotify login, removed excess CDP network traffic, and added session/command deadlines so closed login windows never lock future sign-in attempts.
- Fixed docked Video Clip command bursts during resize/morph animations by coalescing geometry and playback sync updates, and cleared stale window handles on early close.
- Fixed taskbar thumbnail icon handle cleanup via RAII `Drop` and eliminated unnecessary UTF-16 heap allocations in Win32 window and tray hooks.
- Fixed MSI uninstall/upgrade auto-closing running or tray-minimized Ferric instances cleanly (`WM_ENDSESSION` handling + pre-`InstallValidate` process-tree termination), expanded full uninstall cleanup to remove custom install paths and temporary browser profiles (`%TEMP%\ferric-spotify-browser-*`), and updated the installer banner art to reflect `AMOLED + Native Acrylic`.
- Fixed initial desktop window placement on first launch so Ferric opens centered inside the active monitor's usable work area (with DPI-aware clamping above the taskbar) instead of cascading downward from `CW_USEDEFAULT`.

---

## v0.1.0 (2026-11-27)

### Added

- **Native Rust Desktop Shell:** Frameless DirectX 11 desktop interface with collapsible Library and Queue/Lyrics sidebars, live inline search, command palette (`Ctrl+K`), keyboard shortcuts, mouse-wheel volume, and a centered bottom player bar with one-click Playback Speed (`0.75x`–`1.5x`) and Codec badges.
- **Windows 11 Acrylic & Theme Studio:** Four built-in themes (`AMOLED Black` default, `Native Acrylic`, `Obsidian Studio`, `Warm Cream Light`), customizable Acrylic opacity and glass tint with a GPU HSV color picker, Adaptive Artwork Accent and Adaptive Acrylic Tint with WCAG AA contrast, and `.ferric-theme.json` import/export.
- **Pure-Rust Dual-Deck Audio Engine:** Plays local lossless and compressed formats (`FLAC`, `MP3`, `AAC`/`M4A`, `ALAC`, `Ogg Vorbis`, `Opus`, `WAV`, `AIFF`) alongside online streams with gapless album playback, auto-crossfade (`0–12 s`, Bass-Swap Automix, S-Curve Velvet, Equal-Power), ReplayGain, Mono downmix, Sleep Timer, and a 10-band parametric EQ with 24 built-in AutoEq profiles and Equalizer APO `.txt` import/export.
- **Synced Lyrics, Fullscreen Lyrics & Video Clips:** Four-stage synced lyrics waterfall (`.lrc` sidecar, embedded tags, `LRCLIB`, `Lyrics.ovh`) with timing offset controls, Fullscreen Lyrics ambient aurora stage, docked HD music video clip morph, and zero-bloat OS fallback typography for Japanese, Korean, Chinese, and Thai scripts.
- **Unified Library, Discovery & Integrations:** YouTube Music Home, Search, Smart Radio Queue, and Recommended Stations; optional Google, Spotify (Web & OAuth PKCE), and OpenSubsonic/Navidrome sync; public playlist URL and `.m3u`/`.csv` import/export; native Discord Rich Presence; and Ferric Connect LAN QR discovery.
- **Native Windows 11 Experience:** Full Windows SMTC integration (cover thumbnails, live timeline position, seek support for Quick Settings and third-party overlays), taskbar thumbnail media buttons (`Previous` / `Play-Pause` / `Next`), device-theme-aware dark/light system tray menu, built-in SHA-256 verified auto-updater, and clean root-level per-user MSI uninstallation.

### Security

- **Encrypted Local Credentials:** Tokens, cookies, and server passwords are encrypted at rest with Windows DPAPI (`CryptProtectData`), zeroized in memory on sign-out, and backed by SQLite `PRAGMA secure_delete = ON`.
- **Hardened Release Builds & Sandboxing:** Compiled with LTO, Control Flow Guard (`/GUARD:CF`), CET shadow-stack compatibility (`/CETCOMPAT`), strict System32 DLL search policy (`/DEPENDENTLOADFLAG:0x800`), reproducible builds (`/BREPRO`), strict WebView2 sandboxing and URL allowlists, SSRF protection, and TOCTOU-safe SHA-256 installer verification.

### Fixed

- Fixed Windows 11 Acrylic background flashes across startup, focus changes, and taskbar restore, and removed ghost DWM caption buttons under frameless Acrylic mode.
- Fixed Warm Cream Light bottom bar contrast, clipped Settings labels, active multi-line lyric highlighting, blocky thumbnail downscaling, and right-clicking the system tray raising the main window.
- Fixed `Repeat One` manual skip handling, mouse-wheel volume persistence, SMTC timeline sync for third-party overlays, and signed-in YouTube Music stream fallbacks.
