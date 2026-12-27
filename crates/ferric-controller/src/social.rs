//! Ferric Social Native (Supabase) & Spotify-Native Social controller methods.
//!
//! Never holds `self.state` across network I/O. Reuses the verified `CloudSyncSession`
//! HMAC-SHA256 token and preserves zero regressions on Spotify/YTM authentication.

use crate::accounts::active_spotify_token;
use crate::{ControllerError, ControllerResult, FerricController};
use ferric_core::models::{Playlist, Track, TrackSource};
use ferric_providers::cloud_sync::{CloudAuthProof, CloudSyncSession, extract_cloud_auth_proof};
pub use ferric_providers::social::{
    SocialBlendBundle, SocialDmThreadSummary, SocialFeedItem, SocialFollowOutcome,
    SocialGroupSummary, SocialInboxBundle, SocialJamRoom, SocialMeBundle, SocialMessageItem,
    SocialProfileDetail, SocialProfileSummary, SocialReactionCount, SocialSendMessageRequest,
    SocialSharedPlaylistSummary, SocialSharedTrack, SocialThreadBundle, SocialUpdateProfileRequest,
};
pub use ferric_providers::spotify_web::{
    SpotifyFollowUser, SpotifyFollowsResult, SpotifyPublicPlaylistSummary, SpotifyPublicProfile,
};
use ferric_providers::spotify_web::{
    SpotifyWebSyncError, clean_spotify_playlist_id, fetch_spotify_friend_activity_best_effort,
    fetch_spotify_playlist_by_id, fetch_spotify_profile_follows_best_effort,
    fetch_spotify_user_profile, follow_spotify_playlist, set_spotify_follow_user,
};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::thread;

