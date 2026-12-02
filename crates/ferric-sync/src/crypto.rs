//! Pure-Rust HMAC-SHA256, HKDF-SHA256, dual-provider account room identity, and ChaCha20-Poly1305
//! AEAD framing with monotonic directional nonces for Zero-Pairing Ferric Connect.

use crate::{MAX_FRAME_BYTES, SyncError, SyncResult};
use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};
use ferric_core::secrets::zeroize_bytes;
use ring::agreement;
use ring::rand::SystemRandom;
use sha2::{Digest, Sha256};

use std::time::{SystemTime, UNIX_EPOCH};

const ACCOUNT_ROOM_SALT_V2: &[u8] = b"Ferric.Connect.AccountRoom.v2";
const ACCOUNT_ROOM_SECRET_SALT_V2: &[u8] = b"Ferric.Connect.AccountRoom.Secret.v2";
const ACCOUNT_KDF_ROUNDS: usize = 4_096;
const QR_ROOM_SALT: &[u8] = b"Ferric.Connect.QrRoom.v1";
const SESSION_KEY_INFO: &[u8] = b"session-key";
const ROOM_TAG_LABEL: &[u8] = b"ferric-room-tag-v1";
const RELAY_TOPIC_LABEL: &[u8] = b"ferric-relay-topic-v1";
const RELAY_MSG_INFO: &[u8] = b"ferric-relay-msg-v2";
const RELAY_FRAME_MAGIC: &[u8; 4] = b"FCR2";
const RELAY_HEADER_LEN: usize = 4 + 16 + 8 + 8;
pub const MAX_RELAY_CLOCK_SKEW_MS: u64 = 120_000;
const HANDSHAKE_DOMAIN: &[u8] = b"ferric-connect-hs-v1";
const PAIR_SALT_DOMAIN: &[u8] = b"ferric-pair-salt-v1";
const PAIR_KEY_INFO: &[u8] = b"ferric-connect-pair-v1";
const PAIR_CONFIRM_DOMAIN: &[u8] = b"ferric-pair-confirm-v1";
const PAIR_SAS_LABEL: &[u8] = b"ferric-pair-sas-v1";
const DIR_INIT_TO_RESP: u8 = 0x01;
const DIR_RESP_TO_INIT: u8 = 0x02;
const POLY1305_TAG_LEN: usize = 16;

/// Constant-time equality comparison for fixed-length MACs and tags.
#[must_use]
pub fn ct_eq(a: &[u8], b: &[u8]) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in a.iter().zip(b.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

/// RFC 2104 HMAC-SHA256.
#[must_use]
pub fn hmac_sha256(key: &[u8], data: &[u8]) -> [u8; 32] {
    const BLOCK_SIZE: usize = 64;
    let mut k_block = [0u8; BLOCK_SIZE];
    if key.len() > BLOCK_SIZE {
        let hashed = Sha256::digest(key);
        k_block[..32].copy_from_slice(&hashed);
    } else {
        k_block[..key.len()].copy_from_slice(key);
    }

    let mut ipad = [0x36u8; BLOCK_SIZE];
    let mut opad = [0x5cu8; BLOCK_SIZE];
    for i in 0..BLOCK_SIZE {
        ipad[i] ^= k_block[i];
        opad[i] ^= k_block[i];
    }

    let mut inner = Sha256::new();
    inner.update(ipad);
    inner.update(data);
    let inner_digest = inner.finalize();

    let mut outer = Sha256::new();
    outer.update(opad);
    outer.update(inner_digest);
    let out = outer.finalize();

    zeroize_bytes(&mut k_block);
    zeroize_bytes(&mut ipad);
    zeroize_bytes(&mut opad);

    let mut mac = [0u8; 32];
    mac.copy_from_slice(&out);
    mac
}

/// RFC 5869 HKDF-Extract(salt, IKM) -> PRK.
#[must_use]
pub fn hkdf_extract(salt: &[u8], ikm: &[u8]) -> [u8; 32] {
    if salt.is_empty() {
        hmac_sha256(&[0u8; 32], ikm)
    } else {
        hmac_sha256(salt, ikm)
    }
}

/// RFC 5869 HKDF-Expand(PRK, info, 32).
#[must_use]
pub fn hkdf_expand_32(prk: &[u8; 32], info: &[u8]) -> [u8; 32] {
    let mut input = Vec::with_capacity(info.len() + 1);
    input.extend_from_slice(info);
    input.push(1u8);
    hmac_sha256(prk, &input)
}

/// Single-shot RFC 5869 HKDF-SHA256 deriving a 32-byte key.
#[must_use]
pub fn hkdf_sha256_32(ikm: &[u8], salt: &[u8], info: &[u8]) -> [u8; 32] {
    let mut prk = hkdf_extract(salt, ikm);
    let okm = hkdf_expand_32(&prk, info);
    zeroize_bytes(&mut prk);
    okm
}

/// Zeroize-on-drop wrapper for a 32-byte room key passed across handshake threads.
#[derive(Clone, PartialEq, Eq)]
pub struct RoomKey([u8; 32]);

impl RoomKey {
    #[must_use]
    pub fn from_bytes(src: &[u8; 32]) -> Self {
        let mut out = [0u8; 32];
        out.copy_from_slice(src);
        Self(out)
    }

    #[must_use]
    pub fn as_bytes(&self) -> &[u8; 32] {
        &self.0
    }
}

impl std::fmt::Debug for RoomKey {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str("RoomKey([REDACTED])")
    }
}

impl Drop for RoomKey {
    fn drop(&mut self) {
        zeroize_bytes(&mut self.0);
    }
}

/// Deterministic 32-byte room key + 16-byte opaque LAN discovery tag (zero PII on the wire).
#[derive(Clone, PartialEq, Eq)]
pub struct RoomIdentity {
    pub key: [u8; 32],
    pub tag: [u8; 16],
}

impl RoomIdentity {
    #[must_use]
    pub fn room_key(&self) -> RoomKey {
        RoomKey::from_bytes(&self.key)
    }
}

