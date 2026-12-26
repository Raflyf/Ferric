//! Encrypted cross-network MQTT-over-WSS relay client for Ferric Connect.
//!
//! Devices signed into the same Spotify or YouTube Music account (or sharing a QR pairing room)
//! automatically connect across arbitrary networks (home Wi-Fi, 4G/5G cellular, office networks,
//! behind NAT/CGNAT) without manual port forwarding or user-supplied relay credentials.
//!
//! Privacy & Security:
//! - Topic names are `ferric/v1/<hmac16>`, computed locally from the account's HKDF `room_key`.
//! - Every payload is encrypted with `ChaCha20-Poly1305` under a per-boot `epoch_salt` + monotonic
//!   counter (`FCR2`), with sender authentication and a bounded anti-replay sliding window.
//! - MQTT brokers only ever route ciphertext between opaque topic hashes using random ephemeral
//!   client IDs.

use crate::crypto::{
    MAX_RELAY_CLOCK_SKEW_MS, MatchedRoomSlot, RoomKey, derive_relay_topic, hex_encode,
    open_relay_packet_at, seal_relay_packet, seal_relay_packet_at,
};
use crate::lan::sanitize_device_name;
use crate::{DeviceKind, MAX_FRAME_BYTES, SyncError, SyncFrame, SyncResult, validate_frame};
use ferric_core::secrets::csprng_fill;
use rustls::pki_types::ServerName;
use rustls::{ClientConfig, ClientConnection, RootCertStore, StreamOwned};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, VecDeque};
use std::io::{self, ErrorKind, Read, Write};
use std::net::{IpAddr, Shutdown, SocketAddr, TcpStream, ToSocketAddrs};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, mpsc};
use std::thread;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tungstenite::Message;
use tungstenite::client::IntoClientRequest;
use tungstenite::handshake::client::Response;
use tungstenite::protocol::WebSocket;
use tungstenite::stream::NoDelay;

pub const DEFAULT_RELAY_BROKERS: &[&str] = &[
    "wss://broker.emqx.io:8084/mqtt",
    "wss://broker.hivemq.com:8884/mqtt",
    "wss://test.mosquitto.org:8081/mqtt",
];

const CONNECT_TIMEOUT: Duration = Duration::from_secs(4);
const SOCKET_READ_TIMEOUT_FG: Duration = Duration::from_millis(45);
const SOCKET_READ_TIMEOUT_BG: Duration = Duration::from_millis(320);
const SOCKET_WRITE_TIMEOUT: Duration = Duration::from_secs(4);
const MQTT_KEEPALIVE_SECS: u16 = 25;
const PING_INTERVAL: Duration = Duration::from_secs(10);
const PONG_TIMEOUT: Duration = Duration::from_secs(8);
const RECONNECT_MIN_BACKOFF: Duration = Duration::from_secs(2);
const RECONNECT_MAX_BACKOFF: Duration = Duration::from_secs(20);
const MAX_RELAY_PACKET_BYTES: usize = 56 * 1024;
const MAX_REPLAY_SENDERS: usize = 64;

const MQTT_CONNECT: u8 = 0x10;
const MQTT_CONNACK: u8 = 0x20;
const MQTT_PUBLISH: u8 = 0x30;
#[cfg(test)]
const MQTT_SUBSCRIBE: u8 = 0x80;
const MQTT_SUBSCRIBE_FLAGS: u8 = 0x82;
const MQTT_SUBACK: u8 = 0x90;
#[cfg(test)]
const MQTT_UNSUBSCRIBE: u8 = 0xA0;
const MQTT_UNSUBSCRIBE_FLAGS: u8 = 0xA2;
const MQTT_UNSUBACK: u8 = 0xB0;
const MQTT_PINGREQ: u8 = 0xC0;
const MQTT_PINGRESP: u8 = 0xD0;
const MQTT_DISCONNECT: u8 = 0xE0;

/// Authenticated inner envelope transported encrypted inside `FCR2` relay packets.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct RelayEnvelope {
    pub sender_id: String,
    pub sender_name: String,
    pub sender_kind: DeviceKind,
    pub target_id: Option<String>,
    pub frame: SyncFrame,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RelayRoomSpec {
    pub slot: MatchedRoomSlot,
    /// When `Some(id)`, this room is a private per-pair topic bound exclusively to trusted peer `id`.
    pub peer_id: Option<String>,
    pub key: RoomKey,
    pub topic: String,
}

impl RelayRoomSpec {
    #[must_use]
    pub fn from_key(slot: MatchedRoomSlot, key: RoomKey) -> Self {
        let topic = derive_relay_topic(key.as_bytes());
        Self {
            slot,
            peer_id: None,
            key,
            topic,
        }
    }

    #[must_use]
    pub fn for_trusted_peer(peer_id: String, key: RoomKey) -> Self {
        let topic = derive_relay_topic(key.as_bytes());
        Self {
            slot: MatchedRoomSlot::TrustedPair,
            peer_id: Some(peer_id),
            key,
            topic,
        }
    }
}

#[derive(Debug, Clone)]
pub enum RelayEvent {
    StatusChanged {
        connected: bool,
        broker_label: String,
    },
    Inbound {
        slot: MatchedRoomSlot,
        peer_id: Option<String>,
        envelope: Box<RelayEnvelope>,
    },
}

enum RelayCmd {
    UpdateRooms(Vec<RelayRoomSpec>),
    SetForeground(bool),
    Publish {
        topic: String,
        room_key: RoomKey,
        envelope: Box<RelayEnvelope>,
    },
    Shutdown,
}

enum RelayTransportStream {
    Plain(TcpStream),
    Tls(Box<StreamOwned<ClientConnection, TcpStream>>),
}

impl Read for RelayTransportStream {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        match self {
            Self::Plain(s) => s.read(buf),
            Self::Tls(s) => s.read(buf),
        }
    }
}

impl Write for RelayTransportStream {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        match self {
            Self::Plain(s) => s.write(buf),
            Self::Tls(s) => s.write(buf),
        }
    }

    fn flush(&mut self) -> io::Result<()> {
        match self {
            Self::Plain(s) => s.flush(),
            Self::Tls(s) => s.flush(),
        }
    }
}

impl NoDelay for RelayTransportStream {
    fn set_nodelay(&mut self, nodelay: bool) -> io::Result<()> {
        match self {
            Self::Plain(s) => s.set_nodelay(nodelay),
            Self::Tls(s) => s.get_ref().set_nodelay(nodelay),
        }
    }
}

struct ReplayWindow {
    highest_seq: u64,
    seen_mask: u64,
}

impl ReplayWindow {
    fn new(seq: u64) -> Self {
        Self {
            highest_seq: seq,
            seen_mask: 1,
        }
    }

    fn accept(&mut self, seq: u64) -> bool {
        if seq == 0 {
            return false;
        }
        if seq > self.highest_seq {
            let shift = seq - self.highest_seq;
            self.seen_mask = if shift >= 64 {
                1
            } else {
                (self.seen_mask << shift) | 1
            };
            self.highest_seq = seq;
            true
        } else {
            let delta = self.highest_seq - seq;
            if delta >= 64 {
                return false;
            }
            let bit = 1u64 << delta;
            if (self.seen_mask & bit) != 0 {
                return false;
            }
            self.seen_mask |= bit;
            true
        }
    }
}

struct ReplayGuard {
    windows: HashMap<(String, [u8; 16]), ReplayWindow>,
    order: VecDeque<(String, [u8; 16])>,
}

