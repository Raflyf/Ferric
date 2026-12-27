# Changelog

All notable changes to Ferric are documented in this file.

---

## v0.1.5 (2026-12-26)

Unified Windows Desktop and Android release permanently resolving YouTube `HTTP 403` audio chunk rejections across devices, adding Ferric Year in Sound (Wrapped-style Annual Recap) with cross-device Connect history sync & portable backup, adding GPU/Canvas Seasonal Ambient Effects, and hardening cloud sync, Connect handoffs, Android AudioFocus, ExoPlayer MV recovery, and Desktop session/cache edge cases.

### Added

- **Ferric Year in Sound — Annual Recap & Cross-Device History Sync (Desktop & Android):** Added a full Spotify Wrapped-style annual listening recap engine (`ferric-core::recap`) powered by qualified `play_history` (`>= 30s` / `>= 50%` on both Desktop and Android): total minutes & days listened with year-over-year comparison, interactive Top Song Quiz, Top 5/10 Songs with one-click *"Save YYYY Top Songs"* playlist creation (materializing synced/restored tracks cleanly), Top 5 Artists with loyalty streaks and 12-month Top Artist Sprint chart, Top 5 Albums, Monthly Pulse, Peak Hour, Weekday vs. Weekend split, Listening Persona, 3 Sound Eras/Chapters, Wrapped Club, Replay vs. Discovery %, Longest/Current Streaks, Biggest Listening Day, Desktop vs. Android Device Mix, and 1080x1920 shareable PNG Recap Poster export on Android.
- **Supabase Cloud Recap Sync, Automatic Guest-to-Account Migration, Connect P2P & Portable Backup:** Added fail-closed Supabase Cloud `play_history` sync (`supabase/migrations/20261227_ferric_play_history.sql`, `supabase/functions/ferric-recap-sync/index.ts`, `ferric-providers::cloud_sync`, and `docs/SUPABASE_CLOUD_SYNC.md`) covering **Spotify**, **YouTube Music**, AND **anonymous Guest** users (zero secret keys in client binaries; RLS-locked tables; verified account & 256-bit CSPRNG Guest vault HMAC tokens; incremental keyset push/pull with automatic local + cloud `guest -> spotify:<id> / ytm:<id>` migration on login), alongside trusted E2EE Ferric Connect P2P delta sync (`HistorySyncRequest` / `HistorySyncBatch`) and portable `.ferric-history.json` Export/Import backup and restore on both platforms.
- **Seasonal Ambient Background Effects (Desktop & Android):** Added 7 high-craft animated ambient particle effects (`Snowfall`, `Sakura Petals`, `Autumn Maple`, `Shooting Stars`, `Fireflies`, `Gentle Rain`, `Soft Bokeh`) running at native display VSync (`NextFrame` 60/120/144 Hz on Desktop; full 60/90/120 Hz `withFrameNanos` on Android with clean half-rate Power Saver pacing) with calm, airy density, automatic calendar-month seasonal switching (`Auto (Season)`), progressive interactive UI ledge accumulation that grows visibly thicker over time (sculpted snowdrifts, 2-tier sakura petal cushions & autumn maple drifts, swelling rain droplets with live splash bounces, stardust shimmer, perched fireflies, and bokeh pearls across Desktop bottom bar, search pill, sidebars, and Fullscreen cover art, plus Android floating mini-player, navigation pill, Home recent pill, Search pill, Full Player mode pill & artwork card, and Theme Studio preview, with cursor hover / tap & rub sprite scatter), and live `Intensity` & `Speed` controls preserved across theme presets and `.ferric-theme.json`. Desktop runs a pure zero-texture GPU SDF shader (`FerricSeasonalOverlay`) that drops to 0% GPU when `Off`, minimized/tray, or playing Music Video; Android blits pre-baked high-DPI procedural sprites via zero-allocation `Canvas` outside `ferricBackdropSource` (zero Liquid Glass `RenderEffect` FBO invalidation).

### Fixed & Improved

