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
    fetch_spotify_user_profile, follow_spotify_playlist, search_spotify_users,
    set_spotify_follow_user,
};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::thread;
use std::time::{SystemTime, UNIX_EPOCH};

fn unix_now_secs_social() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

impl FerricController {
    fn notify_if_social_auth_401(
        &self,
        proof: &CloudAuthProof,
        err: &ferric_providers::ProviderError,
    ) {
        if err.to_string().contains("HTTP 401") {
            self.last_social_401_unix
                .store(unix_now_secs_social(), Ordering::Relaxed);
            if matches!(proof, CloudAuthProof::Spotify { .. }) {
                self.sink.on_spotify_auth_expired();
            }
        }
    }

    fn finish_social_call<T>(
        &self,
        proof: &CloudAuthProof,
        res: ferric_providers::ProviderResult<(CloudSyncSession, T)>,
    ) -> ControllerResult<T> {
        match res {
            Ok((session, val)) => {
                self.last_social_401_unix.store(0, Ordering::Relaxed);
                self.store_social_session(session);
                Ok(val)
            }
            Err(err) => {
                self.notify_if_social_auth_401(proof, &err);
                Err(err.into())
            }
        }
    }

    fn finish_social_unit(
        &self,
        proof: &CloudAuthProof,
        res: ferric_providers::ProviderResult<CloudSyncSession>,
    ) -> ControllerResult<()> {
        match res {
            Ok(session) => {
                self.last_social_401_unix.store(0, Ordering::Relaxed);
                self.store_social_session(session);
                Ok(())
            }
            Err(err) => {
                self.notify_if_social_auth_401(proof, &err);
                Err(err.into())
            }
        }
    }

    fn extract_social_auth(&self) -> ControllerResult<(CloudAuthProof, Option<CloudSyncSession>)> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let existing_guest = st.db.get_existing_guest_sync_secret().ok().flatten();
        let proof = extract_cloud_auth_proof(&st.accounts, existing_guest.as_deref())
            .or_else(|| {
                let guest_secret = st.db.get_or_create_guest_sync_secret().ok();
                extract_cloud_auth_proof(&st.accounts, guest_secret.as_deref())
            })
            .ok_or_else(|| {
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
        let res = ferric_providers::social::social_me(&proof, cached);
        self.finish_social_call(&proof, res)
    }

    pub fn social_update_profile(
        &self,
        req: SocialUpdateProfileRequest,
    ) -> ControllerResult<SocialProfileSummary> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_update_profile(&proof, cached, &req);
        self.finish_social_call(&proof, res)
    }

