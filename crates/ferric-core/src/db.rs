use crate::CoreResult;
use crate::eq::EqConfig;
use crate::models::{
    AccountSettings, DiscordRpcSettings, ListeningStatsSummary, OfflineDownloadRecord,
    PlayHistorySyncRecord, PlaybackDspSettings, Playlist, SessionResumeState, Track, TrackSource,
    UpdateSettings,
};
use crate::recap::{AnnualRecap, RecapInputRow, build_annual_recap};
use crate::theme::ThemeConfig;
use rusqlite::{Connection, OptionalExtension, params};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;
use std::path::{Path, PathBuf};

/// Persisted trusted Connect peer with its 32-byte per-pair E2EE key (encrypted at rest in SQLite).
#[derive(Clone, PartialEq, Eq)]
pub struct PairedDeviceRow {
    pub device_id: String,
    pub device_name: String,
    pub device_kind: String,
    pub pair_key_hex: String,
    pub trusted_at_utc: i64,
}

impl std::fmt::Debug for PairedDeviceRow {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("PairedDeviceRow")
            .field("device_id", &self.device_id)
            .field("device_name", &self.device_name)
            .field("device_kind", &self.device_kind)
            .field("has_pair_key", &(!self.pair_key_hex.is_empty()))
            .field("trusted_at_utc", &self.trusted_at_utc)
            .finish()
    }
}

impl Drop for PairedDeviceRow {
    fn drop(&mut self) {
        crate::secrets::zeroize_string(&mut self.pair_key_hex);
    }
}

/// Per-account incremental Supabase cloud sync watermark persisted in `settings`.
#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(default)]
pub struct CloudSyncCursor {
    pub push_played_at: i64,
    pub push_row_id: i64,
    pub pull_played_at: i64,
    pub pull_uid: String,
    pub last_sync_unix: i64,
    pub claimed_guest_key: String,
}

/// Persistent SQLite WAL database for tracks, playlists, settings, theme, EQ, and cached lyrics.
pub struct LibraryDb {
    conn: Connection,
    checkpoint_on_drop: bool,
}

