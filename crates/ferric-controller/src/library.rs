//! Library grouping, local MediaStore/SAF scan ingestion, Playlist CRUD + 2-way cloud sync,
//! `.m3u`/`.csv` import/export, Discord share-link formatting, and Queue editing.

use crate::accounts::{active_spotify_token, active_ytm_session};
use crate::types::{
    AlbumSummary, ArtistSummary, CardKind, CollectionDetailSnapshot, LocalScanEntry,
};
use crate::{ControllerError, ControllerResult, FerricController};
use ferric_core::collections::{
    DetailSortOrder, PlaylistSortOrder, PlaylistSourceFilter, deduplicate_tracks_in_order,
    format_collection_csv, format_collection_tracklist, track_primary_link,
};
use ferric_core::models::{Playlist, Track, TrackSource};
use ferric_core::text::{
    canonical_album_key, canonical_title_key, clean_album_display, cmp_ascii_icase,
    is_single_release, primary_artist_display, split_track_artists,
};
use ferric_providers::spotify_web::{
    SpotifyWebSyncError, add_tracks_to_spotify_playlist, clean_spotify_track_uri,
    create_spotify_playlist, deduplicate_spotify_playlist_tracks,
    remove_tracks_from_spotify_playlist, rename_spotify_playlist, resolve_spotify_track_uris_batch,
    search_spotify_track_uri, set_spotify_track_liked, unfollow_spotify_playlist,
};
use ferric_providers::ytmusic::{
    add_videos_to_ytm_playlist, create_ytm_playlist, deduplicate_ytm_playlist_videos,
    delete_ytm_playlist, is_valid_video_id, remove_video_from_ytm_playlist, rename_ytm_playlist,
    resolve_best_video_id_for_track, set_ytm_track_liked,
};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::Arc;
use std::thread;
use std::time::Instant;

fn hash_prefix_hex(input: &str) -> String {
    let mut hasher = Sha256::new();
    hasher.update(input.as_bytes());
    let digest = hasher.finalize();
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(20);
    for &b in &digest[..10] {
        out.push(char::from(HEX[usize::from(b >> 4)]));
        out.push(char::from(HEX[usize::from(b & 0x0F)]));
    }
    out
}

pub(crate) fn is_local_only_imported_playlist(p: &Playlist) -> bool {
    // Playlists synced from the user's Spotify library carry a real revision `etag`, even if an
    // older build saved an album with `"Imported via Spotify Public Link"` as its description.
    p.description.starts_with("Imported ") && p.etag.as_deref().is_none_or(|e| e.trim().is_empty())
}

fn sort_detail_tracks(tracks: &mut [Track], sort: DetailSortOrder) {
    match sort {
        DetailSortOrder::Original => {}
        DetailSortOrder::Title => {
            tracks.sort_by(|a, b| cmp_ascii_icase(&a.title, &b.title));
        }
        DetailSortOrder::Artist => {
            tracks.sort_by(|a, b| {
                cmp_ascii_icase(&a.artist, &b.artist)
                    .then_with(|| cmp_ascii_icase(&a.title, &b.title))
            });
        }
        DetailSortOrder::Duration => {
            tracks.sort_by_key(|t| t.duration_ms);
        }
    }
}

fn playlist_share_url(pl: &Playlist) -> Option<String> {
    if let Some(pid) = pl
        .id
        .strip_prefix("spotify:playlist:")
        .or_else(|| pl.id.strip_prefix("spotify:premium:playlist:"))
        .filter(|s| !s.is_empty())
    {
        return Some(format!("https://open.spotify.com/playlist/{pid}"));
    }
    if let Some(pid) = pl.id.strip_prefix("ytm:pl:").filter(|s| !s.is_empty()) {
        let clean = pid.strip_prefix("VL").unwrap_or(pid);
        return Some(format!("https://music.youtube.com/playlist?list={clean}"));
    }
    None
}

fn is_safe_playlist_import_path(raw: &str) -> bool {
    let s = raw.trim();
    if s.is_empty()
        || s.bytes().any(|b| b.is_ascii_control())
        || s.starts_with("http://")
        || s.starts_with("https://")
        || s.starts_with("file://")
        || s.starts_with("\\\\")
        || s.contains("..")
    {
        return false;
    }
    s.starts_with("content://") || PathBuf::from(s).is_file()
}

fn parse_csv_row(line: &str) -> Vec<String> {
    let mut fields = Vec::new();
    let mut cur = String::new();
    let mut in_quotes = false;
    let mut chars = line.chars().peekable();
    while let Some(c) = chars.next() {
        if in_quotes {
            if c == '"' {
                if chars.peek() == Some(&'"') {
                    chars.next();
                    cur.push('"');
                } else {
                    in_quotes = false;
                }
            } else {
                cur.push(c);
            }
        } else if c == '"' {
            in_quotes = true;
        } else if c == ',' {
            fields.push(std::mem::take(&mut cur));
        } else {
            cur.push(c);
        }
    }
    fields.push(cur);
    fields
}