impl ReplayGuard {
    fn new() -> Self {
        Self {
            windows: HashMap::new(),
            order: VecDeque::new(),
        }
    }

    fn accept(&mut self, sender_id: &str, epoch_salt: [u8; 16], seq: u64) -> bool {
        let key = (sender_id.to_string(), epoch_salt);
        if let Some(win) = self.windows.get_mut(&key) {
            return win.accept(seq);
        }
        if self.order.len() >= MAX_REPLAY_SENDERS
            && let Some(evicted) = self.order.pop_front()
        {
            self.windows.remove(&evicted);
        }
        self.order.push_back(key.clone());
        self.windows.insert(key, ReplayWindow::new(seq));
        true
    }
}

#[derive(Debug)]
struct BrokerEndpoint {
    url: String,
    host: String,
    port: u16,
    tls: bool,
    label: String,
}

fn is_loopback_broker_host(host: &str) -> bool {
    let norm = host.trim();
    if norm.eq_ignore_ascii_case("localhost") {
        return true;
    }
    norm.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback())
}

fn parse_broker_url(raw: &str) -> Option<BrokerEndpoint> {
    let trimmed = raw.trim();
    let (tls, default_port, rest) = if let Some(r) = trimmed.strip_prefix("wss://") {
        (true, 443u16, r)
    } else {
        let r = trimmed.strip_prefix("ws://")?;
        (false, 80u16, r)
    };
    let host_port = rest.split(['/', '?', '#']).next().unwrap_or("");
    if host_port.is_empty() {
        return None;
    }
    let (host, port) = if let Some(bracketed) = host_port.strip_prefix('[') {
        if let Some((h, tail)) = bracketed.split_once(']') {
            let p = if tail.is_empty() {
                default_port
            } else {
                tail.strip_prefix(':')?.parse::<u16>().ok()?
            };
            (h.to_string(), p)
        } else {
            return None;
        }
    } else if let Some((h, p_str)) = host_port.rsplit_once(':') {
        let p = p_str.parse::<u16>().ok()?;
        (h.to_string(), p)
    } else {
        (host_port.to_string(), default_port)
    };
    if host.is_empty() {
        return None;
    }
    if !tls && !is_loopback_broker_host(&host) {
        return None;
    }
    Some(BrokerEndpoint {
        url: trimmed.to_string(),
        label: format!("{host}:{port}"),
        host,
        port,
        tls,
    })
}

fn resolve_broker_list(override_urls: Option<Vec<String>>) -> Vec<BrokerEndpoint> {
    let env_list: Option<Vec<String>> = override_urls.or_else(|| {
        std::env::var("FERRIC_CONNECT_RELAY_URL")
            .ok()
            .map(|raw| {
                raw.split([',', ';'])
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(ToOwned::to_owned)
                    .collect::<Vec<_>>()
            })
            .filter(|v| !v.is_empty())
    });

    match env_list {
        Some(list) => list.iter().filter_map(|u| parse_broker_url(u)).collect(),
        None => DEFAULT_RELAY_BROKERS
            .iter()
            .filter_map(|u| parse_broker_url(u))
            .collect(),
    }
}

/// Handle owning the background Cloud E2EE relay worker thread.
pub struct RelayClient {
    cmd_tx: mpsc::Sender<RelayCmd>,
    connected: Arc<AtomicBool>,
    broker_label: Arc<Mutex<String>>,
    shutdown: Arc<AtomicBool>,
    active_socket: Arc<Mutex<Option<TcpStream>>>,
    finished: Arc<(Mutex<bool>, Condvar)>,
    worker: Mutex<Option<thread::JoinHandle<()>>>,
}

struct RelayExitSignal(Arc<(Mutex<bool>, Condvar)>);

impl Drop for RelayExitSignal {
    fn drop(&mut self) {
        let (lock, cvar) = &*self.0;
        let mut done = lock.lock().unwrap_or_else(|p| p.into_inner());
        *done = true;
        cvar.notify_all();
    }
}

impl RelayClient {
    /// Start the relay client thread (idle until `update_rooms` receives >=1 room key).
    pub fn start(
        local_device_id: String,
        override_urls: Option<Vec<String>>,
        on_event: Arc<dyn Fn(RelayEvent) + Send + Sync>,
    ) -> Self {
        let (cmd_tx, cmd_rx) = mpsc::channel();
        let connected = Arc::new(AtomicBool::new(false));
        let broker_label = Arc::new(Mutex::new(String::new()));
        let shutdown = Arc::new(AtomicBool::new(false));
        let active_socket = Arc::new(Mutex::new(None));
        let finished = Arc::new((Mutex::new(false), Condvar::new()));

        let conn_flag = Arc::clone(&connected);
        let label_arc = Arc::clone(&broker_label);
        let shut_flag = Arc::clone(&shutdown);
        let sock_arc = Arc::clone(&active_socket);
        let finished_sig = Arc::clone(&finished);
        let endpoints = resolve_broker_list(override_urls);

        let handle = thread::Builder::new()
            .name("ferric-connect-relay".to_string())
            .spawn(move || {
                let _exit_signal = RelayExitSignal(finished_sig);
                relay_worker_loop(
                    local_device_id,
                    endpoints,
                    cmd_rx,
                    conn_flag,
                    label_arc,
                    shut_flag,
                    sock_arc,
                    on_event,
                );
            })
            .ok();

        Self {
            cmd_tx,
            connected,
            broker_label,
            shutdown,
            active_socket,
            finished,
            worker: Mutex::new(handle),
        }
    }

    pub fn update_rooms(&self, rooms: Vec<RelayRoomSpec>) {
        let _ = self.cmd_tx.send(RelayCmd::UpdateRooms(rooms));
    }

    pub fn set_foreground(&self, foreground: bool) {
        let _ = self.cmd_tx.send(RelayCmd::SetForeground(foreground));
    }

    pub fn publish_envelope(&self, topic: &str, room_key: RoomKey, envelope: RelayEnvelope) {
        let _ = self.cmd_tx.send(RelayCmd::Publish {
            topic: topic.to_string(),
            room_key,
            envelope: Box::new(envelope),
        });
    }

    #[must_use]
    pub fn is_connected(&self) -> bool {
        self.connected.load(Ordering::Relaxed)
    }

    #[must_use]
    pub fn broker_label(&self) -> String {
        self.broker_label
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .clone()
    }

    pub fn shutdown(&self) {
        self.shutdown.store(true, Ordering::Release);
        let _ = self.cmd_tx.send(RelayCmd::Shutdown);
        if let Some(sock) = self
            .active_socket
            .lock()
            .unwrap_or_else(|p| p.into_inner())
            .take()
        {
            let _ = sock.shutdown(Shutdown::Both);
        }
        let worker = self.worker.lock().unwrap_or_else(|p| p.into_inner()).take();
        if let Some(h) = worker
            && h.thread().id() != thread::current().id()
        {
            let (lock, cvar) = &*self.finished;
            let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
            let (done_guard, _) = cvar
                .wait_timeout_while(guard, Duration::from_millis(450), |&mut done| !done)
                .unwrap_or_else(|p| p.into_inner());
            if *done_guard {
                drop(done_guard);
                let _ = h.join();
            }
        }
    }
}

impl Drop for RelayClient {
    fn drop(&mut self) {
        self.shutdown();
    }
}

