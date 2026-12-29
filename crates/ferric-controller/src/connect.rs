//! Zero-Pairing Ferric Connect bridge for [`crate::FerricController`].

use crate::FerricController;
use ferric_audio::engine::EngineCommand;
use ferric_core::db::PairedDeviceRow;
use ferric_core::models::{Track, TrackSource};
use ferric_sync::{
    ConnectConfig, ConnectEngine, ConnectEvent, ConnectSnapshot, DeviceKind, LocalPlaybackSnapshot,
    QrMatrix, QueueEntry, RemoteAction, SessionState, TrustedDeviceInfo, TrustedDeviceRecord,
    hex_decode_32, hex_encode, pair_key_fingerprint,
};
use std::collections::HashMap;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Weak};
use std::time::{SystemTime, UNIX_EPOCH};

fn unix_now_utc_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

impl FerricController {
    pub(crate) fn start_connect_engine(self: &Arc<Self>) {
        if !self.cfg.enable_connect {
            return;
        }
        let (enabled, trusted_devices) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let trusted = st
                .db
                .list_paired_devices()
                .unwrap_or_default()
                .into_iter()
                .filter_map(|row| {
                    let pair_key = hex_decode_32(&row.pair_key_hex)?;
                    Some(TrustedDeviceRecord {
                        device_id: row.device_id.clone(),
                        device_name: row.device_name.clone(),
                        device_kind: DeviceKind::parse(&row.device_kind),
                        pair_key,
                        trusted_at_utc: row.trusted_at_utc,
                    })
                })
                .collect::<Vec<_>>();
            (st.connect_enabled, trusted)
        };
        if !enabled {
            return;
        }
        {
            let guard = self.connect.lock().unwrap_or_else(|p| p.into_inner());
            if guard.is_some() {
                return;
            }
        }
        let weak: Weak<Self> = Arc::downgrade(self);
        let cfg = ConnectConfig {
            device_id: self.cfg.device_id.clone(),
            device_name: self.cfg.device_name.clone(),
            device_kind: self.cfg.device_kind,
            bind_ephemeral_udp: self.cfg.headless_audio,
            trusted_devices,
            require_device_approval: true,
        };
        let on_event = Arc::new(move |ev: ConnectEvent| {
            let Some(ctrl) = weak.upgrade() else {
                return;
            };
            ctrl.handle_connect_event(ev);
        });
        if let Ok(engine) = ConnectEngine::start(cfg, on_event) {
            let engine = Arc::new(engine);
            {
                let mut slot = self.connect.lock().unwrap_or_else(|p| p.into_inner());
                if slot.is_some() {
                    drop(slot);
                    engine.shutdown();
                    return;
                }
                *slot = Some(Arc::clone(&engine));
            }
            self.sync_connect_accounts();
            self.push_connect_playback_snapshot();
        }
    }

    #[must_use]
    pub fn is_connect_enabled(&self) -> bool {
        if !self.cfg.enable_connect {
            return false;
        }
        let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
        st.connect_enabled
    }

    /// Persist and apply Ferric Connect enabled/disabled state without touching local playback
    /// or linked music service accounts.
    pub fn set_connect_enabled(self: &Arc<Self>, enabled: bool) {
        if !self.cfg.enable_connect {
            return;
        }
        {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.connect_enabled = enabled;
            st.handoff_gen = st.handoff_gen.wrapping_add(1);
            let _ = st.db.save_connect_enabled(enabled);
        }
        if !enabled {
            let conn = self
                .connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .take();
            if let Some(conn) = conn {
                conn.shutdown();
            }
            self.sink.on_connect_state_changed(self.get_connect_state());
            self.sink.on_toast("Ferric Connect turned off".to_string());
        } else {
            self.start_connect_engine();
            self.sink.on_connect_state_changed(self.get_connect_state());
            self.sink.on_toast("Ferric Connect turned on".to_string());
        }
    }

    pub(crate) fn sync_connect_accounts(&self) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        let Some(engine) = engine else {
            return;
        };
        let (sp_id, yt_id) = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let sp = if st.accounts.spotify_connected || st.accounts.spotify_web_connected {
                st.accounts.spotify_user_id.clone()
            } else {
                String::new()
            };
            let yt = if st.accounts.youtube_connected {
                st.accounts.youtube_account_id.clone()
            } else {
                String::new()
            };
            (sp, yt)
        };
        engine.update_accounts(sp_id, yt_id);
    }

    /// Explicitly trigger play_history delta sync with all connected trusted Connect peers
    /// AND Supabase Cloud Sync (for Spotify, YouTube Music, and anonymous Guest users).
    pub fn request_history_sync_now(self: &Arc<Self>) {
        if let Some(engine) = self
            .connect
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
        {
            let snap = engine.snapshot();
            let peers_to_sync: Vec<(String, i64)> = {
                let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                let now = std::time::Instant::now();
                snap.peers
                    .iter()
                    .filter(|p| p.connected)
                    .map(|p| {
                        st.last_history_sync_at.insert(p.device_id.clone(), now);
                        st.history_sync_pages.insert(p.device_id.clone(), 0);
                        let cur = st.db.get_history_sync_cursor(&p.device_id);
                        let since = cur.saturating_sub(3_600);
                        st.history_sync_last_since
                            .insert(p.device_id.clone(), since);
                        (p.device_id.clone(), since)
                    })
                    .collect()
            };
            for (peer_id, since) in peers_to_sync {
                engine.request_history_sync(
                    peer_id,
                    since,
                    ferric_sync::MAX_HISTORY_SYNC_BATCH as u32,
                );
            }
        }
        self.trigger_cloud_history_sync(true, true);
    }

    /// Background Supabase Cloud Recap sync for BOTH signed-in accounts (Spotify/YTM)
    /// and anonymous Guest users (via their 256-bit Guest vault key).
    pub fn trigger_cloud_history_sync(self: &Arc<Self>, force: bool, show_toast: bool) {
        if self.cfg.headless_audio || self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            return;
        }
        let (proof, cached_session, dev_tag) = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let existing_guest = st.db.get_existing_guest_sync_secret().ok().flatten();
            let proof = match ferric_providers::cloud_sync::extract_cloud_auth_proof(
                &st.accounts,
                existing_guest.as_deref(),
            ) {
                Some(p) => p,
                None => {
                    let created = st.db.get_or_create_guest_sync_secret().ok();
                    let Some(p) = ferric_providers::cloud_sync::extract_cloud_auth_proof(
                        &st.accounts,
                        created.as_deref(),
                    ) else {
                        return;
                    };
                    p
                }
            };
            if !force
                && st
                    .last_cloud_sync_at
                    .is_some_and(|t| t.elapsed() < std::time::Duration::from_secs(120))
            {
                return;
            }
            if self
                .cloud_sync_in_flight
                .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
                .is_err()
            {
                return;
            }
            st.last_cloud_sync_at = Some(std::time::Instant::now());
            // Only reuse cached session if it matches the exact active provider prefix.
            let expected_prefix = proof.owner_prefix();
            let usable_session = st
                .cloud_sync_session
                .clone()
                .filter(|s| s.owner_account.starts_with(expected_prefix));
            (proof, usable_session, st.device_tag.clone())
        };

        let db_path = self.cfg.data_dir.join("ferric.db");
        let this = Arc::clone(self);
        let spawned = std::thread::Builder::new()
            .name("ferric-cloud-sync".to_string())
            .spawn(move || {
                let res = ferric_providers::cloud_sync::run_cloud_history_sync_with_db(
                    &db_path,
                    &dev_tag,
                    &proof,
                    cached_session,
                );
                this.cloud_sync_in_flight.store(false, Ordering::Release);
                if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                    return;
                }
                match res {
                    Ok((session, outcome)) => {
                        {
                            let mut st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                            st.cloud_sync_session = Some(session);
                        }
                        if outcome.pulled > 0 {
                            this.sink.on_library_changed();
                        }
                        if show_toast {
                            this.sink.on_toast(format!(
                                "Cloud Recap synced (+{} uploaded, +{} restored)",
                                outcome.pushed, outcome.pulled
                            ));
                        }
                    }
                    Err(err) => {
                        if err.to_string().contains("401")
                            && matches!(
                                proof,
                                ferric_providers::cloud_sync::CloudAuthProof::Spotify { .. }
                            )
                        {
                            this.sink.on_spotify_auth_expired();
                        }
                        if show_toast {
                            let clean = ferric_core::errors::humanize_error(
                                &err.to_string(),
                                Some("sync cloud recap"),
                            );
                            this.sink.on_toast(format!("Cloud sync pending: {clean}"));
                        }
                    }
                }
            });
        if spawned.is_err() {
            self.cloud_sync_in_flight.store(false, Ordering::Release);
        }
    }

    pub(crate) fn push_connect_playback_snapshot(&self) {
        self.push_connect_playback_snapshot_override(None, None);
    }

    pub(crate) fn push_connect_playback_snapshot_override(
        &self,
        is_playing_override: Option<bool>,
        pos_override_ms: Option<u64>,
    ) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        let Some(engine) = engine else {
            return;
        };
        let tele = self.telemetry();
        let snap = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            let is_playing = if let Some(explicit) = is_playing_override {
                explicit
            } else if st.awaiting_local_load {
                false
            } else {
                tele.is_playing
            };
            let position_ms = if st.awaiting_local_load {
                pos_override_ms.or(st.pending_handoff_seek_ms).unwrap_or(0)
            } else {
                pos_override_ms
                    .or(st.pending_handoff_seek_ms)
                    .unwrap_or(tele.position_ms)
            };
            let current_track = st.queue.current().map(QueueEntry::from_track);
            let (ordered, current_index) = st.queue.ordered_queue_window(200);
            let queue: Vec<QueueEntry> = ordered.into_iter().map(QueueEntry::from_track).collect();
            LocalPlaybackSnapshot {
                is_playing,
                current_track,
                queue,
                current_index,
                position_ms,
                volume_norm: st.session.volume,
                repeat_mode: st.queue.repeat,
                shuffle_enabled: st.queue.shuffle,
                anchor_utc_ms: unix_now_utc_ms(),
            }
        };
        engine.update_local_playback(snap);
    }

    /// Returns `true` when another Ferric device is currently the active speaker and connected.
    pub(crate) fn is_controlling_remote(&self) -> bool {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        engine.is_some_and(|e| {
            let snap = e.snapshot();
            !snap.is_local_active_speaker
                && snap
                    .peers
                    .iter()
                    .any(|p| p.connected && p.device_id == snap.active_speaker_id)
        })
    }

    pub(crate) fn forward_remote_action(&self, action: RemoteAction) -> bool {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.send_remote_action(action);
            return true;
        }
        false
    }

    #[must_use]
    pub fn get_connect_state(&self) -> ConnectSnapshot {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.snapshot()
        } else {
            let trusted_devices = {
                let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                st.db
                    .list_paired_devices()
                    .unwrap_or_default()
                    .into_iter()
                    .filter_map(|row| {
                        let key = hex_decode_32(&row.pair_key_hex)?;
                        Some(TrustedDeviceInfo {
                            device_id: row.device_id.clone(),
                            device_name: row.device_name.clone(),
                            device_kind: DeviceKind::parse(&row.device_kind),
                            fingerprint: pair_key_fingerprint(&key),
                            trusted_at_utc: row.trusted_at_utc,
                            connected: false,
                        })
                    })
                    .collect()
            };
            ConnectSnapshot {
                enabled: false,
                local_device_id: self.cfg.device_id.clone(),
                local_device_name: self.cfg.device_name.clone(),
                local_device_kind: self.cfg.device_kind,
                local_ip: "127.0.0.1".to_string(),
                local_tcp_port: 0,
                room_tags_hex: ",".to_string(),
                active_speaker_id: self.cfg.device_id.clone(),
                is_local_active_speaker: true,
                is_account_ready: false,
                relay_connected: false,
                peers: Vec::new(),
                pending_approvals: Vec::new(),
                trusted_devices,
                active_queue: Vec::new(),
                active_queue_index: 0,
            }
        }
    }

    pub fn notify_mdns_peer(
        &self,
        device_id: String,
        device_name: String,
        device_kind: DeviceKind,
        ip: String,
        tcp_port: u16,
        room_tags_hex: String,
    ) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.notify_mdns_peer(
                device_id,
                device_name,
                device_kind,
                &ip,
                tcp_port,
                &room_tags_hex,
            );
        }
    }

    pub fn connect_switch_speaker(&self, target_device_id: String) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.transfer_active_speaker(target_device_id);
        }
    }

    pub fn connect_set_remote_volume(&self, target_device_id: String, volume_norm: f32) {
        let clamped = if volume_norm.is_finite() {
            volume_norm.clamp(0.0, 1.5)
        } else {
            1.0
        };
        if target_device_id == self.cfg.device_id {
            self.set_volume(clamped);
            return;
        }
        let _ = self.forward_remote_action(RemoteAction::SetVolume {
            target_device: target_device_id,
            volume_norm: clamped,
        });
    }

    pub fn connect_remote_action(&self, action: RemoteAction) {
        let _ = self.forward_remote_action(action);
    }

    pub fn set_connect_foreground(&self, foreground: bool) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.set_foreground(foreground);
        }
    }

    pub fn connect_pair_qr(&self, uri: String) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.pair_with_qr_uri(uri);
        }
    }

    pub fn connect_approve_peer(&self, device_id: String) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.approve_peer(device_id);
        }
    }

    pub fn connect_deny_peer(&self, device_id: String) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.deny_peer(device_id);
        }
    }

    pub fn connect_revoke_trusted_device(&self, device_id: String) {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        if let Some(e) = engine {
            e.revoke_trusted_device(device_id);
        } else {
            {
                let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                let _ = st.db.remove_paired_device(&device_id);
            }
            self.sink.on_connect_state_changed(self.get_connect_state());
            self.sink.on_toast("Removed trusted device".to_string());
        }
    }

    #[must_use]
    pub fn connect_get_qr_uri(&self) -> String {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        engine.map(|e| e.qr_pairing_uri()).unwrap_or_default()
    }

    #[must_use]
    pub fn connect_regenerate_qr_uri(&self) -> String {
        let engine = {
            self.connect
                .lock()
                .unwrap_or_else(|p| p.into_inner())
                .clone()
        };
        engine.map(|e| e.regenerate_qr_uri()).unwrap_or_default()
    }

    #[must_use]
    pub fn connect_qr_matrix(&self, regenerate: bool) -> (String, usize, Vec<bool>) {
        let uri = if regenerate {
            self.connect_regenerate_qr_uri()
        } else {
            self.connect_get_qr_uri()
        };
        match QrMatrix::encode(&uri) {
            Ok(m) => (uri, m.size, m.modules),
            Err(_) => (uri, 0, Vec::new()),
        }
    }

    fn handle_connect_event(self: &Arc<Self>, ev: ConnectEvent) {
        match ev {
            ConnectEvent::StateUpdated(snap) => {
                // Automatically pull play_history deltas from newly connected trusted peers (throttled
                // to once per 5 min per peer so reconnect flaps never spam network traffic).
                let peers_to_sync: Vec<(String, i64)> = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    let now = std::time::Instant::now();
                    snap.peers
                        .iter()
                        .filter(|p| p.connected)
                        .filter_map(|p| {
                            let due = st
                                .last_history_sync_at
                                .get(&p.device_id)
                                .is_none_or(|prev| now.duration_since(*prev).as_secs() >= 300);
                            if due {
                                st.last_history_sync_at.insert(p.device_id.clone(), now);
                                st.history_sync_pages.insert(p.device_id.clone(), 0);
                                let cur = st.db.get_history_sync_cursor(&p.device_id);
                                let since = cur.saturating_sub(3_600);
                                st.history_sync_last_since
                                    .insert(p.device_id.clone(), since);
                                Some((p.device_id.clone(), since))
                            } else {
                                None
                            }
                        })
                        .collect()
                };
                if !peers_to_sync.is_empty()
                    && let Some(engine) = self
                        .connect
                        .lock()
                        .unwrap_or_else(|p| p.into_inner())
                        .clone()
                {
                    for (peer_id, since) in peers_to_sync {
                        engine.request_history_sync(
                            peer_id,
                            since,
                            ferric_sync::MAX_HISTORY_SYNC_BATCH as u32,
                        );
                    }
                }
                self.sink.on_connect_state_changed(snap);
            }
            ConnectEvent::ExecuteRemoteAction(action) => {
                self.apply_incoming_remote_action(action);
            }
            ConnectEvent::BecameActiveSpeaker {
                state,
                queue,
                current_index,
            } => {
                self.apply_became_active_speaker(state, queue, current_index);
            }
            ConnectEvent::YieldedActiveSpeaker {
                new_speaker_name, ..
            } => {
                {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.resolve_gen = st.resolve_gen.wrapping_add(1);
                    st.handoff_gen = st.handoff_gen.wrapping_add(1);
                    st.paused_while_resolving = true;
                    st.pending_handoff_seek_ms = None;
                    st.awaiting_local_load = false;
                }
                self.send_audio(EngineCommand::Pause);
                self.push_connect_playback_snapshot_override(Some(false), None);
                self.sink.on_toast(format!("Playing on {new_speaker_name}"));
            }
            ConnectEvent::TrustedDeviceAdded(rec) => {
                let row = PairedDeviceRow {
                    device_id: rec.device_id.clone(),
                    device_name: rec.device_name.clone(),
                    device_kind: rec.device_kind.as_str().to_string(),
                    pair_key_hex: hex_encode(&rec.pair_key),
                    trusted_at_utc: rec.trusted_at_utc,
                };
                let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                let _ = st.db.upsert_paired_device(&row);
            }
            ConnectEvent::TrustedDeviceRemoved(device_id) => {
                let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                let _ = st.db.remove_paired_device(&device_id);
            }
            ConnectEvent::HistorySyncRequested {
                peer_id,
                since_played_at,
                limit,
            } => {
                let (records, has_more, cursor) = {
                    let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    let dev_tag = match self.cfg.device_kind {
                        DeviceKind::Phone => format!("android:{}", self.cfg.device_id),
                        _ => format!("desktop:{}", self.cfg.device_id),
                    };
                    let cap = limit.clamp(1, ferric_sync::MAX_HISTORY_SYNC_BATCH as u32);
                    let rows = st
                        .db
                        .list_play_history_since(&dev_tag, since_played_at, cap)
                        .unwrap_or_default();
                    let last_ts = rows.last().map_or(since_played_at, |r| r.played_at);
                    let more = rows.len() as u32 >= cap && last_ts > since_played_at;
                    let wire: Vec<ferric_sync::PlayHistoryWireEntry> =
                        rows.into_iter().map(Into::into).collect();
                    (wire, more, last_ts)
                };
                if let Some(engine) = self
                    .connect
                    .lock()
                    .unwrap_or_else(|p| p.into_inner())
                    .clone()
                {
                    engine.send_history_sync_batch(peer_id, records, has_more, cursor);
                }
            }
            ConnectEvent::HistorySyncBatchReceived {
                peer_id,
                events,
                has_more,
                cursor_played_at,
            } => {
                let now_unix = std::time::SystemTime::now()
                    .duration_since(std::time::UNIX_EPOCH)
                    .map(|d| d.as_secs() as i64)
                    .unwrap_or(0);
                let records: Vec<ferric_core::models::PlayHistorySyncRecord> =
                    events.into_iter().map(Into::into).collect();
                let (inserted, next_since) = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    let owner = Self::active_owner_account_key(&st.accounts);
                    let n = st
                        .db
                        .merge_remote_play_history_for_owner(&owner, &records, now_unix)
                        .unwrap_or(0);
                    let prev_cursor = st.db.get_history_sync_cursor(&peer_id);
                    if cursor_played_at > prev_cursor {
                        let _ = st.db.set_history_sync_cursor(&peer_id, cursor_played_at);
                    }
                    let prev_since = st
                        .history_sync_last_since
                        .get(&peer_id)
                        .copied()
                        .unwrap_or(0);
                    let pages = st.history_sync_pages.entry(peer_id.clone()).or_insert(0);
                    let follow_up = if has_more && cursor_played_at > prev_since && *pages < 20 {
                        *pages += 1;
                        st.history_sync_last_since
                            .insert(peer_id.clone(), cursor_played_at);
                        Some(cursor_played_at)
                    } else {
                        None
                    };
                    (n, follow_up)
                };
                if inserted > 0 {
                    self.sink.on_library_changed();
                }
                if let Some(next_ts) = next_since
                    && let Some(engine) = self
                        .connect
                        .lock()
                        .unwrap_or_else(|p| p.into_inner())
                        .clone()
                {
                    engine.request_history_sync(
                        peer_id,
                        next_ts,
                        ferric_sync::MAX_HISTORY_SYNC_BATCH as u32,
                    );
                }
            }
            ConnectEvent::Toast(msg) => {
                self.sink.on_toast(msg);
            }
        }
    }

    fn apply_incoming_remote_action(self: &Arc<Self>, action: RemoteAction) {
        match action {
            RemoteAction::Play => {
                let _ = self.play_local_only();
            }
            RemoteAction::Pause => {
                {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.paused_while_resolving = true;
                }
                self.send_audio(EngineCommand::Pause);
                self.push_connect_playback_snapshot_override(Some(false), None);
                self.wake_monitor();
            }
            RemoteAction::TogglePlayPause => {
                let _ = self.toggle_play_pause_local_only();
            }
            RemoteAction::SeekTo { position_ms } => {
                self.seek_local_only(position_ms);
            }
            RemoteAction::SkipNext => {
                let _ = self.next_local_only();
            }
            RemoteAction::SkipPrev => {
                let _ = self.prev_local_only();
            }
            RemoteAction::JumpToQueueIndex { index } => {
                let _ = self.jump_to_connect_window_local_only(index);
            }
            RemoteAction::JumpToQueueTrack { track_id, index } => {
                let _ = self.jump_to_connect_track_local_only(&track_id, index);
            }
            RemoteAction::PlayQueue {
                tracks,
                start_index,
                context,
            } => {
                let req_gen = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.handoff_gen = st.handoff_gen.wrapping_add(1);
                    st.handoff_gen
                };
                let this = Arc::clone(self);
                let _ = std::thread::Builder::new()
                    .name("ferric-connect-queue".to_string())
                    .spawn(move || {
                        if this.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
                            return;
                        }
                        let hydrated = this.hydrate_connect_tracks(tracks);
                        let still_valid = {
                            let st = this.state.lock().unwrap_or_else(|p| p.into_inner());
                            st.handoff_gen == req_gen
                                && !this.monitor_sync.shutdown_flag.load(Ordering::Acquire)
                        } && !this.is_controlling_remote();
                        if still_valid && !hydrated.is_empty() {
                            let idx = start_index.min(hydrated.len() - 1);
                            let _ = this.play_queue_local_with_handoff(
                                hydrated,
                                idx,
                                context,
                                false,
                                None,
                                false,
                                Some(req_gen),
                                None,
                            );
                        }
                    });
            }
            RemoteAction::SetVolume { volume_norm, .. } => {
                self.set_volume(volume_norm);
            }
            RemoteAction::SetRepeat(mode) => {
                let up_next = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.queue.repeat = mode;
                    st.session.repeat = mode;
                    st.queue.peek_upcoming(250).into_iter().cloned().collect()
                };
                self.queue_upcoming_deck_b();
                self.sink.on_queue_changed(up_next);
                self.push_connect_playback_snapshot();
            }
            RemoteAction::SetShuffle(enabled) => {
                let up_next = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    st.queue.set_shuffle(enabled);
                    st.session.shuffle = enabled;
                    st.queue.peek_upcoming(250).into_iter().cloned().collect()
                };
                self.queue_upcoming_deck_b();
                self.sink.on_queue_changed(up_next);
                self.push_connect_playback_snapshot();
            }
            RemoteAction::ToggleLike { track_id } => {
                let _ = self.apply_like_state_locally(&track_id, None);
                self.push_connect_playback_snapshot();
            }
            RemoteAction::PlayNextTrack(entry) => {
                if let Some(track) = self.hydrate_connect_tracks(vec![entry]).into_iter().next() {
                    self.play_next_local_only(track, false);
                }
            }
            RemoteAction::AppendQueueTrack(entry) => {
                if let Some(track) = self.hydrate_connect_tracks(vec![entry]).into_iter().next() {
                    self.append_to_queue_local_only(track, false);
                }
            }
            RemoteAction::RemoveQueueAt(offset) => {
                self.remove_queue_item_local_only(offset);
            }
            RemoteAction::ClearUpNext => {
                self.clear_up_next_local_only();
            }
            RemoteAction::RefreshQueue => {
                let _ = self.refresh_queue_up_next_local_only();
            }
            RemoteAction::TransferActiveSpeaker { .. } | RemoteAction::SetSimulcastMode { .. } => {}
        }
    }

    fn apply_became_active_speaker(
        self: &Arc<Self>,
        state: SessionState,
        queue: Vec<QueueEntry>,
        current_index: usize,
    ) {
        let req_gen = {
            let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.handoff_gen = st.handoff_gen.wrapping_add(1);
            st.handoff_gen
        };
        let this = Arc::clone(self);
        let _ = std::thread::Builder::new()
            .name("ferric-connect-handoff".to_string())
            .spawn(move || {
                this.apply_became_active_speaker_worker(state, queue, current_index, req_gen);
            });
    }

    fn apply_became_active_speaker_worker(
        self: &Arc<Self>,
        state: SessionState,
        queue: Vec<QueueEntry>,
        current_index: usize,
        req_gen: u64,
    ) {
        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) {
            return;
        }
        let mut tracks = self.hydrate_connect_tracks(queue);
        if tracks.is_empty()
            && let Some(tid) = state.track_id.clone()
        {
            let fallback_vid = state
                .track_youtube_video_id
                .clone()
                .filter(|s| !s.trim().is_empty())
                .or_else(|| tid.strip_prefix("yt:video:").map(ToOwned::to_owned));
            tracks.push(
                QueueEntry {
                    track_id: tid,
                    title: state.track_title.clone(),
                    artist: state.track_artist.clone(),
                    album: String::new(),
                    duration_ms: state.duration_ms,
                    spotify_id: None,
                    youtube_video_id: fallback_vid,
                    thumbnail_url: state.track_thumbnail_url.clone(),
                }
                .into_track(),
            );
        }
        if tracks.is_empty() {
            self.sink
                .on_toast("Switched active output to this device".to_string());
            return;
        }
        let idx = current_index.min(tracks.len() - 1);
        let target_track = &tracks[idx];
        let is_unmatched_local = target_track.source == TrackSource::Local
            && target_track.path.is_none()
            && target_track.spotify_id.is_none()
            && target_track.youtube_video_id.is_none();

        let now_ms = unix_now_utc_ms();
        let drift_ms = if state.is_playing && state.anchor_utc_ms > 0 {
            u64::try_from((now_ms - state.anchor_utc_ms).clamp(0, 5_000)).unwrap_or(0)
        } else {
            0
        };
        let adj_seek = state.base_position_ms.saturating_add(drift_ms);
        let seek_target_ms = if state.duration_ms > 0 {
            adj_seek.min(state.duration_ms)
        } else {
            adj_seek
        };

        if self.monitor_sync.shutdown_flag.load(Ordering::Acquire) || self.is_controlling_remote() {
            return;
        }
        {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            if st.handoff_gen != req_gen {
                return;
            }
        }

        if is_unmatched_local {
            let sender_name = if state.device_name.is_empty() {
                "other device".to_string()
            } else {
                state.device_name
            };
            self.sink
                .on_toast(format!("Matching local track from {sender_name} online..."));
        }

        match self.play_queue_local_with_handoff(
            tracks,
            idx,
            "Ferric Connect".to_string(),
            !state.is_playing,
            Some(seek_target_ms),
            true,
            Some(req_gen),
            Some((state.repeat_mode, state.shuffle_enabled)),
        ) {
            Ok(true) => {
                if !state.is_playing {
                    self.send_audio(EngineCommand::Pause);
                }
                self.sink
                    .on_toast("Switched playback to this device".to_string());
            }
            Ok(false) => {}
            Err(_) => {
                let stale = {
                    let mut st = self.state.lock().unwrap_or_else(|p| p.into_inner());
                    if st.handoff_gen == req_gen {
                        st.pending_handoff_seek_ms = None;
                        false
                    } else {
                        true
                    }
                };
                if !stale {
                    self.push_connect_playback_snapshot_override(Some(false), None);
                }
            }
        }
    }

    fn hydrate_connect_tracks(&self, entries: Vec<QueueEntry>) -> Vec<Track> {
        let ids: Vec<String> = entries.iter().map(|e| e.track_id.clone()).collect();
        let local_map: HashMap<String, Track> = {
            let st = self.state.lock().unwrap_or_else(|p| p.into_inner());
            st.db
                .list_tracks_by_ids(&ids)
                .unwrap_or_default()
                .into_iter()
                .map(|t| (t.id.clone(), t))
                .collect()
        };
        entries
            .into_iter()
            .map(|e| {
                let sender_vid = e
                    .youtube_video_id
                    .as_deref()
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(ToOwned::to_owned)
                    .or_else(|| e.track_id.strip_prefix("yt:video:").map(ToOwned::to_owned));
                if let Some(existing) = local_map.get(&e.track_id) {
                    let mut merged = existing.clone();
                    // Honor the sending peer's resolved `youtube_video_id` so linked Desktop <->
                    // Android devices always play the exact same studio audio version.
                    if let Some(vid) = sender_vid
                        && merged.youtube_video_id.as_deref() != Some(vid.as_str())
                    {
                        merged.youtube_video_id = Some(vid);
                        if merged.source != TrackSource::Local {
                            merged.path = None;
                        }
                    }
                    if merged.duration_ms == 0 && e.duration_ms > 0 {
                        merged.duration_ms = e.duration_ms;
                    }
                    if merged.thumbnail_url.is_none() && e.thumbnail_url.is_some() {
                        merged.thumbnail_url = e.thumbnail_url;
                    }
                    merged
                } else {
                    e.into_track()
                }
            })
            .collect()
    }
}
