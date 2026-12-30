//! Headless playback, queue, library, settings, and persistence orchestrator shared by Ferric mobile frontends.

pub mod accounts;
pub mod connect;
pub mod events;
pub mod home;
pub mod library;
pub mod media_tools;
pub mod offline;
pub mod social;
pub mod types;

use crate::accounts::{active_spotify_token, active_ytm_session};
use crate::events::ControllerEventSink;
use crate::types::{HomeSnapshot, LyricsSnapshot};
use ferric_audio::engine::{AudioEngine, EngineCommand, TelemetrySnapshot};
use ferric_core::db::LibraryDb;
use ferric_core::eq::EqConfig;
use ferric_core::models::{
    AccountSettings, AudioQuality, ListeningStatsSummary, PlaybackDspSettings, Playlist,
    RepeatMode, SessionResumeState, Track, TrackSource, qualifies_as_play,
};
use ferric_core::queue::PlayQueue;
use ferric_core::recap::AnnualRecap;
use ferric_core::theme::ThemeConfig;
use ferric_providers::spotify_web::{SpotifyWebSyncError, fetch_spotify_radio_for_track};
use ferric_providers::subsonic::{SubsonicCredentials, download_and_cache_subsonic_stream};
use ferric_providers::ytmusic::{
    MusicLocale, RecommendedStation, detect_track_locale, fetch_radio_up_next_for_track,
    is_low_quality_radio_candidate, is_same_song_variant, is_unplayable_stream_error,
    normalize_core_title, primary_artist_key, resolve_alternate_video_id_for_track,
    resolve_and_cache_audio_stream_with_quality, resolve_best_video_id_for_track_with_duration,
};