impl LibraryDb {
    pub fn open(path: &Path) -> CoreResult<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let conn = Connection::open(path)?;
        conn.busy_timeout(std::time::Duration::from_millis(5_000))?;
        conn.pragma_update(None, "journal_mode", "WAL")?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        conn.pragma_update(None, "secure_delete", "ON")?;
        conn.pragma_update(None, "journal_size_limit", 16_777_216_i64)?;
        conn.pragma_update(None, "auto_vacuum", "INCREMENTAL")?;
        conn.pragma_update(None, "cache_size", -512_i64)?;
        conn.pragma_update(None, "mmap_size", 0_i64)?;
        conn.pragma_update(None, "temp_store", "FILE")?;
        let mut db = Self {
            conn,
            checkpoint_on_drop: true,
        };
        db.migrate()?;
        Ok(db)
    }

    pub fn open_in_dir(dir: &Path) -> CoreResult<Self> {
        Self::open(&dir.join("ferric.db"))
    }

    /// Open an already-migrated SQLite WAL database on a background worker thread without
    /// re-running DDL/PRAGMA migrations (minimizes write-lock contention).
    pub fn open_existing(path: &Path) -> CoreResult<Self> {
        let conn = Connection::open(path)?;
        conn.busy_timeout(std::time::Duration::from_millis(5_000))?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        conn.pragma_update(None, "cache_size", -256_i64)?;
        Ok(Self {
            conn,
            checkpoint_on_drop: false,
        })
    }

    pub fn open_in_memory() -> CoreResult<Self> {
        let conn = Connection::open_in_memory()?;
        conn.pragma_update(None, "foreign_keys", "ON")?;
        let mut db = Self {
            conn,
            checkpoint_on_drop: false,
        };
        db.migrate()?;
        Ok(db)
    }

    fn has_column(&self, table: &str, col_name: &str) -> CoreResult<bool> {
        // Table name is exclusively a compile-time constant passed by `migrate()`.
        let pragma_sql = format!("PRAGMA table_info({table})");
        let mut stmt = self.conn.prepare(&pragma_sql)?;
        let mut rows = stmt.query([])?;
        while let Some(row) = rows.next()? {
            let name: String = row.get(1)?;
            if name.eq_ignore_ascii_case(col_name) {
                return Ok(true);
            }
        }
        Ok(false)
    }

    fn migrate(&mut self) -> CoreResult<()> {
        self.conn.execute_batch(
            r#"
            CREATE TABLE IF NOT EXISTS tracks (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                duration_ms INTEGER NOT NULL,
                file_path TEXT,
                source TEXT NOT NULL,
                codec TEXT NOT NULL,
                sample_rate INTEGER NOT NULL DEFAULT 0,
                bit_depth INTEGER NOT NULL DEFAULT 0,
                bitrate_kbps INTEGER NOT NULL DEFAULT 0,
                isrc TEXT,
                spotify_id TEXT,
                youtube_video_id TEXT,
                thumbnail_url TEXT,
                replay_gain_db INTEGER NOT NULL DEFAULT 0,
                liked INTEGER NOT NULL DEFAULT 0,
                added_at INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );
            CREATE INDEX IF NOT EXISTS idx_tracks_title ON tracks(title);
            CREATE INDEX IF NOT EXISTS idx_tracks_artist ON tracks(artist);
            CREATE INDEX IF NOT EXISTS idx_tracks_isrc ON tracks(isrc);
            CREATE INDEX IF NOT EXISTS idx_tracks_isrc_nocase
                ON tracks(isrc COLLATE NOCASE) WHERE isrc IS NOT NULL;
            CREATE INDEX IF NOT EXISTS idx_tracks_source ON tracks(source);
            CREATE INDEX IF NOT EXISTS idx_tracks_liked ON tracks(liked) WHERE liked = 1;
            CREATE INDEX IF NOT EXISTS idx_tracks_album_nocase ON tracks(album COLLATE NOCASE);
            CREATE INDEX IF NOT EXISTS idx_tracks_artist_nocase
                ON tracks(artist COLLATE NOCASE, album COLLATE NOCASE, title COLLATE NOCASE);

            CREATE TABLE IF NOT EXISTS playlists (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                source TEXT NOT NULL,
                etag TEXT,
                description TEXT NOT NULL DEFAULT '',
                thumbnail_url TEXT,
                updated_at INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );

            CREATE TABLE IF NOT EXISTS playlist_tracks (
                playlist_id TEXT NOT NULL,
                position INTEGER NOT NULL,
                track_id TEXT NOT NULL,
                PRIMARY KEY (playlist_id, position)
            );
            CREATE INDEX IF NOT EXISTS idx_playlist_tracks_track_id
                ON playlist_tracks(track_id);

            CREATE TABLE IF NOT EXISTS music_folders (
                path TEXT PRIMARY KEY,
                added_at INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );

            CREATE TABLE IF NOT EXISTS app_settings (
                key TEXT PRIMARY KEY,
                value_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS lyrics_cache (
                track_key TEXT PRIMARY KEY,
                synced_lrc TEXT NOT NULL,
                updated_at INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );
            CREATE INDEX IF NOT EXISTS idx_lyrics_cache_updated
                ON lyrics_cache(updated_at);

            CREATE TABLE IF NOT EXISTS track_lyrics_offsets (
                track_id TEXT PRIMARY KEY,
                offset_ms INTEGER NOT NULL DEFAULT 0
            );

            CREATE INDEX IF NOT EXISTS idx_tracks_spotify_id
                ON tracks(spotify_id) WHERE spotify_id IS NOT NULL;
            CREATE INDEX IF NOT EXISTS idx_tracks_youtube_id
                ON tracks(youtube_video_id) WHERE youtube_video_id IS NOT NULL;

            CREATE TABLE IF NOT EXISTS paired_devices (
                device_id TEXT PRIMARY KEY,
                device_name TEXT NOT NULL,
                last_seen_utc INTEGER NOT NULL DEFAULT (strftime('%s','now')),
                device_kind TEXT NOT NULL DEFAULT 'desktop',
                pair_key_enc TEXT NOT NULL DEFAULT '',
                trusted_at_utc INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );

            CREATE TABLE IF NOT EXISTS offline_downloads (
                track_id TEXT PRIMARY KEY,
                local_path TEXT NOT NULL,
                size_bytes INTEGER NOT NULL DEFAULT 0,
                codec TEXT NOT NULL DEFAULT '',
                quality TEXT NOT NULL DEFAULT 'high',
                downloaded_at INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );

            CREATE TABLE IF NOT EXISTS play_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                track_id TEXT NOT NULL,
                artist TEXT NOT NULL,
                played_at INTEGER NOT NULL,
                listened_ms INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_play_history_played_at
                ON play_history(played_at);
            CREATE INDEX IF NOT EXISTS idx_play_history_artist
                ON play_history(artist);
            CREATE INDEX IF NOT EXISTS idx_play_history_track_id
                ON play_history(track_id);

            CREATE TABLE IF NOT EXISTS recent_track_meta (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                artist TEXT NOT NULL,
                album TEXT NOT NULL,
                duration_ms INTEGER NOT NULL,
                file_path TEXT,
                source TEXT NOT NULL,
                codec TEXT NOT NULL,
                sample_rate INTEGER NOT NULL DEFAULT 0,
                bit_depth INTEGER NOT NULL DEFAULT 0,
                bitrate_kbps INTEGER NOT NULL DEFAULT 0,
                isrc TEXT,
                spotify_id TEXT,
                youtube_video_id TEXT,
                thumbnail_url TEXT,
                replay_gain_db INTEGER NOT NULL DEFAULT 0,
                liked INTEGER NOT NULL DEFAULT 0,
                updated_at INTEGER NOT NULL DEFAULT (strftime('%s','now'))
            );
            CREATE INDEX IF NOT EXISTS idx_recent_track_meta_updated
                ON recent_track_meta(updated_at DESC);
            "#,
        )?;
        // Checked transactional schema upgrades for existing user databases.
        let need_track_thumb = !self.has_column("tracks", "thumbnail_url")?;
        let need_pl_thumb = !self.has_column("playlists", "thumbnail_url")?;
        let need_pl_created = !self.has_column("playlists", "created_at")?;
        let need_pd_kind = !self.has_column("paired_devices", "device_kind")?;
        let need_pd_key = !self.has_column("paired_devices", "pair_key_enc")?;
        let need_pd_trusted = !self.has_column("paired_devices", "trusted_at_utc")?;
        let need_ph_uid = !self.has_column("play_history", "event_uid")?;
        let need_ph_dev = !self.has_column("play_history", "device_id")?;
        let need_ph_title = !self.has_column("play_history", "title")?;
        let need_ph_album = !self.has_column("play_history", "album")?;
        let need_ph_dur = !self.has_column("play_history", "duration_ms")?;
        let need_ph_source = !self.has_column("play_history", "source")?;
        let need_ph_thumb = !self.has_column("play_history", "thumbnail_url")?;
        let need_ph_owner = !self.has_column("play_history", "owner_account")?;
        if need_track_thumb
            || need_pl_thumb
            || need_pl_created
            || need_pd_kind
            || need_pd_key
            || need_pd_trusted
            || need_ph_uid
            || need_ph_dev
            || need_ph_title
            || need_ph_album
            || need_ph_dur
            || need_ph_source
            || need_ph_thumb
            || need_ph_owner
        {
            let tx = self.conn.transaction()?;
            if need_track_thumb {
                tx.execute("ALTER TABLE tracks ADD COLUMN thumbnail_url TEXT", [])?;
            }
            if need_pl_thumb {
                tx.execute("ALTER TABLE playlists ADD COLUMN thumbnail_url TEXT", [])?;
            }
            if need_pl_created {
                tx.execute(
                    "ALTER TABLE playlists ADD COLUMN created_at INTEGER NOT NULL DEFAULT 0",
                    [],
                )?;
                tx.execute(
                    "UPDATE playlists SET created_at = (updated_at * 1000) + rowid WHERE created_at = 0",
                    [],
                )?;
            }
            if need_pd_kind {
                tx.execute(
                    "ALTER TABLE paired_devices ADD COLUMN device_kind TEXT NOT NULL DEFAULT 'desktop'",
                    [],
                )?;
            }
            if need_pd_key {
                tx.execute(
                    "ALTER TABLE paired_devices ADD COLUMN pair_key_enc TEXT NOT NULL DEFAULT ''",
                    [],
                )?;
            }
            if need_pd_trusted {
                tx.execute(
                    "ALTER TABLE paired_devices ADD COLUMN trusted_at_utc INTEGER NOT NULL DEFAULT 0",
                    [],
                )?;
            }
            if need_ph_uid {
                tx.execute("ALTER TABLE play_history ADD COLUMN event_uid TEXT", [])?;
            }
            if need_ph_dev {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN device_id TEXT NOT NULL DEFAULT ''",
                    [],
                )?;
            }
            if need_ph_title {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN title TEXT NOT NULL DEFAULT ''",
                    [],
                )?;
            }
            if need_ph_album {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN album TEXT NOT NULL DEFAULT ''",
                    [],
                )?;
            }
            if need_ph_dur {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0",
                    [],
                )?;
            }
            if need_ph_source {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN source TEXT NOT NULL DEFAULT ''",
                    [],
                )?;
            }
            if need_ph_thumb {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN thumbnail_url TEXT NOT NULL DEFAULT ''",
                    [],
                )?;
            }
            if need_ph_owner {
                tx.execute(
                    "ALTER TABLE play_history ADD COLUMN owner_account TEXT NOT NULL DEFAULT 'guest'",
                    [],
                )?;
            }
            tx.execute(
                "CREATE UNIQUE INDEX IF NOT EXISTS idx_play_history_event_uid \
                 ON play_history(event_uid) WHERE event_uid IS NOT NULL AND event_uid != ''",
                [],
            )?;
            tx.commit()?;
        }
        let _ = self.conn.execute_batch(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_play_history_event_uid \
                 ON play_history(event_uid) WHERE event_uid IS NOT NULL AND event_uid != ''; \
             CREATE INDEX IF NOT EXISTS idx_play_history_owner_played_id \
                 ON play_history(LOWER(owner_account), played_at, id); \
             CREATE INDEX IF NOT EXISTS idx_play_history_track_played_id \
                 ON play_history(track_id, played_at DESC, id DESC); \
             CREATE INDEX IF NOT EXISTS idx_tracks_liked_added \
                 ON tracks(liked, added_at DESC, title COLLATE NOCASE) WHERE liked = 1; \
             CREATE INDEX IF NOT EXISTS idx_tracks_source_sort \
                 ON tracks(source, artist COLLATE NOCASE, album COLLATE NOCASE, title COLLATE NOCASE); \
             CREATE INDEX IF NOT EXISTS idx_tracks_missing_path \
                 ON tracks(file_path) WHERE file_path IS NULL; \
             CREATE INDEX IF NOT EXISTS idx_playlists_created \
                 ON playlists(created_at DESC, name COLLATE NOCASE);",
        );
        // One-time heal: clear previously cached Spotify -> YouTube video IDs resolved by the
        // older loose matcher (which could bind to a different song by the same artist when YTM's
        // regional Songs tab omitted the track). Offline downloads are preserved untouched.
        let migrated: Option<String> = self
            .conn
            .query_row(
                "SELECT value_json FROM app_settings WHERE key = 'spotify_ytm_match_v2_migrated'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        if migrated.is_none() {
            let tx = self.conn.transaction()?;
            tx.execute(
                "UPDATE tracks \
                 SET youtube_video_id = NULL \
                 WHERE source = 'SPOTIFY' \
                   AND youtube_video_id IS NOT NULL \
                   AND id NOT IN (SELECT track_id FROM offline_downloads)",
                [],
            )?;
            tx.execute(
                "UPDATE recent_track_meta \
                 SET youtube_video_id = NULL \
                 WHERE source = 'SPOTIFY' \
                   AND youtube_video_id IS NOT NULL \
                   AND id NOT IN (SELECT track_id FROM offline_downloads)",
                [],
            )?;
            tx.execute(
                "INSERT OR REPLACE INTO app_settings (key, value_json) \
                 VALUES ('spotify_ytm_match_v2_migrated', '1')",
                [],
            )?;
            tx.commit()?;
        }
        // One-time v3 heal: scrub legacy ephemeral `stream_cache` paths that older builds persisted
        // into `tracks.file_path` (which bypassed updated `youtube_video_id` bindings and replayed
        // stale wrong songs straight off disk), and clear non-offline Spotify video IDs so the
        // stricter studio-master matcher rebinds cleanly. Local library files and offline downloads
        // are never touched.
        let migrated_v3: Option<String> = self
            .conn
            .query_row(
                "SELECT value_json FROM app_settings WHERE key = 'spotify_ytm_match_v3_migrated'",
                [],
                |r| r.get(0),
            )
            .optional()?;
        if migrated_v3.is_none() {
            let tx = self.conn.transaction()?;
            tx.execute(
                "UPDATE tracks \
                 SET file_path = NULL \
                 WHERE UPPER(source) != 'LOCAL' \
                   AND file_path IS NOT NULL \
                   AND LOWER(file_path) LIKE '%stream_cache%'",
                [],
            )?;
            tx.execute(
                "UPDATE tracks \
                 SET youtube_video_id = NULL \
                 WHERE UPPER(source) = 'SPOTIFY' \
                   AND youtube_video_id IS NOT NULL \
                   AND id NOT IN (SELECT track_id FROM offline_downloads)",
                [],
            )?;
            tx.execute(
                "UPDATE recent_track_meta \
                 SET youtube_video_id = NULL \
                 WHERE UPPER(source) = 'SPOTIFY' \
                   AND youtube_video_id IS NOT NULL \
                   AND id NOT IN (SELECT track_id FROM offline_downloads)",
                [],
            )?;
            tx.execute(
                "INSERT OR REPLACE INTO app_settings (key, value_json) \
                 VALUES ('spotify_ytm_match_v3_migrated', '1')",
                [],
            )?;
            tx.commit()?;
        }
        Ok(())
    }

    pub fn upsert_tracks(&mut self, tracks: &[Track]) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        let mut count = 0usize;
        {
            let mut stmt = tx.prepare(
                r#"
                INSERT INTO tracks (
                    id, title, artist, album, duration_ms, file_path, source,
                    codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                    spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
                ) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17)
                ON CONFLICT(id) DO UPDATE SET
                    title = excluded.title,
                    artist = excluded.artist,
                    album = excluded.album,
                    duration_ms = CASE
                        WHEN excluded.duration_ms > 0 THEN excluded.duration_ms
                        ELSE tracks.duration_ms
                    END,
                    file_path = COALESCE(excluded.file_path, tracks.file_path),
                    codec = CASE
                        WHEN excluded.file_path IS NULL AND tracks.file_path IS NOT NULL AND tracks.codec != '' THEN tracks.codec
                        ELSE excluded.codec
                    END,
                    sample_rate = CASE
                        WHEN excluded.sample_rate > 0 THEN excluded.sample_rate
                        ELSE tracks.sample_rate
                    END,
                    bit_depth = CASE
                        WHEN excluded.bit_depth > 0 THEN excluded.bit_depth
                        ELSE tracks.bit_depth
                    END,
                    bitrate_kbps = CASE
                        WHEN excluded.bitrate_kbps > 0 THEN excluded.bitrate_kbps
                        ELSE tracks.bitrate_kbps
                    END,
                    isrc = COALESCE(NULLIF(excluded.isrc, ''), tracks.isrc),
                    spotify_id = COALESCE(excluded.spotify_id, tracks.spotify_id),
                    youtube_video_id = COALESCE(excluded.youtube_video_id, tracks.youtube_video_id),
                    replay_gain_db = CASE
                        WHEN excluded.replay_gain_db != 0 THEN excluded.replay_gain_db
                        ELSE tracks.replay_gain_db
                    END,
                    liked = MAX(tracks.liked, excluded.liked),
                    thumbnail_url = COALESCE(excluded.thumbnail_url, tracks.thumbnail_url)
                "#,
            )?;
            for t in tracks {
                let path_str = t.path.as_ref().map(|p| p.to_string_lossy().into_owned());
                stmt.execute(params![
                    t.id,
                    t.title,
                    t.artist,
                    t.album,
                    t.duration_ms as i64,
                    path_str,
                    t.source.as_badge(),
                    t.codec,
                    i64::from(t.sample_rate),
                    i64::from(t.bit_depth),
                    i64::from(t.bitrate_kbps),
                    t.isrc,
                    t.spotify_id,
                    t.youtube_video_id,
                    t.replay_gain_db,
                    i64::from(t.liked),
                    t.thumbnail_url,
                ])?;
                count += 1;
            }
        }
        tx.commit()?;
        Ok(count)
    }

    pub fn list_tracks(&self, search_query: &str) -> CoreResult<Vec<Track>> {
        let q = search_query.trim();
        let mut stmt = if q.is_empty() {
            self.conn.prepare(
                "SELECT id, title, artist, album, duration_ms, file_path, source, codec, sample_rate, bit_depth, bitrate_kbps, isrc, spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url FROM tracks ORDER BY artist COLLATE NOCASE, album COLLATE NOCASE, title COLLATE NOCASE",
            )?
        } else {
            self.conn.prepare(
                "SELECT id, title, artist, album, duration_ms, file_path, source, codec, sample_rate, bit_depth, bitrate_kbps, isrc, spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url FROM tracks WHERE title LIKE ?1 ESCAPE '\\' OR artist LIKE ?1 ESCAPE '\\' OR album LIKE ?1 ESCAPE '\\' ORDER BY artist COLLATE NOCASE, title COLLATE NOCASE",
            )?
        };

        let mut out = Vec::new();
        if q.is_empty() {
            let rows = stmt.query_map([], row_to_track)?;
            for item in rows {
                out.push(item?);
            }
        } else {
            let escaped = q
                .replace('\\', r"\\")
                .replace('%', r"\%")
                .replace('_', r"\_");
            let pat = format!("%{escaped}%");
            let rows = stmt.query_map([pat], row_to_track)?;
            for item in rows {
                out.push(item?);
            }
        }
        out.shrink_to_fit();
        Ok(out)
    }

    /// Bounded multi-token ASCII case-insensitive track search executed in SQLite with `LIMIT`.
    pub fn search_tracks_bounded(&self, query: &str, limit: usize) -> CoreResult<Vec<Track>> {
        let cap = i64::try_from(limit.max(1)).unwrap_or(100);
        let tokens: Vec<String> = query
            .split_whitespace()
            .take(12)
            .map(|tok| {
                let escaped = tok
                    .replace('\\', r"\\")
                    .replace('%', r"\%")
                    .replace('_', r"\_");
                format!("%{escaped}%")
            })
            .collect();

        let mut out = Vec::new();
        if tokens.is_empty() {
            let mut stmt = self.conn.prepare(
                "SELECT id, title, artist, album, duration_ms, file_path, source, codec, \
                 sample_rate, bit_depth, bitrate_kbps, isrc, spotify_id, youtube_video_id, \
                 replay_gain_db, liked, thumbnail_url \
                 FROM tracks \
                 ORDER BY artist COLLATE NOCASE, album COLLATE NOCASE, title COLLATE NOCASE \
                 LIMIT ?1",
            )?;
            let rows = stmt.query_map([cap], row_to_track)?;
            for item in rows {
                out.push(item?);
            }
            return Ok(out);
        }

        let mut sql = String::from(
            "SELECT id, title, artist, album, duration_ms, file_path, source, codec, \
             sample_rate, bit_depth, bitrate_kbps, isrc, spotify_id, youtube_video_id, \
             replay_gain_db, liked, thumbnail_url FROM tracks WHERE ",
        );
        for i in 0..tokens.len() {
            if i > 0 {
                sql.push_str(" AND ");
            }
            let p = i + 1;
            let _ = write!(
                sql,
                "(title LIKE ?{p} ESCAPE '\\' OR artist LIKE ?{p} ESCAPE '\\' OR album LIKE ?{p} ESCAPE '\\')"
            );
        }
        let limit_param = tokens.len() + 1;
        let _ = write!(
            sql,
            " ORDER BY artist COLLATE NOCASE, album COLLATE NOCASE, title COLLATE NOCASE LIMIT ?{limit_param}"
        );

        let mut param_values: Vec<rusqlite::types::Value> = tokens
            .into_iter()
            .map(rusqlite::types::Value::Text)
            .collect();
        param_values.push(rusqlite::types::Value::Integer(cap));

        let mut stmt = self.conn.prepare(&sql)?;
        let rows = stmt.query_map(rusqlite::params_from_iter(param_values), row_to_track)?;
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn set_track_liked(&self, track_id: &str, liked: bool) -> CoreResult<()> {
        let val = i64::from(liked);
        self.conn.execute(
            "UPDATE tracks SET liked = ?1 WHERE id = ?2",
            params![val, track_id],
        )?;
        let _ = self.conn.execute(
            "UPDATE recent_track_meta SET liked = ?1 WHERE id = ?2",
            params![val, track_id],
        );
        Ok(())
    }

    pub fn set_tracks_liked_batch(
        &mut self,
        track_ids: &[String],
        liked: bool,
    ) -> CoreResult<usize> {
        if track_ids.is_empty() {
            return Ok(0);
        }
        let tx = self.conn.transaction()?;
        let val = i64::from(liked);
        let mut updated = 0usize;
        for chunk in track_ids.chunks(200) {
            let placeholders = std::iter::repeat_n("?", chunk.len())
                .collect::<Vec<_>>()
                .join(",");
            let sql = format!("UPDATE tracks SET liked = ? WHERE id IN ({placeholders})");
            let mut stmt = tx.prepare(&sql)?;
            let params_iter = std::iter::once(rusqlite::types::Value::Integer(val)).chain(
                chunk
                    .iter()
                    .map(|id| rusqlite::types::Value::Text(id.clone())),
            );
            updated += stmt.execute(rusqlite::params_from_iter(params_iter))?;

            let meta_sql =
                format!("UPDATE recent_track_meta SET liked = ? WHERE id IN ({placeholders})");
            let mut meta_stmt = tx.prepare(&meta_sql)?;
            let meta_params = std::iter::once(rusqlite::types::Value::Integer(val)).chain(
                chunk
                    .iter()
                    .map(|id| rusqlite::types::Value::Text(id.clone())),
            );
            let _ = meta_stmt.execute(rusqlite::params_from_iter(meta_params));
        }
        tx.commit()?;
        Ok(updated)
    }

    pub fn delete_track(&mut self, track_id: &str) -> CoreResult<()> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE track_id = ?1",
            [track_id],
        )?;
        tx.execute(
            "DELETE FROM offline_downloads WHERE track_id = ?1",
            [track_id],
        )?;
        tx.execute(
            "DELETE FROM track_lyrics_offsets WHERE track_id = ?1",
            [track_id],
        )?;
        tx.execute("DELETE FROM recent_track_meta WHERE id = ?1", [track_id])?;
        tx.execute("DELETE FROM tracks WHERE id = ?1", [track_id])?;
        tx.commit()?;
        Ok(())
    }

    pub fn list_subsonic_offline_paths(&self) -> CoreResult<Vec<String>> {
        let mut stmt = self
            .conn
            .prepare("SELECT local_path FROM offline_downloads WHERE track_id LIKE 'subsonic:%'")?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn delete_subsonic_data(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id LIKE 'subsonic:playlist:%' OR track_id LIKE 'subsonic:%'",
            [],
        )?;
        tx.execute(
            "DELETE FROM playlists WHERE id LIKE 'subsonic:playlist:%' OR source IN ('SUBSONIC', 'Subsonic')",
            [],
        )?;
        tx.execute(
            "DELETE FROM offline_downloads WHERE track_id LIKE 'subsonic:%'",
            [],
        )?;
        tx.execute(
            "DELETE FROM track_lyrics_offsets WHERE track_id LIKE 'subsonic:%'",
            [],
        )?;
        tx.execute(
            "DELETE FROM play_history WHERE track_id LIKE 'subsonic:%'",
            [],
        )?;
        tx.execute(
            "DELETE FROM recent_track_meta WHERE id LIKE 'subsonic:%' OR source IN ('SUBSONIC', 'Subsonic')",
            [],
        )?;
        let removed = tx.execute(
            "DELETE FROM tracks WHERE id LIKE 'subsonic:%' OR source IN ('SUBSONIC', 'Subsonic')",
            [],
        )?;
        tx.commit()?;
        Ok(removed)
    }

    pub fn delete_demo_tracks(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE track_id LIKE 'demo:%'",
            [],
        )?;
        tx.execute(
            "DELETE FROM offline_downloads WHERE track_id LIKE 'demo:%'",
            [],
        )?;
        let removed = tx.execute("DELETE FROM tracks WHERE id LIKE 'demo:%'", [])?;
        tx.commit()?;
        Ok(removed)
    }

    /// One-time cleanup migration that purges unplayed, unliked ephemeral YouTube Music discovery/radio
    /// dumps (including older `stream_cache` prefetch entries and unrelated Minecraft music videos)
    /// while strictly preserving all local files, liked tracks, playlist tracks, and recently played history.
    pub fn prune_ephemeral_discovery_bloat(
        &mut self,
        keep_recent_ids: &[String],
    ) -> CoreResult<usize> {
        const MIGRATION_KEY: &str = "migration_pruned_ephemeral_v2";
        if self.get_setting::<bool>(MIGRATION_KEY)?.unwrap_or(false) {
            return Ok(0);
        }
        let keep: std::collections::HashSet<&str> =
            keep_recent_ids.iter().map(String::as_str).collect();
        let tx = self.conn.transaction()?;
        let mut stale_ids = Vec::new();
        {
            let mut stmt = tx.prepare(
                "SELECT id, title, artist FROM tracks \
                 WHERE source = 'YT MUSIC' \
                   AND liked = 0 \
                   AND (file_path IS NULL OR file_path LIKE '%stream_cache%') \
                   AND id NOT IN (SELECT track_id FROM playlist_tracks) \
                   AND id NOT IN (SELECT track_id FROM offline_downloads)",
            )?;
            let rows = stmt.query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, String>(2)?,
                ))
            })?;
            for row in rows {
                let (id, _title, _artist) = row?;
                if !keep.contains(id.as_str()) {
                    stale_ids.push(id);
                }
            }
        }
        let mut removed = 0usize;
        {
            let mut del = tx.prepare("DELETE FROM tracks WHERE id = ?1")?;
            for id in &stale_ids {
                removed += del.execute([id])?;
            }
        }
        tx.execute(
            "INSERT OR REPLACE INTO app_settings (key, value_json) VALUES (?1, 'true')",
            [MIGRATION_KEY],
        )?;
        tx.commit()?;
        Ok(removed)
    }

    pub fn upsert_playlist(&mut self, playlist: &Playlist, track_ids: &[String]) -> CoreResult<()> {
        let now_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        self.upsert_playlist_with_created_at(playlist, track_ids, now_ms)
    }

    pub fn upsert_playlist_with_created_at(
        &mut self,
        playlist: &Playlist,
        track_ids: &[String],
        created_at_ms: i64,
    ) -> CoreResult<()> {
        let tx = self.conn.transaction()?;
        tx.execute(
            r#"
            INSERT INTO playlists (id, name, source, etag, description, thumbnail_url, updated_at, created_at)
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, strftime('%s','now'), ?7)
            ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                source = excluded.source,
                etag = excluded.etag,
                description = excluded.description,
                thumbnail_url = COALESCE(excluded.thumbnail_url, playlists.thumbnail_url),
                updated_at = strftime('%s','now'),
                created_at = CASE WHEN playlists.created_at > 0 THEN playlists.created_at ELSE excluded.created_at END
            "#,
            params![
                playlist.id,
                playlist.name,
                playlist.source.as_badge(),
                playlist.etag,
                playlist.description,
                playlist.thumbnail_url,
                created_at_ms,
            ],
        )?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id = ?1",
            params![playlist.id],
        )?;
        {
            let mut stmt = tx.prepare(
                "INSERT INTO playlist_tracks (playlist_id, position, track_id) VALUES (?1, ?2, ?3)",
            )?;
            for (pos, track_id) in track_ids.iter().enumerate() {
                stmt.execute(params![playlist.id, pos as i64, track_id])?;
            }
        }
        tx.commit()?;
        Ok(())
    }

    /// Re-align `created_at` values of synced cloud playlists to match the provider's authoritative
    /// newest-first ordering (`newest_first_ids[0]` = newest). Leading newly inserted rows keep
    /// their fresh timestamps above existing playlists; pre-existing rows permute only their own
    /// timestamp pool and non-head newly inserted rows slot cleanly between their neighbors so
    /// interleaved local playlists are never displaced.
    pub fn align_synced_playlist_order(
        &mut self,
        newest_first_ids: &[String],
        newly_inserted_ids: &HashSet<String>,
    ) -> CoreResult<()> {
        if newest_first_ids.len() < 2 {
            return Ok(());
        }
        let tx = self.conn.transaction()?;
        let mut seen: HashSet<&str> = HashSet::with_capacity(newest_first_ids.len());
        let mut present: Vec<(String, i64, bool)> = Vec::with_capacity(newest_first_ids.len());
        {
            let mut stmt = tx.prepare("SELECT created_at FROM playlists WHERE id = ?1")?;
            for id in newest_first_ids {
                if !seen.insert(id.as_str()) {
                    continue;
                }
                if let Some(ca) = stmt.query_row([id], |r| r.get::<_, i64>(0)).optional()? {
                    present.push((id.clone(), ca, newly_inserted_ids.contains(id)));
                }
            }
        }
        if present.len() < 2 {
            return Ok(());
        }
        let already_strictly_desc = present.windows(2).all(|w| w[0].1 > w[1].1);
        if already_strictly_desc {
            return Ok(());
        }

        let mut existing_ts: Vec<i64> = present
            .iter()
            .filter(|(_, _, is_new)| !*is_new)
            .map(|(_, ca, _)| *ca)
            .collect();
        existing_ts.sort_unstable_by(|a, b| b.cmp(a));

        let mut target_ts: Vec<i64> = Vec::with_capacity(present.len());
        if existing_ts.is_empty() {
            let mut all_ts: Vec<i64> = present.iter().map(|(_, ca, _)| *ca).collect();
            all_ts.sort_unstable_by(|a, b| b.cmp(a));
            for ts in all_ts {
                let next = match target_ts.last().copied() {
                    Some(prev) if ts >= prev => prev.saturating_sub(1),
                    _ => ts,
                };
                target_ts.push(next);
            }
        } else {
            let head_new_count = present.iter().take_while(|(_, _, is_new)| *is_new).count();
            let existing_max = existing_ts[0];
            if head_new_count > 0 {
                let mut head_ts: Vec<i64> = present[..head_new_count]
                    .iter()
                    .map(|(_, ca, _)| *ca)
                    .collect();
                head_ts.sort_unstable_by(|a, b| b.cmp(a));
                let floor = existing_max.saturating_add(head_new_count as i64);
                let first = head_ts[0].max(floor);
                target_ts.push(first);
                for (idx, ts) in head_ts.into_iter().skip(1).enumerate() {
                    let prev = *target_ts.last().unwrap();
                    let remaining_after = head_new_count.saturating_sub(2 + idx);
                    let min_allowed = existing_max.saturating_add(remaining_after as i64 + 1);
                    let next = ts.min(prev.saturating_sub(1)).max(min_allowed);
                    target_ts.push(if next >= prev {
                        prev.saturating_sub(1)
                    } else {
                        next
                    });
                }
            }
            let mut existing_idx = 0usize;
            for &(_, _, is_new) in &present[head_new_count..] {
                let prev_opt = target_ts.last().copied();
                let next = if !is_new {
                    let base = existing_ts
                        .get(existing_idx)
                        .copied()
                        .unwrap_or_else(|| prev_opt.unwrap_or(0).saturating_sub(1));
                    existing_idx += 1;
                    match prev_opt {
                        Some(prev) if base >= prev => prev.saturating_sub(1),
                        _ => base,
                    }
                } else {
                    let prev = prev_opt.unwrap_or(existing_max);
                    if let Some(&next_existing) = existing_ts.get(existing_idx)
                        && prev > next_existing.saturating_add(1)
                    {
                        next_existing + (prev - next_existing) / 2
                    } else {
                        prev.saturating_sub(1)
                    }
                };
                target_ts.push(next);
            }
        }

        {
            let mut upd = tx.prepare("UPDATE playlists SET created_at = ?1 WHERE id = ?2")?;
            for ((id, old_ca, _), new_ca) in present.into_iter().zip(target_ts) {
                if old_ca != new_ca {
                    upd.execute(params![new_ca, id])?;
                }
            }
        }
        tx.commit()?;
        Ok(())
    }

    /// Replace all ordered track references of an existing playlist atomically (used by Deduplicate).
    pub fn replace_playlist_tracks(
        &mut self,
        playlist_id: &str,
        track_ids: &[String],
    ) -> CoreResult<()> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id = ?1",
            params![playlist_id],
        )?;
        {
            let mut stmt = tx.prepare(
                "INSERT INTO playlist_tracks (playlist_id, position, track_id) VALUES (?1, ?2, ?3)",
            )?;
            for (pos, track_id) in track_ids.iter().enumerate() {
                stmt.execute(params![playlist_id, pos as i64, track_id])?;
            }
        }
        tx.execute(
            "UPDATE playlists SET updated_at = strftime('%s','now') WHERE id = ?1",
            params![playlist_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    /// Atomically promote a local playlist (`local:pl:...`) to its newly created cloud account ID
    /// (`spotify:playlist:<id>` or `ytm:pl:VL<id>`) while preserving `created_at`, artwork, and tracks.
    pub fn migrate_playlist_id(
        &mut self,
        old_id: &str,
        new_id: &str,
        new_source: TrackSource,
    ) -> CoreResult<bool> {
        if old_id == new_id || old_id.is_empty() || new_id.is_empty() {
            return Ok(false);
        }
        struct PlaylistMigrationRow {
            name: String,
            etag: Option<String>,
            description: String,
            thumbnail_url: Option<String>,
            created_at: i64,
        }
        let tx = self.conn.transaction()?;
        let row = tx
            .query_row(
                "SELECT name, etag, description, thumbnail_url, created_at FROM playlists WHERE id = ?1",
                [old_id],
                |r| {
                    Ok(PlaylistMigrationRow {
                        name: r.get(0)?,
                        etag: r.get(1)?,
                        description: r.get(2)?,
                        thumbnail_url: r.get(3)?,
                        created_at: r.get(4)?,
                    })
                },
            )
            .optional()?;
        let Some(PlaylistMigrationRow {
            name,
            etag,
            description,
            thumbnail_url,
            created_at,
        }) = row
        else {
            return Ok(false);
        };
        let sanitized_description =
            if matches!(new_source, TrackSource::Spotify | TrackSource::YouTubeMusic)
                && description.trim().starts_with("Imported ")
            {
                String::new()
            } else {
                description
            };
        tx.execute(
            r#"
            INSERT INTO playlists (id, name, source, etag, description, thumbnail_url, updated_at, created_at)
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, strftime('%s','now'), ?7)
            ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                source = excluded.source,
                description = excluded.description,
                thumbnail_url = COALESCE(excluded.thumbnail_url, playlists.thumbnail_url),
                updated_at = strftime('%s','now')
            "#,
            params![
                new_id,
                name,
                new_source.as_badge(),
                etag,
                sanitized_description,
                thumbnail_url,
                created_at,
            ],
        )?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id = ?1",
            [new_id],
        )?;
        tx.execute(
            "UPDATE playlist_tracks SET playlist_id = ?1 WHERE playlist_id = ?2",
            params![new_id, old_id],
        )?;
        tx.execute("DELETE FROM playlists WHERE id = ?1", [old_id])?;
        tx.commit()?;
        Ok(true)
    }

    pub fn add_track_to_playlist(&mut self, playlist_id: &str, track_id: &str) -> CoreResult<()> {
        let tx = self.conn.transaction()?;
        let next_pos: i64 = tx.query_row(
            "SELECT COALESCE(MAX(position) + 1, 0) FROM playlist_tracks WHERE playlist_id = ?1",
            [playlist_id],
            |row| row.get(0),
        )?;
        tx.execute(
            "INSERT OR IGNORE INTO playlist_tracks (playlist_id, position, track_id) VALUES (?1, ?2, ?3)",
            params![playlist_id, next_pos, track_id],
        )?;
        tx.execute(
            "UPDATE playlists SET updated_at = strftime('%s','now') WHERE id = ?1",
            [playlist_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn remove_track_from_playlist(
        &mut self,
        playlist_id: &str,
        track_id: &str,
    ) -> CoreResult<()> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id = ?1 AND track_id = ?2",
            params![playlist_id, track_id],
        )?;
        tx.execute(
            "UPDATE playlists SET updated_at = strftime('%s','now') WHERE id = ?1",
            [playlist_id],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn rename_playlist(&mut self, playlist_id: &str, new_name: &str) -> CoreResult<()> {
        let trimmed = new_name.trim();
        if trimmed.is_empty() {
            return Ok(());
        }
        self.conn.execute(
            "UPDATE playlists SET name = ?1, updated_at = strftime('%s','now') WHERE id = ?2",
            params![trimmed, playlist_id],
        )?;
        Ok(())
    }

    pub fn delete_playlist(&mut self, playlist_id: &str) -> CoreResult<()> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id = ?1",
            [playlist_id],
        )?;
        tx.execute("DELETE FROM playlists WHERE id = ?1", [playlist_id])?;
        tx.commit()?;
        Ok(())
    }

    /// Remove synced Google / YouTube Music account playlists (`ytm:pl:*`) and auto-generated
    /// `ytm:home:discover` rows when signed out, strictly preserving manually created (`local:pl:*`)
    /// and manually imported (`spotify:*`, `yt:playlist:*`) playlists.
    pub fn delete_account_synced_playlists(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id IN (\
                SELECT id FROM playlists \
                WHERE (id LIKE 'ytm:pl:%' OR id = 'ytm:home:discover') \
                  AND COALESCE(description, '') NOT LIKE 'Imported %'\
             )",
            [],
        )?;
        let removed = tx.execute(
            "DELETE FROM playlists \
             WHERE (id LIKE 'ytm:pl:%' OR id = 'ytm:home:discover') \
               AND COALESCE(description, '') NOT LIKE 'Imported %'",
            [],
        )?;
        tx.commit()?;
        Ok(removed)
    }

    pub fn delete_spotify_synced_playlists(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id IN (\
                SELECT id FROM playlists \
                WHERE (id LIKE 'spotify:playlist:%' OR id LIKE 'spotify:premium:playlist:%') \
                  AND NOT (COALESCE(description, '') LIKE 'Imported %' AND COALESCE(TRIM(etag), '') = '')\
             )",
            [],
        )?;
        let removed = tx.execute(
            "DELETE FROM playlists \
             WHERE (id LIKE 'spotify:playlist:%' OR id LIKE 'spotify:premium:playlist:%') \
               AND NOT (COALESCE(description, '') LIKE 'Imported %' AND COALESCE(TRIM(etag), '') = '')",
            [],
        )?;
        tx.commit()?;
        Ok(removed)
    }

    pub fn delete_spotify_web_synced_playlists(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id IN (\
                SELECT id FROM playlists \
                WHERE id LIKE 'spotify:playlist:%' \
                  AND NOT (COALESCE(description, '') LIKE 'Imported %' AND COALESCE(TRIM(etag), '') = '')\
             )",
            [],
        )?;
        let removed = tx.execute(
            "DELETE FROM playlists \
             WHERE id LIKE 'spotify:playlist:%' \
               AND NOT (COALESCE(description, '') LIKE 'Imported %' AND COALESCE(TRIM(etag), '') = '')",
            [],
        )?;
        tx.commit()?;
        Ok(removed)
    }

    pub fn delete_spotify_premium_synced_playlists(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE playlist_id IN (\
                SELECT id FROM playlists \
                WHERE id LIKE 'spotify:premium:playlist:%' \
                  AND NOT (COALESCE(description, '') LIKE 'Imported %' AND COALESCE(TRIM(etag), '') = '')\
             )",
            [],
        )?;
        let removed = tx.execute(
            "DELETE FROM playlists \
             WHERE id LIKE 'spotify:premium:playlist:%' \
               AND NOT (COALESCE(description, '') LIKE 'Imported %' AND COALESCE(TRIM(etag), '') = '')",
            [],
        )?;
        tx.commit()?;
        Ok(removed)
    }
    pub fn list_playlists(&self) -> CoreResult<Vec<Playlist>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                p.id,
                p.name,
                p.source,
                p.etag,
                p.description,
                (SELECT COUNT(*) FROM playlist_tracks pt WHERE pt.playlist_id = p.id) AS track_count,
                p.thumbnail_url
            FROM playlists p
            ORDER BY p.created_at DESC, p.rowid DESC
            "#,
        )?;
        let rows = stmt.query_map([], |row| {
            let source_str: String = row.get(2)?;
            Ok(Playlist {
                id: row.get(0)?,
                name: row.get(1)?,
                source: TrackSource::from_db_str(&source_str),
                etag: row.get(3)?,
                description: row.get(4)?,
                track_count: row.get::<_, i64>(5)?.max(0) as usize,
                thumbnail_url: row.get(6)?,
            })
        })?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    /// Detect whether a collection (Artist, Album, Radio Station, or Public Playlist) has already
    /// been saved as a user playlist so re-opening the same entity cannot create duplicate copies.
    pub fn find_matching_saved_playlist(
        &self,
        name: &str,
        tracks: &[Track],
    ) -> CoreResult<Option<Playlist>> {
        let norm_name = name.trim().to_ascii_lowercase();
        let playlists = self.list_playlists()?;
        if playlists.is_empty() {
            return Ok(None);
        }

        let count_overlap = |existing_tracks: &[Track]| -> usize {
            let mut existing_ids: HashSet<String> =
                HashSet::with_capacity(existing_tracks.len() * 2);
            let mut existing_ta: HashSet<String> =
                HashSet::with_capacity(existing_tracks.len() * 2);
            let norm_ta = |title: &str, artist: &str| -> Option<String> {
                let tk = crate::text::canonical_title_key(title);
                if tk.is_empty() {
                    return None;
                }
                let ak = crate::text::primary_artist_display(artist).to_lowercase();
                Some(format!("{tk}|{ak}"))
            };
            for et in existing_tracks {
                let eid = et.id.trim();
                if !eid.is_empty() {
                    existing_ids.insert(eid.to_string());
                }
                if let Some(sp) = et
                    .spotify_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    existing_ids.insert(format!("sp:{sp}"));
                }
                if let Some(yt) = et
                    .youtube_video_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                {
                    existing_ids.insert(format!("yt:{yt}"));
                }
                let title_k = et.title.trim().to_ascii_lowercase();
                let artist_k = et.artist.trim().to_ascii_lowercase();
                if !title_k.is_empty() {
                    existing_ta.insert(format!("{title_k}|{artist_k}"));
                }
                if let Some(canon) = norm_ta(&et.title, &et.artist) {
                    existing_ta.insert(canon);
                }
            }
            // Count distinct incoming tracks present in existing_tracks so repeated rows in
            // playlist_tracks can never inflate overlap above the distinct track count.
            tracks
                .iter()
                .filter(|t| {
                    existing_ids.contains(t.id.trim())
                        || t.spotify_id
                            .as_deref()
                            .map(str::trim)
                            .is_some_and(|s| existing_ids.contains(&format!("sp:{s}")))
                        || t.youtube_video_id
                            .as_deref()
                            .map(str::trim)
                            .is_some_and(|s| existing_ids.contains(&format!("yt:{s}")))
                        || (!t.title.trim().is_empty()
                            && existing_ta.contains(&format!(
                                "{}|{}",
                                t.title.trim().to_ascii_lowercase(),
                                t.artist.trim().to_ascii_lowercase()
                            )))
                        || norm_ta(&t.title, &t.artist)
                            .is_some_and(|canon| existing_ta.contains(&canon))
                })
                .count()
        };

        if tracks.is_empty() {
            return Ok(None);
        }

        // Pass 1: Same normalized name + meaningful track overlap & compatible collection size
        // (avoids false collisions between a self-titled album and the artist's full catalog).
        if !norm_name.is_empty() {
            for pl in &playlists {
                if pl.id == "liked" || pl.id == "local" {
                    continue;
                }
                if pl.name.trim().to_ascii_lowercase() != norm_name {
                    continue;
                }
                let existing_tracks = self.list_playlist_tracks(&pl.id)?;
                let max_len = existing_tracks.len().max(tracks.len());
                let min_len = existing_tracks.len().min(tracks.len());
                if max_len == 0 || min_len * 2 < max_len {
                    continue;
                }
                let overlap = count_overlap(&existing_tracks);
                let enough = if tracks.len() <= 2 {
                    overlap == tracks.len()
                } else {
                    overlap * 2 >= tracks.len()
                };
                if enough {
                    return Ok(Some(pl.clone()));
                }
            }
        }

        // Pass 2: High track-set overlap (>= 75% and similar size) catches renamed copies too.
        if tracks.len() >= 3 {
            for pl in &playlists {
                if pl.id == "liked" || pl.id == "local" {
                    continue;
                }
                let max_len = pl.track_count.max(tracks.len());
                let min_len = pl.track_count.min(tracks.len());
                if max_len == 0 || min_len * 4 < max_len * 3 {
                    continue;
                }
                let existing_tracks = self.list_playlist_tracks(&pl.id)?;
                let overlap = count_overlap(&existing_tracks);
                if overlap * 4 >= tracks.len() * 3 {
                    return Ok(Some(pl.clone()));
                }
            }
        }

        Ok(None)
    }

    pub fn list_playlist_tracks(&self, playlist_id: &str) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                t.id, t.title, t.artist, t.album, t.duration_ms, t.file_path, t.source,
                t.codec, t.sample_rate, t.bit_depth, t.bitrate_kbps, t.isrc,
                t.spotify_id, t.youtube_video_id, t.replay_gain_db, t.liked, t.thumbnail_url
            FROM playlist_tracks pt
            INNER JOIN tracks t ON t.id = pt.track_id
            WHERE pt.playlist_id = ?1
            ORDER BY pt.position ASC
            "#,
        )?;
        let rows = stmt.query_map([playlist_id], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn get_track_by_id(&self, track_id: &str) -> CoreResult<Option<Track>> {
        if let Some(track) = self
            .conn
            .query_row(
                r#"
                SELECT
                    id, title, artist, album, duration_ms, file_path, source,
                    codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                    spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
                FROM tracks
                WHERE id = ?1
                "#,
                [track_id],
                row_to_track,
            )
            .optional()?
        {
            return Ok(Some(track));
        }
        if let Some(recent) = self
            .conn
            .query_row(
                r#"
                SELECT
                    id, title, artist, album, duration_ms, file_path, source,
                    codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                    spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
                FROM recent_track_meta
                WHERE id = ?1
                "#,
                [track_id],
                row_to_track,
            )
            .optional()?
        {
            return Ok(Some(recent));
        }
        let history_fallback = self
            .conn
            .query_row(
                r#"
                SELECT title, artist, album, duration_ms, source, thumbnail_url
                FROM play_history
                WHERE track_id = ?1
                ORDER BY played_at DESC, id DESC
                LIMIT 1
                "#,
                [track_id],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, i64>(3)?.max(0) as u64,
                        r.get::<_, String>(4)?,
                        r.get::<_, Option<String>>(5)?,
                    ))
                },
            )
            .optional()?
            .filter(|(title, ..)| !title.trim().is_empty())
            .map(|(title, artist, album, duration_ms, source, thumb)| {
                Self::build_play_history_fallback_track(
                    track_id,
                    &title,
                    &artist,
                    &album,
                    duration_ms,
                    &source,
                    thumb,
                )
            });
        Ok(history_fallback)
    }

    pub fn has_any_tracks(&self) -> CoreResult<bool> {
        let exists: i64 =
            self.conn
                .query_row("SELECT EXISTS(SELECT 1 FROM tracks LIMIT 1)", [], |r| {
                    r.get(0)
                })?;
        Ok(exists != 0)
    }

    pub fn list_liked_spotify_ids(&self) -> CoreResult<std::collections::HashSet<String>> {
        let mut stmt = self.conn.prepare(
            "SELECT spotify_id FROM tracks \
             WHERE liked = 1 AND spotify_id IS NOT NULL AND spotify_id != ''",
        )?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(0))?;
        let mut out = std::collections::HashSet::new();
        for item in rows {
            out.insert(item?);
        }
        Ok(out)
    }

    pub fn list_liked_tracks(&self) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE liked = 1
            ORDER BY added_at DESC, title COLLATE NOCASE ASC
            "#,
        )?;
        let rows = stmt.query_map([], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn list_liked_tracks_bounded(&self, limit: usize) -> CoreResult<Vec<Track>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE liked = 1
            ORDER BY added_at DESC, title COLLATE NOCASE ASC
            LIMIT ?1
            "#,
        )?;
        let rows = stmt.query_map(params![limit.min(i64::MAX as usize) as i64], row_to_track)?;
        let mut out = Vec::with_capacity(limit.min(1024));
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn list_local_tracks(&self) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE source = 'LOCAL'
            ORDER BY artist COLLATE NOCASE ASC, album COLLATE NOCASE ASC, title COLLATE NOCASE ASC
            "#,
        )?;
        let rows = stmt.query_map([], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn list_local_tracks_bounded(&self, limit: usize) -> CoreResult<Vec<Track>> {
        if limit == 0 {
            return Ok(Vec::new());
        }
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE source = 'LOCAL'
            ORDER BY artist COLLATE NOCASE ASC, album COLLATE NOCASE ASC, title COLLATE NOCASE ASC
            LIMIT ?1
            "#,
        )?;
        let rows = stmt.query_map(params![limit.min(i64::MAX as usize) as i64], row_to_track)?;
        let mut out = Vec::with_capacity(limit.min(1024));
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn list_offline_tracks_joined(&self) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                t.id, t.title, t.artist, t.album, t.duration_ms, od.local_path, t.source,
                t.codec, t.sample_rate, t.bit_depth, t.bitrate_kbps, t.isrc,
                t.spotify_id, t.youtube_video_id, t.replay_gain_db, t.liked, t.thumbnail_url
            FROM offline_downloads od
            INNER JOIN tracks t ON t.id = od.track_id
            ORDER BY od.downloaded_at DESC, t.title COLLATE NOCASE ASC
            "#,
        )?;
        let rows = stmt.query_map([], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn upsert_recent_track_meta(&self, track: &Track) -> CoreResult<()> {
        if track.id.trim().is_empty() {
            return Ok(());
        }
        let path_str = track
            .path
            .as_ref()
            .map(|p| p.to_string_lossy().into_owned());
        let tx = self.conn.unchecked_transaction()?;
        tx.execute(
            r#"
            INSERT INTO recent_track_meta (
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url,
                updated_at
            ) VALUES (
                ?1, ?2, ?3, ?4, ?5, ?6, ?7,
                ?8, ?9, ?10, ?11, ?12,
                ?13, ?14, ?15, ?16, ?17,
                strftime('%s','now')
            )
            ON CONFLICT(id) DO UPDATE SET
                title = excluded.title,
                artist = excluded.artist,
                album = excluded.album,
                duration_ms = CASE
                    WHEN excluded.duration_ms > 0 THEN excluded.duration_ms
                    ELSE recent_track_meta.duration_ms
                END,
                file_path = COALESCE(excluded.file_path, recent_track_meta.file_path),
                source = excluded.source,
                codec = CASE
                    WHEN excluded.codec != '' THEN excluded.codec
                    ELSE recent_track_meta.codec
                END,
                sample_rate = CASE
                    WHEN excluded.sample_rate > 0 THEN excluded.sample_rate
                    ELSE recent_track_meta.sample_rate
                END,
                bit_depth = CASE
                    WHEN excluded.bit_depth > 0 THEN excluded.bit_depth
                    ELSE recent_track_meta.bit_depth
                END,
                bitrate_kbps = CASE
                    WHEN excluded.bitrate_kbps > 0 THEN excluded.bitrate_kbps
                    ELSE recent_track_meta.bitrate_kbps
                END,
                isrc = COALESCE(NULLIF(excluded.isrc, ''), recent_track_meta.isrc),
                spotify_id = COALESCE(excluded.spotify_id, recent_track_meta.spotify_id),
                youtube_video_id = COALESCE(excluded.youtube_video_id, recent_track_meta.youtube_video_id),
                replay_gain_db = CASE
                    WHEN excluded.replay_gain_db != 0 THEN excluded.replay_gain_db
                    ELSE recent_track_meta.replay_gain_db
                END,
                liked = COALESCE(
                    (SELECT liked FROM tracks WHERE id = excluded.id),
                    MAX(recent_track_meta.liked, excluded.liked)
                ),
                thumbnail_url = COALESCE(excluded.thumbnail_url, recent_track_meta.thumbnail_url),
                updated_at = strftime('%s','now')
            "#,
            params![
                track.id,
                track.title,
                track.artist,
                track.album,
                track.duration_ms as i64,
                path_str,
                track.source.as_badge(),
                track.codec,
                i64::from(track.sample_rate),
                i64::from(track.bit_depth),
                i64::from(track.bitrate_kbps),
                track.isrc,
                track.spotify_id,
                track.youtube_video_id,
                track.replay_gain_db,
                i64::from(track.liked),
                track.thumbnail_url,
            ],
        )?;
        tx.execute(
            "DELETE FROM recent_track_meta WHERE id NOT IN (\
             SELECT id FROM recent_track_meta ORDER BY updated_at DESC LIMIT 100\
             )",
            [],
        )?;
        tx.commit()?;
        Ok(())
    }

    pub fn list_recent_tracks_by_ids(&self, ids: &[String]) -> CoreResult<Vec<Track>> {
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let mut unique_ids = Vec::with_capacity(ids.len());
        let mut seen = std::collections::HashSet::with_capacity(ids.len());
        for id in ids {
            if seen.insert(id.as_str()) {
                unique_ids.push(id.as_str());
            }
        }
        let mut by_id = HashMap::with_capacity(unique_ids.len());
        for chunk in unique_ids.chunks(200) {
            let placeholders = std::iter::repeat_n("?", chunk.len())
                .collect::<Vec<_>>()
                .join(",");
            let sql = format!(
                "SELECT id, title, artist, album, duration_ms, file_path, source, \
                 codec, sample_rate, bit_depth, bitrate_kbps, isrc, \
                 spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url \
                 FROM tracks WHERE id IN ({placeholders})"
            );
            let mut stmt = self.conn.prepare(&sql)?;
            let rows = stmt.query_map(
                rusqlite::params_from_iter(chunk.iter().copied()),
                row_to_track,
            )?;
            for item in rows {
                let track = item?;
                by_id.insert(track.id.clone(), track);
            }
        }
        let missing_ids: Vec<&str> = unique_ids
            .into_iter()
            .filter(|id| !by_id.contains_key(*id))
            .collect();
        for chunk in missing_ids.chunks(200) {
            let placeholders = std::iter::repeat_n("?", chunk.len())
                .collect::<Vec<_>>()
                .join(",");
            let sql = format!(
                "SELECT id, title, artist, album, duration_ms, file_path, source, \
                 codec, sample_rate, bit_depth, bitrate_kbps, isrc, \
                 spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url \
                 FROM recent_track_meta WHERE id IN ({placeholders})"
            );
            let mut stmt = self.conn.prepare(&sql)?;
            let rows = stmt.query_map(
                rusqlite::params_from_iter(chunk.iter().copied()),
                row_to_track,
            )?;
            for item in rows {
                let track = item?;
                by_id.insert(track.id.clone(), track);
            }
        }
        let mut out = Vec::with_capacity(ids.len());
        for id in ids {
            if let Some(track) = by_id.get(id) {
                out.push(track.clone());
            }
        }
        Ok(out)
    }

    /// Clear the Recently Played shelf while preserving `play_history` rows for Recap analytics.
    /// Records a watermark timestamp so only plays occurring after `cleared_at_unix` reappear.
    pub fn clear_recent_tracks(&self, cleared_at_unix: i64) -> CoreResult<()> {
        self.conn.execute("DELETE FROM recent_track_meta", [])?;
        self.set_setting("recents_cleared_before_unix", &cleared_at_unix)?;
        let empty: HashMap<String, i64> = HashMap::new();
        let _ = self.set_setting("recents_hidden_before_unix", &empty);
        Ok(())
    }

    /// Remove a single track from the Recently Played shelf without deleting Recap `play_history`.
    /// Records a per-track watermark so older plays stay hidden while any future play reappears.
    pub fn remove_recent_track(&self, track_id: &str, removed_at_unix: i64) -> CoreResult<()> {
        let tid = track_id.trim();
        if tid.is_empty() {
            return Ok(());
        }
        self.conn
            .execute("DELETE FROM recent_track_meta WHERE id = ?1", [tid])?;
        let mut hidden: HashMap<String, i64> = self
            .get_setting("recents_hidden_before_unix")?
            .unwrap_or_default();
        hidden.insert(tid.to_string(), removed_at_unix);
        if hidden.len() > 200 {
            let mut pairs: Vec<(String, i64)> = hidden.into_iter().collect();
            pairs.sort_by_key(|(_, ts)| std::cmp::Reverse(*ts));
            pairs.truncate(200);
            hidden = pairs.into_iter().collect();
        }
        self.set_setting("recents_hidden_before_unix", &hidden)?;
        Ok(())
    }

    fn build_play_history_fallback_track(
        tid: &str,
        title: &str,
        artist: &str,
        album: &str,
        duration_ms: u64,
        source_raw: &str,
        thumb: Option<String>,
    ) -> Track {
        let src = if source_raw.eq_ignore_ascii_case("spotify")
            || tid.starts_with("spotify:")
            || tid.starts_with("sp:")
        {
            TrackSource::Spotify
        } else if source_raw.eq_ignore_ascii_case("local") || tid.starts_with("local:") {
            TrackSource::Local
        } else if source_raw.eq_ignore_ascii_case("subsonic") || tid.starts_with("subsonic:") {
            TrackSource::Subsonic
        } else if source_raw.eq_ignore_ascii_case("p2p")
            || source_raw.eq_ignore_ascii_case("p2p_home")
            || tid.starts_with("p2p:")
        {
            TrackSource::P2pHome
        } else {
            TrackSource::YouTubeMusic
        };
        let spotify_id = tid
            .strip_prefix("spotify:track:")
            .or_else(|| tid.strip_prefix("sp:track:"))
            .or_else(|| tid.strip_prefix("spotify:"))
            .filter(|s| !s.is_empty() && !s.contains(':'))
            .map(ToOwned::to_owned);
        let youtube_video_id = tid
            .strip_prefix("yt:video:")
            .filter(|s| !s.is_empty())
            .map(ToOwned::to_owned);
        let codec = match src {
            TrackSource::Spotify => "SPOTIFY",
            TrackSource::Local => "LOCAL",
            TrackSource::Subsonic => "SUBSONIC",
            TrackSource::P2pHome => "P2P",
            TrackSource::YouTubeMusic => "YT OPUS",
        }
        .to_string();
        Track {
            id: tid.to_string(),
            title: title.trim().to_string(),
            artist: if artist.trim().is_empty() {
                "Unknown Artist".to_string()
            } else {
                artist.trim().to_string()
            },
            album: album.trim().to_string(),
            duration_ms,
            path: None,
            source: src,
            codec,
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 160,
            isrc: None,
            spotify_id,
            youtube_video_id,
            thumbnail_url: thumb
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty()),
            replay_gain_db: 0,
            liked: false,
        }
    }

    /// Return the unified Recently Played list ordered newest-first by recency timestamp, merging:
    /// 1. Live `session_recent_ids` played on this device,
    /// 2. Chronological `play_history` (including cloud-synced plays from other devices),
    /// 3. `recent_track_meta` entries started recently even if skipped before scrobble threshold.
    ///
    /// Hydrates full `Track` records from `tracks` -> `recent_track_meta` -> `play_history` metadata.
    pub fn list_recent_tracks_merged(
        &self,
        session_recent_ids: &[String],
        limit: usize,
    ) -> CoreResult<Vec<Track>> {
        let cap = limit.clamp(1, 200);
        let cleared_before = self
            .get_setting::<i64>("recents_cleared_before_unix")
            .ok()
            .flatten()
            .unwrap_or(0);
        let hidden_before: HashMap<String, i64> = self
            .get_setting("recents_hidden_before_unix")
            .ok()
            .flatten()
            .unwrap_or_default();

        // Candidate map: track_id -> (best_recency_ts, session_rank, latest_play_history_id)
        let mut candidates: HashMap<String, (i64, usize, i64)> = HashMap::with_capacity(cap * 3);
        let mut ph_fallback: HashMap<String, Track> = HashMap::new();

        for (idx, raw) in session_recent_ids.iter().enumerate() {
            let tid = raw.trim();
            if tid.is_empty() {
                continue;
            }
            candidates
                .entry(tid.to_string())
                .and_modify(|e| {
                    if idx < e.1 {
                        e.1 = idx;
                    }
                })
                .or_insert((0, idx, 0));
        }

        let fetch_lim = (cap as i64).saturating_mul(2).max(100);
        {
            let mut stmt = self.conn.prepare(
                "SELECT track_id, played_at, id, title, artist, album, duration_ms, source, thumbnail_url \
                 FROM (\
                     SELECT track_id, played_at, id, title, artist, album, duration_ms, source, thumbnail_url, \
                            ROW_NUMBER() OVER (PARTITION BY track_id ORDER BY played_at DESC, id DESC) AS rn \
                     FROM play_history \
                     WHERE track_id != '' AND played_at > ?1\
                 ) \
                 WHERE rn = 1 \
                 ORDER BY played_at DESC, id DESC \
                 LIMIT ?2",
            )?;
            let rows = stmt.query_map(params![cleared_before, fetch_lim], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, i64>(1).unwrap_or(0),
                    r.get::<_, i64>(2).unwrap_or(0),
                    r.get::<_, String>(3)?,
                    r.get::<_, String>(4)?,
                    r.get::<_, String>(5)?,
                    r.get::<_, i64>(6).unwrap_or(0).max(0) as u64,
                    r.get::<_, String>(7).unwrap_or_default(),
                    r.get::<_, Option<String>>(8).unwrap_or(None),
                ))
            })?;
            for item in rows {
                let (
                    track_id,
                    played_at,
                    row_id,
                    title,
                    artist,
                    album,
                    duration_ms,
                    source_raw,
                    thumb,
                ) = item?;
                let tid = track_id.trim();
                if tid.is_empty() {
                    continue;
                }
                if hidden_before
                    .get(tid)
                    .is_some_and(|&hidden_ts| played_at <= hidden_ts)
                {
                    continue;
                }
                candidates
                    .entry(tid.to_string())
                    .and_modify(|e| {
                        if played_at > e.0 {
                            e.0 = played_at;
                        }
                        if row_id > e.2 {
                            e.2 = row_id;
                        }
                    })
                    .or_insert((played_at, usize::MAX, row_id));
                if !title.trim().is_empty() {
                    ph_fallback.insert(
                        tid.to_string(),
                        Self::build_play_history_fallback_track(
                            tid,
                            &title,
                            &artist,
                            &album,
                            duration_ms,
                            &source_raw,
                            thumb,
                        ),
                    );
                }
            }
        }

        {
            let mut stmt = self.conn.prepare(
                "SELECT id, updated_at FROM recent_track_meta \
                 WHERE id != '' AND updated_at > ?1 \
                 ORDER BY updated_at DESC \
                 LIMIT ?2",
            )?;
            let rows = stmt.query_map(params![cleared_before, fetch_lim], |r| {
                Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1).unwrap_or(0)))
            })?;
            for item in rows {
                let (id, updated_at) = item?;
                let tid = id.trim();
                if tid.is_empty() {
                    continue;
                }
                if hidden_before
                    .get(tid)
                    .is_some_and(|&hidden_ts| updated_at <= hidden_ts)
                {
                    continue;
                }
                candidates
                    .entry(tid.to_string())
                    .and_modify(|e| {
                        if updated_at > e.0 {
                            e.0 = updated_at;
                        }
                    })
                    .or_insert((updated_at, usize::MAX, 0));
            }
        }

        if candidates.is_empty() {
            return Ok(Vec::new());
        }

        let has_non_demo = candidates.keys().any(|id| !id.starts_with("demo:"));
        let mut ranked: Vec<(String, i64, usize, i64)> = candidates
            .into_iter()
            .filter(|(id, _)| !has_non_demo || !id.starts_with("demo:"))
            .map(|(id, (ts, sess_rank, ph_id))| (id, ts, sess_rank, ph_id))
            .collect();
        ranked.sort_by(|a, b| {
            b.1.cmp(&a.1)
                .then_with(|| a.2.cmp(&b.2))
                .then_with(|| b.3.cmp(&a.3))
                .then_with(|| a.0.cmp(&b.0))
        });

        let ordered_ids: Vec<String> = ranked
            .into_iter()
            .take(cap.saturating_mul(2))
            .map(|(id, _, _, _)| id)
            .collect();
        if ordered_ids.is_empty() {
            return Ok(Vec::new());
        }

        let hydrated = self.list_recent_tracks_by_ids(&ordered_ids)?;
        let mut by_id: HashMap<String, Track> =
            hydrated.into_iter().map(|t| (t.id.clone(), t)).collect();

        // Targeted play_history metadata hydration for any remaining unhydrated candidate IDs.
        let still_missing: Vec<&str> = ordered_ids
            .iter()
            .map(String::as_str)
            .filter(|id| !by_id.contains_key(*id) && !ph_fallback.contains_key(*id))
            .collect();
        for chunk in still_missing.chunks(200) {
            let placeholders = std::iter::repeat_n("?", chunk.len())
                .collect::<Vec<_>>()
                .join(",");
            let sql = format!(
                "SELECT track_id, title, artist, album, duration_ms, source, thumbnail_url \
                 FROM (\
                     SELECT track_id, title, artist, album, duration_ms, source, thumbnail_url, \
                            ROW_NUMBER() OVER (PARTITION BY track_id ORDER BY played_at DESC, id DESC) AS rn \
                     FROM play_history \
                     WHERE track_id IN ({placeholders})\
                 ) WHERE rn = 1"
            );
            if let Ok(mut stmt) = self.conn.prepare(&sql)
                && let Ok(rows) =
                    stmt.query_map(rusqlite::params_from_iter(chunk.iter().copied()), |r| {
                        Ok((
                            r.get::<_, String>(0)?,
                            r.get::<_, String>(1)?,
                            r.get::<_, String>(2)?,
                            r.get::<_, String>(3)?,
                            r.get::<_, i64>(4).unwrap_or(0).max(0) as u64,
                            r.get::<_, String>(5).unwrap_or_default(),
                            r.get::<_, Option<String>>(6).unwrap_or(None),
                        ))
                    })
            {
                for item in rows.flatten() {
                    let (tid_raw, title, artist, album, duration_ms, source_raw, thumb) = item;
                    let tid = tid_raw.trim();
                    if !tid.is_empty() && !title.trim().is_empty() {
                        ph_fallback.insert(
                            tid.to_string(),
                            Self::build_play_history_fallback_track(
                                tid,
                                &title,
                                &artist,
                                &album,
                                duration_ms,
                                &source_raw,
                                thumb,
                            ),
                        );
                    }
                }
            }
        }

        let mut out = Vec::with_capacity(cap);
        for id in ordered_ids {
            if out.len() >= cap {
                break;
            }
            if let Some(track) = by_id.remove(&id) {
                out.push(track);
            } else if let Some(fb) = ph_fallback.remove(&id) {
                out.push(fb);
            }
        }
        Ok(out)
    }

    pub fn list_tracks_by_ids(&self, ids: &[String]) -> CoreResult<Vec<Track>> {
        if ids.is_empty() {
            return Ok(Vec::new());
        }
        let mut unique_ids = Vec::with_capacity(ids.len());
        let mut seen = std::collections::HashSet::with_capacity(ids.len());
        for id in ids {
            if seen.insert(id.as_str()) {
                unique_ids.push(id.as_str());
            }
        }
        let mut by_id = HashMap::with_capacity(unique_ids.len());
        for chunk in unique_ids.chunks(200) {
            let placeholders = std::iter::repeat_n("?", chunk.len())
                .collect::<Vec<_>>()
                .join(",");
            let sql = format!(
                "SELECT id, title, artist, album, duration_ms, file_path, source, \
                 codec, sample_rate, bit_depth, bitrate_kbps, isrc, \
                 spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url \
                 FROM tracks WHERE id IN ({placeholders})"
            );
            let mut stmt = self.conn.prepare(&sql)?;
            let rows = stmt.query_map(
                rusqlite::params_from_iter(chunk.iter().copied()),
                row_to_track,
            )?;
            for item in rows {
                let track = item?;
                by_id.insert(track.id.clone(), track);
            }
        }
        let mut out = Vec::with_capacity(ids.len());
        for id in ids {
            if let Some(track) = by_id.get(id) {
                out.push(track.clone());
            }
        }
        Ok(out)
    }

    pub fn list_tracks_by_source(&self, source: TrackSource) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE source = ?1
            "#,
        )?;
        let rows = stmt.query_map([source.as_badge()], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn list_tracks_matching_spotify_id(&self, spotify_id: &str) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE spotify_id = ?1
            "#,
        )?;
        let rows = stmt.query_map([spotify_id], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn list_tracks_matching_youtube_id(&self, video_id: &str) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE youtube_video_id = ?1
            "#,
        )?;
        let rows = stmt.query_map([video_id], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn find_track_by_isrc(&self, isrc: &str) -> CoreResult<Option<Track>> {
        let track = self
            .conn
            .query_row(
                r#"
                SELECT
                    id, title, artist, album, duration_ms, file_path, source,
                    codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                    spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
                FROM tracks
                WHERE isrc = ?1 COLLATE NOCASE
                LIMIT 1
                "#,
                [isrc],
                row_to_track,
            )
            .optional()?;
        Ok(track)
    }

    pub fn list_tracks_by_title_artist(&self, title: &str, artist: &str) -> CoreResult<Vec<Track>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT
                id, title, artist, album, duration_ms, file_path, source,
                codec, sample_rate, bit_depth, bitrate_kbps, isrc,
                spotify_id, youtube_video_id, replay_gain_db, liked, thumbnail_url
            FROM tracks
            WHERE title = ?1 COLLATE NOCASE AND artist = ?2 COLLATE NOCASE
            "#,
        )?;
        let rows = stmt.query_map(params![title, artist], row_to_track)?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        Ok(out)
    }

    pub fn list_album_tracks(&self, album: &str, artist: Option<&str>) -> CoreResult<Vec<Track>> {
        let target_album = crate::text::canonical_album_key(album);
        let target_artist = artist
            .map(crate::text::primary_artist_display)
            .filter(|s| !s.is_empty())
            .map(|s| s.to_lowercase());
        if target_album.is_empty() {
            return Ok(Vec::new());
        }
        let all = self.list_tracks("")?;
        let mut out = Vec::new();
        let mut seen_titles = std::collections::HashSet::new();
        for t in all {
            if crate::text::is_single_release(&t.album, &t.title) {
                continue;
            }
            if crate::text::canonical_album_key(&t.album) != target_album {
                continue;
            }
            if let Some(ref want_art) = target_artist {
                let prim = crate::text::primary_artist_display(&t.artist).to_lowercase();
                if prim != *want_art {
                    continue;
                }
            }
            let tk = crate::text::canonical_title_key(&t.title);
            let dedup_key = if tk.is_empty() { t.id.clone() } else { tk };
            if seen_titles.insert(dedup_key) {
                out.push(t);
            }
        }
        out.sort_by(|a, b| crate::text::cmp_ascii_icase(&a.title, &b.title));
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn list_artist_tracks(&self, artist: &str) -> CoreResult<Vec<Track>> {
        let target = crate::text::clean_artist_display(artist).to_lowercase();
        if target.is_empty() {
            return Ok(Vec::new());
        }
        let all = self.list_tracks("")?;
        let mut out = Vec::new();
        let mut seen_titles = std::collections::HashSet::new();
        for t in all {
            let matched = crate::text::split_track_artists(&t.artist)
                .iter()
                .any(|a| a.to_lowercase() == target)
                || crate::text::clean_artist_display(&t.artist).to_lowercase() == target;
            if !matched {
                continue;
            }
            let tk = crate::text::canonical_title_key(&t.title);
            let dedup_key = if tk.is_empty() { t.id.clone() } else { tk };
            if seen_titles.insert(dedup_key) {
                out.push(t);
            }
        }
        out.sort_by(|a, b| {
            crate::text::cmp_ascii_icase(&a.album, &b.album)
                .then_with(|| crate::text::cmp_ascii_icase(&a.title, &b.title))
        });
        out.shrink_to_fit();
        Ok(out)
    }

    /// Match cloud catalog tracks (`file_path IS NULL`) against local tracks (`file_path IS NOT NULL`)
    /// first by case-insensitive ISRC, then by normalized lowercase `(title, artist)`, copying
    /// `file_path`, `codec`, `sample_rate`, `bit_depth`, and `bitrate_kbps` onto matched rows.
    pub fn match_cloud_tracks_to_local(&mut self) -> CoreResult<usize> {
        struct LocalCandidate {
            file_path: String,
            codec: String,
            sample_rate: i64,
            bit_depth: i64,
            bitrate_kbps: i64,
        }

        let mut locals = Vec::new();
        let mut by_isrc: HashMap<String, usize> = HashMap::new();
        let mut by_title_artist: HashMap<(String, String), usize> = HashMap::new();

        {
            let mut stmt = self.conn.prepare(
                "SELECT file_path, codec, sample_rate, bit_depth, bitrate_kbps, isrc, title, artist FROM tracks WHERE file_path IS NOT NULL AND file_path != '' AND source = 'LOCAL' AND file_path NOT LIKE '%stream_cache%'",
            )?;
            let rows = stmt.query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, i64>(2)?,
                    row.get::<_, i64>(3)?,
                    row.get::<_, i64>(4)?,
                    row.get::<_, Option<String>>(5)?,
                    row.get::<_, String>(6)?,
                    row.get::<_, String>(7)?,
                ))
            })?;

            for item in rows {
                let (file_path, codec, sample_rate, bit_depth, bitrate_kbps, isrc, title, artist) =
                    item?;
                let idx = locals.len();
                if let Some(code) = isrc {
                    let clean_isrc = code.trim().to_ascii_uppercase();
                    if !clean_isrc.is_empty() {
                        by_isrc.entry(clean_isrc).or_insert(idx);
                    }
                }
                let norm_title = normalize_match_token(&title);
                let norm_artist = normalize_match_token(&artist);
                if !norm_title.is_empty() && !norm_artist.is_empty() {
                    by_title_artist
                        .entry((norm_title, norm_artist))
                        .or_insert(idx);
                }
                locals.push(LocalCandidate {
                    file_path,
                    codec,
                    sample_rate,
                    bit_depth,
                    bitrate_kbps,
                });
            }
        }

        if locals.is_empty() {
            return Ok(0);
        }

        let mut cloud_rows = Vec::new();
        {
            let mut stmt = self.conn.prepare(
                "SELECT id, isrc, title, artist FROM tracks WHERE file_path IS NULL OR file_path = ''",
            )?;
            let rows = stmt.query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, Option<String>>(1)?,
                    row.get::<_, String>(2)?,
                    row.get::<_, String>(3)?,
                ))
            })?;
            for item in rows {
                cloud_rows.push(item?);
            }
        }

        if cloud_rows.is_empty() {
            return Ok(0);
        }

        let tx = self.conn.transaction()?;
        let mut matched = 0usize;
        {
            let mut update_stmt = tx.prepare(
                "UPDATE tracks SET file_path = ?1, codec = ?2, sample_rate = ?3, bit_depth = ?4, bitrate_kbps = ?5 WHERE id = ?6",
            )?;
            for (cloud_id, isrc, title, artist) in cloud_rows {
                let candidate_idx = isrc
                    .as_deref()
                    .map(|s| s.trim().to_ascii_uppercase())
                    .filter(|s| !s.is_empty())
                    .and_then(|s| by_isrc.get(&s).copied())
                    .or_else(|| {
                        let key = (
                            normalize_match_token(&title),
                            normalize_match_token(&artist),
                        );
                        by_title_artist.get(&key).copied()
                    });

                if let Some(idx) = candidate_idx {
                    let local = &locals[idx];
                    update_stmt.execute(params![
                        local.file_path,
                        local.codec,
                        local.sample_rate,
                        local.bit_depth,
                        local.bitrate_kbps,
                        cloud_id,
                    ])?;
                    matched += 1;
                }
            }
        }
        tx.commit()?;
        Ok(matched)
    }

    pub fn add_music_folder(&self, folder: &Path) -> CoreResult<()> {
        self.conn.execute(
            "INSERT OR IGNORE INTO music_folders (path) VALUES (?1)",
            [folder.to_string_lossy().as_ref()],
        )?;
        Ok(())
    }

    pub fn list_music_folders(&self) -> CoreResult<Vec<PathBuf>> {
        let mut stmt = self
            .conn
            .prepare("SELECT path FROM music_folders ORDER BY added_at ASC")?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
        let mut out = Vec::new();
        for p in rows {
            out.push(PathBuf::from(p?));
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn clear_music_folders_and_local_tracks(&mut self) -> CoreResult<usize> {
        let tx = self.conn.transaction()?;
        tx.execute("DELETE FROM music_folders", [])?;
        tx.execute(
            "DELETE FROM playlist_tracks WHERE track_id IN (SELECT id FROM tracks WHERE source = 'LOCAL')",
            [],
        )?;
        tx.execute(
            "DELETE FROM offline_downloads WHERE track_id IN (SELECT id FROM tracks WHERE source = 'LOCAL')",
            [],
        )?;
        tx.execute(
            "DELETE FROM track_lyrics_offsets WHERE track_id IN (SELECT id FROM tracks WHERE source = 'LOCAL')",
            [],
        )?;
        tx.execute(
            "DELETE FROM recent_track_meta WHERE source = 'LOCAL' OR id IN (SELECT id FROM tracks WHERE source = 'LOCAL')",
            [],
        )?;
        let removed = tx.execute("DELETE FROM tracks WHERE source = 'LOCAL'", [])?;
        tx.commit()?;
        Ok(removed)
    }

    /// Release idle SQLite page cache & checkpoint WAL to minimize RAM in tray and idle states.
    pub fn shrink_memory(&self) {
        let _ = self
            .conn
            .execute_batch("PRAGMA wal_checkpoint(PASSIVE); PRAGMA shrink_memory;");
    }

    /// Aggressively truncate WAL, reclaim incremental freelist pages, and flush SQLite page cache
    /// when minimizing to System Tray.
    pub fn shrink_memory_aggressive(&self) {
        let _ = self.conn.execute_batch(
            "PRAGMA wal_checkpoint(TRUNCATE); PRAGMA incremental_vacuum; PRAGMA shrink_memory;",
        );
    }

    pub fn save_theme(&self, theme: &ThemeConfig) -> CoreResult<()> {
        self.set_setting("theme", &theme.sanitized())
    }

    pub fn load_theme(&self) -> CoreResult<ThemeConfig> {
        let loaded: ThemeConfig = self.get_setting("theme")?.unwrap_or_default();
        Ok(loaded.sanitized())
    }

    pub fn save_eq(&self, eq: &EqConfig) -> CoreResult<()> {
        self.set_setting("eq", &eq.sanitized())
    }

    pub fn load_eq(&self) -> CoreResult<EqConfig> {
        let loaded: EqConfig = self.get_setting("eq")?.unwrap_or_default();
        Ok(loaded.sanitized())
    }

    pub fn save_playback_dsp(&self, dsp: &PlaybackDspSettings) -> CoreResult<()> {
        self.set_setting("playback_dsp", &dsp.sanitized())
    }

    pub fn load_playback_dsp(&self) -> CoreResult<PlaybackDspSettings> {
        let mut loaded: PlaybackDspSettings = self.get_setting("playback_dsp")?.unwrap_or_default();
        let migrated: bool = self
            .get_setting("migrated_rg_default_off_v014")?
            .unwrap_or(false);
        if !migrated {
            if loaded.replay_gain {
                loaded.replay_gain = false;
                let _ = self.set_setting("playback_dsp", &loaded.sanitized());
            }
            let _ = self.set_setting("migrated_rg_default_off_v014", &true);
        }
        Ok(loaded.sanitized())
    }

    pub fn save_accounts(&self, accounts: &AccountSettings) -> CoreResult<()> {
        let mut protected = accounts.clone();
        protected.spotify_access_token =
            crate::secrets::protect_secret(&protected.spotify_access_token)?;
        protected.spotify_refresh_token =
            crate::secrets::protect_secret(&protected.spotify_refresh_token)?;
        protected.spotify_web_access_token =
            crate::secrets::protect_secret(&protected.spotify_web_access_token)?;
        protected.spotify_web_cookie =
            crate::secrets::protect_secret(&protected.spotify_web_cookie)?;
        protected.youtube_client_secret =
            crate::secrets::protect_secret(&protected.youtube_client_secret)?;
        protected.youtube_access_token =
            crate::secrets::protect_secret(&protected.youtube_access_token)?;
        protected.youtube_refresh_token =
            crate::secrets::protect_secret(&protected.youtube_refresh_token)?;
        protected.youtube_cookie = crate::secrets::protect_secret(&protected.youtube_cookie)?;
        protected.youtube_sapisid = crate::secrets::protect_secret(&protected.youtube_sapisid)?;
        protected.subsonic_password = crate::secrets::protect_secret(&protected.subsonic_password)?;
        self.set_setting("accounts", &protected)
    }

    pub fn load_accounts(&self) -> CoreResult<AccountSettings> {
        let mut loaded: AccountSettings = self.get_setting("accounts")?.unwrap_or_default();
        let mut migrated = false;
        let mut dec_failed = false;
        let mut dec = |slot: &mut String| {
            let outcome = crate::secrets::unprotect_secret_checked(slot);
            *slot = outcome.plaintext;
            migrated |= outcome.needs_migration;
            dec_failed |= outcome.failed;
        };
        dec(&mut loaded.spotify_access_token);
        dec(&mut loaded.spotify_refresh_token);
        dec(&mut loaded.spotify_web_access_token);
        dec(&mut loaded.spotify_web_cookie);
        dec(&mut loaded.youtube_client_secret);
        dec(&mut loaded.youtube_access_token);
        dec(&mut loaded.youtube_refresh_token);
        dec(&mut loaded.youtube_cookie);
        dec(&mut loaded.youtube_sapisid);
        dec(&mut loaded.subsonic_password);
        // Migrate legacy shared-slot Spotify Web Sign-In sessions into their isolated web fields
        // so Direct OAuth (Premium) and Spotify Web Sign-In never overwrite or sign out each other.
        if !loaded.spotify_web_cookie.trim().is_empty()
            && !loaded.spotify_web_connected
            && loaded.spotify_connected
        {
            loaded.spotify_web_connected = true;
            if loaded.spotify_web_access_token.trim().is_empty() {
                loaded.spotify_web_access_token = std::mem::take(&mut loaded.spotify_access_token);
            }
            if loaded.spotify_web_user_name.trim().is_empty() {
                loaded.spotify_web_user_name = std::mem::take(&mut loaded.spotify_user_name);
            }
            loaded.spotify_connected = false;
            crate::secrets::zeroize_string(&mut loaded.spotify_refresh_token);
            migrated = true;
        }
        if migrated && !dec_failed && self.save_accounts(&loaded).is_ok() {
            let _ = self.conn.execute_batch("PRAGMA wal_checkpoint(PASSIVE);");
        }
        Ok(loaded)
    }

    pub fn save_update_settings(&self, settings: &UpdateSettings) -> CoreResult<()> {
        self.set_setting("updates", settings)
    }

    pub fn load_update_settings(&self) -> CoreResult<UpdateSettings> {
        Ok(self.get_setting("updates")?.unwrap_or_default())
    }

    pub fn save_session_state(&self, state: &SessionResumeState) -> CoreResult<()> {
        self.set_setting("session_resume", &state.sanitized())
    }

    pub fn load_session_state(&self) -> CoreResult<SessionResumeState> {
        let loaded: SessionResumeState = self.get_setting("session_resume")?.unwrap_or_default();
        Ok(loaded.sanitized())
    }

    pub fn save_discord_rpc(&self, cfg: &DiscordRpcSettings) -> CoreResult<()> {
        self.set_setting("discord_rpc", cfg)
    }

    pub fn load_discord_rpc(&self) -> CoreResult<DiscordRpcSettings> {
        Ok(self.get_setting("discord_rpc")?.unwrap_or_default())
    }

    pub fn save_connect_enabled(&self, enabled: bool) -> CoreResult<()> {
        self.set_setting("connect_enabled", &enabled)
    }

    pub fn load_connect_enabled(&self) -> CoreResult<bool> {
        Ok(self.get_setting::<bool>("connect_enabled")?.unwrap_or(true))
    }

    pub fn upsert_paired_device(&self, row: &PairedDeviceRow) -> CoreResult<()> {
        let protected_key = crate::secrets::protect_secret(&row.pair_key_hex)?;
        self.conn.execute(
            r#"
            INSERT INTO paired_devices (
                device_id, device_name, last_seen_utc, device_kind, pair_key_enc, trusted_at_utc
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
            ON CONFLICT(device_id) DO UPDATE SET
                device_name = excluded.device_name,
                last_seen_utc = excluded.last_seen_utc,
                device_kind = excluded.device_kind,
                pair_key_enc = excluded.pair_key_enc,
                trusted_at_utc = excluded.trusted_at_utc
            "#,
            params![
                row.device_id,
                row.device_name,
                row.trusted_at_utc,
                row.device_kind,
                protected_key,
                row.trusted_at_utc,
            ],
        )?;
        Ok(())
    }

    pub fn list_paired_devices(&self) -> CoreResult<Vec<PairedDeviceRow>> {
        let mut stmt = self.conn.prepare(
            r#"
            SELECT device_id, device_name, device_kind, pair_key_enc, trusted_at_utc
            FROM paired_devices
            WHERE pair_key_enc != ''
            ORDER BY trusted_at_utc DESC, device_name ASC
            "#,
        )?;
        let rows = stmt
            .query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                    r.get::<_, i64>(4)?,
                ))
            })?
            .collect::<Result<Vec<_>, _>>()?;
        let mut out = Vec::with_capacity(rows.len());
        let mut migrated_any = false;
        for (device_id, device_name, device_kind, enc_key, trusted_at_utc) in rows {
            let outcome = crate::secrets::unprotect_secret_checked(&enc_key);
            if outcome.failed
                || outcome.plaintext.len() != 64
                || !outcome.plaintext.bytes().all(|b| b.is_ascii_hexdigit())
            {
                continue;
            }
            let row = PairedDeviceRow {
                device_id,
                device_name,
                device_kind,
                pair_key_hex: outcome.plaintext,
                trusted_at_utc,
            };
            if outcome.needs_migration && self.upsert_paired_device(&row).is_ok() {
                migrated_any = true;
            }
            out.push(row);
        }
        if migrated_any {
            let _ = self.conn.execute_batch("PRAGMA wal_checkpoint(PASSIVE);");
        }
        Ok(out)
    }

    pub fn remove_paired_device(&self, device_id: &str) -> CoreResult<()> {
        self.conn.execute(
            "DELETE FROM paired_devices WHERE device_id = ?1",
            [device_id],
        )?;
        Ok(())
    }

    pub fn get_track_lyrics_offset(&self, track_id: &str) -> CoreResult<i64> {
        let offset = self
            .conn
            .query_row(
                "SELECT offset_ms FROM track_lyrics_offsets WHERE track_id = ?1",
                [track_id],
                |row| row.get::<_, i64>(0),
            )
            .optional()?
            .unwrap_or(0);
        Ok(offset.clamp(-30_000, 30_000))
    }

    pub fn set_track_lyrics_offset(&self, track_id: &str, offset_ms: i64) -> CoreResult<()> {
        let clamped = offset_ms.clamp(-30_000, 30_000);
        if clamped == 0 {
            self.conn.execute(
                "DELETE FROM track_lyrics_offsets WHERE track_id = ?1",
                [track_id],
            )?;
        } else {
            self.conn.execute(
                "INSERT OR REPLACE INTO track_lyrics_offsets (track_id, offset_ms) VALUES (?1, ?2)",
                params![track_id, clamped],
            )?;
        }
        Ok(())
    }

    pub fn get_cached_lyrics(&self, track_key: &str) -> CoreResult<Option<String>> {
        let val = self
            .conn
            .query_row(
                "SELECT synced_lrc FROM lyrics_cache WHERE track_key = ?1",
                [track_key],
                |row| row.get::<_, String>(0),
            )
            .optional()?;
        Ok(val)
    }

    pub fn save_cached_lyrics(&self, track_key: &str, lrc: &str) -> CoreResult<()> {
        const MAX_LYRICS_CACHE_ROWS: i64 = 500;
        self.conn.execute_batch("BEGIN IMMEDIATE;")?;
        let res = (|| -> CoreResult<()> {
            self.conn.execute(
                "INSERT OR REPLACE INTO lyrics_cache (track_key, synced_lrc, updated_at) VALUES (?1, ?2, strftime('%s','now'))",
                params![track_key, lrc],
            )?;
            self.conn.execute(
                "DELETE FROM lyrics_cache WHERE track_key NOT IN (SELECT track_key FROM lyrics_cache ORDER BY updated_at DESC, rowid DESC LIMIT ?1)",
                params![MAX_LYRICS_CACHE_ROWS],
            )?;
            Ok(())
        })();
        match res {
            Ok(()) => {
                self.conn.execute_batch("COMMIT;")?;
                Ok(())
            }
            Err(e) => {
                let _ = self.conn.execute_batch("ROLLBACK;");
                Err(e)
            }
        }
    }

    pub fn upsert_offline_download(&self, rec: &OfflineDownloadRecord) -> CoreResult<()> {
        self.conn.execute(
            r#"
            INSERT OR REPLACE INTO offline_downloads (
                track_id, local_path, size_bytes, codec, quality, downloaded_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6)
            "#,
            params![
                rec.track_id,
                rec.local_path,
                i64::try_from(rec.size_bytes).unwrap_or(i64::MAX),
                rec.codec,
                rec.quality,
                rec.downloaded_at,
            ],
        )?;
        Ok(())
    }

    pub fn get_offline_download(
        &self,
        track_id: &str,
    ) -> CoreResult<Option<OfflineDownloadRecord>> {
        let row = self
            .conn
            .query_row(
                "SELECT track_id, local_path, size_bytes, codec, quality, downloaded_at FROM offline_downloads WHERE track_id = ?1",
                [track_id],
                |r| {
                    Ok(OfflineDownloadRecord {
                        track_id: r.get(0)?,
                        local_path: r.get(1)?,
                        size_bytes: r.get::<_, i64>(2)?.max(0) as u64,
                        codec: r.get(3)?,
                        quality: r.get(4)?,
                        downloaded_at: r.get(5)?,
                    })
                },
            )
            .optional()?;
        Ok(row)
    }

    pub fn list_offline_downloads(&self) -> CoreResult<Vec<OfflineDownloadRecord>> {
        let mut stmt = self.conn.prepare(
            "SELECT track_id, local_path, size_bytes, codec, quality, downloaded_at FROM offline_downloads ORDER BY downloaded_at DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(OfflineDownloadRecord {
                track_id: r.get(0)?,
                local_path: r.get(1)?,
                size_bytes: r.get::<_, i64>(2)?.max(0) as u64,
                codec: r.get(3)?,
                quality: r.get(4)?,
                downloaded_at: r.get(5)?,
            })
        })?;
        let mut out = Vec::new();
        for item in rows {
            out.push(item?);
        }
        out.shrink_to_fit();
        Ok(out)
    }

    pub fn delete_offline_download(&self, track_id: &str) -> CoreResult<()> {
        self.conn.execute(
            "DELETE FROM offline_downloads WHERE track_id = ?1",
            [track_id],
        )?;
        Ok(())
    }

    pub fn clear_offline_downloads(&self) -> CoreResult<usize> {
        let removed = self.conn.execute("DELETE FROM offline_downloads", [])?;
        Ok(removed)
    }

    pub fn offline_downloads_total_bytes(&self) -> CoreResult<u64> {
        let sum: i64 = self.conn.query_row(
            "SELECT COALESCE(SUM(size_bytes), 0) FROM offline_downloads",
            [],
            |r| r.get(0),
        )?;
        Ok(sum.max(0) as u64)
    }

    pub fn record_play_history(
        &self,
        track_id: &str,
        artist: &str,
        played_at: i64,
        listened_ms: u64,
    ) -> CoreResult<()> {
        let _ = self.record_play_history_row(track_id, artist, played_at, listened_ms)?;
        Ok(())
    }

    pub fn record_play_history_row(
        &self,
        track_id: &str,
        artist: &str,
        played_at: i64,
        listened_ms: u64,
    ) -> CoreResult<Option<i64>> {
        if track_id.trim().is_empty() || listened_ms == 0 {
            return Ok(None);
        }
        let clamped_ms = i64::try_from(listened_ms).unwrap_or(i64::MAX);
        self.conn.execute(
            "INSERT INTO play_history (track_id, artist, played_at, listened_ms) VALUES (?1, ?2, ?3, ?4)",
            params![track_id, artist.trim(), played_at, clamped_ms],
        )?;
        Ok(Some(self.conn.last_insert_rowid()))
    }

    /// Record an enriched play event with a stable `event_uid` for idempotent cross-device Connect sync.
    pub fn record_play_history_rich(
        &self,
        track: &Track,
        device_id: &str,
        owner_account: &str,
        played_at: i64,
        listened_ms: u64,
    ) -> CoreResult<Option<i64>> {
        if track.id.trim().is_empty() || listened_ms == 0 {
            return Ok(None);
        }
        let clamped_ms = i64::try_from(listened_ms).unwrap_or(i64::MAX);
        let dur_ms = i64::try_from(track.duration_ms).unwrap_or(0);
        let src = match track.source {
            TrackSource::Local => "local",
            TrackSource::Spotify => "spotify",
            TrackSource::YouTubeMusic => "ytmusic",
            TrackSource::Subsonic => "subsonic",
            TrackSource::P2pHome => "p2p",
        };
        let thumb = track.thumbnail_url.as_deref().unwrap_or("");
        let dev = device_id.trim();
        let owner = {
            let trimmed = owner_account.trim();
            if trimmed.is_empty() {
                "guest".to_string()
            } else {
                trimmed.to_ascii_lowercase()
            }
        };
        let uid = format!(
            "{}:{}:{}",
            if dev.is_empty() { "local" } else { dev },
            played_at,
            crate::secrets::csprng_hex(6)
        );
        self.conn.execute(
            "INSERT INTO play_history \
                (track_id, artist, played_at, listened_ms, event_uid, device_id, title, album, duration_ms, source, thumbnail_url, owner_account) \
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
            params![
                track.id.trim(),
                track.artist.trim(),
                played_at,
                clamped_ms,
                uid,
                dev,
                track.title.trim(),
                track.album.trim(),
                dur_ms,
                src,
                thumb,
                owner,
            ],
        )?;
        Ok(Some(self.conn.last_insert_rowid()))
    }

    /// List play_history deltas at or after `since_played_at` for trusted Ferric Connect peer sync.
    pub fn list_play_history_since(
        &self,
        local_device_id: &str,
        since_played_at: i64,
        limit: u32,
    ) -> CoreResult<Vec<PlayHistorySyncRecord>> {
        let cap = i64::from(limit.clamp(1, 120));
        let dev_fallback = if local_device_id.trim().is_empty() {
            "local"
        } else {
            local_device_id.trim()
        };
        let mut stmt = self.conn.prepare(
            "SELECT \
                p.id, p.track_id, p.artist, p.played_at, p.listened_ms, \
                COALESCE(p.event_uid, ''), COALESCE(p.device_id, ''), \
                CASE WHEN COALESCE(p.title, '') != '' THEN p.title ELSE COALESCE(t.title, COALESCE(rm.title, '')) END, \
                CASE WHEN COALESCE(p.album, '') != '' THEN p.album ELSE COALESCE(t.album, COALESCE(rm.album, '')) END, \
                CASE WHEN p.duration_ms > 0 THEN p.duration_ms ELSE COALESCE(t.duration_ms, COALESCE(rm.duration_ms, 0)) END, \
                CASE WHEN COALESCE(p.source, '') != '' THEN p.source ELSE COALESCE(t.source, COALESCE(rm.source, '')) END, \
                CASE WHEN COALESCE(p.thumbnail_url, '') != '' THEN p.thumbnail_url ELSE COALESCE(t.thumbnail_url, COALESCE(rm.thumbnail_url, '')) END \
             FROM play_history p \
             LEFT JOIN tracks t ON t.id = p.track_id \
             LEFT JOIN recent_track_meta rm ON rm.id = p.track_id \
             WHERE p.played_at >= ?1 \
             ORDER BY p.played_at ASC, p.id ASC \
             LIMIT ?2",
        )?;
        let rows = stmt.query_map(params![since_played_at, cap], |r| {
            let row_id: i64 = r.get(0)?;
            let raw_uid: String = r.get(5)?;
            let raw_dev: String = r.get(6)?;
            let dev = if raw_dev.is_empty() {
                dev_fallback.to_string()
            } else {
                raw_dev
            };
            let event_uid = if raw_uid.is_empty() {
                format!("{dev_fallback}:legacy:{row_id}")
            } else {
                raw_uid
            };
            let raw_thumb: String = r.get(11)?;
            Ok(PlayHistorySyncRecord {
                event_uid,
                device_id: dev,
                track_id: r.get(1)?,
                artist: r.get(2)?,
                played_at: r.get(3)?,
                listened_ms: r.get::<_, i64>(4)?.max(0) as u64,
                title: r.get(7)?,
                album: r.get(8)?,
                duration_ms: r.get::<_, i64>(9)?.max(0) as u64,
                source: r.get(10)?,
                thumbnail_url: (!raw_thumb.is_empty()).then_some(raw_thumb),
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Merge verified remote `play_history` entries idempotently using `event_uid`.
    pub fn merge_remote_play_history(
        &mut self,
        events: &[PlayHistorySyncRecord],
        now_unix_secs: i64,
    ) -> CoreResult<usize> {
        self.merge_remote_play_history_for_owner("guest", events, now_unix_secs)
    }

    /// Merge verified remote `play_history` entries idempotently under a specific `owner_account`.
    pub fn merge_remote_play_history_for_owner(
        &mut self,
        owner_account: &str,
        events: &[PlayHistorySyncRecord],
        now_unix_secs: i64,
    ) -> CoreResult<usize> {
        self.merge_remote_play_history_batch(owner_account, events, now_unix_secs, 120)
    }

    fn merge_remote_play_history_batch(
        &mut self,
        owner_account: &str,
        events: &[PlayHistorySyncRecord],
        now_unix_secs: i64,
        max_rows: usize,
    ) -> CoreResult<usize> {
        if events.is_empty() {
            return Ok(0);
        }
        let owner = {
            let k = owner_account.trim().to_ascii_lowercase();
            if k.is_empty() { "guest".to_string() } else { k }
        };
        let max_future = now_unix_secs.saturating_add(86_400);
        let clip = |s: &str, max: usize| -> String { s.trim().chars().take(max).collect() };
        let tx = self.conn.transaction()?;
        let mut inserted = 0usize;
        let mut min_inserted_ts: Option<i64> = None;
        {
            let mut stmt = tx.prepare(
                "INSERT INTO play_history \
                    (track_id, artist, played_at, listened_ms, event_uid, device_id, title, album, duration_ms, source, thumbnail_url, owner_account) \
                 VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12) \
                 ON CONFLICT(event_uid) WHERE event_uid IS NOT NULL AND event_uid != '' \
                 DO UPDATE SET listened_ms = MAX(play_history.listened_ms, excluded.listened_ms) \
                 WHERE excluded.listened_ms > play_history.listened_ms",
            )?;
            for ev in events.iter().take(max_rows) {
                let uid = clip(&ev.event_uid, 128);
                let tid = clip(&ev.track_id, 256);
                if uid.is_empty()
                    || tid.is_empty()
                    || ev.listened_ms == 0
                    || ev.played_at <= 0
                    || ev.played_at > max_future
                {
                    continue;
                }
                let dev = clip(&ev.device_id, 96);
                let title = clip(&ev.title, 256);
                let artist = clip(&ev.artist, 256);
                let album = clip(&ev.album, 256);
                let src = clip(&ev.source, 32);
                let thumb = ev
                    .thumbnail_url
                    .as_deref()
                    .filter(|u| u.starts_with("https://"))
                    .map(|u| clip(u, 512))
                    .unwrap_or_default();
                let clamped_ms =
                    i64::try_from(ev.listened_ms.min(86_400_000)).unwrap_or(86_400_000);
                let dur_ms = i64::try_from(ev.duration_ms.min(86_400_000)).unwrap_or(0);
                let changed = stmt.execute(params![
                    tid,
                    artist,
                    ev.played_at,
                    clamped_ms,
                    uid,
                    dev,
                    title,
                    album,
                    dur_ms,
                    src,
                    thumb,
                    owner
                ])?;
                if changed > 0 {
                    inserted += 1;
                    min_inserted_ts =
                        Some(min_inserted_ts.map_or(ev.played_at, |cur| cur.min(ev.played_at)));
                }
            }
        }
        tx.commit()?;
        if let Some(min_ts) = min_inserted_ts {
            let mut map: HashMap<String, CloudSyncCursor> = self
                .get_setting("cloud_sync_cursors")
                .ok()
                .flatten()
                .unwrap_or_default();
            let rewind_to = min_ts.saturating_sub(1).max(0);
            let mut dirty = false;
            let specific_owner = owner != "guest" && !owner.starts_with("guest:");
            for (k, cur) in &mut map {
                if specific_owner && k != &owner {
                    continue;
                }
                if cur.push_played_at > rewind_to {
                    cur.push_played_at = rewind_to;
                    cur.push_row_id = 0;
                    dirty = true;
                }
            }
            if dirty {
                let _ = self.set_setting("cloud_sync_cursors", &map);
            }
        }
        Ok(inserted)
    }

    pub fn get_history_sync_cursor(&self, peer_id: &str) -> i64 {
        let map: HashMap<String, i64> = self
            .get_setting("history_sync_cursors")
            .ok()
            .flatten()
            .unwrap_or_default();
        map.get(peer_id).copied().unwrap_or(0).max(0)
    }

    pub fn set_history_sync_cursor(&self, peer_id: &str, cursor_unix: i64) -> CoreResult<()> {
        let mut map: HashMap<String, i64> = self
            .get_setting("history_sync_cursors")
            .ok()
            .flatten()
            .unwrap_or_default();
        let entry = map.entry(peer_id.to_string()).or_insert(0);
        if cursor_unix > *entry {
            *entry = cursor_unix;
            self.set_setting("history_sync_cursors", &map)?;
        }
        Ok(())
    }

    /// Return any existing 256-bit guest sync secret without generating a new one.
    pub fn get_existing_guest_sync_secret(&self) -> CoreResult<Option<String>> {
        if let Some(stored) = self.get_setting::<String>("guest_sync_secret")? {
            let outcome = crate::secrets::unprotect_secret_checked(&stored);
            if outcome.failed {
                return Err(crate::CoreError::Io(std::io::Error::new(
                    std::io::ErrorKind::PermissionDenied,
                    "Failed to unlock guest sync secret from OS keystore",
                )));
            }
            let clean = outcome.plaintext.trim().to_ascii_lowercase();
            if clean.len() >= 32
                && clean.len() <= 128
                && clean.bytes().all(|b| b.is_ascii_hexdigit())
            {
                if outcome.needs_migration
                    && let Ok(enc) = crate::secrets::protect_secret(&clean)
                {
                    let _ = self.set_setting("guest_sync_secret", &enc);
                }
                return Ok(Some(clean));
            }
        }
        Ok(None)
    }

    /// Return or generate a 256-bit CSPRNG secret for anonymous Guest Cloud Recap Sync,
    /// encrypted at rest via OS DPAPI / Android Keystore.
    pub fn get_or_create_guest_sync_secret(&self) -> CoreResult<String> {
        if let Some(existing) = self.get_existing_guest_sync_secret()? {
            return Ok(existing);
        }
        let generated = crate::secrets::csprng_hex(32);
        let protected = crate::secrets::protect_secret(&generated)?;
        self.set_setting("guest_sync_secret", &protected)?;
        Ok(generated)
    }

    /// Automatically migrate any local guest listening history (both bare `'guest'` and
    /// anonymous `'guest:<hash>'` rows) into the newly signed-in account key
    /// (`"spotify:<id>"` or `"ytm:<id>"`) so zero Recap history is lost when signing in.
    pub fn claim_guest_play_history(&self, account_key: &str) -> CoreResult<usize> {
        let key = account_key.trim().to_ascii_lowercase();
        if key.is_empty() || key == "guest" || key.starts_with("guest:") {
            return Ok(0);
        }
        let changed = self.conn.execute(
            "UPDATE play_history SET owner_account = ?1 \
             WHERE owner_account = '' OR LOWER(owner_account) = 'guest' OR LOWER(owner_account) LIKE 'guest:%'",
            params![key],
        )?;
        Ok(changed)
    }

    pub fn get_cloud_sync_cursor(&self, owner_account: &str) -> CloudSyncCursor {
        let key = owner_account.trim().to_ascii_lowercase();
        if key.is_empty() || key == "guest" {
            return CloudSyncCursor::default();
        }
        let map: HashMap<String, CloudSyncCursor> = self
            .get_setting("cloud_sync_cursors")
            .ok()
            .flatten()
            .unwrap_or_default();
        map.get(&key).cloned().unwrap_or_default()
    }

    pub fn set_cloud_sync_cursor(
        &self,
        owner_account: &str,
        cursor: &CloudSyncCursor,
    ) -> CoreResult<()> {
        let key = owner_account.trim().to_ascii_lowercase();
        if key.is_empty() || key == "guest" {
            return Ok(());
        }
        let mut map: HashMap<String, CloudSyncCursor> = self
            .get_setting("cloud_sync_cursors")
            .ok()
            .flatten()
            .unwrap_or_default();
        map.insert(key, cursor.clone());
        self.set_setting("cloud_sync_cursors", &map)
    }

    /// List local `play_history` rows owned by `owner_account` (`spotify:*`, `ytm:*`, or `guest:<hash>`)
    /// for incremental Supabase push using strict `(played_at, id)` keyset pagination.
    pub fn list_play_history_for_cloud_push(
        &self,
        owner_account: &str,
        local_device_id: &str,
        since_played_at: i64,
        since_row_id: i64,
        limit: u32,
    ) -> CoreResult<Vec<(i64, PlayHistorySyncRecord)>> {
        let owner = owner_account.trim().to_ascii_lowercase();
        if owner.is_empty() || owner == "guest" {
            return Ok(Vec::new());
        }
        let is_guest_vault = owner.starts_with("guest:");
        let cap = i64::from(limit.clamp(1, 120));
        let dev_fallback = if local_device_id.trim().is_empty() {
            "local"
        } else {
            local_device_id.trim()
        };
        let owner_clause = if is_guest_vault {
            "(LOWER(p.owner_account) = ?1 OR p.owner_account = '' OR LOWER(p.owner_account) = 'guest')"
        } else {
            "LOWER(p.owner_account) = ?1"
        };
        let sql = format!(
            "SELECT \
                p.id, p.track_id, p.artist, p.played_at, p.listened_ms, \
                COALESCE(p.event_uid, ''), COALESCE(p.device_id, ''), \
                CASE WHEN COALESCE(p.title, '') != '' THEN p.title ELSE COALESCE(t.title, COALESCE(rm.title, '')) END, \
                CASE WHEN COALESCE(p.album, '') != '' THEN p.album ELSE COALESCE(t.album, COALESCE(rm.album, '')) END, \
                CASE WHEN p.duration_ms > 0 THEN p.duration_ms ELSE COALESCE(t.duration_ms, COALESCE(rm.duration_ms, 0)) END, \
                CASE WHEN COALESCE(p.source, '') != '' THEN p.source ELSE COALESCE(t.source, COALESCE(rm.source, '')) END, \
                CASE WHEN COALESCE(p.thumbnail_url, '') != '' THEN p.thumbnail_url ELSE COALESCE(t.thumbnail_url, COALESCE(rm.thumbnail_url, '')) END \
             FROM play_history p \
             LEFT JOIN tracks t ON t.id = p.track_id \
             LEFT JOIN recent_track_meta rm ON rm.id = p.track_id \
             WHERE {owner_clause} \
               AND p.played_at > 0 \
               AND p.listened_ms > 0 \
               AND (p.played_at > ?2 OR (p.played_at = ?2 AND p.id > ?3)) \
             ORDER BY p.played_at ASC, p.id ASC \
             LIMIT ?4"
        );
        let mut stmt = self.conn.prepare(&sql)?;
        let rows = stmt.query_map(params![owner, since_played_at, since_row_id, cap], |r| {
            let row_id: i64 = r.get(0)?;
            let raw_uid: String = r.get(5)?;
            let raw_dev: String = r.get(6)?;
            let dev = if raw_dev.is_empty() {
                dev_fallback.to_string()
            } else {
                raw_dev
            };
            let event_uid = if raw_uid.is_empty() {
                format!("{dev_fallback}:legacy:{row_id}")
            } else {
                raw_uid
            };
            let raw_thumb: String = r.get(11)?;
            Ok((
                row_id,
                PlayHistorySyncRecord {
                    event_uid,
                    device_id: dev,
                    track_id: r.get(1)?,
                    artist: r.get(2)?,
                    played_at: r.get(3)?,
                    listened_ms: r.get::<_, i64>(4)?.max(0) as u64,
                    title: r.get(7)?,
                    album: r.get(8)?,
                    duration_ms: r.get::<_, i64>(9)?.max(0) as u64,
                    source: r.get(10)?,
                    thumbnail_url: (!raw_thumb.is_empty()).then_some(raw_thumb),
                },
            ))
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Merge verified cloud `play_history` rows idempotently by `event_uid` under `owner_account`.
    pub fn merge_cloud_play_history(
        &mut self,
        owner_account: &str,
        events: &[PlayHistorySyncRecord],
        now_unix_secs: i64,
    ) -> CoreResult<usize> {
        let owner = owner_account.trim().to_ascii_lowercase();
        if owner.is_empty() || owner == "guest" || events.is_empty() {
            return Ok(0);
        }
        let max_future = now_unix_secs.saturating_add(86_400);
        let clip = |s: &str, max: usize| -> String { s.trim().chars().take(max).collect() };
        let tx = self.conn.transaction()?;
        let mut inserted = 0usize;
        for ev in events.iter().take(500) {
            let uid = clip(&ev.event_uid, 128);
            let tid = clip(&ev.track_id, 256);
            if uid.is_empty()
                || tid.is_empty()
                || ev.listened_ms == 0
                || ev.played_at <= 0
                || ev.played_at > max_future
            {
                continue;
            }
            let dev = clip(&ev.device_id, 96);
            let title = clip(&ev.title, 256);
            let artist = clip(&ev.artist, 256);
            let album = clip(&ev.album, 256);
            let src = clip(&ev.source, 32);
            let thumb = ev
                .thumbnail_url
                .as_deref()
                .filter(|u| u.starts_with("https://"))
                .map(|u| clip(u, 512))
                .unwrap_or_default();
            let clamped_ms = i64::try_from(ev.listened_ms.min(86_400_000)).unwrap_or(86_400_000);
            let dur_ms = i64::try_from(ev.duration_ms.min(86_400_000)).unwrap_or(0);
            let is_guest_owner = owner.starts_with("guest:");
            let changed = if is_guest_owner {
                tx.execute(
                    "INSERT INTO play_history \
                        (track_id, artist, played_at, listened_ms, event_uid, device_id, title, album, duration_ms, source, thumbnail_url, owner_account) \
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12) \
                     ON CONFLICT(event_uid) WHERE event_uid IS NOT NULL AND event_uid != '' \
                     DO UPDATE SET \
                        listened_ms = MAX(play_history.listened_ms, excluded.listened_ms), \
                        title = CASE WHEN play_history.title = '' THEN excluded.title ELSE play_history.title END, \
                        artist = CASE WHEN play_history.artist = '' THEN excluded.artist ELSE play_history.artist END, \
                        album = CASE WHEN play_history.album = '' THEN excluded.album ELSE play_history.album END, \
                        thumbnail_url = CASE WHEN play_history.thumbnail_url = '' THEN excluded.thumbnail_url ELSE play_history.thumbnail_url END \
                     WHERE excluded.listened_ms > play_history.listened_ms \
                        OR (play_history.title = '' AND excluded.title != '') \
                        OR (play_history.artist = '' AND excluded.artist != '')",
                    params![tid, artist, ev.played_at, clamped_ms, uid, dev, title, album, dur_ms, src, thumb, owner],
                )?
            } else {
                tx.execute(
                    "INSERT INTO play_history \
                        (track_id, artist, played_at, listened_ms, event_uid, device_id, title, album, duration_ms, source, thumbnail_url, owner_account) \
                     VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12) \
                     ON CONFLICT(event_uid) WHERE event_uid IS NOT NULL AND event_uid != '' \
                     DO UPDATE SET \
                        listened_ms = MAX(play_history.listened_ms, excluded.listened_ms), \
                        title = CASE WHEN play_history.title = '' THEN excluded.title ELSE play_history.title END, \
                        artist = CASE WHEN play_history.artist = '' THEN excluded.artist ELSE play_history.artist END, \
                        album = CASE WHEN play_history.album = '' THEN excluded.album ELSE play_history.album END, \
                        thumbnail_url = CASE WHEN play_history.thumbnail_url = '' THEN excluded.thumbnail_url ELSE play_history.thumbnail_url END, \
                        owner_account = CASE \
                            WHEN play_history.owner_account = '' \
                              OR LOWER(play_history.owner_account) = 'guest' \
                              OR LOWER(play_history.owner_account) LIKE 'guest:%' \
                            THEN excluded.owner_account \
                            ELSE play_history.owner_account \
                        END \
                     WHERE excluded.listened_ms > play_history.listened_ms \
                        OR (play_history.title = '' AND excluded.title != '') \
                        OR (play_history.artist = '' AND excluded.artist != '') \
                        OR play_history.owner_account = '' \
                        OR LOWER(play_history.owner_account) = 'guest' \
                        OR LOWER(play_history.owner_account) LIKE 'guest:%'",
                    params![tid, artist, ev.played_at, clamped_ms, uid, dev, title, album, dur_ms, src, thumb, owner],
                )?
            };
            if changed > 0 {
                inserted += 1;
            }
        }
        tx.commit()?;
        Ok(inserted)
    }

    /// Export all local + synced `play_history` records as portable JSON for backup/restore.
    pub fn export_play_history_backup_json(&self, local_device_id: &str) -> CoreResult<String> {
        let dev_fallback = if local_device_id.trim().is_empty() {
            "local"
        } else {
            local_device_id.trim()
        };
        let mut stmt = self.conn.prepare(
            "SELECT \
                p.id, p.track_id, p.artist, p.played_at, p.listened_ms, \
                COALESCE(p.event_uid, ''), COALESCE(p.device_id, ''), \
                CASE WHEN COALESCE(p.title, '') != '' THEN p.title ELSE COALESCE(t.title, COALESCE(rm.title, '')) END, \
                CASE WHEN COALESCE(p.album, '') != '' THEN p.album ELSE COALESCE(t.album, COALESCE(rm.album, '')) END, \
                CASE WHEN p.duration_ms > 0 THEN p.duration_ms ELSE COALESCE(t.duration_ms, COALESCE(rm.duration_ms, 0)) END, \
                CASE WHEN COALESCE(p.source, '') != '' THEN p.source ELSE COALESCE(t.source, COALESCE(rm.source, '')) END, \
                CASE WHEN COALESCE(p.thumbnail_url, '') != '' THEN p.thumbnail_url ELSE COALESCE(t.thumbnail_url, COALESCE(rm.thumbnail_url, '')) END \
             FROM play_history p \
             LEFT JOIN tracks t ON t.id = p.track_id \
             LEFT JOIN recent_track_meta rm ON rm.id = p.track_id \
             ORDER BY p.played_at ASC, p.id ASC \
             LIMIT 50000",
        )?;
        let rows = stmt.query_map([], |r| {
            let row_id: i64 = r.get(0)?;
            let raw_uid: String = r.get(5)?;
            let raw_dev: String = r.get(6)?;
            let dev = if raw_dev.is_empty() {
                dev_fallback.to_string()
            } else {
                raw_dev
            };
            let event_uid = if raw_uid.is_empty() {
                format!("{dev_fallback}:legacy:{row_id}")
            } else {
                raw_uid
            };
            let raw_thumb: String = r.get(11)?;
            Ok(PlayHistorySyncRecord {
                event_uid,
                device_id: dev,
                track_id: r.get(1)?,
                artist: r.get(2)?,
                played_at: r.get(3)?,
                listened_ms: r.get::<_, i64>(4)?.max(0) as u64,
                title: r.get(7)?,
                album: r.get(8)?,
                duration_ms: r.get::<_, i64>(9)?.max(0) as u64,
                source: r.get(10)?,
                thumbnail_url: (!raw_thumb.is_empty()).then_some(raw_thumb),
            })
        })?;
        let mut all = Vec::new();
        for row in rows {
            all.push(row?);
        }
        Ok(serde_json::to_string(&all)?)
    }

    /// Restore a portable `.ferric-history.json` backup idempotently by `event_uid`.
    pub fn import_play_history_backup_json(
        &mut self,
        json_text: &str,
        now_unix_secs: i64,
    ) -> CoreResult<usize> {
        self.import_play_history_backup_json_for_owner("guest", json_text, now_unix_secs)
    }

    /// Restore a portable `.ferric-history.json` backup in a single transaction under `owner_account`.
    pub fn import_play_history_backup_json_for_owner(
        &mut self,
        owner_account: &str,
        json_text: &str,
        now_unix_secs: i64,
    ) -> CoreResult<usize> {
        if json_text.len() > 64 * 1024 * 1024 {
            return Err(crate::CoreError::Io(std::io::Error::new(
                std::io::ErrorKind::InvalidData,
                "Backup file exceeds 64 MB safety limit",
            )));
        }
        let records: Vec<PlayHistorySyncRecord> = serde_json::from_str(json_text)?;
        self.merge_remote_play_history_batch(owner_account, &records, now_unix_secs, 50_000)
    }

    /// Build a complete Spotify-Wrapped-style annual recap from local + Connect-synced `play_history`.
    pub fn get_annual_recap(
        &self,
        year: i32,
        now_unix_secs: i64,
        tz_offset_secs: i64,
    ) -> CoreResult<AnnualRecap> {
        let year = year.clamp(1970, 9998);
        let tz = tz_offset_secs.clamp(-50_400, 50_400);
        let start_days = days_from_civil(year.saturating_sub(1).max(1970), 1, 1).saturating_sub(2);
        let end_days = days_from_civil(year.saturating_add(1).min(9999), 1, 2).saturating_add(2);
        let min_ts = start_days.saturating_mul(86_400).max(1);
        let max_ts = end_days.saturating_mul(86_400);
        let mut stmt = self.conn.prepare(
            "SELECT \
                p.track_id, \
                CASE WHEN COALESCE(p.title, '') != '' THEN p.title ELSE COALESCE(t.title, COALESCE(rm.title, '')) END, \
                CASE WHEN COALESCE(p.artist, '') != '' THEN p.artist ELSE COALESCE(t.artist, COALESCE(rm.artist, '')) END, \
                CASE WHEN COALESCE(p.album, '') != '' THEN p.album ELSE COALESCE(t.album, COALESCE(rm.album, '')) END, \
                CASE WHEN COALESCE(p.thumbnail_url, '') != '' THEN p.thumbnail_url ELSE COALESCE(t.thumbnail_url, COALESCE(rm.thumbnail_url, '')) END, \
                COALESCE(p.device_id, ''), \
                p.played_at, \
                p.listened_ms \
             FROM play_history p \
             LEFT JOIN tracks t ON t.id = p.track_id \
             LEFT JOIN recent_track_meta rm ON rm.id = p.track_id \
             WHERE p.played_at >= ?1 AND p.played_at <= ?2 \
             ORDER BY p.played_at ASC",
        )?;
        let rows = stmt.query_map(params![min_ts, max_ts], |r| {
            let raw_thumb: String = r.get(4)?;
            Ok(RecapInputRow {
                track_id: r.get(0)?,
                title: r.get(1)?,
                artist: r.get(2)?,
                album: r.get(3)?,
                thumbnail_url: (!raw_thumb.is_empty()).then_some(raw_thumb),
                device_id: r.get(5)?,
                played_at: r.get(6)?,
                listened_ms: r.get::<_, i64>(7)?.max(0) as u64,
            })
        })?;
        let mut all = Vec::new();
        for row in rows {
            all.push(row?);
        }
        let mut recap = build_annual_recap(&all, year, now_unix_secs, tz);
        let mut year_stmt = self.conn.prepare(
            "SELECT DISTINCT CAST(strftime('%Y', played_at + ?1, 'unixepoch') AS INTEGER) \
             FROM play_history WHERE played_at > 0",
        )?;
        let mut year_set: std::collections::HashSet<i32> =
            recap.available_years.iter().copied().collect();
        if let Ok(year_rows) = year_stmt.query_map(params![tz], |r| r.get::<_, Option<i32>>(0)) {
            for y in year_rows.flatten().flatten() {
                if (1970..=9999).contains(&y) {
                    year_set.insert(y);
                }
            }
        }
        let mut merged_years: Vec<i32> = year_set.into_iter().collect();
        merged_years.sort_unstable_by(|a, b| b.cmp(a));
        recap.available_years = merged_years;
        Ok(recap)
    }

    /// Ensure every track referenced by an annual recap Top Songs playlist exists in `tracks`
    /// so `list_playlist_tracks` (INNER JOIN `tracks`) never drops synced/restored/search-only tracks.
    pub fn ensure_recap_tracks_present(
        &mut self,
        recap_tracks: &[crate::recap::RecapTrackStat],
    ) -> CoreResult<()> {
        let mut to_insert = Vec::new();
        for rt in recap_tracks {
            if rt.track_id.trim().is_empty() {
                continue;
            }
            let exists: bool = self.conn.query_row(
                "SELECT EXISTS(SELECT 1 FROM tracks WHERE id = ?1)",
                params![rt.track_id],
                |r| r.get(0),
            )?;
            if exists {
                continue;
            }
            if let Some(meta) = self.get_track_by_id(&rt.track_id)? {
                to_insert.push(meta);
                continue;
            }
            let (source, spotify_id, youtube_video_id) = if let Some(vid) = rt
                .track_id
                .strip_prefix("yt:video:")
                .or_else(|| rt.track_id.strip_prefix("ytm:"))
                .or_else(|| rt.track_id.strip_prefix("youtube:"))
            {
                (TrackSource::YouTubeMusic, None, Some(vid.to_string()))
            } else if let Some(sid) = rt
                .track_id
                .strip_prefix("spotify:track:")
                .or_else(|| rt.track_id.strip_prefix("sp:track:"))
                .or_else(|| rt.track_id.strip_prefix("spotify:"))
            {
                (TrackSource::Spotify, Some(sid.to_string()), None)
            } else if rt.track_id.starts_with("subsonic:") || rt.track_id.starts_with("sub:") {
                (TrackSource::Subsonic, None, None)
            } else {
                (TrackSource::YouTubeMusic, None, None)
            };
            let avg_ms = rt
                .listened_ms
                .checked_div(rt.plays)
                .map_or(180_000, |v| v.clamp(30_000, 900_000));
            to_insert.push(Track {
                id: rt.track_id.clone(),
                title: if rt.title.trim().is_empty() {
                    "Unknown Track".to_string()
                } else {
                    rt.title.clone()
                },
                artist: rt.artist.clone(),
                album: rt.album.clone(),
                duration_ms: avg_ms,
                path: None,
                source,
                codec: "STREAM".to_string(),
                sample_rate: 48_000,
                bit_depth: 16,
                bitrate_kbps: 0,
                isrc: None,
                spotify_id,
                youtube_video_id,
                thumbnail_url: rt.thumbnail_url.clone(),
                replay_gain_db: 0,
                liked: false,
            });
        }
        if !to_insert.is_empty() {
            self.upsert_tracks(&to_insert)?;
        }
        Ok(())
    }

    pub fn update_play_history_listened_ms(&self, row_id: i64, listened_ms: u64) -> CoreResult<()> {
        if row_id <= 0 || listened_ms == 0 {
            return Ok(());
        }
        let clamped_ms = i64::try_from(listened_ms).unwrap_or(i64::MAX);
        self.conn.execute(
            "UPDATE play_history SET listened_ms = MAX(listened_ms, ?1) WHERE id = ?2",
            params![clamped_ms, row_id],
        )?;
        Ok(())
    }

    pub fn get_listening_stats(
        &self,
        now_unix_secs: i64,
        tz_offset_secs: i64,
    ) -> CoreResult<ListeningStatsSummary> {
        let tz_offset_secs = tz_offset_secs.clamp(-50_400, 50_400);
        let (total_plays, total_listened_ms): (i64, i64) = self.conn.query_row(
            "SELECT COUNT(*), COALESCE(SUM(listened_ms), 0) FROM play_history",
            [],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?;

        let today = now_unix_secs
            .saturating_add(tz_offset_secs)
            .div_euclid(86_400);
        let mut longest_streak = 0u32;
        let mut current_streak = 0u32;
        {
            let mut stmt = self.conn.prepare(
                "SELECT DISTINCT \
                    CASE WHEN (played_at + ?1) >= 0 THEN (played_at + ?1) / 86400 \
                    ELSE ((played_at + ?1) - 86399) / 86400 END AS day_bucket \
                 FROM play_history ORDER BY day_bucket ASC",
            )?;
            let rows = stmt.query_map([tz_offset_secs], |r| r.get::<_, i64>(0))?;
            let mut run = 0u32;
            let mut prev_day: Option<i64> = None;
            let mut last_valid_day: Option<i64> = None;
            let mut last_valid_run = 0u32;
            for row in rows {
                let d = row?;
                if prev_day.is_some_and(|p| d == p + 1) {
                    run = run.saturating_add(1);
                } else {
                    run = 1;
                }
                if run > longest_streak {
                    longest_streak = run;
                }
                if d <= today {
                    last_valid_day = Some(d);
                    last_valid_run = run;
                }
                prev_day = Some(d);
            }
            if let Some(last) = last_valid_day
                && (last == today || last == today - 1)
            {
                current_streak = last_valid_run;
            }
        }

        let mut artist_counts: HashMap<String, (String, u64)> = HashMap::new();
        {
            let mut stmt = self.conn.prepare(
                "SELECT artist, COUNT(*) AS cnt FROM play_history WHERE artist != '' GROUP BY artist",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?.max(0) as u64))
            })?;
            for row in rows {
                let (raw_artist, cnt) = row?;
                let norm = crate::text::primary_artist_display(&raw_artist);
                if norm.is_empty() {
                    continue;
                }
                let entry = artist_counts
                    .entry(norm.to_lowercase())
                    .or_insert_with(|| (norm, 0));
                entry.1 = entry.1.saturating_add(cnt);
            }
        }
        let mut top_artists: Vec<(String, u64)> = artist_counts.into_values().collect();
        top_artists.sort_by(|a, b| {
            b.1.cmp(&a.1)
                .then_with(|| crate::text::cmp_ascii_icase(&a.0, &b.0))
        });
        top_artists.truncate(10);

        let mut top_track_ids = Vec::with_capacity(10);
        {
            let mut stmt = self.conn.prepare(
                "SELECT track_id, COUNT(*) AS cnt FROM play_history GROUP BY track_id ORDER BY cnt DESC, track_id ASC LIMIT 10",
            )?;
            let rows = stmt.query_map([], |r| {
                Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?.max(0) as u64))
            })?;
            for row in rows {
                top_track_ids.push(row?);
            }
        }

        Ok(ListeningStatsSummary {
            total_plays: total_plays.max(0) as u64,
            total_listened_ms: total_listened_ms.max(0) as u64,
            current_streak_days: current_streak,
            longest_streak_days: longest_streak,
            top_artists,
            top_track_ids,
        })
    }

    pub fn load_streak_celebrated_days(&self) -> u32 {
        self.get_setting::<u32>("streak_celebrated_days")
            .ok()
            .flatten()
            .unwrap_or(0)
    }

    pub fn save_streak_celebrated_days(&self, days: u32) -> CoreResult<()> {
        self.set_setting("streak_celebrated_days", &days)
    }

    fn set_setting<T: serde::Serialize>(&self, key: &str, value: &T) -> CoreResult<()> {
        let json = serde_json::to_string(value)?;
        self.conn.execute(
            "INSERT OR REPLACE INTO app_settings (key, value_json) VALUES (?1, ?2)",
            params![key, json],
        )?;
        Ok(())
    }

    fn get_setting<T: serde::de::DeserializeOwned>(&self, key: &str) -> CoreResult<Option<T>> {
        let raw: Option<String> = self
            .conn
            .query_row(
                "SELECT value_json FROM app_settings WHERE key = ?1",
                [key],
                |row| row.get(0),
            )
            .optional()?;
        match raw {
            Some(txt) => Ok(Some(serde_json::from_str(&txt)?)),
            None => Ok(None),
        }
    }
}

impl Drop for LibraryDb {
    fn drop(&mut self) {
        if self.checkpoint_on_drop {
            let _ = self
                .conn
                .execute_batch("PRAGMA wal_checkpoint(TRUNCATE); PRAGMA optimize;");
        }
    }
}

fn days_from_civil(year: i32, month: u32, day: u32) -> i64 {
    let y = i64::from(year) - i64::from(month <= 2);
    let era = y.div_euclid(400);
    let yoe = (y - era * 400) as u64;
    let m = u64::from(month);
    let d = u64::from(day);
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe as i64 - 719_468
}

fn row_to_track(row: &rusqlite::Row<'_>) -> rusqlite::Result<Track> {
    let file_path: Option<String> = row.get(5)?;
    let source_str: String = row.get(6)?;
    Ok(Track {
        id: row.get(0)?,
        title: row.get(1)?,
        artist: row.get(2)?,
        album: row.get(3)?,
        duration_ms: row.get::<_, i64>(4)?.max(0) as u64,
        path: file_path.map(PathBuf::from),
        source: TrackSource::from_db_str(&source_str),
        codec: row.get(7)?,
        sample_rate: row.get::<_, i64>(8)?.max(0) as u32,
        bit_depth: row.get::<_, i64>(9)?.max(0) as u16,
        bitrate_kbps: row.get::<_, i64>(10)?.max(0) as u32,
        isrc: row.get(11)?,
        spotify_id: row.get(12)?,
        youtube_video_id: row.get(13)?,
        thumbnail_url: row.get(16)?,
        replay_gain_db: row.get(14)?,
        liked: row.get::<_, i64>(15)? != 0,
    })
}

fn normalize_match_token(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for word in raw.split_whitespace() {
        if !out.is_empty() {
            out.push(' ');
        }
        out.push_str(&word.to_lowercase());
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sqlite_wal_persists_tracks_and_native_acrylic_theme() {
        let mut db = LibraryDb::open_in_memory().expect("open memory db");
        let track = Track {
            id: "local:1".to_string(),
            title: "Instant Crush".to_string(),
            artist: "Daft Punk".to_string(),
            album: "Random Access Memories".to_string(),
            duration_ms: 337_000,
            path: Some(PathBuf::from("C:/Music/instant_crush.flac")),
            source: TrackSource::Local,
            codec: "FLAC".to_string(),
            sample_rate: 96_000,
            bit_depth: 24,
            bitrate_kbps: 2800,
            isrc: Some("USQX91300105".to_string()),
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: Some("https://example.com/ram.jpg".to_string()),
            replay_gain_db: 0,
            liked: true,
        };
        assert_eq!(db.upsert_tracks(&[track]).expect("upsert"), 1);
        let found = db.list_tracks("Daft").expect("search");
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].title, "Instant Crush");
        assert_eq!(
            found[0].thumbnail_url.as_deref(),
            Some("https://example.com/ram.jpg")
        );

        let theme = ThemeConfig {
            acrylic_enabled: true,
            acrylic_opacity: 0.80,
            ..ThemeConfig::default()
        };
        db.save_theme(&theme).expect("save theme");
        let loaded = db.load_theme().expect("load theme");
        assert!(loaded.acrylic_enabled);
        assert!((loaded.acrylic_opacity - 0.80).abs() < 1e-4);

        // Verify signed-out cleanup removes account playlists while keeping manual playlists intact
        let manual_pl = Playlist {
            id: "local:pl:manual1".to_string(),
            name: "Manual Mix".to_string(),
            source: TrackSource::Local,
            etag: None,
            track_count: 0,
            description: "User created".to_string(),
            thumbnail_url: None,
        };
        let acct_pl = Playlist {
            id: "ytm:pl:VL12345".to_string(),
            name: "Account Playlist".to_string(),
            source: TrackSource::YouTubeMusic,
            etag: None,
            track_count: 0,
            description: "Synced".to_string(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&manual_pl, &[]).expect("manual pl");
        db.upsert_playlist(&acct_pl, &[]).expect("acct pl");
        assert_eq!(db.list_playlists().expect("list").len(), 2);
        let removed = db.delete_account_synced_playlists().expect("cleanup");
        assert_eq!(removed, 1);
        let after = db.list_playlists().expect("list after");
        assert_eq!(after.len(), 1);
        assert_eq!(after[0].id, "local:pl:manual1");

        assert!(
            db.load_update_settings()
                .expect("default updates")
                .auto_check_on_startup
        );
        db.save_update_settings(&UpdateSettings {
            auto_check_on_startup: false,
        })
        .expect("save updates");
        assert!(
            !db.load_update_settings()
                .expect("loaded updates")
                .auto_check_on_startup
        );
    }

    #[test]
    fn playlists_dsp_and_cloud_to_local_matching_work_end_to_end() {
        let mut db = LibraryDb::open_in_memory().expect("open memory db");
        let local = Track {
            id: "local:daft".to_string(),
            title: "Instant Crush".to_string(),
            artist: "Daft Punk".to_string(),
            album: "Random Access Memories".to_string(),
            duration_ms: 337_000,
            path: Some(PathBuf::from("C:/Music/instant_crush.flac")),
            source: TrackSource::Local,
            codec: "FLAC".to_string(),
            sample_rate: 96_000,
            bit_depth: 24,
            bitrate_kbps: 2800,
            isrc: Some("USQX91300105".to_string()),
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: -2,
            liked: false,
        };
        let cloud = Track {
            id: "spotify:track:2cGxRwrMyEAp8dEbuZaVv6".to_string(),
            title: "Instant Crush".to_string(),
            artist: "Daft Punk".to_string(),
            album: "Random Access Memories".to_string(),
            duration_ms: 337_000,
            path: None,
            source: TrackSource::Spotify,
            codec: "SPOTIFY".to_string(),
            sample_rate: 0,
            bit_depth: 0,
            bitrate_kbps: 0,
            isrc: Some("usqx91300105".to_string()),
            spotify_id: Some("2cGxRwrMyEAp8dEbuZaVv6".to_string()),
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: true,
        };
        db.upsert_tracks(&[local, cloud]).expect("upsert");

        let matched = db.match_cloud_tracks_to_local().expect("match");
        assert_eq!(matched, 1);

        let pl = Playlist {
            id: "spotify:pl:1".to_string(),
            name: "Late Night Hi-Fi".to_string(),
            source: TrackSource::Spotify,
            etag: Some("etag-1".to_string()),
            track_count: 1,
            description: "Synced audiophile favorites".to_string(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&pl, &["spotify:track:2cGxRwrMyEAp8dEbuZaVv6".to_string()])
            .expect("upsert playlist");

        let playlists = db.list_playlists().expect("list playlists");
        assert_eq!(playlists.len(), 1);
        assert_eq!(playlists[0].track_count, 1);

        let pl_tracks = db
            .list_playlist_tracks("spotify:pl:1")
            .expect("list playlist tracks");
        assert_eq!(pl_tracks.len(), 1);
        assert_eq!(pl_tracks[0].codec, "FLAC");
        assert!(pl_tracks[0].path.is_some());

        db.set_track_liked("local:daft", true).expect("set liked");
        let dsp = PlaybackDspSettings::default();
        db.save_playback_dsp(&dsp).expect("save dsp");
        assert_eq!(db.load_playback_dsp().expect("load dsp"), dsp);

        // Verify one-time ephemeral YouTube discovery bloat pruning preserves local, liked, playlist, and recent tracks
        let junk = Track {
            id: "yt:video:junk1111111".to_string(),
            title: "Random Minecraft Parody".to_string(),
            artist: "A Minecraft Music Video".to_string(),
            album: "YouTube Music".to_string(),
            duration_ms: 180_000,
            path: Some(PathBuf::from(
                "C:/Users/Test/AppData/Local/LivelyDesk/Ferric/data/stream_cache/junk1111111_high.webm",
            )),
            source: TrackSource::YouTubeMusic,
            codec: "YT AAC".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("junk1111111".to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let recent_yt = Track {
            id: "yt:video:real2222222".to_string(),
            title: "STAY".to_string(),
            artist: "The Kid LAROI".to_string(),
            album: "F*CK LOVE 3".to_string(),
            duration_ms: 141_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "YT AAC".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("real2222222".to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        db.upsert_tracks(&[junk, recent_yt]).expect("upsert yt");
        let pruned = db
            .prune_ephemeral_discovery_bloat(&["yt:video:real2222222".to_string()])
            .expect("prune");
        assert_eq!(pruned, 1);
        assert_eq!(
            db.prune_ephemeral_discovery_bloat(&[])
                .expect("idempotent second prune"),
            0
        );
        let remaining = db.list_tracks("").expect("list remaining");
        assert!(remaining.iter().any(|t| t.id == "yt:video:real2222222"));
        assert!(!remaining.iter().any(|t| t.id == "yt:video:junk1111111"));
    }

    #[test]
    fn clear_local_folders_deletes_local_tracks_and_preserves_streaming() {
        let mut db = LibraryDb::open_in_memory().expect("open memory db");
        let local = Track {
            id: "local:a".to_string(),
            title: "Local Song".to_string(),
            artist: "Local Artist".to_string(),
            album: "Local Album".to_string(),
            duration_ms: 120_000,
            path: Some(PathBuf::from("C:/Music/a.flac")),
            source: TrackSource::Local,
            codec: "FLAC".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 900,
            isrc: None,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let yt = Track {
            id: "yt:video:abc".to_string(),
            source: TrackSource::YouTubeMusic,
            path: None,
            ..local.clone()
        };
        db.upsert_tracks(&[local, yt]).expect("upsert");
        db.add_music_folder(Path::new("C:/Music"))
            .expect("add folder");
        let removed = db
            .clear_music_folders_and_local_tracks()
            .expect("clear local");
        assert_eq!(removed, 1);
        assert!(db.list_music_folders().expect("folders").is_empty());
        let left = db.list_tracks("").expect("list");
        assert_eq!(left.len(), 1);
        assert_eq!(left[0].id, "yt:video:abc");
    }

    #[test]
    fn account_secrets_roundtrip_and_encrypt_at_rest_on_windows() {
        let db = LibraryDb::open_in_memory().expect("open memory db");
        let mut acct = AccountSettings::default();
        acct.youtube_connected = true;
        acct.youtube_cookie = "SAPISID=secret_cookie_val".to_string();
        acct.youtube_sapisid = "secret_sapisid_val".to_string();
        acct.spotify_web_connected = true;
        acct.spotify_web_access_token = "secret_sp_web_tok".to_string();
        acct.spotify_web_cookie = "secret_sp_dc_cookie_val".to_string();
        acct.subsonic_password = "secret_subsonic_pw".to_string();
        db.save_accounts(&acct).expect("save accounts");
        let raw_json: String = db
            .conn
            .query_row(
                "SELECT value_json FROM app_settings WHERE key = 'accounts'",
                [],
                |row| row.get(0),
            )
            .expect("raw json");
        if cfg!(target_os = "windows") {
            assert!(!raw_json.contains("secret_cookie_val"));
            assert!(!raw_json.contains("secret_sapisid_val"));
            assert!(!raw_json.contains("secret_sp_web_tok"));
            assert!(!raw_json.contains("secret_sp_dc_cookie_val"));
            assert!(!raw_json.contains("secret_subsonic_pw"));
            assert!(raw_json.contains(crate::secrets::DPAPI_PREFIX));
        }
        let loaded = db.load_accounts().expect("load accounts");
        assert_eq!(loaded.youtube_cookie, "SAPISID=secret_cookie_val");
        assert_eq!(loaded.youtube_sapisid, "secret_sapisid_val");
        assert!(loaded.spotify_web_connected);
        assert_eq!(loaded.spotify_web_access_token, "secret_sp_web_tok");
        assert_eq!(loaded.spotify_web_cookie, "secret_sp_dc_cookie_val");
        assert_eq!(loaded.subsonic_password, "secret_subsonic_pw");

        // Legacy shared-slot Spotify Web session migrates cleanly into isolated web fields.
        let mut legacy = AccountSettings::default();
        legacy.spotify_connected = true;
        legacy.spotify_user_name = "Rafly".to_string();
        legacy.spotify_access_token = "legacy_web_tok".to_string();
        legacy.spotify_web_cookie = "legacy_sp_dc".to_string();
        db.save_accounts(&legacy).expect("save legacy");
        let migrated = db.load_accounts().expect("load migrated");
        assert!(!migrated.spotify_connected);
        assert!(migrated.spotify_access_token.is_empty());
        assert!(migrated.spotify_web_connected);
        assert_eq!(migrated.spotify_web_user_name, "Rafly");
        assert_eq!(migrated.spotify_web_access_token, "legacy_web_tok");
        assert_eq!(migrated.spotify_web_cookie, "legacy_sp_dc");
    }

    #[test]
    fn spotify_web_and_premium_playlist_deletions_stay_isolated() {
        let mut db = LibraryDb::open_in_memory().expect("open mem db");
        let pl_web = Playlist {
            id: "spotify:playlist:web1".to_string(),
            name: "Web Mix".to_string(),
            source: TrackSource::Spotify,
            etag: None,
            track_count: 0,
            description: String::new(),
            thumbnail_url: None,
        };
        let pl_prem = Playlist {
            id: "spotify:premium:playlist:prem1".to_string(),
            name: "Premium Mix".to_string(),
            source: TrackSource::Spotify,
            etag: None,
            track_count: 0,
            description: String::new(),
            thumbnail_url: None,
        };
        let pl_yt = Playlist {
            id: "ytm:pl:VL1".to_string(),
            name: "YT Mix".to_string(),
            source: TrackSource::YouTubeMusic,
            etag: None,
            track_count: 0,
            description: String::new(),
            thumbnail_url: None,
        };
        let pl_imported = Playlist {
            id: "spotify:playlist:imported1".to_string(),
            name: "Public Imported".to_string(),
            source: TrackSource::Spotify,
            etag: None,
            track_count: 0,
            description: "Imported via Spotify Public Link".to_string(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&pl_web, &[]).expect("upsert web");
        db.upsert_playlist(&pl_prem, &[]).expect("upsert prem");
        db.upsert_playlist(&pl_yt, &[]).expect("upsert yt");
        db.upsert_playlist(&pl_imported, &[])
            .expect("upsert imported");

        let removed_prem = db
            .delete_spotify_premium_synced_playlists()
            .expect("delete prem");
        assert_eq!(removed_prem, 1);
        let ids_after_prem: Vec<String> = db
            .list_playlists()
            .expect("list")
            .into_iter()
            .map(|p| p.id)
            .collect();
        assert!(ids_after_prem.contains(&pl_web.id));
        assert!(ids_after_prem.contains(&pl_yt.id));
        assert!(ids_after_prem.contains(&pl_imported.id));
        assert!(!ids_after_prem.contains(&pl_prem.id));

        let removed_web = db
            .delete_spotify_web_synced_playlists()
            .expect("delete web");
        assert_eq!(removed_web, 1);
        let ids_after_web: Vec<String> = db
            .list_playlists()
            .expect("list")
            .into_iter()
            .map(|p| p.id)
            .collect();
        assert!(ids_after_web.contains(&pl_yt.id));
        assert!(ids_after_web.contains(&pl_imported.id));
        assert_eq!(ids_after_web.len(), 2);
    }

    #[test]
    fn list_playlists_returns_newest_added_first_and_preserves_created_at_on_update() {
        let mut db = LibraryDb::open_in_memory().expect("db");
        let make = |id: &str, name: &str| Playlist {
            id: id.to_string(),
            name: name.to_string(),
            source: TrackSource::Local,
            etag: None,
            track_count: 0,
            description: String::new(),
            thumbnail_url: None,
        };
        let p_first = make("local:pl:first", "Alpha First");
        db.upsert_playlist(&p_first, &[]).expect("first");
        std::thread::sleep(std::time::Duration::from_millis(5));
        let p_second = make("local:pl:second", "YOASOBI Radio");
        db.upsert_playlist(&p_second, &[]).expect("second");

        // Re-saving older playlist must NOT bump it ahead of the newly added playlist.
        let mut p_first_renamed = p_first.clone();
        p_first_renamed.name = "Alpha Updated".to_string();
        db.upsert_playlist(&p_first_renamed, &[])
            .expect("update first");

        let listed = db.list_playlists().expect("list");
        assert_eq!(listed.len(), 2);
        assert_eq!(listed[0].id, "local:pl:second");
        assert_eq!(listed[1].id, "local:pl:first");
    }

    #[test]
    fn migrate_playlist_id_promotes_local_playlist_to_cloud_account_atomically() {
        let mut db = LibraryDb::open_in_memory().expect("db");
        let t1 = Track {
            id: "sp:track:1".to_string(),
            title: "Song A".to_string(),
            artist: "Artist A".to_string(),
            album: "Album A".to_string(),
            duration_ms: 180_000,
            path: None,
            source: TrackSource::Spotify,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 144,
            isrc: None,
            spotify_id: Some("111AAA".to_string()),
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        db.upsert_tracks(std::slice::from_ref(&t1)).expect("tracks");
        let pl = Playlist {
            id: "local:pl:tmp123".to_string(),
            name: "Late Night".to_string(),
            source: TrackSource::Local,
            etag: None,
            track_count: 1,
            description: "Cloud sync test".to_string(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&pl, &[t1.id.clone(), t1.id.clone()])
            .expect("upsert");
        db.replace_playlist_tracks(&pl.id, std::slice::from_ref(&t1.id))
            .expect("replace");
        let moved = db
            .migrate_playlist_id(
                "local:pl:tmp123",
                "spotify:playlist:abc999",
                TrackSource::Spotify,
            )
            .expect("migrate");
        assert!(moved);
        let all = db.list_playlists().expect("list");
        assert_eq!(all.len(), 1);
        assert_eq!(all[0].id, "spotify:playlist:abc999");
        assert_eq!(all[0].source, TrackSource::Spotify);
        let tracks = db
            .list_playlist_tracks("spotify:playlist:abc999")
            .expect("tracks");
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].id, t1.id);
    }

    #[test]
    fn offline_downloads_and_play_history_streak_work_end_to_end() {
        use crate::models::{OfflineDownloadRecord, qualifies_as_play};

        let dir = std::env::temp_dir().join(format!("ferric_db_m1_test_{}", std::process::id()));
        let db = LibraryDb::open_in_dir(&dir).expect("open_in_dir");

        // Offline downloads CRUD + isolated size accounting
        let dl = OfflineDownloadRecord {
            track_id: "yt:video:abc12345678".to_string(),
            local_path: dir
                .join("offline_downloads")
                .join("abc12345678.opus")
                .to_string_lossy()
                .into_owned(),
            size_bytes: 4_200_000,
            codec: "OPUS".to_string(),
            quality: "high".to_string(),
            downloaded_at: 1_795_000_000,
        };
        db.upsert_offline_download(&dl).expect("upsert dl");
        assert_eq!(
            db.get_offline_download("yt:video:abc12345678")
                .expect("get dl")
                .as_ref()
                .map(|r| r.size_bytes),
            Some(4_200_000)
        );
        assert_eq!(
            db.offline_downloads_total_bytes().expect("total"),
            4_200_000
        );
        assert_eq!(db.list_offline_downloads().expect("list dls").len(), 1);
        db.delete_offline_download("yt:video:abc12345678")
            .expect("delete dl");
        assert_eq!(db.offline_downloads_total_bytes().expect("total after"), 0);

        // Play qualification rules: >= 30s or >= 50% for tracks < 60s
        assert!(!qualifies_as_play(15_000, 180_000));
        assert!(qualifies_as_play(30_000, 180_000));
        assert!(qualifies_as_play(20_000, 35_000));
        assert!(!qualifies_as_play(10_000, 35_000));

        // 3 consecutive UTC days (day 1, day 2 x2 plays, day 3) -> streak 3, total 4 qualified plays
        let day: i64 = 86_400;
        let base_day: i64 = 20_000 * day + 3_600;
        db.record_play_history("t1", "Bruno Mars", base_day, 180_000)
            .expect("d1");
        db.record_play_history("t2", "Bruno Mars", base_day + day, 200_000)
            .expect("d2a");
        db.record_play_history("t3", "Lady Gaga", base_day + day + 500, 150_000)
            .expect("d2b");
        db.record_play_history("t1", "Bruno Mars", base_day + 2 * day, 180_000)
            .expect("d3");

        let stats = db
            .get_listening_stats(base_day + 2 * day + 60, 0)
            .expect("stats");
        assert_eq!(stats.total_plays, 4);
        assert_eq!(stats.total_listened_ms, 710_000);
        assert_eq!(stats.current_streak_days, 3);
        assert_eq!(stats.longest_streak_days, 3);
        assert_eq!(
            stats.top_artists.first().map(|(a, c)| (a.as_str(), *c)),
            Some(("Bruno Mars", 3))
        );

        // AccountSettings stable IDs persist cleanly
        let mut acct = AccountSettings::default();
        acct.spotify_connected = true;
        acct.spotify_user_id = "rafly_spotify_id_01".to_string();
        acct.youtube_connected = true;
        acct.youtube_account_id = "rafly@example.com".to_string();
        db.save_accounts(&acct).expect("save accounts");
        let loaded = db.load_accounts().expect("load accounts");
        assert_eq!(loaded.spotify_user_id, "rafly_spotify_id_01");
        assert_eq!(loaded.youtube_account_id, "rafly@example.com");

        drop(db);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn lyrics_offset_batch_like_and_batched_id_lookup_work() {
        let mut db = LibraryDb::open_in_memory().expect("open mem db");
        let make_track = |id: &str, title: &str, artist: &str| Track {
            id: id.to_string(),
            title: title.to_string(),
            artist: artist.to_string(),
            album: "Test Album".to_string(),
            duration_ms: 120_000,
            path: None,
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
        let t1 = make_track("demo:1", "Alpha", "Artist A");
        let t2 = make_track("demo:2", "Beta", "Artist B");
        db.upsert_tracks(&[t1.clone(), t2.clone()]).expect("upsert");

        db.set_track_lyrics_offset(&t1.id, 45_000)
            .expect("set offset");
        assert_eq!(
            db.get_track_lyrics_offset(&t1.id).expect("get offset"),
            30_000
        );
        db.set_track_lyrics_offset(&t1.id, -450)
            .expect("set neg offset");
        assert_eq!(
            db.get_track_lyrics_offset(&t1.id).expect("get neg offset"),
            -450
        );

        let batch = db
            .list_tracks_by_ids(&[t2.id.clone(), t1.id.clone(), t2.id.clone()])
            .expect("batch lookup");
        assert_eq!(batch.len(), 3);
        assert_eq!(batch[0].id, t2.id);
        assert_eq!(batch[1].id, t1.id);
        assert_eq!(batch[2].id, t2.id);

        db.set_tracks_liked_batch(&[t1.id.clone(), t2.id.clone()], true)
            .expect("batch like");
        assert_eq!(db.list_liked_tracks().expect("liked").len(), 2);
        db.set_tracks_liked_batch(std::slice::from_ref(&t1.id), false)
            .expect("batch unlike");
        let liked = db.list_liked_tracks().expect("liked after");
        assert_eq!(liked.len(), 1);
        assert_eq!(liked[0].id, t2.id);
    }

    #[test]
    fn connect_enabled_defaults_true_and_persists_roundtrip() {
        let db = LibraryDb::open_in_memory().expect("open mem db");
        assert!(db.load_connect_enabled().expect("default connect enabled"));
        db.save_connect_enabled(false)
            .expect("save connect enabled false");
        assert!(!db.load_connect_enabled().expect("load false"));
        db.save_connect_enabled(true)
            .expect("save connect enabled true");
        assert!(db.load_connect_enabled().expect("load true"));
    }

    #[test]
    fn paired_devices_encrypts_pair_key_at_rest_and_roundtrips() {
        let db = LibraryDb::open_in_memory().expect("open mem db");
        let key_hex = "a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90";
        let row = PairedDeviceRow {
            device_id: "phone_test_1".to_string(),
            device_name: "Pixel 9".to_string(),
            device_kind: "phone".to_string(),
            pair_key_hex: key_hex.to_string(),
            trusted_at_utc: 1_750_000_123,
        };
        db.upsert_paired_device(&row).expect("upsert paired");

        let loaded = db.list_paired_devices().expect("list paired");
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].device_id, "phone_test_1");
        assert_eq!(loaded[0].device_name, "Pixel 9");
        assert_eq!(loaded[0].device_kind, "phone");
        assert_eq!(loaded[0].pair_key_hex, key_hex);
        assert_eq!(loaded[0].trusted_at_utc, 1_750_000_123);

        #[cfg(target_os = "windows")]
        {
            let raw_stored: String = db
                .conn
                .query_row(
                    "SELECT pair_key_enc FROM paired_devices WHERE device_id = 'phone_test_1'",
                    [],
                    |r| r.get(0),
                )
                .expect("raw stored");
            assert!(
                raw_stored.starts_with(crate::secrets::DPAPI_PREFIX),
                "Windows DB must store pair_key protected with DPAPI"
            );
            assert!(!raw_stored.contains(key_hex));
        }

        db.remove_paired_device("phone_test_1")
            .expect("remove paired");
        assert!(
            db.list_paired_devices()
                .expect("empty after remove")
                .is_empty()
        );
    }

    #[test]
    fn recent_track_meta_resolves_online_history_without_polluting_tracks_table() {
        let mut db = LibraryDb::open_in_memory().expect("open mem db");
        let online = Track {
            id: "yt:video:rec_only_1".to_string(),
            title: "Online Recent Song".to_string(),
            artist: "YTM Artist".to_string(),
            album: "Single".to_string(),
            duration_ms: 195_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 128,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("rec_only_1".to_string()),
            thumbnail_url: Some("https://img.example.com/recent.jpg".to_string()),
            replay_gain_db: 0,
            liked: false,
        };
        db.upsert_recent_track_meta(&online)
            .expect("upsert recent track meta");

        // All Songs (`tracks` table) must remain untouched.
        assert!(
            db.list_tracks("").expect("list_tracks").is_empty(),
            "online recent metadata must not pollute tracks table"
        );

        let recent = db
            .list_recent_tracks_by_ids(std::slice::from_ref(&online.id))
            .expect("list_recent_tracks_by_ids");
        assert_eq!(recent.len(), 1);
        assert_eq!(recent[0].id, online.id);
        assert_eq!(recent[0].title, "Online Recent Song");

        // Canonical library `tracks` entry takes precedence over `recent_track_meta` if present.
        let mut lib_copy = online.clone();
        lib_copy.liked = true;
        db.upsert_tracks(&[lib_copy]).expect("upsert library track");
        let merged = db
            .list_recent_tracks_by_ids(std::slice::from_ref(&online.id))
            .expect("list_recent_tracks_by_ids merged");
        assert_eq!(merged.len(), 1);
        assert!(merged[0].liked, "canonical tracks row must take precedence");
    }

    #[test]
    fn delete_track_cleans_lyrics_offsets_and_recent_meta_and_subsonic_purge_preserves_other_sources()
     {
        let mut db = LibraryDb::open_in_memory().expect("open mem db");
        let mut sub_track = Track {
            id: "subsonic:deadbeef:1".to_string(),
            title: "Sub Song".to_string(),
            artist: "NAS Artist".to_string(),
            album: "NAS Album".to_string(),
            duration_ms: 180_000,
            path: None,
            source: TrackSource::Subsonic,
            codec: "FLAC".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 1000,
            isrc: Some("USABC2500001".to_string()),
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let local_track = Track {
            id: "local:keep".to_string(),
            title: "Keep Song".to_string(),
            artist: "Local Artist".to_string(),
            album: "Local Album".to_string(),
            duration_ms: 200_000,
            path: Some(PathBuf::from("/tmp/keep.flac")),
            source: TrackSource::Local,
            codec: "FLAC".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 900,
            isrc: Some("USLOCAL00002".to_string()),
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };

        db.upsert_tracks(&[sub_track.clone(), local_track.clone()])
            .expect("upsert");
        db.set_track_lyrics_offset(&local_track.id, 350)
            .expect("offset");
        db.upsert_recent_track_meta(&local_track)
            .expect("recent meta");
        assert!(
            db.find_track_by_isrc("uslocal00002")
                .expect("isrc query")
                .is_some()
        );

        db.delete_track(&local_track.id).expect("delete_track");
        assert_eq!(db.get_track_lyrics_offset(&local_track.id).unwrap(), 0);
        assert!(
            db.list_recent_tracks_by_ids(std::slice::from_ref(&local_track.id))
                .unwrap()
                .is_empty()
        );

        // Re-insert local_track alongside subsonic data and verify delete_subsonic_data isolates cleanly.
        sub_track.id = "subsonic:deadbeef:2".to_string();
        db.upsert_tracks(&[sub_track.clone(), local_track.clone()])
            .expect("reinsert");
        db.set_track_lyrics_offset(&sub_track.id, -200)
            .expect("sub offset");
        db.upsert_recent_track_meta(&sub_track).expect("sub recent");
        let sub_pl = Playlist {
            id: "subsonic:playlist:deadbeef:pl1".to_string(),
            name: "Sub Pl".to_string(),
            source: TrackSource::Subsonic,
            etag: None,
            track_count: 1,
            description: String::new(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&sub_pl, std::slice::from_ref(&sub_track.id))
            .expect("sub pl");

        // Also insert a legacy source='SUBSONIC' playlist/track without the 'subsonic:' prefix.
        let mut legacy_sub = sub_track.clone();
        legacy_sub.id = "legacy:sub1".to_string();
        db.upsert_tracks(std::slice::from_ref(&legacy_sub))
            .expect("legacy sub");
        let legacy_pl = Playlist {
            id: "legacy:subpl".to_string(),
            name: "Legacy Sub Pl".to_string(),
            source: TrackSource::Subsonic,
            etag: None,
            track_count: 1,
            description: String::new(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&legacy_pl, std::slice::from_ref(&legacy_sub.id))
            .expect("legacy pl");

        let sub_hist_row = db
            .record_play_history_row(&sub_track.id, "Sub Artist", 1_700_000_000, 30_000)
            .expect("sub hist")
            .expect("row id");
        db.update_play_history_listened_ms(sub_hist_row, 95_000)
            .expect("update sub hist");
        let local_hist_row = db
            .record_play_history_row(&local_track.id, "Local Artist", 1_700_000_100, 30_000)
            .expect("local hist")
            .expect("local row id");
        db.update_play_history_listened_ms(local_hist_row, 120_000)
            .expect("update local hist");

        assert_eq!(db.search_tracks_bounded("keep song", 10).unwrap().len(), 1);
        assert_eq!(db.search_tracks_bounded("", 2).unwrap().len(), 2);

        let removed = db.delete_subsonic_data().expect("delete_subsonic_data");
        assert_eq!(removed, 3);
        assert_eq!(db.list_tracks("").unwrap().len(), 1);
        assert_eq!(db.list_tracks("").unwrap()[0].id, local_track.id);
        assert!(db.list_playlists().unwrap().is_empty());
        assert_eq!(db.get_track_lyrics_offset(&sub_track.id).unwrap(), 0);
        assert!(
            db.list_recent_tracks_by_ids(std::slice::from_ref(&sub_track.id))
                .unwrap()
                .is_empty()
        );
        let stats = db.get_listening_stats(1_700_000_200, 0).expect("stats");
        assert_eq!(stats.total_plays, 1);
        assert_eq!(stats.total_listened_ms, 120_000);
    }

    #[test]
    fn load_playback_dsp_resets_legacy_replay_gain_once_then_persists() {
        let db = LibraryDb::open_in_memory().expect("open mem db");
        let legacy = PlaybackDspSettings {
            replay_gain: true,
            ..PlaybackDspSettings::default()
        };
        db.save_playback_dsp(&legacy).expect("save legacy dsp");

        // First load after upgrade must reset inherited default-true ReplayGain to false.
        let migrated = db.load_playback_dsp().expect("load migrated dsp");
        assert!(
            !migrated.replay_gain,
            "legacy replay_gain=true must migrate to default OFF once"
        );

        // User explicitly opting back into ReplayGain afterwards must persist cleanly.
        let opt_in = PlaybackDspSettings {
            replay_gain: true,
            ..migrated
        };
        db.save_playback_dsp(&opt_in).expect("save opt-in dsp");
        let reloaded = db.load_playback_dsp().expect("reload opt-in dsp");
        assert!(
            reloaded.replay_gain,
            "explicit user ReplayGain opt-in after migration must persist"
        );
    }

    #[test]
    fn get_track_by_id_falls_back_to_recent_track_meta_while_library_takes_precedence() {
        let mut db = LibraryDb::open_in_memory().expect("open mem db");
        let online = Track {
            id: "yt:video:waveBtest12".to_string(),
            title: "Wave B Track".to_string(),
            artist: "Artist".to_string(),
            album: "Online".to_string(),
            duration_ms: 210_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 160,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("waveBtest12".to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        db.upsert_recent_track_meta(&online)
            .expect("insert recent_track_meta");

        let found_recent = db
            .get_track_by_id(&online.id)
            .expect("query recent fallback")
            .expect("recent meta track must resolve");
        assert_eq!(found_recent.id, online.id);
        assert!(!found_recent.liked);

        let mut canonical = online.clone();
        canonical.liked = true;
        db.upsert_tracks(std::slice::from_ref(&canonical))
            .expect("insert canonical tracks");

        let found_canonical = db
            .get_track_by_id(&online.id)
            .expect("query canonical tracks")
            .expect("canonical track must resolve");
        assert!(
            found_canonical.liked,
            "canonical tracks table must take precedence over recent_track_meta"
        );
    }

    #[test]
    fn play_history_sync_claim_and_backup_round_trip() {
        let mut db = LibraryDb::open_in_memory().expect("open mem db");
        let track = Track {
            id: "yt:video:syncTest1".to_string(),
            title: "Midnight Run".to_string(),
            artist: "Aurora".to_string(),
            album: "Neon".to_string(),
            duration_ms: 200_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 160,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("syncTest1".to_string()),
            thumbnail_url: Some("https://example.com/art.jpg".to_string()),
            replay_gain_db: 0,
            liked: false,
        };
        let ts = 1_765_000_000_i64;
        // Two plays in the exact same second verify no same-second skip on backup/sync.
        assert!(
            db.record_play_history_rich(&track, "desktop:pc1", "guest", ts, 180_000)
                .expect("record 1")
                .is_some()
        );
        assert!(
            db.record_play_history_rich(&track, "desktop:pc1", "guest", ts, 190_000)
                .expect("record 2")
                .is_some()
        );

        // Claim guest history into newly logged-in Spotify account.
        let claimed = db
            .claim_guest_play_history("spotify:user42")
            .expect("claim guest");
        assert_eq!(claimed, 2);
        let remaining_guest = db
            .claim_guest_play_history("ytm:chan99")
            .expect("claim again");
        assert_eq!(remaining_guest, 0);

        // Merge remote events: rejects empty uid, zero ms, and far-future timestamps.
        let remote = vec![
            PlayHistorySyncRecord {
                event_uid: "android:ph1:1".to_string(),
                device_id: "android:ph1".to_string(),
                track_id: track.id.clone(),
                artist: track.artist.clone(),
                played_at: ts + 60,
                listened_ms: 150_000,
                title: track.title.clone(),
                album: track.album.clone(),
                duration_ms: 200_000,
                source: "ytmusic".to_string(),
                thumbnail_url: track.thumbnail_url.clone(),
            },
            PlayHistorySyncRecord {
                event_uid: "".to_string(),
                device_id: "android:ph1".to_string(),
                track_id: track.id.clone(),
                artist: track.artist.clone(),
                played_at: ts + 60,
                listened_ms: 150_000,
                title: track.title.clone(),
                album: track.album.clone(),
                duration_ms: 200_000,
                source: "ytmusic".to_string(),
                thumbnail_url: None,
            },
            PlayHistorySyncRecord {
                event_uid: "android:ph1:future".to_string(),
                device_id: "android:ph1".to_string(),
                track_id: track.id.clone(),
                artist: track.artist.clone(),
                played_at: ts + 200_000,
                listened_ms: 150_000,
                title: track.title.clone(),
                album: track.album.clone(),
                duration_ms: 200_000,
                source: "ytmusic".to_string(),
                thumbnail_url: None,
            },
            PlayHistorySyncRecord {
                event_uid: "android:ph1:zero".to_string(),
                device_id: "android:ph1".to_string(),
                track_id: track.id,
                artist: track.artist,
                played_at: ts + 60,
                listened_ms: 0,
                title: track.title,
                album: track.album,
                duration_ms: 200_000,
                source: "ytmusic".to_string(),
                thumbnail_url: None,
            },
        ];
        assert_eq!(
            db.merge_remote_play_history(&remote, ts + 100)
                .expect("merge remote"),
            1
        );

        // Export and restore into a brand-new DB (simulates device wipe/restore).
        let json = db
            .export_play_history_backup_json("desktop:pc1")
            .expect("export json");
        let mut fresh = LibraryDb::open_in_memory().expect("open fresh db");
        let restored = fresh
            .import_play_history_backup_json(&json, ts + 100)
            .expect("import json");
        assert_eq!(restored, 3);
        // Re-importing the exact same backup must report 0 changes (no duplicate churn).
        let reimport = fresh
            .import_play_history_backup_json(&json, ts + 100)
            .expect("reimport json");
        assert_eq!(reimport, 0);
        let recap = fresh
            .get_annual_recap(2025, ts + 100, 0)
            .expect("recap fresh");
        assert_eq!(recap.total_plays, 3);
        assert_eq!(recap.device_mix.len(), 2);
        // Saving Top Songs playlist on a freshly restored DB must materialize missing tracks.
        fresh
            .ensure_recap_tracks_present(&recap.top_tracks)
            .expect("materialize recap tracks");
        let ids: Vec<String> = recap
            .top_tracks
            .iter()
            .map(|t| t.track_id.clone())
            .collect();
        let pl = Playlist {
            id: "local:recap:2025".to_string(),
            name: "2025 Top Songs".to_string(),
            source: TrackSource::Local,
            etag: None,
            track_count: ids.len(),
            description: "Recap".to_string(),
            thumbnail_url: None,
        };
        fresh.upsert_playlist(&pl, &ids).expect("save recap pl");
        let pl_tracks = fresh
            .list_playlist_tracks("local:recap:2025")
            .expect("list recap pl");
        assert_eq!(pl_tracks.len(), 1);
        assert_eq!(pl_tracks[0].title, "Midnight Run");
        // Oversized backup guard (>64 MB rejected without OOM).
        assert!(
            fresh
                .import_play_history_backup_json(&"x".repeat(64 * 1024 * 1024 + 1), ts + 100)
                .is_err()
        );

        // Guest vault secret idempotence + Guest cloud push/merge zero-churn.
        let guest_sec_1 = fresh
            .get_or_create_guest_sync_secret()
            .expect("guest secret 1");
        let guest_sec_2 = fresh
            .get_or_create_guest_sync_secret()
            .expect("guest secret 2");
        assert_eq!(guest_sec_1, guest_sec_2);
        assert_eq!(guest_sec_1.len(), 64);
        assert!(guest_sec_1.bytes().all(|b| b.is_ascii_hexdigit()));

        let guest_owner = "guest:0123456789abcdef0123456789abcdef";
        let guest_push_rows = fresh
            .list_play_history_for_cloud_push(guest_owner, "desktop:pc1", 0, 0, 10)
            .expect("list guest cloud push");
        assert_eq!(guest_push_rows.len(), 3);
        let guest_dup = fresh
            .merge_cloud_play_history(
                guest_owner,
                &guest_push_rows
                    .iter()
                    .map(|(_, r)| r.clone())
                    .collect::<Vec<_>>(),
                ts + 100,
            )
            .expect("merge guest cloud dup");
        assert_eq!(guest_dup, 0);

        // Cloud push keyset + cloud merge + cursor round-trip (case-insensitive owner key).
        assert_eq!(
            fresh
                .claim_guest_play_history("Spotify:User42")
                .expect("claim guest into spotify"),
            3
        );
        let pushed_rows = fresh
            .list_play_history_for_cloud_push("spotify:user42", "desktop:pc1", 0, 0, 10)
            .expect("list cloud push");
        assert_eq!(pushed_rows.len(), 3);
        let cur = CloudSyncCursor {
            push_played_at: ts + 60,
            push_row_id: pushed_rows.last().map_or(0, |(id, _)| *id),
            pull_played_at: ts + 60,
            pull_uid: "android:ph1:1".to_string(),
            last_sync_unix: ts + 100,
            claimed_guest_key: guest_sec_1.chars().take(16).collect(),
        };
        fresh
            .set_cloud_sync_cursor("SPOTIFY:USER42", &cur)
            .expect("save cloud cursor");
        assert_eq!(fresh.get_cloud_sync_cursor("spotify:user42"), cur);
        let merged_dup = fresh
            .merge_cloud_play_history(
                "spotify:user42",
                &pushed_rows
                    .iter()
                    .map(|(_, r)| r.clone())
                    .collect::<Vec<_>>(),
                ts + 100,
            )
            .expect("merge cloud dup");
        assert_eq!(merged_dup, 0);

        // Merging an older Connect/backup row rewinds push_played_at so cloud sync uploads it.
        let older_remote = vec![PlayHistorySyncRecord {
            event_uid: "android:ph1:older".to_string(),
            device_id: "android:ph1".to_string(),
            track_id: "yt:video:abc".to_string(),
            artist: "The Midnight".to_string(),
            played_at: ts - 500,
            listened_ms: 95_000,
            title: "Midnight Run".to_string(),
            album: "Nocturnal".to_string(),
            duration_ms: 200_000,
            source: "ytmusic".to_string(),
            thumbnail_url: None,
        }];
        assert_eq!(
            fresh
                .merge_remote_play_history(&older_remote, ts + 100)
                .expect("merge older remote"),
            1
        );
        let rewound = fresh.get_cloud_sync_cursor("spotify:user42");
        assert_eq!(rewound.push_played_at, ts - 501);
        assert_eq!(rewound.push_row_id, 0);

        let recent_meta_track = Track {
            id: "yt:video:skipped_early".to_string(),
            title: "La Vie En Rose".to_string(),
            artist: "Elise Azkoul".to_string(),
            album: "Single".to_string(),
            duration_ms: 190_000,
            path: None,
            source: TrackSource::YouTubeMusic,
            codec: "YT OPUS".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 160,
            isrc: None,
            spotify_id: None,
            youtube_video_id: Some("skipped_early".to_string()),
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        fresh
            .upsert_recent_track_meta(&recent_meta_track)
            .expect("upsert recent meta");
        let merged = fresh
            .list_recent_tracks_merged(&["yt:video:skipped_early".to_string()], 20)
            .expect("merged recents");
        assert!(
            merged.len() >= 3,
            "expected session + play_history + recent_track_meta tracks, got {}",
            merged.len()
        );
        assert_eq!(merged[0].id, "yt:video:skipped_early");
        assert!(
            merged.iter().any(|t| t.id == "yt:video:abc"),
            "cloud/remote play_history track must appear in merged recents"
        );

        // Verify cross-device recency ordering beats 60 older local session IDs,
        // backfilled older plays with higher row IDs do not shadow newer plays,
        // demo tracks are filtered before capping, liked unsets propagate to recent_track_meta,
        // and clear_recent_tracks watermark hides pre-clear history without deleting Recap rows.
        let mut session_60 = Vec::with_capacity(61);
        session_60.push("demo:starter_1".to_string());
        for i in 0..60 {
            let tid = format!("yt:video:local{i:02}");
            let mut t = recent_meta_track.clone();
            t.id = tid.clone();
            t.title = format!("Local Track {i}");
            t.liked = true;
            fresh.upsert_recent_track_meta(&t).expect("upsert local");
            session_60.push(tid);
        }
        fresh
            .set_track_liked("yt:video:local00", false)
            .expect("unlike recent meta track");
        let future_remote = vec![PlayHistorySyncRecord {
            event_uid: "android:ph1:future_cross_device".to_string(),
            device_id: "android:ph1".to_string(),
            track_id: "spotify:track:crossdev999".to_string(),
            artist: "Cross Device Artist".to_string(),
            played_at: 2_200_000_000,
            listened_ms: 120_000,
            title: "Played On Phone".to_string(),
            album: "Phone Album".to_string(),
            duration_ms: 210_000,
            source: "spotify".to_string(),
            thumbnail_url: None,
        }];
        assert_eq!(
            fresh
                .merge_remote_play_history(&future_remote, 2_200_000_005)
                .expect("merge future cross-device play"),
            1
        );
        // Backfill an older play for the same track with a higher SQLite row id.
        let older_backfill = vec![PlayHistorySyncRecord {
            event_uid: "android:ph1:older_backfill".to_string(),
            device_id: "android:ph1".to_string(),
            track_id: "spotify:track:crossdev999".to_string(),
            artist: "Cross Device Artist".to_string(),
            played_at: 1_500_000_000,
            listened_ms: 120_000,
            title: "Played On Phone".to_string(),
            album: "Phone Album".to_string(),
            duration_ms: 210_000,
            source: "spotify".to_string(),
            thumbnail_url: None,
        }];
        assert_eq!(
            fresh
                .merge_remote_play_history(&older_backfill, 2_200_000_010)
                .expect("merge older backfill"),
            1
        );

        let cross_merged = fresh
            .list_recent_tracks_merged(&session_60, 60)
            .expect("cross-device merged");
        assert_eq!(cross_merged.len(), 60);
        assert_eq!(
            cross_merged[0].id, "spotify:track:crossdev999",
            "newer cross-device play must outrank 60 older local session entries"
        );
        assert_eq!(
            cross_merged[0].spotify_id.as_deref(),
            Some("crossdev999"),
            "spotify:track: fallback must extract spotify_id"
        );
        assert!(
            !cross_merged.iter().any(|t| t.id.starts_with("demo:")),
            "demo entries must be filtered before capping"
        );
        if let Some(l0) = cross_merged.iter().find(|t| t.id == "yt:video:local00") {
            assert!(
                !l0.liked,
                "unliking a track must clear liked in recent_track_meta"
            );
        }

        fresh
            .clear_recent_tracks(2_200_000_050)
            .expect("clear recents watermark");
        let after_clear = fresh
            .list_recent_tracks_merged(&[], 20)
            .expect("list after clear");
        assert!(
            after_clear.is_empty(),
            "clear_recent_tracks must hide pre-clear plays from Recents"
        );
    }

    #[test]
    fn v3_migration_scrubs_ephemeral_stream_cache_paths_and_preserves_local_files() {
        let dir = std::env::temp_dir().join(format!(
            "ferric_v3_mig_test_{}",
            crate::secrets::csprng_hex(4)
        ));
        let db_path = dir.join("ferric.db");
        {
            let mut db = LibraryDb::open(&db_path).expect("open initial db");
            let sp = Track {
                id: "spotify:2eAvDnpXP5W0cVtiI0PUxV".to_string(),
                title: "Dandelions".to_string(),
                artist: "Ruth B.".to_string(),
                album: "Safe Haven".to_string(),
                duration_ms: 233_720,
                path: Some(PathBuf::from(
                    r"C:\Users\Test\AppData\Local\Ferric\data\stream_cache\rQp1IR8G7ws_best.webm",
                )),
                source: TrackSource::Spotify,
                codec: "OPUS".to_string(),
                sample_rate: 48_000,
                bit_depth: 16,
                bitrate_kbps: 160,
                spotify_id: Some("2eAvDnpXP5W0cVtiI0PUxV".to_string()),
                youtube_video_id: Some("7BKi8vqiIZQ".to_string()),
                isrc: None,
                thumbnail_url: None,
                replay_gain_db: 0,
                liked: true,
            };
            let local = Track {
                id: "local:song1".to_string(),
                title: "My Local FLAC".to_string(),
                artist: "Local Artist".to_string(),
                album: "Local Album".to_string(),
                duration_ms: 180_000,
                path: Some(PathBuf::from(r"D:\Music\local_song.flac")),
                source: TrackSource::Local,
                codec: "FLAC".to_string(),
                sample_rate: 44_100,
                bit_depth: 16,
                bitrate_kbps: 900,
                spotify_id: None,
                youtube_video_id: None,
                isrc: None,
                thumbnail_url: None,
                replay_gain_db: 0,
                liked: false,
            };
            db.upsert_tracks(&[sp, local]).expect("seed tracks");
            // Simulate upgrading from a pre-v3 DB by clearing the v3 marker
            db.conn
                .execute(
                    "DELETE FROM app_settings WHERE key = 'spotify_ytm_match_v3_migrated'",
                    [],
                )
                .expect("reset v3 flag");
        }
        // Re-opening must execute v3 migration cleanly
        let db = LibraryDb::open(&db_path).expect("reopen with v3 migration");
        let sp_after = db
            .get_track_by_id("spotify:2eAvDnpXP5W0cVtiI0PUxV")
            .expect("query sp")
            .expect("sp exists");
        assert_eq!(
            sp_after.path, None,
            "legacy stream_cache file_path on Spotify track must be scrubbed"
        );
        assert_eq!(
            sp_after.youtube_video_id, None,
            "non-offline Spotify youtube_video_id must be reset for clean studio re-match"
        );
        let local_after = db
            .get_track_by_id("local:song1")
            .expect("query local")
            .expect("local exists");
        assert_eq!(
            local_after.path,
            Some(PathBuf::from(r"D:\Music\local_song.flac")),
            "real LOCAL music file_path must never be modified"
        );
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn find_matching_saved_playlist_prevents_duplicates() {
        let mut db = LibraryDb::open_in_memory().expect("open in-memory db");
        let tracks: Vec<Track> = (1..=4)
            .map(|i| Track {
                id: format!("ytm:vid{i}"),
                title: format!("Song {i}"),
                artist: "Billie Eilish".to_string(),
                album: "HIT ME HARD AND SOFT".to_string(),
                duration_ms: 210_000,
                path: None,
                source: TrackSource::YouTubeMusic,
                codec: "OPUS".to_string(),
                sample_rate: 48_000,
                bit_depth: 16,
                bitrate_kbps: 160,
                spotify_id: None,
                youtube_video_id: Some(format!("vid{i}")),
                isrc: None,
                thumbnail_url: None,
                replay_gain_db: 0,
                liked: false,
            })
            .collect();
        let ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        let pl = Playlist {
            id: "local:pl:billie1".to_string(),
            name: "Billie Eilish".to_string(),
            source: TrackSource::Local,
            etag: None,
            track_count: tracks.len(),
            description: "Artist".to_string(),
            thumbnail_url: None,
        };
        db.upsert_tracks(&tracks).expect("seed tracks");
        db.upsert_playlist(&pl, &ids).expect("seed playlist");

        let by_name = db
            .find_matching_saved_playlist("billie eilish", &tracks)
            .expect("query")
            .expect("must detect duplicate by name + tracks");
        assert_eq!(by_name.id, "local:pl:billie1");

        let by_overlap = db
            .find_matching_saved_playlist("Renamed Copy", &tracks)
            .expect("query")
            .expect("must detect duplicate by >=75% track overlap");
        assert_eq!(by_overlap.id, "local:pl:billie1");

        let unrelated = db
            .find_matching_saved_playlist("Totally Different Album", &[])
            .expect("query");
        assert!(unrelated.is_none());

        // Same name + same track count but ZERO overlapping tracks must NOT collide.
        let different_same_name: Vec<Track> = (1..=4)
            .map(|i| Track {
                id: format!("ytm:other{i}"),
                title: format!("Unrelated Track {i}"),
                artist: "Other Artist".to_string(),
                album: "Other Album".to_string(),
                duration_ms: 190_000,
                path: None,
                source: TrackSource::YouTubeMusic,
                codec: "OPUS".to_string(),
                sample_rate: 48_000,
                bit_depth: 16,
                bitrate_kbps: 160,
                spotify_id: None,
                youtube_video_id: Some(format!("other{i}")),
                isrc: None,
                thumbnail_url: None,
                replay_gain_db: 0,
                liked: false,
            })
            .collect();
        let no_collision = db
            .find_matching_saved_playlist("Billie Eilish", &different_same_name)
            .expect("query");
        assert!(
            no_collision.is_none(),
            "zero-overlap playlist with same name and length must not false-collide"
        );

        // Empty track list must never match by name alone.
        assert!(
            db.find_matching_saved_playlist("Billie Eilish", &[])
                .expect("query")
                .is_none(),
            "empty incoming track list must not match purely by name"
        );

        // Same name sharing only 1 out of 4 tracks (e.g. self-titled album vs artist top songs) must NOT collide.
        let mut single_shared = different_same_name;
        single_shared[0] = tracks[0].clone();
        assert!(
            db.find_matching_saved_playlist("Billie Eilish", &single_shared)
                .expect("query")
                .is_none(),
            "same-name collection with only 1/4 overlapping tracks must not false-collide"
        );

        // Migrating a local playlist with "Imported " description to Spotify must sanitize description.
        let imp = Playlist {
            id: "local:pl:imp1".to_string(),
            name: "Sunflower Radio".to_string(),
            source: TrackSource::Local,
            etag: None,
            track_count: 1,
            description: "Imported via Spotify Public Link".to_string(),
            thumbnail_url: None,
        };
        db.upsert_playlist(&imp, &[tracks[0].id.clone()])
            .expect("seed imp");
        assert!(
            db.migrate_playlist_id(
                "local:pl:imp1",
                "spotify:playlist:sun123",
                TrackSource::Spotify
            )
            .expect("migrate")
        );
        let migrated = db
            .list_playlists()
            .expect("list")
            .into_iter()
            .find(|p| p.id == "spotify:playlist:sun123")
            .expect("migrated row");
        assert!(
            !migrated.description.starts_with("Imported "),
            "cloud migration must clear 'Imported ' prefix"
        );

        // Re-opening a YouTube-noisy Recommended Station must match its clean Spotify saved copy.
        let noisy_station: Vec<Track> = (1..=4)
            .map(|i| Track {
                id: format!("yt:video:noisy{i}"),
                title: format!("Song {i} (Official Video)"),
                artist: "Billie Eilish - Topic".to_string(),
                album: "Album".to_string(),
                duration_ms: 200_000,
                path: None,
                source: TrackSource::YouTubeMusic,
                codec: "OPUS".to_string(),
                sample_rate: 48_000,
                bit_depth: 16,
                bitrate_kbps: 160,
                spotify_id: None,
                youtube_video_id: Some(format!("noisy{i}")),
                isrc: None,
                thumbnail_url: None,
                replay_gain_db: 0,
                liked: false,
            })
            .collect();
        let noisy_match = db
            .find_matching_saved_playlist("Billie Eilish", &noisy_station)
            .expect("query")
            .expect("YouTube-noisy station tracks must match clean migrated playlist");
        assert_eq!(noisy_match.id, "local:pl:billie1");
    }

    #[test]
    fn align_synced_playlist_order_heals_reversed_cloud_order_without_displacing_local() {
        let mut db = LibraryDb::open_in_memory().expect("open");
        let mk = |id: &str, name: &str, src: TrackSource| Playlist {
            id: id.to_string(),
            name: name.to_string(),
            source: src,
            etag: Some("e1".to_string()),
            track_count: 0,
            description: String::new(),
            thumbnail_url: None,
        };
        // Simulate old bug where newest Spotify playlist got lower created_at than oldest.
        db.upsert_playlist_with_created_at(
            &mk("spotify:playlist:newest", "Newest", TrackSource::Spotify),
            &[],
            1000,
        )
        .unwrap();
        db.upsert_playlist_with_created_at(
            &mk("spotify:playlist:oldest", "Oldest", TrackSource::Spotify),
            &[],
            1010,
        )
        .unwrap();
        // Local playlist created between the old batch and a brand-new Spotify playlist.
        db.upsert_playlist_with_created_at(
            &mk("local:pl:mid", "Local Mid", TrackSource::Local),
            &[],
            2000,
        )
        .unwrap();
        db.upsert_playlist_with_created_at(
            &mk(
                "spotify:playlist:brandnew",
                "Brand New",
                TrackSource::Spotify,
            ),
            &[],
            3000,
        )
        .unwrap();

        let new_set: HashSet<String> = ["spotify:playlist:brandnew".to_string()]
            .into_iter()
            .collect();
        db.align_synced_playlist_order(
            &[
                "spotify:playlist:brandnew".to_string(),
                "spotify:playlist:newest".to_string(),
                "spotify:playlist:oldest".to_string(),
                "spotify:playlist:newest".to_string(),
            ],
            &new_set,
        )
        .unwrap();

        let ids: Vec<String> = db
            .list_playlists()
            .unwrap()
            .into_iter()
            .map(|p| p.id)
            .collect();
        assert_eq!(
            ids,
            vec![
                "spotify:playlist:brandnew",
                "local:pl:mid",
                "spotify:playlist:newest",
                "spotify:playlist:oldest",
            ]
        );

        // Non-head newly inserted cloud playlist (e.g. behind a pinned playlist) must slot between
        // its cloud neighbors without pulling older cloud rows above an interleaved local playlist.
        db.upsert_playlist_with_created_at(
            &mk(
                "spotify:playlist:pinned_sub",
                "Pinned Sub",
                TrackSource::Spotify,
            ),
            &[],
            5000,
        )
        .unwrap();
        let non_head_new: HashSet<String> = ["spotify:playlist:pinned_sub".to_string()]
            .into_iter()
            .collect();
        db.align_synced_playlist_order(
            &[
                "spotify:playlist:newest".to_string(),
                "spotify:playlist:pinned_sub".to_string(),
                "spotify:playlist:oldest".to_string(),
            ],
            &non_head_new,
        )
        .unwrap();
        let ids2: Vec<String> = db
            .list_playlists()
            .unwrap()
            .into_iter()
            .map(|p| p.id)
            .collect();
        assert_eq!(
            ids2,
            vec![
                "spotify:playlist:brandnew",
                "local:pl:mid",
                "spotify:playlist:newest",
                "spotify:playlist:pinned_sub",
                "spotify:playlist:oldest",
            ]
        );

        // Multiple (>=3) brand-new head playlists with tightly spaced timestamps above existing_max
        // must stay strictly ordered above existing_max without shifting existing/local rows.
        db.upsert_playlist_with_created_at(
            &mk("spotify:playlist:h1", "Head 1", TrackSource::Spotify),
            &[],
            5010,
        )
        .unwrap();
        db.upsert_playlist_with_created_at(
            &mk("spotify:playlist:h2", "Head 2", TrackSource::Spotify),
            &[],
            5001,
        )
        .unwrap();
        db.upsert_playlist_with_created_at(
            &mk("spotify:playlist:h3", "Head 3", TrackSource::Spotify),
            &[],
            5001,
        )
        .unwrap();
        let multi_head_new: HashSet<String> = [
            "spotify:playlist:h1".to_string(),
            "spotify:playlist:h2".to_string(),
            "spotify:playlist:h3".to_string(),
        ]
        .into_iter()
        .collect();
        db.align_synced_playlist_order(
            &[
                "spotify:playlist:h1".to_string(),
                "spotify:playlist:h2".to_string(),
                "spotify:playlist:h3".to_string(),
                "spotify:playlist:brandnew".to_string(),
                "spotify:playlist:newest".to_string(),
                "spotify:playlist:pinned_sub".to_string(),
                "spotify:playlist:oldest".to_string(),
            ],
            &multi_head_new,
        )
        .unwrap();
        let ids3: Vec<String> = db
            .list_playlists()
            .unwrap()
            .into_iter()
            .map(|p| p.id)
            .collect();
        assert_eq!(
            ids3,
            vec![
                "spotify:playlist:h1",
                "spotify:playlist:h2",
                "spotify:playlist:h3",
                "spotify:playlist:brandnew",
                "local:pl:mid",
                "spotify:playlist:newest",
                "spotify:playlist:pinned_sub",
                "spotify:playlist:oldest",
            ]
        );
    }
}