impl std::fmt::Debug for RoomIdentity {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("RoomIdentity")
            .field("key", &"[REDACTED]")
            .field("tag_hex", &hex_encode(&self.tag))
            .finish()
    }
}

impl Drop for RoomIdentity {
    fn drop(&mut self) {
        zeroize_bytes(&mut self.key);
    }
}

fn derive_identity(ikm: &[u8], salt: &[u8]) -> RoomIdentity {
    let key = hkdf_sha256_32(ikm, salt, SESSION_KEY_INFO);
    let full_tag = hmac_sha256(&key, ROOM_TAG_LABEL);
    let mut tag = [0u8; 16];
    tag.copy_from_slice(&full_tag[..16]);
    RoomIdentity { key, tag }
}

fn derive_stretched_identity(ikm: &[u8], salt: &[u8], rounds: usize) -> RoomIdentity {
    let mut prk = hkdf_extract(salt, ikm);
    let mut acc = hmac_sha256(&prk, SESSION_KEY_INFO);
    let mut u = acc;
    for _ in 1..rounds {
        u = hmac_sha256(&prk, &u);
        for (a, b) in acc.iter_mut().zip(u.iter()) {
            *a ^= *b;
        }
    }
    let key = hkdf_expand_32(&acc, SESSION_KEY_INFO);
    zeroize_bytes(&mut prk);
    zeroize_bytes(&mut acc);
    zeroize_bytes(&mut u);
    let full_tag = hmac_sha256(&key, ROOM_TAG_LABEL);
    let mut tag = [0u8; 16];
    tag.copy_from_slice(&full_tag[..16]);
    RoomIdentity { key, tag }
}

/// Derive the Spotify account room key + 16-byte public discovery tag (auto-connect compatible).
#[must_use]
pub fn derive_spotify_room(spotify_user_id: &str) -> Option<RoomIdentity> {
    derive_spotify_room_with_secret(spotify_user_id, "")
}

/// Derive the Spotify account room key + tag, optionally bound to a shared private `room_secret`.
#[must_use]
pub fn derive_spotify_room_with_secret(
    spotify_user_id: &str,
    room_secret: &str,
) -> Option<RoomIdentity> {
    let norm = spotify_user_id.trim().to_ascii_lowercase();
    if norm.is_empty() {
        return None;
    }
    let secret = room_secret.trim();
    let (mut ikm, salt) = if secret.is_empty() {
        (format!("spotify:{norm}"), ACCOUNT_ROOM_SALT_V2)
    } else {
        (
            format!("spotify:{norm}|secret:{secret}"),
            ACCOUNT_ROOM_SECRET_SALT_V2,
        )
    };
    let id = derive_stretched_identity(ikm.as_bytes(), salt, ACCOUNT_KDF_ROUNDS);
    ferric_core::secrets::zeroize_string(&mut ikm);
    Some(id)
}

/// Derive the YouTube Music account room key + 16-byte public discovery tag (auto-connect compatible).
#[must_use]
pub fn derive_ytm_room(youtube_account_id: &str) -> Option<RoomIdentity> {
    derive_ytm_room_with_secret(youtube_account_id, "")
}

/// Derive the YouTube Music account room key + tag, optionally bound to a shared private `room_secret`.
#[must_use]
pub fn derive_ytm_room_with_secret(
    youtube_account_id: &str,
    room_secret: &str,
) -> Option<RoomIdentity> {
    let norm = youtube_account_id.trim().to_ascii_lowercase();
    if norm.is_empty() {
        return None;
    }
    let secret = room_secret.trim();
    let (mut ikm, salt) = if secret.is_empty() {
        (format!("ytm:{norm}"), ACCOUNT_ROOM_SALT_V2)
    } else {
        (
            format!("ytm:{norm}|secret:{secret}"),
            ACCOUNT_ROOM_SECRET_SALT_V2,
        )
    };
    let id = derive_stretched_identity(ikm.as_bytes(), salt, ACCOUNT_KDF_ROUNDS);
    ferric_core::secrets::zeroize_string(&mut ikm);
    Some(id)
}

/// Derive a Guest Mode room key + tag from a QR pairing token (`ferric://pair?tok=...`).
#[must_use]
pub fn derive_qr_room(token_hex: &str) -> Option<RoomIdentity> {
    let norm = token_hex.trim().to_ascii_lowercase();
    if norm.len() < 16 || !norm.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let mut ikm = format!("qr:{norm}");
    let id = derive_identity(ikm.as_bytes(), QR_ROOM_SALT);
    ferric_core::secrets::zeroize_string(&mut ikm);
    Some(id)
}

/// Local device's active room keys (up to two account providers plus optional Guest QR room).
#[derive(Debug, Clone, Default)]
pub struct LocalRoomKeys {
    pub spotify: Option<RoomIdentity>,
    pub ytm: Option<RoomIdentity>,
    pub guest: Option<RoomIdentity>,
}

/// Selector indicating which room key matched during LAN discovery / handshake.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum MatchedRoomSlot {
    Spotify = 0,
    YouTubeMusic = 1,
    GuestQr = 2,
    TrustedPair = 3,
}

impl MatchedRoomSlot {
    #[must_use]
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::Spotify),
            1 => Some(Self::YouTubeMusic),
            2 => Some(Self::GuestQr),
            3 => Some(Self::TrustedPair),
            _ => None,
        }
    }
}

impl LocalRoomKeys {
    #[must_use]
    pub fn from_accounts(spotify_user_id: &str, youtube_account_id: &str) -> Self {
        Self {
            spotify: derive_spotify_room(spotify_user_id),
            ytm: derive_ytm_room(youtube_account_id),
            guest: None,
        }
    }

    #[must_use]
    pub fn has_any_room(&self) -> bool {
        self.spotify.is_some() || self.ytm.is_some() || self.guest.is_some()
    }