fn make_tls_config() -> SyncResult<Arc<ClientConfig>> {
    let mut roots = RootCertStore::empty();
    roots.extend(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let cfg = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|_| SyncError::Crypto("tls protocol init failed"))?
        .with_root_certificates(roots)
        .with_no_client_auth();
    Ok(Arc::new(cfg))
}

fn connect_tcp_with_timeout(
    host: &str,
    port: u16,
    timeout: Duration,
    shutdown: &AtomicBool,
) -> io::Result<TcpStream> {
    if shutdown.load(Ordering::Acquire) {
        return Err(io::Error::new(
            ErrorKind::Interrupted,
            "relay shutdown requested",
        ));
    }
    let deadline = Instant::now() + timeout;
    let addrs: Vec<SocketAddr> = (host, port).to_socket_addrs()?.collect();
    let mut last_err = io::Error::new(ErrorKind::AddrNotAvailable, "no DNS records for relay host");
    for addr in addrs {
        if shutdown.load(Ordering::Acquire) {
            return Err(io::Error::new(
                ErrorKind::Interrupted,
                "relay shutdown requested",
            ));
        }
        let Some(rem) = deadline.checked_duration_since(Instant::now()) else {
            break;
        };
        match TcpStream::connect_timeout(&addr, rem) {
            Ok(stream) => return Ok(stream),
            Err(err) => last_err = err,
        }
    }
    Err(last_err)
}

fn build_lwt_will(local_device_id: &str, rooms: &[RelayRoomSpec]) -> Option<(String, Vec<u8>)> {
    let primary = rooms.first()?;
    let env = RelayEnvelope {
        sender_id: local_device_id.to_string(),
        sender_name: String::new(),
        sender_kind: DeviceKind::Desktop,
        target_id: None,
        frame: SyncFrame::Goodbye {
            device_id: local_device_id.to_string(),
        },
    };
    let plain = postcard::to_stdvec(&env).ok()?;
    let mut lwt_salt = [0u8; 16];
    csprng_fill(&mut lwt_salt);
    let sealed = seal_relay_packet_at(primary.key.as_bytes(), &lwt_salt, 1, 0, &plain).ok()?;
    if sealed.len() > u16::MAX as usize {
        return None;
    }
    Some((primary.topic.clone(), sealed))
}

fn dial_mqtt_websocket(
    endpoint: &BrokerEndpoint,
    tls_cfg: &Arc<ClientConfig>,
    lwt_will: Option<&(String, Vec<u8>)>,
    shutdown: &AtomicBool,
    active_socket: &Arc<Mutex<Option<TcpStream>>>,
) -> SyncResult<WebSocket<RelayTransportStream>> {
    let tcp = connect_tcp_with_timeout(&endpoint.host, endpoint.port, CONNECT_TIMEOUT, shutdown)?;
    let _ = tcp.set_nodelay(true);
    let _ = tcp.set_read_timeout(Some(CONNECT_TIMEOUT));
    let _ = tcp.set_write_timeout(Some(SOCKET_WRITE_TIMEOUT));
    if let Ok(cloned) = tcp.try_clone() {
        *active_socket.lock().unwrap_or_else(|p| p.into_inner()) = Some(cloned);
    }

    let transport = if endpoint.tls {
        let server_name =
            ServerName::try_from(endpoint.host.clone()).map_err(|_| SyncError::AuthFailed)?;
        let conn = ClientConnection::new(Arc::clone(tls_cfg), server_name)
            .map_err(|_| SyncError::Crypto("tls client connection failed"))?;
        let mut tls_stream = Box::new(StreamOwned::new(conn, tcp));
        // Complete TLS handshake with an overall deadline before handing off to tungstenite.
        let tls_deadline = Instant::now() + CONNECT_TIMEOUT;
        while tls_stream.conn.is_handshaking() {
            if shutdown.load(Ordering::Acquire) {
                return Err(SyncError::Io(io::Error::new(
                    ErrorKind::Interrupted,
                    "relay shutdown during TLS handshake",
                )));
            }
            if Instant::now() >= tls_deadline {
                return Err(SyncError::Io(io::Error::new(
                    ErrorKind::TimedOut,
                    "relay TLS handshake timeout",
                )));
            }
            if tls_stream.conn.complete_io(&mut tls_stream.sock).is_err() {
                return Err(SyncError::Io(io::Error::new(
                    ErrorKind::ConnectionRefused,
                    "relay TLS handshake failed",
                )));
            }
        }
        RelayTransportStream::Tls(tls_stream)
    } else {
        RelayTransportStream::Plain(tcp)
    };

    let mut req = endpoint
        .url
        .as_str()
        .into_client_request()
        .map_err(|e| SyncError::InvalidPairingUri(e.to_string()))?;
    req.headers_mut().insert(
        "Sec-WebSocket-Protocol",
        "mqtt"
            .parse()
            .map_err(|_| SyncError::Crypto("invalid mqtt subprotocol header"))?,
    );

    let (mut ws, _resp): (WebSocket<RelayTransportStream>, Response) =
        tungstenite::client(req, transport).map_err(|e| {
            SyncError::Io(io::Error::new(
                ErrorKind::ConnectionAborted,
                format!("websocket upgrade failed: {e}"),
            ))
        })?;

    // Send MQTT v3.1.1 CONNECT packet with random ephemeral client ID + encrypted Goodbye Last Will.
    let mut rnd = [0u8; 8];
    csprng_fill(&mut rnd);
    let client_id = format!("fc-{}", hex_encode(&rnd));
    let will_ref = lwt_will.map(|(t, p)| (t.as_str(), p.as_slice()));
    let connect_pkt = encode_mqtt_connect(&client_id, MQTT_KEEPALIVE_SECS, will_ref);
    ws.send(Message::Binary(connect_pkt.into()))
        .map_err(|e| io::Error::new(ErrorKind::BrokenPipe, e.to_string()))?;

    // Wait for MQTT CONNACK.
    let ack_deadline = Instant::now() + CONNECT_TIMEOUT;
    loop {
        if shutdown.load(Ordering::Acquire) {
            return Err(io::Error::new(
                ErrorKind::Interrupted,
                "relay shutdown waiting for connack",
            )
            .into());
        }
        if Instant::now() >= ack_deadline {
            return Err(io::Error::new(ErrorKind::TimedOut, "mqtt connack timeout").into());
        }
        match ws.read() {
            Ok(Message::Binary(bytes)) => {
                if bytes.len() >= 4
                    && (bytes[0] & 0xF0) == MQTT_CONNACK
                    && bytes[1] == 2
                    && bytes[3] == 0
                {
                    break;
                }
                return Err(SyncError::AuthFailed);
            }
            Ok(Message::Ping(p)) => {
                let _ = ws.send(Message::Pong(p));
            }
            Ok(Message::Close(_)) => {
                return Err(
                    io::Error::new(ErrorKind::ConnectionReset, "relay closed on connect").into(),
                );
            }
            Ok(_) => {}
            Err(err) => {
                return Err(io::Error::new(ErrorKind::ConnectionAborted, err.to_string()).into());
            }
        }
    }

    let _ = apply_ws_read_timeout(&mut ws, SOCKET_READ_TIMEOUT_FG);

    Ok(ws)
}

fn apply_ws_read_timeout(
    ws: &mut WebSocket<RelayTransportStream>,
    timeout: Duration,
) -> io::Result<()> {
    match ws.get_ref() {
        RelayTransportStream::Plain(s) => s.set_read_timeout(Some(timeout)),
        RelayTransportStream::Tls(s) => s.get_ref().set_read_timeout(Some(timeout)),
    }
}

