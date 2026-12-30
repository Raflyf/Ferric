//! Pure-Rust YouTube Music InnerTube client for Zero-Login Guest Mode (Home feed, live Search,
//! and direct audio stream caching) and 1-Click Google Account Sign-In (`SAPISIDHASH` session).

use crate::yt_cleaner::clean_youtube_metadata;
use crate::{ProviderError, ProviderResult};
use ferric_core::models::{AudioQuality, Playlist, Track, TrackSource, VideoQuality};
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, AtomicUsize, Ordering};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const YTM_ORIGIN: &str = "https://music.youtube.com";
const YT_ORIGIN: &str = "https://www.youtube.com";
const WEB_REMIX_VERSION: &str = "1.20260707.12.00";
const WEB_REMIX_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";
const VISIONOS_VERSION: &str = "0.1";
pub const VISIONOS_UA: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15";
const VISIONOS_MODERN_VERSION: &str = "1.02";
const VISIONOS_MODERN_UA: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
const ANDROID_KIDS_VERSION: &str = "7.36.1";
const ANDROID_KIDS_UA: &str =
    "com.google.android.apps.youtube.kids/7.36.1 (Linux; U; Android 13) gzip";
const PO_TOKEN_EXPERIMENT_ID: &str = "52227522";
const STREAM_CHUNK_BYTES: u64 = 512 * 1024;
const STREAM_CONCURRENCY: usize = 3;
const MAX_SINGLE_STREAM_BYTES: u64 = 256 * 1024 * 1024;
#[cfg(target_os = "android")]
pub const MAX_STREAM_CACHE_BYTES: u64 = 128 * 1024 * 1024;
#[cfg(not(target_os = "android"))]
pub const MAX_STREAM_CACHE_BYTES: u64 = 512 * 1024 * 1024;
#[cfg(target_os = "android")]
pub const MAX_ARTWORK_CACHE_BYTES: u64 = 24 * 1024 * 1024;
#[cfg(not(target_os = "android"))]
pub const MAX_ARTWORK_CACHE_BYTES: u64 = 96 * 1024 * 1024;

use std::sync::{Mutex, OnceLock};

static STREAM_PRUNE_LOCK: OnceLock<Mutex<()>> = OnceLock::new();
static ARTWORK_PRUNE_LOCK: OnceLock<Mutex<()>> = OnceLock::new();
static LAST_ARTWORK_PRUNE_TS: AtomicU64 = AtomicU64::new(0);
static ARTWORK_WRITES_SINCE_PRUNE: AtomicUsize = AtomicUsize::new(0);
static GUEST_VISITOR_CACHE: OnceLock<Mutex<Option<(String, Instant)>>> = OnceLock::new();
static VISIONOS_AUTH_REJECTED_TS: AtomicU64 = AtomicU64::new(0);
const VISIONOS_AUTH_COOLDOWN_SECS: u64 = 600;
static HOME_REFRESH_EPOCH: AtomicUsize = AtomicUsize::new(0);
static HOME_MORE_EPOCH: AtomicUsize = AtomicUsize::new(0);
type ExploreShelfCache = Option<(Instant, Vec<YtmHomeShelf>)>;
static CACHED_EXPLORE_SHELVES: OnceLock<Mutex<ExploreShelfCache>> = OnceLock::new();
type MoodGenreCache = Option<(Instant, Vec<YtmGenreCategory>)>;
static CACHED_MOODS_AND_GENRES: OnceLock<Mutex<MoodGenreCache>> = OnceLock::new();

fn extract_strict_https_host(raw: &str) -> Option<String> {
    if raw
        .bytes()
        .any(|b| b.is_ascii_control() || b == b' ' || b == b'\\')
    {
        return None;
    }
    let rest = raw.strip_prefix("https://")?;
    let authority = rest.split(['/', '?', '#']).next().unwrap_or("");
    if authority.is_empty()
        || authority.contains('@')
        || authority.contains(':')
        || authority.contains('[')
        || authority.contains(']')
    {
        return None;
    }
    let host = authority.to_ascii_lowercase();
    if host.starts_with('.') || host.ends_with('.') || !host.contains('.') {
        return None;
    }
    for label in host.split('.') {
        if label.is_empty()
            || label.starts_with('-')
            || label.ends_with('-')
            || !label
                .bytes()
                .all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
        {
            return None;
        }
    }
    Some(host)
}

/// Strictly allowlist HTTPS album/artist cover hosts (prevents SSRF via untrusted thumbnail URLs).
pub fn is_allowed_artwork_url(raw: &str) -> bool {
    let Some(host) = extract_strict_https_host(raw) else {
        return false;
    };
    host == "googleusercontent.com"
        || host.ends_with(".googleusercontent.com")
        || host == "ggpht.com"
        || host.ends_with(".ggpht.com")
        || host == "i.ytimg.com"
        || host == "i9.ytimg.com"
        || host == "scdn.co"
        || host.ends_with(".scdn.co")
        || host == "spotifycdn.com"
        || host.ends_with(".spotifycdn.com")
        || host == "spotifycdn.net"
        || host.ends_with(".spotifycdn.net")
        || host == "platform-lookaside.fbsbx.com"
        || host == "lookaside.fbsbx.com"
        || host.ends_with(".fbcdn.net")
}

/// Strictly allowlist HTTPS media CDN hosts (`*.googlevideo.com`) for audio & video streams.
pub fn is_allowed_stream_url(raw: &str) -> bool {
    let Some(host) = extract_strict_https_host(raw) else {
        return false;
    };
    host == "googlevideo.com" || host.ends_with(".googlevideo.com")
}

/// Enforce a serialized LRU disk-space cap on a flat cache directory.
/// Removes stale `.part` leftovers (>30 min old) without touching active `.part` files or
/// `protect_path`, then evicts oldest-modified finalized files until `total <= max_bytes`.
fn prune_cache_dir_lru_with_lock(
    lock_cell: &OnceLock<Mutex<()>>,
    cache_dir: &Path,
    max_bytes: u64,
    protect_path: Option<&Path>,
) {
    let lock = lock_cell.get_or_init(|| Mutex::new(()));
    let _guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    let Ok(entries) = fs::read_dir(cache_dir) else {
        return;
    };
    let now = SystemTime::now();
    let mut files: Vec<(PathBuf, u64, SystemTime)> = Vec::new();
    let mut total: u64 = 0;
    for entry in entries.flatten() {
        let path = entry.path();
        if let Ok(meta) = entry.metadata()
            && meta.is_file()
        {
            let modified = meta.modified().unwrap_or(UNIX_EPOCH);
            let is_part = path
                .extension()
                .and_then(|e| e.to_str())
                .is_some_and(|e| e.eq_ignore_ascii_case("part"));
            if is_part {
                if now
                    .duration_since(modified)
                    .is_ok_and(|age| age > Duration::from_secs(30 * 60))
                {
                    let _ = fs::remove_file(&path);
                }
                continue;
            }
            let len = meta.len();
            total = total.saturating_add(len);
            if protect_path.is_some_and(|p| p == path.as_path() || rg_sidecar_path(p) == path) {
                continue;
            }
            files.push((path, len, modified));
        }
    }
    if total <= max_bytes {
        return;
    }
    files.sort_by_key(|(_, _, m)| *m);
    for (path, len, _) in files {
        if total <= max_bytes {
            break;
        }
        if fs::remove_file(&path).is_ok() {
            total = total.saturating_sub(len);
            let sidecar = rg_sidecar_path(&path);
            if sidecar != path {
                let _ = fs::remove_file(sidecar);
            }
        }
    }
}

fn prune_cache_dir_lru(cache_dir: &Path, max_bytes: u64, protect_path: Option<&Path>) {
    prune_cache_dir_lru_with_lock(&STREAM_PRUNE_LOCK, cache_dir, max_bytes, protect_path);
}

fn maybe_prune_artwork_cache_lru(cache_dir: &Path, protect_path: Option<&Path>) {
    let writes = ARTWORK_WRITES_SINCE_PRUNE.fetch_add(1, Ordering::Relaxed) + 1;
    let now = unix_timestamp_secs();
    let last = LAST_ARTWORK_PRUNE_TS.load(Ordering::Relaxed);
    if writes < 16 && now.saturating_sub(last) < 30 {
        return;
    }
    ARTWORK_WRITES_SINCE_PRUNE.store(0, Ordering::Relaxed);
    LAST_ARTWORK_PRUNE_TS.store(now, Ordering::Relaxed);
    prune_cache_dir_lru_with_lock(
        &ARTWORK_PRUNE_LOCK,
        cache_dir,
        MAX_ARTWORK_CACHE_BYTES,
        protect_path,
    );
}

/// Enforce strict LRU disk budgets on both stream and artwork caches at startup or trim events.
pub fn enforce_media_cache_limits(cache_dir: &Path) {
    let stream_dir = cache_dir.join("stream_cache");
    if stream_dir.is_dir() {
        prune_cache_dir_lru_with_lock(
            &STREAM_PRUNE_LOCK,
            &stream_dir,
            MAX_STREAM_CACHE_BYTES,
            None,
        );
    }
    let artwork_dir = cache_dir.join("artwork_cache");
    if artwork_dir.is_dir() {
        prune_cache_dir_lru_with_lock(
            &ARTWORK_PRUNE_LOCK,
            &artwork_dir,
            MAX_ARTWORK_CACHE_BYTES,
            None,
        );
    }
}

fn touch_cache_mtime(path: &Path) {
    if let Ok(file) = fs::OpenOptions::new().write(true).open(path) {
        let _ = file.set_modified(SystemTime::now());
    }
}

fn parse_mp4_descriptor_len(buf: &[u8], pos: usize) -> Option<(usize, usize)> {
    let mut len: usize = 0;
    let mut i = pos;
    for _ in 0..4 {
        let b = *buf.get(i)?;
        i += 1;
        len = (len << 7) | usize::from(b & 0x7F);
        if (b & 0x80) == 0 {
            return Some((len, i));
        }
    }
    None
}

/// Inspect the ISO BMFF `esds` box (if present in the header) and return `true` when it declares
/// an MPEG-4 Audio (`objectTypeIndication == 0x40`) stream whose AudioObjectType is NOT AAC-LC
/// (`AOT != 2`, e.g. HE-AAC v1 `AOT=5` / YouTube itag 139 or HE-AAC v2 `AOT=29`), which Symphonia's
/// AAC decoder cannot decode.
fn mp4_esds_has_unsupported_aac_aot(buf: &[u8]) -> bool {
    let mut search_from = 0usize;
    while let Some(rel) = buf[search_from..].windows(4).position(|w| w == b"esds") {
        let esds_pos = search_from + rel;
        search_from = esds_pos + 4;
        // FullBox version(1) + flags(3) must be zero, followed by ES_Descriptor tag (0x03).
        let Some(vf) = buf.get(esds_pos + 4..esds_pos + 8) else {
            break;
        };
        if vf != [0, 0, 0, 0] {
            continue;
        }
        let mut p = esds_pos + 8;
        if buf.get(p) != Some(&0x03) {
            continue;
        }
        let Some((es_len, next_p)) = parse_mp4_descriptor_len(buf, p + 1) else {
            continue;
        };
        let es_end = next_p.saturating_add(es_len).min(buf.len());
        p = next_p;
        // ES_ID (2 bytes) + flags (1 byte)
        let Some(&flags) = buf.get(p + 2) else {
            continue;
        };
        p += 3;
        if (flags & 0x80) != 0 {
            p = p.saturating_add(2);
        }
        if (flags & 0x40) != 0 {
            let Some(&url_len) = buf.get(p) else {
                continue;
            };
            p = p.saturating_add(1 + usize::from(url_len));
        }
        if (flags & 0x20) != 0 {
            p = p.saturating_add(2);
        }
        // DecoderConfigDescriptor tag (0x04)
        if p >= es_end || buf.get(p) != Some(&0x04) {
            continue;
        }
        let Some((dc_len, dc_start)) = parse_mp4_descriptor_len(buf, p + 1) else {
            continue;
        };
        let dc_end = dc_start.saturating_add(dc_len).min(es_end);
        // Fixed 13-byte DecoderConfigDescriptor body:
        // objectTypeIndication(1) + streamType(1) + bufferSizeDB(3) + maxBitrate(4) + avgBitrate(4)
        if dc_start.saturating_add(13) > dc_end {
            continue;
        }
        let obj_type_indication = buf[dc_start];
        if obj_type_indication != 0x40 {
            continue;
        }
        let dsi_tag_pos = dc_start + 13;
        if dsi_tag_pos >= dc_end || buf.get(dsi_tag_pos) != Some(&0x05) {
            continue;
        }
        let Some((dsi_len, dsi_start)) = parse_mp4_descriptor_len(buf, dsi_tag_pos + 1) else {
            continue;
        };
        if dsi_len == 0 || dsi_start >= dc_end {
            continue;
        }
        let b0 = buf[dsi_start];
        let aot = (b0 >> 3) & 0x1F;
        // Symphonia `symphonia-codec-aac` strictly supports AudioObjectType::Lc (2).
        if aot != 2 {
            return true;
        }
    }
    false
}

fn is_valid_audio_container_header(path: &Path, ext: &str) -> bool {
    use std::io::Read;
    let Ok(mut file) = File::open(path) else {
        return false;
    };
    if ext.eq_ignore_ascii_case("webm") {
        let mut hdr = [0u8; 16];
        let Ok(n) = file.read(&mut hdr) else {
            return false;
        };
        // EBML / Matroska / WebM header signature.
        n >= 12 && hdr[0..4] == [0x1A, 0x45, 0xDF, 0xA3]
    } else if ext.eq_ignore_ascii_case("m4a") {
        let mut buf = vec![0u8; 32 * 1024];
        let mut filled = 0usize;
        while filled < buf.len() {
            match file.read(&mut buf[filled..]) {
                Ok(0) => break,
                Ok(n) => filled += n,
                Err(_) => return false,
            }
        }
        if filled < 12 {
            return false;
        }
        // ISO BMFF / MP4 top-level box type (`ftyp`, `moov`, `mdat`, `free`, `wide`).
        if !matches!(&buf[4..8], b"ftyp" | b"moov" | b"mdat" | b"free" | b"wide") {
            return false;
        }
        // Self-heal stale `_low.m4a` cache files containing HE-AAC (`mp4a.40.5`, itag 139)
        // which Symphonia's AAC-LC decoder rejects.
        !mp4_esds_has_unsupported_aac_aot(&buf[..filled])
    } else {
        let mut hdr = [0u8; 16];
        let Ok(n) = file.read(&mut hdr) else {
            return false;
        };
        n >= 12
    }
}

#[derive(Clone, Default)]
pub struct YtmSession {
    pub visitor_data: String,
    pub cookie: String,
    pub sapisid: String,
}

impl std::fmt::Debug for YtmSession {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        let redact = |s: &str| if s.is_empty() { "" } else { "[REDACTED]" };
        f.debug_struct("YtmSession")
            .field("visitor_data", &redact(&self.visitor_data))
            .field("cookie", &redact(&self.cookie))
            .field("sapisid", &redact(&self.sapisid))
            .finish()
    }
}

impl YtmSession {
    pub fn guest(visitor_data: String) -> Self {
        Self {
            visitor_data,
            cookie: String::new(),
            sapisid: String::new(),
        }
    }

    pub fn is_signed_in(&self) -> bool {
        !self.cookie.trim().is_empty() && !self.sapisid.trim().is_empty()
    }
}

#[derive(Debug, Clone)]
pub struct YtmHomeFeed {
    pub visitor_data: String,
    pub playlist: Playlist,
    pub tracks: Vec<Track>,
}

#[derive(Debug, Clone)]
pub struct YtmAccountLibrary {
    pub display_name: String,
    pub account_id: String,
    pub visitor_data: String,
    pub liked_tracks: Vec<Track>,
    pub playlists: Vec<(Playlist, Vec<Track>)>,
    pub home_tracks: Vec<Track>,
    pub liked_complete: bool,
    pub playlists_complete: bool,
}

#[derive(Debug, Clone)]
pub struct CachedAudioStream {
    pub path: PathBuf,
    pub codec: String,
    pub bitrate_kbps: u32,
    pub duration_ms: u64,
    pub replay_gain_db: i32,
}

#[derive(Debug, Clone)]
pub struct VideoStreamOption {
    pub quality: VideoQuality,
    pub label: String,
    pub width: u32,
    pub height: u32,
    pub bitrate_kbps: u32,
    pub url: String,
    pub mime: String,
    pub user_agent: String,
}

#[derive(Debug, Clone)]
pub struct YtmMoodChip {
    pub title: String,
    pub params: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct YtmGenreCategory {
    pub title: String,
    pub params: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum YtmCardKind {
    Song,
    Album,
    Playlist,
    Artist,
}

#[derive(Debug, Clone)]
pub struct YtmShelfCard {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub kind: YtmCardKind,
    pub browse_id: Option<String>,
    pub video_id: Option<String>,
    pub thumbnail_url: Option<String>,
}

#[derive(Debug, Clone)]
pub struct YtmHomeShelf {
    pub title: String,
    pub cards: Vec<YtmShelfCard>,
}

#[derive(Debug, Clone, Default)]
pub struct YtmRichHome {
    pub visitor_data: String,
    pub chips: Vec<YtmMoodChip>,
    pub quick_picks: Vec<Track>,
    pub shelves: Vec<YtmHomeShelf>,
    pub all_tracks: Vec<Track>,
    pub continuation_token: Option<String>,
}

#[derive(Debug, Clone)]
pub struct YtmBrowseDetail {
    pub browse_id: String,
    pub title: String,
    pub subtitle: String,
    pub description: String,
    pub thumbnail_url: Option<String>,
    pub kind: YtmCardKind,
    pub tracks: Vec<Track>,
}

#[derive(Debug, Clone, Default)]
pub struct YtmRichSearch {
    pub tracks: Vec<Track>,
    pub cards: Vec<YtmShelfCard>,
}

/// Normalize Google / YouTube thumbnail URLs into crisp square JPEG endpoints
/// so the native JPEG decoder (`makepad_zune_jpeg`) decodes every cover reliably without WebP.
pub fn normalize_ytm_thumbnail_url(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if let Some(hex) = trimmed.strip_prefix("spotify:image:") {
        let id = hex.trim();
        if !id.is_empty()
            && id.len() <= 128
            && id
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
        {
            return format!("https://i.scdn.co/image/{id}");
        }
        return String::new();
    }
    if let Some(raw_mosaic) = trimmed.strip_prefix("spotify:mosaic:") {
        let raw = raw_mosaic.trim();
        if !raw.contains(':') {
            if !raw.is_empty()
                && raw.len() <= 256
                && raw
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
            {
                if raw.len() >= 120 {
                    return format!("https://mosaic.scdn.co/640/{raw}");
                }
                if raw.len() <= 64 {
                    return format!("https://i.scdn.co/image/{raw}");
                }
            }
            return String::new();
        }
        let parts: Vec<&str> = raw
            .split(':')
            .map(str::trim)
            .filter(|p| {
                !p.is_empty()
                    && p.len() <= 64
                    && p.bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
            })
            .collect();
        if parts.len() >= 4 {
            let joined: String = parts.iter().take(4).copied().collect();
            if joined.len() <= 256 {
                return format!("https://mosaic.scdn.co/640/{joined}");
            }
        } else if let Some(first) = parts.first() {
            return format!("https://i.scdn.co/image/{first}");
        }
        return String::new();
    }
    let full = if let Some(rest) = trimmed.strip_prefix("//") {
        format!("https://{rest}")
    } else {
        trimmed.to_string()
    };

    let host = extract_strict_https_host(&full).unwrap_or_default();
    if host == "lh3.googleusercontent.com"
        || host == "yt3.googleusercontent.com"
        || host == "yt3.ggpht.com"
        || host.ends_with(".googleusercontent.com")
        || host.ends_with(".ggpht.com")
    {
        let no_query = full.split('?').next().unwrap_or(&full);
        if let Some(slash_idx) = no_query.rfind('/')
            && let Some(eq_rel) = no_query[slash_idx..].find('=')
        {
            let base = &no_query[..slash_idx + eq_rel];
            return format!("{base}=w600-h600-l90-rj");
        }
        return format!("{no_query}=w600-h600-l90-rj");
    }

    if host == "i.ytimg.com" || host == "i9.ytimg.com" {
        let clean = full.split('?').next().unwrap_or(&full);
        if let Some(rest) = clean
            .strip_prefix("https://i.ytimg.com/vi_webp/")
            .or_else(|| clean.strip_prefix("https://i9.ytimg.com/vi_webp/"))
            && let Some((vid, _)) = rest.split_once('/')
            && is_valid_video_id(vid)
        {
            return format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg");
        }
        if let Some(stem) = clean.strip_suffix("/mqdefault.jpg") {
            return format!("{stem}/hqdefault.jpg");
        }
        if let Some(stem) = clean.strip_suffix("/default.jpg") {
            return format!("{stem}/hqdefault.jpg");
        }
        return clean.to_string();
    }

    full
}

fn ytimg_maxres_candidate(normalized: &str) -> Option<String> {
    let rest = normalized
        .strip_prefix("https://i.ytimg.com/vi/")
        .or_else(|| normalized.strip_prefix("https://i9.ytimg.com/vi/"))?;
    let (vid, file) = rest.split_once('/')?;
    if !is_valid_video_id(vid) {
        return None;
    }
    if matches!(file, "mqdefault.jpg" | "hqdefault.jpg" | "sddefault.jpg") {
        Some(format!("https://i.ytimg.com/vi/{vid}/maxresdefault.jpg"))
    } else {
        None
    }
}

fn extract_best_thumbnail(val: &Value, fallback_video_id: Option<&str>) -> Option<String> {
    let arr = val
        .pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails")
        .or_else(|| val.pointer("/thumbnail/croppedSquareThumbnailRenderer/thumbnail/thumbnails"))
        .or_else(|| val.pointer("/thumbnailRenderer/musicThumbnailRenderer/thumbnail/thumbnails"))
        .or_else(|| val.pointer("/thumbnail/thumbnails"))
        .or_else(|| val.get("thumbnails"))
        .and_then(Value::as_array);

    if let Some(thumbs) = arr {
        let best_url = thumbs
            .iter()
            .filter_map(|t| {
                let url = t.get("url").and_then(Value::as_str)?;
                let w = t.get("width").and_then(Value::as_u64).unwrap_or(0);
                Some((w, url))
            })
            .max_by_key(|(w, _)| *w)
            .map(|(_, u)| normalize_ytm_thumbnail_url(u))
            .filter(|s| !s.is_empty());
        if best_url.is_some() {
            return best_url;
        }
    }

    fallback_video_id
        .filter(|vid| is_valid_video_id(vid))
        .map(|vid| format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg"))
}

static FAILED_ARTWORK_URLS: OnceLock<Mutex<HashMap<String, Instant>>> = OnceLock::new();
const ARTWORK_NEGATIVE_TTL: Duration = Duration::from_secs(300);

fn is_artwork_negatively_cached(key: &str) -> bool {
    let cache = FAILED_ARTWORK_URLS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut map = cache.lock().unwrap_or_else(|p| p.into_inner());
    if let Some(&ts) = map.get(key) {
        if ts.elapsed() < ARTWORK_NEGATIVE_TTL {
            return true;
        }
        map.remove(key);
    }
    false
}

fn record_artwork_negative_cache(key: String) {
    let cache = FAILED_ARTWORK_URLS.get_or_init(|| Mutex::new(HashMap::new()));
    let mut map = cache.lock().unwrap_or_else(|p| p.into_inner());
    if map.len() >= 256 {
        map.retain(|_, ts| ts.elapsed() < ARTWORK_NEGATIVE_TTL);
        if map.len() >= 256 {
            map.clear();
        }
    }
    map.insert(key, Instant::now());
}

fn is_supported_image_bytes(bytes: &[u8]) -> bool {
    (bytes.len() > 256 && bytes[0] == 0xFF && bytes[1] == 0xD8)
        || (bytes.len() > 256
            && bytes[0] == 0x89
            && bytes[1] == 0x50
            && bytes[2] == 0x4E
            && bytes[3] == 0x47)
}

fn resolve_allowed_artwork_redirect(location: &str) -> Option<String> {
    let next = location.trim();
    if next.starts_with("https://") && is_allowed_artwork_url(next) {
        Some(next.to_string())
    } else {
        None
    }
}

/// Return the local disk-cache path for an artwork URL if already downloaded and valid.
pub fn cached_artwork_file(url: &str, cache_dir: &Path) -> Option<std::path::PathBuf> {
    let normalized = normalize_ytm_thumbnail_url(url);
    if normalized.is_empty() {
        return None;
    }
    let key = sha1_hex(normalized.as_bytes());
    let dest = cache_dir.join(format!("{key}.img"));
    dest.is_file().then_some(dest)
}

/// Download and disk-cache album/playlist/artist artwork bytes (JPEG or PNG) with 0 ms cache hits,
/// strict HTTPS host allowlist, allowlist-validated redirects (max 3 hops), and a 128 MiB LRU disk cap.
pub fn download_artwork_bytes(url: &str, cache_dir: &Path) -> ProviderResult<Vec<u8>> {
    let normalized = normalize_ytm_thumbnail_url(url);
    if normalized.is_empty() {
        return Err(ProviderError::Metadata("Empty artwork URL".to_string()));
    }
    if !is_allowed_artwork_url(&normalized) {
        return Err(ProviderError::Metadata(
            "Refused untrusted artwork URL host".to_string(),
        ));
    }
    fs::create_dir_all(cache_dir)?;
    let key = sha1_hex(normalized.as_bytes());
    let dest = cache_dir.join(format!("{key}.img"));
    if let Ok(existing) = fs::read(&dest) {
        if is_supported_image_bytes(&existing) {
            touch_cache_mtime(&dest);
            return Ok(existing);
        }
        // Purge corrupt/truncated cached artwork so a rename failure later cannot leave it stuck.
        let _ = fs::remove_file(&dest);
    }
    if is_artwork_negatively_cached(&key) {
        return Err(ProviderError::Metadata(
            "Artwork temporarily skipped after permanent failure".to_string(),
        ));
    }

    let agent = crate::shared_http_agent();
    if let Some(maxres_url) = ytimg_maxres_candidate(&normalized)
        && let Ok(resp) = agent
            .get(&maxres_url)
            .header("User-Agent", WEB_REMIX_UA)
            .header("Accept", "image/jpeg, image/png")
            .call()
        && (200..300).contains(&resp.status().as_u16())
        && let Ok(bytes) = resp
            .into_body()
            .into_with_config()
            .limit(4 * 1024 * 1024)
            .read_to_vec()
        && bytes.len() > 2048
        && is_supported_image_bytes(&bytes)
    {
        let nonce = ferric_core::secrets::csprng_hex(6);
        let part = cache_dir.join(format!("{key}.{}.{nonce}.part", std::process::id()));
        if fs::write(&part, &bytes).is_ok() {
            if fs::rename(&part, &dest).is_err() {
                let _ = fs::remove_file(&part);
            } else {
                maybe_prune_artwork_cache_lru(cache_dir, Some(&dest));
            }
        }
        return Ok(bytes);
    }

    let mut current_url = normalized;
    let mut final_resp = None;
    for _hop in 0..=3 {
        let resp = agent
            .get(&current_url)
            .header("User-Agent", WEB_REMIX_UA)
            .header("Accept", "image/jpeg, image/png")
            .call()
            .map_err(|e| ProviderError::Http(format!("Artwork fetch failed: {e}")))?;
        let status = resp.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let Some(loc) = resp
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .and_then(resolve_allowed_artwork_redirect)
            else {
                record_artwork_negative_cache(key);
                return Err(ProviderError::Metadata(
                    "Refused untrusted artwork redirect target".to_string(),
                ));
            };
            current_url = loc;
            continue;
        }
        final_resp = Some((status, resp));
        break;
    }
    let Some((status, resp)) = final_resp else {
        return Err(ProviderError::Http("Artwork redirect loop".to_string()));
    };
    if !(200..300).contains(&status) {
        if matches!(status, 403 | 404 | 410) {
            record_artwork_negative_cache(key);
        }
        return Err(ProviderError::Http(format!("Artwork HTTP {status}")));
    }
    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(4 * 1024 * 1024)
        .read_to_vec()
        .map_err(|e| ProviderError::Http(format!("Artwork read failed: {e}")))?;

    if !is_supported_image_bytes(&bytes) {
        record_artwork_negative_cache(key);
        return Err(ProviderError::Metadata(
            "Unsupported artwork image format".to_string(),
        ));
    }

    let nonce = ferric_core::secrets::csprng_hex(6);
    let part = cache_dir.join(format!("{key}.{}.{nonce}.part", std::process::id()));
    if fs::write(&part, &bytes).is_ok() {
        if fs::rename(&part, &dest).is_err() {
            let _ = fs::remove_file(&part);
        } else {
            maybe_prune_artwork_cache_lru(cache_dir, Some(&dest));
        }
    }
    Ok(bytes)
}

fn shared_http_agent(ipv4_only: bool) -> &'static ureq::Agent {
    if ipv4_only {
        crate::shared_http_agent_ipv4()
    } else {
        crate::shared_http_agent()
    }
}

fn shared_stream_agent() -> &'static ureq::Agent {
    crate::shared_http_agent()
}

fn unix_timestamp_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(1_700_000_000)
}

/// RFC 3174 pure-Rust SHA-1 hex digest used strictly for YouTube Music `SAPISIDHASH` headers.
pub fn sha1_hex(data: &[u8]) -> String {
    let mut h0: u32 = 0x6745_2301;
    let mut h1: u32 = 0xEFCD_AB89;
    let mut h2: u32 = 0x98BA_DCFE;
    let mut h3: u32 = 0x1032_5476;
    let mut h4: u32 = 0xC3D2_E1F0;

    let bit_len = (data.len() as u64).wrapping_mul(8);
    let mut msg = Vec::with_capacity(data.len() + 72);
    msg.extend_from_slice(data);
    msg.push(0x80);
    while (msg.len() % 64) != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_be_bytes());

    let mut w = [0u32; 80];
    for chunk in msg.as_chunks::<64>().0 {
        for (i, word) in chunk.as_chunks::<4>().0.iter().enumerate() {
            w[i] = u32::from_be_bytes(*word);
        }
        for i in 16..80 {
            w[i] = (w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16]).rotate_left(1);
        }

        let (mut a, mut b, mut c, mut d, mut e) = (h0, h1, h2, h3, h4);
        for (i, &wi) in w.iter().enumerate() {
            let (f, k) = match i {
                0..=19 => ((b & c) | ((!b) & d), 0x5A82_7999_u32),
                20..=39 => (b ^ c ^ d, 0x6ED9_EBA1_u32),
                40..=59 => ((b & c) | (b & d) | (c & d), 0x8F1B_BCDC_u32),
                _ => (b ^ c ^ d, 0xCA62_C1D6_u32),
            };
            let temp = a
                .rotate_left(5)
                .wrapping_add(f)
                .wrapping_add(e)
                .wrapping_add(k)
                .wrapping_add(wi);
            e = d;
            d = c;
            c = b.rotate_left(30);
            b = a;
            a = temp;
        }
        h0 = h0.wrapping_add(a);
        h1 = h1.wrapping_add(b);
        h2 = h2.wrapping_add(c);
        h3 = h3.wrapping_add(d);
        h4 = h4.wrapping_add(e);
    }

    format!("{h0:08x}{h1:08x}{h2:08x}{h3:08x}{h4:08x}")
}

/// Build Google's `Authorization: SAPISIDHASH <ts>_<sha1>` header for authenticated InnerTube calls.
pub fn build_sapisidhash_header(sapisid: &str, origin: &str, unix_ts: u64) -> String {
    let input = format!("{unix_ts} {sapisid} {origin}");
    let digest = sha1_hex(input.as_bytes());
    format!("SAPISIDHASH {unix_ts}_{digest}")
}

/// Extract `__Secure-3PAPISID`, `SAPISID`, or `__Secure-1PAPISID` from a standard HTTP `Cookie` header string.
pub fn extract_sapisid_from_cookie(cookie_header: &str) -> Option<String> {
    let mut sapisid = None;
    let mut secure_1p = None;
    for part in cookie_header.split(';') {
        if let Some((k, v)) = part.trim().split_once('=') {
            let key = k.trim();
            let val = v.trim();
            if val.is_empty() {
                continue;
            }
            if key == "__Secure-3PAPISID" {
                return Some(val.to_string());
            }
            if key == "SAPISID" {
                sapisid = Some(val.to_string());
            } else if key == "__Secure-1PAPISID" {
                secure_1p = Some(val.to_string());
            }
        }
    }
    sapisid.or(secure_1p)
}

pub(crate) fn should_retry_ytm_http_status(status: u16) -> bool {
    status == 408 || (500..=599).contains(&status)
}

pub(crate) fn parse_bounded_retry_after_secs(val: Option<&str>) -> Option<u64> {
    let raw = val?.trim();
    if raw.is_empty() {
        return None;
    }
    let secs = raw.parse::<u64>().ok()?;
    (1..=5).contains(&secs).then_some(secs)
}

enum YtmAttemptFailure {
    RetryAfter(ProviderError, Duration),
    Retryable(ProviderError),
    Terminal(ProviderError),
}

fn post_ytm_json_with_opts(
    endpoint: &str,
    body: &Value,
    session: &YtmSession,
    attempts: usize,
    timeout_secs: u64,
) -> ProviderResult<Value> {
    let url = format!("{YTM_ORIGIN}/youtubei/v1/{endpoint}?prettyPrint=false");
    let payload = serde_json::to_string(body)
        .map_err(|e| ProviderError::Metadata(format!("JSON encode failed: {e}")))?;

    let mut last_err = None;
    let total_attempts = attempts.max(1);
    let timeout_s = timeout_secs.clamp(4, 60);
    let recv_timeout_s = timeout_s.min(20);
    for attempt in 0..total_attempts {
        // Attempt 0 uses the system default stack; retries force IPv4 + fresh Connection: close
        // to immediately escape Windows ISP IPv6 blackholes and stalled chunked keep-alive sockets.
        let ipv4_only = attempt >= 1;
        let agent = shared_http_agent(ipv4_only);
        let mut req = agent
            .post(&url)
            .config()
            .timeout_global(Some(Duration::from_secs(timeout_s)))
            .timeout_recv_response(Some(Duration::from_secs(recv_timeout_s)))
            .build()
            .header("Content-Type", "application/json")
            .header("User-Agent", WEB_REMIX_UA)
            .header("Origin", YTM_ORIGIN)
            .header("Referer", "https://music.youtube.com/")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("X-YouTube-Client-Name", "67")
            .header("X-YouTube-Client-Version", WEB_REMIX_VERSION);
        if attempt >= 1 {
            req = req.header("Connection", "close");
        }

        if !session.visitor_data.is_empty() {
            req = req.header("X-Goog-Visitor-Id", &session.visitor_data);
        }
        if session.is_signed_in() {
            let auth =
                build_sapisidhash_header(&session.sapisid, YTM_ORIGIN, unix_timestamp_secs());
            req = req
                .header("Cookie", &session.cookie)
                .header("Authorization", &auth)
                .header("X-Origin", YTM_ORIGIN)
                .header("X-Goog-AuthUser", "0");
        }

        let res: Result<Value, YtmAttemptFailure> = (|| {
            let resp = req.send(&payload).map_err(|e| {
                YtmAttemptFailure::Retryable(ProviderError::Http(format!(
                    "YouTube Music {endpoint} failed: {e}"
                )))
            })?;
            let status = resp.status().as_u16();
            let retry_after = resp
                .headers()
                .get("retry-after")
                .and_then(|v| v.to_str().ok())
                .map(ToOwned::to_owned);
            if !(200..300).contains(&status) {
                let err =
                    ProviderError::Http(format!("YouTube Music {endpoint} returned HTTP {status}"));
                if status == 429 {
                    if let Some(wait_s) = parse_bounded_retry_after_secs(retry_after.as_deref()) {
                        return Err(YtmAttemptFailure::RetryAfter(
                            err,
                            Duration::from_secs(wait_s),
                        ));
                    }
                    return Err(YtmAttemptFailure::Terminal(err));
                }
                if should_retry_ytm_http_status(status) {
                    return Err(YtmAttemptFailure::Retryable(err));
                }
                return Err(YtmAttemptFailure::Terminal(err));
            }
            let text = resp
                .into_body()
                .into_with_config()
                .limit(12 * 1024 * 1024)
                .read_to_string()
                .map_err(|e| {
                    YtmAttemptFailure::Retryable(ProviderError::Http(format!(
                        "YouTube Music read failed: {e}"
                    )))
                })?;
            serde_json::from_str(&text).map_err(|e| {
                YtmAttemptFailure::Terminal(ProviderError::Metadata(format!(
                    "YouTube Music JSON parse failed: {e}"
                )))
            })
        })();

        match res {
            Ok(val) => return Ok(val),
            Err(YtmAttemptFailure::Terminal(err)) => return Err(err),
            Err(YtmAttemptFailure::RetryAfter(err, wait)) => {
                last_err = Some(err);
                if attempt + 1 < total_attempts {
                    std::thread::sleep(wait);
                }
            }
            Err(YtmAttemptFailure::Retryable(err)) => {
                last_err = Some(err);
                if attempt + 1 < total_attempts {
                    std::thread::sleep(Duration::from_millis(280 + (attempt as u64) * 320));
                }
            }
        }
    }

    Err(last_err
        .unwrap_or_else(|| ProviderError::Http(format!("YouTube Music {endpoint} timed out"))))
}

fn post_ytm_json(endpoint: &str, body: &Value, session: &YtmSession) -> ProviderResult<Value> {
    post_ytm_json_with_opts(endpoint, body, session, 3, 18)
}

fn post_ytm_json_fast(endpoint: &str, body: &Value, session: &YtmSession) -> ProviderResult<Value> {
    post_ytm_json_with_opts(endpoint, body, session, 2, 14)
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub enum MusicLocale {
    GlobalEn,
    Indonesian,
    Japanese,
    Korean,
}

fn is_known_kpop_artist_or_tag(title: &str, artist: &str, album: &str) -> bool {
    const KPOP_ACTS: &[&str] = &[
        "blackpink",
        "aespa",
        "newjeans",
        "bts",
        "twice",
        "ive",
        "le sserafim",
        "stray kids",
        "seventeen",
        "exo",
        "red velvet",
        "nct",
        "nct 127",
        "nct dream",
        "nct u",
        "nct wish",
        "wayv",
        "itzy",
        "illit",
        "babymonster",
        "enhypen",
        "tomorrow x together",
        "txt",
        "(g)i-dle",
        "gidle",
        "i-dle",
        "mamamoo",
        "shinee",
        "day6",
        "bigbang",
        "2ne1",
        "iu",
        "jung kook",
        "jungkook",
        "jimin",
        "suga",
        "agust d",
        "j-hope",
        "jennie",
        "jisoo",
        "ros\u{00e9}",
        "taeyeon",
        "baekhyun",
        "nmixx",
        "ateez",
        "zerobaseone",
        "zb1",
        "boynextdoor",
        "riize",
        "tws",
        "kiss of life",
        "fifty fifty",
        "treasure",
        "got7",
        "monsta x",
        "oh my girl",
        "stayc",
        "fromis_9",
        "viviz",
        "xg",
        "g-dragon",
        "psy",
        "akmu",
        "heize",
        "crush",
        "zico",
        "bibi",
        "seulgi",
        "kai",
        "taemin",
        "chaewon",
        "yujin",
        "wonyoung",
        "hwasa",
        "sunmi",
        "chungha",
        "hyuna",
        "somi",
        "jeon somi",
        "triples",
        "triple s",
        "meovv",
        "hearts2hearts",
        "katseye",
    ];
    let normalized_artist = artist
        .to_lowercase()
        .replace(" feat. ", ",")
        .replace(" ft. ", ",")
        .replace(" featuring ", ",")
        .replace(" x ", ",");
    for seg in normalized_artist.split([',', '&', '/', '+', ';']) {
        let trimmed = seg.trim();
        if !trimmed.is_empty() && KPOP_ACTS.contains(&trimmed) {
            return true;
        }
    }
    contains_ascii_icase(title, b"k-pop")
        || contains_ascii_icase(title, b"kpop")
        || contains_ascii_icase(album, b"k-pop")
        || contains_ascii_icase(album, b"kpop")
}

/// Detect the musical language/locale of a track from its title, artist, and album
/// so Radio recommendations stay language- and vibe-coherent instead of injecting random regional charts.
pub fn detect_track_locale(title: &str, artist: &str, album: &str) -> MusicLocale {
    let mut has_jp = false;
    for ch in title.chars().chain(artist.chars()).chain(album.chars()) {
        let cp = ch as u32;
        if (0xAC00..=0xD7AF).contains(&cp) || (0x1100..=0x11FF).contains(&cp) {
            return MusicLocale::Korean;
        }
        if (0x3040..=0x30FF).contains(&cp)
            || (0x4E00..=0x9FFF).contains(&cp)
            || (0x3400..=0x4DBF).contains(&cp)
        {
            has_jp = true;
        }
    }
    if has_jp {
        return MusicLocale::Japanese;
    }
    if is_known_kpop_artist_or_tag(title, artist, album) {
        return MusicLocale::Korean;
    }

    // Allocation-free ASCII token scan over title + album using stack lowercasing (`mem-avoid-format`).
    // Deliberately avoids classifying English songs by Indonesian-born international artists as ID.
    let mut id_hits = 0usize;
    let mut en_hits = 0usize;
    let mut buf = [0u8; 16];
    for source in [title, album] {
        for raw_tok in source.split(|c: char| !c.is_ascii_alphabetic()) {
            let len = raw_tok.len();
            if !(2..=16).contains(&len) {
                continue;
            }
            for (dst, &b) in buf[..len].iter_mut().zip(raw_tok.as_bytes()) {
                *dst = b.to_ascii_lowercase();
            }
            // SAFETY: `raw_tok` was split on `!is_ascii_alphabetic()`, so every byte is valid ASCII UTF-8.
            let tok = std::str::from_utf8(&buf[..len]).unwrap_or("");
            match tok {
                "koplo" | "dangdut" | "galau" | "melayu" | "indonesia" | "lagu" => {
                    return MusicLocale::Indonesian;
                }
                "aku" | "kamu" | "kau" | "cinta" | "rindu" | "hati" | "bukan" | "yang"
                | "untuk" | "untukmu" | "dengan" | "dalam" | "malam" | "hujan" | "senja"
                | "kisah" | "patah" | "selalu" | "berdua" | "pergi" | "pergilah" | "tidak"
                | "jangan" | "bila" | "saat" | "sampai" | "telah" | "lagi" | "saja" | "cuma"
                | "terlalu" | "dirimu" | "diriku" | "tentang" | "seperti" | "bersama"
                | "bahagia" | "terindah" | "sial" | "tak" | "di" | "ke" | "dari" | "dan"
                | "atau" | "jalan" | "nanti" | "kita" | "hari" | "ini" | "itu" | "semua"
                | "kembali" | "menunggu" | "mengapa" | "kenapa" | "sendiri" | "sepi" | "luka"
                | "rasa" | "janji" | "mimpi" | "jiwa" | "tuhan" | "indah" | "manusia"
                | "komang" | "monokrom" | "sepatu" | "akad" | "ruang" | "tunggu" | "menuju"
                | "teduh" | "payung" | "dunia" | "batas" | "perempuan" | "pelukan" | "sempurna"
                | "pulang" | "hilang" | "waktu" | "langit" | "bintang" | "cerita" | "selamat"
                | "tinggal" | "kasih" => {
                    id_hits += 1;
                }
                "the" | "you" | "your" | "love" | "with" | "from" | "that" | "this" | "have"
                | "don" | "can" | "stay" | "night" | "heart" | "world" | "feat" | "remix" => {
                    en_hits += 1;
                }
                _ => {}
            }
        }
    }
    if id_hits >= 1 && id_hits > en_hits {
        return MusicLocale::Indonesian;
    }
    MusicLocale::GlobalEn
}

fn web_remix_context_for_locale(session: &YtmSession, locale: MusicLocale) -> Value {
    let (hl, gl) = match locale {
        MusicLocale::GlobalEn => ("en", "US"),
        MusicLocale::Indonesian => ("en", "ID"),
        MusicLocale::Japanese => ("ja", "JP"),
        MusicLocale::Korean => ("ko", "KR"),
    };
    let mut client = json!({
        "clientName": "WEB_REMIX",
        "clientVersion": WEB_REMIX_VERSION,
        "hl": hl,
        "gl": gl
    });
    if !session.visitor_data.is_empty() {
        client["visitorData"] = json!(session.visitor_data);
    }
    json!({ "client": client })
}

fn web_remix_context(session: &YtmSession) -> Value {
    web_remix_context_for_locale(session, MusicLocale::GlobalEn)
}

fn extract_visitor_data(root: &Value, fallback: &str) -> String {
    root.pointer("/responseContext/visitorData")
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(ToOwned::to_owned)
        .unwrap_or_else(|| fallback.to_string())
}

/// Fetch YouTube Music Home / Quick Picks feed immediately without any login (or personalized if signed in).
pub fn fetch_home_feed(session: &YtmSession) -> ProviderResult<YtmHomeFeed> {
    let body = json!({
        "browseId": "FEmusic_home",
        "context": web_remix_context(session),
    });
    let root = post_ytm_json("browse", &body, session)?;
    let visitor_data = extract_visitor_data(&root, &session.visitor_data);

    let mut tracks = Vec::new();
    let mut seen = HashSet::new();
    collect_music_items(&root, "YouTube Music", 36, &mut seen, &mut tracks);

    if tracks.len() < 12 {
        let mut next_sess = session.clone();
        next_sess.visitor_data = visitor_data.clone();
        let explore_body = json!({
            "browseId": "FEmusic_explore",
            "context": web_remix_context(&next_sess),
        });
        if let Ok(explore_root) = post_ytm_json("browse", &explore_body, &next_sess) {
            collect_music_items(
                &explore_root,
                "YouTube Music Explore",
                40,
                &mut seen,
                &mut tracks,
            );
        }
    }

    let pl_name = if session.is_signed_in() {
        "YouTube Music For You".to_string()
    } else {
        "Discover & Quick Picks".to_string()
    };
    let pl_thumb = tracks.first().and_then(|t| t.thumbnail_url.clone());
    let playlist = Playlist {
        id: "ytm:home:discover".to_string(),
        name: pl_name,
        source: TrackSource::YouTubeMusic,
        etag: None,
        track_count: tracks.len(),
        description: "Instant YouTube Music Home & Quick Picks".to_string(),
        thumbnail_url: pl_thumb,
    };
    Ok(YtmHomeFeed {
        visitor_data,
        playlist,
        tracks,
    })
}

fn extract_continuation_token(val: &Value) -> Option<String> {
    match val {
        Value::Object(map) => {
            if let Some(tok) = map
                .get("nextContinuationData")
                .and_then(|d| d.get("continuation"))
                .and_then(Value::as_str)
                && !tok.trim().is_empty()
            {
                return Some(tok.to_string());
            }
            for child in map.values() {
                if let Some(found) = extract_continuation_token(child) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => {
            for child in arr {
                if let Some(found) = extract_continuation_token(child) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

fn find_json_value_by_key<'a>(val: &'a Value, target_key: &str) -> Option<&'a Value> {
    match val {
        Value::Object(map) => {
            if let Some(found) = map.get(target_key) {
                return Some(found);
            }
            for child in map.values() {
                if let Some(found) = find_json_value_by_key(child, target_key) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => {
            for child in arr {
                if let Some(found) = find_json_value_by_key(child, target_key) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

/// Extract a playlist shelf continuation token strictly within a scoped playlist node
/// (`musicPlaylistShelfRenderer`, `musicPlaylistShelfContinuation`, or `continuationItems`),
/// supporting both modern `continuationItemRenderer.continuationEndpoint.continuationCommand.token`
/// and legacy `nextContinuationData.continuation`.
fn extract_playlist_continuation_token(val: &Value) -> Option<String> {
    match val {
        Value::Object(map) => {
            if let Some(tok) = map
                .get("continuationItemRenderer")
                .and_then(|r| r.get("continuationEndpoint"))
                .and_then(|e| e.get("continuationCommand"))
                .and_then(|c| c.get("token"))
                .and_then(Value::as_str)
                && !tok.trim().is_empty()
            {
                return Some(tok.to_string());
            }
            if let Some(tok) = map
                .get("nextContinuationData")
                .and_then(|d| d.get("continuation"))
                .and_then(Value::as_str)
                && !tok.trim().is_empty()
            {
                return Some(tok.to_string());
            }
            for child in map.values() {
                if let Some(found) = extract_playlist_continuation_token(child) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => {
            for child in arr {
                if let Some(found) = extract_playlist_continuation_token(child) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

fn tracks_to_song_cards(tracks: &[Track]) -> Vec<YtmShelfCard> {
    tracks
        .iter()
        .filter_map(|t| {
            let vid = t.youtube_video_id.clone()?;
            let thumb = t
                .thumbnail_url
                .clone()
                .or_else(|| Some(format!("https://i.ytimg.com/vi/{vid}/hqdefault.jpg")));
            Some(YtmShelfCard {
                id: format!("yt:video:{vid}"),
                title: t.title.clone(),
                subtitle: if t.album.is_empty() || t.album == "YouTube Music Radio" {
                    t.artist.clone()
                } else {
                    format!("{} · {}", t.artist, t.album)
                },
                kind: YtmCardKind::Song,
                browse_id: None,
                video_id: Some(vid),
                thumbnail_url: thumb,
            })
        })
        .collect()
}

/// Listening-history & affinity profile passed into `fetch_rich_home` so Home recommendations
/// reflect what the user actually plays most plus globally popular songs co-listened by fans of the same taste.
#[derive(Debug, Clone, Default)]
pub struct YtmHomeTasteProfile {
    /// User's most-played, liked, and recently listened tracks (highest affinity first).
    pub top_tracks: Vec<Track>,
    /// Broader stratified sample across the user's synced & local library for deep rediscovery.
    pub library_tracks: Vec<Track>,
    /// User's most-played and library primary artists (highest affinity first).
    pub top_artists: Vec<String>,
    /// Recent user search queries (secondary taste signal).
    pub recent_searches: Vec<String>,
    /// Track IDs & YouTube video IDs recently shown on Home (hard-excluded on Refresh).
    pub excluded_track_ids: HashSet<String>,
    /// Album/Playlist/Artist card IDs recently shown on Home (deprioritized on Refresh).
    pub excluded_card_ids: HashSet<String>,
    /// Primary artists recently featured as Home shelves or Recommended Stations.
    pub excluded_artists: HashSet<String>,
    /// Previous `FEmusic_home` continuation token (walked on Refresh for fresh personalized shelves).
    pub continuation_token: Option<String>,
    /// Optional rotating mood chip `params` sampled on Refresh for genuinely varied YTM shelves.
    pub refresh_mood_params: Option<String>,
}

fn dominant_taste_locale(tracks: &[Track]) -> MusicLocale {
    if tracks.is_empty() {
        return MusicLocale::GlobalEn;
    }
    let mut en_w = 0usize;
    let mut id_w = 0usize;
    let mut jp_w = 0usize;
    let mut kr_w = 0usize;
    for (idx, t) in tracks.iter().take(24).enumerate() {
        let w = 24usize.saturating_sub(idx).max(1);
        match detect_track_locale(&t.title, &t.artist, &t.album) {
            MusicLocale::GlobalEn => en_w += w,
            MusicLocale::Indonesian => id_w += w,
            MusicLocale::Japanese => jp_w += w,
            MusicLocale::Korean => kr_w += w,
        }
    }
    [
        (MusicLocale::GlobalEn, en_w),
        (MusicLocale::Indonesian, id_w),
        (MusicLocale::Japanese, jp_w),
        (MusicLocale::Korean, kr_w),
    ]
    .into_iter()
    .max_by_key(|(_, w)| *w)
    .map_or(MusicLocale::GlobalEn, |(l, _)| l)
}

fn taste_includes_locale(taste: &YtmHomeTasteProfile, target: MusicLocale) -> bool {
    let mut hits = 0usize;
    for t in taste.top_tracks.iter().chain(taste.library_tracks.iter()) {
        if detect_track_locale(&t.title, &t.artist, &t.album) == target {
            hits += 1;
            if hits >= 2 {
                return true;
            }
        }
    }
    false
}

fn is_track_excluded(track: &Track, excluded: &HashSet<String>) -> bool {
    if excluded.is_empty() {
        return false;
    }
    if excluded.contains(&track.id) {
        return true;
    }
    if let Some(vid) = track.youtube_video_id.as_deref()
        && excluded.contains(vid)
    {
        return true;
    }
    false
}

fn strip_bidi_controls(raw: &str) -> String {
    raw.chars()
        .filter(|&c| !matches!(c, '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{feff}'))
        .collect()
}

fn is_noisy_track_artist(artist: &str) -> bool {
    let trimmed = artist.trim();
    if trimmed.is_empty()
        || trimmed.eq_ignore_ascii_case("untitled")
        || trimmed.eq_ignore_ascii_case("various artists")
        || trimmed.eq_ignore_ascii_case("youtube music")
        || trimmed.eq_ignore_ascii_case("unknown artist")
    {
        return true;
    }
    if trimmed.contains("うた担") || trimmed.contains("CV:") || trimmed.contains("cv.") {
        return true;
    }
    trimmed.chars().count() > 24
        && (trimmed.contains('(') || trimmed.contains('（'))
        && trimmed.contains('&')
}

fn primary_artist_norm(raw: &str) -> String {
    strip_bidi_controls(raw)
        .split(['&', ',', '•', '·'])
        .next()
        .unwrap_or(raw)
        .split(" feat.")
        .next()
        .unwrap_or(raw)
        .split(" ft.")
        .next()
        .unwrap_or(raw)
        .trim()
        .to_ascii_lowercase()
}

fn is_regional_geoip_chart_shelf(
    title: &str,
    cards: &[YtmShelfCard],
    taste_locale: MusicLocale,
    allow_indonesian: bool,
) -> bool {
    if allow_indonesian {
        return false;
    }
    let tl = title.to_ascii_lowercase();
    if taste_locale == MusicLocale::GlobalEn {
        if tl.contains("indonesia") || tl.contains("indo ") || tl.contains("dangdut") {
            return true;
        }
        let id_cards = cards
            .iter()
            .filter(|c| {
                let ct = format!("{} {}", c.title, c.subtitle).to_ascii_lowercase();
                ct.contains("indonesia")
                    || ct.contains("indo")
                    || detect_track_locale(&c.title, &c.subtitle, "") == MusicLocale::Indonesian
            })
            .count();
        if !cards.is_empty() && id_cards * 2 >= cards.len() {
            return true;
        }
    }
    false
}

/// Rank collaborative co-listening candidates across multiple seed radio pools so tracks
/// loved by millions of listeners who share the user's exact listening taste rise to the top,
/// while enforcing artist diversity and multi-locale coherence.
pub fn rank_personalized_home_candidates(
    radio_pools: &[Vec<Track>],
    artist_popular: &[Track],
    taste: &YtmHomeTasteProfile,
    taste_locale: MusicLocale,
    max_per_artist: usize,
) -> Vec<Track> {
    rank_personalized_home_candidates_ex(
        radio_pools,
        artist_popular,
        taste,
        taste_locale,
        max_per_artist,
        false,
    )
}

fn rank_personalized_home_candidates_ex(
    radio_pools: &[Vec<Track>],
    artist_popular: &[Track],
    taste: &YtmHomeTasteProfile,
    taste_locale: MusicLocale,
    max_per_artist: usize,
    fresh_seed: bool,
) -> Vec<Track> {
    let allow_indonesian = taste_locale == MusicLocale::Indonesian
        || taste_includes_locale(taste, MusicLocale::Indonesian);
    let top_artist_norms: HashSet<String> = taste
        .top_artists
        .iter()
        .map(|a| primary_artist_norm(a))
        .filter(|a| !a.is_empty())
        .collect();
    let recent_ids: HashSet<&str> = taste.top_tracks.iter().map(|t| t.id.as_str()).collect();
    let heavy_top_ids: HashSet<&str> = taste
        .top_tracks
        .iter()
        .take(12)
        .map(|t| t.id.as_str())
        .collect();
    let core_artist_ranks: HashMap<String, usize> = taste
        .top_artists
        .iter()
        .enumerate()
        .filter_map(|(i, a)| {
            let norm = primary_artist_norm(a);
            (!norm.is_empty()).then_some((norm, i))
        })
        .collect();
    let library_artist_norms: HashSet<String> = taste
        .library_tracks
        .iter()
        .map(|t| primary_artist_norm(&t.artist))
        .filter(|a| !a.is_empty())
        .collect();
    // Tracks/artists actually present in top_tracks or liked library entries define the user's
    // active language/locale mix so completely unplayed foreign outliers don't hijack Refresh.
    let mut active_locales: HashSet<MusicLocale> = taste
        .top_tracks
        .iter()
        .map(|t| detect_track_locale(&t.title, &t.artist, &t.album))
        .collect();
    for t in taste.library_tracks.iter().filter(|t| t.liked) {
        active_locales.insert(detect_track_locale(&t.title, &t.artist, &t.album));
    }
    active_locales.insert(taste_locale);

    struct ScoredTrack {
        track: Track,
        score: i32,
        pool_hits: usize,
        excluded: bool,
    }
    let mut by_key: HashMap<String, ScoredTrack> = HashMap::new();

    for pool in radio_pools {
        let mut seen_in_pool = HashSet::new();
        for (rank, t) in pool.iter().enumerate() {
            if is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
                || is_noisy_track_artist(&t.artist)
            {
                continue;
            }
            let cand_locale = detect_track_locale(&t.title, &t.artist, &t.album);
            if !allow_indonesian
                && taste_locale == MusicLocale::GlobalEn
                && cand_locale == MusicLocale::Indonesian
            {
                continue;
            }
            let key = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
            if !seen_in_pool.insert(key.clone()) {
                continue;
            }
            let pos_score = 32_i32.saturating_sub((rank as i32) * 2).max(4);
            let artist_n = primary_artist_norm(&t.artist);
            let affinity_bonus = match core_artist_ranks.get(&artist_n) {
                Some(&r) if r < 8 => 24,
                Some(&r) if r < 20 => 18,
                Some(_) => 13,
                None if top_artist_norms.contains(&artist_n) => 12,
                None if library_artist_norms.contains(&artist_n) => 8,
                None => 0,
            };
            let locale_penalty = if active_locales.contains(&cand_locale) {
                0
            } else {
                -22
            };
            let freshness_bonus = if heavy_top_ids.contains(t.id.as_str()) {
                if fresh_seed { -28 } else { 0 }
            } else if recent_ids.contains(t.id.as_str()) {
                if fresh_seed { -10 } else { 4 }
            } else if fresh_seed {
                18
            } else {
                12
            };
            let excluded = is_track_excluded(t, &taste.excluded_track_ids);
            let entry = by_key.entry(key).or_insert_with(|| ScoredTrack {
                track: t.clone(),
                score: if fresh_seed {
                    fastrand::i32(-10..=12)
                } else {
                    0
                },
                pool_hits: 0,
                excluded,
            });
            entry.pool_hits += 1;
            // On initial load reward consensus strongly; on manual Refresh still favor cross-seed
            // taste consensus (2+ aligned radio pools) while leaving room for fresh deep cuts.
            let consensus_bonus = if entry.pool_hits >= 2 {
                if fresh_seed { 22 } else { 44 }
            } else {
                0
            };
            entry.score +=
                pos_score + affinity_bonus + locale_penalty + freshness_bonus + consensus_bonus;
        }
    }

    for (rank, t) in artist_popular.iter().enumerate() {
        if is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
            || is_noisy_track_artist(&t.artist)
        {
            continue;
        }
        let cand_locale = detect_track_locale(&t.title, &t.artist, &t.album);
        if !allow_indonesian
            && taste_locale == MusicLocale::GlobalEn
            && cand_locale == MusicLocale::Indonesian
        {
            continue;
        }
        let key = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
        let pos_score = 22_i32.saturating_sub((rank as i32) * 2).max(4);
        let artist_n = primary_artist_norm(&t.artist);
        let affinity_bonus = if core_artist_ranks.contains_key(&artist_n) {
            14
        } else if library_artist_norms.contains(&artist_n) {
            8
        } else {
            0
        };
        let locale_penalty = if active_locales.contains(&cand_locale) {
            0
        } else {
            -18
        };
        let excluded = is_track_excluded(t, &taste.excluded_track_ids);
        let entry = by_key.entry(key).or_insert_with(|| ScoredTrack {
            track: t.clone(),
            score: if fresh_seed {
                fastrand::i32(-8..=10)
            } else {
                0
            },
            pool_hits: 0,
            excluded,
        });
        entry.score += pos_score + affinity_bonus + locale_penalty;
    }

    let mut ranked: Vec<ScoredTrack> = by_key.into_values().collect();
    ranked.sort_by(|a, b| {
        a.excluded
            .cmp(&b.excluded)
            .then_with(|| b.score.cmp(&a.score))
            .then_with(|| b.pool_hits.cmp(&a.pool_hits))
    });

    let mut out = Vec::new();
    let mut artist_counts: HashMap<String, usize> = HashMap::new();
    for item in ranked {
        let an = primary_artist_norm(&item.track.artist);
        let cap = max_per_artist.max(1);
        let cnt = artist_counts.entry(an).or_insert(0);
        if *cnt >= cap {
            continue;
        }
        *cnt += 1;
        out.push(item.track);
    }
    out
}

/// Fast single-POST YouTube Music search used by Home discovery shelves (avoids the 2x HTTP cost
/// of full `fetch_rich_search` while still collecting playable tracks + Album/Playlist/Artist cards).
fn fetch_home_discovery_search(
    session: &YtmSession,
    query: &str,
    limit: usize,
) -> Option<YtmRichSearch> {
    fetch_home_discovery_search_for_locale(session, query, limit, MusicLocale::GlobalEn)
}

fn fetch_home_discovery_search_for_locale(
    session: &YtmSession,
    query: &str,
    limit: usize,
    locale: MusicLocale,
) -> Option<YtmRichSearch> {
    let q = query.trim();
    if q.is_empty() {
        return None;
    }
    let body = json!({
        "query": q,
        "context": web_remix_context_for_locale(session, locale),
    });
    let root = post_ytm_json_fast("search", &body, session).ok()?;
    let mut tracks = Vec::new();
    let mut seen_vids = HashSet::new();
    let mut cards = Vec::new();
    let mut seen_cards = HashSet::new();
    collect_search_cards(&root, 20, &mut seen_cards, &mut cards);
    collect_music_items(
        &root,
        "YouTube Music",
        limit.max(8),
        &mut seen_vids,
        &mut tracks,
    );
    if tracks.is_empty() && cards.is_empty() {
        None
    } else {
        Some(YtmRichSearch { tracks, cards })
    }
}

/// Fetch rich YouTube Music Home feed:
/// - Uses a fast 5–6 request parallel fan-out (caching `FEmusic_explore` across refreshes and walking
///   `FEmusic_home` continuations / rotating Mood Chips on manual Refresh).
/// - Samples stratified multi-cluster / multi-locale seeds, excludes recently displayed Quick Picks
///   and shelf cards on Refresh, preserves signed-in `raw_home_picks`, and interleaves real YTM
///   shelves directly into the 8 visible Home shelf slots.
pub fn fetch_rich_home(
    session: &YtmSession,
    mood_params: Option<&str>,
    fresh_seed: bool,
    taste: &YtmHomeTasteProfile,
) -> ProviderResult<YtmRichHome> {
    let effective_session = if !session.is_signed_in() && fresh_seed {
        YtmSession::guest(String::new())
    } else {
        session.clone()
    };

    let is_default_home = mood_params.map(str::trim).is_none_or(str::is_empty);
    let has_taste = !taste.top_tracks.is_empty()
        || !taste.library_tracks.is_empty()
        || !taste.top_artists.is_empty();
    let taste_locale = dominant_taste_locale(&taste.top_tracks);
    let allow_indonesian = taste_locale == MusicLocale::Indonesian
        || taste_includes_locale(taste, MusicLocale::Indonesian);
    let refresh_epoch = if fresh_seed {
        HOME_REFRESH_EPOCH.fetch_add(1, Ordering::Relaxed) + 1
    } else {
        HOME_REFRESH_EPOCH.load(Ordering::Relaxed)
    };

    // On manual Refresh of default Home, stay anchored on the personalized Home graph (walking
    // `FEmusic_home` continuation tokens instead of injecting random off-genre Mood Chips).
    let mut home_used_continuation_or_mood = false;
    let body = if is_default_home && fresh_seed {
        if let Some(tok) = taste
            .continuation_token
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        {
            home_used_continuation_or_mood = true;
            json!({
                "continuation": tok,
                "context": web_remix_context_for_locale(&effective_session, taste_locale),
            })
        } else {
            json!({
                "browseId": "FEmusic_home",
                "context": web_remix_context_for_locale(&effective_session, taste_locale),
            })
        }
    } else {
        let mut b = json!({
            "browseId": "FEmusic_home",
            "context": web_remix_context_for_locale(&effective_session, taste_locale),
        });
        if let Some(params) = mood_params.map(str::trim).filter(|p| !p.is_empty()) {
            b["params"] = json!(params);
        }
        b
    };

    // Build a coherent artist list anchored in `top_artists` + `top_tracks` + liked songs,
    // only backfilling unplayed playlist tracks when the core taste graph is still small.
    let mut all_taste_artists: Vec<(String, f64)> = Vec::new();
    let mut seen_artist_norms: HashSet<String> = HashSet::new();
    for (idx, a) in taste.top_artists.iter().enumerate() {
        let trimmed = a.trim();
        let norm = primary_artist_norm(trimmed);
        if !trimmed.is_empty()
            && !trimmed.eq_ignore_ascii_case("unknown artist")
            && !norm.is_empty()
            && seen_artist_norms.insert(norm)
        {
            let w = (48.0 - (idx as f64) * 0.9).max(12.0);
            all_taste_artists.push((trimmed.to_string(), w));
        }
    }
    for t in taste.top_tracks.iter() {
        let a = primary_artist_display(&t.artist);
        let norm = primary_artist_norm(&a);
        if !a.is_empty()
            && !a.eq_ignore_ascii_case("unknown artist")
            && !norm.is_empty()
            && seen_artist_norms.insert(norm)
        {
            let w = if t.liked { 22.0 } else { 14.0 };
            all_taste_artists.push((a, w));
        }
    }
    for t in taste.library_tracks.iter().filter(|t| t.liked) {
        let a = primary_artist_display(&t.artist);
        let norm = primary_artist_norm(&a);
        if !a.is_empty()
            && !a.eq_ignore_ascii_case("unknown artist")
            && !norm.is_empty()
            && seen_artist_norms.insert(norm)
        {
            all_taste_artists.push((a, 16.0));
        }
    }
    if all_taste_artists.len() < 12 {
        for t in taste.library_tracks.iter() {
            let a = primary_artist_display(&t.artist);
            let norm = primary_artist_norm(&a);
            if !a.is_empty()
                && !a.eq_ignore_ascii_case("unknown artist")
                && !norm.is_empty()
                && seen_artist_norms.insert(norm)
            {
                all_taste_artists.push((a, 6.0));
                if all_taste_artists.len() >= 18 {
                    break;
                }
            }
        }
    }

    // Weighted random sampling without replacement on Refresh (excluding recently featured artists)
    let chosen_artists: Vec<String> = if fresh_seed && all_taste_artists.len() > 2 {
        let mut scored: Vec<(bool, f64, String)> = all_taste_artists
            .iter()
            .map(|(name, w)| {
                let norm = primary_artist_norm(name);
                let excluded = taste.excluded_artists.contains(&norm);
                let u = fastrand::f64().clamp(1e-6, 1.0 - 1e-6);
                let key = u.powf(1.0 / w.max(1.0));
                (excluded, key, name.clone())
            })
            .collect();
        scored.sort_by(|a, b| {
            a.0.cmp(&b.0)
                .then_with(|| b.1.partial_cmp(&a.1).unwrap_or(std::cmp::Ordering::Equal))
        });
        scored.into_iter().take(4).map(|(_, _, n)| n).collect()
    } else {
        all_taste_artists
            .iter()
            .take(4)
            .map(|(n, _)| n.clone())
            .collect()
    };

    // Stratified seed selection (3 distinct artists anchored in active listening + liked tracks)
    // so RDAMVM radios return fresh tracks every Refresh without jumping to 1-off playlist outliers.
    let mut seed_tracks: Vec<Track> = Vec::new();
    if is_default_home && has_taste {
        let mut used_artists: HashSet<String> = HashSet::new();
        let top_yt: Vec<&Track> = taste
            .top_tracks
            .iter()
            .filter(|t| t.youtube_video_id.as_deref().is_some_and(is_valid_video_id))
            .collect();
        let liked_lib_yt: Vec<&Track> = taste
            .library_tracks
            .iter()
            .filter(|t| t.liked && t.youtube_video_id.as_deref().is_some_and(is_valid_video_id))
            .collect();
        let lib_yt: Vec<&Track> = taste
            .library_tracks
            .iter()
            .filter(|t| t.youtube_video_id.as_deref().is_some_and(is_valid_video_id))
            .collect();

        // Count how often each non-primary locale appears in top_tracks so we only allocate a
        // secondary-locale seed if the user consistently plays songs in that language (>= 3 tracks).
        let mut locale_counts: HashMap<MusicLocale, usize> = HashMap::new();
        for t in &taste.top_tracks {
            let loc = detect_track_locale(&t.title, &t.artist, &t.album);
            *locale_counts.entry(loc).or_insert(0) += 1;
        }

        let pick_weighted_seed = |pool: &[&Track],
                                  used: &mut HashSet<String>,
                                  prefer_secondary_locale: bool|
         -> Option<Track> {
            let mut cands: Vec<(bool, bool, f64, &Track)> = Vec::new();
            for (i, &t) in pool.iter().enumerate() {
                let an = primary_artist_norm(&t.artist);
                if !an.is_empty() && used.contains(&an) {
                    continue;
                }
                let loc = detect_track_locale(&t.title, &t.artist, &t.album);
                if prefer_secondary_locale {
                    let loc_n = locale_counts.get(&loc).copied().unwrap_or(0);
                    if loc == taste_locale || loc_n < 3 {
                        continue;
                    }
                }
                let artist_excl = fresh_seed && taste.excluded_artists.contains(&an);
                let track_excl = fresh_seed && is_track_excluded(t, &taste.excluded_track_ids);
                let base_w = if fresh_seed {
                    let decay = (28.0 - (i as f64) * 0.35).max(6.0);
                    if t.liked { decay + 12.0 } else { decay }
                } else {
                    (100.0 - (i as f64) * 2.0).max(5.0)
                };
                let key = if fresh_seed {
                    fastrand::f64().clamp(1e-6, 1.0 - 1e-6).powf(1.0 / base_w)
                } else {
                    base_w
                };
                cands.push((artist_excl, track_excl, key, t));
            }
            cands.sort_by(|a, b| {
                a.0.cmp(&b.0)
                    .then_with(|| a.1.cmp(&b.1))
                    .then_with(|| b.2.partial_cmp(&a.2).unwrap_or(std::cmp::Ordering::Equal))
            });
            let chosen = cands.into_iter().next().map(|(_, _, _, t)| t.clone())?;
            let an = primary_artist_norm(&chosen.artist);
            if !an.is_empty() {
                used.insert(an);
            }
            Some(chosen)
        };

        // Seed 0: active taste / recent session
        if let Some(s0) = pick_weighted_seed(&top_yt, &mut used_artists, false) {
            seed_tracks.push(s0);
        }
        // Seed 1: deeper liked/core track (falling back to top_yt before raw unplayed library)
        let mid_pool = if !liked_lib_yt.is_empty() {
            &liked_lib_yt
        } else if !top_yt.is_empty() {
            &top_yt
        } else {
            &lib_yt
        };
        if let Some(s1) = pick_weighted_seed(mid_pool, &mut used_artists, false)
            .or_else(|| pick_weighted_seed(&top_yt, &mut used_artists, false))
        {
            seed_tracks.push(s1);
        }
        // Seed 2: genuine active secondary-locale track (>= 3 plays in top_tracks) OR another
        // distinct core artist from top_yt / liked_lib_yt (never 1-off random library outliers)
        let mut core_yt: Vec<&Track> = Vec::with_capacity(top_yt.len() + liked_lib_yt.len());
        core_yt.extend_from_slice(&top_yt);
        core_yt.extend_from_slice(&liked_lib_yt);
        let fallback_yt = if !core_yt.is_empty() {
            &core_yt
        } else {
            &lib_yt
        };
        if let Some(s2) = pick_weighted_seed(fallback_yt, &mut used_artists, true)
            .or_else(|| pick_weighted_seed(fallback_yt, &mut used_artists, false))
        {
            seed_tracks.push(s2);
        }
    }

    let artist_1 = chosen_artists.first().cloned();
    let artist_2 = chosen_artists.get(1).cloned();

    const ALBUM_SUFFIXES: [&str; 4] = ["albums", "album", "discography", "new album"];
    const MIX_SUFFIXES: [&str; 4] = [
        "playlist mix",
        "essentials",
        "similar artists",
        "best songs",
    ];
    let album_suf = ALBUM_SUFFIXES[refresh_epoch % ALBUM_SUFFIXES.len()];
    let mix_suf = MIX_SUFFIXES[(refresh_epoch + 1) % MIX_SUFFIXES.len()];

    // Check 30-minute session cache for `FEmusic_explore` to avoid redundant HTTP roundtrips on Refresh
    let cached_explore: Option<Vec<YtmHomeShelf>> = {
        let cell = CACHED_EXPLORE_SHELVES.get_or_init(|| Mutex::new(None));
        let guard = cell.lock().unwrap_or_else(|p| p.into_inner());
        guard.as_ref().and_then(|(ts, shelves)| {
            (ts.elapsed() < Duration::from_secs(1800) && !shelves.is_empty())
                .then(|| shelves.clone())
        })
    };
    let need_explore_fetch = is_default_home && cached_explore.is_none();

    // Lean parallel fan-out (5-6 HTTP POSTs instead of 11):
    // 1x Home/Continuation + optional cached Explore + 3x diverse RDAMVM radios + 2x artist searches
    let (home_res, explore_res, charts_res, radio_pools, artist_search_1, artist_search_2) =
        if is_default_home && has_taste {
            let s0 = seed_tracks.first().cloned();
            let s1 = seed_tracks.get(1).cloned();
            let s2 = seed_tracks.get(2).cloned();
            let a1_q = artist_1.as_ref().map(|a| format!("{a} {album_suf}"));
            let a2_q = artist_2.as_ref().map(|a| format!("{a} {mix_suf}"));
            std::thread::scope(|s| {
                let h_home = s.spawn(|| post_ytm_json_fast("browse", &body, &effective_session));
                let h_explore = s.spawn(|| {
                    if !need_explore_fetch {
                        return None;
                    }
                    let sup_body = json!({
                        "browseId": "FEmusic_explore",
                        "context": web_remix_context_for_locale(&effective_session, taste_locale),
                    });
                    post_ytm_json_fast("browse", &sup_body, &effective_session).ok()
                });
                let h_r0 = s.spawn(|| {
                    s0.as_ref().and_then(|t| {
                        let vid = t.youtube_video_id.as_deref()?;
                        fetch_radio_up_next_inner(
                            &effective_session,
                            vid,
                            &t.title,
                            &t.artist,
                            &t.album,
                            24,
                            fresh_seed,
                            false,
                        )
                        .ok()
                    })
                });
                let h_r1 = s.spawn(|| {
                    s1.as_ref().and_then(|t| {
                        let vid = t.youtube_video_id.as_deref()?;
                        fetch_radio_up_next_inner(
                            &effective_session,
                            vid,
                            &t.title,
                            &t.artist,
                            &t.album,
                            24,
                            fresh_seed,
                            false,
                        )
                        .ok()
                    })
                });
                let h_r2 = s.spawn(|| {
                    s2.as_ref().and_then(|t| {
                        let vid = t.youtube_video_id.as_deref()?;
                        fetch_radio_up_next_inner(
                            &effective_session,
                            vid,
                            &t.title,
                            &t.artist,
                            &t.album,
                            22,
                            fresh_seed,
                            false,
                        )
                        .ok()
                    })
                });
                let h_a1 = s.spawn(|| {
                    a1_q.as_deref()
                        .and_then(|q| fetch_home_discovery_search(&effective_session, q, 16))
                });
                let h_a2 = s.spawn(|| {
                    a2_q.as_deref()
                        .and_then(|q| fetch_home_discovery_search(&effective_session, q, 16))
                });
                let mut pools = Vec::new();
                for res in [
                    h_r0.join().ok().flatten(),
                    h_r1.join().ok().flatten(),
                    h_r2.join().ok().flatten(),
                ]
                .into_iter()
                .flatten()
                {
                    if !res.is_empty() {
                        pools.push(res);
                    }
                }
                (
                    h_home.join().unwrap_or_else(|_| {
                        Err(ProviderError::Http(
                            "YouTube Music Home thread failed".to_string(),
                        ))
                    }),
                    h_explore.join().ok().flatten(),
                    None,
                    pools,
                    h_a1.join().ok().flatten(),
                    h_a2.join().ok().flatten(),
                )
            })
        } else if is_default_home {
            std::thread::scope(|s| {
                let h_home = s.spawn(|| post_ytm_json("browse", &body, &effective_session));
                let h_explore = s.spawn(|| {
                    if !need_explore_fetch {
                        return None;
                    }
                    let sup_body = json!({
                        "browseId": "FEmusic_explore",
                        "context": web_remix_context_for_locale(&effective_session, taste_locale),
                    });
                    post_ytm_json_fast("browse", &sup_body, &effective_session).ok()
                });
                let h_charts = s.spawn(|| {
                    let sup_body = json!({
                        "browseId": "FEmusic_charts",
                        "context": web_remix_context_for_locale(&effective_session, taste_locale),
                    });
                    post_ytm_json_fast("browse", &sup_body, &effective_session).ok()
                });
                (
                    h_home.join().unwrap_or_else(|_| {
                        Err(ProviderError::Http(
                            "YouTube Music Home thread failed".to_string(),
                        ))
                    }),
                    h_explore.join().ok().flatten(),
                    h_charts.join().ok().flatten(),
                    Vec::new(),
                    None,
                    None,
                )
            })
        } else {
            (
                post_ytm_json("browse", &body, &effective_session),
                None,
                None,
                Vec::new(),
                None,
                None,
            )
        };

    let home_root = match home_res {
        Ok(root) => Some(root),
        Err(err) => {
            if explore_res.is_none()
                && charts_res.is_none()
                && cached_explore.is_none()
                && radio_pools.is_empty()
                && artist_search_1.is_none()
            {
                return Err(err);
            }
            None
        }
    };

    let mut visitor_data = effective_session.visitor_data.clone();
    let mut chips = Vec::new();
    let mut raw_home_picks = Vec::new();
    let mut seen_tracks = HashSet::new();
    let mut raw_home_shelves = Vec::new();
    let mut all_tracks: Vec<Track> = Vec::new();
    let mut continuation_token = None;

    if let Some(root) = home_root {
        visitor_data = extract_visitor_data(&root, &visitor_data);
        collect_mood_chips(&root, &mut chips);
        collect_home_shelves(
            &root,
            &mut raw_home_picks,
            &mut seen_tracks,
            &mut raw_home_shelves,
        );
        continuation_token = extract_continuation_token(&root);
    }
    // If continuation/mood returned no new continuation token, reset so next refresh starts fresh
    if continuation_token.is_none() && home_used_continuation_or_mood {
        continuation_token = None;
    }

    let mut next_sess = effective_session;
    next_sess.visitor_data = visitor_data.clone();

    let mut explore_shelves: Vec<YtmHomeShelf> = cached_explore.unwrap_or_default();
    let mut fetched_fresh_explore = false;
    for sup_root in [explore_res, charts_res].into_iter().flatten() {
        if visitor_data.is_empty() {
            visitor_data = extract_visitor_data(&sup_root, &visitor_data);
        }
        if chips.is_empty() {
            collect_mood_chips(&sup_root, &mut chips);
        }
        let mut sup_picks = Vec::new();
        let mut sup_shelves = Vec::new();
        collect_home_shelves(
            &sup_root,
            &mut sup_picks,
            &mut seen_tracks,
            &mut sup_shelves,
        );
        for t in sup_picks {
            if raw_home_picks.len() < 48 && !raw_home_picks.iter().any(|q| q.id == t.id) {
                raw_home_picks.push(t);
            }
        }
        for shelf in sup_shelves {
            if !explore_shelves
                .iter()
                .any(|s| s.title.eq_ignore_ascii_case(&shelf.title))
            {
                explore_shelves.push(shelf);
                fetched_fresh_explore = true;
            }
        }
    }
    if fetched_fresh_explore && !explore_shelves.is_empty() {
        let cell = CACHED_EXPLORE_SHELVES.get_or_init(|| Mutex::new(None));
        if let Ok(mut guard) = cell.lock() {
            *guard = Some((Instant::now(), explore_shelves.clone()));
        }
    }

    if !has_taste || !is_default_home {
        for _ in 0..2 {
            let Some(tok) = continuation_token.clone() else {
                break;
            };
            let cont_body = json!({
                "continuation": tok,
                "context": web_remix_context_for_locale(&next_sess, taste_locale),
            });
            let Ok(cont_root) = post_ytm_json_fast("browse", &cont_body, &next_sess) else {
                break;
            };
            let mut c_picks = Vec::new();
            let mut c_shelves = Vec::new();
            collect_home_shelves(&cont_root, &mut c_picks, &mut seen_tracks, &mut c_shelves);
            for t in c_picks {
                if raw_home_picks.len() < 40 && !raw_home_picks.iter().any(|q| q.id == t.id) {
                    raw_home_picks.push(t);
                }
            }
            for shelf in c_shelves {
                if !raw_home_shelves
                    .iter()
                    .any(|s| s.title.eq_ignore_ascii_case(&shelf.title))
                {
                    raw_home_shelves.push(shelf);
                }
            }
            continuation_token = extract_continuation_token(&cont_root);
        }

        for shelf in explore_shelves.iter().cloned() {
            if !raw_home_shelves
                .iter()
                .any(|s| s.title.eq_ignore_ascii_case(&shelf.title))
            {
                raw_home_shelves.push(shelf);
            }
        }
    }

    let mut quick_picks: Vec<Track> = Vec::new();
    let mut shelves: Vec<YtmHomeShelf> = Vec::new();

    if is_default_home
        && has_taste
        && (!radio_pools.is_empty()
            || artist_search_1.is_some()
            || artist_search_2.is_some()
            || !raw_home_picks.is_empty())
    {
        let mut artist_popular_tracks: Vec<Track> = Vec::new();
        let mut album_cards: Vec<YtmShelfCard> = Vec::new();
        let mut playlist_cards: Vec<YtmShelfCard> = Vec::new();
        let mut artist_cards: Vec<YtmShelfCard> = Vec::new();
        let mut seen_card_ids: HashSet<String> = HashSet::new();

        for search_opt in [artist_search_1.as_ref(), artist_search_2.as_ref()]
            .into_iter()
            .flatten()
        {
            for t in search_opt.tracks.iter().take(14) {
                if !artist_popular_tracks.iter().any(|x| x.id == t.id) {
                    artist_popular_tracks.push(t.clone());
                }
            }
            for c in &search_opt.cards {
                if !seen_card_ids.insert(c.id.clone()) {
                    continue;
                }
                match c.kind {
                    YtmCardKind::Album => album_cards.push(c.clone()),
                    YtmCardKind::Playlist => playlist_cards.push(c.clone()),
                    YtmCardKind::Artist => artist_cards.push(c.clone()),
                    YtmCardKind::Song => {}
                }
            }
        }

        // Gather ALL Album/Playlist/Artist cards from raw_home_shelves + Explore BEFORE capping so
        // shuffling and excluded-card filtering draw from the entire catalog instead of only 15 items.
        for shelf in raw_home_shelves.iter().chain(explore_shelves.iter()) {
            if is_regional_geoip_chart_shelf(
                &shelf.title,
                &shelf.cards,
                taste_locale,
                allow_indonesian,
            ) {
                continue;
            }
            for c in &shelf.cards {
                if !seen_card_ids.insert(c.id.clone()) {
                    continue;
                }
                match c.kind {
                    YtmCardKind::Album => album_cards.push(c.clone()),
                    YtmCardKind::Playlist => playlist_cards.push(c.clone()),
                    YtmCardKind::Artist => artist_cards.push(c.clone()),
                    YtmCardKind::Song => {}
                }
            }
        }

        let prioritize_fresh_cards = |cards: &mut Vec<YtmShelfCard>| {
            if fresh_seed && cards.len() > 2 {
                fastrand::shuffle(cards);
            }
            if !taste.excluded_card_ids.is_empty() {
                cards.sort_by_key(|c| taste.excluded_card_ids.contains(&c.id));
            }
        };
        prioritize_fresh_cards(&mut album_cards);
        prioritize_fresh_cards(&mut playlist_cards);
        prioritize_fresh_cards(&mut artist_cards);

        let ranked_discovery = rank_personalized_home_candidates_ex(
            &radio_pools,
            &artist_popular_tracks,
            taste,
            taste_locale,
            if fresh_seed { 1 } else { 2 },
            fresh_seed,
        );

        // Only include Indonesian Geo-IP trending items from `raw_home_picks` if user has
        // actually played Indonesian tracks recently (`top_tracks`), so one library playlist does
        // not import Geo-IP viral dangdut/koplo tracks into Quick Picks.
        let played_indonesian = taste
            .top_tracks
            .iter()
            .filter(|t| {
                detect_track_locale(&t.title, &t.artist, &t.album) == MusicLocale::Indonesian
            })
            .count()
            >= 2;
        let top_track_locales: HashSet<MusicLocale> = taste
            .top_tracks
            .iter()
            .map(|t| detect_track_locale(&t.title, &t.artist, &t.album))
            .collect();
        let mut ytm_home_pool: Vec<Track> = raw_home_picks
            .iter()
            .filter(|t| {
                !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
                    && !is_noisy_track_artist(&t.artist)
            })
            .filter(|t| {
                let loc = detect_track_locale(&t.title, &t.artist, &t.album);
                if loc == MusicLocale::Indonesian && !played_indonesian {
                    return false;
                }
                if !top_track_locales.is_empty()
                    && loc != taste_locale
                    && !top_track_locales.contains(&loc)
                {
                    return false;
                }
                allow_indonesian
                    || taste_locale != MusicLocale::GlobalEn
                    || loc != MusicLocale::Indonesian
            })
            .cloned()
            .collect();
        if fresh_seed && ytm_home_pool.len() > 2 {
            fastrand::shuffle(&mut ytm_home_pool);
        }
        ytm_home_pool.sort_by_key(|t| is_track_excluded(t, &taste.excluded_track_ids));

        // Familiar / library rediscovery pool drawn from BOTH top_tracks and deeper library_tracks
        let mut fav_pool: Vec<Track> = Vec::new();
        let mut fav_seen: HashSet<String> = HashSet::new();
        for t in taste.top_tracks.iter().chain(taste.library_tracks.iter()) {
            if t.youtube_video_id.is_some()
                && !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
                && !is_noisy_track_artist(&t.artist)
                && fav_seen.insert(t.id.clone())
            {
                fav_pool.push(t.clone());
            }
        }
        if fresh_seed && fav_pool.len() > 2 {
            fastrand::shuffle(&mut fav_pool);
        }
        fav_pool.sort_by_key(|t| is_track_excluded(t, &taste.excluded_track_ids));

        // Quick Picks (32 songs = 4 pages):
        // Enforces zero duplicate song titles/signatures, max 1 track per artist on Page 1,
        // and max 2 tracks per artist across Pages 2..4.
        let mut qp_seen: HashSet<String> = HashSet::new();
        let mut seen_core_titles: HashSet<String> = HashSet::new();
        let mut page1_artists: HashMap<String, usize> = HashMap::new();
        let mut disc_fresh: std::collections::VecDeque<Track> = ranked_discovery
            .iter()
            .filter(|t| !is_track_excluded(t, &taste.excluded_track_ids))
            .cloned()
            .collect();
        let mut ytm_fresh: std::collections::VecDeque<Track> = ytm_home_pool
            .iter()
            .filter(|t| !is_track_excluded(t, &taste.excluded_track_ids))
            .cloned()
            .collect();
        let mut fav_fresh: std::collections::VecDeque<Track> = fav_pool
            .iter()
            .filter(|t| !is_track_excluded(t, &taste.excluded_track_ids))
            .cloned()
            .collect();

        let pop_diverse = |q: &mut std::collections::VecDeque<Track>,
                           seen_keys: &mut HashSet<String>,
                           seen_titles: &mut HashSet<String>,
                           artist_counts: &mut HashMap<String, usize>,
                           max_per_artist: usize|
         -> Option<Track> {
            let mut deferred = Vec::new();
            let mut picked = None;
            while let Some(t) = q.pop_front() {
                let k = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
                if seen_keys.contains(&k) {
                    continue;
                }
                let core = normalize_core_title(&t.title);
                if !core.is_empty() && seen_titles.contains(&core) {
                    continue;
                }
                let an = primary_artist_norm(&t.artist);
                let cur_cnt = if an.is_empty() {
                    0
                } else {
                    artist_counts.get(&an).copied().unwrap_or(0)
                };
                if cur_cnt >= max_per_artist {
                    deferred.push(t);
                    continue;
                }
                seen_keys.insert(k);
                if !core.is_empty() {
                    seen_titles.insert(core);
                }
                if !an.is_empty() {
                    *artist_counts.entry(an).or_insert(0) += 1;
                }
                picked = Some(t);
                break;
            }
            for t in deferred.into_iter().rev() {
                q.push_front(t);
            }
            picked
        };

        // Fill Page 1 (8 tiles): slots 0, 4 = familiar/rediscovery; slot 6 = clean YTM Home pick; rest = taste-aligned radio discovery
        for slot in 0..8 {
            let chosen = match slot {
                0 | 4 => pop_diverse(
                    &mut fav_fresh,
                    &mut qp_seen,
                    &mut seen_core_titles,
                    &mut page1_artists,
                    1,
                )
                .or_else(|| {
                    pop_diverse(
                        &mut disc_fresh,
                        &mut qp_seen,
                        &mut seen_core_titles,
                        &mut page1_artists,
                        1,
                    )
                })
                .or_else(|| {
                    pop_diverse(
                        &mut ytm_fresh,
                        &mut qp_seen,
                        &mut seen_core_titles,
                        &mut page1_artists,
                        1,
                    )
                }),
                6 => pop_diverse(
                    &mut ytm_fresh,
                    &mut qp_seen,
                    &mut seen_core_titles,
                    &mut page1_artists,
                    1,
                )
                .or_else(|| {
                    pop_diverse(
                        &mut disc_fresh,
                        &mut qp_seen,
                        &mut seen_core_titles,
                        &mut page1_artists,
                        1,
                    )
                })
                .or_else(|| {
                    pop_diverse(
                        &mut fav_fresh,
                        &mut qp_seen,
                        &mut seen_core_titles,
                        &mut page1_artists,
                        1,
                    )
                }),
                _ => pop_diverse(
                    &mut disc_fresh,
                    &mut qp_seen,
                    &mut seen_core_titles,
                    &mut page1_artists,
                    1,
                )
                .or_else(|| {
                    pop_diverse(
                        &mut fav_fresh,
                        &mut qp_seen,
                        &mut seen_core_titles,
                        &mut page1_artists,
                        1,
                    )
                })
                .or_else(|| {
                    pop_diverse(
                        &mut ytm_fresh,
                        &mut qp_seen,
                        &mut seen_core_titles,
                        &mut page1_artists,
                        1,
                    )
                }),
            };
            if let Some(t) = chosen {
                quick_picks.push(t);
            }
        }

        // Fill pages 2..4 (up to 32 tracks) with remaining fresh tracks (max 2 per artist)
        let mut total_artists = page1_artists;
        while quick_picks.len() < 32 {
            let next = pop_diverse(
                &mut disc_fresh,
                &mut qp_seen,
                &mut seen_core_titles,
                &mut total_artists,
                2,
            )
            .or_else(|| {
                pop_diverse(
                    &mut fav_fresh,
                    &mut qp_seen,
                    &mut seen_core_titles,
                    &mut total_artists,
                    2,
                )
            })
            .or_else(|| {
                pop_diverse(
                    &mut ytm_fresh,
                    &mut qp_seen,
                    &mut seen_core_titles,
                    &mut total_artists,
                    2,
                )
            });
            match next {
                Some(t) => quick_picks.push(t),
                None => break,
            }
        }
        if quick_picks.len() < 16 {
            for t in ranked_discovery
                .iter()
                .chain(ytm_home_pool.iter())
                .chain(fav_pool.iter())
            {
                if quick_picks.len() >= 32 {
                    break;
                }
                let k = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
                if qp_seen.insert(k) {
                    quick_picks.push(t.clone());
                }
            }
        }

        // Real personalized YTM Home / Continuation / Mood shelves (previously buried past slot 8!)
        let mut real_ytm_shelves: Vec<YtmHomeShelf> = raw_home_shelves
            .into_iter()
            .filter(|s| {
                s.cards.len() >= 3
                    && !is_regional_geoip_chart_shelf(
                        &s.title,
                        &s.cards,
                        taste_locale,
                        allow_indonesian,
                    )
            })
            .map(|mut s| {
                prioritize_fresh_cards(&mut s.cards);
                s
            })
            .collect();
        if fresh_seed && real_ytm_shelves.len() > 2 {
            fastrand::shuffle(&mut real_ytm_shelves);
        }

        let push_shelf_unique = |out: &mut Vec<YtmHomeShelf>, shelf: YtmHomeShelf| {
            if !shelf.cards.is_empty()
                && !out
                    .iter()
                    .any(|s| s.title.eq_ignore_ascii_case(&shelf.title))
            {
                out.push(shelf);
            }
        };

        // Shelf 0: Recommended Albums for You (unseen cards prioritized)
        if album_cards.len() >= 3 {
            push_shelf_unique(
                &mut shelves,
                YtmHomeShelf {
                    title: "Recommended albums for you".to_string(),
                    cards: album_cards.into_iter().take(15).collect(),
                },
            );
        }

        // Shelf 1: Popular with Listeners Like You (15 fresh unseen songs, zero overlap with first 8 Quick Picks)
        let first_qp_ids: HashSet<&str> =
            quick_picks.iter().take(8).map(|t| t.id.as_str()).collect();
        let top_ids: HashSet<&str> = taste
            .top_tracks
            .iter()
            .take(12)
            .map(|t| t.id.as_str())
            .collect();
        let mut popular_discovery: Vec<Track> = ranked_discovery
            .iter()
            .filter(|t| {
                !first_qp_ids.contains(t.id.as_str())
                    && !top_ids.contains(t.id.as_str())
                    && !is_track_excluded(t, &taste.excluded_track_ids)
            })
            .take(15)
            .cloned()
            .collect();
        if popular_discovery.len() < 6 {
            for t in ranked_discovery.iter().chain(ytm_home_pool.iter()) {
                if popular_discovery.len() >= 15 {
                    break;
                }
                if !first_qp_ids.contains(t.id.as_str())
                    && !popular_discovery.iter().any(|x| x.id == t.id)
                {
                    popular_discovery.push(t.clone());
                }
            }
        }
        let pop_cards = tracks_to_song_cards(&popular_discovery);
        if pop_cards.len() >= 4 {
            push_shelf_unique(
                &mut shelves,
                YtmHomeShelf {
                    title: "Popular with listeners like you".to_string(),
                    cards: pop_cards,
                },
            );
        }

        // Interleave Real YTM Home / Continuation / Mood Shelf #1 into the visible fold!
        let mut ytm_shelf_iter = real_ytm_shelves.into_iter();
        if let Some(real1) = ytm_shelf_iter.next() {
            push_shelf_unique(&mut shelves, real1);
        }

        // Because You Listen to <Weighted-Random Artist 1>
        if let Some(a1) = &artist_1 {
            let mut artist_mix: Vec<Track> = Vec::new();
            if let Some(first_pool) = radio_pools.first() {
                for t in first_pool {
                    if !first_qp_ids.contains(t.id.as_str())
                        && !artist_mix.iter().any(|x| x.id == t.id)
                    {
                        artist_mix.push(t.clone());
                    }
                }
            }
            if let Some(s1) = artist_search_1.as_ref() {
                for t in &s1.tracks {
                    if !first_qp_ids.contains(t.id.as_str())
                        && !artist_mix.iter().any(|x| x.id == t.id)
                    {
                        artist_mix.push(t.clone());
                    }
                }
            }
            if fresh_seed && artist_mix.len() > 3 {
                fastrand::shuffle(&mut artist_mix);
            }
            let a1_cards =
                tracks_to_song_cards(&artist_mix.into_iter().take(15).collect::<Vec<_>>());
            if a1_cards.len() >= 4 {
                push_shelf_unique(
                    &mut shelves,
                    YtmHomeShelf {
                        title: format!("Because you listen to {a1}"),
                        cards: a1_cards,
                    },
                );
            }
        }

        // Curated Playlists & Mixes (unseen shuffled playlists)
        if playlist_cards.len() >= 3 {
            push_shelf_unique(
                &mut shelves,
                YtmHomeShelf {
                    title: "Playlists & mixes for you".to_string(),
                    cards: playlist_cards.into_iter().take(15).collect(),
                },
            );
        }

        // Interleave Real YTM Home / Continuation / Mood Shelf #2 into visible slots!
        if let Some(real2) = ytm_shelf_iter.next() {
            push_shelf_unique(&mut shelves, real2);
        }

        // Artists You Might Like (circular Artist cards)
        if artist_cards.len() >= 3 {
            push_shelf_unique(
                &mut shelves,
                YtmHomeShelf {
                    title: "Artists you might like".to_string(),
                    cards: artist_cards.into_iter().take(15).collect(),
                },
            );
        }

        // More Like <Weighted-Random Artist 2>
        if let Some(a2) = &artist_2 {
            let mut mix2: Vec<Track> = Vec::new();
            if let Some(second_pool) = radio_pools.get(1) {
                for t in second_pool {
                    if !first_qp_ids.contains(t.id.as_str()) && !mix2.iter().any(|x| x.id == t.id) {
                        mix2.push(t.clone());
                    }
                }
            }
            if let Some(s2) = artist_search_2.as_ref() {
                for t in &s2.tracks {
                    if !first_qp_ids.contains(t.id.as_str()) && !mix2.iter().any(|x| x.id == t.id) {
                        mix2.push(t.clone());
                    }
                }
            }
            if fresh_seed && mix2.len() > 3 {
                fastrand::shuffle(&mut mix2);
            }
            let a2_cards = tracks_to_song_cards(&mix2.into_iter().take(15).collect::<Vec<_>>());
            if a2_cards.len() >= 4 {
                push_shelf_unique(
                    &mut shelves,
                    YtmHomeShelf {
                        title: format!("More like {a2}"),
                        cards: a2_cards,
                    },
                );
            }
        }

        // Rediscover Your Library (samples across ALL library_tracks + top_tracks, not just top 60!)
        let mut listen_pool: Vec<Track> = fav_pool;
        if fresh_seed && listen_pool.len() > 4 {
            fastrand::shuffle(&mut listen_pool);
        }
        listen_pool.sort_by_key(|t| {
            first_qp_ids.contains(t.id.as_str()) || is_track_excluded(t, &taste.excluded_track_ids)
        });
        let listen_again_cards = tracks_to_song_cards(&listen_pool[..listen_pool.len().min(15)]);
        if listen_again_cards.len() >= 3 {
            push_shelf_unique(
                &mut shelves,
                YtmHomeShelf {
                    title: if fresh_seed && refresh_epoch % 2 == 1 {
                        "Rediscover your library".to_string()
                    } else {
                        "Listen again".to_string()
                    },
                    cards: listen_again_cards,
                },
            );
        }

        // Append remaining YTM Home + Explore shelves for Load More rotation
        for shelf in ytm_shelf_iter.chain(explore_shelves) {
            if is_regional_geoip_chart_shelf(
                &shelf.title,
                &shelf.cards,
                taste_locale,
                allow_indonesian,
            ) {
                continue;
            }
            push_shelf_unique(&mut shelves, shelf);
        }

        // Aggregate all_tracks cleanly with O(1) HashSet deduplication (`coll-set-membership`)
        let mut all_seen: HashSet<String> = all_tracks.iter().map(|a| a.id.clone()).collect();
        for t in quick_picks
            .iter()
            .chain(ranked_discovery.iter())
            .chain(artist_popular_tracks.iter())
        {
            if all_seen.insert(t.id.clone()) {
                all_tracks.push(t.clone());
            }
        }
    } else {
        // Cold-start or Mood-chip view: still sanitize low-quality long compilations and dedup in O(n)
        let mut qp_seen: HashSet<String> = HashSet::with_capacity(32);
        let mut clean_picks = Vec::with_capacity(32);
        for t in raw_home_picks {
            if is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms) {
                continue;
            }
            if !allow_indonesian
                && taste_locale == MusicLocale::GlobalEn
                && has_taste
                && detect_track_locale(&t.title, &t.artist, &t.album) == MusicLocale::Indonesian
            {
                continue;
            }
            let k = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
            if qp_seen.insert(k) {
                clean_picks.push(t);
            }
        }
        quick_picks = clean_picks;
        shelves = raw_home_shelves;
        if taste_locale == MusicLocale::GlobalEn && has_taste && !allow_indonesian {
            shelves.retain(|s| {
                !is_regional_geoip_chart_shelf(&s.title, &s.cards, taste_locale, allow_indonesian)
            });
        }
        let mut all_seen: HashSet<String> =
            HashSet::with_capacity(quick_picks.len() + all_tracks.len());
        for t in &quick_picks {
            all_seen.insert(t.id.clone());
        }
        for t in &quick_picks {
            all_tracks.push(t.clone());
        }
        if (fresh_seed || !session.is_signed_in()) && quick_picks.len() > 4 {
            fastrand::shuffle(&mut quick_picks);
            if !taste.excluded_track_ids.is_empty() {
                quick_picks.sort_by_key(|t| is_track_excluded(t, &taste.excluded_track_ids));
            }
        }
        if fresh_seed && shelves.len() > 2 {
            let rot = refresh_epoch % shelves.len();
            shelves.rotate_left(rot);
            for s in &mut shelves {
                if s.cards.len() > 2 {
                    fastrand::shuffle(&mut s.cards);
                }
            }
        }
        if quick_picks.len() < 12 {
            for t in &all_tracks {
                if quick_picks.len() >= 24 {
                    break;
                }
                let k = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
                if qp_seen.insert(k)
                    && !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
                {
                    quick_picks.push(t.clone());
                }
            }
        }
        let _ = all_seen;
    }

    if quick_picks.len() < 12 {
        let mut seen_fb: HashSet<String> = quick_picks.iter().map(|q| q.id.clone()).collect();
        for t in &all_tracks {
            if quick_picks.len() >= 24 {
                break;
            }
            if !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
                && seen_fb.insert(t.id.clone())
            {
                quick_picks.push(t.clone());
            }
        }
    }

    Ok(YtmRichHome {
        visitor_data,
        chips,
        quick_picks,
        shelves,
        all_tracks,
        continuation_token,
    })
}

/// Load additional endless recommendation shelves using a `continuation` token PLUS
/// personalized deep-catalog album/playlist/artist expansion so exploration never runs dry.
pub fn fetch_home_continuation(
    session: &YtmSession,
    continuation: Option<&str>,
    fallback_mood_params: Option<&str>,
    taste: &YtmHomeTasteProfile,
) -> ProviderResult<YtmRichHome> {
    let epoch = HOME_MORE_EPOCH.fetch_add(1, Ordering::Relaxed);
    let body = if let Some(tok) = continuation.map(str::trim).filter(|s| !s.is_empty()) {
        json!({
            "continuation": tok,
            "context": web_remix_context(session),
        })
    } else if let Some(params) = fallback_mood_params
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        json!({
            "browseId": "FEmusic_home",
            "params": params,
            "context": web_remix_context(session),
        })
    } else {
        json!({
            "browseId": "FEmusic_explore",
            "context": web_remix_context(session),
        })
    };

    // Pick 2 fresh taste artists (or curated genre queries on cold start) for endless personalized shelves
    let deep_queries: (String, String, String, String) = if !taste.top_artists.is_empty() {
        let n = taste.top_artists.len();
        let a1 = &taste.top_artists[(epoch * 2 + 2) % n];
        let a2 = &taste.top_artists[(epoch * 2 + 3) % n];
        let suf1 = ["albums", "playlist", "essentials", "deep cuts"][epoch % 4];
        let suf2 = ["similar artists", "mix", "top songs", "radio"][(epoch + 1) % 4];
        (
            format!("{a1} {suf1}"),
            format!("Explore {a1} & albums"),
            format!("{a2} {suf2}"),
            format!("Vibes like {a2}"),
        )
    } else {
        let presets = [
            (
                "indie pop albums",
                "Indie & alt albums",
                "chill r&b playlist",
                "Late-night R&B mixes",
            ),
            (
                "electronic synthwave albums",
                "Electronic & synth",
                "acoustic folk playlist",
                "Acoustic & stripped",
            ),
            (
                "j-pop anime hits",
                "J-Pop & anime",
                "pop indonesia indie",
                "Indonesian indie gems",
            ),
            (
                "hip hop classic albums",
                "Essential hip-hop",
                "dream pop shoegaze",
                "Dream pop & atmospheric",
            ),
        ];
        let p = presets[epoch % presets.len()];
        (
            p.0.to_string(),
            p.1.to_string(),
            p.2.to_string(),
            p.3.to_string(),
        )
    };

    let (cont_res, extra_1, extra_2) = std::thread::scope(|s| {
        let h_cont = s.spawn(|| post_ytm_json("browse", &body, session));
        let h_e1 = s.spawn(|| fetch_rich_search(session, &deep_queries.0, 14).ok());
        let h_e2 = s.spawn(|| fetch_rich_search(session, &deep_queries.2, 14).ok());
        (
            h_cont.join().unwrap_or_else(|_| {
                Err(ProviderError::Http(
                    "Continuation thread failed".to_string(),
                ))
            }),
            h_e1.join().ok().flatten(),
            h_e2.join().ok().flatten(),
        )
    });

    let mut visitor_data = session.visitor_data.clone();
    let mut quick_picks = Vec::new();
    let mut seen_tracks = HashSet::new();
    let mut shelves = Vec::new();
    let mut all_tracks = Vec::new();
    let mut next_tok = None;

    if let Ok(root) = cont_res {
        visitor_data = extract_visitor_data(&root, &session.visitor_data);
        collect_home_shelves(&root, &mut quick_picks, &mut seen_tracks, &mut shelves);
        quick_picks
            .retain(|t| !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms));
        all_tracks.extend(quick_picks.iter().cloned());
        collect_music_items(
            &root,
            "YouTube Music",
            48,
            &mut seen_tracks,
            &mut all_tracks,
        );
        next_tok = extract_continuation_token(&root);
    }

    for (res_opt, shelf_title) in [(extra_1, deep_queries.1), (extra_2, deep_queries.3)] {
        if let Some(res) = res_opt {
            let mut cards: Vec<YtmShelfCard> = res
                .cards
                .into_iter()
                .filter(|c| {
                    matches!(
                        c.kind,
                        YtmCardKind::Album | YtmCardKind::Playlist | YtmCardKind::Artist
                    )
                })
                .take(12)
                .collect();
            if cards.len() < 5 {
                let song_cards = tracks_to_song_cards(&res.tracks);
                for sc in song_cards {
                    if !cards.iter().any(|c| c.id == sc.id) {
                        cards.push(sc);
                    }
                    if cards.len() >= 12 {
                        break;
                    }
                }
            }
            if cards.len() >= 3 {
                shelves.insert(
                    0,
                    YtmHomeShelf {
                        title: shelf_title,
                        cards,
                    },
                );
            }
            let mut qp_set: HashSet<String> = quick_picks.iter().map(|q| q.id.clone()).collect();
            let mut all_set: HashSet<String> = all_tracks.iter().map(|a| a.id.clone()).collect();
            for t in res.tracks.into_iter().take(12) {
                if is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms) {
                    continue;
                }
                if qp_set.insert(t.id.clone()) && quick_picks.len() < 24 {
                    quick_picks.push(t.clone());
                }
                if all_set.insert(t.id.clone()) {
                    all_tracks.push(t);
                }
            }
        }
    }

    if shelves.is_empty() && quick_picks.is_empty() {
        return Err(ProviderError::Http(
            "No additional recommendations returned".to_string(),
        ));
    }

    Ok(YtmRichHome {
        visitor_data,
        chips: Vec::new(),
        quick_picks,
        shelves,
        all_tracks,
        continuation_token: next_tok,
    })
}

/// Fetch full tracklist and header metadata for any YouTube Music Album, Playlist, or Artist `browseId`.
pub fn fetch_browse_detail(
    session: &YtmSession,
    browse_id: &str,
) -> ProviderResult<YtmBrowseDetail> {
    let bid = browse_id.trim();
    if bid.is_empty() {
        return Err(ProviderError::Metadata("Empty browseId".to_string()));
    }
    let body = json!({
        "browseId": bid,
        "context": web_remix_context(session),
    });
    let root = post_ytm_json("browse", &body, session)?;

    let (title, subtitle, description, header_thumb) = extract_browse_header(&root);
    let resolved_title = if title.is_empty() {
        "YouTube Music".to_string()
    } else {
        title
    };

    let mut tracks = Vec::new();
    let mut seen = HashSet::new();
    collect_music_items(&root, &resolved_title, 80, &mut seen, &mut tracks);

    // YouTube Music Mix / Radio cards (e.g. `VLRDCLAK...` / `VLRD...`) often return tracks via `next`
    // (`playlistId` without `VL` prefix) instead of `browse`. Fall back automatically so every card works.
    if tracks.is_empty() {
        let stripped_pl = bid.strip_prefix("VL").unwrap_or(bid);
        let next_body = json!({
            "playlistId": stripped_pl,
            "enablePersistentPlaylistPanel": true,
            "isAudioOnly": true,
            "context": web_remix_context(session),
        });
        if let Ok(next_root) = post_ytm_json("next", &next_body, session) {
            collect_radio_panel_items(&next_root, 50, &mut seen, &mut tracks);
        }
    }
    if tracks.is_empty()
        && resolved_title != "YouTube Music"
        && let Ok(hits) = search_music(session, &resolved_title, 20)
    {
        tracks = hits;
    }

    let kind = if bid.starts_with("MPREb_") || bid.starts_with("OLAK5uy_") {
        YtmCardKind::Album
    } else if bid.starts_with("UC") {
        YtmCardKind::Artist
    } else {
        YtmCardKind::Playlist
    };

    let thumbnail_url =
        header_thumb.or_else(|| tracks.first().and_then(|t| t.thumbnail_url.clone()));
    if let Some(ref cover) = thumbnail_url {
        for t in &mut tracks {
            if t.thumbnail_url.is_none() {
                t.thumbnail_url = Some(cover.clone());
            }
        }
    }

    Ok(YtmBrowseDetail {
        browse_id: bid.to_string(),
        title: resolved_title,
        subtitle,
        description,
        thumbnail_url,
        kind,
        tracks,
    })
}

static RADIO_FRESH_TICK: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);

pub fn normalize_core_title(title: &str) -> String {
    let mut base = title.trim();
    for sep in ["(", "[", "|", " - ", " \u{2013} ", " \u{2014} "] {
        if let Some((head, _)) = base.split_once(sep) {
            let trimmed = head.trim();
            if !trimmed.is_empty() {
                base = trimmed;
            }
        }
    }
    let low = base.to_ascii_lowercase();
    let mut out = String::with_capacity(low.len());
    let mut prev_space = false;
    for tok in low.split_whitespace() {
        if tok == "feat"
            || tok == "feat."
            || tok == "ft"
            || tok == "ft."
            || tok.starts_with("+1key")
            || tok.starts_with("+2key")
            || tok.starts_with("+3key")
            || tok.starts_with("+4key")
            || tok.starts_with("+5key")
            || tok.starts_with("-1key")
            || tok.starts_with("-2key")
            || tok.starts_with("-3key")
            || tok.starts_with("-4key")
        {
            break;
        }
        for ch in tok.chars() {
            if ch.is_ascii_alphanumeric() {
                out.push(ch);
                prev_space = false;
            } else if !prev_space && !out.is_empty() {
                out.push(' ');
                prev_space = true;
            }
        }
        if !prev_space && !out.is_empty() {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}

pub fn is_same_song_variant(seed_core: &str, cand_core: &str) -> bool {
    if seed_core.is_empty() || cand_core.is_empty() {
        return false;
    }
    if seed_core == cand_core {
        return true;
    }
    if seed_core.len() >= 4
        && (cand_core
            .strip_prefix(seed_core)
            .is_some_and(|r| r.starts_with(' '))
            || seed_core
                .strip_prefix(cand_core)
                .is_some_and(|r| r.starts_with(' ')))
    {
        return true;
    }
    false
}

fn extract_artist_tokens(artist: &str) -> Vec<String> {
    let normalized = artist
        .to_ascii_lowercase()
        .replace(" feat. ", ",")
        .replace(" feat ", ",")
        .replace(" ft. ", ",")
        .replace(" ft ", ",")
        .replace(" with ", ",")
        .replace(" x ", ",");
    normalized
        .split(&[',', '&', '•', ';', '/'][..])
        .map(str::trim)
        .filter(|s| !s.is_empty() && *s != "unknown artist" && *s != "various artists")
        .map(ToOwned::to_owned)
        .collect()
}

pub fn primary_artist_key(artist: &str) -> String {
    extract_artist_tokens(artist)
        .into_iter()
        .next()
        .unwrap_or_else(|| artist.trim().to_ascii_lowercase())
}

#[inline]
fn contains_ascii_icase(haystack: &str, needle_lower: &[u8]) -> bool {
    let n = needle_lower.len();
    if n == 0 || haystack.len() < n {
        return false;
    }
    haystack
        .as_bytes()
        .windows(n)
        .any(|w| w.eq_ignore_ascii_case(needle_lower))
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum GenreFilterProfile {
    Standard,
    Acoustic,
    AmbientFocusSleep,
    Jazz,
    Chill,
}

pub fn genre_filter_profile(genre: &str) -> GenreFilterProfile {
    match genre.trim().to_ascii_lowercase().as_str() {
        "focus" | "sleep" | "ambient" => GenreFilterProfile::AmbientFocusSleep,
        "acoustic" => GenreFilterProfile::Acoustic,
        "jazz" => GenreFilterProfile::Jazz,
        "chill" => GenreFilterProfile::Chill,
        _ => GenreFilterProfile::Standard,
    }
}

fn common_low_quality_matcher() -> &'static aho_corasick::AhoCorasick {
    static CORE_BAD_MATCHER: std::sync::OnceLock<aho_corasick::AhoCorasick> =
        std::sync::OnceLock::new();
    CORE_BAD_MATCHER.get_or_init(|| {
        aho_corasick::AhoCorasick::builder()
            .ascii_case_insensitive(true)
            .build([
                "karaoke",
                "sped up",
                "speed up",
                "slowed",
                "reverb",
                "nightcore",
                "8d audio",
                "1 hour",
                "10 hours",
                "podcast",
                "episode",
                "reaction",
                "interview",
                "trailer",
                "teaser",
                "tutorial",
                "ringtone",
                "dj tiktok",
                "tiktok version",
                "full bass",
                "bass boosted",
                "jedag jedug",
                "parody",
                "+1key",
                "+2key",
                "+3key",
                "+4key",
                "+5key",
                "-1key",
                "-2key",
                "-3key",
                "-4key",
                "key no",
                "mini pop",
                "kidz bop",
                "metal version",
                "metal cover",
                "violin cover",
                "drum cover",
                "vocal cover",
                "cover by",
                "(cover)",
                "[cover]",
                "backing track",
                "8-bit",
                "8 bit",
                "minecraft",
                "extended",
                "tribute",
                "chipmunk",
                "edit audio",
                "mashup",
                "acapella",
                "a cappella",
                "todays top hits",
                "today's top hits",
                "radio top hits",
                "chill hit songs",
                "top hits radio",
                "hits playlist",
                "nonstop",
                "[playlist]",
                "[full album]",
                "full album",
                "greatest hits",
                "the complete",
                "top 2024",
                "top 2025",
                "top 2026",
                "top songs",
                "best songs",
                "essential mix",
                "late night songs",
                "ultimate playlist",
                "songs playlist",
                "playlist |",
                "| playlist",
                "(playlist)",
                "& playlist",
                "spotify &",
                "complete collection",
                "best songs playlist",
                "top 100 songs",
                "top 50 songs",
                "megamix",
                "mega mix",
                "mixtape",
                "music mix",
                "hits 2024",
                "hits 2025",
                "hits 2026",
                "unofficial",
                "ai video",
                "ai cover",
                "duet virtual",
                "secretly obsessed",
                "hari jadi",
                "musik viral",
                "dracin",
                "playfest",
                "tokopedia",
                "songs that'll",
                "make you dance",
                "playlist 202",
                "full live",
                "lp spree",
                "live at ",
                "live @",
                "i cover ",
                "tanpa iklan",
                "lagu hits",
                "lagu santai",
                "lagu nostalgia",
                "lagu indonesia",
                "lagu galau",
                "kumpulan lagu",
                "lagu best ",
            ])
            .expect("static radio filter patterns must compile")
    })
}

fn check_low_quality_candidate_for_profile(
    title: &str,
    artist: &str,
    seed_title: &str,
    duration_ms: u64,
    profile: GenreFilterProfile,
) -> bool {
    let (
        min_ms,
        max_ms,
        allow_instrumental,
        allow_lullaby,
        allow_acoustic_cover,
        allow_piano_cover,
    ) = match profile {
        GenreFilterProfile::Standard => (75_000, 540_000, false, false, false, false),
        GenreFilterProfile::AmbientFocusSleep => (60_000, 1_200_000, true, true, false, true),
        GenreFilterProfile::Acoustic => (75_000, 540_000, true, false, true, true),
        GenreFilterProfile::Jazz | GenreFilterProfile::Chill => {
            (75_000, 720_000, true, false, false, false)
        }
    };
    if duration_ms > 0 && !(min_ms..=max_ms).contains(&duration_ms) {
        return true;
    }
    let seed_is_remix = contains_ascii_icase(seed_title, b"remix");
    if !seed_is_remix
        && (contains_ascii_icase(title, b"remix") || contains_ascii_icase(artist, b"remix"))
    {
        return true;
    }
    if !allow_instrumental
        && (contains_ascii_icase(title, b"instrumental")
            || contains_ascii_icase(artist, b"instrumental"))
    {
        return true;
    }
    if !allow_lullaby
        && (contains_ascii_icase(title, b"lullaby")
            || contains_ascii_icase(artist, b"lullaby")
            || contains_ascii_icase(title, b"music box")
            || contains_ascii_icase(artist, b"music box"))
    {
        return true;
    }
    if !allow_acoustic_cover
        && (contains_ascii_icase(title, b"acoustic cover")
            || contains_ascii_icase(artist, b"acoustic cover")
            || contains_ascii_icase(title, b"guitar cover")
            || contains_ascii_icase(artist, b"guitar cover"))
    {
        return true;
    }
    if !allow_piano_cover
        && (contains_ascii_icase(title, b"piano cover")
            || contains_ascii_icase(artist, b"piano cover"))
    {
        return true;
    }
    if title.contains("?!")
        || (title.matches('|').count() >= 2 && contains_ascii_icase(title, b"songs"))
        || (title.contains('|') && title.chars().count() >= 68)
    {
        return true;
    }
    if is_noisy_track_artist(artist) && !artist.eq_ignore_ascii_case("YouTube Music") {
        return true;
    }
    let matcher = common_low_quality_matcher();
    matcher.is_match(title) || matcher.is_match(artist)
}

pub fn is_low_quality_radio_candidate(
    title: &str,
    artist: &str,
    seed_title: &str,
    duration_ms: u64,
) -> bool {
    check_low_quality_candidate_for_profile(
        title,
        artist,
        seed_title,
        duration_ms,
        GenreFilterProfile::Standard,
    )
}

pub fn is_low_quality_genre_candidate(
    title: &str,
    artist: &str,
    duration_ms: u64,
    genre: &str,
) -> bool {
    check_low_quality_candidate_for_profile(
        title,
        artist,
        "",
        duration_ms,
        genre_filter_profile(genre),
    )
}

fn filter_coherent_radio_tracks_with_profile(
    seed_locale: MusicLocale,
    seed_title: &str,
    seed_artist: &str,
    candidates: Vec<Track>,
    limit: usize,
    profile: GenreFilterProfile,
) -> Vec<Track> {
    let seed_core = normalize_core_title(seed_title);
    let seed_tokens = extract_artist_tokens(seed_artist);
    let mut seen_artists: HashSet<String> = HashSet::new();
    let mut seen_titles: HashSet<String> = HashSet::new();
    let mut other_artists = Vec::with_capacity(limit);
    let mut seed_artist_pick: Option<Track> = None;

    for t in candidates {
        if check_low_quality_candidate_for_profile(
            &t.title,
            &t.artist,
            seed_title,
            t.duration_ms,
            profile,
        ) {
            continue;
        }
        let cand_core = normalize_core_title(&t.title);
        if is_same_song_variant(&seed_core, &cand_core) {
            continue;
        }
        if !cand_core.is_empty() && seen_titles.contains(&cand_core) {
            continue;
        }
        let cand_locale = detect_track_locale(&t.title, &t.artist, &t.album);
        let cand_tokens = extract_artist_tokens(&t.artist);
        let same_artist = !seed_tokens.is_empty()
            && cand_tokens.iter().any(|ct| {
                seed_tokens
                    .iter()
                    .any(|st| ct == st || (st.len() >= 4 && (ct.contains(st) || st.contains(ct))))
            });
        if seed_locale == MusicLocale::GlobalEn
            && cand_locale == MusicLocale::Indonesian
            && !same_artist
        {
            continue;
        }

        if same_artist {
            // Keep at most 1 song by the seed artist, never spamming or dominating Up Next
            if seed_artist_pick.is_none() {
                if !cand_core.is_empty() {
                    seen_titles.insert(cand_core);
                }
                seed_artist_pick = Some(t);
            }
            continue;
        }

        let artist_key = primary_artist_key(&t.artist);
        if artist_key.is_empty() || !seen_artists.insert(artist_key) {
            continue;
        }
        if !cand_core.is_empty() {
            seen_titles.insert(cand_core);
        }
        other_artists.push(t);
        if other_artists.len() >= limit {
            break;
        }
    }

    let mut out = other_artists;
    if let Some(seed_track) = seed_artist_pick
        && out.len() < limit
    {
        // Place the single optional seed-artist track mid-queue (never #1) so playback feels diverse
        let insert_pos = 4usize.min(out.len());
        out.insert(insert_pos, seed_track);
    }
    out.truncate(limit);
    out
}

#[cfg(test)]
fn filter_coherent_radio_tracks(
    seed_locale: MusicLocale,
    seed_title: &str,
    seed_artist: &str,
    candidates: Vec<Track>,
    limit: usize,
) -> Vec<Track> {
    filter_coherent_radio_tracks_with_profile(
        seed_locale,
        seed_title,
        seed_artist,
        candidates,
        limit,
        GenreFilterProfile::Standard,
    )
}

/// Fetch locale- and vibe-coherent, multi-artist Radio / Up Next recommendations for a playing
/// YouTube Music song via `youtubei/v1/next` with second-hop artist expansion and strict
/// single-track-per-artist diversity enforcement.
pub fn fetch_radio_up_next_for_track(
    session: &YtmSession,
    video_id: &str,
    seed_title: &str,
    seed_artist: &str,
    seed_album: &str,
    limit: usize,
    force_fresh: bool,
) -> ProviderResult<Vec<Track>> {
    fetch_radio_up_next_inner(
        session,
        video_id,
        seed_title,
        seed_artist,
        seed_album,
        limit,
        force_fresh,
        true,
    )
}

#[allow(clippy::too_many_arguments)]
fn fetch_radio_up_next_inner(
    session: &YtmSession,
    video_id: &str,
    seed_title: &str,
    seed_artist: &str,
    seed_album: &str,
    limit: usize,
    force_fresh: bool,
    allow_extra_hops: bool,
) -> ProviderResult<Vec<Track>> {
    fetch_radio_up_next_for_profile(
        session,
        video_id,
        seed_title,
        seed_artist,
        seed_album,
        limit,
        force_fresh,
        allow_extra_hops,
        GenreFilterProfile::Standard,
    )
}

#[allow(clippy::too_many_arguments)]
fn fetch_radio_up_next_for_profile(
    session: &YtmSession,
    video_id: &str,
    seed_title: &str,
    seed_artist: &str,
    seed_album: &str,
    limit: usize,
    force_fresh: bool,
    allow_extra_hops: bool,
    profile: GenreFilterProfile,
) -> ProviderResult<Vec<Track>> {
    if !is_valid_video_id(video_id) {
        return Err(ProviderError::Metadata(
            "Invalid videoId for radio".to_string(),
        ));
    }
    let target_limit = limit.max(1);
    let seed_locale = detect_track_locale(seed_title, seed_artist, seed_album);
    let radio_session = if !session.is_signed_in() {
        YtmSession::guest(String::new())
    } else {
        session.clone()
    };
    let tick = if force_fresh {
        RADIO_FRESH_TICK.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
    } else {
        0
    };
    // Omit broken/URL-encoded `params` (e.g. `wAEB8gECKAE%3D` returns 0 tracks from InnerTube);
    // freshness comes cleanly from stratified seed rotation and randomized 2nd-hop expansion.
    let body = json!({
        "videoId": video_id,
        "playlistId": format!("RDAMVM{video_id}"),
        "isAudioOnly": true,
        "enablePersistentPlaylistPanel": true,
        "tunerSettingValue": "AUTOMIX_SETTING_NORMAL",
        "context": web_remix_context_for_locale(&radio_session, seed_locale),
    });
    let root = if allow_extra_hops {
        post_ytm_json("next", &body, &radio_session)?
    } else {
        post_ytm_json_fast("next", &body, &radio_session)?
    };
    let mut raw_tracks = Vec::new();
    let mut seen = HashSet::new();
    seen.insert(video_id.to_string());
    collect_radio_panel_items(
        &root,
        target_limit.saturating_mul(3).max(36),
        &mut seen,
        &mut raw_tracks,
    );

    // Second-hop artist expansion: pick a different artist from the primary radio panel and fetch
    // their `RDAMVM` radio neighborhood too so queues always span 12-15 genuinely distinct artists.
    let seed_tokens = extract_artist_tokens(seed_artist);
    let hop_candidates: Vec<String> = raw_tracks
        .iter()
        .filter(|t| {
            !check_low_quality_candidate_for_profile(
                &t.title,
                &t.artist,
                seed_title,
                t.duration_ms,
                profile,
            ) && !extract_artist_tokens(&t.artist)
                .iter()
                .any(|ct| seed_tokens.iter().any(|st| ct == st))
        })
        .filter_map(|t| t.youtube_video_id.clone())
        .collect();
    if allow_extra_hops && !hop_candidates.is_empty() {
        let hop_idx = if force_fresh {
            fastrand::usize(..hop_candidates.len())
        } else {
            tick % hop_candidates.len()
        };
        let hop_vid = &hop_candidates[hop_idx];
        let hop_body = json!({
            "videoId": hop_vid,
            "playlistId": format!("RDAMVM{hop_vid}"),
            "isAudioOnly": true,
            "enablePersistentPlaylistPanel": true,
            "tunerSettingValue": "AUTOMIX_SETTING_NORMAL",
            "context": web_remix_context_for_locale(&radio_session, seed_locale),
        });
        if let Ok(hop_root) = post_ytm_json_fast("next", &hop_body, &radio_session) {
            collect_radio_panel_items(&hop_root, 28, &mut seen, &mut raw_tracks);
        }
    }

    let mut coherent = filter_coherent_radio_tracks_with_profile(
        seed_locale,
        seed_title,
        seed_artist,
        raw_tracks,
        target_limit,
        profile,
    );

    // Locale-matched multi-artist fallback (NEVER raw `seed_artist` search, which spams same-artist covers)
    if allow_extra_hops && coherent.len() < target_limit.min(10) {
        let fallback_queries: &[&str] = match seed_locale {
            MusicLocale::GlobalEn => &[
                "top pop hits radio",
                "global pop songs mix",
                "modern indie pop hits",
                "chill pop favorites",
                "r&b pop radio hits",
            ],
            MusicLocale::Indonesian => &[
                "lagu pop indonesia populer",
                "musik indie indonesia terbaik",
                "hits pop indonesia terbaru",
            ],
            MusicLocale::Japanese => &["j-pop hits radio", "japanese pop songs"],
            MusicLocale::Korean => &["k-pop hits radio", "korean pop songs"],
        };
        let query = fallback_queries[tick % fallback_queries.len()];
        let search_body = json!({
            "query": query,
            "params": "EgWKAQIIAWoMEAMQBBAJEAoQBRAV",
            "context": web_remix_context_for_locale(&radio_session, seed_locale),
        });
        if let Ok(search_root) = post_ytm_json_fast("search", &search_body, &radio_session) {
            let mut extra = Vec::new();
            collect_music_items(
                &search_root,
                "YouTube Music Radio",
                24,
                &mut seen,
                &mut extra,
            );
            let mut existing_artists: HashSet<String> = coherent
                .iter()
                .map(|c| primary_artist_key(&c.artist))
                .collect();
            let mut filtered_extra = filter_coherent_radio_tracks_with_profile(
                seed_locale,
                seed_title,
                seed_artist,
                extra,
                target_limit,
                profile,
            );
            if force_fresh && filtered_extra.len() > 2 {
                fastrand::shuffle(&mut filtered_extra);
            }
            for t in filtered_extra {
                if coherent.len() >= target_limit {
                    break;
                }
                let ak = primary_artist_key(&t.artist);
                if !ak.is_empty()
                    && existing_artists.insert(ak)
                    && !coherent.iter().any(|c| c.id == t.id)
                {
                    coherent.push(t);
                }
            }
        }
    }

    if force_fresh && coherent.len() > 3 {
        fastrand::shuffle(&mut coherent);
        // Ensure #1 Up Next is never the exact same artist as the currently playing song
        if let Some(first_diff) = coherent.iter().position(|t| {
            !extract_artist_tokens(&t.artist)
                .iter()
                .any(|ct| seed_tokens.iter().any(|st| ct == st))
        }) && first_diff > 0
        {
            coherent.swap(0, first_diff);
        }
    }
    Ok(coherent)
}

/// Fetch infinite Radio / Up Next recommendations for a playing YouTube Music song via `youtubei/v1/next`.
pub fn fetch_radio_up_next(
    session: &YtmSession,
    video_id: &str,
    limit: usize,
) -> ProviderResult<Vec<Track>> {
    fetch_radio_up_next_for_track(session, video_id, "", "", "", limit, false)
}

/// Personalized Home "Recommended Station" card (Spotify Radio parity).
///
/// Populated either directly by Engine A (`spotify_web::fetch_spotify_recommended_stations`,
/// carrying Spotify's pre-rendered 3-circle Radio artwork & live 50-song playlist ID) or by
/// Engine B (`build_algorithmic_recommended_stations`, generating multi-locale artist- and
/// song-seeded stations with 3-circle triptych covers and lazy multi-hop co-listening expansion).
#[derive(Debug, Clone)]
pub struct RecommendedStation {
    pub id: String,
    pub title: String,
    pub display_name: String,
    pub subtitle: String,
    pub palette_idx: u8,
    pub is_spotify_prebuilt_art: bool,
    pub center_art_url: Option<String>,
    pub left_art_url: Option<String>,
    pub right_art_url: Option<String>,
    pub spotify_playlist_id: Option<String>,
    pub seed_video_id: Option<String>,
    pub seed_artist: String,
    pub seed_title: String,
    pub is_spotify_origin: bool,
    pub cached_tracks: Vec<Track>,
}

impl RecommendedStation {
    /// Convert a live Spotify Pathfinder `home` Recommended Station card into the unified model.
    pub fn from_spotify_card(
        card: &crate::spotify_web::SpotifyStationCard,
        palette_idx: u8,
    ) -> Self {
        let has_art = card.thumbnail_url.is_some();
        let subtitle = if card.subtitle.trim().is_empty() {
            format!("Non-stop radio inspired by {}", card.display_name)
        } else {
            card.subtitle.clone()
        };
        Self {
            id: format!("sp:station:{}", card.playlist_id),
            title: card.title.clone(),
            display_name: card.display_name.clone(),
            subtitle,
            palette_idx: palette_idx % 8,
            is_spotify_prebuilt_art: has_art,
            center_art_url: card.thumbnail_url.clone(),
            left_art_url: None,
            right_art_url: None,
            spotify_playlist_id: Some(card.playlist_id.clone()),
            seed_video_id: None,
            seed_artist: card.display_name.clone(),
            seed_title: card.display_name.clone(),
            is_spotify_origin: true,
            cached_tracks: Vec::new(),
        }
    }
}

fn stable_palette_index(label: &str, prev_idx: Option<u8>) -> u8 {
    let mut hash: u64 = 0xcbf29ce484222325;
    for b in label.to_ascii_lowercase().bytes() {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(0x100000001b3);
    }
    let mut idx = (hash % 8) as u8;
    if prev_idx == Some(idx) {
        idx = (idx + 3) % 8;
    }
    idx
}

fn primary_artist_display(raw: &str) -> String {
    let first = raw
        .split(['&', ',', '•', '·'])
        .next()
        .unwrap_or(raw)
        .split(" feat.")
        .next()
        .unwrap_or(raw)
        .split(" ft.")
        .next()
        .unwrap_or(raw)
        .trim();
    if first.is_empty() {
        raw.trim().to_string()
    } else {
        first.to_string()
    }
}

fn clean_station_song_label(title: &str) -> String {
    let mut s = title.trim().to_string();
    for sep in [" (feat.", " (ft.", " (with ", " [Official", " (Official"] {
        if let Some(pos) = ferric_core::text::find_ascii_icase(&s, sep)
            && pos >= 2
        {
            s.truncate(pos);
        }
    }
    s.trim().to_string()
}

/// Format companion artists using Spotify Radio's exact `"With A1, A2, A3 and more"` phrasing.
pub fn format_station_subtitle(companions: &[String], fallback_seed: &str) -> String {
    let mut uniq: Vec<&str> = Vec::new();
    for c in companions {
        let trimmed = c.trim();
        if trimmed.is_empty() {
            continue;
        }
        if !uniq.iter().any(|u| u.eq_ignore_ascii_case(trimmed)) {
            uniq.push(trimmed);
            if uniq.len() >= 3 {
                break;
            }
        }
    }
    match uniq.len() {
        0 => format!("Non-stop radio based on {fallback_seed}"),
        1 => format!("With {} and more", uniq[0]),
        2 => format!("With {}, {} and more", uniq[0], uniq[1]),
        _ => format!("With {}, {}, {} and more", uniq[0], uniq[1], uniq[2]),
    }
}

/// Interleave a station tracklist so no two consecutive songs share the same primary artist,
/// while preserving high-affinity track ordering (Spotify Radio sequencing rule).
pub fn interleave_station_tracks(tracks: Vec<Track>, max_tracks: usize) -> Vec<Track> {
    let target = max_tracks.min(tracks.len());
    let mut pool: Vec<(String, Track)> = tracks
        .into_iter()
        .map(|t| (primary_artist_key(&t.artist), t))
        .collect();
    let mut out: Vec<Track> = Vec::with_capacity(target);
    let mut last_artist = String::new();

    while out.len() < target && !pool.is_empty() {
        let pick_idx = pool
            .iter()
            .position(|(ak, _)| last_artist.is_empty() || ak.is_empty() || *ak != last_artist)
            .unwrap_or(0);
        let (ak, chosen) = pool.remove(pick_idx);
        last_artist = ak;
        out.push(chosen);
    }
    out
}

/// Build up to `max_stations` diverse artist- and song-seeded Recommended Stations using a
/// Spotify-parity affinity model:
/// 1. Exponential recency/play-count decay across `taste.top_tracks` & `taste.top_artists`,
///    merged with Liked Songs and cross-library frequency (`library_tracks`) + cold-start `home_tracks`.
/// 2. Stratified multi-locale round-robin across active taste clusters (English, Indonesian,
///    Japanese, Korean) so mixed-language listeners mirror Spotify's Home shelf diversity.
/// 3. Alternating Artist-seeded (`"JVKE Radio"`) and Song-seeded (`"Kill Bill Radio"`) stations,
///    strictly 1 station per primary artist, paired with same-cluster companion artists and 3
///    distinct cover art URLs for the pastel 3-circle triptych.
pub fn build_algorithmic_recommended_stations(
    taste: &YtmHomeTasteProfile,
    library_tracks: &[Track],
    home_tracks: &[Track],
    max_stations: usize,
) -> Vec<RecommendedStation> {
    build_algorithmic_recommended_stations_rotated(
        taste,
        library_tracks,
        home_tracks,
        max_stations,
        0,
    )
}

/// Same as `build_algorithmic_recommended_stations` with an explicit `rotation_epoch` so pressing
/// Refresh deals genuinely new seed artists/songs from deeper in the user's multi-locale taste graph.
pub fn build_algorithmic_recommended_stations_rotated(
    taste: &YtmHomeTasteProfile,
    library_tracks: &[Track],
    home_tracks: &[Track],
    max_stations: usize,
    rotation_epoch: usize,
) -> Vec<RecommendedStation> {
    if max_stations == 0 {
        return Vec::new();
    }

    #[derive(Clone)]
    struct ArtistClusterNode {
        norm: String,
        display: String,
        locale: MusicLocale,
        score: i32,
        best_track: Track,
        best_track_score: i32,
        sample_tracks: Vec<Track>,
    }

    let mut artist_nodes: HashMap<String, ArtistClusterNode> = HashMap::new();

    let absorb_track = |nodes: &mut HashMap<String, ArtistClusterNode>,
                        t: &Track,
                        base_weight: i32| {
        if t.title.trim().is_empty()
            || t.artist.trim().is_empty()
            || t.artist.eq_ignore_ascii_case("Unknown Artist")
            || is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
        {
            return;
        }
        let norm = primary_artist_norm(&t.artist);
        if norm.is_empty() || norm == "various artists" {
            return;
        }
        let art_bonus = if t.thumbnail_url.is_some() { 14 } else { 0 };
        let vid_bonus = if t.youtube_video_id.is_some() { 6 } else { 0 };
        let liked_bonus = if t.liked { 26 } else { 0 };
        let track_score = base_weight + art_bonus + vid_bonus + liked_bonus;

        if let Some(node) = nodes.get_mut(&norm) {
            node.score += base_weight.max(4);
            if track_score > node.best_track_score {
                node.best_track_score = track_score;
                node.best_track = t.clone();
                node.locale = detect_track_locale(&t.title, &t.artist, &t.album);
            } else if node.best_track.thumbnail_url.is_none() && t.thumbnail_url.is_some() {
                node.best_track = t.clone();
            }
            if node.sample_tracks.len() < 5 && !node.sample_tracks.iter().any(|s| s.id == t.id) {
                node.sample_tracks.push(t.clone());
            }
        } else {
            let display = primary_artist_display(&t.artist);
            let locale = detect_track_locale(&t.title, &t.artist, &t.album);
            nodes.insert(
                norm.clone(),
                ArtistClusterNode {
                    norm,
                    display,
                    locale,
                    score: base_weight + liked_bonus,
                    best_track: t.clone(),
                    best_track_score: track_score,
                    sample_tracks: vec![t.clone()],
                },
            );
        }
    };

    // Signal 1: Recent / heavily played taste profile tracks (strongest decay curve)
    for (idx, t) in taste.top_tracks.iter().take(60).enumerate() {
        let w = 120_i32.saturating_sub((idx as i32) * 2).max(24);
        absorb_track(&mut artist_nodes, t, w);
    }
    // Signal 2: Full library (scan ALL tracks; never truncate alphabetically!)
    for t in library_tracks {
        let w = if t.liked { 38 } else { 14 };
        absorb_track(&mut artist_nodes, t, w);
    }
    // Signal 3: Explicit top artists affinity boost
    for (idx, a) in taste.top_artists.iter().take(32).enumerate() {
        let norm = primary_artist_norm(a);
        if let Some(node) = artist_nodes.get_mut(&norm) {
            node.score += 105_i32.saturating_sub((idx as i32) * 4).max(18);
        }
    }
    // Signal 4: Live Home quick picks (ensures Guest / brand-new users still get vibrant stations)
    let home_w: i32 = if artist_nodes.len() < max_stations {
        48
    } else {
        12
    };
    for (idx, t) in home_tracks.iter().take(40).enumerate() {
        let w = home_w.saturating_sub((idx as i32) / 2).max(6);
        absorb_track(&mut artist_nodes, t, w);
    }

    let is_noisy_cast_name = |name: &str| {
        name.chars().count() > 30
            || name.contains('(')
            || name.contains('（')
            || name.contains('[')
            || name.contains("CV:")
            || name.contains("cv.")
    };

    let mut all_nodes: Vec<ArtistClusterNode> = artist_nodes
        .into_values()
        .filter(|n| n.score >= 36 || !is_noisy_cast_name(&n.display))
        .collect();
    all_nodes.sort_by(|a, b| {
        b.score
            .cmp(&a.score)
            .then_with(|| a.display.cmp(&b.display))
    });
    if all_nodes.is_empty() {
        return Vec::new();
    }

    // Group into locale buckets so multi-language libraries mirror Spotify's cross-cluster variety.
    // On Refresh (`rotation_epoch > 0`), apply Efraimidis-Spirakis weighted random sampling without
    // replacement (excluding recently shown station artists) instead of a blind linear shift that
    // jumps into obscure 1-track tail entries.
    let mut locale_buckets: Vec<(MusicLocale, i32, Vec<ArtistClusterNode>)> = Vec::new();
    for loc in [
        MusicLocale::GlobalEn,
        MusicLocale::Indonesian,
        MusicLocale::Japanese,
        MusicLocale::Korean,
    ] {
        let mut members: Vec<ArtistClusterNode> = all_nodes
            .iter()
            .filter(|n| n.locale == loc)
            .cloned()
            .collect();
        if !members.is_empty() {
            let total_w: i32 = members.iter().take(6).map(|m| m.score).sum();
            if rotation_epoch > 0 && members.len() > 1 {
                // Keep the quality tier (top 40 or score >= 28) ahead of 1-track stragglers
                let orig_leader = members[0].norm.clone();
                let mut keyed: Vec<(bool, bool, f64, ArtistClusterNode)> = members
                    .into_iter()
                    .enumerate()
                    .map(|(rank, node)| {
                        let excluded = taste.excluded_artists.contains(&node.norm);
                        let low_tier = rank >= 40 && node.score < 28;
                        let w = (node.score.max(1) as f64).powf(0.85);
                        let u = fastrand::f64().clamp(1e-6, 1.0 - 1e-6);
                        let key = u.powf(1.0 / w);
                        (excluded, low_tier, key, node)
                    })
                    .collect();
                keyed.sort_by(|a, b| {
                    a.0.cmp(&b.0)
                        .then_with(|| a.1.cmp(&b.1))
                        .then_with(|| b.2.partial_cmp(&a.2).unwrap_or(std::cmp::Ordering::Equal))
                });
                members = keyed.into_iter().map(|(_, _, _, n)| n).collect();
                // Guarantee the leading card genuinely rotates away from the epoch-0 leader
                if members.len() > 1 && members[0].norm == orig_leader {
                    members.rotate_left(1);
                }
            }
            locale_buckets.push((loc, total_w, members));
        }
    }
    locale_buckets.sort_by_key(|a| std::cmp::Reverse(a.1));

    // Weighted round-robin seed selection: dominant locale gets 2 slots per cycle, secondary locales 1 slot.
    let mut cursors = vec![0usize; locale_buckets.len()];
    let mut chosen_seeds: Vec<ArtistClusterNode> = Vec::with_capacity(max_stations);
    let mut chosen_norms: HashSet<String> = HashSet::new();

    while chosen_seeds.len() < max_stations {
        let mut progressed = false;
        for (bi, (_, _, members)) in locale_buckets.iter().enumerate() {
            let quota = if bi == 0 && locale_buckets.len() > 1 {
                2
            } else {
                1
            };
            for _ in 0..quota {
                if chosen_seeds.len() >= max_stations {
                    break;
                }
                while cursors[bi] < members.len() {
                    let cand = &members[cursors[bi]];
                    cursors[bi] += 1;
                    if chosen_norms.insert(cand.norm.clone()) {
                        chosen_seeds.push(cand.clone());
                        progressed = true;
                        break;
                    }
                }
            }
        }
        if !progressed {
            break;
        }
    }

    let mut stations = Vec::with_capacity(chosen_seeds.len());
    let mut prev_palette: Option<u8> = None;

    for (idx, seed) in chosen_seeds.into_iter().enumerate() {
        // Vary the featured seed track across refreshes when an artist has multiple library songs
        let featured_track = if rotation_epoch > 0 && seed.sample_tracks.len() > 1 {
            seed.sample_tracks[fastrand::usize(..seed.sample_tracks.len())].clone()
        } else {
            seed.best_track.clone()
        };
        let clean_song = clean_station_song_label(&featured_track.title);
        let use_song_seed = (idx + rotation_epoch).is_multiple_of(2)
            && !clean_song.is_empty()
            && clean_song.chars().count() <= 26
            && !clean_song.eq_ignore_ascii_case(&seed.display);

        let display_name = if use_song_seed {
            clean_song
        } else {
            seed.display.clone()
        };
        let title = format!("{display_name} Radio");

        // Gather companion artists from the same locale cluster first, then global affinity pool.
        let mut companion_nodes: Vec<&ArtistClusterNode> = all_nodes
            .iter()
            .filter(|n| n.norm != seed.norm && n.locale == seed.locale)
            .collect();
        if companion_nodes.len() < 3 {
            for n in &all_nodes {
                if n.norm != seed.norm && !companion_nodes.iter().any(|c| c.norm == n.norm) {
                    companion_nodes.push(n);
                    if companion_nodes.len() >= 8 {
                        break;
                    }
                }
            }
        }

        let comp_len = companion_nodes.len();
        let mut rotated_companions: Vec<&ArtistClusterNode> = Vec::with_capacity(3);
        if comp_len > 0 {
            let start = if rotation_epoch > 0 {
                fastrand::usize(..comp_len)
            } else {
                (idx * 2) % comp_len
            };
            for step in 0..comp_len.min(3) {
                rotated_companions.push(companion_nodes[(start + step) % comp_len]);
            }
        }

        let companion_names: Vec<String> = if use_song_seed {
            let mut names = vec![seed.display.clone()];
            for c in &rotated_companions {
                names.push(c.display.clone());
            }
            names
        } else {
            rotated_companions
                .iter()
                .map(|c| c.display.clone())
                .collect()
        };
        let subtitle = format_station_subtitle(&companion_names, &display_name);

        let center_art_url = featured_track
            .thumbnail_url
            .clone()
            .or_else(|| seed.best_track.thumbnail_url.clone());
        let left_art_url = rotated_companions
            .first()
            .and_then(|c| c.best_track.thumbnail_url.clone())
            .filter(|u| Some(u) != center_art_url.as_ref());
        let right_art_url = rotated_companions
            .get(1)
            .and_then(|c| c.best_track.thumbnail_url.clone())
            .filter(|u| Some(u) != center_art_url.as_ref() && Some(u) != left_art_url.as_ref())
            .or_else(|| {
                rotated_companions
                    .get(2)
                    .and_then(|c| c.best_track.thumbnail_url.clone())
                    .filter(|u| {
                        Some(u) != center_art_url.as_ref() && Some(u) != left_art_url.as_ref()
                    })
            });

        let palette_idx = stable_palette_index(&display_name, prev_palette);
        prev_palette = Some(palette_idx);

        let slug: String = display_name
            .to_ascii_lowercase()
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() { c } else { '-' })
            .collect();
        stations.push(RecommendedStation {
            id: format!("ferric:station:{idx}:{slug}"),
            title,
            display_name,
            subtitle,
            palette_idx,
            is_spotify_prebuilt_art: false,
            center_art_url,
            left_art_url,
            right_art_url,
            spotify_playlist_id: None,
            seed_video_id: featured_track
                .youtube_video_id
                .clone()
                .or_else(|| seed.best_track.youtube_video_id.clone()),
            seed_artist: seed.display,
            seed_title: featured_track.title,
            is_spotify_origin: false,
            cached_tracks: Vec::new(),
        });
    }

    stations
}

/// Result of lazily expanding a `RecommendedStation` via multi-hop co-listening graph traversal.
#[derive(Debug, Clone)]
pub struct ExpandedStationTracks {
    pub tracks: Vec<Track>,
    pub subtitle: String,
    pub left_art: Option<String>,
    pub right_art: Option<String>,
}

/// Lazily expand an algorithmic Recommended Station into a full 35–50 track curated Spotify-Radio-style
/// playlist via multi-hop `RDAMVM` co-listening graph expansion, strict artist caps, locale coherence,
/// and zero-back-to-back artist interleaving.
pub fn expand_recommended_station_tracks(
    session: &YtmSession,
    station: &RecommendedStation,
    library_pool: &[Track],
) -> ProviderResult<ExpandedStationTracks> {
    let seed_artist_norm = primary_artist_norm(&station.seed_artist);
    let seed_title_core = normalize_core_title(&station.seed_title);
    let seed_locale = detect_track_locale(&station.seed_title, &station.seed_artist, "");

    // 1. Resolve anchor video ID (existing video_id, or fast YTM Songs lookup for seed song/artist).
    let mut seed_track: Option<Track> = library_pool
        .iter()
        .find(|t| {
            t.youtube_video_id.is_some()
                && primary_artist_norm(&t.artist) == seed_artist_norm
                && normalize_core_title(&t.title) == seed_title_core
        })
        .cloned();

    let seed_vid = if let Some(vid) = station
        .seed_video_id
        .as_deref()
        .filter(|v| is_valid_video_id(v))
    {
        vid.to_string()
    } else if let Some(vid) = seed_track
        .as_ref()
        .and_then(|t| t.youtube_video_id.clone())
        .filter(|v| is_valid_video_id(v))
    {
        vid
    } else {
        let query = if station
            .seed_title
            .eq_ignore_ascii_case(&station.seed_artist)
            || station.seed_title.trim().is_empty()
        {
            station.seed_artist.clone()
        } else {
            format!("{} {}", station.seed_artist, station.seed_title)
        };
        let search_body = json!({
            "query": query,
            "params": "EgWKAQIIAWoMEAMQBBAJEAoQBRAV",
            "context": web_remix_context_for_locale(session, seed_locale),
        });
        let root = post_ytm_json("search", &search_body, session)?;
        let mut hits = Vec::new();
        let mut seen = HashSet::new();
        collect_music_items(&root, &station.title, 8, &mut seen, &mut hits);
        let picked = hits
            .into_iter()
            .find(|t| {
                t.youtube_video_id.is_some()
                    && !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
            })
            .ok_or_else(|| {
                ProviderError::Metadata(format!(
                    "Could not resolve seed song for {}",
                    station.title
                ))
            })?;
        let vid = picked.youtube_video_id.clone().unwrap_or_default();
        seed_track = Some(picked);
        vid
    };

    // 2. Primary RDAMVM collaborative co-listening neighborhood
    let mut raw_candidates: Vec<Track> = Vec::new();
    if let Ok(hop1) = fetch_radio_up_next_for_track(
        session,
        &seed_vid,
        &station.seed_title,
        &station.seed_artist,
        "",
        26,
        false,
    ) {
        raw_candidates.extend(hop1);
    }

    // 3. Second-hop expansion from 2 distinct companion artists (yields ~45-65 collaborative candidates)
    let hop2_seeds: Vec<Track> = {
        let mut picked = Vec::new();
        let mut seen_a = HashSet::new();
        seen_a.insert(seed_artist_norm.clone());
        for t in &raw_candidates {
            let ak = primary_artist_norm(&t.artist);
            if !ak.is_empty() && t.youtube_video_id.is_some() && seen_a.insert(ak) {
                picked.push(t.clone());
                if picked.len() >= 2 {
                    break;
                }
            }
        }
        picked
    };
    for h in &hop2_seeds {
        if let Some(hvid) = h.youtube_video_id.as_deref()
            && let Ok(hop2) = fetch_radio_up_next_inner(
                session, hvid, &h.title, &h.artist, &h.album, 18, false, false,
            )
        {
            raw_candidates.extend(hop2);
        }
    }

    // 4. Seed-artist anchor songs (Spotify Radio includes ~3-4 hits by the seed artist spaced through the 50 songs)
    let mut seed_artist_hits: Vec<Track> = Vec::new();
    if let Some(st) = seed_track {
        seed_artist_hits.push(st);
    }
    for t in library_pool {
        if seed_artist_hits.len() >= 4 {
            break;
        }
        if primary_artist_norm(&t.artist) == seed_artist_norm
            && !is_low_quality_radio_candidate(&t.title, &t.artist, "", t.duration_ms)
            && !seed_artist_hits
                .iter()
                .any(|x| normalize_core_title(&x.title) == normalize_core_title(&t.title))
        {
            seed_artist_hits.push(t.clone());
        }
    }

    // 5. Merge + deduplicate + enforce artist caps (seed <= 4, companion <= 2) + locale coherence
    let mut curated: Vec<Track> = Vec::new();
    let mut seen_ids: HashSet<String> = HashSet::new();
    let mut seen_titles: HashSet<String> = HashSet::new();
    let mut artist_counts: HashMap<String, usize> = HashMap::new();

    for t in seed_artist_hits.into_iter().chain(raw_candidates) {
        if curated.len() >= 45 {
            break;
        }
        if is_low_quality_radio_candidate(&t.title, &t.artist, &station.seed_title, t.duration_ms) {
            continue;
        }
        let cand_locale = detect_track_locale(&t.title, &t.artist, &t.album);
        if seed_locale == MusicLocale::GlobalEn && cand_locale == MusicLocale::Indonesian {
            continue;
        }
        let title_key = normalize_core_title(&t.title);
        if title_key.is_empty() || !seen_titles.insert(title_key) {
            continue;
        }
        let dedup_id = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
        if !seen_ids.insert(dedup_id) {
            continue;
        }
        let ak = primary_artist_norm(&t.artist);
        let cap = if ak == seed_artist_norm { 4 } else { 2 };
        let cnt = artist_counts.entry(ak).or_insert(0);
        if *cnt >= cap {
            continue;
        }
        *cnt += 1;
        curated.push(t);
    }

    if curated.is_empty() {
        return Err(ProviderError::Metadata(format!(
            "No playable tracks found for {}",
            station.title
        )));
    }

    // 6. Sequence with zero back-to-back same artist (seed song locked at index 0)
    let sequenced = interleave_station_tracks(curated, 45);

    // 7. Compute authentic companion subtitle & 2 side-circle artworks from top companion artists
    let mut companion_names: Vec<String> = Vec::new();
    let mut side_arts: Vec<String> = Vec::new();
    for t in &sequenced {
        let ak = primary_artist_norm(&t.artist);
        if ak.is_empty() || ak == seed_artist_norm {
            continue;
        }
        let disp = primary_artist_display(&t.artist);
        if !companion_names
            .iter()
            .any(|c| c.eq_ignore_ascii_case(&disp))
        {
            companion_names.push(disp);
            if let Some(url) = t.thumbnail_url.as_ref()
                && Some(url) != station.center_art_url.as_ref()
                && !side_arts.contains(url)
            {
                side_arts.push(url.clone());
            }
        }
        if companion_names.len() >= 3 && side_arts.len() >= 2 {
            break;
        }
    }
    let subtitle = format_station_subtitle(&companion_names, &station.display_name);
    let left_art = side_arts
        .first()
        .cloned()
        .or_else(|| station.left_art_url.clone());
    let right_art = side_arts
        .get(1)
        .cloned()
        .or_else(|| station.right_art_url.clone());

    Ok(ExpandedStationTracks {
        tracks: sequenced,
        subtitle,
        left_art,
        right_art,
    })
}

/// Search YouTube Music returning both playable studio songs (with full Artist, Album & Duration)
/// and clickable Album / Artist / Playlist cards by querying Songs + General endpoints in parallel.
pub fn fetch_rich_search(
    session: &YtmSession,
    query: &str,
    limit: usize,
) -> ProviderResult<YtmRichSearch> {
    fetch_rich_search_for_locale(session, query, limit, MusicLocale::GlobalEn)
}

fn fetch_rich_search_for_locale(
    session: &YtmSession,
    query: &str,
    limit: usize,
    locale: MusicLocale,
) -> ProviderResult<YtmRichSearch> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(YtmRichSearch::default());
    }

    let ctx = web_remix_context_for_locale(session, locale);
    let songs_body = json!({
        "query": q,
        "params": "EgWKAQIIAWoMEAMQBBAJEAoQBRAV",
        "context": &ctx,
    });
    let general_body = json!({
        "query": q,
        "context": ctx,
    });

    let (songs_res, general_res) = std::thread::scope(|s| {
        let h_songs = s.spawn(|| post_ytm_json("search", &songs_body, session));
        let h_gen = s.spawn(|| post_ytm_json("search", &general_body, session));
        (
            h_songs.join().unwrap_or_else(|_| {
                Err(ProviderError::Http(
                    "YouTube Music songs search worker panicked".to_string(),
                ))
            }),
            h_gen.join().unwrap_or_else(|_| {
                Err(ProviderError::Http(
                    "YouTube Music general search worker panicked".to_string(),
                ))
            }),
        )
    });

    let (songs_opt, gen_opt) = match (songs_res, general_res) {
        (Err(_), Err(err)) => return Err(err),
        (s, g) => (s.ok(), g.ok()),
    };

    let cap = limit.max(1);
    let mut tracks = Vec::new();
    let mut seen_vids = HashSet::new();
    let mut cards = Vec::new();
    let mut seen_cards = HashSet::new();

    // 1. Official Songs results first (always carry verified Artist, Album, and exact Duration)
    if let Some(ref songs_root) = songs_opt {
        collect_music_items(songs_root, "Single", cap, &mut seen_vids, &mut tracks);
    }

    // 2. General search provides Album/Artist/Playlist cards plus supplementary official videos
    if let Some(ref gen_root) = gen_opt {
        collect_search_cards(gen_root, 18, &mut seen_cards, &mut cards);
        if tracks.len() < cap {
            collect_music_items(gen_root, "YouTube Music", cap, &mut seen_vids, &mut tracks);
        }
    }

    Ok(YtmRichSearch { tracks, cards })
}

fn genre_browse_query_pool(genre: &str) -> &'static [&'static str] {
    match genre.trim().to_ascii_lowercase().as_str() {
        "pop" => &[
            "pop hits",
            "synth pop essentials",
            "dream pop",
            "modern pop",
            "dance pop",
        ],
        "indie" => &[
            "indie chill",
            "indie pop",
            "bedroom pop",
            "indie alternative",
            "dreamy indie",
        ],
        "rock" => &[
            "alternative rock",
            "modern rock",
            "indie rock",
            "classic rock anthems",
            "post punk revival",
        ],
        "hip hop" => &[
            "hip hop beats",
            "melodic rap",
            "modern hip hop",
            "chill rap",
            "boom bap hip hop",
        ],
        "acoustic" => &[
            "acoustic coffeehouse",
            "acoustic indie stripped",
            "singer songwriter acoustic",
            "warm acoustic guitar vocals",
            "unplugged acoustic",
        ],
        "jazz" => &[
            "late night jazz",
            "modern nu jazz",
            "tokyo jazz cafe",
            "smooth chill jazz",
            "acoustic jazz quartet",
        ],
        "k-pop" => &[
            "k-pop",
            "korean pop",
            "k-pop dance",
            "k-pop r&b",
            "k-pop ballad",
        ],
        "chill" => &[
            "chill lofi beats",
            "late night chill",
            "ambient chill electronic",
            "downtempo chillout",
            "sunset chill indie",
        ],
        "focus" => &[
            "deep focus instrumental",
            "ambient study music",
            "minimal piano focus",
            "calm concentration instrumental",
            "electronic focus",
        ],
        "workout" => &[
            "workout energy",
            "gym hype phonk electronic",
            "running upbeat cardio",
            "high energy pop rock workout",
            "beast mode training",
        ],
        "r&b" => &[
            "r&b soul",
            "modern alternative r&b",
            "late night r&b slow jams",
            "neo soul essentials",
            "smooth r&b",
        ],
        "sleep" => &[
            "ambient sleep soundscapes",
            "peaceful piano sleep",
            "soft atmospheric sleep",
            "deep rain ambient sleep",
            "calm dreamscape instrumental",
        ],
        _ => &["top hits", "essentials"],
    }
}

pub fn match_genre_category_title(genre: &str, category_title: &str) -> bool {
    let g = genre.trim().to_ascii_lowercase();
    let c = category_title.trim().to_ascii_lowercase();
    if g.is_empty() || c.is_empty() {
        return false;
    }
    if g == c {
        return true;
    }
    match g.as_str() {
        "indie" => c == "indie & alternative" || c == "indie",
        "hip hop" => c == "hip-hop" || c == "hip hop" || c == "rap & hip-hop",
        "acoustic" => c == "folk & acoustic" || c == "acoustic",
        "k-pop" => c == "k-pop" || c == "kpop" || c == "korean pop",
        "r&b" => c == "r&b & soul" || c == "r&b",
        "chill" => c == "chill" || c == "feel good",
        _ => false,
    }
}

fn cached_mood_genre_categories(session: &YtmSession) -> Option<Vec<YtmGenreCategory>> {
    {
        let cell = CACHED_MOODS_AND_GENRES.get_or_init(|| Mutex::new(None));
        let guard = cell.lock().unwrap_or_else(|p| p.into_inner());
        if let Some((ts, cats)) = guard.as_ref()
            && ts.elapsed() < Duration::from_secs(1800)
            && !cats.is_empty()
        {
            return Some(cats.clone());
        }
    }
    let body = json!({
        "browseId": "FEmusic_moods_and_genres",
        "context": web_remix_context(session),
    });
    let root = post_ytm_json_fast("browse", &body, session).ok()?;
    let mut cats = Vec::new();
    collect_mood_genre_categories(&root, &mut cats);
    if !cats.is_empty() {
        let cell = CACHED_MOODS_AND_GENRES.get_or_init(|| Mutex::new(None));
        let mut guard = cell.lock().unwrap_or_else(|p| p.into_inner());
        *guard = Some((Instant::now(), cats.clone()));
    }
    Some(cats).filter(|v| !v.is_empty())
}

fn fetch_genre_category_browse(
    session: &YtmSession,
    genre: &str,
    epoch: usize,
) -> Option<YtmRichSearch> {
    let cats = cached_mood_genre_categories(session)?;
    let cat = cats
        .into_iter()
        .find(|c| match_genre_category_title(genre, &c.title))?;
    let locale = if genre.trim().eq_ignore_ascii_case("k-pop") {
        MusicLocale::Korean
    } else {
        MusicLocale::GlobalEn
    };
    let cat_body = json!({
        "browseId": "FEmusic_moods_and_genres_category",
        "params": cat.params,
        "context": web_remix_context_for_locale(session, locale),
    });
    let cat_root = post_ytm_json_fast("browse", &cat_body, session).ok()?;
    let mut cards = Vec::new();
    let mut seen_cards = HashSet::new();
    collect_search_cards(&cat_root, 24, &mut seen_cards, &mut cards);

    let mut tracks = Vec::new();
    let mut seen_vids = HashSet::new();
    collect_music_items(&cat_root, genre, 32, &mut seen_vids, &mut tracks);

    let container_bids: Vec<String> = cards
        .iter()
        .filter(|c| matches!(c.kind, YtmCardKind::Playlist | YtmCardKind::Album))
        .map(|c| c.browse_id.clone().unwrap_or_else(|| c.id.clone()))
        .collect();
    if !container_bids.is_empty() {
        let len = container_bids.len();
        let b0 = &container_bids[epoch % len];
        let b1 = (len > 1).then(|| &container_bids[(epoch + 1) % len]);
        let (d0, d1) = std::thread::scope(|s| {
            let h0 = s.spawn(|| fetch_browse_detail(session, b0).ok());
            let h1 = s.spawn(|| b1.and_then(|bid| fetch_browse_detail(session, bid).ok()));
            (h0.join().ok().flatten(), h1.join().ok().flatten())
        });
        for det in [d0, d1].into_iter().flatten() {
            for mut t in det.tracks {
                let vid_ok = t
                    .youtube_video_id
                    .as_deref()
                    .is_none_or(|vid| seen_vids.insert(vid.to_string()));
                if vid_ok {
                    if t.thumbnail_url.is_none() {
                        t.thumbnail_url = det.thumbnail_url.clone();
                    }
                    tracks.push(t);
                }
            }
        }
    }

    if tracks.is_empty() && cards.is_empty() {
        None
    } else {
        Some(YtmRichSearch { tracks, cards })
    }
}

pub fn is_genre_track_acceptable(track: &Track, genre: &str, from_official_category: bool) -> bool {
    if is_low_quality_genre_candidate(&track.title, &track.artist, track.duration_ms, genre) {
        return false;
    }
    let g = genre.trim();
    if !from_official_category
        && (g.eq_ignore_ascii_case("k-pop") || g.eq_ignore_ascii_case("korean pop"))
    {
        return detect_track_locale(&track.title, &track.artist, &track.album)
            == MusicLocale::Korean
            || contains_ascii_icase(&track.title, b"k-pop")
            || contains_ascii_icase(&track.title, b"kpop")
            || contains_ascii_icase(&track.album, b"k-pop")
            || contains_ascii_icase(&track.album, b"kpop");
    }
    true
}

/// Curated multi-source genre browser for Search "Browse all" tiles:
/// uses InnerTube `FEmusic_moods_and_genres` -> `FEmusic_moods_and_genres_category` playlists first,
/// supplements with clean genre queries + 1 RDAMVM radio hop only when needed, applies genre-aware
/// filters + locale coherence, and keeps official curated category playlists in top ranking tier.
pub fn fetch_rich_genre_browse(
    session: &YtmSession,
    genre: &str,
    epoch: usize,
    _taste: &YtmHomeTasteProfile,
    excluded_track_ids: &HashSet<String>,
) -> ProviderResult<YtmRichSearch> {
    let trimmed = genre.trim();
    if trimmed.is_empty() {
        return Ok(YtmRichSearch::default());
    }
    let profile = genre_filter_profile(trimmed);
    let genre_locale =
        if trimmed.eq_ignore_ascii_case("k-pop") || trimmed.eq_ignore_ascii_case("korean pop") {
            MusicLocale::Korean
        } else {
            MusicLocale::GlobalEn
        };
    let category_opt = fetch_genre_category_browse(session, trimmed, epoch);
    let cat_clean_count = category_opt
        .iter()
        .flat_map(|c| c.tracks.iter())
        .filter(|t| is_genre_track_acceptable(t, trimmed, true))
        .count();

    let (primary, secondary_opt) = if cat_clean_count >= 32 {
        (YtmRichSearch::default(), None)
    } else {
        let pool = genre_browse_query_pool(trimmed);
        let q_primary = if pool.is_empty() {
            trimmed.to_string()
        } else {
            pool[epoch % pool.len()].to_string()
        };
        let q_secondary = if pool.len() > 1 {
            let mut s_idx = (epoch.saturating_mul(2) + 1) % pool.len();
            if s_idx == epoch % pool.len() {
                s_idx = (s_idx + 1) % pool.len();
            }
            pool[s_idx].to_string()
        } else {
            format!("{trimmed} essentials")
        };

        let (primary_res, sec_opt) = std::thread::scope(|s| {
            let h_pri =
                s.spawn(|| fetch_rich_search_for_locale(session, &q_primary, 28, genre_locale));
            let h_sec = s.spawn(|| {
                fetch_home_discovery_search_for_locale(session, &q_secondary, 24, genre_locale)
            });
            (
                h_pri.join().unwrap_or_else(|_| {
                    Err(ProviderError::Http(
                        "YouTube Music genre primary worker panicked".to_string(),
                    ))
                }),
                h_sec.join().ok().flatten(),
            )
        });

        let pri = match (category_opt.as_ref(), primary_res) {
            (_, Ok(pri)) => pri,
            (Some(_), Err(_)) => YtmRichSearch::default(),
            (None, Err(err)) => return Err(err),
        };
        (pri, sec_opt)
    };

    // Expand one unseen clean song into RDAMVM radio only when curated + search tracks are thin.
    let pre_radio_clean_count = cat_clean_count
        + primary
            .tracks
            .iter()
            .chain(secondary_opt.iter().flat_map(|s| s.tracks.iter()))
            .filter(|t| is_genre_track_acceptable(t, trimmed, false))
            .count();

    let mut radio_candidates: Vec<&Track> = category_opt
        .iter()
        .flat_map(|c| c.tracks.iter())
        .filter(|t| {
            t.youtube_video_id.as_deref().is_some_and(is_valid_video_id)
                && is_genre_track_acceptable(t, trimmed, true)
        })
        .chain(
            primary
                .tracks
                .iter()
                .chain(secondary_opt.iter().flat_map(|s| s.tracks.iter()))
                .filter(|t| {
                    t.youtube_video_id.as_deref().is_some_and(is_valid_video_id)
                        && is_genre_track_acceptable(t, trimmed, false)
                }),
        )
        .collect();
    radio_candidates.sort_by_key(|t| is_track_excluded(t, excluded_track_ids));

    let radio_tracks = if pre_radio_clean_count < 32 && !radio_candidates.is_empty() {
        let seed_pool_len = radio_candidates.len().min(6);
        let seed = radio_candidates[epoch % seed_pool_len];
        seed.youtube_video_id
            .as_deref()
            .and_then(|vid| {
                fetch_radio_up_next_for_profile(
                    session,
                    vid,
                    &seed.title,
                    &seed.artist,
                    &seed.album,
                    26,
                    true,
                    false,
                    profile,
                )
                .ok()
            })
            .unwrap_or_default()
    } else {
        Vec::new()
    };

    struct RankedGenreTrack {
        track: Track,
        score: i32,
        excluded: bool,
    }
    let mut by_key: HashMap<String, RankedGenreTrack> = HashMap::with_capacity(64);
    let mut ingest = |tracks: &[Track], source_bonus: i32, from_official: bool| {
        for (idx, t) in tracks.iter().enumerate() {
            if !is_genre_track_acceptable(t, trimmed, from_official) {
                continue;
            }
            let key = t.youtube_video_id.clone().unwrap_or_else(|| t.id.clone());
            let excluded = is_track_excluded(t, excluded_track_ids);
            let pos = 28_i32.saturating_sub((idx as i32) * 2).max(2);
            let item_score = pos + source_bonus + fastrand::i32(-4..=6);
            by_key
                .entry(key)
                .and_modify(|e| e.score += 10)
                .or_insert_with(|| RankedGenreTrack {
                    track: t.clone(),
                    score: item_score,
                    excluded,
                });
        }
    };

    if let Some(cat) = &category_opt {
        ingest(&cat.tracks, 36, true);
    }
    ingest(&primary.tracks, 10, false);
    if let Some(sec) = &secondary_opt {
        ingest(&sec.tracks, 8, false);
    }
    ingest(&radio_tracks, 6, false);

    let mut ranked: Vec<RankedGenreTrack> = by_key.into_values().collect();
    ranked.sort_by(|a, b| {
        a.excluded
            .cmp(&b.excluded)
            .then_with(|| b.score.cmp(&a.score))
    });

    let mut tracks = Vec::with_capacity(44);
    let mut artist_counts: HashMap<String, usize> = HashMap::new();
    for item in ranked {
        let an = primary_artist_norm(&item.track.artist);
        let cnt = artist_counts.entry(an).or_insert(0);
        if *cnt >= 2 {
            continue;
        }
        *cnt += 1;
        tracks.push(item.track);
        if tracks.len() >= 44 {
            break;
        }
    }

    let mut cards: Vec<YtmShelfCard> = Vec::with_capacity(24);
    let mut seen_cards: HashSet<String> = HashSet::new();
    for c in category_opt
        .iter()
        .flat_map(|cat| cat.cards.iter())
        .chain(secondary_opt.iter().flat_map(|s| s.cards.iter()))
        .chain(primary.cards.iter())
    {
        if seen_cards.insert(c.id.clone()) {
            cards.push(c.clone());
            if cards.len() >= 24 {
                break;
            }
        }
    }
    if cards.len() > 2 && epoch > 0 {
        let rot = epoch % cards.len();
        cards.rotate_left(rot);
    }

    Ok(YtmRichSearch { tracks, cards })
}

/// Search the entire YouTube Music catalog in real time with ZERO API key and ZERO login.
pub fn search_music(session: &YtmSession, query: &str, limit: usize) -> ProviderResult<Vec<Track>> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let body = json!({
        "query": q,
        "params": "EgWKAQIIAWoMEAMQBBAJEAoQBRAV",
        "context": web_remix_context(session),
    });
    let root = post_ytm_json("search", &body, session)?;
    let mut tracks = Vec::new();
    let mut seen = HashSet::new();
    collect_music_items(&root, "YouTube Music", limit.max(1), &mut seen, &mut tracks);

    if tracks.is_empty() {
        let fallback_body = json!({
            "query": q,
            "context": web_remix_context(session),
        });
        if let Ok(fb_root) = post_ytm_json("search", &fallback_body, session) {
            collect_music_items(
                &fb_root,
                "YouTube Music",
                limit.max(1),
                &mut seen,
                &mut tracks,
            );
        }
    }
    Ok(tracks)
}

/// Search YouTube Music's Videos tab (`params = EgWKAQIQAWoMEAMQBBAJEAoQBRAV`) as a fallback for
/// official tracks that YouTube Music omits from the Songs tab in certain regions (e.g. geo-split
/// label releases where only the official audio/video lives under Videos).
fn search_music_videos(
    session: &YtmSession,
    query: &str,
    limit: usize,
) -> ProviderResult<Vec<Track>> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let body = json!({
        "query": q,
        "params": "EgWKAQIQAWoMEAMQBBAJEAoQBRAV",
        "context": web_remix_context(session),
    });
    let root = post_ytm_json("search", &body, session)?;
    let mut tracks = Vec::new();
    let mut seen = HashSet::new();
    collect_music_items(&root, "YouTube Music", limit.max(1), &mut seen, &mut tracks);
    Ok(tracks)
}

fn search_music_unfiltered(
    session: &YtmSession,
    query: &str,
    limit: usize,
) -> ProviderResult<Vec<Track>> {
    let q = query.trim();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let body = json!({
        "query": q,
        "context": web_remix_context(session),
    });
    let root = post_ytm_json("search", &body, session)?;
    let mut tracks = Vec::new();
    let mut seen = HashSet::new();
    collect_music_items(&root, "YouTube Music", limit.max(1), &mut seen, &mut tracks);
    Ok(tracks)
}

/// Normalize title/artist strings for deterministic cross-platform track matching.
fn normalize_match_text(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut prev_space = true;
    for ch in raw.chars() {
        if ch.is_alphanumeric() {
            for lc in ch.to_lowercase() {
                out.push(lc);
            }
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}

/// Strip parenthetical/bracketed `(feat. ...)` or `[feat. ...]` segments for core-title matching.
fn strip_feat_segments(raw: &str) -> String {
    let lower = raw.to_ascii_lowercase();
    let mut base = raw;
    for marker in [" (feat.", " [feat.", " (ft.", " [ft.", " feat. ", " ft. "] {
        if let Some(pos) = lower.find(marker) {
            base = &raw[..pos];
            break;
        }
    }
    normalize_match_text(base)
}

/// Strip parenthetical/bracketed cast or role annotations from artist names, e.g.
/// `"3年E組うた担(渚&茅野&業&磯貝&前原)"` -> `"3年E組うた担"`.
fn strip_artist_parentheticals(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut depth: usize = 0;
    for ch in raw.chars() {
        match ch {
            '(' | '（' | '[' | '【' => depth += 1,
            ')' | '）' | ']' | '】' => depth = depth.saturating_sub(1),
            _ if depth == 0 => out.push(ch),
            _ => {}
        }
    }
    let trimmed = out.trim();
    if trimmed.is_empty() {
        raw.trim().to_string()
    } else {
        trimmed.to_string()
    }
}

fn compact_match_text(norm: &str) -> String {
    norm.chars().filter(|c| !c.is_whitespace()).collect()
}

fn has_non_ascii_script(s: &str) -> bool {
    !s.is_ascii()
}

const HARD_VARIANT_TAGS: &[&str] = &[
    "remix",
    "live",
    "acoustic",
    "karaoke",
    "instrumental",
    "cover",
    "sped up",
    "speed up",
    "slowed",
    "reverb",
    "nightcore",
    "daycore",
    "8d",
    "16d",
    "extended",
    "mashup",
    "tribute",
    "parody",
    "lofi",
    "lo fi",
    "orchestral",
    "piano",
    "violin",
    "violino",
    "guitar cover",
    "clean",
    "censored",
    "vip",
    "bootleg",
    "demo",
    "unplugged",
    "concert",
    "tour",
    "performance",
    "tiktok",
    "edit audio",
    "male version",
    "female version",
    "unreleased",
    "traducida",
    "traducido",
    "espanol",
    "subtitulada",
    "sub espanol",
    "sub indo",
    "sounds like",
    "bbc",
    "radio 1",
    "live lounge",
    "tiny desk",
    "colors show",
    "session",
    "sessions",
    "clean version",
    "radio edit",
];

const SOFT_VIDEO_TAGS: &[&str] = &["music video", "official video", "lyric video", "lyrics"];

fn contains_word_phrase(haystack: &str, phrase: &str) -> bool {
    if haystack.is_empty() || phrase.is_empty() {
        return false;
    }
    let padded_h = format!(" {haystack} ");
    let padded_p = format!(" {phrase} ");
    padded_h.contains(&padded_p)
}

fn select_best_matching_video_id_scored(
    candidates: &[Track],
    target_artist: &str,
    target_title: &str,
    target_duration_ms: u64,
) -> Option<(i32, String)> {
    let norm_t = normalize_match_text(target_title);
    let core_t = strip_feat_segments(target_title);
    let compact_t = compact_match_text(&core_t);
    let title_non_ascii = has_non_ascii_script(&norm_t);
    let mut title_tokens: Vec<&str> = core_t
        .split_whitespace()
        .filter(|w| w.len() >= 2 && *w != "the" && *w != "and")
        .collect();
    if title_tokens.is_empty() {
        title_tokens = core_t.split_whitespace().collect();
    }
    let clean_artist_raw = strip_artist_parentheticals(target_artist);
    let norm_a = normalize_match_text(&clean_artist_raw);
    let primary_a = clean_artist_raw
        .split([',', '&', '×', ';', '、'])
        .next()
        .map(normalize_match_text)
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| norm_a.clone());
    let compact_primary_a = compact_match_text(&primary_a);
    let artist_non_ascii = has_non_ascii_script(&primary_a);
    let mut artist_tokens: Vec<&str> = primary_a
        .split_whitespace()
        .filter(|w| w.len() >= 2 && *w != "the" && *w != "and" && *w != "feat" && *w != "ft")
        .collect();
    if artist_tokens.is_empty() {
        artist_tokens = norm_a
            .split_whitespace()
            .filter(|w| w.len() >= 2 && *w != "the" && *w != "and" && *w != "feat" && *w != "ft")
            .collect();
    }

    let mut best: Option<(i32, String)> = None;
    for (rank, cand) in candidates.iter().enumerate() {
        let Some(vid) = cand
            .youtube_video_id
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty())
        else {
            continue;
        };
        // Reject massive compilations / 1-hour loops when target is a normal song
        if target_duration_ms > 15_000
            && cand.duration_ms > target_duration_ms.saturating_mul(2).saturating_add(60_000)
        {
            continue;
        }

        let c_title = normalize_match_text(&cand.title);
        let c_core = strip_feat_segments(&cand.title);
        let c_compact_core = compact_match_text(&c_core);
        let c_artist = normalize_match_text(&strip_artist_parentheticals(&cand.artist));
        let c_compact_artist = compact_match_text(&c_artist);
        let c_album = normalize_match_text(&cand.album);
        let c_meta = format!("{c_title} {c_album}");

        let mut score: i32 = (candidates.len().saturating_sub(rank) as i32).min(12) * 2;

        // 1. Strict Title fidelity gate: NEVER pick a completely different song title
        let mut strong_title_match = false;
        if !norm_t.is_empty() {
            let mut title_matched = false;
            if c_title == norm_t {
                score += 110;
                title_matched = true;
                strong_title_match = true;
            } else if !core_t.is_empty() && !c_core.is_empty() && c_core == core_t {
                score += 95;
                title_matched = true;
                strong_title_match = true;
            } else if (title_non_ascii || has_non_ascii_script(&c_title))
                && !compact_t.is_empty()
                && !c_compact_core.is_empty()
                && (c_compact_core == compact_t
                    || (compact_t.chars().count() >= 4
                        && (c_compact_core.contains(&compact_t)
                            || (c_compact_core.chars().count() >= 4
                                && compact_t.contains(&c_compact_core)))))
            {
                score += if c_compact_core == compact_t { 96 } else { 64 };
                title_matched = true;
                strong_title_match = true;
            } else if !core_t.is_empty()
                && !c_core.is_empty()
                && (contains_word_phrase(&c_title, &core_t)
                    || (c_core.len() >= 3 && contains_word_phrase(&core_t, &c_core)))
            {
                score += 58;
                title_matched = true;
                strong_title_match = true;
            } else if !title_tokens.is_empty() {
                let matched_t = title_tokens
                    .iter()
                    .filter(|tok| contains_word_phrase(&c_title, tok))
                    .count();
                if matched_t * 100 >= title_tokens.len() * 65 {
                    score += if matched_t == title_tokens.len() {
                        48
                    } else {
                        24
                    };
                    title_matched = true;
                    strong_title_match = matched_t == title_tokens.len();
                }
            }
            if !title_matched {
                continue;
            }
        }

        // 2. Strict Artist fidelity gate (heavily favors official Artist/Topic channels over 3rd-party lyric uploaders)
        if !primary_a.is_empty() {
            let mut artist_matched = false;
            if !c_artist.is_empty()
                && (c_artist == primary_a
                    || contains_word_phrase(&c_artist, &primary_a)
                    || (c_artist.len() >= 3 && contains_word_phrase(&primary_a, &c_artist))
                    || ((artist_non_ascii || has_non_ascii_script(&c_artist))
                        && compact_primary_a.chars().count() >= 2
                        && c_compact_artist.chars().count() >= 2
                        && (c_compact_artist.contains(&compact_primary_a)
                            || compact_primary_a.contains(&c_compact_artist))))
            {
                score += 95;
                artist_matched = true;
            } else if !c_artist.is_empty() && !artist_tokens.is_empty() {
                let matched = artist_tokens
                    .iter()
                    .filter(|tok| contains_word_phrase(&c_artist, tok))
                    .count();
                if matched > 0 {
                    score += (matched as i32 * 34).min(72);
                    artist_matched = true;
                }
            }
            if !artist_matched
                && (contains_word_phrase(&c_title, &primary_a)
                    || (artist_non_ascii
                        && compact_primary_a.chars().count() >= 2
                        && compact_match_text(&c_title).contains(&compact_primary_a))
                    || (!artist_tokens.is_empty()
                        && artist_tokens
                            .iter()
                            .all(|tok| contains_word_phrase(&c_title, tok))))
            {
                score += 22;
                artist_matched = true;
            }
            // Cross-script bridge (e.g. Spotify Japanese/Korean artist vs YTM hl=en romanized/label artist):
            // ONLY allow when title is a strong/exact match, duration matches closely, and no hard variant mismatch exists.
            if !artist_matched && (artist_non_ascii || title_non_ascii) && strong_title_match {
                let dur_close = target_duration_ms <= 15_000
                    || cand.duration_ms <= 15_000
                    || target_duration_ms.abs_diff(cand.duration_ms) <= 18_000;
                let has_unwanted_variant = HARD_VARIANT_TAGS.iter().any(|tag| {
                    !contains_word_phrase(&norm_t, tag) && contains_word_phrase(&c_meta, tag)
                });
                if dur_close && !has_unwanted_variant {
                    score += 28;
                    artist_matched = true;
                }
            }
            if !artist_matched {
                continue;
            }
        }

        // Penalize unexpected crossover/mashup titles like "Artist A x Artist B - Song" when target is not a crossover.
        if contains_word_phrase(&c_title, "x") && !contains_word_phrase(&norm_t, "x") {
            score -= 110;
        }

        // 3. Variant / remix / live / cover / slowed / sped-up guard
        for tag in HARD_VARIANT_TAGS {
            let wanted = contains_word_phrase(&norm_t, tag);
            let present = contains_word_phrase(&c_meta, tag);
            match (wanted, present) {
                (false, true) => score -= 130,
                (true, true) => score += 45,
                (true, false) => score -= 45,
                (false, false) => {}
            }
        }
        for tag in SOFT_VIDEO_TAGS {
            let wanted = contains_word_phrase(&norm_t, tag);
            let present = contains_word_phrase(&c_meta, tag);
            match (wanted, present) {
                (false, true) => score -= 42,
                (true, true) => score += 30,
                (true, false) => score -= 20,
                (false, false) => {}
            }
        }

        // 4. Studio duration proximity (strongest differentiator between studio master vs MV/remix/live)
        if target_duration_ms > 15_000 && cand.duration_ms > 15_000 {
            let diff = target_duration_ms.abs_diff(cand.duration_ms);
            if diff <= 3_000 {
                score += 75;
            } else if diff <= 8_000 {
                score += 48;
            } else if diff <= 15_000 {
                score += 18;
            } else if diff > 50_000 {
                score -= 105;
            } else if diff > 25_000 {
                score -= 55;
            }
        }

        if best.as_ref().is_none_or(|(best_s, _)| score > *best_s) {
            best = Some((score, vid.to_string()));
        }
    }
    best
}

/// Deterministically rank YouTube Music song candidates against `(artist, title, duration_ms)` so
/// Desktop and Android consistently pick the original studio track instead of a remix/live/cover/MV
/// and NEVER fall back to an unrelated track by the same artist.
#[must_use]
pub fn select_best_matching_video_id(
    candidates: &[Track],
    target_artist: &str,
    target_title: &str,
    target_duration_ms: u64,
) -> Option<String> {
    select_best_matching_video_id_scored(
        candidates,
        target_artist,
        target_title,
        target_duration_ms,
    )
    .map(|(_, vid)| vid)
}

/// Returns `true` when a YouTube Music stream-resolution error indicates a dead, deleted,
/// private, region-locked, or unplayable `videoId` that should trigger automatic alternate lookup.
#[must_use]
pub fn is_unplayable_stream_error(msg: &str) -> bool {
    let lower = msg.to_ascii_lowercase();
    lower.contains("unplayable")
        || lower.contains("not available")
        || lower.contains("video unavailable")
        || lower.contains("login_required")
        || lower.contains("private video")
        || lower.contains("age-restricted")
        || lower.contains("sign in to confirm")
}

#[must_use]
fn select_best_matching_video_id_excluding(
    candidates: &[Track],
    target_artist: &str,
    target_title: &str,
    target_duration_ms: u64,
    excluded_video_id: Option<&str>,
) -> Option<(i32, String)> {
    let excl = excluded_video_id.map(str::trim).filter(|s| !s.is_empty());
    if excl.is_none() {
        return select_best_matching_video_id_scored(
            candidates,
            target_artist,
            target_title,
            target_duration_ms,
        );
    }
    let filtered: Vec<Track> = candidates
        .iter()
        .filter(|t| {
            let vid = t
                .youtube_video_id
                .as_deref()
                .or_else(|| t.id.strip_prefix("yt:video:"));
            vid != excl
        })
        .cloned()
        .collect();
    select_best_matching_video_id_scored(&filtered, target_artist, target_title, target_duration_ms)
}

fn resolve_best_video_id_inner(
    session: &YtmSession,
    artist: &str,
    title: &str,
    target_duration_ms: u64,
    excluded_video_id: Option<&str>,
) -> ProviderResult<Option<String>> {
    let clean_artist = strip_artist_parentheticals(artist);
    let query = format!("{clean_artist} {title}").trim().to_string();
    let song_hits = search_music(session, &query, 12)?;
    let song_best = select_best_matching_video_id_excluding(
        &song_hits,
        artist,
        title,
        target_duration_ms,
        excluded_video_id,
    );
    // Clean Songs-tab studio match (title + artist matched with no hard-variant penalty) -> immediate return.
    if let Some((score, vid)) = &song_best
        && *score >= 130
    {
        return Ok(Some(vid.clone()));
    }

    // Stage 2: Regional Songs tab omitted the official track or only had remixes/covers -> check Videos tab.
    let video_best = search_music_videos(session, &query, 12)
        .ok()
        .and_then(|v_hits| {
            select_best_matching_video_id_excluding(
                &v_hits,
                artist,
                title,
                target_duration_ms,
                excluded_video_id,
            )
        });
    let combined = match (song_best, video_best) {
        (Some((s_score, s_vid)), Some((v_score, v_vid))) => {
            if s_score + 40 >= v_score {
                Some((s_score, s_vid))
            } else {
                Some((v_score, v_vid))
            }
        }
        (Some(s), None) => Some(s),
        (None, Some(v)) => Some(v),
        (None, None) => None,
    };
    if let Some((score, vid)) = &combined
        && *score >= 60
    {
        return Ok(Some(vid.clone()));
    }

    // Stage 3: Unfiltered YTM search using cleaned primary artist + core title
    let primary_a = clean_artist
        .split([',', '&', '×', ';', '、'])
        .next()
        .unwrap_or(&clean_artist)
        .trim();
    let core_t = strip_feat_segments(title);
    let alt_query = format!("{primary_a} {core_t}").trim().to_string();
    let unfilt_q = if !alt_query.is_empty() {
        &alt_query
    } else {
        &query
    };
    let unfilt_best = search_music_unfiltered(session, unfilt_q, 12)
        .ok()
        .and_then(|u_hits| {
            select_best_matching_video_id_excluding(
                &u_hits,
                artist,
                title,
                target_duration_ms,
                excluded_video_id,
            )
        });
    let stage3 = match (combined, unfilt_best) {
        (Some((a_s, a_v)), Some((b_s, b_v))) => {
            Some(if a_s >= b_s { (a_s, a_v) } else { (b_s, b_v) })
        }
        (Some(a), None) => Some(a),
        (None, Some(b)) => Some(b),
        (None, None) => None,
    };
    if let Some((_, vid)) = stage3 {
        return Ok(Some(vid));
    }

    // Stage 4: Non-Latin / anime / cross-script fallback using title-focused Songs + Unfiltered query
    // (protected by strict exact-title + close-duration + no-variant gate inside the scorer).
    if (has_non_ascii_script(artist) || has_non_ascii_script(title)) && !title.trim().is_empty() {
        let title_q = title.trim();
        let title_songs = search_music(session, title_q, 12).ok().and_then(|hits| {
            select_best_matching_video_id_excluding(
                &hits,
                artist,
                title,
                target_duration_ms,
                excluded_video_id,
            )
        });
        if let Some((_, vid)) = title_songs {
            return Ok(Some(vid));
        }
        let title_unfilt = search_music_unfiltered(session, title_q, 12)
            .ok()
            .and_then(|hits| {
                select_best_matching_video_id_excluding(
                    &hits,
                    artist,
                    title,
                    target_duration_ms,
                    excluded_video_id,
                )
            });
        if let Some((_, vid)) = title_unfilt {
            return Ok(Some(vid));
        }
    }
    Ok(None)
}

/// Find the best matching YouTube Music `videoId` for a Spotify/local metadata track using strict
/// title + artist fidelity, variant-guard, and studio duration scoring. Searches official Songs
/// first, then automatically falls back to YTM Videos & unfiltered search when the official track
/// is absent from the regional Songs tab.
pub fn resolve_best_video_id_for_track_with_duration(
    session: &YtmSession,
    artist: &str,
    title: &str,
    target_duration_ms: u64,
) -> ProviderResult<Option<String>> {
    resolve_best_video_id_inner(session, artist, title, target_duration_ms, None)
}

/// Find an alternate playable YouTube Music `videoId` for `(artist, title, duration)` when a cached
/// or stored `excluded_video_id` returns `UNPLAYABLE` / unavailable.
pub fn resolve_alternate_video_id_for_track(
    session: &YtmSession,
    artist: &str,
    title: &str,
    target_duration_ms: u64,
    excluded_video_id: &str,
) -> ProviderResult<Option<String>> {
    resolve_best_video_id_inner(
        session,
        artist,
        title,
        target_duration_ms,
        Some(excluded_video_id),
    )
}

/// Find the best matching YouTube Music `videoId` for a Spotify/local metadata track so it can stream immediately.
pub fn resolve_best_video_id_for_track(
    session: &YtmSession,
    artist: &str,
    title: &str,
) -> ProviderResult<Option<String>> {
    resolve_best_video_id_for_track_with_duration(session, artist, title, 0)
}

/// Fetch signed-in Google account name, Liked Songs, Playlists, and personalized Home feed.
pub fn fetch_account_library(session: &YtmSession) -> ProviderResult<YtmAccountLibrary> {
    if !session.is_signed_in() {
        return Err(ProviderError::Metadata(
            "Not signed in to Google / YouTube Music".to_string(),
        ));
    }

    let menu_body = json!({ "context": web_remix_context(session) });
    let menu_root = post_ytm_json("account/account_menu", &menu_body, session)?;
    let visitor_data = extract_visitor_data(&menu_root, &session.visitor_data);
    let display_name =
        find_account_name(&menu_root).unwrap_or_else(|| "Google Account".to_string());
    let account_id = find_youtube_account_id(&menu_root).unwrap_or_default();

    let mut auth_sess = session.clone();
    auth_sess.visitor_data = visitor_data.clone();

    // 1. Liked Songs (VLLM / FEmusic_liked_videos)
    const LIKED_TRACK_CAP: usize = 100;
    const PLAYLIST_CAP: usize = 50;
    let mut liked_tracks = Vec::new();
    let mut seen_liked = HashSet::new();
    let mut liked_fetched_ok = false;
    let mut liked_had_err = false;
    for liked_browse_id in ["VLLM", "FEmusic_liked_videos"] {
        let b = json!({
            "browseId": liked_browse_id,
            "context": web_remix_context(&auth_sess),
        });
        match post_ytm_json("browse", &b, &auth_sess) {
            Ok(r) => {
                liked_fetched_ok = true;
                collect_music_items(
                    &r,
                    "Liked Music",
                    LIKED_TRACK_CAP,
                    &mut seen_liked,
                    &mut liked_tracks,
                );
                if !liked_tracks.is_empty() {
                    break;
                }
            }
            Err(_) => {
                liked_had_err = true;
            }
        }
    }
    for t in &mut liked_tracks {
        t.liked = true;
    }
    let liked_complete = liked_fetched_ok
        && (!liked_tracks.is_empty() || !liked_had_err)
        && liked_tracks.len() < LIKED_TRACK_CAP;

    // 2. User Playlists (FEmusic_liked_playlists)
    let mut playlists = Vec::new();
    let mut playlist_list_ok = false;
    let mut all_playlists_fetched = true;
    let mut discovered_len = 0usize;
    let pl_body = json!({
        "browseId": "FEmusic_liked_playlists",
        "context": web_remix_context(&auth_sess),
    });
    if let Ok(pl_root) = post_ytm_json("browse", &pl_body, &auth_sess) {
        playlist_list_ok = true;
        let mut discovered = Vec::new();
        collect_playlist_refs(&pl_root, PLAYLIST_CAP, &mut discovered);
        discovered_len = discovered.len();
        for (browse_id, name) in discovered {
            const PLAYLIST_TRACK_CAP: usize = 2000;
            const MAX_PLAYLIST_CONT_PAGES: usize = 20;
            let item_body = json!({
                "browseId": browse_id,
                "context": web_remix_context(&auth_sess),
            });
            match post_ytm_json("browse", &item_body, &auth_sess) {
                Ok(item_root) => {
                    let mut pl_tracks = Vec::new();
                    let mut seen_pl = HashSet::new();
                    // Scope extraction & pagination strictly to `musicPlaylistShelfRenderer` so
                    // outer `sectionListRenderer` "Suggestions" continuations never pollute the playlist.
                    let (page1_node, mut next_tok) = if let Some(shelf) =
                        find_json_value_by_key(&item_root, "musicPlaylistShelfRenderer")
                    {
                        (shelf, extract_playlist_continuation_token(shelf))
                    } else {
                        (&item_root, None)
                    };
                    collect_music_items(
                        page1_node,
                        &name,
                        PLAYLIST_TRACK_CAP,
                        &mut seen_pl,
                        &mut pl_tracks,
                    );
                    let mut seen_tokens = HashSet::new();
                    let mut cont_pages = 0usize;
                    let mut cont_failed = false;
                    while pl_tracks.len() < PLAYLIST_TRACK_CAP
                        && cont_pages < MAX_PLAYLIST_CONT_PAGES
                    {
                        let Some(tok) = next_tok.take() else {
                            break;
                        };
                        if !seen_tokens.insert(tok.clone()) {
                            break;
                        }
                        cont_pages += 1;
                        let cont_body = json!({
                            "continuation": tok,
                            "context": web_remix_context(&auth_sess),
                        });
                        match post_ytm_json("browse", &cont_body, &auth_sess) {
                            Ok(cont_root) => {
                                let cont_node = find_json_value_by_key(
                                    &cont_root,
                                    "musicPlaylistShelfContinuation",
                                )
                                .or_else(|| {
                                    find_json_value_by_key(
                                        &cont_root,
                                        "appendContinuationItemsAction",
                                    )
                                    .and_then(|a| a.get("continuationItems"))
                                });
                                let Some(node) = cont_node else {
                                    break;
                                };
                                let prev_len = pl_tracks.len();
                                collect_music_items(
                                    node,
                                    &name,
                                    PLAYLIST_TRACK_CAP,
                                    &mut seen_pl,
                                    &mut pl_tracks,
                                );
                                next_tok = extract_playlist_continuation_token(node);
                                if pl_tracks.len() == prev_len && next_tok.is_none() {
                                    break;
                                }
                            }
                            Err(_) => {
                                cont_failed = true;
                                all_playlists_fetched = false;
                                break;
                            }
                        }
                    }
                    if cont_failed {
                        // Never overwrite a full local playlist with a truncated partial page.
                        continue;
                    }
                    if !pl_tracks.is_empty() {
                        let pl_thumb = pl_tracks.first().and_then(|t| t.thumbnail_url.clone());
                        let pl = Playlist {
                            id: format!("ytm:pl:{browse_id}"),
                            name,
                            source: TrackSource::YouTubeMusic,
                            etag: None,
                            track_count: pl_tracks.len(),
                            description: "Synced from YouTube Music account".to_string(),
                            thumbnail_url: pl_thumb,
                        };
                        playlists.push((pl, pl_tracks));
                    } else {
                        // Do not destructively prune local YTM playlists when a playlist is empty
                        // or returned no parsed items (protects newly created empty playlists).
                        all_playlists_fetched = false;
                    }
                }
                Err(_) => {
                    all_playlists_fetched = false;
                }
            }
        }
    }
    let playlists_complete =
        playlist_list_ok && all_playlists_fetched && discovered_len < PLAYLIST_CAP;

    // 3. Personalized Home Recommendations
    let home_tracks = fetch_home_feed(&auth_sess)
        .map(|h| h.tracks)
        .unwrap_or_default();

    Ok(YtmAccountLibrary {
        display_name,
        account_id,
        visitor_data,
        liked_tracks,
        playlists,
        home_tracks,
        liked_complete,
        playlists_complete,
    })
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum PlayerClientKind {
    VisionOsLegacy,
    VisionOsModern,
    AndroidKids,
}

impl PlayerClientKind {
    const fn client_name(self) -> &'static str {
        match self {
            Self::VisionOsLegacy | Self::VisionOsModern => "VISIONOS",
            Self::AndroidKids => "ANDROID_KIDS",
        }
    }

    const fn client_version(self) -> &'static str {
        match self {
            Self::VisionOsLegacy => VISIONOS_VERSION,
            Self::VisionOsModern => VISIONOS_MODERN_VERSION,
            Self::AndroidKids => ANDROID_KIDS_VERSION,
        }
    }

    const fn client_id_header(self) -> &'static str {
        match self {
            Self::VisionOsLegacy | Self::VisionOsModern => "101",
            Self::AndroidKids => "61",
        }
    }

    const fn user_agent(self) -> &'static str {
        match self {
            Self::VisionOsLegacy => VISIONOS_UA,
            Self::VisionOsModern => VISIONOS_MODERN_UA,
            Self::AndroidKids => ANDROID_KIDS_UA,
        }
    }

    const fn supports_auth(self) -> bool {
        matches!(self, Self::VisionOsLegacy | Self::VisionOsModern)
    }

    fn client_json(self, visitor_data: &str) -> Value {
        // Keep VISIONOS client payloads minimal (clientName + clientVersion + hl + visitorData):
        // adding extra deviceMake/deviceModel/osVersion fields causes YouTube `/player` to reject
        // `/visitor_id` tokens with HTTP 400 FAILED_PRECONDITION.
        let mut client = match self {
            Self::VisionOsLegacy | Self::VisionOsModern => json!({
                "clientName": self.client_name(),
                "clientVersion": self.client_version(),
                "hl": "en"
            }),
            Self::AndroidKids => json!({
                "clientName": self.client_name(),
                "clientVersion": self.client_version(),
                "hl": "en",
                "androidSdkVersion": 33
            }),
        };
        if !visitor_data.is_empty() {
            client["visitorData"] = json!(visitor_data);
        }
        client
    }
}

/// Detect GoogleVideo URLs gated by YouTube's `spc=` + `fexp=52227522` PO-token A/B experiment,
/// which serve ~1 MiB and reject deeper byte ranges with HTTP 403 unless a GVS PO token is sent.
pub(crate) fn stream_url_requires_po_token_gate(url: &str) -> bool {
    let Some((_, query)) = url.split_once('?') else {
        return false;
    };
    let mut has_spc = false;
    let mut has_exp_52227522 = false;
    for pair in query.split('&') {
        let Some((k, v)) = pair.split_once('=') else {
            continue;
        };
        if k == "spc" && !v.is_empty() {
            has_spc = true;
        } else if k == "fexp" {
            for token in v.split(',') {
                for sub in token.split("%2C").flat_map(|s| s.split("%2c")) {
                    if sub == PO_TOKEN_EXPERIMENT_ID {
                        has_exp_52227522 = true;
                        break;
                    }
                }
            }
        }
    }
    has_spc && has_exp_52227522
}

pub(crate) fn player_root_has_tainted_streams(root: &Value) -> bool {
    let Some(formats) = root
        .pointer("/streamingData/adaptiveFormats")
        .and_then(Value::as_array)
    else {
        return false;
    };
    formats.iter().any(|fmt| {
        fmt.get("url")
            .and_then(Value::as_str)
            .is_some_and(stream_url_requires_po_token_gate)
    })
}

fn invalidate_guest_visitor_cache() {
    let lock = GUEST_VISITOR_CACHE.get_or_init(|| Mutex::new(None));
    let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    *guard = None;
}

fn mint_guest_visitor_data_via_visitor_id() -> Option<String> {
    let url = format!("{YT_ORIGIN}/youtubei/v1/visitor_id?prettyPrint=false");
    let body = json!({
        "context": {
            "client": PlayerClientKind::VisionOsLegacy.client_json("")
        }
    });
    let payload = serde_json::to_string(&body).ok()?;
    for attempt in 0..2 {
        let agent = shared_http_agent(attempt >= 1);
        let mut req = agent
            .post(&url)
            .config()
            .timeout_global(Some(Duration::from_secs(10)))
            .build()
            .header("Content-Type", "application/json")
            .header("User-Agent", PlayerClientKind::VisionOsLegacy.user_agent())
            .header("Origin", YT_ORIGIN)
            .header(
                "X-YouTube-Client-Name",
                PlayerClientKind::VisionOsLegacy.client_id_header(),
            )
            .header(
                "X-YouTube-Client-Version",
                PlayerClientKind::VisionOsLegacy.client_version(),
            );
        if attempt >= 1 {
            req = req.header("Connection", "close");
        }
        let Ok(resp) = req.send(&payload) else {
            continue;
        };
        if !(200..300).contains(&resp.status().as_u16()) {
            return None;
        }
        let Ok(raw) = resp
            .into_body()
            .into_with_config()
            .limit(256 * 1024)
            .read_to_string()
        else {
            continue;
        };
        if let Ok(root) = serde_json::from_str::<Value>(&raw) {
            let vd = extract_visitor_data(&root, "");
            if !vd.is_empty() {
                return Some(vd);
            }
        }
        return None;
    }
    None
}

fn cached_guest_visitor_data(force_refresh: bool) -> String {
    let lock = GUEST_VISITOR_CACHE.get_or_init(|| Mutex::new(None));
    if !force_refresh {
        let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        if let Some((vd, fetched_at)) = guard.as_ref()
            && fetched_at.elapsed() < Duration::from_secs(20 * 60)
            && !vd.is_empty()
        {
            return vd.clone();
        }
    }
    let vd = mint_guest_visitor_data_via_visitor_id().unwrap_or_else(|| {
        let guest = YtmSession::guest(String::new());
        let prime_body = json!({
            "browseId": "FEmusic_home",
            "context": web_remix_context(&guest),
        });
        post_ytm_json("browse", &prime_body, &guest)
            .map(|r| extract_visitor_data(&r, ""))
            .unwrap_or_default()
    });
    if !vd.is_empty() {
        let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        *guard = Some((vd.clone(), Instant::now()));
    }
    vd
}

fn is_player_auth_rejection(err: &ProviderError) -> bool {
    match err {
        ProviderError::Http(msg) => {
            msg.contains("HTTP 400") || msg.contains("HTTP 401") || msg.contains("HTTP 403")
        }
        ProviderError::Metadata(msg) => msg.contains("LOGIN_REQUIRED") || msg.contains("UNKNOWN"),
        _ => false,
    }
}

fn is_player_unplayable_kids_candidate(err: &ProviderError) -> bool {
    match err {
        ProviderError::Metadata(msg) => {
            msg.contains("Stream unavailable (UNPLAYABLE)")
                || msg.contains("Stream unavailable (ERROR)")
        }
        _ => false,
    }
}

fn fetch_player_root_as_clean_guest_with_client(
    video_id: &str,
    prefer_modern: bool,
) -> ProviderResult<(Value, &'static str)> {
    let mut last_err: Option<ProviderError> = None;
    let mut saw_unplayable = false;
    let client_order: &[(PlayerClientKind, usize)] = if prefer_modern {
        &[
            (PlayerClientKind::VisionOsModern, 3),
            (PlayerClientKind::VisionOsLegacy, 2),
        ]
    } else {
        &[
            (PlayerClientKind::VisionOsLegacy, 3),
            (PlayerClientKind::VisionOsModern, 3),
        ]
    };

    for (client_idx, &(client_kind, max_tries)) in client_order.iter().enumerate() {
        for attempt in 0..max_tries {
            let force_fresh = attempt > 0 || (prefer_modern && client_idx == 0);
            let vd = cached_guest_visitor_data(force_fresh);
            let guest = YtmSession::guest(vd);
            match fetch_player_root_once(video_id, &guest, client_kind, false) {
                Ok(root) => {
                    if !player_root_has_tainted_streams(&root) {
                        return Ok((root, client_kind.user_agent()));
                    }
                    // This visitorData landed in the `spc` + `fexp=52227522` 1 MiB 403 gate;
                    // rotate to a fresh visitorData before downloading.
                    invalidate_guest_visitor_cache();
                    last_err = Some(ProviderError::Http(
                        "YouTube stream gated by PO-token experiment".to_string(),
                    ));
                }
                Err(err) => {
                    if is_player_unplayable_kids_candidate(&err) {
                        saw_unplayable = true;
                        last_err.get_or_insert(err);
                        break;
                    }
                    let can_rotate = is_player_auth_rejection(&err);
                    last_err.get_or_insert(err);
                    if !can_rotate {
                        break;
                    }
                    invalidate_guest_visitor_cache();
                }
            }
        }
        if saw_unplayable {
            break;
        }
    }

    // Made-for-Kids tracks return `UNPLAYABLE` on VISIONOS; fall back cleanly to ANDROID_KIDS.
    if saw_unplayable {
        let vd = cached_guest_visitor_data(false);
        let guest = YtmSession::guest(vd);
        if let Ok(root) =
            fetch_player_root_once(video_id, &guest, PlayerClientKind::AndroidKids, false)
        {
            return Ok((root, PlayerClientKind::AndroidKids.user_agent()));
        }
    }

    Err(last_err
        .unwrap_or_else(|| ProviderError::Http("YouTube player resolution failed".to_string())))
}

/// Reset the VisionOS auth-rejection cooldown when the user signs in again or signs out.
pub fn reset_visionos_auth_flag() {
    VISIONOS_AUTH_REJECTED_TS.store(0, Ordering::Relaxed);
}

#[inline]
fn now_epoch_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

/// Resolve the player response and its matching CDN User-Agent.
/// Guest sessions always use `VISIONOS 0.1` + self-healing clean guest `visitorData` (never
/// poisoned by stale/tainted SQLite `visitorData`). Signed-in sessions try `VISIONOS 0.1` with
/// account auth first and only trip the 10-minute auth cooldown when an actual auth rejection is
/// confirmed by a succeeding clean-guest fallback (never on transient offline/socket errors).
fn fetch_player_root_with_client(
    video_id: &str,
    session: &YtmSession,
) -> ProviderResult<(Value, &'static str)> {
    let (root, ua, _) = fetch_player_root_with_auth_flag(video_id, session)?;
    Ok((root, ua))
}

fn fetch_player_root_with_auth_flag(
    video_id: &str,
    session: &YtmSession,
) -> ProviderResult<(Value, &'static str, bool)> {
    if !session.is_signed_in() {
        let (root, ua) = fetch_player_root_as_clean_guest_with_client(video_id, false)?;
        return Ok((root, ua, false));
    }

    let rejected_ts = VISIONOS_AUTH_REJECTED_TS.load(Ordering::Relaxed);
    if rejected_ts != 0
        && now_epoch_secs().saturating_sub(rejected_ts) < VISIONOS_AUTH_COOLDOWN_SECS
    {
        let (root, ua) = fetch_player_root_as_clean_guest_with_client(video_id, false)?;
        return Ok((root, ua, false));
    }

    match fetch_player_root_once(video_id, session, PlayerClientKind::VisionOsLegacy, false) {
        Ok(root) if !player_root_has_tainted_streams(&root) => {
            if rejected_ts != 0 {
                VISIONOS_AUTH_REJECTED_TS.store(0, Ordering::Relaxed);
            }
            Ok((root, PlayerClientKind::VisionOsLegacy.user_agent(), true))
        }
        Ok(_) => {
            // Signed-in session hit `spc` + `52227522`; fall back to clean guest without tripping auth ban.
            let (root, ua) = fetch_player_root_as_clean_guest_with_client(video_id, false)?;
            Ok((root, ua, false))
        }
        Err(first_err) => {
            if is_player_unplayable_kids_candidate(&first_err) {
                let vd = cached_guest_visitor_data(false);
                let guest = YtmSession::guest(vd);
                if let Ok(root) =
                    fetch_player_root_once(video_id, &guest, PlayerClientKind::AndroidKids, false)
                {
                    return Ok((root, PlayerClientKind::AndroidKids.user_agent(), false));
                }
                return Err(first_err);
            }
            if !is_player_auth_rejection(&first_err) {
                // Pure network/timeout failure: do NOT poison authenticated mode for 10 minutes.
                return Err(first_err);
            }
            // HTTP 400 on signed-in requests can come from stale visitorData; retry once signed-in
            // with a fresh visitorData before degrading Premium users to guest audio.
            if matches!(&first_err, ProviderError::Http(msg) if msg.contains("HTTP 400")) {
                invalidate_guest_visitor_cache();
                if let Ok(root) = fetch_player_root_once(
                    video_id,
                    session,
                    PlayerClientKind::VisionOsLegacy,
                    true,
                ) && !player_root_has_tainted_streams(&root)
                {
                    if rejected_ts != 0 {
                        VISIONOS_AUTH_REJECTED_TS.store(0, Ordering::Relaxed);
                    }
                    return Ok((root, PlayerClientKind::VisionOsLegacy.user_agent(), true));
                }
            }
            match fetch_player_root_as_clean_guest_with_client(video_id, false) {
                Ok((root, ua)) => {
                    VISIONOS_AUTH_REJECTED_TS.store(now_epoch_secs(), Ordering::Relaxed);
                    Ok((root, ua, false))
                }
                Err(_) => Err(first_err),
            }
        }
    }
}

fn fetch_player_root_once(
    video_id: &str,
    session: &YtmSession,
    client_kind: PlayerClientKind,
    force_fresh_visitor: bool,
) -> ProviderResult<Value> {
    if !is_valid_video_id(video_id) {
        return Err(ProviderError::Metadata(
            "Invalid YouTube video ID".to_string(),
        ));
    }

    // Ensure fresh visitorData (required by VISIONOS clients)
    let mut visitor_data = if force_fresh_visitor {
        String::new()
    } else {
        session.visitor_data.clone()
    };
    if visitor_data.is_empty() {
        visitor_data = cached_guest_visitor_data(force_fresh_visitor);
    }

    let client = client_kind.client_json(&visitor_data);
    let player_body = json!({
        "videoId": video_id,
        "context": { "client": client },
        "contentCheckOk": true,
        "racyCheckOk": true,
    });
    let body_str = serde_json::to_string(&player_body)
        .map_err(|e| ProviderError::Metadata(format!("Player request JSON failed: {e}")))?;

    let mut last_transport_err: Option<ProviderError> = None;
    let mut resp_pair: Option<(u16, String)> = None;
    for attempt in 0..2 {
        let agent = shared_http_agent(attempt >= 1);
        let mut req = agent
            .post(&format!("{YT_ORIGIN}/youtubei/v1/player?prettyPrint=false"))
            .header("Content-Type", "application/json")
            .header("User-Agent", client_kind.user_agent())
            .header("Origin", YT_ORIGIN)
            .header("X-YouTube-Client-Name", client_kind.client_id_header())
            .header("X-YouTube-Client-Version", client_kind.client_version());
        if attempt >= 1 {
            req = req.header("Connection", "close");
        }
        if !visitor_data.is_empty() {
            req = req.header("X-Goog-Visitor-Id", &visitor_data);
        }
        if client_kind.supports_auth() && session.is_signed_in() {
            let auth = build_sapisidhash_header(&session.sapisid, YT_ORIGIN, unix_timestamp_secs());
            req = req
                .header("Cookie", &session.cookie)
                .header("Authorization", &auth)
                .header("X-Origin", YT_ORIGIN)
                .header("X-Goog-AuthUser", "0");
        }

        let resp = match req.send(&body_str) {
            Ok(r) => r,
            Err(e) => {
                last_transport_err = Some(ProviderError::Http(format!(
                    "YouTube player request failed: {e}"
                )));
                continue;
            }
        };
        let status = resp.status().as_u16();
        let raw_json = match resp
            .into_body()
            .into_with_config()
            .limit(8 * 1024 * 1024)
            .read_to_string()
        {
            Ok(s) => s,
            Err(e) => {
                last_transport_err = Some(ProviderError::Http(format!(
                    "YouTube player read failed: {e}"
                )));
                continue;
            }
        };
        resp_pair = Some((status, raw_json));
        break;
    }

    let (status, raw_json) = match resp_pair {
        Some(pair) => pair,
        None => {
            return Err(last_transport_err.unwrap_or_else(|| {
                ProviderError::Http("YouTube player request failed".to_string())
            }));
        }
    };
    if !(200..300).contains(&status) {
        return Err(ProviderError::Http(format!(
            "YouTube player returned HTTP {status}"
        )));
    }
    let root: Value = serde_json::from_str(&raw_json)
        .map_err(|e| ProviderError::Metadata(format!("YouTube player JSON parse failed: {e}")))?;

    let play_status = root
        .pointer("/playabilityStatus/status")
        .and_then(Value::as_str)
        .unwrap_or("UNKNOWN");
    if play_status != "OK" {
        let reason = root
            .pointer("/playabilityStatus/reason")
            .and_then(Value::as_str)
            .unwrap_or("Track unavailable");
        return Err(ProviderError::Metadata(format!(
            "Stream unavailable ({play_status}): {reason}"
        )));
    }

    Ok(root)
}

fn rg_sidecar_path(audio_path: &Path) -> PathBuf {
    let mut os = audio_path.as_os_str().to_os_string();
    os.push(".rg");
    PathBuf::from(os)
}

fn read_rg_sidecar(audio_path: &Path) -> i32 {
    fs::read_to_string(rg_sidecar_path(audio_path))
        .ok()
        .and_then(|s| s.trim().parse::<i32>().ok())
        .map(|db| db.clamp(-12, 0))
        .unwrap_or(0)
}

fn write_rg_sidecar(audio_path: &Path, rg_db: i32) {
    if rg_db != 0 {
        let _ = fs::write(rg_sidecar_path(audio_path), rg_db.to_string());
    }
}

/// Resolve direct YouTube audio stream via `VISIONOS 1.02` at the requested `AudioQuality` tier
/// and download in parallel Range chunks into `cache_dir`.
pub fn resolve_and_cache_audio_stream_with_quality(
    video_id: &str,
    session: &YtmSession,
    cache_dir: &Path,
    quality: AudioQuality,
) -> ProviderResult<CachedAudioStream> {
    if !is_valid_video_id(video_id) {
        return Err(ProviderError::Metadata(
            "Invalid YouTube video ID".to_string(),
        ));
    }
    fs::create_dir_all(cache_dir)?;

    let suffix = quality.cache_suffix();
    let cache_order = if quality == AudioQuality::Normal {
        [("m4a", "AAC", 128u32), ("webm", "OPUS", 150u32)]
    } else {
        [("webm", "OPUS", 150u32), ("m4a", "AAC", 128u32)]
    };
    for (ext, codec, fallback_br) in cache_order {
        let candidate = cache_dir.join(format!("{video_id}_{suffix}.{ext}"));
        if let Ok(meta) = fs::metadata(&candidate)
            && meta.len() > 16_384
        {
            if is_valid_audio_container_header(&candidate, ext) {
                touch_cache_mtime(&candidate);
                let sidecar = rg_sidecar_path(&candidate);
                if sidecar.is_file() {
                    touch_cache_mtime(&sidecar);
                }
                let br = match quality {
                    AudioQuality::Low => 64,
                    AudioQuality::Normal => 128,
                    AudioQuality::High | AudioQuality::Best => fallback_br,
                };
                return Ok(CachedAudioStream {
                    replay_gain_db: read_rg_sidecar(&candidate),
                    path: candidate,
                    codec: codec.to_string(),
                    bitrate_kbps: br,
                    duration_ms: 0,
                });
            }
            let _ = fs::remove_file(&candidate);
            let _ = fs::remove_file(rg_sidecar_path(&candidate));
        }
    }

    // Legacy cache compatibility for Normal/High: promote unsuffixed files to `_{suffix}.{ext}`
    // so Desktop's `is_track_path_usable_for_quality` never enters a prefetch loop on legacy paths.
    if matches!(quality, AudioQuality::Normal | AudioQuality::High) {
        for (ext, codec, br) in cache_order {
            let legacy = cache_dir.join(format!("{video_id}.{ext}"));
            if let Ok(meta) = fs::metadata(&legacy)
                && meta.len() > 16_384
            {
                if is_valid_audio_container_header(&legacy, ext) {
                    let promoted = cache_dir.join(format!("{video_id}_{suffix}.{ext}"));
                    let legacy_sidecar = rg_sidecar_path(&legacy);
                    let promoted_sidecar = rg_sidecar_path(&promoted);
                    let promoted_ok = if fs::rename(&legacy, &promoted).is_ok() {
                        if legacy_sidecar.is_file() {
                            let _ = fs::rename(&legacy_sidecar, &promoted_sidecar);
                        }
                        true
                    } else {
                        fs::metadata(&promoted).is_ok_and(|m| m.len() > 16_384)
                            && is_valid_audio_container_header(&promoted, ext)
                    };
                    if promoted_ok {
                        touch_cache_mtime(&promoted);
                        if promoted_sidecar.is_file() {
                            touch_cache_mtime(&promoted_sidecar);
                        }
                        return Ok(CachedAudioStream {
                            replay_gain_db: read_rg_sidecar(&promoted),
                            path: promoted,
                            codec: codec.to_string(),
                            bitrate_kbps: br,
                            duration_ms: 0,
                        });
                    }
                } else {
                    let _ = fs::remove_file(&legacy);
                }
            }
        }
    }

    let mut last_download_err: Option<ProviderError> = None;
    for resolve_attempt in 0..3 {
        let (root, stream_ua, used_auth) = match resolve_attempt {
            0 => fetch_player_root_with_auth_flag(video_id, session)?,
            1 => {
                invalidate_guest_visitor_cache();
                match fetch_player_root_as_clean_guest_with_client(video_id, false) {
                    Ok((r, ua)) => (r, ua, false),
                    Err(e) => return Err(last_download_err.unwrap_or(e)),
                }
            }
            _ => {
                invalidate_guest_visitor_cache();
                match fetch_player_root_as_clean_guest_with_client(video_id, true) {
                    Ok((r, ua)) => (r, ua, false),
                    Err(e) => return Err(last_download_err.unwrap_or(e)),
                }
            }
        };
        let selected = select_audio_format_for_quality(&root, quality).ok_or_else(|| {
            ProviderError::Metadata("No playable audio format found in stream response".to_string())
        })?;
        let replay_gain_db = extract_player_replay_gain_db(&root);

        let dest_path = cache_dir.join(format!("{video_id}_{suffix}.{}", selected.ext));
        let nonce = ferric_core::secrets::csprng_hex(6);
        let part_path = cache_dir.join(format!(
            "{video_id}_{suffix}.{}.{nonce}.part",
            std::process::id()
        ));
        if let Err(err) = download_ranged_parallel(
            &selected.url,
            selected.content_length,
            stream_ua,
            &part_path,
        ) {
            let _ = fs::remove_file(&part_path);
            let is_cdn_retryable = matches!(
                &err,
                ProviderError::Http(msg)
                    if msg.contains("HTTP 403")
                        || msg.contains("HTTP 400")
                        || msg.contains("HTTP 410")
            );
            if is_cdn_retryable && resolve_attempt < 2 {
                invalidate_guest_visitor_cache();
                if resolve_attempt == 0 && used_auth {
                    VISIONOS_AUTH_REJECTED_TS.store(now_epoch_secs(), Ordering::Relaxed);
                }
                last_download_err = Some(err);
                continue;
            }
            return Err(err);
        }
        if !is_valid_audio_container_header(&part_path, selected.ext) {
            let _ = fs::remove_file(&part_path);
            return Err(ProviderError::Metadata(
                "Downloaded audio stream failed container header validation".to_string(),
            ));
        }
        if let Err(err) = fs::rename(&part_path, &dest_path) {
            let _ = fs::remove_file(&part_path);
            // Another concurrent prefetch/play worker may have already finalized `dest_path`.
            if !fs::metadata(&dest_path).is_ok_and(|m| m.len() > 16_384)
                || !is_valid_audio_container_header(&dest_path, selected.ext)
            {
                return Err(err.into());
            }
        }
        write_rg_sidecar(&dest_path, replay_gain_db);
        prune_cache_dir_lru(cache_dir, MAX_STREAM_CACHE_BYTES, Some(&dest_path));

        return Ok(CachedAudioStream {
            path: dest_path,
            codec: selected.codec.to_string(),
            bitrate_kbps: selected.bitrate_kbps,
            duration_ms: selected.duration_ms,
            replay_gain_db,
        });
    }

    Err(last_download_err.unwrap_or_else(|| {
        ProviderError::Http("Audio chunk download failed after stream rotation".to_string())
    }))
}

/// Convenience wrapper using default High audio quality.
pub fn resolve_and_cache_audio_stream(
    video_id: &str,
    session: &YtmSession,
    cache_dir: &Path,
) -> ProviderResult<CachedAudioStream> {
    resolve_and_cache_audio_stream_with_quality(video_id, session, cache_dir, AudioQuality::High)
}

/// Resolved video stream set distinguishing true Official Music Videos (OMV / widescreen)
/// from static YouTube Music Art Track cover videos (`" - Topic"` / 1:1 album cover).
#[derive(Debug, Clone)]
pub struct ResolvedVideoStreams {
    pub video_id: String,
    pub is_official_mv: bool,
    pub streams: Vec<VideoStreamOption>,
}

#[derive(Debug, Clone)]
struct MusicVideoCandidate {
    video_id: String,
    title: String,
    subtitle: String,
    is_omv: bool,
    duration_ms: u64,
}

fn is_static_art_track(root: &Value, streams: &[VideoStreamOption]) -> bool {
    let author = root
        .pointer("/videoDetails/author")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_ascii_lowercase();
    let desc = root
        .pointer("/videoDetails/shortDescription")
        .and_then(Value::as_str)
        .unwrap_or("")
        .to_ascii_lowercase();
    if author.ends_with(" - topic") || desc.contains("provided to youtube by") {
        return true;
    }
    !streams.is_empty()
        && streams
            .iter()
            .all(|s| s.width > 0 && s.height > 0 && (s.width as f32 / s.height as f32) < 1.18)
}

fn tokenize_alnum(s: &str) -> Vec<String> {
    s.to_ascii_lowercase()
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(str::to_string)
        .collect()
}

fn score_music_video_candidate(
    cand: &MusicVideoCandidate,
    track_artist: &str,
    track_title: &str,
    track_duration_ms: u64,
) -> i32 {
    let target_core = normalize_core_title(track_title);
    let cand_core = normalize_core_title(&cand.title);
    let cand_full = format!("{} {}", cand.title, cand.subtitle).to_ascii_lowercase();
    let target_title_low = track_title.to_ascii_lowercase();

    let target_tokens: Vec<String> = tokenize_alnum(&target_core)
        .into_iter()
        .filter(|t| t.len() >= 2)
        .collect();
    let cand_tokens: HashSet<String> = tokenize_alnum(&cand_core).into_iter().collect();

    let title_matched = if !target_core.is_empty() && cand_core == target_core {
        100
    } else if !target_core.is_empty()
        && (cand_core.contains(&target_core) || target_core.contains(&cand_core))
    {
        75
    } else if !target_tokens.is_empty() {
        let hits = target_tokens
            .iter()
            .filter(|t| cand_tokens.contains(*t))
            .count();
        let ratio = hits as f32 / target_tokens.len() as f32;
        if ratio >= 0.75 {
            65
        } else if ratio >= 0.50 {
            35
        } else {
            return -200;
        }
    } else {
        0
    };

    let mut score = title_matched;
    if cand.is_omv {
        score += 85;
    }

    let artist_tokens = extract_artist_tokens(track_artist);
    let sub_low = cand.subtitle.to_ascii_lowercase();
    let primary_art = primary_artist_key(track_artist).to_ascii_lowercase();
    if !primary_art.is_empty()
        && (sub_low.contains(&primary_art) || cand_full.contains(&primary_art))
    {
        score += 55;
    } else if !artist_tokens.is_empty()
        && artist_tokens
            .iter()
            .any(|t| sub_low.contains(t) || cand_full.contains(t))
    {
        score += 35;
    } else if !artist_tokens.is_empty() {
        score -= 55;
    }

    for positive in ["official music video", "official video", "(official"] {
        if cand_full.contains(positive) {
            score += 22;
            break;
        }
    }

    for bad in [
        "slowed",
        "reverb",
        "sped up",
        "nightcore",
        "8d audio",
        "karaoke",
        "instrumental",
        "piano cover",
        "guitar cover",
        "tutorial",
        "reaction",
        "cover",
        "remix",
        "mashup",
        "clean version",
    ] {
        if cand_full.contains(bad) && !target_title_low.contains(bad) {
            score -= 115;
        }
    }
    for static_hint in ["lyrics", "lyric video", "official audio", " - topic"] {
        if cand_full.contains(static_hint) && !target_title_low.contains(static_hint) {
            score -= 65;
        }
    }

    if track_duration_ms > 0 && cand.duration_ms > 0 {
        let diff_ms = track_duration_ms.abs_diff(cand.duration_ms);
        if diff_ms <= 4_000 {
            score += 55;
        } else if diff_ms <= 8_000 {
            score += 25;
        } else if diff_ms <= 14_000 {
            score -= 20;
        } else if diff_ms <= 25_000 {
            score -= 110;
        } else {
            score -= 240;
        }
    }

    score
}

fn collect_video_search_candidates(
    val: &Value,
    out: &mut Vec<MusicVideoCandidate>,
    seen: &mut HashSet<String>,
) {
    match val {
        Value::Object(map) => {
            if let Some(item) = map.get("musicResponsiveListItemRenderer")
                && let Some(cand) = parse_video_search_candidate(item)
                && seen.insert(cand.video_id.clone())
            {
                out.push(cand);
            }
            for v in map.values() {
                collect_video_search_candidates(v, out, seen);
            }
        }
        Value::Array(arr) => {
            for v in arr {
                collect_video_search_candidates(v, out, seen);
            }
        }
        _ => {}
    }
}

fn find_music_video_type(val: &Value) -> Option<&str> {
    match val {
        Value::Object(map) => {
            if let Some(s) = map.get("musicVideoType").and_then(Value::as_str) {
                return Some(s);
            }
            for v in map.values() {
                if let Some(found) = find_music_video_type(v) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => arr.iter().find_map(find_music_video_type),
        _ => None,
    }
}

fn find_first_video_id(val: &Value) -> Option<String> {
    match val {
        Value::Object(map) => {
            if let Some(id) = map.get("videoId").and_then(Value::as_str)
                && is_valid_video_id(id)
            {
                return Some(id.to_string());
            }
            for v in map.values() {
                if let Some(found) = find_first_video_id(v) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => arr.iter().find_map(find_first_video_id),
        _ => None,
    }
}

fn parse_video_search_candidate(item: &Value) -> Option<MusicVideoCandidate> {
    let video_id = find_first_video_id(item)?;
    let vtype = find_music_video_type(item).unwrap_or("");
    // Skip static Art Tracks (`ATV`) explicitly when looking for real music videos
    if vtype == "MUSIC_VIDEO_TYPE_ATV" {
        return None;
    }
    let cols = item.get("flexColumns").and_then(Value::as_array)?;
    let title = cols
        .first()
        .and_then(|c| c.pointer("/musicResponsiveListItemFlexColumnRenderer/text"))
        .and_then(|v| extract_runs_text(Some(v)))
        .unwrap_or_default();
    if title.trim().is_empty() {
        return None;
    }
    let subtitle = cols
        .get(1)
        .and_then(|c| c.pointer("/musicResponsiveListItemFlexColumnRenderer/text"))
        .and_then(|v| extract_runs_text(Some(v)))
        .unwrap_or_default();
    let duration_ms = subtitle
        .split('•')
        .rev()
        .find_map(|part| parse_clock_ms(part.trim()))
        .unwrap_or(0);
    Some(MusicVideoCandidate {
        video_id,
        title,
        subtitle,
        is_omv: vtype == "MUSIC_VIDEO_TYPE_OMV",
        duration_ms,
    })
}

fn search_official_music_video_candidates(
    session: &YtmSession,
    artist: &str,
    title: &str,
    track_duration_ms: u64,
    exclude_vid: Option<&str>,
) -> Vec<MusicVideoCandidate> {
    let clean_title = normalize_core_title(title);
    let clean_artist = primary_artist_key(artist);
    let query = if !clean_artist.is_empty() && !clean_title.is_empty() {
        format!("{clean_artist} {clean_title}")
    } else {
        format!("{artist} {title}").trim().to_string()
    };
    if query.is_empty() {
        return Vec::new();
    }
    // YouTube Music "Videos" search tab filter: surfaces `MUSIC_VIDEO_TYPE_OMV` official music videos
    let body = json!({
        "query": query,
        "params": "EgWKAQIQAWoKEAMQBBAJEAoQBQ%3D%3D",
        "context": web_remix_context(session),
    });
    let Ok(root) = post_ytm_json("search", &body, session) else {
        return Vec::new();
    };
    let mut raw = Vec::new();
    let mut seen = HashSet::new();
    collect_video_search_candidates(&root, &mut raw, &mut seen);

    let mut scored: Vec<(i32, MusicVideoCandidate)> = raw
        .into_iter()
        .filter(|c| exclude_vid != Some(c.video_id.as_str()))
        .map(|c| {
            let s = score_music_video_candidate(&c, artist, title, track_duration_ms);
            (s, c)
        })
        .filter(|(s, _)| *s >= 45)
        .collect();
    scored.sort_by_key(|(s, _)| std::cmp::Reverse(*s));
    scored.into_iter().take(3).map(|(_, c)| c).collect()
}

fn extract_video_streams_from_player(
    root: &Value,
    stream_ua: &str,
) -> ProviderResult<Vec<VideoStreamOption>> {
    let adaptive = root
        .pointer("/streamingData/adaptiveFormats")
        .and_then(Value::as_array);
    let progressive = root
        .pointer("/streamingData/formats")
        .and_then(Value::as_array);
    if adaptive.is_none() && progressive.is_none() {
        return Err(ProviderError::Metadata(
            "No adaptive video streams available".to_string(),
        ));
    }

    let collect_from = |formats: &[Value]| -> Vec<VideoStreamOption> {
        let mut best_by_tier: Vec<(VideoQuality, u32, VideoStreamOption)> = Vec::new();
        for fmt in formats {
            let Some(url) = fmt.get("url").and_then(Value::as_str) else {
                continue;
            };
            if !is_allowed_stream_url(url) {
                continue;
            }
            let mime = fmt.get("mimeType").and_then(Value::as_str).unwrap_or("");
            if !mime.starts_with("video/") {
                continue;
            }
            let height = fmt.get("height").and_then(Value::as_u64).unwrap_or(0) as u32;
            let width = fmt.get("width").and_then(Value::as_u64).unwrap_or(0) as u32;
            let bitrate = fmt.get("bitrate").and_then(Value::as_u64).unwrap_or(0) as u32;
            let fps = fmt.get("fps").and_then(Value::as_u64).unwrap_or(30) as u32;
            // Classify cinema-aspect widescreen MVs (e.g. 1920x800 2.39:1) by effective 16:9 tier.
            let eff_height = height.max(width.saturating_mul(9) / 16);
            let tier = match eff_height {
                320..=400 => VideoQuality::P360,
                401..=540 => VideoQuality::P480,
                541..=800 => VideoQuality::P720,
                801..=1200 => VideoQuality::P1080,
                _ => continue,
            };
            // Strongly prefer H.264 MP4 (`avc1`) for universal DXVA/MediaCodec hardware decode,
            // falling back to VP9 WebM if unavailable, and preferring higher bitrate + 60fps.
            let codec_rank = if mime.contains("avc1") {
                3_000_000_u32
            } else if mime.starts_with("video/mp4") && !mime.contains("av01") {
                2_000_000_u32
            } else if mime.contains("vp9") {
                1_000_000_u32
            } else {
                250_000_u32
            };
            let score = codec_rank
                .saturating_add(bitrate / 1_000)
                .saturating_add(fps.min(60) * 15);
            let opt = VideoStreamOption {
                quality: tier,
                label: tier.label().to_string(),
                width,
                height,
                bitrate_kbps: bitrate / 1_000,
                url: url.to_string(),
                mime: mime.to_string(),
                user_agent: stream_ua.to_string(),
            };
            if let Some(slot) = best_by_tier.iter_mut().find(|(q, _, _)| *q == tier) {
                if score > slot.1 {
                    *slot = (tier, score, opt);
                }
            } else {
                best_by_tier.push((tier, score, opt));
            }
        }
        best_by_tier.sort_by_key(|(q, _, _)| q.target_height());
        best_by_tier.into_iter().map(|(_, _, o)| o).collect()
    };

    let mut out = adaptive.map(|f| collect_from(f)).unwrap_or_default();
    if out.is_empty()
        && let Some(prog) = progressive
    {
        out = collect_from(prog);
    }
    if out.is_empty() {
        return Err(ProviderError::Metadata(
            "No compatible video streams found".to_string(),
        ));
    }
    Ok(out)
}

/// Resolve the real Official Music Video (widescreen OMV) for a track instead of playing a static
/// album-cover YouTube Art Track (`" - Topic"`), falling back cleanly only when no MV exists.
pub fn resolve_music_video_streams(
    session: &YtmSession,
    artist: &str,
    title: &str,
    existing_vid: Option<&str>,
    track_duration_ms: u64,
) -> ProviderResult<ResolvedVideoStreams> {
    let valid_existing = existing_vid.map(str::trim).filter(|v| is_valid_video_id(v));

    let mut fallback_art: Option<ResolvedVideoStreams> = None;
    if let Some(vid) = valid_existing
        && let Ok((root, stream_ua)) = fetch_player_root_with_client(vid, session)
        && let Ok(streams) = extract_video_streams_from_player(&root, stream_ua)
    {
        if !is_static_art_track(&root, &streams) {
            return Ok(ResolvedVideoStreams {
                video_id: vid.to_string(),
                is_official_mv: true,
                streams,
            });
        }
        fallback_art = Some(ResolvedVideoStreams {
            video_id: vid.to_string(),
            is_official_mv: false,
            streams,
        });
    }

    let candidates = search_official_music_video_candidates(
        session,
        artist,
        title,
        track_duration_ms,
        valid_existing,
    );
    for cand in candidates.into_iter().take(2) {
        if let Ok((root, stream_ua)) = fetch_player_root_with_client(&cand.video_id, session)
            && let Ok(streams) = extract_video_streams_from_player(&root, stream_ua)
            && !is_static_art_track(&root, &streams)
        {
            if fallback_art.is_some() && track_duration_ms > 0 {
                let omv_dur_ms = if cand.duration_ms > 0 {
                    cand.duration_ms
                } else {
                    root.pointer("/videoDetails/lengthSeconds")
                        .and_then(Value::as_str)
                        .and_then(|s| s.parse::<u64>().ok())
                        .map(|s| s.saturating_mul(1_000))
                        .unwrap_or(0)
                };
                // Avoid swapping to an OMV whose intro/skit shifts audio sync past 10s when an Art Track matches.
                if omv_dur_ms > 0 && track_duration_ms.abs_diff(omv_dur_ms) > 10_000 {
                    continue;
                }
            }
            return Ok(ResolvedVideoStreams {
                video_id: cand.video_id,
                is_official_mv: true,
                streams,
            });
        }
    }

    if let Some(fb) = fallback_art {
        return Ok(fb);
    }

    let vid = resolve_best_video_id_for_track(session, artist, title)?
        .ok_or_else(|| ProviderError::Metadata("No music video found for this song".to_string()))?;
    let (root, stream_ua) = fetch_player_root_with_client(&vid, session)?;
    let streams = extract_video_streams_from_player(&root, stream_ua)?;
    let is_official_mv = !is_static_art_track(&root, &streams);
    Ok(ResolvedVideoStreams {
        video_id: vid,
        is_official_mv,
        streams,
    })
}

/// Fetch direct hardware-decodable MP4/WebM video stream URLs for 360p, 480p, 720p, and 1080p
/// so Ferric plays official music videos natively inside the app with instant quality switching.
pub fn fetch_video_streams(
    video_id: &str,
    session: &YtmSession,
) -> ProviderResult<Vec<VideoStreamOption>> {
    let (root, stream_ua) = fetch_player_root_with_client(video_id, session)?;
    extract_video_streams_from_player(&root, stream_ua)
}

struct SelectedStreamFormat {
    url: String,
    ext: &'static str,
    codec: &'static str,
    bitrate_kbps: u32,
    content_length: u64,
    duration_ms: u64,
}

fn parse_audio_config_f64(root: &Value, pointer: &str) -> Option<f64> {
    root.pointer(pointer)
        .and_then(|v| {
            v.as_f64()
                .or_else(|| v.as_str().and_then(|s| s.parse::<f64>().ok()))
        })
        .filter(|v| v.is_finite())
}

fn extract_player_replay_gain_db(root: &Value) -> i32 {
    // `loudnessDb` is relative to YouTube's target loudness (> 0 means hotter than target, so
    // attenuate by `-loudnessDb`), while `perceptualLoudnessDb` is absolute LUFS (e.g. -8.2 LUFS;
    // hot tracks sit above -14.0 LUFS and attenuate by `(-14.0 - lufs)`). Down-normalize only so
    // quiet masters never clip when hardware ReplayGain or Share export runs.
    if let Some(loudness_db) = parse_audio_config_f64(root, "/playerConfig/audioConfig/loudnessDb")
    {
        return (-loudness_db).round().clamp(-12.0, 0.0) as i32;
    }
    if let Some(perceptual_lufs) =
        parse_audio_config_f64(root, "/playerConfig/audioConfig/perceptualLoudnessDb")
    {
        return (-14.0 - perceptual_lufs).round().clamp(-12.0, 0.0) as i32;
    }
    0
}

fn is_playable_mp4_audio_codec(codecs: &str) -> bool {
    // Symphonia's `symphonia-codec-aac` strictly supports AAC-LC (`mp4a.40.2`, AudioObjectType::Lc)
    // and rejects HE-AAC v1 (`mp4a.40.5`, YouTube itag 139/599), HE-AAC v2 (`mp4a.40.29`),
    // xHE-AAC (`mp4a.40.42`), Dolby/E-AC-3 (`ec-3`/`ac-3`), and FLAC-in-MP4.
    codecs.split(',').any(|raw| {
        let token = raw.trim().trim_matches(|c| c == '"' || c == '\'');
        if token == "mp4a" || token == "mp4a.40" {
            return true;
        }
        if let Some(aot_str) = token.strip_prefix("mp4a.40.") {
            return aot_str.parse::<u32>().ok() == Some(2);
        }
        false
    })
}

fn mime_has_playable_codec(mime: &str) -> Option<(&'static str, &'static str)> {
    let lower = mime.to_ascii_lowercase();
    let codecs = lower
        .split("codecs=")
        .nth(1)
        .map(|s| s.trim_matches(|c| c == '"' || c == '\'' || c == ' '));
    if lower.starts_with("audio/mp4") {
        if let Some(c) = codecs
            && !is_playable_mp4_audio_codec(c)
        {
            return None;
        }
        Some(("m4a", "AAC"))
    } else if lower.starts_with("audio/webm") {
        if let Some(c) = codecs
            && !c.contains("opus")
        {
            return None;
        }
        Some(("webm", "OPUS"))
    } else {
        None
    }
}

fn select_audio_format_for_quality(
    root: &Value,
    quality: AudioQuality,
) -> Option<SelectedStreamFormat> {
    let formats = root
        .pointer("/streamingData/adaptiveFormats")
        .and_then(Value::as_array);

    let video_details_dur_ms = root
        .pointer("/videoDetails/lengthSeconds")
        .and_then(|v| {
            v.as_str()
                .and_then(|s| s.parse::<u64>().ok())
                .or_else(|| v.as_u64())
        })
        .map(|s| s.saturating_mul(1_000))
        .unwrap_or(0);

    let mut best: Option<(u32, SelectedStreamFormat)> = None;
    for fmt in formats.into_iter().flatten() {
        let Some(url) = fmt.get("url").and_then(Value::as_str) else {
            continue;
        };
        if !is_allowed_stream_url(url) {
            continue;
        }
        let mime = fmt.get("mimeType").and_then(Value::as_str).unwrap_or("");
        if !mime.starts_with("audio/") {
            continue;
        }
        let Some((ext, codec)) = mime_has_playable_codec(mime) else {
            continue;
        };
        if fmt
            .get("audioChannels")
            .and_then(Value::as_u64)
            .is_some_and(|ch| ch > 2)
        {
            continue;
        }
        let is_auto_dubbed = fmt
            .pointer("/audioTrack/audioIsDefault")
            .and_then(Value::as_bool)
            == Some(false)
            || fmt
                .pointer("/audioTrack/displayName")
                .and_then(Value::as_str)
                .is_some_and(|s| s.to_ascii_lowercase().contains("auto-dubbed"));
        let track_bonus: u32 = if is_auto_dubbed { 0 } else { 1_000_000 };

        let itag = fmt.get("itag").and_then(Value::as_u64).unwrap_or(0);
        let bitrate = fmt.get("bitrate").and_then(Value::as_u64).unwrap_or(0);
        let kbps = (bitrate / 1_000) as u32;
        let content_length = fmt
            .get("contentLength")
            .and_then(Value::as_str)
            .and_then(|s| s.parse::<u64>().ok())
            .unwrap_or(0);
        let duration_ms = fmt
            .get("approxDurationMs")
            .and_then(Value::as_str)
            .and_then(|s| s.parse::<u64>().ok())
            .filter(|&d| d > 0)
            .unwrap_or(video_details_dur_ms);

        let tier_score: u32 = match quality {
            AudioQuality::Low => {
                // Prefer compact playable 50-72 kbps Opus (itag 250 ~70k, itag 249 ~50k).
                // YouTube itag 139 (`mp4a.40.5`, HE-AAC v1/SBR) is filtered out by
                // `mime_has_playable_codec` because Symphonia only decodes AAC-LC (`mp4a.40.2`).
                if itag == 250 {
                    950_000
                } else if itag == 249 {
                    920_000
                } else if kbps <= 80 {
                    850_000u32.saturating_sub(kbps.abs_diff(64))
                } else {
                    400_000u32.saturating_sub(kbps)
                }
            }
            AudioQuality::Normal => {
                // Standard 128 kbps AAC (itag 140)
                if itag == 140 {
                    980_000
                } else if (96..=135).contains(&kbps) {
                    900_000 + kbps
                } else {
                    500_000u32.saturating_sub(kbps.abs_diff(128))
                }
            }
            AudioQuality::High => {
                // Transparent fidelity tier: 256k Opus (774) -> 256k AAC (141) -> 160k Opus (251) -> 128k AAC (140).
                // Never let low-bitrate (e.g. 50 kbps) Opus outrank a full >=120 kbps stream.
                if itag == 774 {
                    995_000u32.saturating_add(kbps)
                } else if itag == 141 {
                    985_000u32.saturating_add(kbps)
                } else if itag == 251 {
                    970_000u32.saturating_add(kbps)
                } else if itag == 140 {
                    940_000u32.saturating_add(kbps)
                } else if kbps >= 120 {
                    900_000u32
                        .saturating_add(kbps)
                        .saturating_add(if codec == "OPUS" { 10 } else { 0 })
                } else {
                    500_000u32.saturating_add(kbps)
                }
            }
            AudioQuality::Best => {
                // Absolute highest bitrate available (256k Opus/AAC -> 160k Opus -> 128k AAC)
                let bonus = if itag == 774 {
                    210_000
                } else if itag == 141 {
                    200_000
                } else if itag == 251 {
                    80_000
                } else if itag == 140 {
                    40_000
                } else {
                    0
                };
                bonus + (bitrate.min(999_999) as u32)
            }
        };
        let score = track_bonus.saturating_add(tier_score);

        let candidate = SelectedStreamFormat {
            url: url.to_string(),
            ext,
            codec,
            bitrate_kbps: kbps,
            content_length,
            duration_ms,
        };
        if best.as_ref().is_none_or(|(best_s, _)| score > *best_s) {
            best = Some((score, candidate));
        }
    }
    if let Some((_, f)) = best {
        return Some(f);
    }

    // Fallback: if adaptiveFormats had no direct-URL audio track, accept a progressive MP4
    // container carrying AAC audio (`itag 18` etc.) which Symphonia demuxes natively.
    if let Some(prog_formats) = root
        .pointer("/streamingData/formats")
        .and_then(Value::as_array)
    {
        for fmt in prog_formats {
            let Some(url) = fmt.get("url").and_then(Value::as_str) else {
                continue;
            };
            if !is_allowed_stream_url(url) {
                continue;
            }
            let mime = fmt.get("mimeType").and_then(Value::as_str).unwrap_or("");
            if !mime.starts_with("video/mp4") || !mime.contains("mp4a") {
                continue;
            }
            let content_length = fmt
                .get("contentLength")
                .and_then(Value::as_str)
                .and_then(|s| s.parse::<u64>().ok())
                .unwrap_or(0);
            let duration_ms = fmt
                .get("approxDurationMs")
                .and_then(Value::as_str)
                .and_then(|s| s.parse::<u64>().ok())
                .filter(|&d| d > 0)
                .unwrap_or(video_details_dur_ms);
            return Some(SelectedStreamFormat {
                url: url.to_string(),
                ext: "m4a",
                codec: "AAC",
                bitrate_kbps: 128,
                content_length,
                duration_ms,
            });
        }
    }
    None
}

fn open_verified_stream_get(
    initial_url: &str,
    range_hdr: Option<&str>,
    user_agent: &str,
    timeout_secs: u64,
) -> ProviderResult<(u16, ureq::Body)> {
    let mut current_url = initial_url.to_string();
    let agent = shared_stream_agent();
    let timeout_s = timeout_secs.clamp(8, 120);
    for _ in 0..=3 {
        if !is_allowed_stream_url(&current_url) {
            return Err(ProviderError::Http(
                "Refused untrusted media stream host".to_string(),
            ));
        }
        let mut req = agent
            .get(&current_url)
            .config()
            .timeout_global(Some(Duration::from_secs(timeout_s)))
            .build()
            .header("User-Agent", user_agent);
        if let Some(range) = range_hdr {
            req = req.header("Range", range);
        }
        let resp = req
            .call()
            .map_err(|e| ProviderError::Http(format!("Audio CDN request failed: {e}")))?;
        let status = resp.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let loc = resp
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .ok_or_else(|| ProviderError::Http("Invalid stream redirect".to_string()))?;
            current_url = loc.to_string();
            continue;
        }
        return Ok((status, resp.into_body()));
    }
    Err(ProviderError::Http(
        "Too many audio stream redirects".to_string(),
    ))
}

fn download_single_stream(
    url: &str,
    expected_len: u64,
    user_agent: &str,
    dest: &Path,
) -> ProviderResult<()> {
    let (status, body) = open_verified_stream_get(url, None, user_agent, 45)?;
    if !(200..300).contains(&status) {
        return Err(ProviderError::Http(format!("Audio CDN HTTP {status}")));
    }
    let mut reader = body
        .into_with_config()
        .limit(MAX_SINGLE_STREAM_BYTES)
        .reader();
    let mut file = File::create(dest)?;
    let written = std::io::copy(&mut reader, &mut file)
        .map_err(|e| ProviderError::Http(format!("Audio stream read failed: {e}")))?;
    file.flush()?;
    if written == 0 {
        return Err(ProviderError::Http(
            "Audio stream returned empty body".to_string(),
        ));
    }
    if expected_len > 0 && written != expected_len {
        return Err(ProviderError::Http(format!(
            "Audio stream truncated ({written} of {expected_len} bytes)"
        )));
    }
    Ok(())
}

fn download_ranged_parallel(
    url: &str,
    content_length: u64,
    user_agent: &str,
    dest: &Path,
) -> ProviderResult<()> {
    if !is_allowed_stream_url(url) {
        return Err(ProviderError::Http(
            "Refused untrusted audio stream URL".to_string(),
        ));
    }
    if content_length > MAX_SINGLE_STREAM_BYTES {
        return Err(ProviderError::Http(
            "Audio stream exceeds 256 MiB cache safety cap".to_string(),
        ));
    }
    if content_length == 0 {
        return download_single_stream(url, 0, user_agent, dest);
    }

    let mut ranges = Vec::new();
    let mut start = 0u64;
    while start < content_length {
        let end = (start + STREAM_CHUNK_BYTES - 1).min(content_length - 1);
        ranges.push((start, end));
        start = end + 1;
    }

    enum ChunkOutcome {
        Partial(Vec<u8>),
        Full200Fallback,
        Aborted,
    }

    let mut file = File::create(dest)?;
    let mut total_written = 0u64;
    let mut idx = 0usize;
    while idx < ranges.len() {
        let batch_end = (idx + STREAM_CONCURRENCY).min(ranges.len());
        let batch = &ranges[idx..batch_end];
        let abort_batch = std::sync::atomic::AtomicBool::new(false);
        let results: Vec<ProviderResult<ChunkOutcome>> = std::thread::scope(|scope| {
            let mut handles = Vec::with_capacity(batch.len());
            for &(s, e) in batch {
                let abort_ref = &abort_batch;
                handles.push(scope.spawn(move || {
                    let expected_len = e - s + 1;
                    let range_hdr = format!("bytes={s}-{e}");
                    let mut last_err = None;
                    let mut aborted = false;
                    for attempt in 0..3 {
                        if abort_ref.load(std::sync::atomic::Ordering::Acquire) {
                            aborted = true;
                            break;
                        }
                        if attempt > 0 {
                            std::thread::sleep(Duration::from_millis(150 * attempt as u64));
                            if abort_ref.load(std::sync::atomic::Ordering::Acquire) {
                                aborted = true;
                                break;
                            }
                        }
                        let (st, body) =
                            match open_verified_stream_get(url, Some(&range_hdr), user_agent, 25) {
                                Ok(pair) => pair,
                                Err(err) => {
                                    last_err = Some(err);
                                    continue;
                                }
                            };
                        if st == 200 {
                            // Server ignored Range header; abort sibling chunks and stream full body once.
                            abort_ref.store(true, std::sync::atomic::Ordering::Release);
                            return Ok(ChunkOutcome::Full200Fallback);
                        }
                        if st != 206 {
                            last_err = Some(ProviderError::Http(format!(
                                "Audio chunk returned HTTP {st}"
                            )));
                            if st >= 500 || st == 429 {
                                continue;
                            }
                            // Non-retryable (e.g. HTTP 403): abort sibling workers immediately so
                            // outer client/visitorData rotation runs without sleeping on siblings.
                            abort_ref.store(true, std::sync::atomic::Ordering::Release);
                            break;
                        }
                        let expected_max = expected_len.min(4 * 1024 * 1024);
                        match body.into_with_config().limit(expected_max).read_to_vec() {
                            Ok(bytes) if bytes.len() as u64 == expected_len => {
                                return Ok(ChunkOutcome::Partial(bytes));
                            }
                            Ok(bytes) => {
                                last_err = Some(ProviderError::Http(format!(
                                    "Audio chunk short read ({} of {expected_len} bytes)",
                                    bytes.len()
                                )));
                            }
                            Err(err) => {
                                last_err = Some(ProviderError::Http(format!(
                                    "Audio chunk read failed: {err}"
                                )));
                            }
                        }
                    }
                    if aborted && last_err.is_none() {
                        return Ok(ChunkOutcome::Aborted);
                    }
                    Err(last_err.unwrap_or_else(|| {
                        ProviderError::Http("Audio chunk download failed".to_string())
                    }))
                }));
            }
            handles
                .into_iter()
                .map(|h| {
                    h.join().unwrap_or_else(|_| {
                        Err(ProviderError::Http(
                            "Audio worker thread panicked".to_string(),
                        ))
                    })
                })
                .collect()
        });
        if results
            .iter()
            .any(|r| matches!(r, Ok(ChunkOutcome::Full200Fallback)))
        {
            drop(file);
            return download_single_stream(url, content_length, user_agent, dest);
        }
        let mut preferred_err: Option<ProviderError> = None;
        let mut any_aborted = false;
        for res in &results {
            match res {
                Err(err) => {
                    let is_403 =
                        matches!(err, ProviderError::Http(msg) if msg.contains("HTTP 403"));
                    if is_403 || preferred_err.is_none() {
                        preferred_err = Some(match err {
                            ProviderError::Http(m) => ProviderError::Http(m.clone()),
                            ProviderError::Metadata(m) => ProviderError::Metadata(m.clone()),
                            ProviderError::Io(e) => {
                                ProviderError::Http(format!("Audio chunk I/O failed: {e}"))
                            }
                        });
                    }
                }
                Ok(ChunkOutcome::Aborted) => any_aborted = true,
                _ => {}
            }
        }
        if let Some(err) = preferred_err {
            return Err(err);
        }
        if any_aborted {
            return Err(ProviderError::Http(
                "Audio chunk download aborted".to_string(),
            ));
        }
        for res in results {
            if let Ok(ChunkOutcome::Partial(chunk)) = res {
                file.write_all(&chunk)?;
                total_written = total_written.saturating_add(chunk.len() as u64);
            }
        }
        idx = batch_end;
    }

    file.flush()?;
    if total_written != content_length {
        return Err(ProviderError::Http(format!(
            "Audio download incomplete ({total_written} of {content_length} bytes)"
        )));
    }
    Ok(())
}

fn find_account_name(val: &Value) -> Option<String> {
    match val {
        Value::Object(map) => {
            if let Some(hdr) = map.get("activeAccountHeaderRenderer")
                && let Some(name) = extract_runs_text(hdr.get("accountName"))
            {
                return Some(name);
            }
            for child in map.values() {
                if let Some(found) = find_account_name(child) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => {
            for child in arr {
                if let Some(found) = find_account_name(child) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

fn find_header_field_text(val: &Value, field: &str) -> Option<String> {
    match val {
        Value::Object(map) => {
            if let Some(hdr) = map.get("activeAccountHeaderRenderer")
                && let Some(text) = extract_runs_text(hdr.get(field))
            {
                let trimmed = text.trim();
                if !trimmed.is_empty() {
                    return Some(trimmed.to_ascii_lowercase());
                }
            }
            for child in map.values() {
                if let Some(found) = find_header_field_text(child, field) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => {
            for child in arr {
                if let Some(found) = find_header_field_text(child, field) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

fn find_uc_channel_browse_id(val: &Value) -> Option<String> {
    match val {
        Value::Object(map) => {
            if let Some(ep) = map.get("browseEndpoint")
                && let Some(bid) = ep.get("browseId").and_then(Value::as_str)
            {
                let trimmed = bid.trim();
                if trimmed.starts_with("UC") && trimmed.len() >= 10 {
                    return Some(trimmed.to_ascii_lowercase());
                }
            }
            for child in map.values() {
                if let Some(found) = find_uc_channel_browse_id(child) {
                    return Some(found);
                }
            }
            None
        }
        Value::Array(arr) => {
            for child in arr {
                if let Some(found) = find_uc_channel_browse_id(child) {
                    return Some(found);
                }
            }
            None
        }
        _ => None,
    }
}

/// Extract a stable, canonical YouTube / Google account identifier from `account/account_menu`:
/// prefers account email, then `@channelHandle`, then `UC...` channel browse ID.
#[must_use]
pub fn find_youtube_account_id(val: &Value) -> Option<String> {
    find_header_field_text(val, "email")
        .or_else(|| find_header_field_text(val, "channelHandle"))
        .or_else(|| find_uc_channel_browse_id(val))
}

fn collect_playlist_refs(val: &Value, limit: usize, out: &mut Vec<(String, String)>) {
    if out.len() >= limit {
        return;
    }
    match val {
        Value::Object(map) => {
            if let Some(two_row) = map.get("musicTwoRowItemRenderer") {
                let browse_id = two_row
                    .pointer("/navigationEndpoint/browseEndpoint/browseId")
                    .and_then(Value::as_str);
                let title = extract_runs_text(two_row.get("title"));
                if let (Some(bid), Some(name)) = (browse_id, title)
                    && bid.starts_with("VL")
                    && bid != "VLLM"
                    && !out.iter().any(|(existing, _)| existing == bid)
                {
                    out.push((bid.to_string(), name));
                }
            }
            for child in map.values() {
                if out.len() >= limit {
                    break;
                }
                collect_playlist_refs(child, limit, out);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                if out.len() >= limit {
                    break;
                }
                collect_playlist_refs(child, limit, out);
            }
        }
        _ => {}
    }
}

pub fn collect_music_items(
    val: &Value,
    default_album: &str,
    limit: usize,
    seen: &mut HashSet<String>,
    out: &mut Vec<Track>,
) {
    if out.len() >= limit {
        return;
    }
    match val {
        Value::Object(map) => {
            if let Some(item) = map.get("musicResponsiveListItemRenderer")
                && let Some(track) = parse_responsive_item(item, default_album)
                && seen.insert(track.youtube_video_id.clone().unwrap_or_default())
            {
                out.push(track);
            }
            if let Some(two_row) = map.get("musicTwoRowItemRenderer")
                && let Some(track) = parse_two_row_song(two_row, default_album)
                && seen.insert(track.youtube_video_id.clone().unwrap_or_default())
            {
                out.push(track);
            }
            for child in map.values() {
                if out.len() >= limit {
                    break;
                }
                collect_music_items(child, default_album, limit, seen, out);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                if out.len() >= limit {
                    break;
                }
                collect_music_items(child, default_album, limit, seen, out);
            }
        }
        _ => {}
    }
}

fn is_live_viewer_badge(subtitle: &str) -> bool {
    if ferric_core::text::contains_ascii_icase(subtitle, "watching now") {
        return true;
    }
    let bytes = subtitle.as_bytes();
    for needle in [b"watching".as_slice(), b"waiting".as_slice()] {
        let nlen = needle.len();
        if bytes.len() <= nlen {
            continue;
        }
        for i in 0..=bytes.len() - nlen {
            if bytes[i..i + nlen].eq_ignore_ascii_case(needle) {
                let prefix = &subtitle[..i];
                let before_token = prefix.trim_end();
                if before_token
                    .as_bytes()
                    .last()
                    .is_some_and(|b| b.is_ascii_digit() || matches!(b, b'K' | b'k' | b'M' | b'm'))
                {
                    let word = before_token
                        .split(|c: char| c.is_whitespace() || c == '•' || c == '·')
                        .next_back()
                        .unwrap_or("");
                    if word.bytes().next().is_some_and(|b| b.is_ascii_digit()) {
                        return true;
                    }
                }
            }
        }
    }
    false
}

fn is_non_music_subtitle(subtitle: &str) -> bool {
    is_live_viewer_badge(subtitle)
        || ferric_core::text::contains_ascii_icase(subtitle, "live now")
        || ferric_core::text::contains_ascii_icase(subtitle, "livestream")
        || ferric_core::text::starts_with_ascii_icase(subtitle, "episode •")
        || ferric_core::text::contains_ascii_icase(subtitle, "• episode •")
        || ferric_core::text::contains_ascii_icase(subtitle, "podcast")
}

fn parse_responsive_item(item: &Value, default_album: &str) -> Option<Track> {
    let vid = item
        .pointer("/playlistItemData/videoId")
        .or_else(|| item.pointer("/overlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint/watchEndpoint/videoId"))
        .or_else(|| item.pointer("/navigationEndpoint/watchEndpoint/videoId"))
        .and_then(Value::as_str)?;
    if !is_valid_video_id(vid) {
        return None;
    }

    let flex_cols = item.get("flexColumns").and_then(Value::as_array)?;
    let raw_title = flex_cols.first().and_then(|c| {
        extract_runs_text(c.pointer("/musicResponsiveListItemFlexColumnRenderer/text"))
    })?;
    if raw_title.is_empty() {
        return None;
    }

    let mut extra_parts: Vec<String> = Vec::new();
    for col in flex_cols.iter().skip(1) {
        if let Some(txt) =
            extract_runs_text(col.pointer("/musicResponsiveListItemFlexColumnRenderer/text"))
            && !txt.trim().is_empty()
        {
            extra_parts.push(txt);
        }
    }
    let subtitle = extra_parts.join(" • ");
    if is_non_music_subtitle(&subtitle) {
        return None;
    }

    let (artist, album, mut duration_ms) = parse_ytm_subtitle(&subtitle, default_album);
    if duration_ms == 0
        && let Some(fixed) = item.get("fixedColumns").and_then(Value::as_array)
    {
        for fc in fixed {
            if let Some(txt) =
                extract_runs_text(fc.pointer("/musicResponsiveListItemFixedColumnRenderer/text"))
                && let Some(ms) = parse_clock_ms(&txt)
            {
                duration_ms = ms;
                break;
            }
        }
    }
    if duration_ms == 0
        && let Some(len_txt) = extract_runs_text(item.get("lengthText"))
        && let Some(ms) = parse_clock_ms(&len_txt)
    {
        duration_ms = ms;
    }

    let cleaned = clean_youtube_metadata(
        &strip_bidi_controls(&raw_title),
        &strip_bidi_controls(&artist),
    );
    let thumbnail_url = extract_best_thumbnail(item, Some(vid));
    Some(Track {
        id: format!("yt:video:{vid}"),
        title: cleaned.title,
        artist: cleaned.artist,
        album,
        duration_ms,
        path: None,
        source: TrackSource::YouTubeMusic,
        codec: "YT AAC".to_string(),
        sample_rate: 44_100,
        bit_depth: 16,
        bitrate_kbps: 128,
        isrc: None,
        spotify_id: None,
        youtube_video_id: Some(vid.to_string()),
        thumbnail_url,
        replay_gain_db: 0,
        liked: false,
    })
}

fn parse_two_row_song(item: &Value, default_album: &str) -> Option<Track> {
    let vid = item
        .pointer("/navigationEndpoint/watchEndpoint/videoId")
        .or_else(|| {
            item.pointer("/thumbnailOverlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint/watchEndpoint/videoId")
        })
        .and_then(Value::as_str)?;
    if !is_valid_video_id(vid) {
        return None;
    }
    let raw_title = extract_runs_text(item.get("title"))?;
    let subtitle = extract_runs_text(item.get("subtitle")).unwrap_or_default();
    if is_non_music_subtitle(&subtitle) {
        return None;
    }
    let (artist, album, duration_ms) = parse_ytm_subtitle(&subtitle, default_album);
    let cleaned = clean_youtube_metadata(
        &strip_bidi_controls(&raw_title),
        &strip_bidi_controls(&artist),
    );
    let thumbnail_url = extract_best_thumbnail(item, Some(vid));
    Some(Track {
        id: format!("yt:video:{vid}"),
        title: cleaned.title,
        artist: cleaned.artist,
        album,
        duration_ms,
        path: None,
        source: TrackSource::YouTubeMusic,
        codec: "YT AAC".to_string(),
        sample_rate: 44_100,
        bit_depth: 16,
        bitrate_kbps: 128,
        isrc: None,
        spotify_id: None,
        youtube_video_id: Some(vid.to_string()),
        thumbnail_url,
        replay_gain_db: 0,
        liked: false,
    })
}

fn collect_mood_chips(val: &Value, out: &mut Vec<YtmMoodChip>) {
    if out.len() >= 14 {
        return;
    }
    match val {
        Value::Object(map) => {
            if let Some(chip) = map.get("chipCloudChipRenderer")
                && let Some(title) = extract_runs_text(chip.get("text"))
                && let Some(params) = chip
                    .pointer("/navigationEndpoint/browseEndpoint/params")
                    .and_then(Value::as_str)
                && !params.is_empty()
                && !out.iter().any(|c| c.title.eq_ignore_ascii_case(&title))
            {
                out.push(YtmMoodChip {
                    title,
                    params: params.to_string(),
                });
            }
            for child in map.values() {
                if out.len() >= 14 {
                    break;
                }
                collect_mood_chips(child, out);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                if out.len() >= 14 {
                    break;
                }
                collect_mood_chips(child, out);
            }
        }
        _ => {}
    }
}

pub(crate) fn collect_mood_genre_categories(val: &Value, out: &mut Vec<YtmGenreCategory>) {
    if out.len() >= 80 {
        return;
    }
    match val {
        Value::Object(map) => {
            if let Some(btn) = map.get("musicNavigationButtonRenderer")
                && let Some(title) = extract_runs_text(btn.get("buttonText"))
                && let Some(browse) = btn.pointer("/clickCommand/browseEndpoint")
                && browse.get("browseId").and_then(Value::as_str)
                    == Some("FEmusic_moods_and_genres_category")
                && let Some(params) = browse.get("params").and_then(Value::as_str)
                && !params.is_empty()
                && !out.iter().any(|c| c.params == params)
            {
                out.push(YtmGenreCategory {
                    title,
                    params: params.to_string(),
                });
            }
            for child in map.values() {
                if out.len() >= 80 {
                    break;
                }
                collect_mood_genre_categories(child, out);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                if out.len() >= 80 {
                    break;
                }
                collect_mood_genre_categories(child, out);
            }
        }
        _ => {}
    }
}

fn classify_page_type(page_type: Option<&str>, browse_id: Option<&str>) -> YtmCardKind {
    if let Some(pt) = page_type {
        if pt.contains("ALBUM") {
            return YtmCardKind::Album;
        }
        if pt.contains("ARTIST") {
            return YtmCardKind::Artist;
        }
        if pt.contains("PLAYLIST") {
            return YtmCardKind::Playlist;
        }
    }
    if let Some(bid) = browse_id {
        if bid.starts_with("MPREb_") || bid.starts_with("OLAK5uy_") {
            return YtmCardKind::Album;
        }
        if bid.starts_with("UC") {
            return YtmCardKind::Artist;
        }
        if bid.starts_with("VL") || bid.starts_with("PL") || bid.starts_with("RD") {
            return YtmCardKind::Playlist;
        }
    }
    YtmCardKind::Song
}

fn parse_two_row_card(item: &Value) -> Option<YtmShelfCard> {
    let title = extract_runs_text(item.get("title"))?;
    let subtitle = extract_runs_text(item.get("subtitle")).unwrap_or_default();
    let browse_id = item
        .pointer("/navigationEndpoint/browseEndpoint/browseId")
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(ToOwned::to_owned);
    let page_type = item
        .pointer("/navigationEndpoint/browseEndpoint/browseEndpointContextSupportedConfigs/browseEndpointContextMusicConfig/pageType")
        .and_then(Value::as_str);
    let video_id = item
        .pointer("/navigationEndpoint/watchEndpoint/videoId")
        .or_else(|| {
            item.pointer("/thumbnailOverlay/musicItemThumbnailOverlayRenderer/content/musicPlayButtonRenderer/playNavigationEndpoint/watchEndpoint/videoId")
        })
        .and_then(Value::as_str)
        .filter(|v| is_valid_video_id(v))
        .map(ToOwned::to_owned);
    let playlist_id = item
        .pointer("/navigationEndpoint/watchPlaylistEndpoint/playlistId")
        .or_else(|| item.pointer("/navigationEndpoint/watchEndpoint/playlistId"))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty());

    let resolved_browse = browse_id.or_else(|| {
        playlist_id.map(|pid| {
            if pid.starts_with("VL") {
                pid.to_string()
            } else {
                format!("VL{pid}")
            }
        })
    });

    if resolved_browse.is_none() && video_id.is_none() {
        return None;
    }

    let kind = if video_id.is_some() && page_type.is_none() && resolved_browse.is_none() {
        YtmCardKind::Song
    } else {
        classify_page_type(page_type, resolved_browse.as_deref())
    };
    let thumbnail_url = extract_best_thumbnail(item, video_id.as_deref());
    let id = resolved_browse
        .clone()
        .or_else(|| video_id.as_ref().map(|v| format!("yt:video:{v}")))
        .unwrap_or_else(|| title.clone());

    Some(YtmShelfCard {
        id,
        title,
        subtitle,
        kind,
        browse_id: resolved_browse,
        video_id,
        thumbnail_url,
    })
}

fn collect_home_shelves(
    val: &Value,
    quick_picks: &mut Vec<Track>,
    seen_tracks: &mut HashSet<String>,
    shelves: &mut Vec<YtmHomeShelf>,
) {
    match val {
        Value::Object(map) => {
            if let Some(carousel) = map.get("musicCarouselShelfRenderer") {
                let shelf_title = extract_runs_text(
                    carousel.pointer("/header/musicCarouselShelfBasicHeaderRenderer/title"),
                )
                .unwrap_or_default();
                let mut cards = Vec::new();
                if let Some(contents) = carousel.get("contents").and_then(Value::as_array) {
                    for entry in contents {
                        if let Some(resp) = entry.get("musicResponsiveListItemRenderer")
                            && let Some(track) = parse_responsive_item(resp, &shelf_title)
                            && seen_tracks
                                .insert(track.youtube_video_id.clone().unwrap_or_default())
                        {
                            quick_picks.push(track);
                        }
                        if let Some(two_row) = entry.get("musicTwoRowItemRenderer") {
                            if let Some(track) = parse_two_row_song(two_row, &shelf_title)
                                && seen_tracks
                                    .insert(track.youtube_video_id.clone().unwrap_or_default())
                            {
                                quick_picks.push(track);
                            }
                            if let Some(card) = parse_two_row_card(two_row)
                                && card.thumbnail_url.is_some()
                                && !cards.iter().any(|c: &YtmShelfCard| c.id == card.id)
                            {
                                cards.push(card);
                            }
                        }
                    }
                }
                if !shelf_title.is_empty()
                    && !cards.is_empty()
                    && shelves.len() < 24
                    && !shelves
                        .iter()
                        .any(|s| s.title.eq_ignore_ascii_case(&shelf_title))
                {
                    shelves.push(YtmHomeShelf {
                        title: shelf_title,
                        cards,
                    });
                }
            }
            for child in map.values() {
                collect_home_shelves(child, quick_picks, seen_tracks, shelves);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                collect_home_shelves(child, quick_picks, seen_tracks, shelves);
            }
        }
        _ => {}
    }
}

fn extract_browse_header(val: &Value) -> (String, String, String, Option<String>) {
    match val {
        Value::Object(map) => {
            for key in [
                "musicResponsiveHeaderRenderer",
                "musicDetailHeaderRenderer",
                "musicImmersiveHeaderRenderer",
                "musicVisualHeaderRenderer",
            ] {
                if let Some(hdr) = map.get(key) {
                    let title = extract_runs_text(hdr.get("title")).unwrap_or_default();
                    let subtitle = extract_runs_text(hdr.get("subtitle"))
                        .or_else(|| extract_runs_text(hdr.get("secondSubtitle")))
                        .unwrap_or_default();
                    let desc =
                        extract_runs_text(hdr.get("description"))
                            .or_else(|| {
                                extract_runs_text(hdr.pointer(
                                    "/description/musicDescriptionShelfRenderer/description",
                                ))
                            })
                            .unwrap_or_default();
                    let thumb = extract_best_thumbnail(hdr, None);
                    if !title.is_empty() {
                        return (title, subtitle, desc, thumb);
                    }
                }
            }
            for child in map.values() {
                let res = extract_browse_header(child);
                if !res.0.is_empty() {
                    return res;
                }
            }
            (String::new(), String::new(), String::new(), None)
        }
        Value::Array(arr) => {
            for child in arr {
                let res = extract_browse_header(child);
                if !res.0.is_empty() {
                    return res;
                }
            }
            (String::new(), String::new(), String::new(), None)
        }
        _ => (String::new(), String::new(), String::new(), None),
    }
}

fn collect_radio_panel_items(
    val: &Value,
    limit: usize,
    seen: &mut HashSet<String>,
    out: &mut Vec<Track>,
) {
    if out.len() >= limit {
        return;
    }
    match val {
        Value::Object(map) => {
            if let Some(panel) = map.get("playlistPanelVideoRenderer")
                && let Some(vid) = panel.get("videoId").and_then(Value::as_str)
                && is_valid_video_id(vid)
                && seen.insert(vid.to_string())
                && let Some(raw_title) = extract_runs_text(panel.get("title"))
            {
                let long_sub = extract_runs_text(panel.get("longBylineText")).unwrap_or_default();
                let short_sub = extract_runs_text(panel.get("shortBylineText")).unwrap_or_default();
                let (mut artist, mut album, mut dur_ms) =
                    parse_ytm_subtitle(&long_sub, "YouTube Music Radio");
                if (artist == "YouTube Music" || artist.is_empty()) && !short_sub.is_empty() {
                    let (sa, _, s_dur) = parse_ytm_subtitle(&short_sub, "YouTube Music Radio");
                    if !sa.is_empty() && sa != "YouTube Music" {
                        artist = sa;
                    }
                    if dur_ms == 0 {
                        dur_ms = s_dur;
                    }
                    if album == "YouTube Music Radio" {
                        album = "Single".to_string();
                    }
                }
                if dur_ms == 0
                    && let Some(len_txt) = extract_runs_text(panel.get("lengthText"))
                    && let Some(ms) = parse_clock_ms(&len_txt)
                {
                    dur_ms = ms;
                }
                let raw_clean = strip_bidi_controls(&raw_title);
                let artist_clean = strip_bidi_controls(&artist);
                let cleaned = clean_youtube_metadata(&raw_clean, &artist_clean);
                let thumb = extract_best_thumbnail(panel, Some(vid));
                out.push(Track {
                    id: format!("yt:video:{vid}"),
                    title: cleaned.title,
                    artist: cleaned.artist,
                    album,
                    duration_ms: dur_ms,
                    path: None,
                    source: TrackSource::YouTubeMusic,
                    codec: "YT AAC".to_string(),
                    sample_rate: 44_100,
                    bit_depth: 16,
                    bitrate_kbps: 128,
                    isrc: None,
                    spotify_id: None,
                    youtube_video_id: Some(vid.to_string()),
                    thumbnail_url: thumb,
                    replay_gain_db: 0,
                    liked: false,
                });
            }
            for child in map.values() {
                if out.len() >= limit {
                    break;
                }
                collect_radio_panel_items(child, limit, seen, out);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                if out.len() >= limit {
                    break;
                }
                collect_radio_panel_items(child, limit, seen, out);
            }
        }
        _ => {}
    }
}

fn collect_search_cards(
    val: &Value,
    limit: usize,
    seen: &mut HashSet<String>,
    out: &mut Vec<YtmShelfCard>,
) {
    if out.len() >= limit {
        return;
    }
    match val {
        Value::Object(map) => {
            if let Some(card_shelf) = map.get("musicCardShelfRenderer")
                && let Some(bid) = card_shelf
                    .pointer("/title/runs/0/navigationEndpoint/browseEndpoint/browseId")
                    .or_else(|| card_shelf.pointer("/onTap/browseEndpoint/browseId"))
                    .and_then(Value::as_str)
                && !bid.is_empty()
                && seen.insert(bid.to_string())
                && let Some(title) = extract_runs_text(card_shelf.get("title"))
            {
                let subtitle = extract_runs_text(card_shelf.get("subtitle")).unwrap_or_default();
                let page_type = card_shelf
                    .pointer("/title/runs/0/navigationEndpoint/browseEndpoint/browseEndpointContextSupportedConfigs/browseEndpointContextMusicConfig/pageType")
                    .and_then(Value::as_str);
                let kind = classify_page_type(page_type, Some(bid));
                if kind != YtmCardKind::Song {
                    out.push(YtmShelfCard {
                        id: bid.to_string(),
                        title,
                        subtitle,
                        kind,
                        browse_id: Some(bid.to_string()),
                        video_id: None,
                        thumbnail_url: extract_best_thumbnail(card_shelf, None),
                    });
                }
            }
            if let Some(resp) = map.get("musicResponsiveListItemRenderer")
                && let Some(bid) = resp
                    .pointer("/navigationEndpoint/browseEndpoint/browseId")
                    .and_then(Value::as_str)
                && !bid.is_empty()
                && seen.insert(bid.to_string())
            {
                let page_type = resp
                    .pointer("/navigationEndpoint/browseEndpoint/browseEndpointContextSupportedConfigs/browseEndpointContextMusicConfig/pageType")
                    .and_then(Value::as_str);
                let kind = classify_page_type(page_type, Some(bid));
                if kind != YtmCardKind::Song
                    && let Some(flex) = resp.get("flexColumns").and_then(Value::as_array)
                    && let Some(title) = flex.first().and_then(|c| {
                        extract_runs_text(
                            c.pointer("/musicResponsiveListItemFlexColumnRenderer/text"),
                        )
                    })
                {
                    let subtitle = flex
                        .get(1)
                        .and_then(|c| {
                            extract_runs_text(
                                c.pointer("/musicResponsiveListItemFlexColumnRenderer/text"),
                            )
                        })
                        .unwrap_or_default();
                    out.push(YtmShelfCard {
                        id: bid.to_string(),
                        title,
                        subtitle,
                        kind,
                        browse_id: Some(bid.to_string()),
                        video_id: None,
                        thumbnail_url: extract_best_thumbnail(resp, None),
                    });
                }
            }
            if let Some(two_row) = map.get("musicTwoRowItemRenderer")
                && let Some(card) = parse_two_row_card(two_row)
                && card.kind != YtmCardKind::Song
                && seen.insert(card.id.clone())
            {
                out.push(card);
            }
            for child in map.values() {
                if out.len() >= limit {
                    break;
                }
                collect_search_cards(child, limit, seen, out);
            }
        }
        Value::Array(arr) => {
            for child in arr {
                if out.len() >= limit {
                    break;
                }
                collect_search_cards(child, limit, seen, out);
            }
        }
        _ => {}
    }
}

fn parse_ytm_subtitle(subtitle: &str, default_album: &str) -> (String, String, u64) {
    let parts: Vec<&str> = subtitle
        .split('•')
        .map(str::trim)
        .filter(|p| !p.is_empty())
        .collect();

    let mut artist = String::new();
    let mut album = String::new();
    let mut duration_ms = 0u64;
    let mut is_video = false;
    let mut is_song = false;

    for part in parts {
        let lower = part.to_ascii_lowercase();
        if lower == "video" {
            is_video = true;
            continue;
        }
        if lower == "song" || lower == "single" {
            is_song = true;
            continue;
        }
        if lower == "ep" || lower == "e" || lower == "explicit" {
            continue;
        }
        if let Some(ms) = parse_clock_ms(part) {
            duration_ms = ms;
            continue;
        }
        if lower.ends_with("plays")
            || lower.ends_with("views")
            || lower.ends_with("views.")
            || lower.contains("monthly audience")
            || lower.contains("subscribers")
            || lower.contains("listeners")
        {
            continue;
        }
        let cleaned = part.trim_matches(|c: char| matches!(c, ' ' | ':' | '-' | '|'));
        if cleaned.is_empty() {
            continue;
        }
        if artist.is_empty() {
            artist = cleaned.to_string();
        } else if album.is_empty() {
            album = cleaned.to_string();
        }
    }

    if artist.is_empty() {
        artist = "YouTube Music".to_string();
    }
    if album.is_empty() {
        album = if default_album == "YouTube Music" {
            if is_video {
                "Music Video".to_string()
            } else if is_song {
                "Single".to_string()
            } else {
                default_album.to_string()
            }
        } else {
            default_album.to_string()
        };
    }
    (artist, album, duration_ms)
}

fn extract_runs_text(v: Option<&Value>) -> Option<String> {
    let v = v?;
    if let Some(s) = v.get("simpleText").and_then(Value::as_str) {
        let t = s.trim();
        if !t.is_empty() {
            return Some(t.to_string());
        }
    }
    if let Some(runs) = v.get("runs").and_then(Value::as_array) {
        let joined: String = runs
            .iter()
            .filter_map(|r| r.get("text").and_then(Value::as_str))
            .collect();
        let t = joined.trim();
        if !t.is_empty() {
            return Some(t.to_string());
        }
    }
    None
}

fn parse_clock_ms(text: &str) -> Option<u64> {
    let mut parts = text
        .trim()
        .split(':')
        .filter_map(|p| p.trim().parse::<u64>().ok());
    let a = parts.next()?;
    let b = parts.next()?;
    match (parts.next(), parts.next()) {
        (None, None) => Some(a.saturating_mul(60).saturating_add(b).saturating_mul(1_000)),
        (Some(c), None) => Some(
            a.saturating_mul(3_600)
                .saturating_add(b.saturating_mul(60))
                .saturating_add(c)
                .saturating_mul(1_000),
        ),
        _ => None,
    }
}

fn clean_ytm_playlist_id(raw: &str) -> Option<&str> {
    let stripped = raw
        .trim()
        .strip_prefix("ytm:pl:")
        .or_else(|| raw.trim().strip_prefix("yt:playlist:"))
        .unwrap_or(raw.trim());
    let no_vl = stripped.strip_prefix("VL").unwrap_or(stripped);
    if no_vl.is_empty()
        || no_vl.eq_ignore_ascii_case("LM")
        || no_vl.len() > 128
        || !no_vl
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
    {
        return None;
    }
    Some(no_vl)
}

/// Create a private playlist directly on the signed-in YouTube Music account via InnerTube
/// `playlist/create`, returning Ferric's canonical synced ID (`ytm:pl:VL<id>`).
pub fn create_ytm_playlist(
    session: &YtmSession,
    title: &str,
    description: &str,
    video_ids: &[String],
) -> ProviderResult<String> {
    if !session.is_signed_in() {
        return Err(ProviderError::Http(
            "Sign in to YouTube Music to save playlists to your account".to_string(),
        ));
    }
    let clean_title = title.trim();
    if clean_title.is_empty() {
        return Err(ProviderError::Metadata(
            "Playlist title cannot be empty".to_string(),
        ));
    }
    let clean_vids: Vec<String> = video_ids
        .iter()
        .map(|v| v.trim())
        .filter(|v| is_valid_video_id(v))
        .map(ToOwned::to_owned)
        .collect();
    let mut body = json!({
        "context": web_remix_context(session),
        "title": clean_title,
        "description": description.trim(),
        "privacyStatus": "PRIVATE",
    });
    if !clean_vids.is_empty() {
        body["videoIds"] = json!(&clean_vids[..clean_vids.len().min(100)]);
    }
    let resp = post_ytm_json_fast("playlist/create", &body, session)?;
    let pid = resp
        .get("playlistId")
        .and_then(Value::as_str)
        .and_then(clean_ytm_playlist_id)
        .ok_or_else(|| {
            ProviderError::Metadata("YouTube Music did not return a playlistId".to_string())
        })?;
    let canonical = format!("ytm:pl:VL{pid}");
    if clean_vids.len() > 100
        && let Err(err) = add_videos_to_ytm_playlist(session, &canonical, &clean_vids[100..])
    {
        // Best-effort cleanup so a chunk failure never leaves a partial orphan playlist on YTM.
        let _ = delete_ytm_playlist(session, &canonical);
        return Err(err);
    }
    Ok(canonical)
}

/// Append one or more video IDs to an existing playlist on the signed-in YouTube Music account.
pub fn add_videos_to_ytm_playlist(
    session: &YtmSession,
    playlist_id: &str,
    video_ids: &[String],
) -> ProviderResult<()> {
    if !session.is_signed_in() {
        return Err(ProviderError::Http(
            "YouTube Music sign-in required".to_string(),
        ));
    }
    let Some(pid) = clean_ytm_playlist_id(playlist_id) else {
        return Err(ProviderError::Metadata(
            "Invalid YouTube playlist ID".to_string(),
        ));
    };
    let actions: Vec<Value> = video_ids
        .iter()
        .map(String::as_str)
        .filter(|v| is_valid_video_id(v))
        .map(|vid| {
            json!({
                "action": "ACTION_ADD_VIDEO",
                "addedVideoId": vid,
            })
        })
        .collect();
    if actions.is_empty() {
        return Ok(());
    }
    for chunk in actions.chunks(50) {
        let body = json!({
            "context": web_remix_context(session),
            "playlistId": pid,
            "actions": chunk,
        });
        let _ = post_ytm_json_fast("browse/edit_playlist", &body, session)?;
    }
    Ok(())
}

/// Remove a video from an existing playlist on the signed-in YouTube Music account.
pub fn remove_video_from_ytm_playlist(
    session: &YtmSession,
    playlist_id: &str,
    video_id: &str,
) -> ProviderResult<()> {
    if !session.is_signed_in() || !is_valid_video_id(video_id) {
        return Ok(());
    }
    let Some(pid) = clean_ytm_playlist_id(playlist_id) else {
        return Ok(());
    };
    let body = json!({
        "context": web_remix_context(session),
        "playlistId": pid,
        "actions": [{
            "action": "ACTION_REMOVE_VIDEO_BY_VIDEO_ID",
            "removedVideoId": video_id,
        }],
    });
    let _ = post_ytm_json_fast("browse/edit_playlist", &body, session)?;
    Ok(())
}

/// Mirror playlist deduplication to a signed-in YouTube Music playlist via delta removals:
/// - Dropped video IDs absent from `kept_video_ids` are removed directly.
/// - Video IDs duplicated in `original_video_ids` and still in `kept_video_ids` are removed
///   (`ACTION_REMOVE_VIDEO_BY_VIDEO_ID` strips all copies) and then re-added once.
pub fn deduplicate_ytm_playlist_videos(
    session: &YtmSession,
    playlist_id: &str,
    original_video_ids: &[String],
    kept_video_ids: &[String],
) -> ProviderResult<()> {
    if !session.is_signed_in() {
        return Err(ProviderError::Http(
            "YouTube Music sign-in required".to_string(),
        ));
    }
    if clean_ytm_playlist_id(playlist_id).is_none() {
        return Err(ProviderError::Metadata(
            "Invalid YouTube playlist ID".to_string(),
        ));
    }
    let mut orig_counts: std::collections::HashMap<&str, usize> = std::collections::HashMap::new();
    let orig_clean: Vec<&str> = original_video_ids
        .iter()
        .map(String::as_str)
        .map(str::trim)
        .filter(|v| is_valid_video_id(v))
        .collect();
    for &v in &orig_clean {
        *orig_counts.entry(v).or_insert(0) += 1;
    }
    let kept_clean: Vec<&str> = kept_video_ids
        .iter()
        .map(String::as_str)
        .map(str::trim)
        .filter(|v| is_valid_video_id(v))
        .collect();
    let kept_set: HashSet<&str> = kept_clean.iter().copied().collect();

    let mut remove_only = Vec::new();
    let mut seen_removed = HashSet::new();
    for &v in &orig_clean {
        if !kept_set.contains(v) && seen_removed.insert(v) {
            remove_only.push(v);
        }
    }
    let mut readd_once = Vec::new();
    let mut seen_readd = HashSet::new();
    for &v in &kept_clean {
        if orig_counts.get(v).copied().unwrap_or(0) > 1 && seen_readd.insert(v) {
            readd_once.push(v.to_string());
        }
    }
    for vid in remove_only {
        remove_video_from_ytm_playlist(session, playlist_id, vid)?;
    }
    for vid in &readd_once {
        // Remove all copies and immediately restore 1 copy per video ID so a later error never
        // leaves previously processed duplicate tracks permanently deleted.
        remove_video_from_ytm_playlist(session, playlist_id, vid)?;
        add_videos_to_ytm_playlist(session, playlist_id, std::slice::from_ref(vid))?;
    }
    Ok(())
}

/// Rename a playlist on the signed-in YouTube Music account.
pub fn rename_ytm_playlist(
    session: &YtmSession,
    playlist_id: &str,
    new_name: &str,
) -> ProviderResult<()> {
    if !session.is_signed_in() || new_name.trim().is_empty() {
        return Ok(());
    }
    let Some(pid) = clean_ytm_playlist_id(playlist_id) else {
        return Ok(());
    };
    let body = json!({
        "context": web_remix_context(session),
        "playlistId": pid,
        "actions": [{
            "action": "ACTION_SET_PLAYLIST_NAME",
            "playlistName": new_name.trim(),
        }],
    });
    let _ = post_ytm_json_fast("browse/edit_playlist", &body, session)?;
    Ok(())
}

/// Delete a playlist from the signed-in YouTube Music account.
pub fn delete_ytm_playlist(session: &YtmSession, playlist_id: &str) -> ProviderResult<()> {
    if !session.is_signed_in() {
        return Ok(());
    }
    let Some(pid) = clean_ytm_playlist_id(playlist_id) else {
        return Ok(());
    };
    let body = json!({
        "context": web_remix_context(session),
        "playlistId": pid,
    });
    let _ = post_ytm_json_fast("playlist/delete", &body, session)?;
    Ok(())
}

/// Like or unlike a track on the signed-in YouTube Music account.
pub fn set_ytm_track_liked(
    session: &YtmSession,
    video_id: &str,
    liked: bool,
) -> ProviderResult<()> {
    if !session.is_signed_in() || !is_valid_video_id(video_id) {
        return Ok(());
    }
    let endpoint = if liked {
        "like/like"
    } else {
        "like/removelike"
    };
    let body = json!({
        "context": web_remix_context(session),
        "target": { "videoId": video_id },
    });
    let _ = post_ytm_json_fast(endpoint, &body, session)?;
    Ok(())
}

pub fn is_valid_video_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 32
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha1_matches_rfc3174_nist_vector() {
        assert_eq!(sha1_hex(b"abc"), "a9993e364706816aba3e25717850c26c9cd0d89d");
        assert_eq!(sha1_hex(b""), "da39a3ee5e6b4b0d3255bfef95601890afd80709");
        assert_eq!(
            clean_ytm_playlist_id("ytm:pl:VLPLabc_123"),
            Some("PLabc_123")
        );
        assert_eq!(
            clean_ytm_playlist_id("yt:playlist:PLxyz-9"),
            Some("PLxyz-9")
        );
        assert_eq!(clean_ytm_playlist_id("ytm:pl:VLLM"), None);
        assert_eq!(clean_ytm_playlist_id("ytm:pl:../bad"), None);
    }

    #[test]
    fn builds_sapisidhash_and_extracts_cookie() {
        let cookie = "PREF=tz=Asia.Jakarta; SAPISID=abc123/xyz; __Secure-3PAPISID=pref999/key";
        assert_eq!(
            extract_sapisid_from_cookie(cookie).as_deref(),
            Some("pref999/key")
        );
        let auth = build_sapisidhash_header("abc123", YTM_ORIGIN, 1_700_000_000);
        assert!(auth.starts_with("SAPISIDHASH 1700000000_"));
        assert_eq!(auth.len(), "SAPISIDHASH 1700000000_".len() + 40);
    }

    #[test]
    fn personalized_home_ranks_consensus_popular_tracks_and_filters_mismatched_locale() {
        let mk = |vid: &str, title: &str, artist: &str| Track {
            id: format!("yt:video:{vid}"),
            title: title.to_string(),
            artist: artist.to_string(),
            album: "Album".to_string(),
            duration_ms: 210_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 140,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some(vid.to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let taste = YtmHomeTasteProfile {
            top_tracks: vec![
                mk("seed1aaaaaa", "WILDFLOWER", "Billie Eilish"),
                mk("seed2bbbbbb", "Runaway", "AURORA"),
            ],
            top_artists: vec!["Billie Eilish".to_string(), "AURORA".to_string()],
            recent_searches: Vec::new(),
            ..Default::default()
        };
        let locale = dominant_taste_locale(&taste.top_tracks);
        assert_eq!(locale, MusicLocale::GlobalEn);
        let pool1 = vec![
            mk("shared11111", "Sweater Weather", "The Neighbourhood"),
            mk("idspam22222", "Aku Dirimu Dirinya", "Della Monica"),
            mk("solo3333333", "Cinnamon Girl", "Lana Del Rey"),
        ];
        let pool2 = vec![
            mk("solo4444444", "happier", "Olivia Rodrigo"),
            mk("shared11111", "Sweater Weather", "The Neighbourhood"),
        ];
        let ranked = rank_personalized_home_candidates(&[pool1, pool2], &[], &taste, locale, 2);
        assert_eq!(ranked[0].title, "Sweater Weather");
        assert!(!ranked.iter().any(|t| t.title.contains("Aku Dirimu")));
    }

    #[test]
    fn parses_ytm_home_and_search_items_cleanly() {
        let sample = json!({
            "contents": {
                "musicResponsiveListItemRenderer": {
                    "playlistItemData": { "videoId": "E7kHvjvU6JY" },
                    "flexColumns": [
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Hati-Hati di Jalan"}] } } },
                        { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Tulus"}, {"text": " • "}, {"text": "Manusia"}, {"text": " • "}, {"text": "4:02"}] } } }
                    ]
                }
            }
        });
        let mut tracks = Vec::new();
        let mut seen = HashSet::new();
        collect_music_items(&sample, "Discover", 10, &mut seen, &mut tracks);
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].title, "Hati-Hati di Jalan");
        assert_eq!(tracks[0].artist, "Tulus");
        assert_eq!(tracks[0].album, "Manusia");
        assert_eq!(tracks[0].duration_ms, 242_000);
        assert_eq!(tracks[0].youtube_video_id.as_deref(), Some("E7kHvjvU6JY"));
        assert_eq!(
            tracks[0].thumbnail_url.as_deref(),
            Some("https://i.ytimg.com/vi/E7kHvjvU6JY/hqdefault.jpg")
        );
    }

    #[test]
    fn normalizes_google_thumbnails_to_square_jpeg_and_parses_radio_panel() {
        let norm = normalize_ytm_thumbnail_url(
            "https://lh3.googleusercontent.com/abc123XYZ=w60-h60-l90-rj",
        );
        assert_eq!(
            norm,
            "https://lh3.googleusercontent.com/abc123XYZ=w600-h600-l90-rj"
        );
        assert_eq!(
            normalize_ytm_thumbnail_url("https://i.ytimg.com/vi/abc12345678/maxresdefault.jpg"),
            "https://i.ytimg.com/vi/abc12345678/maxresdefault.jpg"
        );
        assert_eq!(
            normalize_ytm_thumbnail_url("https://i.ytimg.com/vi/abc12345678/mqdefault.jpg?sqp=xyz"),
            "https://i.ytimg.com/vi/abc12345678/hqdefault.jpg"
        );
        assert_eq!(
            normalize_ytm_thumbnail_url("https://i9.ytimg.com/vi/abc12345678/default.jpg"),
            "https://i9.ytimg.com/vi/abc12345678/hqdefault.jpg"
        );

        let radio_sample = json!({
            "contents": {
                "playlistPanelVideoRenderer": {
                    "videoId": "abc12345678",
                    "title": { "runs": [{"text": "Monokrom"}] },
                    "longBylineText": { "runs": [{"text": "Tulus"}, {"text": " • "}, {"text": "Monokrom"}] },
                    "lengthText": { "runs": [{"text": "3:35"}] },
                    "thumbnail": { "thumbnails": [{ "url": "https://lh3.googleusercontent.com/cover99=w120-h120-l90-rj", "width": 120 }] }
                }
            }
        });
        let mut tracks = Vec::new();
        let mut seen = HashSet::new();
        collect_radio_panel_items(&radio_sample, 10, &mut seen, &mut tracks);
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].title, "Monokrom");
        assert_eq!(tracks[0].artist, "Tulus");
        assert_eq!(tracks[0].duration_ms, 215_000);
        assert_eq!(
            tracks[0].thumbnail_url.as_deref(),
            Some("https://lh3.googleusercontent.com/cover99=w600-h600-l90-rj")
        );
    }

    #[test]
    fn filters_podcast_episodes_and_labels_music_videos() {
        let sample = json!({
            "items": [
                {
                    "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "mX24T1uzsKI" },
                        "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Podcast Episode Title"}] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Episode • Nov 2 • Business Podcast"}] } } }
                        ]
                    }
                },
                {
                    "musicResponsiveListItemRenderer": {
                        "playlistItemData": { "videoId": "yWHrYNP6j4k" },
                        "flexColumns": [
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "STAY"}] } } },
                            { "musicResponsiveListItemFlexColumnRenderer": { "text": { "runs": [{"text": "Video • Justin Bieber & The Kid LAROI • 283M views"}] } } }
                        ]
                    }
                }
            ]
        });
        let mut tracks = Vec::new();
        let mut seen = HashSet::new();
        collect_music_items(&sample, "YouTube Music", 10, &mut seen, &mut tracks);
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].title, "STAY");
        assert_eq!(tracks[0].artist, "Justin Bieber & The Kid LAROI");
        assert_eq!(tracks[0].album, "Music Video");
    }

    #[test]
    fn radio_locale_and_coherence_filter_keeps_english_queues_clean() {
        assert_eq!(
            detect_track_locale("STAY", "The Kid LAROI & Justin Bieber", "F*CK LOVE 3"),
            MusicLocale::GlobalEn
        );
        assert_eq!(
            detect_track_locale("Hati-Hati di Jalan", "Tulus", "Manusia"),
            MusicLocale::Indonesian
        );
        assert_eq!(
            detect_track_locale("Runaway", "AURORA", "All My Demons Greeting Me as a Friend"),
            MusicLocale::GlobalEn
        );

        let make = |id: &str, title: &str, artist: &str, album: &str| Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: album.to_string(),
            duration_ms: 200_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "YT AAC".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some(id.to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let mixed = vec![
            make("s1", "Diva", "The Kid LAROI", "F*CK LOVE"),
            make("s2", "WRONG", "The Kid LAROI", "F*CK LOVE"),
            make("s3", "SPEED DEMON", "Justin Bieber", "Justice"),
            make("s4", "Stay", "Mini Pop Kids", "Mini Pop Kids 19"),
            make("s5", "Stay (Remix)", "Tanner Patrick", "Single"),
            make("s6", "STAY +4Key No Vocal", "STAY +4Key", "Karaoke"),
            make(
                "s7",
                "Stay (Extended)",
                "The Kid LAROI & Justin Bieber",
                "Single",
            ),
            make("a", "Blinding Lights", "The Weeknd", "After Hours"),
            make("a2", "Starboy", "The Weeknd", "Starboy"),
            make("b", "Hati-Hati di Jalan", "Tulus", "Manusia"),
            make("c", "STAY (Sped Up)", "TikTok Remix", "Single"),
            make("d", "As It Was", "Harry Styles", "Harry's House"),
        ];
        let out = filter_coherent_radio_tracks(
            MusicLocale::GlobalEn,
            "STAY",
            "The Kid LAROI & Justin Bieber",
            mixed,
            10,
        );
        // Only 1 song per artist, 0 same-song covers/pitch-shifts, and non-seed artist at #1
        assert_eq!(out.len(), 3);
        assert_eq!(out[0].title, "Blinding Lights");
        assert_eq!(out[1].title, "As It Was");
        assert_eq!(out[2].title, "Diva");
    }

    #[test]
    fn music_video_candidate_scoring_picks_official_mv_over_unrelated_or_ugc() {
        let unrelated = MusicVideoCandidate {
            video_id: "U68MJz9DrI4".to_string(),
            title: "Wake Up in the Sky".to_string(),
            subtitle: "Gucci Mane, Bruno Mars & Kodak Black • 697M views • 3:27".to_string(),
            is_omv: true,
            duration_ms: 207_000,
        };
        let official_mv = MusicVideoCandidate {
            video_id: "PMivT7MJ41M".to_string(),
            title: "That's What I Like".to_string(),
            subtitle: "Bruno Mars • 2.5B views • 3:31".to_string(),
            is_omv: true,
            duration_ms: 211_000,
        };
        let slowed_ugc = MusicVideoCandidate {
            video_id: "slowed12345".to_string(),
            title: "Bruno Mars - That's What I Like (Slowed + Reverb Lyrics)".to_string(),
            subtitle: "Random Channel • 40K views • 4:10".to_string(),
            is_omv: false,
            duration_ms: 250_000,
        };

        let s_unrel =
            score_music_video_candidate(&unrelated, "Bruno Mars", "That's What I Like", 206_000);
        let s_omv =
            score_music_video_candidate(&official_mv, "Bruno Mars", "That's What I Like", 206_000);
        let s_ugc =
            score_music_video_candidate(&slowed_ugc, "Bruno Mars", "That's What I Like", 206_000);
        assert!(
            s_unrel < 0,
            "unrelated song must be rejected (got {s_unrel})"
        );
        assert!(s_omv > 200, "official OMV must score high (got {s_omv})");
        assert!(
            s_omv > s_ugc + 150,
            "official OMV must crush slowed/lyrics UGC ({s_omv} vs {s_ugc})"
        );
    }

    #[test]
    fn algorithmic_stations_preserve_multilocale_diversity_and_zero_consecutive_artists() {
        let make =
            |id: &str, title: &str, artist: &str, album: &str, thumb: &str, liked: bool| Track {
                id: id.to_string(),
                title: title.to_string(),
                artist: artist.to_string(),
                album: album.to_string(),
                duration_ms: 210_000,
                path: None,
                source: TrackSource::YouTubeMusic,
                codec: "YT AAC".to_string(),
                sample_rate: 44_100,
                bit_depth: 16,
                bitrate_kbps: 128,
                isrc: None,
                spotify_id: None,
                youtube_video_id: Some(format!("{id:0<11}")),
                thumbnail_url: Some(thumb.to_string()),
                replay_gain_db: 0,
                liked,
            };
        let lib = vec![
            make(
                "t1",
                "Kill Bill",
                "SZA",
                "SOS",
                "https://i.scdn.co/image/sza",
                true,
            ),
            make(
                "t2",
                "Blinding Lights",
                "The Weeknd",
                "After Hours",
                "https://i.scdn.co/image/wknd",
                true,
            ),
            make(
                "t3",
                "Golden Hour",
                "JVKE",
                "this is what ____ feels like",
                "https://i.scdn.co/image/jvke",
                true,
            ),
            make(
                "t4",
                "Akad",
                "Payung Teduh",
                "Ruang Tunggu",
                "https://i.scdn.co/image/payung",
                true,
            ),
            make(
                "t5",
                "Hati-Hati di Jalan",
                "Tulus",
                "Manusia",
                "https://i.scdn.co/image/tulus",
                true,
            ),
            make(
                "t6",
                "Gurenge",
                "LiSA",
                "LEO-NiNE",
                "https://i.scdn.co/image/lisa",
                true,
            ),
            make(
                "t7",
                "From The Start",
                "Laufey",
                "Bewitched",
                "https://i.scdn.co/image/laufey",
                false,
            ),
        ];
        let taste = YtmHomeTasteProfile {
            top_tracks: lib[..4].to_vec(),
            top_artists: vec!["SZA".into(), "The Weeknd".into(), "Payung Teduh".into()],
            recent_searches: Vec::new(),
            ..Default::default()
        };
        let stations = build_algorithmic_recommended_stations(&taste, &lib, &[], 6);
        assert_eq!(stations.len(), 6);
        // Must surface both English and Indonesian stations in the first 6 cards
        assert!(stations.iter().any(|s| s.seed_artist == "Payung Teduh"));
        assert!(stations.iter().any(|s| s.seed_artist == "SZA"));
        // Every station has "With ..." subtitle and non-repeating adjacent pastel colors
        for win in stations.windows(2) {
            assert_ne!(win[0].palette_idx, win[1].palette_idx);
        }
        assert!(stations[0].subtitle.starts_with("With "));

        // Interleaver must prevent back-to-back same artist
        let clumped = vec![
            make(
                "a1",
                "Song 1",
                "JVKE",
                "A",
                "https://i.scdn.co/image/1",
                false,
            ),
            make(
                "a2",
                "Song 2",
                "JVKE",
                "A",
                "https://i.scdn.co/image/2",
                false,
            ),
            make(
                "a3",
                "Song 3",
                "JVKE",
                "A",
                "https://i.scdn.co/image/3",
                false,
            ),
            make(
                "b1",
                "Song 4",
                "d4vd",
                "B",
                "https://i.scdn.co/image/4",
                false,
            ),
            make(
                "c1",
                "Song 5",
                "MAX",
                "C",
                "https://i.scdn.co/image/5",
                false,
            ),
        ];
        let seq = interleave_station_tracks(clumped, 5);
        assert_eq!(seq.len(), 5);
        for win in seq.windows(2) {
            assert_ne!(
                primary_artist_key(&win[0].artist),
                primary_artist_key(&win[1].artist)
            );
        }

        // Rotation epoch must produce genuinely different leading station order on Refresh
        let rotated = build_algorithmic_recommended_stations_rotated(&taste, &lib, &[], 6, 1);
        assert_eq!(rotated.len(), 6);
        assert_ne!(stations[0].seed_artist, rotated[0].seed_artist);
    }

    #[test]
    fn refresh_algorithm_handles_cjk_locale_exclusions_multilocale_indonesian_and_noisy_cast() {
        // 1. Kanji-only artist names must be classified as Japanese
        assert_eq!(
            detect_track_locale("IRIS OUT", "米津玄師", "IRIS OUT"),
            MusicLocale::Japanese
        );

        let make = |id: &str, title: &str, artist: &str, album: &str| Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: album.to_string(),
            duration_ms: 210_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "YT OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 148,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some(format!("{id:0<11}")),
            thumbnail_url: Some(format!("https://i.scdn.co/image/{id}")),
            replay_gain_db: 0,
            liked: false,
        };

        // 2. Bilingual English + Indonesian taste must retain Indonesian candidates while
        // demoting excluded_track_ids strictly behind unseen tracks on fresh_seed Refresh.
        let taste = YtmHomeTasteProfile {
            top_tracks: vec![
                make("e1", "Sweater Weather", "The Neighbourhood", "I Love You."),
                make("e2", "End of Beginning", "Djo", "DECIDE"),
                make("e3", "Notion", "The Rare Occasions", "Notion"),
                make("id1", "Akad", "Payung Teduh", "Ruang Tunggu"),
                make("id2", "Hati-Hati di Jalan", "Tulus", "Manusia"),
            ],
            top_artists: vec![
                "The Neighbourhood".into(),
                "Djo".into(),
                "Payung Teduh".into(),
                "Tulus".into(),
            ],
            excluded_track_ids: ["old1", "old2"].into_iter().map(str::to_string).collect(),
            excluded_artists: ["sza", "the weeknd"]
                .into_iter()
                .map(str::to_string)
                .collect(),
            ..Default::default()
        };
        assert!(taste_includes_locale(&taste, MusicLocale::Indonesian));

        let pools = vec![
            vec![
                make("old1", "Old Song One", "The Neighbourhood", "I Love You."),
                make("old2", "Old Song Two", "Djo", "DECIDE"),
                make(
                    "new_id",
                    "Untuk Perempuan Yang Sedang Di Pelukan",
                    "Payung Teduh",
                    "Dunia Batas",
                ),
                make(
                    "new_en",
                    "505",
                    "Arctic Monkeys",
                    "Favourite Worst Nightmare",
                ),
            ],
            vec![
                make("old1", "Old Song One", "The Neighbourhood", "I Love You."),
                make(
                    "new_en2",
                    "Apocalypse",
                    "Cigarettes After Sex",
                    "Cigarettes After Sex",
                ),
            ],
        ];
        let ranked = rank_personalized_home_candidates_ex(
            &pools,
            &[],
            &taste,
            MusicLocale::GlobalEn,
            1,
            true,
        );
        assert!(
            ranked.iter().any(|t| t.id == "new_id"),
            "Indonesian taste tracks must not be dropped when user has Indonesian library tracks"
        );
        let first_old_pos = ranked
            .iter()
            .position(|t| t.id == "old1" || t.id == "old2")
            .unwrap_or(ranked.len());
        let last_new_pos = ranked
            .iter()
            .rposition(|t| t.id.starts_with("new_"))
            .unwrap_or(0);
        assert!(
            last_new_pos < first_old_pos,
            "All unseen candidates must rank ahead of excluded_track_ids on Refresh (last_new={last_new_pos}, first_old={first_old_pos})"
        );

        // 3. Stations refresh must exclude recently shown artists and filter noisy anime cast strings
        let lib = vec![
            make("s1", "Kill Bill", "SZA", "SOS"),
            make("s2", "Blinding Lights", "The Weeknd", "After Hours"),
            make("s3", "505", "Arctic Monkeys", "FWN"),
            make("s4", "Golden Hour", "JVKE", "Single"),
            make("s5", "Akad", "Payung Teduh", "Ruang Tunggu"),
            make("s6", "Monokrom", "Tulus", "Monokrom"),
            make("s7", "Apocalypse", "Cigarettes After Sex", "CAS"),
            make("s8", "Runaway", "AURORA", "Single"),
            make(
                "noisy",
                "Seishun Satsubatsuron",
                "3年E組うた担(渚&茅野&業&磯貝&前原)",
                "OST",
            ),
        ];
        let stations = build_algorithmic_recommended_stations_rotated(&taste, &lib, &[], 5, 2);
        assert!(!stations.is_empty());
        assert!(
            !stations.iter().any(|s| s.seed_artist.contains("3年E組")),
            "Noisy low-score anime cast label must be filtered out of Recommended Stations"
        );
        for st in stations.iter().take(4) {
            let norm = primary_artist_key(&st.seed_artist).to_ascii_lowercase();
            assert!(
                !taste.excluded_artists.contains(&norm),
                "Recently shown station artist '{norm}' should be excluded when fresh artists exist"
            );
        }
    }

    #[test]
    fn find_youtube_account_id_prefers_email_or_channel_handle_over_display_name() {
        let menu_email = json!({
            "actions": [{
                "openPopupAction": {
                    "popup": {
                        "multiPageMenuRenderer": {
                            "header": {
                                "activeAccountHeaderRenderer": {
                                    "accountName": { "simpleText": "Rafly Display" },
                                    "email": { "simpleText": "Rafly@Example.COM" },
                                    "channelHandle": { "simpleText": "@raflyhandle" }
                                }
                            }
                        }
                    }
                }
            }]
        });
        assert_eq!(
            find_youtube_account_id(&menu_email).as_deref(),
            Some("rafly@example.com")
        );

        let menu_handle = json!({
            "activeAccountHeaderRenderer": {
                "accountName": { "simpleText": "Rafly Display" },
                "channelHandle": { "simpleText": "@RaflyHandle" }
            }
        });
        assert_eq!(
            find_youtube_account_id(&menu_handle).as_deref(),
            Some("@raflyhandle")
        );

        let menu_uc = json!({
            "activeAccountHeaderRenderer": {
                "accountName": { "simpleText": "Rafly Display" }
            },
            "endpoint": { "browseEndpoint": { "browseId": "UC1234567890abcdef" } }
        });
        assert_eq!(
            find_youtube_account_id(&menu_uc).as_deref(),
            Some("uc1234567890abcdef")
        );
    }

    #[test]
    fn low_quality_radio_candidate_filters_compilations_and_playlists() {
        assert!(is_low_quality_radio_candidate(
            "Bruno Mars | Top Songs 2024 Playlist",
            "Music9910",
            "Natalie",
            0,
        ));
        assert!(is_low_quality_radio_candidate(
            "Best Songs & Late Night Songs | Essential",
            "Essential Mix 2026 JVKE",
            "Natalie",
            0,
        ));
        assert!(is_low_quality_radio_candidate(
            "[Playlist] Era Moreugetda BIGBANG",
            "BIGBANG",
            "Natalie",
            0,
        ));
        assert!(!is_low_quality_radio_candidate(
            "Talking to the Moon",
            "Bruno Mars",
            "Natalie",
            217_000,
        ));
    }

    #[test]
    fn extract_player_replay_gain_db_normalizes_hot_and_quiet_within_bounds() {
        let hot = serde_json::json!({ "playerConfig": { "audioConfig": { "loudnessDb": 6.4 } } });
        assert_eq!(extract_player_replay_gain_db(&hot), -6);

        let very_quiet =
            serde_json::json!({ "playerConfig": { "audioConfig": { "loudnessDb": -15.0 } } });
        assert_eq!(extract_player_replay_gain_db(&very_quiet), 0);

        let extreme =
            serde_json::json!({ "playerConfig": { "audioConfig": { "loudnessDb": 25.0 } } });
        assert_eq!(extract_player_replay_gain_db(&extreme), -12);

        let hot_lufs = serde_json::json!({
            "playerConfig": { "audioConfig": { "perceptualLoudnessDb": -8.2 } }
        });
        assert_eq!(extract_player_replay_gain_db(&hot_lufs), -6);

        let quiet_lufs = serde_json::json!({
            "playerConfig": { "audioConfig": { "perceptualLoudnessDb": -20.5 } }
        });
        assert_eq!(extract_player_replay_gain_db(&quiet_lufs), 0);

        let nan_case =
            serde_json::json!({ "playerConfig": { "audioConfig": { "loudnessDb": "bad" } } });
        assert_eq!(extract_player_replay_gain_db(&nan_case), 0);
    }

    #[test]
    fn prune_cache_dir_lru_enforces_byte_budget() {
        let dir = std::env::temp_dir().join(format!("ferric_lru_test_{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        let f1 = dir.join("oldest.m4a");
        let f2 = dir.join("newest.m4a");
        fs::write(&f1, vec![1u8; 64]).expect("write oldest");
        std::thread::sleep(Duration::from_millis(20));
        fs::write(&f2, vec![2u8; 64]).expect("write newest");

        prune_cache_dir_lru(&dir, 80, Some(&f2));
        assert!(
            !f1.exists(),
            "oldest entry must be evicted when over budget"
        );
        assert!(f2.exists(), "protected newest entry must survive");

        let _ = fs::remove_file(&f2);
        let _ = fs::remove_dir(&dir);
    }

    #[test]
    fn genre_browse_query_pool_covers_all_genres_with_rotation() {
        let genres = [
            "Pop", "Indie", "Rock", "Hip Hop", "Acoustic", "Jazz", "K-Pop", "Chill", "Focus",
            "Workout", "R&B", "Sleep",
        ];
        for g in genres {
            let pool = genre_browse_query_pool(g);
            assert!(
                pool.len() >= 5,
                "Genre {g} must provide >= 5 distinct queries"
            );
            let unique: HashSet<&str> = pool.iter().copied().collect();
            assert_eq!(unique.len(), pool.len(), "Genre {g} has duplicate queries");
            for q in pool {
                assert!(
                    !q.to_ascii_lowercase().contains("playlist"),
                    "Genre query '{q}' must not contain compilation-bait 'playlist'"
                );
            }
        }
    }

    #[test]
    fn ascii_kpop_acts_detect_korean_locale_without_false_positives() {
        assert_eq!(
            detect_track_locale("How You Like That", "BLACKPINK", "THE ALBUM"),
            MusicLocale::Korean
        );
        assert_eq!(
            detect_track_locale("Supernova", "aespa", "Armageddon"),
            MusicLocale::Korean
        );
        assert_eq!(
            detect_track_locale("Hype Boy", "NewJeans", "NewJeans"),
            MusicLocale::Korean
        );
        assert_eq!(
            detect_track_locale("ANTIFRAGILE", "LE SSERAFIM", "ANTIFRAGILE"),
            MusicLocale::Korean
        );
        // Must not misclassify Western artists whose first names resemble stage names.
        assert_eq!(
            detect_track_locale("All Around the World", "Lisa Stansfield", "Affection"),
            MusicLocale::GlobalEn
        );
        assert_eq!(
            detect_track_locale("That's Amore", "Dean Martin", "Swingin' Down Yonder"),
            MusicLocale::GlobalEn
        );
    }

    #[test]
    fn genre_filter_exempts_ambient_acoustic_and_jazz_while_blocking_spam() {
        assert!(!is_low_quality_genre_candidate(
            "Deep Focus Instrumental",
            "Study Flow",
            840_000,
            "Focus"
        ));
        assert!(!is_low_quality_genre_candidate(
            "Soft Rain Lullaby",
            "Calm Piano",
            360_000,
            "Sleep"
        ));
        assert!(!is_low_quality_genre_candidate(
            "Slow Dancing (Acoustic Cover)",
            "Acoustic Sessions",
            220_000,
            "Acoustic"
        ));
        assert!(!is_low_quality_genre_candidate(
            "Midnight Jazz Quartet",
            "Tokyo Jazz Trio",
            660_000,
            "Jazz"
        ));
        // Still rejects obvious spam across all genres.
        for genre in ["Focus", "Sleep", "Acoustic", "Jazz", "Pop"] {
            assert!(is_low_quality_genre_candidate(
                "1 Hour Nightcore Study Mix",
                "Spam Channel",
                3_600_000,
                genre
            ));
            assert!(is_low_quality_genre_candidate(
                "DJ TikTok Full Bass",
                "Uploader",
                200_000,
                genre
            ));
        }
    }

    #[test]
    fn ytm_http_retry_and_retry_after_bounds() {
        assert!(!should_retry_ytm_http_status(400));
        assert!(!should_retry_ytm_http_status(401));
        assert!(!should_retry_ytm_http_status(403));
        assert!(!should_retry_ytm_http_status(404));
        assert!(!should_retry_ytm_http_status(429));
        assert!(should_retry_ytm_http_status(408));
        assert!(should_retry_ytm_http_status(500));
        assert!(should_retry_ytm_http_status(502));
        assert!(should_retry_ytm_http_status(503));

        assert_eq!(parse_bounded_retry_after_secs(Some("2")), Some(2));
        assert_eq!(parse_bounded_retry_after_secs(Some("5")), Some(5));
        assert_eq!(parse_bounded_retry_after_secs(Some("0")), None);
        assert_eq!(parse_bounded_retry_after_secs(Some("6")), None);
        assert_eq!(parse_bounded_retry_after_secs(None), None);
    }

    #[test]
    fn collects_moods_and_genres_categories_and_matches_tiles() {
        let root = json!({
            "contents": {
                "singleColumnBrowseResultsRenderer": {
                    "tabs": [{
                        "tabRenderer": {
                            "content": {
                                "sectionListRenderer": {
                                    "contents": [{
                                        "gridRenderer": {
                                            "items": [
                                                {
                                                    "musicNavigationButtonRenderer": {
                                                        "buttonText": { "runs": [{ "text": "K-Pop" }] },
                                                        "clickCommand": {
                                                            "browseEndpoint": {
                                                                "browseId": "FEmusic_moods_and_genres_category",
                                                                "params": "ggMPOg1uX1pK"
                                                            }
                                                        }
                                                    }
                                                },
                                                {
                                                    "musicNavigationButtonRenderer": {
                                                        "buttonText": { "runs": [{ "text": "Folk & Acoustic" }] },
                                                        "clickCommand": {
                                                            "browseEndpoint": {
                                                                "browseId": "FEmusic_moods_and_genres_category",
                                                                "params": "ggMPOg1uX0FD"
                                                            }
                                                        }
                                                    }
                                                }
                                            ]
                                        }
                                    }]
                                }
                            }
                        }
                    }]
                }
            }
        });
        let mut cats = Vec::new();
        collect_mood_genre_categories(&root, &mut cats);
        assert_eq!(cats.len(), 2);
        assert!(
            cats.iter()
                .any(|c| match_genre_category_title("K-Pop", &c.title))
        );
        assert!(
            cats.iter()
                .any(|c| match_genre_category_title("Acoustic", &c.title))
        );
        assert!(!match_genre_category_title("Jazz", "K-Pop"));
    }

    #[test]
    fn kpop_search_and_radio_genre_profiles_enforce_coherence() {
        let mk = |id: &str, title: &str, artist: &str, dur_ms: u64| Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: "Single".to_string(),
            duration_ms: dur_ms,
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
            liked: false,
        };
        let off_genre = mk("x1", "Random Indie Anthem", "Western Band", 200_000);
        let kpop_ok = mk("k1", "Supernova", "aespa", 180_000);
        assert!(!is_genre_track_acceptable(&off_genre, "K-Pop", false));
        assert!(is_genre_track_acceptable(&off_genre, "K-Pop", true));
        assert!(is_genre_track_acceptable(&kpop_ok, "K-Pop", false));

        let focus_track = mk("f1", "Deep Focus Instrumental", "Calm Study", 720_000);
        assert_eq!(
            filter_coherent_radio_tracks_with_profile(
                MusicLocale::GlobalEn,
                "Ambient Seed",
                "Other Artist",
                vec![focus_track],
                5,
                GenreFilterProfile::AmbientFocusSleep,
            )
            .len(),
            1
        );
    }

    #[test]
    fn select_audio_format_filters_surround_and_autodub_and_ranks_high_fidelity() {
        let root = json!({
            "videoDetails": { "lengthSeconds": "200" },
            "streamingData": {
                "adaptiveFormats": [
                    {
                        "itag": 328,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=ec3",
                        "mimeType": "audio/mp4; codecs=\"ec-3\"",
                        "bitrate": 384000,
                        "audioChannels": 6,
                        "contentLength": "9600000"
                    },
                    {
                        "itag": 251,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=dubbed",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 160000,
                        "audioChannels": 2,
                        "audioTrack": { "audioIsDefault": false, "displayName": "English (auto-dubbed)" },
                        "contentLength": "4000000"
                    },
                    {
                        "itag": 249,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=low_opus",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 50000,
                        "audioChannels": 2,
                        "contentLength": "1250000"
                    },
                    {
                        "itag": 140,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=aac128",
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "audioChannels": 2,
                        "audioTrack": { "audioIsDefault": true, "displayName": "Original" },
                        "contentLength": "3200000"
                    },
                    {
                        "itag": 251,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=opus160",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 160000,
                        "audioChannels": 2,
                        "audioTrack": { "audioIsDefault": true, "displayName": "Original" },
                        "contentLength": "4000000"
                    },
                    {
                        "itag": 774,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=opus256",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 256000,
                        "audioChannels": 2,
                        "audioTrack": { "audioIsDefault": true, "displayName": "Original" },
                        "contentLength": "6400000"
                    }
                ]
            }
        });

        let high = select_audio_format_for_quality(&root, AudioQuality::High)
            .expect("High must select playable stereo original");
        assert!(high.url.contains("id=opus256"), "got {}", high.url);
        assert_eq!(high.codec, "OPUS");
        assert_eq!(high.bitrate_kbps, 256);

        // When only 50k Opus and 128k AAC exist, High must choose 128k AAC over 50k Opus.
        let no_high_opus = json!({
            "videoDetails": { "lengthSeconds": "200" },
            "streamingData": {
                "adaptiveFormats": [
                    {
                        "itag": 249,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=low_opus",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 50000,
                        "audioChannels": 2
                    },
                    {
                        "itag": 140,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=aac128",
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "audioChannels": 2
                    }
                ]
            }
        });
        let high_fallback = select_audio_format_for_quality(&no_high_opus, AudioQuality::High)
            .expect("High fallback must select 128k AAC");
        assert!(high_fallback.url.contains("id=aac128"));
    }

    #[test]
    fn low_quality_rejects_he_aac_itag_139_and_prefers_opus_250() {
        assert_eq!(
            mime_has_playable_codec("audio/mp4; codecs=\"mp4a.40.2\""),
            Some(("m4a", "AAC"))
        );
        assert_eq!(
            mime_has_playable_codec("audio/mp4; codecs=\"mp4a.40.02\""),
            Some(("m4a", "AAC"))
        );
        assert_eq!(
            mime_has_playable_codec("audio/mp4; codecs=\"mp4a.40.5\""),
            None
        );
        assert_eq!(
            mime_has_playable_codec("audio/mp4; codecs=\"mp4a.40.29\""),
            None
        );
        assert_eq!(
            mime_has_playable_codec("audio/mp4; codecs=\"mp4a.40.42\""),
            None
        );
        assert_eq!(
            mime_has_playable_codec("audio/webm; codecs=\"opus\""),
            Some(("webm", "OPUS"))
        );

        let root = json!({
            "videoDetails": { "lengthSeconds": "200" },
            "streamingData": {
                "adaptiveFormats": [
                    {
                        "itag": 139,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=heaac48",
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.5\"",
                        "bitrate": 48800,
                        "audioChannels": 2
                    },
                    {
                        "itag": 249,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=opus50",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 50000,
                        "audioChannels": 2
                    },
                    {
                        "itag": 250,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=opus70",
                        "mimeType": "audio/webm; codecs=\"opus\"",
                        "bitrate": 70000,
                        "audioChannels": 2
                    },
                    {
                        "itag": 140,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=aac128",
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "audioChannels": 2
                    }
                ]
            }
        });
        let low = select_audio_format_for_quality(&root, AudioQuality::Low)
            .expect("Low must select playable Opus 250 over HE-AAC 139");
        assert!(low.url.contains("id=opus70"), "got {}", low.url);
        assert_eq!(low.ext, "webm");
        assert_eq!(low.codec, "OPUS");
        assert_eq!(low.bitrate_kbps, 70);

        // When only HE-AAC (139) and AAC-LC (140) exist, Low must fall back to playable AAC-LC 140.
        let no_low_opus = json!({
            "videoDetails": { "lengthSeconds": "200" },
            "streamingData": {
                "adaptiveFormats": [
                    {
                        "itag": 139,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=heaac48",
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.5\"",
                        "bitrate": 48800,
                        "audioChannels": 2
                    },
                    {
                        "itag": 140,
                        "url": "https://rr1---sn.googlevideo.com/videoplayback?id=aac128",
                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                        "bitrate": 128000,
                        "audioChannels": 2
                    }
                ]
            }
        });
        let low_fb = select_audio_format_for_quality(&no_low_opus, AudioQuality::Low)
            .expect("Low fallback must pick playable AAC-LC");
        assert!(low_fb.url.contains("id=aac128"), "got {}", low_fb.url);
    }

    #[test]
    fn mp4_esds_aot_validator_rejects_he_aac_and_accepts_aac_lc() {
        // Real YouTube itag 139 esds (AOT=5 SBR/HE-AAC: first DSI byte 0x2B = 00101_011)
        let he_aac: &[u8] = &[
            b'e', b's', b'd', b's', 0, 0, 0, 0, 0x03, 0x1D, 0x00, 0x01, 0x00, 0x04, 0x15, 0x40,
            0x15, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x05, 0x04,
            0x2B, 0x92, 0x08, 0x00,
        ];
        assert!(mp4_esds_has_unsupported_aac_aot(he_aac));

        // Real YouTube itag 140 esds (AOT=2 AAC-LC: first DSI byte 0x12 = 00010_010)
        let aac_lc: &[u8] = &[
            b'e', b's', b'd', b's', 0, 0, 0, 0, 0x03, 0x19, 0x00, 0x01, 0x00, 0x04, 0x11, 0x40,
            0x15, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x05, 0x02,
            0x12, 0x10,
        ];
        assert!(!mp4_esds_has_unsupported_aac_aot(aac_lc));

        // Missing esds (e.g. moov at end of file) must not falsely reject.
        assert!(!mp4_esds_has_unsupported_aac_aot(
            b"\0\0\0\x18ftypM4A \0\0\0\0"
        ));
    }

    #[test]
    fn po_token_gate_detection_identifies_spc_plus_fexp_52227522() {
        let tainted_raw = "https://rr2---sn.googlevideo.com/videoplayback?c=VISIONOS&spc=abc123&fexp=51565115,52227522&itag=251";
        let tainted_encoded = "https://rr2---sn.googlevideo.com/videoplayback?c=VISIONOS&spc=abc123&fexp=51565116%2C52227522&itag=251";
        let clean_v01 = "https://rr2---sn.googlevideo.com/videoplayback?c=VISIONOS&fexp=51565115,52227522&itag=251";
        let clean_v102 = "https://rr2---sn.googlevideo.com/videoplayback?c=VISIONOS&spc=abc123&fexp=51565116,52227521&itag=251";

        assert!(stream_url_requires_po_token_gate(tainted_raw));
        assert!(stream_url_requires_po_token_gate(tainted_encoded));
        assert!(!stream_url_requires_po_token_gate(clean_v01));
        assert!(!stream_url_requires_po_token_gate(clean_v102));

        let tainted_root = json!({
            "streamingData": {
                "adaptiveFormats": [{ "url": tainted_encoded }]
            }
        });
        let clean_root = json!({
            "streamingData": {
                "adaptiveFormats": [{ "url": clean_v01 }]
            }
        });
        assert!(player_root_has_tainted_streams(&tainted_root));
        assert!(!player_root_has_tainted_streams(&clean_root));
        assert!(!is_player_auth_rejection(&ProviderError::Http(
            "YouTube player request failed: connection reset".to_string()
        )));
        assert!(is_player_auth_rejection(&ProviderError::Http(
            "YouTube player returned HTTP 403".to_string()
        )));
    }

    #[test]
    fn select_best_matching_video_id_prefers_original_studio_over_remix_live_or_mv() {
        let mk = |vid: &str, title: &str, artist: &str, dur_ms: u64| Track {
            id: format!("yt:video:{vid}"),
            title: title.to_string(),
            artist: artist.to_string(),
            album: "24K Magic".to_string(),
            duration_ms: dur_ms,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some(vid.to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let candidates = vec![
            mk(
                "remix_vid",
                "24K Magic (R3hab Remix)",
                "Bruno Mars",
                204_000,
            ),
            mk(
                "mv_vid",
                "24K Magic (Official Music Video)",
                "Bruno Mars",
                274_000,
            ),
            mk("orig_vid", "24K Magic", "Bruno Mars", 226_000),
            mk("live_vid", "24K Magic (Live)", "Bruno Mars", 248_000),
        ];
        // Studio track duration (3:46 = 226_000 ms) must win even if remix/MV ranked higher
        assert_eq!(
            select_best_matching_video_id(&candidates, "Bruno Mars", "24K Magic", 225_983)
                .as_deref(),
            Some("orig_vid")
        );
        // Explicitly requesting Remix must still select the Remix
        assert_eq!(
            select_best_matching_video_id(
                &candidates,
                "Bruno Mars",
                "24K Magic (R3hab Remix)",
                204_000
            )
            .as_deref(),
            Some("remix_vid")
        );
    }

    #[test]
    fn select_best_matching_video_id_rejects_wrong_song_and_picks_official_video_match() {
        let mk = |vid: &str, title: &str, artist: &str, dur_ms: u64| Track {
            id: format!("yt:video:{vid}"),
            title: title.to_string(),
            artist: artist.to_string(),
            album: String::new(),
            duration_ms: dur_ms,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some(vid.to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        // Exact regional YTM Songs-tab failure: wrong song by same artist + covers by other artists
        let songs_tab_hits = vec![
            mk(
                "SXQOtMhDxkw",
                "Dandelions (Instrumental - slowed to perfection)",
                "Luke Muzzic",
                258_000,
            ),
            mk(
                "pFRE70Ulvq4",
                "Dandelions (Piano Version)",
                "Flying Fingers",
                232_000,
            ),
            mk("rQp1IR8G7ws", "Don't Disappoint Me", "Ruth B.", 221_000),
            mk("ECfxKx0xG6s", "Dandelion", "Gabbie Hanna", 162_000),
        ];
        assert_eq!(
            select_best_matching_video_id(&songs_tab_hits, "Ruth B.", "Dandelions", 233_720),
            None,
            "must NEVER match a different song by the same artist or another artist's cover"
        );

        // YTM Videos tab fallback returns the exact official studio audio (3:54 = 234_000ms)
        let videos_tab_hits = vec![
            mk(
                "W7zjd0_vezg",
                "ruth b. - dandelions (cover)",
                "alexis weng",
                237_000,
            ),
            mk(
                "93Pzqtp41Sk",
                "Ruth B. - Dandelions (Lyrics)",
                "MelodicVibes",
                1_475_000,
            ),
            mk(
                "O2AfK9a5cc0",
                "「Nightcore」 Dandelions - Ruth B. ♡ (Lyrics)",
                "Ruth B.",
                206_000,
            ),
            mk("7BKi8vqiIZQ", "Dandelions", "Ruth B.", 234_000),
            mk("5gg17XXXiNo", "Dandelions", "Ruth B.", 229_000),
        ];
        assert_eq!(
            select_best_matching_video_id(&videos_tab_hits, "Ruth B.", "Dandelions", 233_720)
                .as_deref(),
            Some("7BKi8vqiIZQ")
        );
        // When the primary videoId returns UNPLAYABLE, exclusion skips it and picks the clean alternate.
        assert_eq!(
            select_best_matching_video_id_excluding(
                &videos_tab_hits,
                "Ruth B.",
                "Dandelions",
                233_720,
                Some("7BKi8vqiIZQ"),
            )
            .map(|(_, v)| v)
            .as_deref(),
            Some("5gg17XXXiNo")
        );
        assert!(is_unplayable_stream_error(
            "Stream unavailable (UNPLAYABLE): This video is not available"
        ));

        // Guard against crossover mashups ("x Juice WRLD (Unreleased)"), BBC live sessions,
        // Spanish lyric uploads, and 3rd-party lyric channels outscoring official studio masters.
        let lovely_hits = vec![
            mk(
                "n-2WNYc6gHk",
                "Billie Eilish x Juice WRLD - lovely (Unreleased) ft. Khalid",
                "producedbylux",
                200_000,
            ),
            mk(
                "V1Pl8CzNzCw",
                "lovely (with Khalid)",
                "Billie Eilish",
                200_000,
            ),
        ];
        assert_eq!(
            select_best_matching_video_id(
                &lovely_hits,
                "Billie Eilish, Khalid",
                "lovely (with Khalid)",
                200_185,
            )
            .as_deref(),
            Some("V1Pl8CzNzCw")
        );

        let anne_hits = vec![
            mk(
                "Z1gPcoGiiR8",
                "Anne-Marie - 2002 (on Sounds Like Friday Night)",
                "BBC Music",
                187_000,
            ),
            mk("Il-an3K9pjg", "2002", "Anne-Marie", 187_000),
        ];
        assert_eq!(
            select_best_matching_video_id(&anne_hits, "Anne-Marie", "2002", 186_986).as_deref(),
            Some("Il-an3K9pjg")
        );

        let ari_hits = vec![
            mk(
                "5STD5iSW9wo",
                "Ariana Grande - thank u, next (Traducida al Español)",
                "Aureal",
                207_000,
            ),
            mk("gl1aHhXnN1k", "thank u, next", "Ariana Grande", 207_000),
        ];
        assert_eq!(
            select_best_matching_video_id(&ari_hits, "Ariana Grande", "thank u, next", 207_320)
                .as_deref(),
            Some("gl1aHhXnN1k")
        );

        // Non-Latin anime track with parenthetical cast names + romanized YTM hl=en artist
        let anime_hits = vec![
            mk(
                "NIGHTCORE_ID",
                "バイバイ YESTERDAY (Nightcore)",
                "3-nen E-gumi Utatan",
                180_000,
            ),
            mk(
                "STUDIO_JP_ID",
                "バイバイYESTERDAY",
                "3-nen E-gumi Utatan",
                221_000,
            ),
        ];
        assert_eq!(
            select_best_matching_video_id(
                &anime_hits,
                "3年E組うた担(渚&茅野&業&磯貝&前原)",
                "バイバイ YESTERDAY",
                221_000,
            )
            .as_deref(),
            Some("STUDIO_JP_ID")
        );
    }

    #[test]
    fn scoped_playlist_continuation_supports_modern_and_ignores_outer_suggestions() {
        let page1 = json!({
            "contents": {
                "twoColumnBrowseResultsRenderer": {
                    "secondaryContents": {
                        "sectionListRenderer": {
                            "continuations": [{
                                "nextContinuationData": {
                                    "continuation": "OUTER_SUGGESTIONS_DECOY_TOKEN"
                                }
                            }],
                            "contents": [{
                                "musicPlaylistShelfRenderer": {
                                    "contents": [
                                        {
                                            "continuationItemRenderer": {
                                                "continuationEndpoint": {
                                                    "continuationCommand": {
                                                        "token": "PLAYLIST_PAGE_2_TOKEN"
                                                    }
                                                }
                                            }
                                        }
                                    ]
                                }
                            }]
                        }
                    }
                }
            }
        });
        let shelf = find_json_value_by_key(&page1, "musicPlaylistShelfRenderer")
            .expect("must locate playlist shelf");
        assert_eq!(
            extract_playlist_continuation_token(shelf).as_deref(),
            Some("PLAYLIST_PAGE_2_TOKEN")
        );

        let page1_short = json!({
            "contents": {
                "sectionListRenderer": {
                    "continuations": [{
                        "nextContinuationData": {
                            "continuation": "OUTER_SUGGESTIONS_DECOY_TOKEN"
                        }
                    }],
                    "contents": [{
                        "musicPlaylistShelfRenderer": {
                            "contents": []
                        }
                    }]
                }
            }
        });
        let short_shelf = find_json_value_by_key(&page1_short, "musicPlaylistShelfRenderer")
            .expect("must locate short playlist shelf");
        assert_eq!(extract_playlist_continuation_token(short_shelf), None);

        let page2_modern = json!({
            "onResponseReceivedActions": [{
                "appendContinuationItemsAction": {
                    "continuationItems": [{
                        "continuationItemRenderer": {
                            "continuationEndpoint": {
                                "continuationCommand": {
                                    "token": "PLAYLIST_PAGE_3_TOKEN"
                                }
                            }
                        }
                    }]
                }
            }]
        });
        let cont_items = find_json_value_by_key(&page2_modern, "appendContinuationItemsAction")
            .and_then(|a| a.get("continuationItems"))
            .expect("must locate continuationItems");
        assert_eq!(
            extract_playlist_continuation_token(cont_items).as_deref(),
            Some("PLAYLIST_PAGE_3_TOKEN")
        );
    }

    #[test]
    fn artwork_url_allowlist_accepts_facebook_spotify_avatars_and_rejects_untrusted() {
        assert!(is_allowed_artwork_url(
            "https://platform-lookaside.fbsbx.com/platform/profilepic/?asid=123&height=300&width=300"
        ));
        assert!(is_allowed_artwork_url(
            "https://scontent-cgk1-1.xx.fbcdn.net/v/t1.0-1/avatar.jpg"
        ));
        assert!(!is_allowed_artwork_url(
            "http://platform-lookaside.fbsbx.com/platform/profilepic/?asid=123"
        ));
        assert!(!is_allowed_artwork_url("https://evil.example.com/a.jpg"));
        assert_eq!(
            resolve_allowed_artwork_redirect(
                "https://scontent-cgk1-1.xx.fbcdn.net/v/t1.0-1/avatar.jpg"
            )
            .as_deref(),
            Some("https://scontent-cgk1-1.xx.fbcdn.net/v/t1.0-1/avatar.jpg")
        );
        assert!(
            resolve_allowed_artwork_redirect("https://www.facebook.com/login/").is_none(),
            "redirects outside strict artwork allowlist must be blocked"
        );
    }

    #[test]
    #[ignore = "requires live YouTube network access"]
    fn live_resolves_standard_and_kids_audio_without_403() {
        let dir = std::env::temp_dir().join(format!(
            "ferric_live_ytm_test_{}",
            ferric_core::secrets::csprng_hex(4)
        ));
        let guest_with_stale_vd = YtmSession::guest("CgtzdGFsZV90YWludGVkX3Zk".to_string());
        let (_, chosen_ua) = fetch_player_root_with_client("RBumgq5yVrA", &guest_with_stale_vd)
            .expect("bare VISIONOS 0.1 must resolve on first pass without HTTP 400");
        assert_eq!(chosen_ua, VISIONOS_UA);

        let let_her_go = resolve_and_cache_audio_stream_with_quality(
            "RBumgq5yVrA",
            &guest_with_stale_vd,
            &dir,
            AudioQuality::High,
        )
        .expect("standard track Let Her Go must download completely without HTTP 403");
        assert!(let_her_go.path.is_file());
        assert!(fs::metadata(&let_her_go.path).unwrap().len() > 1_500_000);

        let baby_shark = resolve_and_cache_audio_stream_with_quality(
            "XqZsoesa55w",
            &guest_with_stale_vd,
            &dir,
            AudioQuality::High,
        )
        .expect("Made-for-Kids track must download via ANDROID_KIDS fallback without HTTP 403");
        assert!(baby_shark.path.is_file());
        assert!(fs::metadata(&baby_shark.path).unwrap().len() > 500_000);

        let _ = fs::remove_dir_all(&dir);
    }
}
