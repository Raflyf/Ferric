use crate::text::{
    canonical_album_key, canonical_title_key, clean_album_display, is_single_release,
    primary_artist_display,
};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap, HashSet};

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecapTrackStat {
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

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecapArtistStat {
    pub artist: String,
    pub plays: u64,
    pub listened_ms: u64,
    pub longest_streak_days: u32,
    /// Plays per calendar month (`[0]` = Jan .. `[11]` = Dec) for Top Artist Sprint chart.
    pub monthly_plays: [u64; 12],
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub top_track_title: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecapAlbumStat {
    pub album: String,
    pub artist: String,
    pub thumbnail_url: Option<String>,
    pub plays: u64,
    pub listened_ms: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecapEra {
    pub label: String,
    pub month_range: String,
    pub top_artist: String,
    pub top_track_title: String,
    pub plays: u64,
    pub vibe_tagline: String,
    #[serde(default)]
    pub top_track_id: String,
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub top_track_artist: String,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct RecapDeviceStat {
    pub device_label: String,
    pub plays: u64,
    pub listened_ms: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct AnnualRecap {
    pub year: i32,
    pub available_years: Vec<i32>,
    pub total_plays: u64,
    pub total_listened_ms: u64,
    pub total_minutes: u64,
    /// Total listening time expressed in tenths of a day (e.g., `14` = `1.4 days`).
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
    pub monthly_plays: [u64; 12],
    pub monthly_minutes: [u64; 12],
    /// `1..=12`, or `0` when empty.
    pub peak_month: u8,
    pub hourly_plays: [u64; 24],
    pub peak_hour: u8,
    pub weekday_plays: u64,
    pub weekend_plays: u64,
    pub top_tracks: Vec<RecapTrackStat>,
    pub top_artists: Vec<RecapArtistStat>,
    pub top_albums: Vec<RecapAlbumStat>,
    pub eras: Vec<RecapEra>,
    pub persona_name: String,
    pub persona_tagline: String,
    pub club_name: String,
    pub club_tagline: String,
    pub replay_pct: u8,
    pub discovery_pct: u8,
    pub device_mix: Vec<RecapDeviceStat>,
    pub has_sufficient_data: bool,
}

/// Raw enriched row passed into the pure recap aggregation engine.
#[derive(Debug, Clone)]
pub struct RecapInputRow {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub thumbnail_url: Option<String>,
    pub device_id: String,
    pub played_at: i64,
    pub listened_ms: u64,
}

const MONTH_ABBR: [&str; 12] = [
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
];

/// Howard Hinnant civil-from-days algorithm: convert days since 1970-01-01 to `(year, month 1..=12, day 1..=31)`.
#[must_use]
pub fn civil_from_days(days_since_epoch: i64) -> (i32, u32, u32) {
    let z = days_since_epoch.saturating_add(719_468);
    let era = z.div_euclid(146_097);
    let doe = (z - era * 146_097) as u64; // [0, 146096]
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365; // [0, 399]
    let y = yoe as i64 + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100); // [0, 365]
    let mp = (5 * doy + 2) / 153; // [0, 11]
    let d = doy - (153 * mp + 2) / 5 + 1; // [1, 31]
    let m = if mp < 10 { mp + 3 } else { mp - 9 }; // [1, 12]
    let year = y + i64::from(m <= 2);
    (year.clamp(-9999, 9999) as i32, m as u32, d as u32)
}

/// Convert a Unix timestamp (seconds) adjusted by `tz_offset_secs` into `(year, month 1..=12, day 1..=31, hour 0..=23, weekday 0=Mon..6=Sun, day_bucket)`.
#[must_use]
pub fn local_calendar_parts(unix_secs: i64, tz_offset_secs: i64) -> (i32, u32, u32, u32, u32, i64) {
    let local = unix_secs.saturating_add(tz_offset_secs.clamp(-50_400, 50_400));
    let day_bucket = local.div_euclid(86_400);
    let sec_of_day = local.rem_euclid(86_400);
    let hour = (sec_of_day / 3_600) as u32;
    // 1970-01-01 was Thursday (index 3 when Mon=0..Sun=6).
    let weekday = (day_bucket.saturating_add(3)).rem_euclid(7) as u32;
    let (year, month, day) = civil_from_days(day_bucket);
    (year, month, day, hour, weekday, day_bucket)
}

#[must_use]
pub fn current_local_month(unix_secs: i64, tz_offset_secs: i64) -> u32 {
    local_calendar_parts(unix_secs, tz_offset_secs).1
}

#[must_use]
pub fn current_local_year(unix_secs: i64, tz_offset_secs: i64) -> i32 {
    local_calendar_parts(unix_secs, tz_offset_secs).0
}

fn friendly_device_label(raw_device_id: &str) -> String {
    let low = raw_device_id.trim().to_ascii_lowercase();
    if low.is_empty() {
        return "This Device".to_string();
    }
    if low.contains("android") || low.contains("phone") || low.contains("mobile") {
        return "Android".to_string();
    }
    if low.contains("win") || low.contains("desktop") || low.contains("pc") {
        return "Desktop".to_string();
    }
    raw_device_id.trim().chars().take(18).collect::<String>()
}

fn compute_longest_streak(days: &[i64]) -> u32 {
    let mut best = 0u32;
    let mut run = 0u32;
    let mut prev: Option<i64> = None;
    for &d in days {
        if prev.is_some_and(|p| d == p) {
            continue;
        }
        if prev.is_some_and(|p| d == p + 1) {
            run = run.saturating_add(1);
        } else {
            run = 1;
        }
        if run > best {
            best = run;
        }
        prev = Some(d);
    }
    best
}

fn month_range_label(start_m: usize, end_m: usize) -> String {
    if start_m == end_m {
        MONTH_ABBR[start_m.min(11)].to_string()
    } else {
        format!(
            "{} - {}",
            MONTH_ABBR[start_m.min(11)],
            MONTH_ABBR[end_m.min(11)]
        )
    }
}

/// Pure, deterministic Spotify-Wrapped-style annual recap calculator over local + synced `play_history`.
#[must_use]
pub fn build_annual_recap(
    all_rows: &[RecapInputRow],
    year: i32,
    now_unix_secs: i64,
    tz_offset_secs: i64,
) -> AnnualRecap {
    let tz = tz_offset_secs.clamp(-50_400, 50_400);
    let (now_year, _, _, _, _, today_bucket) = local_calendar_parts(now_unix_secs, tz);

    let mut available_set: HashSet<i32> = HashSet::new();
    available_set.insert(now_year);
    available_set.insert(year);

    let mut prev_year_ms: u64 = 0;
    let mut has_prev_year = false;

    let mut year_rows: Vec<(&RecapInputRow, u32, u32, u32, u32, i64)> = Vec::new();
    for row in all_rows {
        if row.played_at <= 0 {
            continue;
        }
        let (ry, rm, rd, rh, rwd, rday) = local_calendar_parts(row.played_at, tz);
        available_set.insert(ry);
        if ry == year.saturating_sub(1) {
            has_prev_year = true;
            prev_year_ms = prev_year_ms.saturating_add(row.listened_ms);
        }
        if ry == year {
            year_rows.push((row, rm, rd, rh, rwd, rday));
        }
    }

    let mut available_years: Vec<i32> = available_set.into_iter().collect();
    available_years.sort_unstable_by(|a, b| b.cmp(a));

    let total_plays = year_rows.len() as u64;
    if total_plays == 0 {
        return AnnualRecap {
            year,
            available_years,
            prev_year_minutes: has_prev_year.then_some(prev_year_ms / 60_000),
            persona_name: "Blank Canvas".to_string(),
            persona_tagline: "Play a few tracks for 30s+ to unlock your story.".to_string(),
            club_name: "First-Note Club".to_string(),
            club_tagline: "Your listening chapter is just getting started.".to_string(),
            ..AnnualRecap::default()
        };
    }

    let mut total_listened_ms: u64 = 0;
    let mut monthly_plays = [0u64; 12];
    let mut monthly_ms = [0u64; 12];
    let mut hourly_plays = [0u64; 24];
    let mut weekday_plays = 0u64;
    let mut weekend_plays = 0u64;
    let mut day_ms: BTreeMap<i64, u64> = BTreeMap::new();
    struct ArtistAccum {
        display: String,
        plays: u64,
        listened_ms: u64,
        monthly: [u64; 12],
        days: Vec<i64>,
        thumbnail_url: Option<String>,
        track_counts: HashMap<String, (u64, Option<String>)>,
    }
    struct AlbumAccum {
        stat: RecapAlbumStat,
        distinct_tracks: HashSet<String>,
    }
    let mut track_map: HashMap<String, RecapTrackStat> = HashMap::new();
    let mut artist_map: HashMap<String, ArtistAccum> = HashMap::new();
    let mut album_map: HashMap<(String, String), AlbumAccum> = HashMap::new();
    let mut device_map: HashMap<String, (u64, u64)> = HashMap::new();
    let mut era_buckets: [Vec<(&RecapInputRow, usize)>; 3] = [Vec::new(), Vec::new(), Vec::new()];

    for &(row, rm, _rd, rh, rwd, rday) in &year_rows {
        let m_idx = (rm.saturating_sub(1) as usize).min(11);
        let h_idx = (rh as usize).min(23);
        total_listened_ms = total_listened_ms.saturating_add(row.listened_ms);
        monthly_plays[m_idx] = monthly_plays[m_idx].saturating_add(1);
        monthly_ms[m_idx] = monthly_ms[m_idx].saturating_add(row.listened_ms);
        hourly_plays[h_idx] = hourly_plays[h_idx].saturating_add(1);
        if rwd >= 5 {
            weekend_plays = weekend_plays.saturating_add(1);
        } else {
            weekday_plays = weekday_plays.saturating_add(1);
        }
        let day_entry = day_ms.entry(rday).or_insert(0);
        *day_entry = day_entry.saturating_add(row.listened_ms);
        era_buckets[m_idx / 4].push((row, m_idx));

        let clean_title = if row.title.trim().is_empty() {
            "Unknown Track"
        } else {
            row.title.trim()
        };
        let clean_artist = primary_artist_display(&row.artist);
        let artist_lower = clean_artist.to_lowercase();
        let clean_album = row.album.trim();
        let title_key = canonical_title_key(clean_title);

        // Merge identical tracks across Spotify/YTM/compilation variants using canonical `(title, primary_artist)`
        // so playing the same song from two playlists counts as 1 track instead of inflating track/album totals.
        let track_key = if clean_title != "Unknown Track"
            && !title_key.is_empty()
            && !artist_lower.is_empty()
        {
            format!("{title_key}::{artist_lower}")
        } else {
            row.track_id.clone()
        };
        let tr = track_map
            .entry(track_key)
            .or_insert_with(|| RecapTrackStat {
                track_id: row.track_id.clone(),
                title: clean_title.to_string(),
                artist: clean_artist.clone(),
                album: clean_album.to_string(),
                thumbnail_url: row.thumbnail_url.clone(),
                plays: 0,
                listened_ms: 0,
                first_played_at: row.played_at,
                last_played_at: row.played_at,
            });
        tr.plays = tr.plays.saturating_add(1);
        tr.listened_ms = tr.listened_ms.saturating_add(row.listened_ms);
        if tr.thumbnail_url.is_none() && row.thumbnail_url.is_some() {
            tr.thumbnail_url = row.thumbnail_url.clone();
        }
        if tr.title == "Unknown Track" && clean_title != "Unknown Track" {
            tr.title = clean_title.to_string();
        }
        if tr.artist.is_empty() && !clean_artist.is_empty() {
            tr.artist = clean_artist.clone();
        }
        if (tr.album.is_empty() || is_single_release(&tr.album, &tr.title))
            && !clean_album.is_empty()
            && !is_single_release(clean_album, clean_title)
        {
            tr.album = clean_album.to_string();
        }
        if row.played_at < tr.first_played_at {
            tr.first_played_at = row.played_at;
        }
        if row.played_at > tr.last_played_at {
            tr.last_played_at = row.played_at;
        }

        if !artist_lower.is_empty() {
            let entry = artist_map
                .entry(artist_lower.clone())
                .or_insert_with(|| ArtistAccum {
                    display: clean_artist.clone(),
                    plays: 0,
                    listened_ms: 0,
                    monthly: [0; 12],
                    days: Vec::new(),
                    thumbnail_url: row.thumbnail_url.clone(),
                    track_counts: HashMap::new(),
                });
            entry.plays = entry.plays.saturating_add(1);
            entry.listened_ms = entry.listened_ms.saturating_add(row.listened_ms);
            entry.monthly[m_idx] = entry.monthly[m_idx].saturating_add(1);
            entry.days.push(rday);
            if entry.thumbnail_url.is_none() && row.thumbnail_url.is_some() {
                entry.thumbnail_url = row.thumbnail_url.clone();
            }
            if clean_title != "Unknown Track" {
                let tc = entry
                    .track_counts
                    .entry(clean_title.to_string())
                    .or_insert_with(|| (0, row.thumbnail_url.clone()));
                tc.0 = tc.0.saturating_add(1);
                if tc.1.is_none() && row.thumbnail_url.is_some() {
                    tc.1 = row.thumbnail_url.clone();
                }
            }
        }

        // Spotify-aligned Album grouping: exclude standalone singles / EPs / placeholders, strip
        // `(Deluxe)` / `(Remastered)` edition noise, and key by `(canonical_album, primary_artist)`
        // so guest features never shatter a single studio album into multiple fragments.
        if !is_single_release(clean_album, clean_title) {
            let album_key = canonical_album_key(clean_album);
            let album_display = clean_album_display(clean_album);
            if !album_key.is_empty() {
                let key = (album_key, artist_lower);
                let al = album_map.entry(key).or_insert_with(|| AlbumAccum {
                    stat: RecapAlbumStat {
                        album: album_display.clone(),
                        artist: clean_artist.clone(),
                        thumbnail_url: row.thumbnail_url.clone(),
                        plays: 0,
                        listened_ms: 0,
                    },
                    distinct_tracks: HashSet::new(),
                });
                al.stat.plays = al.stat.plays.saturating_add(1);
                al.stat.listened_ms = al.stat.listened_ms.saturating_add(row.listened_ms);
                if !title_key.is_empty() {
                    al.distinct_tracks.insert(title_key);
                } else {
                    al.distinct_tracks.insert(row.track_id.clone());
                }
                if album_display.len() < al.stat.album.len() && !album_display.is_empty() {
                    al.stat.album = album_display;
                }
                if al.stat.thumbnail_url.is_none() && row.thumbnail_url.is_some() {
                    al.stat.thumbnail_url = row.thumbnail_url.clone();
                }
            }
        }

        let dev_label = friendly_device_label(&row.device_id);
        let dv = device_map.entry(dev_label).or_insert((0, 0));
        dv.0 = dv.0.saturating_add(1);
        dv.1 = dv.1.saturating_add(row.listened_ms);
    }

    let sorted_days: Vec<i64> = day_ms.keys().copied().collect();
    let active_days = sorted_days.len() as u32;
    let longest_streak_days = compute_longest_streak(&sorted_days);
    let mut current_streak_days = 0u32;
    if let Some(&last_day) = sorted_days.iter().rev().find(|&&d| d <= today_bucket)
        && (last_day == today_bucket || last_day == today_bucket - 1)
    {
        let mut cur = last_day;
        let mut run = 0u32;
        for &d in sorted_days.iter().rev() {
            if d > last_day {
                continue;
            }
            if d == cur {
                run = run.saturating_add(1);
                cur -= 1;
            } else {
                break;
            }
        }
        current_streak_days = run;
    }

    let mut biggest_day_date = String::new();
    let mut biggest_day_ms = 0u64;
    for (&day, &ms) in &day_ms {
        if ms > biggest_day_ms || biggest_day_date.is_empty() {
            biggest_day_ms = ms;
            let (by, bm, bd) = civil_from_days(day);
            biggest_day_date = format!("{by:04}-{bm:02}-{bd:02}");
        }
    }

    let mut monthly_minutes = [0u64; 12];
    let mut peak_month_idx = 0usize;
    let mut peak_month_ms = 0u64;
    for i in 0..12 {
        monthly_minutes[i] = monthly_ms[i] / 60_000;
        if monthly_ms[i] > peak_month_ms
            || (monthly_ms[i] == peak_month_ms && monthly_plays[i] > monthly_plays[peak_month_idx])
        {
            peak_month_ms = monthly_ms[i];
            peak_month_idx = i;
        }
    }
    let peak_month = (peak_month_idx + 1) as u8;

    let mut peak_hour = 0u8;
    let mut peak_hour_plays = 0u64;
    for (h, &cnt) in hourly_plays.iter().enumerate() {
        if cnt > peak_hour_plays {
            peak_hour_plays = cnt;
            peak_hour = h as u8;
        }
    }

    let unique_tracks = track_map.len() as u64;
    let unique_artists = artist_map.len() as u64;
    // Spotify Wrapped album qualification: count real multi-track studio albums explored (>=2
    // distinct tracks) so shuffling 100 songs from playlists never inflates album count to ~100.
    // Fall back gracefully on tiny histories where no album has 2+ tracks yet.
    let multi_track_album_count = album_map
        .values()
        .filter(|a| a.distinct_tracks.len() >= 2)
        .count() as u64;
    let repeated_album_count = album_map.values().filter(|a| a.stat.plays >= 2).count() as u64;
    let unique_albums = if multi_track_album_count > 0 {
        multi_track_album_count
    } else if repeated_album_count > 0 {
        repeated_album_count
    } else if total_plays <= 5 {
        album_map.len() as u64
    } else {
        0
    };

    let repeat_plays: u64 = track_map
        .values()
        .filter(|t| t.plays >= 2)
        .map(|t| t.plays)
        .sum();
    let replay_pct = ((repeat_plays.saturating_mul(100)) / total_plays.max(1)).min(100) as u8;
    let discovery_pct = 100u8.saturating_sub(replay_pct);

    let mut top_tracks: Vec<RecapTrackStat> = track_map.into_values().collect();
    top_tracks.sort_by(|a, b| {
        b.plays
            .cmp(&a.plays)
            .then_with(|| b.listened_ms.cmp(&a.listened_ms))
            .then_with(|| a.title.cmp(&b.title))
    });
    top_tracks.truncate(10);

    let mut top_artists: Vec<RecapArtistStat> = artist_map
        .into_values()
        .map(|mut acc| {
            acc.days.sort_unstable();
            let streak = compute_longest_streak(&acc.days);
            let best_track = acc
                .track_counts
                .into_iter()
                .max_by(|a, b| a.1.0.cmp(&b.1.0).then_with(|| b.0.cmp(&a.0)));
            let (top_track_title, best_thumb) = match best_track {
                Some((t, (_, thumb))) => (t, thumb),
                None => (String::new(), None),
            };
            RecapArtistStat {
                artist: acc.display,
                plays: acc.plays,
                listened_ms: acc.listened_ms,
                longest_streak_days: streak,
                monthly_plays: acc.monthly,
                thumbnail_url: best_thumb.or(acc.thumbnail_url),
                top_track_title,
            }
        })
        .collect();
    top_artists.sort_by(|a, b| {
        b.plays
            .cmp(&a.plays)
            .then_with(|| b.listened_ms.cmp(&a.listened_ms))
            .then_with(|| a.artist.cmp(&b.artist))
    });
    top_artists.truncate(5);

    let mut scored_albums: Vec<(bool, u64, RecapAlbumStat)> = album_map
        .into_values()
        .filter(|a| {
            a.distinct_tracks.len() >= 2
                || (multi_track_album_count < 5 && (a.stat.plays >= 2 || total_plays <= 5))
        })
        .map(|a| {
            let distinct = a.distinct_tracks.len().max(1) as u64;
            let is_multi = distinct >= 2;
            let album_score = distinct.saturating_mul(
                a.stat
                    .plays
                    .saturating_mul(2)
                    .saturating_add(a.stat.listened_ms / 120_000),
            );
            (is_multi, album_score, a.stat)
        })
        .collect();
    scored_albums.sort_by(|a, b| {
        b.0.cmp(&a.0)
            .then_with(|| b.1.cmp(&a.1))
            .then_with(|| b.2.plays.cmp(&a.2.plays))
            .then_with(|| b.2.listened_ms.cmp(&a.2.listened_ms))
            .then_with(|| a.2.album.cmp(&b.2.album))
    });
    let mut top_albums: Vec<RecapAlbumStat> =
        scored_albums.into_iter().map(|(_, _, s)| s).collect();
    top_albums.truncate(5);

    let mut device_mix: Vec<RecapDeviceStat> = device_map
        .into_iter()
        .map(|(device_label, (plays, listened_ms))| RecapDeviceStat {
            device_label,
            plays,
            listened_ms,
        })
        .collect();
    device_mix.sort_by(|a, b| {
        b.listened_ms
            .cmp(&a.listened_ms)
            .then_with(|| b.plays.cmp(&a.plays))
    });

    let era_meta = [
        ("Chapter I", "Early Year"),
        ("Chapter II", "Mid-Year Drift"),
        ("Chapter III", "Late-Year Sound"),
    ];
    let mut eras = Vec::new();
    for (idx, bucket) in era_buckets.iter().enumerate() {
        if bucket.is_empty() {
            continue;
        }
        let mut min_m = 11usize;
        let mut max_m = 0usize;
        let mut a_cnt: HashMap<String, (String, u64)> = HashMap::new();
        let mut t_cnt: HashMap<&str, (u64, &str, &str, Option<&str>)> = HashMap::new();
        let mut fallback_thumb: Option<&str> = None;
        for &(row, m_idx) in bucket {
            min_m = min_m.min(m_idx);
            max_m = max_m.max(m_idx);
            if fallback_thumb.is_none() && row.thumbnail_url.is_some() {
                fallback_thumb = row.thumbnail_url.as_deref();
            }
            let artist = primary_artist_display(&row.artist);
            if !artist.is_empty() {
                let entry = a_cnt
                    .entry(artist.to_lowercase())
                    .or_insert_with(|| (artist.clone(), 0));
                entry.1 = entry.1.saturating_add(1);
            }
            let title = row.title.trim();
            if !title.is_empty() {
                let te = t_cnt.entry(title).or_insert_with(|| {
                    (
                        0,
                        row.track_id.as_str(),
                        row.artist.as_str(),
                        row.thumbnail_url.as_deref(),
                    )
                });
                te.0 = te.0.saturating_add(1);
                if te.2.is_empty() && !row.artist.trim().is_empty() {
                    te.2 = row.artist.as_str();
                }
                if te.3.is_none() && row.thumbnail_url.is_some() {
                    te.3 = row.thumbnail_url.as_deref();
                }
            }
        }
        let top_artist = a_cnt
            .into_values()
            .max_by(|a, b| a.1.cmp(&b.1).then_with(|| b.0.cmp(&a.0)))
            .map(|(k, _)| k)
            .unwrap_or_else(|| "Various Artists".to_string());
        let (top_track_title, top_track_id, top_track_artist, era_thumb) = t_cnt
            .into_iter()
            .max_by(|a, b| a.1.0.cmp(&b.1.0).then_with(|| b.0.cmp(a.0)))
            .map(|(title, (_, tid, tartist, thumb))| {
                (
                    title.to_string(),
                    tid.to_string(),
                    if tartist.is_empty() {
                        top_artist.clone()
                    } else {
                        tartist.to_string()
                    },
                    thumb.or(fallback_thumb).map(ToOwned::to_owned),
                )
            })
            .unwrap_or_else(|| {
                (
                    String::new(),
                    String::new(),
                    top_artist.clone(),
                    fallback_thumb.map(ToOwned::to_owned),
                )
            });
        let plays = bucket.len() as u64;
        let vibe_tagline = if plays >= 60 {
            format!("Heavy rotation era led by {top_artist}")
        } else {
            format!("{} defined by {top_artist}", era_meta[idx].1)
        };
        let seq_label = match eras.len() {
            0 => "Chapter I",
            1 => "Chapter II",
            _ => "Chapter III",
        };
        eras.push(RecapEra {
            label: seq_label.to_string(),
            month_range: month_range_label(min_m, max_m),
            top_artist,
            top_track_title,
            plays,
            vibe_tagline,
            top_track_id,
            thumbnail_url: era_thumb,
            top_track_artist,
        });
    }

    let late_night_plays: u64 =
        hourly_plays[22..24].iter().sum::<u64>() + hourly_plays[0..4].iter().sum::<u64>();
    let morning_plays: u64 = hourly_plays[5..11].iter().sum();
    let golden_plays: u64 = hourly_plays[16..20].iter().sum();

    let (persona_name, persona_tagline) =
        if late_night_plays.saturating_mul(100) / total_plays >= 35 {
            (
                "Night Owl",
                "Over a third of your plays landed after dark between 10 PM and 4 AM.",
            )
        } else if morning_plays.saturating_mul(100) / total_plays >= 35 {
            (
                "Dawn Listener",
                "You start the day early with soundtracking routines before noon.",
            )
        } else if weekend_plays.saturating_mul(100) / total_plays >= 45 {
            (
                "Weekend Marathoneer",
                "Your deepest sessions explode on Saturdays and Sundays.",
            )
        } else if replay_pct >= 65 {
            (
                "Deep Repeater",
                "When a song hits, you stay locked in until every lyric is muscle memory.",
            )
        } else if discovery_pct >= 70 && unique_artists >= 8 {
            (
                "Sonic Explorer",
                "You constantly chase new voices and fresh releases across your library.",
            )
        } else if golden_plays.saturating_mul(100) / total_plays >= 30 {
            (
                "Golden Hour",
                "Late afternoons and sunsets are your prime listening window.",
            )
        } else {
            (
                "All-Day Anchor",
                "Steady, balanced playback woven seamlessly across your entire week.",
            )
        };

    let (club_name, club_tagline) = if replay_pct >= 60 {
        (
            "Obsidian Repeaters",
            "Built for comfort anthems and loyal heavy rotation.",
        )
    } else if late_night_plays.saturating_mul(100) / total_plays >= 30 {
        (
            "Midnight Architects",
            "Headphones on, screen dimmed, late-night ambience dialed in.",
        )
    } else if unique_albums > 0
        && total_plays / unique_albums.max(1) >= 4
        && unique_albums <= unique_tracks
    {
        (
            "Album Purists",
            "You stay loyal to full records instead of skipping singles.",
        )
    } else if discovery_pct >= 65 {
        (
            "Quick-Pick Explorers",
            "Fresh queues, wide taste, and always finding the next obsession.",
        )
    } else {
        (
            "Full-Spectrum Club",
            "A grounded balance of familiar favorites and new discoveries.",
        )
    };

    let total_minutes = total_listened_ms / 60_000;
    let total_days_tenths =
        ((total_listened_ms.saturating_mul(10)) / 86_400_000).min(u32::MAX as u64) as u32;

    AnnualRecap {
        year,
        available_years,
        total_plays,
        total_listened_ms,
        total_minutes,
        total_days_tenths,
        unique_tracks,
        unique_artists,
        unique_albums,
        prev_year_minutes: has_prev_year.then_some(prev_year_ms / 60_000),
        active_days,
        longest_streak_days,
        current_streak_days,
        biggest_day_date,
        biggest_day_minutes: biggest_day_ms / 60_000,
        monthly_plays,
        monthly_minutes,
        peak_month,
        hourly_plays,
        peak_hour,
        weekday_plays,
        weekend_plays,
        top_tracks,
        top_artists,
        top_albums,
        eras,
        persona_name: persona_name.to_string(),
        persona_tagline: persona_tagline.to_string(),
        club_name: club_name.to_string(),
        club_tagline: club_tagline.to_string(),
        replay_pct,
        discovery_pct,
        device_mix,
        has_sufficient_data: true,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn civil_from_days_handles_epoch_and_leap_years() {
        assert_eq!(civil_from_days(0), (1970, 1, 1));
        // 2024-02-29 is leap day
        assert_eq!(civil_from_days(19_782), (2024, 2, 29));
        // 2026-12-26
        assert_eq!(civil_from_days(20_813), (2026, 12, 26));
    }

    #[test]
    fn build_annual_recap_aggregates_eras_sprint_streaks_and_device_mix() {
        let mk =
            |tid: &str, title: &str, artist: &str, album: &str, dev: &str, ts: i64, ms: u64| {
                RecapInputRow {
                    track_id: tid.to_string(),
                    title: title.to_string(),
                    artist: artist.to_string(),
                    album: album.to_string(),
                    thumbnail_url: None,
                    device_id: dev.to_string(),
                    played_at: ts,
                    listened_ms: ms,
                }
            };
        // 2026-01-10 23:00 UTC, 2026-01-11 23:30 UTC, 2026-06-15 23:10 UTC, 2026-11-20 23:20 UTC
        let rows = vec![
            mk(
                "t1",
                "Night",
                "Artist A",
                "Album One",
                "desktop-1",
                1_768_086_000,
                180_000,
            ),
            mk(
                "t1",
                "Night",
                "Artist A",
                "Album One",
                "android-1",
                1_768_174_200,
                180_000,
            ),
            mk(
                "t2",
                "Summer",
                "Artist B",
                "Album Two",
                "desktop-1",
                1_781_565_000,
                240_000,
            ),
            mk(
                "t1",
                "Night",
                "Artist A",
                "Album One",
                "android-1",
                1_795_216_800,
                180_000,
            ),
            // Prior year row
            mk(
                "t0",
                "Old",
                "Artist Z",
                "Old LP",
                "desktop-1",
                1_736_000_000,
                120_000,
            ),
        ];
        let recap = build_annual_recap(&rows, 2026, 1_798_243_200, 0);
        assert!(recap.has_sufficient_data);
        assert_eq!(recap.total_plays, 4);
        assert_eq!(recap.total_minutes, 13);
        assert_eq!(recap.prev_year_minutes, Some(2));
        assert_eq!(recap.longest_streak_days, 2);
        assert_eq!(recap.top_tracks[0].track_id, "t1");
        assert_eq!(recap.top_tracks[0].plays, 3);
        assert_eq!(recap.top_artists[0].artist, "Artist A");
        assert_eq!(recap.top_artists[0].top_track_title, "Night");
        assert_eq!(recap.top_artists[0].monthly_plays[0], 2);
        assert_eq!(recap.top_artists[0].monthly_plays[10], 1);
        assert_eq!(recap.eras.len(), 3);
        assert_eq!(recap.eras[0].top_track_id, "t1");
        assert_eq!(recap.device_mix.len(), 2);
        assert_eq!(recap.persona_name, "Night Owl");
        assert_eq!(recap.available_years, vec![2026, 2025]);
    }

    #[test]
    fn build_annual_recap_excludes_singles_merges_deluxe_and_splits_collabs() {
        let mk = |tid: &str, title: &str, artist: &str, album: &str, ts: i64| RecapInputRow {
            track_id: tid.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: album.to_string(),
            thumbnail_url: None,
            device_id: "android".to_string(),
            played_at: ts,
            listened_ms: 180_000,
        };
        let rows = vec![
            // Same studio album split across standard + Deluxe + featured guest -> must merge into 1 album
            mk(
                "a1",
                "Into You",
                "Ariana Grande",
                "Dangerous Woman",
                1_770_000_000,
            ),
            mk(
                "a2",
                "Side To Side",
                "Ariana Grande, Nicki Minaj",
                "Dangerous Woman (Deluxe)",
                1_770_000_300,
            ),
            // Same song played from two sources -> must dedup into 1 track with 2 plays
            mk("d1", "Dandelions", "Ruth B.", "Safe Haven", 1_770_000_600),
            mk(
                "d2",
                "Dandelions",
                "Ruth B.",
                "Simping Songs",
                1_770_000_900,
            ),
            // Standalone singles & YTM placeholders -> must NOT count as studio albums
            mk(
                "s1",
                "Attention",
                "Charlie Puth",
                "Attention",
                1_770_001_200,
            ),
            mk(
                "s2",
                "Calling All My Lovelies",
                "Bruno Mars · Single",
                "YouTube Music",
                1_770_001_500,
            ),
            mk(
                "s3",
                "goodbye to love",
                "Rex Orange County",
                "hate this city / goodbye to love",
                1_770_001_800,
            ),
            // Single stray track from another album -> should not inflate qualified multi-track unique_albums
            mk(
                "x1",
                "Save Your Tears",
                "The Weeknd",
                "After Hours",
                1_770_002_100,
            ),
        ];
        let recap = build_annual_recap(&rows, 2026, 1_798_243_200, 0);
        // 7 distinct songs (d1 & d2 merged)
        assert_eq!(recap.unique_tracks, 7);
        // Only 1 qualified multi-track studio album ("Dangerous Woman")
        assert_eq!(recap.unique_albums, 1);
        assert_eq!(recap.top_albums[0].album, "Dangerous Woman");
        assert_eq!(recap.top_albums[0].artist, "Ariana Grande");
        assert_eq!(recap.top_albums[0].plays, 2);
        // "Bruno Mars · Single" cleaned to "Bruno Mars" and Ariana Grande collabs merged (2 plays)
        assert!(
            recap
                .top_artists
                .iter()
                .any(|a| a.artist == "Ariana Grande" && a.plays == 2)
        );
        assert!(
            recap
                .top_artists
                .iter()
                .all(|a| !a.artist.contains("Single"))
        );
        assert!(
            recap
                .top_tracks
                .iter()
                .any(|t| t.title == "Dandelions" && t.plays == 2)
        );
    }
}