const UP_NEXT_EMIT_LIMIT: usize = 250;
use std::collections::{HashMap, HashSet, VecDeque};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, Weak};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum ControllerError {
    #[error("core error: {0}")]
    Core(#[from] ferric_core::CoreError),
    #[error("audio error: {0}")]
    Audio(#[from] ferric_audio::AudioError),
    #[error("provider error: {0}")]
    Provider(#[from] ferric_providers::ProviderError),
    #[error("i/o error: {0}")]
    Io(#[from] std::io::Error),
    #[error("controller state error: {0}")]
    State(String),
}

pub type ControllerResult<T> = Result<T, ControllerError>;

#[derive(Debug, Clone)]
pub struct ControllerConfig {
    pub data_dir: PathBuf,
    pub cache_dir: PathBuf,
    pub device_id: String,
    pub device_name: String,
    pub device_kind: ferric_sync::DeviceKind,
    pub enable_connect: bool,
    pub headless_audio: bool,
}

pub(crate) const QUEUE_HISTORY_EMIT_LIMIT: usize = 50;

#[derive(Debug, Clone)]
pub(crate) struct ActivePlayTracker {
    pub(crate) track: Track,
    pub(crate) duration_ms: u64,
    pub(crate) wall_listened_ms: u64,
    pub(crate) content_listened_ms: u64,
    pub(crate) credited_wall_ms: u64,
    pub(crate) db_history_row_id: Option<i64>,
    pub(crate) logged: bool,
}

impl ActivePlayTracker {
    pub(crate) fn new(track: Track) -> Self {
        let duration_ms = track.duration_ms;
        Self {
            track,
            duration_ms,
            wall_listened_ms: 0,
            content_listened_ms: 0,
            credited_wall_ms: 0,
            db_history_row_id: None,
            logged: false,
        }
    }
}

struct ControllerState {
    db: LibraryDb,
    queue: PlayQueue,
    queue_context: String,
    theme: ThemeConfig,
    eq: EqConfig,
    dsp: PlaybackDspSettings,
    session: SessionResumeState,
    accounts: AccountSettings,
    last_finished_seq: u64,
    last_load_ok_seq: u64,
    last_load_error_seq: u64,
    last_seek_error_seq: u64,
    awaiting_local_load: bool,
    was_playing_last_tick: bool,
    play_tracker: Option<ActivePlayTracker>,
    resolve_gen: u64,
    resolving_online_gen: Option<u64>,
    handoff_gen: u64,
    connect_enabled: bool,
    pending_advance_after_extend: bool,
    home_cache: HomeSnapshot,
    stations_cache: Vec<RecommendedStation>,
    home_continuation: Option<String>,
    home_excluded_tracks: HashSet<String>,
    home_excluded_track_fifo: VecDeque<String>,
    home_excluded_cards: HashSet<String>,
    home_excluded_card_fifo: VecDeque<String>,
    home_excluded_artists: HashSet<String>,
    home_excluded_artist_fifo: VecDeque<String>,
    genre_browse_epochs: HashMap<String, usize>,
    genre_excluded_tracks: HashMap<String, VecDeque<String>>,
    station_rotation_epoch: usize,
    home_more_cycle: usize,
    is_loading_more_home: bool,
    home_gen: u64,
    search_gen: u64,
    detail_gen: u64,
    prefetch_gen: u64,
    extend_queue_gen: u64,
    is_extending_queue: bool,
    spotify_auth_gen: u64,
    ytm_auth_gen: u64,
    subsonic_auth_gen: u64,
    lyrics_gen: u64,
    video_gen: u64,
    lyrics_offset_ms: i64,
    lyrics_cache: LyricsSnapshot,
    pending_handoff_seek_ms: Option<u64>,
    paused_while_resolving: bool,
    last_emitted_idle: bool,
    sleep_timer_end: Option<Instant>,
    last_tick_at: Option<Instant>,
    connect_sync_ticks: u8,
    active_offline_downloads: HashSet<String>,
    pending_spotify_push_ids: Vec<String>,
    pending_spotify_unfollow_ids: Vec<String>,
    pending_spotify_retry_counts: HashMap<String, u8>,
    in_flight_playlist_pushes: HashSet<String>,
    recently_deleted_spotify_pl_ids: HashMap<String, Instant>,
    recently_created_spotify_pl_ids: HashMap<String, Instant>,
    device_tag: String,
    last_history_sync_at: HashMap<String, Instant>,
    history_sync_pages: HashMap<String, u32>,
    history_sync_last_since: HashMap<String, i64>,
    cloud_sync_session: Option<ferric_providers::cloud_sync::CloudSyncSession>,
    last_cloud_sync_at: Option<Instant>,
}

struct MonitorSync {
    wake_lock: Mutex<bool>,
    wake_cv: Condvar,
    shutdown_flag: AtomicBool,
}

pub(crate) struct ResolvedStreamSpec {
    pub path: PathBuf,
    pub video_id: Option<String>,
    pub codec: String,
    pub bitrate_kbps: u32,
    pub duration_ms: u64,
    pub replay_gain_db: i32,
}

/// Thread-safe headless Ferric controller owning SQLite persistence, PlayQueue, lazy `AudioEngine`,
/// Deck B pre-queuing, online stream cache resolution, Zero-Pairing Connect, and qualified `play_history` logging.
pub struct FerricController {
    cfg: ControllerConfig,
    sink: Arc<dyn ControllerEventSink>,
    state: Mutex<ControllerState>,
    audio: Mutex<Option<AudioEngine>>,
    audio_init_lock: Mutex<()>,
    connect: Mutex<Option<Arc<ferric_sync::ConnectEngine>>>,
    monitor_sync: Arc<MonitorSync>,
    monitor_handle: Mutex<Option<thread::JoinHandle<()>>>,
    update_download_cancel: Mutex<Option<Arc<AtomicBool>>>,
    spectrum_enabled: AtomicBool,
    cloud_sync_in_flight: AtomicBool,
    spotify_sync_state: Mutex<(bool, bool)>,
    ytm_sync_state: Mutex<(bool, bool)>,
    last_social_401_unix: std::sync::atomic::AtomicU64,
    social_presence_state: Mutex<(bool, Option<SocialPresencePending>)>,
}

pub(crate) enum SocialPresencePending {
    Track {
        track: Box<Track>,
        is_playing: bool,
        position_ms: u64,
    },
    Idle {
        online: bool,
        explicit_pause: bool,
    },
}

struct MonitorTrackChange {
    next_track: Option<Track>,
    display_track: Option<Track>,
    up_next: Vec<Track>,
    auto_transitioned: bool,
    gen_id: u64,
}

pub(crate) fn sample_library_pool_bounded(
    db: &LibraryDb,
    recent_ids: &[String],
    target_cap: usize,
) -> Vec<Track> {
    let mut lib = db.list_liked_tracks_bounded(target_cap).unwrap_or_default();
    let reserve_hint = target_cap.max(lib.len().saturating_add(recent_ids.len()));
    lib.reserve(reserve_hint.saturating_sub(lib.len()));
    let mut seen_lib: HashSet<String> = HashSet::with_capacity(reserve_hint.max(64));
    for t in &lib {
        seen_lib.insert(t.id.clone());
    }
    for t in db.list_recent_tracks_by_ids(recent_ids).unwrap_or_default() {
        if seen_lib.insert(t.id.clone()) {
            lib.push(t);
        }
    }
    if lib.len() < target_cap {
        let local_limit = target_cap
            .saturating_sub(lib.len())
            .saturating_add(seen_lib.len());
        for t in db
            .list_local_tracks_bounded(local_limit)
            .unwrap_or_default()
        {
            if seen_lib.insert(t.id.clone()) {
                lib.push(t);
            }
            if lib.len() >= target_cap {
                break;
            }
        }
    }
    lib
}

fn unix_now_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

fn is_ephemeral_stream_cache_path(path: &std::path::Path) -> bool {
    path.components().any(|c| {
        matches!(
            c,
            std::path::Component::Normal(s) if s.eq_ignore_ascii_case("stream_cache")
        )
    })
}

fn is_playable_local_path(path: &std::path::Path) -> bool {
    if let Some(raw) = path.to_str()
        && raw.starts_with("content://")
    {
        return true;
    }
    path.is_file()
}

fn is_playable_track_path(track: &Track, path: &std::path::Path, quality: AudioQuality) -> bool {
    if !is_playable_local_path(path) {
        return false;
    }
    if !is_ephemeral_stream_cache_path(path) || track.source == TrackSource::Subsonic {
        return true;
    }
    let Some(vid) = track
        .youtube_video_id
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .or_else(|| track.id.strip_prefix("yt:video:").filter(|s| !s.is_empty()))
    else {
        return false;
    };
    let expected_stem = format!("{vid}_{}", quality.cache_suffix());
    path.file_stem()
        .and_then(|s| s.to_str())
        .is_some_and(|stem| stem == expected_stem)
}

fn same_album_consecutive(current: &Track, next: &Track) -> bool {
    let a = current.album.trim();
    let b = next.album.trim();
    !a.is_empty() && a.eq_ignore_ascii_case(b) && current.artist.eq_ignore_ascii_case(&next.artist)
}

fn should_auto_extend_queue(
    queue_len: usize,
    queue_context: &str,
    repeat: RepeatMode,
    upcoming_len: usize,
    max_upcoming: usize,
    cur: Option<&Track>,
) -> bool {
    if upcoming_len >= max_upcoming || repeat == RepeatMode::All || repeat == RepeatMode::One {
        return false;
    }
    let is_radio_or_single =
        queue_len <= 1 || queue_context.ends_with("Radio") || queue_context.ends_with("radio");
    is_radio_or_single
        || cur.is_some_and(|t| t.source != TrackSource::Local || t.youtube_video_id.is_some())
}

impl FerricController {
    /// Construct a new controller without starting `AudioEngine` (lazy audio start for Android 12+).
    pub fn new(
        cfg: ControllerConfig,
        sink: Arc<dyn ControllerEventSink>,
    ) -> ControllerResult<Arc<Self>> {
        std::fs::create_dir_all(&cfg.data_dir)?;
        std::fs::create_dir_all(&cfg.cache_dir)?;
        ferric_core::set_app_data_dir_override(cfg.data_dir.clone());

        let db = LibraryDb::open_in_dir(&cfg.data_dir)?;
        let theme = db.load_theme()?;
        let eq = db.load_eq()?;
        let dsp = db.load_playback_dsp()?;
        let session = db.load_session_state()?;
        let accounts = db.load_accounts()?;
        let connect_enabled = db.load_connect_enabled().unwrap_or(true);

        let mut queue = PlayQueue::new();
        queue.shuffle = session.shuffle;
        queue.repeat = session.repeat;
        let device_tag = match cfg.device_kind {
            ferric_sync::DeviceKind::Phone => format!("android:{}", cfg.device_id),
            _ => format!("desktop:{}", cfg.device_id),
        };

        let ctrl = Arc::new(Self {
            cfg,
            sink,
            state: Mutex::new(ControllerState {
                db,
                queue,
                queue_context: String::new(),
                theme,
                eq,
                dsp,
                session,
                accounts,
                last_finished_seq: 0,
                last_load_ok_seq: 0,
                last_load_error_seq: 0,
                last_seek_error_seq: 0,
                awaiting_local_load: false,
                was_playing_last_tick: false,
                play_tracker: None,
                resolve_gen: 0,
                resolving_online_gen: None,
                handoff_gen: 0,
                connect_enabled,
                pending_advance_after_extend: false,
                home_cache: HomeSnapshot::default(),
                stations_cache: Vec::new(),
                home_continuation: None,
                home_excluded_tracks: HashSet::new(),
                home_excluded_track_fifo: VecDeque::new(),
                home_excluded_cards: HashSet::new(),
                home_excluded_card_fifo: VecDeque::new(),
                home_excluded_artists: HashSet::new(),
                home_excluded_artist_fifo: VecDeque::new(),
                genre_browse_epochs: HashMap::new(),
                genre_excluded_tracks: HashMap::new(),
                station_rotation_epoch: 0,
                home_more_cycle: 0,
                is_loading_more_home: false,
                home_gen: 0,
                search_gen: 0,
                detail_gen: 0,
                prefetch_gen: 0,
                extend_queue_gen: 0,
                is_extending_queue: false,
                spotify_auth_gen: 0,
                ytm_auth_gen: 0,
                subsonic_auth_gen: 0,
                lyrics_gen: 0,
                video_gen: 0,
                lyrics_offset_ms: 0,
                lyrics_cache: LyricsSnapshot::default(),
                pending_handoff_seek_ms: None,
                paused_while_resolving: false,
                last_emitted_idle: false,
                sleep_timer_end: None,
                last_tick_at: None,
                connect_sync_ticks: 0,
                active_offline_downloads: HashSet::new(),
                pending_spotify_push_ids: Vec::new(),
                pending_spotify_unfollow_ids: Vec::new(),
                pending_spotify_retry_counts: HashMap::new(),
                in_flight_playlist_pushes: HashSet::new(),
                recently_deleted_spotify_pl_ids: HashMap::new(),
                recently_created_spotify_pl_ids: HashMap::new(),
                device_tag,
                last_history_sync_at: HashMap::new(),
                history_sync_pages: HashMap::new(),
                history_sync_last_since: HashMap::new(),
                cloud_sync_session: None,
                last_cloud_sync_at: None,
            }),
            audio: Mutex::new(None),
            audio_init_lock: Mutex::new(()),
            connect: Mutex::new(None),
            monitor_sync: Arc::new(MonitorSync {
                wake_lock: Mutex::new(false),
                wake_cv: Condvar::new(),
                shutdown_flag: AtomicBool::new(false),
            }),
            monitor_handle: Mutex::new(None),
            update_download_cancel: Mutex::new(None),
            spectrum_enabled: AtomicBool::new(true),
            cloud_sync_in_flight: AtomicBool::new(false),
            spotify_sync_state: Mutex::new((false, false)),
            ytm_sync_state: Mutex::new((false, false)),
            last_social_401_unix: std::sync::atomic::AtomicU64::new(0),
            social_presence_state: Mutex::new((false, None)),
        });

        {
            let cache_root = ctrl.cfg.cache_dir.clone();
            let _ = thread::Builder::new()
                .name("ferric-cache-prune".to_string())
                .spawn(move || {
                    ferric_providers::ytmusic::enforce_media_cache_limits(&cache_root);
                });
        }

        ctrl.start_connect_engine();

        // Auto-populate canonical account IDs on startup for older sessions saved before IDs
        // were persisted, so Cross-Network Ferric Connect links without manual re-sync.
        {
            let weak_heal = Arc::downgrade(&ctrl);
            let _ = thread::Builder::new()
                .name("ferric-acct-heal".to_string())
                .spawn(move || {
                    thread::sleep(Duration::from_millis(900));
                    let Some(c) = weak_heal.upgrade() else {
                        return;
                    };
                    let (need_yt, need_sp) = {
                        let st = c.state.lock().unwrap_or_else(|p| p.into_inner());
                        let yt = st.accounts.youtube_connected
                            && !st.accounts.youtube_sapisid.trim().is_empty()
                            && st.accounts.youtube_account_id.trim().is_empty();
                        let sp = (st.accounts.spotify_web_connected
                            || st.accounts.spotify_connected)
                            && st.accounts.spotify_user_id.trim().is_empty();
                        (yt, sp)
                    };
                    if need_yt {
                        c.sync_ytm_account();
                    }
                    if need_sp {
                        c.sync_spotify_account();
                    }
                    c.trigger_cloud_history_sync(false, false);
                });
        }

        let weak = Arc::downgrade(&ctrl);
        let mon_sync = Arc::clone(&ctrl.monitor_sync);
        if let Ok(handle) = thread::Builder::new()
            .name("ferric-ctrl-mon".to_string())
            .spawn(move || monitor_loop(weak, mon_sync))
        {
            let mut slot = ctrl
                .monitor_handle
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            *slot = Some(handle);
        }

        Ok(ctrl)
    }

    #[must_use]
    pub fn is_audio_started(&self) -> bool {
        self.audio
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .is_some()
    }

    /// Lazily start `AudioEngine` (called inside `FerricPlaybackService` or on first play request).
    pub fn ensure_audio_started(&self) -> ControllerResult<()> {
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            return Err(ControllerError::State("Controller shut down".to_string()));
        }
        {
            let guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
            if guard.is_some() {
                return Ok(());
            }
        }
        let _init_guard = self
            .audio_init_lock
            .lock()
            .unwrap_or_else(|p| p.into_inner());
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            return Err(ControllerError::State("Controller shut down".to_string()));
        }
        {
            let guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
            if guard.is_some() {
                return Ok(());
            }
        }
        let (eq, dsp, volume) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (st.eq.clone(), st.dsp.clone(), st.session.volume)
        };
        let engine = if self.cfg.headless_audio {
            AudioEngine::start_headless(eq)
        } else {
            AudioEngine::start_supervised(eq, dsp.output_device.clone())?
        };
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            engine.send(EngineCommand::Shutdown);
            drop(engine);
            return Err(ControllerError::State("Controller shut down".to_string()));
        }
        engine.set_spectrum_enabled(self.spectrum_enabled.load(Ordering::Relaxed));
        engine.send(EngineCommand::SetDspSettings(dsp));
        engine.send(EngineCommand::SetVolume(volume));

        let mut guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            drop(guard);
            engine.send(EngineCommand::Shutdown);
            drop(engine);
            return Err(ControllerError::State("Controller shut down".to_string()));
        }
        if guard.is_none() {
            *guard = Some(engine);
        }
        Ok(())
    }

    fn last_audio_error(&self) -> Option<String> {
        self.audio
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .as_ref()
            .and_then(|a| a.last_load_error().or_else(|| a.last_error()))
    }

    /// Enable or disable real-time 8-band spectrum computation in the audio engine.
    pub fn set_spectrum_enabled(&self, enabled: bool) {
        self.spectrum_enabled.store(enabled, Ordering::Relaxed);
        let guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(eng) = guard.as_ref() {
            eng.set_spectrum_enabled(enabled);
        }
    }

    /// Release idle audio engine resources when paused/stopped for prolonged background standby.
    pub fn suspend_audio_if_idle(&self) {
        let playing = self.telemetry().is_playing;
        if !playing {
            let mut guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(eng) = guard.as_mut() {
                eng.poll_device_recovery();
            }
        }
    }

    /// Generate and persist Ferric's 4 out-of-the-box musical WAV demo tracks when the library is empty.
    pub fn ensure_demo_seed(&self) -> ControllerResult<usize> {
        let existing_empty = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            !st.db.has_any_tracks()?
        };
        if !existing_empty {
            return Ok(0);
        }
        let demo_dir = self.cfg.data_dir.join("demo_tracks");
        let tracks = ferric_audio::demo_synth::ensure_demo_tracks(&demo_dir)?;
        let count = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_tracks(&tracks)?
        };
        self.sink.on_library_changed();
        Ok(count)
    }

    pub fn list_songs(&self, query: &str) -> ControllerResult<Vec<Track>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st.db.list_tracks(query)?)
    }

    pub fn list_playlists(&self) -> ControllerResult<Vec<Playlist>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st.db.list_playlists()?)
    }

    pub fn play_track(self: &Arc<Self>, track_id: &str) -> ControllerResult<()> {
        let (target, mut window) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let target = st
                .db
                .get_track_by_id(track_id)?
                .ok_or_else(|| ControllerError::State(format!("track not found: {track_id}")))?;
            let window = st.db.search_tracks_bounded("", 80)?;
            (target, window)
        };
        let idx = if let Some(pos) = window.iter().position(|t| t.id == target.id) {
            pos
        } else {
            window.insert(0, target);
            0
        };
        self.play_queue(window, idx, "Library".to_string())
    }

    pub fn play_queue(
        self: &Arc<Self>,
        tracks: Vec<Track>,
        start_index: usize,
        context: String,
    ) -> ControllerResult<()> {
        if tracks.is_empty() {
            return Err(ControllerError::State(
                "cannot play empty queue".to_string(),
            ));
        }
        if self.is_controlling_remote() {
            let (entries, clamped) =
                ferric_sync::slice_queue_window_around(&tracks, start_index, 200);
            self.forward_remote_action(ferric_sync::RemoteAction::PlayQueue {
                tracks: entries,
                start_index: clamped,
                context,
            });
            return Ok(());
        }
        self.play_queue_local_only(tracks, start_index, context)
    }

    pub(crate) fn play_queue_local_only(
        self: &Arc<Self>,
        tracks: Vec<Track>,
        start_index: usize,
        context: String,
    ) -> ControllerResult<()> {
        self.play_queue_local_with_mode(tracks, start_index, context, false)
    }

    pub(crate) fn play_queue_local_with_mode(
        self: &Arc<Self>,
        tracks: Vec<Track>,
        start_index: usize,
        context: String,
        start_paused: bool,
    ) -> ControllerResult<()> {
        let _ = self.play_queue_local_with_handoff(
            tracks,
            start_index,
            context,
            start_paused,
            None,
            false,
            None,
            None,
        )?;
        Ok(())
    }

    pub(crate) fn active_owner_account_key(accounts: &AccountSettings) -> String {
        if (accounts.spotify_web_connected || accounts.spotify_connected)
            && !accounts.spotify_user_id.trim().is_empty()
        {
            return format!("spotify:{}", accounts.spotify_user_id.trim());
        }
        if accounts.youtube_connected && !accounts.youtube_account_id.trim().is_empty() {
            return format!("ytm:{}", accounts.youtube_account_id.trim());
        }
        "guest".to_string()
    }

    pub(crate) fn is_track_locally_available(
        db: &LibraryDb,
        track: &Track,
        quality: AudioQuality,
    ) -> bool {
        track
            .path
            .as_ref()
            .is_some_and(|p| is_playable_track_path(track, p, quality))
            || db
                .get_offline_download(&track.id)
                .ok()
                .flatten()
                .is_some_and(|dl| is_playable_local_path(&PathBuf::from(dl.local_path)))
    }

    pub(crate) fn remember_current_track_locked(st: &mut ControllerState, track: &Track) -> bool {
        if track.id.trim().is_empty() {
            return false;
        }
        let _ = st.db.upsert_recent_track_meta(track);
        let mut dirty = false;
        if st.session.last_track_id.as_deref() != Some(track.id.as_str()) {
            st.session.last_track_id = Some(track.id.clone());
            dirty = true;
        }
        if st.session.recent_track_ids.first().map(String::as_str) != Some(track.id.as_str()) {
            st.session.recent_track_ids.retain(|id| id != &track.id);
            st.session.recent_track_ids.insert(0, track.id.clone());
            st.session.recent_track_ids.truncate(60);
            dirty = true;
        }
        if dirty {
            let _ = st.db.save_session_state(&st.session);
        }
        dirty
    }

    pub(crate) fn flush_play_tracker_locked(st: &mut ControllerState, _is_eof: bool) -> bool {
        let Some(mut tracker) = st.play_tracker.take() else {
            return false;
        };
        let dur = if tracker.duration_ms > 0 {
            tracker.duration_ms
        } else {
            tracker.track.duration_ms
        };
        let mut newly_logged = false;
        if !tracker.logged && qualifies_as_play(tracker.content_listened_ms, dur) {
            tracker.logged = true;
            let credited = tracker.wall_listened_ms.max(1_000);
            tracker.credited_wall_ms = credited;
            let _ = st.db.upsert_recent_track_meta(&tracker.track);
            let owner = Self::active_owner_account_key(&st.accounts);
            let dev_tag = st.device_tag.clone();
            tracker.db_history_row_id = st
                .db
                .record_play_history_rich(
                    &tracker.track,
                    &dev_tag,
                    &owner,
                    unix_now_secs(),
                    credited,
                )
                .ok()
                .flatten();
            st.session
                .record_play_with_artist(&tracker.track.id, &tracker.track.artist, credited);
            let _ = st.db.save_session_state(&st.session);
            newly_logged = true;
        } else if tracker.logged {
            let total_wall = tracker.wall_listened_ms.max(1_000);
            if let Some(row_id) = tracker.db_history_row_id {
                let _ = st.db.update_play_history_listened_ms(row_id, total_wall);
            }
            let extra_ms = tracker
                .wall_listened_ms
                .saturating_sub(tracker.credited_wall_ms);
            let extra_secs = (extra_ms / 1_000).min(900);
            if extra_secs > 0 {
                st.session.total_listened_secs =
                    st.session.total_listened_secs.saturating_add(extra_secs);
                let _ = st.db.save_session_state(&st.session);
            }
        }
        newly_logged
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn play_queue_local_with_handoff(
        self: &Arc<Self>,
        tracks: Vec<Track>,
        start_index: usize,
        context: String,
        start_paused: bool,
        handoff_seek_ms: Option<u64>,
        preserve_order: bool,
        expected_handoff_gen: Option<u64>,
        handoff_mode: Option<(RepeatMode, bool)>,
    ) -> ControllerResult<bool> {
        if tracks.is_empty() {
            return Err(ControllerError::State(
                "cannot play empty queue".to_string(),
            ));
        }
        self.ensure_audio_started()?;
        let clamped_idx = start_index.min(tracks.len() - 1);
        let tel_snap = self.telemetry();
        let (current, up_next, gen_id, should_auto_extend, library_changed, recents_changed) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if let Some(req_gen) = expected_handoff_gen {
                if st.handoff_gen != req_gen {
                    return Ok(false);
                }
            } else {
                st.handoff_gen = st.handoff_gen.wrapping_add(1);
            }
            let flushed_lib = Self::flush_play_tracker_locked(&mut st, false);
            if let Some((repeat_mode, shuffle_enabled)) = handoff_mode {
                st.queue.repeat = repeat_mode;
                st.queue.set_shuffle(shuffle_enabled);
            }
            if preserve_order {
                st.queue
                    .set_tracks_preserving_order(tracks, Some(clamped_idx));
            } else {
                st.queue.set_tracks(tracks, Some(clamped_idx));
            }
            st.queue_context = context;
            st.last_finished_seq = tel_snap.track_finished_seq;
            st.last_load_ok_seq = tel_snap.load_ok_seq;
            st.last_load_error_seq = tel_snap.load_error_seq;
            st.awaiting_local_load = true;
            st.pending_advance_after_extend = false;
            st.paused_while_resolving = start_paused;
            st.pending_handoff_seek_ms = handoff_seek_ms;
            st.was_playing_last_tick = false;
            st.resolve_gen = st.resolve_gen.wrapping_add(1);
            st.extend_queue_gen = st.extend_queue_gen.wrapping_add(1);
            st.is_extending_queue = false;
            let cur = st.queue.current().cloned();
            let next_list: Vec<Track> = st
                .queue
                .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                .into_iter()
                .cloned()
                .collect();
            let auto_ext = should_auto_extend_queue(
                st.queue.len(),
                &st.queue_context,
                st.queue.repeat,
                next_list.len(),
                8,
                cur.as_ref(),
            );
            st.play_tracker = cur.as_ref().cloned().map(ActivePlayTracker::new);
            let mut remembered = false;
            if let Some(ref cur_track) = cur {
                remembered = Self::remember_current_track_locked(&mut st, cur_track);
            }
            (
                cur,
                next_list,
                st.resolve_gen,
                auto_ext,
                flushed_lib,
                remembered,
            )
        };

        if library_changed || recents_changed {
            self.sink.on_library_changed();
        }
        if library_changed {
            self.trigger_cloud_history_sync(false, false);
        }
        self.sink.on_now_playing(current.clone());
        self.sink.on_queue_changed(up_next);

        let immediate_local = if let Some(track) = current {
            self.dispatch_track_playback(&track, gen_id)?
        } else {
            false
        };
        if should_auto_extend {
            let _ = self.extend_queue_up_next();
        }
        // Only advertise Playing immediately when a local file was dispatched; online tracks
        // stay buffering (`is_playing = false`) until stream resolution succeeds.
        let advertised_playing = if immediate_local {
            !start_paused
        } else {
            false
        };
        self.push_connect_playback_snapshot_override(Some(advertised_playing), handoff_seek_ms);
        self.wake_monitor();
        Ok(true)
    }

    fn dispatch_track_playback(
        self: &Arc<Self>,
        track: &Track,
        gen_id: u64,
    ) -> ControllerResult<bool> {
        let local_path = self.resolve_immediate_path(track);
        if let Some(path) = local_path {
            let (immediate_seek, start_paused) = {
                let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                st.resolving_online_gen = None;
                (st.pending_handoff_seek_ms.take(), st.paused_while_resolving)
            };
            if start_paused {
                self.send_audio(EngineCommand::LoadPausedTrack {
                    path,
                    replay_gain_db: track.replay_gain_db,
                    fallback_duration_ms: track.duration_ms,
                    seek_ms: immediate_seek.unwrap_or(0),
                });
            } else {
                self.send_audio(EngineCommand::LoadAndPlayTrack {
                    path,
                    replay_gain_db: track.replay_gain_db,
                    fallback_duration_ms: track.duration_ms,
                    seek_ms: immediate_seek.unwrap_or(0),
                });
            }
            self.queue_upcoming_deck_b();
            self.prefetch_upcoming_online_track();
            return Ok(true);
        }

        // Online streaming track: pause stale Deck A and clear Deck B before resolving off-thread
        // so an old track cannot finish or crossfade mid-download and hijack the queue.
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.resolve_gen == gen_id {
                st.resolving_online_gen = Some(gen_id);
            }
        }
        self.send_audio(EngineCommand::Pause);
        self.send_audio(EngineCommand::QueueNext(None));
        let this = Arc::clone(self);
        let track_clone = track.clone();
        if let Err(err) = thread::Builder::new()
            .name("ferric-stream-res".to_string())
            .spawn(move || {
                this.resolve_online_track_worker(track_clone, gen_id);
            })
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.resolve_gen == gen_id {
                st.resolving_online_gen = None;
                st.awaiting_local_load = false;
            }
            drop(st);
            self.sink
                .on_toast(format!("Could not start stream resolver thread: {err}"));
        }
        Ok(false)
    }

    fn resolve_immediate_path(&self, track: &Track) -> Option<PathBuf> {
        let quality = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if let Ok(Some(dl)) = st.db.get_offline_download(&track.id) {
                let p = PathBuf::from(dl.local_path);
                if is_playable_local_path(&p) {
                    return Some(p);
                }
            }
            st.dsp.audio_quality
        };
        track
            .path
            .as_ref()
            .filter(|p| is_playable_track_path(track, p, quality))
            .cloned()
    }

    pub(crate) fn resolve_stream_path_blocking(
        &self,
        track: &Track,
    ) -> Result<ResolvedStreamSpec, String> {
        let (session, quality, cache_dir, subsonic_creds) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let sub_creds =
                if st.accounts.subsonic_connected && !st.accounts.subsonic_url.is_empty() {
                    Some(SubsonicCredentials {
                        base_url: st.accounts.subsonic_url.clone(),
                        username: st.accounts.subsonic_username.clone(),
                        password: st.accounts.subsonic_password.clone(),
                    })
                } else {
                    None
                };
            (
                active_ytm_session(&st.accounts),
                st.dsp.audio_quality,
                self.cfg.cache_dir.join("stream_cache"),
                sub_creds,
            )
        };

        if track.source == TrackSource::Subsonic {
            let creds =
                subsonic_creds.ok_or_else(|| "Subsonic server is not connected".to_string())?;
            let cached =
                download_and_cache_subsonic_stream(&creds, &track.id, &track.codec, &cache_dir)
                    .map_err(|e| e.to_string())?;
            return Ok(ResolvedStreamSpec {
                path: cached.path,
                video_id: None,
                codec: cached.codec,
                bitrate_kbps: track.bitrate_kbps,
                duration_ms: track.duration_ms,
                replay_gain_db: track.replay_gain_db,
            });
        }

        let mut video_id = track
            .youtube_video_id
            .clone()
            .or_else(|| track.id.strip_prefix("yt:video:").map(ToOwned::to_owned));
        if video_id.is_none() {
            video_id = resolve_best_video_id_for_track_with_duration(
                &session,
                &track.artist,
                &track.title,
                track.duration_ms,
            )
            .map_err(|e| e.to_string())?;
        }
        let mut vid =
            video_id.ok_or_else(|| format!("No playable stream source for {}", track.title))?;
        let cached = match resolve_and_cache_audio_stream_with_quality(
            &vid, &session, &cache_dir, quality,
        ) {
            Ok(stream) => stream,
            Err(first_err) => {
                let err_str = first_err.to_string();
                if is_unplayable_stream_error(&err_str) && !track.title.trim().is_empty() {
                    if let Ok(Some(alt_vid)) = resolve_alternate_video_id_for_track(
                        &session,
                        &track.artist,
                        &track.title,
                        track.duration_ms,
                        &vid,
                    ) && alt_vid != vid
                    {
                        vid = alt_vid;
                        resolve_and_cache_audio_stream_with_quality(
                            &vid, &session, &cache_dir, quality,
                        )
                        .map_err(|e| e.to_string())?
                    } else {
                        return Err(err_str);
                    }
                } else {
                    return Err(err_str);
                }
            }
        };
        let effective_rg = if cached.replay_gain_db != 0 {
            cached.replay_gain_db
        } else {
            track.replay_gain_db
        };
        Ok(ResolvedStreamSpec {
            path: cached.path,
            video_id: Some(vid),
            codec: cached.codec,
            bitrate_kbps: cached.bitrate_kbps,
            duration_ms: cached.duration_ms,
            replay_gain_db: effective_rg,
        })
    }

    /// Resolve and slice an exact stereo 48 kHz WAV clip `[start_ms .. start_ms + duration_ms]`
    /// for Share Video export across local files, offline cache, Subsonic, Spotify, and YTM.
    pub fn export_track_audio_clip_wav(
        &self,
        track: &Track,
        start_ms: u64,
        duration_ms: u64,
        out_path: &std::path::Path,
    ) -> ControllerResult<u64> {
        let apply_replay_gain = {
            let st = self.state.lock().unwrap_or_else(|e| e.into_inner());
            st.dsp.replay_gain
        };
        let (path, fallback_dur, replay_gain_db) =
            if let Some(p) = self.resolve_immediate_path(track) {
                (p, track.duration_ms, track.replay_gain_db)
            } else {
                let resolved = self
                    .resolve_stream_path_blocking(track)
                    .map_err(ControllerError::State)?;
                let mut st = self.state.lock().unwrap_or_else(|e| e.into_inner());
                Self::persist_resolved_metadata(
                    &mut st.db,
                    track,
                    resolved.video_id.as_deref(),
                    resolved.duration_ms,
                    resolved.replay_gain_db,
                );
                (
                    resolved.path,
                    track.duration_ms.max(resolved.duration_ms),
                    resolved.replay_gain_db,
                )
            };
        let exported_ms = ferric_audio::engine::export_audio_clip_wav(
            &path,
            start_ms,
            duration_ms,
            48_000,
            fallback_dur,
            replay_gain_db.clamp(-12, 0),
            apply_replay_gain,
            out_path,
        )?;
        Ok(exported_ms)
    }

    pub(crate) fn persist_resolved_metadata(
        db: &mut LibraryDb,
        track: &Track,
        vid: Option<&str>,
        duration_ms: u64,
        replay_gain_db: i32,
    ) {
        let clean_vid = vid.map(str::trim).filter(|s| !s.is_empty());
        let needs_vid = clean_vid.is_some() && track.youtube_video_id.as_deref() != clean_vid;
        let needs_dur = track.duration_ms == 0 && duration_ms > 0;
        let needs_rg = replay_gain_db != 0 && track.replay_gain_db == 0;
        if !needs_vid && !needs_dur && !needs_rg {
            return;
        }
        if let Ok(mut db_track) = db
            .get_track_by_id(&track.id)
            .map(|o| o.unwrap_or_else(|| track.clone()))
        {
            if let Some(v) = clean_vid
                && db_track.youtube_video_id.as_deref() != Some(v)
            {
                db_track.youtube_video_id = Some(v.to_owned());
            }
            if db_track.duration_ms == 0 && duration_ms > 0 {
                db_track.duration_ms = duration_ms;
            }
            if replay_gain_db != 0 && db_track.replay_gain_db == 0 {
                db_track.replay_gain_db = replay_gain_db;
            }
            let _ = db.upsert_tracks(std::slice::from_ref(&db_track));
        }
    }

    fn resolve_online_track_worker(self: &Arc<Self>, track: Track, gen_id: u64) {
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            return;
        }
        match self.resolve_stream_path_blocking(&track) {
            Ok(resolved) => {
                let path = resolved.path;
                let vid = resolved.video_id;
                let codec = resolved.codec;
                let bitrate_kbps = resolved.bitrate_kbps;
                let duration_ms = resolved.duration_ms;
                let effective_rg = resolved.replay_gain_db;
                let (is_still_current, pending_seek, was_paused, updated_cur) = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    Self::persist_resolved_metadata(
                        &mut st.db,
                        &track,
                        vid.as_deref(),
                        duration_ms,
                        effective_rg,
                    );
                    st.queue.update_track_cached_stream(
                        &track.id,
                        ferric_core::queue::CachedStreamUpdate {
                            path: &path,
                            video_id: vid.as_deref(),
                            codec: &codec,
                            bitrate_kbps,
                            duration_ms,
                            replay_gain_db: effective_rg,
                        },
                    );
                    let current = st.resolve_gen == gen_id
                        && !self.monitor_sync.shutdown_flag.load(Ordering::Acquire);
                    if st.resolving_online_gen == Some(gen_id) {
                        st.resolving_online_gen = None;
                    }
                    let seek = if current {
                        st.pending_handoff_seek_ms.take()
                    } else {
                        None
                    };
                    let paused = st.paused_while_resolving;
                    let meta_changed = track.codec != codec
                        || (bitrate_kbps > 0 && track.bitrate_kbps != bitrate_kbps)
                        || (duration_ms > 0 && track.duration_ms == 0);
                    let cur_updated = if current && meta_changed {
                        st.queue.current().cloned()
                    } else {
                        None
                    };
                    (current, seek, paused, cur_updated)
                };
                if is_still_current && !self.is_controlling_remote() {
                    if let Some(cur) = updated_cur {
                        self.sink.on_now_playing(Some(cur));
                    }
                    let fallback_dur = if duration_ms > 0 {
                        duration_ms
                    } else {
                        track.duration_ms
                    };
                    if was_paused {
                        self.send_audio(EngineCommand::LoadPausedTrack {
                            path,
                            replay_gain_db: effective_rg,
                            fallback_duration_ms: fallback_dur,
                            seek_ms: pending_seek.unwrap_or(0),
                        });
                    } else {
                        self.send_audio(EngineCommand::LoadAndPlayTrack {
                            path,
                            replay_gain_db: effective_rg,
                            fallback_duration_ms: fallback_dur,
                            seek_ms: pending_seek.unwrap_or(0),
                        });
                    }
                    self.queue_upcoming_deck_b();
                    self.prefetch_upcoming_online_track();
                    self.push_connect_playback_snapshot_override(Some(!was_paused), pending_seek);
                    self.wake_monitor();
                }
            }
            Err(err) => {
                if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                    return;
                }
                let finished_seq = self.telemetry().track_finished_seq;
                let is_still_current = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    if st.resolve_gen == gen_id {
                        if st.resolving_online_gen == Some(gen_id) {
                            st.resolving_online_gen = None;
                        }
                        st.pending_handoff_seek_ms = None;
                        st.paused_while_resolving = false;
                        st.awaiting_local_load = false;
                        st.was_playing_last_tick = false;
                        st.play_tracker = None;
                        st.last_finished_seq = finished_seq;
                        true
                    } else {
                        false
                    }
                };
                if !is_still_current {
                    return;
                }
                self.push_connect_playback_snapshot_override(Some(false), None);
                self.wake_monitor();
                if track.source == TrackSource::Local && track.path.is_none() {
                    self.sink.on_toast(format!(
                        "Track '{}' is stored locally on the other device",
                        track.title
                    ));
                } else {
                    let friendly =
                        ferric_core::errors::humanize_error(&err, Some("play this song"));
                    self.sink.on_toast(format!("Playback failed: {friendly}"));
                }
            }
        }
    }

    /// Background prefetch for the next uncached online track so Deck B loads seamlessly.
    fn prefetch_upcoming_online_track(self: &Arc<Self>) {
        if self.is_controlling_remote() || !self.is_audio_started() {
            return;
        }
        let (candidate, gen_id) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.queue.repeat == RepeatMode::One {
                return;
            }
            let next_track = st.queue.peek_upcoming(1).into_iter().next().cloned();
            let needs_fetch = next_track.filter(|next| {
                let has_offline = st
                    .db
                    .get_offline_download(&next.id)
                    .ok()
                    .flatten()
                    .is_some_and(|d| is_playable_local_path(&PathBuf::from(d.local_path)));
                let has_local = next
                    .path
                    .as_ref()
                    .is_some_and(|p| is_playable_track_path(next, p, st.dsp.audio_quality));
                !has_offline && !has_local
            });
            let Some(track) = needs_fetch else {
                return;
            };
            st.prefetch_gen = st.prefetch_gen.wrapping_add(1);
            (track, st.prefetch_gen)
        };

        let this = Arc::clone(self);
        let _ = thread::Builder::new()
            .name("ferric-deckb-pre".to_string())
            .spawn(move || {
                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                    return;
                }
                if let Ok(resolved) = this.resolve_stream_path_blocking(&candidate) {
                    let still_relevant = {
                        let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                        if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                            return;
                        }
                        Self::persist_resolved_metadata(
                            &mut st.db,
                            &candidate,
                            resolved.video_id.as_deref(),
                            resolved.duration_ms,
                            resolved.replay_gain_db,
                        );
                        st.queue.update_track_cached_stream(
                            &candidate.id,
                            ferric_core::queue::CachedStreamUpdate {
                                path: &resolved.path,
                                video_id: resolved.video_id.as_deref(),
                                codec: &resolved.codec,
                                bitrate_kbps: resolved.bitrate_kbps,
                                duration_ms: resolved.duration_ms,
                                replay_gain_db: resolved.replay_gain_db,
                            },
                        );
                        st.prefetch_gen == gen_id
                    };
                    if still_relevant && !this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                        this.queue_upcoming_deck_b();
                    }
                }
            });
    }

    fn queue_upcoming_deck_b(&self) {
        let next_spec = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.queue.repeat == RepeatMode::One {
                None
            } else {
                let cur = st.queue.current();
                let upcoming = st.queue.peek_upcoming(1).into_iter().next().cloned();
                upcoming.and_then(|next| {
                    let path = st
                        .db
                        .get_offline_download(&next.id)
                        .ok()
                        .flatten()
                        .map(|d| PathBuf::from(d.local_path))
                        .filter(|p| is_playable_local_path(p))
                        .or_else(|| {
                            next.path
                                .clone()
                                .filter(|p| is_playable_track_path(&next, p, st.dsp.audio_quality))
                        })?;
                    let same_album = cur.is_some_and(|c| same_album_consecutive(c, &next));
                    Some((path, same_album, next.replay_gain_db, next.duration_ms))
                })
            }
        };
        match next_spec {
            Some((path, same_album_consecutive, replay_gain_db, fallback_duration_ms)) => {
                self.send_audio(EngineCommand::QueueNextTrack {
                    path: Some(path),
                    same_album_consecutive,
                    replay_gain_db,
                    fallback_duration_ms,
                });
            }
            None => {
                self.send_audio(EngineCommand::QueueNext(None));
            }
        }
    }

    fn send_audio(&self, cmd: EngineCommand) {
        let guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(eng) = guard.as_ref() {
            eng.send(cmd);
        }
    }

    fn wake_monitor(&self) {
        let mut active = self
            .monitor_sync
            .wake_lock
            .lock()
            .unwrap_or_else(|p| p.into_inner());
        *active = true;
        self.monitor_sync.wake_cv.notify_one();
    }

    pub fn set_sleep_timer_minutes(&self, minutes: u32) {
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.sleep_timer_end = if minutes == 0 {
                None
            } else {
                Some(Instant::now() + Duration::from_secs(u64::from(minutes) * 60))
            };
        }
        if minutes == 0 {
            self.sink.on_toast("Sleep timer cancelled".to_string());
        } else {
            self.sink
                .on_toast(format!("Sleep timer set for {minutes} min"));
            self.wake_monitor();
        }
    }

    #[must_use]
    pub fn sleep_timer_remaining_secs(&self) -> u64 {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.sleep_timer_end
            .map(|end| end.saturating_duration_since(Instant::now()).as_secs())
            .unwrap_or(0)
    }

    pub fn toggle_play_pause(&self) -> ControllerResult<()> {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::TogglePlayPause);
            return Ok(());
        }
        self.toggle_play_pause_local_only()
    }

    pub(crate) fn toggle_play_pause_local_only(&self) -> ControllerResult<()> {
        self.ensure_audio_started()?;
        let currently_playing = self.telemetry().is_playing;
        let (resolving_online, desired_playing) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.resolving_online_gen == Some(st.resolve_gen) {
                st.paused_while_resolving = !st.paused_while_resolving;
                (true, !st.paused_while_resolving)
            } else {
                st.paused_while_resolving = currently_playing;
                (false, !currently_playing)
            }
        };
        if !resolving_online {
            self.send_audio(EngineCommand::TogglePlayPause);
        }
        let advertised = if resolving_online {
            false
        } else {
            desired_playing
        };
        self.push_connect_playback_snapshot_override(Some(advertised), None);
        self.wake_monitor();
        Ok(())
    }

    pub fn play(&self) -> ControllerResult<()> {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::Play);
            return Ok(());
        }
        self.play_local_only()
    }

    pub(crate) fn play_local_only(&self) -> ControllerResult<()> {
        self.ensure_audio_started()?;
        let resolving_online = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.paused_while_resolving = false;
            st.resolving_online_gen == Some(st.resolve_gen)
        };
        if !resolving_online {
            self.send_audio(EngineCommand::Play);
        }
        let advertised = !resolving_online;
        self.push_connect_playback_snapshot_override(Some(advertised), None);
        self.wake_monitor();
        Ok(())
    }

    pub fn pause(&self) {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::Pause);
            return;
        }
        self.pause_local_only();
    }

    pub(crate) fn pause_local_only(&self) {
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.paused_while_resolving = true;
            st.was_playing_last_tick = false;
        }
        self.send_audio(EngineCommand::Pause);
        self.push_connect_playback_snapshot_override(Some(false), None);
        self.wake_monitor();
    }

    pub fn next(self: &Arc<Self>) -> ControllerResult<()> {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::SkipNext);
            return Ok(());
        }
        self.next_local_only()
    }

    pub(crate) fn next_local_only(self: &Arc<Self>) -> ControllerResult<()> {
        self.ensure_audio_started()?;
        let tel_snap = self.telemetry();
        let (
            next_track,
            up_next,
            gen_id,
            should_extend,
            end_of_queue_refresh,
            library_changed,
            recents_changed,
        ) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let next_t = st.queue.next_track_manual().cloned();
            if next_t.is_none() {
                // Repeat Off at last track: keep current track & playback intact and refresh
                // Up Next with fresh songs so the user seamlessly advances to a new track.
                let has_cur = st.queue.current().is_some();
                if has_cur {
                    st.pending_advance_after_extend = true;
                }
                (
                    None,
                    Vec::new(),
                    st.resolve_gen,
                    false,
                    has_cur,
                    false,
                    false,
                )
            } else {
                let flushed_lib = Self::flush_play_tracker_locked(&mut st, false);
                st.last_finished_seq = tel_snap.track_finished_seq;
                st.last_load_ok_seq = tel_snap.load_ok_seq;
                st.last_load_error_seq = tel_snap.load_error_seq;
                st.awaiting_local_load = true;
                st.pending_advance_after_extend = false;
                st.paused_while_resolving = false;
                st.pending_handoff_seek_ms = None;
                st.was_playing_last_tick = false;
                st.resolve_gen = st.resolve_gen.wrapping_add(1);
                let upcoming: Vec<Track> = st
                    .queue
                    .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                    .into_iter()
                    .cloned()
                    .collect();
                let auto_ext = should_auto_extend_queue(
                    st.queue.len(),
                    &st.queue_context,
                    st.queue.repeat,
                    upcoming.len(),
                    6,
                    next_t.as_ref(),
                );
                st.play_tracker = next_t.as_ref().cloned().map(ActivePlayTracker::new);
                let mut remembered = false;
                if let Some(ref next_track) = next_t {
                    remembered = Self::remember_current_track_locked(&mut st, next_track);
                }
                (
                    next_t,
                    upcoming,
                    st.resolve_gen,
                    auto_ext,
                    false,
                    flushed_lib,
                    remembered,
                )
            }
        };
        if library_changed || recents_changed {
            self.sink.on_library_changed();
        }
        if library_changed {
            self.trigger_cloud_history_sync(false, false);
        }
        if end_of_queue_refresh {
            if !self.extend_queue_up_next() {
                let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                if !st.is_extending_queue {
                    st.pending_advance_after_extend = false;
                }
            }
            return Ok(());
        }
        let Some(t) = next_track else {
            return Ok(());
        };
        self.sink.on_now_playing(Some(t.clone()));
        self.sink.on_queue_changed(up_next);
        let immediate_local = self.dispatch_track_playback(&t, gen_id)?;
        if should_extend {
            let _ = self.extend_queue_up_next();
        }
        if immediate_local {
            self.push_connect_playback_snapshot();
        } else {
            self.push_connect_playback_snapshot_override(Some(false), Some(0));
        }
        self.wake_monitor();
        Ok(())
    }

    /// Halt playback, clear the active queue & session tracker, and dismiss Now Playing UI.
    pub fn stop_playback(self: &Arc<Self>) {
        self.send_audio(EngineCommand::Stop);
        self.send_audio(EngineCommand::QueueNext(None));
        let library_changed = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let flushed_lib = Self::flush_play_tracker_locked(&mut st, false);
            st.resolve_gen = st.resolve_gen.wrapping_add(1);
            st.resolving_online_gen = None;
            st.handoff_gen = st.handoff_gen.wrapping_add(1);
            st.prefetch_gen = st.prefetch_gen.wrapping_add(1);
            st.extend_queue_gen = st.extend_queue_gen.wrapping_add(1);
            st.is_extending_queue = false;
            st.awaiting_local_load = false;
            st.pending_advance_after_extend = false;
            st.paused_while_resolving = true;
            st.pending_handoff_seek_ms = None;
            st.was_playing_last_tick = false;
            st.queue.set_tracks(Vec::new(), None);
            st.queue_context.clear();
            flushed_lib
        };
        if library_changed {
            self.sink.on_library_changed();
            self.trigger_cloud_history_sync(false, false);
        }
        self.sink.on_now_playing(None);
        self.sink.on_queue_changed(Vec::new());
        self.push_connect_playback_snapshot_override(Some(false), Some(0));
        self.wake_monitor();
    }

    /// Extend the active Up Next queue using Desktop Anchor + Horizon/Habit triangulation combined
    /// with cohesive sequencing (blended co-listening radio + personal listening-history affinity,
    /// strict 3-slot artist cooldown ring, recent-play cooldown, normalized title deduplication,
    /// and album de-clumping).
    pub fn extend_queue_up_next(self: &Arc<Self>) -> bool {
        let (
            anchor_seed,
            horizon_seed,
            seed_locale,
            session,
            spotify_token,
            liked_spotify_ids,
            existing_ids,
            exclude_sp_ids,
            existing_cores,
            tail_artists,
            tail_album,
            track_scores,
            artist_scores,
            recent_cooldown_ids,
            library_pool,
            req_gen,
        ) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.is_extending_queue {
                return false;
            }
            let upcoming: Vec<Track> = st
                .queue
                .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                .into_iter()
                .cloned()
                .collect();
            let cur = st.queue.current().cloned();
            let tail = upcoming
                .last()
                .cloned()
                .or_else(|| st.queue.tracks().last().cloned());
            // Anchor on currently playing song when available so Up Next never drifts off-vibe;
            // bridge smoothly with the tail song when its artist differs.
            let Some(anchor) = cur.clone().or_else(|| tail.clone()) else {
                return false;
            };
            let existing_tail = tail.filter(|t| {
                t.id != anchor.id
                    && primary_artist_key(&t.artist) != primary_artist_key(&anchor.artist)
            });
            let locale = detect_track_locale(&anchor.title, &anchor.artist, &anchor.album);

            let q_tracks = st.queue.tracks();
            let existing: HashSet<String> = q_tracks.iter().map(|t| t.id.clone()).collect();
            let mut exclude_sp_seen: HashSet<String> = HashSet::new();
            let exclude_sp_ids: Vec<String> = q_tracks
                .iter()
                .filter_map(|t| {
                    t.spotify_id
                        .as_deref()
                        .filter(|s| !s.is_empty() && !s.contains(':'))
                        .or_else(|| {
                            t.id.strip_prefix("spotify:track:")
                                .or_else(|| t.id.strip_prefix("sp:track:"))
                                .or_else(|| t.id.strip_prefix("spotify:"))
                                .filter(|s| !s.is_empty() && !s.contains(':'))
                        })
                })
                .filter(|sid| exclude_sp_seen.insert((*sid).to_string()))
                .map(ToOwned::to_owned)
                .take(40)
                .collect();
            let cores: Vec<String> = q_tracks
                .iter()
                .rev()
                .take(40)
                .map(|t| normalize_core_title(&t.title))
                .filter(|c| !c.is_empty())
                .collect();
            let mut recent_tail_artists: Vec<String> = cur
                .iter()
                .chain(upcoming.iter())
                .map(|t| primary_artist_key(&t.artist))
                .filter(|a| !a.is_empty())
                .collect();
            if recent_tail_artists.len() > 3 {
                let keep_from = recent_tail_artists.len() - 3;
                recent_tail_artists.drain(..keep_from);
            }
            let last_alb = upcoming
                .last()
                .or(cur.as_ref())
                .map(|t| t.album.trim().to_ascii_lowercase())
                .unwrap_or_default();

            let lib = sample_library_pool_bounded(&st.db, &st.session.recent_track_ids, 240);
            let mut track_scores: HashMap<String, i32> =
                HashMap::with_capacity(st.session.track_play_counts.len().saturating_add(16));
            let play_score = |cnt: u64| -> i32 { ((1.0 + cnt as f32).ln() * 18.0).round() as i32 };
            for (tid, &cnt) in &st.session.track_play_counts {
                *track_scores.entry(tid.clone()).or_insert(0) += play_score(u64::from(cnt));
            }

            let mut artist_scores: HashMap<String, i32> =
                HashMap::with_capacity(st.session.artist_play_counts.len().saturating_add(32));
            for (artist, &cnt) in &st.session.artist_play_counts {
                let key = primary_artist_key(artist);
                if !key.is_empty() {
                    *artist_scores.entry(key).or_insert(0) += play_score(u64::from(cnt));
                }
            }
            if let Ok(stats) = st.db.get_listening_stats(unix_now_secs(), 0) {
                for (tid, cnt) in stats.top_track_ids {
                    *track_scores.entry(tid).or_insert(0) +=
                        ((1.0 + cnt as f32).ln() * 14.0).round() as i32;
                }
                for (artist, cnt) in stats.top_artists {
                    let key = primary_artist_key(&artist);
                    if !key.is_empty() {
                        *artist_scores.entry(key).or_insert(0) +=
                            ((1.0 + cnt as f32).ln() * 16.0).round() as i32;
                    }
                }
            }
            for t in &lib {
                let key = primary_artist_key(&t.artist);
                if !key.is_empty() {
                    let entry = artist_scores.entry(key).or_insert(0);
                    *entry = (*entry + if t.liked { 4 } else { 1 }).min(72);
                }
            }

            let recent_cooldown: HashSet<String> = st
                .session
                .recent_track_ids
                .iter()
                .take(6)
                .cloned()
                .collect();

            // On fresh single-track playback (e.g., tapping 1 song from Search), bridge with a
            // taste-matched track the user regularly listens to in the same locale.
            let horizon = existing_tail.or_else(|| {
                select_habit_bridge_seed(
                    &lib,
                    &anchor,
                    locale,
                    &existing,
                    &recent_cooldown,
                    &track_scores,
                    &artist_scores,
                )
            });

            st.extend_queue_gen = st.extend_queue_gen.wrapping_add(1);
            st.is_extending_queue = true;
            let sp_tok = active_spotify_token(&st.accounts);
            let liked_sp = if sp_tok.is_some() {
                st.db.list_liked_spotify_ids().unwrap_or_default()
            } else {
                HashSet::new()
            };
            (
                anchor,
                horizon,
                locale,
                active_ytm_session(&st.accounts),
                sp_tok,
                liked_sp,
                existing,
                exclude_sp_ids,
                cores,
                recent_tail_artists,
                last_alb,
                track_scores,
                artist_scores,
                recent_cooldown,
                lib,
                st.extend_queue_gen,
            )
        };

        let this = Arc::clone(self);
        let spawn_res = thread::Builder::new()
            .name("ferric-queue-extend".to_string())
            .spawn(move || {
                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                    return;
                }
                let mut radio_pools: Vec<Vec<Track>> = Vec::with_capacity(2);
                for (pool_idx, seed_opt) in [Some(anchor_seed.clone()), horizon_seed]
                    .into_iter()
                    .enumerate()
                {
                    if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                        return;
                    }
                    let Some(candidate) = seed_opt else {
                        continue;
                    };
                    let fetch_limit = if pool_idx == 0 { 28 } else { 18 };
                    let mut got_pool = false;
                    if let Some(tok) = spotify_token.as_deref() {
                        match fetch_spotify_radio_for_track(
                            tok,
                            &candidate,
                            &exclude_sp_ids,
                            &liked_spotify_ids,
                            fetch_limit,
                        ) {
                            Ok(batch) if !batch.is_empty() => {
                                radio_pools.push(batch);
                                got_pool = true;
                            }
                            Err(SpotifyWebSyncError::AuthExpired) => {
                                this.sink.on_spotify_auth_expired();
                            }
                            _ => {}
                        }
                    }
                    if got_pool || this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                        continue;
                    }
                    let vid = candidate
                        .youtube_video_id
                        .clone()
                        .or_else(|| {
                            candidate
                                .id
                                .strip_prefix("yt:video:")
                                .map(ToOwned::to_owned)
                        })
                        .or_else(|| {
                            resolve_best_video_id_for_track_with_duration(
                                &session,
                                &candidate.artist,
                                &candidate.title,
                                candidate.duration_ms,
                            )
                            .ok()
                            .flatten()
                        });
                    if let Some(video_id) = vid
                        && let Ok(batch) = fetch_radio_up_next_for_track(
                            &session,
                            &video_id,
                            &candidate.title,
                            &candidate.artist,
                            &candidate.album,
                            fetch_limit,
                            true,
                        )
                        && !batch.is_empty()
                    {
                        radio_pools.push(batch);
                    }
                }
                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                    return;
                }

                let profile = UpNextProfile {
                    seed_locale,
                    seed_title: &anchor_seed.title,
                    existing_ids: &existing_ids,
                    existing_cores: &existing_cores,
                    tail_artists: &tail_artists,
                    tail_album: &tail_album,
                    track_scores: &track_scores,
                    artist_scores: &artist_scores,
                    recent_cooldown_ids: &recent_cooldown_ids,
                    limit: 28,
                };
                let sequenced = sequence_spotify_up_next(&radio_pools, library_pool, &profile);

                let (emit_upcoming, added_tracks, should_advance) = {
                    let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                    let valid_gen = !this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                        && st.extend_queue_gen == req_gen;
                    if st.extend_queue_gen == req_gen {
                        st.is_extending_queue = false;
                    }
                    let want_advance = valid_gen && st.pending_advance_after_extend;
                    if st.extend_queue_gen == req_gen {
                        st.pending_advance_after_extend = false;
                    }
                    if !valid_gen {
                        (None, false, false)
                    } else if st.queue.is_empty() || sequenced.is_empty() {
                        let current_upcoming: Vec<Track> = st
                            .queue
                            .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                            .into_iter()
                            .cloned()
                            .collect();
                        (Some(current_upcoming), false, want_advance)
                    } else {
                        let added = st.queue.append_tracks(sequenced);
                        let current_upcoming: Vec<Track> = st
                            .queue
                            .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                            .into_iter()
                            .cloned()
                            .collect();
                        (Some(current_upcoming), added > 0, want_advance)
                    }
                };

                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                    return;
                }
                if let Some(upcoming) = emit_upcoming {
                    if added_tracks {
                        this.queue_upcoming_deck_b();
                    }
                    this.sink.on_queue_changed(upcoming);
                    this.push_connect_playback_snapshot();
                    if added_tracks {
                        if should_advance {
                            let _ = this.next_local_only();
                        }
                    } else if should_advance {
                        this.sink
                            .on_toast("End of queue — no more tracks found".to_string());
                    }
                } else if should_advance {
                    this.sink
                        .on_toast("End of queue — no more tracks found".to_string());
                }
            });

        if spawn_res.is_err() {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.is_extending_queue = false;
            return false;
        }
        true
    }

    pub fn prev(self: &Arc<Self>) -> ControllerResult<()> {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::SkipPrev);
            return Ok(());
        }
        self.prev_local_only()
    }

    pub(crate) fn prev_local_only(self: &Arc<Self>) -> ControllerResult<()> {
        self.ensure_audio_started()?;
        let pending_online = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.resolving_online_gen == Some(st.resolve_gen) || st.awaiting_local_load
        };
        if !pending_online && self.telemetry().position_ms > 3_500 {
            self.send_audio(EngineCommand::SeekMs(0));
            self.push_connect_playback_snapshot_override(None, Some(0));
            self.wake_monitor();
            return Ok(());
        }
        let tel_snap = self.telemetry();
        let (prev_track, up_next, gen_id, library_changed, recents_changed) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(prev_t) = st.queue.prev_track().cloned() else {
                return Ok(());
            };
            let flushed_lib = Self::flush_play_tracker_locked(&mut st, false);
            st.last_finished_seq = tel_snap.track_finished_seq;
            st.last_load_ok_seq = tel_snap.load_ok_seq;
            st.last_load_error_seq = tel_snap.load_error_seq;
            st.awaiting_local_load = true;
            st.pending_advance_after_extend = false;
            st.paused_while_resolving = false;
            st.pending_handoff_seek_ms = None;
            st.was_playing_last_tick = false;
            st.resolve_gen = st.resolve_gen.wrapping_add(1);
            let upcoming: Vec<Track> = st
                .queue
                .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                .into_iter()
                .cloned()
                .collect();
            st.play_tracker = Some(ActivePlayTracker::new(prev_t.clone()));
            let remembered = Self::remember_current_track_locked(&mut st, &prev_t);
            (prev_t, upcoming, st.resolve_gen, flushed_lib, remembered)
        };
        if library_changed || recents_changed {
            self.sink.on_library_changed();
        }
        if library_changed {
            self.trigger_cloud_history_sync(false, false);
        }
        self.sink.on_now_playing(Some(prev_track.clone()));
        self.sink.on_queue_changed(up_next);
        let immediate_local = self.dispatch_track_playback(&prev_track, gen_id)?;
        if immediate_local {
            self.push_connect_playback_snapshot();
        } else {
            self.push_connect_playback_snapshot_override(Some(false), Some(0));
        }
        self.wake_monitor();
        Ok(())
    }

    pub fn seek_ms(&self, pos_ms: u64) {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::SeekTo {
                position_ms: pos_ms,
            });
            return;
        }
        self.seek_local_only(pos_ms);
    }

    pub(crate) fn seek_local_only(&self, pos_ms: u64) {
        let (has_track, is_pending_online) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let cur = st.queue.current().cloned();
            if let Some(t) = cur {
                let pending_online = st.resolving_online_gen == Some(st.resolve_gen)
                    || (st.awaiting_local_load
                        && !Self::is_track_locally_available(&st.db, &t, st.dsp.audio_quality));
                st.pending_handoff_seek_ms = if pending_online { Some(pos_ms) } else { None };
                (true, pending_online)
            } else {
                st.pending_handoff_seek_ms = None;
                (false, false)
            }
        };
        if !has_track {
            return;
        }
        // While an online track is resolving, store `pending_handoff_seek_ms` without seeking
        // the stale paused previous track sitting on Deck A.
        if !is_pending_online {
            self.send_audio(EngineCommand::SeekMs(pos_ms));
        }
        self.push_connect_playback_snapshot_override(None, Some(pos_ms));
        self.wake_monitor();
    }

    pub fn set_volume(&self, vol: f32) {
        let clamped = if vol.is_finite() {
            vol.clamp(0.0, 1.5)
        } else {
            1.0
        };
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.session.volume = clamped;
        }
        self.send_audio(EngineCommand::SetVolume(clamped));
        self.push_connect_playback_snapshot();
    }

    pub fn set_ducking(&self, duck: bool) {
        self.send_audio(EngineCommand::SetDucking(duck));
    }

    #[must_use]
    pub fn toggle_shuffle(&self) -> bool {
        if self.is_controlling_remote() {
            let snap = self.get_connect_state();
            let remote_shuffle = snap
                .peers
                .iter()
                .find(|p| p.connected && p.device_id == snap.active_speaker_id)
                .is_some_and(|p| p.shuffle_enabled);
            let next_val = !remote_shuffle;
            self.forward_remote_action(ferric_sync::RemoteAction::SetShuffle(next_val));
            return next_val;
        }
        let (enabled, up_next) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let next_val = !st.queue.shuffle;
            st.queue.set_shuffle(next_val);
            st.session.shuffle = next_val;
            let upcoming: Vec<Track> = st
                .queue
                .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                .into_iter()
                .cloned()
                .collect();
            (next_val, upcoming)
        };
        self.queue_upcoming_deck_b();
        self.push_connect_playback_snapshot();
        self.sink.on_queue_changed(up_next);
        enabled
    }

    #[must_use]
    pub fn cycle_repeat(&self) -> RepeatMode {
        if self.is_controlling_remote() {
            let snap = self.get_connect_state();
            let remote_repeat = snap
                .peers
                .iter()
                .find(|p| p.connected && p.device_id == snap.active_speaker_id)
                .map_or(RepeatMode::Off, |p| p.repeat_mode);
            let next_mode = remote_repeat.next();
            self.forward_remote_action(ferric_sync::RemoteAction::SetRepeat(next_mode));
            return next_mode;
        }
        let (mode, up_next) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let next_mode = st.queue.repeat.next();
            st.queue.repeat = next_mode;
            st.session.repeat = next_mode;
            let upcoming: Vec<Track> = st
                .queue
                .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                .into_iter()
                .cloned()
                .collect();
            (next_mode, upcoming)
        };
        self.queue_upcoming_deck_b();
        self.push_connect_playback_snapshot();
        self.sink.on_queue_changed(up_next);
        mode
    }

    #[must_use]
    pub fn telemetry(&self) -> TelemetrySnapshot {
        let guard = self.audio.lock().unwrap_or_else(|p| p.into_inner());
        guard
            .as_ref()
            .map_or_else(TelemetrySnapshot::default, AudioEngine::telemetry)
    }

    #[must_use]
    pub fn current_track(&self) -> Option<Track> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.queue.current().cloned()
    }

    #[must_use]
    pub fn up_next(&self, limit: usize) -> Vec<Track> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if st.queue.current().is_some() {
            st.queue.peek_upcoming(limit).into_iter().cloned().collect()
        } else {
            st.queue.tracks().iter().take(limit).cloned().collect()
        }
    }

    #[must_use]
    pub fn queue_history(&self, limit: usize) -> Vec<Track> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.queue
            .peek_history(limit.min(QUEUE_HISTORY_EMIT_LIMIT))
            .into_iter()
            .cloned()
            .collect()
    }

    pub fn refresh_queue_up_next(self: &Arc<Self>) -> bool {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::RefreshQueue);
            self.sink.on_toast("Refreshing remote queue...".to_string());
            return true;
        }
        self.refresh_queue_up_next_local_only()
    }

    pub(crate) fn refresh_queue_up_next_local_only(self: &Arc<Self>) -> bool {
        let upcoming_after_clear = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.queue.current().is_none() {
                return false;
            }
            st.extend_queue_gen = st.extend_queue_gen.wrapping_add(1);
            st.is_extending_queue = false;
            st.pending_advance_after_extend = false;
            st.queue.clear_auto_up_next_preserving_history_and_manual();
            st.queue
                .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                .into_iter()
                .cloned()
                .collect::<Vec<Track>>()
        };
        self.queue_upcoming_deck_b();
        let started = self.extend_queue_up_next();
        if !started {
            self.sink.on_queue_changed(upcoming_after_clear);
            self.push_connect_playback_snapshot();
        }
        self.sink.on_toast(if started {
            "Refreshing Up Next queue...".to_string()
        } else {
            "Unable to refresh queue right now".to_string()
        });
        started
    }

    #[must_use]
    pub fn get_theme(&self) -> ThemeConfig {
        self.state
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .theme
            .clone()
    }

    pub fn set_theme(&self, theme: ThemeConfig) -> ControllerResult<()> {
        let sanitized = theme.sanitized();
        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.db.save_theme(&sanitized)?;
        st.theme = sanitized;
        Ok(())
    }

    #[must_use]
    pub fn get_eq(&self) -> EqConfig {
        self.state
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .eq
            .clone()
    }

    pub fn set_eq(&self, eq: EqConfig) -> ControllerResult<()> {
        let sanitized = eq.sanitized();
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.save_eq(&sanitized)?;
            st.eq = sanitized.clone();
        }
        self.send_audio(EngineCommand::SetEq(sanitized));
        Ok(())
    }

    #[must_use]
    pub fn get_dsp(&self) -> PlaybackDspSettings {
        self.state
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .dsp
            .clone()
    }

    pub fn set_dsp(self: &Arc<Self>, dsp: PlaybackDspSettings) -> ControllerResult<()> {
        let sanitized = dsp.sanitized();
        let new_quality = sanitized.audio_quality;
        let controlling_remote = self.is_controlling_remote();
        let audio_started = self.is_audio_started();
        let tel_snap = self.telemetry();
        let (quality_changed, reload_target) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let changed = st.dsp.audio_quality != new_quality;
            st.db.save_playback_dsp(&sanitized)?;
            st.dsp = sanitized.clone();
            let mut reload: Option<(Track, u64)> = None;
            if changed {
                st.prefetch_gen = st.prefetch_gen.wrapping_add(1);
                let cache_root = self.cfg.cache_dir.join("stream_cache");
                st.queue
                    .clear_cached_stream_paths(|p| p.starts_with(&cache_root));
                if !controlling_remote
                    && (audio_started || st.resolving_online_gen == Some(st.resolve_gen))
                    && let Some(mut cur) = st.queue.current().cloned()
                    && matches!(cur.source, TrackSource::YouTubeMusic | TrackSource::Spotify)
                {
                    let has_offline = st
                        .db
                        .get_offline_download(&cur.id)
                        .ok()
                        .flatten()
                        .is_some_and(|dl| is_playable_local_path(&PathBuf::from(dl.local_path)));
                    let is_stream_sourced = cur
                        .path
                        .as_deref()
                        .is_none_or(is_ephemeral_stream_cache_path);
                    if !has_offline && is_stream_sourced {
                        cur.path = None;
                        let was_resolving = st.resolving_online_gen == Some(st.resolve_gen);
                        let was_playing = if was_resolving {
                            !st.paused_while_resolving
                        } else {
                            tel_snap.is_playing
                        };
                        let pos_ms = if was_resolving {
                            st.pending_handoff_seek_ms.unwrap_or(tel_snap.position_ms)
                        } else {
                            tel_snap.position_ms
                        };
                        st.resolve_gen = st.resolve_gen.wrapping_add(1);
                        st.awaiting_local_load = true;
                        st.paused_while_resolving = !was_playing;
                        st.pending_handoff_seek_ms = if pos_ms > 0 { Some(pos_ms) } else { None };
                        st.last_finished_seq = tel_snap.track_finished_seq;
                        st.last_load_ok_seq = tel_snap.load_ok_seq;
                        st.last_load_error_seq = tel_snap.load_error_seq;
                        reload = Some((cur, st.resolve_gen));
                    }
                }
            }
            (changed, reload)
        };
        self.send_audio(EngineCommand::SetDspSettings(sanitized));
        if quality_changed {
            self.send_audio(EngineCommand::QueueNext(None));
            if let Some((track, gen_id)) = reload_target {
                let _ = self.dispatch_track_playback(&track, gen_id);
                self.wake_monitor();
            } else if !controlling_remote && audio_started {
                self.queue_upcoming_deck_b();
                self.prefetch_upcoming_online_track();
            }
            self.sink
                .on_toast(format!("Audio quality: {}", new_quality.label()));
        }
        Ok(())
    }

    #[cfg(test)]
    pub fn record_qualified_play_for_test(
        &self,
        track_id: &str,
        artist: &str,
        listened_ms: u64,
        duration_ms: u64,
    ) -> ControllerResult<bool> {
        if !qualifies_as_play(listened_ms, duration_ms) {
            return Ok(false);
        }
        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.db
            .record_play_history(track_id, artist, unix_now_secs(), listened_ms)?;
        st.session
            .record_play_with_artist(track_id, artist, listened_ms);
        st.db.save_session_state(&st.session)?;
        Ok(true)
    }

    pub fn get_listening_stats(
        &self,
        tz_offset_secs: i64,
    ) -> ControllerResult<ListeningStatsSummary> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st.db.get_listening_stats(unix_now_secs(), tz_offset_secs)?)
    }

    pub fn get_annual_recap(
        &self,
        year: i32,
        tz_offset_secs: i64,
    ) -> ControllerResult<AnnualRecap> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st
            .db
            .get_annual_recap(year, unix_now_secs(), tz_offset_secs)?)
    }

    pub fn create_recap_top_playlist(
        &self,
        year: i32,
        tz_offset_secs: i64,
    ) -> ControllerResult<Option<Playlist>> {
        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let recap = st
            .db
            .get_annual_recap(year, unix_now_secs(), tz_offset_secs)?;
        if recap.top_tracks.is_empty() {
            return Ok(None);
        }
        let pl_id = format!("local:recap:{year}");
        let ids: Vec<String> = recap
            .top_tracks
            .iter()
            .map(|t| t.track_id.clone())
            .collect();
        let thumb = recap
            .top_tracks
            .iter()
            .find_map(|t| t.thumbnail_url.clone());
        let pl = Playlist {
            id: pl_id,
            name: format!("{year} Top Songs"),
            source: TrackSource::Local,
            etag: None,
            track_count: ids.len(),
            description: format!("Your {year} Ferric Year in Sound top tracks"),
            thumbnail_url: thumb,
        };
        st.db.ensure_recap_tracks_present(&recap.top_tracks)?;
        st.db.upsert_playlist(&pl, &ids)?;
        drop(st);
        self.sink.on_library_changed();
        self.sink
            .on_toast(format!("Saved playlist \"{year} Top Songs\""));
        Ok(Some(pl))
    }

    pub fn export_play_history_backup_json(&self) -> ControllerResult<String> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let dev_tag = match self.cfg.device_kind {
            ferric_sync::DeviceKind::Phone => format!("android:{}", self.cfg.device_id),
            _ => format!("desktop:{}", self.cfg.device_id),
        };
        Ok(st.db.export_play_history_backup_json(&dev_tag)?)
    }

    pub fn import_play_history_backup_json(&self, json_text: &str) -> ControllerResult<usize> {
        let count = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let owner = Self::active_owner_account_key(&st.accounts);
            st.db
                .import_play_history_backup_json_for_owner(&owner, json_text, unix_now_secs())?
        };
        if count > 0 {
            self.sink.on_library_changed();
        }
        self.sink
            .on_toast(format!("Restored {count} listening history entries"));
        Ok(count)
    }

    /// Reclaim idle SQLite page cache on Android `onTrimMemory`.
    pub fn trim_memory(&self) {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.db.shrink_memory();
    }

    /// Query GitHub Releases for a newer stable Ferric version relative to `current_version`.
    pub fn check_latest_release(
        &self,
        current_version: &str,
    ) -> Result<Option<(String, String, String, String)>, String> {
        let cancel = std::sync::atomic::AtomicBool::new(false);
        let found = ferric_providers::updater::check_latest_release(current_version, &cancel)?;
        Ok(found.map(|r| (r.tag, r.version, r.release_url, r.summary)))
    }

    /// Query GitHub Releases for a newer stable Android release relative to `current_version`.
    pub fn check_latest_android_release(
        &self,
        current_version: &str,
    ) -> Result<Option<(String, String, String, String)>, String> {
        let cancel = std::sync::atomic::AtomicBool::new(false);
        let found =
            ferric_providers::updater::check_latest_android_release(current_version, &cancel)?;
        Ok(found.map(|r| (r.tag, r.version, r.release_url, r.summary)))
    }

    /// Download and SHA-256 verify the matching Android `.apk` into `cache_dir/updates`.
    pub fn download_android_update_apk(
        &self,
        tag: &str,
        current_version: &str,
        preferred_abis: &[String],
    ) -> Result<String, String> {
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            return Err("Controller shut down".to_string());
        }
        let cancel = Arc::new(AtomicBool::new(false));
        {
            let mut slot = self
                .update_download_cancel
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            if let Some(prev) = slot.replace(Arc::clone(&cancel)) {
                prev.store(true, Ordering::Release);
            }
        }
        let updates_dir = self.cfg.cache_dir.join("updates");
        let tag_owned = tag.to_string();
        let res = ferric_providers::updater::download_verified_android_apk(
            tag,
            current_version,
            preferred_abis,
            &updates_dir,
            &cancel,
            |pct| {
                self.sink
                    .on_update_download_progress(tag_owned.clone(), pct.map_or(-1, i32::from));
            },
        );
        {
            let mut slot = self
                .update_download_cancel
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            if slot.as_ref().is_some_and(|cur| Arc::ptr_eq(cur, &cancel)) {
                *slot = None;
            }
        }
        res.map(|(path, _)| path.to_string_lossy().into_owned())
    }

    /// Abort any active in-app Android APK update download.
    pub fn cancel_update_download(&self) {
        let slot = self
            .update_download_cancel
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .take();
        if let Some(flag) = slot {
            flag.store(true, Ordering::Release);
        }
    }

    /// Flush session resume state, stop background monitor thread, and tear down audio cleanly.
    pub fn shutdown(&self) {
        self.cancel_update_download();
        self.monitor_sync
            .shutdown_flag
            .store(true, Ordering::Release);
        self.wake_monitor();
        let monitor_handle = self
            .monitor_handle
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .take();
        if let Some(handle) = monitor_handle
            && handle.thread().id() != thread::current().id()
        {
            let _ = handle.join();
        }
        let conn = self
            .connect
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .take();
        if let Some(conn) = conn {
            conn.shutdown();
        }
        let dropped_audio = {
            let _init_guard = self
                .audio_init_lock
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            self.audio.lock().unwrap_or_else(|p| p.into_inner()).take()
        };
        drop(dropped_audio);
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.resolve_gen = st.resolve_gen.wrapping_add(1);
            st.resolving_online_gen = None;
            st.prefetch_gen = st.prefetch_gen.wrapping_add(1);
            st.extend_queue_gen = st.extend_queue_gen.wrapping_add(1);
            st.handoff_gen = st.handoff_gen.wrapping_add(1);
            st.spotify_auth_gen = st.spotify_auth_gen.wrapping_add(1);
            st.ytm_auth_gen = st.ytm_auth_gen.wrapping_add(1);
            st.subsonic_auth_gen = st.subsonic_auth_gen.wrapping_add(1);
            st.lyrics_gen = st.lyrics_gen.wrapping_add(1);
            st.video_gen = st.video_gen.wrapping_add(1);
            st.home_gen = st.home_gen.wrapping_add(1);
            st.search_gen = st.search_gen.wrapping_add(1);
            st.detail_gen = st.detail_gen.wrapping_add(1);
            st.pending_advance_after_extend = false;
            st.is_extending_queue = false;
            let _ = Self::flush_play_tracker_locked(&mut st, false);
            let _ = st.db.save_session_state(&st.session);
            st.db.shrink_memory_aggressive();
        }
    }

    fn monitor_tick(self: &Arc<Self>) -> bool {
        let snap = self.telemetry();
        let mut track_changed: Option<MonitorTrackChange> = None;
        let mut backfilled_now_playing: Option<Track> = None;
        let mut sleep_expired = false;
        let mut load_error_fired = false;
        let mut seek_error_fired = false;
        let mut load_ok_cleared_buffering = false;
        let mut library_changed = false;
        let mut recents_changed = false;
        let emit_telemetry;
        let awaiting_load;

        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if snap.load_ok_seq != st.last_load_ok_seq {
                st.last_load_ok_seq = snap.load_ok_seq;
                if st.awaiting_local_load {
                    st.awaiting_local_load = false;
                    st.pending_handoff_seek_ms = None;
                    // Discard any stale EOF seq from the previous track that arrived before the new load opened.
                    st.last_finished_seq = snap.track_finished_seq;
                    load_ok_cleared_buffering = true;
                }
            }
            if snap.load_error_seq != st.last_load_error_seq {
                st.last_load_error_seq = snap.load_error_seq;
                st.awaiting_local_load = false;
                st.was_playing_last_tick = false;
                st.play_tracker = None;
                st.last_finished_seq = snap.track_finished_seq;
                load_error_fired = true;
            }
            if snap.seek_error_seq != st.last_seek_error_seq {
                st.last_seek_error_seq = snap.seek_error_seq;
                seek_error_fired = true;
            }
            if snap.duration_ms > 0
                && let Some(cur) = st.queue.backfill_current_duration(snap.duration_ms)
            {
                if let Some(tracker) = &mut st.play_tracker
                    && tracker.track.id == cur.id
                {
                    if tracker.duration_ms == 0 {
                        tracker.duration_ms = snap.duration_ms;
                    }
                    tracker.track.duration_ms = snap.duration_ms;
                }
                backfilled_now_playing = Some(cur);
            }
            let now = Instant::now();
            let elapsed_ms = st
                .last_tick_at
                .map(|prev| {
                    u64::try_from(now.saturating_duration_since(prev).as_millis())
                        .unwrap_or(200)
                        .clamp(1, 2_000)
                })
                .unwrap_or(200);
            st.last_tick_at = Some(now);

            if let Some(end_at) = st.sleep_timer_end
                && now >= end_at
            {
                st.sleep_timer_end = None;
                sleep_expired = true;
            }

            let actively_playing = snap.is_playing && !snap.device_lost && !st.awaiting_local_load;
            if st.was_playing_last_tick
                && actively_playing
                && let Some(mut tracker) = st.play_tracker.take()
            {
                let speed = f64::from(st.dsp.playback_speed.clamp(0.5, 2.0));
                let content_delta = ((elapsed_ms as f64) * speed).round().max(1.0) as u64;
                tracker.wall_listened_ms = tracker.wall_listened_ms.saturating_add(elapsed_ms);
                tracker.content_listened_ms =
                    tracker.content_listened_ms.saturating_add(content_delta);
                let dur = if tracker.duration_ms > 0 {
                    tracker.duration_ms
                } else {
                    snap.duration_ms
                };
                if !tracker.logged && qualifies_as_play(tracker.content_listened_ms, dur) {
                    tracker.logged = true;
                    let credited = tracker.wall_listened_ms;
                    tracker.credited_wall_ms = credited;
                    let _ = st.db.upsert_recent_track_meta(&tracker.track);
                    let owner = Self::active_owner_account_key(&st.accounts);
                    let dev_tag = match self.cfg.device_kind {
                        ferric_sync::DeviceKind::Phone => format!("android:{}", self.cfg.device_id),
                        _ => format!("desktop:{}", self.cfg.device_id),
                    };
                    tracker.db_history_row_id = st
                        .db
                        .record_play_history_rich(
                            &tracker.track,
                            &dev_tag,
                            &owner,
                            unix_now_secs(),
                            credited,
                        )
                        .ok()
                        .flatten();
                    st.session.record_play_with_artist(
                        &tracker.track.id,
                        &tracker.track.artist,
                        credited,
                    );
                    let _ = st.db.save_session_state(&st.session);
                    library_changed = true;
                }
                st.play_tracker = Some(tracker);
            }

            if !st.awaiting_local_load && snap.track_finished_seq != st.last_finished_seq {
                st.last_finished_seq = snap.track_finished_seq;
                if Self::flush_play_tracker_locked(&mut st, true) {
                    library_changed = true;
                }
                let next_t = st.queue.next_track().cloned();
                let display_t = next_t.clone().or_else(|| st.queue.current().cloned());
                st.resolve_gen = st.resolve_gen.wrapping_add(1);
                st.paused_while_resolving = false;
                st.pending_handoff_seek_ms = None;
                if next_t.is_some() && !snap.auto_transitioned {
                    st.awaiting_local_load = true;
                }
                let upcoming: Vec<Track> = st
                    .queue
                    .peek_upcoming(UP_NEXT_EMIT_LIMIT)
                    .into_iter()
                    .cloned()
                    .collect();
                st.play_tracker = next_t.as_ref().cloned().map(ActivePlayTracker::new);
                if let Some(ref next_track) = next_t
                    && Self::remember_current_track_locked(&mut st, next_track)
                {
                    recents_changed = true;
                }
                track_changed = Some(MonitorTrackChange {
                    next_track: next_t,
                    display_track: display_t,
                    up_next: upcoming,
                    auto_transitioned: snap.auto_transitioned,
                    gen_id: st.resolve_gen,
                });
            }
            st.was_playing_last_tick = actively_playing;

            // Avoid redundant JNI callbacks every 5s while playback is idle/paused.
            if snap.is_playing
                || track_changed.is_some()
                || sleep_expired
                || load_error_fired
                || seek_error_fired
                || load_ok_cleared_buffering
            {
                st.last_emitted_idle = false;
                emit_telemetry = true;
            } else if !st.last_emitted_idle {
                st.last_emitted_idle = true;
                emit_telemetry = true;
            } else {
                emit_telemetry = false;
            }
            awaiting_load = st.awaiting_local_load;
        }

        if library_changed || recents_changed {
            self.sink.on_library_changed();
        }
        if library_changed {
            self.trigger_cloud_history_sync(false, false);
        }

        if load_error_fired {
            let reason = self
                .last_audio_error()
                .unwrap_or_else(|| "Unable to decode audio track".to_string());
            let friendly = ferric_core::errors::humanize_error(&reason, Some("play audio"));
            self.sink.on_toast(format!("Playback failed: {friendly}"));
            self.push_connect_playback_snapshot_override(Some(false), Some(0));
        } else if seek_error_fired || (load_ok_cleared_buffering && track_changed.is_none()) {
            self.push_connect_playback_snapshot();
        }

        if sleep_expired {
            self.pause_local_only();
            self.sink
                .on_toast("Sleep timer finished; playback paused".to_string());
        }

        if let Some(cur) = backfilled_now_playing {
            self.sink.on_now_playing(Some(cur));
        }

        if emit_telemetry {
            self.sink.on_telemetry(snap);
        }

        if let Some(MonitorTrackChange {
            next_track,
            display_track,
            up_next,
            auto_transitioned,
            gen_id,
        }) = track_changed
        {
            let should_extend = {
                let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                should_auto_extend_queue(
                    st.queue.len(),
                    &st.queue_context,
                    st.queue.repeat,
                    up_next.len(),
                    6,
                    display_track.as_ref(),
                )
            };
            self.sink.on_now_playing(display_track);
            self.sink.on_queue_changed(up_next);
            let mut immediate_local = auto_transitioned;
            let has_next_track = next_track.is_some();
            if auto_transitioned {
                self.queue_upcoming_deck_b();
                self.prefetch_upcoming_online_track();
            } else if let Some(t) = next_track {
                immediate_local = self.dispatch_track_playback(&t, gen_id).unwrap_or(false);
            }
            if should_extend {
                if !has_next_track {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.pending_advance_after_extend = true;
                }
                if !self.extend_queue_up_next() && !has_next_track {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    if !st.is_extending_queue {
                        st.pending_advance_after_extend = false;
                    }
                }
            }
            if immediate_local {
                self.push_connect_playback_snapshot();
            } else {
                self.push_connect_playback_snapshot_override(Some(false), Some(0));
            }
        } else if snap.is_playing {
            let should_sync = {
                let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                st.connect_sync_ticks = st.connect_sync_ticks.wrapping_add(1);
                st.connect_sync_ticks.is_multiple_of(5)
            };
            if should_sync {
                self.push_connect_playback_snapshot();
            }
        }

        snap.is_playing || awaiting_load || self.sleep_timer_remaining_secs() > 0
    }
}