fn apply_ws_write_timeout(
    ws: &mut WebSocket<RelayTransportStream>,
    timeout: Duration,
) -> io::Result<()> {
    match ws.get_ref() {
        RelayTransportStream::Plain(s) => s.set_write_timeout(Some(timeout)),
        RelayTransportStream::Tls(s) => s.get_ref().set_write_timeout(Some(timeout)),
    }
}

#[allow(clippy::too_many_arguments)]
fn relay_worker_loop(
    local_device_id: String,
    endpoints: Vec<BrokerEndpoint>,
    cmd_rx: mpsc::Receiver<RelayCmd>,
    connected_flag: Arc<AtomicBool>,
    broker_label_arc: Arc<Mutex<String>>,
    shutdown: Arc<AtomicBool>,
    active_socket: Arc<Mutex<Option<TcpStream>>>,
    on_event: Arc<dyn Fn(RelayEvent) + Send + Sync>,
) {
    let Ok(tls_cfg) = make_tls_config() else {
        return;
    };
    let mut epoch_salt = [0u8; 16];
    let mut tx_seq: u64;
    let mut packet_id_seq = 1u16;
    let mut rooms: Vec<RelayRoomSpec> = Vec::new();
    let mut foreground = true;
    let mut replay_guard = ReplayGuard::new();
    let mut broker_idx = 0usize;
    let mut fail_streak = 0u32;
    let mut backoff = RECONNECT_MIN_BACKOFF;

    let set_status = |is_conn: bool, label: &str| {
        connected_flag.store(is_conn, Ordering::Relaxed);
        {
            let mut slot = broker_label_arc.lock().unwrap_or_else(|p| p.into_inner());
            *slot = label.to_string();
        }
        if !shutdown.load(Ordering::Acquire) {
            on_event(RelayEvent::StatusChanged {
                connected: is_conn,
                broker_label: label.to_string(),
            });
        }
    };

    'outer: while !shutdown.load(Ordering::Acquire) {
        while let Ok(cmd) = cmd_rx.try_recv() {
            match cmd {
                RelayCmd::Shutdown => break 'outer,
                RelayCmd::UpdateRooms(next_rooms) => {
                    rooms = next_rooms;
                }
                RelayCmd::SetForeground(fg) => {
                    foreground = fg;
                }
                RelayCmd::Publish { .. } => {}
            }
        }

        if rooms.is_empty() || endpoints.is_empty() {
            set_status(false, "");
            match cmd_rx.recv() {
                Ok(RelayCmd::Shutdown) => break 'outer,
                Ok(RelayCmd::UpdateRooms(next_rooms)) => rooms = next_rooms,
                Ok(RelayCmd::SetForeground(fg)) => foreground = fg,
                Ok(RelayCmd::Publish { .. }) => {}
                Err(_) => break 'outer,
            }
            continue;
        }

        csprng_fill(&mut epoch_salt);
        tx_seq = 1;
        let ep = &endpoints[broker_idx % endpoints.len()];
        let lwt_will = build_lwt_will(&local_device_id, &rooms);
        let lwt_topic = lwt_will.as_ref().map(|(topic, _)| topic.clone());
        let Ok(mut ws) =
            dial_mqtt_websocket(ep, &tls_cfg, lwt_will.as_ref(), &shutdown, &active_socket)
        else {
            *active_socket.lock().unwrap_or_else(|p| p.into_inner()) = None;
            fail_streak = fail_streak.saturating_add(1);
            if fail_streak >= 2 {
                broker_idx = broker_idx.wrapping_add(1);
                fail_streak = 0;
            }
            set_status(false, "");
            let wait_until = Instant::now() + backoff;
            backoff = (backoff * 2).min(RECONNECT_MAX_BACKOFF);
            while !shutdown.load(Ordering::Acquire) {
                let Some(rem) = wait_until.checked_duration_since(Instant::now()) else {
                    break;
                };
                match cmd_rx.recv_timeout(rem) {
                    Ok(RelayCmd::Shutdown) => break 'outer,
                    Ok(RelayCmd::UpdateRooms(next_rooms)) => {
                        let changed = next_rooms != rooms;
                        rooms = next_rooms;
                        if changed && !rooms.is_empty() {
                            backoff = RECONNECT_MIN_BACKOFF;
                            break;
                        }
                    }
                    Ok(RelayCmd::SetForeground(fg)) => {
                        foreground = fg;
                        if fg {
                            backoff = RECONNECT_MIN_BACKOFF;
                            broker_idx = 0;
                            fail_streak = 0;
                            break;
                        }
                    }
                    Ok(RelayCmd::Publish { .. }) => {}
                    Err(mpsc::RecvTimeoutError::Timeout) => break,
                    Err(mpsc::RecvTimeoutError::Disconnected) => break 'outer,
                }
            }
            continue;
        };

        let _ = apply_ws_read_timeout(
            &mut ws,
            if foreground {
                SOCKET_READ_TIMEOUT_FG
            } else {
                SOCKET_READ_TIMEOUT_BG
            },
        );
        backoff = RECONNECT_MIN_BACKOFF;
        fail_streak = 0;
        let mut subscribed_topics: Vec<String> = rooms.iter().map(|r| r.topic.clone()).collect();
        if !subscribed_topics.is_empty() {
            packet_id_seq = packet_id_seq.wrapping_add(1).max(1);
            let sub = encode_mqtt_subscribe(packet_id_seq, &subscribed_topics);
            if ws.send(Message::Binary(sub.into())).is_err() {
                broker_idx = broker_idx.wrapping_add(1);
                continue;
            }
        }
        set_status(true, &ep.label);

        let mut last_ping_sent_at = Instant::now();
        let mut awaiting_pingresp_since: Option<Instant> = None;
        let mut rx_buf: Vec<u8> = Vec::with_capacity(4096);
        let mut graceful_shutdown = false;

        'session: loop {
            let mut reconnect_session = false;
            while let Ok(cmd) = cmd_rx.try_recv() {
                match cmd {
                    RelayCmd::Shutdown => {
                        graceful_shutdown = true;
                    }
                    RelayCmd::SetForeground(fg) => {
                        if foreground != fg {
                            foreground = fg;
                            let _ = apply_ws_read_timeout(
                                &mut ws,
                                if foreground {
                                    SOCKET_READ_TIMEOUT_FG
                                } else {
                                    SOCKET_READ_TIMEOUT_BG
                                },
                            );
                        }
                        if fg && awaiting_pingresp_since.is_none() {
                            if ws
                                .send(Message::Binary(vec![MQTT_PINGREQ, 0].into()))
                                .is_err()
                            {
                                break 'session;
                            }
                            last_ping_sent_at = Instant::now();
                            awaiting_pingresp_since = Some(last_ping_sent_at);
                        }
                    }
                    RelayCmd::UpdateRooms(next_rooms) => {
                        let next_topics: Vec<String> =
                            next_rooms.iter().map(|r| r.topic.clone()).collect();
                        let to_unsub: Vec<String> = subscribed_topics
                            .iter()
                            .filter(|t| !next_topics.contains(*t))
                            .cloned()
                            .collect();
                        let to_sub: Vec<String> = next_topics
                            .iter()
                            .filter(|t| !subscribed_topics.contains(*t))
                            .cloned()
                            .collect();
                        if !to_unsub.is_empty() {
                            packet_id_seq = packet_id_seq.wrapping_add(1).max(1);
                            let pkt = encode_mqtt_unsubscribe(packet_id_seq, &to_unsub);
                            if ws.send(Message::Binary(pkt.into())).is_err() {
                                break 'session;
                            }
                        }
                        if !to_sub.is_empty() {
                            packet_id_seq = packet_id_seq.wrapping_add(1).max(1);
                            let pkt = encode_mqtt_subscribe(packet_id_seq, &to_sub);
                            if ws.send(Message::Binary(pkt.into())).is_err() {
                                break 'session;
                            }
                        }
                        subscribed_topics = next_topics;
                        let primary_changed =
                            next_rooms.first().map(|r| &r.topic) != lwt_topic.as_ref();
                        rooms = next_rooms;
                        if rooms.is_empty() || primary_changed {
                            reconnect_session = true;
                        }
                    }
                    RelayCmd::Publish {
                        topic,
                        room_key,
                        envelope,
                    } => {
                        if reconnect_session || !subscribed_topics.iter().any(|t| t == &topic) {
                            continue;
                        }
                        let Ok(plain) = postcard::to_stdvec(&*envelope) else {
                            continue;
                        };
                        let seq = tx_seq;
                        let Some(next_seq) = tx_seq.checked_add(1) else {
                            // Fail closed before nonce reuse; reconnecting rotates `epoch_salt`.
                            break 'session;
                        };
                        tx_seq = next_seq;
                        let Ok(sealed) =
                            seal_relay_packet(room_key.as_bytes(), &epoch_salt, seq, &plain)
                        else {
                            continue;
                        };
                        let mqtt_pkt = encode_mqtt_publish(&topic, &sealed);
                        if mqtt_pkt.len() > MAX_RELAY_PACKET_BYTES {
                            continue;
                        }
                        if ws.send(Message::Binary(mqtt_pkt.into())).is_err() {
                            break 'session;
                        }
                    }
                }
            }

            if reconnect_session {
                break 'session;
            }

            if graceful_shutdown || shutdown.load(Ordering::Acquire) {
                let _ = apply_ws_write_timeout(&mut ws, Duration::from_millis(150));
                let _ = ws.send(Message::Binary(vec![MQTT_DISCONNECT, 0].into()));
                let _ = ws.close(None);
                *active_socket.lock().unwrap_or_else(|p| p.into_inner()) = None;
                break 'outer;
            }

            if let Some(sent_at) = awaiting_pingresp_since
                && sent_at.elapsed() >= PONG_TIMEOUT
            {
                break 'session;
            }

            if awaiting_pingresp_since.is_none() && last_ping_sent_at.elapsed() >= PING_INTERVAL {
                if ws
                    .send(Message::Binary(vec![MQTT_PINGREQ, 0].into()))
                    .is_err()
                {
                    break 'session;
                }
                last_ping_sent_at = Instant::now();
                awaiting_pingresp_since = Some(last_ping_sent_at);
            }

            match ws.read() {
                Ok(Message::Binary(data)) => {
                    if rx_buf.len().saturating_add(data.len()) > MAX_FRAME_BYTES * 2 + 8192 {
                        rx_buf.clear();
                        break 'session;
                    }
                    rx_buf.extend_from_slice(&data);
                    loop {
                        match try_pop_mqtt_packet(&mut rx_buf) {
                            MqttPopResult::Packet(pkt_type, body) => match pkt_type & 0xF0 {
                                MQTT_PUBLISH => {
                                    if let Some((topic, payload)) =
                                        parse_mqtt_publish_body(pkt_type, &body)
                                    {
                                        handle_inbound_publish(
                                            &local_device_id,
                                            &rooms,
                                            &mut replay_guard,
                                            &topic,
                                            &payload,
                                            &on_event,
                                        );
                                    }
                                }
                                MQTT_PINGRESP => {
                                    awaiting_pingresp_since = None;
                                }
                                MQTT_SUBACK | MQTT_UNSUBACK | MQTT_CONNACK => {}
                                _ => {}
                            },
                            MqttPopResult::Incomplete => break,
                            MqttPopResult::Malformed => break 'session,
                        }
                    }
                }
                Ok(Message::Ping(p)) => {
                    if ws.send(Message::Pong(p)).is_err() {
                        break 'session;
                    }
                }
                Ok(Message::Close(_)) => break 'session,
                Ok(_) => {}
                Err(tungstenite::Error::Io(ref err))
                    if matches!(err.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
                Err(_) => break 'session,
            }
        }

        let _ = apply_ws_write_timeout(&mut ws, Duration::from_millis(150));
        let _ = ws.send(Message::Binary(vec![MQTT_DISCONNECT, 0].into()));
        let _ = ws.close(None);
        *active_socket.lock().unwrap_or_else(|p| p.into_inner()) = None;
        // Prefer reconverging onto primary broker so peers never split permanently across different public brokers.
        if !broker_idx.is_multiple_of(endpoints.len()) {
            broker_idx = 0;
        }
        set_status(false, "");
    }

    *active_socket.lock().unwrap_or_else(|p| p.into_inner()) = None;
    set_status(false, "");
}