impl FerricController {
    /// Persist local audio entries discovered via Android `MediaStore` or SAF `DocumentFile`.
    pub fn scan_local_entries(&self, entries: Vec<LocalScanEntry>) -> ControllerResult<usize> {
        if entries.is_empty() {
            return Ok(0);
        }
        let mut tracks = Vec::with_capacity(entries.len());
        for e in entries {
            let uri = e.uri.trim();
            if uri.is_empty() || uri.bytes().any(|b| b.is_ascii_control()) {
                continue;
            }
            let title = if e.title.trim().is_empty() {
                "Untitled Track".to_string()
            } else {
                e.title.trim().to_string()
            };
            let artist = if e.artist.trim().is_empty() {
                "Unknown Artist".to_string()
            } else {
                e.artist.trim().to_string()
            };
            let album = if e.album.trim().is_empty() {
                "Local Music".to_string()
            } else {
                e.album.trim().to_string()
            };
            let codec = if e.codec.trim().is_empty() {
                "AUDIO".to_string()
            } else {
                e.codec.trim().to_ascii_uppercase()
            };
            tracks.push(Track {
                id: format!("local:{}", hash_prefix_hex(uri)),
                title,
                artist,
                album,
                duration_ms: e.duration_ms,
                path: Some(PathBuf::from(uri)),
                source: TrackSource::Local,
                codec,
                sample_rate: if e.sample_rate > 0 {
                    e.sample_rate
                } else {
                    44_100
                },
                bit_depth: if e.bit_depth > 0 { e.bit_depth } else { 16 },
                bitrate_kbps: e.bitrate_kbps,
                isrc: None,
                spotify_id: None,
                youtube_video_id: None,
                thumbnail_url: None,
                replay_gain_db: 0,
                liked: false,
            });
        }
        if tracks.is_empty() {
            return Ok(0);
        }
        let count = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let _ = st.db.delete_demo_tracks();
            let inserted = st.db.upsert_tracks(&tracks)?;
            let _ = st.db.match_cloud_tracks_to_local();
            inserted
        };
        self.sink.on_library_changed();
        self.sink
            .on_toast(format!("Scanned {count} local audio tracks"));
        Ok(count)
    }

    pub fn list_liked_songs(&self) -> ControllerResult<Vec<Track>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st.db.list_liked_tracks()?)
    }

    pub fn list_local_songs(&self) -> ControllerResult<Vec<Track>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st.db.list_local_tracks()?)
    }

    pub fn list_recent_songs(&self) -> ControllerResult<Vec<Track>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let rows = st
            .db
            .list_recent_tracks_merged(&st.session.recent_track_ids, 60)?;
        Ok(rows)
    }

    pub fn list_albums(&self) -> ControllerResult<Vec<AlbumSummary>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let all = st.db.list_tracks("")?;
        let mut map: HashMap<(String, String), (AlbumSummary, HashSet<String>)> = HashMap::new();
        for t in all {
            if is_single_release(&t.album, &t.title) {
                continue;
            }
            let album_key = canonical_album_key(&t.album);
            let album_display = clean_album_display(&t.album);
            if album_key.is_empty() || album_display.is_empty() {
                continue;
            }
            let artist = {
                let a = primary_artist_display(&t.artist);
                if a.is_empty() {
                    "Unknown Artist".to_string()
                } else {
                    a
                }
            };
            let key = (album_key, artist.to_lowercase());
            let (entry, seen_tracks) = map.entry(key).or_insert_with(|| {
                (
                    AlbumSummary {
                        name: album_display.clone(),
                        artist,
                        track_count: 0,
                        thumbnail_url: None,
                    },
                    HashSet::new(),
                )
            });
            if album_display.len() < entry.name.len() {
                entry.name = album_display;
            }
            let tk = canonical_title_key(&t.title);
            let dedup_key = if tk.is_empty() { t.id.clone() } else { tk };
            if seen_tracks.insert(dedup_key) {
                entry.track_count += 1;
            }
            if entry.thumbnail_url.is_none() && t.thumbnail_url.is_some() {
                entry.thumbnail_url = t.thumbnail_url;
            }
        }
        let multi_count = map.values().filter(|(s, _)| s.track_count >= 2).count();
        let mut list: Vec<AlbumSummary> = map
            .into_values()
            .map(|(s, _)| s)
            .filter(|s| multi_count < 3 || s.track_count >= 2)
            .collect();
        list.sort_by(|a, b| {
            b.track_count
                .cmp(&a.track_count)
                .then_with(|| cmp_ascii_icase(&a.name, &b.name))
        });
        Ok(list)
    }

    pub fn list_artists(&self) -> ControllerResult<Vec<ArtistSummary>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let all = st.db.list_tracks("")?;
        let mut map: HashMap<String, (ArtistSummary, HashSet<String>, HashSet<String>)> =
            HashMap::new();
        for t in all {
            let mut artists = split_track_artists(&t.artist);
            if artists.is_empty() {
                artists.push("Unknown Artist".to_string());
            }
            let tk = canonical_title_key(&t.title);
            let track_key = if tk.is_empty() { t.id.clone() } else { tk };
            let studio_album_key = if is_single_release(&t.album, &t.title) {
                None
            } else {
                let ak = canonical_album_key(&t.album);
                (!ak.is_empty()).then_some(ak)
            };
            for artist in artists {
                let key = artist.to_lowercase();
                let (summary, seen_tracks, albums) = map.entry(key).or_insert_with(|| {
                    (
                        ArtistSummary {
                            name: artist,
                            track_count: 0,
                            album_count: 0,
                            thumbnail_url: None,
                        },
                        HashSet::new(),
                        HashSet::new(),
                    )
                });
                if seen_tracks.insert(track_key.clone()) {
                    summary.track_count += 1;
                }
                if let Some(ref ak) = studio_album_key {
                    albums.insert(ak.clone());
                    summary.album_count = albums.len();
                }
                if summary.thumbnail_url.is_none() && t.thumbnail_url.is_some() {
                    summary.thumbnail_url = t.thumbnail_url.clone();
                }
            }
        }
        let mut list: Vec<ArtistSummary> = map.into_values().map(|(s, _, _)| s).collect();
        list.sort_by(|a, b| {
            b.track_count
                .cmp(&a.track_count)
                .then_with(|| cmp_ascii_icase(&a.name, &b.name))
        });
        Ok(list)
    }

    pub fn list_playlists_filtered(
        &self,
        source: PlaylistSourceFilter,
        sort: PlaylistSortOrder,
    ) -> ControllerResult<Vec<Playlist>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let mut list: Vec<Playlist> = st
            .db
            .list_playlists()?
            .into_iter()
            .filter(|p| source.matches_playlist(p))
            .collect();
        sort.apply(&mut list);
        Ok(list)
    }

    pub fn get_playlist_detail(
        &self,
        playlist_id: &str,
        sort: DetailSortOrder,
    ) -> ControllerResult<CollectionDetailSnapshot> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let playlists = st.db.list_playlists()?;
        let Some(pl) = playlists.into_iter().find(|p| p.id == playlist_id) else {
            return Err(ControllerError::State(format!(
                "playlist not found: {playlist_id}"
            )));
        };
        let mut tracks = st.db.list_playlist_tracks(&pl.id)?;
        sort_detail_tracks(&mut tracks, sort);
        let thumb = pl
            .thumbnail_url
            .clone()
            .or_else(|| tracks.iter().find_map(|t| t.thumbnail_url.clone()));
        let share_url = playlist_share_url(&pl);
        let can_sync = pl.source == TrackSource::Local
            && (active_spotify_token(&st.accounts).is_some() || st.accounts.youtube_connected);
        Ok(CollectionDetailSnapshot {
            id: pl.id,
            title: pl.name,
            subtitle: format!("{} · {} songs", pl.source.as_badge(), tracks.len()),
            description: pl.description,
            kind: CardKind::Playlist,
            source: pl.source,
            thumbnail_url: thumb,
            share_url,
            can_sync_to_account: can_sync,
            is_editable_playlist: true,
            tracks,
        })
    }

    pub fn get_album_detail(
        &self,
        album_name: &str,
        artist_name: &str,
        sort: DetailSortOrder,
    ) -> ControllerResult<CollectionDetailSnapshot> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let artist_opt = {
            let trimmed = artist_name.trim();
            if trimmed.is_empty() {
                None
            } else {
                Some(trimmed)
            }
        };
        let mut tracks = st.db.list_album_tracks(album_name.trim(), artist_opt)?;
        sort_detail_tracks(&mut tracks, sort);
        let thumb = tracks.iter().find_map(|t| t.thumbnail_url.clone());
        let source = tracks.first().map_or(TrackSource::Local, |t| t.source);
        Ok(CollectionDetailSnapshot {
            id: format!(
                "album:{}",
                hash_prefix_hex(&format!("{album_name}|{artist_name}"))
            ),
            title: album_name.trim().to_string(),
            subtitle: format!("{} · {} songs", artist_name.trim(), tracks.len()),
            description: String::new(),
            kind: CardKind::Album,
            source,
            thumbnail_url: thumb,
            share_url: None,
            can_sync_to_account: false,
            is_editable_playlist: false,
            tracks,
        })
    }

    pub fn get_artist_detail(
        &self,
        artist_name: &str,
        sort: DetailSortOrder,
    ) -> ControllerResult<CollectionDetailSnapshot> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let target = artist_name.trim();
        let mut tracks = st.db.list_artist_tracks(target)?;
        sort_detail_tracks(&mut tracks, sort);
        let thumb = tracks.iter().find_map(|t| t.thumbnail_url.clone());
        let source = tracks.first().map_or(TrackSource::Local, |t| t.source);
        Ok(CollectionDetailSnapshot {
            id: format!("artist:{}", hash_prefix_hex(target)),
            title: target.to_string(),
            subtitle: format!("Artist · {} songs in library", tracks.len()),
            description: String::new(),
            kind: CardKind::Artist,
            source,
            thumbnail_url: thumb,
            share_url: None,
            can_sync_to_account: false,
            is_editable_playlist: false,
            tracks,
        })
    }

    pub fn get_liked_detail(
        &self,
        sort: DetailSortOrder,
    ) -> ControllerResult<CollectionDetailSnapshot> {
        let mut tracks = self.list_liked_songs()?;
        sort_detail_tracks(&mut tracks, sort);
        let thumb = tracks.iter().find_map(|t| t.thumbnail_url.clone());
        Ok(CollectionDetailSnapshot {
            id: "liked:songs".to_string(),
            title: "Liked Songs".to_string(),
            subtitle: format!("{} songs", tracks.len()),
            description: "Your liked tracks across local and synced accounts".to_string(),
            kind: CardKind::Playlist,
            source: TrackSource::Local,
            thumbnail_url: thumb,
            share_url: None,
            can_sync_to_account: false,
            is_editable_playlist: false,
            tracks,
        })
    }

    /// Create a local playlist (optionally populated with `track_ids`).
    pub fn create_playlist(
        &self,
        name: String,
        description: String,
        track_ids: Vec<String>,
    ) -> ControllerResult<Playlist> {
        let clean_name = name.trim().to_string();
        if clean_name.is_empty() {
            return Err(ControllerError::State(
                "Playlist name cannot be empty".to_string(),
            ));
        }
        let id = format!("local:pl:{:016x}", fastrand::u64(..));
        let pl = Playlist {
            id,
            name: clean_name,
            source: TrackSource::Local,
            etag: None,
            track_count: track_ids.len(),
            description: description.trim().to_string(),
            thumbnail_url: None,
        };
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_playlist(&pl, &track_ids)?;
        }
        self.sink.on_library_changed();
        Ok(pl)
    }

    /// Save any collection (Artist, Album, YTM Playlist, Radio Station, etc.) into the user's
    /// local library as a new editable playlist, upserting remote tracks first so playback and
    /// metadata stay complete offline/online.
    pub fn save_tracks_as_playlist(
        &self,
        name: String,
        description: String,
        thumbnail_url: Option<String>,
        tracks: Vec<Track>,
    ) -> ControllerResult<Playlist> {
        let clean_name = name.trim().to_string();
        if clean_name.is_empty() {
            return Err(ControllerError::State(
                "Playlist name cannot be empty".to_string(),
            ));
        }
        if tracks.is_empty() {
            return Err(ControllerError::State(
                "No tracks available to save".to_string(),
            ));
        }
        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(existing) = st.db.find_matching_saved_playlist(&clean_name, &tracks)? {
            return Ok(existing);
        }
        let id = format!("local:pl:{:016x}", fastrand::u64(..));
        let track_ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        let resolved_thumb = thumbnail_url
            .filter(|u| !u.trim().is_empty())
            .or_else(|| tracks.iter().find_map(|t| t.thumbnail_url.clone()));
        let clean_desc = if description.trim().starts_with("Imported ") {
            String::new()
        } else {
            description.trim().to_string()
        };
        let pl = Playlist {
            id,
            name: clean_name,
            source: TrackSource::Local,
            etag: None,
            track_count: track_ids.len(),
            description: clean_desc,
            thumbnail_url: resolved_thumb,
        };
        st.db.upsert_tracks(&tracks)?;
        st.db.upsert_playlist(&pl, &track_ids)?;
        let _ = st.db.match_cloud_tracks_to_local();
        drop(st);
        self.sink.on_library_changed();
        Ok(pl)
    }

    /// Find an already-saved user playlist matching `(name, tracks)` across the full unfiltered DB.
    pub fn find_matching_saved_playlist(
        &self,
        name: &str,
        tracks: &[Track],
    ) -> ControllerResult<Option<Playlist>> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        Ok(st.db.find_matching_saved_playlist(name, tracks)?)
    }

    /// Rename a playlist locally and mirror to Spotify / YouTube Music if synced.
    pub fn rename_playlist(
        self: &Arc<Self>,
        playlist_id: String,
        new_name: String,
    ) -> ControllerResult<()> {
        let clean_name = new_name.trim().to_string();
        if clean_name.is_empty() {
            return Err(ControllerError::State(
                "Playlist name cannot be empty".to_string(),
            ));
        }
        let (sp_tok, ytm_sess, is_imported) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let imported = st
                .db
                .list_playlists()
                .ok()
                .and_then(|pls| pls.into_iter().find(|p| p.id == playlist_id))
                .is_some_and(|p| is_local_only_imported_playlist(&p));
            st.db.rename_playlist(&playlist_id, &clean_name)?;
            (
                active_spotify_token(&st.accounts),
                active_ytm_session(&st.accounts),
                imported,
            )
        };
        self.sink.on_library_changed();

        if playlist_id.starts_with("spotify:")
            && !is_imported
            && let Some(tok) = sp_tok
        {
            let this = Arc::clone(self);
            let pid = playlist_id;
            let _ = thread::Builder::new()
                .name("ferric-sp-rename".to_string())
                .spawn(
                    move || match rename_spotify_playlist(&tok, &pid, &clean_name) {
                        Ok(()) => {}
                        Err(SpotifyWebSyncError::AuthExpired) => {
                            this.sink.on_spotify_auth_expired();
                        }
                        Err(SpotifyWebSyncError::FallbackToRest(msg)) => {
                            this.sink.on_toast(format!(
                                "Renamed locally; Spotify rename pending: {msg}"
                            ));
                        }
                    },
                );
        } else if playlist_id.starts_with("ytm:pl:") && !is_imported && ytm_sess.is_signed_in() {
            let pid = playlist_id;
            let _ = thread::Builder::new()
                .name("ferric-ytm-rename".to_string())
                .spawn(move || {
                    let _ = rename_ytm_playlist(&ytm_sess, &pid, &clean_name);
                });
        }
        Ok(())
    }

    /// Delete a playlist locally and unfollow/delete on Spotify or YouTube Music if synced.
    pub fn delete_playlist(self: &Arc<Self>, playlist_id: String) -> ControllerResult<()> {
        let (sp_tok, sp_connected, expected_auth_gen, ytm_sess, is_imported) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let imported = st
                .db
                .list_playlists()
                .ok()
                .and_then(|pls| pls.into_iter().find(|p| p.id == playlist_id))
                .is_some_and(|p| is_local_only_imported_playlist(&p));
            st.db.delete_playlist(&playlist_id)?;
            if playlist_id.starts_with("spotify:") && !imported {
                st.recently_deleted_spotify_pl_ids
                    .insert(playlist_id.clone(), Instant::now());
            }
            (
                active_spotify_token(&st.accounts),
                st.accounts.spotify_web_connected || st.accounts.spotify_connected,
                st.spotify_auth_gen,
                active_ytm_session(&st.accounts),
                imported,
            )
        };
        self.sink.on_library_changed();

        if playlist_id.starts_with("spotify:") && !is_imported {
            if let Some(tok) = sp_tok {
                let this = Arc::clone(self);
                let pid = playlist_id;
                let _ = thread::Builder::new()
                    .name("ferric-sp-del".to_string())
                    .spawn(move || match unfollow_spotify_playlist(&tok, &pid) {
                        Ok(()) => {
                            let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                            if st.spotify_auth_gen == expected_auth_gen {
                                st.pending_spotify_retry_counts.remove(&pid);
                            }
                        }
                        Err(SpotifyWebSyncError::AuthExpired) => {
                            let (same_gen, queued) = {
                                let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                if st.spotify_auth_gen != expected_auth_gen {
                                    (false, false)
                                } else {
                                    let retries = st
                                        .pending_spotify_retry_counts
                                        .entry(pid.clone())
                                        .or_insert(0);
                                    if *retries < 1 {
                                        *retries += 1;
                                        if !st.pending_spotify_unfollow_ids.contains(&pid) {
                                            st.pending_spotify_unfollow_ids.push(pid);
                                        }
                                        (true, true)
                                    } else {
                                        (true, false)
                                    }
                                }
                            };
                            if same_gen {
                                this.sink.on_spotify_auth_expired();
                                if queued {
                                    this.sink.on_toast(
                                        "Spotify session refreshing; removing playlist from Spotify..."
                                            .to_string(),
                                    );
                                }
                            }
                        }
                        Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                            this.sink.on_toast(format!(
                                "Deleted locally (Spotify delete failed: {err})"
                            ));
                        }
                    });
            } else if sp_connected {
                {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    if !st.pending_spotify_unfollow_ids.contains(&playlist_id) {
                        st.pending_spotify_unfollow_ids.push(playlist_id);
                    }
                }
                self.sink.on_spotify_auth_expired();
                self.sink.on_toast(
                    "Spotify session refreshing; removing playlist from Spotify...".to_string(),
                );
            }
        } else if playlist_id.starts_with("ytm:pl:") && !is_imported && ytm_sess.is_signed_in() {
            let pid = playlist_id;
            let _ = thread::Builder::new()
                .name("ferric-ytm-del".to_string())
                .spawn(move || {
                    let _ = delete_ytm_playlist(&ytm_sess, &pid);
                });
        }
        Ok(())
    }

    /// Add a track to a playlist locally (upserting track first if needed) and sync to cloud if linked.
    pub fn add_track_to_playlist(
        self: &Arc<Self>,
        playlist_id: String,
        track: Track,
    ) -> ControllerResult<()> {
        let (sp_tok, ytm_sess, is_imported) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let imported = st
                .db
                .list_playlists()
                .ok()
                .and_then(|pls| pls.into_iter().find(|p| p.id == playlist_id))
                .is_some_and(|p| is_local_only_imported_playlist(&p));
            st.db.upsert_tracks(std::slice::from_ref(&track))?;
            st.db.add_track_to_playlist(&playlist_id, &track.id)?;
            (
                active_spotify_token(&st.accounts),
                active_ytm_session(&st.accounts),
                imported,
            )
        };
        self.sink.on_library_changed();

        if playlist_id.starts_with("spotify:")
            && !is_imported
            && let Some(tok) = sp_tok
        {
            let this = Arc::clone(self);
            let pid = playlist_id;
            let _ = thread::Builder::new()
                .name("ferric-sp-add".to_string())
                .spawn(move || {
                    let uri = if let Some(sid) = track.spotify_id.clone() {
                        Some(sid)
                    } else {
                        match search_spotify_track_uri(&tok, &track.title, &track.artist) {
                            Ok(found) => found,
                            Err(SpotifyWebSyncError::AuthExpired) => {
                                this.sink.on_spotify_auth_expired();
                                return;
                            }
                            Err(_) => None,
                        }
                    };
                    if let Some(u) = uri
                        && let Err(SpotifyWebSyncError::AuthExpired) =
                            add_tracks_to_spotify_playlist(&tok, &pid, &[u])
                    {
                        this.sink.on_spotify_auth_expired();
                    }
                });
        } else if playlist_id.starts_with("ytm:pl:") && !is_imported && ytm_sess.is_signed_in() {
            let pid = playlist_id;
            let _ = thread::Builder::new()
                .name("ferric-ytm-add".to_string())
                .spawn(move || {
                    let vid = track.youtube_video_id.clone().or_else(|| {
                        resolve_best_video_id_for_track(&ytm_sess, &track.artist, &track.title)
                            .ok()
                            .flatten()
                    });
                    if let Some(v) = vid {
                        let _ = add_videos_to_ytm_playlist(&ytm_sess, &pid, &[v]);
                    }
                });
        }
        Ok(())
    }

    /// Remove a track from a playlist locally and mirror to Spotify / YouTube Music if synced.
    pub fn remove_track_from_playlist(
        self: &Arc<Self>,
        playlist_id: String,
        track_id: String,
    ) -> ControllerResult<()> {
        let (track_opt, sp_tok, ytm_sess, is_imported) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let imported = st
                .db
                .list_playlists()
                .ok()
                .and_then(|pls| pls.into_iter().find(|p| p.id == playlist_id))
                .is_some_and(|p| is_local_only_imported_playlist(&p));
            let track = st
                .db
                .list_playlist_tracks(&playlist_id)
                .ok()
                .and_then(|list| list.into_iter().find(|t| t.id == track_id));
            st.db.remove_track_from_playlist(&playlist_id, &track_id)?;
            (
                track,
                active_spotify_token(&st.accounts),
                active_ytm_session(&st.accounts),
                imported,
            )
        };
        self.sink.on_library_changed();

        if let Some(track) = track_opt {
            if playlist_id.starts_with("spotify:")
                && !is_imported
                && let (Some(tok), Some(sp_id)) = (sp_tok, track.spotify_id)
            {
                let this = Arc::clone(self);
                let pid = playlist_id;
                let _ = thread::Builder::new()
                    .name("ferric-sp-rem".to_string())
                    .spawn(move || {
                        if let Err(SpotifyWebSyncError::AuthExpired) =
                            remove_tracks_from_spotify_playlist(&tok, &pid, &[sp_id])
                        {
                            this.sink.on_spotify_auth_expired();
                        }
                    });
            } else if playlist_id.starts_with("ytm:pl:")
                && !is_imported
                && ytm_sess.is_signed_in()
                && let Some(vid) = track.youtube_video_id
            {
                let pid = playlist_id;
                let _ = thread::Builder::new()
                    .name("ferric-ytm-rem".to_string())
                    .spawn(move || {
                        let _ = remove_video_from_ytm_playlist(&ytm_sess, &pid, &vid);
                    });
            }
        }
        Ok(())
    }

    /// Deduplicate tracks inside a playlist in-place (`O(N)`) and mirror changes to Spotify/YTM if synced.
    pub fn deduplicate_playlist(self: &Arc<Self>, playlist_id: String) -> ControllerResult<usize> {
        let (removed, orig_tracks, kept_tracks, sp_tok, ytm_sess, is_imported) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let imported = st
                .db
                .list_playlists()
                .ok()
                .and_then(|pls| pls.into_iter().find(|p| p.id == playlist_id))
                .is_some_and(|p| is_local_only_imported_playlist(&p));
            let tracks = st.db.list_playlist_tracks(&playlist_id)?;
            let (deduped, removed) = deduplicate_tracks_in_order(&tracks);
            if removed > 0 {
                let ids: Vec<String> = deduped.iter().map(|t| t.id.clone()).collect();
                st.db.replace_playlist_tracks(&playlist_id, &ids)?;
            }
            (
                removed,
                tracks,
                deduped,
                active_spotify_token(&st.accounts),
                active_ytm_session(&st.accounts),
                imported,
            )
        };
        if removed > 0 {
            self.sink.on_library_changed();
            self.sink
                .on_toast(format!("Removed {removed} duplicate tracks"));
            if playlist_id.starts_with("spotify:")
                && !is_imported
                && let Some(tok) = sp_tok
            {
                let kept_len = kept_tracks.len();
                let orig_uris: Vec<String> = orig_tracks
                    .into_iter()
                    .filter_map(|t| t.spotify_id.as_deref().and_then(clean_spotify_track_uri))
                    .collect();
                let kept_uris: Vec<String> = kept_tracks
                    .into_iter()
                    .filter_map(|t| t.spotify_id.as_deref().and_then(clean_spotify_track_uri))
                    .collect();
                if !kept_uris.is_empty() && kept_uris.len() == kept_len {
                    let this = Arc::clone(self);
                    let pid = playlist_id;
                    let _ = thread::Builder::new()
                        .name("ferric-sp-dedup".to_string())
                        .spawn(move || {
                            match deduplicate_spotify_playlist_tracks(
                                &tok, &pid, &orig_uris, &kept_uris,
                            ) {
                                Ok(()) => {}
                                Err(SpotifyWebSyncError::AuthExpired) => {
                                    this.sink.on_spotify_auth_expired();
                                }
                                Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                                    this.sink.on_toast(format!(
                                        "Spotify playlist dedup sync failed: {err}"
                                    ));
                                }
                            }
                        });
                }
            } else if playlist_id.starts_with("ytm:pl:") && !is_imported && ytm_sess.is_signed_in()
            {
                let orig_vids: Vec<String> = orig_tracks
                    .into_iter()
                    .filter_map(|t| {
                        t.youtube_video_id
                            .map(|v| v.trim().to_string())
                            .filter(|v| is_valid_video_id(v))
                    })
                    .collect();
                let kept_vids: Vec<String> = kept_tracks
                    .into_iter()
                    .filter_map(|t| {
                        t.youtube_video_id
                            .map(|v| v.trim().to_string())
                            .filter(|v| is_valid_video_id(v))
                    })
                    .collect();
                if !orig_vids.is_empty() {
                    let this = Arc::clone(self);
                    let pid = playlist_id;
                    let _ = thread::Builder::new()
                        .name("ferric-ytm-dedup".to_string())
                        .spawn(move || {
                            if let Err(err) = deduplicate_ytm_playlist_videos(
                                &ytm_sess, &pid, &orig_vids, &kept_vids,
                            ) {
                                this.sink.on_toast(format!(
                                    "YouTube Music playlist dedup sync failed: {err}"
                                ));
                            }
                        });
                }
            }
        } else {
            self.sink.on_toast("No duplicates found".to_string());
        }
        Ok(removed)
    }

    /// Push a local playlist up to the user's connected Spotify or YouTube Music account (`Sync to Account`).
    pub fn push_local_playlist_to_cloud(
        self: &Arc<Self>,
        playlist_id: String,
    ) -> ControllerResult<()> {
        {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if !st.db.list_playlists()?.iter().any(|p| p.id == playlist_id) {
                return Err(ControllerError::State(format!(
                    "playlist not found: {playlist_id}"
                )));
            }
            if active_spotify_token(&st.accounts).is_none()
                && !active_ytm_session(&st.accounts).is_signed_in()
            {
                return Err(ControllerError::State(
                    "Sign in to Spotify or YouTube Music first".to_string(),
                ));
            }
        }
        let this = Arc::clone(self);
        let _ = thread::Builder::new()
            .name("ferric-push-pl".to_string())
            .spawn(move || {
                this.push_local_playlist_to_cloud_sync(playlist_id);
            });
        Ok(())
    }

    pub(crate) fn push_local_playlist_to_cloud_sync(self: &Arc<Self>, playlist_id: String) {
        struct PushInFlightGuard {
            ctrl: Arc<FerricController>,
            id: String,
            released: bool,
        }
        impl Drop for PushInFlightGuard {
            fn drop(&mut self) {
                if self.released {
                    return;
                }
                let mut st = self.ctrl.state.lock().unwrap_or_else(|p| p.into_inner());
                st.in_flight_playlist_pushes.remove(&self.id);
                if !st.pending_spotify_push_ids.contains(&self.id) {
                    st.pending_spotify_retry_counts.remove(&self.id);
                }
            }
        }

        let (pl, tracks, sp_tok, expected_sp_uid, expected_auth_gen, ytm_sess, expected_ytm_uid) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if !st.in_flight_playlist_pushes.insert(playlist_id.clone()) {
                return;
            }
            let Some(pl) = st
                .db
                .list_playlists()
                .ok()
                .and_then(|pls| pls.into_iter().find(|p| p.id == playlist_id))
            else {
                st.in_flight_playlist_pushes.remove(&playlist_id);
                return;
            };
            let tracks = st.db.list_playlist_tracks(&playlist_id).unwrap_or_default();
            let sp = active_spotify_token(&st.accounts);
            let sp_uid = st.accounts.spotify_user_id.trim().to_string();
            let auth_gen = st.spotify_auth_gen;
            let ytm = active_ytm_session(&st.accounts);
            let ytm_uid = st.accounts.youtube_account_id.trim().to_string();
            (pl, tracks, sp, sp_uid, auth_gen, ytm, ytm_uid)
        };
        let mut _guard = PushInFlightGuard {
            ctrl: Arc::clone(self),
            id: pl.id.clone(),
            released: false,
        };

        let has_local_files = tracks
            .iter()
            .any(|t| t.source == TrackSource::Local || t.path.is_some());
        let is_pure_ytm = !tracks.is_empty()
            && tracks.iter().all(|t| {
                t.source == TrackSource::YouTubeMusic
                    && t.spotify_id.is_none()
                    && t.youtube_video_id
                        .as_deref()
                        .map(str::trim)
                        .is_some_and(is_valid_video_id)
            });

        if let Some(tok) = sp_tok
            && !(is_pure_ytm && ytm_sess.is_signed_in())
        {
            let mut missing_indices = Vec::new();
            let mut missing_queries = Vec::new();
            let mut resolved_slots: Vec<Option<String>> = Vec::with_capacity(tracks.len());
            for (idx, t) in tracks.iter().enumerate() {
                if let Some(sp) = t.spotify_id.as_deref().and_then(clean_spotify_track_uri) {
                    resolved_slots.push(Some(sp));
                } else {
                    resolved_slots.push(None);
                    missing_indices.push(idx);
                    missing_queries.push((t.title.clone(), t.artist.clone()));
                }
            }
            let mut lookup_err: Option<String> = None;
            if !missing_queries.is_empty() {
                match resolve_spotify_track_uris_batch(&tok, &missing_queries) {
                    Ok(found) => {
                        for (slot_idx, uri) in missing_indices.into_iter().zip(found) {
                            resolved_slots[slot_idx] = uri;
                        }
                    }
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        let (same_gen, queued) = {
                            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                            // Release in-flight guard before emitting on_spotify_auth_expired so an
                            // immediate/synchronous token refresh & drain cannot drop this retry.
                            st.in_flight_playlist_pushes.remove(&pl.id);
                            _guard.released = true;
                            if st.spotify_auth_gen != expected_auth_gen {
                                (false, false)
                            } else {
                                let retries = st
                                    .pending_spotify_retry_counts
                                    .entry(pl.id.clone())
                                    .or_insert(0);
                                if *retries < 1 {
                                    *retries += 1;
                                    if !st.pending_spotify_push_ids.contains(&pl.id) {
                                        st.pending_spotify_push_ids.push(pl.id);
                                    }
                                    (true, true)
                                } else {
                                    st.pending_spotify_retry_counts.remove(&pl.id);
                                    (true, false)
                                }
                            }
                        };
                        if same_gen {
                            self.sink.on_spotify_auth_expired();
                            if queued {
                                self.sink.on_toast(
                                    "Spotify token expired; refreshing & syncing playlist..."
                                        .to_string(),
                                );
                            }
                        }
                        return;
                    }
                    Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                        lookup_err = Some(err);
                    }
                }
            }
            let mut seen_uris: HashSet<String> = HashSet::with_capacity(tracks.len());
            let uris: Vec<String> = resolved_slots
                .into_iter()
                .flatten()
                .filter(|u| seen_uris.insert(u.clone()))
                .collect();
            let still_exists = {
                let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                st.db
                    .list_playlists()
                    .ok()
                    .is_some_and(|pls| pls.iter().any(|p| p.id == pl.id))
            };
            if !still_exists {
                return;
            }
            if let Some(err) = lookup_err {
                if !ytm_sess.is_signed_in() {
                    self.sink.on_toast(format!(
                        "Spotify track lookup interrupted ({err}); playlist kept locally"
                    ));
                    return;
                }
            } else if !tracks.is_empty() && uris.is_empty() {
                if !ytm_sess.is_signed_in() {
                    self.sink.on_toast(
                        "No matching tracks found on Spotify; playlist remains saved locally"
                            .to_string(),
                    );
                    return;
                }
            } else {
                match create_spotify_playlist(&tok, &pl.name, &pl.description, &uris) {
                    Ok(new_id) => {
                        let should_migrate = uris.len() == tracks.len()
                            || (!has_local_files && uris.len() * 2 >= tracks.len());
                        if should_migrate {
                            let (same_account, migrated) = {
                                let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                                let cur_sp_uid = st.accounts.spotify_user_id.trim();
                                let same_acct = (st.accounts.spotify_web_connected
                                    || st.accounts.spotify_connected)
                                    && (expected_sp_uid.is_empty()
                                        || cur_sp_uid.is_empty()
                                        || cur_sp_uid.eq_ignore_ascii_case(&expected_sp_uid));
                                if !same_acct {
                                    (false, false)
                                } else {
                                    st.pending_spotify_retry_counts.remove(&pl.id);
                                    let ok = st
                                        .db
                                        .migrate_playlist_id(&pl.id, &new_id, TrackSource::Spotify)
                                        .unwrap_or(false);
                                    if ok {
                                        st.recently_created_spotify_pl_ids
                                            .insert(new_id.clone(), Instant::now());
                                    }
                                    (true, ok)
                                }
                            };
                            if !same_account {
                                // User signed out or switched Spotify accounts while push was in flight;
                                // keep the local playlist untouched instead of binding it to the old account.
                                return;
                            }
                            if !migrated {
                                // Local playlist was deleted while cloud push was in flight; clean up orphan.
                                let _ = unfollow_spotify_playlist(&tok, &new_id);
                                return;
                            }
                            self.sink.on_playlist_migrated(pl.id.clone(), new_id);
                            self.sink.on_library_changed();
                            let msg = if uris.len() == tracks.len() {
                                format!("Synced \"{}\" to Spotify", pl.name)
                            } else {
                                format!(
                                    "Synced \"{}\" to Spotify ({}/{} songs matched)",
                                    pl.name,
                                    uris.len(),
                                    tracks.len()
                                )
                            };
                            self.sink.on_toast(msg);
                        } else {
                            self.sink.on_toast(format!(
                                "Exported {}/{} matched tracks of \"{}\" to Spotify (full local copy kept)",
                                uris.len(),
                                tracks.len(),
                                pl.name
                            ));
                        }
                        return;
                    }
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        let (same_gen, queued) = {
                            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                            st.in_flight_playlist_pushes.remove(&pl.id);
                            _guard.released = true;
                            if st.spotify_auth_gen != expected_auth_gen {
                                (false, false)
                            } else {
                                let retries = st
                                    .pending_spotify_retry_counts
                                    .entry(pl.id.clone())
                                    .or_insert(0);
                                if *retries < 1 {
                                    *retries += 1;
                                    if !st.pending_spotify_push_ids.contains(&pl.id) {
                                        st.pending_spotify_push_ids.push(pl.id);
                                    }
                                    (true, true)
                                } else {
                                    st.pending_spotify_retry_counts.remove(&pl.id);
                                    (true, false)
                                }
                            }
                        };
                        if same_gen {
                            self.sink.on_spotify_auth_expired();
                            if queued {
                                self.sink.on_toast(
                                    "Spotify token expired; refreshing & syncing playlist..."
                                        .to_string(),
                                );
                            }
                        }
                        return;
                    }
                    Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                        self.sink
                            .on_toast(format!("Spotify playlist sync failed: {err}"));
                    }
                }
            }
        }

        if ytm_sess.is_signed_in() {
            let mut vids = Vec::with_capacity(tracks.len());
            let mut seen_vids: HashSet<String> = HashSet::with_capacity(tracks.len());
            for t in &tracks {
                let resolved_vid = if let Some(v) = t
                    .youtube_video_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|v| is_valid_video_id(v))
                {
                    Some(v.to_string())
                } else {
                    resolve_best_video_id_for_track(&ytm_sess, &t.artist, &t.title)
                        .ok()
                        .flatten()
                };
                if let Some(vid) = resolved_vid
                    && seen_vids.insert(vid.clone())
                {
                    vids.push(vid);
                }
            }
            if !tracks.is_empty() && vids.is_empty() {
                self.sink.on_toast(
                    "No matching tracks found on YouTube Music; playlist remains saved locally"
                        .to_string(),
                );
                return;
            }
            match create_ytm_playlist(&ytm_sess, &pl.name, &pl.description, &vids) {
                Ok(new_id) => {
                    let should_migrate = vids.len() == tracks.len()
                        || (!has_local_files && vids.len() * 2 >= tracks.len());
                    if should_migrate {
                        let (same_account, migrated) = {
                            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                            let cur_ytm_uid = st.accounts.youtube_account_id.trim();
                            let same_acct = st.accounts.youtube_connected
                                && (expected_ytm_uid.is_empty()
                                    || cur_ytm_uid.is_empty()
                                    || cur_ytm_uid.eq_ignore_ascii_case(&expected_ytm_uid));
                            if !same_acct {
                                (false, false)
                            } else {
                                let ok = st
                                    .db
                                    .migrate_playlist_id(&pl.id, &new_id, TrackSource::YouTubeMusic)
                                    .unwrap_or(false);
                                (true, ok)
                            }
                        };
                        if !same_account {
                            return;
                        }
                        if !migrated {
                            let _ = delete_ytm_playlist(&ytm_sess, &new_id);
                            return;
                        }
                        self.sink.on_playlist_migrated(pl.id.clone(), new_id);
                        self.sink.on_library_changed();
                        let msg = if vids.len() == tracks.len() {
                            format!("Synced \"{}\" to YouTube Music", pl.name)
                        } else {
                            format!(
                                "Synced \"{}\" to YouTube Music ({}/{} songs matched)",
                                pl.name,
                                vids.len(),
                                tracks.len()
                            )
                        };
                        self.sink.on_toast(msg);
                    } else {
                        self.sink.on_toast(format!(
                            "Exported {}/{} matched tracks of \"{}\" to YouTube Music (full local copy kept)",
                            vids.len(),
                            tracks.len(),
                            pl.name
                        ));
                    }
                }
                Err(err) => {
                    self.sink
                        .on_toast(format!("YouTube Music playlist sync failed: {err}"));
                }
            }
        }
    }

    pub(crate) fn apply_like_state_locally(
        &self,
        track_id: &str,
        liked_override: Option<bool>,
    ) -> ControllerResult<(bool, Option<Track>, bool)> {
        let (next_liked, found, cur_changed, ids_updated_in_queue) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let mut found = st.db.get_track_by_id(track_id)?;
            if found.is_none() {
                found = st.queue.tracks().iter().find(|t| t.id == track_id).cloned();
            }
            let mut matched_tracks: Vec<Track> = Vec::new();
            let mut target_ids = vec![track_id.to_string()];
            if let Some(ref tr) = found {
                if let Some(ref sid) = tr.spotify_id
                    && let Ok(matches) = st.db.list_tracks_matching_spotify_id(sid)
                {
                    for m in matches {
                        if !target_ids.contains(&m.id) {
                            target_ids.push(m.id.clone());
                        }
                        matched_tracks.push(m);
                    }
                }
                if let Some(ref vid) = tr.youtube_video_id
                    && let Ok(matches) = st.db.list_tracks_matching_youtube_id(vid)
                {
                    for m in matches {
                        if !target_ids.contains(&m.id) {
                            target_ids.push(m.id.clone());
                        }
                        matched_tracks.push(m);
                    }
                }
            }
            let currently_liked =
                found.as_ref().is_some_and(|t| t.liked) || matched_tracks.iter().any(|m| m.liked);
            let next_liked = liked_override.unwrap_or(!currently_liked);
            if next_liked
                && matched_tracks.is_empty()
                && let Some(ref t) = found
                && st
                    .db
                    .list_tracks_by_ids(std::slice::from_ref(&t.id))?
                    .is_empty()
            {
                let _ = st.db.upsert_tracks(std::slice::from_ref(t));
            }
            st.db.set_tracks_liked_batch(&target_ids, next_liked)?;
            for id in &target_ids {
                st.queue.set_track_liked(id, next_liked);
            }
            if let Some(ref mut tracker) = st.play_tracker
                && target_ids.iter().any(|id| id == &tracker.track.id)
            {
                tracker.track.liked = next_liked;
            }
            let cur = st.queue.current().cloned();
            let is_cur = cur
                .as_ref()
                .is_some_and(|t| target_ids.iter().any(|id| id == &t.id));
            (
                next_liked,
                found,
                if is_cur { Some(cur) } else { None },
                target_ids,
            )
        };
        let _ = ids_updated_in_queue;
        let has_cur = cur_changed.is_some();
        if let Some(cur) = cur_changed {
            self.sink.on_now_playing(cur);
        }
        self.sink.on_library_changed();
        Ok((next_liked, found, has_cur))
    }

    /// Toggle Like locally + canonical matches + active queue + Connect + Spotify/YTM.
    pub fn toggle_like(self: &Arc<Self>, track_id: &str) -> ControllerResult<bool> {
        let (new_liked, track_opt, _) = self.apply_like_state_locally(track_id, None)?;
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::ToggleLike {
                track_id: track_id.to_string(),
            });
        } else {
            self.push_connect_playback_snapshot();
        }
        let (sp_tok, ytm_sess) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (
                active_spotify_token(&st.accounts),
                active_ytm_session(&st.accounts),
            )
        };

        if let Some(track) = track_opt {
            if let (Some(tok), Some(sp_id)) = (sp_tok, track.spotify_id.clone()) {
                let this = Arc::clone(self);
                let _ = thread::Builder::new()
                    .name("ferric-sp-like".to_string())
                    .spawn(move || {
                        if let Err(SpotifyWebSyncError::AuthExpired) =
                            set_spotify_track_liked(&tok, &sp_id, new_liked)
                        {
                            this.sink.on_spotify_auth_expired();
                        }
                    });
            }
            if ytm_sess.is_signed_in()
                && let Some(vid) = track.youtube_video_id
            {
                let _ = thread::Builder::new()
                    .name("ferric-ytm-like".to_string())
                    .spawn(move || {
                        let _ = set_ytm_track_liked(&ytm_sess, &vid, new_liked);
                    });
            }
        }
        Ok(new_liked)
    }

    /// Build a direct Spotify / YouTube Music share URL for a track (Discord music bot friendly).
    #[must_use]
    pub fn track_share_link(&self, track: &Track) -> Option<String> {
        track_primary_link(track).map(|(_, url)| url)
    }

    /// Format any collection's numbered tracklist for clipboard sharing.
    #[must_use]
    pub fn format_share_tracklist(
        &self,
        title: &str,
        share_url: Option<&str>,
        tracks: &[Track],
    ) -> String {
        format_collection_tracklist(title, share_url, tracks)
    }

    /// Format any collection's tracks as RFC 4180 CSV.
    #[must_use]
    pub fn format_share_csv(&self, tracks: &[Track]) -> String {
        format_collection_csv(tracks)
    }

    /// Import a `.m3u` / `.m3u8` or `.csv` playlist text safely (rejecting traversal & remote paths).
    pub fn import_playlist_text(
        &self,
        playlist_name: String,
        raw_text: String,
    ) -> ControllerResult<Playlist> {
        let clean_name = if playlist_name.trim().is_empty() {
            "Imported Playlist".to_string()
        } else {
            playlist_name.trim().to_string()
        };
        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let library = st.db.list_tracks("")?;
        let mut by_path: std::collections::HashMap<&str, &str> =
            std::collections::HashMap::with_capacity(library.len());
        let mut by_title_artist: std::collections::HashMap<(String, String), &str> =
            std::collections::HashMap::with_capacity(library.len());
        let mut by_title: std::collections::HashMap<String, &str> =
            std::collections::HashMap::with_capacity(library.len());
        for t in &library {
            if let Some(p) = t.path.as_ref().and_then(|p| p.to_str()) {
                by_path.entry(p).or_insert(t.id.as_str());
            }
            let t_key = t.title.trim().to_ascii_lowercase();
            let a_key = t.artist.trim().to_ascii_lowercase();
            if !t_key.is_empty() {
                by_title.entry(t_key.clone()).or_insert(t.id.as_str());
                by_title_artist
                    .entry((t_key, a_key))
                    .or_insert(t.id.as_str());
            }
        }
        let lookup_title_artist = |title: &str, artist: &str| -> Option<String> {
            let tk = title.trim().to_ascii_lowercase();
            if tk.is_empty() {
                return None;
            }
            let ak = artist.trim().to_ascii_lowercase();
            if ak.is_empty() {
                by_title.get(&tk).map(|id| (*id).to_string())
            } else {
                by_title_artist.get(&(tk, ak)).map(|id| (*id).to_string())
            }
        };
        let mut matched_ids: Vec<String> = Vec::new();
        let mut new_local_tracks: Vec<Track> = Vec::new();

        let trimmed = raw_text.trim();
        let is_csv = trimmed
            .lines()
            .next()
            .is_some_and(|hdr| hdr.to_ascii_lowercase().starts_with("title,artist"));

        if is_csv {
            for line in trimmed.lines().skip(1) {
                let cols = parse_csv_row(line);
                if cols.len() < 2 {
                    continue;
                }
                let title = cols[0].trim();
                let artist = cols[1].trim();
                if title.is_empty() {
                    continue;
                }
                if let Some(found_id) = lookup_title_artist(title, artist) {
                    matched_ids.push(found_id);
                }
            }
        } else {
            let mut pending_meta: Option<(String, String)> = None;
            for raw_line in trimmed.lines() {
                let line = raw_line.trim();
                if line.is_empty() {
                    continue;
                }
                if let Some(rest) = line.strip_prefix("#EXTINF:") {
                    if let Some((_, label)) = rest.split_once(',') {
                        if let Some((a, t)) = label.split_once(" - ") {
                            pending_meta = Some((a.trim().to_string(), t.trim().to_string()));
                        } else {
                            pending_meta = Some((String::new(), label.trim().to_string()));
                        }
                    }
                    continue;
                }
                if line.starts_with('#') {
                    continue;
                }
                if is_safe_playlist_import_path(line) {
                    if let Some(&existing_id) = by_path.get(line) {
                        let _ = pending_meta.take();
                        matched_ids.push(existing_id.to_string());
                    } else {
                        let (artist, title) = pending_meta.take().unwrap_or_else(|| {
                            (
                                "Unknown Artist".to_string(),
                                PathBuf::from(line)
                                    .file_stem()
                                    .and_then(|s| s.to_str())
                                    .unwrap_or("Imported Track")
                                    .to_string(),
                            )
                        });
                        let id = format!("local:{}", hash_prefix_hex(line));
                        new_local_tracks.push(Track {
                            id: id.clone(),
                            title,
                            artist: if artist.is_empty() {
                                "Unknown Artist".to_string()
                            } else {
                                artist
                            },
                            album: clean_name.clone(),
                            duration_ms: 0,
                            path: Some(PathBuf::from(line)),
                            source: TrackSource::Local,
                            codec: "AUDIO".to_string(),
                            sample_rate: 44_100,
                            bit_depth: 16,
                            bitrate_kbps: 0,
                            isrc: None,
                            spotify_id: None,
                            youtube_video_id: None,
                            thumbnail_url: None,
                            replay_gain_db: 0,
                            liked: false,
                        });
                        matched_ids.push(id);
                    }
                } else if let Some((artist, title)) = pending_meta.take()
                    && let Some(found_id) = lookup_title_artist(&title, &artist)
                {
                    matched_ids.push(found_id);
                }
            }
        }

        if !new_local_tracks.is_empty() {
            st.db.upsert_tracks(&new_local_tracks)?;
        }
        let pl = Playlist {
            id: format!("local:pl:{:016x}", fastrand::u64(..)),
            name: clean_name,
            source: TrackSource::Local,
            etag: None,
            track_count: matched_ids.len(),
            description: "Imported playlist".to_string(),
            thumbnail_url: None,
        };
        st.db.upsert_playlist(&pl, &matched_ids)?;
        drop(st);
        self.sink.on_library_changed();
        self.sink.on_toast(format!(
            "Imported playlist \"{}\" ({} tracks)",
            pl.name, pl.track_count
        ));
        Ok(pl)
    }

    // --- Queue operations ---

    pub fn play_next(&self, track: Track) {
        if self.is_controlling_remote() {
            let entry = ferric_sync::QueueEntry::from_track(&track);
            self.forward_remote_action(ferric_sync::RemoteAction::PlayNextTrack(entry));
            self.sink.on_toast(format!("Playing next: {}", track.title));
            return;
        }
        self.play_next_local_only(track, true);
    }

    pub(crate) fn play_next_local_only(&self, track: Track, show_toast: bool) {
        let up_next = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.queue.insert_play_next(track.clone());
            if st.queue.current().is_some() {
                st.queue.peek_upcoming(250).into_iter().cloned().collect()
            } else {
                st.queue.tracks().iter().take(250).cloned().collect()
            }
        };
        self.queue_upcoming_deck_b();
        self.sink.on_queue_changed(up_next);
        self.push_connect_playback_snapshot();
        if show_toast {
            self.sink.on_toast(format!("Playing next: {}", track.title));
        }
    }

    pub fn append_to_queue(&self, track: Track) {
        if self.is_controlling_remote() {
            let entry = ferric_sync::QueueEntry::from_track(&track);
            self.forward_remote_action(ferric_sync::RemoteAction::AppendQueueTrack(entry));
            self.sink
                .on_toast(format!("Added to queue: {}", track.title));
            return;
        }
        self.append_to_queue_local_only(track, true);
    }

    pub(crate) fn append_to_queue_local_only(&self, track: Track, show_toast: bool) {
        let up_next = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.queue.append_single_to_end(track.clone());
            if st.queue.current().is_some() {
                st.queue.peek_upcoming(250).into_iter().cloned().collect()
            } else {
                st.queue.tracks().iter().take(250).cloned().collect()
            }
        };
        self.queue_upcoming_deck_b();
        self.sink.on_queue_changed(up_next);
        self.push_connect_playback_snapshot();
        if show_toast {
            self.sink
                .on_toast(format!("Added to queue: {}", track.title));
        }
    }

    /// Jumps directly to the `offset`-th upcoming item in `Up Next` (`0` = first item under Up Next).
    pub fn jump_to_upcoming(self: &Arc<Self>, offset: usize) -> ControllerResult<()> {
        if self.is_controlling_remote() {
            let snap = self.get_connect_state();
            let target_idx = snap
                .active_queue_index
                .saturating_add(1)
                .saturating_add(offset);
            if let Some(entry) = snap.active_queue.get(target_idx) {
                self.forward_remote_action(ferric_sync::RemoteAction::JumpToQueueTrack {
                    track_id: entry.track_id.clone(),
                    index: target_idx,
                });
            } else {
                self.forward_remote_action(ferric_sync::RemoteAction::JumpToQueueIndex {
                    index: target_idx,
                });
            }
            return Ok(());
        }
        self.jump_queue_with(|queue| queue.jump_to_upcoming(offset).cloned())
    }

    /// Jumps directly to a previously played item in `queue_history(QUEUE_HISTORY_EMIT_LIMIT)`.
    pub fn jump_to_history(self: &Arc<Self>, history_index: usize) -> ControllerResult<()> {
        if self.is_controlling_remote() {
            let snap = self.get_connect_state();
            let hist_start = snap
                .active_queue_index
                .saturating_sub(crate::QUEUE_HISTORY_EMIT_LIMIT);
            let target_idx = hist_start.saturating_add(history_index);
            if target_idx < snap.active_queue_index {
                if let Some(entry) = snap.active_queue.get(target_idx) {
                    self.forward_remote_action(ferric_sync::RemoteAction::JumpToQueueTrack {
                        track_id: entry.track_id.clone(),
                        index: target_idx,
                    });
                } else {
                    self.forward_remote_action(ferric_sync::RemoteAction::JumpToQueueIndex {
                        index: target_idx,
                    });
                }
            }
            return Ok(());
        }
        self.jump_queue_with(|queue| {
            queue
                .jump_to_history(history_index, crate::QUEUE_HISTORY_EMIT_LIMIT)
                .cloned()
        })
    }

    pub(crate) fn jump_to_connect_window_local_only(
        self: &Arc<Self>,
        window_idx: usize,
    ) -> ControllerResult<()> {
        self.jump_queue_with(|queue| queue.jump_to_connect_window_index(window_idx, 200).cloned())
    }

    pub(crate) fn jump_to_connect_track_local_only(
        self: &Arc<Self>,
        track_id: &str,
        window_idx: usize,
    ) -> ControllerResult<()> {
        self.jump_queue_with(|queue| {
            queue
                .jump_to_track_id_or_window_index(track_id, window_idx, 200)
                .cloned()
        })
    }

    fn jump_queue_with<F>(self: &Arc<Self>, pick: F) -> ControllerResult<()>
    where
        F: FnOnce(&mut ferric_core::queue::PlayQueue) -> Option<Track>,
    {
        self.ensure_audio_started()?;
        let tel_snap = self.telemetry();
        let (target, up_next, gen_id, library_changed, recents_changed, should_extend) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(next_t) = pick(&mut st.queue) else {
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
            let upcoming: Vec<Track> = st.queue.peek_upcoming(250).into_iter().cloned().collect();
            let auto_ext = crate::should_auto_extend_queue(
                st.queue.len(),
                &st.queue_context,
                st.queue.repeat,
                upcoming.len(),
                6,
                Some(&next_t),
            );
            st.play_tracker = Some(crate::ActivePlayTracker::new(next_t.clone()));
            let remembered =
                crate::FerricController::remember_current_track_locked(&mut st, &next_t);
            (
                next_t,
                upcoming,
                st.resolve_gen,
                flushed_lib,
                remembered,
                auto_ext,
            )
        };
        if library_changed || recents_changed {
            self.sink.on_library_changed();
        }
        if library_changed {
            self.trigger_cloud_history_sync(false, false);
        }
        self.sink.on_now_playing(Some(target.clone()));
        self.sink.on_queue_changed(up_next);
        let immediate_local = self.dispatch_track_playback(&target, gen_id)?;
        if immediate_local {
            self.push_connect_playback_snapshot();
        } else {
            self.push_connect_playback_snapshot_override(Some(false), Some(0));
        }
        if should_extend {
            let _ = self.extend_queue_up_next();
        }
        self.wake_monitor();
        Ok(())
    }

    pub fn move_queue_item_up(&self, offset: usize) -> bool {
        if self.is_controlling_remote() {
            return false;
        }
        let (moved, up_next) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let ok = st.queue.move_upcoming_up(offset);
            let list: Vec<Track> = st.queue.peek_upcoming(250).into_iter().cloned().collect();
            (ok, list)
        };
        if moved {
            self.queue_upcoming_deck_b();
            self.sink.on_queue_changed(up_next);
            self.push_connect_playback_snapshot();
        }
        moved
    }

    pub fn move_queue_item_down(&self, offset: usize) -> bool {
        self.move_queue_item_up(offset.saturating_add(1))
    }

    pub fn remove_queue_item(&self, offset: usize) -> bool {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::RemoveQueueAt(offset));
            return true;
        }
        self.remove_queue_item_local_only(offset)
    }

    pub(crate) fn remove_queue_item_local_only(&self, offset: usize) -> bool {
        let (removed, up_next) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let ok = st.queue.remove_upcoming(offset).is_some();
            let list: Vec<Track> = st.queue.peek_upcoming(250).into_iter().cloned().collect();
            (ok, list)
        };
        if removed {
            self.queue_upcoming_deck_b();
            self.sink.on_queue_changed(up_next);
            self.push_connect_playback_snapshot();
        }
        removed
    }

    pub fn clear_up_next(&self) {
        if self.is_controlling_remote() {
            self.forward_remote_action(ferric_sync::RemoteAction::ClearUpNext);
            return;
        }
        self.clear_up_next_local_only();
    }

    pub(crate) fn clear_up_next_local_only(&self) {
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.queue.clear_up_next_preserving_history();
        }
        self.queue_upcoming_deck_b();
        self.sink.on_queue_changed(Vec::new());
        self.push_connect_playback_snapshot();
    }

    pub fn save_queue_as_playlist(&self, name: String) -> ControllerResult<Playlist> {
        let tracks: Vec<Track> = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let mut list = Vec::new();
            if let Some(cur) = st.queue.current() {
                list.push(cur.clone());
                list.extend(st.queue.peek_upcoming(200).into_iter().cloned());
            } else {
                list.extend(st.queue.tracks().iter().take(200).cloned());
            }
            list
        };
        if tracks.is_empty() {
            return Err(ControllerError::State("Queue is empty".to_string()));
        }
        let ids: Vec<String> = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_tracks(&tracks)?;
            tracks.iter().map(|t| t.id.clone()).collect()
        };
        self.create_playlist(name, "Saved from Play Queue".to_string(), ids)
    }

    #[must_use]
    pub fn copy_queue_tracklist(&self) -> String {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let mut list = Vec::new();
        if let Some(cur) = st.queue.current() {
            list.push(cur.clone());
            list.extend(st.queue.peek_upcoming(200).into_iter().cloned());
        } else {
            list.extend(st.queue.tracks().iter().take(200).cloned());
        }
        format_collection_tracklist("Ferric Queue", None, &list)
    }
}

#[cfg(test)]
mod tests {
    use super::{Playlist, TrackSource, is_local_only_imported_playlist};

    fn make_playlist(description: &str, etag: Option<&str>) -> Playlist {
        Playlist {
            id: "spotify:playlist:test123".to_string(),
            name: "Test".to_string(),
            source: TrackSource::Spotify,
            etag: etag.map(ToOwned::to_owned),
            track_count: 10,
            description: description.to_string(),
            thumbnail_url: None,
        }
    }

    #[test]
    fn synced_spotify_playlist_with_etag_is_not_treated_as_local_only_import() {
        let synced = make_playlist(
            "Imported via Spotify Public Link",
            Some("AAAAAZ1x1OXHpWslSlGWXJfvcbryyb/Q"),
        );
        assert!(!is_local_only_imported_playlist(&synced));

        let local_import = make_playlist("Imported via Spotify Public Link", None);
        assert!(is_local_only_imported_playlist(&local_import));

        let blank_etag_import = make_playlist("Imported via Spotify Public Link", Some("   "));
        assert!(is_local_only_imported_playlist(&blank_etag_import));

        let normal_album = make_playlist("Album · Artist", None);
        assert!(!is_local_only_imported_playlist(&normal_album));
    }
}