    /// Up to 2 opaque 16-byte discovery tags advertised in `FRC2` UDP beacons and mDNS TXT records.
    /// Slot 0 carries Spotify (or Guest QR if Spotify is absent); Slot 1 carries YouTube Music (or
    /// Guest QR when Spotify is present and YTM is absent so simultaneous Guest QR pairing remains discoverable).
    #[must_use]
    pub fn advertised_tags(&self) -> [Option<[u8; 16]>; 2] {
        let slot0 = self.spotify.as_ref().or(self.guest.as_ref()).map(|r| r.tag);
        let slot1 = self
            .ytm
            .as_ref()
            .or(if self.spotify.is_some() {
                self.guest.as_ref()
            } else {
                None
            })
            .map(|r| r.tag);
        [slot0, slot1]
    }

    /// Deterministically pick the highest-priority shared room key with a remote peer's advertised tags:
    /// Spotify > YouTube Music > Guest QR.
    #[must_use]
    pub fn match_remote_tags(
        &self,
        remote: &[Option<[u8; 16]>; 2],
    ) -> Option<(MatchedRoomSlot, [u8; 32])> {
        if let Some(sp) = &self.spotify
            && remote.iter().flatten().any(|tag| ct_eq(tag, &sp.tag))
        {
            return Some((MatchedRoomSlot::Spotify, sp.key));
        }
        if let Some(yt) = &self.ytm
            && remote.iter().flatten().any(|tag| ct_eq(tag, &yt.tag))
        {
            return Some((MatchedRoomSlot::YouTubeMusic, yt.key));
        }
        if let Some(guest) = &self.guest
            && remote.iter().flatten().any(|tag| ct_eq(tag, &guest.tag))
        {
            return Some((MatchedRoomSlot::GuestQr, guest.key));
        }
        None
    }

    #[must_use]
    pub fn key_for_slot(&self, slot: MatchedRoomSlot) -> Option<[u8; 32]> {
        match slot {
            MatchedRoomSlot::Spotify => self.spotify.as_ref().map(|r| r.key),
            MatchedRoomSlot::YouTubeMusic => self.ytm.as_ref().map(|r| r.key),
            MatchedRoomSlot::GuestQr => self.guest.as_ref().map(|r| r.key),
            MatchedRoomSlot::TrustedPair => None,
        }
    }

    /// Match remote discovery tags using a Drop-zeroizing [`RoomKey`] and return the matched tag.
    #[must_use]
    pub fn match_remote_tags_zeroizing(
        &self,
        remote: &[Option<[u8; 16]>; 2],
    ) -> Option<(MatchedRoomSlot, [u8; 16], RoomKey)> {
        if let Some(sp) = &self.spotify
            && remote.iter().flatten().any(|tag| ct_eq(tag, &sp.tag))
        {
            return Some((MatchedRoomSlot::Spotify, sp.tag, sp.room_key()));
        }
        if let Some(yt) = &self.ytm
            && remote.iter().flatten().any(|tag| ct_eq(tag, &yt.tag))
        {
            return Some((MatchedRoomSlot::YouTubeMusic, yt.tag, yt.room_key()));
        }
        if let Some(guest) = &self.guest
            && remote.iter().flatten().any(|tag| ct_eq(tag, &guest.tag))
        {
            return Some((MatchedRoomSlot::GuestQr, guest.tag, guest.room_key()));
        }
        None
    }

    /// Return the Drop-zeroizing [`RoomKey`] and discovery tag for a specific room slot.
    #[must_use]
    pub fn key_and_tag_for_slot(&self, slot: MatchedRoomSlot) -> Option<(RoomKey, [u8; 16])> {
        match slot {
            MatchedRoomSlot::Spotify => self.spotify.as_ref().map(|r| (r.room_key(), r.tag)),
            MatchedRoomSlot::YouTubeMusic => self.ytm.as_ref().map(|r| (r.room_key(), r.tag)),
            MatchedRoomSlot::GuestQr => self.guest.as_ref().map(|r| (r.room_key(), r.tag)),
            MatchedRoomSlot::TrustedPair => None,
        }
    }

    /// Check in constant time whether `(slot, tag)` still matches an active local room key.
    #[must_use]
    pub fn matches_slot_tag(&self, slot: MatchedRoomSlot, tag: &[u8; 16]) -> bool {
        let current = match slot {
            MatchedRoomSlot::Spotify => self.spotify.as_ref(),
            MatchedRoomSlot::YouTubeMusic => self.ytm.as_ref(),
            MatchedRoomSlot::GuestQr => self.guest.as_ref(),
            MatchedRoomSlot::TrustedPair => None,
        };
        current.is_some_and(|r| ct_eq(&r.tag, tag))
    }
}

#[must_use]
pub fn hex_encode(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(char::from(HEX[usize::from(b >> 4)]));
        out.push(char::from(HEX[usize::from(b & 0x0F)]));
    }
    out
}

#[must_use]
pub fn decode_tag16_hex(s: &str) -> Option<[u8; 16]> {
    let clean = s.trim();
    if clean.len() != 32 {
        return None;
    }
    let bytes = clean.as_bytes();
    let mut out = [0u8; 16];
    for i in 0..16 {
        let hi = (bytes[i * 2] as char).to_digit(16)?;
        let lo = (bytes[i * 2 + 1] as char).to_digit(16)?;
        out[i] = ((hi << 4) | lo) as u8;
    }
    Some(out)
}

#[must_use]
pub fn hex_decode_32(s: &str) -> Option<[u8; 32]> {
    let clean = s.trim();
    if clean.len() != 64 {
        return None;
    }
    let bytes = clean.as_bytes();
    let mut out = [0u8; 32];
    for i in 0..32 {
        let hi = (bytes[i * 2] as char).to_digit(16)?;
        let lo = (bytes[i * 2 + 1] as char).to_digit(16)?;
        out[i] = ((hi << 4) | lo) as u8;
    }
    Some(out)
}

/// Ephemeral X25519 keypair used during 1-click TOFU device approval to derive an exclusive
/// per-device 256-bit AEAD key (`K_pair`) that cannot be derived from public account IDs.
pub struct EphemeralPairKey {
    priv_key: Option<agreement::EphemeralPrivateKey>,
    pub_bytes: [u8; 32],
}