fn monitor_loop(weak: Weak<FerricController>, mon_sync: Arc<MonitorSync>) {
    let mut idle_settled = false;
    loop {
        if mon_sync.shutdown_flag.load(Ordering::Acquire) {
            return;
        }
        // Clear any pending wake BEFORE sampling controller state so a concurrent `wake_monitor()`
        // firing between `monitor_tick()` and re-acquiring `wake_lock` is never lost.
        {
            let mut guard = mon_sync.wake_lock.lock().unwrap_or_else(|p| p.into_inner());
            *guard = false;
        }
        let active = {
            let Some(ctrl) = weak.upgrade() else {
                return;
            };
            ctrl.monitor_tick()
        };
        if mon_sync.shutdown_flag.load(Ordering::Acquire) {
            return;
        }
        if active {
            idle_settled = false;
            thread::sleep(Duration::from_millis(200));
        } else {
            let mut guard = mon_sync.wake_lock.lock().unwrap_or_else(|p| p.into_inner());
            if *guard {
                idle_settled = false;
                continue;
            }
            if !idle_settled {
                let (next_g, _) = mon_sync
                    .wake_cv
                    .wait_timeout(guard, Duration::from_secs(2))
                    .unwrap_or_else(|p| p.into_inner());
                guard = next_g;
                idle_settled = !*guard;
            } else {
                while !*guard && !mon_sync.shutdown_flag.load(Ordering::Acquire) {
                    guard = mon_sync
                        .wake_cv
                        .wait(guard)
                        .unwrap_or_else(|p| p.into_inner());
                }
                idle_settled = false;
            }
        }
    }
}

