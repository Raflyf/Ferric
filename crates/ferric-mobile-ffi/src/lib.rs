//! UniFFI proc-macro FFI bridge exposing Ferric's Rust core & controller cleanly to Kotlin Android.

#[cfg(target_os = "android")]
mod android_jni;
pub mod m2_types;
pub mod m3_types;
pub mod m4_types;
pub mod m5_types;
pub mod social_types;

pub use m2_types::*;
pub use m3_types::*;
pub use m4_types::*;
pub use m5_types::*;
pub use social_types::*;

use ferric_audio::content::{ContentOpener, register_content_opener};
use ferric_audio::engine::TelemetrySnapshot;
use ferric_controller::events::ControllerEventSink;
use ferric_controller::types::{
    AccountStatusSnapshot, CollectionDetailSnapshot, HomeSnapshot, LyricsSnapshot, SearchSnapshot,
    VideoStreamsSnapshot,
};
use ferric_controller::{ControllerConfig, ControllerError, FerricController};
use ferric_core::eq::{EqBand, EqConfig, EqFilterKind};
use ferric_core::models::{
    AudioQuality, FadeCurve, ListeningStatsSummary, PlaybackDspSettings, Playlist, RepeatMode,
    Track, TrackSource, VideoQuality,
};
use ferric_core::secrets::{KEYSTORE_PREFIX, SecretCipher, register_platform_secret_cipher};
use ferric_core::theme::{BackgroundMode, ThemeConfig};
use std::fs::File;
use std::io;
use std::path::PathBuf;
use std::sync::Arc;
use thiserror::Error;

uniffi::setup_scaffolding!();

#[derive(Debug, Error, uniffi::Error)]
pub enum FfiError {
    #[error("{reason}")]
    Internal { reason: String },
    #[error("{reason}")]
    SecretProtection { reason: String },
    #[error("{reason}")]
    Io { reason: String },
}

impl From<uniffi::UnexpectedUniFFICallbackError> for FfiError {
    fn from(err: uniffi::UnexpectedUniFFICallbackError) -> Self {
        Self::Internal { reason: err.reason }
    }
}