impl std::fmt::Debug for EphemeralPairKey {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("EphemeralPairKey")
            .field("has_priv", &self.priv_key.is_some())
            .field("pub_prefix", &hex_encode(&self.pub_bytes[..4]))
            .finish()
    }
}

impl EphemeralPairKey {
    pub fn generate() -> SyncResult<Self> {
        let rng = SystemRandom::new();
        let priv_key = agreement::EphemeralPrivateKey::generate(&agreement::X25519, &rng)
            .map_err(|_| SyncError::Crypto("x25519 keygen failed"))?;
        let pub_raw = priv_key
            .compute_public_key()
            .map_err(|_| SyncError::Crypto("x25519 pubkey failed"))?;
        let mut pub_bytes = [0u8; 32];
        if pub_raw.as_ref().len() != 32 {
            return Err(SyncError::Crypto("unexpected x25519 pubkey length"));
        }
        pub_bytes.copy_from_slice(pub_raw.as_ref());
        Ok(Self {
            priv_key: Some(priv_key),
            pub_bytes,
        })
    }

    #[must_use]
    pub fn public_bytes(&self) -> [u8; 32] {
        self.pub_bytes
    }

    /// Consume the ephemeral private key to agree on a canonical 32-byte per-pair [`RoomKey`]
    /// bound to both device IDs and both X25519 public keys.
    pub fn agree_pair_key(
        mut self,
        local_id: &str,
        peer_id: &str,
        peer_pubkey: &[u8; 32],
    ) -> SyncResult<RoomKey> {
        if *peer_pubkey == [0u8; 32] {
            return Err(SyncError::AuthFailed);
        }
        let priv_key = self
            .priv_key
            .take()
            .ok_or(SyncError::Crypto("ephemeral key already consumed"))?;
        let local_pk = self.pub_bytes;
        let peer_pk_obj = agreement::UnparsedPublicKey::new(&agreement::X25519, peer_pubkey);
        agreement::agree_ephemeral(priv_key, &peer_pk_obj, |shared| {
            let mut key =
                derive_pair_key_from_shared(shared, local_id, peer_id, &local_pk, peer_pubkey);
            let out = RoomKey::from_bytes(&key);
            zeroize_bytes(&mut key);
            out
        })
        .map_err(|_| SyncError::AuthFailed)
    }
}

/// Derive a canonical 32-byte symmetric pair key from X25519 shared secret + sorted device transcript.
#[must_use]
pub fn derive_pair_key_from_shared(
    shared_secret: &[u8],
    id_a: &str,
    id_b: &str,
    pk_a: &[u8; 32],
    pk_b: &[u8; 32],
) -> [u8; 32] {
    let ((lo_id, lo_pk), (hi_id, hi_pk)) = if (id_a, pk_a) <= (id_b, pk_b) {
        ((id_a, pk_a), (id_b, pk_b))
    } else {
        ((id_b, pk_b), (id_a, pk_a))
    };
    let mut salt_hasher = Sha256::new();
    salt_hasher.update(PAIR_SALT_DOMAIN);
    salt_hasher.update(b"|");
    salt_hasher.update(lo_id.as_bytes());
    salt_hasher.update(b"|");
    salt_hasher.update(hi_id.as_bytes());
    salt_hasher.update(b"|");
    salt_hasher.update(lo_pk);
    salt_hasher.update(hi_pk);
    let salt: [u8; 32] = salt_hasher.finalize().into();
    hkdf_sha256_32(shared_secret, &salt, PAIR_KEY_INFO)
}

/// Directional confirmation MAC proving possession of `pair_key` bound to both device IDs and pubkeys.
#[must_use]
pub fn compute_pair_confirm_mac(
    pair_key: &[u8; 32],
    sender_id: &str,
    receiver_id: &str,
    sender_pk: &[u8; 32],
    receiver_pk: &[u8; 32],
) -> [u8; 32] {
    let mut msg = Vec::with_capacity(
        PAIR_CONFIRM_DOMAIN.len() + sender_id.len() + receiver_id.len() + 32 + 32 + 4,
    );
    msg.extend_from_slice(PAIR_CONFIRM_DOMAIN);
    msg.push(b'|');
    msg.extend_from_slice(sender_id.as_bytes());
    msg.push(b'|');
    msg.extend_from_slice(receiver_id.as_bytes());
    msg.push(b'|');
    msg.extend_from_slice(sender_pk);
    msg.extend_from_slice(receiver_pk);
    hmac_sha256(pair_key, &msg)
}

/// Derive a short 4-digit visual verification fingerprint (e.g. `4829`) from a trusted `pair_key`.
#[must_use]
pub fn pair_key_fingerprint(pair_key: &[u8; 32]) -> String {
    let mac = hmac_sha256(pair_key, PAIR_SAS_LABEL);
    let num = u32::from_be_bytes([mac[0], mac[1], mac[2], mac[3]]) % 10_000;
    format!("{num:04}")
}

/// Encode up to 2 opaque room tags as comma-separated lowercase hex for mDNS/NSD TXT records.
#[must_use]
pub fn encode_room_tags_hex(tags: &[Option<[u8; 16]>; 2]) -> String {
    let t0 = tags[0].map(|t| hex_encode(&t)).unwrap_or_default();
    let t1 = tags[1].map(|t| hex_encode(&t)).unwrap_or_default();
    format!("{t0},{t1}")
}

/// Decode comma-separated hex room tags from an mDNS/NSD TXT record.
#[must_use]
pub fn decode_room_tags_hex(raw: &str) -> [Option<[u8; 16]>; 2] {
    let mut parts = raw.split(',');
    let t0 = parts.next().and_then(decode_tag16_hex);
    let t1 = parts.next().and_then(decode_tag16_hex);
    [t0, t1]
}

