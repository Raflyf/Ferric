//! Account persistence, two-way Spotify/YouTube Music sync, and OpenSubsonic integration.

use crate::types::AccountStatusSnapshot;
use crate::{ControllerError, ControllerResult, FerricController};
use ferric_core::models::{AccountSettings, TrackSource};
use ferric_providers::spotify_web::{SpotifyWebSyncError, sync_spotify_web_catalog};
use ferric_providers::subsonic::{SubsonicCredentials, sync_subsonic_catalog};
use ferric_providers::ytmusic::{YtmSession, fetch_account_library};
use std::collections::HashMap;
use std::sync::Arc;
use std::sync::atomic::Ordering;
use std::thread;
use std::time::{Duration, Instant};

pub(crate) fn account_status_from_settings(a: &AccountSettings) -> AccountStatusSnapshot {
    let spotify_connected = a.spotify_web_connected || a.spotify_connected;
    let spotify_user_name = if !a.spotify_web_user_name.is_empty() {
        a.spotify_web_user_name.clone()
    } else {
        a.spotify_user_name.clone()
    };
    AccountStatusSnapshot {
        spotify_connected,
        spotify_user_name,
        spotify_user_id: a.spotify_user_id.clone(),
        spotify_playlist_count: a.spotify_playlist_count,
        spotify_liked_count: a.spotify_liked_count,
        spotify_web_expires_at_ms: a.spotify_web_expires_at_ms,
        youtube_connected: a.youtube_connected,
        youtube_channel_name: a.youtube_channel_name.clone(),
        youtube_account_id: a.youtube_account_id.clone(),
        youtube_playlist_count: a.youtube_playlist_count,
        subsonic_connected: a.subsonic_connected,
        subsonic_url: a.subsonic_url.clone(),
        subsonic_username: a.subsonic_username.clone(),
    }
}

pub(crate) fn active_spotify_token(a: &AccountSettings) -> Option<String> {
    if a.spotify_web_connected && !a.spotify_web_access_token.trim().is_empty() {
        Some(a.spotify_web_access_token.clone())
    } else if a.spotify_connected && !a.spotify_access_token.trim().is_empty() {
        Some(a.spotify_access_token.clone())
    } else {
        None
    }
}

pub(crate) fn active_ytm_session(a: &AccountSettings) -> YtmSession {
    if a.youtube_connected && !a.youtube_cookie.is_empty() && !a.youtube_sapisid.is_empty() {
        YtmSession {
            cookie: a.youtube_cookie.clone(),
            sapisid: a.youtube_sapisid.clone(),
            visitor_data: a.youtube_visitor_data.clone(),
        }
    } else {
        YtmSession::guest(a.youtube_visitor_data.clone())
    }
}

impl FerricController {
    #[must_use]
    pub fn get_account_status(&self) -> AccountStatusSnapshot {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        account_status_from_settings(&st.accounts)
    }

    /// Recover the persisted encrypted Spotify `sp_dc` cookie from SQLite/Keystore for silent
    /// WebView session refresh (e.g. after app restarts or OS WebView cookie eviction).
    #[must_use]
    pub fn get_spotify_web_cookie_for_refresh(&self) -> Option<String> {
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        let raw = st.accounts.spotify_web_cookie.trim();
        if raw.is_empty() {
            None
        } else {
            Some(raw.to_string())
        }
    }