    pub fn social_search_profiles(
        &self,
        query: String,
    ) -> ControllerResult<Vec<SocialProfileSummary>> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_search_profiles(&proof, cached, &query);
        self.finish_social_call(&proof, res)
    }

    pub fn social_get_profile(&self, handle: String) -> ControllerResult<SocialProfileDetail> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_get_profile(&proof, cached, &handle);
        self.finish_social_call(&proof, res)
    }

    pub fn social_follow(
        &self,
        handle: String,
        follow: bool,
    ) -> ControllerResult<SocialFollowOutcome> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_follow(&proof, cached, &handle, follow);
        self.finish_social_call(&proof, res)
    }

    pub fn social_list_follows(
        &self,
        handle: Option<String>,
        followers: bool,
    ) -> ControllerResult<Vec<SocialProfileSummary>> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_list_follows(
            &proof,
            cached,
            handle.as_deref(),
            followers,
        );
        self.finish_social_call(&proof, res)
    }

    pub fn social_list_friends(
        &self,
        handle: Option<String>,
    ) -> ControllerResult<Vec<SocialProfileSummary>> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_list_friends(&proof, cached, handle.as_deref());
        self.finish_social_call(&proof, res)
    }

    pub fn social_inbox(&self) -> ControllerResult<SocialInboxBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_inbox(&proof, cached);
        self.finish_social_call(&proof, res)
    }

    pub fn social_thread_messages(
        &self,
        peer_handle: Option<String>,
        group_id: Option<String>,
        mark_read: bool,
    ) -> ControllerResult<SocialThreadBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_thread_messages(
            &proof,
            cached,
            peer_handle.as_deref(),
            group_id.as_deref(),
            mark_read,
        );
        self.finish_social_call(&proof, res)
    }

    pub fn social_thread_action(
        &self,
        peer_handle: String,
        decision: String,
    ) -> ControllerResult<String> {
        let (proof, cached) = self.extract_social_auth()?;
        let res =
            ferric_providers::social::social_thread_action(&proof, cached, &peer_handle, &decision);
        self.finish_social_call(&proof, res)
    }

    pub fn social_message_react(
        &self,
        message_id: i64,
        is_group: bool,
        reaction_key: String,
    ) -> ControllerResult<Vec<SocialReactionCount>> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_message_react(
            &proof,
            cached,
            message_id,
            is_group,
            &reaction_key,
        );
        self.finish_social_call(&proof, res)
    }

    pub fn social_group_create(
        &self,
        name: String,
        member_handles: Vec<String>,
    ) -> ControllerResult<SocialGroupSummary> {
        let (proof, cached) = self.extract_social_auth()?;
        let res =
            ferric_providers::social::social_group_create(&proof, cached, &name, &member_handles);
        self.finish_social_call(&proof, res)
    }

    pub fn social_group_add_member(
        &self,
        group_id: String,
        member_handle: String,
    ) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_group_add_member(
            &proof,
            cached,
            &group_id,
            &member_handle,
        );
        self.finish_social_unit(&proof, res)
    }

    pub fn social_group_leave(&self, group_id: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_group_leave(&proof, cached, &group_id);
        self.finish_social_unit(&proof, res)
    }

    pub fn social_group_rename(&self, group_id: String, name: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_group_rename(&proof, cached, &group_id, &name);
        self.finish_social_unit(&proof, res)
    }

    pub fn social_group_remove_member(
        &self,
        group_id: String,
        member_handle: String,
    ) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_group_remove_member(
            &proof,
            cached,
            &group_id,
            &member_handle,
        );
        self.finish_social_unit(&proof, res)
    }

    pub fn social_group_delete(&self, group_id: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_group_delete(&proof, cached, &group_id);
        self.finish_social_unit(&proof, res)
    }

    pub fn social_message_edit(
        &self,
        message_id: i64,
        is_group: bool,
        body: String,
    ) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_message_edit(
            &proof, cached, message_id, is_group, &body,
        );
        self.finish_social_unit(&proof, res)
    }

    pub fn social_message_delete(&self, message_id: i64, is_group: bool) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res =
            ferric_providers::social::social_message_delete(&proof, cached, message_id, is_group);
        self.finish_social_unit(&proof, res)
    }

    pub fn social_unpublish_playlist(&self, playlist_id: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_unpublish_playlist(&proof, cached, &playlist_id);
        self.finish_social_unit(&proof, res)
    }

    pub fn social_remove_follower(&self, follower_handle: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res =
            ferric_providers::social::social_remove_follower(&proof, cached, &follower_handle);
        self.finish_social_unit(&proof, res)
    }

    pub fn social_jam_queue_remove(&self, room_code: String, index: u32) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_jam_queue_remove(
            &proof,
            cached,
            &room_code,
            index as usize,
        );
        self.finish_social_unit(&proof, res)
    }

    /// Friend Activity feed merging native Ferric followed users + best-effort Spotify buddies.
    pub fn social_feed(&self) -> ControllerResult<Vec<SocialFeedItem>> {
        let (proof, cached) = self.extract_social_auth()?;
        let sp_tok = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            active_spotify_token(&st.accounts)
        };
        let mut items = self.finish_social_call(
            &proof,
            ferric_providers::social::social_feed(&proof, cached),
        )?;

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

    /// Fire-and-forget presence heartbeat on playback changes (non-blocking, coalesced single-flight).
    pub fn social_update_presence_async(
        self: &Arc<Self>,
        track: Track,
        is_playing: bool,
        position_ms: u64,
    ) {
        self.enqueue_social_presence(crate::SocialPresencePending::Track {
            track: Box::new(track),
            is_playing,
            position_ms,
        });
    }

    /// Fire-and-forget online/offline idle presence heartbeat (non-blocking, coalesced single-flight).
    pub fn social_update_idle_presence_async(self: &Arc<Self>, online: bool) {
        self.social_update_idle_presence_ex_async(online, false);
    }

    /// Fire-and-forget idle presence update with explicit pause flag so stopping playback or
    /// clearing the queue clears "Listening to ..." immediately without waiting for TTL.
    pub fn social_update_idle_presence_ex_async(
        self: &Arc<Self>,
        online: bool,
        explicit_pause: bool,
    ) {
        self.enqueue_social_presence(crate::SocialPresencePending::Idle {
            online,
            explicit_pause,
        });
    }

    fn enqueue_social_presence(self: &Arc<Self>, pending: crate::SocialPresencePending) {
        if self.cfg.headless_audio {
            return;
        }
        let last_401 = self.last_social_401_unix.load(Ordering::Relaxed);
        if last_401 > 0 && unix_now_secs_social().saturating_sub(last_401) < 120 {
            return;
        }
        {
            let mut st = self
                .social_presence_state
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            st.1 = Some(pending);
            if st.0 {
                return;
            }
            st.0 = true;
        }

        struct PresenceRunGuard(Arc<FerricController>, bool);
        impl Drop for PresenceRunGuard {
            fn drop(&mut self) {
                if !self.1 {
                    let mut st = self
                        .0
                        .social_presence_state
                        .lock()
                        .unwrap_or_else(|p| p.into_inner());
                    st.0 = false;
                }
            }
        }

        let this = Arc::clone(self);
        let spawn_res = thread::Builder::new()
            .name("ferric-social-pres".to_string())
            .spawn(move || {
                let mut guard = PresenceRunGuard(Arc::clone(&this), false);
                loop {
                    let next_item = {
                        let mut st = this
                            .social_presence_state
                            .lock()
                            .unwrap_or_else(|p| p.into_inner());
                        if let Some(item) = st.1.take() {
                            Some(item)
                        } else {
                            st.0 = false;
                            guard.1 = true;
                            None
                        }
                    };
                    let Some(item) = next_item else {
                        break;
                    };
                    let last_401 = this.last_social_401_unix.load(Ordering::Relaxed);
                    if last_401 > 0 && unix_now_secs_social().saturating_sub(last_401) < 120 {
                        let mut st = this
                            .social_presence_state
                            .lock()
                            .unwrap_or_else(|p| p.into_inner());
                        st.1 = None;
                        st.0 = false;
                        guard.1 = true;
                        break;
                    }
                    let Ok((proof, cached)) = this.extract_social_auth() else {
                        let mut st = this
                            .social_presence_state
                            .lock()
                            .unwrap_or_else(|p| p.into_inner());
                        st.1 = None;
                        st.0 = false;
                        guard.1 = true;
                        break;
                    };
                    let res = match item {
                        crate::SocialPresencePending::Track {
                            track,
                            is_playing,
                            position_ms,
                        } => ferric_providers::social::social_update_presence(
                            &proof,
                            cached,
                            &track.id,
                            &track.title,
                            &track.artist,
                            &track.album,
                            track.thumbnail_url.as_deref(),
                            is_playing,
                            position_ms,
                        ),
                        crate::SocialPresencePending::Idle {
                            online,
                            explicit_pause,
                        } => ferric_providers::social::social_update_idle_presence_ex(
                            &proof,
                            cached,
                            online,
                            explicit_pause,
                        ),
                    };
                    match res {
                        Ok(session) => {
                            this.last_social_401_unix.store(0, Ordering::Relaxed);
                            this.store_social_session(session);
                        }
                        Err(err) => {
                            this.notify_if_social_auth_401(&proof, &err);
                        }
                    }
                }
            });
        if spawn_res.is_err() {
            let mut st = self
                .social_presence_state
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            st.0 = false;
        }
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
        let summary = self.finish_social_call(
            &proof,
            ferric_providers::social::social_publish_playlist(
                &proof,
                cached,
                &pl.id,
                &pl.name,
                &pl.description,
                pl.thumbnail_url.as_deref(),
                &shared_tracks,
            ),
        )?;
        self.sink
            .on_toast(format!("Published \"{}\" to Ferric Social", summary.title));
        Ok(summary)
    }

    pub fn social_get_playlist(
        &self,
        playlist_id: String,
        record_save: bool,
    ) -> ControllerResult<ferric_providers::social::SocialSharedPlaylistBundle> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_get_playlist(
            &proof,
            cached,
            &playlist_id,
            record_save,
        );
        self.finish_social_call(&proof, res)
    }

    pub fn social_save_shared_playlist(&self, playlist_id: String) -> ControllerResult<Playlist> {
        let (proof, cached) = self.extract_social_auth()?;
        let bundle = self.finish_social_call(
            &proof,
            ferric_providers::social::social_get_playlist(&proof, cached, &playlist_id, true),
        )?;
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
        let res = ferric_providers::social::social_blend(&proof, cached, &friend_handle);
        self.finish_social_call(&proof, res)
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
        let res =
            ferric_providers::social::social_messages_list(&proof, cached, peer_handle.as_deref());
        self.finish_social_call(&proof, res)
    }

    pub fn social_message_send(&self, req: SocialSendMessageRequest) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_message_send(&proof, cached, &req);
        self.finish_social_unit(&proof, res)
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
        let res = ferric_providers::social::social_jam_create(
            &proof,
            cached,
            &room_name,
            track.as_ref(),
            is_playing,
            pos_ms,
            allow_guest_control,
        );
        self.finish_social_call(&proof, res)
    }

    pub fn social_jam_join(&self, room_code: String) -> ControllerResult<SocialJamRoom> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_jam_join(&proof, cached, &room_code);
        self.finish_social_call(&proof, res)
    }

    pub fn social_jam_state(&self, room_code: String) -> ControllerResult<SocialJamRoom> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_jam_state(&proof, cached, &room_code);
        self.finish_social_call(&proof, res)
    }

    pub fn social_jam_sync(
        &self,
        room_code: String,
        allow_guest_control: Option<bool>,
    ) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let (track, is_playing, pos_ms) = self.current_jam_snapshot();
        let res = ferric_providers::social::social_jam_sync(
            &proof,
            cached,
            &room_code,
            track.as_ref(),
            is_playing,
            pos_ms,
            allow_guest_control,
        );
        self.finish_social_unit(&proof, res)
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
        let res =
            ferric_providers::social::social_jam_queue_add(&proof, cached, &room_code, &chosen);
        self.finish_social_unit(&proof, res)?;
        self.sink
            .on_toast(format!("Added \"{}\" to Jam queue", chosen.title));
        Ok(())
    }

    pub fn social_jam_leave(&self, room_code: String) -> ControllerResult<()> {
        let (proof, cached) = self.extract_social_auth()?;
        let res = ferric_providers::social::social_jam_leave(&proof, cached, &room_code);
        self.finish_social_unit(&proof, res)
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
        if result
            .note
            .as_deref()
            .is_some_and(|n| n.contains("HTTP 401"))
        {
            self.sink.on_spotify_auth_expired();
        }

        if !result.profiles.is_empty()
            && let Ok((proof, cached)) = self.extract_social_auth()
        {
            let sp_ids: Vec<String> = result
                .profiles
                .iter()
                .map(|p| p.user_id.clone())
                .take(100)
                .collect();
            if let Ok((session, ferric_profiles)) =
                ferric_providers::social::social_match_spotify_users(&proof, cached, &sp_ids)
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
        }

        Ok(result)
    }

    /// Spotify-Native Social: search Spotify users directly by name, username, or profile URL
    /// via Pathfinder `searchUsers`, then auto-match against Ferric Social profiles.
    pub fn spotify_search_users(
        &self,
        raw_query: String,
    ) -> ControllerResult<SpotifyFollowsResult> {
        let tok = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            active_spotify_token(&st.accounts)
        }
        .ok_or_else(|| {
            ControllerError::State("Sign in to Spotify first to search Spotify users".to_string())
        })?;
        let mut profiles = match search_spotify_users(&tok, &raw_query) {
            Ok(list) => list,
            Err(SpotifyWebSyncError::AuthExpired) => {
                self.sink.on_spotify_auth_expired();
                return Err(ControllerError::State(
                    "Spotify session expired — refreshing automatically".to_string(),
                ));
            }
            Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                return Err(ControllerError::State(err));
            }
        };

        if !profiles.is_empty()
            && let Ok((proof, cached)) = self.extract_social_auth()
        {
            let sp_ids: Vec<String> = profiles
                .iter()
                .map(|p| p.user_id.clone())
                .take(100)
                .collect();
            if let Ok((session, ferric_profiles)) =
                ferric_providers::social::social_match_spotify_users(&proof, cached, &sp_ids)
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
                for item in &mut profiles {
                    if let Some(fp) = by_sp_id.get(&item.user_id.to_ascii_lowercase()) {
                        item.matched_ferric_handle = Some(fp.handle.clone());
                        item.matched_ferric_display_name = Some(fp.display_name.clone());
                        item.matched_ferric_is_following = fp.is_following;
                        item.matched_ferric_is_friend = fp.is_friend;
                    }
                }
                profiles.sort_by_key(|u| std::cmp::Reverse(u.matched_ferric_handle.is_some()));
            }
        }

        let note = if profiles.is_empty() {
            Some(format!(
                "No Spotify users found for \"{}\". Try a display name or paste open.spotify.com/user/<id>.",
                raw_query.trim()
            ))
        } else {
            None
        };
        Ok(SpotifyFollowsResult { profiles, note })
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
            Ok(mut profile) => {
                if !profile.user_id.trim().is_empty()
                    && let Ok((proof, cached)) = self.extract_social_auth()
                    && let Ok((session, matched)) =
                        ferric_providers::social::social_match_spotify_users(
                            &proof,
                            cached,
                            std::slice::from_ref(&profile.user_id),
                        )
                {
                    self.store_social_session(session);
                    if let Some(fp) = matched.into_iter().find(|p| {
                        p.spotify_user_id
                            .as_deref()
                            .is_some_and(|id| id.eq_ignore_ascii_case(&profile.user_id))
                    }) {
                        profile.matched_ferric_handle = Some(fp.handle);
                        profile.matched_ferric_display_name = Some(fp.display_name);
                    }
                }
                Ok(profile)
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

    /// Spotify-Native Social: follow or unfollow another Spotify user on the signed-in account.
    pub fn spotify_follow_user(&self, raw_user_id: String, follow: bool) -> ControllerResult<()> {
        let (tok, self_sp_id) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            (
                active_spotify_token(&st.accounts),
                st.accounts.spotify_user_id.trim().to_string(),
            )
        };
        let Some(tok) = tok else {
            return Err(ControllerError::State(
                "Sign in to Spotify first to follow Spotify users".to_string(),
            ));
        };
        let target_clean =
            ferric_providers::spotify_web::parse_spotify_user_id(&raw_user_id).unwrap_or_default();
        let self_clean = ferric_providers::spotify_web::parse_spotify_user_id(&self_sp_id)
            .unwrap_or_else(|| self_sp_id.clone());
        if !self_clean.is_empty() && target_clean.eq_ignore_ascii_case(&self_clean) {
            let verb = if follow { "follow" } else { "unfollow" };
            return Err(ControllerError::State(format!(
                "You cannot {verb} your own Spotify account"
            )));
        }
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
            let liked = st.db.list_liked_spotify_ids().unwrap_or_default();
            (tok, liked)
        };
        let clean_pid = clean_spotify_playlist_id(&playlist_id)
            .ok_or_else(|| ControllerError::State("Invalid Spotify playlist ID".to_string()))?
            .to_string();

        let mut followed = false;
        if let Some(ref token) = tok {
            followed = match follow_spotify_playlist(token, &clean_pid, true) {
                Ok(()) => true,
                Err(SpotifyWebSyncError::AuthExpired) => {
                    self.sink.on_spotify_auth_expired();
                    false
                }
                Err(_) => false,
            };
            match fetch_spotify_playlist_by_id(token, &clean_pid, &liked_ids) {
                Ok(mut bundle) if !bundle.tracks.is_empty() => {
                    let ids: Vec<String> = bundle.tracks.iter().map(|t| t.id.clone()).collect();
                    bundle.playlist.id = format!("spotify:playlist:{clean_pid}");
                    if followed {
                        if bundle.playlist.description.trim().is_empty() {
                            bundle.playlist.description = "Spotify playlist".to_string();
                        }
                    } else {
                        // Follow did not land on Spotify (e.g. 429 cooldown); keep as protected
                        // local-only import with `etag = None` so the next Spotify sync won't prune it.
                        bundle.playlist.etag = None;
                        bundle.playlist.description =
                            if bundle.playlist.description.trim().is_empty() {
                                "Imported Spotify playlist".to_string()
                            } else {
                                format!(
                                    "Imported Spotify playlist · {}",
                                    bundle.playlist.description.trim()
                                )
                            };
                    }
                    bundle.playlist.track_count = ids.len();
                    {
                        let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                        st.db.upsert_tracks(&bundle.tracks)?;
                        st.db.upsert_playlist(&bundle.playlist, &ids)?;
                        if followed {
                            st.recently_created_spotify_pl_ids
                                .insert(bundle.playlist.id.clone(), std::time::Instant::now());
                        }
                    }
                    self.sink.on_library_changed();
                    self.sink.on_toast(format!(
                        "Saved \"{}\" ({} songs)",
                        bundle.playlist.name, bundle.playlist.track_count
                    ));
                    return Ok(bundle.playlist);
                }
                Err(SpotifyWebSyncError::AuthExpired) => {
                    self.sink.on_spotify_auth_expired();
                }
                _ => {}
            }
        }

        // Public link fallback (also works if Pathfinder temporarily misses or user is Guest/YTM)
        let url = format!("https://open.spotify.com/playlist/{clean_pid}");
        let (mut playlist, mut tracks) =
            ferric_providers::public_sync::import_spotify_public_url(&url)?;
        playlist.id = format!("spotify:playlist:{clean_pid}");
        for t in &mut tracks {
            if let Some(sid) = t.spotify_id.as_deref() {
                t.id = format!("spotify:{sid}");
                t.liked = liked_ids.contains(sid);
            }
        }
        let ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        playlist.track_count = ids.len();
        if followed {
            if playlist.description.trim().is_empty() {
                playlist.description = "Spotify playlist".to_string();
            }
        } else {
            playlist.etag = None;
            if !playlist.description.starts_with("Imported ") {
                playlist.description = if playlist.description.trim().is_empty() {
                    "Imported Spotify playlist".to_string()
                } else {
                    format!("Imported {}", playlist.description.trim())
                };
            }
        }
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db.upsert_tracks(&tracks)?;
            st.db.upsert_playlist(&playlist, &ids)?;
            if followed {
                st.recently_created_spotify_pl_ids
                    .insert(playlist.id.clone(), std::time::Instant::now());
            }
        }
        self.sink.on_library_changed();
        self.sink.on_toast(format!(
            "Saved \"{}\" ({} songs)",
            playlist.name, playlist.track_count
        ));
        Ok(playlist)
    }
}
