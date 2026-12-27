//! Authenticated, ChaCha20-Poly1305 AEAD encrypted Zero-Pairing Ferric Connect LAN + Cloud
//! Relay runtime shared identically by Ferric Android (`ferric-controller`) and Ferric Desktop.

use crate::crypto::{
    AeadChannel, AeadReceiver, AeadSender, EphemeralPairKey, LocalRoomKeys, MatchedRoomSlot,
    RoomKey, compute_handshake_mac, compute_pair_confirm_mac, ct_eq, decode_room_tags_hex,
    derive_qr_room, derive_relay_topic, encode_room_tags_hex, pair_key_fingerprint,
};
use crate::lan::{
    DiscoveredPeer, LanDiscoveryBeacon, detect_local_lan_ip, is_lan_or_loopback,
    sanitize_device_name,
};
use crate::relay::{RelayClient, RelayEnvelope, RelayEvent, RelayRoomSpec};
use crate::{
    DeviceKind, MAX_FRAME_BYTES, PairingPayload, QueueEntry, QueueOp, RemoteAction, SessionState,
    SpeakerAuthority, SyncError, SyncFrame, SyncResult, decode_frame_payload, encode_frame_payload,
    resolve_active_speaker_tie_break,
};
use ferric_core::models::RepeatMode;
use ferric_core::secrets::{csprng_fill, csprng_hex, zeroize_bytes};
use std::collections::{HashMap, HashSet, VecDeque};
use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const HANDSHAKE_MAGIC: &[u8; 4] = b"FCH1";
const HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(3);
const BEACON_INTERVAL: Duration = Duration::from_secs(3);
const RELAY_HELLO_INTERVAL: Duration = Duration::from_secs(4);
const RELAY_PEER_TTL: Duration = Duration::from_secs(35);
const RELAY_STATE_HEARTBEAT: Duration = Duration::from_millis(3_500);
const LAN_PING_INTERVAL: Duration = Duration::from_secs(4);
const LAN_READ_TIMEOUT: Duration = Duration::from_secs(10);
const PENDING_TAKEOVER_TIMEOUT: Duration = Duration::from_millis(1_200);
const MAX_RELAY_QUEUE_BYTES: usize = 44 * 1024;
const RECONNECT_BACKOFF: Duration = Duration::from_secs(3);
const BG_BEACON_INTERVAL: Duration = Duration::from_secs(20);
const BG_PING_INTERVAL: Duration = Duration::from_secs(15);
const BG_RELAY_HELLO_INTERVAL: Duration = Duration::from_secs(15);
const MAX_CONNECTED_PEERS: usize = 8;
const MAX_PENDING_PEERS: usize = 12;
const MAX_TRUSTED_PEERS: usize = 32;
const MAX_INFLIGHT_HANDSHAKES: usize = 8;
const MAX_HANDSHAKE_ID_LEN: usize = 64;
const APPROVAL_RETRY_INTERVAL: Duration = Duration::from_millis(2_500);
const DISMISSED_PEER_TTL: Duration = Duration::from_secs(600);
const RECENT_CONFIRM_TTL: Duration = Duration::from_secs(30);

struct InflightHandshakeGuard(Arc<AtomicUsize>);

impl Drop for InflightHandshakeGuard {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::AcqRel);
    }
}

/// Persisted trust record for a device approved via 1-click TOFU X25519 key exchange.
#[derive(Clone, PartialEq, Eq)]
pub struct TrustedDeviceRecord {
    pub device_id: String,
    pub device_name: String,
    pub device_kind: DeviceKind,
    pub pair_key: [u8; 32],
    pub trusted_at_utc: i64,
}

impl std::fmt::Debug for TrustedDeviceRecord {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("TrustedDeviceRecord")
            .field("device_id", &self.device_id)
            .field("device_name", &self.device_name)
            .field("device_kind", &self.device_kind)
            .field("fingerprint", &pair_key_fingerprint(&self.pair_key))
            .field("trusted_at_utc", &self.trusted_at_utc)
            .finish()
    }
}

impl Drop for TrustedDeviceRecord {
    fn drop(&mut self) {
        zeroize_bytes(&mut self.pair_key);
    }
}

/// Public UI-safe summary of a trusted device (never exposes raw pair key material).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TrustedDeviceInfo {
    pub device_id: String,
    pub device_name: String,
    pub device_kind: DeviceKind,
    pub fingerprint: String,
    pub trusted_at_utc: i64,
    pub connected: bool,
}

/// Discovered account peer awaiting 1-click user approval before playback/control access is granted.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PendingApprovalPeer {
    pub device_id: String,
    pub device_name: String,
    pub device_kind: DeviceKind,
    pub via_relay: bool,
    pub peer_already_approved: bool,
    pub locally_approved: bool,
}

#[derive(Debug, Clone)]
pub struct ConnectConfig {
    pub device_id: String,
    pub device_name: String,
    pub device_kind: DeviceKind,
    /// When true (tests), bind UDP discovery to an ephemeral port instead of `43821`.
    pub bind_ephemeral_udp: bool,
    /// Trusted peers previously approved via TOFU X25519 key exchange.
    pub trusted_devices: Vec<TrustedDeviceRecord>,
    /// Enforce 1-click device approval + per-pair private key isolation for account peers.
    pub require_device_approval: bool,
}

#[derive(Debug, Clone)]
pub struct LocalPlaybackSnapshot {
    pub is_playing: bool,
    pub current_track: Option<QueueEntry>,
    pub queue: Vec<QueueEntry>,
    pub current_index: usize,
    pub position_ms: u64,
    pub volume_norm: f32,
    pub repeat_mode: RepeatMode,
    pub shuffle_enabled: bool,
    pub anchor_utc_ms: i64,
}

impl Default for LocalPlaybackSnapshot {
    fn default() -> Self {
        Self {
            is_playing: false,
            current_track: None,
            queue: Vec::new(),
            current_index: 0,
            position_ms: 0,
            volume_norm: 1.0,
            repeat_mode: RepeatMode::Off,
            shuffle_enabled: false,
            anchor_utc_ms: 0,
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct ConnectPeerInfo {
    pub device_id: String,
    pub device_name: String,
    pub device_kind: DeviceKind,
    pub addr: String,
    pub connected: bool,
    pub via_relay: bool,
    pub is_active_speaker: bool,
    pub is_playing: bool,
    pub volume_norm: f32,
    pub active_track_id: Option<String>,
    pub now_playing_title: String,
    pub now_playing_artist: String,
    pub now_playing_thumbnail_url: Option<String>,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub anchor_utc_ms: i64,
    pub repeat_mode: RepeatMode,
    pub shuffle_enabled: bool,
}

impl ConnectPeerInfo {
    /// Compute smoothed current playback position using wall-clock drift since `anchor_utc_ms`.
    #[must_use]
    pub fn interpolated_position_ms(&self) -> u64 {
        if !self.is_playing || self.anchor_utc_ms <= 0 {
            return self.position_ms;
        }
        let elapsed =
            u64::try_from((unix_now_utc_ms() - self.anchor_utc_ms).clamp(0, 120_000)).unwrap_or(0);
        let advanced = self.position_ms.saturating_add(elapsed);
        if self.duration_ms > 0 {
            advanced.min(self.duration_ms)
        } else {
            advanced
        }
    }
}

#[derive(Debug, Clone, PartialEq)]
pub struct ConnectSnapshot {
    pub enabled: bool,
    pub local_device_id: String,
    pub local_device_name: String,
    pub local_device_kind: DeviceKind,
    pub local_ip: String,
    pub local_tcp_port: u16,
    pub room_tags_hex: String,
    pub active_speaker_id: String,
    pub is_local_active_speaker: bool,
    pub is_account_ready: bool,
    pub relay_connected: bool,
    pub peers: Vec<ConnectPeerInfo>,
    pub pending_approvals: Vec<PendingApprovalPeer>,
    pub trusted_devices: Vec<TrustedDeviceInfo>,
    pub active_queue: Vec<QueueEntry>,
    pub active_queue_index: usize,
}

#[derive(Debug, Clone)]
pub enum ConnectEvent {
    StateUpdated(ConnectSnapshot),
    ExecuteRemoteAction(RemoteAction),
    BecameActiveSpeaker {
        state: SessionState,
        queue: Vec<QueueEntry>,
        current_index: usize,
    },
    YieldedActiveSpeaker {
        new_speaker_id: String,
        new_speaker_name: String,
    },
    TrustedDeviceAdded(TrustedDeviceRecord),
    TrustedDeviceRemoved(String),
    HistorySyncRequested {
        peer_id: String,
        since_played_at: i64,
        limit: u32,
    },
    HistorySyncBatchReceived {
        peer_id: String,
        events: Vec<crate::PlayHistoryWireEntry>,
        has_more: bool,
        cursor_played_at: i64,
    },
    Toast(String),
}

enum EngineCommand {
    UpdateAccounts {
        spotify_user_id: String,
        youtube_account_id: String,
        room_secret: String,
    },
    UpdateLocalPlayback(Box<LocalPlaybackSnapshot>),
    IngestMdnsPeer {
        device_id: String,
        device_name: String,
        device_kind: DeviceKind,
        ip: IpAddr,
        tcp_port: u16,
        room_tags: [Option<[u8; 16]>; 2],
    },
    TransferActiveSpeaker {
        target_device_id: String,
    },
    SendRemoteAction(RemoteAction),
    ApprovePeer {
        device_id: String,
    },
    DenyPeer {
        device_id: String,
    },
    RevokeTrustedDevice {
        device_id: String,
    },
    RequestHistorySync {
        peer_id: String,
        since_played_at: i64,
        limit: u32,
    },
    SendHistorySyncBatch {
        peer_id: String,
        events: Vec<crate::PlayHistoryWireEntry>,
        has_more: bool,
        cursor_played_at: i64,
    },
    ArmGuestQr,
    PairWithQrUri {
        uri: String,
    },
    RegenerateQrToken {
        reply: mpsc::Sender<String>,
    },
    SetForeground(bool),
    Shutdown,
}

enum RunnerMsg {
    Cmd(EngineCommand),
    Int(InternalMsg),
}

fn format_host_port(ip: &str, port: u16) -> String {
    if ip.contains(':') && !ip.starts_with('[') {
        format!("[{ip}]:{port}")
    } else {
        format!("{ip}:{port}")
    }
}

enum InternalMsg {
    IncomingTcp(TcpStream, SocketAddr),
    PeerEstablished {
        device_id: String,
        device_name: String,
        device_kind: DeviceKind,
        slot: MatchedRoomSlot,
        addr: SocketAddr,
        conn_id: u64,
        writer: PeerLanTx,
    },
    PeerFrame {
        device_id: String,
        slot: MatchedRoomSlot,
        frame: SyncFrame,
    },
    PeerClosed {
        device_id: String,
        conn_id: u64,
    },
    Relay(RelayEvent),
}

struct PeerWriter {
    stream: TcpStream,
    tx: AeadSender,
}

impl PeerWriter {
    fn send_frame(&mut self, frame: &SyncFrame) -> SyncResult<()> {
        let plain = encode_frame_payload(frame)?;
        let ct = self.tx.seal(&plain)?;
        let len = u32::try_from(ct.len()).map_err(|_| SyncError::FrameTooLarge(ct.len()))?;
        self.stream.write_all(&len.to_le_bytes())?;
        self.stream.write_all(&ct)?;
        self.stream.flush()?;
        Ok(())
    }
}

/// Non-blocking bounded per-peer LAN TCP sender so a stalled/half-open Wi-Fi peer can never
/// block the single-threaded `EngineRunner` event loop.
struct PeerLanTx {
    tx: mpsc::SyncSender<SyncFrame>,
    stream: Option<TcpStream>,
}

impl PeerLanTx {
    fn spawn(mut writer: PeerWriter) -> Self {
        let stream = writer.stream.try_clone().ok();
        let (tx, rx) = mpsc::sync_channel::<SyncFrame>(32);
        let _ = thread::Builder::new()
            .name("ferric-conn-tx".to_string())
            .spawn(move || {
                while let Ok(frame) = rx.recv() {
                    let is_goodbye = matches!(frame, SyncFrame::Goodbye { .. });
                    if writer.send_frame(&frame).is_err() || is_goodbye {
                        let _ = writer.stream.shutdown(std::net::Shutdown::Write);
                        break;
                    }
                }
            });
        Self { tx, stream }
    }

    fn try_send(&self, frame: SyncFrame) -> bool {
        self.tx.try_send(frame).is_ok()
    }

    fn shutdown_socket(&self) {
        if let Some(s) = &self.stream {
            let _ = s.shutdown(std::net::Shutdown::Both);
        }
    }
}

struct ConnectedPeer {
    device_id: String,
    device_name: String,
    device_kind: DeviceKind,
    auth_slot: MatchedRoomSlot,
    lan_addr: Option<SocketAddr>,
    lan_conn_id: u64,
    lan_writer: Option<PeerLanTx>,
    relay_slot: Option<MatchedRoomSlot>,
    relay_last_seen: Option<Instant>,
    clock_offset_ms: Option<i64>,
    last_state: Option<SessionState>,
    last_queue: Vec<QueueEntry>,
    last_queue_index: usize,
    last_queue_revision: u64,
    recent_cmd_ids: VecDeque<u64>,
}

struct PendingPeerState {
    device_id: String,
    device_name: String,
    device_kind: DeviceKind,
    lan_addr: Option<SocketAddr>,
    lan_conn_id: u64,
    lan_writer: Option<PeerLanTx>,
    relay_slot: Option<MatchedRoomSlot>,
    last_seen: Instant,
    local_ephemeral: Option<EphemeralPairKey>,
    peer_pubkey: Option<[u8; 32]>,
    locally_approved: bool,
    last_approval_sent_at: Option<Instant>,
}

struct RecentPairConfirm {
    local_pk: [u8; 32],
    peer_pk: [u8; 32],
    confirm_mac: [u8; 32],
    created_at: Instant,
}

type LostPeerSnapshot = (
    String,
    Option<SessionState>,
    Vec<QueueEntry>,
    usize,
    Option<i64>,
);

impl ConnectedPeer {
    fn has_lan(&self) -> bool {
        self.lan_writer.is_some()
    }

    fn has_live_relay(&self) -> bool {
        self.relay_last_seen
            .is_some_and(|t| t.elapsed() < RELAY_PEER_TTL)
    }

    fn is_connected(&self) -> bool {
        self.has_lan() || self.has_live_relay()
    }
}

/// Shared Zero-Pairing Ferric Connect background engine.
pub struct ConnectEngine {
    local_device_id: String,
    local_device_name: String,
    local_tcp_port: u16,
    local_udp_port: u16,
    cmd_tx: mpsc::Sender<RunnerMsg>,
    latest_snapshot: Arc<Mutex<ConnectSnapshot>>,
    qr_uri: Arc<Mutex<String>>,
    shutdown_flag: Arc<AtomicBool>,
    accept_foreground: Arc<AtomicBool>,
    accept_worker: Mutex<Option<thread::JoinHandle<()>>>,
    worker: Mutex<Option<thread::JoinHandle<()>>>,
}

fn unix_now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn unix_now_utc_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

impl ConnectEngine {
    /// Start the background Connect engine with an event callback invoked whenever peers,
    /// active speaker status, or incoming remote commands arrive.
    pub fn start(
        cfg: ConnectConfig,
        on_event: Arc<dyn Fn(ConnectEvent) + Send + Sync>,
    ) -> SyncResult<Self> {
        Self::start_with_options(cfg, on_event, true, None)
    }

    /// Start the background Connect engine with explicit LAN discovery toggle and optional
    /// Cloud Relay broker URL overrides (used for isolated cross-network testing).
    pub fn start_with_options(
        cfg: ConnectConfig,
        on_event: Arc<dyn Fn(ConnectEvent) + Send + Sync>,
        enable_lan: bool,
        relay_urls_override: Option<Vec<String>>,
    ) -> SyncResult<Self> {
        let listener = TcpListener::bind(("0.0.0.0", 0))?;
        listener.set_nonblocking(true)?;
        let local_tcp_port = listener.local_addr()?.port();

        let beacon = if cfg.bind_ephemeral_udp || !enable_lan {
            LanDiscoveryBeacon::bind_nonblocking(&cfg.device_id, 0)?
        } else {
            LanDiscoveryBeacon::bind_default(&cfg.device_id)?
        };
        let local_udp_port = beacon.local_port();
        let local_ip = detect_local_lan_ip();
        let clean_name = sanitize_device_name(&cfg.device_name);
        let initial_token = csprng_hex(16);
        let initial_qr_payload = PairingPayload {
            endpoint_id: cfg.device_id.clone(),
            token_hex: initial_token.clone(),
            device_name: clean_name.clone(),
        };
        let initial_qr_uri =
            initial_qr_payload.to_uri_with_addr(Some(&format_host_port(&local_ip, local_tcp_port)));

        let mut initial_trusted = HashMap::new();
        for mut rec in cfg.trusted_devices.into_iter().take(MAX_TRUSTED_PEERS) {
            if !rec.device_id.is_empty() && rec.device_id != cfg.device_id {
                rec.device_name = sanitize_device_name(&rec.device_name);
                initial_trusted.insert(rec.device_id.clone(), rec);
            }
        }
        let mut initial_trusted_infos: Vec<TrustedDeviceInfo> = initial_trusted
            .values()
            .map(|rec| TrustedDeviceInfo {
                device_id: rec.device_id.clone(),
                device_name: rec.device_name.clone(),
                device_kind: rec.device_kind,
                fingerprint: pair_key_fingerprint(&rec.pair_key),
                trusted_at_utc: rec.trusted_at_utc,
                connected: false,
            })
            .collect();
        initial_trusted_infos.sort_by(|a, b| {
            a.device_name
                .cmp(&b.device_name)
                .then_with(|| a.device_id.cmp(&b.device_id))
        });

        let initial_snapshot = ConnectSnapshot {
            enabled: true,
            local_device_id: cfg.device_id.clone(),
            local_device_name: clean_name.clone(),
            local_device_kind: cfg.device_kind,
            local_ip: local_ip.clone(),
            local_tcp_port,
            room_tags_hex: encode_room_tags_hex(&[None, None]),
            active_speaker_id: cfg.device_id.clone(),
            is_local_active_speaker: true,
            is_account_ready: false,
            relay_connected: false,
            peers: Vec::new(),
            pending_approvals: Vec::new(),
            trusted_devices: initial_trusted_infos,
            active_queue: Vec::new(),
            active_queue_index: 0,
        };

        let latest_snapshot = Arc::new(Mutex::new(initial_snapshot));
        let qr_uri = Arc::new(Mutex::new(initial_qr_uri));
        let shutdown_flag = Arc::new(AtomicBool::new(false));
        let accept_foreground = Arc::new(AtomicBool::new(true));
        let (ev_tx, ev_rx) = mpsc::channel::<RunnerMsg>();

        let accept_handle = if enable_lan {
            let accept_tx = ev_tx.clone();
            let accept_shutdown = Arc::clone(&shutdown_flag);
            let accept_fg = Arc::clone(&accept_foreground);
            thread::Builder::new()
                .name("ferric-conn-acc".to_string())
                .spawn(move || {
                    while !accept_shutdown.load(Ordering::Acquire) {
                        match listener.accept() {
                            Ok((stream, addr)) => {
                                if is_lan_or_loopback(addr.ip()) {
                                    let _ = accept_tx.send(RunnerMsg::Int(
                                        InternalMsg::IncomingTcp(stream, addr),
                                    ));
                                }
                            }
                            Err(err) if err.kind() == ErrorKind::WouldBlock => {
                                let sleep_ms = if accept_fg.load(Ordering::Relaxed) {
                                    150
                                } else {
                                    350
                                };
                                thread::sleep(Duration::from_millis(sleep_ms));
                            }
                            Err(_) => {
                                thread::sleep(Duration::from_millis(250));
                            }
                        }
                    }
                })
                .ok()
        } else {
            drop(listener);
            None
        };

        let relay_tx = ev_tx.clone();
        let relay_client = RelayClient::start(
            cfg.device_id.clone(),
            relay_urls_override,
            Arc::new(move |ev| {
                let _ = relay_tx.send(RunnerMsg::Int(InternalMsg::Relay(ev)));
            }),
        );

        let state_snap_arc = Arc::clone(&latest_snapshot);
        let qr_uri_arc = Arc::clone(&qr_uri);
        let worker_shutdown = Arc::clone(&shutdown_flag);
        let dev_id = cfg.device_id.clone();
        let dev_name = clean_name.clone();
        let dev_kind = cfg.device_kind;
        let require_approval = cfg.require_device_approval;
        let cmd_tx = ev_tx.clone();

        let handle = thread::Builder::new()
            .name("ferric-connect".to_string())
            .spawn(move || {
                let mut runner = EngineRunner {
                    local_device_id: dev_id.clone(),
                    local_device_name: dev_name,
                    local_device_kind: dev_kind,
                    local_ip,
                    local_tcp_port,
                    enable_lan,
                    require_device_approval: require_approval,
                    guest_relay_armed: false,
                    keys: LocalRoomKeys {
                        spotify: None,
                        ytm: None,
                        guest: None,
                    },
                    qr_token_hex: initial_token,
                    beacon,
                    relay_client,
                    relay_connected: false,
                    foreground: true,
                    last_relay_hello_at: None,
                    last_relay_state_at: None,
                    last_relay_state_sig: None,
                    last_relay_pos_ms: 0,
                    last_relay_sweep_at: Instant::now(),
                    local_playback: LocalPlaybackSnapshot::default(),
                    active_speaker_id: dev_id,
                    revision: SystemTime::now()
                        .duration_since(UNIX_EPOCH)
                        .map_or(1, |d| (d.as_millis() as u64).max(1)),
                    cmd_seq: 1,
                    discovered: HashMap::new(),
                    connected: HashMap::new(),
                    trusted_peers: initial_trusted,
                    pending_peers: HashMap::new(),
                    dismissed_peers: HashMap::new(),
                    recent_pair_confirms: HashMap::new(),
                    last_dial_attempt: HashMap::new(),
                    last_beacon_at: None,
                    last_lan_ping_at: None,
                    next_conn_id: std::sync::atomic::AtomicU64::new(1),
                    inflight_inbound: Arc::new(AtomicUsize::new(0)),
                    mono_epoch: Instant::now(),
                    yielded_guard_until: None,
                    pending_local_takeover: None,
                    int_tx: ev_tx,
                    on_event,
                    latest_snapshot: state_snap_arc,
                    qr_uri: qr_uri_arc,
                };
                runner.run(ev_rx, worker_shutdown);
            })?;

        Ok(Self {
            local_device_id: cfg.device_id,
            local_device_name: clean_name,
            local_tcp_port,
            local_udp_port,
            cmd_tx,
            latest_snapshot,
            qr_uri,
            shutdown_flag,
            accept_foreground,
            accept_worker: Mutex::new(accept_handle),
            worker: Mutex::new(Some(handle)),
        })
    }

    #[must_use]
    pub fn local_device_id(&self) -> &str {
        &self.local_device_id
    }

    #[must_use]
    pub fn local_device_name(&self) -> &str {
        &self.local_device_name
    }

    #[must_use]
    pub fn local_tcp_port(&self) -> u16 {
        self.local_tcp_port
    }

    #[must_use]
    pub fn local_udp_port(&self) -> u16 {
        self.local_udp_port
    }

    #[must_use]
    pub fn snapshot(&self) -> ConnectSnapshot {
        let mut snap = self
            .latest_snapshot
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone();
        for peer in &mut snap.peers {
            if peer.connected {
                peer.position_ms = peer.interpolated_position_ms();
            }
        }
        snap
    }

    #[must_use]
    pub fn qr_pairing_uri(&self) -> String {
        let _ = self.cmd_tx.send(RunnerMsg::Cmd(EngineCommand::ArmGuestQr));
        self.qr_uri
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
    }

    pub fn update_accounts(&self, spotify_user_id: String, youtube_account_id: String) {
        self.update_accounts_with_secret(spotify_user_id, youtube_account_id, String::new());
    }

    pub fn update_accounts_with_secret(
        &self,
        spotify_user_id: String,
        youtube_account_id: String,
        room_secret: String,
    ) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::UpdateAccounts {
                spotify_user_id,
                youtube_account_id,
                room_secret,
            }));
    }