- **Permanent YouTube `HTTP 403` Stream Fix & Made-for-Kids Fallback (Desktop & Android):** Switched primary InnerTube playback resolution to `VISIONOS 0.1` (eliminating YouTube's `spc=` + `fexp=52227522` PO-token 1 MiB 403 gate even for devices with previously persisted `visitorData`), added lightweight `/youtubei/v1/visitor_id` guest bootstrapping, added `spc` + `fexp=52227522` taint detection and automatic download-time HTTP 403 `visitorData`/client rotation (`VISIONOS 0.1` <-> `VISIONOS 1.02`) with sibling range-worker fast-abort, added `ANDROID_KIDS 7.36.1` fallback for Made-for-Kids tracks, propagated exact per-stream client `User-Agent` to Android `ChunkedVideoDataSource` with progressive MP4 fallback for audio/video streams, added IPv4 transport retry on player requests, and stopped transient network errors from poisoning signed-in VisionOS auth mode for 10 minutes.
- **Audio Engine, Headset Disconnect & Playback Continuity:** Added an Android Oboe route-change grace window (fixed monotonic non-zero timestamp on first unplug) + `AudioDeviceCallback.onAudioDevicesRemoved` external-sink check and synchronous `Pause`/`Stop` recovery cancellation so unplugging headphones, Bluetooth earbuds, or USB DACs pauses cleanly without briefly playing on the phone speaker; fixed `poll_recovery_inner`, `switch_output_device` (never storing orphaned streams when `play()` fails), `AudioEngine::send()` stream-wake checks, backward-seek crossfade Deck B re-preload stalls, and `0 Hz` header validation; guarded Play/Pause/Space/Tray/SMTC/Seek commands while an online track is resolving so stale Deck A audio never resumes or seeks mid-buffer; and bumped `prefetch_gen` + re-queued Deck B when changing Audio Quality.
- **Cloud Sync, Imported Playlists, Offline Downloads & Subsonic Cache Safety:** Preserved `Imported ...` public Spotify/YouTube playlists during Desktop guest startup and account logout (`db.rs` + Desktop in-memory filters); guarded Spotify pagination (`fetchLibraryTracks`, `libraryV3`, `fetchPlaylist`, REST album artwork & 500-playlist cap) and YouTube Music library sync (`liked_complete`/`playlists_complete`, empty-playlist protection, raised playlist cap from 8 to 50) against destructive local pruning on partial/transient failures; deduplicated concurrent offline downloads and pruned orphaned `.part` files; validated Subsonic stream headers against XML/JSON error bodies and fixed `.part` cleanup + cross-extension cache lookups; hardened SQLite theme sanitization, `paired_devices` key migration, RFC 4180 CSV quotes, M3U `#EXTINF` metadata isolation, and Android cached lyrics pollution checks.
- **Ferric Connect LAN TOFU & Shuffled Handoff Preservation:** Fixed LAN `PairApproval` preserving real peer device names/kinds, absorbing duplicate `recent_pair_confirms` LAN retries cleanly without spurious re-link prompts, and preferring discovered listening ports over inbound ephemeral ports when promoting `TrustedPair` TCP; added atomic `handoff_gen` verification and immediate Connect play-state sync across local starts, seeks, queue reordering, and Desktop keyboard shortcuts; added `PlayQueue::set_tracks_preserving_order` and exact-slot duplicate jumping; and fixed Android `ConnectNsdHelper` registration-failure poisoning, `DiscoveryListener` leaks, and bounded API 34 `ServiceInfoCallback` lifecycles.
- **Ferric Connect Exact-Version Track Parity, 1080p Music Video Default & Silent Spotify Token Refresh:** Fixed linked Desktop <-> Android playback resolving different song versions (e.g. remix/live/MV vs. studio original) by propagating `youtube_video_id` in `SessionState` and `QueueFull` change detection, honoring the sending device's resolved `youtube_video_id` inside `hydrate_connect_tracks` on both platforms (healing stale mismatched cached IDs), and replacing blind search-hit #1 matching with `select_best_matching_video_id` (scoring exact title, artist, studio `duration_ms` proximity, and penalizing unrequested remix/live/cover/sped-up/slowed/MV variants). Fixed Android Music Video defaulting to index `0` (`360p`) by selecting `1080p` (or highest available tier) by default with sticky resolution preference, set `VideoQuality::Auto` target height to `1080p`, and classified cinema-aspect `1920x800` MVs as `1080p`. Added automatic silent offscreen WebView2 Spotify 1-hour token refresh on Windows Desktop (`refresh_spotify_token_silently` using the persisted 1-year `sp_dc` cookie) and upgraded Android `SilentSpotifyRefresher` + `SPOTIFY_TOKEN_HOOK_JS` (Desktop Chrome UA, viewport layout, Bearer header + SSR `<script id="session">` extraction, `sp_dc` re-seeding, and 25s timeout) so Spotify sessions renew seamlessly without repeated sign-in prompts.
- **Windows Desktop Shell, Login, Video, SMTC, Discord RPC & MSI Polish:** Changed the right-sidebar Lyrics footer button (`Copy Lyrics` -> `Full Lyrics`) to launch Fullscreen Lyrics directly, and replaced the bottom-bar codec badge click (`OPUS 150k` etc.) with a dedicated Audio Quality picker popup (`Low`/`Normal`/`High`/`Best`) that immediately re-resolves active online tracks at the exact playback position; re-added the System Tray icon automatically on Explorer restarts (`TaskbarCreated`); fixed WebView2 Spotify fallback login (synchronous polling, timer-only timeout ticks, spawn-error callbacks, graceful Chrome/Edge exit before kill, startup sweep of orphaned `*.removing.*` profile dirs); surfaced missing WebView2 runtime errors cleanly on the Desktop Video stage with 2-hour video URL TTL; fixed Discord RPC `OP_PING` frame desync and added non-blocking named-pipe timeouts; switched SMTC cover URIs to RFC 8089 percent-encoded `file:///` alternating slots for usernames with spaces/special characters; preserved custom `INSTALLFOLDER` paths on MSI upgrades via `RegistrySearch`; stopped persisting ephemeral `stream_cache` paths into SQLite `tracks.file_path`; and fixed EQ preamp preset state and empty Connect QR rendering.
- **Android ExoPlayer MV, Share Studio, Widgets, AudioFocus & FGS Lifecycle Hardening:** Added `onPlayerError` auto-retry + Retry overlay, `STATE_ENDED` loop/seek recovery, and `ON_STOP` decode gating to `DockedVideoStage`, plus HTTP 200/416 handling and per-stream UA support in `ChunkedVideoDataSource`; prevented cold empty-queue widget taps from stranding FGS notifications and guarded concurrent widget `startId` demotion; preserved online-buffering sessions on system Back and moved large SAF exports out of `rememberSaveable` to prevent `TransactionTooLargeException`; hardened `ShareVideoRenderer` `MediaMuxer` synchronization, WAV frame alignment, zero-audio latch handling, timestamped share outputs, and Share Studio bitmap lifecycle; fixed `FerricWidgetConfigActivity` overwriting saved playback position, `FerricWidgetUpdater` Chronometer synchronization/1h+ formatting, `SilentSpotifyRefresher` concurrent-401 backoff ordering, `WebLoginActivity` WebView detach before destroy, EQ fader touch alignment, Queue seekbar track keying, and `UpdateDialogThemeTest` instrumentation compilation.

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