fn relay_unix_now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX).max(1))
        .unwrap_or(1)
}

fn handle_inbound_publish(
    local_device_id: &str,
    rooms: &[RelayRoomSpec],
    replay_guard: &mut ReplayGuard,
    topic: &str,
    payload: &[u8],
    on_event: &Arc<dyn Fn(RelayEvent) + Send + Sync>,
) {
    let Some(room) = rooms.iter().find(|r| r.topic == topic) else {
        return;
    };
    let Ok((epoch_salt, seq, sent_unix_ms, pt)) = open_relay_packet_at(
        room.key.as_bytes(),
        payload,
        relay_unix_now_ms(),
        MAX_RELAY_CLOCK_SKEW_MS,
        true,
    ) else {
        return;
    };
    let Ok(mut env) = postcard::from_bytes::<RelayEnvelope>(&pt) else {
        return;
    };
    // Only MQTT Last Will `Goodbye` packets (seq == 1) are allowed to omit a live UTC timestamp.
    if sent_unix_ms == 0 && !(seq == 1 && matches!(env.frame, SyncFrame::Goodbye { .. })) {
        return;
    }
    if validate_frame(&env.frame).is_err() {
        return;
    }
    let sender_id = env.sender_id.trim();
    if sender_id.is_empty() || sender_id.len() > 64 || sender_id == local_device_id {
        return;
    }
    if let Some(ref expected_peer) = room.peer_id
        && sender_id != expected_peer
    {
        return;
    }
    if let Some(ref tgt) = env.target_id
        && tgt != local_device_id
    {
        return;
    }
    if !replay_guard.accept(sender_id, epoch_salt, seq) {
        return;
    }
    env.sender_id = sender_id.to_string();
    env.sender_name = sanitize_device_name(&env.sender_name);
    on_event(RelayEvent::Inbound {
        slot: room.slot,
        peer_id: room.peer_id.clone(),
        envelope: Box::new(env),
    });
}

fn push_mqtt_utf8(out: &mut Vec<u8>, s: &str) {
    let bytes = s.as_bytes();
    let len = bytes.len().min(u16::MAX as usize) as u16;
    out.extend_from_slice(&len.to_be_bytes());
    out.extend_from_slice(&bytes[..usize::from(len)]);
}

fn encode_mqtt_packet(header: u8, body: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(5 + body.len());
    out.push(header);
    let mut rem = body.len();
    loop {
        let mut digit = (rem % 128) as u8;
        rem /= 128;
        if rem > 0 {
            digit |= 0x80;
        }
        out.push(digit);
        if rem == 0 {
            break;
        }
    }
    out.extend_from_slice(body);
    out
}