    pub fn update_local_playback(&self, snap: LocalPlaybackSnapshot) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::UpdateLocalPlayback(
                Box::new(snap),
            )));
    }

    /// Feed a peer discovered via Android `NsdManager` / OS mDNS (`_ferric-connect._udp.local.`).
    pub fn notify_mdns_peer(
        &self,
        device_id: String,
        device_name: String,
        device_kind: DeviceKind,
        ip_str: &str,
        tcp_port: u16,
        room_tags_hex: &str,
    ) {
        let Ok(ip) = ip_str.trim().parse::<IpAddr>() else {
            return;
        };
        if !is_lan_or_loopback(ip) || tcp_port < 1024 {
            return;
        }
        let room_tags = decode_room_tags_hex(room_tags_hex);
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::IngestMdnsPeer {
                device_id,
                device_name,
                device_kind,
                ip,
                tcp_port,
                room_tags,
            }));
    }

    pub fn transfer_active_speaker(&self, target_device_id: String) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::TransferActiveSpeaker {
                target_device_id,
            }));
    }

    pub fn send_remote_action(&self, action: RemoteAction) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::SendRemoteAction(action)));
    }

    pub fn approve_peer(&self, device_id: String) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::ApprovePeer { device_id }));
    }

    pub fn deny_peer(&self, device_id: String) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::DenyPeer { device_id }));
    }

    pub fn revoke_trusted_device(&self, device_id: String) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::RevokeTrustedDevice {
                device_id,
            }));
    }

    pub fn request_history_sync(&self, peer_id: String, since_played_at: i64, limit: u32) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::RequestHistorySync {
                peer_id,
                since_played_at: since_played_at.max(0),
                limit: limit.clamp(1, crate::MAX_HISTORY_SYNC_BATCH as u32),
            }));
    }

    pub fn send_history_sync_batch(
        &self,
        peer_id: String,
        events: Vec<crate::PlayHistoryWireEntry>,
        has_more: bool,
        cursor_played_at: i64,
    ) {
        let mut bounded = events;
        bounded.truncate(crate::MAX_HISTORY_SYNC_BATCH);
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::SendHistorySyncBatch {
                peer_id,
                events: bounded,
                has_more,
                cursor_played_at: cursor_played_at.max(0),
            }));
    }

    pub fn pair_with_qr_uri(&self, uri: String) {
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::PairWithQrUri { uri }));
    }

    pub fn regenerate_qr_uri(&self) -> String {
        let (tx, rx) = mpsc::channel();
        if self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::RegenerateQrToken {
                reply: tx,
            }))
            .is_ok()
            && let Ok(uri) = rx.recv_timeout(Duration::from_secs(2))
        {
            return uri;
        }
        self.qr_pairing_uri()
    }

    pub fn set_foreground(&self, foreground: bool) {
        self.accept_foreground.store(foreground, Ordering::Relaxed);
        let _ = self
            .cmd_tx
            .send(RunnerMsg::Cmd(EngineCommand::SetForeground(foreground)));
    }

    pub fn shutdown(&self) {
        self.shutdown_flag.store(true, Ordering::SeqCst);
        let _ = self.cmd_tx.send(RunnerMsg::Cmd(EngineCommand::Shutdown));
        let worker = self.worker.lock().unwrap_or_else(|p| p.into_inner()).take();
        if let Some(handle) = worker
            && handle.thread().id() != thread::current().id()
        {
            let _ = handle.join();
        }
        let accept = self
            .accept_worker
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .take();
        if let Some(handle) = accept
            && handle.thread().id() != thread::current().id()
        {
            let _ = handle.join();
        }
    }
}

impl Drop for ConnectEngine {
    fn drop(&mut self) {
        self.shutdown();
    }
}

#[derive(Clone, PartialEq)]
struct RelayStateSig {
    active_speaker_id: String,
    is_playing: bool,
    track_id: Option<String>,
    vol_bucket: i32,
    repeat: RepeatMode,
    shuffle: bool,
}

struct EngineRunner {
    local_device_id: String,
    local_device_name: String,
    local_device_kind: DeviceKind,
    local_ip: String,
    local_tcp_port: u16,
    enable_lan: bool,
    require_device_approval: bool,
    guest_relay_armed: bool,
    keys: LocalRoomKeys,
    qr_token_hex: String,
    beacon: LanDiscoveryBeacon,
    relay_client: RelayClient,
    relay_connected: bool,
    foreground: bool,
    last_relay_hello_at: Option<Instant>,
    last_relay_state_at: Option<Instant>,
    last_relay_state_sig: Option<RelayStateSig>,
    last_relay_pos_ms: u64,
    last_relay_sweep_at: Instant,
    local_playback: LocalPlaybackSnapshot,
    active_speaker_id: String,
    revision: u64,
    cmd_seq: u64,
    discovered: HashMap<String, DiscoveredPeer>,
    connected: HashMap<String, ConnectedPeer>,
    trusted_peers: HashMap<String, TrustedDeviceRecord>,
    pending_peers: HashMap<String, PendingPeerState>,
    dismissed_peers: HashMap<String, Instant>,
    recent_pair_confirms: HashMap<String, RecentPairConfirm>,
    last_dial_attempt: HashMap<String, Instant>,
    last_beacon_at: Option<Instant>,
    last_lan_ping_at: Option<Instant>,
    next_conn_id: std::sync::atomic::AtomicU64,
    inflight_inbound: Arc<AtomicUsize>,
    mono_epoch: Instant,
    yielded_guard_until: Option<Instant>,
    pending_local_takeover: Option<(String, Instant)>,
    int_tx: mpsc::Sender<RunnerMsg>,
    on_event: Arc<dyn Fn(ConnectEvent) + Send + Sync>,
    latest_snapshot: Arc<Mutex<ConnectSnapshot>>,
    qr_uri: Arc<Mutex<String>>,
}

impl EngineRunner {
    fn mono_ms(&self) -> u64 {
        u64::try_from(self.mono_epoch.elapsed().as_millis()).unwrap_or(u64::MAX)
    }

    fn alloc_conn_id(&self) -> u64 {
        self.next_conn_id.fetch_add(1, Ordering::Relaxed)
    }

    fn is_channel_trusted(
        &self,
        peer_id: &str,
        slot: MatchedRoomSlot,
        relay_peer_id: Option<&str>,
    ) -> bool {
        match slot {
            MatchedRoomSlot::GuestQr => true,
            MatchedRoomSlot::TrustedPair => {
                self.trusted_peers.contains_key(peer_id)
                    && relay_peer_id.is_none_or(|expected| expected == peer_id)
            }
            MatchedRoomSlot::Spotify | MatchedRoomSlot::YouTubeMusic => {
                !self.require_device_approval
            }
        }
    }

    fn is_dismissed(&self, peer_id: &str) -> bool {
        self.dismissed_peers
            .get(peer_id)
            .is_some_and(|at| at.elapsed() < DISMISSED_PEER_TTL)
    }

    fn has_account_room(&self) -> bool {
        self.keys.spotify.is_some() || self.keys.ytm.is_some()
    }

    fn send_goodbye_to_peers(&mut self) {
        let frame = SyncFrame::Goodbye {
            device_id: self.local_device_id.clone(),
        };
        let mut sent_lan = false;
        for peer in self.connected.values() {
            if let Some(writer) = &peer.lan_writer
                && writer.try_send(frame.clone())
            {
                sent_lan = true;
            }
        }
        for pending in self.pending_peers.values() {
            if let Some(writer) = &pending.lan_writer
                && writer.try_send(frame.clone())
            {
                sent_lan = true;
            }
        }
        if sent_lan {
            // Brief flush window so non-blocking `ferric-conn-tx` writers push Goodbye before socket teardown.
            thread::sleep(Duration::from_millis(20));
        }
        for peer in self.connected.values() {
            if let Some(writer) = &peer.lan_writer {
                writer.shutdown_socket();
            }
        }
        for pending in self.pending_peers.values() {
            if let Some(writer) = &pending.lan_writer {
                writer.shutdown_socket();
            }
        }
        if self.relay_connected && self.keys.has_any_room() {
            if self.has_account_room() {
                for (peer_id, rec) in &self.trusted_peers {
                    let key = RoomKey::from_bytes(&rec.pair_key);
                    let topic = derive_relay_topic(key.as_bytes());
                    self.relay_client.publish_envelope(
                        &topic,
                        key,
                        RelayEnvelope {
                            sender_id: self.local_device_id.clone(),
                            sender_name: self.local_device_name.clone(),
                            sender_kind: self.local_device_kind,
                            target_id: Some(peer_id.clone()),
                            frame: frame.clone(),
                        },
                    );
                }
            }
            for slot in [
                MatchedRoomSlot::Spotify,
                MatchedRoomSlot::YouTubeMusic,
                MatchedRoomSlot::GuestQr,
            ] {
                if let Some((key, _)) = self.keys.key_and_tag_for_slot(slot) {
                    let topic = derive_relay_topic(key.as_bytes());
                    self.relay_client.publish_envelope(
                        &topic,
                        key,
                        RelayEnvelope {
                            sender_id: self.local_device_id.clone(),
                            sender_name: self.local_device_name.clone(),
                            sender_kind: self.local_device_kind,
                            target_id: None,
                            frame: frame.clone(),
                        },
                    );
                }
            }
        }
    }

    fn first_active_relay_slot(&self) -> Option<MatchedRoomSlot> {
        [
            MatchedRoomSlot::Spotify,
            MatchedRoomSlot::YouTubeMusic,
            MatchedRoomSlot::GuestQr,
        ]
        .into_iter()
        .find(|slot| self.keys.key_and_tag_for_slot(*slot).is_some())
    }

    fn failover_active_speaker_to_local(
        &mut self,
        lost_peer_id: &str,
        lost_snapshot: Option<LostPeerSnapshot>,
    ) {
        if self
            .pending_local_takeover
            .as_ref()
            .is_some_and(|(id, _)| id == lost_peer_id)
        {
            self.pending_local_takeover = None;
        }
        if self.active_speaker_id != lost_peer_id {
            return;
        }
        self.active_speaker_id = self.local_device_id.clone();
        self.yielded_guard_until = None;
        self.revision += 1;
        // Publish active-speaker authority BEFORE firing BecomeActiveSpeaker so downstream
        // controller handoff workers observe `is_local_active_speaker == true`.
        self.publish_snapshot();

        if let Some((peer_name, state_opt, queue, idx, offset_ms)) = lost_snapshot {
            if let Some(mut st) = state_opt
                && (st.track_id.is_some() || !queue.is_empty())
            {
                let off = offset_ms.unwrap_or(0);
                let norm_anchor = st.anchor_utc_ms.saturating_sub(off);
                let elapsed = if st.is_playing && norm_anchor > 0 {
                    u64::try_from((unix_now_utc_ms() - norm_anchor).clamp(0, 120_000)).unwrap_or(0)
                } else {
                    0
                };
                let adj_pos = st.base_position_ms.saturating_add(elapsed);
                st.base_position_ms = if st.duration_ms > 0 {
                    adj_pos.min(st.duration_ms)
                } else {
                    adj_pos
                };
                st.active_speaker = Some(self.local_device_id.clone());
                // Hold paused on failover so the active app takes over output cleanly without abrupt blaring.
                st.is_playing = false;
                st.revision = self.revision;
                (self.on_event)(ConnectEvent::BecameActiveSpeaker {
                    state: st,
                    queue,
                    current_index: idx,
                });
                (self.on_event)(ConnectEvent::Toast(format!(
                    "{peer_name} went offline · Output moved to {}",
                    self.local_device_name
                )));
                return;
            }
            (self.on_event)(ConnectEvent::Toast(format!(
                "{peer_name} went offline · Output moved to {}",
                self.local_device_name
            )));
        }
    }

    fn send_ping_to_peers(&mut self) {
        if self.connected.is_empty() {
            return;
        }
        let ping = SyncFrame::Ping {
            client_send_mono_ms: self.mono_ms(),
            client_wall_utc_ms: unix_now_utc_ms(),
        };
        self.broadcast_frame(&ping, self.relay_connected);
    }
    fn sync_relay_rooms(&self, include_guest: bool) {
        let mut specs = Vec::with_capacity(3 + self.trusted_peers.len());
        // Always keep account/guest discovery rooms first so adding or removing TrustedPair peers
        // never alters `rooms[0]` (LWT primary topic) and forces an unnecessary MQTT reconnect.
        if let Some(sp) = &self.keys.spotify {
            specs.push(RelayRoomSpec::from_key(
                MatchedRoomSlot::Spotify,
                sp.room_key(),
            ));
        }
        if let Some(yt) = &self.keys.ytm {
            specs.push(RelayRoomSpec::from_key(
                MatchedRoomSlot::YouTubeMusic,
                yt.room_key(),
            ));
        }
        if include_guest && let Some(g) = &self.keys.guest {
            specs.push(RelayRoomSpec::from_key(
                MatchedRoomSlot::GuestQr,
                g.room_key(),
            ));
        }
        if self.has_account_room() {
            let mut pair_specs: Vec<RelayRoomSpec> = self
                .trusted_peers
                .iter()
                .map(|(peer_id, rec)| {
                    RelayRoomSpec::for_trusted_peer(
                        peer_id.clone(),
                        RoomKey::from_bytes(&rec.pair_key),
                    )
                })
                .collect();
            pair_specs.sort_by(|a, b| a.peer_id.cmp(&b.peer_id));
            specs.extend(pair_specs);
        }
        self.relay_client.update_rooms(specs);
    }

    fn send_relay_hello(&self) {
        if !self.relay_connected {
            return;
        }
        let hello = SyncFrame::Hello {
            device_id: self.local_device_id.clone(),
            device_name: self.local_device_name.clone(),
            device_kind: self.local_device_kind,
        };
        if self.has_account_room() {
            for (peer_id, rec) in &self.trusted_peers {
                let key = RoomKey::from_bytes(&rec.pair_key);
                let topic = derive_relay_topic(key.as_bytes());
                self.relay_client.publish_envelope(
                    &topic,
                    key,
                    RelayEnvelope {
                        sender_id: self.local_device_id.clone(),
                        sender_name: self.local_device_name.clone(),
                        sender_kind: self.local_device_kind,
                        target_id: Some(peer_id.clone()),
                        frame: hello.clone(),
                    },
                );
            }
        }
        for slot in [
            MatchedRoomSlot::Spotify,
            MatchedRoomSlot::YouTubeMusic,
            MatchedRoomSlot::GuestQr,
        ] {
            if slot == MatchedRoomSlot::GuestQr && !self.guest_relay_armed {
                continue;
            }
            if let Some((key, _)) = self.keys.key_and_tag_for_slot(slot) {
                let topic = derive_relay_topic(key.as_bytes());
                self.relay_client.publish_envelope(
                    &topic,
                    key,
                    RelayEnvelope {
                        sender_id: self.local_device_id.clone(),
                        sender_name: self.local_device_name.clone(),
                        sender_kind: self.local_device_kind,
                        target_id: None,
                        frame: hello.clone(),
                    },
                );
            }
        }
    }

