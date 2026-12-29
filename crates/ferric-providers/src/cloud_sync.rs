//! Supabase Cloud Recap Sync client (zero secrets in client binary).
//!
//! Uses only the public Supabase Project URL and `sb_publishable_...` key to invoke the
//! `ferric-recap-sync` Edge Function, which verifies Spotify/YouTube Music account ownership
//! server-side before minting a scoped 7-day HMAC sync token and enforcing PostgreSQL RLS.

use crate::{ProviderError, ProviderResult, shared_http_agent};
use ferric_core::db::LibraryDb;
use ferric_core::models::{AccountSettings, PlayHistorySyncRecord};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

/// Default Ferric Supabase project endpoint (public; protected by fail-closed RLS + Edge Function auth).
pub const DEFAULT_SUPABASE_URL: &str = "https://glycwcshkeujrfaqxzrj.supabase.co";
/// Public Supabase publishable key (safe to ship in client binaries; cannot bypass RLS).
pub const DEFAULT_SUPABASE_PUBLISHABLE_KEY: &str = "sb_publishable__bRwKKOLOWoayJ6GEcAuog_6RZe18ah";
pub const CLOUD_SYNC_FUNCTION_PATH: &str = "/functions/v1/ferric-recap-sync";
pub const MAX_CLOUD_PUSH_BATCH: usize = 120;
pub const DEFAULT_CLOUD_PULL_LIMIT: u32 = 300;

/// Credentials used strictly in-memory over TLS 1.3 to prove account ownership to `ferric-recap-sync`.
#[derive(Clone)]
pub enum CloudAuthProof {
    Spotify {
        access_token: String,
        guest_secret: Option<String>,
    },
    Ytm {
        cookie: String,
        sapisid: String,
        guest_secret: Option<String>,
    },
    Guest {
        guest_secret: String,
    },
}

impl CloudAuthProof {
    /// Canonical `owner_account` prefix matching this proof's provider.
    #[must_use]
    pub fn owner_prefix(&self) -> &'static str {
        match self {
            Self::Spotify { .. } => "spotify:",
            Self::Ytm { .. } => "ytm:",
            Self::Guest { .. } => "guest:",
        }
    }
}

impl std::fmt::Debug for CloudAuthProof {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Spotify { .. } => f.write_str("CloudAuthProof::Spotify([REDACTED])"),
            Self::Ytm { .. } => f.write_str("CloudAuthProof::Ytm([REDACTED])"),
            Self::Guest { .. } => f.write_str("CloudAuthProof::Guest([REDACTED])"),
        }
    }
}

/// Extract the best available account proof (Spotify -> YouTube Music -> anonymous Guest vault).
#[must_use]
pub fn extract_cloud_auth_proof(
    accounts: &AccountSettings,
    guest_secret: Option<&str>,
) -> Option<CloudAuthProof> {
    let clean_guest = guest_secret
        .map(str::trim)
        .filter(|s| s.len() >= 32)
        .map(str::to_string);
    if accounts.spotify_web_connected && !accounts.spotify_web_access_token.trim().is_empty() {
        return Some(CloudAuthProof::Spotify {
            access_token: accounts.spotify_web_access_token.trim().to_string(),
            guest_secret: clean_guest,
        });
    }
    if accounts.spotify_connected && !accounts.spotify_access_token.trim().is_empty() {
        return Some(CloudAuthProof::Spotify {
            access_token: accounts.spotify_access_token.trim().to_string(),
            guest_secret: clean_guest,
        });
    }
    if accounts.youtube_connected
        && !accounts.youtube_cookie.trim().is_empty()
        && !accounts.youtube_sapisid.trim().is_empty()
    {
        return Some(CloudAuthProof::Ytm {
            cookie: accounts.youtube_cookie.trim().to_string(),
            sapisid: accounts.youtube_sapisid.trim().to_string(),
            guest_secret: clean_guest,
        });
    }
    clean_guest.map(|guest_secret| CloudAuthProof::Guest { guest_secret })
}

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CloudSyncSession {
    pub owner_account: String,
    pub token: String,
    pub expires_at: i64,
}

impl std::fmt::Debug for CloudSyncSession {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("CloudSyncSession")
            .field("owner_account", &self.owner_account)
            .field("token", &"[REDACTED]")
            .field("expires_at", &self.expires_at)
            .finish()
    }
}