/// Compute mutual handshake authentication MAC over both CSPRNG nonces and device IDs.
#[must_use]
pub fn compute_handshake_mac(
    room_key: &[u8; 32],
    nonce_first: &[u8; 16],
    nonce_second: &[u8; 16],
    device_first: &str,
    device_second: &str,
) -> [u8; 32] {
    let mut msg = Vec::with_capacity(
        HANDSHAKE_DOMAIN.len() + 32 + device_first.len() + device_second.len() + 2,
    );
    msg.extend_from_slice(HANDSHAKE_DOMAIN);
    msg.extend_from_slice(nonce_first);
    msg.extend_from_slice(nonce_second);
    msg.extend_from_slice(device_first.as_bytes());
    msg.push(0u8);
    msg.extend_from_slice(device_second.as_bytes());
    hmac_sha256(room_key, &msg)
}

/// Stateful per-connection ChaCha20-Poly1305 AEAD framing channel with directional keys and
/// strict monotonic `u64` nonces preventing replay or cross-direction reflection.
pub struct AeadChannel {
    tx_cipher: ChaCha20Poly1305,
    rx_cipher: ChaCha20Poly1305,
    tx_dir: u8,
    rx_dir: u8,
    tx_seq: u64,
    rx_seq: u64,
}

impl std::fmt::Debug for AeadChannel {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AeadChannel")
            .field("tx_dir", &self.tx_dir)
            .field("rx_dir", &self.rx_dir)
            .field("tx_seq", &self.tx_seq)
            .field("rx_seq", &self.rx_seq)
            .finish()
    }
}

/// Transmit half of an established [`AeadChannel`] (owns monotonic `tx_seq`).
pub struct AeadSender {
    cipher: ChaCha20Poly1305,
    dir: u8,
    seq: u64,
}

impl std::fmt::Debug for AeadSender {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AeadSender")
            .field("dir", &self.dir)
            .field("seq", &self.seq)
            .finish()
    }
}

impl AeadSender {
    pub fn seal(&mut self, plaintext: &[u8]) -> SyncResult<Vec<u8>> {
        if plaintext.len() > MAX_FRAME_BYTES {
            return Err(SyncError::FrameTooLarge(plaintext.len()));
        }
        let seq = self.seq;
        self.seq = self
            .seq
            .checked_add(1)
            .ok_or(SyncError::Crypto("tx nonce exhausted"))?;
        let (nonce_bytes, aad) = AeadChannel::build_nonce(self.dir, seq);
        self.cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: plaintext,
                    aad: &aad,
                },
            )
            .map_err(|_| SyncError::Crypto("aead seal failed"))
    }
}

/// Receive half of an established [`AeadChannel`] (owns monotonic `rx_seq`).
pub struct AeadReceiver {
    cipher: ChaCha20Poly1305,
    dir: u8,
    seq: u64,
}

impl std::fmt::Debug for AeadReceiver {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AeadReceiver")
            .field("dir", &self.dir)
            .field("seq", &self.seq)
            .finish()
    }
}

impl AeadReceiver {
    pub fn open(&mut self, ciphertext: &[u8]) -> SyncResult<Vec<u8>> {
        if ciphertext.len() < POLY1305_TAG_LEN {
            return Err(SyncError::TruncatedFrame);
        }
        if ciphertext.len() > MAX_FRAME_BYTES + POLY1305_TAG_LEN {
            return Err(SyncError::FrameTooLarge(ciphertext.len()));
        }
        let seq = self.seq;
        let (nonce_bytes, aad) = AeadChannel::build_nonce(self.dir, seq);
        let pt = self
            .cipher
            .decrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: ciphertext,
                    aad: &aad,
                },
            )
            .map_err(|_| SyncError::AuthFailed)?;
        self.seq = self
            .seq
            .checked_add(1)
            .ok_or(SyncError::Crypto("rx nonce exhausted"))?;
        Ok(pt)
    }
}

impl AeadChannel {
    /// Split into independent transmit and receive halves for lock-free full-duplex TCP I/O.
    #[must_use]
    pub fn split(self) -> (AeadSender, AeadReceiver) {
        (
            AeadSender {
                cipher: self.tx_cipher,
                dir: self.tx_dir,
                seq: self.tx_seq,
            },
            AeadReceiver {
                cipher: self.rx_cipher,
                dir: self.rx_dir,
                seq: self.rx_seq,
            },
        )
    }

    /// Derive directional keys from the shared `room_key` and mutual handshake nonces.
    #[must_use]
    pub fn from_handshake(
        room_key: &[u8; 32],
        nonce_init: &[u8; 16],
        nonce_resp: &[u8; 16],
        is_initiator: bool,
    ) -> Self {
        let mut salt = [0u8; 32];
        salt[..16].copy_from_slice(nonce_init);
        salt[16..].copy_from_slice(nonce_resp);

        let mut i2r = hkdf_sha256_32(room_key, &salt, b"ferric-connect-i2r-v1");
        let mut r2i = hkdf_sha256_32(room_key, &salt, b"ferric-connect-r2i-v1");

        let (tx_key, rx_key, tx_dir, rx_dir) = if is_initiator {
            (&i2r, &r2i, DIR_INIT_TO_RESP, DIR_RESP_TO_INIT)
        } else {
            (&r2i, &i2r, DIR_RESP_TO_INIT, DIR_INIT_TO_RESP)
        };

        let tx_cipher = ChaCha20Poly1305::new(Key::from_slice(tx_key));
        let rx_cipher = ChaCha20Poly1305::new(Key::from_slice(rx_key));

        zeroize_bytes(&mut salt);
        zeroize_bytes(&mut i2r);
        zeroize_bytes(&mut r2i);

        Self {
            tx_cipher,
            rx_cipher,
            tx_dir,
            rx_dir,
            tx_seq: 0,
            rx_seq: 0,
        }
    }

    fn build_nonce(dir: u8, seq: u64) -> ([u8; 12], [u8; 9]) {
        let mut nonce = [0u8; 12];
        nonce[0] = dir;
        nonce[4..12].copy_from_slice(&seq.to_le_bytes());
        let mut aad = [0u8; 9];
        aad[0] = dir;
        aad[1..9].copy_from_slice(&seq.to_le_bytes());
        (nonce, aad)
    }

