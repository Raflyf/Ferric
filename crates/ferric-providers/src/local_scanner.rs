use ferric_core::models::{Track, TrackSource};
use lofty::file::{AudioFile, TaggedFileExt};
use lofty::probe::Probe;
use lofty::tag::{Accessor, ItemKey};
use std::path::Path;
use walkdir::WalkDir;

const SUPPORTED_EXTENSIONS: &[&str] = &[
    "flac", "mp3", "m4a", "aac", "alac", "ogg", "opus", "wav", "aiff", "aif", "webm", "mka",
];

pub fn is_supported_audio_file(path: &Path) -> bool {
    path.extension()
        .and_then(|e| e.to_str())
        .map(|ext| {
            SUPPORTED_EXTENSIONS
                .iter()
                .any(|&s| s.eq_ignore_ascii_case(ext))
        })
        .unwrap_or(false)
}

const MAX_SCAN_DEPTH: usize = 16;
const MAX_SCAN_FILES: usize = 50_000;

/// Recursively scan a directory for supported local audio files and read tags via `lofty`.
pub fn scan_local_folder(root: &Path) -> Vec<Track> {
    let mut tracks = Vec::new();
    for entry in WalkDir::new(root)
        .follow_links(false)
        .max_depth(MAX_SCAN_DEPTH)
        .into_iter()
        .filter_map(Result::ok)
    {
        if tracks.len() >= MAX_SCAN_FILES {
            break;
        }
        if !entry.file_type().is_file() {
            continue;
        }
        let path = entry.path();
        if !is_supported_audio_file(path) {
            continue;
        }
        if let Some(track) = read_track_metadata(path) {
            tracks.push(track);
        }
    }
    tracks.shrink_to_fit();
    tracks
}

/// Read metadata for a single local audio file with clean filename fallback.
pub fn read_track_metadata(path: &Path) -> Option<Track> {
    let fallback_title = || {
        path.file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("Untitled Track")
            .to_string()
    };
    let ext_codec = path
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or("AUDIO")
        .to_ascii_uppercase();

    let canonical_id = format!("local:{}", path.to_string_lossy());

    let parse_opts = lofty::config::ParseOptions::new().read_cover_art(false);
    let probed = Probe::open(path)
        .ok()
        .and_then(|p| p.options(parse_opts).read().ok());
    if let Some(tagged) = probed {
        let props = tagged.properties();
        let tag = tagged.primary_tag().or_else(|| tagged.first_tag());

        let title = tag
            .and_then(|t| t.title())
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(fallback_title);
        let artist = tag
            .and_then(|t| t.artist())
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "Unknown Artist".to_string());
        let album = tag
            .and_then(|t| t.album())
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "Local Library".to_string());
        let isrc = tag
            .and_then(|t| t.get_string(ItemKey::Isrc))
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty());
        let replay_gain_db = tag
            .and_then(|t| {
                t.get_string(ItemKey::ReplayGainTrackGain)
                    .and_then(parse_replay_gain_db)
                    .or_else(|| {
                        t.get_string(ItemKey::ReplayGainAlbumGain)
                            .and_then(parse_replay_gain_db)
                    })
                    .or_else(|| parse_r128_tag(t))
                    .or_else(|| t.get_strings(ItemKey::Comment).find_map(parse_itunnorm_db))
            })
            .unwrap_or(0);

        return Some(Track {
            id: canonical_id,
            title,
            artist,
            album,
            duration_ms: u64::try_from(props.duration().as_millis()).unwrap_or(u64::MAX),
            path: Some(path.to_path_buf()),
            source: TrackSource::Local,
            codec: ext_codec,
            sample_rate: props.sample_rate().unwrap_or(44_100),
            bit_depth: u16::from(props.bit_depth().unwrap_or(16)),
            bitrate_kbps: props.audio_bitrate().unwrap_or(0),
            isrc,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db,
            liked: false,
        });
    }

    Some(Track {
        id: canonical_id,
        title: fallback_title(),
        artist: "Unknown Artist".to_string(),
        album: "Local Library".to_string(),
        duration_ms: 0,
        path: Some(path.to_path_buf()),
        source: TrackSource::Local,
        codec: ext_codec,
        sample_rate: 44_100,
        bit_depth: 16,
        bitrate_kbps: 0,
        isrc: None,
        spotify_id: None,
        youtube_video_id: None,
        thumbnail_url: None,
        replay_gain_db: 0,
        liked: false,
    })
}

fn parse_replay_gain_db(raw: &str) -> Option<i32> {
    let token = raw
        .split_whitespace()
        .next()?
        .trim_end_matches("dB")
        .trim_end_matches("db");
    let val = token.parse::<f64>().ok()?;
    if !val.is_finite() {
        return None;
    }
    Some(val.round().clamp(-12.0, 6.0) as i32)
}

fn parse_r128_tag(tag: &lofty::tag::Tag) -> Option<i32> {
    let raw = tag
        .get_string(ItemKey::R128TrackGain)
        .or_else(|| tag.get_string(ItemKey::R128AlbumGain))?;
    let q78 = raw.trim().parse::<f64>().ok()?;
    if !q78.is_finite() {
        return None;
    }
    // RFC 7845 / Vorbis R128 gains are Q7.8 fixed-point referenced to -23 LUFS; shift +5 dB
    // to align with standard -18 LUFS ReplayGain playback reference.
    let db = (q78 / 256.0) + 5.0;
    Some(db.round().clamp(-12.0, 6.0) as i32)
}

fn parse_itunnorm_db(raw: &str) -> Option<i32> {
    let tokens: Vec<&str> = raw.split_whitespace().collect();
    if tokens.len() < 8
        || !tokens
            .iter()
            .take(8)
            .all(|t| t.len() == 8 && t.bytes().all(|b| b.is_ascii_hexdigit()))
    {
        return None;
    }
    let soundcheck = u32::from_str_radix(tokens[0], 16).ok()?;
    if soundcheck == 0 {
        return None;
    }
    let ratio = 1000.0 / f64::from(soundcheck);
    let db = 10.0 * ratio.log10();
    db.is_finite()
        .then_some(db.round().clamp(-12.0, 6.0) as i32)
}

const MAX_EMBEDDED_COVER_BYTES: usize = 8 * 1024 * 1024;

/// Extract embedded album art raw bytes (JPEG/PNG) if present in the audio file tags (8 MiB cap).
pub fn read_embedded_cover_bytes(path: &Path) -> Option<Vec<u8>> {
    let opts = lofty::config::ParseOptions::new().read_properties(false);
    let tagged = Probe::open(path).ok()?.options(opts).read().ok()?;
    let tag = tagged.primary_tag().or_else(|| tagged.first_tag())?;
    let pic = tag.pictures().first()?;
    let data = pic.data();
    if data.is_empty() || data.len() > MAX_EMBEDDED_COVER_BYTES {
        return None;
    }
    Some(data.to_vec())
}