impl Drop for FerricController {
    fn drop(&mut self) {
        self.shutdown();
    }
}

struct UpNextProfile<'a> {
    seed_locale: MusicLocale,
    seed_title: &'a str,
    existing_ids: &'a HashSet<String>,
    existing_cores: &'a [String],
    tail_artists: &'a [String],
    tail_album: &'a str,
    track_scores: &'a HashMap<String, i32>,
    artist_scores: &'a HashMap<String, i32>,
    recent_cooldown_ids: &'a HashSet<String>,
    limit: usize,
}

fn locale_cohesive_for_up_next(seed_locale: MusicLocale, cand_locale: MusicLocale) -> bool {
    cand_locale == seed_locale
        || (seed_locale == MusicLocale::Indonesian && cand_locale == MusicLocale::GlobalEn)
}

fn select_habit_bridge_seed(
    library_pool: &[Track],
    anchor: &Track,
    seed_locale: MusicLocale,
    existing_ids: &HashSet<String>,
    recent_cooldown_ids: &HashSet<String>,
    track_scores: &HashMap<String, i32>,
    artist_scores: &HashMap<String, i32>,
) -> Option<Track> {
    let anchor_artist = primary_artist_key(&anchor.artist);
    let anchor_core = normalize_core_title(&anchor.title);
    let mut ranked: Vec<(i32, &Track)> = Vec::new();
    for t in library_pool {
        if t.id == anchor.id
            || existing_ids.contains(&t.id)
            || recent_cooldown_ids.contains(&t.id)
            || is_low_quality_radio_candidate(&t.title, &t.artist, &anchor.title, t.duration_ms)
        {
            continue;
        }
        let artist_key = primary_artist_key(&t.artist);
        if artist_key.is_empty() || artist_key == anchor_artist {
            continue;
        }
        let cand_core = normalize_core_title(&t.title);
        if !anchor_core.is_empty()
            && !cand_core.is_empty()
            && is_same_song_variant(&anchor_core, &cand_core)
        {
            continue;
        }
        let cand_locale = detect_track_locale(&t.title, &t.artist, &t.album);
        if !locale_cohesive_for_up_next(seed_locale, cand_locale) {
            continue;
        }
        let track_aff = track_scores.get(&t.id).copied().unwrap_or(0).min(38);
        let artist_aff = artist_scores.get(&artist_key).copied().unwrap_or(0).min(34);
        let score = (if t.liked { 26 } else { 8 })
            + (if cand_locale == seed_locale { 16 } else { 0 })
            + track_aff
            + artist_aff
            + (if t.youtube_video_id.is_some() { 10 } else { 0 });
        ranked.push((score, t));
    }
    if ranked.is_empty() {
        return None;
    }
    ranked.sort_by_key(|a| std::cmp::Reverse(a.0));
    let top_n = ranked.len().min(3);
    let idx = if top_n <= 1 {
        0
    } else {
        fastrand::usize(..top_n)
    };
    Some(ranked[idx].1.clone())
}