    /// Encrypt `plaintext` (<= `MAX_FRAME_BYTES`) and advance the monotonic transmit sequence counter.
    pub fn seal(&mut self, plaintext: &[u8]) -> SyncResult<Vec<u8>> {
        if plaintext.len() > MAX_FRAME_BYTES {
            return Err(SyncError::FrameTooLarge(plaintext.len()));
        }
        let seq = self.tx_seq;
        self.tx_seq = self
            .tx_seq
            .checked_add(1)
            .ok_or(SyncError::Crypto("tx nonce exhausted"))?;
        let (nonce_bytes, aad) = Self::build_nonce(self.tx_dir, seq);
        let ct = self
            .tx_cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: plaintext,
                    aad: &aad,
                },
            )
            .map_err(|_| SyncError::Crypto("aead seal failed"))?;
        Ok(ct)
    }

    /// Decrypt and authenticate `ciphertext` with the expected monotonic receive sequence counter.
    pub fn open(&mut self, ciphertext: &[u8]) -> SyncResult<Vec<u8>> {
        if ciphertext.len() < POLY1305_TAG_LEN {
            return Err(SyncError::TruncatedFrame);
        }
        if ciphertext.len() > MAX_FRAME_BYTES + POLY1305_TAG_LEN {
            return Err(SyncError::FrameTooLarge(ciphertext.len()));
        }
        let seq = self.rx_seq;
        let (nonce_bytes, aad) = Self::build_nonce(self.rx_dir, seq);
        let pt = self
            .rx_cipher
            .decrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload {
                    msg: ciphertext,
                    aad: &aad,
                },
            )
            .map_err(|_| SyncError::AuthFailed)?;
        self.rx_seq = self
            .rx_seq
            .checked_add(1)
            .ok_or(SyncError::Crypto("rx nonce exhausted"))?;
        Ok(pt)
    }
}

/// Derive an unlinkable opaque MQTT topic name (`ferric/v1/<32 hex chars>`) from a 32-byte room key.
/// Brokers only ever observe this HMAC digest, never account emails, IDs, or handles.
#[must_use]
pub fn derive_relay_topic(room_key: &[u8; 32]) -> String {
    let mac = hmac_sha256(room_key, RELAY_TOPIC_LABEL);
    format!("ferric/v1/{}", hex_encode(&mac[..16]))
}

fn current_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| u64::try_from(d.as_millis()).unwrap_or(u64::MAX).max(1))
        .unwrap_or(1)
}

/// Seal a relay plaintext payload under `room_key` using a per-boot `epoch_salt`, monotonic
/// `seq >= 1`, and authenticated UTC timestamp `sent_unix_ms`
/// (`[FCR2][epoch_salt:16][seq:u64 LE][sent_unix_ms:u64 LE][ChaCha20-Poly1305 ct+tag]`).
pub fn seal_relay_packet_at(
    room_key: &[u8; 32],
    epoch_salt: &[u8; 16],
    seq: u64,
    sent_unix_ms: u64,
    plaintext: &[u8],
) -> SyncResult<Vec<u8>> {
    if seq == 0 {
        return Err(SyncError::Crypto("relay seq must be non-zero"));
    }
    if plaintext.len() > MAX_FRAME_BYTES {
        return Err(SyncError::FrameTooLarge(plaintext.len()));
    }
    let mut msg_key = hkdf_sha256_32(room_key, epoch_salt, RELAY_MSG_INFO);
    let cipher = ChaCha20Poly1305::new(Key::from_slice(&msg_key));
    zeroize_bytes(&mut msg_key);

    let mut header = [0u8; RELAY_HEADER_LEN];
    header[..4].copy_from_slice(RELAY_FRAME_MAGIC);
    header[4..20].copy_from_slice(epoch_salt);
    header[20..28].copy_from_slice(&seq.to_le_bytes());
    header[28..36].copy_from_slice(&sent_unix_ms.to_le_bytes());

    let mut nonce = [0u8; 12];
    nonce[0] = 0x09;
    nonce[4..12].copy_from_slice(&seq.to_le_bytes());

    let ct = cipher
        .encrypt(
            Nonce::from_slice(&nonce),
            Payload {
                msg: plaintext,
                aad: &header,
            },
        )
        .map_err(|_| SyncError::Crypto("relay seal failed"))?;

    let mut out = Vec::with_capacity(RELAY_HEADER_LEN + ct.len());
    out.extend_from_slice(&header);
    out.extend_from_slice(&ct);
    Ok(out)
}

/// Seal a relay plaintext payload stamped with the current UTC clock (`FCR2`).
pub fn seal_relay_packet(
    room_key: &[u8; 32],
    epoch_salt: &[u8; 16],
    seq: u64,
    plaintext: &[u8],
) -> SyncResult<Vec<u8>> {
    seal_relay_packet_at(room_key, epoch_salt, seq, current_unix_ms(), plaintext)
}