fn push_mqtt_bin(out: &mut Vec<u8>, bytes: &[u8]) {
    let len = bytes.len().min(u16::MAX as usize) as u16;
    out.extend_from_slice(&len.to_be_bytes());
    out.extend_from_slice(&bytes[..usize::from(len)]);
}

fn encode_mqtt_connect(
    client_id: &str,
    keepalive_secs: u16,
    will: Option<(&str, &[u8])>,
) -> Vec<u8> {
    let extra = will.map_or(0, |(t, p)| 4 + t.len() + p.len());
    let mut body = Vec::with_capacity(14 + client_id.len() + extra);
    push_mqtt_utf8(&mut body, "MQTT");
    body.push(4); // Protocol level 4 (MQTT 3.1.1)
    let flags = if will.is_some() { 0x06 } else { 0x02 }; // Clean Session (+ Will QoS0)
    body.push(flags);
    body.extend_from_slice(&keepalive_secs.to_be_bytes());
    push_mqtt_utf8(&mut body, client_id);
    if let Some((will_topic, will_payload)) = will {
        push_mqtt_utf8(&mut body, will_topic);
        push_mqtt_bin(&mut body, will_payload);
    }
    encode_mqtt_packet(MQTT_CONNECT, &body)
}

fn encode_mqtt_subscribe(packet_id: u16, topics: &[String]) -> Vec<u8> {
    let mut body = Vec::with_capacity(2 + topics.len() * 44);
    body.extend_from_slice(&packet_id.to_be_bytes());
    for topic in topics {
        push_mqtt_utf8(&mut body, topic);
        body.push(0); // QoS 0
    }
    encode_mqtt_packet(MQTT_SUBSCRIBE_FLAGS, &body)
}

fn encode_mqtt_unsubscribe(packet_id: u16, topics: &[String]) -> Vec<u8> {
    let mut body = Vec::with_capacity(2 + topics.len() * 44);
    body.extend_from_slice(&packet_id.to_be_bytes());
    for topic in topics {
        push_mqtt_utf8(&mut body, topic);
    }
    encode_mqtt_packet(MQTT_UNSUBSCRIBE_FLAGS, &body)
}

fn encode_mqtt_publish(topic: &str, payload: &[u8]) -> Vec<u8> {
    let mut body = Vec::with_capacity(2 + topic.len() + payload.len());
    push_mqtt_utf8(&mut body, topic);
    body.extend_from_slice(payload);
    encode_mqtt_packet(MQTT_PUBLISH, &body)
}

#[derive(Debug, PartialEq, Eq)]
enum MqttPopResult {
    Packet(u8, Vec<u8>),
    Incomplete,
    Malformed,
}

fn try_pop_mqtt_packet(buf: &mut Vec<u8>) -> MqttPopResult {
    if buf.len() < 2 {
        return MqttPopResult::Incomplete;
    }
    let pkt_type = buf[0];
    let mut mul = 1usize;
    let mut rem_len = 0usize;
    let mut idx = 1usize;
    loop {
        if idx > 4 {
            buf.clear();
            return MqttPopResult::Malformed;
        }
        if idx >= buf.len() {
            return MqttPopResult::Incomplete;
        }
        let b = buf[idx];
        idx += 1;
        rem_len += usize::from(b & 0x7F) * mul;
        if rem_len > MAX_FRAME_BYTES + 4096 {
            buf.clear();
            return MqttPopResult::Malformed;
        }
        if (b & 0x80) == 0 {
            break;
        }
        let Some(next_mul) = mul.checked_mul(128) else {
            buf.clear();
            return MqttPopResult::Malformed;
        };
        mul = next_mul;
    }
    if buf.len() < idx + rem_len {
        return MqttPopResult::Incomplete;
    }
    let body = buf[idx..idx + rem_len].to_vec();
    buf.drain(..idx + rem_len);
    MqttPopResult::Packet(pkt_type, body)
}

fn parse_mqtt_publish_body(pkt_type: u8, body: &[u8]) -> Option<(String, Vec<u8>)> {
    if body.len() < 2 {
        return None;
    }
    let topic_len = usize::from(u16::from_be_bytes([body[0], body[1]]));
    let qos = (pkt_type >> 1) & 0x03;
    let packet_id_len = if qos > 0 { 2 } else { 0 };
    if body.len() < 2 + topic_len + packet_id_len {
        return None;
    }
    let topic = String::from_utf8(body[2..2 + topic_len].to_vec()).ok()?;
    let payload = body[2 + topic_len + packet_id_len..].to_vec();
    Some((topic, payload))
}

#[cfg(test)]
pub(crate) mod tests {
    use super::*;
    use crate::crypto::derive_spotify_room;
    use std::net::TcpListener;