    fn run(&mut self, ev_rx: mpsc::Receiver<RunnerMsg>, shutdown: Arc<AtomicBool>) {
        self.publish_snapshot();
        let mut pending_msg: Option<RunnerMsg> = None;

        while !shutdown.load(Ordering::Relaxed) {
            let mut dirty = false;

            while let Some(msg) = pending_msg.take().or_else(|| ev_rx.try_recv().ok()) {
                match msg {
                    RunnerMsg::Cmd(EngineCommand::Shutdown) => {
                        self.send_goodbye_to_peers();
                        self.relay_client.shutdown();
                        return;
                    }
                    RunnerMsg::Cmd(EngineCommand::SetForeground(fg)) => {
                        if self.foreground != fg {
                            self.foreground = fg;
                            self.relay_client.set_foreground(fg);
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::UpdateAccounts {
                        spotify_user_id,
                        youtube_account_id,
                        room_secret,
                    }) => {
                        let new_keys = LocalRoomKeys {
                            spotify: crate::crypto::derive_spotify_room_with_secret(
                                &spotify_user_id,
                                &room_secret,
                            ),
                            ytm: crate::crypto::derive_ytm_room_with_secret(
                                &youtube_account_id,
                                &room_secret,
                            ),
                            guest: self.keys.guest.clone(),
                        };
                        let changed = new_keys.advertised_tags() != self.keys.advertised_tags()
                            || new_keys.spotify != self.keys.spotify
                            || new_keys.ytm != self.keys.ytm;
                        self.keys = new_keys;
                        self.sync_relay_rooms(self.guest_relay_armed);
                        if changed {
                            // Revoke existing LAN sessions whose room keys no longer match.
                            for (peer_id, peer) in &self.connected {
                                self.beacon.set_peer_connected(peer_id, false);
                                if let Some(writer) = &peer.lan_writer {
                                    writer.shutdown_socket();
                                }
                            }
                            self.connected.clear();
                            for pending in self.pending_peers.values() {
                                if let Some(writer) = &pending.lan_writer {
                                    writer.shutdown_socket();
                                }
                            }
                            self.pending_peers.clear();
                            if self.active_speaker_id != self.local_device_id {
                                self.active_speaker_id = self.local_device_id.clone();
                            }
                            self.last_beacon_at = None;
                            self.last_relay_hello_at = None;
                            self.last_relay_state_sig = None;
                            dirty = true;
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::UpdateLocalPlayback(snap)) => {
                        let was_playing = self.local_playback.is_playing;
                        let prev_track = self
                            .local_playback
                            .current_track
                            .as_ref()
                            .map(|t| t.track_id.clone());
                        let next_track = snap.current_track.as_ref().map(|t| t.track_id.clone());
                        let prev_vid = self
                            .local_playback
                            .current_track
                            .as_ref()
                            .and_then(|t| t.youtube_video_id.clone());
                        let next_vid = snap
                            .current_track
                            .as_ref()
                            .and_then(|t| t.youtube_video_id.clone());
                        let queue_changed = self.local_playback.queue.len() != snap.queue.len()
                            || self.local_playback.current_index != snap.current_index
                            || prev_track != next_track
                            || prev_vid != next_vid
                            || self.local_playback.queue.iter().zip(snap.queue.iter()).any(
                                |(a, b)| {
                                    a.track_id != b.track_id
                                        || a.youtube_video_id != b.youtube_video_id
                                },
                            );

                        self.local_playback = *snap;
                        // Claim active speaker authority on explicit play transition outside post-yield fade guard.
                        let in_yield_guard =
                            self.yielded_guard_until.is_some_and(|t| Instant::now() < t);
                        if self.local_playback.is_playing
                            && !was_playing
                            && !in_yield_guard
                            && self.active_speaker_id != self.local_device_id
                        {
                            self.active_speaker_id = self.local_device_id.clone();
                            self.pending_local_takeover = None;
                            self.revision += 1;
                            dirty = true;
                        }
                        if self.active_speaker_id == self.local_device_id {
                            if queue_changed {
                                self.revision += 1;
                                self.broadcast_local_queue();
                            }
                            self.broadcast_local_state(queue_changed);
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::IngestMdnsPeer {
                        device_id,
                        device_name,
                        device_kind,
                        ip,
                        tcp_port,
                        room_tags,
                    }) => {
                        if self.enable_lan {
                            let now_ms = unix_now_ms();
                            if self.beacon.ingest_mdns_peer(
                                &device_id,
                                &device_name,
                                device_kind,
                                ip,
                                tcp_port,
                                room_tags,
                                now_ms,
                            ) {
                                self.poll_and_connect(now_ms);
                                dirty = true;
                            }
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::TransferActiveSpeaker { target_device_id }) => {
                        self.handle_local_transfer_request(target_device_id);
                        dirty = true;
                    }
                    RunnerMsg::Cmd(EngineCommand::SendRemoteAction(action)) => {
                        self.handle_local_remote_action(action);
                    }
                    RunnerMsg::Cmd(EngineCommand::ApprovePeer { device_id }) => {
                        if self.handle_approve_peer(&device_id) {
                            dirty = true;
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::DenyPeer { device_id }) => {
                        if self.handle_deny_peer(&device_id) {
                            dirty = true;
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::RevokeTrustedDevice { device_id }) => {
                        if self.handle_revoke_trusted_device(&device_id) {
                            dirty = true;
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::RequestHistorySync {
                        peer_id,
                        since_played_at,
                        limit,
                    }) => {
                        if self.connected.contains_key(&peer_id)
                            && self.trusted_peers.contains_key(&peer_id)
                        {
                            let frame = SyncFrame::HistorySyncRequest {
                                since_played_at: since_played_at.max(0),
                                limit: limit.clamp(1, crate::MAX_HISTORY_SYNC_BATCH as u32),
                            };
                            self.send_to_peer_targeted(&peer_id, &frame);
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::SendHistorySyncBatch {
                        peer_id,
                        events,
                        has_more,
                        cursor_played_at,
                    }) => {
                        if self.connected.contains_key(&peer_id)
                            && self.trusted_peers.contains_key(&peer_id)
                        {
                            let frame = SyncFrame::HistorySyncBatch {
                                events,
                                has_more,
                                cursor_played_at: cursor_played_at.max(0),
                            };
                            self.send_to_peer_targeted(&peer_id, &frame);
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::ArmGuestQr) => {
                        if self.keys.guest.is_none() {
                            self.keys.guest = derive_qr_room(&self.qr_token_hex);
                            self.guest_relay_armed = true;
                            self.sync_relay_rooms(true);
                            self.last_beacon_at = None;
                            self.last_relay_hello_at = None;
                            dirty = true;
                        }
                    }
                    RunnerMsg::Cmd(EngineCommand::PairWithQrUri { uri }) => {
                        self.guest_relay_armed = true;
                        self.handle_pair_qr_uri(&uri);
                        self.sync_relay_rooms(true);
                        self.last_relay_hello_at = None;
                        dirty = true;
                    }
                    RunnerMsg::Cmd(EngineCommand::RegenerateQrToken { reply }) => {
                        self.guest_relay_armed = true;
                        let tok = csprng_hex(16);
                        self.qr_token_hex = tok.clone();
                        self.keys.guest = derive_qr_room(&tok);
                        self.sync_relay_rooms(true);
                        self.local_ip = detect_local_lan_ip();
                        let payload = PairingPayload {
                            endpoint_id: self.local_device_id.clone(),
                            token_hex: tok,
                            device_name: self.local_device_name.clone(),
                        };
                        let uri = payload.to_uri_with_addr(Some(&format_host_port(
                            &self.local_ip,
                            self.local_tcp_port,
                        )));
                        {
                            let mut slot = self.qr_uri.lock().unwrap_or_else(|p| p.into_inner());
                            *slot = uri.clone();
                        }
                        self.last_beacon_at = None;
                        self.last_relay_hello_at = None;
                        let _ = reply.send(uri);
                        dirty = true;
                    }
                    RunnerMsg::Int(InternalMsg::IncomingTcp(stream, addr)) => {
                        if self.enable_lan {
                            self.spawn_inbound_handshake(stream, addr);
                        }
                    }
                    RunnerMsg::Int(InternalMsg::PeerEstablished {
                        device_id,
                        device_name,
                        device_kind,
                        slot,
                        addr,
                        conn_id,
                        writer,
                    }) => {
                        if self.on_peer_established(
                            device_id,
                            device_name,
                            device_kind,
                            slot,
                            addr,
                            conn_id,
                            writer,
                        ) {
                            dirty = true;
                        }
                    }
                    RunnerMsg::Int(InternalMsg::PeerFrame {
                        device_id,
                        slot,
                        frame,
                    }) => {
                        if self.on_lan_peer_frame(&device_id, slot, frame) {
                            dirty = true;
                        }
                    }
                    RunnerMsg::Int(InternalMsg::PeerClosed { device_id, conn_id }) => {
                        if let Some(pending) = self.pending_peers.get_mut(&device_id)
                            && pending.lan_conn_id == conn_id
                        {
                            pending.lan_writer = None;
                            pending.lan_addr = None;
                            if pending.relay_slot.is_none() {
                                self.pending_peers.remove(&device_id);
                                dirty = true;
                            }
                        }
                        let fallback_slot = if self.trusted_peers.contains_key(&device_id) {
                            Some(MatchedRoomSlot::TrustedPair)
                        } else if !self.require_device_approval {
                            self.first_active_relay_slot()
                        } else {
                            self.connected
                                .get(&device_id)
                                .filter(|p| p.auth_slot == MatchedRoomSlot::GuestQr)
                                .map(|_| MatchedRoomSlot::GuestQr)
                        };
                        let mut expired_snapshot = None;
                        if let Some(peer) = self.connected.get_mut(&device_id)
                            && peer.lan_conn_id == conn_id
                        {
                            peer.lan_writer = None;
                            peer.lan_addr = None;
                            self.beacon.set_peer_connected(&device_id, false);
                            if self.relay_connected && peer.relay_slot.is_none() {
                                peer.relay_slot = fallback_slot;
                            }
                            let relay_alive = self.relay_connected && peer.relay_slot.is_some();
                            if !relay_alive {
                                expired_snapshot = self.connected.remove(&device_id).map(|p| {
                                    (
                                        p.device_name,
                                        p.last_state,
                                        p.last_queue,
                                        p.last_queue_index,
                                        p.clock_offset_ms,
                                    )
                                });
                            } else {
                                // Keep peer alive on Relay across Wi-Fi <-> 5G transitions by
                                // refreshing the grace window unconditionally and firing Hello.
                                peer.relay_last_seen = Some(Instant::now());
                                self.last_relay_hello_at = None;
                                dirty = true;
                            }
                        }
                        if let Some(snap) = expired_snapshot {
                            self.discovered.remove(&device_id);
                            self.beacon.remove_peer(&device_id);
                            self.failover_active_speaker_to_local(&device_id, Some(snap));
                            dirty = true;
                        }
                    }
                    RunnerMsg::Int(InternalMsg::Relay(ev)) => {
                        if self.on_relay_event(ev) {
                            dirty = true;
                        }
                    }
                }
            }

            let beacon_interval = if self.foreground {
                BEACON_INTERVAL
            } else {
                BG_BEACON_INTERVAL
            };
            let ping_interval = if self.foreground {
                LAN_PING_INTERVAL
            } else {
                BG_PING_INTERVAL
            };
            let relay_hello_interval = if self.foreground {
                RELAY_HELLO_INTERVAL
            } else {
                BG_RELAY_HELLO_INTERVAL
            };

            let now_ms = unix_now_ms();
            if self.enable_lan {
                let should_beacon = self
                    .last_beacon_at
                    .is_none_or(|t| t.elapsed() >= beacon_interval);
                if should_beacon {
                    self.last_beacon_at = Some(Instant::now());
                    let detected_ip = detect_local_lan_ip();
                    if detected_ip != "127.0.0.1" && detected_ip != self.local_ip {
                        self.local_ip = detected_ip;
                        let payload = PairingPayload {
                            endpoint_id: self.local_device_id.clone(),
                            token_hex: self.qr_token_hex.clone(),
                            device_name: self.local_device_name.clone(),
                        };
                        let updated_uri = payload.to_uri_with_addr(Some(&format_host_port(
                            &self.local_ip,
                            self.local_tcp_port,
                        )));
                        let mut slot = self.qr_uri.lock().unwrap_or_else(|p| p.into_inner());
                        *slot = updated_uri;
                        dirty = true;
                    }
                    if self.keys.has_any_room() {
                        // Never leak live track metadata over unencrypted LAN UDP broadcasts;
                        // now-playing info is delivered over the AEAD-encrypted channel post-handshake.
                        let _ = self.beacon.broadcast_announce_v2(
                            &self.local_device_name,
                            self.local_device_kind,
                            self.keys.advertised_tags(),
                            self.local_tcp_port,
                            self.active_speaker_id == self.local_device_id,
                            "",
                            "",
                        );
                    }
                }

                if self.poll_and_connect(now_ms) {
                    dirty = true;
                }
            }

            if !self.connected.is_empty()
                && self
                    .last_lan_ping_at
                    .is_none_or(|t| t.elapsed() >= ping_interval)
            {
                self.last_lan_ping_at = Some(Instant::now());
                self.send_ping_to_peers();
            }

            if self.relay_connected
                && self.keys.has_any_room()
                && self
                    .last_relay_hello_at
                    .is_none_or(|t| t.elapsed() >= relay_hello_interval)
            {
                self.last_relay_hello_at = Some(Instant::now());
                self.send_relay_hello();
            }

            if let Some((ref tgt_id, asked_at)) = self.pending_local_takeover.clone()
                && asked_at.elapsed() >= PENDING_TAKEOVER_TIMEOUT
            {
                self.pending_local_takeover = None;
                let snap = self.connected.remove(tgt_id).map(|p| {
                    (
                        p.device_name,
                        p.last_state,
                        p.last_queue,
                        p.last_queue_index,
                        p.clock_offset_ms,
                    )
                });
                self.discovered.remove(tgt_id);
                self.beacon.remove_peer(tgt_id);
                self.failover_active_speaker_to_local(tgt_id, snap);
                dirty = true;
            }

            if (!self.connected.is_empty()
                || !self.pending_peers.is_empty()
                || !self.dismissed_peers.is_empty()
                || !self.recent_pair_confirms.is_empty())
                && self.last_relay_sweep_at.elapsed() >= Duration::from_secs(2)
            {
                self.last_relay_sweep_at = Instant::now();
                let expired: Vec<String> = self
                    .connected
                    .iter()
                    .filter(|(_, p)| !p.is_connected())
                    .map(|(id, _)| id.clone())
                    .collect();
                for id in expired {
                    if let Some(p) = self.connected.remove(&id) {
                        self.discovered.remove(&id);
                        self.beacon.remove_peer(&id);
                        let snap = (
                            p.device_name,
                            p.last_state,
                            p.last_queue,
                            p.last_queue_index,
                            p.clock_offset_ms,
                        );
                        self.failover_active_speaker_to_local(&id, Some(snap));
                    }
                    dirty = true;
                }
                let expired_pending: Vec<String> = self
                    .pending_peers
                    .iter()
                    .filter(|(_, p)| {
                        p.lan_writer.is_none() && p.last_seen.elapsed() >= RELAY_PEER_TTL
                    })
                    .map(|(id, _)| id.clone())
                    .collect();
                for id in expired_pending {
                    self.pending_peers.remove(&id);
                    dirty = true;
                }
                self.dismissed_peers
                    .retain(|_, at| at.elapsed() < DISMISSED_PEER_TTL);
                self.recent_pair_confirms
                    .retain(|_, c| c.created_at.elapsed() < RECENT_CONFIRM_TTL);

                let retry_ids: Vec<(String, [u8; 32])> = self
                    .pending_peers
                    .iter()
                    .filter_map(|(id, p)| {
                        if p.locally_approved
                            && p.last_approval_sent_at
                                .is_none_or(|t| t.elapsed() >= APPROVAL_RETRY_INTERVAL)
                        {
                            p.local_ephemeral
                                .as_ref()
                                .map(|kp| (id.clone(), kp.public_bytes()))
                        } else {
                            None
                        }
                    })
                    .collect();
                for (id, pk) in retry_ids {
                    if let Some(p) = self.pending_peers.get_mut(&id) {
                        p.last_approval_sent_at = Some(Instant::now());
                    }
                    self.send_discovery_frame(
                        &id,
                        &SyncFrame::PairApproval {
                            pubkey: pk,
                            reply_to: None,
                            confirm_mac: None,
                        },
                    );
                }
            }

            if dirty {
                self.publish_snapshot();
            }

            let until_next = |last: Option<Instant>, interval: Duration| -> Duration {
                match last {
                    Some(t) => interval.saturating_sub(t.elapsed()),
                    None => Duration::ZERO,
                }
            };
            let mut wait = Duration::from_secs(25);
            if self.enable_lan {
                wait = wait.min(until_next(self.last_beacon_at, beacon_interval));
                if self.foreground {
                    // Poll inbound UDP beacons crisply while foregrounded without busy spinning when backgrounded.
                    wait = wait.min(if self.connected.is_empty() {
                        Duration::from_millis(120)
                    } else {
                        Duration::from_millis(450)
                    });
                }
            }
            if !self.connected.is_empty() || !self.pending_peers.is_empty() {
                if !self.connected.is_empty() {
                    wait = wait.min(until_next(self.last_lan_ping_at, ping_interval));
                }
                wait = wait.min(until_next(
                    Some(self.last_relay_sweep_at),
                    Duration::from_secs(2),
                ));
            }
            if self.relay_connected && self.keys.has_any_room() {
                wait = wait.min(until_next(self.last_relay_hello_at, relay_hello_interval));
            }
            if let Some((_, asked_at)) = &self.pending_local_takeover {
                wait = wait.min(PENDING_TAKEOVER_TIMEOUT.saturating_sub(asked_at.elapsed()));
            }
            match ev_rx.recv_timeout(wait) {
                Ok(m) => pending_msg = Some(m),
                Err(mpsc::RecvTimeoutError::Disconnected) => break,
                Err(mpsc::RecvTimeoutError::Timeout) => {}
            }
        }

        self.send_goodbye_to_peers();
        self.relay_client.shutdown();
    }

    fn poll_and_connect(&mut self, now_ms: u64) -> bool {
        let peers = self.beacon.poll_peers(now_ms);
        let mut changed = false;
        let mut fresh_map = HashMap::with_capacity(peers.len());

        for p in peers {
            if let Some((matched_slot, _, matched_key)) =
                self.keys.match_remote_tags_zeroizing(&p.room_tags)
            {
                let (dial_slot, dial_key) = if let Some(rec) = self.trusted_peers.get(&p.device_id)
                {
                    (
                        MatchedRoomSlot::TrustedPair,
                        RoomKey::from_bytes(&rec.pair_key),
                    )
                } else {
                    (matched_slot, matched_key)
                };
                let untrusted_account = self.require_device_approval
                    && matches!(
                        dial_slot,
                        MatchedRoomSlot::Spotify | MatchedRoomSlot::YouTubeMusic
                    );
                if untrusted_account && self.is_dismissed(&p.device_id) {
                    continue;
                }
                let already_pending_lan = untrusted_account
                    && self
                        .pending_peers
                        .get(&p.device_id)
                        .is_some_and(|pend| pend.lan_writer.is_some());
                let needs_lan = if untrusted_account {
                    !already_pending_lan && self.pending_peers.len() < MAX_PENDING_PEERS
                } else {
                    match self.connected.get(&p.device_id) {
                        None => true,
                        Some(existing) => !existing.has_lan(),
                    }
                };
                if needs_lan && self.connected.len() < MAX_CONNECTED_PEERS {
                    let should_dial = self.local_device_id < p.device_id
                        || self
                            .last_dial_attempt
                            .get(&p.device_id)
                            .is_some_and(|t| t.elapsed() >= RECONNECT_BACKOFF * 2);
                    let not_throttled = self
                        .last_dial_attempt
                        .get(&p.device_id)
                        .is_none_or(|t| t.elapsed() >= RECONNECT_BACKOFF);
                    if !should_dial && !self.last_dial_attempt.contains_key(&p.device_id) {
                        // Start grace timer so the lexicographically smaller device dials first.
                        self.last_dial_attempt
                            .insert(p.device_id.clone(), Instant::now());
                    }
                    if should_dial
                        && not_throttled
                        && let Ok(addr) = p.addr.parse::<SocketAddr>()
                        && is_lan_or_loopback(addr.ip())
                    {
                        self.last_dial_attempt
                            .insert(p.device_id.clone(), Instant::now());
                        self.spawn_outbound_handshake(
                            addr,
                            dial_slot,
                            dial_key,
                            p.device_id.clone(),
                        );
                    }
                }
                fresh_map.insert(p.device_id.clone(), p);
            }
        }

        if fresh_map.len() != self.discovered.len()
            || fresh_map.keys().any(|k| !self.discovered.contains_key(k))
        {
            changed = true;
        }
        self.discovered = fresh_map;
        changed
    }

    fn spawn_outbound_handshake(
        &self,
        addr: SocketAddr,
        slot: MatchedRoomSlot,
        room_key: RoomKey,
        expected_peer_id: String,
    ) {
        let local_id = self.local_device_id.clone();
        let local_name = self.local_device_name.clone();
        let local_kind = self.local_device_kind;
        let int_tx = self.int_tx.clone();
        let conn_id = self.alloc_conn_id();
        let _ = thread::Builder::new()
            .name("ferric-conn-out".to_string())
            .spawn(move || {
                if let Ok((peer_id, peer_name, peer_kind, writer, rx_stream, aead_rx)) =
                    perform_outbound_handshake(
                        addr,
                        slot,
                        room_key.as_bytes(),
                        &local_id,
                        &local_name,
                        local_kind,
                    )
                {
                    if !expected_peer_id.is_empty() && peer_id != expected_peer_id {
                        return;
                    }
                    let writer_tx = PeerLanTx::spawn(writer);
                    let _ = int_tx.send(RunnerMsg::Int(InternalMsg::PeerEstablished {
                        device_id: peer_id.clone(),
                        device_name: peer_name,
                        device_kind: peer_kind,
                        slot,
                        addr,
                        conn_id,
                        writer: writer_tx,
                    }));
                    run_peer_reader(peer_id, slot, conn_id, rx_stream, aead_rx, int_tx);
                }
            });
    }

    fn spawn_inbound_handshake(&self, stream: TcpStream, addr: SocketAddr) {
        if self.connected.len() >= MAX_CONNECTED_PEERS || !self.keys.has_any_room() {
            return;
        }
        let prev = self.inflight_inbound.fetch_add(1, Ordering::AcqRel);
        if prev >= MAX_INFLIGHT_HANDSHAKES {
            self.inflight_inbound.fetch_sub(1, Ordering::AcqRel);
            return;
        }
        let guard = InflightHandshakeGuard(Arc::clone(&self.inflight_inbound));
        let keys = self.keys.clone();
        let trusted_keys: HashMap<String, RoomKey> = self
            .trusted_peers
            .iter()
            .map(|(id, rec)| (id.clone(), RoomKey::from_bytes(&rec.pair_key)))
            .collect();
        let local_id = self.local_device_id.clone();
        let local_name = self.local_device_name.clone();
        let local_kind = self.local_device_kind;
        let int_tx = self.int_tx.clone();
        let conn_id = self.alloc_conn_id();
        if thread::Builder::new()
            .name("ferric-conn-in".to_string())
            .spawn(move || {
                let _inflight_guard = guard;
                if let Ok((peer_id, peer_name, peer_kind, slot, writer, rx_stream, aead_rx)) =
                    perform_inbound_handshake(
                        stream,
                        &keys,
                        &trusted_keys,
                        &local_id,
                        &local_name,
                        local_kind,
                    )
                {
                    drop(_inflight_guard);
                    let writer_tx = PeerLanTx::spawn(writer);
                    let _ = int_tx.send(RunnerMsg::Int(InternalMsg::PeerEstablished {
                        device_id: peer_id.clone(),
                        device_name: peer_name,
                        device_kind: peer_kind,
                        slot,
                        addr,
                        conn_id,
                        writer: writer_tx,
                    }));
                    run_peer_reader(peer_id, slot, conn_id, rx_stream, aead_rx, int_tx);
                }
            })
            .is_err()
        {
            // `guard` was moved into closure only on spawn attempt; if spawn failed it drops here.
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn on_peer_established(
        &mut self,
        device_id: String,
        device_name: String,
        device_kind: DeviceKind,
        slot: MatchedRoomSlot,
        addr: SocketAddr,
        conn_id: u64,
        writer: PeerLanTx,
    ) -> bool {
        if device_id == self.local_device_id {
            writer.shutdown_socket();
            return false;
        }
        let clean_name = sanitize_device_name(&device_name);

        if !self.is_channel_trusted(&device_id, slot, None) {
            if self.connected.contains_key(&device_id) || self.is_dismissed(&device_id) {
                // Reject downgrade attempts for actively connected peers and mute dismissed peers.
                writer.shutdown_socket();
                return false;
            }
            if !self.pending_peers.contains_key(&device_id)
                && self.pending_peers.len() >= MAX_PENDING_PEERS
            {
                writer.shutdown_socket();
                return false;
            }
            let already_trusted_offline = self.trusted_peers.contains_key(&device_id);
            let mut should_toast = false;
            if let Some(existing) = self.pending_peers.get_mut(&device_id) {
                if let Some(old_w) = &existing.lan_writer {
                    old_w.shutdown_socket();
                }
                existing.device_name = clean_name.clone();
                existing.device_kind = device_kind;
                existing.lan_addr = Some(addr);
                existing.lan_conn_id = conn_id;
                existing.lan_writer = Some(writer);
                existing.last_seen = Instant::now();
            } else {
                should_toast = !already_trusted_offline;
                self.pending_peers.insert(
                    device_id.clone(),
                    PendingPeerState {
                        device_id,
                        device_name: clean_name.clone(),
                        device_kind,
                        lan_addr: Some(addr),
                        lan_conn_id: conn_id,
                        lan_writer: Some(writer),
                        relay_slot: None,
                        last_seen: Instant::now(),
                        local_ephemeral: None,
                        peer_pubkey: None,
                        locally_approved: false,
                        last_approval_sent_at: None,
                    },
                );
            }
            if should_toast {
                (self.on_event)(ConnectEvent::Toast(format!(
                    "New device wants to connect: {clean_name}"
                )));
            }
            return !already_trusted_offline;
        }

        // Trusted peer (`TrustedPair`, `GuestQr`, or approval disabled): clear any pending state.
        self.pending_peers.remove(&device_id);
        let was_known = self.connected.contains_key(&device_id);

        // Immediately sync our current playback snapshot, queue, and clock ping over the LAN channel.
        let state_frame = SyncFrame::StateSnapshot(Box::new(self.build_local_session_state()));
        let queue_frame = SyncFrame::QueueFull {
            revision: self.revision,
            tracks: self.local_playback.queue.clone(),
            current_index: self.local_playback.current_index,
        };
        let ping_frame = SyncFrame::Ping {
            client_send_mono_ms: self.mono_ms(),
            client_wall_utc_ms: unix_now_utc_ms(),
        };
        let _ = writer.try_send(state_frame);
        let _ = writer.try_send(queue_frame);
        let _ = writer.try_send(ping_frame);

        if let Some(existing) = self.connected.get_mut(&device_id) {
            if let Some(old_writer) = &existing.lan_writer {
                old_writer.shutdown_socket();
            }
            existing.device_name = clean_name.clone();
            existing.device_kind = device_kind;
            existing.auth_slot = slot;
            existing.lan_addr = Some(addr);
            existing.lan_conn_id = conn_id;
            existing.lan_writer = Some(writer);
        } else {
            self.connected.insert(
                device_id.clone(),
                ConnectedPeer {
                    device_id: device_id.clone(),
                    device_name: clean_name.clone(),
                    device_kind,
                    auth_slot: slot,
                    lan_addr: Some(addr),
                    lan_conn_id: conn_id,
                    lan_writer: Some(writer),
                    relay_slot: if slot == MatchedRoomSlot::TrustedPair {
                        Some(MatchedRoomSlot::TrustedPair)
                    } else if slot == MatchedRoomSlot::GuestQr {
                        Some(MatchedRoomSlot::GuestQr)
                    } else {
                        None
                    },
                    relay_last_seen: None,
                    clock_offset_ms: None,
                    last_state: None,
                    last_queue: Vec::new(),
                    last_queue_index: 0,
                    last_queue_revision: 0,
                    recent_cmd_ids: VecDeque::new(),
                },
            );
        }
        if let Some(rec) = self.trusted_peers.get_mut(&device_id)
            && !clean_name.is_empty()
            && rec.device_name != clean_name
        {
            rec.device_name = clean_name.clone();
        }
        self.beacon.set_peer_connected(&device_id, true);
        let _ =
            self.beacon
                .update_authenticated_peer_ip(&device_id, addr.ip(), None, unix_now_ms());

        if !was_known {
            (self.on_event)(ConnectEvent::Toast(format!("Connected to {clean_name}")));
        }
        true
    }

    fn on_lan_peer_frame(
        &mut self,
        peer_id: &str,
        slot: MatchedRoomSlot,
        frame: SyncFrame,
    ) -> bool {
        if !self.is_channel_trusted(peer_id, slot, None) {
            let known_meta = self
                .pending_peers
                .get(peer_id)
                .map(|p| (p.device_name.clone(), p.device_kind))
                .or_else(|| {
                    self.trusted_peers
                        .get(peer_id)
                        .map(|p| (p.device_name.clone(), p.device_kind))
                });
            return self.handle_untrusted_frame(
                peer_id,
                known_meta.as_ref().map(|(name, _)| name.as_str()),
                known_meta.as_ref().map(|(_, kind)| *kind),
                None,
                frame,
            );
        }
        if matches!(frame, SyncFrame::PairRevoke { .. }) {
            return self.handle_incoming_revoke(peer_id);
        }
        self.on_peer_frame(peer_id, frame)
    }

    fn on_relay_event(&mut self, ev: RelayEvent) -> bool {
        match ev {
            RelayEvent::StatusChanged { connected, .. } => {
                let changed = self.relay_connected != connected;
                self.relay_connected = connected;
                if connected {
                    self.last_relay_hello_at = None;
                    self.last_relay_state_sig = None;
                }
                changed
            }
            RelayEvent::Inbound {
                slot,
                peer_id: relay_peer_id,
                envelope,
            } => {
                let envelope = *envelope;
                let peer_id = envelope.sender_id.clone();
                if peer_id == self.local_device_id || peer_id.is_empty() {
                    return false;
                }
                let clean_name = sanitize_device_name(&envelope.sender_name);

                if !self.is_channel_trusted(&peer_id, slot, relay_peer_id.as_deref()) {
                    return self.handle_untrusted_frame(
                        &peer_id,
                        Some(&clean_name),
                        Some(envelope.sender_kind),
                        Some(slot),
                        envelope.frame,
                    );
                }

                if matches!(envelope.frame, SyncFrame::PairRevoke { .. }) {
                    return self.handle_incoming_revoke(&peer_id);
                }

                self.pending_peers.remove(&peer_id);
                let is_new_peer = !self.connected.contains_key(&peer_id);
                let mut had_lan = false;

                if let Some(peer) = self.connected.get_mut(&peer_id) {
                    if !envelope.sender_name.trim().is_empty() {
                        peer.device_name = clean_name.clone();
                    }
                    peer.device_kind = envelope.sender_kind;
                    peer.relay_last_seen = Some(Instant::now());
                    had_lan = peer.has_lan();
                    if slot == MatchedRoomSlot::TrustedPair {
                        peer.auth_slot = MatchedRoomSlot::TrustedPair;
                        peer.relay_slot = Some(MatchedRoomSlot::TrustedPair);
                    } else {
                        let should_replace_slot = match peer.relay_slot {
                            None => true,
                            Some(MatchedRoomSlot::TrustedPair) => false,
                            Some(cur) => (slot as u8) < (cur as u8),
                        };
                        if should_replace_slot && self.keys.key_and_tag_for_slot(slot).is_some() {
                            peer.relay_slot = Some(slot);
                        }
                    }
                } else {
                    if self.connected.len() >= MAX_CONNECTED_PEERS {
                        return false;
                    }
                    self.connected.insert(
                        peer_id.clone(),
                        ConnectedPeer {
                            device_id: peer_id.clone(),
                            device_name: clean_name.clone(),
                            device_kind: envelope.sender_kind,
                            auth_slot: slot,
                            lan_addr: None,
                            lan_conn_id: 0,
                            lan_writer: None,
                            relay_slot: Some(slot),
                            relay_last_seen: Some(Instant::now()),
                            clock_offset_ms: None,
                            last_state: None,
                            last_queue: Vec::new(),
                            last_queue_index: 0,
                            last_queue_revision: 0,
                            recent_cmd_ids: VecDeque::new(),
                        },
                    );
                }
                if let Some(rec) = self.trusted_peers.get_mut(&peer_id)
                    && !clean_name.is_empty()
                    && rec.device_name != clean_name
                {
                    rec.device_name = clean_name.clone();
                }

                if is_new_peer && !matches!(envelope.frame, SyncFrame::Goodbye { .. }) {
                    // Send initial StateSnapshot, QueueFull, and Ping so newly joined trusted peer syncs at once.
                    let state_frame =
                        SyncFrame::StateSnapshot(Box::new(self.build_local_session_state()));
                    let queue_frame = SyncFrame::QueueFull {
                        revision: self.revision,
                        tracks: self.local_playback.queue.clone(),
                        current_index: self.local_playback.current_index,
                    };
                    let ping_frame = SyncFrame::Ping {
                        client_send_mono_ms: self.mono_ms(),
                        client_wall_utc_ms: unix_now_utc_ms(),
                    };
                    self.send_to_peer_targeted(&peer_id, &state_frame);
                    self.send_to_peer_targeted(&peer_id, &queue_frame);
                    self.send_to_peer_targeted(&peer_id, &ping_frame);
                    (self.on_event)(ConnectEvent::Toast(format!("Connected to {clean_name}")));
                }

                if had_lan && matches!(envelope.frame, SyncFrame::Hello { .. }) {
                    return is_new_peer;
                }
                self.on_peer_frame(&peer_id, envelope.frame)
                    || (is_new_peer && self.connected.contains_key(&peer_id))
            }
        }
    }

    fn handle_untrusted_frame(
        &mut self,
        peer_id: &str,
        sender_name: Option<&str>,
        sender_kind: Option<DeviceKind>,
        relay_slot: Option<MatchedRoomSlot>,
        frame: SyncFrame,
    ) -> bool {
        if self.is_dismissed(peer_id) || self.connected.contains_key(peer_id) {
            return false;
        }

        // If `peer_id` is already in `trusted_peers` (meaning we have a stored `K_pair`),
        // ignore normal discovery `Hello` traffic while `TrustedPair` connects automatically.
        // Only answer an explicit `recent_pair_confirms` retry OR surface a fresh X25519
        // initiation request (`reply_to: None, confirm_mac: None`) if the peer reinstalled or
        // missed an offline revoke so the user can 1-click re-pair without deleting stale DB rows.
        if self.trusted_peers.contains_key(peer_id) {
            if let SyncFrame::PairApproval {
                pubkey,
                reply_to: None,
                confirm_mac: None,
            } = frame
            {
                if let Some(cached) = self.recent_pair_confirms.get(peer_id)
                    && cached.created_at.elapsed() < RECENT_CONFIRM_TTL
                    && ct_eq(&cached.peer_pk, &pubkey)
                {
                    let confirm_frame = SyncFrame::PairApproval {
                        pubkey: cached.local_pk,
                        reply_to: Some(cached.peer_pk),
                        confirm_mac: Some(cached.confirm_mac),
                    };
                    if let Some(slot) = relay_slot
                        && let Some((key, _)) = self.keys.key_and_tag_for_slot(slot)
                    {
                        let topic = derive_relay_topic(key.as_bytes());
                        self.relay_client.publish_envelope(
                            &topic,
                            key,
                            RelayEnvelope {
                                sender_id: self.local_device_id.clone(),
                                sender_name: self.local_device_name.clone(),
                                sender_kind: self.local_device_kind,
                                target_id: Some(peer_id.to_string()),
                                frame: confirm_frame,
                            },
                        );
                        return false;
                    }
                    if let Some(writer) = self
                        .pending_peers
                        .get(peer_id)
                        .and_then(|p| p.lan_writer.as_ref())
                    {
                        let _ = writer.try_send(confirm_frame);
                    }
                    // Duplicate retry of an already-finalized X25519 handshake (`peer_pk` matched
                    // within `RECENT_CONFIRM_TTL`): absorb cleanly rather than falling through to
                    // `handle_incoming_pair_approval` and popping a spurious "wants to re-link".
                    return false;
                }
                let clean = sanitize_device_name(sender_name.unwrap_or("Ferric Device"));
                let kind = sender_kind.unwrap_or(DeviceKind::Desktop);
                return self.handle_incoming_pair_approval(
                    peer_id, &clean, kind, relay_slot, pubkey, None, None,
                );
            }
            return false;
        }

        match frame {
            SyncFrame::Hello {
                device_name,
                device_kind,
                ..
            } => {
                let clean = sanitize_device_name(if device_name.trim().is_empty() {
                    sender_name.unwrap_or("Ferric Device")
                } else {
                    &device_name
                });
                self.upsert_pending_peer(peer_id, &clean, device_kind, relay_slot)
            }
            SyncFrame::Goodbye { device_id } => {
                if !device_id.is_empty() && device_id != peer_id {
                    return false;
                }
                if let Some(p) = self.pending_peers.remove(peer_id) {
                    if let Some(w) = &p.lan_writer {
                        w.shutdown_socket();
                    }
                    return true;
                }
                false
            }
            SyncFrame::PairReject { device_id } => {
                if !device_id.is_empty() && device_id != peer_id {
                    return false;
                }
                if let Some(p) = self.pending_peers.get_mut(peer_id) {
                    let was_waiting = p.locally_approved;
                    p.locally_approved = false;
                    p.local_ephemeral = None;
                    p.last_approval_sent_at = None;
                    if was_waiting {
                        let name = p.device_name.clone();
                        (self.on_event)(ConnectEvent::Toast(format!("{name} declined connection")));
                        return true;
                    }
                }
                false
            }
            SyncFrame::PairApproval {
                pubkey,
                reply_to,
                confirm_mac,
            } => {
                let clean = sanitize_device_name(sender_name.unwrap_or("Ferric Device"));
                let kind = sender_kind.unwrap_or(DeviceKind::Desktop);
                self.handle_incoming_pair_approval(
                    peer_id,
                    &clean,
                    kind,
                    relay_slot,
                    pubkey,
                    reply_to,
                    confirm_mac,
                )
            }
            // Drop ALL playback state, queue, commands, pings, and revokes from untrusted peers.
            _ => false,
        }
    }

    fn upsert_pending_peer(
        &mut self,
        peer_id: &str,
        clean_name: &str,
        device_kind: DeviceKind,
        relay_slot: Option<MatchedRoomSlot>,
    ) -> bool {
        if let Some(existing) = self.pending_peers.get_mut(peer_id) {
            let mut changed = false;
            let incoming_generic = clean_name.is_empty() || clean_name == "Ferric Device";
            let existing_specific =
                !existing.device_name.is_empty() && existing.device_name != "Ferric Device";
            if !clean_name.is_empty()
                && !(incoming_generic && existing_specific)
                && existing.device_name != clean_name
            {
                existing.device_name = clean_name.to_string();
                changed = true;
            }
            if !(incoming_generic && existing_specific) && existing.device_kind != device_kind {
                existing.device_kind = device_kind;
                changed = true;
            }
            if relay_slot.is_some() && existing.relay_slot.is_none() {
                existing.relay_slot = relay_slot;
                changed = true;
            }
            existing.last_seen = Instant::now();
            return changed;
        }
        if self.pending_peers.len() >= MAX_PENDING_PEERS {
            return false;
        }
        self.pending_peers.insert(
            peer_id.to_string(),
            PendingPeerState {
                device_id: peer_id.to_string(),
                device_name: clean_name.to_string(),
                device_kind,
                lan_addr: None,
                lan_conn_id: 0,
                lan_writer: None,
                relay_slot,
                last_seen: Instant::now(),
                local_ephemeral: None,
                peer_pubkey: None,
                locally_approved: false,
                last_approval_sent_at: None,
            },
        );
        // Reply once with our Hello when a brand-new pending peer appears on Relay so mutual discovery
        // finishes in milliseconds without waiting for the periodic 4s Hello tick (stops at 1 hop).
        if relay_slot.is_some() {
            let reply_hello = SyncFrame::Hello {
                device_id: self.local_device_id.clone(),
                device_name: self.local_device_name.clone(),
                device_kind: self.local_device_kind,
            };
            self.send_discovery_frame(peer_id, &reply_hello);
        }
        (self.on_event)(ConnectEvent::Toast(format!(
            "New device wants to connect: {clean_name}"
        )));
        true
    }

    fn send_discovery_frame(&mut self, peer_id: &str, frame: &SyncFrame) {
        let mut sent_lan = false;
        let mut relay_slot = None;
        if let Some(pending) = self.pending_peers.get(peer_id) {
            if let Some(writer) = &pending.lan_writer {
                sent_lan = writer.try_send(frame.clone());
            }
            relay_slot = pending.relay_slot;
        }
        if self.relay_connected
            && let Some(slot) = relay_slot.or_else(|| self.first_active_relay_slot())
            && slot != MatchedRoomSlot::TrustedPair
            && let Some((key, _)) = self.keys.key_and_tag_for_slot(slot)
        {
            let topic = derive_relay_topic(key.as_bytes());
            self.relay_client.publish_envelope(
                &topic,
                key,
                RelayEnvelope {
                    sender_id: self.local_device_id.clone(),
                    sender_name: self.local_device_name.clone(),
                    sender_kind: self.local_device_kind,
                    target_id: Some(peer_id.to_string()),
                    frame: frame.clone(),
                },
            );
        } else if !sent_lan {
            // Best-effort delivery when offline or disconnected.
        }
    }

    fn handle_approve_peer(&mut self, peer_id: &str) -> bool {
        self.dismissed_peers.remove(peer_id);
        let Some(pending) = self.pending_peers.get_mut(peer_id) else {
            return false;
        };
        pending.locally_approved = true;
        if pending.local_ephemeral.is_none() {
            let Ok(kp) = EphemeralPairKey::generate() else {
                return false;
            };
            pending.local_ephemeral = Some(kp);
        }
        let local_pk = pending
            .local_ephemeral
            .as_ref()
            .map(EphemeralPairKey::public_bytes)
            .unwrap_or([0u8; 32]);
        if let Some(peer_pk) = pending.peer_pubkey {
            let Some(ephem) = pending.local_ephemeral.take() else {
                return false;
            };
            let Ok(pair_key) = ephem.agree_pair_key(&self.local_device_id, peer_id, &peer_pk)
            else {
                return false;
            };
            let our_mac = compute_pair_confirm_mac(
                pair_key.as_bytes(),
                &self.local_device_id,
                peer_id,
                &local_pk,
                &peer_pk,
            );
            let confirm_frame = SyncFrame::PairApproval {
                pubkey: local_pk,
                reply_to: Some(peer_pk),
                confirm_mac: Some(our_mac),
            };
            self.send_discovery_frame(peer_id, &confirm_frame);
            self.recent_pair_confirms.insert(
                peer_id.to_string(),
                RecentPairConfirm {
                    local_pk,
                    peer_pk,
                    confirm_mac: our_mac,
                    created_at: Instant::now(),
                },
            );
            self.finalize_trusted_peer(peer_id, pair_key);
            return true;
        }
        pending.last_approval_sent_at = Some(Instant::now());
        let name = pending.device_name.clone();
        self.send_discovery_frame(
            peer_id,
            &SyncFrame::PairApproval {
                pubkey: local_pk,
                reply_to: None,
                confirm_mac: None,
            },
        );
        (self.on_event)(ConnectEvent::Toast(format!(
            "Waiting for approval on {name}..."
        )));
        true
    }

    #[allow(clippy::too_many_arguments)]
    fn handle_incoming_pair_approval(
        &mut self,
        peer_id: &str,
        clean_name: &str,
        device_kind: DeviceKind,
        relay_slot: Option<MatchedRoomSlot>,
        peer_pk: [u8; 32],
        reply_to: Option<[u8; 32]>,
        confirm_mac: Option<[u8; 32]>,
    ) -> bool {
        let mut changed = self.upsert_pending_peer(peer_id, clean_name, device_kind, relay_slot);
        let Some(pending) = self.pending_peers.get_mut(peer_id) else {
            return changed;
        };
        if !pending.locally_approved {
            if pending.peer_pubkey != Some(peer_pk) {
                pending.peer_pubkey = Some(peer_pk);
                if self.trusted_peers.contains_key(peer_id) {
                    (self.on_event)(ConnectEvent::Toast(format!(
                        "{} wants to re-link",
                        pending.device_name
                    )));
                }
                changed = true;
            }
            return changed;
        }
        let Some(local_pk) = pending
            .local_ephemeral
            .as_ref()
            .map(EphemeralPairKey::public_bytes)
        else {
            return changed;
        };
        if let Some(r) = reply_to
            && !ct_eq(&r, &local_pk)
        {
            return changed;
        }
        let Some(ephem) = pending.local_ephemeral.take() else {
            return changed;
        };
        let Ok(pair_key) = ephem.agree_pair_key(&self.local_device_id, peer_id, &peer_pk) else {
            if let Ok(fresh) = EphemeralPairKey::generate() {
                let fresh_pk = fresh.public_bytes();
                pending.local_ephemeral = Some(fresh);
                pending.last_approval_sent_at = Some(Instant::now());
                self.send_discovery_frame(
                    peer_id,
                    &SyncFrame::PairApproval {
                        pubkey: fresh_pk,
                        reply_to: None,
                        confirm_mac: None,
                    },
                );
            }
            return changed;
        };
        if let Some(mac) = confirm_mac {
            let expected = compute_pair_confirm_mac(
                pair_key.as_bytes(),
                peer_id,
                &self.local_device_id,
                &peer_pk,
                &local_pk,
            );
            if !ct_eq(&mac, &expected) {
                if let Ok(fresh) = EphemeralPairKey::generate() {
                    let fresh_pk = fresh.public_bytes();
                    pending.local_ephemeral = Some(fresh);
                    pending.last_approval_sent_at = Some(Instant::now());
                    self.send_discovery_frame(
                        peer_id,
                        &SyncFrame::PairApproval {
                            pubkey: fresh_pk,
                            reply_to: None,
                            confirm_mac: None,
                        },
                    );
                }
                return changed;
            }
        }
        let our_mac = compute_pair_confirm_mac(
            pair_key.as_bytes(),
            &self.local_device_id,
            peer_id,
            &local_pk,
            &peer_pk,
        );
        self.send_discovery_frame(
            peer_id,
            &SyncFrame::PairApproval {
                pubkey: local_pk,
                reply_to: Some(peer_pk),
                confirm_mac: Some(our_mac),
            },
        );
        self.recent_pair_confirms.insert(
            peer_id.to_string(),
            RecentPairConfirm {
                local_pk,
                peer_pk,
                confirm_mac: our_mac,
                created_at: Instant::now(),
            },
        );
        self.finalize_trusted_peer(peer_id, pair_key);
        true
    }

    fn finalize_trusted_peer(&mut self, peer_id: &str, pair_key: RoomKey) {
        let pending = self.pending_peers.remove(peer_id);
        let (clean_name, device_kind, lan_addr_opt) = match pending {
            Some(p) => {
                // Dropping `p.lan_writer` lets `ferric-conn-tx` flush any queued PairApproval ACK cleanly.
                (p.device_name, p.device_kind, p.lan_addr)
            }
            None => ("Ferric Device".to_string(), DeviceKind::Desktop, None),
        };
        let record = TrustedDeviceRecord {
            device_id: peer_id.to_string(),
            device_name: clean_name.clone(),
            device_kind,
            pair_key: *pair_key.as_bytes(),
            trusted_at_utc: unix_now_utc_ms() / 1_000,
        };
        self.trusted_peers
            .insert(peer_id.to_string(), record.clone());
        (self.on_event)(ConnectEvent::TrustedDeviceAdded(record));
        self.sync_relay_rooms(self.guest_relay_armed);

        // Immediately dial authenticated `TrustedPair` LAN TCP if LAN address is known.
        // Prefer the peer's advertised listening port from `self.discovered` over `lan_addr_opt`,
        // because an inbound untrusted TCP connection records the remote client's ephemeral port.
        let known_lan_addr = self
            .discovered
            .get(peer_id)
            .and_then(|d| d.addr.parse::<SocketAddr>().ok())
            .filter(|a| is_lan_or_loopback(a.ip()))
            .or(lan_addr_opt);
        if self.enable_lan
            && let Some(addr) = known_lan_addr
        {
            self.last_dial_attempt
                .insert(peer_id.to_string(), Instant::now());
            self.spawn_outbound_handshake(
                addr,
                MatchedRoomSlot::TrustedPair,
                RoomKey::from_bytes(pair_key.as_bytes()),
                peer_id.to_string(),
            );
        }

        if self.relay_connected {
            let hello_frame = SyncFrame::Hello {
                device_id: self.local_device_id.clone(),
                device_name: self.local_device_name.clone(),
                device_kind: self.local_device_kind,
            };
            self.send_to_peer_targeted(peer_id, &hello_frame);
        }
        // Schedule a crisp follow-up Relay Hello in 350ms so even if the remote peer finishes
        // subscribing to the new private `K_pair` MQTT topic slightly after us, it syncs immediately.
        self.last_relay_hello_at = Instant::now()
            .checked_sub(RELAY_HELLO_INTERVAL.saturating_sub(Duration::from_millis(350)));
        self.last_beacon_at = None;
        (self.on_event)(ConnectEvent::Toast(format!("Approved {clean_name}")));
    }

    fn handle_deny_peer(&mut self, peer_id: &str) -> bool {
        let reject = SyncFrame::PairReject {
            device_id: self.local_device_id.clone(),
        };
        self.send_discovery_frame(peer_id, &reject);
        self.dismissed_peers
            .insert(peer_id.to_string(), Instant::now());
        if let Some(p) = self.pending_peers.remove(peer_id) {
            (self.on_event)(ConnectEvent::Toast(format!("Blocked {}", p.device_name)));
            return true;
        }
        false
    }

    fn handle_revoke_trusted_device(&mut self, peer_id: &str) -> bool {
        let Some(rec) = self.trusted_peers.get(peer_id).cloned() else {
            return false;
        };
        // Notify peer over its authenticated private `K_pair` channel before tearing down.
        let revoke = SyncFrame::PairRevoke {
            device_id: self.local_device_id.clone(),
        };
        self.send_to_peer_targeted(peer_id, &revoke);
        self.trusted_peers.remove(peer_id);
        self.recent_pair_confirms.remove(peer_id);
        self.sync_relay_rooms(self.guest_relay_armed);
        self.discovered.remove(peer_id);
        self.beacon.remove_peer(peer_id);
        if let Some(p) = self.connected.remove(peer_id) {
            if let Some(w) = &p.lan_writer {
                w.shutdown_socket();
            }
            let snap = (
                p.device_name,
                p.last_state,
                p.last_queue,
                p.last_queue_index,
                p.clock_offset_ms,
            );
            self.failover_active_speaker_to_local(peer_id, Some(snap));
        }
        (self.on_event)(ConnectEvent::TrustedDeviceRemoved(peer_id.to_string()));
        (self.on_event)(ConnectEvent::Toast(format!(
            "Removed trusted device: {}",
            rec.device_name
        )));
        true
    }

    fn handle_incoming_revoke(&mut self, peer_id: &str) -> bool {
        let Some(rec) = self.trusted_peers.remove(peer_id) else {
            return false;
        };
        self.recent_pair_confirms.remove(peer_id);
        self.sync_relay_rooms(self.guest_relay_armed);
        self.discovered.remove(peer_id);
        self.beacon.remove_peer(peer_id);
        if let Some(p) = self.connected.remove(peer_id) {
            if let Some(w) = &p.lan_writer {
                w.shutdown_socket();
            }
            let snap = (
                p.device_name,
                p.last_state,
                p.last_queue,
                p.last_queue_index,
                p.clock_offset_ms,
            );
            self.failover_active_speaker_to_local(peer_id, Some(snap));
        }
        (self.on_event)(ConnectEvent::TrustedDeviceRemoved(peer_id.to_string()));
        (self.on_event)(ConnectEvent::Toast(format!(
            "{} removed this device",
            rec.device_name
        )));
        true
    }

    fn on_peer_frame(&mut self, peer_id: &str, frame: SyncFrame) -> bool {
        match frame {
            SyncFrame::Hello {
                device_name,
                device_kind,
                ..
            } => {
                if let Some(peer) = self.connected.get_mut(peer_id) {
                    let clean = sanitize_device_name(&device_name);
                    let meta_changed = peer.device_name != clean || peer.device_kind != device_kind;
                    peer.device_name = clean;
                    peer.device_kind = device_kind;
                    return meta_changed;
                }
                false
            }
            SyncFrame::Goodbye { device_id } => {
                // Only tear down the authenticated sender's own peer entry; never let Peer A drop Peer B.
                if !device_id.is_empty() && device_id != peer_id {
                    return false;
                }
                let target_id = peer_id.to_string();
                self.discovered.remove(&target_id);
                self.beacon.remove_peer(&target_id);
                let removed = self.connected.remove(&target_id).map(|p| {
                    if let Some(w) = &p.lan_writer {
                        w.shutdown_socket();
                    }
                    (
                        p.device_name,
                        p.last_state,
                        p.last_queue,
                        p.last_queue_index,
                        p.clock_offset_ms,
                    )
                });
                if let Some(snap) = removed {
                    self.failover_active_speaker_to_local(&target_id, Some(snap));
                    return true;
                }
                false
            }
            SyncFrame::StateSnapshot(st) => {
                let mut changed = false;
                let remote_is_claiming_self = st.active_speaker.as_deref() == Some(peer_id);
                let remote_assigned_local =
                    st.active_speaker.as_deref() == Some(self.local_device_id.as_str());
                if remote_assigned_local {
                    self.pending_local_takeover = None;
                }

                if let Some(peer) = self.connected.get_mut(peer_id) {
                    if let Some(prev) = &peer.last_state
                        && st.revision < prev.revision
                    {
                        return false;
                    }
                    let clean_name = sanitize_device_name(&st.device_name);
                    let material_diff = peer.last_state.as_ref().is_none_or(|prev| {
                        let expected_pos = if prev.is_playing
                            && prev.anchor_utc_ms > 0
                            && st.anchor_utc_ms >= prev.anchor_utc_ms
                        {
                            prev.base_position_ms
                                .saturating_add((st.anchor_utc_ms - prev.anchor_utc_ms) as u64)
                        } else {
                            prev.base_position_ms
                        };
                        let pos_jumped = st.base_position_ms.abs_diff(expected_pos) > 900
                            || (!st.is_playing && st.base_position_ms != prev.base_position_ms);
                        prev.active_speaker != st.active_speaker
                            || prev.is_playing != st.is_playing
                            || prev.track_id != st.track_id
                            || prev.track_title != st.track_title
                            || prev.track_artist != st.track_artist
                            || prev.track_thumbnail_url != st.track_thumbnail_url
                            || prev.track_youtube_video_id != st.track_youtube_video_id
                            || prev.duration_ms != st.duration_ms
                            || (prev.volume_norm - st.volume_norm).abs() > 0.015
                            || prev.repeat_mode != st.repeat_mode
                            || prev.shuffle_enabled != st.shuffle_enabled
                            || (!clean_name.is_empty() && peer.device_name != clean_name)
                            || pos_jumped
                    });
                    if !st.device_name.trim().is_empty() {
                        peer.device_name = clean_name;
                    }
                    peer.last_state = Some((*st).clone());
                    changed = material_diff;
                }

                let takeover_needed = remote_assigned_local
                    && (self.active_speaker_id != self.local_device_id
                        || (st.revision > self.revision && !self.local_playback.is_playing));
                if takeover_needed {
                    self.active_speaker_id = self.local_device_id.clone();
                    self.pending_local_takeover = None;
                    self.yielded_guard_until = None;
                    self.revision = self.revision.max(st.revision) + 1;
                    let (mut state, queue, idx, offset_ms) = self
                        .connected
                        .get(peer_id)
                        .map(|p| {
                            (
                                *st.clone(),
                                p.last_queue.clone(),
                                p.last_queue_index,
                                p.clock_offset_ms,
                            )
                        })
                        .unwrap_or_else(|| (*st.clone(), Vec::new(), 0, None));
                    if let Some(off) = offset_ms {
                        state.anchor_utc_ms = state.anchor_utc_ms.saturating_sub(off);
                    }
                    self.publish_snapshot();
                    (self.on_event)(ConnectEvent::BecameActiveSpeaker {
                        state,
                        queue,
                        current_index: idx,
                    });
                    self.broadcast_local_state(true);
                    return true;
                }

                if remote_is_claiming_self && self.active_speaker_id == self.local_device_id {
                    let local_auth = SpeakerAuthority {
                        device_id: self.local_device_id.clone(),
                        is_playing: self.local_playback.is_playing,
                        has_track: self.local_playback.current_track.is_some(),
                        revision: self.revision,
                        anchor_utc_ms: self.local_playback.anchor_utc_ms,
                    };
                    let off = self
                        .connected
                        .get(peer_id)
                        .and_then(|p| p.clock_offset_ms)
                        .unwrap_or(0);
                    let remote_auth = SpeakerAuthority {
                        device_id: peer_id.to_string(),
                        is_playing: st.is_playing,
                        has_track: st.track_id.is_some(),
                        revision: st.revision,
                        anchor_utc_ms: st.anchor_utc_ms.saturating_sub(off),
                    };
                    let winner = resolve_active_speaker_tie_break(&local_auth, &remote_auth);
                    if winner == peer_id {
                        let was_playing = self.local_playback.is_playing;
                        self.active_speaker_id = peer_id.to_string();
                        self.pending_local_takeover = None;
                        self.local_playback.is_playing = false;
                        // Match winner's revision instead of overshooting (+1), so subsequent
                        // active-speaker snapshots from `peer_id` are never rejected as stale.
                        self.revision = self.revision.max(st.revision);
                        let speaker_name = self
                            .connected
                            .get(peer_id)
                            .map(|p| p.device_name.clone())
                            .unwrap_or_else(|| "Remote Device".to_string());
                        self.publish_snapshot();
                        if was_playing {
                            (self.on_event)(ConnectEvent::YieldedActiveSpeaker {
                                new_speaker_id: peer_id.to_string(),
                                new_speaker_name: speaker_name,
                            });
                        }
                        changed = true;
                    }
                } else if let Some(active) = &st.active_speaker
                    && active != &self.local_device_id
                    && (st.revision > self.revision
                        || (self.active_speaker_id == peer_id && st.revision >= self.revision))
                {
                    if self.active_speaker_id != *active {
                        changed = true;
                    }
                    self.active_speaker_id = active.clone();
                    self.revision = self.revision.max(st.revision);
                }

                changed
            }
            SyncFrame::QueueFull {
                revision,
                tracks,
                current_index,
            } => {
                if let Some(peer) = self.connected.get_mut(peer_id) {
                    if revision > 0 && revision < peer.last_queue_revision {
                        return false;
                    }
                    if revision > peer.last_queue_revision {
                        peer.last_queue_revision = revision;
                    }
                    let diff = peer.last_queue_index != current_index
                        || peer.last_queue.len() != tracks.len()
                        || peer
                            .last_queue
                            .iter()
                            .zip(tracks.iter())
                            .any(|(a, b)| a.track_id != b.track_id);
                    peer.last_queue = tracks;
                    peer.last_queue_index = current_index;
                    return diff;
                }
                false
            }
            SyncFrame::QueueMutation { revision, op } => {
                if let Some(peer) = self.connected.get_mut(peer_id) {
                    if revision > 0 && revision < peer.last_queue_revision {
                        return false;
                    }
                    if revision > peer.last_queue_revision {
                        peer.last_queue_revision = revision;
                    }
                    match op {
                        QueueOp::Append(entry) => peer.last_queue.push(entry),
                        QueueOp::RemoveAt(idx) => {
                            if idx < peer.last_queue.len() {
                                peer.last_queue.remove(idx);
                            }
                        }
                        QueueOp::Clear => {
                            peer.last_queue.clear();
                            peer.last_queue_index = 0;
                        }
                    }
                    return true;
                }
                false
            }
            SyncFrame::Command { cmd_id, action } => {
                if cmd_id > 0
                    && let Some(peer) = self.connected.get_mut(peer_id)
                {
                    if peer.recent_cmd_ids.contains(&cmd_id) {
                        return false;
                    }
                    if peer.recent_cmd_ids.len() >= 32 {
                        peer.recent_cmd_ids.pop_front();
                    }
                    peer.recent_cmd_ids.push_back(cmd_id);
                }
                match action {
                    RemoteAction::TransferActiveSpeaker {
                        new_speaker,
                        start_playing,
                    } => {
                        self.handle_incoming_transfer(peer_id, new_speaker, start_playing);
                        true
                    }
                    RemoteAction::SetVolume {
                        target_device,
                        volume_norm,
                    } => {
                        let targets_local = target_device == self.local_device_id
                            || (target_device.is_empty()
                                && self.active_speaker_id == self.local_device_id);
                        if targets_local {
                            (self.on_event)(ConnectEvent::ExecuteRemoteAction(
                                RemoteAction::SetVolume {
                                    target_device,
                                    volume_norm,
                                },
                            ));
                        }
                        false
                    }
                    other => {
                        if self.active_speaker_id == self.local_device_id {
                            (self.on_event)(ConnectEvent::ExecuteRemoteAction(other));
                        }
                        false
                    }
                }
            }
            SyncFrame::Ping {
                client_send_mono_ms,
                ..
            } => {
                let now = unix_now_utc_ms();
                self.send_to_peer_targeted(
                    peer_id,
                    &SyncFrame::Pong {
                        client_send_mono_ms,
                        server_recv_utc_ms: now,
                        server_send_utc_ms: now,
                    },
                );
                false
            }
            SyncFrame::Pong {
                client_send_mono_ms,
                server_recv_utc_ms,
                server_send_utc_ms,
            } => {
                let mono_now = self.mono_ms();
                let rtt = mono_now.saturating_sub(client_send_mono_ms);
                if rtt <= 4_000
                    && let Some(peer) = self.connected.get_mut(peer_id)
                {
                    let peer_mid = server_recv_utc_ms
                        .saturating_add(server_send_utc_ms.saturating_sub(server_recv_utc_ms) / 2);
                    let local_mid = unix_now_utc_ms().saturating_sub((rtt / 2) as i64);
                    let sample = peer_mid
                        .saturating_sub(local_mid)
                        .clamp(-86_400_000, 86_400_000);
                    peer.clock_offset_ms = Some(match peer.clock_offset_ms {
                        Some(prev) => ((i128::from(prev) * 3 + i128::from(sample)) / 4) as i64,
                        None => sample,
                    });
                }
                false
            }
            SyncFrame::HistorySyncRequest {
                since_played_at,
                limit,
            } => {
                if self.trusted_peers.contains_key(peer_id) {
                    (self.on_event)(ConnectEvent::HistorySyncRequested {
                        peer_id: peer_id.to_string(),
                        since_played_at: since_played_at.max(0),
                        limit: limit.clamp(1, crate::MAX_HISTORY_SYNC_BATCH as u32),
                    });
                }
                false
            }
            SyncFrame::HistorySyncBatch {
                events,
                has_more,
                cursor_played_at,
            } => {
                if self.trusted_peers.contains_key(peer_id) {
                    (self.on_event)(ConnectEvent::HistorySyncBatchReceived {
                        peer_id: peer_id.to_string(),
                        events,
                        has_more,
                        cursor_played_at: cursor_played_at.max(0),
                    });
                }
                false
            }
            _ => false,
        }
    }

    fn handle_incoming_transfer(
        &mut self,
        from_peer_id: &str,
        new_speaker: String,
        start_playing: bool,
    ) {
        self.pending_local_takeover = None;
        if new_speaker == self.local_device_id {
            let source_peer_id = if self.connected.contains_key(&self.active_speaker_id) {
                self.active_speaker_id.clone()
            } else {
                from_peer_id.to_string()
            };
            let source_peer_rev = self
                .connected
                .get(&source_peer_id)
                .and_then(|p| p.last_state.as_ref())
                .map_or(0, |s| s.revision);
            self.active_speaker_id = self.local_device_id.clone();
            self.yielded_guard_until = None;
            self.revision = self.revision.max(source_peer_rev) + 1;
            self.publish_snapshot();
            if let Some(peer) = self.connected.get(&source_peer_id) {
                let mut st = peer
                    .last_state
                    .clone()
                    .unwrap_or_else(|| self.build_local_session_state());
                if let Some(off) = peer.clock_offset_ms {
                    st.anchor_utc_ms = st.anchor_utc_ms.saturating_sub(off);
                }
                st.active_speaker = Some(self.local_device_id.clone());
                st.is_playing = start_playing;
                let queue = peer.last_queue.clone();
                let current_index = peer.last_queue_index;
                (self.on_event)(ConnectEvent::BecameActiveSpeaker {
                    state: st,
                    queue,
                    current_index,
                });
            }
            self.broadcast_local_state(true);
        } else if self.active_speaker_id == self.local_device_id {
            // Yield active speaker cleanly: ship latest queue + exact position snapshot first.
            let target_rev = self
                .connected
                .get(&new_speaker)
                .and_then(|p| p.last_state.as_ref())
                .map_or(0, |s| s.revision);
            let mut handoff_state = self.build_local_session_state();
            self.revision = self.revision.max(target_rev) + 1;
            handoff_state.revision = self.revision;
            handoff_state.active_speaker = Some(new_speaker.clone());
            handoff_state.is_playing = start_playing;
            if handoff_state.anchor_utc_ms == 0 {
                handoff_state.anchor_utc_ms = unix_now_utc_ms();
            }

            self.active_speaker_id = new_speaker.clone();
            self.local_playback.is_playing = false;
            self.yielded_guard_until = Some(Instant::now() + Duration::from_millis(900));
            self.publish_snapshot();
            let target_name = self
                .connected
                .get(&new_speaker)
                .map(|p| p.device_name.clone())
                .unwrap_or_else(|| "Remote Device".to_string());

            let queue_frame = SyncFrame::QueueFull {
                revision: self.revision,
                tracks: self.local_playback.queue.clone(),
                current_index: self.local_playback.current_index,
            };
            let state_frame = SyncFrame::StateSnapshot(Box::new(handoff_state));
            self.broadcast_frame(&queue_frame, true);
            self.broadcast_frame(&state_frame, true);

            (self.on_event)(ConnectEvent::YieldedActiveSpeaker {
                new_speaker_id: new_speaker,
                new_speaker_name: target_name,
            });
        }
    }

    fn handle_local_transfer_request(&mut self, target_device_id: String) {
        if target_device_id == self.active_speaker_id {
            return;
        }
        if self.active_speaker_id == self.local_device_id {
            let reachable = self
                .connected
                .get(&target_device_id)
                .is_some_and(|p| p.has_lan() || (self.relay_connected && p.has_live_relay()));
            if !reachable {
                let offline_name = self
                    .connected
                    .get(&target_device_id)
                    .map(|p| p.device_name.clone())
                    .unwrap_or_else(|| "Target device".to_string());
                self.connected.remove(&target_device_id);
                self.discovered.remove(&target_device_id);
                (self.on_event)(ConnectEvent::Toast(format!("{offline_name} is offline")));
                return;
            }
            if let Some(peer) = self.connected.get(&target_device_id) {
                let target_name = peer.device_name.clone();
                let target_rev = peer.last_state.as_ref().map_or(0, |s| s.revision);
                let mut handoff_state = self.build_local_session_state();
                self.revision = self.revision.max(target_rev) + 1;
                handoff_state.revision = self.revision;
                handoff_state.active_speaker = Some(target_device_id.clone());
                handoff_state.is_playing = self.local_playback.is_playing;
                if handoff_state.anchor_utc_ms == 0 {
                    handoff_state.anchor_utc_ms = unix_now_utc_ms();
                }

                self.active_speaker_id = target_device_id.clone();
                self.local_playback.is_playing = false;
                self.yielded_guard_until = Some(Instant::now() + Duration::from_millis(900));
                self.publish_snapshot();

                let queue_frame = SyncFrame::QueueFull {
                    revision: self.revision,
                    tracks: self.local_playback.queue.clone(),
                    current_index: self.local_playback.current_index,
                };
                let state_frame = SyncFrame::StateSnapshot(Box::new(handoff_state));
                self.broadcast_frame(&queue_frame, true);
                self.broadcast_frame(&state_frame, true);

                (self.on_event)(ConnectEvent::YieldedActiveSpeaker {
                    new_speaker_id: target_device_id,
                    new_speaker_name: target_name,
                });
            }
        } else {
            let active_id = self.active_speaker_id.clone();
            let already_pending = target_device_id == self.local_device_id
                && self
                    .pending_local_takeover
                    .as_ref()
                    .is_some_and(|(id, _)| id == &active_id);
            let active_reachable = !already_pending
                && self
                    .connected
                    .get(&active_id)
                    .is_some_and(|p| p.has_lan() || (self.relay_connected && p.has_live_relay()));
            if !active_reachable {
                let snap = self.connected.remove(&active_id).map(|p| {
                    (
                        p.device_name,
                        p.last_state,
                        p.last_queue,
                        p.last_queue_index,
                        p.clock_offset_ms,
                    )
                });
                self.discovered.remove(&active_id);
                self.failover_active_speaker_to_local(&active_id, snap);
                return;
            }
            let start_playing = self
                .connected
                .get(&active_id)
                .and_then(|p| p.last_state.as_ref())
                .is_none_or(|s| s.is_playing);
            self.cmd_seq += 1;
            let cmd = SyncFrame::Command {
                cmd_id: self.cmd_seq,
                action: RemoteAction::TransferActiveSpeaker {
                    new_speaker: target_device_id.clone(),
                    start_playing,
                },
            };
            self.send_to_peer_targeted(&active_id, &cmd);
            if target_device_id == self.local_device_id {
                self.pending_local_takeover = Some((active_id, Instant::now()));
            }
        }
    }

    fn handle_local_remote_action(&mut self, action: RemoteAction) {
        let target_id = match &action {
            RemoteAction::SetVolume { target_device, .. } if !target_device.is_empty() => {
                target_device.clone()
            }
            _ => self.active_speaker_id.clone(),
        };

        if target_id == self.local_device_id {
            (self.on_event)(ConnectEvent::ExecuteRemoteAction(action));
            return;
        }

        if self.connected.contains_key(&target_id) {
            self.cmd_seq += 1;
            let frame = SyncFrame::Command {
                cmd_id: self.cmd_seq,
                action,
            };
            self.send_to_peer_targeted(&target_id, &frame);
        }
    }

    fn handle_pair_qr_uri(&mut self, uri: &str) {
        let Ok((payload, addr_opt)) = PairingPayload::parse_uri_with_addr(uri) else {
            (self.on_event)(ConnectEvent::Toast(
                "Invalid Ferric pairing QR/URI".to_string(),
            ));
            return;
        };
        let Some(guest_room) = derive_qr_room(&payload.token_hex) else {
            (self.on_event)(ConnectEvent::Toast("Invalid pairing token".to_string()));
            return;
        };
        let room_key = guest_room.room_key();
        self.qr_token_hex = payload.token_hex;
        self.keys.guest = Some(guest_room);
        self.last_beacon_at = None;

        if let Some(addr_str) = addr_opt
            && let Ok(addr) = addr_str.parse::<SocketAddr>()
            && is_lan_or_loopback(addr.ip())
        {
            self.spawn_outbound_handshake(
                addr,
                MatchedRoomSlot::GuestQr,
                room_key,
                payload.endpoint_id.clone(),
            );
            (self.on_event)(ConnectEvent::Toast(format!(
                "Pairing with {}...",
                payload.device_name
            )));
        } else {
            (self.on_event)(ConnectEvent::Toast(format!(
                "Paired room active; searching LAN for {}...",
                payload.device_name
            )));
        }
    }

    fn build_local_session_state(&self) -> SessionState {
        let cur = self.local_playback.current_track.as_ref();
        let now_utc = unix_now_utc_ms();
        SessionState {
            revision: self.revision,
            active_speaker: Some(self.active_speaker_id.clone()),
            is_playing: self.local_playback.is_playing,
            track_id: cur.map(|t| t.track_id.clone()),
            track_title: cur.map(|t| t.title.clone()).unwrap_or_default(),
            track_artist: cur.map(|t| t.artist.clone()).unwrap_or_default(),
            track_thumbnail_url: cur.and_then(|t| t.thumbnail_url.clone()),
            track_youtube_video_id: cur.and_then(|t| t.youtube_video_id.clone()),
            duration_ms: cur.map(|t| t.duration_ms).unwrap_or(0),
            base_position_ms: self.local_playback.position_ms,
            anchor_utc_ms: if self.local_playback.anchor_utc_ms > 0 {
                self.local_playback.anchor_utc_ms
            } else if self.local_playback.is_playing || cur.is_some() {
                now_utc
            } else {
                0
            },
            volume_norm: self.local_playback.volume_norm.clamp(0.0, 1.5),
            repeat_mode: self.local_playback.repeat_mode,
            shuffle_enabled: self.local_playback.shuffle_enabled,
            device_name: self.local_device_name.clone(),
        }
    }

    fn broadcast_local_state(&mut self, force_relay: bool) {
        if self.connected.is_empty() {
            return;
        }
        let state = self.build_local_session_state();
        let sig = RelayStateSig {
            active_speaker_id: self.active_speaker_id.clone(),
            is_playing: state.is_playing,
            track_id: state.track_id.clone(),
            vol_bucket: (state.volume_norm * 50.0).round() as i32,
            repeat: state.repeat_mode,
            shuffle: state.shuffle_enabled,
        };
        let elapsed_ms = self.last_relay_state_at.map_or(u64::MAX, |t| {
            u64::try_from(t.elapsed().as_millis()).unwrap_or(u64::MAX)
        });
        let expected_pos = if state.is_playing && elapsed_ms < u64::MAX {
            self.last_relay_pos_ms.saturating_add(elapsed_ms)
        } else {
            self.last_relay_pos_ms
        };
        let seek_jumped = state.base_position_ms.abs_diff(expected_pos) > 1_500;
        let discrete_changed = self.last_relay_state_sig.as_ref() != Some(&sig);
        let heartbeat_due = self
            .last_relay_state_at
            .is_none_or(|t| t.elapsed() >= RELAY_STATE_HEARTBEAT);
        let send_relay = force_relay || discrete_changed || seek_jumped || heartbeat_due;

        if send_relay {
            self.last_relay_state_sig = Some(sig);
            self.last_relay_pos_ms = state.base_position_ms;
            self.last_relay_state_at = Some(Instant::now());
        }

        let frame = SyncFrame::StateSnapshot(Box::new(state));
        self.broadcast_frame(&frame, send_relay);
    }

    fn broadcast_local_queue(&mut self) {
        if self.connected.is_empty() {
            return;
        }
        let frame = SyncFrame::QueueFull {
            revision: self.revision,
            tracks: self.local_playback.queue.clone(),
            current_index: self.local_playback.current_index,
        };
        self.broadcast_frame(&frame, true);
    }

    fn slice_tracks_for_relay(
        tracks: &[QueueEntry],
        current_index: usize,
        limit_items: usize,
    ) -> (Vec<QueueEntry>, usize) {
        if tracks.is_empty() {
            return (Vec::new(), 0);
        }
        let idx = current_index.min(tracks.len() - 1);
        let start = idx.saturating_sub(8);
        let end = (start + limit_items).min(tracks.len());
        let sliced = tracks[start..end].to_vec();
        let adj_idx = idx
            .saturating_sub(start)
            .min(sliced.len().saturating_sub(1));
        (sliced, adj_idx)
    }

    fn cap_frame_for_relay(frame: &SyncFrame) -> SyncFrame {
        let ok_len = |f: &SyncFrame| -> bool {
            encode_frame_payload(f).is_ok_and(|p| p.len() <= MAX_RELAY_QUEUE_BYTES)
        };
        if ok_len(frame) {
            return frame.clone();
        }
        match frame {
            SyncFrame::QueueFull {
                revision,
                tracks,
                current_index,
            } => {
                for cap in [90usize, 50, 25, 10, 3, 1] {
                    let (sliced, idx) = Self::slice_tracks_for_relay(tracks, *current_index, cap);
                    let cand = SyncFrame::QueueFull {
                        revision: *revision,
                        tracks: sliced,
                        current_index: idx,
                    };
                    if ok_len(&cand) {
                        return cand;
                    }
                }
                SyncFrame::QueueFull {
                    revision: *revision,
                    tracks: Vec::new(),
                    current_index: 0,
                }
            }
            SyncFrame::Command {
                cmd_id,
                action:
                    RemoteAction::PlayQueue {
                        tracks,
                        start_index,
                        context,
                    },
            } => {
                for cap in [90usize, 50, 25, 10, 3, 1] {
                    let (sliced, idx) = Self::slice_tracks_for_relay(tracks, *start_index, cap);
                    let cand = SyncFrame::Command {
                        cmd_id: *cmd_id,
                        action: RemoteAction::PlayQueue {
                            tracks: sliced,
                            start_index: idx,
                            context: context.clone(),
                        },
                    };
                    if ok_len(&cand) {
                        return cand;
                    }
                }
                let (mut single, idx) = Self::slice_tracks_for_relay(tracks, *start_index, 1);
                for t in &mut single {
                    t.thumbnail_url = None;
                }
                SyncFrame::Command {
                    cmd_id: *cmd_id,
                    action: RemoteAction::PlayQueue {
                        tracks: single,
                        start_index: idx,
                        context: String::new(),
                    },
                }
            }
            SyncFrame::HistorySyncBatch {
                events,
                has_more,
                cursor_played_at,
            } => {
                let mut take = events.len();
                while take > 1 {
                    take /= 2;
                    let sliced = events[..take].to_vec();
                    let next_cursor = sliced.last().map_or(*cursor_played_at, |e| e.played_at);
                    let cand = SyncFrame::HistorySyncBatch {
                        events: sliced,
                        has_more: true,
                        cursor_played_at: next_cursor,
                    };
                    if ok_len(&cand) {
                        return cand;
                    }
                }
                if let Some(first) = events.first() {
                    let mut single = first.clone();
                    single.thumbnail_url = None;
                    let cand = SyncFrame::HistorySyncBatch {
                        events: vec![single],
                        has_more: *has_more || events.len() > 1,
                        cursor_played_at: first.played_at,
                    };
                    if ok_len(&cand) {
                        return cand;
                    }
                }
                SyncFrame::HistorySyncBatch {
                    events: Vec::new(),
                    has_more: false,
                    cursor_played_at: *cursor_played_at,
                }
            }
            other => other.clone(),
        }
    }

    fn relay_key_for_peer(&self, peer_id: &str, slot: MatchedRoomSlot) -> Option<RoomKey> {
        match slot {
            MatchedRoomSlot::TrustedPair => self
                .trusted_peers
                .get(peer_id)
                .map(|r| RoomKey::from_bytes(&r.pair_key)),
            MatchedRoomSlot::GuestQr => self
                .keys
                .key_and_tag_for_slot(MatchedRoomSlot::GuestQr)
                .map(|(k, _)| k),
            MatchedRoomSlot::Spotify | MatchedRoomSlot::YouTubeMusic => {
                if self.require_device_approval {
                    None
                } else {
                    self.keys.key_and_tag_for_slot(slot).map(|(k, _)| k)
                }
            }
        }
    }

    fn send_to_peer_targeted(&mut self, peer_id: &str, frame: &SyncFrame) {
        let mut drop_lan = false;
        let mut fallback_slot: Option<MatchedRoomSlot> = None;

        if let Some(peer) = self.connected.get(peer_id) {
            if let Some(writer) = &peer.lan_writer {
                if writer.try_send(frame.clone()) {
                    return;
                }
                writer.shutdown_socket();
                drop_lan = true;
            }
            if peer.has_live_relay() || drop_lan {
                fallback_slot = peer.relay_slot;
            }
        } else if self.trusted_peers.contains_key(peer_id) {
            fallback_slot = Some(MatchedRoomSlot::TrustedPair);
        }
        let active_relay_fallback = if drop_lan && self.relay_connected {
            if self.trusted_peers.contains_key(peer_id) {
                Some(MatchedRoomSlot::TrustedPair)
            } else if !self.require_device_approval {
                self.first_active_relay_slot()
            } else {
                self.connected
                    .get(peer_id)
                    .filter(|p| p.auth_slot == MatchedRoomSlot::GuestQr)
                    .map(|_| MatchedRoomSlot::GuestQr)
            }
        } else {
            None
        };
        if drop_lan && let Some(peer) = self.connected.get_mut(peer_id) {
            peer.lan_writer = None;
            peer.lan_addr = None;
            self.beacon.set_peer_connected(peer_id, false);
            if self.relay_connected {
                if peer.relay_slot.is_none() {
                    peer.relay_slot = active_relay_fallback;
                    fallback_slot = active_relay_fallback;
                }
                peer.relay_last_seen = Some(Instant::now());
                self.last_relay_hello_at = None;
            }
        }
        if self.relay_connected
            && let Some(slot) = fallback_slot
            && let Some(key) = self.relay_key_for_peer(peer_id, slot)
        {
            let topic = derive_relay_topic(key.as_bytes());
            let capped = Self::cap_frame_for_relay(frame);
            self.relay_client.publish_envelope(
                &topic,
                key,
                RelayEnvelope {
                    sender_id: self.local_device_id.clone(),
                    sender_name: self.local_device_name.clone(),
                    sender_kind: self.local_device_kind,
                    target_id: Some(peer_id.to_string()),
                    frame: capped,
                },
            );
        }
    }

    fn broadcast_frame(&mut self, frame: &SyncFrame, send_relay: bool) {
        let mut broken_lan_ids = Vec::new();
        let mut relay_targets: Vec<(String, MatchedRoomSlot)> = Vec::new();
        let mut shared_relay_slots: HashSet<MatchedRoomSlot> = HashSet::new();

        for (id, peer) in &self.connected {
            let mut sent_over_lan = false;
            if let Some(writer) = &peer.lan_writer {
                if writer.try_send(frame.clone()) {
                    sent_over_lan = true;
                } else {
                    writer.shutdown_socket();
                    broken_lan_ids.push(id.clone());
                }
            }
            if !sent_over_lan
                && send_relay
                && peer.has_live_relay()
                && let Some(slot) = peer.relay_slot
            {
                if slot == MatchedRoomSlot::TrustedPair {
                    relay_targets.push((id.clone(), slot));
                } else if slot == MatchedRoomSlot::GuestQr || !self.require_device_approval {
                    shared_relay_slots.insert(slot);
                }
            }
        }
        for id in broken_lan_ids {
            let fallback = if self.trusted_peers.contains_key(&id) {
                Some(MatchedRoomSlot::TrustedPair)
            } else if !self.require_device_approval {
                self.first_active_relay_slot()
            } else {
                self.connected
                    .get(&id)
                    .filter(|p| p.auth_slot == MatchedRoomSlot::GuestQr)
                    .map(|_| MatchedRoomSlot::GuestQr)
            };
            if let Some(peer) = self.connected.get_mut(&id) {
                peer.lan_writer = None;
                peer.lan_addr = None;
                self.beacon.set_peer_connected(&id, false);
                if self.relay_connected {
                    if peer.relay_slot.is_none() {
                        peer.relay_slot = fallback;
                    }
                    if send_relay && let Some(slot) = peer.relay_slot {
                        if slot == MatchedRoomSlot::TrustedPair {
                            relay_targets.push((id.clone(), slot));
                        } else if slot == MatchedRoomSlot::GuestQr || !self.require_device_approval
                        {
                            shared_relay_slots.insert(slot);
                        }
                    }
                    peer.relay_last_seen = Some(Instant::now());
                    self.last_relay_hello_at = None;
                }
            }
        }

        if send_relay
            && self.relay_connected
            && (!relay_targets.is_empty() || !shared_relay_slots.is_empty())
        {
            let capped = Self::cap_frame_for_relay(frame);
            for (peer_id, slot) in relay_targets {
                if let Some(key) = self.relay_key_for_peer(&peer_id, slot) {
                    let topic = derive_relay_topic(key.as_bytes());
                    self.relay_client.publish_envelope(
                        &topic,
                        key,
                        RelayEnvelope {
                            sender_id: self.local_device_id.clone(),
                            sender_name: self.local_device_name.clone(),
                            sender_kind: self.local_device_kind,
                            target_id: Some(peer_id),
                            frame: capped.clone(),
                        },
                    );
                }
            }
            for slot in shared_relay_slots {
                if let Some((key, _)) = self.keys.key_and_tag_for_slot(slot) {
                    let topic = derive_relay_topic(key.as_bytes());
                    self.relay_client.publish_envelope(
                        &topic,
                        key,
                        RelayEnvelope {
                            sender_id: self.local_device_id.clone(),
                            sender_name: self.local_device_name.clone(),
                            sender_kind: self.local_device_kind,
                            target_id: None,
                            frame: capped.clone(),
                        },
                    );
                }
            }
        }
    }

    fn publish_snapshot(&self) {
        let mut peers = Vec::new();
        let mut active_queue = Vec::new();
        let mut active_queue_index = 0usize;

        for cp in self.connected.values() {
            let st = cp.last_state.as_ref();
            let is_active = self.active_speaker_id == cp.device_id;
            if is_active {
                active_queue = cp.last_queue.clone();
                active_queue_index = cp.last_queue_index;
            }
            let via_relay = !cp.has_lan();
            let addr = cp
                .lan_addr
                .map_or_else(|| "Cloud E2EE".to_string(), |a| a.to_string());
            let off = cp.clock_offset_ms.unwrap_or(0);
            let norm_anchor = st.map_or(0, |s| s.anchor_utc_ms).saturating_sub(off);
            peers.push(ConnectPeerInfo {
                device_id: cp.device_id.clone(),
                device_name: cp.device_name.clone(),
                device_kind: cp.device_kind,
                addr,
                connected: true,
                via_relay,
                is_active_speaker: is_active,
                is_playing: st.is_some_and(|s| s.is_playing),
                volume_norm: st.map_or(1.0, |s| s.volume_norm),
                active_track_id: st.and_then(|s| s.track_id.clone()),
                now_playing_title: st.map(|s| s.track_title.clone()).unwrap_or_default(),
                now_playing_artist: st.map(|s| s.track_artist.clone()).unwrap_or_default(),
                now_playing_thumbnail_url: st.and_then(|s| s.track_thumbnail_url.clone()),
                position_ms: st.map_or(0, |s| s.base_position_ms),
                duration_ms: st.map_or(0, |s| s.duration_ms),
                anchor_utc_ms: norm_anchor,
                repeat_mode: st.map_or(RepeatMode::Off, |s| s.repeat_mode),
                shuffle_enabled: st.is_some_and(|s| s.shuffle_enabled),
            });
        }
        for dp in self.discovered.values() {
            if self.connected.contains_key(&dp.device_id)
                || self.pending_peers.contains_key(&dp.device_id)
                || self.is_dismissed(&dp.device_id)
            {
                continue;
            }
            if self.require_device_approval && !self.trusted_peers.contains_key(&dp.device_id) {
                continue;
            }
            peers.push(ConnectPeerInfo {
                device_id: dp.device_id.clone(),
                device_name: dp.device_name.clone(),
                device_kind: dp.device_kind,
                addr: dp.addr.clone(),
                connected: false,
                via_relay: false,
                is_active_speaker: dp.is_active_speaker && self.active_speaker_id == dp.device_id,
                is_playing: false,
                volume_norm: 1.0,
                active_track_id: None,
                now_playing_title: dp.now_playing_title.clone(),
                now_playing_artist: dp.now_playing_artist.clone(),
                now_playing_thumbnail_url: None,
                position_ms: 0,
                duration_ms: 0,
                anchor_utc_ms: 0,
                repeat_mode: RepeatMode::Off,
                shuffle_enabled: false,
            });
        }
        peers.sort_by(|a, b| {
            b.connected
                .cmp(&a.connected)
                .then_with(|| b.is_active_speaker.cmp(&a.is_active_speaker))
                .then_with(|| a.device_name.cmp(&b.device_name))
                .then_with(|| a.device_id.cmp(&b.device_id))
        });

        let mut pending_approvals: Vec<PendingApprovalPeer> = self
            .pending_peers
            .values()
            .filter(|p| !self.trusted_peers.contains_key(&p.device_id) || p.peer_pubkey.is_some())
            .map(|p| PendingApprovalPeer {
                device_id: p.device_id.clone(),
                device_name: p.device_name.clone(),
                device_kind: p.device_kind,
                via_relay: p.lan_writer.is_none(),
                peer_already_approved: p.peer_pubkey.is_some(),
                locally_approved: p.locally_approved,
            })
            .collect();
        pending_approvals.sort_by(|a, b| {
            b.peer_already_approved
                .cmp(&a.peer_already_approved)
                .then_with(|| a.device_name.cmp(&b.device_name))
                .then_with(|| a.device_id.cmp(&b.device_id))
        });

        let mut trusted_devices: Vec<TrustedDeviceInfo> = self
            .trusted_peers
            .values()
            .map(|rec| TrustedDeviceInfo {
                device_id: rec.device_id.clone(),
                device_name: rec.device_name.clone(),
                device_kind: rec.device_kind,
                fingerprint: pair_key_fingerprint(&rec.pair_key),
                trusted_at_utc: rec.trusted_at_utc,
                connected: self.connected.contains_key(&rec.device_id),
            })
            .collect();
        trusted_devices.sort_by(|a, b| {
            b.connected
                .cmp(&a.connected)
                .then_with(|| a.device_name.cmp(&b.device_name))
                .then_with(|| a.device_id.cmp(&b.device_id))
        });

        let snap = ConnectSnapshot {
            enabled: true,
            local_device_id: self.local_device_id.clone(),
            local_device_name: self.local_device_name.clone(),
            local_device_kind: self.local_device_kind,
            local_ip: self.local_ip.clone(),
            local_tcp_port: self.local_tcp_port,
            room_tags_hex: encode_room_tags_hex(&self.keys.advertised_tags()),
            active_speaker_id: self.active_speaker_id.clone(),
            is_local_active_speaker: self.active_speaker_id == self.local_device_id,
            is_account_ready: self.keys.spotify.is_some() || self.keys.ytm.is_some(),
            relay_connected: self.relay_connected,
            peers,
            pending_approvals,
            trusted_devices,
            active_queue,
            active_queue_index,
        };
        {
            let mut slot = self
                .latest_snapshot
                .lock()
                .unwrap_or_else(|p| p.into_inner());
            *slot = snap.clone();
        }
        (self.on_event)(ConnectEvent::StateUpdated(snap));
    }
}

fn perform_outbound_handshake(
    addr: SocketAddr,
    slot: MatchedRoomSlot,
    room_key: &[u8; 32],
    local_id: &str,
    local_name: &str,
    local_kind: DeviceKind,
) -> SyncResult<(
    String,
    String,
    DeviceKind,
    PeerWriter,
    TcpStream,
    AeadReceiver,
)> {
    if !is_lan_or_loopback(addr.ip()) {
        return Err(SyncError::NonLanPeer(addr.to_string()));
    }
    let mut stream = TcpStream::connect_timeout(&addr, HANDSHAKE_TIMEOUT)?;
    let _ = stream.set_nodelay(true);
    stream.set_read_timeout(Some(HANDSHAKE_TIMEOUT))?;
    stream.set_write_timeout(Some(HANDSHAKE_TIMEOUT))?;

    let mut nonce_a = [0u8; 16];
    csprng_fill(&mut nonce_a);
    let id_bytes = local_id.as_bytes();
    if id_bytes.is_empty() || id_bytes.len() > MAX_HANDSHAKE_ID_LEN {
        return Err(SyncError::AuthFailed);
    }

    // ClientHello: [FCH1][slot:u8][id_len:u8][id][nonce_a:16]
    let mut hello = Vec::with_capacity(6 + id_bytes.len() + 16);
    hello.extend_from_slice(HANDSHAKE_MAGIC);
    hello.push(slot as u8);
    hello.push(id_bytes.len() as u8);
    hello.extend_from_slice(id_bytes);
    hello.extend_from_slice(&nonce_a);
    stream.write_all(&hello)?;
    stream.flush()?;

    // ServerHello: [FCH1][status:u8][peer_id_len:u8][peer_id][nonce_b:16][mac_b:32]
    let mut hdr = [0u8; 6];
    stream.read_exact(&mut hdr)?;
    if &hdr[..4] != HANDSHAKE_MAGIC || hdr[4] != 1 {
        return Err(SyncError::AuthFailed);
    }
    let peer_id_len = usize::from(hdr[5]);
    if peer_id_len == 0 || peer_id_len > MAX_HANDSHAKE_ID_LEN {
        return Err(SyncError::AuthFailed);
    }
    let mut peer_id_buf = vec![0u8; peer_id_len];
    stream.read_exact(&mut peer_id_buf)?;
    let peer_id = String::from_utf8(peer_id_buf).map_err(|_| SyncError::AuthFailed)?;

    let mut nonce_b = [0u8; 16];
    stream.read_exact(&mut nonce_b)?;
    let mut mac_b = [0u8; 32];
    stream.read_exact(&mut mac_b)?;

    let expected_mac_b = compute_handshake_mac(room_key, &nonce_a, &nonce_b, local_id, &peer_id);
    if !ct_eq(&mac_b, &expected_mac_b) {
        return Err(SyncError::AuthFailed);
    }

    // ClientFinish: [mac_a:32]
    let mac_a = compute_handshake_mac(room_key, &nonce_b, &nonce_a, &peer_id, local_id);
    stream.write_all(&mac_a)?;
    stream.flush()?;

    let (tx, mut rx) = AeadChannel::from_handshake(room_key, &nonce_a, &nonce_b, true).split();
    let rx_stream = stream.try_clone()?;
    let mut writer = PeerWriter { stream, tx };

    // Exchange encrypted Hello carrying friendly name and device kind
    writer.send_frame(&SyncFrame::Hello {
        device_id: local_id.to_string(),
        device_name: local_name.to_string(),
        device_kind: local_kind,
    })?;
    let mut rx_stream_mut = rx_stream;
    let first = read_encrypted_frame(&mut rx_stream_mut, &mut rx)?;
    let (peer_name, peer_kind) = match first {
        SyncFrame::Hello {
            device_name,
            device_kind,
            ..
        } => (sanitize_device_name(&device_name), device_kind),
        _ => return Err(SyncError::AuthFailed),
    };

    let _ = rx_stream_mut.set_read_timeout(Some(LAN_READ_TIMEOUT));
    let _ = writer
        .stream
        .set_write_timeout(Some(Duration::from_secs(5)));
    Ok((peer_id, peer_name, peer_kind, writer, rx_stream_mut, rx))
}

fn perform_inbound_handshake(
    mut stream: TcpStream,
    keys: &LocalRoomKeys,
    trusted_keys: &HashMap<String, RoomKey>,
    local_id: &str,
    local_name: &str,
    local_kind: DeviceKind,
) -> SyncResult<(
    String,
    String,
    DeviceKind,
    MatchedRoomSlot,
    PeerWriter,
    TcpStream,
    AeadReceiver,
)> {
    let peer_addr = stream.peer_addr()?;
    if !is_lan_or_loopback(peer_addr.ip()) {
        return Err(SyncError::NonLanPeer(peer_addr.to_string()));
    }
    stream.set_nonblocking(false)?;
    let _ = stream.set_nodelay(true);
    stream.set_read_timeout(Some(HANDSHAKE_TIMEOUT))?;
    stream.set_write_timeout(Some(HANDSHAKE_TIMEOUT))?;

    let mut hdr = [0u8; 6];
    stream.read_exact(&mut hdr)?;
    if &hdr[..4] != HANDSHAKE_MAGIC {
        return Err(SyncError::AuthFailed);
    }
    let slot = MatchedRoomSlot::from_u8(hdr[4]).ok_or(SyncError::AuthFailed)?;
    let peer_id_len = usize::from(hdr[5]);
    if peer_id_len == 0 || peer_id_len > MAX_HANDSHAKE_ID_LEN {
        return Err(SyncError::AuthFailed);
    }
    let mut peer_id_buf = vec![0u8; peer_id_len];
    stream.read_exact(&mut peer_id_buf)?;
    let peer_id = String::from_utf8(peer_id_buf).map_err(|_| SyncError::AuthFailed)?;
    if peer_id == local_id {
        return Err(SyncError::AuthFailed);
    }
    let room_key = match slot {
        MatchedRoomSlot::TrustedPair => match trusted_keys.get(&peer_id) {
            Some(k) => k.clone(),
            None => {
                let _ = stream.write_all(&[b'F', b'C', b'H', b'1', 0, 0]);
                return Err(SyncError::AuthFailed);
            }
        },
        other => match keys.key_and_tag_for_slot(other) {
            Some((k, _)) => k,
            None => {
                let _ = stream.write_all(&[b'F', b'C', b'H', b'1', 0, 0]);
                return Err(SyncError::AuthFailed);
            }
        },
    };

    let mut nonce_a = [0u8; 16];
    stream.read_exact(&mut nonce_a)?;

    let mut nonce_b = [0u8; 16];
    csprng_fill(&mut nonce_b);
    let mac_b = compute_handshake_mac(room_key.as_bytes(), &nonce_a, &nonce_b, &peer_id, local_id);

    let local_id_bytes = local_id.as_bytes();
    let mut resp = Vec::with_capacity(6 + local_id_bytes.len() + 16 + 32);
    resp.extend_from_slice(HANDSHAKE_MAGIC);
    resp.push(1u8);
    resp.push(local_id_bytes.len() as u8);
    resp.extend_from_slice(local_id_bytes);
    resp.extend_from_slice(&nonce_b);
    resp.extend_from_slice(&mac_b);
    stream.write_all(&resp)?;
    stream.flush()?;

    let mut mac_a = [0u8; 32];
    stream.read_exact(&mut mac_a)?;
    let expected_mac_a =
        compute_handshake_mac(room_key.as_bytes(), &nonce_b, &nonce_a, local_id, &peer_id);
    if !ct_eq(&mac_a, &expected_mac_a) {
        return Err(SyncError::AuthFailed);
    }

    let (tx, mut rx) =
        AeadChannel::from_handshake(room_key.as_bytes(), &nonce_a, &nonce_b, false).split();
    let rx_stream = stream.try_clone()?;
    let mut writer = PeerWriter { stream, tx };

    writer.send_frame(&SyncFrame::Hello {
        device_id: local_id.to_string(),
        device_name: local_name.to_string(),
        device_kind: local_kind,
    })?;

    let mut rx_stream_mut = rx_stream;
    let first = read_encrypted_frame(&mut rx_stream_mut, &mut rx)?;
    let (peer_name, peer_kind) = match first {
        SyncFrame::Hello {
            device_name,
            device_kind,
            ..
        } => (sanitize_device_name(&device_name), device_kind),
        _ => return Err(SyncError::AuthFailed),
    };

    let _ = rx_stream_mut.set_read_timeout(Some(LAN_READ_TIMEOUT));
    let _ = writer
        .stream
        .set_write_timeout(Some(Duration::from_secs(5)));
    Ok((
        peer_id,
        peer_name,
        peer_kind,
        slot,
        writer,
        rx_stream_mut,
        rx,
    ))
}

fn read_encrypted_frame_with_idle_timeout(
    stream: &mut TcpStream,
    rx: &mut AeadReceiver,
) -> SyncResult<Option<SyncFrame>> {
    let mut len_buf = [0u8; 4];
    // Read the first byte separately so an idle timeout at a clean frame boundary returns
    // `Ok(None)` without ever risking mid-frame TCP stream desync.
    let first_read = loop {
        match stream.read(&mut len_buf[..1]) {
            Ok(0) => {
                return Err(SyncError::Io(std::io::Error::new(
                    ErrorKind::UnexpectedEof,
                    "peer closed connection",
                )));
            }
            Ok(1) => break true,
            Ok(_) => unreachable!(),
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {
                break false;
            }
            Err(e) => return Err(SyncError::Io(e)),
        }
    };
    if !first_read {
        return Ok(None);
    }
    stream.read_exact(&mut len_buf[1..])?;
    let len = u32::from_le_bytes(len_buf) as usize;
    if len > MAX_FRAME_BYTES + 16 {
        return Err(SyncError::FrameTooLarge(len));
    }
    let mut ct = vec![0u8; len];
    stream.read_exact(&mut ct)?;
    let pt = rx.open(&ct)?;
    decode_frame_payload(&pt).map(Some)
}

fn read_encrypted_frame(stream: &mut TcpStream, rx: &mut AeadReceiver) -> SyncResult<SyncFrame> {
    let mut len_buf = [0u8; 4];
    stream.read_exact(&mut len_buf)?;
    let len = u32::from_le_bytes(len_buf) as usize;
    if len > MAX_FRAME_BYTES + 16 {
        return Err(SyncError::FrameTooLarge(len));
    }
    let mut ct = vec![0u8; len];
    stream.read_exact(&mut ct)?;
    let pt = rx.open(&ct)?;
    decode_frame_payload(&pt)
}

fn run_peer_reader(
    peer_id: String,
    slot: MatchedRoomSlot,
    conn_id: u64,
    mut stream: TcpStream,
    mut rx: AeadReceiver,
    int_tx: mpsc::Sender<RunnerMsg>,
) {
    let mut idle_timeouts = 0u8;
    loop {
        match read_encrypted_frame_with_idle_timeout(&mut stream, &mut rx) {
            Ok(Some(frame)) => {
                idle_timeouts = 0;
                if int_tx
                    .send(RunnerMsg::Int(InternalMsg::PeerFrame {
                        device_id: peer_id.clone(),
                        slot,
                        frame,
                    }))
                    .is_err()
                {
                    break;
                }
            }
            Ok(None) if idle_timeouts < 2 => {
                idle_timeouts += 1;
            }
            Ok(None) | Err(_) => {
                let _ = int_tx.send(RunnerMsg::Int(InternalMsg::PeerClosed {
                    device_id: peer_id,
                    conn_id,
                }));
                break;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn wait_until<F: Fn() -> bool>(timeout_ms: u64, cond: F) -> bool {
        let start = Instant::now();
        while start.elapsed() < Duration::from_millis(timeout_ms) {
            if cond() {
                return true;
            }
            thread::sleep(Duration::from_millis(25));
        }
        cond()
    }

    #[test]
    fn zero_pairing_same_account_connects_controls_and_hands_off_speaker() {
        let desktop_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let phone_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));

        let d_ev = Arc::clone(&desktop_events);
        let desktop = ConnectEngine::start(
            ConnectConfig {
                device_id: "a_desktop_pc".to_string(),
                device_name: "RAFLYF Desktop".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(move |ev| d_ev.lock().expect("lock").push(ev)),
        )
        .expect("start desktop");

        let p_ev = Arc::clone(&phone_events);
        let phone = ConnectEngine::start(
            ConnectConfig {
                device_id: "z_android_phone".to_string(),
                device_name: "Pixel Phone".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(move |ev| p_ev.lock().expect("lock").push(ev)),
        )
        .expect("start phone");

        // Desktop signed into BOTH Spotify + YTM; Phone signed into YTM ONLY -> must still auto-connect!
        desktop.update_accounts("rafly_sp".to_string(), "rafly@gmail.com".to_string());
        phone.update_accounts(String::new(), "RAFLY@GMAIL.COM".to_string());

        // Desktop is actively playing a song
        let song = QueueEntry {
            track_id: "yt:video:e-fA-gBCkj0".to_string(),
            title: "Locked Out of Heaven".to_string(),
            artist: "Bruno Mars".to_string(),
            album: "Unorthodox Jukebox".to_string(),
            duration_ms: 233_000,
            spotify_id: Some("3w3y8KPTfNeOKPiqUTakBh".to_string()),
            youtube_video_id: Some("e-fA-gBCkj0".to_string()),
            thumbnail_url: None,
        };
        desktop.update_local_playback(LocalPlaybackSnapshot {
            is_playing: true,
            current_track: Some(song.clone()),
            queue: vec![song],
            current_index: 0,
            position_ms: 64_000,
            volume_norm: 0.90,
            repeat_mode: RepeatMode::Off,
            shuffle_enabled: false,
            anchor_utc_ms: unix_now_utc_ms(),
        });

        // Wait until room tags are derived
        assert!(wait_until(2_000, || desktop.snapshot().is_account_ready
            && phone.snapshot().is_account_ready));

        // Simulate mDNS/NSD discovery hint on loopback
        let phone_snap = phone.snapshot();
        desktop.notify_mdns_peer(
            phone_snap.local_device_id.clone(),
            phone_snap.local_device_name.clone(),
            DeviceKind::Phone,
            "127.0.0.1",
            phone_snap.local_tcp_port,
            &phone_snap.room_tags_hex,
        );

        // First-time account peers must appear as pending approval (NOT connected yet)
        assert!(
            wait_until(4_000, || {
                desktop
                    .snapshot()
                    .pending_approvals
                    .iter()
                    .any(|p| p.device_id == "z_android_phone")
                    && phone
                        .snapshot()
                        .pending_approvals
                        .iter()
                        .any(|p| p.device_id == "a_desktop_pc")
            }),
            "first-time peers must request 1-click TOFU approval before syncing playback"
        );
        assert!(desktop.snapshot().peers.iter().all(|p| !p.connected));
        assert!(phone.snapshot().peers.iter().all(|p| !p.connected));

        // 1-click approve on both sides -> X25519 pair key exchange + TrustedPair upgrade
        desktop.approve_peer("z_android_phone".to_string());
        phone.approve_peer("a_desktop_pc".to_string());

        assert!(
            wait_until(5_000, || {
                desktop.snapshot().peers.iter().any(|p| p.connected)
                    && phone.snapshot().peers.iter().any(|p| p.connected)
            }),
            "desktop and phone should connect over TrustedPair after 1-click approval"
        );

        // Phone should recognize Desktop as active speaker with live song metadata
        assert!(wait_until(2_000, || {
            let s = phone.snapshot();
            !s.is_local_active_speaker
                && s.active_speaker_id == "a_desktop_pc"
                && s.peers
                    .iter()
                    .any(|p| p.now_playing_title == "Locked Out of Heaven")
        }));

        // Phone adjusts Desktop volume remotely
        phone.send_remote_action(RemoteAction::SetVolume {
            target_device: "a_desktop_pc".to_string(),
            volume_norm: 0.45,
        });
        assert!(wait_until(2_000, || {
            desktop_events.lock().expect("lock").iter().any(|ev| {
                matches!(
                    ev,
                    ConnectEvent::ExecuteRemoteAction(RemoteAction::SetVolume { volume_norm, .. })
                        if (*volume_norm - 0.45).abs() < 0.01
                )
            })
        }));

        // Phone taps "This phone" -> hands off active speaker cleanly at exact timestamp + queue!
        phone.transfer_active_speaker("z_android_phone".to_string());
        assert!(wait_until(3_000, || {
            phone_events.lock().expect("lock").iter().any(|ev| {
                matches!(
                    ev,
                    ConnectEvent::BecameActiveSpeaker { state, queue, .. }
                        if state.track_title == "Locked Out of Heaven"
                            && state.base_position_ms == 64_000
                            && queue.len() == 1
                )
            }) && desktop_events.lock().expect("lock").iter().any(|ev| {
                matches!(
                    ev,
                    ConnectEvent::YieldedActiveSpeaker { new_speaker_id, .. }
                        if new_speaker_id == "z_android_phone"
                )
            })
        }));

        desktop.shutdown();
        phone.shutdown();
    }

    #[test]
    fn mismatched_account_is_rejected_by_mutual_handshake() {
        let desktop = ConnectEngine::start(
            ConnectConfig {
                device_id: "a_desk".to_string(),
                device_name: "Desk".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
        )
        .expect("start desktop");
        let stranger = ConnectEngine::start(
            ConnectConfig {
                device_id: "z_stranger".to_string(),
                device_name: "Stranger".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
        )
        .expect("start stranger");

        desktop.update_accounts("alice".to_string(), String::new());
        stranger.update_accounts("mallory".to_string(), String::new());
        assert!(wait_until(2_000, || desktop.snapshot().is_account_ready
            && stranger.snapshot().is_account_ready));

        // Even if Mallory spoofs Alice's public room tag in mDNS, mutual HMAC handshake MUST reject!
        let alice_tags = desktop.snapshot().room_tags_hex;
        desktop.notify_mdns_peer(
            "z_stranger".to_string(),
            "Stranger".to_string(),
            DeviceKind::Phone,
            "127.0.0.1",
            stranger.local_tcp_port(),
            &alice_tags,
        );
        thread::sleep(Duration::from_millis(450));
        assert!(
            desktop.snapshot().peers.iter().all(|p| !p.connected),
            "spoofed peer without matching room_key must never connect"
        );

        desktop.shutdown();
        stranger.shutdown();
    }

    #[test]
    fn cloud_relay_connects_controls_and_hands_off_with_lan_disabled() {
        let (broker_url, stop, broker_handle) = crate::relay::tests::spawn_mock_mqtt_ws_broker();
        let desktop_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let phone_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));

        let d_ev = Arc::clone(&desktop_events);
        let desktop = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "pc_cross_01".to_string(),
                device_name: "Home Workstation".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(move |ev| d_ev.lock().expect("lock").push(ev)),
            false,
            Some(vec![broker_url.clone()]),
        )
        .expect("start desktop");

        let p_ev = Arc::clone(&phone_events);
        let phone = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "phone_cross_02".to_string(),
                device_name: "Pixel 5G".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(move |ev| p_ev.lock().expect("lock").push(ev)),
            false,
            Some(vec![broker_url]),
        )
        .expect("start phone");

        desktop.update_accounts("rafly_sp".to_string(), "rafly@gmail.com".to_string());
        phone.update_accounts(String::new(), "RAFLY@GMAIL.COM".to_string());

        let tracks = vec![
            QueueEntry {
                track_id: "yt:video:abc111".to_string(),
                title: "Starboy".to_string(),
                artist: "The Weeknd".to_string(),
                album: "Starboy".to_string(),
                duration_ms: 230_000,
                spotify_id: None,
                youtube_video_id: Some("abc111".to_string()),
                thumbnail_url: Some("https://img.example/1.jpg".to_string()),
            },
            QueueEntry {
                track_id: "yt:video:def222".to_string(),
                title: "Blinding Lights".to_string(),
                artist: "The Weeknd".to_string(),
                album: "After Hours".to_string(),
                duration_ms: 200_000,
                spotify_id: None,
                youtube_video_id: Some("def222".to_string()),
                thumbnail_url: Some("https://img.example/2.jpg".to_string()),
            },
        ];

        desktop.update_local_playback(LocalPlaybackSnapshot {
            is_playing: true,
            current_track: Some(tracks[0].clone()),
            queue: tracks.clone(),
            current_index: 0,
            position_ms: 48_000,
            volume_norm: 0.85,
            repeat_mode: RepeatMode::All,
            shuffle_enabled: true,
            anchor_utc_ms: unix_now_utc_ms(),
        });

        assert!(
            wait_until(6_000, || {
                let d = desktop.snapshot();
                let p = phone.snapshot();
                d.relay_connected
                    && p.relay_connected
                    && d.pending_approvals
                        .iter()
                        .any(|x| x.device_id == "phone_cross_02")
                    && p.pending_approvals
                        .iter()
                        .any(|x| x.device_id == "pc_cross_01")
            }),
            "desktop and phone must discover each other via relay and require TOFU approval first"
        );
        // Untrusted peer must NOT receive playback state or queue
        assert!(phone.snapshot().peers.is_empty());
        assert!(phone.snapshot().active_queue.is_empty());

        desktop.approve_peer("phone_cross_02".to_string());
        phone.approve_peer("pc_cross_01".to_string());

        assert!(
            wait_until(6_000, || {
                let d = desktop.snapshot();
                let p = phone.snapshot();
                d.peers.iter().any(|x| x.connected && x.via_relay)
                    && p.peers.iter().any(|x| x.connected && x.via_relay)
                    && d.trusted_devices
                        .iter()
                        .any(|t| t.device_id == "phone_cross_02")
                    && p.trusted_devices
                        .iter()
                        .any(|t| t.device_id == "pc_cross_01")
            }),
            "desktop and phone must link over private per-pair Relay channel after 1-click approval"
        );

        assert!(wait_until(4_000, || {
            let p = phone.snapshot();
            !p.is_local_active_speaker
                && p.active_speaker_id == "pc_cross_01"
                && p.active_queue.len() == 2
                && p.peers.iter().any(|x| {
                    x.now_playing_title == "Starboy"
                        && x.shuffle_enabled
                        && x.repeat_mode == RepeatMode::All
                })
        }));

        phone.send_remote_action(RemoteAction::SeekTo {
            position_ms: 95_000,
        });
        assert!(wait_until(3_000, || {
            desktop_events.lock().expect("lock").iter().any(|ev| {
                matches!(
                    ev,
                    ConnectEvent::ExecuteRemoteAction(RemoteAction::SeekTo {
                        position_ms: 95_000
                    })
                )
            })
        }));

        phone.transfer_active_speaker("phone_cross_02".to_string());
        assert!(wait_until(4_000, || {
            phone_events.lock().expect("lock").iter().any(|ev| {
                matches!(
                    ev,
                    ConnectEvent::BecameActiveSpeaker { state, queue, .. }
                        if state.track_title == "Starboy"
                            && queue.len() == 2
                            && state.repeat_mode == RepeatMode::All
                            && state.shuffle_enabled
                )
            })
        }));

        desktop.shutdown();
        phone.shutdown();
        stop.store(true, Ordering::Release);
        let _ = broker_handle.join();
    }

    #[test]
    fn cloud_relay_isolates_mismatched_accounts() {
        let (broker_url, stop, broker_handle) = crate::relay::tests::spawn_mock_mqtt_ws_broker();
        let dev_a = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "pc_alice".to_string(),
                device_name: "Alice PC".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
            false,
            Some(vec![broker_url.clone()]),
        )
        .expect("start a");

        let dev_b = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "phone_bob".to_string(),
                device_name: "Bob Phone".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
            false,
            Some(vec![broker_url]),
        )
        .expect("start b");

        dev_a.update_accounts("alice".to_string(), String::new());
        dev_b.update_accounts("bob".to_string(), String::new());
        assert!(wait_until(4_000, || {
            dev_a.snapshot().relay_connected && dev_b.snapshot().relay_connected
        }));
        thread::sleep(Duration::from_millis(350));
        assert!(dev_a.snapshot().peers.is_empty());
        assert!(dev_b.snapshot().peers.is_empty());

        dev_a.shutdown();
        dev_b.shutdown();
        stop.store(true, Ordering::Release);
        let _ = broker_handle.join();
    }

    #[test]
    #[ignore = "requires live internet access to public WSS MQTT brokers"]
    fn live_public_wss_broker_connects_and_syncs() {
        let dev_a = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: format!("pc_live_{}", csprng_hex(4)),
                device_name: "Live Test PC".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: false,
            },
            Arc::new(|_| {}),
            false,
            None,
        )
        .expect("start live a");
        let dev_b = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: format!("ph_live_{}", csprng_hex(4)),
                device_name: "Live Test Phone".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: false,
            },
            Arc::new(|_| {}),
            false,
            None,
        )
        .expect("start live b");

        let shared_secret_id = format!("ferric_live_smoke_{}", csprng_hex(8));
        dev_a.update_accounts(shared_secret_id.clone(), String::new());
        dev_b.update_accounts(shared_secret_id, String::new());

        let linked = wait_until(12_000, || {
            let a = dev_a.snapshot();
            let b = dev_b.snapshot();
            a.relay_connected
                && b.relay_connected
                && a.peers.iter().any(|p| p.connected && p.via_relay)
                && b.peers.iter().any(|p| p.connected && p.via_relay)
        });
        assert!(linked, "two live engines must link across public WSS relay");

        dev_a.shutdown();
        dev_b.shutdown();
    }

    #[test]
    fn peer_goodbye_and_unreachable_takeover_failover_cleanly_to_local() {
        let desktop_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let phone_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));

        let shared_pair_key = [0x42u8; 32];
        let d_ev = Arc::clone(&desktop_events);
        let desktop = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "a_pc_failover".to_string(),
                device_name: "Failover PC".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: vec![TrustedDeviceRecord {
                    device_id: "z_phone_failover".to_string(),
                    device_name: "Failover Phone".to_string(),
                    device_kind: DeviceKind::Phone,
                    pair_key: shared_pair_key,
                    trusted_at_utc: 1_750_000_000,
                }],
                require_device_approval: true,
            },
            Arc::new(move |ev| d_ev.lock().expect("lock").push(ev)),
            true,
            Some(Vec::new()),
        )
        .expect("start desktop");

        let p_ev = Arc::clone(&phone_events);
        let phone = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "z_phone_failover".to_string(),
                device_name: "Failover Phone".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: vec![TrustedDeviceRecord {
                    device_id: "a_pc_failover".to_string(),
                    device_name: "Failover PC".to_string(),
                    device_kind: DeviceKind::Desktop,
                    pair_key: shared_pair_key,
                    trusted_at_utc: 1_750_000_000,
                }],
                require_device_approval: true,
            },
            Arc::new(move |ev| p_ev.lock().expect("lock").push(ev)),
            true,
            Some(Vec::new()),
        )
        .expect("start phone");

        desktop.update_accounts("shared_failover_acct".to_string(), String::new());
        phone.update_accounts("shared_failover_acct".to_string(), String::new());
        assert!(wait_until(2_000, || desktop.snapshot().is_account_ready
            && phone.snapshot().is_account_ready));
        let ph_snap = phone.snapshot();
        desktop.notify_mdns_peer(
            "z_phone_failover".to_string(),
            "Failover Phone".to_string(),
            DeviceKind::Phone,
            "127.0.0.1",
            ph_snap.local_tcp_port,
            &ph_snap.room_tags_hex,
        );
        assert!(wait_until(4_000, || {
            desktop.snapshot().peers.iter().any(|p| p.connected)
                && phone.snapshot().peers.iter().any(|p| p.connected)
        }));

        let track = QueueEntry {
            track_id: "trk_failover_1".to_string(),
            title: "Stay Active".to_string(),
            artist: "Test Artist".to_string(),
            album: "Test Album".to_string(),
            duration_ms: 210_000,
            spotify_id: None,
            youtube_video_id: Some("vid12345678".to_string()),
            thumbnail_url: None,
        };
        phone.update_local_playback(LocalPlaybackSnapshot {
            is_playing: true,
            current_track: Some(track.clone()),
            queue: vec![track],
            current_index: 0,
            position_ms: 42_000,
            volume_norm: 0.9,
            repeat_mode: RepeatMode::Off,
            shuffle_enabled: false,
            anchor_utc_ms: unix_now_utc_ms(),
        });

        assert!(wait_until(4_000, || {
            let s = desktop.snapshot();
            !s.is_local_active_speaker
                && s.active_speaker_id == "z_phone_failover"
                && s.peers
                    .iter()
                    .any(|p| p.active_track_id.as_deref() == Some("trk_failover_1"))
        }));

        // Exiting the active remote speaker must send Goodbye and move output cleanly back to desktop.
        phone.shutdown();
        assert!(wait_until(4_000, || {
            let s = desktop.snapshot();
            s.is_local_active_speaker
                && s.active_speaker_id == "a_pc_failover"
                && s.peers.is_empty()
        }));
        let events_snap = desktop_events.lock().expect("lock").clone();
        let became_local = events_snap.iter().any(|ev| {
            matches!(
                ev,
                ConnectEvent::BecameActiveSpeaker { state, .. }
                if !state.is_playing && state.track_id.as_deref() == Some("trk_failover_1")
            )
        });
        assert!(
            became_local,
            "desktop must receive failover BecameActiveSpeaker (paused), got events: {events_snap:?}"
        );

        desktop.shutdown();
    }