impl From<ControllerError> for FfiError {
    fn from(err: ControllerError) -> Self {
        match err {
            ControllerError::Core(ferric_core::CoreError::SecretProtection(reason)) => {
                Self::SecretProtection { reason }
            }
            ControllerError::Io(e) => Self::Io {
                reason: ferric_core::errors::humanize_error(&e.to_string(), None),
            },
            other => Self::Internal {
                reason: ferric_core::errors::humanize_error(&other.to_string(), None),
            },
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiTrackSource {
    Local,
    Spotify,
    YouTubeMusic,
    Subsonic,
    P2pHome,
}

impl From<TrackSource> for FfiTrackSource {
    fn from(src: TrackSource) -> Self {
        match src {
            TrackSource::Local => Self::Local,
            TrackSource::Spotify => Self::Spotify,
            TrackSource::YouTubeMusic => Self::YouTubeMusic,
            TrackSource::Subsonic => Self::Subsonic,
            TrackSource::P2pHome => Self::P2pHome,
        }
    }
}

impl From<FfiTrackSource> for TrackSource {
    fn from(src: FfiTrackSource) -> Self {
        match src {
            FfiTrackSource::Local => Self::Local,
            FfiTrackSource::Spotify => Self::Spotify,
            FfiTrackSource::YouTubeMusic => Self::YouTubeMusic,
            FfiTrackSource::Subsonic => Self::Subsonic,
            FfiTrackSource::P2pHome => Self::P2pHome,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiRepeatMode {
    Off,
    All,
    One,
}

impl From<RepeatMode> for FfiRepeatMode {
    fn from(mode: RepeatMode) -> Self {
        match mode {
            RepeatMode::Off => Self::Off,
            RepeatMode::All => Self::All,
            RepeatMode::One => Self::One,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiBackgroundMode {
    AmoledSolid,
    NativeAcrylic,
    ObsidianSolid,
    WarmCream,
}

impl From<BackgroundMode> for FfiBackgroundMode {
    fn from(mode: BackgroundMode) -> Self {
        match mode {
            BackgroundMode::AmoledSolid => Self::AmoledSolid,
            BackgroundMode::NativeAcrylic => Self::NativeAcrylic,
            BackgroundMode::ObsidianSolid => Self::ObsidianSolid,
            BackgroundMode::WarmCream => Self::WarmCream,
        }
    }
}

impl From<FfiBackgroundMode> for BackgroundMode {
    fn from(mode: FfiBackgroundMode) -> Self {
        match mode {
            FfiBackgroundMode::AmoledSolid => Self::AmoledSolid,
            FfiBackgroundMode::NativeAcrylic => Self::NativeAcrylic,
            FfiBackgroundMode::ObsidianSolid => Self::ObsidianSolid,
            FfiBackgroundMode::WarmCream => Self::WarmCream,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiEqFilterKind {
    Peaking,
    LowShelf,
    HighShelf,
}

impl From<EqFilterKind> for FfiEqFilterKind {
    fn from(kind: EqFilterKind) -> Self {
        match kind {
            EqFilterKind::Peaking => Self::Peaking,
            EqFilterKind::LowShelf => Self::LowShelf,
            EqFilterKind::HighShelf => Self::HighShelf,
        }
    }
}

impl From<FfiEqFilterKind> for EqFilterKind {
    fn from(kind: FfiEqFilterKind) -> Self {
        match kind {
            FfiEqFilterKind::Peaking => Self::Peaking,
            FfiEqFilterKind::LowShelf => Self::LowShelf,
            FfiEqFilterKind::HighShelf => Self::HighShelf,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiEqBand {
    pub freq_hz: f32,
    pub gain_db: f32,
    pub q: f32,
    pub kind: FfiEqFilterKind,
    pub enabled: bool,
}

impl From<EqBand> for FfiEqBand {
    fn from(b: EqBand) -> Self {
        Self {
            freq_hz: b.freq_hz,
            gain_db: b.gain_db,
            q: b.q,
            kind: b.kind.into(),
            enabled: b.enabled,
        }
    }
}

impl From<FfiEqBand> for EqBand {
    fn from(b: FfiEqBand) -> Self {
        Self {
            freq_hz: b.freq_hz,
            gain_db: b.gain_db,
            q: b.q,
            kind: b.kind.into(),
            enabled: b.enabled,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiEqConfig {
    pub enabled: bool,
    pub preamp_db: f32,
    pub bands: Vec<FfiEqBand>,
    pub preset_name: String,
}

impl From<EqConfig> for FfiEqConfig {
    fn from(cfg: EqConfig) -> Self {
        Self {
            enabled: cfg.enabled,
            preamp_db: cfg.preamp_db,
            bands: cfg.bands.into_iter().map(Into::into).collect(),
            preset_name: cfg.preset_name,
        }
    }
}

impl From<FfiEqConfig> for EqConfig {
    fn from(cfg: FfiEqConfig) -> Self {
        Self {
            enabled: cfg.enabled,
            preamp_db: cfg.preamp_db,
            bands: cfg.bands.into_iter().map(Into::into).collect(),
            preset_name: cfg.preset_name,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiFadeCurve {
    EqualPower,
    SCurveVelvet,
    BassSwapAutomix,
}

impl From<FadeCurve> for FfiFadeCurve {
    fn from(c: FadeCurve) -> Self {
        match c {
            FadeCurve::EqualPower => Self::EqualPower,
            FadeCurve::SCurveVelvet => Self::SCurveVelvet,
            FadeCurve::BassSwapAutomix => Self::BassSwapAutomix,
        }
    }
}

impl From<FfiFadeCurve> for FadeCurve {
    fn from(c: FfiFadeCurve) -> Self {
        match c {
            FfiFadeCurve::EqualPower => Self::EqualPower,
            FfiFadeCurve::SCurveVelvet => Self::SCurveVelvet,
            FfiFadeCurve::BassSwapAutomix => Self::BassSwapAutomix,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiAudioQuality {
    Low,
    Normal,
    High,
    Best,
}

impl From<AudioQuality> for FfiAudioQuality {
    fn from(q: AudioQuality) -> Self {
        match q {
            AudioQuality::Low => Self::Low,
            AudioQuality::Normal => Self::Normal,
            AudioQuality::High => Self::High,
            AudioQuality::Best => Self::Best,
        }
    }
}

impl From<FfiAudioQuality> for AudioQuality {
    fn from(q: FfiAudioQuality) -> Self {
        match q {
            FfiAudioQuality::Low => Self::Low,
            FfiAudioQuality::Normal => Self::Normal,
            FfiAudioQuality::High => Self::High,
            FfiAudioQuality::Best => Self::Best,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiVideoQuality {
    Auto,
    P360,
    P480,
    P720,
    P1080,
}

impl From<VideoQuality> for FfiVideoQuality {
    fn from(q: VideoQuality) -> Self {
        match q {
            VideoQuality::Auto => Self::Auto,
            VideoQuality::P360 => Self::P360,
            VideoQuality::P480 => Self::P480,
            VideoQuality::P720 => Self::P720,
            VideoQuality::P1080 => Self::P1080,
        }
    }
}

impl From<FfiVideoQuality> for VideoQuality {
    fn from(q: FfiVideoQuality) -> Self {
        match q {
            FfiVideoQuality::Auto => Self::Auto,
            FfiVideoQuality::P360 => Self::P360,
            FfiVideoQuality::P480 => Self::P480,
            FfiVideoQuality::P720 => Self::P720,
            FfiVideoQuality::P1080 => Self::P1080,
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiDspSettings {
    pub crossfade_ms: u32,
    pub fade_in_play_ms: u32,
    pub fade_curve: FfiFadeCurve,
    pub gapless_album_lock: bool,
    pub trim_silence: bool,
    pub replay_gain: bool,
    pub mono_audio: bool,
    pub playback_speed: f32,
    pub sleep_timer_fade_out: bool,
    pub audio_quality: FfiAudioQuality,
    pub video_quality: FfiVideoQuality,
}

impl From<PlaybackDspSettings> for FfiDspSettings {
    fn from(d: PlaybackDspSettings) -> Self {
        Self {
            crossfade_ms: d.crossfade_ms,
            fade_in_play_ms: d.fade_in_play_ms,
            fade_curve: d.fade_curve.into(),
            gapless_album_lock: d.gapless_album_lock,
            trim_silence: d.trim_silence,
            replay_gain: d.replay_gain,
            mono_audio: d.mono_audio,
            playback_speed: d.playback_speed,
            sleep_timer_fade_out: d.sleep_timer_fade_out,
            audio_quality: d.audio_quality.into(),
            video_quality: d.video_quality.into(),
        }
    }
}

impl From<FfiDspSettings> for PlaybackDspSettings {
    fn from(d: FfiDspSettings) -> Self {
        Self {
            crossfade_ms: d.crossfade_ms,
            fade_in_play_ms: d.fade_in_play_ms,
            fade_curve: d.fade_curve.into(),
            gapless_album_lock: d.gapless_album_lock,
            trim_silence: d.trim_silence,
            replay_gain: d.replay_gain,
            mono_audio: d.mono_audio,
            playback_speed: d.playback_speed,
            sleep_timer_fade_out: d.sleep_timer_fade_out,
            audio_quality: d.audio_quality.into(),
            video_quality: d.video_quality.into(),
            close_to_tray: false,
            output_device: None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiTrack {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_ms: u64,
    pub path: Option<String>,
    pub source: FfiTrackSource,
    pub codec: String,
    pub sample_rate: u32,
    pub bit_depth: u16,
    pub bitrate_kbps: u32,
    pub spotify_id: Option<String>,
    pub youtube_video_id: Option<String>,
    pub thumbnail_url: Option<String>,
    pub replay_gain_db: i32,
    pub liked: bool,
}

impl From<Track> for FfiTrack {
    fn from(t: Track) -> Self {
        Self {
            id: t.id,
            title: t.title,
            artist: t.artist,
            album: t.album,
            duration_ms: t.duration_ms,
            path: t.path.map(|p| p.to_string_lossy().into_owned()),
            source: t.source.into(),
            codec: t.codec,
            sample_rate: t.sample_rate,
            bit_depth: t.bit_depth,
            bitrate_kbps: t.bitrate_kbps,
            spotify_id: t.spotify_id,
            youtube_video_id: t.youtube_video_id,
            thumbnail_url: t.thumbnail_url,
            replay_gain_db: t.replay_gain_db,
            liked: t.liked,
        }
    }
}

impl From<FfiTrack> for Track {
    fn from(t: FfiTrack) -> Self {
        Self {
            id: t.id,
            title: t.title,
            artist: t.artist,
            album: t.album,
            duration_ms: t.duration_ms,
            path: t.path.map(PathBuf::from),
            source: t.source.into(),
            codec: t.codec,
            sample_rate: t.sample_rate,
            bit_depth: t.bit_depth,
            bitrate_kbps: t.bitrate_kbps,
            isrc: None,
            spotify_id: t.spotify_id,
            youtube_video_id: t.youtube_video_id,
            thumbnail_url: t.thumbnail_url,
            replay_gain_db: t.replay_gain_db,
            liked: t.liked,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiPlaylist {
    pub id: String,
    pub name: String,
    pub source: FfiTrackSource,
    pub track_count: u32,
    pub description: String,
    pub thumbnail_url: Option<String>,
}

impl From<Playlist> for FfiPlaylist {
    fn from(p: Playlist) -> Self {
        Self {
            id: p.id,
            name: p.name,
            source: p.source.into(),
            track_count: u32::try_from(p.track_count).unwrap_or(u32::MAX),
            description: p.description,
            thumbnail_url: p.thumbnail_url,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiTelemetry {
    pub is_playing: bool,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub sample_rate: u32,
    pub output_rate: u32,
    pub is_crossfading: bool,
    pub spectrum_bins: Vec<u32>,
}

impl From<TelemetrySnapshot> for FfiTelemetry {
    fn from(s: TelemetrySnapshot) -> Self {
        Self {
            is_playing: s.is_playing,
            position_ms: s.position_ms,
            duration_ms: s.duration_ms,
            sample_rate: s.sample_rate,
            output_rate: s.output_rate,
            is_crossfading: s.is_crossfading,
            spectrum_bins: s.spectrum_bins.to_vec(),
        }
    }
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiThemeConfig {
    pub name: String,
    pub canvas_hex: String,
    pub surface_hex: String,
    pub border_hex: String,
    pub text_primary_hex: String,
    pub text_secondary_hex: String,
    pub accent_hex: String,
    pub background_mode: FfiBackgroundMode,
    pub corner_radius_px: f32,
    pub panel_opacity: f32,
    pub adaptive_album_art: bool,
    pub acrylic_enabled: bool,
    pub acrylic_opacity: f32,
    pub acrylic_tint_hex: String,
    pub adaptive_acrylic_tint: bool,
    pub editorial_mode: bool,
    pub font_family: String,
    pub player_layout: String,
    pub ambient_effect: String,
    pub ambient_intensity: f32,
    pub ambient_speed: f32,
}

impl From<ThemeConfig> for FfiThemeConfig {
    fn from(t: ThemeConfig) -> Self {
        Self {
            name: t.name,
            canvas_hex: t.canvas_hex,
            surface_hex: t.surface_hex,
            border_hex: t.border_hex,
            text_primary_hex: t.text_primary_hex,
            text_secondary_hex: t.text_secondary_hex,
            accent_hex: t.accent_hex,
            background_mode: t.background_mode.into(),
            corner_radius_px: t.corner_radius_px,
            panel_opacity: t.panel_opacity,
            adaptive_album_art: t.adaptive_album_art,
            acrylic_enabled: t.acrylic_enabled,
            acrylic_opacity: t.acrylic_opacity,
            acrylic_tint_hex: t.acrylic_tint_hex,
            adaptive_acrylic_tint: t.adaptive_acrylic_tint,
            editorial_mode: t.editorial_mode,
            font_family: t.font_family,
            player_layout: t.player_layout,
            ambient_effect: t.ambient_effect,
            ambient_intensity: t.ambient_intensity,
            ambient_speed: t.ambient_speed,
        }
    }
}

impl From<FfiThemeConfig> for ThemeConfig {
    fn from(t: FfiThemeConfig) -> Self {
        Self {
            name: t.name,
            canvas_hex: t.canvas_hex,
            surface_hex: t.surface_hex,
            border_hex: t.border_hex,
            text_primary_hex: t.text_primary_hex,
            text_secondary_hex: t.text_secondary_hex,
            accent_hex: t.accent_hex,
            background_mode: t.background_mode.into(),
            corner_radius_px: t.corner_radius_px,
            panel_opacity: t.panel_opacity,
            adaptive_album_art: t.adaptive_album_art,
            acrylic_enabled: t.acrylic_enabled,
            acrylic_opacity: t.acrylic_opacity,
            acrylic_tint_hex: t.acrylic_tint_hex,
            adaptive_acrylic_tint: t.adaptive_acrylic_tint,
            editorial_mode: t.editorial_mode,
            font_family: t.font_family,
            player_layout: t.player_layout,
            ambient_effect: t.ambient_effect,
            ambient_intensity: t.ambient_intensity,
            ambient_speed: t.ambient_speed,
            ..Self::default()
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiRecapTrackStat {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub thumbnail_url: Option<String>,
    pub plays: u64,
    pub listened_ms: u64,
    pub first_played_at: i64,
    pub last_played_at: i64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiRecapArtistStat {
    pub artist: String,
    pub plays: u64,
    pub listened_ms: u64,
    pub longest_streak_days: u32,
    pub monthly_plays: Vec<u64>,
    pub thumbnail_url: Option<String>,
    pub top_track_title: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiRecapAlbumStat {
    pub album: String,
    pub artist: String,
    pub thumbnail_url: Option<String>,
    pub plays: u64,
    pub listened_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiRecapEra {
    pub label: String,
    pub month_range: String,
    pub top_artist: String,
    pub top_track_title: String,
    pub plays: u64,
    pub vibe_tagline: String,
    pub top_track_id: String,
    pub thumbnail_url: Option<String>,
    pub top_track_artist: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiRecapDeviceStat {
    pub device_label: String,
    pub plays: u64,
    pub listened_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAnnualRecap {
    pub year: i32,
    pub available_years: Vec<i32>,
    pub total_plays: u64,
    pub total_listened_ms: u64,
    pub total_minutes: u64,
    pub total_days_tenths: u32,
    pub unique_tracks: u64,
    pub unique_artists: u64,
    pub unique_albums: u64,
    pub prev_year_minutes: Option<u64>,
    pub active_days: u32,
    pub longest_streak_days: u32,
    pub current_streak_days: u32,
    pub biggest_day_date: String,
    pub biggest_day_minutes: u64,
    pub monthly_plays: Vec<u64>,
    pub monthly_minutes: Vec<u64>,
    pub peak_month: u8,
    pub hourly_plays: Vec<u64>,
    pub peak_hour: u8,
    pub weekday_plays: u64,
    pub weekend_plays: u64,
    pub top_tracks: Vec<FfiRecapTrackStat>,
    pub top_artists: Vec<FfiRecapArtistStat>,
    pub top_albums: Vec<FfiRecapAlbumStat>,
    pub eras: Vec<FfiRecapEra>,
    pub persona_name: String,
    pub persona_tagline: String,
    pub club_name: String,
    pub club_tagline: String,
    pub replay_pct: u8,
    pub discovery_pct: u8,
    pub device_mix: Vec<FfiRecapDeviceStat>,
    pub has_sufficient_data: bool,
}

impl From<ferric_core::recap::AnnualRecap> for FfiAnnualRecap {
    fn from(r: ferric_core::recap::AnnualRecap) -> Self {
        Self {
            year: r.year,
            available_years: r.available_years,
            total_plays: r.total_plays,
            total_listened_ms: r.total_listened_ms,
            total_minutes: r.total_minutes,
            total_days_tenths: r.total_days_tenths,
            unique_tracks: r.unique_tracks,
            unique_artists: r.unique_artists,
            unique_albums: r.unique_albums,
            prev_year_minutes: r.prev_year_minutes,
            active_days: r.active_days,
            longest_streak_days: r.longest_streak_days,
            current_streak_days: r.current_streak_days,
            biggest_day_date: r.biggest_day_date,
            biggest_day_minutes: r.biggest_day_minutes,
            monthly_plays: r.monthly_plays.to_vec(),
            monthly_minutes: r.monthly_minutes.to_vec(),
            peak_month: r.peak_month,
            hourly_plays: r.hourly_plays.to_vec(),
            peak_hour: r.peak_hour,
            weekday_plays: r.weekday_plays,
            weekend_plays: r.weekend_plays,
            top_tracks: r
                .top_tracks
                .into_iter()
                .map(|t| FfiRecapTrackStat {
                    track_id: t.track_id,
                    title: t.title,
                    artist: t.artist,
                    album: t.album,
                    thumbnail_url: t.thumbnail_url,
                    plays: t.plays,
                    listened_ms: t.listened_ms,
                    first_played_at: t.first_played_at,
                    last_played_at: t.last_played_at,
                })
                .collect(),
            top_artists: r
                .top_artists
                .into_iter()
                .map(|a| FfiRecapArtistStat {
                    artist: a.artist,
                    plays: a.plays,
                    listened_ms: a.listened_ms,
                    longest_streak_days: a.longest_streak_days,
                    monthly_plays: a.monthly_plays.to_vec(),
                    thumbnail_url: a.thumbnail_url,
                    top_track_title: a.top_track_title,
                })
                .collect(),
            top_albums: r
                .top_albums
                .into_iter()
                .map(|a| FfiRecapAlbumStat {
                    album: a.album,
                    artist: a.artist,
                    thumbnail_url: a.thumbnail_url,
                    plays: a.plays,
                    listened_ms: a.listened_ms,
                })
                .collect(),
            eras: r
                .eras
                .into_iter()
                .map(|e| FfiRecapEra {
                    label: e.label,
                    month_range: e.month_range,
                    top_artist: e.top_artist,
                    top_track_title: e.top_track_title,
                    plays: e.plays,
                    vibe_tagline: e.vibe_tagline,
                    top_track_id: e.top_track_id,
                    thumbnail_url: e.thumbnail_url,
                    top_track_artist: e.top_track_artist,
                })
                .collect(),
            persona_name: r.persona_name,
            persona_tagline: r.persona_tagline,
            club_name: r.club_name,
            club_tagline: r.club_tagline,
            replay_pct: r.replay_pct,
            discovery_pct: r.discovery_pct,
            device_mix: r
                .device_mix
                .into_iter()
                .map(|d| FfiRecapDeviceStat {
                    device_label: d.device_label,
                    plays: d.plays,
                    listened_ms: d.listened_ms,
                })
                .collect(),
            has_sufficient_data: r.has_sufficient_data,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiArtistStat {
    pub artist: String,
    pub plays: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiListeningStats {
    pub total_plays: u64,
    pub total_listened_ms: u64,
    pub current_streak_days: u32,
    pub longest_streak_days: u32,
    pub top_artists: Vec<FfiArtistStat>,
}

impl From<ListeningStatsSummary> for FfiListeningStats {
    fn from(s: ListeningStatsSummary) -> Self {
        Self {
            total_plays: s.total_plays,
            total_listened_ms: s.total_listened_ms,
            current_streak_days: s.current_streak_days,
            longest_streak_days: s.longest_streak_days,
            top_artists: s
                .top_artists
                .into_iter()
                .map(|(artist, plays)| FfiArtistStat { artist, plays })
                .collect(),
        }
    }
}

#[uniffi::export(callback_interface)]
pub trait FfiSecretCipher: Send + Sync {
    fn encrypt(&self, plain: Vec<u8>) -> Result<Vec<u8>, FfiError>;
    fn decrypt(&self, cipher: Vec<u8>) -> Result<Vec<u8>, FfiError>;
}

#[uniffi::export(callback_interface)]
pub trait FfiContentOpener: Send + Sync {
    /// Open a read-only Android `content://` URI via `ContentResolver.openFileDescriptor(uri, "r")?.detachFd()`.
    /// Rust takes ownership of the detached POSIX file descriptor and closes it when done.
    fn open_fd(&self, uri: String) -> Result<i32, FfiError>;
}

#[uniffi::export(callback_interface)]
pub trait FfiEventSink: Send + Sync {
    fn on_playback_telemetry(&self, telemetry: FfiTelemetry);
    fn on_now_playing_changed(&self, track: Option<FfiTrack>);
    fn on_queue_changed(&self, up_next: Vec<FfiTrack>);
    fn on_library_changed(&self);
    fn on_playlist_migrated(&self, old_id: String, new_id: String);
    fn on_home_updated(&self, home: FfiHomeState);
    fn on_search_results(&self, results: FfiSearchResults);
    fn on_detail_loaded(&self, detail: FfiCollectionDetail);
    fn on_accounts_changed(&self, status: FfiAccountStatus);
    fn on_lyrics_loaded(&self, lyrics: FfiLyricsState);
    fn on_video_streams_loaded(&self, video: FfiVideoStreamsState);
    fn on_connect_state_changed(&self, state: FfiConnectState);
    fn on_download_progress(&self, track_id: String, percent: u8);
    fn on_update_download_progress(&self, tag: String, percent: i32);
    fn on_spotify_auth_expired(&self);
    fn on_toast(&self, message: String);
}

struct SecretCipherBridge(Box<dyn FfiSecretCipher>);

impl SecretCipher for SecretCipherBridge {
    fn prefix(&self) -> &'static str {
        KEYSTORE_PREFIX
    }

    fn encrypt(&self, plain: &[u8]) -> Result<Vec<u8>, String> {
        self.0.encrypt(plain.to_vec()).map_err(|e| e.to_string())
    }

    fn decrypt(&self, cipher: &[u8]) -> Result<Vec<u8>, String> {
        self.0.decrypt(cipher.to_vec()).map_err(|e| e.to_string())
    }
}

struct ContentOpenerBridge(Box<dyn FfiContentOpener>);

impl ContentOpener for ContentOpenerBridge {
    fn open_file(&self, uri: &str) -> io::Result<File> {
        let fd = self
            .0
            .open_fd(uri.to_string())
            .map_err(|e| io::Error::other(e.to_string()))?;
        if fd <= 2 {
            return Err(io::Error::new(
                io::ErrorKind::InvalidInput,
                "invalid file descriptor (<= 2) from Android ContentResolver",
            ));
        }
        #[cfg(unix)]
        {
            use std::os::fd::FromRawFd;
            // SAFETY: `fd` is validated non-negative and exclusively owned after `ParcelFileDescriptor.detachFd()`.
            Ok(unsafe { File::from_raw_fd(fd) })
        }
        #[cfg(not(unix))]
        {
            let _ = fd;
            Err(io::Error::new(
                io::ErrorKind::Unsupported,
                "POSIX file descriptor content bridge is only supported on Unix/Android targets",
            ))
        }
    }
}

struct EventSinkBridge(Box<dyn FfiEventSink>);

impl ControllerEventSink for EventSinkBridge {
    fn on_telemetry(&self, telemetry: TelemetrySnapshot) {
        // Android UI does not read 8-band visualizer bins from telemetry callbacks; skip allocating
        // and marshaling a Vec<u32> across JNI 5x/sec while keeping get_telemetry() intact.
        self.0.on_playback_telemetry(FfiTelemetry {
            is_playing: telemetry.is_playing,
            position_ms: telemetry.position_ms,
            duration_ms: telemetry.duration_ms,
            sample_rate: telemetry.sample_rate,
            output_rate: telemetry.output_rate,
            is_crossfading: telemetry.is_crossfading,
            spectrum_bins: Vec::new(),
        });
    }

    fn on_now_playing(&self, track: Option<Track>) {
        self.0.on_now_playing_changed(track.map(Into::into));
    }

    fn on_queue_changed(&self, up_next: Vec<Track>) {
        self.0
            .on_queue_changed(up_next.into_iter().map(Into::into).collect());
    }

    fn on_library_changed(&self) {
        self.0.on_library_changed();
    }

    fn on_playlist_migrated(&self, old_id: String, new_id: String) {
        self.0.on_playlist_migrated(old_id, new_id);
    }

    fn on_home_updated(&self, home: HomeSnapshot) {
        self.0.on_home_updated(home.into());
    }

    fn on_search_results(&self, results: SearchSnapshot) {
        self.0.on_search_results(results.into());
    }

    fn on_detail_loaded(&self, detail: CollectionDetailSnapshot) {
        self.0.on_detail_loaded(detail.into());
    }

    fn on_accounts_changed(&self, status: AccountStatusSnapshot) {
        self.0.on_accounts_changed(status.into());
    }

    fn on_lyrics_loaded(&self, lyrics: LyricsSnapshot) {
        self.0.on_lyrics_loaded(lyrics.into());
    }

    fn on_video_streams_loaded(&self, video: VideoStreamsSnapshot) {
        self.0.on_video_streams_loaded(video.into());
    }

    fn on_connect_state_changed(&self, state: ferric_sync::ConnectSnapshot) {
        self.0.on_connect_state_changed(state.into());
    }

    fn on_download_progress(&self, track_id: String, percent: u8) {
        self.0.on_download_progress(track_id, percent);
    }

    fn on_update_download_progress(&self, tag: String, percent: i32) {
        self.0.on_update_download_progress(tag, percent);
    }

    fn on_spotify_auth_expired(&self) {
        self.0.on_spotify_auth_expired();
    }

    fn on_toast(&self, message: String) {
        self.0.on_toast(message);
    }
}

#[derive(Clone, Debug, uniffi::Record)]
pub struct FfiReleaseInfo {
    pub tag: String,
    pub version: String,
    pub release_url: String,
    pub summary: String,
}

#[derive(uniffi::Object)]
pub struct FerricMobileCore {
    controller: Arc<FerricController>,
}

impl FerricMobileCore {
    #[allow(clippy::too_many_arguments)]
    fn build(
        data_dir: String,
        cache_dir: String,
        device_id: String,
        device_name: String,
        cipher: Box<dyn FfiSecretCipher>,
        content_opener: Box<dyn FfiContentOpener>,
        sink: Box<dyn FfiEventSink>,
        headless_audio: bool,
    ) -> Result<Arc<Self>, FfiError> {
        register_platform_secret_cipher(Arc::new(SecretCipherBridge(cipher)));
        register_content_opener(Arc::new(ContentOpenerBridge(content_opener)));
        let clean_id = if device_id.trim().is_empty() {
            format!("android_{}", ferric_core::secrets::csprng_hex(6))
        } else {
            device_id.trim().to_string()
        };
        let clean_name = if device_name.trim().is_empty() {
            "Ferric Android".to_string()
        } else {
            device_name.trim().to_string()
        };
        let cfg = ControllerConfig {
            data_dir: PathBuf::from(data_dir),
            cache_dir: PathBuf::from(cache_dir),
            device_id: clean_id,
            device_name: clean_name,
            device_kind: ferric_sync::DeviceKind::Phone,
            enable_connect: true,
            headless_audio,
        };
        let controller = FerricController::new(cfg, Arc::new(EventSinkBridge(sink)))?;
        controller.set_spectrum_enabled(false);
        Ok(Arc::new(Self { controller }))
    }

    /// Headless constructor used by host-side Rust integration tests without a sound device.
    pub fn new_headless_for_test(
        data_dir: String,
        cache_dir: String,
        cipher: Box<dyn FfiSecretCipher>,
        content_opener: Box<dyn FfiContentOpener>,
        sink: Box<dyn FfiEventSink>,
    ) -> Result<Arc<Self>, FfiError> {
        Self::build(
            data_dir,
            cache_dir,
            "test_android_01".to_string(),
            "Test Android".to_string(),
            cipher,
            content_opener,
            sink,
            true,
        )
    }
}

#[uniffi::export]
impl FerricMobileCore {
    #[uniffi::constructor]
    pub fn new(
        data_dir: String,
        cache_dir: String,
        device_id: String,
        device_name: String,
        cipher: Box<dyn FfiSecretCipher>,
        content_opener: Box<dyn FfiContentOpener>,
        sink: Box<dyn FfiEventSink>,
    ) -> Result<Arc<Self>, FfiError> {
        Self::build(
            data_dir,
            cache_dir,
            device_id,
            device_name,
            cipher,
            content_opener,
            sink,
            false,
        )
    }

    pub fn ensure_audio_started(&self) -> Result<(), FfiError> {
        self.controller.ensure_audio_started()?;
        Ok(())
    }

    pub fn is_audio_started(&self) -> bool {
        self.controller.is_audio_started()
    }

    pub fn suspend_audio_if_idle(&self) {
        self.controller.suspend_audio_if_idle();
    }

    pub fn seed_demo_if_empty(&self) -> Result<u32, FfiError> {
        let count = self.controller.ensure_demo_seed()?;
        Ok(u32::try_from(count).unwrap_or(u32::MAX))
    }

    pub fn list_songs(&self, query: String) -> Result<Vec<FfiTrack>, FfiError> {
        let songs = self.controller.list_songs(&query)?;
        Ok(songs.into_iter().map(Into::into).collect())
    }

    pub fn list_playlists(&self) -> Result<Vec<FfiPlaylist>, FfiError> {
        let playlists = self.controller.list_playlists()?;
        Ok(playlists.into_iter().map(Into::into).collect())
    }

    pub fn play_track(&self, track_id: String) -> Result<(), FfiError> {
        self.controller.play_track(&track_id)?;
        Ok(())
    }

    pub fn play_queue(
        &self,
        tracks: Vec<FfiTrack>,
        start_index: u32,
        context: String,
    ) -> Result<(), FfiError> {
        let converted: Vec<Track> = tracks.into_iter().map(Into::into).collect();
        self.controller
            .play_queue(converted, start_index as usize, context)?;
        Ok(())
    }

    pub fn toggle_play_pause(&self) -> Result<(), FfiError> {
        self.controller.toggle_play_pause()?;
        Ok(())
    }

    pub fn play(&self) -> Result<(), FfiError> {
        self.controller.play()?;
        Ok(())
    }

    pub fn pause(&self) {
        self.controller.pause();
    }

    pub fn stop_playback(&self) {
        self.controller.stop_playback();
    }

    pub fn extend_queue_up_next(&self) -> bool {
        self.controller.extend_queue_up_next()
    }

    pub fn next(&self) -> Result<(), FfiError> {
        self.controller.next()?;
        Ok(())
    }

    pub fn prev(&self) -> Result<(), FfiError> {
        self.controller.prev()?;
        Ok(())
    }

    pub fn seek_ms(&self, pos_ms: u64) {
        self.controller.seek_ms(pos_ms);
    }

    pub fn export_track_audio_clip_wav(
        &self,
        track: FfiTrack,
        start_ms: u64,
        duration_ms: u64,
        output_wav_path: String,
    ) -> Result<u64, FfiError> {
        let converted: Track = track.into();
        let ms = self.controller.export_track_audio_clip_wav(
            &converted,
            start_ms,
            duration_ms,
            std::path::Path::new(&output_wav_path),
        )?;
        Ok(ms)
    }

    pub fn set_volume(&self, vol: f32) {
        self.controller.set_volume(vol);
    }

    pub fn set_ducking(&self, duck: bool) {
        self.controller.set_ducking(duck);
    }

    pub fn toggle_shuffle(&self) -> bool {
        self.controller.toggle_shuffle()
    }

    pub fn cycle_repeat(&self) -> FfiRepeatMode {
        self.controller.cycle_repeat().into()
    }

    pub fn get_telemetry(&self) -> FfiTelemetry {
        self.controller.telemetry().into()
    }

    pub fn get_current_track(&self) -> Option<FfiTrack> {
        self.controller.current_track().map(Into::into)
    }

    pub fn get_up_next(&self, limit: u32) -> Vec<FfiTrack> {
        self.controller
            .up_next(limit as usize)
            .into_iter()
            .map(Into::into)
            .collect()
    }

    pub fn get_queue_history(&self, limit: u32) -> Vec<FfiTrack> {
        self.controller
            .queue_history(limit as usize)
            .into_iter()
            .map(Into::into)
            .collect()
    }

    pub fn jump_to_history(&self, index: u32) -> Result<(), FfiError> {
        self.controller.jump_to_history(index as usize)?;
        Ok(())
    }

    pub fn refresh_queue_up_next(&self) -> bool {
        self.controller.refresh_queue_up_next()
    }

    pub fn get_theme(&self) -> FfiThemeConfig {
        self.controller.get_theme().into()
    }

    pub fn set_theme(&self, theme: FfiThemeConfig) -> Result<(), FfiError> {
        let prev = self.controller.get_theme();
        let mut merged: ThemeConfig = theme.into();
        merged.track_row_height_px = prev.track_row_height_px;
        merged.zero_gpu_minimize_saver = prev.zero_gpu_minimize_saver;
        merged.sync_theme_to_android = prev.sync_theme_to_android;
        merged.ui_zoom = prev.ui_zoom;
        self.controller.set_theme(merged)?;
        Ok(())
    }

    pub fn get_eq(&self) -> FfiEqConfig {
        self.controller.get_eq().into()
    }

    pub fn set_eq(&self, eq: FfiEqConfig) -> Result<(), FfiError> {
        self.controller.set_eq(eq.into())?;
        Ok(())
    }

    pub fn get_dsp(&self) -> FfiDspSettings {
        self.controller.get_dsp().into()
    }

    pub fn set_dsp(&self, dsp: FfiDspSettings) -> Result<(), FfiError> {
        self.controller.set_dsp(dsp.into())?;
        Ok(())
    }

    pub fn get_listening_stats(&self, tz_offset_secs: i64) -> Result<FfiListeningStats, FfiError> {
        let stats = self.controller.get_listening_stats(tz_offset_secs)?;
        Ok(stats.into())
    }

    pub fn get_annual_recap(
        &self,
        year: i32,
        tz_offset_secs: i64,
    ) -> Result<FfiAnnualRecap, FfiError> {
        let recap = self.controller.get_annual_recap(year, tz_offset_secs)?;
        Ok(recap.into())
    }

    pub fn create_recap_top_playlist(
        &self,
        year: i32,
        tz_offset_secs: i64,
    ) -> Result<Option<FfiPlaylist>, FfiError> {
        let pl = self
            .controller
            .create_recap_top_playlist(year, tz_offset_secs)?;
        Ok(pl.map(Into::into))
    }

    pub fn request_history_sync(&self) {
        self.controller.request_history_sync_now();
    }

    pub fn export_play_history_backup_json(&self) -> Result<String, FfiError> {
        Ok(self.controller.export_play_history_backup_json()?)
    }

    pub fn import_play_history_backup_json(&self, json_text: String) -> Result<u64, FfiError> {
        Ok(self
            .controller
            .import_play_history_backup_json(&json_text)? as u64)
    }

    pub fn trim_memory(&self) {
        self.controller.trim_memory();
    }

    // --- M2 Home, Search & Discovery ---

    pub fn get_cached_home(&self) -> FfiHomeState {
        self.controller.get_cached_home().into()
    }

    pub fn load_home(&self, force_refresh: bool, mood_idx: Option<u32>) {
        self.controller
            .load_home(force_refresh, mood_idx.map(|i| i as usize));
    }

    pub fn load_home_more(&self) -> bool {
        self.controller.load_home_more()
    }

    pub fn open_station(&self, station_id: String) -> Result<(), FfiError> {
        self.controller.open_station(&station_id)?;
        Ok(())
    }

    pub fn open_browse_detail(
        &self,
        browse_id: String,
        kind_hint: FfiCardKind,
    ) -> Result<(), FfiError> {
        self.controller
            .open_browse_detail(browse_id, kind_hint.into())?;
        Ok(())
    }

    pub fn instant_search_local(&self, query: String) -> Result<Vec<FfiTrack>, FfiError> {
        let hits = self.controller.instant_search_local(&query)?;
        Ok(hits.into_iter().map(Into::into).collect())
    }

    pub fn search_online(&self, query: String) -> Result<(), FfiError> {
        self.controller.search_online(query)?;
        Ok(())
    }

    pub fn browse_genre(&self, genre: String) -> Result<(), FfiError> {
        self.controller.browse_genre(genre)?;
        Ok(())
    }

    pub fn recent_searches(&self) -> Vec<String> {
        self.controller.recent_searches()
    }

    pub fn clear_recent_searches(&self) -> Result<(), FfiError> {
        self.controller.clear_recent_searches()?;
        Ok(())
    }

    pub fn import_public_url(&self, url: String) -> Result<(), FfiError> {
        self.controller.import_public_url(url)?;
        Ok(())
    }

    // --- M2 Library, Local Scan, Collections & Queue ---

    pub fn scan_local_entries(&self, entries: Vec<FfiLocalScanEntry>) -> Result<u32, FfiError> {
        let converted = entries.into_iter().map(Into::into).collect();
        let count = self.controller.scan_local_entries(converted)?;
        Ok(u32::try_from(count).unwrap_or(u32::MAX))
    }

    pub fn list_liked_songs(&self) -> Result<Vec<FfiTrack>, FfiError> {
        Ok(self
            .controller
            .list_liked_songs()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_local_songs(&self) -> Result<Vec<FfiTrack>, FfiError> {
        Ok(self
            .controller
            .list_local_songs()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_recent_songs(&self) -> Result<Vec<FfiTrack>, FfiError> {
        Ok(self
            .controller
            .list_recent_songs()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_albums(&self) -> Result<Vec<FfiAlbumSummary>, FfiError> {
        Ok(self
            .controller
            .list_albums()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_artists(&self) -> Result<Vec<FfiArtistSummary>, FfiError> {
        Ok(self
            .controller
            .list_artists()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn list_playlists_filtered(
        &self,
        source: FfiPlaylistSourceFilter,
        sort: FfiPlaylistSort,
    ) -> Result<Vec<FfiPlaylist>, FfiError> {
        Ok(self
            .controller
            .list_playlists_filtered(source.into(), sort.into())?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn get_playlist_detail(
        &self,
        playlist_id: String,
        sort: FfiDetailSort,
    ) -> Result<FfiCollectionDetail, FfiError> {
        Ok(self
            .controller
            .get_playlist_detail(&playlist_id, sort.into())?
            .into())
    }

    pub fn get_album_detail(
        &self,
        album_name: String,
        artist_name: String,
        sort: FfiDetailSort,
    ) -> Result<FfiCollectionDetail, FfiError> {
        Ok(self
            .controller
            .get_album_detail(&album_name, &artist_name, sort.into())?
            .into())
    }

    pub fn get_artist_detail(
        &self,
        artist_name: String,
        sort: FfiDetailSort,
    ) -> Result<FfiCollectionDetail, FfiError> {
        Ok(self
            .controller
            .get_artist_detail(&artist_name, sort.into())?
            .into())
    }

    pub fn get_liked_detail(&self, sort: FfiDetailSort) -> Result<FfiCollectionDetail, FfiError> {
        Ok(self.controller.get_liked_detail(sort.into())?.into())
    }

    pub fn create_playlist(
        &self,
        name: String,
        description: String,
        track_ids: Vec<String>,
    ) -> Result<FfiPlaylist, FfiError> {
        Ok(self
            .controller
            .create_playlist(name, description, track_ids)?
            .into())
    }

    pub fn save_tracks_as_playlist(
        &self,
        name: String,
        description: String,
        thumbnail_url: Option<String>,
        tracks: Vec<FfiTrack>,
    ) -> Result<FfiPlaylist, FfiError> {
        let converted: Vec<Track> = tracks.into_iter().map(Into::into).collect();
        Ok(self
            .controller
            .save_tracks_as_playlist(name, description, thumbnail_url, converted)?
            .into())
    }

    pub fn find_matching_saved_playlist(
        &self,
        name: String,
        tracks: Vec<FfiTrack>,
    ) -> Result<Option<FfiPlaylist>, FfiError> {
        let converted: Vec<Track> = tracks.into_iter().map(Into::into).collect();
        Ok(self
            .controller
            .find_matching_saved_playlist(&name, &converted)?
            .map(Into::into))
    }

    pub fn rename_playlist(&self, playlist_id: String, new_name: String) -> Result<(), FfiError> {
        self.controller.rename_playlist(playlist_id, new_name)?;
        Ok(())
    }

    pub fn delete_playlist(&self, playlist_id: String) -> Result<(), FfiError> {
        self.controller.delete_playlist(playlist_id)?;
        Ok(())
    }

    pub fn add_track_to_playlist(
        &self,
        playlist_id: String,
        track: FfiTrack,
    ) -> Result<(), FfiError> {
        self.controller
            .add_track_to_playlist(playlist_id, track.into())?;
        Ok(())
    }

    pub fn remove_track_from_playlist(
        &self,
        playlist_id: String,
        track_id: String,
    ) -> Result<(), FfiError> {
        self.controller
            .remove_track_from_playlist(playlist_id, track_id)?;
        Ok(())
    }

    pub fn deduplicate_playlist(&self, playlist_id: String) -> Result<u32, FfiError> {
        let removed = self.controller.deduplicate_playlist(playlist_id)?;
        Ok(u32::try_from(removed).unwrap_or(u32::MAX))
    }

    pub fn push_local_playlist_to_cloud(&self, playlist_id: String) -> Result<(), FfiError> {
        self.controller.push_local_playlist_to_cloud(playlist_id)?;
        Ok(())
    }

    pub fn toggle_like(&self, track_id: String) -> Result<bool, FfiError> {
        Ok(self.controller.toggle_like(&track_id)?)
    }

    pub fn track_share_link(&self, track: FfiTrack) -> Option<String> {
        let t: Track = track.into();
        self.controller.track_share_link(&t)
    }

    pub fn format_share_tracklist(
        &self,
        title: String,
        share_url: Option<String>,
        tracks: Vec<FfiTrack>,
    ) -> String {
        let converted: Vec<Track> = tracks.into_iter().map(Into::into).collect();
        self.controller
            .format_share_tracklist(&title, share_url.as_deref(), &converted)
    }

    pub fn format_share_csv(&self, tracks: Vec<FfiTrack>) -> String {
        let converted: Vec<Track> = tracks.into_iter().map(Into::into).collect();
        self.controller.format_share_csv(&converted)
    }

    pub fn import_playlist_text(
        &self,
        playlist_name: String,
        raw_text: String,
    ) -> Result<FfiPlaylist, FfiError> {
        Ok(self
            .controller
            .import_playlist_text(playlist_name, raw_text)?
            .into())
    }

    pub fn play_next(&self, track: FfiTrack) {
        self.controller.play_next(track.into());
    }

    pub fn append_to_queue(&self, track: FfiTrack) {
        self.controller.append_to_queue(track.into());
    }

    pub fn jump_to_upcoming(&self, offset: u32) -> Result<(), FfiError> {
        self.controller.jump_to_upcoming(offset as usize)?;
        Ok(())
    }

    pub fn move_queue_item_up(&self, offset: u32) -> bool {
        self.controller.move_queue_item_up(offset as usize)
    }

    pub fn move_queue_item_down(&self, offset: u32) -> bool {
        self.controller.move_queue_item_down(offset as usize)
    }

    pub fn remove_queue_item(&self, offset: u32) -> bool {
        self.controller.remove_queue_item(offset as usize)
    }

    pub fn clear_up_next(&self) {
        self.controller.clear_up_next();
    }

    pub fn save_queue_as_playlist(&self, name: String) -> Result<FfiPlaylist, FfiError> {
        Ok(self.controller.save_queue_as_playlist(name)?.into())
    }

    pub fn copy_queue_tracklist(&self) -> String {
        self.controller.copy_queue_tracklist()
    }

    // --- M2 Accounts & Two-Way Sync ---

    pub fn get_account_status(&self) -> FfiAccountStatus {
        self.controller.get_account_status().into()
    }

    pub fn get_spotify_web_cookie_for_refresh(&self) -> Option<String> {
        self.controller.get_spotify_web_cookie_for_refresh()
    }

    pub fn set_spotify_web_expiry_ms(&self, expires_at_ms: i64) -> Result<(), FfiError> {
        self.controller.set_spotify_web_expiry_ms(expires_at_ms)?;
        Ok(())
    }

    pub fn set_spotify_session(
        &self,
        access_token: String,
        cookie: String,
        user_name: String,
        user_id: String,
        trigger_sync: bool,
    ) -> Result<(), FfiError> {
        self.controller.set_spotify_session(
            access_token,
            cookie,
            user_name,
            user_id,
            trigger_sync,
        )?;
        Ok(())
    }

    pub fn sync_spotify_account(&self) {
        self.controller.sync_spotify_account();
    }

    pub fn logout_spotify(&self) -> Result<(), FfiError> {
        self.controller.logout_spotify()?;
        Ok(())
    }

    pub fn set_ytm_session(
        &self,
        cookie: String,
        sapisid: String,
        visitor_data: String,
        channel_name: String,
        account_id: String,
    ) -> Result<(), FfiError> {
        self.controller
            .set_ytm_session(cookie, sapisid, visitor_data, channel_name, account_id)?;
        Ok(())
    }

    pub fn sync_ytm_account(&self) {
        self.controller.sync_ytm_account();
    }

    pub fn logout_ytm(&self) -> Result<(), FfiError> {
        self.controller.logout_ytm()?;
        Ok(())
    }

    pub fn sync_subsonic(
        &self,
        base_url: String,
        username: String,
        password: String,
    ) -> Result<(), FfiError> {
        self.controller
            .sync_subsonic(base_url, username, password)?;
        Ok(())
    }

    pub fn logout_subsonic(&self) -> Result<(), FfiError> {
        self.controller.logout_subsonic()?;
        Ok(())
    }

    // --- M3 Synced Lyrics, Video Clip, EQ/AutoEq/APO & Theme Studio ---

    pub fn load_lyrics(&self, track: FfiTrack) {
        self.controller.load_lyrics(track.into());
    }

    pub fn fetch_track_lyrics(&self, track: FfiTrack) -> FfiLyricsState {
        self.controller.fetch_track_lyrics(&track.into()).into()
    }

    pub fn nudge_lyrics_offset_ms(&self, delta_ms: i64) -> i64 {
        self.controller.nudge_lyrics_offset_ms(delta_ms)
    }

    pub fn resolve_video_streams(&self, track: FfiTrack) {
        self.controller.resolve_video_streams(track.into());
    }

    pub fn list_eq_presets(&self) -> Vec<String> {
        self.controller.list_eq_presets()
    }

    pub fn apply_eq_preset(&self, preset_name: String) -> Result<FfiEqConfig, FfiError> {
        Ok(self.controller.apply_eq_preset(&preset_name)?.into())
    }

    pub fn search_autoeq(&self, query: String) -> Vec<FfiAutoEqProfile> {
        self.controller
            .search_autoeq(&query)
            .into_iter()
            .map(Into::into)
            .collect()
    }

    pub fn apply_autoeq_profile(&self, profile_name: String) -> Result<FfiEqConfig, FfiError> {
        Ok(self.controller.apply_autoeq_profile(&profile_name)?.into())
    }

    pub fn import_eq_apo(&self, apo_text: String) -> Result<FfiEqConfig, FfiError> {
        Ok(self.controller.import_eq_apo(&apo_text)?.into())
    }

    pub fn export_eq_apo(&self) -> String {
        self.controller.export_eq_apo()
    }

    pub fn apply_theme_preset(&self, preset_name: String) -> Result<FfiThemeConfig, FfiError> {
        Ok(self.controller.apply_theme_preset(&preset_name)?.into())
    }

    pub fn export_theme_json(&self) -> Result<String, FfiError> {
        Ok(self.controller.export_theme_json()?)
    }

    pub fn import_theme_json(&self, raw_json: String) -> Result<FfiThemeConfig, FfiError> {
        Ok(self.controller.import_theme_json(&raw_json)?.into())
    }

    // --- M4 Zero-Pairing Ferric Connect ---

    pub fn get_connect_state(&self) -> FfiConnectState {
        self.controller.get_connect_state().into()
    }

    pub fn is_connect_enabled(&self) -> bool {
        self.controller.is_connect_enabled()
    }

    pub fn set_connect_enabled(&self, enabled: bool) {
        self.controller.set_connect_enabled(enabled);
    }

    pub fn notify_mdns_peer(
        &self,
        device_id: String,
        device_name: String,
        device_kind: FfiDeviceKind,
        ip: String,
        tcp_port: u16,
        room_tags_hex: String,
    ) {
        self.controller.notify_mdns_peer(
            device_id,
            device_name,
            device_kind.into(),
            ip,
            tcp_port,
            room_tags_hex,
        );
    }

    pub fn connect_switch_speaker(&self, target_device_id: String) {
        self.controller.connect_switch_speaker(target_device_id);
    }

    pub fn connect_set_remote_volume(&self, target_device_id: String, volume_norm: f32) {
        self.controller
            .connect_set_remote_volume(target_device_id, volume_norm);
    }

    pub fn connect_pair_qr(&self, uri: String) {
        self.controller.connect_pair_qr(uri);
    }

    pub fn connect_approve_peer(&self, device_id: String) {
        self.controller.connect_approve_peer(device_id);
    }

    pub fn connect_deny_peer(&self, device_id: String) {
        self.controller.connect_deny_peer(device_id);
    }

    pub fn connect_revoke_trusted_device(&self, device_id: String) {
        self.controller.connect_revoke_trusted_device(device_id);
    }

    pub fn set_connect_foreground(&self, foreground: bool) {
        self.controller.set_connect_foreground(foreground);
    }

    pub fn connect_get_qr_code(&self, regenerate: bool) -> FfiQrCode {
        let (uri, size, modules) = self.controller.connect_qr_matrix(regenerate);
        FfiQrCode {
            uri,
            size: u32::try_from(size).unwrap_or(0),
            modules,
        }
    }

    // --- M5 Offline Downloads & Storage Diagnostics ---

    pub fn download_track(&self, track: FfiTrack) {
        self.controller.download_track(track.into());
    }

    pub fn download_playlist(&self, playlist_id: String) -> Result<(), FfiError> {
        self.controller.download_playlist(playlist_id)?;
        Ok(())
    }

    pub fn download_tracks(&self, tracks: Vec<FfiTrack>) {
        self.controller
            .download_tracks(tracks.into_iter().map(Into::into).collect());
    }

    pub fn set_sleep_timer_minutes(&self, minutes: u32) {
        self.controller.set_sleep_timer_minutes(minutes);
    }

    pub fn get_sleep_timer_remaining_secs(&self) -> u64 {
        self.controller.sleep_timer_remaining_secs()
    }

    pub fn list_offline_track_ids(&self) -> Result<Vec<String>, FfiError> {
        Ok(self.controller.list_offline_track_ids()?)
    }

    pub fn list_offline_tracks(&self) -> Result<Vec<FfiTrack>, FfiError> {
        Ok(self
            .controller
            .list_offline_tracks()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn delete_offline_track(&self, track_id: String) -> Result<(), FfiError> {
        self.controller.delete_offline_track(&track_id)?;
        Ok(())
    }

    pub fn delete_all_offline_downloads(&self) -> Result<u32, FfiError> {
        let removed = self.controller.delete_all_offline_downloads()?;
        Ok(u32::try_from(removed).unwrap_or(u32::MAX))
    }

    pub fn get_storage_stats(&self) -> Result<FfiStorageStats, FfiError> {
        Ok(self.controller.get_storage_stats()?.into())
    }

    pub fn clear_audio_cache(&self) -> u64 {
        self.controller.clear_audio_cache()
    }

    pub fn clear_artwork_cache(&self) -> u64 {
        self.controller.clear_artwork_cache()
    }

    pub fn check_latest_release(
        &self,
        current_version: String,
    ) -> Result<Option<FfiReleaseInfo>, FfiError> {
        let res = self
            .controller
            .check_latest_android_release(&current_version)
            .map_err(|reason| FfiError::Internal { reason })?;
        Ok(
            res.map(|(tag, version, release_url, summary)| FfiReleaseInfo {
                tag,
                version,
                release_url,
                summary,
            }),
        )
    }

    pub fn download_android_update(
        &self,
        tag: String,
        current_version: String,
        preferred_abis: Vec<String>,
    ) -> Result<String, FfiError> {
        self.controller
            .download_android_update_apk(&tag, &current_version, &preferred_abis)
            .map_err(|reason| FfiError::Internal { reason })
    }

    pub fn cancel_android_update_download(&self) {
        self.controller.cancel_update_download();
    }

    // --- Ferric Social Native (Supabase) & Spotify-Native Social ---

    pub fn social_me(&self) -> Result<FfiSocialMeBundle, FfiError> {
        Ok(self.controller.social_me()?.into())
    }

    pub fn social_update_profile(
        &self,
        req: FfiSocialUpdateProfileRequest,
    ) -> Result<FfiSocialProfileSummary, FfiError> {
        Ok(self.controller.social_update_profile(req.into())?.into())
    }

    pub fn social_search_profiles(
        &self,
        query: String,
    ) -> Result<Vec<FfiSocialProfileSummary>, FfiError> {
        Ok(self
            .controller
            .social_search_profiles(query)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn social_get_profile(&self, handle: String) -> Result<FfiSocialProfileDetail, FfiError> {
        Ok(self.controller.social_get_profile(handle)?.into())
    }

    pub fn social_follow(
        &self,
        handle: String,
        follow: bool,
    ) -> Result<FfiSocialFollowOutcome, FfiError> {
        Ok(self.controller.social_follow(handle, follow)?.into())
    }

    pub fn social_list_follows(
        &self,
        handle: Option<String>,
        followers: bool,
    ) -> Result<Vec<FfiSocialProfileSummary>, FfiError> {
        Ok(self
            .controller
            .social_list_follows(handle, followers)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn social_list_friends(
        &self,
        handle: Option<String>,
    ) -> Result<Vec<FfiSocialProfileSummary>, FfiError> {
        Ok(self
            .controller
            .social_list_friends(handle)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn social_inbox(&self) -> Result<FfiSocialInboxBundle, FfiError> {
        Ok(self.controller.social_inbox()?.into())
    }

    pub fn social_thread_messages(
        &self,
        peer_handle: Option<String>,
        group_id: Option<String>,
        mark_read: bool,
    ) -> Result<FfiSocialThreadBundle, FfiError> {
        Ok(self
            .controller
            .social_thread_messages(peer_handle, group_id, mark_read)?
            .into())
    }

    pub fn social_thread_action(
        &self,
        peer_handle: String,
        decision: String,
    ) -> Result<String, FfiError> {
        Ok(self
            .controller
            .social_thread_action(peer_handle, decision)?)
    }

    pub fn social_message_react(
        &self,
        message_id: i64,
        is_group: bool,
        reaction_key: String,
    ) -> Result<Vec<FfiSocialReactionCount>, FfiError> {
        Ok(self
            .controller
            .social_message_react(message_id, is_group, reaction_key)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn social_group_create(
        &self,
        name: String,
        member_handles: Vec<String>,
    ) -> Result<FfiSocialGroupSummary, FfiError> {
        Ok(self
            .controller
            .social_group_create(name, member_handles)?
            .into())
    }

    pub fn social_group_add_member(
        &self,
        group_id: String,
        member_handle: String,
    ) -> Result<(), FfiError> {
        self.controller
            .social_group_add_member(group_id, member_handle)?;
        Ok(())
    }

    pub fn social_group_leave(&self, group_id: String) -> Result<(), FfiError> {
        self.controller.social_group_leave(group_id)?;
        Ok(())
    }

    pub fn social_group_rename(&self, group_id: String, name: String) -> Result<(), FfiError> {
        self.controller.social_group_rename(group_id, name)?;
        Ok(())
    }

    pub fn social_group_remove_member(
        &self,
        group_id: String,
        member_handle: String,
    ) -> Result<(), FfiError> {
        self.controller
            .social_group_remove_member(group_id, member_handle)?;
        Ok(())
    }

    pub fn social_group_delete(&self, group_id: String) -> Result<(), FfiError> {
        self.controller.social_group_delete(group_id)?;
        Ok(())
    }

    pub fn social_message_edit(
        &self,
        message_id: i64,
        is_group: bool,
        body: String,
    ) -> Result<(), FfiError> {
        self.controller
            .social_message_edit(message_id, is_group, body)?;
        Ok(())
    }

    pub fn social_message_delete(&self, message_id: i64, is_group: bool) -> Result<(), FfiError> {
        self.controller
            .social_message_delete(message_id, is_group)?;
        Ok(())
    }

    pub fn social_unpublish_playlist(&self, playlist_id: String) -> Result<(), FfiError> {
        self.controller.social_unpublish_playlist(playlist_id)?;
        Ok(())
    }

    pub fn social_remove_follower(&self, follower_handle: String) -> Result<(), FfiError> {
        self.controller.social_remove_follower(follower_handle)?;
        Ok(())
    }

    pub fn social_jam_queue_remove(&self, room_code: String, index: u32) -> Result<(), FfiError> {
        self.controller.social_jam_queue_remove(room_code, index)?;
        Ok(())
    }

    pub fn social_feed(&self) -> Result<Vec<FfiSocialFeedItem>, FfiError> {
        Ok(self
            .controller
            .social_feed()?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn social_update_presence(&self, track: FfiTrack, is_playing: bool, position_ms: u64) {
        self.controller
            .social_update_presence_async(track.into(), is_playing, position_ms);
    }

    pub fn social_update_idle_presence(&self, online: bool) {
        self.controller.social_update_idle_presence_async(online);
    }

    pub fn social_update_idle_presence_ex(&self, online: bool, explicit_pause: bool) {
        self.controller
            .social_update_idle_presence_ex_async(online, explicit_pause);
    }

    pub fn social_publish_playlist(
        &self,
        playlist_id: String,
    ) -> Result<FfiSocialSharedPlaylistSummary, FfiError> {
        Ok(self.controller.social_publish_playlist(playlist_id)?.into())
    }

    pub fn social_save_shared_playlist(
        &self,
        playlist_id: String,
    ) -> Result<FfiPlaylist, FfiError> {
        Ok(self
            .controller
            .social_save_shared_playlist(playlist_id)?
            .into())
    }

    pub fn social_blend(&self, friend_handle: String) -> Result<FfiSocialBlendBundle, FfiError> {
        Ok(self.controller.social_blend(friend_handle)?.into())
    }

    pub fn social_save_blend_playlist(
        &self,
        blend: FfiSocialBlendBundle,
    ) -> Result<FfiPlaylist, FfiError> {
        let native = blend.into();
        Ok(self.controller.social_save_blend_playlist(&native)?.into())
    }

    pub fn social_messages_list(
        &self,
        peer_handle: Option<String>,
    ) -> Result<Vec<FfiSocialMessageItem>, FfiError> {
        Ok(self
            .controller
            .social_messages_list(peer_handle)?
            .into_iter()
            .map(Into::into)
            .collect())
    }

    pub fn social_message_send(&self, req: FfiSocialSendMessageRequest) -> Result<(), FfiError> {
        self.controller.social_message_send(req.into())?;
        Ok(())
    }

    pub fn social_jam_create(
        &self,
        room_name: String,
        allow_guest_control: bool,
    ) -> Result<FfiSocialJamRoom, FfiError> {
        Ok(self
            .controller
            .social_jam_create(room_name, allow_guest_control)?
            .into())
    }

    pub fn social_jam_join(&self, room_code: String) -> Result<FfiSocialJamRoom, FfiError> {
        Ok(self.controller.social_jam_join(room_code)?.into())
    }

    pub fn social_jam_state(&self, room_code: String) -> Result<FfiSocialJamRoom, FfiError> {
        Ok(self.controller.social_jam_state(room_code)?.into())
    }

    pub fn social_jam_sync(
        &self,
        room_code: String,
        allow_guest_control: Option<bool>,
    ) -> Result<(), FfiError> {
        self.controller
            .social_jam_sync(room_code, allow_guest_control)?;
        Ok(())
    }

    pub fn social_jam_queue_add(
        &self,
        room_code: String,
        track: Option<FfiTrack>,
    ) -> Result<(), FfiError> {
        self.controller
            .social_jam_queue_add(room_code, track.map(Into::into))?;
        Ok(())
    }

    pub fn social_jam_leave(&self, room_code: String) -> Result<(), FfiError> {
        self.controller.social_jam_leave(room_code)?;
        Ok(())
    }

    pub fn spotify_search_users(&self, query: String) -> Result<FfiSpotifyFollowsResult, FfiError> {
        Ok(self.controller.spotify_search_users(query)?.into())
    }

    pub fn spotify_lookup_user_profile(
        &self,
        raw_input: String,
    ) -> Result<FfiSpotifyPublicProfile, FfiError> {
        Ok(self
            .controller
            .spotify_lookup_user_profile(raw_input)?
            .into())
    }

    pub fn spotify_follow_user(&self, raw_user_id: String, follow: bool) -> Result<(), FfiError> {
        self.controller.spotify_follow_user(raw_user_id, follow)?;
        Ok(())
    }

    pub fn spotify_list_follows(
        &self,
        followers: bool,
        target_user_id: Option<String>,
    ) -> Result<FfiSpotifyFollowsResult, FfiError> {
        Ok(self
            .controller
            .spotify_list_follows(followers, target_user_id)?
            .into())
    }

    pub fn spotify_follow_and_import_playlist(
        &self,
        playlist_id: String,
    ) -> Result<FfiPlaylist, FfiError> {
        Ok(self
            .controller
            .spotify_follow_and_import_playlist(playlist_id)?
            .into())
    }

    pub fn shutdown(&self) {
        self.controller.shutdown();
    }
}