    /// Spawn a minimal in-process MQTT v3.1.1-over-WebSocket broker verifying topic fan-out.
    pub(crate) fn spawn_mock_mqtt_ws_broker() -> (String, Arc<AtomicBool>, thread::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind mock ws");
        listener.set_nonblocking(true).expect("nonblocking");
        let port = listener.local_addr().expect("addr").port();
        let stop = Arc::new(AtomicBool::new(false));
        let stop_srv = Arc::clone(&stop);

        let handle = thread::spawn(move || {
            struct ClientConn {
                ws: WebSocket<TcpStream>,
                topics: Vec<String>,
            }
            let mut clients: Vec<ClientConn> = Vec::new();
            let mut bufs: Vec<Vec<u8>> = Vec::new();

            while !stop_srv.load(Ordering::Acquire) {
                while let Ok((stream, _)) = listener.accept() {
                    let _ = stream.set_nonblocking(false);
                    let _ = stream.set_read_timeout(Some(Duration::from_secs(2)));
                    #[allow(clippy::result_large_err)]
                    let callback = |req: &tungstenite::handshake::server::Request,
                                    mut resp: tungstenite::handshake::server::Response|
                     -> Result<
                        tungstenite::handshake::server::Response,
                        tungstenite::handshake::server::ErrorResponse,
                    > {
                        if req.headers().get("Sec-WebSocket-Protocol").is_some() {
                            resp.headers_mut()
                                .insert("Sec-WebSocket-Protocol", "mqtt".parse().expect("hdr"));
                        }
                        Ok(resp)
                    };
                    if let Ok(mut ws) = tungstenite::accept_hdr(stream, callback) {
                        let _ = ws.get_mut().set_nonblocking(true);
                        clients.push(ClientConn {
                            ws,
                            topics: Vec::new(),
                        });
                        bufs.push(Vec::new());
                    }
                }

                let mut pending_publishes: Vec<(usize, String, Vec<u8>)> = Vec::new();
                let mut dead = Vec::new();
                let send_pkt = |ws: &mut WebSocket<TcpStream>, pkt: Vec<u8>| {
                    let msg = Message::Binary(pkt.into());
                    if let Err(tungstenite::Error::Io(ref e)) = ws.send(msg.clone())
                        && e.kind() == ErrorKind::WouldBlock
                    {
                        thread::sleep(Duration::from_millis(1));
                        let _ = ws.send(msg);
                    }
                };
                for (i, client) in clients.iter_mut().enumerate() {
                    for _ in 0..64 {
                        match client.ws.read() {
                            Ok(Message::Binary(data)) => {
                                bufs[i].extend_from_slice(&data);
                                while let MqttPopResult::Packet(ptype, body) =
                                    try_pop_mqtt_packet(&mut bufs[i])
                                {
                                    match ptype & 0xF0 {
                                        MQTT_CONNECT => {
                                            send_pkt(&mut client.ws, vec![MQTT_CONNACK, 2, 0, 0]);
                                        }
                                        MQTT_SUBSCRIBE => {
                                            if body.len() >= 4 {
                                                let pid = u16::from_be_bytes([body[0], body[1]]);
                                                let mut pos = 2usize;
                                                let mut acks = Vec::new();
                                                while pos + 2 < body.len() {
                                                    let tlen = usize::from(u16::from_be_bytes([
                                                        body[pos],
                                                        body[pos + 1],
                                                    ]));
                                                    pos += 2;
                                                    if pos + tlen + 1 > body.len() {
                                                        break;
                                                    }
                                                    let topic = String::from_utf8_lossy(
                                                        &body[pos..pos + tlen],
                                                    )
                                                    .into_owned();
                                                    pos += tlen + 1;
                                                    if !client.topics.contains(&topic) {
                                                        client.topics.push(topic);
                                                    }
                                                    acks.push(0u8);
                                                }
                                                let mut suback = Vec::with_capacity(2 + acks.len());
                                                suback.extend_from_slice(&pid.to_be_bytes());
                                                suback.extend_from_slice(&acks);
                                                send_pkt(
                                                    &mut client.ws,
                                                    encode_mqtt_packet(MQTT_SUBACK, &suback),
                                                );
                                            }
                                        }
                                        MQTT_UNSUBSCRIBE => {
                                            if body.len() >= 4 {
                                                let pid = u16::from_be_bytes([body[0], body[1]]);
                                                let mut pos = 2usize;
                                                while pos + 2 <= body.len() {
                                                    let tlen = usize::from(u16::from_be_bytes([
                                                        body[pos],
                                                        body[pos + 1],
                                                    ]));
                                                    pos += 2;
                                                    if pos + tlen > body.len() {
                                                        break;
                                                    }
                                                    let topic = String::from_utf8_lossy(
                                                        &body[pos..pos + tlen],
                                                    );
                                                    client.topics.retain(|t| t != topic.as_ref());
                                                    pos += tlen;
                                                }
                                                send_pkt(
                                                    &mut client.ws,
                                                    encode_mqtt_packet(
                                                        MQTT_UNSUBACK,
                                                        &pid.to_be_bytes(),
                                                    ),
                                                );
                                            }
                                        }
                                        MQTT_PINGREQ => {
                                            send_pkt(&mut client.ws, vec![MQTT_PINGRESP, 0]);
                                        }
                                        MQTT_PUBLISH => {
                                            if let Some((topic, payload)) =
                                                parse_mqtt_publish_body(ptype, &body)
                                            {
                                                pending_publishes.push((i, topic, payload));
                                            }
                                        }
                                        _ => {}
                                    }
                                }
                            }
                            Ok(Message::Close(_)) => {
                                dead.push(i);
                                break;
                            }
                            Ok(_) => {}
                            Err(tungstenite::Error::Io(ref e))
                                if matches!(
                                    e.kind(),
                                    ErrorKind::WouldBlock | ErrorKind::TimedOut
                                ) =>
                            {
                                break;
                            }
                            Err(_) => {
                                dead.push(i);
                                break;
                            }
                        }
                    }
                }

                for (from_idx, topic, payload) in pending_publishes {
                    let pkt = encode_mqtt_publish(&topic, &payload);
                    for (j, client) in clients.iter_mut().enumerate() {
                        if j != from_idx && client.topics.iter().any(|t| t == &topic) {
                            send_pkt(&mut client.ws, pkt.clone());
                        }
                    }
                }

                for idx in dead.into_iter().rev() {
                    clients.remove(idx);
                    bufs.remove(idx);
                }
                thread::sleep(Duration::from_millis(10));
            }
        });

        (format!("ws://127.0.0.1:{port}/mqtt"), stop, handle)
    }

    #[test]
    fn relay_client_exchanges_e2ee_envelopes_across_websocket_broker() {
        let (broker_url, stop, broker_handle) = spawn_mock_mqtt_ws_broker();
        let room = derive_spotify_room("RaflyCrossNet").expect("room");
        let topic = derive_relay_topic(&room.key);

        let rx_events_b: Arc<Mutex<Vec<RelayEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let rx_clone_b = Arc::clone(&rx_events_b);

        let client_a = RelayClient::start(
            "pc_01".to_string(),
            Some(vec![broker_url.clone()]),
            Arc::new(|_| {}),
        );
        let client_b = RelayClient::start(
            "phone_01".to_string(),
            Some(vec![broker_url]),
            Arc::new(move |ev| {
                rx_clone_b.lock().expect("lock").push(ev);
            }),
        );

        client_a.update_rooms(vec![RelayRoomSpec::from_key(
            MatchedRoomSlot::Spotify,
            room.room_key(),
        )]);
        client_b.update_rooms(vec![RelayRoomSpec::from_key(
            MatchedRoomSlot::Spotify,
            room.room_key(),
        )]);

        let mut both_connected = false;
        for _ in 0..80 {
            if client_a.is_connected() && client_b.is_connected() {
                both_connected = true;
                break;
            }
            thread::sleep(Duration::from_millis(25));
        }
        assert!(
            both_connected,
            "both relay clients must connect to WS broker"
        );
        thread::sleep(Duration::from_millis(250));

        client_a.publish_envelope(
            &topic,
            room.room_key(),
            RelayEnvelope {
                sender_id: "pc_01".to_string(),
                sender_name: "Desktop-PC".to_string(),
                sender_kind: DeviceKind::Desktop,
                target_id: None,
                frame: SyncFrame::Hello {
                    device_id: "pc_01".to_string(),
                    device_name: "Desktop-PC".to_string(),
                    device_kind: DeviceKind::Desktop,
                },
            },
        );

        let mut received = false;
        for _ in 0..80 {
            let guard = rx_events_b.lock().expect("lock");
            if guard.iter().any(|ev| {
                matches!(
                    ev,
                    RelayEvent::Inbound {
                        slot: MatchedRoomSlot::Spotify,
                        peer_id: None,
                        envelope,
                    } if envelope.sender_id == "pc_01"
                )
            }) {
                received = true;
                break;
            }
            drop(guard);
            thread::sleep(Duration::from_millis(25));
        }
        assert!(
            received,
            "client_b must decrypt inbound E2EE envelope from client_a"
        );

        client_a.shutdown();
        client_b.shutdown();
        stop.store(true, Ordering::Release);
        let _ = broker_handle.join();
    }

    #[test]
    fn parse_broker_url_enforces_tls_outside_loopback() {
        assert!(parse_broker_url("wss://broker.emqx.io:8084/mqtt").is_some());
        assert!(parse_broker_url("ws://127.0.0.1:9000/mqtt").is_some());
        assert!(parse_broker_url("ws://localhost:9000/mqtt").is_some());
        assert!(parse_broker_url("ws://[::1]:9000/mqtt").is_some());
        assert!(parse_broker_url("ws://broker.emqx.io:8083/mqtt").is_none());
        assert!(parse_broker_url("ws://192.168.1.50:8080/mqtt").is_none());
    }