impl FerricController {
    fn extract_social_auth(&self) -> ControllerResult<(CloudAuthProof, Option<CloudSyncSession>)> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let guest_secret = st.db.get_or_create_guest_sync_secret().ok();
        let proof =
            extract_cloud_auth_proof(&st.accounts, guest_secret.as_deref()).ok_or_else(|| {
                ControllerError::State(
                    "Unable to initialize cloud identity for Ferric Social".to_string(),
                )
            })?;
        let expected_prefix = proof.owner_prefix();
        let cached = st
            .cloud_sync_session
            .clone()
            .filter(|s| s.owner_account.starts_with(expected_prefix));
        Ok((proof, cached))
    }

    fn store_social_session(&self, session: CloudSyncSession) {
        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.cloud_sync_session = Some(session);
    }

    pub fn social_me(&self) -> ControllerResult<SocialMeBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, bundle) = ferric_providers::social::social_me(&proof, cached)?;
        self.store_social_session(session);
        Ok(bundle)
    }

    pub fn social_update_profile(
        &self,
        req: SocialUpdateProfileRequest,
    ) -> ControllerResult<SocialProfileSummary> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, profile) =
            ferric_providers::social::social_update_profile(&proof, cached, &req)?;
        self.store_social_session(session);
        Ok(profile)
    }

    pub fn social_search_profiles(
        &self,
        query: String,
    ) -> ControllerResult<Vec<SocialProfileSummary>> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, profiles) =
            ferric_providers::social::social_search_profiles(&proof, cached, &query)?;
        self.store_social_session(session);
        Ok(profiles)
    }

    pub fn social_get_profile(&self, handle: String) -> ControllerResult<SocialProfileDetail> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, detail) =
            ferric_providers::social::social_get_profile(&proof, cached, &handle)?;
        self.store_social_session(session);
        Ok(detail)
    }

    pub fn social_follow(
        &self,
        handle: String,
        follow: bool,
    ) -> ControllerResult<SocialFollowOutcome> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, outcome) =
            ferric_providers::social::social_follow(&proof, cached, &handle, follow)?;
        self.store_social_session(session);
        Ok(outcome)
    }

    pub fn social_list_follows(
        &self,
        handle: Option<String>,
        followers: bool,
    ) -> ControllerResult<Vec<SocialProfileSummary>> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, profiles) = ferric_providers::social::social_list_follows(
            &proof,
            cached,
            handle.as_deref(),
            followers,
        )?;
        self.store_social_session(session);
        Ok(profiles)
    }

    pub fn social_list_friends(
        &self,
        handle: Option<String>,
    ) -> ControllerResult<Vec<SocialProfileSummary>> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, profiles) =
            ferric_providers::social::social_list_friends(&proof, cached, handle.as_deref())?;
        self.store_social_session(session);
        Ok(profiles)
    }

    pub fn social_inbox(&self) -> ControllerResult<SocialInboxBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, inbox) = ferric_providers::social::social_inbox(&proof, cached)?;
        self.store_social_session(session);
        Ok(inbox)
    }

    pub fn social_thread_messages(
        &self,
        peer_handle: Option<String>,
        group_id: Option<String>,
        mark_read: bool,
    ) -> ControllerResult<SocialThreadBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, bundle) = ferric_providers::social::social_thread_messages(
            &proof,
            cached,
            peer_handle.as_deref(),
            group_id.as_deref(),
            mark_read,
        )?;
        self.store_social_session(session);
        Ok(bundle)
    }

    pub fn social_thread_action(
        &self,
        peer_handle: String,
        decision: String,
    ) -> ControllerResult<String> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, status) = ferric_providers::social::social_thread_action(
            &proof,
            cached,
            &peer_handle,
            &decision,
        )?;
        self.store_social_session(session);
        Ok(status)
    }

    pub fn social_message_react(
        &self,
        message_id: i64,
        is_group: bool,
        reaction_key: String,
    ) -> ControllerResult<Vec<SocialReactionCount>> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, reactions) = ferric_providers::social::social_message_react(
            &proof,
            cached,
            message_id,
            is_group,
            &reaction_key,
        )?;
        self.store_social_session(session);
        Ok(reactions)
    }

    pub fn social_group_create(
        &self,
        name: String,
        member_handles: Vec<String>,
    ) -> ControllerResult<SocialGroupSummary> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, grp) =
            ferric_providers::social::social_group_create(&proof, cached, &name, &member_handles)?;
        self.store_social_session(session);
        Ok(grp)
    }

    pub fn social_group_add_member(
        &self,
        group_id: String,
        member_handle: String,
    ) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let session = ferric_providers::social::social_group_add_member(
            &proof,
            cached,
            &group_id,
            &member_handle,
        )?;
        self.store_social_session(session);
        Ok(())
    }

    pub fn social_group_leave(&self, group_id: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let session = ferric_providers::social::social_group_leave(&proof, cached, &group_id)?;
        self.store_social_session(session);
        Ok(())
    }

    /// Friend Activity feed merging native Ferric followed users + best-effort Spotify buddies.
    pub fn social_feed(&self) -> ControllerResult<Vec<SocialFeedItem>> {
        let (proof, cached) = self.extract_social_auth()?;
        let sp_tok = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            active_spotify_token(&st.accounts)
        };
        let (session, mut items) = ferric_providers::social::social_feed(&proof, cached)?;
        self.store_social_session(session);

        if let Some(tok) = sp_tok {
            let buddies = fetch_spotify_friend_activity_best_effort(&tok);
            let existing: HashSet<String> = items
                .iter()
                .map(|i| {
                    format!(
                        "{}|{}",
                        i.display_name.to_ascii_lowercase(),
                        i.title.to_ascii_lowercase()
                    )
                })
                .collect();
            for b in buddies {
                let key = format!(
                    "{}|{}",
                    b.display_name.to_ascii_lowercase(),
                    b.title.to_ascii_lowercase()
                );
                if existing.contains(&key) {
                    continue;
                }
                items.push(SocialFeedItem {
                    owner_account: format!("spotify:{}", b.user_id),
                    handle: b.user_id,
                    display_name: b.display_name,
                    avatar_url: b.avatar_url,
                    track_id: b.track_id,
                    title: b.title,
                    artist: b.artist,
                    album: b.album,
                    thumbnail_url: None,
                    is_playing: false,
                    updated_at: b.timestamp_secs,
                    source: "spotify".to_string(),
                });
            }
            items.sort_by_key(|a| std::cmp::Reverse(a.updated_at));
        }

        Ok(items)
    }

    /// Fire-and-forget presence heartbeat on playback changes (non-blocking, silently skips offline).
    pub fn social_update_presence_async(
        self: &Arc<Self>,
        track: Track,
        is_playing: bool,
        position_ms: u64,
    ) {
        if self.cfg.headless_audio {
            return;
        }
        let Ok((proof, cached)) = self.extract_social_auth() else {
            return;
        };
        let this = Arc::clone(self);
        let _ = thread::Builder::new()
            .name("ferric-social-pres".to_string())
            .spawn(move || {
                if let Ok(session) = ferric_providers::social::social_update_presence(
                    &proof,
                    cached,
                    &track.id,
                    &track.title,
                    &track.artist,
                    &track.album,
                    track.thumbnail_url.as_deref(),
                    is_playing,
                    position_ms,
                ) {
                    this.store_social_session(session);
                }
            });
    }

    pub fn social_publish_playlist(
        &self,
        playlist_id: String,
    ) -> ControllerResult<SocialSharedPlaylistSummary> {
        let (pl, tracks) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let Some(pl) = st
                .db
                .list_playlists()?
                .into_iter()
                .find(|p| p.id == playlist_id)
            else {
                return Err(ControllerError::State(format!(
                    "Playlist not found: {playlist_id}"
                )));
            };
            let tracks = st.db.list_playlist_tracks(&playlist_id)?;
            (pl, tracks)
        };
        if tracks.is_empty() {
            return Err(ControllerError::State(
                "Cannot publish an empty playlist".to_string(),
            ));
        }
        let shared_tracks: Vec<SocialSharedTrack> = tracks
            .iter()
            .take(250)
            .map(SocialSharedTrack::from_track)
            .collect();
        let (proof, cached) = self.extract_social_auth()?;
        let (session, summary) = ferric_providers::social::social_publish_playlist(
            &proof,
            cached,
            &pl.id,
            &pl.name,
            &pl.description,
            pl.thumbnail_url.as_deref(),
            &shared_tracks,
        )?;
        self.store_social_session(session);
        self.sink
            .on_toast(format!("Published \"{}\" to Ferric Social", summary.title));
        Ok(summary)
    }

    pub fn social_save_shared_playlist(&self, playlist_id: String) -> ControllerResult<Playlist> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, bundle) =
            ferric_providers::social::social_get_playlist(&proof, cached, &playlist_id, true)?;
        self.store_social_session(session);
        if bundle.tracks.is_empty() {
            return Err(ControllerError::State(
                "Shared playlist has no tracks".to_string(),
            ));
        }
        let tracks: Vec<Track> = bundle
            .tracks
            .iter()
            .map(SocialSharedTrack::into_track)
            .collect();
        let track_ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        let desc = if bundle.playlist.description.trim().is_empty() {
            format!("Imported from @{}", bundle.playlist.owner_handle)
        } else {
            format!(
                "Imported from @{} · {}",
                bundle.playlist.owner_handle,
                bundle.playlist.description.trim()
            )
        };
        let pl = Playlist {
            id: format!("social:pl:{}", bundle.playlist.playlist_id),
            name: bundle.playlist.title.clone(),
            source: TrackSource::Local,
            etag: None,
            track_count: track_ids.len(),
            description: desc,
            thumbnail_url: bundle
                .playlist
                .cover_url
                .or_else(|| tracks.first().and_then(|t| t.thumbnail_url.clone())),
        };
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_tracks(&tracks)?;
            st.db.upsert_playlist(&pl, &track_ids)?;
        }
        self.sink.on_library_changed();
        self.sink.on_toast(format!(
            "Saved \"{}\" ({} songs) to Library",
            pl.name, pl.track_count
        ));
        Ok(pl)
    }

    pub fn social_blend(&self, friend_handle: String) -> ControllerResult<SocialBlendBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, blend) =
            ferric_providers::social::social_blend(&proof, cached, &friend_handle)?;
        self.store_social_session(session);
        Ok(blend)
    }

    pub fn social_save_blend_playlist(
        &self,
        blend: &SocialBlendBundle,
    ) -> ControllerResult<Playlist> {
        if blend.tracks.is_empty() {
            return Err(ControllerError::State(
                "Blend has no tracks yet — play a few songs and sync Recap first".to_string(),
            ));
        }
        let tracks: Vec<Track> = blend
            .tracks
            .iter()
            .map(SocialSharedTrack::into_track)
            .collect();
        let track_ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        let pl = Playlist {
            id: format!("social:blend:{}", blend.friend_handle.to_ascii_lowercase()),
            name: format!(
                "Blend: {} + {}",
                blend.my_display_name, blend.friend_display_name
            ),
            source: TrackSource::Local,
            etag: None,
            track_count: track_ids.len(),
            description: format!(
                "Imported Ferric Blend ({}% {}) with @{}",
                blend.taste_match_pct, blend.match_level, blend.friend_handle
            ),
            thumbnail_url: tracks.first().and_then(|t| t.thumbnail_url.clone()),
        };
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_tracks(&tracks)?;
            st.db.upsert_playlist(&pl, &track_ids)?;
        }
        self.sink.on_library_changed();
        self.sink
            .on_toast(format!("Saved \"{}\" to Library", pl.name));
        Ok(pl)
    }

    pub fn social_messages_list(
        &self,
        peer_handle: Option<String>,
    ) -> ControllerResult<Vec<SocialMessageItem>> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, msgs) =
            ferric_providers::social::social_messages_list(&proof, cached, peer_handle.as_deref())?;
        self.store_social_session(session);
        Ok(msgs)
    }

    pub fn social_message_send(&self, req: SocialSendMessageRequest) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let session = ferric_providers::social::social_message_send(&proof, cached, &req)?;
        self.store_social_session(session);
        Ok(())
    }

    fn current_jam_snapshot(&self) -> (Option<SocialSharedTrack>, bool, u64) {
        let tele = self.telemetry();
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let shared = st.queue.current().map(SocialSharedTrack::from_track);
        (shared, tele.is_playing, tele.position_ms)
    }

    pub fn social_jam_create(
        &self,
        room_name: String,
        allow_guest_control: bool,
    ) -> ControllerResult<SocialJamRoom> {
        let (proof, cached) = self.extract_social_auth()?;
        let (track, is_playing, pos_ms) = self.current_jam_snapshot();
        let (session, room) = ferric_providers::social::social_jam_create(
            &proof,
            cached,
            &room_name,
            track.as_ref(),
            is_playing,
            pos_ms,
            allow_guest_control,
        )?;
        self.store_social_session(session);
        Ok(room)
    }

    pub fn social_jam_join(&self, room_code: String) -> ControllerResult<SocialJamRoom> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, room) =
            ferric_providers::social::social_jam_join(&proof, cached, &room_code)?;
        self.store_social_session(session);
        Ok(room)
    }

    pub fn social_jam_state(&self, room_code: String) -> ControllerResult<SocialJamRoom> {
        let (proof, cached) = self.extract_social_auth()?;
        let (session, room) =
            ferric_providers::social::social_jam_state(&proof, cached, &room_code)?;
        self.store_social_session(session);
        Ok(room)
    }

    pub fn social_jam_sync(
        &self,
        room_code: String,
        allow_guest_control: Option<bool>,
    ) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let (track, is_playing, pos_ms) = self.current_jam_snapshot();
        let session = ferric_providers::social::social_jam_sync(
            &proof,
            cached,
            &room_code,
            track.as_ref(),
            is_playing,
            pos_ms,
            allow_guest_control,
        )?;
        self.store_social_session(session);
        Ok(())
    }

    pub fn social_jam_queue_add(
        &self,
        room_code: String,
        track: Option<Track>,
    ) -> ControllerResult<()> {
        let chosen = match track {
            Some(t) => Some(SocialSharedTrack::from_track(&t)),
            None => self.current_jam_snapshot().0,
        }
        .ok_or_else(|| {
            ControllerError::State("Play or pick a track first to add to Jam queue".to_string())
        })?;
        let (proof, cached) = self.extract_social_auth()?;
        let session =
            ferric_providers::social::social_jam_queue_add(&proof, cached, &room_code, &chosen)?;
        self.store_social_session(session);
        self.sink
            .on_toast(format!("Added \"{}\" to Jam queue", chosen.title));
        Ok(())
    }

    pub fn social_jam_leave(&self, room_code: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let session = ferric_providers::social::social_jam_leave(&proof, cached, &room_code)?;
        self.store_social_session(session);
        Ok(())
    }

    /// Best-effort Spotify Followers/Following lookup via `spclient` `user-profile-view/v3`
    /// with automatic matching against Ferric Social accounts sharing the same `spotify_user_id`.
    pub fn spotify_list_follows(
        &self,
        followers: bool,
        target_user_id: Option<String>,
    ) -> ControllerResult<SpotifyFollowsResult> {
        let (tok, saved_uid) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (
                active_spotify_token(&st.accounts),
                Some(st.accounts.spotify_user_id.clone()).filter(|s| !s.trim().is_empty()),
            )
        };
        let Some(token) = tok else {
            return Ok(SpotifyFollowsResult {
                profiles: Vec::new(),
                note: Some("Sign in to Spotify to view Spotify followers & following".to_string()),
            });
        };
        let resolved_uid = target_user_id
            .filter(|s| !s.trim().is_empty())
            .or(saved_uid);
        let mut result =
            fetch_spotify_profile_follows_best_effort(&token, resolved_uid.as_deref(), followers);

        if !result.profiles.is_empty()
            && let Ok((proof, cached)) = self.extract_social_auth()
            && let Ok((session, ferric_profiles)) =
                ferric_providers::social::social_search_profiles(&proof, cached, "")
        {
            self.store_social_session(session);
            let by_sp_id: HashMap<String, &SocialProfileSummary> = ferric_profiles
                .iter()
                .filter_map(|p| {
                    p.spotify_user_id
                        .as_deref()
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .map(|id| (id.to_ascii_lowercase(), p))
                })
                .collect();
            for item in &mut result.profiles {
                if let Some(fp) = by_sp_id.get(&item.user_id.to_ascii_lowercase()) {
                    item.matched_ferric_handle = Some(fp.handle.clone());
                    item.matched_ferric_display_name = Some(fp.display_name.clone());
                    item.matched_ferric_is_following = fp.is_following;
                    item.matched_ferric_is_friend = fp.is_friend;
                }
            }
            result
                .profiles
                .sort_by_key(|u| std::cmp::Reverse(u.matched_ferric_handle.is_some()));
        }

        Ok(result)
    }

    /// Spotify-Native Social: look up any Spotify user profile + public playlists by URL/URI/ID.
    pub fn spotify_lookup_user_profile(
        &self,
        raw_input: String,
    ) -> ControllerResult<SpotifyPublicProfile> {
        let tok = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            active_spotify_token(&st.accounts)
        }
        .ok_or_else(|| {
            ControllerError::State(
                "Sign in to Spotify first to inspect Spotify user profiles".to_string(),
            )
        })?;
        match fetch_spotify_user_profile(&tok, &raw_input) {
            Ok(profile) => Ok(profile),
            Err(SpotifyWebSyncError::AuthExpired) => {
                self.sink.on_spotify_auth_expired();
                Err(ControllerError::State(
                    "Spotify session expired — refreshing automatically".to_string(),
                ))
            }
            Err(SpotifyWebSyncError::FallbackToRest(err)) => Err(ControllerError::State(err)),
        }
    }

    /// Spotify-Native Social: follow or unfollow another Spotify user on the signed-in account.
    pub fn spotify_follow_user(&self, raw_user_id: String, follow: bool) -> ControllerResult<()> {
        let tok = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            active_spotify_token(&st.accounts)
        }
        .ok_or_else(|| {
            ControllerError::State("Sign in to Spotify first to follow Spotify users".to_string())
        })?;
        match set_spotify_follow_user(&tok, &raw_user_id, follow) {
            Ok(()) => {
                self.sink.on_toast(if follow {
                    "Followed Spotify user".to_string()
                } else {
                    "Unfollowed Spotify user".to_string()
                });
                Ok(())
            }
            Err(SpotifyWebSyncError::AuthExpired) => {
                self.sink.on_spotify_auth_expired();
                Err(ControllerError::State(
                    "Spotify session expired — refreshing automatically".to_string(),
                ))
            }
            Err(SpotifyWebSyncError::FallbackToRest(err)) => Err(ControllerError::State(err)),
        }
    }

    /// Spotify-Native Social: follow another user's public Spotify playlist AND import its tracks
    /// straight into Ferric's library (protected from destructive resync with `Imported ` prefix).
    pub fn spotify_follow_and_import_playlist(
        &self,
        playlist_id: String,
    ) -> ControllerResult<Playlist> {
        let (tok, liked_ids) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let tok = active_spotify_token(&st.accounts);
            let liked: HashSet<String> = st
                .db
                .list_tracks("")
                .unwrap_or_default()
                .into_iter()
                .filter(|t| t.liked)
                .filter_map(|t| t.spotify_id)
                .collect();
            (tok, liked)
        };
        let clean_pid = clean_spotify_playlist_id(&playlist_id)
            .ok_or_else(|| ControllerError::State("Invalid Spotify playlist ID".to_string()))?
            .to_string();

        if let Some(ref token) = tok {
            if let Err(SpotifyWebSyncError::AuthExpired) =
                follow_spotify_playlist(token, &clean_pid, true)
            {
                self.sink.on_spotify_auth_expired();
            }
            if let Ok(mut bundle) = fetch_spotify_playlist_by_id(token, &clean_pid, &liked_ids)
                && !bundle.tracks.is_empty()
            {
                let ids: Vec<String> = bundle.tracks.iter().map(|t| t.id.clone()).collect();
                bundle.playlist.id = format!("spotify:playlist:{clean_pid}");
                bundle.playlist.description = if bundle.playlist.description.trim().is_empty() {
                    "Imported Spotify playlist".to_string()
                } else {
                    format!(
                        "Imported Spotify playlist · {}",
                        bundle.playlist.description.trim()
                    )
                };
                bundle.playlist.track_count = ids.len();
                {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.db.upsert_tracks(&bundle.tracks)?;
                    st.db.upsert_playlist(&bundle.playlist, &ids)?;
                }
                self.sink.on_library_changed();
                self.sink.on_toast(format!(
                    "Saved \"{}\" ({} songs)",
                    bundle.playlist.name, bundle.playlist.track_count
                ));
                return Ok(bundle.playlist);
            }
        }

        // Public link fallback (also works if Pathfinder temporarily misses or user is Guest/YTM)
        let url = format!("https://open.spotify.com/playlist/{clean_pid}");
        let (mut playlist, tracks) =
            ferric_providers::public_sync::import_spotify_public_url(&url)?;
        let ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        if !playlist.description.starts_with("Imported ") {
            playlist.description = format!("Imported {}", playlist.description);
        }
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_tracks(&tracks)?;
            st.db.upsert_playlist(&playlist, &ids)?;
        }
        self.sink.on_library_changed();
        self.sink.on_toast(format!(
            "Saved \"{}\" ({} songs)",
            playlist.name, playlist.track_count
        ));
        Ok(playlist)
    }
}