    /// Record the Spotify Web Player access token expiration timestamp (Unix epoch milliseconds).
    pub fn set_spotify_web_expiry_ms(&self, expires_at_ms: i64) -> ControllerResult<()> {
        let status = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.accounts.spotify_web_expires_at_ms = expires_at_ms.max(0);
            st.db.save_accounts(&st.accounts)?;
            account_status_from_settings(&st.accounts)
        };
        self.sink.on_accounts_changed(status);
        Ok(())
    }

    /// Persist a Spotify Web Player session (from isolated WebView sign-in or silent refresh)
    /// and optionally trigger an immediate catalog sync.
    pub fn set_spotify_session(
        self: &Arc<Self>,
        access_token: String,
        cookie: String,
        user_name: String,
        user_id: String,
        trigger_sync: bool,
    ) -> ControllerResult<()> {
        let clean_token = access_token.trim().to_string();
        if clean_token.is_empty() {
            return Err(ControllerError::State(
                "Spotify access token cannot be empty".to_string(),
            ));
        }
        let default_expiry_ms = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64 + 55 * 60 * 1000)
            .unwrap_or(0);
        let (status, expected_gen, drain_sp_uid, pending_unfollows, pending_pushes) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.spotify_auth_gen = st.spotify_auth_gen.wrapping_add(1);
            st.accounts.spotify_web_connected = true;
            st.accounts.spotify_web_access_token = clean_token.clone();
            st.accounts.spotify_web_expires_at_ms = default_expiry_ms;
            st.cloud_sync_session = None;
            if !cookie.trim().is_empty() {
                st.accounts.spotify_web_cookie = cookie.trim().to_string();
            }
            if !user_name.trim().is_empty() {
                st.accounts.spotify_web_user_name = user_name.trim().to_string();
            }
            if !user_id.trim().is_empty() {
                let next_uid = user_id.trim();
                let switched = !st.accounts.spotify_user_id.trim().is_empty()
                    && !st
                        .accounts
                        .spotify_user_id
                        .trim()
                        .eq_ignore_ascii_case(next_uid);
                if switched {
                    st.pending_spotify_unfollow_ids.clear();
                    st.pending_spotify_push_ids.clear();
                    st.pending_spotify_retry_counts.clear();
                    st.recently_deleted_spotify_pl_ids.clear();
                    st.recently_created_spotify_pl_ids.clear();
                }
                st.accounts.spotify_user_id = next_uid.to_string();
                let _ = st
                    .db
                    .claim_guest_play_history(&format!("spotify:{next_uid}"));
            }
            st.db.save_accounts(&st.accounts)?;
            let unfollows = std::mem::take(&mut st.pending_spotify_unfollow_ids);
            let pushes = std::mem::take(&mut st.pending_spotify_push_ids);
            let now_drain = Instant::now();
            for pid in &unfollows {
                st.recently_deleted_spotify_pl_ids
                    .insert(pid.clone(), now_drain);
            }
            if unfollows.is_empty() && pushes.is_empty() {
                st.pending_spotify_retry_counts.clear();
            }
            (
                account_status_from_settings(&st.accounts),
                st.spotify_auth_gen,
                st.accounts.spotify_user_id.trim().to_string(),
                unfollows,
                pushes,
            )
        };
        self.last_social_401_unix.store(0, Ordering::Relaxed);
        self.sink.on_accounts_changed(status);
        self.sync_connect_accounts();
        if !pending_unfollows.is_empty() || !pending_pushes.is_empty() {
            let tok = clean_token;
            let this = Arc::clone(self);
            let _ = thread::Builder::new()
                .name("ferric-sp-drain".to_string())
                .spawn(move || {
                    let is_gen_current = || {
                        if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                            return false;
                        }
                        let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                        st.spotify_auth_gen == expected_gen
                            && (st.accounts.spotify_web_connected || st.accounts.spotify_connected)
                    };
                    let requeue_if_same_account =
                        |rem_unfollows: &[String], rem_pushes: &[String]| {
                            if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                                return;
                            }
                            let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                            let cur_uid = st.accounts.spotify_user_id.trim();
                            let same_acct = (st.accounts.spotify_web_connected
                                || st.accounts.spotify_connected)
                                && (drain_sp_uid.is_empty()
                                    || cur_uid.is_empty()
                                    || cur_uid.eq_ignore_ascii_case(&drain_sp_uid));
                            if same_acct {
                                let now_rq = Instant::now();
                                for rem in rem_unfollows {
                                    if !st.pending_spotify_unfollow_ids.contains(rem) {
                                        st.pending_spotify_unfollow_ids.push(rem.clone());
                                    }
                                    st.recently_deleted_spotify_pl_ids
                                        .insert(rem.clone(), now_rq);
                                }
                                for rem_pl in rem_pushes {
                                    if !st.pending_spotify_push_ids.contains(rem_pl) {
                                        st.pending_spotify_push_ids.push(rem_pl.clone());
                                    }
                                }
                            }
                        };
                    for (idx, pid) in pending_unfollows.iter().enumerate() {
                        if !is_gen_current() {
                            requeue_if_same_account(&pending_unfollows[idx..], &pending_pushes);
                            return;
                        }
                        match ferric_providers::spotify_web::unfollow_spotify_playlist(&tok, pid) {
                            Ok(()) => {
                                let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                if st.spotify_auth_gen == expected_gen {
                                    st.pending_spotify_retry_counts.remove(pid);
                                    st.recently_deleted_spotify_pl_ids
                                        .insert(pid.clone(), Instant::now());
                                }
                            }
                            Err(
                                ferric_providers::spotify_web::SpotifyWebSyncError::AuthExpired,
                            ) => {
                                {
                                    let mut st =
                                        this.state.lock().unwrap_or_else(|p| p.into_inner());
                                    if st.spotify_auth_gen == expected_gen {
                                        // Failing item hit retry budget: drop its retry entry so
                                        // future deletes work; re-queue untouched tail items cleanly.
                                        st.pending_spotify_retry_counts.remove(pid);
                                        for rem in &pending_unfollows[idx + 1..] {
                                            if !st.pending_spotify_unfollow_ids.contains(rem) {
                                                st.pending_spotify_unfollow_ids.push(rem.clone());
                                            }
                                            st.recently_deleted_spotify_pl_ids
                                                .insert(rem.clone(), Instant::now());
                                        }
                                        for pl_id in &pending_pushes {
                                            if !st.pending_spotify_push_ids.contains(pl_id) {
                                                st.pending_spotify_push_ids.push(pl_id.clone());
                                            }
                                        }
                                    }
                                }
                                if is_gen_current() {
                                    this.sink.on_spotify_auth_expired();
                                }
                                return;
                            }
                            Err(
                                ferric_providers::spotify_web::SpotifyWebSyncError::FallbackToRest(
                                    msg,
                                ),
                            ) => {
                                {
                                    let mut st =
                                        this.state.lock().unwrap_or_else(|p| p.into_inner());
                                    if st.spotify_auth_gen == expected_gen {
                                        st.pending_spotify_retry_counts.remove(pid);
                                    }
                                }
                                if is_gen_current() {
                                    this.sink.on_toast(format!(
                                        "Could not remove deleted playlist from Spotify: {msg}"
                                    ));
                                }
                            }
                        }
                    }
                    for (j, pl_id) in pending_pushes.iter().enumerate() {
                        if !is_gen_current() {
                            requeue_if_same_account(&[], &pending_pushes[j..]);
                            return;
                        }
                        this.push_local_playlist_to_cloud_sync(pl_id.clone());
                    }
                    if trigger_sync && is_gen_current() {
                        this.sync_spotify_account();
                    }
                });
        } else if trigger_sync {
            self.sync_spotify_account();
        }
        Ok(())
    }

    /// Synchronize Spotify Liked Songs and playlists off the main thread.
    pub fn sync_spotify_account(self: &Arc<Self>) {
        {
            let mut sync_st = self
                .spotify_sync_state
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            if sync_st.0 {
                sync_st.1 = true;
                return;
            }
            sync_st.0 = true;
            sync_st.1 = false;
        }

        struct SpotifySyncGuard(Arc<FerricController>, bool);
        impl Drop for SpotifySyncGuard {
            fn drop(&mut self) {
                if !self.1 {
                    let mut sync_st = self
                        .0
                        .spotify_sync_state
                        .lock()
                        .unwrap_or_else(|p| p.into_inner());
                    sync_st.0 = false;
                    sync_st.1 = false;
                }
            }
        }

        let this = Arc::clone(self);
        let spawn_res = thread::Builder::new()
            .name("ferric-sp-sync".to_string())
            .spawn(move || {
                let mut guard = SpotifySyncGuard(Arc::clone(&this), false);
                let mut first_pass = true;
                loop {
                    if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                        break;
                    }
                    let maybe_sync = {
                        let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                        active_spotify_token(&st.accounts).map(|tok| {
                            let mut map = HashMap::new();
                            if let Ok(pls) = st.db.list_playlists() {
                                for pl in pls {
                                    if let Some(etag) = pl.etag {
                                        map.insert(pl.id, etag);
                                    }
                                }
                            }
                            (tok, map, st.spotify_auth_gen)
                        })
                    };
                    let Some((token, snapshots, expected_gen)) = maybe_sync else {
                        if first_pass {
                            this.sink.on_toast("Sign in to Spotify first".to_string());
                        }
                        break;
                    };
                    first_pass = false;
                    match sync_spotify_web_catalog(&token, &snapshots) {
                        Ok(report) => {
                            let status_opt = {
                                let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                                    || st.spotify_auth_gen != expected_gen
                                    || (!st.accounts.spotify_web_connected
                                        && !st.accounts.spotify_connected)
                                {
                                    None
                                } else {
                                    let _ = st.db.delete_demo_tracks();
                                    let _ = st.db.upsert_tracks(&report.liked_tracks);
                                    if report.rate_limited_skipped == 0 {
                                        let active_liked_sp: std::collections::HashSet<&str> =
                                            report
                                                .liked_tracks
                                                .iter()
                                                .filter_map(|t| t.spotify_id.as_deref())
                                                .collect();
                                        if let Ok(liked_rows) = st.db.list_liked_tracks() {
                                            let unliked_ids: Vec<String> = liked_rows
                                                .into_iter()
                                                .filter(|t| {
                                                    t.source == TrackSource::Spotify
                                                        && t.spotify_id.as_deref().is_some_and(
                                                            |sid| !active_liked_sp.contains(sid),
                                                        )
                                                })
                                                .map(|t| t.id)
                                                .collect();
                                            if !unliked_ids.is_empty() {
                                                let _ = st
                                                    .db
                                                    .set_tracks_liked_batch(&unliked_ids, false);
                                            }
                                        }
                                    }
                                    let now = Instant::now();
                                    st.recently_created_spotify_pl_ids
                                        .retain(|_, ts| now.duration_since(*ts) < Duration::from_secs(90));
                                    st.recently_deleted_spotify_pl_ids
                                        .retain(|_, ts| now.duration_since(*ts) < Duration::from_secs(90));
                                    let existing_pl_ids: std::collections::HashSet<String> = st
                                        .db
                                        .list_playlists()
                                        .unwrap_or_default()
                                        .into_iter()
                                        .map(|p| p.id)
                                        .collect();
                                    if report.playlists_list_complete {
                                        let active_pl_ids: std::collections::HashSet<&str> = report
                                            .active_playlist_ids
                                            .iter()
                                            .map(String::as_str)
                                            .collect();
                                        if let Ok(existing_pls) = st.db.list_playlists() {
                                            for pl in existing_pls {
                                                if pl.source == TrackSource::Spotify
                                                    && (pl.id.starts_with("spotify:playlist:")
                                                        || pl.id.starts_with(
                                                            "spotify:premium:playlist:",
                                                        ))
                                                    && !crate::library::is_local_only_imported_playlist(&pl)
                                                    && !st.recently_created_spotify_pl_ids.contains_key(&pl.id)
                                                    && !active_pl_ids.contains(pl.id.as_str())
                                                {
                                                    let _ = st.db.delete_playlist(&pl.id);
                                                }
                                            }
                                        }
                                    }
                                    let base_ms = std::time::SystemTime::now()
                                        .duration_since(std::time::UNIX_EPOCH)
                                        .map(|d| d.as_millis() as i64)
                                        .unwrap_or(0);
                                    let pl_len = report.playlists.len() as i64;
                                    let mut newly_inserted_pl_ids: std::collections::HashSet<String> =
                                        std::collections::HashSet::new();
                                    // Upsert oldest -> newest so `ORDER BY created_at DESC` matches
                                    // Spotify's newest-first rootlist order (`addFirst: true` at top).
                                    for (rev_idx, bundle) in report.playlists.iter().rev().enumerate() {
                                        if st
                                            .recently_deleted_spotify_pl_ids
                                            .contains_key(&bundle.playlist.id)
                                            || st
                                                .pending_spotify_unfollow_ids
                                                .iter()
                                                .any(|id| id == &bundle.playlist.id)
                                        {
                                            continue;
                                        }
                                        if !existing_pl_ids.contains(&bundle.playlist.id) {
                                            newly_inserted_pl_ids.insert(bundle.playlist.id.clone());
                                        }
                                        let _ = st.db.upsert_tracks(&bundle.tracks);
                                        let ids: Vec<String> =
                                            bundle.tracks.iter().map(|t| t.id.clone()).collect();
                                        let ts_ms = base_ms - pl_len + 1 + (rev_idx as i64);
                                        let _ = st.db.upsert_playlist_with_created_at(
                                            &bundle.playlist,
                                            &ids,
                                            ts_ms,
                                        );
                                    }
                                    if report.playlists_list_complete {
                                        let _ = st.db.align_synced_playlist_order(
                                            &report.active_playlist_ids,
                                            &newly_inserted_pl_ids,
                                        );
                                    }
                                    let _ = st.db.match_cloud_tracks_to_local();

                                    if !report.display_name.trim().is_empty() {
                                        st.accounts.spotify_web_user_name =
                                            report.display_name.clone();
                                    }
                                    if !report.account_id.trim().is_empty() {
                                        st.accounts.spotify_user_id = report.account_id.clone();
                                        let _ = st.db.claim_guest_play_history(&format!(
                                            "spotify:{}",
                                            report.account_id.trim()
                                        ));
                                    }
                                    let total_playlists =
                                        report.playlists.len() + report.etag_skipped;
                                    st.accounts.spotify_web_connected = true;
                                    st.accounts.spotify_liked_count = report.liked_tracks.len();
                                    st.accounts.spotify_playlist_count = total_playlists;
                                    let _ = st.db.save_accounts(&st.accounts);
                                    Some(account_status_from_settings(&st.accounts))
                                }
                            };
                            if let Some(status) = status_opt {
                                this.sink.on_accounts_changed(status);
                                this.sync_connect_accounts();
                                this.sink.on_library_changed();
                                this.trigger_cloud_history_sync(true, false);
                                this.sink.on_toast(format!(
                                    "Spotify synced: {} playlists, {} liked songs",
                                    report.playlists.len() + report.etag_skipped,
                                    report.liked_tracks.len()
                                ));
                            }
                        }
                        Err(SpotifyWebSyncError::AuthExpired) => {
                            let is_current = {
                                let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                !this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                                    && st.spotify_auth_gen == expected_gen
                            };
                            if is_current {
                                this.sink.on_spotify_auth_expired();
                                this.sink.on_toast(
                                    "Spotify token expired; refreshing session in background..."
                                        .to_string(),
                                );
                            }
                        }
                        Err(SpotifyWebSyncError::FallbackToRest(msg)) => {
                            let is_current = {
                                let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                !this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                                    && st.spotify_auth_gen == expected_gen
                            };
                            if is_current {
                                this.sink.on_toast(ferric_core::errors::humanize_error(
                                    &msg,
                                    Some("sync Spotify"),
                                ));
                            }
                        }
                    }

                    let rerun = {
                        let mut sync_st = this
                            .spotify_sync_state
                            .lock()
                            .unwrap_or_else(|p| p.into_inner());
                        if sync_st.1 && !this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                            sync_st.1 = false;
                            true
                        } else {
                            sync_st.0 = false;
                            guard.1 = true;
                            false
                        }
                    };
                    if !rerun {
                        break;
                    }
                }
            });
        if spawn_res.is_err() {
            let mut sync_st = self
                .spotify_sync_state
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            sync_st.0 = false;
            sync_st.1 = false;
        }
    }

    pub fn logout_spotify(&self) -> ControllerResult<()> {
        let status = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.spotify_auth_gen = st.spotify_auth_gen.wrapping_add(1);
            st.accounts.zeroize_spotify_direct_secrets();
            st.accounts.zeroize_spotify_web_secrets();
            st.accounts.spotify_connected = false;
            st.accounts.spotify_web_connected = false;
            st.accounts.spotify_user_name.clear();
            st.accounts.spotify_web_user_name.clear();
            st.accounts.spotify_user_id.clear();
            st.accounts.spotify_playlist_count = 0;
            st.accounts.spotify_liked_count = 0;
            st.cloud_sync_session = None;
            st.pending_spotify_unfollow_ids.clear();
            st.pending_spotify_push_ids.clear();
            st.pending_spotify_retry_counts.clear();
            st.in_flight_playlist_pushes.clear();
            st.recently_deleted_spotify_pl_ids.clear();
            st.recently_created_spotify_pl_ids.clear();
            let _ = st.db.delete_spotify_synced_playlists();
            st.db.save_accounts(&st.accounts)?;
            account_status_from_settings(&st.accounts)
        };
        self.sink.on_accounts_changed(status);
        self.sync_connect_accounts();
        self.sink.on_library_changed();
        self.sink.on_toast("Signed out of Spotify".to_string());
        Ok(())
    }

    /// Persist a Google / YouTube Music WebView cookie session and sync library.
    pub fn set_ytm_session(
        self: &Arc<Self>,
        cookie: String,
        sapisid: String,
        visitor_data: String,
        channel_name: String,
        account_id: String,
    ) -> ControllerResult<()> {
        let clean_cookie = cookie.trim().to_string();
        let clean_sapisid = if sapisid.trim().is_empty() {
            ferric_providers::ytmusic::extract_sapisid_from_cookie(&clean_cookie)
                .unwrap_or_default()
        } else {
            sapisid.trim().to_string()
        };
        if clean_cookie.is_empty() || clean_sapisid.is_empty() {
            return Err(ControllerError::State(
                "YouTube Music session requires valid SAPISID cookie".to_string(),
            ));
        }
        let status = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.ytm_auth_gen = st.ytm_auth_gen.wrapping_add(1);
            st.accounts.youtube_connected = true;
            st.accounts.youtube_cookie = clean_cookie;
            st.accounts.youtube_sapisid = clean_sapisid;
            st.cloud_sync_session = None;
            if !visitor_data.trim().is_empty() {
                st.accounts.youtube_visitor_data = visitor_data.trim().to_string();
            }
            if !channel_name.trim().is_empty() {
                st.accounts.youtube_channel_name = channel_name.trim().to_string();
            }
            if !account_id.trim().is_empty() {
                st.accounts.youtube_account_id = account_id.trim().to_string();
            }
            st.db.save_accounts(&st.accounts)?;
            account_status_from_settings(&st.accounts)
        };
        self.last_social_401_unix.store(0, Ordering::Relaxed);
        ferric_providers::ytmusic::reset_visionos_auth_flag();
        self.sink.on_accounts_changed(status);
        self.sync_connect_accounts();
        self.sync_ytm_account();
        Ok(())
    }

    /// Synchronize YouTube Music Liked Songs, playlists, and stable `youtube_account_id`.
    pub fn sync_ytm_account(self: &Arc<Self>) {
        {
            let mut sync_st = self
                .ytm_sync_state
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            if sync_st.0 {
                sync_st.1 = true;
                return;
            }
            sync_st.0 = true;
            sync_st.1 = false;
        }

        struct YtmSyncGuard(Arc<FerricController>, bool);
        impl Drop for YtmSyncGuard {
            fn drop(&mut self) {
                if !self.1 {
                    let mut sync_st = self
                        .0
                        .ytm_sync_state
                        .lock()
                        .unwrap_or_else(|p| p.into_inner());
                    sync_st.0 = false;
                    sync_st.1 = false;
                }
            }
        }

        let this = Arc::clone(self);
        let spawn_res = thread::Builder::new()
            .name("ferric-ytm-sync".to_string())
            .spawn(move || {
                let mut guard = YtmSyncGuard(Arc::clone(&this), false);
                let mut first_pass = true;
                loop {
                    if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                        break;
                    }
                    let (session, expected_gen) = {
                        let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                        (active_ytm_session(&st.accounts), st.ytm_auth_gen)
                    };
                    if !session.is_signed_in() {
                        if first_pass {
                            this.sink
                                .on_toast("Sign in to YouTube Music first".to_string());
                        }
                        break;
                    }
                    first_pass = false;
                    match fetch_account_library(&session) {
                        Ok(lib) => {
                            let pl_count = lib.playlists.len();
                            let liked_count = lib.liked_tracks.len();
                            let status_opt = {
                                let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                                    || st.ytm_auth_gen != expected_gen
                                    || !st.accounts.youtube_connected
                                {
                                    None
                                } else {
                                    let _ = st.db.delete_demo_tracks();
                                    let _ = st.db.upsert_tracks(&lib.liked_tracks);
                                    if lib.liked_complete && !lib.liked_tracks.is_empty() {
                                        let active_yt_vids: std::collections::HashSet<&str> = lib
                                            .liked_tracks
                                            .iter()
                                            .filter_map(|t| t.youtube_video_id.as_deref())
                                            .collect();
                                        if let Ok(liked_rows) = st.db.list_liked_tracks() {
                                            let unliked_ids: Vec<String> = liked_rows
                                                .into_iter()
                                                .filter(|t| {
                                                    t.source == TrackSource::YouTubeMusic
                                                        && t.youtube_video_id
                                                            .as_deref()
                                                            .is_some_and(|vid| {
                                                                !active_yt_vids.contains(vid)
                                                            })
                                                })
                                                .map(|t| t.id)
                                                .collect();
                                            if !unliked_ids.is_empty() {
                                                let _ = st
                                                    .db
                                                    .set_tracks_liked_batch(&unliked_ids, false);
                                            }
                                        }
                                    }
                                    if lib.playlists_complete && !lib.playlists.is_empty() {
                                        let active_ytm_pls: std::collections::HashSet<&str> = lib
                                            .playlists
                                            .iter()
                                            .map(|(pl, _)| pl.id.as_str())
                                            .collect();
                                        if let Ok(existing_pls) = st.db.list_playlists() {
                                            for pl in existing_pls {
                                                if pl.source == TrackSource::YouTubeMusic
                                                    && (pl.id.starts_with("ytm:pl:")
                                                        || pl
                                                            .id
                                                            .starts_with("ytmusic:playlist:"))
                                                    && !pl.description.starts_with("Imported ")
                                                    && !active_ytm_pls.contains(pl.id.as_str())
                                                {
                                                    let _ = st.db.delete_playlist(&pl.id);
                                                }
                                            }
                                        }
                                    }
                                    let existing_ytm_ids: std::collections::HashSet<String> = st
                                        .db
                                        .list_playlists()
                                        .unwrap_or_default()
                                        .into_iter()
                                        .map(|p| p.id)
                                        .collect();
                                    let base_ms = std::time::SystemTime::now()
                                        .duration_since(std::time::UNIX_EPOCH)
                                        .map(|d| d.as_millis() as i64)
                                        .unwrap_or(0);
                                    let ytm_len = lib.playlists.len() as i64;
                                    let mut newly_inserted_ytm_ids: std::collections::HashSet<String> =
                                        std::collections::HashSet::new();
                                    for (rev_idx, (pl, tracks)) in lib.playlists.iter().rev().enumerate() {
                                        if !existing_ytm_ids.contains(&pl.id) {
                                            newly_inserted_ytm_ids.insert(pl.id.clone());
                                        }
                                        let _ = st.db.upsert_tracks(tracks);
                                        let ids: Vec<String> =
                                            tracks.iter().map(|t| t.id.clone()).collect();
                                        let ts_ms = base_ms - ytm_len + 1 + (rev_idx as i64);
                                        let _ = st.db.upsert_playlist_with_created_at(pl, &ids, ts_ms);
                                    }
                                    if lib.playlists_complete && !lib.playlists.is_empty() {
                                        let ordered_ytm_ids: Vec<String> =
                                            lib.playlists.iter().map(|(pl, _)| pl.id.clone()).collect();
                                        let _ = st.db.align_synced_playlist_order(
                                            &ordered_ytm_ids,
                                            &newly_inserted_ytm_ids,
                                        );
                                    }
                                    let _ = st.db.match_cloud_tracks_to_local();

                                    if !lib.display_name.trim().is_empty() {
                                        st.accounts.youtube_channel_name = lib.display_name;
                                    }
                                    if !lib.account_id.trim().is_empty() {
                                        let _ = st.db.claim_guest_play_history(&format!(
                                            "ytm:{}",
                                            lib.account_id.trim()
                                        ));
                                        st.accounts.youtube_account_id = lib.account_id;
                                    }
                                    if !lib.visitor_data.trim().is_empty() {
                                        st.accounts.youtube_visitor_data = lib.visitor_data;
                                    }
                                    st.accounts.youtube_connected = true;
                                    st.accounts.youtube_playlist_count = pl_count;
                                    let _ = st.db.save_accounts(&st.accounts);
                                    Some(account_status_from_settings(&st.accounts))
                                }
                            };
                            if let Some(status) = status_opt {
                                this.sink.on_accounts_changed(status);
                                this.sync_connect_accounts();
                                this.sink.on_library_changed();
                                this.trigger_cloud_history_sync(true, false);
                                this.sink.on_toast(format!(
                                    "YouTube Music synced: {pl_count} playlists, {liked_count} liked songs"
                                ));
                            }
                        }
                        Err(err) => {
                            let is_current = {
                                let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                                !this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                                    && st.ytm_auth_gen == expected_gen
                            };
                            if is_current {
                                this.sink.on_toast(ferric_core::errors::humanize_error(
                                    &err.to_string(),
                                    Some("sync YouTube Music"),
                                ));
                            }
                        }
                    }

                    let rerun = {
                        let mut sync_st = this
                            .ytm_sync_state
                            .lock()
                            .unwrap_or_else(|p| p.into_inner());
                        if sync_st.1 && !this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                            sync_st.1 = false;
                            true
                        } else {
                            sync_st.0 = false;
                            guard.1 = true;
                            false
                        }
                    };
                    if !rerun {
                        break;
                    }
                }
            });
        if spawn_res.is_err() {
            let mut sync_st = self
                .ytm_sync_state
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            sync_st.0 = false;
            sync_st.1 = false;
        }
    }

    pub fn logout_ytm(&self) -> ControllerResult<()> {
        let status = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.ytm_auth_gen = st.ytm_auth_gen.wrapping_add(1);
            st.accounts.zeroize_youtube_secrets();
            st.accounts.youtube_connected = false;
            st.accounts.youtube_channel_name.clear();
            st.accounts.youtube_account_id.clear();
            st.accounts.youtube_playlist_count = 0;
            st.cloud_sync_session = None;
            let _ = st.db.delete_account_synced_playlists();
            st.db.save_accounts(&st.accounts)?;
            account_status_from_settings(&st.accounts)
        };
        ferric_providers::ytmusic::reset_visionos_auth_flag();
        self.sink.on_accounts_changed(status);
        self.sync_connect_accounts();
        self.sink.on_library_changed();
        self.sink
            .on_toast("Signed out of YouTube Music".to_string());
        Ok(())
    }

    /// Save OpenSubsonic/Navidrome credentials and synchronize catalog + playlists off-thread.
    pub fn sync_subsonic(
        self: &Arc<Self>,
        base_url: String,
        username: String,
        password: String,
    ) -> ControllerResult<()> {
        let clean_url = base_url.trim().trim_end_matches('/').to_string();
        let clean_user = username.trim().to_string();
        let (resolved_password, expected_gen, prev_url) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let resolved = if password.is_empty() {
                if st.accounts.subsonic_connected
                    && !st.accounts.subsonic_password.is_empty()
                    && st.accounts.subsonic_url == clean_url
                    && st.accounts.subsonic_username == clean_user
                {
                    st.accounts.subsonic_password.clone()
                } else {
                    String::new()
                }
            } else {
                password
            };
            if clean_url.is_empty() || clean_user.is_empty() || resolved.is_empty() {
                return Err(ControllerError::State(
                    "Subsonic URL, username, and password are required".to_string(),
                ));
            }
            st.subsonic_auth_gen = st.subsonic_auth_gen.wrapping_add(1);
            let old_url = st
                .accounts
                .subsonic_url
                .trim()
                .trim_end_matches('/')
                .to_string();
            (resolved, st.subsonic_auth_gen, old_url)
        };

        let creds = SubsonicCredentials {
            base_url: clean_url.clone(),
            username: clean_user.clone(),
            password: resolved_password.clone(),
        };
        let this = Arc::clone(self);
        let _ = thread::Builder::new()
            .name("ferric-subsonic-sync".to_string())
            .spawn(move || match sync_subsonic_catalog(&creds) {
                Ok((tracks, bundles)) => {
                    let song_count = tracks.len();
                    let pl_count = bundles.len();
                    let status_opt = {
                        let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                        if this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                            || st.subsonic_auth_gen != expected_gen
                        {
                            None
                        } else {
                            if !prev_url.is_empty() && !prev_url.eq_ignore_ascii_case(&clean_url) {
                                let sub_paths =
                                    st.db.list_subsonic_offline_paths().unwrap_or_default();
                                crate::offline::remove_offline_files_in_dir(
                                    &crate::offline::offline_dir_for(&this.cfg.data_dir),
                                    &sub_paths,
                                );
                                let _ = st.db.delete_subsonic_data();
                            }
                            let _ = st.db.delete_demo_tracks();
                            let _ = st.db.upsert_tracks(&tracks);
                            for bundle in &bundles {
                                let _ = st.db.upsert_tracks(&bundle.tracks);
                                let ids: Vec<String> =
                                    bundle.tracks.iter().map(|t| t.id.clone()).collect();
                                let _ = st.db.upsert_playlist(&bundle.playlist, &ids);
                            }
                            st.accounts.subsonic_url = clean_url;
                            st.accounts.subsonic_username = clean_user;
                            st.accounts.subsonic_password = resolved_password;
                            st.accounts.subsonic_connected = true;
                            let _ = st.db.save_accounts(&st.accounts);
                            Some(account_status_from_settings(&st.accounts))
                        }
                    };
                    if let Some(status) = status_opt {
                        this.sink.on_accounts_changed(status);
                        this.sync_connect_accounts();
                        this.sink.on_library_changed();
                        this.trigger_cloud_history_sync(true, false);
                        this.sink.on_toast(format!(
                            "Subsonic synced: {song_count} songs, {pl_count} playlists"
                        ));
                    }
                }
                Err(err) => {
                    let is_current = {
                        let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                        !this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                            && st.subsonic_auth_gen == expected_gen
                    };
                    if is_current {
                        this.sink.on_toast(ferric_core::errors::humanize_error(
                            &err.to_string(),
                            Some("connect to Subsonic"),
                        ));
                    }
                }
            });
        Ok(())
    }

    pub fn logout_subsonic(&self) -> ControllerResult<()> {
        let status = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.subsonic_auth_gen = st.subsonic_auth_gen.wrapping_add(1);
            let sub_paths = st.db.list_subsonic_offline_paths().unwrap_or_default();
            crate::offline::remove_offline_files_in_dir(
                &crate::offline::offline_dir_for(&self.cfg.data_dir),
                &sub_paths,
            );
            let _ = st.db.delete_subsonic_data();
            st.accounts.zeroize_subsonic_secrets();
            st.accounts.subsonic_connected = false;
            st.accounts.subsonic_url.clear();
            st.accounts.subsonic_username.clear();
            st.db.save_accounts(&st.accounts)?;
            account_status_from_settings(&st.accounts)
        };
        self.sink.on_accounts_changed(status);
        self.sink.on_library_changed();
        self.sink
            .on_toast("Disconnected Subsonic server".to_string());
        Ok(())
    }
}