/// Decrypt, authenticate, and verify freshness of a sealed `FCR2` relay packet, returning
/// `(epoch_salt, seq, sent_unix_ms, plaintext)`.
pub fn open_relay_packet_at(
    room_key: &[u8; 32],
    packet: &[u8],
    now_unix_ms: u64,
    max_skew_ms: u64,
    allow_zero_timestamp: bool,
) -> SyncResult<([u8; 16], u64, u64, Vec<u8>)> {
    if packet.len() < RELAY_HEADER_LEN + POLY1305_TAG_LEN {
        return Err(SyncError::TruncatedFrame);
    }
    if packet.len() > RELAY_HEADER_LEN + MAX_FRAME_BYTES + POLY1305_TAG_LEN {
        return Err(SyncError::FrameTooLarge(packet.len()));
    }
    if &packet[..4] != RELAY_FRAME_MAGIC {
        return Err(SyncError::AuthFailed);
    }
    let mut epoch_salt = [0u8; 16];
    epoch_salt.copy_from_slice(&packet[4..20]);
    let seq = u64::from_le_bytes([
        packet[20], packet[21], packet[22], packet[23], packet[24], packet[25], packet[26],
        packet[27],
    ]);
    let sent_unix_ms = u64::from_le_bytes([
        packet[28], packet[29], packet[30], packet[31], packet[32], packet[33], packet[34],
        packet[35],
    ]);
    if seq == 0 {
        return Err(SyncError::AuthFailed);
    }
    if sent_unix_ms == 0 {
        if !allow_zero_timestamp {
            return Err(SyncError::AuthFailed);
        }
    } else if now_unix_ms.abs_diff(sent_unix_ms) > max_skew_ms {
        return Err(SyncError::AuthFailed);
    }

    let mut msg_key = hkdf_sha256_32(room_key, &epoch_salt, RELAY_MSG_INFO);
    let cipher = ChaCha20Poly1305::new(Key::from_slice(&msg_key));
    zeroize_bytes(&mut msg_key);

    let mut nonce = [0u8; 12];
    nonce[0] = 0x09;
    nonce[4..12].copy_from_slice(&seq.to_le_bytes());

    let pt = cipher
        .decrypt(
            Nonce::from_slice(&nonce),
            Payload {
                msg: &packet[RELAY_HEADER_LEN..],
                aad: &packet[..RELAY_HEADER_LEN],
            },
        )
        .map_err(|_| SyncError::AuthFailed)?;

    Ok((epoch_salt, seq, sent_unix_ms, pt))
}