    #[test]
    fn try_pop_mqtt_packet_clears_buffer_on_malformed_varint_and_parses_qos1() {
        let mut malformed = vec![MQTT_PUBLISH, 0x80, 0x80, 0x80, 0x80, 0x01];
        assert_eq!(
            try_pop_mqtt_packet(&mut malformed),
            MqttPopResult::Malformed
        );
        assert!(malformed.is_empty());

        let mut incomplete = vec![MQTT_PUBLISH, 0x80];
        assert_eq!(
            try_pop_mqtt_packet(&mut incomplete),
            MqttPopResult::Incomplete
        );
        assert_eq!(incomplete.len(), 2);

        // QoS 1 PUBLISH includes a 2-byte Packet Identifier between topic and payload.
        let mut body = Vec::new();
        push_mqtt_utf8(&mut body, "ferric/v1/abc");
        body.extend_from_slice(&42u16.to_be_bytes());
        body.extend_from_slice(b"cipher");
        let (topic, payload) =
            parse_mqtt_publish_body(MQTT_PUBLISH | 0x02, &body).expect("qos1 publish");
        assert_eq!(topic, "ferric/v1/abc");
        assert_eq!(payload, b"cipher");
    }

    #[test]
    fn handle_inbound_publish_rejects_invalid_frames_and_stale_replays() {
        let room = derive_spotify_room("RaflyValidate").expect("room");
        let spec = RelayRoomSpec::from_key(MatchedRoomSlot::Spotify, room.room_key());
        let rooms = vec![spec.clone()];
        let events: Arc<Mutex<Vec<RelayEvent>>> = Arc::new(Mutex::new(Vec::new()));
        let ev_cb: Arc<dyn Fn(RelayEvent) + Send + Sync> = {
            let events = Arc::clone(&events);
            Arc::new(move |ev| events.lock().expect("lock").push(ev))
        };
        let mut replay = ReplayGuard::new();
        let salt = [0x33u8; 16];

        // 1. Out-of-range NaN volume must be rejected by validate_frame().
        let bad_vol_env = RelayEnvelope {
            sender_id: "peer_a".to_string(),
            sender_name: "Peer A".to_string(),
            sender_kind: DeviceKind::Phone,
            target_id: None,
            frame: SyncFrame::Command {
                cmd_id: 1,
                action: crate::RemoteAction::SetVolume {
                    target_device: "local".to_string(),
                    volume_norm: f32::NAN,
                },
            },
        };
        let bad_plain = postcard::to_stdvec(&bad_vol_env).expect("enc");
        let bad_pkt =
            seal_relay_packet(room.room_key().as_bytes(), &salt, 1, &bad_plain).expect("seal");
        handle_inbound_publish("local", &rooms, &mut replay, &spec.topic, &bad_pkt, &ev_cb);
        assert!(events.lock().expect("lock").is_empty());

        // 2. Zero-timestamp Command (spoofing LWT sentinel) must be rejected.
        let spoof_cmd_env = RelayEnvelope {
            sender_id: "peer_a".to_string(),
            sender_name: "Peer A".to_string(),
            sender_kind: DeviceKind::Phone,
            target_id: None,
            frame: SyncFrame::Command {
                cmd_id: 2,
                action: crate::RemoteAction::Pause,
            },
        };
        let spoof_plain = postcard::to_stdvec(&spoof_cmd_env).expect("enc");
        let spoof_pkt = seal_relay_packet_at(room.room_key().as_bytes(), &salt, 1, 0, &spoof_plain)
            .expect("seal");
        handle_inbound_publish(
            "local",
            &rooms,
            &mut replay,
            &spec.topic,
            &spoof_pkt,
            &ev_cb,
        );
        assert!(events.lock().expect("lock").is_empty());

        // 3. Stale timestamp (> 2 minutes old) must be rejected.
        let stale_ts = relay_unix_now_ms().saturating_sub(MAX_RELAY_CLOCK_SKEW_MS + 60_000);
        let stale_pkt =
            seal_relay_packet_at(room.room_key().as_bytes(), &salt, 2, stale_ts, &spoof_plain)
                .expect("seal");
        handle_inbound_publish(
            "local",
            &rooms,
            &mut replay,
            &spec.topic,
            &stale_pkt,
            &ev_cb,
        );
        assert!(events.lock().expect("lock").is_empty());

        // 4. Legitimate LWT Goodbye (seq == 1, sent_unix_ms == 0) is accepted once and blocked on replay.
        let lwt_env = RelayEnvelope {
            sender_id: "peer_a".to_string(),
            sender_name: "Peer A".to_string(),
            sender_kind: DeviceKind::Phone,
            target_id: None,
            frame: SyncFrame::Goodbye {
                device_id: "peer_a".to_string(),
            },
        };
        let lwt_plain = postcard::to_stdvec(&lwt_env).expect("enc");
        let lwt_pkt = seal_relay_packet_at(room.room_key().as_bytes(), &salt, 1, 0, &lwt_plain)
            .expect("seal");
        handle_inbound_publish("local", &rooms, &mut replay, &spec.topic, &lwt_pkt, &ev_cb);
        assert_eq!(events.lock().expect("lock").len(), 1);
        handle_inbound_publish("local", &rooms, &mut replay, &spec.topic, &lwt_pkt, &ev_cb);
        assert_eq!(events.lock().expect("lock").len(), 1);
    }

    #[test]
    fn relay_client_set_foreground_wakes_reconnect_backoff() {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind probe");
        listener.set_nonblocking(true).expect("nonblocking");
        let port = listener.local_addr().expect("local addr").port();
        let url = format!("ws://127.0.0.1:{port}/mqtt");

        let dial_attempts = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let stop = Arc::new(AtomicBool::new(false));
        let dial_srv = Arc::clone(&dial_attempts);
        let stop_srv = Arc::clone(&stop);
        let srv = thread::spawn(move || {
            while !stop_srv.load(Ordering::Acquire) {
                match listener.accept() {
                    Ok((stream, _)) => {
                        dial_srv.fetch_add(1, Ordering::Relaxed);
                        drop(stream);
                    }
                    Err(err) if err.kind() == ErrorKind::WouldBlock => {
                        thread::sleep(Duration::from_millis(5));
                    }
                    Err(_) => break,
                }
            }
        });

        let room = derive_spotify_room("RaflyBackoffWake").expect("room");
        let client = RelayClient::start("wake_dev".to_string(), Some(vec![url]), Arc::new(|_| {}));
        client.update_rooms(vec![RelayRoomSpec::from_key(
            MatchedRoomSlot::Spotify,
            room.room_key(),
        )]);

        let mut entered_backoff = false;
        for _ in 0..40 {
            if dial_attempts.load(Ordering::Relaxed) >= 1 {
                entered_backoff = true;
                break;
            }
            thread::sleep(Duration::from_millis(15));
        }
        assert!(entered_backoff, "initial failed dial should enter backoff");

        let before = dial_attempts.load(Ordering::Relaxed);
        thread::sleep(Duration::from_millis(100));
        assert_eq!(
            dial_attempts.load(Ordering::Relaxed),
            before,
            "client should still be sleeping inside 2s backoff before wake"
        );

        client.set_foreground(true);
        let mut woke_early = false;
        for _ in 0..30 {
            if dial_attempts.load(Ordering::Relaxed) > before {
                woke_early = true;
                break;
            }
            thread::sleep(Duration::from_millis(15));
        }
        stop.store(true, Ordering::Release);
        drop(client);
        let _ = srv.join();
        assert!(
            woke_early,
            "SetForeground(true) must wake backoff immediately instead of waiting 2s"
        );
    }
}