impl CloudSyncSession {
    #[must_use]
    pub fn is_fresh(&self, now_unix_secs: i64) -> bool {
        !self.token.is_empty()
            && !self.owner_account.is_empty()
            && self.expires_at > now_unix_secs.saturating_add(300)
    }
}

#[derive(Debug, Clone, Default)]
pub struct CloudPullPage {
    pub events: Vec<PlayHistorySyncRecord>,
    pub has_more: bool,
    pub next_played_at: i64,
    pub next_uid: String,
}

#[derive(Debug, Clone, Default)]
pub struct CloudSyncOutcome {
    pub owner_account: String,
    pub pushed: usize,
    pub pulled: usize,
}

fn cloud_sync_endpoint() -> (String, String) {
    let base = std::env::var("FERRIC_SUPABASE_URL")
        .ok()
        .map(|s| s.trim().trim_end_matches('/').to_string())
        .filter(|s| s.starts_with("https://"))
        .unwrap_or_else(|| DEFAULT_SUPABASE_URL.to_string());
    let key = std::env::var("FERRIC_SUPABASE_PUBLISHABLE_KEY")
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| DEFAULT_SUPABASE_PUBLISHABLE_KEY.to_string());
    (format!("{base}{CLOUD_SYNC_FUNCTION_PATH}"), key)
}

pub(crate) fn post_cloud_json(
    body: &serde_json::Value,
    bearer_token: Option<&str>,
) -> ProviderResult<(u16, String)> {
    let (url, publishable_key) = cloud_sync_endpoint();
    let payload = serde_json::to_string(body)
        .map_err(|e| ProviderError::Metadata(format!("cloud sync encode: {e}")))?;
    let mut req = shared_http_agent()
        .post(&url)
        .header("apikey", &publishable_key)
        .header("Content-Type", "application/json")
        .header("Accept", "application/json");
    if let Some(tok) = bearer_token.filter(|s| !s.is_empty()) {
        req = req.header("Authorization", &format!("Bearer {tok}"));
    }
    let mut resp = req
        .send(payload.as_bytes())
        .map_err(|e| ProviderError::Http(format!("cloud sync request: {e}")))?;
    let status = resp.status().as_u16();
    let text = resp
        .body_mut()
        .with_config()
        .limit(4 * 1024 * 1024)
        .read_to_string()
        .map_err(|e| ProviderError::Http(format!("cloud sync read: {e}")))?;
    Ok((status, text))
}

#[derive(Deserialize)]
struct AuthResponse {
    owner_account: String,
    token: String,
    expires_at: i64,
    #[serde(default)]
    guest_migrated: usize,
}

/// Exchange live Spotify/YouTube Music session proof for a scoped 7-day Ferric Cloud Sync token.
pub fn authenticate_cloud_sync(proof: &CloudAuthProof) -> ProviderResult<CloudSyncSession> {
    authenticate_cloud_sync_with_meta(proof).map(|(sess, _)| sess)
}

fn authenticate_cloud_sync_with_meta(
    proof: &CloudAuthProof,
) -> ProviderResult<(CloudSyncSession, usize)> {
    let body = match proof {
        CloudAuthProof::Spotify {
            access_token,
            guest_secret,
        } => {
            let mut obj = serde_json::Map::new();
            obj.insert("action".to_string(), json!("auth"));
            obj.insert("provider".to_string(), json!("spotify"));
            obj.insert("access_token".to_string(), json!(access_token));
            if let Some(gs) = guest_secret.as_deref().filter(|s| s.len() >= 32) {
                obj.insert("guest_secret".to_string(), json!(gs));
            }
            serde_json::Value::Object(obj)
        }
        CloudAuthProof::Ytm {
            cookie,
            sapisid,
            guest_secret,
        } => {
            let mut obj = serde_json::Map::new();
            obj.insert("action".to_string(), json!("auth"));
            obj.insert("provider".to_string(), json!("ytm"));
            obj.insert("cookie".to_string(), json!(cookie));
            obj.insert("sapisid".to_string(), json!(sapisid));
            if let Some(gs) = guest_secret.as_deref().filter(|s| s.len() >= 32) {
                obj.insert("guest_secret".to_string(), json!(gs));
            }
            serde_json::Value::Object(obj)
        }
        CloudAuthProof::Guest { guest_secret } => json!({
            "action": "auth",
            "provider": "guest",
            "guest_secret": guest_secret,
        }),
    };
    let (status, text) = post_cloud_json(&body, None)?;
    if status != 200 {
        if status == 404 {
            return Err(ProviderError::Http(
                "cloud sync auth HTTP 404 (Edge Function ferric-recap-sync belum dideploy di Supabase)"
                    .to_string(),
            ));
        }
        return Err(ProviderError::Http(format!(
            "cloud sync auth HTTP {status}"
        )));
    }
    let parsed: AuthResponse = serde_json::from_str(&text)
        .map_err(|e| ProviderError::Metadata(format!("cloud sync auth parse: {e}")))?;
    if parsed.owner_account.trim().is_empty() || parsed.token.trim().is_empty() {
        return Err(ProviderError::Metadata(
            "cloud sync auth returned empty session".to_string(),
        ));
    }
    Ok((
        CloudSyncSession {
            owner_account: parsed.owner_account.trim().to_ascii_lowercase(),
            token: parsed.token,
            expires_at: parsed.expires_at,
        },
        parsed.guest_migrated,
    ))
}