/// Decrypt and authenticate a sealed `FCR2` relay packet against the current UTC clock.
pub fn open_relay_packet(
    room_key: &[u8; 32],
    packet: &[u8],
) -> SyncResult<([u8; 16], u64, Vec<u8>)> {
    let (epoch_salt, seq, _sent_unix_ms, pt) = open_relay_packet_at(
        room_key,
        packet,
        current_unix_ms(),
        MAX_RELAY_CLOCK_SKEW_MS,
        false,
    )?;
    Ok((epoch_salt, seq, pt))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hmac_sha256_matches_rfc4231_case_2() {
        let mac = hmac_sha256(b"Jefe", b"what do ya want for nothing?");
        assert_eq!(
            hex_encode(&mac),
            "5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843"
        );
    }

    #[test]
    fn hkdf_sha256_matches_rfc5869_case_1() {
        let ikm = [0x0bu8; 22];
        let salt = [
            0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b, 0x0c,
        ];
        let info = [0xf0, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8, 0xf9];
        let prk = hkdf_extract(&salt, &ikm);
        assert_eq!(
            hex_encode(&prk),
            "077709362c2e32df0ddc3f0dc47bba6390b6c73bb50f9c3122ec844ad7c2b3e5"
        );
        let okm = hkdf_expand_32(&prk, &info);
        assert_eq!(
            hex_encode(&okm),
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf"
        );
    }

    #[test]
    fn dual_provider_room_matching_handles_mixed_and_dual_logins_deterministically() {
        let desktop = LocalRoomKeys::from_accounts("RaflyUser123", "rafly@gmail.com");
        let phone_ytm_only = LocalRoomKeys::from_accounts("", "RAFLY@GMAIL.COM");
        let phone_both = LocalRoomKeys::from_accounts("raflyuser123", "rafly@gmail.com");
        let stranger = LocalRoomKeys::from_accounts("other_user", "other@gmail.com");

        // Mixed login: Desktop has Spotify+YTM, Phone has YTM-only -> matches YTM deterministically
        let (slot, key) = desktop
            .match_remote_tags(&phone_ytm_only.advertised_tags())
            .expect("ytm match");
        assert_eq!(slot, MatchedRoomSlot::YouTubeMusic);
        assert_eq!(key, phone_ytm_only.ytm.as_ref().expect("ytm").key);

        // Dual login: both match -> deterministically selects Spotify key on both sides
        let (slot_d, key_d) = desktop
            .match_remote_tags(&phone_both.advertised_tags())
            .expect("spotify priority match");
        let (slot_p, key_p) = phone_both
            .match_remote_tags(&desktop.advertised_tags())
            .expect("spotify priority match");
        assert_eq!(slot_d, MatchedRoomSlot::Spotify);
        assert_eq!(slot_p, MatchedRoomSlot::Spotify);
        assert_eq!(key_d, key_p);

        // Unrelated accounts -> never match
        assert!(
            desktop
                .match_remote_tags(&stranger.advertised_tags())
                .is_none()
        );

        // Hex roundtrip for mDNS/NSD TXT records
        let encoded = encode_room_tags_hex(&desktop.advertised_tags());
        assert_eq!(decode_room_tags_hex(&encoded), desktop.advertised_tags());
    }

    #[test]
    fn aead_channel_encrypts_detects_tampering_and_blocks_replay() {
        let room = derive_spotify_room("rafly_account").expect("room");
        let n_init = [0x11u8; 16];
        let n_resp = [0x22u8; 16];
        let mut init = AeadChannel::from_handshake(&room.key, &n_init, &n_resp, true);
        let mut resp = AeadChannel::from_handshake(&room.key, &n_init, &n_resp, false);

        let ct0 = init.seal(b"play track 1").expect("seal 0");
        let ct1 = init.seal(b"volume 0.75").expect("seal 1");

        assert_eq!(resp.open(&ct0).expect("open 0"), b"play track 1");

        // Replay of ct0 at seq 1 must fail closed!
        assert!(resp.open(&ct0).is_err());

        // Tampered ciphertext must fail closed and NOT advance rx_seq
        let mut tampered = ct1.clone();
        tampered[0] ^= 0xFF;
        assert!(resp.open(&tampered).is_err());

        // Valid ct1 still opens cleanly because failed tamper did not poison rx_seq
        assert_eq!(resp.open(&ct1).expect("open 1"), b"volume 0.75");

        // Wrong room key fails closed
        let wrong_room = derive_spotify_room("attacker").expect("wrong room");
        let mut attacker = AeadChannel::from_handshake(&wrong_room.key, &n_init, &n_resp, true);
        let bad_ct = attacker.seal(b"hijack").expect("seal");
        assert!(resp.open(&bad_ct).is_err());
    }

    #[test]
    fn relay_topic_is_opaque_and_packet_aead_rejects_wrong_key_or_tamper() {
        let room_a = derive_spotify_room("RaflyUser").expect("room a");
        let room_b = derive_spotify_room("raflyuser").expect("room b");
        let other = derive_spotify_room("someone_else").expect("other");

        let topic_a = derive_relay_topic(&room_a.key);
        let topic_b = derive_relay_topic(&room_b.key);
        assert_eq!(topic_a, topic_b);
        assert!(topic_a.starts_with("ferric/v1/"));
        assert!(!topic_a.to_ascii_lowercase().contains("rafly"));
        assert_ne!(topic_a, derive_relay_topic(&other.key));

        let salt = [0x42u8; 16];
        let sealed = seal_relay_packet(&room_a.key, &salt, 1, b"hello relay").expect("seal");
        let (dec_salt, dec_seq, pt) = open_relay_packet(&room_b.key, &sealed).expect("open");
        assert_eq!(dec_salt, salt);
        assert_eq!(dec_seq, 1);
        assert_eq!(pt, b"hello relay");

        let mut tampered = sealed.clone();
        tampered[12] ^= 0x01;
        assert!(open_relay_packet(&room_b.key, &tampered).is_err());
        assert!(open_relay_packet(&other.key, &sealed).is_err());
    }

    #[test]
    fn relay_packet_v2_rejects_expired_or_tampered_timestamps() {
        let room = derive_spotify_room("RaflyTimeCheck").expect("room");
        let salt = [0x77u8; 16];
        let t0 = 1_750_000_000_000u64;
        let sealed = seal_relay_packet_at(&room.key, &salt, 1, t0, b"cmd").expect("seal");

        // Within +/- 120s skew window succeeds.
        let (_, seq, ts, pt) = open_relay_packet_at(
            &room.key,
            &sealed,
            t0 + 60_000,
            MAX_RELAY_CLOCK_SKEW_MS,
            false,
        )
        .expect("fresh packet");
        assert_eq!(seq, 1);
        assert_eq!(ts, t0);
        assert_eq!(pt, b"cmd");

        // Replayed after 5 minutes fails closed.
        assert!(
            open_relay_packet_at(
                &room.key,
                &sealed,
                t0 + 300_000,
                MAX_RELAY_CLOCK_SKEW_MS,
                false
            )
            .is_err()
        );

        // Tampering with authenticated timestamp header bytes fails Poly1305 verification.
        let mut forged = sealed;
        forged[28..36].copy_from_slice(&(t0 + 300_000).to_le_bytes());
        assert!(
            open_relay_packet_at(
                &room.key,
                &forged,
                t0 + 300_000,
                MAX_RELAY_CLOCK_SKEW_MS,
                false
            )
            .is_err()
        );

        // Zero timestamp is rejected unless explicitly allowed (for LWT Goodbye sentinel).
        let lwt = seal_relay_packet_at(&room.key, &salt, 1, 0, b"bye").expect("lwt");
        assert!(open_relay_packet_at(&room.key, &lwt, t0, MAX_RELAY_CLOCK_SKEW_MS, false).is_err());
        let (_, _, lwt_ts, lwt_pt) =
            open_relay_packet_at(&room.key, &lwt, t0, MAX_RELAY_CLOCK_SKEW_MS, true).expect("lwt");
        assert_eq!(lwt_ts, 0);
        assert_eq!(lwt_pt, b"bye");
    }

    #[test]
    fn account_room_secret_isolates_topic_and_key_from_public_id() {
        let auto_sp = derive_spotify_room("public_handle").expect("auto");
        let sec_sp =
            derive_spotify_room_with_secret("public_handle", "my-private-pass").expect("sec");
        assert_ne!(auto_sp.key, sec_sp.key);
        assert_ne!(
            derive_relay_topic(&auto_sp.key),
            derive_relay_topic(&sec_sp.key)
        );
        let sec_sp2 =
            derive_spotify_room_with_secret("PUBLIC_HANDLE", "my-private-pass").expect("sec2");
        assert_eq!(sec_sp.key, sec_sp2.key);

        let auto_yt = derive_ytm_room("@public_channel").expect("auto yt");
        let sec_yt =
            derive_ytm_room_with_secret("@public_channel", "my-private-pass").expect("sec yt");
        assert_ne!(auto_yt.key, sec_yt.key);
    }

    #[test]
    fn x25519_pair_key_agreement_and_confirm_mac_roundtrip() {
        let kp_a = EphemeralPairKey::generate().expect("keygen a");
        let kp_b = EphemeralPairKey::generate().expect("keygen b");
        let pk_a = kp_a.public_bytes();
        let pk_b = kp_b.public_bytes();

        let key_a = kp_a
            .agree_pair_key("pc_01", "phone_02", &pk_b)
            .expect("agree a");
        let key_b = kp_b
            .agree_pair_key("phone_02", "pc_01", &pk_a)
            .expect("agree b");
        assert_eq!(key_a, key_b);
        assert_eq!(
            pair_key_fingerprint(key_a.as_bytes()),
            pair_key_fingerprint(key_b.as_bytes())
        );

        let mac_a = compute_pair_confirm_mac(key_a.as_bytes(), "pc_01", "phone_02", &pk_a, &pk_b);
        let mac_a_check =
            compute_pair_confirm_mac(key_b.as_bytes(), "pc_01", "phone_02", &pk_a, &pk_b);
        assert!(ct_eq(&mac_a, &mac_a_check));

        let mac_rev = compute_pair_confirm_mac(key_b.as_bytes(), "phone_02", "pc_01", &pk_b, &pk_a);
        assert!(!ct_eq(&mac_a, &mac_rev));

        let hex = hex_encode(key_a.as_bytes());
        assert_eq!(hex_decode_32(&hex), Some(*key_a.as_bytes()));
    }
}