/// Score and sequence Up Next candidates using multi-seed radio discovery paired with personal
/// listening-history affinity (~25% mix) and strict 3-slot artist cooldown separation.
fn sequence_spotify_up_next(
    radio_pools: &[Vec<Track>],
    library_pool: Vec<Track>,
    profile: &UpNextProfile<'_>,
) -> Vec<Track> {
    let seed_core = normalize_core_title(profile.seed_title);
    let mut seen_ids: HashSet<String> = HashSet::with_capacity(64);
    let mut seen_cores: Vec<String> = Vec::with_capacity(64);

    struct RankedCand {
        track: Track,
        artist_key: String,
        album_low: String,
        score: i32,
        hits: usize,
        from_affinity: bool,
    }

    let mut by_id: HashMap<String, RankedCand> = HashMap::with_capacity(64);

    let is_duplicate_variant = |core: &str, extras: &[String]| -> bool {
        if core.is_empty() {
            return false;
        }
        if is_same_song_variant(&seed_core, core) {
            return true;
        }
        profile
            .existing_cores
            .iter()
            .chain(extras.iter())
            .any(|ec| is_same_song_variant(ec, core))
    };

    for (pool_idx, pool) in radio_pools.iter().enumerate() {
        let mut seen_in_pool: HashSet<&str> = HashSet::with_capacity(pool.len());
        for (rank, t) in pool.iter().enumerate() {
            if profile.existing_ids.contains(&t.id)
                || !seen_in_pool.insert(t.id.as_str())
                || is_low_quality_radio_candidate(
                    &t.title,
                    &t.artist,
                    profile.seed_title,
                    t.duration_ms,
                )
            {
                continue;
            }
            let cand_locale = detect_track_locale(&t.title, &t.artist, &t.album);
            let artist_key = primary_artist_key(&t.artist);
            let locale_score = if cand_locale == profile.seed_locale {
                26
            } else if profile.seed_locale == MusicLocale::Indonesian
                && cand_locale == MusicLocale::GlobalEn
            {
                6
            } else if profile.seed_locale == MusicLocale::GlobalEn
                && cand_locale == MusicLocale::Indonesian
            {
                -44
            } else {
                -28
            };
            let rank_score = 32_i32.saturating_sub(rank as i32).max(4);
            let artist_aff =
                (profile.artist_scores.get(&artist_key).copied().unwrap_or(0) / 2).min(28);
            let track_aff = profile
                .track_scores
                .get(&t.id)
                .copied()
                .unwrap_or(0)
                .min(18);
            let recent_pen = if profile.recent_cooldown_ids.contains(&t.id) {
                -28
            } else {
                0
            };
            let affinity_score = artist_aff + track_aff + recent_pen + if t.liked { 12 } else { 0 };
            let anchor_bonus = if pool_idx == 0 { 10 } else { 4 };

            let entry = by_id.entry(t.id.clone()).or_insert_with(|| RankedCand {
                track: t.clone(),
                artist_key,
                album_low: t.album.trim().to_ascii_lowercase(),
                score: fastrand::i32(-4..=6),
                hits: 0,
                from_affinity: false,
            });
            entry.hits += 1;
            let consensus = if entry.hits >= 2 { 24 } else { 0 };
            entry.score += rank_score + locale_score + affinity_score + anchor_bonus + consensus;
        }
    }

    // Inject personal affinity bridges (~25% mix) from locale-cohesive history/liked tracks
    let mut lib_candidates: Vec<(i32, Track)> = Vec::with_capacity(48);
    for t in library_pool {
        if profile.existing_ids.contains(&t.id)
            || by_id.contains_key(&t.id)
            || is_low_quality_radio_candidate(
                &t.title,
                &t.artist,
                profile.seed_title,
                t.duration_ms,
            )
        {
            continue;
        }
        let loc = detect_track_locale(&t.title, &t.artist, &t.album);
        if !locale_cohesive_for_up_next(profile.seed_locale, loc) {
            continue;
        }
        let ak = primary_artist_key(&t.artist);
        let artist_aff = profile.artist_scores.get(&ak).copied().unwrap_or(0).min(28);
        let track_aff = profile
            .track_scores
            .get(&t.id)
            .copied()
            .unwrap_or(0)
            .min(28);
        let recent_pen = if profile.recent_cooldown_ids.contains(&t.id) {
            -36
        } else {
            0
        };
        let s = (if t.liked { 24 } else { 6 })
            + (if loc == profile.seed_locale { 20 } else { 4 })
            + artist_aff
            + track_aff
            + recent_pen
            + fastrand::i32(0..=10);
        lib_candidates.push((s, t));
    }
    lib_candidates.sort_by_key(|a| std::cmp::Reverse(a.0));
    for (score, t) in lib_candidates.into_iter().take(16) {
        let ak = primary_artist_key(&t.artist);
        let alb = t.album.trim().to_ascii_lowercase();
        by_id.insert(
            t.id.clone(),
            RankedCand {
                track: t,
                artist_key: ak,
                album_low: alb,
                score,
                hits: 1,
                from_affinity: true,
            },
        );
    }

    let mut radio_bucket: Vec<RankedCand> = Vec::with_capacity(by_id.len());
    let mut affinity_bucket: Vec<RankedCand> = Vec::with_capacity(16);
    for c in by_id.into_values() {
        if c.from_affinity {
            affinity_bucket.push(c);
        } else {
            radio_bucket.push(c);
        }
    }
    radio_bucket.sort_by_key(|c| std::cmp::Reverse(c.score));
    affinity_bucket.sort_by_key(|c| std::cmp::Reverse(c.score));

    let mut artist_window: VecDeque<String> = VecDeque::with_capacity(4);
    let tail_start = profile.tail_artists.len().saturating_sub(3);
    for a in &profile.tail_artists[tail_start..] {
        artist_window.push_back(a.clone());
    }
    let mut prev_album = profile.tail_album.to_string();
    let mut out = Vec::with_capacity(profile.limit);

    let pop_next_coherent = |bucket: &mut Vec<RankedCand>,
                             window: &VecDeque<String>,
                             prev_alb: &str,
                             seen_id_set: &HashSet<String>,
                             seen_core_list: &[String],
                             strict_cooldown: usize|
     -> Option<RankedCand> {
        let idx = bucket.iter().position(|c| {
            if seen_id_set.contains(&c.track.id) {
                return false;
            }
            let core = normalize_core_title(&c.track.title);
            if is_duplicate_variant(&core, seen_core_list) {
                return false;
            }
            let cooldown_violation = !c.artist_key.is_empty()
                && window
                    .iter()
                    .rev()
                    .take(strict_cooldown)
                    .any(|w| *w == c.artist_key);
            if cooldown_violation {
                return false;
            }
            if strict_cooldown >= 2
                && !prev_alb.is_empty()
                && !c.album_low.is_empty()
                && c.album_low == prev_alb
            {
                return false;
            }
            true
        });
        idx.map(|i| bucket.remove(i))
    };

    // Blended cadence: slots 0..1 cohesive radio discovery -> slot 2 habitual taste track -> repeat
    let mut slot = 0usize;
    while out.len() < profile.limit && (!radio_bucket.is_empty() || !affinity_bucket.is_empty()) {
        let prefer_affinity =
            slot % 4 == 2 && !affinity_bucket.is_empty() && !radio_bucket.is_empty();
        let picked = if prefer_affinity {
            pop_next_coherent(
                &mut affinity_bucket,
                &artist_window,
                &prev_album,
                &seen_ids,
                &seen_cores,
                3,
            )
            .or_else(|| {
                pop_next_coherent(
                    &mut radio_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    3,
                )
            })
            .or_else(|| {
                pop_next_coherent(
                    &mut affinity_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    1,
                )
            })
            .or_else(|| {
                pop_next_coherent(
                    &mut radio_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    1,
                )
            })
        } else {
            pop_next_coherent(
                &mut radio_bucket,
                &artist_window,
                &prev_album,
                &seen_ids,
                &seen_cores,
                3,
            )
            .or_else(|| {
                pop_next_coherent(
                    &mut affinity_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    3,
                )
            })
            .or_else(|| {
                pop_next_coherent(
                    &mut radio_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    1,
                )
            })
            .or_else(|| {
                pop_next_coherent(
                    &mut affinity_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    1,
                )
            })
        }
        .or_else(|| {
            if out.is_empty() {
                pop_next_coherent(
                    &mut radio_bucket,
                    &artist_window,
                    &prev_album,
                    &seen_ids,
                    &seen_cores,
                    0,
                )
            } else {
                None
            }
        });

        let Some(cand) = picked else {
            break;
        };
        let core = normalize_core_title(&cand.track.title);
        if !core.is_empty() {
            seen_cores.push(core);
        }
        seen_ids.insert(cand.track.id.clone());
        if !cand.artist_key.is_empty() {
            if artist_window.len() >= 3 {
                artist_window.pop_front();
            }
            artist_window.push_back(cand.artist_key);
        }
        if !cand.album_low.is_empty() {
            prev_album = cand.album_low;
        }
        out.push(cand.track);
        slot += 1;
    }

    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[derive(Default)]
    struct RecordingSink {
        now_playing: Mutex<Vec<Option<String>>>,
        toasts: Mutex<Vec<String>>,
        telemetry_count: std::sync::atomic::AtomicUsize,
        library_updates: std::sync::atomic::AtomicUsize,
    }

    impl ControllerEventSink for RecordingSink {
        fn on_telemetry(&self, _telemetry: TelemetrySnapshot) {
            self.telemetry_count
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        }

        fn on_now_playing(&self, track: Option<Track>) {
            self.now_playing.lock().unwrap().push(track.map(|t| t.id));
        }

        fn on_library_changed(&self) {
            self.library_updates
                .fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        }

        fn on_toast(&self, message: String) {
            self.toasts.lock().unwrap().push(message);
        }
    }

    fn temp_cfg(label: &str) -> (PathBuf, ControllerConfig) {
        let root = std::env::temp_dir().join(format!(
            "ferric_ctrl_{label}_{}_{}",
            std::process::id(),
            fastrand::u64(..)
        ));
        let cfg = ControllerConfig {
            data_dir: root.join("data"),
            cache_dir: root.join("cache"),
            device_id: format!("test_dev_{label}"),
            device_name: "Test Phone".to_string(),
            device_kind: ferric_sync::DeviceKind::Phone,
            enable_connect: false,
            headless_audio: true,
        };
        (root, cfg)
    }

    #[test]
    fn controller_starts_lazily_without_audio_engine_and_loads_demo_tracks() {
        let (root, cfg) = temp_cfg("lazy");
        let sink = Arc::new(RecordingSink::default());
        let ctrl = FerricController::new(cfg, Arc::clone(&sink) as Arc<dyn ControllerEventSink>)
            .expect("new controller");

        assert!(
            !ctrl.is_audio_started(),
            "AudioEngine must NOT start during controller construction"
        );
        let seeded = ctrl.ensure_demo_seed().expect("seed demo");
        assert_eq!(seeded, 4);
        assert_eq!(ctrl.list_songs("").expect("list songs").len(), 4);
        assert!(
            !ctrl.is_audio_started(),
            "Seeding and listing library must not start AudioEngine"
        );
        assert!(
            sink.library_updates
                .load(std::sync::atomic::Ordering::Relaxed)
                >= 1
        );

        ctrl.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn controller_plays_queue_advances_tracks_and_emits_events() {
        let (root, cfg) = temp_cfg("play");
        let sink = Arc::new(RecordingSink::default());
        let ctrl = FerricController::new(cfg, Arc::clone(&sink) as Arc<dyn ControllerEventSink>)
            .expect("new controller");
        ctrl.ensure_demo_seed().expect("seed");
        let songs = ctrl.list_songs("").expect("songs");
        assert!(songs.len() >= 2);

        ctrl.play_queue(songs.clone(), 0, "Demo".to_string())
            .expect("play_queue");
        assert!(ctrl.is_audio_started());
        assert_eq!(
            ctrl.current_track().map(|t| t.id),
            Some(songs[0].id.clone())
        );

        let mut playing = false;
        for _ in 0..80 {
            if ctrl.telemetry().is_playing {
                playing = true;
                break;
            }
            thread::sleep(Duration::from_millis(15));
        }
        assert!(playing, "controller must start playing track 0");

        ctrl.next().expect("next track");
        assert_eq!(
            ctrl.current_track().map(|t| t.id),
            Some(songs[1].id.clone())
        );
        ctrl.prev().expect("prev track");
        assert_eq!(
            ctrl.current_track().map(|t| t.id),
            Some(songs[0].id.clone())
        );

        let events = sink.now_playing.lock().unwrap().clone();
        assert!(events.contains(&Some(songs[0].id.clone())));
        assert!(events.contains(&Some(songs[1].id.clone())));

        ctrl.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn controller_records_qualified_play_history_and_persists_session_on_shutdown() {
        let (root, cfg) = temp_cfg("persist");
        let sink = Arc::new(RecordingSink::default());
        let ctrl = FerricController::new(
            cfg.clone(),
            Arc::clone(&sink) as Arc<dyn ControllerEventSink>,
        )
        .expect("ctrl");

        assert!(
            !ctrl
                .record_qualified_play_for_test("t1", "Bruno Mars", 12_000, 180_000)
                .expect("short play rejected")
        );
        assert!(
            ctrl.record_qualified_play_for_test("t1", "Bruno Mars", 45_000, 180_000)
                .expect("qualified play recorded")
        );

        let stats = ctrl.get_listening_stats(0).expect("stats");
        assert_eq!(stats.total_plays, 1);
        assert_eq!(stats.current_streak_days, 1);

        let mut theme = ThemeConfig::liquid_glass();
        theme.editorial_mode = true;
        ctrl.set_theme(theme).expect("save theme");
        ctrl.set_volume(0.65);
        ctrl.shutdown();

        // Reopen on the same directory and verify persisted theme & stats survive restart.
        let ctrl2 = FerricController::new(cfg, sink).expect("reopen ctrl");
        assert_eq!(ctrl2.get_theme().player_layout, "full_bleed");
        assert!(ctrl2.get_theme().editorial_mode);
        assert_eq!(ctrl2.get_listening_stats(0).expect("stats2").total_plays, 1);
        ctrl2.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn controller_scans_local_entries_searches_groups_and_manages_playlists_and_queue() {
        use crate::types::LocalScanEntry;
        use ferric_core::collections::{DetailSortOrder, PlaylistSortOrder, PlaylistSourceFilter};

        let (root, cfg) = temp_cfg("m2_lib");
        let sink = Arc::new(RecordingSink::default());
        let ctrl = FerricController::new(cfg, Arc::clone(&sink) as Arc<dyn ControllerEventSink>)
            .expect("ctrl");

        let scanned = ctrl
            .scan_local_entries(vec![
                LocalScanEntry {
                    uri: "content://media/external/audio/media/101".to_string(),
                    title: "Midnight Tape".to_string(),
                    artist: "Lively Studio".to_string(),
                    album: "Analog Nights".to_string(),
                    duration_ms: 210_000,
                    codec: "FLAC".to_string(),
                    sample_rate: 96_000,
                    bit_depth: 24,
                    bitrate_kbps: 2400,
                },
                LocalScanEntry {
                    uri: "content://media/external/audio/media/102".to_string(),
                    title: "Dawn Chorus".to_string(),
                    artist: "Lively Studio".to_string(),
                    album: "Analog Nights".to_string(),
                    duration_ms: 195_000,
                    codec: "FLAC".to_string(),
                    sample_rate: 48_000,
                    bit_depth: 24,
                    bitrate_kbps: 1500,
                },
            ])
            .expect("scan local");
        assert_eq!(scanned, 2);
        assert_eq!(ctrl.list_local_songs().expect("local").len(), 2);
        assert_eq!(ctrl.list_albums().expect("albums").len(), 1);
        assert_eq!(ctrl.list_artists().expect("artists").len(), 1);

        let hits = ctrl
            .instant_search_local("midnight lively")
            .expect("instant search");
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].title, "Midnight Tape");

        let liked_now = ctrl.toggle_like(&hits[0].id).expect("like");
        assert!(liked_now);
        assert_eq!(ctrl.list_liked_songs().expect("liked").len(), 1);

        let all_songs = ctrl.list_songs("").expect("songs");
        let pl = ctrl
            .create_playlist(
                "Studio Mix".to_string(),
                "Hi-Res".to_string(),
                vec![
                    all_songs[0].id.clone(),
                    all_songs[1].id.clone(),
                    all_songs[0].id.clone(),
                ],
            )
            .expect("create pl");
        let removed_dups = ctrl.deduplicate_playlist(pl.id.clone()).expect("dedup");
        assert_eq!(removed_dups, 1);

        let detail = ctrl
            .get_playlist_detail(&pl.id, DetailSortOrder::Title)
            .expect("detail");
        assert_eq!(detail.tracks.len(), 2);
        assert_eq!(detail.tracks[0].title, "Dawn Chorus");

        let csv = ctrl.format_share_csv(&detail.tracks);
        let imported = ctrl
            .import_playlist_text("CSV Copy".to_string(), csv)
            .expect("import csv");
        assert_eq!(imported.track_count, 2);

        let filtered = ctrl
            .list_playlists_filtered(PlaylistSourceFilter::Local, PlaylistSortOrder::NameAZ)
            .expect("filtered");
        assert_eq!(filtered.len(), 2);
        assert_eq!(filtered[0].name, "CSV Copy");

        // Queue editing: play_next, move_up/down, remove, save, copy.
        ctrl.play_next(all_songs[0].clone());
        ctrl.append_to_queue(all_songs[1].clone());
        let saved_q = ctrl
            .save_queue_as_playlist("Saved Q".to_string())
            .expect("save queue");
        assert_eq!(saved_q.track_count, 2);
        assert!(ctrl.copy_queue_tracklist().contains("Ferric Queue"));
        ctrl.clear_up_next();
        ctrl.play_next(all_songs[0].clone());
        ctrl.stop_playback();
        assert!(ctrl.current_track().is_none());
        assert!(ctrl.up_next(10).is_empty());

        ctrl.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn spotify_up_next_sequencer_enforces_cooldown_variants_and_mix() {
        let mk = |id: &str, title: &str, artist: &str, album: &str, liked: bool| Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: album.to_string(),
            duration_ms: 210_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some(id.to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked,
        };

        let radio_pool = vec![
            mk("r0", "[Playlist] Long Mix 1 Hour", "Spammer", "Mix", false),
            mk(
                "r1",
                "Glimpse of Us (Official Video)",
                "Joji",
                "Smithereens",
                false,
            ),
            mk("r2", "Sanctuary", "Joji", "Nectar", false),
            mk("r3", "Slow Dancing in the Dark", "Joji", "BALLADS 1", false),
            mk("r4", "Attention", "Charlie Puth", "Voicenotes", false),
            mk(
                "r5",
                "Espresso",
                "Sabrina Carpenter",
                "Short n' Sweet",
                false,
            ),
            mk("r6", "Kill Bill", "SZA", "SOS", false),
            mk("r7", "Die For You", "The Weeknd", "Starboy", false),
        ];
        let lib_pool = vec![
            mk("l1", "Back to Friends", "sombr", "Singles", true),
            mk("l2", "Glimpse of Us", "Joji", "Smithereens", true),
        ];

        let existing_ids: HashSet<String> = ["cur"].into_iter().map(String::from).collect();
        let existing_cores = vec!["glimpse of us".to_string()];
        let tail_artists = vec!["joji".to_string()];
        let track_scores = HashMap::new();
        let mut artist_scores = HashMap::new();
        artist_scores.insert("sombr".to_string(), 32);
        let recent_cooldown = HashSet::new();

        let seq = sequence_spotify_up_next(
            &[radio_pool],
            lib_pool,
            &UpNextProfile {
                seed_locale: MusicLocale::GlobalEn,
                seed_title: "Glimpse of Us",
                existing_ids: &existing_ids,
                existing_cores: &existing_cores,
                tail_artists: &tail_artists,
                tail_album: "",
                track_scores: &track_scores,
                artist_scores: &artist_scores,
                recent_cooldown_ids: &recent_cooldown,
                limit: 10,
            },
        );

        assert!(!seq.iter().any(|t| t.title.contains("[Playlist]")));
        assert!(!seq.iter().any(|t| t.id == "r1" || t.id == "l2"));
        assert!(seq.iter().any(|t| t.id == "l1"));
        for w in seq.windows(2) {
            assert_ne!(
                primary_artist_key(&w[0].artist),
                primary_artist_key(&w[1].artist),
                "consecutive tracks must enforce artist cooldown: {} vs {}",
                w[0].artist,
                w[1].artist
            );
        }

        // Verify chronological tail_artists [oldest, ..., newest] enforces cooldown on newest tail artist
        let tail_chronological = vec![
            "charlie puth".to_string(),
            "sabrina carpenter".to_string(),
            "joji".to_string(),
        ];
        let seq_tail = sequence_spotify_up_next(
            &[vec![
                mk("t1", "Sanctuary", "Joji", "Nectar", false),
                mk("t2", "Kill Bill", "SZA", "SOS", false),
            ]],
            Vec::new(),
            &UpNextProfile {
                seed_locale: MusicLocale::GlobalEn,
                seed_title: "Glimpse of Us",
                existing_ids: &existing_ids,
                existing_cores: &existing_cores,
                tail_artists: &tail_chronological,
                tail_album: "",
                track_scores: &track_scores,
                artist_scores: &artist_scores,
                recent_cooldown_ids: &recent_cooldown,
                limit: 2,
            },
        );
        assert_eq!(
            seq_tail.first().map(|t| t.id.as_str()),
            Some("t2"),
            "newest tail artist ('joji') must not immediately repeat as first sequenced track"
        );

        // Personal habit bridge seed skips recent cooldown tracks, anchor artist, and mismatched locales
        let anchor = mk("cur", "Infinity", "Jaymes Young", "Feel Something", false);
        let mut id_song = mk("id_top", "Hati-Hati di Jalan", "Tulus", "Manusia", true);
        id_song.id = "yt:video:tulus1".to_string();
        let recent_en = mk("rec_en", "Just Played Hit", "Bruno Mars", "Single", true);
        let fav_en = mk("fav_en", "Die With A Smile", "Lady Gaga", "Mayhem", true);
        let mut cooldown = HashSet::new();
        cooldown.insert("rec_en".to_string());
        let mut ts = HashMap::new();
        ts.insert("fav_en".to_string(), 40);
        let mut as_map = HashMap::new();
        as_map.insert("lady gaga".to_string(), 45);
        let bridge = select_habit_bridge_seed(
            &[id_song, recent_en, fav_en],
            &anchor,
            MusicLocale::GlobalEn,
            &existing_ids,
            &cooldown,
            &ts,
            &as_map,
        );
        assert_eq!(bridge.as_ref().map(|t| t.id.as_str()), Some("fav_en"));
    }

    #[test]
    fn shutdown_releases_connect_mutex_before_joining_connect_worker() {
        let (root, mut cfg) = temp_cfg("shutdown");
        cfg.enable_connect = true;
        let sink = Arc::new(RecordingSink::default());
        let controller = FerricController::new(cfg, sink).expect("create controller");

        let reader_ctrl = Arc::clone(&controller);
        let done = Arc::new(AtomicBool::new(false));
        let done_reader = Arc::clone(&done);
        let reader = thread::spawn(move || {
            while !done_reader.load(Ordering::Acquire) {
                let _ = reader_ctrl.connect_get_qr_uri();
                thread::yield_now();
            }
        });

        let (tx, rx) = std::sync::mpsc::channel();
        let shut_ctrl = Arc::clone(&controller);
        let shutter = thread::spawn(move || {
            shut_ctrl.shutdown();
            let _ = tx.send(());
        });

        rx.recv_timeout(Duration::from_secs(5))
            .expect("FerricController::shutdown() deadlocked on connect mutex");
        done.store(true, Ordering::Release);
        let _ = shutter.join();
        let _ = reader.join();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn invalid_local_file_emits_playback_failed_toast_and_clears_playing() {
        let (root, cfg) = temp_cfg("bad_local_file");
        std::fs::create_dir_all(&root).expect("create test root");
        let bad_wav = root.join("broken.wav");
        std::fs::write(&bad_wav, b"not-a-valid-wav-file").expect("write broken wav");

        let sink = Arc::new(RecordingSink::default());
        let sink_dyn: Arc<dyn ControllerEventSink> =
            Arc::clone(&sink) as Arc<dyn ControllerEventSink>;
        let controller = FerricController::new(cfg, sink_dyn).expect("create controller");
        let bad_track = Track {
            id: "local:broken".to_string(),
            title: "Broken File".to_string(),
            artist: "Tester".to_string(),
            album: "Album".to_string(),
            duration_ms: 10_000,
            path: Some(bad_wav),
            source: TrackSource::Local,
            codec: "WAV".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 1411,
            isrc: None,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        controller
            .play_queue(vec![bad_track], 0, "Test".to_string())
            .expect("play broken track");

        let mut saw_error_toast = false;
        for _ in 0..50 {
            if sink
                .toasts
                .lock()
                .unwrap()
                .iter()
                .any(|m| m.starts_with("Playback failed:"))
            {
                saw_error_toast = true;
                break;
            }
            thread::sleep(Duration::from_millis(50));
        }
        assert!(
            saw_error_toast,
            "corrupt local file must emit 'Playback failed:' toast, got: {:?}",
            sink.toasts.lock().unwrap()
        );
        assert!(
            !controller.telemetry().is_playing,
            "corrupt file must leave engine paused"
        );

        controller.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn next_at_end_of_queue_repeat_off_never_clears_now_playing() {
        let (root, cfg) = temp_cfg("end_of_queue_next");
        let demo_dir = root.join("demo");
        let demos = ferric_audio::demo_synth::ensure_demo_tracks(&demo_dir).expect("demo wav");
        let single_track = demos[0].clone();

        let sink = Arc::new(RecordingSink::default());
        let sink_dyn: Arc<dyn ControllerEventSink> =
            Arc::clone(&sink) as Arc<dyn ControllerEventSink>;
        let controller = FerricController::new(cfg, sink_dyn).expect("create controller");
        controller
            .play_queue(vec![single_track.clone()], 0, "Test".to_string())
            .expect("play single track");
        sink.now_playing.lock().unwrap().clear();

        controller.next().expect("next at end of queue");
        thread::sleep(Duration::from_millis(200));

        let emitted = sink.now_playing.lock().unwrap().clone();
        assert!(
            !emitted.iter().any(|opt| opt.is_none()),
            "next() at end of queue must never emit on_now_playing(None), got: {emitted:?}"
        );
        assert_eq!(
            controller.current_track().map(|t| t.id),
            Some(single_track.id)
        );

        controller.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn set_connect_enabled_persists_false_without_disturbing_accounts() {
        let (root, mut cfg) = temp_cfg("connect_toggle");
        cfg.enable_connect = true;
        let sink = Arc::new(RecordingSink::default());
        let sink_dyn: Arc<dyn ControllerEventSink> =
            Arc::clone(&sink) as Arc<dyn ControllerEventSink>;
        let controller = FerricController::new(cfg.clone(), sink_dyn).expect("controller");

        assert!(controller.is_connect_enabled());
        assert!(controller.get_connect_state().enabled);

        controller.set_connect_enabled(false);
        assert!(!controller.is_connect_enabled());
        assert!(!controller.get_connect_state().enabled);
        assert!(controller.get_connect_state().is_local_active_speaker);
        controller.shutdown();

        // Reloading controller from same data_dir must preserve Connect disabled state.
        let reloaded = FerricController::new(cfg, sink).expect("reload controller");
        assert!(!reloaded.is_connect_enabled());
        assert!(!reloaded.get_connect_state().enabled);
        reloaded.set_connect_enabled(true);
        assert!(reloaded.is_connect_enabled());
        assert!(reloaded.get_connect_state().enabled);
        reloaded.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn online_play_tracker_flush_updates_recent_songs_without_polluting_all_songs() {
        let (root, cfg) = temp_cfg("recent_online_meta");
        let sink = Arc::new(RecordingSink::default());
        let controller = FerricController::new(cfg, sink).expect("controller");

        let online_track = Track {
            id: "yt:video:wave4_recent".to_string(),
            title: "Wave 4 Song".to_string(),
            artist: "Wave Artist".to_string(),
            album: "Wave Single".to_string(),
            duration_ms: 61_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("wave4_recent".to_string()),
            thumbnail_url: Some("https://img.example.com/w4.jpg".to_string()),
            replay_gain_db: 0,
            liked: false,
        };

        {
            let mut st = controller.state.lock().unwrap();
            let mut tracker = ActivePlayTracker::new(online_track.clone());
            // 20s wall time at 2x speed = 40s content >= 30s threshold -> must qualify and credit 20s wall time.
            tracker.wall_listened_ms = 20_000;
            tracker.content_listened_ms = 40_000;
            st.play_tracker = Some(tracker);
            assert!(FerricController::flush_play_tracker_locked(&mut st, true));
            assert_eq!(st.session.total_listened_secs, 20);
        }

        assert!(
            controller
                .list_songs("")
                .expect("list_songs")
                .into_iter()
                .all(|t| t.id != online_track.id),
            "online recent track must not pollute tracks / All Songs"
        );
        let recent = controller.list_recent_songs().expect("list_recent_songs");
        assert_eq!(recent.len(), 1);
        assert_eq!(recent[0].id, online_track.id);

        controller.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn logout_subsonic_bumps_generation_and_purges_subsonic_library_data() {
        let (root, cfg) = temp_cfg("subsonic_logout_purge");
        let sink = Arc::new(RecordingSink::default());
        let controller = FerricController::new(cfg, sink).expect("controller");

        let sub_track = Track {
            id: "subsonic:cafe1234:10".to_string(),
            title: "Server FLAC".to_string(),
            artist: "Self Host".to_string(),
            album: "NAS".to_string(),
            duration_ms: 210_000,
            path: None,
            source: TrackSource::Subsonic,
            codec: "FLAC".to_string(),
            sample_rate: 48_000,
            bit_depth: 24,
            bitrate_kbps: 1411,
            isrc: None,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let initial_gen = {
            let mut st = controller.state.lock().unwrap();
            st.accounts.subsonic_connected = true;
            st.accounts.subsonic_url = "http://192.168.1.10:4533".to_string();
            st.accounts.subsonic_username = "rafly".to_string();
            st.accounts.subsonic_password = "pw".to_string();
            st.db
                .upsert_tracks(std::slice::from_ref(&sub_track))
                .expect("upsert sub track");
            st.subsonic_auth_gen
        };
        assert_eq!(controller.list_songs("").unwrap().len(), 1);

        controller.logout_subsonic().expect("logout_subsonic");
        let status = controller.get_account_status();
        assert!(!status.subsonic_connected);
        assert!(status.subsonic_url.is_empty());
        assert!(controller.list_songs("").unwrap().is_empty());
        let final_gen = controller.state.lock().unwrap().subsonic_auth_gen;
        assert_eq!(final_gen, initial_gen.wrapping_add(1));

        controller.shutdown();
        assert!(
            controller.ensure_audio_started().is_err(),
            "ensure_audio_started must refuse to start AudioEngine after shutdown"
        );
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn play_tracker_updates_sqlite_listened_ms_on_flush_after_early_threshold() {
        let (root, cfg) = temp_cfg("tracker_update_ms");
        let sink = Arc::new(RecordingSink::default());
        let controller = FerricController::new(cfg, sink).expect("controller");

        let song = Track {
            id: "yt:video:wave6_hist".to_string(),
            title: "Wave 6 Track".to_string(),
            artist: "Wave Artist".to_string(),
            album: "Single".to_string(),
            duration_ms: 180_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("wave6_hist".to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };

        {
            let mut st = controller.state.lock().unwrap();
            let mut tracker = ActivePlayTracker::new(song.clone());
            tracker.wall_listened_ms = 30_000;
            tracker.content_listened_ms = 30_000;
            tracker.logged = true;
            tracker.credited_wall_ms = 30_000;
            tracker.db_history_row_id = st
                .db
                .record_play_history_row(&song.id, &song.artist, unix_now_secs(), 30_000)
                .unwrap();

            tracker.wall_listened_ms = 145_000;
            tracker.content_listened_ms = 145_000;
            st.play_tracker = Some(tracker);
            assert!(!FerricController::flush_play_tracker_locked(&mut st, true));
        }

        let stats = controller.get_listening_stats(0).expect("stats");
        assert_eq!(stats.total_plays, 1);
        assert_eq!(stats.total_listened_ms, 145_000);

        controller.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn playing_online_track_immediately_persists_recent_meta_for_widget_resume_before_30s() {
        let (root, cfg) = temp_cfg("widget_resume_meta");
        let sink = Arc::new(RecordingSink::default());
        let controller = FerricController::new(
            cfg.clone(),
            Arc::clone(&sink) as Arc<dyn ControllerEventSink>,
        )
        .expect("ctrl");

        let online_track = Track {
            id: "yt:video:2NyIupIueAY".to_string(),
            title: "Nobody Gets Me".to_string(),
            artist: "SZA".to_string(),
            album: "SOS".to_string(),
            duration_ms: 181_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 160,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("2NyIupIueAY".to_string()),
            thumbnail_url: Some("https://example.com/sza.jpg".to_string()),
            replay_gain_db: 0,
            liked: false,
        };

        controller
            .play_queue(vec![online_track.clone()], 0, "Home".to_string())
            .expect("play_queue succeeds");

        {
            let st = controller.state.lock().unwrap();
            let stored = st
                .db
                .get_track_by_id(&online_track.id)
                .expect("db lookup")
                .expect("track metadata persisted immediately before 30s");
            assert_eq!(stored.title, "Nobody Gets Me");
            assert_eq!(stored.artist, "SZA");
            assert_eq!(
                st.session.last_track_id.as_deref(),
                Some("yt:video:2NyIupIueAY")
            );
        }
        assert_eq!(
            controller
                .get_listening_stats(0)
                .expect("stats")
                .total_plays,
            0,
            "short playback under 30s must not inflate play_history counts"
        );

        controller.shutdown();

        // Simulate cold restart and verify play_track(id) resolves the track directly from recent_track_meta.
        let controller2 = FerricController::new(cfg, sink).expect("reopen ctrl");
        assert!(
            controller2.play_track(&online_track.id).is_ok(),
            "widget resume by track_id after cold restart must find online track in recent_track_meta"
        );
        controller2.shutdown();
        let _ = std::fs::remove_dir_all(&root);
    }

    #[test]
    fn is_playable_track_path_enforces_selected_audio_quality_suffix() {
        let dir = std::env::temp_dir().join(format!("ferric_q_path_{}", std::process::id()));
        let cache = dir.join("stream_cache");
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&cache).expect("mkdir stream_cache");

        let high_path = cache.join("BI9HQCzpDgQ_high.webm");
        let low_path = cache.join("BI9HQCzpDgQ_low.webm");
        let local_path = dir.join("offline_song.flac");
        std::fs::write(&high_path, b"dummy").expect("write high");
        std::fs::write(&low_path, b"dummy").expect("write low");
        std::fs::write(&local_path, b"dummy").expect("write local");

        let track = Track {
            id: "yt:video:BI9HQCzpDgQ".to_string(),
            title: "Sunflower".to_string(),
            artist: "Post Malone".to_string(),
            album: "Spider-Verse".to_string(),
            duration_ms: 158_000,
            path: Some(high_path.clone()),
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 160,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("BI9HQCzpDgQ".to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };

        assert!(is_playable_track_path(
            &track,
            &high_path,
            AudioQuality::High
        ));
        assert!(!is_playable_track_path(
            &track,
            &high_path,
            AudioQuality::Low
        ));
        assert!(!is_playable_track_path(
            &track,
            &high_path,
            AudioQuality::Normal
        ));
        assert!(!is_playable_track_path(
            &track,
            &high_path,
            AudioQuality::Best
        ));
        assert!(is_playable_track_path(&track, &low_path, AudioQuality::Low));
        assert!(is_playable_track_path(
            &track,
            &local_path,
            AudioQuality::Low
        ));

        let _ = std::fs::remove_dir_all(&dir);
    }
}