#[derive(Deserialize)]
struct ClaimGuestResponse {
    #[serde(default)]
    migrated: usize,
}

/// Migrate a device's prior cloud Guest vault into the currently signed-in Spotify/YTM account.
pub fn claim_cloud_guest_history(token: &str, guest_secret: &str) -> ProviderResult<usize> {
    let body = json!({
        "action": "claim_guest",
        "guest_secret": guest_secret.trim(),
    });
    let (status, text) = post_cloud_json(&body, Some(token))?;
    if status != 200 {
        return Err(ProviderError::Http(format!(
            "cloud sync claim_guest HTTP {status}"
        )));
    }
    let parsed: ClaimGuestResponse = serde_json::from_str(&text)
        .map_err(|e| ProviderError::Metadata(format!("cloud sync claim_guest parse: {e}")))?;
    Ok(parsed.migrated)
}

#[derive(Deserialize)]
struct PushResponse {
    #[serde(default)]
    upserted: usize,
}

/// Push up to 120 `play_history` records idempotently into Supabase under the authenticated account.
pub fn push_cloud_history_batch(
    token: &str,
    events: &[PlayHistorySyncRecord],
) -> ProviderResult<usize> {
    if events.is_empty() {
        return Ok(0);
    }
    let slice = &events[..events.len().min(MAX_CLOUD_PUSH_BATCH)];
    let body = json!({
        "action": "push",
        "events": slice,
    });
    let (status, text) = post_cloud_json(&body, Some(token))?;
    if status != 200 {
        return Err(ProviderError::Http(format!(
            "cloud sync push HTTP {status}"
        )));
    }
    let parsed: PushResponse = serde_json::from_str(&text)
        .map_err(|e| ProviderError::Metadata(format!("cloud sync push parse: {e}")))?;
    Ok(parsed.upserted)
}

#[derive(Deserialize)]
struct PullResponse {
    #[serde(default)]
    events: Vec<PlayHistorySyncRecord>,
    #[serde(default)]
    has_more: bool,
    #[serde(default)]
    next_played_at: i64,
    #[serde(default)]
    next_uid: String,
}

/// Pull one keyset-paginated page of cloud `play_history` records for the authenticated account.
pub fn pull_cloud_history_page(
    token: &str,
    since_played_at: i64,
    since_uid: &str,
    limit: u32,
) -> ProviderResult<CloudPullPage> {
    let body = json!({
        "action": "pull",
        "since_played_at": since_played_at.max(0),
        "since_uid": since_uid,
        "limit": limit.clamp(1, 500),
    });
    let (status, text) = post_cloud_json(&body, Some(token))?;
    if status != 200 {
        return Err(ProviderError::Http(format!(
            "cloud sync pull HTTP {status}"
        )));
    }
    let parsed: PullResponse = serde_json::from_str(&text)
        .map_err(|e| ProviderError::Metadata(format!("cloud sync pull parse: {e}")))?;
    Ok(CloudPullPage {
        events: parsed.events,
        has_more: parsed.has_more,
        next_played_at: parsed.next_played_at,
        next_uid: parsed.next_uid,
    })
}

pub(crate) fn unix_now_secs() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