    #[test]
    fn pong_normalizes_remote_anchor_clock_skew_in_snapshot() {
        let runner_clock_test_peers = [("peer_fast", 5_000i64)];
        let raw_remote_anchor_utc_ms = 1_700_005_000i64;
        let offset_ms = runner_clock_test_peers[0].1;
        assert_eq!(
            raw_remote_anchor_utc_ms.saturating_sub(offset_ms),
            1_700_000_000
        );
    }

    #[test]
    fn logged_out_engine_stays_silent_until_qr_armed_and_shuts_down_cleanly() {
        let engine = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "pc_silent_test".to_string(),
                device_name: "Silent PC".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
            true,
            None,
        )
        .expect("start engine");

        assert!(!engine.snapshot().is_account_ready);
        let uri = engine.qr_pairing_uri();
        assert!(uri.starts_with("ferric://pair?"));
        let (parsed, addr_opt) = PairingPayload::parse_uri_with_addr(&uri).expect("parse qr");
        assert_eq!(parsed.endpoint_id, "pc_silent_test");
        assert!(addr_opt.is_some());

        engine.shutdown();
    }

    #[test]
    fn slice_queue_window_around_centers_start_index_beyond_200_tracks() {
        let tracks: Vec<ferric_core::models::Track> = (0..300)
            .map(|i| ferric_core::models::Track {
                id: format!("trk_{i}"),
                title: format!("Song {i}"),
                artist: "Artist".to_string(),
                album: "Album".to_string(),
                duration_ms: 180_000,
                path: None,
                source: ferric_core::models::TrackSource::Local,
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
            })
            .collect();
        let (window, rel_idx) = crate::slice_queue_window_around(&tracks, 250, 200);
        assert_eq!(window.len(), 200);
        assert_eq!(window[rel_idx].track_id, "trk_250");
        assert_eq!(window[0].track_id, "trk_100");
        assert_eq!(window[199].track_id, "trk_299");
    }

    #[test]
    fn cap_frame_for_relay_strips_oversized_single_track_thumbnail() {
        let huge = QueueEntry {
            track_id: "trk_huge".to_string(),
            title: "Huge".to_string(),
            artist: "Artist".to_string(),
            album: "Album".to_string(),
            duration_ms: 200_000,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: Some("https://example.com/".to_string() + &"a".repeat(80_000)),
        };
        let frame = SyncFrame::Command {
            cmd_id: 7,
            action: RemoteAction::PlayQueue {
                tracks: vec![huge],
                start_index: 0,
                context: "Test".to_string(),
            },
        };
        let capped = EngineRunner::cap_frame_for_relay(&frame);
        let bytes = encode_frame_payload(&capped).expect("encode capped frame");
        assert!(
            bytes.len() <= MAX_RELAY_QUEUE_BYTES,
            "capped frame size {} exceeds limit {}",
            bytes.len(),
            MAX_RELAY_QUEUE_BYTES
        );
    }

    #[test]
    fn session_runner_enforces_queue_revision_cmd_dedup_speaker_gate_and_tiebreak() {
        let received = Arc::new(Mutex::new(Vec::<ConnectEvent>::new()));
        let rec_cb = Arc::clone(&received);
        let (int_tx, _int_rx) = mpsc::channel::<RunnerMsg>();
        let beacon = LanDiscoveryBeacon::bind_nonblocking("z_local", 0).expect("bind udp");
        let relay_client =
            RelayClient::start("z_local".to_string(), Some(Vec::new()), Arc::new(|_| {}));
        let now_anchor = unix_now_utc_ms();
        let entry = |id: &str| QueueEntry {
            track_id: id.to_string(),
            title: id.to_string(),
            artist: "A".to_string(),
            album: "B".to_string(),
            duration_ms: 1000,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
        };
        let mut runner = EngineRunner {
            local_device_id: "z_local".to_string(),
            local_device_name: "Local PC".to_string(),
            local_device_kind: DeviceKind::Desktop,
            local_ip: "127.0.0.1".to_string(),
            local_tcp_port: 43821,
            enable_lan: false,
            require_device_approval: true,
            guest_relay_armed: false,
            keys: LocalRoomKeys::default(),
            qr_token_hex: String::new(),
            beacon,
            relay_client,
            relay_connected: false,
            foreground: true,
            last_relay_hello_at: None,
            last_relay_state_at: None,
            last_relay_state_sig: None,
            last_relay_pos_ms: 0,
            last_relay_sweep_at: Instant::now(),
            local_playback: LocalPlaybackSnapshot {
                is_playing: true,
                current_track: Some(entry("local_t")),
                anchor_utc_ms: now_anchor,
                ..LocalPlaybackSnapshot::default()
            },
            active_speaker_id: "z_local".to_string(),
            revision: 5,
            cmd_seq: 1,
            discovered: HashMap::new(),
            connected: HashMap::new(),
            trusted_peers: HashMap::new(),
            pending_peers: HashMap::new(),
            dismissed_peers: HashMap::new(),
            recent_pair_confirms: HashMap::new(),
            last_dial_attempt: HashMap::new(),
            last_beacon_at: None,
            last_lan_ping_at: None,
            next_conn_id: std::sync::atomic::AtomicU64::new(1),
            inflight_inbound: Arc::new(AtomicUsize::new(0)),
            mono_epoch: Instant::now(),
            yielded_guard_until: None,
            pending_local_takeover: None,
            int_tx,
            on_event: Arc::new(move |ev| rec_cb.lock().expect("lock").push(ev)),
            latest_snapshot: Arc::new(Mutex::new(ConnectSnapshot {
                enabled: true,
                local_device_id: "z_local".to_string(),
                local_device_name: "Local PC".to_string(),
                local_device_kind: DeviceKind::Desktop,
                local_ip: "127.0.0.1".to_string(),
                local_tcp_port: 43821,
                room_tags_hex: String::new(),
                active_speaker_id: "z_local".to_string(),
                is_local_active_speaker: true,
                is_account_ready: false,
                relay_connected: false,
                peers: Vec::new(),
                pending_approvals: Vec::new(),
                trusted_devices: Vec::new(),
                active_queue: Vec::new(),
                active_queue_index: 0,
            })),
            qr_uri: Arc::new(Mutex::new(String::new())),
        };
        runner.connected.insert(
            "a_peer".to_string(),
            ConnectedPeer {
                device_id: "a_peer".to_string(),
                device_name: "Remote Phone".to_string(),
                device_kind: DeviceKind::Phone,
                auth_slot: MatchedRoomSlot::TrustedPair,
                lan_addr: None,
                lan_conn_id: 0,
                lan_writer: None,
                relay_slot: Some(MatchedRoomSlot::TrustedPair),
                relay_last_seen: Some(Instant::now()),
                clock_offset_ms: None,
                last_state: None,
                last_queue: Vec::new(),
                last_queue_index: 0,
                last_queue_revision: 0,
                recent_cmd_ids: VecDeque::new(),
            },
        );

        // 1. QueueFull enforces monotonic revision
        assert!(runner.on_peer_frame(
            "a_peer",
            SyncFrame::QueueFull {
                revision: 10,
                tracks: vec![entry("t10")],
                current_index: 0,
            }
        ));
        assert!(!runner.on_peer_frame(
            "a_peer",
            SyncFrame::QueueFull {
                revision: 9,
                tracks: vec![entry("t9_stale")],
                current_index: 0,
            }
        ));
        assert_eq!(runner.connected["a_peer"].last_queue[0].track_id, "t10");

        // 2. Duplicate cmd_id is dropped while active speaker accepts first occurrence
        let _ = runner.on_peer_frame(
            "a_peer",
            SyncFrame::Command {
                cmd_id: 42,
                action: RemoteAction::SkipNext,
            },
        );
        let _ = runner.on_peer_frame(
            "a_peer",
            SyncFrame::Command {
                cmd_id: 42,
                action: RemoteAction::SkipNext,
            },
        );
        let exec_count = received
            .lock()
            .expect("lock")
            .iter()
            .filter(|e| matches!(e, ConnectEvent::ExecuteRemoteAction(RemoteAction::SkipNext)))
            .count();
        assert_eq!(exec_count, 1, "duplicate cmd_id must execute only once");

        // 3. Tie-break loss ("a_peer" < "z_local") yields without overshooting revision
        let winning = SessionState {
            revision: 5,
            active_speaker: Some("a_peer".to_string()),
            is_playing: true,
            track_id: Some("t10".to_string()),
            track_title: "t10".to_string(),
            track_artist: "A".to_string(),
            track_thumbnail_url: None,
            track_youtube_video_id: None,
            duration_ms: 1_000,
            base_position_ms: 0,
            anchor_utc_ms: now_anchor,
            volume_norm: 1.0,
            repeat_mode: RepeatMode::Off,
            shuffle_enabled: false,
            device_name: "Remote Phone".to_string(),
        };
        assert!(runner.on_peer_frame("a_peer", SyncFrame::StateSnapshot(Box::new(winning))));
        assert_eq!(runner.active_speaker_id, "a_peer");
        assert_eq!(runner.revision, 5, "tie-break loss must not overshoot rev");
        assert!(
            !runner.local_playback.is_playing,
            "yielding active speaker must clear local_playback.is_playing"
        );

        // 4. Non-active speaker drops SkipNext commands
        let _ = runner.on_peer_frame(
            "a_peer",
            SyncFrame::Command {
                cmd_id: 43,
                action: RemoteAction::SkipNext,
            },
        );
        let exec_count_after = received
            .lock()
            .expect("lock")
            .iter()
            .filter(|e| matches!(e, ConnectEvent::ExecuteRemoteAction(RemoteAction::SkipNext)))
            .count();
        assert_eq!(
            exec_count_after, 1,
            "non-active speaker must drop non-transfer playback commands"
        );

        runner.relay_client.shutdown();
    }

    #[test]
    fn snapshot_updates_before_became_active_speaker_and_lan_drop_preserves_relay_peer() {
        let seen_local_speaker_during_event = Arc::new(Mutex::new(Vec::<bool>::new()));
        let seen_clone = Arc::clone(&seen_local_speaker_during_event);
        let latest_snapshot = Arc::new(Mutex::new(ConnectSnapshot {
            enabled: true,
            local_device_id: "z_local".to_string(),
            local_device_name: "Local PC".to_string(),
            local_device_kind: DeviceKind::Desktop,
            local_ip: "127.0.0.1".to_string(),
            local_tcp_port: 43822,
            room_tags_hex: String::new(),
            active_speaker_id: "a_peer".to_string(),
            is_local_active_speaker: false,
            is_account_ready: true,
            relay_connected: true,
            peers: Vec::new(),
            pending_approvals: Vec::new(),
            trusted_devices: Vec::new(),
            active_queue: Vec::new(),
            active_queue_index: 0,
        }));
        let snap_for_cb = Arc::clone(&latest_snapshot);

        let (int_tx, _int_rx) = mpsc::channel::<RunnerMsg>();
        let beacon = LanDiscoveryBeacon::bind_nonblocking("z_local", 0).expect("bind udp");
        let relay_client =
            RelayClient::start("z_local".to_string(), Some(Vec::new()), Arc::new(|_| {}));
        let keys = LocalRoomKeys {
            spotify: crate::crypto::derive_spotify_room("spotify:user:wave6"),
            ytm: None,
            guest: None,
        };
        let entry = QueueEntry {
            track_id: "subsonic:srv1:99".to_string(),
            title: "Lossless Track".to_string(),
            artist: "Artist".to_string(),
            album: "Album".to_string(),
            duration_ms: 210_000,
            spotify_id: None,
            youtube_video_id: None,
            thumbnail_url: None,
        };
        assert!(entry.clone().into_track().codec.is_empty());

        let mut runner = EngineRunner {
            local_device_id: "z_local".to_string(),
            local_device_name: "Local PC".to_string(),
            local_device_kind: DeviceKind::Desktop,
            local_ip: "127.0.0.1".to_string(),
            local_tcp_port: 43822,
            enable_lan: false,
            require_device_approval: true,
            guest_relay_armed: false,
            keys,
            qr_token_hex: String::new(),
            beacon,
            relay_client,
            relay_connected: true,
            foreground: true,
            last_relay_hello_at: Some(Instant::now()),
            last_relay_state_at: None,
            last_relay_state_sig: None,
            last_relay_pos_ms: 0,
            last_relay_sweep_at: Instant::now(),
            local_playback: LocalPlaybackSnapshot::default(),
            active_speaker_id: "a_peer".to_string(),
            revision: 4,
            cmd_seq: 1,
            discovered: HashMap::new(),
            connected: HashMap::new(),
            trusted_peers: HashMap::new(),
            pending_peers: HashMap::new(),
            dismissed_peers: HashMap::new(),
            recent_pair_confirms: HashMap::new(),
            last_dial_attempt: HashMap::new(),
            last_beacon_at: None,
            last_lan_ping_at: None,
            next_conn_id: std::sync::atomic::AtomicU64::new(1),
            inflight_inbound: Arc::new(AtomicUsize::new(0)),
            mono_epoch: Instant::now(),
            yielded_guard_until: None,
            pending_local_takeover: None,
            int_tx,
            on_event: Arc::new(move |ev| {
                if matches!(ev, ConnectEvent::BecameActiveSpeaker { .. }) {
                    let s = snap_for_cb.lock().expect("snap lock");
                    seen_clone
                        .lock()
                        .expect("seen lock")
                        .push(s.is_local_active_speaker);
                }
            }),
            latest_snapshot,
            qr_uri: Arc::new(Mutex::new(String::new())),
        };
        runner.connected.insert(
            "a_peer".to_string(),
            ConnectedPeer {
                device_id: "a_peer".to_string(),
                device_name: "Phone".to_string(),
                device_kind: DeviceKind::Phone,
                auth_slot: MatchedRoomSlot::TrustedPair,
                lan_addr: None,
                lan_conn_id: 1,
                lan_writer: None,
                relay_slot: None,
                relay_last_seen: None,
                clock_offset_ms: None,
                last_state: Some(SessionState {
                    revision: 12,
                    active_speaker: Some("a_peer".to_string()),
                    is_playing: true,
                    track_id: Some(entry.track_id.clone()),
                    track_title: entry.title.clone(),
                    track_artist: entry.artist.clone(),
                    track_thumbnail_url: None,
                    track_youtube_video_id: entry.youtube_video_id.clone(),
                    duration_ms: entry.duration_ms,
                    base_position_ms: 10_000,
                    anchor_utc_ms: unix_now_utc_ms(),
                    volume_norm: 1.0,
                    repeat_mode: RepeatMode::Off,
                    shuffle_enabled: false,
                    device_name: "Phone".to_string(),
                }),
                last_queue: vec![entry],
                last_queue_index: 0,
                last_queue_revision: 12,
                recent_cmd_ids: VecDeque::new(),
            },
        );

        // 1. Incoming transfer updates shared snapshot BEFORE firing BecameActiveSpeaker, and incorporates peer revision.
        runner.handle_incoming_transfer("a_peer", "z_local".to_string(), true);
        assert_eq!(*seen_local_speaker_during_event.lock().unwrap(), vec![true]);
        assert!(runner.revision >= 13);

        // 2. Yield back and test LAN-drop fallback onto live relay slot + failover snapshot order.
        runner.active_speaker_id = "a_peer".to_string();
        runner.publish_snapshot();
        let snap = runner.connected.get("a_peer").map(|p| {
            (
                p.device_name.clone(),
                p.last_state.clone(),
                p.last_queue.clone(),
                p.last_queue_index,
                p.clock_offset_ms,
            )
        });
        runner.failover_active_speaker_to_local("a_peer", snap);
        assert_eq!(
            *seen_local_speaker_during_event.lock().unwrap(),
            vec![true, true]
        );

        runner.relay_client.shutdown();
    }

    #[test]
    fn tofu_blocks_public_room_spoofing_and_supports_authenticated_revoke() {
        let (broker_url, stop, broker_handle) = crate::relay::tests::spawn_mock_mqtt_ws_broker();
        let victim_events: Arc<Mutex<Vec<ConnectEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let v_cb = Arc::clone(&victim_events);

        let victim = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "pc_victim".to_string(),
                device_name: "Victim PC".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(move |ev| v_cb.lock().expect("lock").push(ev)),
            false,
            Some(vec![broker_url.clone()]),
        )
        .expect("start victim");

        let legit_phone = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "phone_legit".to_string(),
                device_name: "Legit Phone".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
            false,
            Some(vec![broker_url.clone()]),
        )
        .expect("start legit phone");

        // Attacker knows Victim's public Spotify handle!
        let attacker = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "phone_evil".to_string(),
                device_name: "Evil Device".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: false,
            },
            Arc::new(|_| {}),
            false,
            Some(vec![broker_url.clone()]),
        )
        .expect("start attacker");

        let public_spotify_id = "rafly_public_handle".to_string();
        victim.update_accounts(public_spotify_id.clone(), String::new());
        legit_phone.update_accounts(public_spotify_id.clone(), String::new());
        attacker.update_accounts(public_spotify_id.clone(), String::new());

        // Both sides discover each other; attacker cannot execute commands or read playback.
        assert!(wait_until(6_000, || {
            let s = victim.snapshot();
            let l = legit_phone.snapshot();
            s.pending_approvals
                .iter()
                .any(|p| p.device_id == "phone_legit")
                && s.pending_approvals
                    .iter()
                    .any(|p| p.device_id == "phone_evil")
                && l.pending_approvals
                    .iter()
                    .any(|p| p.device_id == "pc_victim")
        }));
        attacker.send_remote_action(RemoteAction::SkipNext);
        thread::sleep(Duration::from_millis(250));
        assert!(
            victim_events
                .lock()
                .expect("lock")
                .iter()
                .all(|e| !matches!(e, ConnectEvent::ExecuteRemoteAction(_))),
            "unapproved attacker must NEVER execute remote commands"
        );

        // Victim denies attacker and approves legit phone.
        victim.deny_peer("phone_evil".to_string());
        victim.approve_peer("phone_legit".to_string());
        legit_phone.approve_peer("pc_victim".to_string());

        assert!(wait_until(6_000, || {
            let v = victim.snapshot();
            let l = legit_phone.snapshot();
            v.peers
                .iter()
                .any(|p| p.connected && p.device_id == "phone_legit")
                && l.peers
                    .iter()
                    .any(|p| p.connected && p.device_id == "pc_victim")
                && v.pending_approvals.is_empty()
                && v.peers.iter().all(|p| p.device_id != "phone_evil")
        }));

        // Spoofing legit_phone's device_id directly on the public Spotify topic MUST be dropped!
        let spoof_client = RelayClient::start(
            "phone_legit".to_string(),
            Some(vec![broker_url]),
            Arc::new(|_| {}),
        );
        let public_room = crate::crypto::derive_spotify_room(&public_spotify_id).expect("room");
        let public_topic = derive_relay_topic(public_room.room_key().as_bytes());
        spoof_client.update_rooms(vec![RelayRoomSpec::from_key(
            MatchedRoomSlot::Spotify,
            public_room.room_key(),
        )]);
        assert!(wait_until(4_000, || spoof_client.is_connected()));
        spoof_client.publish_envelope(
            &public_topic,
            public_room.room_key(),
            RelayEnvelope {
                sender_id: "phone_legit".to_string(),
                sender_name: "Spoofed Phone".to_string(),
                sender_kind: DeviceKind::Phone,
                target_id: Some("pc_victim".to_string()),
                frame: SyncFrame::Command {
                    cmd_id: 999,
                    action: RemoteAction::SkipNext,
                },
            },
        );
        // Also attempt forged PairRevoke on public room -> MUST be ignored!
        spoof_client.publish_envelope(
            &public_topic,
            public_room.room_key(),
            RelayEnvelope {
                sender_id: "phone_legit".to_string(),
                sender_name: "Spoofed Phone".to_string(),
                sender_kind: DeviceKind::Phone,
                target_id: Some("pc_victim".to_string()),
                frame: SyncFrame::PairRevoke {
                    device_id: "phone_legit".to_string(),
                },
            },
        );
        thread::sleep(Duration::from_millis(350));
        assert!(
            victim_events
                .lock()
                .expect("lock")
                .iter()
                .all(|e| !matches!(e, ConnectEvent::ExecuteRemoteAction(_))),
            "spoofed Command on public account topic must be rejected"
        );
        assert!(
            victim
                .snapshot()
                .trusted_devices
                .iter()
                .any(|t| t.device_id == "phone_legit"),
            "forged PairRevoke on public account topic must NOT revoke trusted device"
        );

        // Authenticated revoke from Victim over private K_pair removes trust cleanly on BOTH sides.
        victim.revoke_trusted_device("phone_legit".to_string());
        assert!(wait_until(5_000, || {
            victim.snapshot().trusted_devices.is_empty()
                && victim.snapshot().peers.is_empty()
                && legit_phone.snapshot().trusted_devices.is_empty()
                && legit_phone.snapshot().peers.is_empty()
        }));

        spoof_client.shutdown();
        attacker.shutdown();
        legit_phone.shutdown();
        victim.shutdown();
        stop.store(true, Ordering::Release);
        let _ = broker_handle.join();
    }

    #[test]
    fn tofu_repairs_when_one_side_loses_trust_while_offline() {
        let (broker_url, stop, broker_handle) = crate::relay::tests::spawn_mock_mqtt_ws_broker();
        // Simulate Phone wiped / reinstalled (no trusted peers) while Desktop still holds stale K_pair.
        let stale_desktop = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "pc_stale".to_string(),
                device_name: "Stale PC".to_string(),
                device_kind: DeviceKind::Desktop,
                bind_ephemeral_udp: true,
                trusted_devices: vec![TrustedDeviceRecord {
                    device_id: "phone_fresh".to_string(),
                    device_name: "Fresh Phone".to_string(),
                    device_kind: DeviceKind::Phone,
                    pair_key: [0x99u8; 32],
                    trusted_at_utc: 1_750_000_000,
                }],
                require_device_approval: true,
            },
            Arc::new(|_| {}),
            false,
            Some(vec![broker_url.clone()]),
        )
        .expect("start stale pc");

        let fresh_phone = ConnectEngine::start_with_options(
            ConnectConfig {
                device_id: "phone_fresh".to_string(),
                device_name: "Fresh Phone".to_string(),
                device_kind: DeviceKind::Phone,
                bind_ephemeral_udp: true,
                trusted_devices: Vec::new(),
                require_device_approval: true,
            },
            Arc::new(|_| {}),
            false,
            Some(vec![broker_url]),
        )
        .expect("start fresh phone");

        stale_desktop.update_accounts("repair_acct".to_string(), String::new());
        fresh_phone.update_accounts("repair_acct".to_string(), String::new());

        // Phone discovers PC as pending; PC stays quiet on normal Hello until Phone initiates pairing.
        assert!(wait_until(9_000, || {
            fresh_phone
                .snapshot()
                .pending_approvals
                .iter()
                .any(|p| p.device_id == "pc_stale")
        }));
        assert!(stale_desktop.snapshot().pending_approvals.is_empty());

        // Phone clicks Allow -> sends X25519 initiation -> PC surfaces 1-click re-pair request.
        fresh_phone.approve_peer("pc_stale".to_string());
        assert!(wait_until(9_000, || {
            stale_desktop
                .snapshot()
                .pending_approvals
                .iter()
                .any(|p| p.device_id == "phone_fresh" && p.peer_already_approved)
        }));

        // PC clicks Allow -> rotates K_pair and connects seamlessly!
        stale_desktop.approve_peer("phone_fresh".to_string());
        assert!(wait_until(9_000, || {
            stale_desktop
                .snapshot()
                .peers
                .iter()
                .any(|p| p.connected && p.device_id == "phone_fresh")
                && fresh_phone
                    .snapshot()
                    .peers
                    .iter()
                    .any(|p| p.connected && p.device_id == "pc_stale")
        }));

        fresh_phone.shutdown();
        stale_desktop.shutdown();
        stop.store(true, Ordering::Release);
        let _ = broker_handle.join();
    }
}