/// Run one full incremental bidirectional Supabase sync (claim guest -> push deltas -> pull deltas)
/// against an existing SQLite WAL database file without holding any UI/controller mutex across I/O.
pub fn run_cloud_history_sync_with_db(
    db_path: &Path,
    local_device_id: &str,
    proof: &CloudAuthProof,
    cached_session: Option<CloudSyncSession>,
) -> ProviderResult<(CloudSyncSession, CloudSyncOutcome)> {
    let now_unix = unix_now_secs();
    let mut reused_cached = false;
    let mut auth_guest_migrated = 0usize;
    let mut session = match cached_session {
        Some(s) if s.is_fresh(now_unix) && s.owner_account.starts_with(proof.owner_prefix()) => {
            reused_cached = true;
            s
        }
        _ => {
            let (s, migrated) = authenticate_cloud_sync_with_meta(proof)?;
            auth_guest_migrated = migrated;
            s
        }
    };

    let mut db = LibraryDb::open_existing(db_path)
        .map_err(|e| ProviderError::Metadata(format!("cloud sync db open: {e}")))?;

    let mut cursor = db.get_cloud_sync_cursor(&session.owner_account);

    // When signed in to Spotify or YouTube Music, automatically migrate BOTH local guest plays
    // and any prior cloud guest vault rows into this signed-in account so zero history is lost.
    if !session.owner_account.starts_with("guest:") {
        let claimed_local = db
            .claim_guest_play_history(&session.owner_account)
            .unwrap_or(0);
        if claimed_local > 0 {
            cursor.push_played_at = 0;
            cursor.push_row_id = 0;
            let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
        }
        if let Ok(Some(guest_secret)) = db.get_existing_guest_sync_secret() {
            let guest_tag: String = guest_secret.chars().take(16).collect();
            if auth_guest_migrated > 0 {
                cursor.pull_played_at = 0;
                cursor.pull_uid.clear();
                let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
            }
            if cursor.claimed_guest_key != guest_tag {
                let claim_res = match claim_cloud_guest_history(&session.token, &guest_secret) {
                    Ok(n) => Ok(n),
                    Err(ProviderError::Http(msg)) if msg.contains("HTTP 401") && reused_cached => {
                        reused_cached = false;
                        let prev_owner = session.owner_account.clone();
                        let (next_sess, next_migrated) = authenticate_cloud_sync_with_meta(proof)?;
                        session = next_sess;
                        if session.owner_account != prev_owner {
                            cursor = db.get_cloud_sync_cursor(&session.owner_account);
                        }
                        if next_migrated > 0 {
                            cursor.pull_played_at = 0;
                            cursor.pull_uid.clear();
                            let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
                        }
                        claim_cloud_guest_history(&session.token, &guest_secret)
                    }
                    Err(e) => Err(e),
                };
                if claim_res.is_ok() {
                    cursor.claimed_guest_key = guest_tag;
                    // Always rewind pull cursor on the first claim for this guest vault:
                    // an earlier `social_*` auth call may have already migrated and retired
                    // the guest rows while caching the session (yielding 0 here).
                    cursor.pull_played_at = 0;
                    cursor.pull_uid.clear();
                    let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
                }
            }
        }
    }
    let mut outcome = CloudSyncOutcome {
        owner_account: session.owner_account.clone(),
        pushed: 0,
        pulled: 0,
    };

    // 1. Push incremental local plays (start 15 min before last cursor to capture finalized song
    //    `listened_ms` updates; PostgreSQL upsert is strictly idempotent on (owner_account, event_uid)).
    let mut push_ts = cursor.push_played_at.saturating_sub(900).max(0);
    let mut push_id = if push_ts == cursor.push_played_at {
        cursor.push_row_id
    } else {
        0
    };
    for _ in 0..30 {
        let rows = db
            .list_play_history_for_cloud_push(
                &session.owner_account,
                local_device_id,
                push_ts,
                push_id,
                MAX_CLOUD_PUSH_BATCH as u32,
            )
            .map_err(|e| ProviderError::Metadata(format!("cloud sync query: {e}")))?;
        if rows.is_empty() {
            break;
        }
        let batch_len = rows.len();
        let last_row_id = rows.last().map_or(push_id, |(id, _)| *id);
        let last_played_at = rows.last().map_or(push_ts, |(_, r)| r.played_at);
        let records: Vec<PlayHistorySyncRecord> = rows.into_iter().map(|(_, r)| r).collect();

        let pushed_now = match push_cloud_history_batch(&session.token, &records) {
            Ok(n) => n,
            Err(ProviderError::Http(msg)) if msg.contains("HTTP 401") && reused_cached => {
                reused_cached = false;
                let prev_owner = session.owner_account.clone();
                session = authenticate_cloud_sync(proof)?;
                if session.owner_account != prev_owner {
                    outcome.owner_account = session.owner_account.clone();
                    cursor = db.get_cloud_sync_cursor(&session.owner_account);
                }
                push_cloud_history_batch(&session.token, &records)?
            }
            Err(e) => return Err(e),
        };
        outcome.pushed = outcome.pushed.saturating_add(pushed_now);
        push_ts = last_played_at;
        push_id = last_row_id;
        if last_played_at > cursor.push_played_at
            || (last_played_at == cursor.push_played_at && last_row_id > cursor.push_row_id)
        {
            cursor.push_played_at = last_played_at;
            cursor.push_row_id = last_row_id;
            let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
        }
        if batch_len < MAX_CLOUD_PUSH_BATCH {
            break;
        }
    }

    // 2. Pull incremental remote plays using strict (played_at, event_uid) keyset pagination.
    for _ in 0..30 {
        let page = match pull_cloud_history_page(
            &session.token,
            cursor.pull_played_at,
            &cursor.pull_uid,
            DEFAULT_CLOUD_PULL_LIMIT,
        ) {
            Ok(p) => p,
            Err(ProviderError::Http(msg)) if msg.contains("HTTP 401") && reused_cached => {
                reused_cached = false;
                let prev_owner = session.owner_account.clone();
                session = authenticate_cloud_sync(proof)?;
                if session.owner_account != prev_owner {
                    outcome.owner_account = session.owner_account.clone();
                    cursor = db.get_cloud_sync_cursor(&session.owner_account);
                }
                pull_cloud_history_page(
                    &session.token,
                    cursor.pull_played_at,
                    &cursor.pull_uid,
                    DEFAULT_CLOUD_PULL_LIMIT,
                )?
            }
            Err(e) => return Err(e),
        };
        if !page.events.is_empty() {
            let merged = db
                .merge_cloud_play_history(&session.owner_account, &page.events, unix_now_secs())
                .map_err(|e| ProviderError::Metadata(format!("cloud sync merge: {e}")))?;
            outcome.pulled = outcome.pulled.saturating_add(merged);
        }
        let advanced = page.next_played_at > cursor.pull_played_at
            || (page.next_played_at == cursor.pull_played_at && page.next_uid > cursor.pull_uid);
        if advanced {
            cursor.pull_played_at = page.next_played_at;
            cursor.pull_uid = page.next_uid;
            let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
        }
        if !page.has_more || !advanced {
            break;
        }
    }

    cursor.last_sync_unix = unix_now_secs();
    let _ = db.set_cloud_sync_cursor(&session.owner_account, &cursor);
    Ok((session, outcome))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn cloud_auth_proof_supports_guest_vault_and_prefers_spotify_then_ytm() {
        let guest = AccountSettings::default();
        assert!(extract_cloud_auth_proof(&guest, None).is_none());
        let secret = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
        assert!(matches!(
            extract_cloud_auth_proof(&guest, Some(secret)),
            Some(CloudAuthProof::Guest { .. })
        ));

        let mut ytm_only = AccountSettings::default();
        ytm_only.youtube_connected = true;
        ytm_only.youtube_cookie = "SID=abc; SAPISID=xyz".to_string();
        ytm_only.youtube_sapisid = "xyz".to_string();
        assert!(matches!(
            extract_cloud_auth_proof(&ytm_only, Some(secret)),
            Some(CloudAuthProof::Ytm { .. })
        ));

        let mut both = ytm_only;
        both.spotify_web_connected = true;
        both.spotify_web_access_token = "BQTestToken123456".to_string();
        assert!(matches!(
            extract_cloud_auth_proof(&both, Some(secret)),
            Some(CloudAuthProof::Spotify { .. })
        ));
    }

    #[test]
    fn cloud_sync_session_freshness_respects_5min_buffer_and_redacts_debug() {
        let s = CloudSyncSession {
            owner_account: "spotify:user1".to_string(),
            token: "v1.payload.secret_sig".to_string(),
            expires_at: 2_000_000,
        };
        assert!(s.is_fresh(1_999_000));
        assert!(!s.is_fresh(1_999_800));
        let dbg = format!("{s:?}");
        assert!(!dbg.contains("secret_sig"));
        assert!(dbg.contains("[REDACTED]"));
    }
}
