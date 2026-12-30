//! Spotify web-session library access.
//!
//! The public Web API path needs an app Client ID, and Spotify now requires the app owner to
//! hold an active Premium subscription plus a 5-account development allowlist. This module
//! takes the other route: the user signs in to Spotify's own web player once and the desktop
//! login window captures the access token that the player fetched for itself.
//!
//! The token endpoint is deliberately not called from Rust anymore: it answers with HTML to
//! clients that do not reproduce the web player's own request, so the request has to stay in
//! the page. This module only validates the captured JSON.
//!
//! Scope of what this can do: read the signed-in user's own catalog (profile, Liked Songs,
//! playlists) so it can be mirrored into the local library. It does not obtain audio keys;
//! Spotify audio stays behind the account's own product tier.

use crate::oauth::{CloudSyncReport, SyncedPlaylistBundle};
use crate::{ProviderError, ProviderResult};
use ferric_core::models::{Playlist, Track, TrackSource};
use serde::Deserialize;
use serde_json::{Value, json};
use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::{Mutex, OnceLock};
use std::thread;
use std::time::{Duration, Instant};

const SPOTIFY_WEB_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36";
const SPOTIFY_WEB_CLIENT_ID: &str = "d8a5ed958d274c2e8ee717e6a4b0971d";
const SPOTIFY_WEB_CLIENT_VERSION: &str = "1.2.58.0.g00000000";
const PATHFINDER_URL: &str = "https://api-partner.spotify.com/pathfinder/v2/query";
const CLIENT_TOKEN_URL: &str = "https://clienttoken.spotify.com/v1/clienttoken";
const MAX_PATHFINDER_JSON_BYTES: u64 = 12 * 1024 * 1024;
const MAX_WEB_BUNDLE_BYTES: u64 = 12 * 1024 * 1024;

const HASH_ACCOUNT_ATTRIBUTES: &str =
    "be4ce359daee01463ddb8e77536220e108e3d28105e12199f244d7a5954e9d14";
const HASH_PROFILE_ATTRIBUTES: &str =
    "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0";
const HASH_FETCH_LIBRARY_TRACKS: &str =
    "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240";
const HASH_LIBRARY_V3: &str = "390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455";
const HASH_FETCH_PLAYLIST: &str =
    "21ea11a6ac75a5f3e01fd365d29c18e0a4a8b7dc09f89bbb5d73910190c6acaf";
const HASH_HOME: &str = "5fb7da7a03ee2776c0670856609cb85a189a3cecc36cc160b91cde79063b9cf1";
const HASH_SEARCH_USERS: &str = "8f358dd82e62f61dd4ceaa9f8cd0889e644c9b707f1b724fbfb356a757cb7e5a";
const HASH_ASSISTED_CURATION_SEARCH: &str =
    "f78953bf9207d73493c27284103f5aeb6e728876d5793851bf79bc706127ff70";
const HASH_SEARCH_SUGGESTIONS: &str =
    "384b40abf8539c17d0627bc004f87b92b98bead65ff7173f68895633c66b1c06";
const HASH_ADD_TO_PLAYLIST: &str =
    "b907ad6b088d5bf7680fa81198996d58398c2d55dfcdf59fcc959e0be98a418a";

/// A personalized Recommended Station returned directly by Spotify's Pathfinder `home` query.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpotifyStationCard {
    pub playlist_id: String,
    pub title: String,
    pub display_name: String,
    pub subtitle: String,
    pub thumbnail_url: Option<String>,
}

/// Kind of music entity surfaced on Spotify's personalized Home feed (`data.home.sectionContainer`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SpotifyHomeCardKind {
    Playlist,
    Album,
    Artist,
    Track,
}

/// Single music card extracted from Spotify Pathfinder `home` (Shortcuts, Made For You, Daily Mixes,
/// Popular Albums, Artists You Like, Recently Played, More Like X, etc.).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpotifyHomeCard {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub kind: SpotifyHomeCardKind,
    pub browse_id: String,
    pub thumbnail_url: Option<String>,
}

/// Single personalized Home shelf returned by Spotify's BaRT Home engine.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpotifyHomeShelf {
    pub title: String,
    pub cards: Vec<SpotifyHomeCard>,
}

/// Complete Spotify Home feed parsed from a single Pathfinder `home` GraphQL query.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SpotifyRichHome {
    pub shortcuts: Vec<SpotifyHomeCard>,
    pub shelves: Vec<SpotifyHomeShelf>,
    pub stations: Vec<SpotifyStationCard>,
}

/// Outcome when syncing a Spotify Web Player session through `api-partner.spotify.com/pathfinder`.
#[derive(Debug)]
pub enum SpotifyWebSyncError {
    /// The 1-hour web-player access token expired or was rejected (HTTP 401).
    AuthExpired,
    /// Pathfinder was unavailable or Spotify rotated a persisted query hash; caller may fall back
    /// to the public Web API v1 path.
    FallbackToRest(String),
}

struct CachedClientToken {
    token: String,
    expires_at: Instant,
}

static CLIENT_TOKEN_CACHE: OnceLock<Mutex<Option<CachedClientToken>>> = OnceLock::new();
static RESOLVED_HASH_CACHE: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();
type CachedRichHomeEntry = (String, Instant, SpotifyRichHome);
static SPOTIFY_HOME_CACHE: OnceLock<Mutex<Option<CachedRichHomeEntry>>> = OnceLock::new();
const SPOTIFY_HOME_CACHE_TTL: Duration = Duration::from_secs(90);

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SpotifyTierVerdict {
    Premium,
    NotPremium(String),
    Unknown,
}

/// Fail-closed classifier for Spotify subscription tier fields from Pathfinder `accountAttributes`
/// (`data.me.account.product` and `data.me.account.attributes.catalogue`) or REST `/v1/me`
/// (`product`). Non-premium tiers (`free`, `open`, `shuffle-restricted`, `ads`) are explicitly
/// rejected; missing/unknown values return `Unknown` so callers fail closed.
pub fn classify_spotify_premium(
    product: Option<&str>,
    catalogue: Option<&str>,
) -> SpotifyTierVerdict {
    let norm = |raw: Option<&str>| -> Option<String> {
        raw.map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_ascii_lowercase)
    };
    let prod = norm(product);
    let cat = norm(catalogue);

    for val in [prod.as_deref(), cat.as_deref()].into_iter().flatten() {
        if matches!(
            val,
            "free" | "open" | "shuffle-restricted" | "ads" | "ad-supported"
        ) || val.starts_with("free")
        {
            return SpotifyTierVerdict::NotPremium(val.to_string());
        }
    }

    if prod.as_deref() == Some("premium") || cat.as_deref() == Some("premium") {
        return SpotifyTierVerdict::Premium;
    }

    if let Some(other) = prod.or(cat) {
        return SpotifyTierVerdict::NotPremium(other);
    }

    SpotifyTierVerdict::Unknown
}

fn parse_account_attributes_tier(val: &Value) -> (Option<String>, Option<String>) {
    let product = val
        .pointer("/data/me/account/product")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    let catalogue = val
        .pointer("/data/me/account/attributes/catalogue")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    (product, catalogue)
}

fn extract_web_bundle_url_from_html(html: &str) -> Option<String> {
    const PREFIX: &str = "https://open.spotifycdn.com/cdn/build/web-player/web-player.";
    let start = html.find(PREFIX)?;
    let rest = &html[start..];
    let end = rest.find(".js")?;
    let candidate = &rest[..end + 3];
    if candidate.len() <= 200
        && candidate
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b':' | b'/' | b'.' | b'-' | b'_'))
    {
        Some(candidate.to_string())
    } else {
        None
    }
}

fn extract_operation_hash_from_bundle(js: &str, operation: &str) -> Option<String> {
    for quote in ['"', '\''] {
        let needle = format!("{quote}{operation}{quote},{quote}query{quote},{quote}");
        if let Some(pos) = js.find(&needle) {
            let hash_start = pos + needle.len();
            if let Some(cand) = js.get(hash_start..hash_start + 64)
                && cand.bytes().all(|b| b.is_ascii_hexdigit())
            {
                return Some(cand.to_ascii_lowercase());
            }
        }
    }
    None
}

fn lookup_cached_hash(operation: &str, fallback: &str) -> String {
    let lock = RESOLVED_HASH_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
    let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    if let Some(h) = guard.get(operation) {
        return h.clone();
    }
    fallback.to_string()
}

fn is_allowlisted_spotify_bundle_url(url: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://") else {
        return false;
    };
    let host = rest.split(['/', '?', '#']).next().unwrap_or("");
    host.eq_ignore_ascii_case("open.spotify.com")
        || host.eq_ignore_ascii_case("open.spotifycdn.com")
}

fn fetch_allowlisted_spotify_get(
    agent: &ureq::Agent,
    initial_url: &str,
) -> Option<ureq::http::Response<ureq::Body>> {
    let mut current = initial_url.to_string();
    for _ in 0..=3 {
        if !is_allowlisted_spotify_bundle_url(&current) {
            return None;
        }
        let resp = agent
            .get(&current)
            .header("User-Agent", SPOTIFY_WEB_UA)
            .call()
            .ok()?;
        let status = resp.status().as_u16();
        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            let loc = resp
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())?
                .trim();
            if loc.starts_with("//") {
                return None;
            }
            current = if loc.starts_with("https://") {
                loc.to_string()
            } else if loc.starts_with('/') {
                let origin_host = current
                    .strip_prefix("https://")
                    .and_then(|r| r.split(['/', '?', '#']).next())
                    .filter(|h| !h.is_empty())
                    .unwrap_or("open.spotify.com");
                format!("https://{origin_host}{loc}")
            } else {
                return None;
            };
            continue;
        }
        return (status == 200).then_some(resp);
    }
    None
}

fn extract_search_chunk_url_from_bundle(js: &str) -> Option<String> {
    const ROUTE_TAG: &str = ":\"xpui-routes-search\"";
    let tag_pos = js.find(ROUTE_TAG)?;
    let prefix = &js[..tag_pos];
    let chunk_id = prefix
        .rsplit_once(|c: char| !c.is_ascii_digit())
        .map_or(prefix, |(_, tail)| tail);
    if chunk_id.is_empty() || chunk_id.len() > 10 {
        return None;
    }
    let needle = format!("{chunk_id}:\"");
    for start in [tag_pos + ROUTE_TAG.len(), 0usize] {
        let mut search_from = start;
        while let Some(rel) = js[search_from..].find(&needle) {
            let abs = search_from + rel;
            search_from = abs + needle.len();
            let boundary_ok = abs == 0
                || !js.as_bytes()[abs - 1].is_ascii_alphanumeric()
                    && js.as_bytes()[abs - 1] != b'_';
            if !boundary_ok {
                continue;
            }
            let rest = &js[search_from..];
            let Some(end_q) = rest.find('"') else {
                break;
            };
            let hash = &rest[..end_q];
            if (6..=16).contains(&hash.len()) && hash.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Some(format!(
                    "https://open.spotifycdn.com/cdn/build/web-player/xpui-routes-search.{hash}.js"
                ));
            }
        }
    }
    None
}

fn refresh_hashes_from_web_bundle(agent: &ureq::Agent) -> Option<HashMap<String, String>> {
    let resp = fetch_allowlisted_spotify_get(agent, "https://open.spotify.com/")?;
    let html_bytes = resp
        .into_body()
        .into_with_config()
        .limit(2 * 1024 * 1024)
        .read_to_vec()
        .ok()?;
    let html = String::from_utf8_lossy(&html_bytes);
    let bundle_url = extract_web_bundle_url_from_html(&html)?;

    let js_resp = fetch_allowlisted_spotify_get(agent, &bundle_url)?;
    let js_bytes = js_resp
        .into_body()
        .into_with_config()
        .limit(MAX_WEB_BUNDLE_BYTES)
        .read_to_vec()
        .ok()?;
    let js = String::from_utf8_lossy(&js_bytes);

    let mut refreshed = HashMap::new();
    for op in [
        "accountAttributes",
        "profileAttributes",
        "fetchLibraryTracks",
        "libraryV3",
        "fetchPlaylist",
        "home",
        "searchUsers",
        "assistedCurationSearch",
        "searchSuggestions",
        "addToPlaylist",
    ] {
        if let Some(hash) = extract_operation_hash_from_bundle(&js, op) {
            refreshed.insert(op.to_string(), hash);
        }
    }
    if !refreshed.contains_key("searchUsers")
        && let Some(search_chunk_url) = extract_search_chunk_url_from_bundle(&js)
        && let Some(chunk_resp) = fetch_allowlisted_spotify_get(agent, &search_chunk_url)
        && let Ok(chunk_bytes) = chunk_resp
            .into_body()
            .into_with_config()
            .limit(2 * 1024 * 1024)
            .read_to_vec()
    {
        let chunk_js = String::from_utf8_lossy(&chunk_bytes);
        if let Some(hash) = extract_operation_hash_from_bundle(&chunk_js, "searchUsers") {
            refreshed.insert("searchUsers".to_string(), hash);
        }
    }
    if !refreshed.is_empty() {
        let lock = RESOLVED_HASH_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
        let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        for (k, v) in &refreshed {
            guard.insert(k.clone(), v.clone());
        }
    }
    Some(refreshed)
}

#[derive(Debug, Deserialize)]
struct WebTokenResponse {
    #[serde(rename = "accessToken")]
    access_token: Option<String>,
    #[serde(rename = "accessTokenExpirationTimestampMs", default)]
    access_token_expiration_ms: Option<i64>,
    #[serde(rename = "isAnonymous", default)]
    is_anonymous: bool,
}

/// Extract the `sp_dc` value out of a raw cookie header (`a=1; sp_dc=XYZ; b=2`).
pub fn extract_sp_dc(cookie_header: &str) -> Option<String> {
    for part in cookie_header.split(';') {
        let part = part.trim();
        let Some((name, value)) = part.split_once('=') else {
            continue;
        };
        if name.trim() == "sp_dc" {
            let value = value.trim();
            if !value.is_empty() && value.len() <= 4096 {
                return Some(value.to_string());
            }
        }
    }
    None
}

/// Parse the token JSON captured from the signed-in web player, returning `(access_token, expires_at_ms)`.
pub fn parse_web_token_with_expiry(raw: &str) -> ProviderResult<(String, i64)> {
    let raw = raw.trim();
    if raw.is_empty() {
        return Err(ProviderError::Http(
            "Spotify returned an empty token response".to_string(),
        ));
    }
    let text = serde_json::from_str::<String>(raw).unwrap_or_else(|_| raw.to_string());
    let text = text.trim();
    if let Some(err) = text.strip_prefix("ERR:") {
        return Err(ProviderError::Http(format!(
            "Spotify token capture failed inside the page: {err}"
        )));
    }
    if text.starts_with('<') {
        return Err(ProviderError::Http(
            "Spotify restricted its web-player token endpoint (returned HTML). Use Instant Spotify Link Import below for public playlists/albums, or sign in with an official Spotify Client ID above."
                .to_string(),
        ));
    }
    let parsed: WebTokenResponse = serde_json::from_str(text)
        .map_err(|e| ProviderError::Http(format!("Invalid Spotify token JSON: {e}")))?;
    if parsed.is_anonymous {
        return Err(ProviderError::Metadata(
            "Spotify returned an anonymous token; the session is not signed in".to_string(),
        ));
    }
    match parsed.access_token {
        Some(token) if !token.trim().is_empty() => {
            Ok((token, parsed.access_token_expiration_ms.unwrap_or(0)))
        }
        _ => Err(ProviderError::Http(
            "Spotify token response had no access token".to_string(),
        )),
    }
}

/// Parse the token JSON captured from the signed-in web player.
///
/// WebView2's `ExecuteScript` returns the result JSON-encoded, so the payload may arrive as a
/// quoted, escaped string rather than raw JSON.
pub fn parse_web_token_json(raw: &str) -> ProviderResult<String> {
    parse_web_token_with_expiry(raw).map(|(token, _)| token)
}

fn pathfinder_agent() -> ureq::Agent {
    crate::shared_http_agent_ipv4().clone()
}

fn invalidate_cached_client_token() {
    let lock = CLIENT_TOKEN_CACHE.get_or_init(|| Mutex::new(None));
    let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    *guard = None;
}

fn fetch_client_token(agent: &ureq::Agent) -> Result<String, SpotifyWebSyncError> {
    let lock = CLIENT_TOKEN_CACHE.get_or_init(|| Mutex::new(None));
    {
        let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(cached) = guard.as_ref()
            && Instant::now() < cached.expires_at
        {
            return Ok(cached.token.clone());
        }
    }

    let device_id = format!("ferric-{}", ferric_core::secrets::csprng_hex(12));
    let payload = json!({
        "client_data": {
            "client_version": SPOTIFY_WEB_CLIENT_VERSION,
            "client_id": SPOTIFY_WEB_CLIENT_ID,
            "js_sdk_data": {
                "device_brand": "unknown",
                "device_model": "unknown",
                "os": "windows",
                "os_version": "NT 10.0",
                "device_id": device_id,
                "device_type": "computer"
            }
        }
    });

    let resp = agent
        .post(CLIENT_TOKEN_URL)
        .header("Accept", "application/json")
        .header("Content-Type", "application/json")
        .header("User-Agent", SPOTIFY_WEB_UA)
        .send(payload.to_string().as_bytes())
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("clienttoken request: {e}")))?;

    let status = resp.status().as_u16();
    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(256 * 1024)
        .read_to_vec()
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("clienttoken read: {e}")))?;

    if status != 200 {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "clienttoken HTTP {status}"
        )));
    }

    let val: Value = serde_json::from_slice(&bytes)
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("clienttoken json: {e}")))?;
    let token = val
        .pointer("/granted_token/token")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .ok_or_else(|| {
            SpotifyWebSyncError::FallbackToRest("clienttoken missing granted_token".to_string())
        })?
        .to_string();
    let refresh_secs = val
        .pointer("/granted_token/refresh_after_seconds")
        .and_then(Value::as_u64)
        .unwrap_or(1800)
        .clamp(300, 3600);

    {
        let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        *guard = Some(CachedClientToken {
            token: token.clone(),
            expires_at: Instant::now() + Duration::from_secs(refresh_secs.saturating_sub(60)),
        });
    }
    Ok(token)
}

fn call_pathfinder(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    operation: &str,
    default_sha256_hash: &str,
    variables: Value,
) -> Result<Value, SpotifyWebSyncError> {
    let mut active_hash = lookup_cached_hash(operation, default_sha256_hash);
    let mut refreshed_hashes = false;

    for attempt in 0..3 {
        let body = json!({
            "variables": variables,
            "operationName": operation,
            "extensions": {
                "persistedQuery": {
                    "version": 1,
                    "sha256Hash": active_hash
                }
            }
        })
        .to_string();

        let resp = agent
            .post(PATHFINDER_URL)
            .header("Authorization", format!("Bearer {access_token}"))
            .header("client-token", client_token.as_str())
            .header("app-platform", "WebPlayer")
            .header("Origin", "https://open.spotify.com")
            .header("Referer", "https://open.spotify.com/")
            .header("Accept", "application/json")
            .header("Content-Type", "application/json;charset=UTF-8")
            .header("User-Agent", SPOTIFY_WEB_UA)
            .send(body.as_bytes())
            .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("{operation} net: {e}")))?;

        let status = resp.status().as_u16();
        let bytes = resp
            .into_body()
            .into_with_config()
            .limit(MAX_PATHFINDER_JSON_BYTES)
            .read_to_vec()
            .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("{operation} read: {e}")))?;

        if status == 401 {
            return Err(SpotifyWebSyncError::AuthExpired);
        }
        if status == 403 && attempt == 0 {
            invalidate_cached_client_token();
            *client_token = fetch_client_token(agent)?;
            continue;
        }
        if status != 200 {
            let snippet: String = String::from_utf8_lossy(&bytes).chars().take(180).collect();
            return Err(SpotifyWebSyncError::FallbackToRest(format!(
                "{operation} HTTP {status}: {snippet}"
            )));
        }

        let val: Value = serde_json::from_slice(&bytes)
            .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("{operation} json: {e}")))?;

        if let Some(errors) = val.get("errors").and_then(Value::as_array)
            && !errors.is_empty()
            && val.get("data").is_none_or(Value::is_null)
        {
            let msg = errors[0]
                .get("message")
                .and_then(Value::as_str)
                .unwrap_or("GraphQL error");
            if msg.contains("PersistedQueryNotFound")
                && !refreshed_hashes
                && let Some(map) = refresh_hashes_from_web_bundle(agent)
                && let Some(new_hash) = map.get(operation)
                && new_hash != &active_hash
            {
                refreshed_hashes = true;
                active_hash = new_hash.clone();
                continue;
            }
            return Err(SpotifyWebSyncError::FallbackToRest(format!(
                "{operation}: {msg}"
            )));
        }

        return Ok(val);
    }

    Err(SpotifyWebSyncError::FallbackToRest(format!(
        "{operation} exhausted retries"
    )))
}

/// Verify that the signed-in Spotify OAuth account holds an active Spotify Premium subscription
/// (fail-closed).
///
/// Queries Spotify's Pathfinder `accountAttributes` endpoint first (avoiding `api.spotify.com/v1`
/// shared rate limits) and only falls back to `/v1/me` if Pathfinder cannot return a tier. Free,
/// open, or unverifiable accounts are rejected immediately.
pub fn verify_spotify_premium_account(access_token: &str) -> ProviderResult<String> {
    let agent = pathfinder_agent();
    let pathfinder_err: Option<String> = match fetch_client_token(&agent) {
        Ok(mut client_token) => {
            match call_pathfinder(
                &agent,
                access_token,
                &mut client_token,
                "accountAttributes",
                HASH_ACCOUNT_ATTRIBUTES,
                json!({}),
            ) {
                Ok(acct_val) => {
                    let (product, catalogue) = parse_account_attributes_tier(&acct_val);
                    match classify_spotify_premium(product.as_deref(), catalogue.as_deref()) {
                        SpotifyTierVerdict::Premium => {
                            let display_name = call_pathfinder(
                                &agent,
                                access_token,
                                &mut client_token,
                                "profileAttributes",
                                HASH_PROFILE_ATTRIBUTES,
                                json!({}),
                            )
                            .map(|v| parse_profile_display_name(&v))
                            .unwrap_or_else(|_| "Spotify Premium".to_string());
                            return Ok(display_name);
                        }
                        SpotifyTierVerdict::NotPremium(tier) => {
                            return Err(ProviderError::Http(format!(
                                "Spotify Premium required: this account is on Spotify Free ({tier}). Use 'Spotify Account (Free & Premium)' to sign in."
                            )));
                        }
                        SpotifyTierVerdict::Unknown => {
                            Some("accountAttributes did not include a product tier".to_string())
                        }
                    }
                }
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(ProviderError::Http(
                        "Spotify rejected the OAuth access token (HTTP 401). Please try signing in again."
                            .to_string(),
                    ));
                }
                Err(SpotifyWebSyncError::FallbackToRest(msg)) => Some(msg),
            }
        }
        Err(SpotifyWebSyncError::AuthExpired) => {
            return Err(ProviderError::Http(
                "Spotify rejected the OAuth access token (HTTP 401).".to_string(),
            ));
        }
        Err(SpotifyWebSyncError::FallbackToRest(msg)) => Some(msg),
    };

    match crate::oauth::fetch_spotify_profile_tier(access_token) {
        Ok((display_name, product)) => match classify_spotify_premium(product.as_deref(), None) {
            SpotifyTierVerdict::Premium => Ok(display_name),
            SpotifyTierVerdict::NotPremium(tier) => Err(ProviderError::Http(format!(
                "Spotify Premium required: this account is on Spotify Free ({tier}). Use 'Spotify Account (Free & Premium)' to sign in."
            ))),
            SpotifyTierVerdict::Unknown => Err(ProviderError::Http(
                "Could not verify Spotify Premium subscription status from your account profile. Direct OAuth sign-in requires Spotify Premium; use 'Spotify Web Sign-In' below for Free accounts."
                    .to_string(),
            )),
        },
        Err(rest_err) => {
            let detail = pathfinder_err
                .map(|p| format!("{p}; REST fallback: {rest_err}"))
                .unwrap_or_else(|| rest_err.to_string());
            Err(ProviderError::Http(format!(
                "Could not verify Spotify Premium subscription status ({detail}). Sign-in blocked; retry shortly or use 'Spotify Web Sign-In' below."
            )))
        }
    }
}

fn pick_best_cover_url(sources: Option<&Value>) -> Option<String> {
    let arr = sources?.as_array()?;
    let mut best: Option<(u64, String)> = None;
    for src in arr {
        let Some(url) = src
            .get("url")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|u| u.starts_with("https://"))
        else {
            continue;
        };
        let height = src
            .get("height")
            .and_then(Value::as_u64)
            .or_else(|| src.get("width").and_then(Value::as_u64))
            .unwrap_or(300);
        // Prefer ~640px square covers so hero/fullscreen and Android Share cards stay sharp.
        let dist = height.abs_diff(640);
        if best.as_ref().is_none_or(|(best_dist, _)| dist < *best_dist) {
            best = Some((dist, url.to_string()));
        }
    }
    best.map(|(_, url)| url)
}

fn extract_artists_from_node(node: &Value) -> String {
    let mut names: Vec<&str> = Vec::new();
    for path in [
        "/artists/items",
        "/firstArtist/items",
        "/albumOfTrack/artists/items",
    ] {
        if let Some(items) = node.pointer(path).and_then(Value::as_array) {
            for item in items {
                if let Some(name) = item
                    .pointer("/profile/name")
                    .or_else(|| item.get("name"))
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    && !names.contains(&name)
                {
                    names.push(name);
                }
            }
            if !names.is_empty() {
                break;
            }
        }
    }
    if names.is_empty() {
        "Unknown Artist".to_string()
    } else {
        names.join(", ")
    }
}

fn map_pathfinder_track(uri_hint: Option<&str>, data: &Value, liked: bool) -> Option<Track> {
    let type_name = data.get("__typename").and_then(Value::as_str);
    if let Some(tn) = type_name
        && tn != "Track"
    {
        return None;
    }
    let raw_uri = uri_hint
        .or_else(|| data.get("uri").and_then(Value::as_str))
        .or_else(|| data.get("_uri").and_then(Value::as_str))?
        .trim();
    let spotify_id = raw_uri
        .strip_prefix("spotify:track:")
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();

    let title = data
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Untitled Track")
        .to_string();
    let artist = extract_artists_from_node(data);
    let album = data
        .pointer("/albumOfTrack/name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Spotify")
        .to_string();
    let duration_ms = data
        .pointer("/duration/totalMilliseconds")
        .or_else(|| data.pointer("/trackDuration/totalMilliseconds"))
        .and_then(Value::as_u64)
        .unwrap_or(0);
    let thumbnail_url = pick_best_cover_url(data.pointer("/albumOfTrack/coverArt/sources"));

    Some(Track {
        id: format!("spotify:{spotify_id}"),
        title,
        artist,
        album,
        duration_ms,
        path: None,
        source: TrackSource::Spotify,
        codec: "OGG".to_string(),
        sample_rate: 44_100,
        bit_depth: 16,
        bitrate_kbps: 320,
        isrc: None,
        spotify_id: Some(spotify_id),
        youtube_video_id: None,
        thumbnail_url,
        replay_gain_db: 0,
        liked,
    })
}

fn parse_profile_display_name(val: &Value) -> String {
    val.pointer("/data/me/profile/name")
        .or_else(|| val.pointer("/data/me/profile/username"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Spotify")
        .to_string()
}

/// Extract a stable, rename-resistant Spotify account ID from Pathfinder `profileAttributes`.
#[must_use]
pub fn parse_profile_user_id(val: &Value) -> String {
    if let Some(username) = val
        .pointer("/data/me/profile/username")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        return username.to_string();
    }
    if let Some(uri_id) = val
        .pointer("/data/me/profile/uri")
        .and_then(Value::as_str)
        .and_then(|u| u.trim().strip_prefix("spotify:user:"))
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        return uri_id.to_string();
    }
    String::new()
}

fn parse_library_tracks_page(val: &Value) -> (Vec<Track>, Option<usize>, usize) {
    let total = val
        .pointer("/data/me/library/tracks/totalCount")
        .and_then(Value::as_u64)
        .map(|n| n as usize);
    let Some(items) = val
        .pointer("/data/me/library/tracks/items")
        .and_then(Value::as_array)
    else {
        return (Vec::new(), total, 0);
    };
    let raw_len = items.len();
    let mut out = Vec::with_capacity(raw_len);
    for entry in items {
        let Some(track_wrap) = entry.get("track") else {
            continue;
        };
        let uri_hint = track_wrap
            .get("_uri")
            .or_else(|| track_wrap.get("uri"))
            .and_then(Value::as_str);
        let data = track_wrap.get("data").unwrap_or(track_wrap);
        if let Some(track) = map_pathfinder_track(uri_hint, data, true) {
            out.push(track);
        }
    }
    (out, total, raw_len)
}

#[derive(Debug, Clone)]
struct PathfinderPlaylistStub {
    id: String,
    uri: String,
    name: String,
    description: String,
    revision_id: Option<String>,
    thumbnail_url: Option<String>,
}

fn parse_library_playlists(val: &Value) -> Vec<PathfinderPlaylistStub> {
    let Some(items) = val
        .pointer("/data/me/libraryV3/items")
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for entry in items {
        let item_wrap = entry.get("item").unwrap_or(entry);
        let raw_data = item_wrap.get("data").unwrap_or(item_wrap);
        let data = if raw_data.get("__typename").and_then(Value::as_str)
            == Some("PlaylistResponseWrapper")
        {
            raw_data.get("data").unwrap_or(raw_data)
        } else {
            raw_data
        };
        if matches!(
            data.get("__typename").and_then(Value::as_str),
            Some("PseudoPlaylist" | "Folder" | "NotFound" | "GenericError" | "RestrictedContent")
        ) {
            continue;
        }
        let Some(uri) = item_wrap
            .get("_uri")
            .or_else(|| item_wrap.get("uri"))
            .or_else(|| data.get("uri"))
            .or_else(|| data.get("_uri"))
            .or_else(|| entry.get("uri"))
            .and_then(Value::as_str)
            .map(str::trim)
        else {
            continue;
        };
        let Some(pl_id) = clean_spotify_playlist_id(uri) else {
            continue;
        };
        if !seen.insert(pl_id.to_string()) {
            continue;
        }
        let name = data
            .get("name")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Spotify Playlist")
            .to_string();
        let description = data
            .get("description")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        let revision_id = data
            .get("revisionId")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        let thumbnail_url = pick_best_cover_url(data.pointer("/images/items/0/sources"));

        out.push(PathfinderPlaylistStub {
            id: pl_id.to_string(),
            uri: format!("spotify:playlist:{pl_id}"),
            name,
            description,
            revision_id,
            thumbnail_url,
        });
    }
    out
}

fn parse_library_folder_uris(val: &Value) -> Vec<String> {
    let Some(items) = val
        .pointer("/data/me/libraryV3/items")
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    for entry in items {
        let item_wrap = entry.get("item").unwrap_or(entry);
        let data = item_wrap.get("data").unwrap_or(item_wrap);
        let is_folder_type = data.get("__typename").and_then(Value::as_str) == Some("Folder");
        let Some(uri) = item_wrap
            .get("_uri")
            .or_else(|| item_wrap.get("uri"))
            .or_else(|| data.get("uri"))
            .and_then(Value::as_str)
            .map(str::trim)
        else {
            continue;
        };
        if (is_folder_type || uri.contains(":folder:"))
            && uri.starts_with("spotify:")
            && uri.len() <= 200
            && !uri
                .bytes()
                .any(|b| b.is_ascii_control() || b.is_ascii_whitespace())
            && seen.insert(uri.to_string())
        {
            out.push(uri.to_string());
        }
    }
    out
}

fn parse_playlist_v2_items(
    pl_node: &Value,
    liked_ids: &HashSet<String>,
) -> (Vec<Track>, Option<usize>, usize) {
    let total = pl_node
        .pointer("/content/totalCount")
        .and_then(Value::as_u64)
        .map(|n| n as usize);
    let Some(items) = pl_node.pointer("/content/items").and_then(Value::as_array) else {
        return (Vec::new(), total, 0);
    };
    let raw_count = items.len();
    let mut tracks = Vec::with_capacity(raw_count);
    for entry in items {
        let item_v2 = entry.get("itemV2").unwrap_or(entry);
        let data = item_v2.get("data").unwrap_or(item_v2);
        let uri_hint = data
            .get("uri")
            .or_else(|| item_v2.get("_uri"))
            .and_then(Value::as_str);
        let is_liked = uri_hint
            .and_then(|u| u.strip_prefix("spotify:track:"))
            .is_some_and(|sid| liked_ids.contains(sid));
        if let Some(track) = map_pathfinder_track(uri_hint, data, is_liked) {
            tracks.push(track);
        }
    }
    (tracks, total, raw_count)
}

fn parse_playlist_v2_bundle(
    stub: &PathfinderPlaylistStub,
    val: &Value,
    liked_ids: &HashSet<String>,
) -> SyncedPlaylistBundle {
    let pl_node = val.pointer("/data/playlistV2").unwrap_or(val);
    let name = pl_node
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| stub.name.clone());
    let description = pl_node
        .get("description")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .unwrap_or_else(|| stub.description.clone());
    let revision_id = pl_node
        .get("revisionId")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
        .or_else(|| stub.revision_id.clone());
    let thumbnail_url = pick_best_cover_url(pl_node.pointer("/images/items/0/sources"))
        .or_else(|| stub.thumbnail_url.clone());

    let (tracks, _, _) = parse_playlist_v2_items(pl_node, liked_ids);

    let playlist = Playlist {
        id: format!("spotify:playlist:{}", stub.id),
        name,
        source: TrackSource::Spotify,
        etag: revision_id,
        track_count: tracks.len(),
        description,
        thumbnail_url,
    };
    SyncedPlaylistBundle { playlist, tracks }
}

/// Sync the signed-in user's Spotify profile, Liked Songs (up to 500), and playlists (up to 150,
/// with up to 500 tracks per playlist) via Spotify's Web Player Pathfinder GraphQL API
/// (`api-partner.spotify.com/pathfinder/v2/query`).
///
/// Unlike `api.spotify.com/v1`, Pathfinder does not throttle web-player tokens with shared HTTP 429
/// buckets and returns album/playlist artwork URLs directly.
pub fn sync_spotify_web_catalog(
    access_token: &str,
    existing_snapshots: &HashMap<String, String>,
) -> Result<CloudSyncReport, SpotifyWebSyncError> {
    sync_spotify_web_catalog_with_prefix(access_token, existing_snapshots, "spotify:playlist:")
}

/// Sync the signed-in user's Spotify profile, Liked Songs (up to 500), and playlists (up to 150,
/// with up to 500 tracks per playlist) via Spotify's Web Player Pathfinder GraphQL API, using
/// `playlist_id_prefix` (`"spotify:playlist:"` for Web Sign-In or `"spotify:premium:playlist:"`
/// for Direct OAuth Premium) so both sessions stay isolated in SQLite.
pub fn sync_spotify_web_catalog_with_prefix(
    access_token: &str,
    existing_snapshots: &HashMap<String, String>,
    playlist_id_prefix: &str,
) -> Result<CloudSyncReport, SpotifyWebSyncError> {
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;

    let profile_val = call_pathfinder(
        &agent,
        access_token,
        &mut client_token,
        "profileAttributes",
        HASH_PROFILE_ATTRIBUTES,
        json!({}),
    )?;
    let display_name = parse_profile_display_name(&profile_val);
    let account_id = parse_profile_user_id(&profile_val);

    let mut liked_tracks = Vec::new();
    let mut liked_ids = HashSet::new();
    let mut rate_limited_skipped = 0usize;
    for page in 0..40_usize {
        thread::sleep(Duration::from_millis(140));
        let offset = page * 50;
        let liked_val = match call_pathfinder(
            &agent,
            access_token,
            &mut client_token,
            "fetchLibraryTracks",
            HASH_FETCH_LIBRARY_TRACKS,
            json!({ "offset": offset, "limit": 50 }),
        ) {
            Ok(v) => v,
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(err) if page == 0 => return Err(err),
            Err(_) => {
                // Mark sync incomplete so callers do not destructively prune Liked Songs beyond page 1.
                rate_limited_skipped += 1;
                break;
            }
        };
        let (batch, total_count, raw_len) = parse_library_tracks_page(&liked_val);
        for track in batch {
            if let Some(sid) = &track.spotify_id {
                liked_ids.insert(sid.clone());
            }
            liked_tracks.push(track);
        }
        let has_more = raw_len == 50 && total_count.is_none_or(|tot| offset + raw_len < tot);
        if liked_tracks.len() >= 2_000 || page == 39 {
            if has_more {
                rate_limited_skipped += 1;
            }
            break;
        }
        if !has_more {
            break;
        }
    }

    let mut stubs: Vec<PathfinderPlaylistStub> = Vec::new();
    let mut playlists_list_complete = true;
    let mut seen_pl_ids: HashSet<String> = HashSet::new();
    let mut folder_queue: VecDeque<Option<String>> = VecDeque::new();
    folder_queue.push_back(None);
    let mut seen_folders: HashSet<String> = HashSet::new();
    while let Some(folder_uri) = folder_queue.pop_front() {
        let is_root = folder_uri.is_none();
        for page in 0..20_usize {
            thread::sleep(Duration::from_millis(140));
            let offset = page * 50;
            let library_val = match call_pathfinder(
                &agent,
                access_token,
                &mut client_token,
                "libraryV3",
                HASH_LIBRARY_V3,
                json!({
                    "filters": ["Playlists"],
                    "order": null,
                    "textFilter": "",
                    "features": ["LIKED_SONGS", "YOUR_EPISODES_V2", "PRERELEASES", "EVENTS"],
                    "limit": 50,
                    "offset": offset,
                    "flatten": is_root,
                    "expandedFolders": [],
                    "folderUri": folder_uri,
                    "includeFoldersWhenFlattening": false
                }),
            ) {
                Ok(v) => v,
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(err) if is_root && page == 0 => return Err(err),
                Err(_) => {
                    // Mark playlist listing incomplete so callers do not delete playlists beyond this page.
                    rate_limited_skipped += 1;
                    playlists_list_complete = false;
                    break;
                }
            };
            let raw_len = library_val
                .pointer("/data/me/libraryV3/items")
                .and_then(Value::as_array)
                .map_or(0, Vec::len);
            let total_lib = library_val
                .pointer("/data/me/libraryV3/totalCount")
                .and_then(Value::as_u64)
                .map(|n| n as usize);
            for stub in parse_library_playlists(&library_val) {
                if seen_pl_ids.insert(stub.id.clone()) {
                    stubs.push(stub);
                }
            }
            for f_uri in parse_library_folder_uris(&library_val) {
                if !seen_folders.contains(&f_uri) {
                    if seen_folders.len() < 30 {
                        seen_folders.insert(f_uri.clone());
                        folder_queue.push_back(Some(f_uri));
                    } else {
                        playlists_list_complete = false;
                    }
                }
            }
            if page == 19 && raw_len == 50 && total_lib.is_none_or(|tot| offset + raw_len < tot) {
                rate_limited_skipped += 1;
                playlists_list_complete = false;
            }
            if raw_len < 50 || total_lib.is_some_and(|tot| offset + raw_len >= tot) {
                break;
            }
        }
    }

    let mut playlists = Vec::with_capacity(stubs.len());
    // Pre-populate ALL discovered stubs before the per-playlist fetch loop so an early HTTP 429
    // break never omits unfetched stubs and causes callers to destructively prune them.
    let active_playlist_ids: Vec<String> = stubs
        .iter()
        .map(|s| format!("{playlist_id_prefix}{}", s.id))
        .collect();
    let mut etag_skipped = 0usize;
    let total_stubs = stubs.len();
    let mut fetch_429_retries = 0usize;
    let mut public_fallback_attempts = 0usize;

    for (idx, stub) in stubs.into_iter().enumerate() {
        let local_key = format!("{playlist_id_prefix}{}", stub.id);
        if let Some(rev) = stub.revision_id.as_deref()
            && existing_snapshots
                .get(&local_key)
                .is_some_and(|local| local.trim() == rev)
        {
            etag_skipped += 1;
            continue;
        }
        thread::sleep(Duration::from_millis(160));
        let mut pl_res = call_pathfinder(
            &agent,
            access_token,
            &mut client_token,
            "fetchPlaylist",
            HASH_FETCH_PLAYLIST,
            json!({
                "uri": stub.uri,
                "offset": 0,
                "limit": 100,
                "enableWatchFeedEntrypoint": false
            }),
        );
        if matches!(
            &pl_res,
            Err(SpotifyWebSyncError::FallbackToRest(msg)) if msg.contains("HTTP 429")
        ) && fetch_429_retries < 3
        {
            fetch_429_retries += 1;
            thread::sleep(Duration::from_millis(2200));
            pl_res = call_pathfinder(
                &agent,
                access_token,
                &mut client_token,
                "fetchPlaylist",
                HASH_FETCH_PLAYLIST,
                json!({
                    "uri": stub.uri,
                    "offset": 0,
                    "limit": 100,
                    "enableWatchFeedEntrypoint": false
                }),
            );
        }
        let pl_val = match pl_res {
            Ok(v) => {
                let bad_node = matches!(
                    v.pointer("/data/playlistV2/__typename")
                        .and_then(Value::as_str),
                    Some("NotFound" | "GenericError" | "RestrictedContent")
                );
                if bad_node {
                    if public_fallback_attempts < 5 {
                        public_fallback_attempts += 1;
                        let pub_url = format!("https://open.spotify.com/playlist/{}", stub.id);
                        if let Ok((mut pub_pl, mut pub_tracks)) =
                            crate::public_sync::import_spotify_public_url(&pub_url)
                            && !pub_tracks.is_empty()
                        {
                            pub_pl.id = local_key;
                            pub_pl.description = stub.description;
                            if pub_pl.name.trim().is_empty() || pub_pl.name == "Spotify Playlist" {
                                pub_pl.name = stub.name;
                            }
                            if pub_pl.thumbnail_url.is_none() {
                                pub_pl.thumbnail_url = stub.thumbnail_url;
                            }
                            for t in &mut pub_tracks {
                                if let Some(sid) = t.spotify_id.as_deref() {
                                    t.id = format!("spotify:{sid}");
                                    t.liked = liked_ids.contains(sid);
                                }
                            }
                            pub_pl.etag = None;
                            pub_pl.track_count = pub_tracks.len();
                            playlists.push(SyncedPlaylistBundle {
                                playlist: pub_pl,
                                tracks: pub_tracks,
                            });
                            continue;
                        }
                    }
                    rate_limited_skipped += 1;
                    continue;
                }
                v
            }
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(SpotifyWebSyncError::FallbackToRest(msg)) if msg.contains("HTTP 429") => {
                rate_limited_skipped += total_stubs.saturating_sub(idx);
                break;
            }
            Err(_) => {
                if public_fallback_attempts < 5 {
                    public_fallback_attempts += 1;
                    let pub_url = format!("https://open.spotify.com/playlist/{}", stub.id);
                    if let Ok((mut pub_pl, mut pub_tracks)) =
                        crate::public_sync::import_spotify_public_url(&pub_url)
                        && !pub_tracks.is_empty()
                    {
                        pub_pl.id = local_key;
                        pub_pl.description = stub.description;
                        if pub_pl.name.trim().is_empty() || pub_pl.name == "Spotify Playlist" {
                            pub_pl.name = stub.name;
                        }
                        if pub_pl.thumbnail_url.is_none() {
                            pub_pl.thumbnail_url = stub.thumbnail_url;
                        }
                        for t in &mut pub_tracks {
                            if let Some(sid) = t.spotify_id.as_deref() {
                                t.id = format!("spotify:{sid}");
                                t.liked = liked_ids.contains(sid);
                            }
                        }
                        pub_pl.etag = None;
                        pub_pl.track_count = pub_tracks.len();
                        playlists.push(SyncedPlaylistBundle {
                            playlist: pub_pl,
                            tracks: pub_tracks,
                        });
                        continue;
                    }
                }
                rate_limited_skipped += 1;
                continue;
            }
        };
        let mut bundle = parse_playlist_v2_bundle(&stub, &pl_val, &liked_ids);
        bundle.playlist.id = local_key;
        let first_node = pl_val.pointer("/data/playlistV2").unwrap_or(&pl_val);
        let first_raw_count = first_node
            .pointer("/content/items")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        let total_pl_tracks = first_node
            .pointer("/content/totalCount")
            .and_then(Value::as_u64)
            .map(|n| n as usize);

        if first_raw_count >= 100 && total_pl_tracks.is_none_or(|tot| tot > 100) {
            let mut partial_page_failed = false;
            for page in 1..20_usize {
                let offset = page * 100;
                if total_pl_tracks.is_some_and(|tot| offset >= tot) {
                    break;
                }
                thread::sleep(Duration::from_millis(140));
                let next_val = match call_pathfinder(
                    &agent,
                    access_token,
                    &mut client_token,
                    "fetchPlaylist",
                    HASH_FETCH_PLAYLIST,
                    json!({
                        "uri": stub.uri,
                        "offset": offset,
                        "limit": 100,
                        "enableWatchFeedEntrypoint": false
                    }),
                ) {
                    Ok(v) => v,
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        return Err(SpotifyWebSyncError::AuthExpired);
                    }
                    Err(_) => {
                        partial_page_failed = true;
                        break;
                    }
                };
                let next_node = next_val.pointer("/data/playlistV2").unwrap_or(&next_val);
                let (more_tracks, _, raw_count) = parse_playlist_v2_items(next_node, &liked_ids);
                bundle.tracks.extend(more_tracks);
                if raw_count < 100 || total_pl_tracks.is_some_and(|tot| offset + raw_count >= tot) {
                    break;
                }
            }
            if partial_page_failed {
                // Do not persist revision snapshot on partial playlist pagination so next sync fetches missing pages.
                bundle.playlist.etag = None;
            }
            bundle.playlist.track_count = bundle.tracks.len();
        }
        playlists.push(bundle);
    }

    Ok(CloudSyncReport {
        display_name,
        account_id,
        liked_tracks,
        playlists,
        etag_skipped,
        rate_limited_skipped,
        playlists_list_complete,
        active_playlist_ids,
    })
}

fn strip_html_tags(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut in_tag = false;
    for ch in raw.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => in_tag = false,
            _ if !in_tag => out.push(ch),
            _ => {}
        }
    }
    out.replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#x27;", "'")
        .replace("&#39;", "'")
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

fn strip_radio_suffix(title: &str) -> String {
    let trimmed = title.trim();
    for suffix in [" Radio", " radio", " RADIO"] {
        if let Some(base) = trimmed.strip_suffix(suffix) {
            let clean = base.trim();
            if !clean.is_empty() {
                return clean.to_string();
            }
        }
    }
    trimmed.to_string()
}

fn extract_station_from_home_item(item: &Value) -> Option<SpotifyStationCard> {
    let content = item
        .get("content")
        .or_else(|| item.get("item"))
        .unwrap_or(item);
    let data = content.get("data").unwrap_or(content);
    let typename = data.get("__typename").and_then(Value::as_str);
    if let Some(tn) = typename
        && tn != "Playlist"
        && tn != "PlaylistResponseWrapper"
    {
        return None;
    }
    let uri = item
        .get("uri")
        .or_else(|| content.get("_uri"))
        .or_else(|| content.get("uri"))
        .or_else(|| data.get("uri"))
        .and_then(Value::as_str)?
        .trim();
    let playlist_id = uri.strip_prefix("spotify:playlist:")?.trim();
    if playlist_id.is_empty()
        || playlist_id.len() > 64
        || !playlist_id.bytes().all(|b| b.is_ascii_alphanumeric())
    {
        return None;
    }
    let title = data
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();
    let subtitle = data
        .get("description")
        .and_then(Value::as_str)
        .map(strip_html_tags)
        .unwrap_or_default();
    let thumbnail_url = pick_best_cover_url(data.pointer("/images/items/0/sources"))
        .or_else(|| pick_best_cover_url(data.pointer("/coverArt/sources")));
    let display_name = strip_radio_suffix(&title);
    Some(SpotifyStationCard {
        playlist_id: playlist_id.to_string(),
        title,
        display_name,
        subtitle,
        thumbnail_url,
    })
}

fn section_title_of(section: &Value) -> String {
    section
        .pointer("/data/title/transformedLabel")
        .or_else(|| section.pointer("/data/title/text"))
        .or_else(|| section.pointer("/data/title"))
        .or_else(|| section.pointer("/title/transformedLabel"))
        .or_else(|| section.pointer("/title/text"))
        .or_else(|| section.get("title"))
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("")
        .to_string()
}

fn is_radio_station_section_title(title: &str) -> bool {
    ferric_core::text::contains_ascii_icase(title, "recommended station")
        || ferric_core::text::contains_ascii_icase(title, "stasiun")
        || ferric_core::text::contains_ascii_icase(title, "radio station")
        || title.eq_ignore_ascii_case("stations")
        || ferric_core::text::contains_ascii_icase(title, "popular radio")
        || ferric_core::text::contains_ascii_icase(title, "recommended radio")
}

fn is_radio_station_card(card: &SpotifyStationCard) -> bool {
    card.playlist_id.starts_with("37i9dQZF1E4")
        || card.playlist_id.starts_with("37i9dQZF1E8")
        || ferric_core::text::ends_with_ascii_icase(&card.title, " radio")
        || ferric_core::text::starts_with_ascii_icase(&card.subtitle, "with ")
}

fn parse_home_recommended_stations(val: &Value) -> Vec<SpotifyStationCard> {
    let Some(sections) = val
        .pointer("/data/home/sectionContainer/sections/items")
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };

    let mut out = Vec::new();
    let mut seen = HashSet::new();

    // Pass 1: Dedicated "Recommended Stations" / "Popular Radio" sections returned by Spotify Home.
    for section in sections {
        let title = section_title_of(section);
        if !is_radio_station_section_title(&title) {
            continue;
        }
        let Some(items) = section
            .pointer("/sectionItems/items")
            .and_then(Value::as_array)
        else {
            continue;
        };
        for item in items {
            if let Some(card) = extract_station_from_home_item(item)
                && seen.insert(card.playlist_id.clone())
            {
                out.push(card);
                if out.len() >= 10 {
                    return out;
                }
            }
        }
    }

    // Pass 2: Any other Spotify Home shelf containing Radio Station playlists (`37i9dQZF1E4/8` or `"* Radio"`),
    // ensuring localized Spotify accounts still populate authentic Recommended Stations.
    for section in sections {
        let Some(items) = section
            .pointer("/sectionItems/items")
            .and_then(Value::as_array)
        else {
            continue;
        };
        for item in items {
            if let Some(card) = extract_station_from_home_item(item)
                && is_radio_station_card(&card)
                && seen.insert(card.playlist_id.clone())
            {
                out.push(card);
                if out.len() >= 10 {
                    return out;
                }
            }
        }
    }

    out
}

fn is_non_music_home_typename(tn: &str) -> bool {
    matches!(
        tn,
        "Podcast"
            | "PodcastResponseWrapper"
            | "Episode"
            | "EpisodeResponseWrapper"
            | "Audiobook"
            | "AudiobookResponseWrapper"
            | "Chapter"
            | "Course"
            | "Show"
            | "NotFound"
            | "GenericError"
            | "RestrictedContent"
            | "UnknownType"
    )
}

fn is_valid_spotify_base62_id(id: &str) -> bool {
    !id.is_empty() && id.len() <= 64 && id.bytes().all(|b| b.is_ascii_alphanumeric())
}

fn unwrap_home_item_data(item: &Value) -> (&Value, &Value) {
    let content = item
        .get("content")
        .or_else(|| item.get("item"))
        .unwrap_or(item);
    let mut data = content.get("data").unwrap_or(content);
    if let Some(tn) = data.get("__typename").and_then(Value::as_str)
        && tn.ends_with("ResponseWrapper")
        && let Some(inner) = data.get("data")
    {
        data = inner;
    }
    (content, data)
}

fn extract_home_card_from_item(item: &Value) -> Option<SpotifyHomeCard> {
    let (content, data) = unwrap_home_item_data(item);
    if let Some(tn) = data.get("__typename").and_then(Value::as_str)
        && is_non_music_home_typename(tn)
    {
        return None;
    }
    let uri = item
        .get("uri")
        .or_else(|| content.get("_uri"))
        .or_else(|| content.get("uri"))
        .or_else(|| data.get("uri"))
        .or_else(|| data.get("_uri"))
        .and_then(Value::as_str)?
        .trim();

    let (kind, raw_id, browse_prefix, default_sub) =
        if let Some(pid) = uri.strip_prefix("spotify:playlist:") {
            (
                SpotifyHomeCardKind::Playlist,
                pid.trim(),
                "sp:playlist:",
                "Playlist",
            )
        } else if let Some(aid) = uri.strip_prefix("spotify:album:") {
            (SpotifyHomeCardKind::Album, aid.trim(), "sp:album:", "Album")
        } else if let Some(art_id) = uri.strip_prefix("spotify:artist:") {
            (
                SpotifyHomeCardKind::Artist,
                art_id.trim(),
                "sp:artist:",
                "Artist",
            )
        } else {
            let tid = uri.strip_prefix("spotify:track:")?;
            (SpotifyHomeCardKind::Track, tid.trim(), "spotify:", "Song")
        };
    if !is_valid_spotify_base62_id(raw_id) {
        return None;
    }

    let title = data
        .get("name")
        .or_else(|| data.pointer("/profile/name"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();

    let subtitle = match kind {
        SpotifyHomeCardKind::Playlist => data
            .get("description")
            .and_then(Value::as_str)
            .map(strip_html_tags)
            .filter(|s| !s.is_empty())
            .or_else(|| {
                data.pointer("/ownerV2/data/name")
                    .and_then(Value::as_str)
                    .map(|o| format!("By {o}"))
            })
            .unwrap_or_else(|| default_sub.to_string()),
        SpotifyHomeCardKind::Album => {
            let art = extract_artists_from_node(data);
            if art == "Unknown Artist" {
                default_sub.to_string()
            } else {
                art
            }
        }
        SpotifyHomeCardKind::Artist => "Artist".to_string(),
        SpotifyHomeCardKind::Track => extract_artists_from_node(data),
    };

    let thumbnail_url = pick_best_cover_url(data.pointer("/images/items/0/sources"))
        .or_else(|| pick_best_cover_url(data.pointer("/coverArt/sources")))
        .or_else(|| pick_best_cover_url(data.pointer("/visuals/avatarImage/sources")))
        .or_else(|| pick_best_cover_url(data.pointer("/albumOfTrack/coverArt/sources")));

    let browse_id = format!("{browse_prefix}{raw_id}");
    Some(SpotifyHomeCard {
        id: browse_id.clone(),
        title,
        subtitle,
        kind,
        browse_id,
        thumbnail_url,
    })
}

fn is_podcast_only_section_title(title: &str) -> bool {
    let lower = title.to_ascii_lowercase();
    lower.contains("podcast")
        || lower.contains("episode")
        || lower.contains("audiobook")
        || lower.contains("talk show")
        || lower.contains("siniar")
}

/// Parse the full personalized Spotify Home feed (Shortcuts / Jump Back In, Made For You,
/// Daily Mixes, Popular Albums/Artists, Recently Played, Recommended Stations) from Pathfinder `home`.
pub fn parse_spotify_rich_home(val: &Value) -> SpotifyRichHome {
    let stations = parse_home_recommended_stations(val);
    let Some(sections) = val
        .pointer("/data/home/sectionContainer/sections/items")
        .and_then(Value::as_array)
    else {
        return SpotifyRichHome {
            shortcuts: Vec::new(),
            shelves: Vec::new(),
            stations,
        };
    };

    let mut shortcuts = Vec::new();
    let mut shortcut_seen = HashSet::new();
    let mut shelves = Vec::new();
    let mut shelf_titles_seen = HashSet::new();

    for section in sections {
        let section_typename = section
            .pointer("/data/__typename")
            .and_then(Value::as_str)
            .unwrap_or("");
        let title = section_title_of(section);
        let Some(items) = section
            .pointer("/sectionItems/items")
            .and_then(Value::as_array)
        else {
            continue;
        };

        if section_typename == "HomeShortsSectionData" {
            for item in items {
                if let Some(card) = extract_home_card_from_item(item)
                    && shortcut_seen.insert(card.id.clone())
                {
                    shortcuts.push(card);
                    if shortcuts.len() >= 10 {
                        break;
                    }
                }
            }
            continue;
        }

        if title.is_empty()
            || is_podcast_only_section_title(&title)
            || is_radio_station_section_title(&title)
        {
            continue;
        }

        let mut cards = Vec::new();
        let mut card_seen = HashSet::new();
        for item in items {
            if let Some(card) = extract_home_card_from_item(item)
                && card_seen.insert(card.id.clone())
            {
                cards.push(card);
                if cards.len() >= 12 {
                    break;
                }
            }
        }
        if cards.len() >= 2 && shelf_titles_seen.insert(title.to_ascii_lowercase()) {
            shelves.push(SpotifyHomeShelf { title, cards });
            if shelves.len() >= 14 {
                break;
            }
        }
    }

    SpotifyRichHome {
        shortcuts,
        shelves,
        stations,
    }
}

/// Fetch the signed-in user's complete Spotify BaRT Home feed (Shortcuts, Made For You,
/// Daily Mixes, Popular Albums/Artists, Recommended Stations) in one cached Pathfinder call.
pub fn fetch_spotify_rich_home(
    access_token: &str,
    force_refresh: bool,
) -> Result<SpotifyRichHome, SpotifyWebSyncError> {
    let fp = spotify_token_fingerprint(access_token);
    if !force_refresh {
        let lock = SPOTIFY_HOME_CACHE.get_or_init(|| Mutex::new(None));
        let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        if let Some((cached_fp, at, home)) = guard.as_ref()
            && *cached_fp == fp
            && at.elapsed() < SPOTIFY_HOME_CACHE_TTL
        {
            return Ok(home.clone());
        }
    }

    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let val = call_pathfinder(
        &agent,
        access_token,
        &mut client_token,
        "home",
        HASH_HOME,
        json!({
            "timeZone": "Asia/Jakarta",
            "sp_t": "",
            "facet": "",
            "sectionItemsLimit": 12,
            "includeHomeChapterVideoCards": false,
            "homeEndUserIntegration": "INTEGRATION_WEB_PLAYER",
            "includeEpisodeContentRatingsV2": false
        }),
    )?;
    let rich = parse_spotify_rich_home(&val);
    if !rich.shortcuts.is_empty() || !rich.shelves.is_empty() || !rich.stations.is_empty() {
        let lock = SPOTIFY_HOME_CACHE.get_or_init(|| Mutex::new(None));
        let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        *guard = Some((fp, Instant::now(), rich.clone()));
    }
    Ok(rich)
}

/// Fetch the signed-in user's personalized Spotify "Recommended Stations" shelf directly from
/// Spotify's Pathfinder `home` GraphQL endpoint (sharing the cached Home response).
pub fn fetch_spotify_recommended_stations(
    access_token: &str,
) -> Result<Vec<SpotifyStationCard>, SpotifyWebSyncError> {
    let rich = fetch_spotify_rich_home(access_token, false)?;
    Ok(rich.stations)
}

fn map_rest_spotify_track_value(item: &Value, liked_ids: &HashSet<String>) -> Option<Track> {
    let t = item.get("track").unwrap_or(item);
    let sid = t
        .get("id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| is_valid_spotify_base62_id(s))?
        .to_string();
    let title = t
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())?
        .to_string();
    let artist = t
        .get("artists")
        .and_then(Value::as_array)
        .map(|arr| {
            arr.iter()
                .filter_map(|a| a.get("name").and_then(Value::as_str).map(str::trim))
                .filter(|s| !s.is_empty())
                .collect::<Vec<_>>()
                .join(", ")
        })
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "Unknown Artist".to_string());
    let album = t
        .pointer("/album/name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Spotify")
        .to_string();
    let duration_ms = t.get("duration_ms").and_then(Value::as_u64).unwrap_or(0);
    let thumbnail_url = pick_best_cover_url(t.pointer("/album/images"));
    let isrc = t
        .pointer("/external_ids/isrc")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(ToOwned::to_owned);
    let liked = liked_ids.contains(&sid);
    Some(Track {
        id: format!("spotify:{sid}"),
        title,
        artist,
        album,
        duration_ms,
        path: None,
        source: TrackSource::Spotify,
        codec: "OGG".to_string(),
        sample_rate: 44_100,
        bit_depth: 16,
        bitrate_kbps: 320,
        isrc,
        spotify_id: Some(sid),
        youtube_video_id: None,
        thumbnail_url,
        replay_gain_db: 0,
        liked,
    })
}

/// Fetch a Spotify album's full tracklist by album ID (Web API `/v1/albums/{id}` with public fallback).
pub fn fetch_spotify_album_by_id(
    access_token: &str,
    album_id: &str,
    liked_ids: &HashSet<String>,
) -> Result<SyncedPlaylistBundle, SpotifyWebSyncError> {
    let aid = album_id
        .trim()
        .strip_prefix("sp:album:")
        .or_else(|| album_id.trim().strip_prefix("spotify:album:"))
        .unwrap_or(album_id.trim());
    if !is_valid_spotify_base62_id(aid) {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Invalid Spotify album ID".to_string(),
        ));
    }

    if !is_spotify_rest_in_429_cooldown() {
        let agent = pathfinder_agent();
        let mut client_token = fetch_client_token(&agent).unwrap_or_default();
        let url = format!("https://api.spotify.com/v1/albums/{aid}?market=from_token");
        let val_opt =
            match spotify_rest_json(&agent, "GET", &url, access_token, &mut client_token, None) {
                Ok(v) => Some(v),
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(_) => None,
            };
        if let Some(val) = val_opt {
            let album_name = val
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("Spotify Album")
                .to_string();
            let cover = pick_best_cover_url(val.get("images"));
            let album_artists = val
                .get("artists")
                .and_then(Value::as_array)
                .map(|arr| {
                    arr.iter()
                        .filter_map(|a| a.get("name").and_then(Value::as_str).map(str::trim))
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                        .join(", ")
                })
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "Spotify".to_string());
            let mut tracks = Vec::new();
            if let Some(items) = val.pointer("/tracks/items").and_then(Value::as_array) {
                for item in items {
                    let Some(sid) = item
                        .get("id")
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|s| is_valid_spotify_base62_id(s))
                    else {
                        continue;
                    };
                    let title = item
                        .get("name")
                        .and_then(Value::as_str)
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .unwrap_or("Untitled Track")
                        .to_string();
                    let artist = item
                        .get("artists")
                        .and_then(Value::as_array)
                        .map(|arr| {
                            arr.iter()
                                .filter_map(|a| {
                                    a.get("name").and_then(Value::as_str).map(str::trim)
                                })
                                .filter(|s| !s.is_empty())
                                .collect::<Vec<_>>()
                                .join(", ")
                        })
                        .filter(|s| !s.is_empty())
                        .unwrap_or_else(|| album_artists.clone());
                    let duration_ms = item.get("duration_ms").and_then(Value::as_u64).unwrap_or(0);
                    tracks.push(Track {
                        id: format!("spotify:{sid}"),
                        title,
                        artist,
                        album: album_name.clone(),
                        duration_ms,
                        path: None,
                        source: TrackSource::Spotify,
                        codec: "OGG".to_string(),
                        sample_rate: 44_100,
                        bit_depth: 16,
                        bitrate_kbps: 320,
                        isrc: None,
                        spotify_id: Some(sid.to_string()),
                        youtube_video_id: None,
                        thumbnail_url: cover.clone(),
                        replay_gain_db: 0,
                        liked: liked_ids.contains(sid),
                    });
                }
            }
            if !tracks.is_empty() {
                let track_count = tracks.len();
                return Ok(SyncedPlaylistBundle {
                    playlist: Playlist {
                        id: format!("sp:album:{aid}"),
                        name: album_name,
                        source: TrackSource::Spotify,
                        etag: None,
                        track_count,
                        description: format!("Album · {album_artists}"),
                        thumbnail_url: cover,
                    },
                    tracks,
                });
            }
        }
    }

    let pub_url = format!("https://open.spotify.com/album/{aid}");
    let (mut pl, mut tracks) = crate::public_sync::import_spotify_public_url(&pub_url)
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(e.to_string()))?;
    for t in &mut tracks {
        if let Some(sid) = t.spotify_id.as_deref() {
            t.id = format!("spotify:{sid}");
            t.liked = liked_ids.contains(sid);
        }
    }
    let album_artists = tracks
        .first()
        .map(|t| t.artist.trim())
        .filter(|s| !s.is_empty())
        .unwrap_or("Spotify");
    pl.id = format!("sp:album:{aid}");
    pl.description = format!("Album · {album_artists}");
    pl.track_count = tracks.len();
    Ok(SyncedPlaylistBundle {
        playlist: pl,
        tracks,
    })
}

/// Fetch a Spotify artist's profile & top tracks by artist ID.
pub fn fetch_spotify_artist_top_tracks(
    access_token: &str,
    artist_id: &str,
    liked_ids: &HashSet<String>,
) -> Result<SyncedPlaylistBundle, SpotifyWebSyncError> {
    let aid = artist_id
        .trim()
        .strip_prefix("sp:artist:")
        .or_else(|| artist_id.trim().strip_prefix("spotify:artist:"))
        .unwrap_or(artist_id.trim());
    if !is_valid_spotify_base62_id(aid) {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Invalid Spotify artist ID".to_string(),
        ));
    }

    if !is_spotify_rest_in_429_cooldown() {
        let agent = pathfinder_agent();
        let mut client_token = fetch_client_token(&agent).unwrap_or_default();
        let meta_url = format!("https://api.spotify.com/v1/artists/{aid}");
        let meta = match spotify_rest_json(
            &agent,
            "GET",
            &meta_url,
            access_token,
            &mut client_token,
            None,
        ) {
            Ok(v) => Some(v),
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(_) => None,
        };
        let name = meta
            .as_ref()
            .and_then(|v| v.get("name").and_then(Value::as_str))
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or("Artist")
            .to_string();
        let cover = meta
            .as_ref()
            .and_then(|v| pick_best_cover_url(v.get("images")));
        let top_url =
            format!("https://api.spotify.com/v1/artists/{aid}/top-tracks?market=from_token");
        let top_val_opt = match spotify_rest_json(
            &agent,
            "GET",
            &top_url,
            access_token,
            &mut client_token,
            None,
        ) {
            Ok(v) => Some(v),
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(_) => None,
        };
        if let Some(top_val) = top_val_opt {
            let mut tracks = Vec::new();
            if let Some(arr) = top_val.get("tracks").and_then(Value::as_array) {
                for item in arr {
                    if let Some(t) = map_rest_spotify_track_value(item, liked_ids) {
                        tracks.push(t);
                    }
                }
            }
            if !tracks.is_empty() {
                let track_count = tracks.len();
                return Ok(SyncedPlaylistBundle {
                    playlist: Playlist {
                        id: format!("sp:artist:{aid}"),
                        name,
                        source: TrackSource::Spotify,
                        etag: None,
                        track_count,
                        description: format!("Artist · {track_count} top tracks"),
                        thumbnail_url: cover,
                    },
                    tracks,
                });
            }
        }
    }

    let pub_url = format!("https://open.spotify.com/artist/{aid}");
    let (mut pl, mut tracks) = crate::public_sync::import_spotify_public_url(&pub_url)
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(e.to_string()))?;
    for t in &mut tracks {
        if let Some(sid) = t.spotify_id.as_deref() {
            t.id = format!("spotify:{sid}");
            t.liked = liked_ids.contains(sid);
        }
    }
    pl.id = format!("sp:artist:{aid}");
    pl.track_count = tracks.len();
    Ok(SyncedPlaylistBundle {
        playlist: pl,
        tracks,
    })
}

fn parse_seed_to_playlist_id(val: &Value) -> Option<String> {
    if let Some(items) = val.get("mediaItems").and_then(Value::as_array) {
        for item in items {
            if let Some(uri) = item.get("uri").and_then(Value::as_str)
                && let Some(pid) = clean_spotify_playlist_id(uri)
            {
                return Some(pid.to_string());
            }
        }
    }
    for ptr in ["/uri", "/playlist/uri", "/playlistUri"] {
        if let Some(uri) = val.pointer(ptr).and_then(Value::as_str)
            && let Some(pid) = clean_spotify_playlist_id(uri)
        {
            return Some(pid.to_string());
        }
    }
    None
}

fn parse_radio_apollo_track_ids(val: &Value) -> Vec<String> {
    let mut out = Vec::new();
    let mut seen = HashSet::new();
    if let Some(tracks) = val.get("tracks").and_then(Value::as_array) {
        for entry in tracks {
            let uri = entry
                .get("uri")
                .or_else(|| entry.pointer("/original_track/uri"))
                .and_then(Value::as_str)
                .unwrap_or("")
                .trim();
            if let Some(sid) = uri.strip_prefix("spotify:track:")
                && is_valid_spotify_base62_id(sid)
                && seen.insert(sid.to_string())
            {
                out.push(sid.to_string());
            }
        }
    }
    out
}

fn resolve_spotify_track_id_for_seed(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    track: &Track,
) -> Result<Option<String>, SpotifyWebSyncError> {
    if let Some(sid) = track
        .spotify_id
        .as_deref()
        .map(str::trim)
        .filter(|s| is_valid_spotify_base62_id(s))
    {
        return Ok(Some(sid.to_string()));
    }
    if let Some(sid) = track
        .id
        .strip_prefix("spotify:track:")
        .or_else(|| track.id.strip_prefix("sp:track:"))
        .or_else(|| track.id.strip_prefix("spotify:"))
        .map(str::trim)
        .filter(|s| is_valid_spotify_base62_id(s))
    {
        return Ok(Some(sid.to_string()));
    }
    if is_spotify_rest_in_429_cooldown() {
        return Ok(None);
    }
    let clean_title = track.title.trim();
    let clean_artist = track.artist.trim();
    if clean_title.is_empty() {
        return Ok(None);
    }
    let q = if clean_artist.is_empty() || clean_artist.eq_ignore_ascii_case("Unknown Artist") {
        clean_title.to_string()
    } else {
        format!("{clean_title} {clean_artist}")
    };
    let url = format!(
        "https://api.spotify.com/v1/search?q={}&type=track&limit=3&market=from_token",
        percent_encode_query(&q)
    );
    let val = match spotify_rest_json(agent, "GET", &url, access_token, client_token, None) {
        Ok(v) => v,
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Err(_) => return Ok(None),
    };
    Ok(val
        .pointer("/tracks/items/0/id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| is_valid_spotify_base62_id(s))
        .map(ToOwned::to_owned))
}

/// Fetch authentic Spotify Song Radio / Autoplay tracks for any seed track.
/// Tier 1: `spclient` `inspiredby-mix/v2/seed_to_playlist` -> Pathfinder `fetchPlaylist` (50 tracks).
/// Tier 2: `spclient` `radio-apollo/v3/stations` -> REST `/v1/tracks` hydration.
pub fn fetch_spotify_radio_for_track(
    access_token: &str,
    track: &Track,
    exclude_spotify_ids: &[String],
    liked_ids: &HashSet<String>,
    limit: usize,
) -> Result<Vec<Track>, SpotifyWebSyncError> {
    let cap = limit.clamp(1, 50);
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent).unwrap_or_default();
    let Some(seed_sid) =
        resolve_spotify_track_id_for_seed(&agent, access_token, &mut client_token, track)?
    else {
        return Ok(Vec::new());
    };

    let mut excluded: HashSet<String> = exclude_spotify_ids
        .iter()
        .map(|s| s.trim().to_string())
        .collect();
    excluded.insert(seed_sid.clone());

    // Tier 1: Spotify's official Song Radio seed -> playlist endpoint
    for host in [
        "https://spclient.wg.spotify.com",
        "https://guc-spclient.spotify.com",
    ] {
        let url = format!(
            "{host}/inspiredby-mix/v2/seed_to_playlist/spotify:track:{seed_sid}?response-format=json"
        );
        for attempt in 0..2 {
            let mut req = agent
                .get(&url)
                .header("Authorization", &format!("Bearer {access_token}"))
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", SPOTIFY_WEB_UA);
            if !client_token.is_empty() {
                req = req.header("client-token", client_token.as_str());
            }
            let Ok(resp) = req.call() else {
                break;
            };
            let status = resp.status().as_u16();
            if status == 401 {
                return Err(SpotifyWebSyncError::AuthExpired);
            }
            if status == 403 && attempt == 0 {
                invalidate_cached_client_token();
                if let Ok(fresh) = fetch_client_token(&agent) {
                    client_token = fresh;
                    continue;
                }
                break;
            }
            if status != 200 {
                break;
            }
            if let Ok(bytes) = resp
                .into_body()
                .into_with_config()
                .limit(512 * 1024)
                .read_to_vec()
                && let Ok(val) = serde_json::from_slice::<Value>(&bytes)
                && let Some(station_pid) = parse_seed_to_playlist_id(&val)
            {
                match fetch_spotify_playlist_by_id(access_token, &station_pid, liked_ids) {
                    Ok(bundle) => {
                        let mut out: Vec<Track> = bundle
                            .tracks
                            .into_iter()
                            .filter(|t| {
                                t.spotify_id
                                    .as_deref()
                                    .is_none_or(|sid| !excluded.contains(sid))
                            })
                            .take(cap)
                            .collect();
                        if !out.is_empty() {
                            out.shrink_to_fit();
                            return Ok(out);
                        }
                    }
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        return Err(SpotifyWebSyncError::AuthExpired);
                    }
                    Err(_) => {}
                }
            }
            break;
        }
    }

    // Tier 2: Spotify `radio-apollo/v3` station track URI stream + REST hydration
    let prev_param = exclude_spotify_ids
        .iter()
        .filter(|s| is_valid_spotify_base62_id(s))
        .take(12)
        .map(|s| format!("spotify:track:{s}"))
        .collect::<Vec<_>>()
        .join(",");
    for host in [
        "https://spclient.wg.spotify.com",
        "https://guc-spclient.spotify.com",
    ] {
        let mut url = format!(
            "{host}/radio-apollo/v3/stations/spotify:track:{seed_sid}?count={}&autoplay=true",
            cap.max(30)
        );
        if !prev_param.is_empty() {
            url.push_str("&prev_tracks=");
            url.push_str(&percent_encode_query(&prev_param));
        }
        let mut bytes_opt = None;
        for attempt in 0..2 {
            let mut req = agent
                .get(&url)
                .header("Authorization", &format!("Bearer {access_token}"))
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", SPOTIFY_WEB_UA);
            if !client_token.is_empty() {
                req = req.header("client-token", client_token.as_str());
            }
            let Ok(resp) = req.call() else {
                break;
            };
            let status = resp.status().as_u16();
            if status == 401 {
                return Err(SpotifyWebSyncError::AuthExpired);
            }
            if status == 403 && attempt == 0 {
                invalidate_cached_client_token();
                if let Ok(fresh) = fetch_client_token(&agent) {
                    client_token = fresh;
                    continue;
                }
                break;
            }
            if status != 200 {
                break;
            }
            if let Ok(bytes) = resp
                .into_body()
                .into_with_config()
                .limit(1024 * 1024)
                .read_to_vec()
            {
                bytes_opt = Some(bytes);
            }
            break;
        }
        let Some(bytes) = bytes_opt else {
            continue;
        };
        let Ok(val) = serde_json::from_slice::<Value>(&bytes) else {
            continue;
        };
        let track_ids: Vec<String> = parse_radio_apollo_track_ids(&val)
            .into_iter()
            .filter(|sid| !excluded.contains(sid))
            .take(cap.min(50))
            .collect();
        if track_ids.is_empty() || is_spotify_rest_in_429_cooldown() {
            break;
        }
        let ids_param = track_ids.join(",");
        let hydrate_url =
            format!("https://api.spotify.com/v1/tracks?ids={ids_param}&market=from_token");
        match spotify_rest_json(
            &agent,
            "GET",
            &hydrate_url,
            access_token,
            &mut client_token,
            None,
        ) {
            Ok(hyd) => {
                if let Some(arr) = hyd.get("tracks").and_then(Value::as_array) {
                    let out: Vec<Track> = arr
                        .iter()
                        .filter_map(|v| map_rest_spotify_track_value(v, liked_ids))
                        .take(cap)
                        .collect();
                    if !out.is_empty() {
                        return Ok(out);
                    }
                }
            }
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(_) => {}
        }
        break;
    }

    Ok(Vec::new())
}

fn primary_artist_key(artist: &str) -> String {
    artist
        .split([',', '&', ';'])
        .next()
        .unwrap_or(artist)
        .trim()
        .to_ascii_lowercase()
}

/// Weave Spotify Exploitation (recently played + short-term top tracks) and Exploration
/// (Spotify Song Radio discovery) with Spotify's BaRT ~60% Exploit / ~40% Explore cadence
/// and strict artist spacing so Quick Picks never clump one artist consecutively.
pub fn weave_spotify_bart_picks(
    mut exploit: Vec<Track>,
    mut explore: Vec<Track>,
    rotation_epoch: usize,
    limit: usize,
) -> Vec<Track> {
    let cap = limit.max(1);
    if rotation_epoch > 0 {
        if exploit.len() > 4 {
            let shift = (rotation_epoch * 3) % exploit.len();
            exploit.rotate_left(shift);
        }
        if explore.len() > 4 {
            let shift = (rotation_epoch * 5) % explore.len();
            explore.rotate_left(shift);
        }
    }

    let mut out: Vec<Track> = Vec::with_capacity(cap);
    let mut seen_ids: HashSet<String> = HashSet::new();
    let mut seen_titles: HashSet<String> = HashSet::new();
    let mut recent_artists: VecDeque<String> = VecDeque::with_capacity(3);

    let take_next = |pool: &mut Vec<Track>,
                     seen_ids: &mut HashSet<String>,
                     seen_titles: &mut HashSet<String>,
                     recent_artists: &VecDeque<String>|
     -> Option<Track> {
        // First pass: respect 2-slot artist cooldown
        for pass in 0..2 {
            let pos = pool.iter().position(|t| {
                if seen_ids.contains(&t.id) {
                    return false;
                }
                let tkey = format!(
                    "{}::{}",
                    t.title.trim().to_ascii_lowercase(),
                    primary_artist_key(&t.artist)
                );
                if seen_titles.contains(&tkey) {
                    return false;
                }
                if pass == 0 {
                    let ak = primary_artist_key(&t.artist);
                    !ak.is_empty() && !recent_artists.iter().any(|r| r == &ak)
                } else {
                    true
                }
            });
            if let Some(idx) = pos {
                let picked = pool.remove(idx);
                let tkey = format!(
                    "{}::{}",
                    picked.title.trim().to_ascii_lowercase(),
                    primary_artist_key(&picked.artist)
                );
                seen_ids.insert(picked.id.clone());
                seen_titles.insert(tkey);
                return Some(picked);
            }
        }
        None
    };

    // BaRT cadence: 3 exploit, 2 explore (~60% familiar / ~40% fresh discovery)
    let mut slot = 0usize;
    while out.len() < cap && (!exploit.is_empty() || !explore.is_empty()) {
        let prefer_explore = matches!(slot % 5, 2 | 4);
        let picked = if prefer_explore {
            take_next(
                &mut explore,
                &mut seen_ids,
                &mut seen_titles,
                &recent_artists,
            )
            .or_else(|| {
                take_next(
                    &mut exploit,
                    &mut seen_ids,
                    &mut seen_titles,
                    &recent_artists,
                )
            })
        } else {
            take_next(
                &mut exploit,
                &mut seen_ids,
                &mut seen_titles,
                &recent_artists,
            )
            .or_else(|| {
                take_next(
                    &mut explore,
                    &mut seen_ids,
                    &mut seen_titles,
                    &recent_artists,
                )
            })
        };
        let Some(track) = picked else {
            break;
        };
        let ak = primary_artist_key(&track.artist);
        if !ak.is_empty() {
            if recent_artists.len() >= 2 {
                recent_artists.pop_front();
            }
            recent_artists.push_back(ak);
        }
        out.push(track);
        slot += 1;
    }

    out
}

/// Build Spotify-parity Quick Picks from the signed-in user's real Spotify listening profile:
/// `/v1/me/player/recently-played` + `/v1/me/top/tracks?time_range=short_term` (Exploit)
/// blended with authentic Spotify Song Radio discovery (Explore) using BaRT 60/40 spacing.
pub fn fetch_spotify_quick_picks(
    access_token: &str,
    rotation_epoch: usize,
    fallback_seeds: &[Track],
    liked_ids: &HashSet<String>,
) -> Result<Vec<Track>, SpotifyWebSyncError> {
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent).unwrap_or_default();

    let mut exploit: Vec<Track> = Vec::new();
    let mut seen_exploit = HashSet::new();

    if !is_spotify_rest_in_429_cooldown() {
        match spotify_rest_json(
            &agent,
            "GET",
            "https://api.spotify.com/v1/me/player/recently-played?limit=30",
            access_token,
            &mut client_token,
            None,
        ) {
            Ok(recent_val) => {
                if let Some(items) = recent_val.get("items").and_then(Value::as_array) {
                    for item in items {
                        if let Some(t) = map_rest_spotify_track_value(item, liked_ids)
                            && seen_exploit.insert(t.id.clone())
                        {
                            exploit.push(t);
                        }
                    }
                }
            }
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(_) => {}
        }
        if !is_spotify_rest_in_429_cooldown() {
            match spotify_rest_json(
                &agent,
                "GET",
                "https://api.spotify.com/v1/me/top/tracks?time_range=short_term&limit=30",
                access_token,
                &mut client_token,
                None,
            ) {
                Ok(top_val) => {
                    if let Some(items) = top_val.get("items").and_then(Value::as_array) {
                        for item in items {
                            if let Some(t) = map_rest_spotify_track_value(item, liked_ids)
                                && seen_exploit.insert(t.id.clone())
                            {
                                exploit.push(t);
                            }
                        }
                    }
                }
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(_) => {}
            }
        }
    }

    for fb in fallback_seeds {
        if exploit.len() >= 28 {
            break;
        }
        if fb.spotify_id.is_some() && seen_exploit.insert(fb.id.clone()) {
            exploit.push(fb.clone());
        }
    }

    // Seed 1–2 Spotify Song Radios from recent/top Spotify tracks for authentic Exploration
    let mut explore: Vec<Track> = Vec::new();
    let radio_seeds: Vec<Track> = if !exploit.is_empty() {
        let mut s = exploit.clone();
        if rotation_epoch > 0 && s.len() > 2 {
            let shift = (rotation_epoch * 2) % s.len();
            s.rotate_left(shift);
        }
        s.into_iter().take(2).collect()
    } else {
        fallback_seeds
            .iter()
            .filter(|t| t.spotify_id.is_some())
            .take(2)
            .cloned()
            .collect()
    };

    let exclude_ids: Vec<String> = exploit
        .iter()
        .filter_map(|t| t.spotify_id.clone())
        .take(24)
        .collect();
    for seed in radio_seeds {
        match fetch_spotify_radio_for_track(access_token, &seed, &exclude_ids, liked_ids, 18) {
            Ok(batch) => explore.extend(batch),
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(_) => {}
        }
    }

    Ok(weave_spotify_bart_picks(
        exploit,
        explore,
        rotation_epoch,
        32,
    ))
}

/// Fetch the full tracklist (up to 2,000 songs) of any Spotify Radio Station or playlist by its
/// playlist ID / URI via Pathfinder `fetchPlaylist`, with authenticated Spotify REST `/v1/playlists/{id}`
/// fallback for algorithmic `37i9dQZF1E...` Radio / Mix playlists that Pathfinder omits.
pub fn fetch_spotify_playlist_by_id(
    access_token: &str,
    playlist_id: &str,
    liked_ids: &HashSet<String>,
) -> Result<SyncedPlaylistBundle, SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let agent = pathfinder_agent();
    let uri = format!("spotify:playlist:{pid}");

    let pathfinder_res: Result<SyncedPlaylistBundle, SpotifyWebSyncError> = (|| {
        let mut client_token = fetch_client_token(&agent)?;
        let pl_val = call_pathfinder(
            &agent,
            access_token,
            &mut client_token,
            "fetchPlaylist",
            HASH_FETCH_PLAYLIST,
            json!({
                "uri": uri,
                "offset": 0,
                "limit": 100,
                "enableWatchFeedEntrypoint": false
            }),
        )?;
        let stub = PathfinderPlaylistStub {
            id: pid.to_string(),
            uri: uri.clone(),
            name: "Spotify Playlist".to_string(),
            description: String::new(),
            revision_id: None,
            thumbnail_url: None,
        };
        let mut bundle = parse_playlist_v2_bundle(&stub, &pl_val, liked_ids);
        let first_node = pl_val.pointer("/data/playlistV2").unwrap_or(&pl_val);
        let first_raw_count = first_node
            .pointer("/content/items")
            .and_then(Value::as_array)
            .map_or(0, Vec::len);
        let total_pl_tracks = first_node
            .pointer("/content/totalCount")
            .and_then(Value::as_u64)
            .map(|n| n as usize);
        if first_raw_count >= 100 && total_pl_tracks.is_none_or(|tot| tot > 100) {
            for page in 1..20_usize {
                let offset = page * 100;
                if total_pl_tracks.is_some_and(|tot| offset >= tot) {
                    break;
                }
                thread::sleep(Duration::from_millis(140));
                let next_val = match call_pathfinder(
                    &agent,
                    access_token,
                    &mut client_token,
                    "fetchPlaylist",
                    HASH_FETCH_PLAYLIST,
                    json!({
                        "uri": uri,
                        "offset": offset,
                        "limit": 100,
                        "enableWatchFeedEntrypoint": false
                    }),
                ) {
                    Ok(v) => v,
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        return Err(SpotifyWebSyncError::AuthExpired);
                    }
                    Err(_) => break,
                };
                let next_node = next_val.pointer("/data/playlistV2").unwrap_or(&next_val);
                let (more_tracks, _, raw_count) = parse_playlist_v2_items(next_node, liked_ids);
                bundle.tracks.extend(more_tracks);
                if raw_count < 100 || total_pl_tracks.is_some_and(|tot| offset + raw_count >= tot) {
                    break;
                }
            }
            bundle.playlist.track_count = bundle.tracks.len();
        }
        bundle.playlist.description = strip_html_tags(&bundle.playlist.description);
        Ok(bundle)
    })();

    match pathfinder_res {
        Ok(b) if !b.tracks.is_empty() => Ok(b),
        Err(SpotifyWebSyncError::AuthExpired) => Err(SpotifyWebSyncError::AuthExpired),
        fallback_trigger => {
            match fetch_spotify_playlist_via_rest(&agent, access_token, pid, liked_ids) {
                Ok(rest_bundle) if !rest_bundle.tracks.is_empty() => Ok(rest_bundle),
                Err(SpotifyWebSyncError::AuthExpired) => Err(SpotifyWebSyncError::AuthExpired),
                _ => fallback_trigger,
            }
        }
    }
}

fn fetch_spotify_playlist_via_rest(
    agent: &ureq::Agent,
    access_token: &str,
    pid: &str,
    liked_ids: &HashSet<String>,
) -> Result<SyncedPlaylistBundle, SpotifyWebSyncError> {
    let url = format!("https://api.spotify.com/v1/playlists/{pid}?market=from_token");
    let resp = agent
        .get(&url)
        .header("Authorization", &format!("Bearer {access_token}"))
        .header("Accept", "application/json")
        .header("User-Agent", SPOTIFY_WEB_UA)
        .call()
        .map_err(|e| {
            SpotifyWebSyncError::FallbackToRest(format!("Spotify REST playlist failed: {e}"))
        })?;
    let status = resp.status().as_u16();
    if status == 401 {
        return Err(SpotifyWebSyncError::AuthExpired);
    }
    if status != 200 {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "Spotify REST playlist HTTP {status}"
        )));
    }
    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(MAX_PATHFINDER_JSON_BYTES)
        .read_to_vec()
        .map_err(|e| {
            SpotifyWebSyncError::FallbackToRest(format!("Spotify REST read failed: {e}"))
        })?;
    let val: Value = serde_json::from_slice(&bytes).map_err(|e| {
        SpotifyWebSyncError::FallbackToRest(format!("Spotify REST JSON failed: {e}"))
    })?;

    let name = val
        .get("name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or("Spotify Playlist")
        .to_string();
    let description = strip_html_tags(val.get("description").and_then(Value::as_str).unwrap_or(""));
    let thumbnail_url = val
        .get("images")
        .and_then(Value::as_array)
        .and_then(|arr| arr.first())
        .and_then(|img| img.get("url"))
        .and_then(Value::as_str)
        .map(ToOwned::to_owned);
    let mut tracks = Vec::new();
    if let Some(items) = val.pointer("/tracks/items").and_then(Value::as_array) {
        for item in items {
            let Some(t) = item.get("track").filter(|v| v.is_object()) else {
                continue;
            };
            let title = t.get("name").and_then(Value::as_str).unwrap_or("").trim();
            if title.is_empty() {
                continue;
            }
            let sid = t
                .get("id")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty());
            let artist = t
                .get("artists")
                .and_then(Value::as_array)
                .map(|arr| {
                    arr.iter()
                        .filter_map(|a| a.get("name").and_then(Value::as_str))
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                        .join(", ")
                })
                .filter(|s| !s.is_empty())
                .unwrap_or_else(|| "Unknown Artist".to_string());
            let album = t
                .pointer("/album/name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(&name)
                .to_string();
            let art = t
                .pointer("/album/images/0/url")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned)
                .or_else(|| thumbnail_url.clone());
            let duration_ms = t.get("duration_ms").and_then(Value::as_u64).unwrap_or(0);
            let isrc = t
                .pointer("/external_ids/isrc")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned);
            let id = sid
                .map(|s| format!("spotify:{s}"))
                .unwrap_or_else(|| format!("spotify:playlist:{pid}:{}", tracks.len()));
            let liked = sid.is_some_and(|s| liked_ids.contains(s));
            tracks.push(Track {
                id,
                title: title.to_string(),
                artist,
                album,
                duration_ms,
                path: None,
                source: TrackSource::Spotify,
                codec: "SPOTIFY".to_string(),
                sample_rate: 0,
                bit_depth: 0,
                bitrate_kbps: 0,
                isrc,
                spotify_id: sid.map(ToOwned::to_owned),
                youtube_video_id: None,
                thumbnail_url: art,
                replay_gain_db: 0,
                liked,
            });
        }
    }
    let playlist = Playlist {
        id: format!("spotify:playlist:{pid}"),
        name,
        source: TrackSource::Spotify,
        etag: val
            .get("snapshot_id")
            .and_then(Value::as_str)
            .map(ToOwned::to_owned),
        track_count: tracks.len(),
        description,
        thumbnail_url,
    };
    Ok(SyncedPlaylistBundle { playlist, tracks })
}

pub fn clean_spotify_playlist_id(raw: &str) -> Option<&str> {
    let trimmed = raw.trim();
    let candidate = if let Some(rest) = trimmed.strip_prefix("spotify:premium:playlist:") {
        rest.trim()
    } else if let Some(rest) = trimmed.strip_prefix("spotify:playlist:") {
        rest.trim()
    } else if let Some(rest) = trimmed.strip_prefix("sp:playlist:") {
        rest.trim()
    } else if let Some(after_user) = trimmed.strip_prefix("spotify:user:") {
        let (owner, rest) = after_user.split_once(":playlist:")?;
        if owner.is_empty()
            || owner.len() > 128
            || owner.contains("..")
            || owner.bytes().any(|b| {
                b.is_ascii_control() || matches!(b, b'/' | b'\\' | b'?' | b'#' | b' ' | b':')
            })
        {
            return None;
        }
        rest.trim()
    } else if let Some(after_host) = trimmed.strip_prefix("https://open.spotify.com/") {
        let after_pl = if let Some(rest) = after_host.strip_prefix("playlist/") {
            rest
        } else {
            let after_u = after_host.strip_prefix("user/")?;
            let (owner, rest) = after_u.split_once("/playlist/")?;
            if owner.is_empty() || owner.contains("..") || owner.contains('/') {
                return None;
            }
            rest
        };
        after_pl.split(['?', '#', '/']).next().unwrap_or("").trim()
    } else {
        trimmed
    };
    if candidate.is_empty()
        || candidate.len() > 64
        || !candidate
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
    {
        return None;
    }
    Some(candidate)
}

pub fn clean_spotify_track_uri(raw: &str) -> Option<String> {
    let stripped = raw
        .trim()
        .strip_prefix("spotify:track:")
        .unwrap_or(raw.trim());
    if stripped.is_empty()
        || stripped.len() > 64
        || !stripped.bytes().all(|b| b.is_ascii_alphanumeric())
    {
        return None;
    }
    Some(format!("spotify:track:{stripped}"))
}

fn spotify_rest_json(
    agent: &ureq::Agent,
    method: &str,
    url: &str,
    access_token: &str,
    client_token: &mut String,
    body: Option<&Value>,
) -> Result<Value, SpotifyWebSyncError> {
    let payload = body
        .map(serde_json::to_string)
        .transpose()
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("encode json: {e}")))?;

    for attempt in 0..2 {
        let resp = match method {
            "GET" => {
                let mut req = agent
                    .get(url)
                    .header("Authorization", &format!("Bearer {access_token}"))
                    .header("Accept", "application/json")
                    .header("User-Agent", SPOTIFY_WEB_UA)
                    .header("Origin", "https://open.spotify.com")
                    .header("Referer", "https://open.spotify.com/");
                if !client_token.is_empty() {
                    req = req.header("client-token", client_token.as_str());
                }
                req.call()
            }
            "POST" => {
                let mut req = agent
                    .post(url)
                    .header("Authorization", &format!("Bearer {access_token}"))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", SPOTIFY_WEB_UA)
                    .header("Origin", "https://open.spotify.com")
                    .header("Referer", "https://open.spotify.com/");
                if !client_token.is_empty() {
                    req = req.header("client-token", client_token.as_str());
                }
                req.send(payload.as_deref().unwrap_or("{}").as_bytes())
            }
            "PUT" => {
                let mut req = agent
                    .put(url)
                    .header("Authorization", &format!("Bearer {access_token}"))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", SPOTIFY_WEB_UA)
                    .header("Origin", "https://open.spotify.com")
                    .header("Referer", "https://open.spotify.com/");
                if !client_token.is_empty() {
                    req = req.header("client-token", client_token.as_str());
                }
                req.send(payload.as_deref().unwrap_or("{}").as_bytes())
            }
            "DELETE" => {
                if let Some(p) = payload.as_deref() {
                    let mut req = agent
                        .delete(url)
                        .header("Authorization", &format!("Bearer {access_token}"))
                        .header("Accept", "application/json")
                        .header("Content-Type", "application/json")
                        .header("User-Agent", SPOTIFY_WEB_UA)
                        .header("Origin", "https://open.spotify.com")
                        .header("Referer", "https://open.spotify.com/");
                    if !client_token.is_empty() {
                        req = req.header("client-token", client_token.as_str());
                    }
                    req.force_send_body().send(p.as_bytes())
                } else {
                    let mut req = agent
                        .delete(url)
                        .header("Authorization", &format!("Bearer {access_token}"))
                        .header("Accept", "application/json")
                        .header("User-Agent", SPOTIFY_WEB_UA)
                        .header("Origin", "https://open.spotify.com")
                        .header("Referer", "https://open.spotify.com/");
                    if !client_token.is_empty() {
                        req = req.header("client-token", client_token.as_str());
                    }
                    req.call()
                }
            }
            _ => {
                return Err(SpotifyWebSyncError::FallbackToRest(format!(
                    "unsupported method {method}"
                )));
            }
        }
        .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("{method} {url} net: {e}")))?;

        let status = resp.status().as_u16();
        let retry_after_secs = resp
            .headers()
            .get("retry-after")
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.trim().parse::<u64>().ok());
        let bytes = resp
            .into_body()
            .into_with_config()
            .limit(4 * 1024 * 1024)
            .read_to_vec()
            .map_err(|e| SpotifyWebSyncError::FallbackToRest(format!("read body: {e}")))?;

        if status == 401 {
            return Err(SpotifyWebSyncError::AuthExpired);
        }
        if status == 429 {
            let wait_secs = retry_after_secs.unwrap_or(90).clamp(15, 300);
            note_spotify_rest_429_secs(wait_secs);
            return Err(SpotifyWebSyncError::FallbackToRest(format!(
                "Spotify rate-limited (HTTP 429, retry in ~{wait_secs}s)"
            )));
        }
        if status == 403 && attempt == 0 {
            invalidate_cached_client_token();
            *client_token = fetch_client_token(agent)?;
            continue;
        }
        if !(200..300).contains(&status) {
            let snippet: String = String::from_utf8_lossy(&bytes).chars().take(160).collect();
            return Err(SpotifyWebSyncError::FallbackToRest(format!(
                "Spotify {method} HTTP {status}: {snippet}"
            )));
        }
        if bytes.is_empty() {
            return Ok(Value::Null);
        }
        return Ok(serde_json::from_slice(&bytes).unwrap_or(Value::Null));
    }

    Err(SpotifyWebSyncError::FallbackToRest(
        "Spotify request exhausted retries".to_string(),
    ))
}

fn percent_encode_query(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 16);
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => {
                out.push(b as char);
            }
            b' ' => out.push_str("%20"),
            _ => {
                use std::fmt::Write as _;
                let _ = write!(out, "%{b:02X}");
            }
        }
    }
    out
}

fn spclient_playlist_post_json(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    path_and_query: &str,
    body: &Value,
) -> Result<Value, SpotifyWebSyncError> {
    let payload = body.to_string();
    let mut last_err = "Spotify spclient playlist request failed".to_string();
    for host in [
        "https://spclient.wg.spotify.com",
        "https://guc-spclient.spotify.com",
    ] {
        let url = format!("{host}/playlist/v2{path_and_query}");
        for attempt in 0..2 {
            let mut req = agent
                .post(&url)
                .header("Authorization", &format!("Bearer {access_token}"))
                .header("Accept", "application/json")
                .header("Content-Type", "application/json;charset=UTF-8")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("app-platform", "WebPlayer")
                .header("spotify-app-version", SPOTIFY_WEB_CLIENT_VERSION)
                .header("User-Agent", SPOTIFY_WEB_UA);
            if !client_token.is_empty() {
                req = req.header("client-token", client_token.as_str());
            }
            let resp = match req.send(payload.as_bytes()) {
                Ok(r) => r,
                Err(e) => {
                    last_err = format!("spclient net: {e}");
                    break;
                }
            };
            let status = resp.status().as_u16();
            let bytes = resp
                .into_body()
                .into_with_config()
                .limit(2 * 1024 * 1024)
                .read_to_vec()
                .unwrap_or_default();
            if status == 401 {
                return Err(SpotifyWebSyncError::AuthExpired);
            }
            if status == 403 && attempt == 0 {
                invalidate_cached_client_token();
                if let Ok(fresh) = fetch_client_token(agent) {
                    *client_token = fresh;
                    continue;
                }
            }
            if (200..300).contains(&status) {
                if bytes.is_empty() {
                    return Ok(Value::Null);
                }
                return Ok(serde_json::from_slice(&bytes).unwrap_or(Value::Null));
            }
            let snippet: String = String::from_utf8_lossy(&bytes).chars().take(140).collect();
            last_err = format!("spclient HTTP {status}: {snippet}");
            break;
        }
    }
    Err(SpotifyWebSyncError::FallbackToRest(last_err))
}

fn fetch_spotify_username_pathfinder(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
) -> Result<Option<String>, SpotifyWebSyncError> {
    let val = call_pathfinder(
        agent,
        access_token,
        client_token,
        "profileAttributes",
        HASH_PROFILE_ATTRIBUTES,
        json!({}),
    )?;
    let prof = val.pointer("/data/me/profile");
    if let Some(u) = prof
        .and_then(|p| p.get("username"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        return Ok(Some(u.to_string()));
    }
    if let Some(uri) = prof
        .and_then(|p| p.get("uri"))
        .and_then(Value::as_str)
        .map(str::trim)
        && let Some(uid) = uri.strip_prefix("spotify:user:")
        && !uid.trim().is_empty()
    {
        return Ok(Some(uid.trim().to_string()));
    }
    Ok(None)
}

struct PathfinderTrackCandidate {
    uri: String,
    title: String,
    artists: String,
}

fn extract_track_candidate_from_pathfinder_node(node: &Value) -> Option<PathfinderTrackCandidate> {
    for data_ptr in ["/item/data/trackUnion", "/item/data", "/data", ""] {
        let data = if data_ptr.is_empty() {
            node
        } else {
            let Some(v) = node.pointer(data_ptr) else {
                continue;
            };
            v
        };
        if let Some(uri) = data
            .get("uri")
            .and_then(Value::as_str)
            .and_then(clean_spotify_track_uri)
        {
            let title = data
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .unwrap_or("")
                .to_string();
            let artists = extract_artists_from_node(data);
            return Some(PathfinderTrackCandidate {
                uri,
                title,
                artists,
            });
        }
    }
    None
}

fn fold_latin_diacritic(ch: char) -> char {
    match ch {
        'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'ā' | 'ă' | 'ą' => 'a',
        'ç' | 'ć' | 'č' => 'c',
        'ď' | 'đ' => 'd',
        'è' | 'é' | 'ê' | 'ë' | 'ē' | 'ĕ' | 'ė' | 'ę' | 'ě' => 'e',
        'ğ' | 'ģ' => 'g',
        'ì' | 'í' | 'î' | 'ï' | 'ĩ' | 'ī' | 'ĭ' | 'į' | 'ı' => 'i',
        'ł' => 'l',
        'ñ' | 'ń' | 'ň' => 'n',
        'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'ø' | 'ō' | 'ŏ' | 'ő' => 'o',
        'ŕ' | 'ř' => 'r',
        'ś' | 'ŝ' | 'ş' | 'š' => 's',
        'ť' | 'ţ' => 't',
        'ù' | 'ú' | 'û' | 'ü' | 'ũ' | 'ū' | 'ŭ' | 'ů' | 'ű' | 'ų' => 'u',
        'ý' | 'ÿ' => 'y',
        'ź' | 'ż' | 'ž' => 'z',
        other => other,
    }
}

fn norm_match_tokens(raw: &str) -> Vec<String> {
    let mut tokens = Vec::new();
    let mut cur = String::new();
    let mut chars = raw.chars().peekable();
    while let Some(ch) = chars.next() {
        if ch.is_alphanumeric() {
            for lc in ch.to_lowercase() {
                cur.push(fold_latin_diacritic(lc));
            }
        } else if ch == '\'' && !cur.is_empty() {
            // Keep contractions/possessives glued (`Don't` -> `dont`).
        } else if matches!(ch, '!' | '$')
            && !cur.is_empty()
            && chars.peek().is_some_and(|n| n.is_alphanumeric())
        {
            // Keep mid-word stylized artist tokens glued (`P!nk` -> `pink`, `Ke$ha` -> `kesha`)
            // without mangling word-final punctuation (`Help!`, `Panic!`).
            if ch == '!' {
                cur.push('i');
            } else {
                cur.push('s');
            }
        } else if !cur.is_empty() {
            tokens.push(std::mem::take(&mut cur));
        }
    }
    if !cur.is_empty() {
        tokens.push(cur);
    }
    tokens
}

fn has_non_ascii_script(raw: &str) -> bool {
    raw.chars().any(|c| {
        c.is_alphabetic()
            && !c
                .to_lowercase()
                .all(|lc| fold_latin_diacritic(lc).is_ascii_alphabetic())
    })
}

fn is_match_stop_word(tok: &str) -> bool {
    matches!(
        tok,
        "a" | "an"
            | "the"
            | "of"
            | "in"
            | "on"
            | "at"
            | "to"
            | "by"
            | "for"
            | "from"
            | "with"
            | "and"
            | "or"
            | "feat"
            | "ft"
            | "my"
            | "me"
            | "you"
            | "music"
            | "band"
            | "official"
            | "video"
    )
}

fn significant_artist_tokens(tokens: &[String]) -> Vec<String> {
    let filtered: Vec<String> = tokens
        .iter()
        .filter(|t| !is_match_stop_word(t))
        .cloned()
        .collect();
    if filtered.is_empty() {
        tokens.to_vec()
    } else {
        filtered
    }
}

fn score_pathfinder_track_candidate(
    expected_title: &str,
    expected_artist: &str,
    cand: &PathfinderTrackCandidate,
) -> Option<u32> {
    let exp_title = ferric_core::text::canonical_title_key(expected_title);
    let cand_title = ferric_core::text::canonical_title_key(&cand.title);
    if cand_title.is_empty() || exp_title.is_empty() {
        return None;
    }
    let exp_t_toks = norm_match_tokens(&exp_title);
    let cand_t_toks = norm_match_tokens(&cand_title);
    if exp_t_toks.is_empty() || cand_t_toks.is_empty() {
        if exp_title.trim().eq_ignore_ascii_case(cand_title.trim()) {
            // Punctuation/symbol-only titles still fall through to artist verification below.
        } else {
            return None;
        }
    }
    let exp_t_folded = exp_t_toks.join(" ");
    let cand_t_folded = cand_t_toks.join(" ");
    let title_exact = if exp_t_toks.is_empty() {
        exp_title.trim().eq_ignore_ascii_case(cand_title.trim())
    } else {
        exp_t_toks == cand_t_toks
    };
    let title_contains = !exp_t_folded.is_empty()
        && !cand_t_folded.is_empty()
        && (cand_t_folded.contains(&exp_t_folded) || exp_t_folded.contains(&cand_t_folded));
    let t_overlap = exp_t_toks
        .iter()
        .filter(|t| cand_t_toks.iter().any(|ct| ct == *t))
        .count();
    let title_score: u32 = if title_exact {
        100
    } else if title_contains && t_overlap >= exp_t_toks.len().min(cand_t_toks.len()) {
        80
    } else if !exp_t_toks.is_empty()
        && t_overlap * 2 >= exp_t_toks.len()
        && t_overlap * 2 >= cand_t_toks.len().min(exp_t_toks.len() + 2)
    {
        55
    } else {
        // Handle YouTube uploads where `expected_title` is `"Artist - Song"` and `expected_artist`
        // is a label/VEVO channel (e.g. `"NOAH - Separuh Aku"` + `"Musica Studios"`).
        let yt_split = crate::yt_cleaner::clean_youtube_metadata(expected_title, "");
        if !yt_split.artist.eq_ignore_ascii_case("unknown artist") {
            let split_t_toks =
                norm_match_tokens(&ferric_core::text::canonical_title_key(&yt_split.title));
            let split_a_toks = significant_artist_tokens(&norm_match_tokens(&yt_split.artist));
            let cand_a_toks = significant_artist_tokens(&norm_match_tokens(&cand.artists));
            let split_t_ok = !split_t_toks.is_empty()
                && split_t_toks
                    .iter()
                    .filter(|t| cand_t_toks.iter().any(|ct| ct == *t))
                    .count()
                    * 2
                    >= split_t_toks.len();
            let split_a_ok = !split_a_toks.is_empty()
                && split_a_toks
                    .iter()
                    .any(|t| cand_a_toks.iter().any(|ca| ca == t));
            if split_t_ok && split_a_ok {
                return Some(90);
            }
        }
        return None;
    };

    let exp_artists = ferric_core::text::split_track_artists(expected_artist);
    if exp_artists.is_empty() {
        return Some(title_score);
    }
    let cand_artists = ferric_core::text::split_track_artists(&cand.artists);
    if cand_artists.is_empty() {
        return Some(title_score);
    }
    let exp_a_raw: Vec<String> = exp_artists
        .iter()
        .flat_map(|a| norm_match_tokens(a))
        .collect();
    let cand_a_raw: Vec<String> = cand_artists
        .iter()
        .flat_map(|a| norm_match_tokens(a))
        .collect();
    if exp_a_raw.is_empty() || cand_a_raw.is_empty() {
        return Some(title_score);
    }
    let exp_a_toks = significant_artist_tokens(&exp_a_raw);
    let cand_a_toks = significant_artist_tokens(&cand_a_raw);
    let a_overlap = exp_a_toks
        .iter()
        .filter(|t| cand_a_toks.iter().any(|ct| ct == *t))
        .count();
    if a_overlap == 0 {
        // 1. Cross-script artist match (e.g. YouTube `"Fujii Kaze"` vs Spotify `"藤井 風"`):
        //    when the title strongly matches and the artist scripts differ, accept by title score.
        let exp_non_ascii = has_non_ascii_script(expected_artist);
        let cand_non_ascii = has_non_ascii_script(&cand.artists);
        if title_score >= 80 && exp_non_ascii != cand_non_ascii {
            return Some(title_score);
        }
        // 2. YouTube channel credit mismatch where the full artist name is embedded in an
        //    explicit `"Artist - Title"` delimiter inside `expected_title` (never match stop words).
        let has_artist_delim = expected_title.contains(" - ")
            || expected_title.contains(" – ")
            || expected_title.contains(" — ");
        if has_artist_delim {
            let embedded_a_hit = cand_artists.iter().any(|artist_part| {
                let sig: Vec<String> = norm_match_tokens(artist_part)
                    .into_iter()
                    .filter(|t| t.len() >= 3 && !is_match_stop_word(t))
                    .collect();
                !sig.is_empty() && sig.iter().all(|ca| exp_t_toks.iter().any(|et| et == ca))
            });
            if embedded_a_hit {
                return Some(title_score);
            }
        }
        return None;
    }
    let artist_bonus = if a_overlap == exp_a_toks.len() {
        50
    } else {
        25
    };
    Some(title_score + artist_bonus)
}

fn clean_spotify_search_query(title: &str, artist: &str) -> (String, String) {
    let raw_artist = ferric_core::text::clean_artist_display(artist);
    let clean_artist = if raw_artist.eq_ignore_ascii_case("unknown artist")
        || raw_artist.eq_ignore_ascii_case("unknown")
        || raw_artist.eq_ignore_ascii_case("various artists")
    {
        String::new()
    } else {
        raw_artist
    };
    if !clean_artist.is_empty() {
        let clean_title = ferric_core::text::canonical_title_key(title);
        let q_clean = if clean_title.is_empty() {
            format!("{} {clean_artist}", title.trim())
        } else {
            format!("{clean_title} {clean_artist}")
        };
        let q_raw = format!("{} {clean_artist}", title.trim());
        return (q_clean, q_raw);
    }
    let cleaned = crate::yt_cleaner::clean_youtube_metadata(title, "");
    let yt_artist = if cleaned.artist.eq_ignore_ascii_case("unknown artist") {
        String::new()
    } else {
        cleaned.artist
    };
    let q_clean = if yt_artist.is_empty() {
        cleaned.title.trim().to_string()
    } else {
        format!("{} {}", cleaned.title.trim(), yt_artist.trim())
    };
    (q_clean, title.trim().to_string())
}

fn pick_best_pathfinder_track(
    items: &[Value],
    expected_title: &str,
    expected_artist: &str,
) -> Option<String> {
    let mut best: Option<(u32, String)> = None;
    for it in items {
        let Some(cand) = extract_track_candidate_from_pathfinder_node(it) else {
            continue;
        };
        let Some(score) = score_pathfinder_track_candidate(expected_title, expected_artist, &cand)
        else {
            continue;
        };
        if best.as_ref().is_none_or(|(b, _)| score > *b) {
            best = Some((score, cand.uri));
        }
    }
    best.map(|(_, uri)| uri)
}

fn pathfinder_has_errors(val: &Value) -> Option<String> {
    let errors = val.get("errors").and_then(Value::as_array)?;
    if errors.is_empty() {
        return None;
    }
    let msg = errors[0]
        .get("message")
        .and_then(Value::as_str)
        .unwrap_or("GraphQL error");
    Some(msg.to_string())
}

fn search_spotify_track_uri_pathfinder(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    query: &str,
    expected_title: &str,
    expected_artist: &str,
) -> Result<Option<String>, SpotifyWebSyncError> {
    let mut had_valid_search_response = false;
    let mut last_err: Option<String> = None;

    let val = call_pathfinder(
        agent,
        access_token,
        client_token,
        "assistedCurationSearch",
        HASH_ASSISTED_CURATION_SEARCH,
        json!({
            "term": query,
            "limit": 5,
            "numberOfTopResults": 5
        }),
    );
    match val {
        Ok(val) => {
            if let Some(items) = val
                .pointer("/data/searchV2/tracksV2/items")
                .and_then(Value::as_array)
                && let Some(uri) =
                    pick_best_pathfinder_track(items, expected_title, expected_artist)
            {
                return Ok(Some(uri));
            }
            if let Some(items) = val
                .pointer("/data/searchV2/topResultsV2/itemsV2")
                .and_then(Value::as_array)
                && let Some(uri) =
                    pick_best_pathfinder_track(items, expected_title, expected_artist)
            {
                return Ok(Some(uri));
            }
            if let Some(err) = pathfinder_has_errors(&val) {
                last_err = Some(format!("assistedCurationSearch: {err}"));
            } else if val.pointer("/data/searchV2").is_some_and(|v| !v.is_null()) {
                had_valid_search_response = true;
            } else {
                last_err = Some("assistedCurationSearch missing searchV2".to_string());
            }
        }
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Err(SpotifyWebSyncError::FallbackToRest(err)) => {
            last_err = Some(err);
        }
    }

    // Secondary Pathfinder fallback (immune to public REST 429s)
    match call_pathfinder(
        agent,
        access_token,
        client_token,
        "searchSuggestions",
        HASH_SEARCH_SUGGESTIONS,
        json!({
            "searchTerm": query,
            "limit": 5,
            "numberOfTopResults": 5,
            "includeAudiobooks": false,
            "includeArtistHasConcertsField": false,
            "includePreReleases": false,
            "includeAuthors": false
        }),
    ) {
        Ok(sugg) => {
            for arr_ptr in [
                "/data/searchV2/tracksV2/items",
                "/data/searchV2/topResultsV2/itemsV2",
                "/data/searchV2/suggestions/items",
            ] {
                if let Some(items) = sugg.pointer(arr_ptr).and_then(Value::as_array)
                    && let Some(uri) =
                        pick_best_pathfinder_track(items, expected_title, expected_artist)
                {
                    return Ok(Some(uri));
                }
            }
            if let Some(err) = pathfinder_has_errors(&sugg) {
                last_err = Some(format!("searchSuggestions: {err}"));
            } else if sugg.pointer("/data/searchV2").is_some_and(|v| !v.is_null()) {
                had_valid_search_response = true;
            } else {
                last_err = Some("searchSuggestions missing searchV2".to_string());
            }
        }
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Err(SpotifyWebSyncError::FallbackToRest(err)) => {
            last_err = Some(err);
        }
    }

    if had_valid_search_response {
        Ok(None)
    } else {
        Err(SpotifyWebSyncError::FallbackToRest(
            last_err.unwrap_or_else(|| "Pathfinder track search unavailable".to_string()),
        ))
    }
}

fn add_tracks_chunk_pathfinder(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    playlist_uri: &str,
    chunk: &[String],
) -> Result<(), SpotifyWebSyncError> {
    let val = call_pathfinder(
        agent,
        access_token,
        client_token,
        "addToPlaylist",
        HASH_ADD_TO_PLAYLIST,
        json!({
            "playlistUri": playlist_uri,
            "playlistItemUris": chunk,
            "newPosition": {
                "moveType": "BOTTOM_OF_PLAYLIST",
                "fromUid": Value::Null
            },
            "interactionId": Value::Null
        }),
    )?;
    if let Some(err) = pathfinder_has_errors(&val) {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "addToPlaylist: {err}"
        )));
    }
    let Some(add_res) = val.pointer("/data/addItemsToPlaylist") else {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "addToPlaylist returned missing data payload".to_string(),
        ));
    };
    if add_res.is_null() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "addToPlaylist returned null payload".to_string(),
        ));
    }
    if add_res
        .get("__typename")
        .and_then(Value::as_str)
        .is_some_and(|t| t.contains("Error"))
    {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "addToPlaylist returned GraphQL error type".to_string(),
        ));
    }
    Ok(())
}

/// Append validated Spotify track URIs per 100-item chunk, preferring Pathfinder `addToPlaylist`
/// and falling back to public REST strictly for failed chunks (never duplicating prior chunks).
fn add_tracks_to_spotify_playlist_chunked(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    pid: &str,
    clean_uris: &[String],
) -> Result<(), SpotifyWebSyncError> {
    if clean_uris.is_empty() {
        return Ok(());
    }
    let playlist_uri = format!("spotify:playlist:{pid}");
    let rest_url = format!("https://api.spotify.com/v1/playlists/{pid}/tracks");
    for chunk in clean_uris.chunks(100) {
        match add_tracks_chunk_pathfinder(agent, access_token, client_token, &playlist_uri, chunk) {
            Ok(()) => continue,
            Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
            Err(SpotifyWebSyncError::FallbackToRest(pf_err)) => {
                if let Some(rem) = spotify_rest_429_remaining_secs() {
                    return Err(SpotifyWebSyncError::FallbackToRest(format!(
                        "{pf_err}; REST cooldown ~{rem}s"
                    )));
                }
                let body = json!({ "uris": chunk });
                let _ = spotify_rest_json(
                    agent,
                    "POST",
                    &rest_url,
                    access_token,
                    client_token,
                    Some(&body),
                )?;
            }
        }
    }
    Ok(())
}

enum SpclientCreateError {
    PreCreate(SpotifyWebSyncError),
    PostCreate {
        pid: String,
        err: SpotifyWebSyncError,
    },
}

fn create_spotify_playlist_spclient(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    clean_name: &str,
    description: &str,
    clean_uris: &[String],
) -> Result<String, SpclientCreateError> {
    let now_ms = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0)
        .to_string();
    // Exact Spotify Web Player `n6.toJSON(delta)` wire format:
    // - Top-level object has ONLY `ops` (NO `info`; strict protobuf-JSON rejects unknown fields)
    // - Omit empty repeated fields (`noValue`, `formatAttributes`, `pictureSize`, `availableSignals`)
    let mut values = serde_json::Map::new();
    values.insert("name".to_string(), json!(clean_name));
    if !description.trim().is_empty() {
        values.insert("description".to_string(), json!(description.trim()));
    }

    let mut ops = vec![json!({
        "kind": "UPDATE_LIST_ATTRIBUTES",
        "updateListAttributes": {
            "newAttributes": {
                "values": Value::Object(values)
            }
        }
    })];
    let initial_chunk = &clean_uris[..clean_uris.len().min(100)];
    if !initial_chunk.is_empty() {
        let items: Vec<Value> = initial_chunk
            .iter()
            .map(|uri| {
                json!({
                    "uri": uri,
                    "attributes": {
                        "timestamp": now_ms
                    }
                })
            })
            .collect();
        ops.push(json!({
            "kind": "ADD",
            "add": {
                "addLast": true,
                "items": items
            }
        }));
    }

    let create_req = json!({ "ops": ops });
    let created = match spclient_playlist_post_json(
        agent,
        access_token,
        client_token,
        "/playlist?base-permission=BLOCKED",
        &create_req,
    ) {
        Ok(v) => v,
        Err(SpotifyWebSyncError::AuthExpired) => {
            return Err(SpclientCreateError::PreCreate(
                SpotifyWebSyncError::AuthExpired,
            ));
        }
        Err(_) => {
            spclient_playlist_post_json(agent, access_token, client_token, "/playlist", &create_req)
                .map_err(SpclientCreateError::PreCreate)?
        }
    };
    let raw_uri = created
        .get("uri")
        .and_then(Value::as_str)
        .map(str::trim)
        .unwrap_or("");
    let pid = clean_spotify_playlist_id(raw_uri)
        .ok_or_else(|| {
            SpclientCreateError::PreCreate(SpotifyWebSyncError::FallbackToRest(
                "spclient playlist URI missing".to_string(),
            ))
        })?
        .to_string();
    let canonical_uri = format!("spotify:playlist:{pid}");

    // File the new playlist into the signed-in user's rootlist using exact `ad.toJSON` schema
    // so it appears immediately across Spotify Desktop, Web Player, and Ferric mobile/desktop.
    // Propagate errors fail-closed so an unfiled orphan playlist never replaces the local copy.
    let username = fetch_spotify_username_pathfinder(agent, access_token, client_token)
        .map_err(SpclientCreateError::PreCreate)?
        .filter(|u| !u.trim().is_empty())
        .ok_or_else(|| {
            SpclientCreateError::PreCreate(SpotifyWebSyncError::FallbackToRest(
                "Spotify username unavailable for rootlist filing".to_string(),
            ))
        })?;
    let rootlist_body = json!({
        "deltas": [{
            "ops": [{
                "kind": "ADD",
                "add": {
                    "addFirst": true,
                    "items": [{
                        "uri": canonical_uri,
                        "attributes": {
                            "timestamp": now_ms
                        }
                    }]
                }
            }],
            "info": { "source": { "client": "WEBPLAYER" } }
        }]
    });
    let path = format!("/user/{}/rootlist/changes", percent_encode_query(&username));
    let _ = spclient_playlist_post_json(agent, access_token, client_token, &path, &rootlist_body)
        .map_err(SpclientCreateError::PreCreate)?;

    if clean_uris.len() > 100
        && let Err(err) = add_tracks_to_spotify_playlist_chunked(
            agent,
            access_token,
            client_token,
            &pid,
            &clean_uris[100..],
        )
    {
        return Err(SpclientCreateError::PostCreate { pid, err });
    }
    Ok(canonical_uri)
}

/// Resolve a Spotify track URI (`spotify:track:<id>`) for a non-Spotify song by title + artist.
/// Prefers Spotify Web Player's Pathfinder `assistedCurationSearch` (immune to public REST 429s)
/// and falls back to `api.spotify.com/v1/search` only when Pathfinder is unavailable.
pub fn search_spotify_track_uri(
    access_token: &str,
    title: &str,
    artist: &str,
) -> Result<Option<String>, SpotifyWebSyncError> {
    let (q_clean, q_raw) = clean_spotify_search_query(title, artist);
    let primary = if !q_clean.is_empty() {
        q_clean.as_str()
    } else {
        q_raw.as_str()
    };
    if primary.is_empty() {
        return Ok(None);
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    match search_spotify_track_uri_pathfinder(
        &agent,
        access_token,
        &mut client_token,
        primary,
        title,
        artist,
    ) {
        Ok(uri) => return Ok(uri),
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Err(_) => {}
    }
    if let Some(rem) = spotify_rest_429_remaining_secs() {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "Spotify rate-limited (HTTP 429, retry in ~{rem}s)"
        )));
    }
    let url = format!(
        "https://api.spotify.com/v1/search?q={}&type=track&limit=1",
        percent_encode_query(primary)
    );
    let val = spotify_rest_json(&agent, "GET", &url, access_token, &mut client_token, None)?;
    let uri = val
        .pointer("/tracks/items/0/uri")
        .and_then(Value::as_str)
        .and_then(clean_spotify_track_uri);
    Ok(uri)
}

/// Resolve a batch of `(title, artist)` pairs to Spotify track URIs reusing a single HTTP agent
/// and `client-token` strictly via Pathfinder (`assistedCurationSearch` + `searchSuggestions`).
/// Never hits public REST `/v1/search` so 40–50 track Recommended Stations never trip HTTP 429s.
pub fn resolve_spotify_track_uris_batch(
    access_token: &str,
    items: &[(String, String)],
) -> Result<Vec<Option<String>>, SpotifyWebSyncError> {
    if items.is_empty() {
        return Ok(Vec::new());
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let mut out = Vec::with_capacity(items.len());
    let mut consecutive_errors = 0usize;
    for (idx, (title, artist)) in items.iter().enumerate() {
        if idx > 0 && idx % 15 == 0 {
            std::thread::sleep(std::time::Duration::from_millis(25));
        }
        let (q_clean, q_raw) = clean_spotify_search_query(title, artist);
        let primary = if !q_clean.is_empty() {
            q_clean.as_str()
        } else {
            q_raw.as_str()
        };
        if primary.is_empty() {
            out.push(None);
            continue;
        }
        let mut resolved = None;
        let mut retry_429_done = false;
        loop {
            match search_spotify_track_uri_pathfinder(
                &agent,
                access_token,
                &mut client_token,
                primary,
                title,
                artist,
            ) {
                Ok(uri) => {
                    consecutive_errors = 0;
                    resolved = uri;
                    break;
                }
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                    if err.contains("429") && !retry_429_done {
                        retry_429_done = true;
                        std::thread::sleep(std::time::Duration::from_millis(600));
                        continue;
                    }
                    if err.contains("429") {
                        return Err(SpotifyWebSyncError::FallbackToRest(err));
                    }
                    consecutive_errors += 1;
                    if consecutive_errors >= 3 {
                        return Err(SpotifyWebSyncError::FallbackToRest(err));
                    }
                    break;
                }
            }
        }
        if resolved.is_none()
            && !q_raw.is_empty()
            && !q_raw.eq_ignore_ascii_case(primary)
            && consecutive_errors == 0
        {
            match search_spotify_track_uri_pathfinder(
                &agent,
                access_token,
                &mut client_token,
                &q_raw,
                title,
                artist,
            ) {
                Ok(uri) => resolved = uri,
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(SpotifyWebSyncError::FallbackToRest(err)) if err.contains("429") => {
                    return Err(SpotifyWebSyncError::FallbackToRest(err));
                }
                Err(_) => {}
            }
        }
        out.push(resolved);
    }
    Ok(out)
}

/// Create a new private playlist on the signed-in Spotify account and populate any track URIs.
/// Returns the canonical Ferric playlist ID (`spotify:playlist:<id>`).
/// Uses Spotify Web Player's native `spclient` `/playlist/v2` + `rootlist/changes` first so web
/// sessions never get blocked by public REST API `HTTP 429` limits.
pub fn create_spotify_playlist(
    access_token: &str,
    name: &str,
    description: &str,
    track_uris: &[String],
) -> Result<String, SpotifyWebSyncError> {
    let clean_name = name.trim();
    if clean_name.is_empty() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Playlist name cannot be empty".to_string(),
        ));
    }
    let clean_desc = if description.trim().starts_with("Imported ") {
        ""
    } else {
        description.trim()
    };
    let clean_uris: Vec<String> = track_uris
        .iter()
        .filter_map(|u| clean_spotify_track_uri(u))
        .collect();
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;

    let spclient_err = match create_spotify_playlist_spclient(
        &agent,
        access_token,
        &mut client_token,
        clean_name,
        clean_desc,
        &clean_uris,
    ) {
        Ok(uri) => return Ok(uri),
        Err(SpclientCreateError::PreCreate(SpotifyWebSyncError::AuthExpired)) => {
            return Err(SpotifyWebSyncError::AuthExpired);
        }
        Err(SpclientCreateError::PreCreate(SpotifyWebSyncError::FallbackToRest(err))) => Some(err),
        Err(SpclientCreateError::PostCreate { pid, err }) => {
            // Playlist was already created & filed; never fall through to REST POST (which would
            // spawn a duplicate playlist). Best-effort unfollow to avoid stranding a partial copy.
            let _ =
                unfollow_spotify_playlist_with_agent(&agent, access_token, &mut client_token, &pid);
            return Err(err);
        }
    };

    if let Some(rem) = spotify_rest_429_remaining_secs() {
        let detail = spclient_err
            .map(|e| format!("{e}; REST cooldown ~{rem}s"))
            .unwrap_or_else(|| format!("Spotify rate-limited (HTTP 429, retry in ~{rem}s)"));
        return Err(SpotifyWebSyncError::FallbackToRest(detail));
    }
    let body = json!({
        "name": clean_name,
        "description": clean_desc,
        "public": false
    });

    let created = match spotify_rest_json(
        &agent,
        "POST",
        "https://api.spotify.com/v1/me/playlists",
        access_token,
        &mut client_token,
        Some(&body),
    ) {
        Ok(v) => v,
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Err(SpotifyWebSyncError::FallbackToRest(err))
            if is_spotify_rest_in_429_cooldown() || err.contains("429") =>
        {
            return Err(SpotifyWebSyncError::FallbackToRest(err));
        }
        Err(_) => {
            let me = spotify_rest_json(
                &agent,
                "GET",
                "https://api.spotify.com/v1/me",
                access_token,
                &mut client_token,
                None,
            )?;
            let uid = me
                .get("id")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .ok_or_else(|| {
                    SpotifyWebSyncError::FallbackToRest("Spotify user id missing".to_string())
                })?;
            let fallback_url = format!(
                "https://api.spotify.com/v1/users/{}/playlists",
                percent_encode_query(uid)
            );
            spotify_rest_json(
                &agent,
                "POST",
                &fallback_url,
                access_token,
                &mut client_token,
                Some(&body),
            )?
        }
    };

    let pid = created
        .get("id")
        .and_then(Value::as_str)
        .and_then(clean_spotify_playlist_id)
        .ok_or_else(|| {
            SpotifyWebSyncError::FallbackToRest("Spotify created playlist ID missing".to_string())
        })?
        .to_string();

    if !clean_uris.is_empty()
        && let Err(err) = add_tracks_to_spotify_playlist_chunked(
            &agent,
            access_token,
            &mut client_token,
            &pid,
            &clean_uris,
        )
    {
        let _ = unfollow_spotify_playlist_with_agent(&agent, access_token, &mut client_token, &pid);
        return Err(err);
    }

    Ok(format!("spotify:playlist:{pid}"))
}

/// Append validated Spotify track URIs to an existing playlist on the user's Spotify account.
/// Uses Pathfinder `addToPlaylist` first per 100-item chunk to avoid public REST `HTTP 429` limits.
pub fn add_tracks_to_spotify_playlist(
    access_token: &str,
    playlist_id: &str,
    track_uris: &[String],
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let clean_uris: Vec<String> = track_uris
        .iter()
        .filter_map(|u| clean_spotify_track_uri(u))
        .collect();
    if clean_uris.is_empty() {
        return Ok(());
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    add_tracks_to_spotify_playlist_chunked(
        &agent,
        access_token,
        &mut client_token,
        pid,
        &clean_uris,
    )
}

/// Remove one or more Spotify track URIs from an existing playlist on the user's Spotify account.
pub fn remove_tracks_from_spotify_playlist(
    access_token: &str,
    playlist_id: &str,
    track_uris: &[String],
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let items: Vec<Value> = track_uris
        .iter()
        .filter_map(|u| clean_spotify_track_uri(u))
        .map(|uri| json!({ "uri": uri }))
        .collect();
    if items.is_empty() {
        return Ok(());
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let url = format!("https://api.spotify.com/v1/playlists/{pid}/tracks");
    for chunk in items.chunks(100) {
        let body = json!({ "tracks": chunk });
        let _ = spotify_rest_json(
            &agent,
            "DELETE",
            &url,
            access_token,
            &mut client_token,
            Some(&body),
        )?;
    }
    Ok(())
}

/// Replace all tracks in a Spotify playlist atomically (strictly <= 100 URIs so a failed
/// follow-up chunk can never leave the playlist truncated on Spotify's servers).
pub fn replace_spotify_playlist_tracks(
    access_token: &str,
    playlist_id: &str,
    track_uris: &[String],
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let clean_uris: Vec<String> = track_uris
        .iter()
        .filter_map(|u| clean_spotify_track_uri(u))
        .collect();
    if !track_uris.is_empty() && clean_uris.is_empty() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "No valid Spotify track URIs to replace playlist".to_string(),
        ));
    }
    if clean_uris.len() > 100 {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Playlist exceeds 100-track atomic replace limit".to_string(),
        ));
    }
    if let Some(wait) = spotify_rest_429_remaining_secs() {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "Spotify rate limited (retry in ~{wait}s)"
        )));
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let url = format!("https://api.spotify.com/v1/playlists/{pid}/tracks");
    let _ = spotify_rest_json(
        &agent,
        "PUT",
        &url,
        access_token,
        &mut client_token,
        Some(&json!({ "uris": clean_uris })),
    )?;
    Ok(())
}

/// Plan non-destructive delta removal (`(remove_only, duplicated_kept_uris_to_readd_once)`).
/// Returned lists are strictly disjoint so callers can remove `remove_only` first and then
/// remove+re-add `readd_once` per chunk without leaving earlier chunks deleted on mid-loop errors.
fn plan_dedup_uri_delta(
    original_uris: &[String],
    kept_uris: &[String],
) -> (Vec<String>, Vec<String>) {
    let mut orig_counts: std::collections::HashMap<&str, usize> = std::collections::HashMap::new();
    for u in original_uris {
        *orig_counts.entry(u.as_str()).or_insert(0) += 1;
    }
    let kept_set: HashSet<&str> = kept_uris.iter().map(String::as_str).collect();

    let mut remove_only = Vec::new();
    let mut seen_remove = HashSet::new();
    for u in original_uris {
        if !kept_set.contains(u.as_str()) && seen_remove.insert(u.as_str()) {
            remove_only.push(u.clone());
        }
    }

    let mut readd_once = Vec::new();
    let mut seen_readd = HashSet::new();
    for u in kept_uris {
        if orig_counts.get(u.as_str()).copied().unwrap_or(0) > 1 && seen_readd.insert(u.as_str()) {
            readd_once.push(u.clone());
        }
    }
    (remove_only, readd_once)
}

/// Mirror playlist deduplication to Spotify without ever risking >100-track truncation:
/// - `<= 100` kept tracks: single atomic `PUT /v1/playlists/{id}/tracks` (exact order preserved).
/// - `> 100` kept tracks: non-destructive delta removal of only duplicate URIs (removing `remove_only`
///   first, then removing & immediately re-adding `readd_once` per 100-item chunk via Pathfinder-first
///   `addToPlaylist`), leaving all other tracks untouched.
pub fn deduplicate_spotify_playlist_tracks(
    access_token: &str,
    playlist_id: &str,
    original_track_uris: &[String],
    kept_track_uris: &[String],
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let kept_clean: Vec<String> = kept_track_uris
        .iter()
        .filter_map(|u| clean_spotify_track_uri(u))
        .collect();
    if !kept_track_uris.is_empty() && kept_clean.is_empty() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "No valid Spotify track URIs to deduplicate playlist".to_string(),
        ));
    }
    if kept_clean.len() <= 100 {
        return replace_spotify_playlist_tracks(access_token, pid, &kept_clean);
    }
    let orig_clean: Vec<String> = original_track_uris
        .iter()
        .filter_map(|u| clean_spotify_track_uri(u))
        .collect();
    let (remove_only, readd_once) = plan_dedup_uri_delta(&orig_clean, &kept_clean);
    if remove_only.is_empty() && readd_once.is_empty() {
        return Ok(());
    }
    if let Some(wait) = spotify_rest_429_remaining_secs() {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "Spotify rate limited (retry in ~{wait}s)"
        )));
    }
    if !remove_only.is_empty() {
        remove_tracks_from_spotify_playlist(access_token, pid, &remove_only)?;
    }
    for chunk in readd_once.chunks(100) {
        remove_tracks_from_spotify_playlist(access_token, pid, chunk)?;
        add_tracks_to_spotify_playlist(access_token, pid, chunk)?;
    }
    Ok(())
}

/// Rename a playlist on the user's Spotify account.
pub fn rename_spotify_playlist(
    access_token: &str,
    playlist_id: &str,
    new_name: &str,
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let clean_name = new_name.trim();
    if clean_name.is_empty() {
        return Ok(());
    }
    if let Some(wait) = spotify_rest_429_remaining_secs() {
        return Err(SpotifyWebSyncError::FallbackToRest(format!(
            "Spotify rate limited (retry in ~{wait}s)"
        )));
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let url = format!("https://api.spotify.com/v1/playlists/{pid}");
    let _ = spotify_rest_json(
        &agent,
        "PUT",
        &url,
        access_token,
        &mut client_token,
        Some(&json!({ "name": clean_name })),
    )?;
    Ok(())
}

fn spclient_rootlist_mutation_applied(val: &Value) -> bool {
    if val
        .get("resultingRevisions")
        .and_then(Value::as_array)
        .is_some_and(|arr| {
            arr.iter()
                .any(|item| item.as_str().is_some_and(|s| !s.trim().is_empty()))
        })
    {
        return true;
    }
    if let Some(to_rev) = val
        .pointer("/syncResult/toRevision")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
    {
        let from_rev = val
            .pointer("/syncResult/fromRevision")
            .and_then(Value::as_str)
            .map(str::trim);
        if from_rev != Some(to_rev) {
            return true;
        }
    }
    val.get("revision")
        .and_then(Value::as_str)
        .is_some_and(|s| !s.trim().is_empty())
}

fn unfollow_spotify_playlist_with_agent(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    pid: &str,
) -> Result<(), SpotifyWebSyncError> {
    let canonical_uri = format!("spotify:playlist:{pid}");

    // 1. Prefer `spclient` rootlist REM (exact inverse of `create_spotify_playlist_spclient` ADD,
    //    works for owned & followed playlists and avoids public REST HTTP 429 limits).
    //    Require a confirmed resulting revision so silent HTTP 200 no-ops fall through to REST DELETE.
    let mut spclient_err: Option<String> = None;
    match fetch_spotify_username_pathfinder(agent, access_token, client_token) {
        Ok(Some(username)) if !username.trim().is_empty() => {
            let rem_body = json!({
                "deltas": [{
                    "ops": [{
                        "kind": "REM",
                        "rem": {
                            "items": [{ "uri": canonical_uri }],
                            "itemsAsKey": true
                        }
                    }],
                    "info": { "source": { "client": "WEBPLAYER" } }
                }],
                "wantResultingRevisions": true,
                "wantSyncResult": true
            });
            let path = format!("/user/{}/rootlist/changes", percent_encode_query(&username));
            match spclient_playlist_post_json(agent, access_token, client_token, &path, &rem_body) {
                Ok(val) if spclient_rootlist_mutation_applied(&val) => {
                    return Ok(());
                }
                Ok(_) => {
                    spclient_err =
                        Some("spclient rootlist REM returned no revision update".to_string());
                }
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(SpotifyWebSyncError::FallbackToRest(err)) => {
                    spclient_err = Some(err);
                }
            }
        }
        Ok(_) => {}
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Err(SpotifyWebSyncError::FallbackToRest(err)) => {
            spclient_err = Some(err);
        }
    }

    // 2. Public REST fallback (`DELETE /v1/playlists/{pid}/followers`) only when not in 429 cooldown.
    if let Some(rem) = spotify_rest_429_remaining_secs() {
        let detail = spclient_err
            .map(|e| format!("{e}; REST cooldown ~{rem}s"))
            .unwrap_or_else(|| format!("Spotify rate-limited (HTTP 429, retry in ~{rem}s)"));
        return Err(SpotifyWebSyncError::FallbackToRest(detail));
    }
    let url = format!("https://api.spotify.com/v1/playlists/{pid}/followers");
    let _ = spotify_rest_json(agent, "DELETE", &url, access_token, client_token, None)?;
    Ok(())
}

/// Unfollow / remove a playlist from the signed-in user's Spotify library.
/// Uses `spclient` rootlist REM + Social Graph v2 first to avoid public REST HTTP 429 failures.
pub fn unfollow_spotify_playlist(
    access_token: &str,
    playlist_id: &str,
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    unfollow_spotify_playlist_with_agent(&agent, access_token, &mut client_token, pid)
}

/// Save or remove a track from the user's Spotify Liked Songs.
pub fn set_spotify_track_liked(
    access_token: &str,
    spotify_id: &str,
    liked: bool,
) -> Result<(), SpotifyWebSyncError> {
    let Some(uri) = clean_spotify_track_uri(spotify_id) else {
        return Ok(());
    };
    let clean_id = uri.strip_prefix("spotify:track:").unwrap_or(&uri);
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let method = if liked { "PUT" } else { "DELETE" };
    let _ = spotify_rest_json(
        &agent,
        method,
        "https://api.spotify.com/v1/me/tracks",
        access_token,
        &mut client_token,
        Some(&json!({ "ids": [clean_id] })),
    )?;
    Ok(())
}

/// Summary of another user's public Spotify playlist returned via `/v1/users/{id}/playlists`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpotifyPublicPlaylistSummary {
    pub id: String,
    pub title: String,
    pub description: String,
    pub cover_url: Option<String>,
    pub track_count: u32,
    pub owner_name: String,
    pub external_url: String,
}

/// Public Spotify user profile fetched natively via Spotify Web API.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpotifyPublicProfile {
    pub user_id: String,
    pub display_name: String,
    pub avatar_url: Option<String>,
    pub followers_count: u64,
    pub profile_url: String,
    pub is_following: bool,
    pub playlists: Vec<SpotifyPublicPlaylistSummary>,
    pub matched_ferric_handle: Option<String>,
    pub matched_ferric_display_name: Option<String>,
}

/// Best-effort Spotify Friend Activity item from `presence-view/v1/buddylist`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SpotifyFriendActivity {
    pub user_id: String,
    pub display_name: String,
    pub avatar_url: Option<String>,
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub context_name: String,
    pub timestamp_secs: i64,
}

/// Spotify follower/following profile fetched via best-effort `spclient` `user-profile-view/v3`
/// and optionally auto-matched against a Ferric Social profile sharing the same `spotify_user_id`.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SpotifyFollowUser {
    pub user_id: String,
    pub display_name: String,
    pub avatar_url: Option<String>,
    pub followers_count: u64,
    pub profile_url: String,
    pub matched_ferric_handle: Option<String>,
    pub matched_ferric_display_name: Option<String>,
    pub matched_ferric_is_following: bool,
    pub matched_ferric_is_friend: bool,
}

/// Outcome of a best-effort Spotify followers/following fetch.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct SpotifyFollowsResult {
    pub profiles: Vec<SpotifyFollowUser>,
    pub note: Option<String>,
}

/// Parse a Spotify user ID from an `open.spotify.com/user/<id>` URL, `spotify:user:<id>` URI,
/// or raw Spotify user identifier.
#[must_use]
pub fn parse_spotify_user_id(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let extracted = if let Some(rest) = trimmed.strip_prefix("spotify:user:") {
        rest
    } else if let Some(idx) = trimmed.find("/user/") {
        &trimmed[idx + "/user/".len()..]
    } else {
        trimmed
    };
    let clean = extracted.split(['?', '#', '/']).next().unwrap_or("").trim();
    if clean.is_empty()
        || clean == "."
        || clean.len() > 64
        || clean.contains("..")
        || !clean
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'_' | b'-' | b'.'))
    {
        return None;
    }
    Some(clean.to_string())
}

fn pick_spotify_rest_image(images: Option<&Value>) -> Option<String> {
    images?
        .as_array()?
        .iter()
        .filter_map(|img| {
            let url = img.get("url").and_then(Value::as_str)?.trim();
            if url.starts_with("https://") {
                let h = img.get("height").and_then(Value::as_u64).unwrap_or(0);
                Some((h, url.to_string()))
            } else {
                None
            }
        })
        .max_by_key(|(h, _)| *h)
        .map(|(_, u)| u)
}

fn parse_spotify_user_profile_json(
    user_id: &str,
    user_val: &Value,
    playlists_val: Option<&Value>,
    is_following: bool,
) -> SpotifyPublicProfile {
    let resolved_id = user_val
        .get("id")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(user_id)
        .to_string();
    let display_name = user_val
        .get("display_name")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&resolved_id)
        .to_string();
    let avatar_url = pick_spotify_rest_image(user_val.get("images"));
    let followers_count = user_val
        .pointer("/followers/total")
        .and_then(Value::as_u64)
        .unwrap_or(0);
    let profile_url = user_val
        .pointer("/external_urls/spotify")
        .and_then(Value::as_str)
        .filter(|s| s.starts_with("https://"))
        .map(ToOwned::to_owned)
        .unwrap_or_else(|| format!("https://open.spotify.com/user/{resolved_id}"));

    let mut playlists = Vec::new();
    let mut seen_pids = HashSet::new();
    if let Some(items) = playlists_val
        .and_then(|v| v.get("items"))
        .and_then(Value::as_array)
    {
        for item in items {
            if playlists.len() >= 200 {
                break;
            }
            let Some(pid) = item
                .get("id")
                .or_else(|| item.get("uri"))
                .and_then(Value::as_str)
                .and_then(clean_spotify_playlist_id)
            else {
                continue;
            };
            if !seen_pids.insert(pid.to_string()) {
                continue;
            }
            let title = item
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("Untitled Playlist")
                .to_string();
            let description = strip_html_tags(
                item.get("description")
                    .and_then(Value::as_str)
                    .unwrap_or(""),
            );
            let cover_url = pick_spotify_rest_image(item.get("images"));
            let track_count = item
                .pointer("/tracks/total")
                .and_then(Value::as_u64)
                .unwrap_or(0)
                .min(u32::MAX as u64) as u32;
            let owner_name = item
                .pointer("/owner/display_name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(&display_name)
                .to_string();
            let external_url = item
                .pointer("/external_urls/spotify")
                .and_then(Value::as_str)
                .filter(|s| s.starts_with("https://"))
                .map(ToOwned::to_owned)
                .unwrap_or_else(|| format!("https://open.spotify.com/playlist/{pid}"));
            playlists.push(SpotifyPublicPlaylistSummary {
                id: pid.to_string(),
                title,
                description,
                cover_url,
                track_count,
                owner_name,
                external_url,
            });
        }
    }

    SpotifyPublicProfile {
        user_id: resolved_id,
        display_name,
        avatar_url,
        followers_count,
        profile_url,
        is_following,
        playlists,
        matched_ferric_handle: None,
        matched_ferric_display_name: None,
    }
}

type SpotifyProfileCacheMap = HashMap<(String, String), (Instant, SpotifyPublicProfile)>;
static SPOTIFY_PROFILE_CACHE: OnceLock<Mutex<SpotifyProfileCacheMap>> = OnceLock::new();
static SPOTIFY_REST_429_COOLDOWN: OnceLock<Mutex<Option<Instant>>> = OnceLock::new();

fn spotify_token_fingerprint(access_token: &str) -> String {
    use sha2::{Digest, Sha256};
    let mut hasher = Sha256::new();
    hasher.update(access_token.trim().as_bytes());
    let digest = hasher.finalize();
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(16);
    for &b in &digest[..8] {
        out.push(char::from(HEX[usize::from(b >> 4)]));
        out.push(char::from(HEX[usize::from(b & 0x0F)]));
    }
    out
}

pub fn spotify_rest_429_remaining_secs() -> Option<u64> {
    let lock = SPOTIFY_REST_429_COOLDOWN.get_or_init(|| Mutex::new(None));
    let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    let until = (*guard)?;
    let now = Instant::now();
    if now < until {
        Some((until - now).as_secs().max(1))
    } else {
        None
    }
}

pub fn is_spotify_rest_in_429_cooldown() -> bool {
    spotify_rest_429_remaining_secs().is_some()
}

fn note_spotify_rest_429_secs(secs: u64) {
    let lock = SPOTIFY_REST_429_COOLDOWN.get_or_init(|| Mutex::new(None));
    let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    let until = Instant::now() + Duration::from_secs(secs.clamp(15, 300));
    if guard.is_none_or(|prev| until > prev) {
        *guard = Some(until);
    }
}

fn cached_spotify_profile(token_fp: &str, uid: &str) -> Option<SpotifyPublicProfile> {
    let lock = SPOTIFY_PROFILE_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
    let key = (token_fp.to_string(), uid.to_ascii_lowercase());
    let guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    let (ts, prof) = guard.get(&key)?;
    if ts.elapsed() < Duration::from_secs(60) {
        Some(prof.clone())
    } else {
        None
    }
}

fn invalidate_spotify_profile_cache(uid: &str) {
    if let Some(lock) = SPOTIFY_PROFILE_CACHE.get() {
        let target = uid.to_ascii_lowercase();
        let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
        guard.retain(|(_, cached_uid), _| cached_uid != &target);
    }
}

fn store_spotify_profile_cache(token_fp: &str, uid: &str, profile: &SpotifyPublicProfile) {
    let lock = SPOTIFY_PROFILE_CACHE.get_or_init(|| Mutex::new(HashMap::new()));
    let mut guard = lock.lock().unwrap_or_else(|p| p.into_inner());
    guard.retain(|_, (ts, _)| ts.elapsed() < Duration::from_secs(60));
    if guard.len() >= 64
        && let Some(oldest) = guard
            .iter()
            .min_by_key(|(_, (ts, _))| *ts)
            .map(|(k, _)| k.clone())
    {
        guard.remove(&oldest);
    }
    guard.insert(
        (token_fp.to_string(), uid.to_ascii_lowercase()),
        (Instant::now(), profile.clone()),
    );
}

fn normalize_spotify_image_uri(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if trimmed.starts_with("https://") {
        return Some(trimmed.to_string());
    }
    if let Some(id) = trimmed.strip_prefix("spotify:image:") {
        let clean = id.trim();
        if !clean.is_empty()
            && clean.len() <= 128
            && clean
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
        {
            return Some(format!("https://i.scdn.co/image/{clean}"));
        }
        return None;
    }
    if let Some(rest) = trimmed.strip_prefix("spotify:mosaic:") {
        let raw = rest.trim();
        if !raw.contains(':') {
            if !raw.is_empty()
                && raw.len() <= 256
                && raw
                    .bytes()
                    .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
            {
                if raw.len() >= 120 {
                    return Some(format!("https://mosaic.scdn.co/300/{raw}"));
                }
                if raw.len() <= 64 {
                    return Some(format!("https://i.scdn.co/image/{raw}"));
                }
            }
            return None;
        }
        let parts: Vec<&str> = raw
            .split(':')
            .map(str::trim)
            .filter(|p| {
                !p.is_empty()
                    && p.len() <= 64
                    && p.bytes()
                        .all(|b| b.is_ascii_alphanumeric() || b == b'_' || b == b'-')
            })
            .collect();
        if parts.len() >= 4 {
            return Some(format!(
                "https://mosaic.scdn.co/300/{}{}{}{}",
                parts[0], parts[1], parts[2], parts[3]
            ));
        }
        if let Some(first) = parts.first() {
            return Some(format!("https://i.scdn.co/image/{first}"));
        }
    }
    None
}

fn parse_spotify_spclient_profile_json(user_id: &str, val: &Value) -> SpotifyPublicProfile {
    let resolved_id = val
        .get("uri")
        .or_else(|| val.get("id"))
        .and_then(Value::as_str)
        .and_then(parse_spotify_user_id)
        .unwrap_or_else(|| user_id.to_string());
    let display_name = val
        .get("name")
        .or_else(|| val.get("display_name"))
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .unwrap_or(&resolved_id)
        .to_string();
    let avatar_url = val
        .get("image_url")
        .or_else(|| val.get("imageUrl"))
        .and_then(Value::as_str)
        .and_then(normalize_spotify_image_uri)
        .or_else(|| pick_best_cover_url(val.get("images")));
    let followers_count = val
        .get("followers_count")
        .and_then(Value::as_u64)
        .or_else(|| val.pointer("/followers/total").and_then(Value::as_u64))
        .unwrap_or(0);
    let is_following = val
        .get("is_following")
        .and_then(Value::as_bool)
        .unwrap_or(false);
    let profile_url = format!(
        "https://open.spotify.com/user/{}",
        percent_encode_query(&resolved_id)
    );
    let mut playlists = Vec::new();
    let mut seen_pids = HashSet::new();
    if let Some(items) = val.get("public_playlists").and_then(Value::as_array) {
        for item in items {
            if playlists.len() >= 200 {
                break;
            }
            let raw_pid = item
                .get("uri")
                .or_else(|| item.get("id"))
                .and_then(Value::as_str)
                .unwrap_or("");
            let Some(pid) = clean_spotify_playlist_id(raw_pid) else {
                continue;
            };
            if !seen_pids.insert(pid.to_string()) {
                continue;
            }
            let title = item
                .get("name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or("Untitled Playlist")
                .to_string();
            let description = strip_html_tags(
                item.get("description")
                    .and_then(Value::as_str)
                    .unwrap_or(""),
            );
            let cover_url = item
                .get("image_url")
                .and_then(Value::as_str)
                .and_then(normalize_spotify_image_uri)
                .or_else(|| pick_best_cover_url(item.get("images")));
            let track_count = item
                .get("tracks_count")
                .or_else(|| item.get("total_count"))
                .and_then(Value::as_u64)
                .unwrap_or(0)
                .min(u32::MAX as u64) as u32;
            let owner_name = item
                .get("owner_name")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty())
                .unwrap_or(&display_name)
                .to_string();
            playlists.push(SpotifyPublicPlaylistSummary {
                id: pid.to_string(),
                title,
                description,
                cover_url,
                track_count,
                owner_name,
                external_url: format!("https://open.spotify.com/playlist/{pid}"),
            });
        }
    }
    SpotifyPublicProfile {
        user_id: resolved_id,
        display_name,
        avatar_url,
        followers_count,
        profile_url,
        is_following,
        playlists,
        matched_ferric_handle: None,
        matched_ferric_display_name: None,
    }
}

fn decode_html_entities(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    let mut rest = raw;
    while let Some(amp) = rest.find('&') {
        out.push_str(&rest[..amp]);
        let tail = &rest[amp..];
        let matched = if let Some(after) = tail.strip_prefix("&quot;") {
            Some(('"', after))
        } else if let Some(after) = tail.strip_prefix("&apos;") {
            Some(('\'', after))
        } else if let Some(after) = tail.strip_prefix("&#39;") {
            Some(('\'', after))
        } else if let Some(after) = tail
            .strip_prefix("&#x27;")
            .or_else(|| tail.strip_prefix("&#X27;"))
        {
            Some(('\'', after))
        } else if let Some(after) = tail.strip_prefix("&lt;") {
            Some(('<', after))
        } else if let Some(after) = tail.strip_prefix("&gt;") {
            Some(('>', after))
        } else {
            tail.strip_prefix("&amp;").map(|after| ('&', after))
        };
        if let Some((ch, after)) = matched {
            out.push(ch);
            rest = after;
        } else {
            out.push('&');
            rest = &tail[1..];
        }
    }
    out.push_str(rest);
    out.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn extract_meta_content(html: &str, property: &str) -> Option<String> {
    let needle_dq = format!("property=\"{property}\"");
    let needle_sq = format!("property='{property}'");
    for line in html.split("<meta ") {
        let end = line.find('>').unwrap_or(line.len());
        let tag = &line[..end];
        if !tag.contains(&needle_dq) && !tag.contains(&needle_sq) {
            continue;
        }
        let mut search_from = 0usize;
        while let Some(rel) = tag[search_from..].find("content=") {
            let pos = search_from + rel;
            let preceded_by_ws = pos == 0 || tag.as_bytes()[pos - 1].is_ascii_whitespace();
            search_from = pos + "content=".len();
            if !preceded_by_ws {
                continue;
            }
            let rest = &tag[search_from..];
            let quote = rest.chars().next()?;
            if quote != '"' && quote != '\'' {
                continue;
            }
            let inner = &rest[1..];
            let close = inner.find(quote)?;
            let cleaned = decode_html_entities(&inner[..close]);
            if !cleaned.is_empty() {
                return Some(cleaned);
            }
        }
    }
    None
}

fn parse_spotify_profile_html_og(user_id: &str, html: &str) -> Option<SpotifyPublicProfile> {
    let raw_title = extract_meta_content(html, "og:title")?;
    let display_name = raw_title
        .strip_suffix(" on Spotify")
        .or_else(|| raw_title.strip_suffix(" | Spotify"))
        .map(str::trim)
        .filter(|s| !s.is_empty() && !s.eq_ignore_ascii_case("Spotify"))
        .unwrap_or(user_id)
        .to_string();
    let avatar_url = extract_meta_content(html, "og:image").filter(|u| u.starts_with("https://"));
    Some(SpotifyPublicProfile {
        user_id: user_id.to_string(),
        display_name,
        avatar_url,
        followers_count: 0,
        profile_url: format!(
            "https://open.spotify.com/user/{}",
            percent_encode_query(user_id)
        ),
        is_following: false,
        playlists: Vec::new(),
        matched_ferric_handle: None,
        matched_ferric_display_name: None,
    })
}

fn fetch_spotify_profile_spclient_fallback(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    uid: &str,
) -> Result<Option<SpotifyPublicProfile>, SpotifyWebSyncError> {
    let encoded_uid = percent_encode_query(uid);
    for host in [
        "https://spclient.wg.spotify.com",
        "https://guc-spclient.spotify.com",
    ] {
        let url = format!(
            "{host}/user-profile-view/v3/profile/{encoded_uid}?playlist_limit=200&market=from_token"
        );
        for attempt in 0..2 {
            let mut req = agent
                .get(&url)
                .header("Authorization", &format!("Bearer {access_token}"))
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", SPOTIFY_WEB_UA);
            if !client_token.is_empty() {
                req = req.header("client-token", client_token.as_str());
            }
            let Ok(resp) = req.call() else {
                break;
            };
            let status = resp.status().as_u16();
            if status == 401 {
                return Err(SpotifyWebSyncError::AuthExpired);
            }
            if status == 403 && attempt == 0 {
                invalidate_cached_client_token();
                if let Ok(fresh) = fetch_client_token(agent) {
                    *client_token = fresh;
                    continue;
                }
                break;
            }
            if status != 200 {
                break;
            }
            let Ok(bytes) = resp
                .into_body()
                .into_with_config()
                .limit(2 * 1024 * 1024)
                .read_to_vec()
            else {
                break;
            };
            if let Ok(val) = serde_json::from_slice::<Value>(&bytes) {
                return Ok(Some(parse_spotify_spclient_profile_json(uid, &val)));
            }
            break;
        }
    }
    Ok(None)
}

fn fetch_spotify_profile_html_fallback(
    agent: &ureq::Agent,
    uid: &str,
) -> Option<SpotifyPublicProfile> {
    let url = format!(
        "https://open.spotify.com/user/{}",
        percent_encode_query(uid)
    );
    let resp = fetch_allowlisted_spotify_get(agent, &url)?;
    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(512 * 1024)
        .read_to_vec()
        .ok()?;
    let html = String::from_utf8_lossy(&bytes);
    parse_spotify_profile_html_og(uid, &html)
}

/// Fetch any public Spotify user profile + their public playlists + current follow status.
/// Caches lookups for 60s and falls back cleanly from `api.spotify.com/v1` (which aggressively
/// rate-limits web tokens with HTTP 429) to `spclient` `user-profile-view/v3` and public OG HTML.
pub fn fetch_spotify_user_profile(
    access_token: &str,
    raw_user_or_url: &str,
) -> Result<SpotifyPublicProfile, SpotifyWebSyncError> {
    let uid = parse_spotify_user_id(raw_user_or_url).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest(
            "Invalid Spotify user ID or profile link (expected open.spotify.com/user/<id>)"
                .to_string(),
        )
    })?;
    let token_fp = spotify_token_fingerprint(access_token);
    if let Some(hit) = cached_spotify_profile(&token_fp, &uid) {
        return Ok(hit);
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent).unwrap_or_default();
    let encoded_uid = percent_encode_query(&uid);
    let user_url = format!("https://api.spotify.com/v1/users/{encoded_uid}");
    let rest_res = if client_token.is_empty() || is_spotify_rest_in_429_cooldown() {
        Err(SpotifyWebSyncError::FallbackToRest(
            "bypassing rate-limited REST /v1".to_string(),
        ))
    } else {
        spotify_rest_json(
            &agent,
            "GET",
            &user_url,
            access_token,
            &mut client_token,
            None,
        )
    };

    if matches!(&rest_res, Err(SpotifyWebSyncError::AuthExpired)) {
        return Err(SpotifyWebSyncError::AuthExpired);
    }

    if let Ok(user_val) = rest_res {
        let mut merged_items: Vec<Value> = Vec::new();
        let mut hit_pl_429 = false;
        let mut rest_incomplete = false;
        let mut rest_total: Option<usize> = None;
        for page in 0..4_usize {
            let offset = page * 50;
            let pl_url = format!(
                "https://api.spotify.com/v1/users/{encoded_uid}/playlists?limit=50&offset={offset}"
            );
            match spotify_rest_json(
                &agent,
                "GET",
                &pl_url,
                access_token,
                &mut client_token,
                None,
            ) {
                Ok(v) => {
                    if let Some(tot) = v.get("total").and_then(Value::as_u64) {
                        rest_total = Some(tot as usize);
                    }
                    let has_next = v
                        .get("next")
                        .and_then(Value::as_str)
                        .is_some_and(|s| !s.trim().is_empty());
                    let count = v
                        .get("items")
                        .and_then(Value::as_array)
                        .map(|arr| {
                            merged_items.extend(arr.iter().cloned());
                            arr.len()
                        })
                        .unwrap_or(0);
                    if !has_next || count < 50 || merged_items.len() >= 200 {
                        break;
                    }
                }
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(SpotifyWebSyncError::FallbackToRest(msg)) if msg.contains("HTTP 429") => {
                    hit_pl_429 = true;
                    rest_incomplete = true;
                    break;
                }
                Err(_) => {
                    rest_incomplete = true;
                    break;
                }
            }
        }
        let playlists_val = if merged_items.is_empty() {
            None
        } else {
            Some(json!({ "items": merged_items }))
        };
        let (is_following, follow_known) = if hit_pl_429 || is_spotify_rest_in_429_cooldown() {
            (false, false)
        } else {
            let follow_url = format!(
                "https://api.spotify.com/v1/me/following/contains?type=user&ids={encoded_uid}"
            );
            match spotify_rest_json(
                &agent,
                "GET",
                &follow_url,
                access_token,
                &mut client_token,
                None,
            ) {
                Ok(v) => (
                    v.as_array()
                        .and_then(|a| a.first())
                        .and_then(Value::as_bool)
                        .unwrap_or(false),
                    true,
                ),
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                Err(_) => (false, false),
            }
        };

        let mut prof =
            parse_spotify_user_profile_json(&uid, &user_val, playlists_val.as_ref(), is_following);
        let needs_spclient_playlists = prof.playlists.is_empty()
            || hit_pl_429
            || rest_incomplete
            || rest_total.is_some_and(|tot| prof.playlists.len() < tot.min(200));
        if needs_spclient_playlists
            && let Some(sp_prof) = fetch_spotify_profile_spclient_fallback(
                &agent,
                access_token,
                &mut client_token,
                &uid,
            )?
        {
            if prof.playlists.is_empty() {
                prof.playlists = sp_prof.playlists;
            } else {
                let mut seen: HashSet<String> =
                    prof.playlists.iter().map(|p| p.id.clone()).collect();
                for pl in sp_prof.playlists {
                    if prof.playlists.len() >= 200 {
                        break;
                    }
                    if seen.insert(pl.id.clone()) {
                        prof.playlists.push(pl);
                    }
                }
            }
            if prof.followers_count == 0 {
                prof.followers_count = sp_prof.followers_count;
            }
            if !follow_known {
                prof.is_following = sp_prof.is_following;
            }
        }
        if !hit_pl_429 && follow_known {
            store_spotify_profile_cache(&token_fp, &uid, &prof);
        }
        return Ok(prof);
    }

    // REST /v1/users/{id} failed or returned 429: fall back without issuing extra /v1 requests.
    // Do not poison the 60s cache with degraded fallback profiles whose `is_following` is unknown.
    if let Some(sp_prof) =
        fetch_spotify_profile_spclient_fallback(&agent, access_token, &mut client_token, &uid)?
    {
        return Ok(sp_prof);
    }
    if let Some(og_prof) = fetch_spotify_profile_html_fallback(&agent, &uid) {
        return Ok(og_prof);
    }
    match rest_res {
        Err(SpotifyWebSyncError::AuthExpired) => Err(SpotifyWebSyncError::AuthExpired),
        Err(err) => Err(err),
        Ok(_) => Err(SpotifyWebSyncError::FallbackToRest(
            "Could not load Spotify profile right now".to_string(),
        )),
    }
}

fn spclient_follow_target_uris(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: &mut String,
    target_uris: &[String],
    follow: bool,
) -> Result<bool, SpotifyWebSyncError> {
    let payload = json!({ "target_uris": target_uris }).to_string();
    for host in [
        "https://spclient.wg.spotify.com",
        "https://guc-spclient.spotify.com",
    ] {
        let url = format!("{host}/socialgraph/v2/following?format=json");
        for attempt in 0..2 {
            let res = if follow {
                let mut req = agent
                    .post(&url)
                    .header("Authorization", &format!("Bearer {access_token}"))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("Origin", "https://open.spotify.com")
                    .header("Referer", "https://open.spotify.com/")
                    .header("User-Agent", SPOTIFY_WEB_UA);
                if !client_token.is_empty() {
                    req = req.header("client-token", client_token.as_str());
                }
                req.send(payload.as_bytes())
            } else {
                let mut req = agent
                    .delete(&url)
                    .header("Authorization", &format!("Bearer {access_token}"))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("Origin", "https://open.spotify.com")
                    .header("Referer", "https://open.spotify.com/")
                    .header("User-Agent", SPOTIFY_WEB_UA);
                if !client_token.is_empty() {
                    req = req.header("client-token", client_token.as_str());
                }
                req.force_send_body().send(payload.as_bytes())
            };
            let Ok(resp) = res else {
                break;
            };
            let status = resp.status().as_u16();
            if status == 401 {
                return Err(SpotifyWebSyncError::AuthExpired);
            }
            if status == 403 && attempt == 0 {
                invalidate_cached_client_token();
                if let Ok(fresh) = fetch_client_token(agent) {
                    *client_token = fresh;
                    continue;
                }
                break;
            }
            if (200..300).contains(&status) {
                return Ok(true);
            }
            break;
        }
    }
    Ok(false)
}

/// Follow or unfollow another Spotify user on the signed-in Spotify account.
/// Uses Spotify Web Player's `spclient` Social Graph v2 first to avoid aggressive HTTP 429 limits
/// on public REST `/v1/me/following`, falling back to REST only when not in 429 cooldown.
pub fn set_spotify_follow_user(
    access_token: &str,
    raw_user_or_url: &str,
    follow: bool,
) -> Result<(), SpotifyWebSyncError> {
    let uid = parse_spotify_user_id(raw_user_or_url).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify user ID".to_string())
    })?;
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent).unwrap_or_default();
    let target_uris = vec![format!("spotify:user:{uid}")];
    if spclient_follow_target_uris(
        &agent,
        access_token,
        &mut client_token,
        &target_uris,
        follow,
    )? {
        invalidate_spotify_profile_cache(&uid);
        return Ok(());
    }
    if is_spotify_rest_in_429_cooldown() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Spotify temporarily rate-limited follow actions. Wait a moment and try again."
                .to_string(),
        ));
    }
    if client_token.is_empty() {
        client_token = fetch_client_token(&agent)?;
    }
    let url = format!(
        "https://api.spotify.com/v1/me/following?type=user&ids={}",
        percent_encode_query(&uid)
    );
    let method = if follow { "PUT" } else { "DELETE" };
    let body = if follow { Some(json!({})) } else { None };
    let _ = spotify_rest_json(
        &agent,
        method,
        &url,
        access_token,
        &mut client_token,
        body.as_ref(),
    )?;
    invalidate_spotify_profile_cache(&uid);
    Ok(())
}

/// Follow / save another user's public Spotify playlist directly into the signed-in user's Spotify library.
pub fn follow_spotify_playlist(
    access_token: &str,
    playlist_id: &str,
    public: bool,
) -> Result<(), SpotifyWebSyncError> {
    let pid = clean_spotify_playlist_id(playlist_id).ok_or_else(|| {
        SpotifyWebSyncError::FallbackToRest("Invalid Spotify playlist ID".to_string())
    })?;
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent).unwrap_or_default();
    let canonical_uri = format!("spotify:playlist:{pid}");
    match fetch_spotify_username_pathfinder(&agent, access_token, &mut client_token) {
        Err(SpotifyWebSyncError::AuthExpired) => return Err(SpotifyWebSyncError::AuthExpired),
        Ok(Some(username)) if !username.trim().is_empty() => {
            let now_ms = std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            let add_body = json!({
                "deltas": [{
                    "ops": [{
                        "kind": "ADD",
                        "add": {
                            "addFirst": true,
                            "items": [{
                                "uri": canonical_uri,
                                "attributes": { "timestamp": now_ms }
                            }]
                        }
                    }],
                    "info": { "source": { "client": "WEBPLAYER" } }
                }],
                "wantResultingRevisions": true,
                "wantSyncResult": true
            });
            let path = format!("/user/{}/rootlist/changes", percent_encode_query(&username));
            match spclient_playlist_post_json(
                &agent,
                access_token,
                &mut client_token,
                &path,
                &add_body,
            ) {
                Ok(val) if spclient_rootlist_mutation_applied(&val) => return Ok(()),
                Err(SpotifyWebSyncError::AuthExpired) => {
                    return Err(SpotifyWebSyncError::AuthExpired);
                }
                _ => {}
            }
        }
        _ => {}
    }
    if is_spotify_rest_in_429_cooldown() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Spotify temporarily rate-limited playlist follow actions. Wait a moment and try again."
                .to_string(),
        ));
    }
    if client_token.is_empty() {
        client_token = fetch_client_token(&agent)?;
    }
    let url = format!("https://api.spotify.com/v1/playlists/{pid}/followers");
    let _ = spotify_rest_json(
        &agent,
        "PUT",
        &url,
        access_token,
        &mut client_token,
        Some(&json!({ "public": public })),
    )?;
    Ok(())
}

fn parse_spotify_friend_activity_json(val: &Value) -> Vec<SpotifyFriendActivity> {
    let Some(friends) = val.get("friends").and_then(Value::as_array) else {
        return Vec::new();
    };
    let mut out = Vec::new();
    for item in friends.iter().take(40) {
        let user_uri = item
            .pointer("/user/uri")
            .and_then(Value::as_str)
            .unwrap_or("");
        let user_id = parse_spotify_user_id(user_uri).unwrap_or_default();
        let display_name = item
            .pointer("/user/name")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&user_id)
            .to_string();
        let avatar_url = item
            .pointer("/user/imageUrl")
            .and_then(Value::as_str)
            .filter(|s| s.starts_with("https://"))
            .map(ToOwned::to_owned);
        let track_uri = item
            .pointer("/track/uri")
            .and_then(Value::as_str)
            .unwrap_or("");
        let clean_track = track_uri
            .strip_prefix("spotify:track:")
            .unwrap_or("")
            .trim();
        let title = item
            .pointer("/track/name")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        if title.is_empty() || display_name.is_empty() {
            continue;
        }
        let artist = item
            .pointer("/track/artist/name")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("Unknown Artist")
            .to_string();
        let album = item
            .pointer("/track/album/name")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        let context_name = item
            .pointer("/track/context/name")
            .and_then(Value::as_str)
            .map(str::trim)
            .unwrap_or("")
            .to_string();
        let ts_ms = item.get("timestamp").and_then(Value::as_i64).unwrap_or(0);
        let timestamp_secs = if ts_ms > 10_000_000_000 {
            ts_ms / 1000
        } else {
            ts_ms
        };
        out.push(SpotifyFriendActivity {
            user_id,
            display_name,
            avatar_url,
            track_id: if clean_track.is_empty() {
                String::new()
            } else {
                format!("spotify:{clean_track}")
            },
            title,
            artist,
            album,
            context_name,
            timestamp_secs,
        });
    }
    out
}

/// Best-effort Spotify Friend Activity lookup (`presence-view/v1/buddylist`).
/// Never errors or invalidates Spotify auth; returns empty when unavailable on web tokens.
pub fn fetch_spotify_friend_activity_best_effort(access_token: &str) -> Vec<SpotifyFriendActivity> {
    if access_token.trim().is_empty() {
        return Vec::new();
    }
    let agent = pathfinder_agent();
    for url in [
        "https://guc-spclient.spotify.com/presence-view/v1/buddylist",
        "https://spclient.wg.spotify.com/presence-view/v1/buddylist",
    ] {
        let Ok(resp) = agent
            .get(url)
            .header("Authorization", &format!("Bearer {}", access_token.trim()))
            .header("Accept", "application/json")
            .header("User-Agent", SPOTIFY_WEB_UA)
            .call()
        else {
            continue;
        };
        if resp.status().as_u16() != 200 {
            continue;
        }
        let Ok(bytes) = resp
            .into_body()
            .into_with_config()
            .limit(1024 * 1024)
            .read_to_vec()
        else {
            continue;
        };
        if let Ok(val) = serde_json::from_slice::<Value>(&bytes) {
            let parsed = parse_spotify_friend_activity_json(&val);
            if !parsed.is_empty() {
                return parsed;
            }
        }
    }
    Vec::new()
}

fn parse_spotify_spclient_follows_json(val: &Value) -> Vec<SpotifyFollowUser> {
    let arr = val
        .get("profiles")
        .or_else(|| val.get("items"))
        .and_then(Value::as_array);
    let Some(items) = arr else {
        return Vec::new();
    };
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for entry in items {
        let raw_id = entry
            .get("uri")
            .or_else(|| entry.get("id"))
            .and_then(Value::as_str)
            .unwrap_or("");
        let Some(uid) = parse_spotify_user_id(raw_id) else {
            continue;
        };
        if !seen.insert(uid.to_ascii_lowercase()) {
            continue;
        }
        let display_name = entry
            .get("name")
            .or_else(|| entry.get("display_name"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&uid)
            .to_string();
        let avatar_url = entry
            .get("image_url")
            .or_else(|| entry.get("imageUrl"))
            .and_then(Value::as_str)
            .and_then(normalize_spotify_image_uri)
            .or_else(|| pick_best_cover_url(entry.get("images")));
        let followers_count = entry
            .get("followers_count")
            .and_then(Value::as_u64)
            .or_else(|| entry.pointer("/followers/total").and_then(Value::as_u64))
            .unwrap_or(0);
        let profile_url = format!(
            "https://open.spotify.com/user/{}",
            percent_encode_query(&uid)
        );
        out.push(SpotifyFollowUser {
            user_id: uid,
            display_name,
            avatar_url,
            followers_count,
            profile_url,
            ..Default::default()
        });
    }
    out
}

fn fetch_spotify_self_user_id_best_effort(
    agent: &ureq::Agent,
    access_token: &str,
    client_token: Option<&str>,
) -> Option<String> {
    if let Some(ct) = client_token.filter(|s| !s.is_empty()) {
        let mut ct_mut = ct.to_string();
        if let Ok(val) = call_pathfinder(
            agent,
            access_token,
            &mut ct_mut,
            "profileAttributes",
            HASH_PROFILE_ATTRIBUTES,
            json!({}),
        ) {
            let pid = parse_profile_user_id(&val);
            if let Some(parsed) = parse_spotify_user_id(&pid) {
                return Some(parsed);
            }
        }
    }
    let mut req = agent
        .get("https://api.spotify.com/v1/me")
        .header("Authorization", &format!("Bearer {}", access_token.trim()))
        .header("Accept", "application/json")
        .header("Origin", "https://open.spotify.com")
        .header("Referer", "https://open.spotify.com/")
        .header("User-Agent", SPOTIFY_WEB_UA);
    if let Some(ct) = client_token.filter(|s| !s.is_empty()) {
        req = req.header("client-token", ct);
    }
    let resp = req.call().ok()?;
    if resp.status().as_u16() != 200 {
        return None;
    }
    let bytes = resp
        .into_body()
        .into_with_config()
        .limit(256 * 1024)
        .read_to_vec()
        .ok()?;
    let val: Value = serde_json::from_slice(&bytes).ok()?;
    val.get("id")
        .and_then(Value::as_str)
        .and_then(parse_spotify_user_id)
}

/// Best-effort Spotify followers/following list lookup via Spotify's internal client endpoint
/// (`user-profile-view/v3/profile/{user_id}/{followers|following}?market=from_token`).
/// Never errors or invalidates Spotify auth; surfaces a concise note when blocked or unavailable.
pub fn fetch_spotify_profile_follows_best_effort(
    access_token: &str,
    target_user_id: Option<&str>,
    followers: bool,
) -> SpotifyFollowsResult {
    let tok = access_token.trim();
    if tok.is_empty() {
        return SpotifyFollowsResult {
            profiles: Vec::new(),
            note: Some("Sign in to Spotify to sync Spotify followers & following".to_string()),
        };
    }
    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent).ok();
    let uid = target_user_id
        .and_then(parse_spotify_user_id)
        .or_else(|| fetch_spotify_self_user_id_best_effort(&agent, tok, client_token.as_deref()));
    let Some(uid) = uid else {
        return SpotifyFollowsResult {
            profiles: Vec::new(),
            note: Some(
                "Could not resolve your Spotify user ID. Link your Spotify User ID in Profile or re-sync Spotify."
                    .to_string(),
            ),
        };
    };

    let kind = if followers { "followers" } else { "following" };
    let encoded_uid = percent_encode_query(&uid);
    let mut last_status: Option<u16> = None;
    for host in [
        "https://spclient.wg.spotify.com",
        "https://guc-spclient.spotify.com",
    ] {
        let url =
            format!("{host}/user-profile-view/v3/profile/{encoded_uid}/{kind}?market=from_token");
        for attempt in 0..2 {
            let mut req = agent
                .get(&url)
                .header("Authorization", &format!("Bearer {tok}"))
                .header("Accept", "application/json")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", SPOTIFY_WEB_UA);
            if let Some(ref ct) = client_token {
                req = req.header("client-token", ct);
            }
            let Ok(resp) = req.call() else {
                break;
            };
            let status = resp.status().as_u16();
            last_status = Some(status);
            if status == 403 && attempt == 0 {
                invalidate_cached_client_token();
                if let Ok(fresh) = fetch_client_token(&agent) {
                    client_token = Some(fresh);
                    continue;
                }
                break;
            }
            if status != 200 {
                break;
            }
            let Ok(bytes) = resp
                .into_body()
                .into_with_config()
                .limit(2 * 1024 * 1024)
                .read_to_vec()
            else {
                break;
            };
            if let Ok(val) = serde_json::from_slice::<Value>(&bytes) {
                let parsed = parse_spotify_spclient_follows_json(&val);
                let note = if parsed.is_empty() {
                    Some(format!("No visible Spotify {kind} returned for @{uid}"))
                } else {
                    None
                };
                return SpotifyFollowsResult {
                    profiles: parsed,
                    note,
                };
            }
            break;
        }
    }

    let note = match last_status {
        Some(401 | 403) => format!(
            "Spotify restricted {kind} list for this session (HTTP {}). Use Spotify Profile link search or link your Spotify ID in Ferric Profile.",
            last_status.unwrap_or(403)
        ),
        Some(code) => format!("Spotify {kind} list temporarily unavailable (HTTP {code})."),
        None => format!("Could not reach Spotify {kind} endpoint right now."),
    };
    SpotifyFollowsResult {
        profiles: Vec::new(),
        note: Some(note),
    }
}

fn parse_spotify_search_users_json(val: &Value) -> Vec<SpotifyFollowUser> {
    let Some(items) = val
        .pointer("/data/searchV2/users/items")
        .and_then(Value::as_array)
    else {
        return Vec::new();
    };
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for entry in items {
        let data = entry.get("data").unwrap_or(entry);
        let raw_id = data
            .get("uri")
            .or_else(|| data.get("username"))
            .or_else(|| data.get("id"))
            .or_else(|| entry.get("uri"))
            .and_then(Value::as_str)
            .unwrap_or("");
        let Some(uid) = parse_spotify_user_id(raw_id) else {
            continue;
        };
        if !seen.insert(uid.to_ascii_lowercase()) {
            continue;
        }
        let display_name = data
            .get("displayName")
            .or_else(|| data.get("name"))
            .or_else(|| data.get("display_name"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(&uid)
            .to_string();
        let avatar_url = pick_best_cover_url(data.pointer("/avatar/sources"))
            .or_else(|| pick_best_cover_url(data.pointer("/image/sources")))
            .or_else(|| {
                data.get("imageUrl")
                    .or_else(|| data.get("image_url"))
                    .and_then(Value::as_str)
                    .and_then(normalize_spotify_image_uri)
            });
        let followers_count = data
            .get("followersCount")
            .or_else(|| data.get("followers_count"))
            .and_then(Value::as_u64)
            .unwrap_or(0);
        let profile_url = format!(
            "https://open.spotify.com/user/{}",
            percent_encode_query(&uid)
        );
        out.push(SpotifyFollowUser {
            user_id: uid,
            display_name,
            avatar_url,
            followers_count,
            profile_url,
            ..Default::default()
        });
    }
    out
}

/// Search Spotify users by display name, username, or profile URL via Pathfinder `searchUsers`.
/// Falls back to direct profile lookup when given a Spotify profile URL/URI or exact user ID.
pub fn search_spotify_users(
    access_token: &str,
    raw_query: &str,
) -> Result<Vec<SpotifyFollowUser>, SpotifyWebSyncError> {
    let query = raw_query.trim();
    if query.is_empty() {
        return Err(SpotifyWebSyncError::FallbackToRest(
            "Enter a Spotify display name, username, or profile link".to_string(),
        ));
    }
    if query.contains("open.spotify.com/user/") || query.starts_with("spotify:user:") {
        let prof = fetch_spotify_user_profile(access_token, query)?;
        return Ok(vec![SpotifyFollowUser {
            user_id: prof.user_id,
            display_name: prof.display_name,
            avatar_url: prof.avatar_url,
            followers_count: prof.followers_count,
            profile_url: prof.profile_url,
            ..Default::default()
        }]);
    }

    let agent = pathfinder_agent();
    let mut client_token = fetch_client_token(&agent)?;
    let search_res = call_pathfinder(
        &agent,
        access_token,
        &mut client_token,
        "searchUsers",
        HASH_SEARCH_USERS,
        json!({
            "searchTerm": query,
            "offset": 0,
            "limit": 20,
            "numberOfTopResults": 20,
            "includeAudiobooks": true,
            "includePreReleases": false,
            "includeAlbumPreReleases": false,
            "includeAuthors": false,
            "includeEpisodeContentRatingsV2": false
        }),
    );

    match search_res {
        Ok(val) => {
            let mut results = parse_spotify_search_users_json(&val);
            if results.is_empty()
                && !query.contains(char::is_whitespace)
                && parse_spotify_user_id(query).is_some()
            {
                match fetch_spotify_user_profile(access_token, query) {
                    Ok(prof) => results.push(SpotifyFollowUser {
                        user_id: prof.user_id,
                        display_name: prof.display_name,
                        avatar_url: prof.avatar_url,
                        followers_count: prof.followers_count,
                        profile_url: prof.profile_url,
                        ..Default::default()
                    }),
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        return Err(SpotifyWebSyncError::AuthExpired);
                    }
                    Err(_) => {}
                }
            }
            Ok(results)
        }
        Err(SpotifyWebSyncError::AuthExpired) => Err(SpotifyWebSyncError::AuthExpired),
        Err(err) => {
            if !query.contains(char::is_whitespace) && parse_spotify_user_id(query).is_some() {
                match fetch_spotify_user_profile(access_token, query) {
                    Ok(prof) => {
                        return Ok(vec![SpotifyFollowUser {
                            user_id: prof.user_id,
                            display_name: prof.display_name,
                            avatar_url: prof.avatar_url,
                            followers_count: prof.followers_count,
                            profile_url: prof.profile_url,
                            ..Default::default()
                        }]);
                    }
                    Err(SpotifyWebSyncError::AuthExpired) => {
                        return Err(SpotifyWebSyncError::AuthExpired);
                    }
                    Err(_) => {}
                }
            }
            Err(err)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn extracts_sp_dc_from_cookie_header() {
        let header = "sp_t=abc; sp_dc=AQBc123XYZ; sp_key=def";
        assert_eq!(extract_sp_dc(header).as_deref(), Some("AQBc123XYZ"));
        assert_eq!(
            clean_spotify_playlist_id("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"),
            Some("37i9dQZF1DXcBWIGoYBM5M")
        );
        assert_eq!(clean_spotify_playlist_id("spotify:playlist:../bad"), None);
        assert_eq!(
            clean_spotify_track_uri("2plbrEY59IikOBgBGLjaoe").as_deref(),
            Some("spotify:track:2plbrEY59IikOBgBGLjaoe")
        );
        assert_eq!(
            clean_spotify_track_uri("spotify:track:2plbrEY59IikOBgBGLjaoe").as_deref(),
            Some("spotify:track:2plbrEY59IikOBgBGLjaoe")
        );
        assert_eq!(clean_spotify_track_uri("bad/uri"), None);
    }

    #[test]
    fn ignores_missing_or_empty_sp_dc() {
        assert_eq!(extract_sp_dc("sp_t=abc; sp_key=def"), None);
        assert_eq!(extract_sp_dc("sp_dc=; sp_t=abc"), None);
        assert_eq!(extract_sp_dc(""), None);
    }

    #[test]
    fn parses_spotify_rich_home_shortcuts_shelves_stations_and_filters_podcasts() {
        let home_json = json!({
            "data": {
                "home": {
                    "sectionContainer": {
                        "sections": {
                            "items": [
                                {
                                    "data": { "__typename": "HomeShortsSectionData" },
                                    "sectionItems": {
                                        "items": [
                                            {
                                                "uri": "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
                                                "content": {
                                                    "data": {
                                                        "__typename": "Playlist",
                                                        "name": "Today's Top Hits",
                                                        "description": "Hottest hits",
                                                        "images": { "items": [{ "sources": [{ "url": "https://i.scdn.co/image/abc", "height": 640 }] }] }
                                                    }
                                                }
                                            },
                                            {
                                                "uri": "spotify:show:999podcast",
                                                "content": { "data": { "__typename": "Podcast", "name": "Ignored Show" } }
                                            }
                                        ]
                                    }
                                },
                                {
                                    "data": {
                                        "__typename": "HomeGenericSectionData",
                                        "title": { "transformedLabel": "Made For You" }
                                    },
                                    "sectionItems": {
                                        "items": [
                                            {
                                                "uri": "spotify:playlist:37i9dQZF1E35abc123",
                                                "content": {
                                                    "data": {
                                                        "__typename": "Playlist",
                                                        "name": "Daily Mix 1",
                                                        "description": "NIKI, Laufey and more"
                                                    }
                                                }
                                            },
                                            {
                                                "uri": "spotify:album:4aawyAB9vmqN3uQ7FjRGTy",
                                                "content": {
                                                    "data": {
                                                        "__typename": "Album",
                                                        "name": "Nicole",
                                                        "artists": { "items": [{ "profile": { "name": "NIKI" } }] }
                                                    }
                                                }
                                            }
                                        ]
                                    }
                                },
                                {
                                    "data": {
                                        "__typename": "HomeGenericSectionData",
                                        "title": { "transformedLabel": "Podcasts for you" }
                                    },
                                    "sectionItems": {
                                        "items": [
                                            {
                                                "uri": "spotify:playlist:37i9dQZF1DX000",
                                                "content": { "data": { "__typename": "Playlist", "name": "Talk" } }
                                            }
                                        ]
                                    }
                                },
                                {
                                    "data": {
                                        "__typename": "HomeGenericSectionData",
                                        "title": { "transformedLabel": "Recommended Stations" }
                                    },
                                    "sectionItems": {
                                        "items": [
                                            {
                                                "uri": "spotify:playlist:37i9dQZF1E4oee5QSbfqLN",
                                                "content": {
                                                    "data": {
                                                        "__typename": "Playlist",
                                                        "name": "Billie Eilish Radio",
                                                        "description": "With Laufey, Clairo"
                                                    }
                                                }
                                            }
                                        ]
                                    }
                                }
                            ]
                        }
                    }
                }
            }
        });
        let rich = parse_spotify_rich_home(&home_json);
        assert_eq!(rich.shortcuts.len(), 1);
        assert_eq!(
            rich.shortcuts[0].browse_id,
            "sp:playlist:37i9dQZF1DXcBWIGoYBM5M"
        );
        assert_eq!(rich.shelves.len(), 1);
        assert_eq!(rich.shelves[0].title, "Made For You");
        assert_eq!(rich.shelves[0].cards.len(), 2);
        assert_eq!(rich.shelves[0].cards[1].kind, SpotifyHomeCardKind::Album);
        assert_eq!(rich.stations.len(), 1);
        assert_eq!(rich.stations[0].playlist_id, "37i9dQZF1E4oee5QSbfqLN");
    }

    #[test]
    fn parses_song_radio_seed_and_apollo_and_weaves_bart_cadence() {
        let seed_json = json!({
            "mediaItems": [{ "uri": "spotify:playlist:37i9dQZF1E8Mg8T3yaznsu" }]
        });
        assert_eq!(
            parse_seed_to_playlist_id(&seed_json).as_deref(),
            Some("37i9dQZF1E8Mg8T3yaznsu")
        );

        let apollo_json = json!({
            "tracks": [
                { "uri": "spotify:track:2plbrEY59IikOBgBGLjaoe" },
                { "uri": "spotify:track:7HDdZDjTsBdBCGiM7yZWeI" },
                { "uri": "spotify:track:2plbrEY59IikOBgBGLjaoe" }
            ]
        });
        assert_eq!(
            parse_radio_apollo_track_ids(&apollo_json),
            vec![
                "2plbrEY59IikOBgBGLjaoe".to_string(),
                "7HDdZDjTsBdBCGiM7yZWeI".to_string()
            ]
        );

        let mk = |id: &str, title: &str, artist: &str| Track {
            id: format!("spotify:{id}"),
            title: title.to_string(),
            artist: artist.to_string(),
            album: "Alb".to_string(),
            duration_ms: 200_000,
            path: None,
            source: TrackSource::Spotify,
            codec: "OGG".to_string(),
            sample_rate: 44_100,
            bit_depth: 16,
            bitrate_kbps: 320,
            isrc: None,
            spotify_id: Some(id.to_string()),
            youtube_video_id: None,
            thumbnail_url: None,
            replay_gain_db: 0,
            liked: false,
        };
        let exploit = vec![
            mk("e1", "Song 1", "Artist A"),
            mk("e2", "Song 2", "Artist A"),
            mk("e3", "Song 3", "Artist B"),
        ];
        let explore = vec![
            mk("x1", "Fresh 1", "Artist C"),
            mk("x2", "Fresh 2", "Artist D"),
        ];
        let woven = weave_spotify_bart_picks(exploit, explore, 0, 5);
        assert_eq!(woven.len(), 5);
        // Strict artist spacing: Artist A must not appear back-to-back
        for pair in woven.windows(2) {
            assert_ne!(
                primary_artist_key(&pair[0].artist),
                primary_artist_key(&pair[1].artist),
                "BaRT weaver must separate consecutive tracks by the same primary artist"
            );
        }
    }

    #[test]
    fn parses_raw_and_quoted_token_json() {
        let raw = r#"{"accessToken":"tok_123","isAnonymous":false}"#;
        assert_eq!(parse_web_token_json(raw).unwrap(), "tok_123");

        let quoted = serde_json::to_string(raw).unwrap();
        assert_eq!(parse_web_token_json(&quoted).unwrap(), "tok_123");
    }

    #[test]
    fn rejects_anonymous_and_error_payloads() {
        let anon = r#"{"accessToken":"x","isAnonymous":true}"#;
        assert!(parse_web_token_json(anon).is_err());
        assert!(parse_web_token_json("ERR:boom").is_err());
        assert!(parse_web_token_json("<!DOCTYPE html><html></html>").is_err());
        assert!(parse_web_token_json("").is_err());
    }

    #[test]
    fn parses_pathfinder_profile_liked_library_and_playlist() {
        let profile = json!({
            "data": { "me": { "profile": { "name": "Rafly", "username": "u123" } } }
        });
        assert_eq!(parse_profile_display_name(&profile), "Rafly");
        assert_eq!(parse_profile_user_id(&profile), "u123");

        let liked = json!({
            "data": {
                "me": {
                    "library": {
                        "tracks": {
                            "totalCount": 1,
                            "items": [{
                                "track": {
                                    "_uri": "spotify:track:7HDdZDjTsBdBCGiM7yZWeI",
                                    "data": {
                                        "__typename": "Track",
                                        "name": "Midnight Drive",
                                        "duration": { "totalMilliseconds": 201000 },
                                        "artists": { "items": [{ "profile": { "name": "LA UVA" } }] },
                                        "albumOfTrack": {
                                            "name": "Night EP",
                                            "coverArt": {
                                                "sources": [
                                                    { "height": 640, "url": "https://i.scdn.co/image/big" },
                                                    { "height": 300, "url": "https://i.scdn.co/image/med" }
                                                ]
                                            }
                                        }
                                    }
                                }
                            }]
                        }
                    }
                }
            }
        });
        let (tracks, total, raw_len) = parse_library_tracks_page(&liked);
        assert_eq!(total, Some(1));
        assert_eq!(raw_len, 1);
        assert_eq!(tracks.len(), 1);
        assert_eq!(tracks[0].id, "spotify:7HDdZDjTsBdBCGiM7yZWeI");
        assert_eq!(tracks[0].artist, "LA UVA");
        assert_eq!(tracks[0].album, "Night EP");
        assert_eq!(tracks[0].duration_ms, 201_000);
        assert_eq!(
            tracks[0].thumbnail_url.as_deref(),
            Some("https://i.scdn.co/image/big")
        );
        assert!(tracks[0].liked);

        let liked_with_filtered = json!({
            "data": {
                "me": {
                    "library": {
                        "tracks": {
                            "totalCount": 51,
                            "items": [
                                {
                                    "track": {
                                        "_uri": "spotify:track:7HDdZDjTsBdBCGiM7yZWeI",
                                        "data": {
                                            "__typename": "Track",
                                            "name": "Kept",
                                            "duration": { "totalMilliseconds": 200000 },
                                            "artists": { "items": [{ "profile": { "name": "A" } }] },
                                            "albumOfTrack": { "name": "B" }
                                        }
                                    }
                                },
                                {
                                    "track": {
                                        "_uri": "spotify:local:foo",
                                        "data": {
                                            "__typename": "LocalTrack",
                                            "name": "Filtered"
                                        }
                                    }
                                }
                            ]
                        }
                    }
                }
            }
        });
        let (kept, tot, raw_n) = parse_library_tracks_page(&liked_with_filtered);
        assert_eq!(tot, Some(51));
        assert_eq!(kept.len(), 1);
        assert_eq!(raw_n, 2);

        let library = json!({
            "data": {
                "me": {
                    "libraryV3": {
                        "items": [
                            { "item": { "_uri": "spotify:collection:tracks", "data": { "__typename": "PseudoPlaylist", "name": "Liked Songs" } } },
                            { "item": { "_uri": "spotify:playlist:abc123", "data": { "__typename": "Playlist", "name": "Late Night", "revisionId": "rev-9", "images": { "items": [{ "sources": [{ "height": 300, "url": "https://i.scdn.co/image/pl" }] }] } } } }
                        ]
                    }
                }
            }
        });
        let stubs = parse_library_playlists(&library);
        assert_eq!(stubs.len(), 1);
        assert_eq!(stubs[0].id, "abc123");
        assert_eq!(stubs[0].revision_id.as_deref(), Some("rev-9"));

        let playlist_v2 = json!({
            "data": {
                "playlistV2": {
                    "name": "Late Night",
                    "description": "Chill tracks",
                    "revisionId": "rev-10",
                    "content": {
                        "items": [
                            {
                                "itemV2": {
                                    "data": {
                                        "__typename": "Track",
                                        "uri": "spotify:track:7HDdZDjTsBdBCGiM7yZWeI",
                                        "name": "Midnight Drive",
                                        "trackDuration": { "totalMilliseconds": 201000 },
                                        "artists": { "items": [{ "profile": { "name": "LA UVA" } }] },
                                        "albumOfTrack": { "name": "Night EP" }
                                    }
                                }
                            },
                            {
                                "itemV2": {
                                    "data": {
                                        "__typename": "Episode",
                                        "uri": "spotify:episode:ep1",
                                        "name": "Podcast Ep"
                                    }
                                }
                            }
                        ]
                    }
                }
            }
        });
        let liked_set: HashSet<String> =
            ["7HDdZDjTsBdBCGiM7yZWeI".to_string()].into_iter().collect();
        let bundle = parse_playlist_v2_bundle(&stubs[0], &playlist_v2, &liked_set);
        assert_eq!(bundle.playlist.id, "spotify:playlist:abc123");
        assert_eq!(bundle.playlist.etag.as_deref(), Some("rev-10"));
        assert_eq!(bundle.playlist.track_count, 1);
        assert_eq!(bundle.tracks.len(), 1);
        assert!(bundle.tracks[0].liked);
    }

    #[test]
    fn classifies_spotify_premium_tier_fail_closed() {
        assert_eq!(
            classify_spotify_premium(Some("premium"), Some("premium")),
            SpotifyTierVerdict::Premium
        );
        assert_eq!(
            classify_spotify_premium(Some("PREMIUM"), None),
            SpotifyTierVerdict::Premium
        );
        assert_eq!(
            classify_spotify_premium(None, Some("premium")),
            SpotifyTierVerdict::Premium
        );
        assert_eq!(
            classify_spotify_premium(Some("free"), Some("free")),
            SpotifyTierVerdict::NotPremium("free".to_string())
        );
        assert_eq!(
            classify_spotify_premium(Some("open"), None),
            SpotifyTierVerdict::NotPremium("open".to_string())
        );
        assert_eq!(
            classify_spotify_premium(Some("premium"), Some("shuffle-restricted")),
            SpotifyTierVerdict::NotPremium("shuffle-restricted".to_string())
        );
        assert_eq!(
            classify_spotify_premium(None, None),
            SpotifyTierVerdict::Unknown
        );
        assert_eq!(
            classify_spotify_premium(Some("   "), Some("")),
            SpotifyTierVerdict::Unknown
        );
    }

    #[test]
    fn parses_account_attributes_and_bundle_hashes() {
        let acct = json!({
            "data": {
                "me": {
                    "account": {
                        "product": "free",
                        "attributes": { "catalogue": "free", "ads": true }
                    }
                }
            }
        });
        let (prod, cat) = parse_account_attributes_tier(&acct);
        assert_eq!(prod.as_deref(), Some("free"));
        assert_eq!(cat.as_deref(), Some("free"));
        assert_eq!(
            classify_spotify_premium(prod.as_deref(), cat.as_deref()),
            SpotifyTierVerdict::NotPremium("free".to_string())
        );

        let html = r#"<script src="https://open.spotifycdn.com/cdn/build/web-player/web-player.641ce497.js"></script>"#;
        assert_eq!(
            extract_web_bundle_url_from_html(html).as_deref(),
            Some("https://open.spotifycdn.com/cdn/build/web-player/web-player.641ce497.js")
        );

        let js = r#"new aX.l("accountAttributes","query","be4ce359daee01463ddb8e77536220e108e3d28105e12199f244d7a5954e9d14",null)"#;
        assert_eq!(
            extract_operation_hash_from_bundle(js, "accountAttributes").as_deref(),
            Some("be4ce359daee01463ddb8e77536220e108e3d28105e12199f244d7a5954e9d14")
        );
    }

    #[test]
    fn parses_home_recommended_stations_and_strips_html() {
        let payload = json!({
            "data": {
                "home": {
                    "sectionContainer": {
                        "sections": {
                            "items": [
                                {
                                    "data": {
                                        "__typename": "HomeGenericSectionData",
                                        "title": { "transformedLabel": "Recommended Stations" }
                                    },
                                    "sectionItems": {
                                        "items": [
                                            {
                                                "uri": "spotify:playlist:37i9dQZF1E4v1234567890",
                                                "content": {
                                                    "data": {
                                                        "__typename": "Playlist",
                                                        "uri": "spotify:playlist:37i9dQZF1E4v1234567890",
                                                        "name": "JVKE Radio",
                                                        "description": "With <a href=\"spotify:artist:1\">d4vd</a>, MAX, ZVC and more",
                                                        "images": {
                                                            "items": [{
                                                                "sources": [
                                                                    { "height": 300, "url": "https://pickasso.spotifycdn.com/image/ab67c0de0000deef/jvke" }
                                                                ]
                                                            }]
                                                        }
                                                    }
                                                }
                                            },
                                            {
                                                "uri": "spotify:playlist:37i9dQZF1E8a9876543210",
                                                "content": {
                                                    "data": {
                                                        "__typename": "Playlist",
                                                        "uri": "spotify:playlist:37i9dQZF1E8a9876543210",
                                                        "name": "Kill Bill Radio",
                                                        "description": "With SZA, Ariana Grande, Kendrick Lamar and more",
                                                        "images": {
                                                            "items": [{
                                                                "sources": [
                                                                    { "height": 300, "url": "https://seed-mix-image.spotifycdn.com/v6/img/killbill" }
                                                                ]
                                                            }]
                                                        }
                                                    }
                                                }
                                            }
                                        ]
                                    }
                                }
                            ]
                        }
                    }
                }
            }
        });
        let stations = parse_home_recommended_stations(&payload);
        assert_eq!(stations.len(), 2);
        assert_eq!(stations[0].playlist_id, "37i9dQZF1E4v1234567890");
        assert_eq!(stations[0].title, "JVKE Radio");
        assert_eq!(stations[0].display_name, "JVKE");
        assert_eq!(stations[0].subtitle, "With d4vd, MAX, ZVC and more");
        assert_eq!(
            stations[0].thumbnail_url.as_deref(),
            Some("https://pickasso.spotifycdn.com/image/ab67c0de0000deef/jvke")
        );
        assert_eq!(stations[1].display_name, "Kill Bill");
    }

    #[test]
    fn parses_spotify_social_user_ids_profiles_and_buddylist() {
        assert_eq!(
            parse_spotify_user_id("https://open.spotify.com/user/31abc_xyz?si=999").as_deref(),
            Some("31abc_xyz")
        );
        assert_eq!(
            parse_spotify_user_id("spotify:user:rafly.music").as_deref(),
            Some("rafly.music")
        );
        assert_eq!(parse_spotify_user_id("../evil"), None);

        let user = json!({
            "id": "rafly123",
            "display_name": "Rafly",
            "followers": { "total": 42 },
            "images": [{ "height": 300, "url": "https://i.scdn.co/image/avatar" }]
        });
        let pls = json!({
            "items": [{
                "id": "37i9dQZF1DXcBWIGoYBM5M",
                "name": "Late Night Drive",
                "description": "<i>Chill</i> vibes",
                "tracks": { "total": 18 },
                "owner": { "display_name": "Rafly" },
                "images": [{ "height": 640, "url": "https://i.scdn.co/image/cover" }]
            }]
        });
        let prof = parse_spotify_user_profile_json("rafly123", &user, Some(&pls), true);
        assert_eq!(prof.display_name, "Rafly");
        assert_eq!(prof.followers_count, 42);
        assert!(prof.is_following);
        assert_eq!(prof.playlists.len(), 1);
        assert_eq!(prof.playlists[0].description, "Chill vibes");

        let buddy = json!({
            "friends": [{
                "timestamp": 1735000000000_i64,
                "user": { "uri": "spotify:user:friend1", "name": "Budi", "imageUrl": "https://i.scdn.co/image/f1" },
                "track": {
                    "uri": "spotify:track:7HDdZDjTsBdBCGiM7yZWeI",
                    "name": "24K Magic",
                    "artist": { "name": "Bruno Mars" },
                    "album": { "name": "24K Magic" },
                    "context": { "name": "Party Mix" }
                }
            }]
        });
        let feed = parse_spotify_friend_activity_json(&buddy);
        assert_eq!(feed.len(), 1);
        assert_eq!(feed[0].user_id, "friend1");
        assert_eq!(feed[0].track_id, "spotify:7HDdZDjTsBdBCGiM7yZWeI");
        assert_eq!(feed[0].timestamp_secs, 1735000000);

        let sp_follows = json!({
            "profiles": [
                {
                    "uri": "spotify:user:rafly123",
                    "name": "Rafly",
                    "image_url": "https://i.scdn.co/image/p1",
                    "followers_count": 12
                },
                {
                    "uri": "spotify:user:rafly123",
                    "name": "Rafly Duplicate"
                },
                {
                    "uri": "spotify:user:budi99",
                    "name": "Budi",
                    "images": [{ "height": 300, "url": "https://i.scdn.co/image/p2" }]
                }
            ]
        });
        let parsed_flw = parse_spotify_spclient_follows_json(&sp_follows);
        assert_eq!(parsed_flw.len(), 2);
        assert_eq!(parsed_flw[0].user_id, "rafly123");
        assert_eq!(parsed_flw[0].followers_count, 12);
        assert_eq!(
            parsed_flw[1].avatar_url.as_deref(),
            Some("https://i.scdn.co/image/p2")
        );

        let sp_prof_json = json!({
            "uri": "spotify:user:rafly123",
            "name": "Rafly Firmansyah",
            "image_url": "https://i.scdn.co/image/av1",
            "followers_count": 42,
            "public_playlists": [
                {
                    "uri": "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
                    "name": "Night Drive",
                    "tracks_count": 25
                }
            ]
        });
        let sp_prof = parse_spotify_spclient_profile_json("rafly123", &sp_prof_json);
        assert_eq!(sp_prof.display_name, "Rafly Firmansyah");
        assert_eq!(sp_prof.followers_count, 42);
        assert_eq!(sp_prof.playlists.len(), 1);
        assert_eq!(sp_prof.playlists[0].title, "Night Drive");
        assert_eq!(sp_prof.playlists[0].track_count, 25);

        let og_html = r#"<html><head><meta property='og:title' data-content="wrong" content="Budi &amp; &lt;3 Santoso on Spotify" /><meta property="og:image" content="https://i.scdn.co/image/budi.jpg" /></head></html>"#;
        let og_prof = parse_spotify_profile_html_og("budi99", og_html).unwrap();
        assert_eq!(og_prof.display_name, "Budi & <3 Santoso");
        assert_eq!(
            og_prof.avatar_url.as_deref(),
            Some("https://i.scdn.co/image/budi.jpg")
        );

        let fp_a = spotify_token_fingerprint("token-account-a");
        let fp_b = spotify_token_fingerprint("token-account-b");
        store_spotify_profile_cache(&fp_a, "CacheTestUser", &sp_prof);
        assert!(cached_spotify_profile(&fp_a, "cachetestuser").is_some());
        assert!(cached_spotify_profile(&fp_b, "cachetestuser").is_none());
        invalidate_spotify_profile_cache("CACHETESTUSER");
        assert!(cached_spotify_profile(&fp_a, "cachetestuser").is_none());
    }

    #[test]
    fn normalizes_spotify_image_and_mosaic_uris_in_spclient_profiles() {
        assert_eq!(
            normalize_spotify_image_uri("spotify:image:ab67706c0000da84123456"),
            Some("https://i.scdn.co/image/ab67706c0000da84123456".to_string())
        );
        assert_eq!(
            normalize_spotify_image_uri("spotify:mosaic:aaa1:bbb2:ccc3:ddd4"),
            Some("https://mosaic.scdn.co/300/aaa1bbb2ccc3ddd4".to_string())
        );
        assert_eq!(normalize_spotify_image_uri("spotify:image:../evil"), None);
        assert_eq!(normalize_spotify_image_uri("javascript:alert(1)"), None);

        let sp = parse_spotify_spclient_profile_json(
            "djea",
            &json!({
                "uri": "spotify:user:djea",
                "name": "d'jea",
                "image_url": "spotify:image:avatar123",
                "followers_count": 5,
                "is_following": true,
                "public_playlists": [{
                    "uri": "spotify:playlist:37i9dQZF1DXcBWIGoYBM5M",
                    "name": "Pembubaran",
                    "image_url": "spotify:mosaic:aa:bb:cc:dd",
                    "owner_name": "d'jea"
                }]
            }),
        );
        assert!(sp.is_following);
        assert_eq!(
            sp.avatar_url.as_deref(),
            Some("https://i.scdn.co/image/avatar123")
        );
        assert_eq!(
            sp.playlists[0].cover_url.as_deref(),
            Some("https://mosaic.scdn.co/300/aabbccdd")
        );
    }

    #[test]
    fn parses_other_user_playlist_uris_folders_and_more_than_30_profile_playlists() {
        assert_eq!(
            clean_spotify_playlist_id("spotify:user:spotify:playlist:37i9dQZF1DXcBWIGoYBM5M"),
            Some("37i9dQZF1DXcBWIGoYBM5M")
        );
        assert_eq!(
            clean_spotify_playlist_id("spotify:user:alice.music:playlist:6rqhFgbbKwnb9MLmUQDhG6"),
            Some("6rqhFgbbKwnb9MLmUQDhG6")
        );
        assert_eq!(
            clean_spotify_playlist_id(
                "https://open.spotify.com/user/alice/playlist/6rqhFgbbKwnb9MLmUQDhG6?si=abc"
            ),
            Some("6rqhFgbbKwnb9MLmUQDhG6")
        );
        assert_eq!(
            clean_spotify_playlist_id("https://open.spotify.com/playlist/abc123_XYZ?si=1"),
            Some("abc123_XYZ")
        );
        assert_eq!(
            clean_spotify_playlist_id("spotify:user:../bad:playlist:abc123"),
            None
        );
        assert_eq!(
            clean_spotify_playlist_id("https://evil.example/playlist/abc123"),
            None
        );
        assert_eq!(clean_spotify_playlist_id("spotify:folder:abc123"), None);

        let library = json!({
            "data": {
                "me": {
                    "libraryV3": {
                        "items": [
                            {
                                "item": {
                                    "_uri": "spotify:user:friend_owner:playlist:plLegacy123",
                                    "data": {
                                        "__typename": "Playlist",
                                        "name": "Friend Collaborative"
                                    }
                                }
                            },
                            {
                                "item": {
                                    "uri": "spotify:playlist:plWrapped456",
                                    "data": {
                                        "__typename": "PlaylistResponseWrapper",
                                        "data": {
                                            "__typename": "Playlist",
                                            "name": "Wrapped Playlist",
                                            "revisionId": "rev-w1"
                                        }
                                    }
                                }
                            },
                            {
                                "item": {
                                    "_uri": "spotify:user:me:folder:folder999",
                                    "data": {
                                        "__typename": "Folder",
                                        "name": "Followed Mixes"
                                    }
                                }
                            },
                            {
                                "item": {
                                    "_uri": "spotify:playlist:plRestricted",
                                    "data": {
                                        "__typename": "RestrictedContent"
                                    }
                                }
                            }
                        ]
                    }
                }
            }
        });
        let stubs = parse_library_playlists(&library);
        assert_eq!(stubs.len(), 2);
        assert_eq!(stubs[0].id, "plLegacy123");
        assert_eq!(stubs[0].uri, "spotify:playlist:plLegacy123");
        assert_eq!(stubs[1].id, "plWrapped456");
        assert_eq!(stubs[1].name, "Wrapped Playlist");
        assert_eq!(stubs[1].revision_id.as_deref(), Some("rev-w1"));

        let folders = parse_library_folder_uris(&library);
        assert_eq!(
            folders,
            vec!["spotify:user:me:folder:folder999".to_string()]
        );

        let many_sp_pls: Vec<Value> = (0..45)
            .map(|i| {
                json!({
                    "uri": format!("spotify:user:friend:playlist:plId{i:02}"),
                    "name": format!("Mix #{i}"),
                    "tracks_count": 10 + i
                })
            })
            .collect();
        let sp_prof = parse_spotify_spclient_profile_json(
            "friend",
            &json!({
                "uri": "spotify:user:friend",
                "name": "Friend",
                "public_playlists": many_sp_pls
            }),
        );
        assert_eq!(sp_prof.playlists.len(), 45);
        assert_eq!(sp_prof.playlists[44].id, "plId44");

        let many_rest_pls: Vec<Value> = (0..45)
            .map(|i| {
                json!({
                    "id": format!("restPl{i:02}"),
                    "name": format!("REST Mix #{i}"),
                    "tracks": { "total": 5 }
                })
            })
            .collect();
        let rest_prof = parse_spotify_user_profile_json(
            "friend",
            &json!({ "id": "friend", "display_name": "Friend" }),
            Some(&json!({ "items": many_rest_pls })),
            true,
        );
        assert_eq!(rest_prof.playlists.len(), 45);
        assert_eq!(rest_prof.playlists[44].id, "restPl44");
    }

    #[test]
    fn parses_spotify_search_users_and_extracts_search_chunk_url() {
        let bundle_snippet = r#"4382:"xpui-routes-country-hub-section",4406:"xpui-routes-search",4563:"xpui-routes-show"}[e]+"."+{4406:"57c7d794",4563:"aabb1122"}[e]+".js""#;
        assert_eq!(
            extract_search_chunk_url_from_bundle(bundle_snippet).as_deref(),
            Some("https://open.spotifycdn.com/cdn/build/web-player/xpui-routes-search.57c7d794.js")
        );

        let payload = json!({
            "data": {
                "searchV2": {
                    "users": {
                        "totalCount": 2,
                        "items": [
                            {
                                "__typename": "UserResponseWrapper",
                                "data": {
                                    "__typename": "User",
                                    "id": "31abc_xyz",
                                    "uri": "spotify:user:31abc_xyz",
                                    "username": "31abc_xyz",
                                    "displayName": "Rafly Music",
                                    "avatar": {
                                        "sources": [
                                            { "width": 640, "height": 640, "url": "https://i.scdn.co/image/rafly640" },
                                            { "width": 64, "height": 64, "url": "https://i.scdn.co/image/rafly64" }
                                        ]
                                    }
                                }
                            },
                            {
                                "__typename": "UserResponseWrapper",
                                "data": {
                                    "__typename": "User",
                                    "uri": "spotify:user:31abc_xyz",
                                    "displayName": "Duplicate"
                                }
                            },
                            {
                                "__typename": "UserResponseWrapper",
                                "data": {
                                    "__typename": "User",
                                    "uri": "spotify:user:djea.id",
                                    "displayName": "d'jea"
                                }
                            }
                        ]
                    }
                }
            }
        });
        let users = parse_spotify_search_users_json(&payload);
        assert_eq!(users.len(), 2);
        assert_eq!(users[0].user_id, "31abc_xyz");
        assert_eq!(users[0].display_name, "Rafly Music");
        assert_eq!(
            users[0].avatar_url.as_deref(),
            Some("https://i.scdn.co/image/rafly640")
        );
        assert_eq!(users[1].user_id, "djea.id");
        assert_eq!(users[1].display_name, "d'jea");
    }

    #[test]
    fn dedup_uri_delta_separates_remove_only_and_readd_once() {
        let orig: Vec<String> = [
            "spotify:track:aaa",
            "spotify:track:bbb",
            "spotify:track:aaa",
            "spotify:track:remaster_of_b",
            "spotify:track:ccc",
        ]
        .into_iter()
        .map(String::from)
        .collect();
        let kept: Vec<String> = [
            "spotify:track:aaa",
            "spotify:track:bbb",
            "spotify:track:ccc",
        ]
        .into_iter()
        .map(String::from)
        .collect();
        let (remove_only, readd_once) = plan_dedup_uri_delta(&orig, &kept);
        assert_eq!(remove_only, vec!["spotify:track:remaster_of_b"]);
        assert_eq!(readd_once, vec!["spotify:track:aaa"]);
    }

    #[test]
    fn clean_spotify_search_query_preserves_artist_and_scores_pathfinder_candidates() {
        let (q_clean, _) =
            clean_spotify_search_query("Bohemian Rhapsody - Remastered 2011", "Queen");
        assert!(q_clean.contains("queen") || q_clean.contains("Queen"));
        assert!(q_clean.contains("bohemian rhapsody"));

        let (q_empty_artist, _) = clean_spotify_search_query("Blinding Lights", "");
        assert!(
            !q_empty_artist
                .to_ascii_lowercase()
                .contains("unknown artist")
        );

        let good = PathfinderTrackCandidate {
            uri: "spotify:track:1111111111111111111111".to_string(),
            title: "Bohemian Rhapsody".to_string(),
            artists: "Queen".to_string(),
        };
        let wrong = PathfinderTrackCandidate {
            uri: "spotify:track:2222222222222222222222".to_string(),
            title: "Totally Unrelated Song".to_string(),
            artists: "Other Band".to_string(),
        };
        assert!(
            score_pathfinder_track_candidate("Bohemian Rhapsody - Remastered 2011", "Queen", &good)
                .is_some()
        );
        assert!(
            score_pathfinder_track_candidate(
                "Bohemian Rhapsody - Remastered 2011",
                "Queen",
                &wrong
            )
            .is_none()
        );
        // Diacritics (`Rose` vs `ROSÉ`), cross-script (`Fujii Kaze` vs `藤井 風`), and VEVO/label channels
        let rose = PathfinderTrackCandidate {
            uri: "spotify:track:3333333333333333333333".to_string(),
            title: "APT.".to_string(),
            artists: "ROSÉ, Bruno Mars".to_string(),
        };
        assert!(score_pathfinder_track_candidate("APT.", "Rose", &rose).is_some());
        let kaze = PathfinderTrackCandidate {
            uri: "spotify:track:4444444444444444444444".to_string(),
            title: "Shinunoga E-Wa".to_string(),
            artists: "藤井 風".to_string(),
        };
        assert!(score_pathfinder_track_candidate("Shinunoga E-Wa", "Fujii Kaze", &kaze).is_some());
        let noah = PathfinderTrackCandidate {
            uri: "spotify:track:5555555555555555555555".to_string(),
            title: "Separuh Aku".to_string(),
            artists: "NOAH".to_string(),
        };
        assert!(
            score_pathfinder_track_candidate(
                "NOAH - Separuh Aku (Official Video)",
                "Musica Studios",
                &noah
            )
            .is_some()
        );
        assert!(spclient_rootlist_mutation_applied(
            &json!({ "resultingRevisions": ["rev123"] })
        ));
        assert!(spclient_rootlist_mutation_applied(
            &json!({ "syncResult": { "fromRevision": "rev1", "toRevision": "rev2" } })
        ));
        assert!(!spclient_rootlist_mutation_applied(
            &json!({ "syncResult": { "fromRevision": "rev1", "toRevision": "rev1" } })
        ));
        assert!(!spclient_rootlist_mutation_applied(&json!({})));

        // Uppercase Latin diacritics must not be misclassified as non-Latin script
        assert!(!has_non_ascii_script("ROSÉ"));
        assert!(!has_non_ascii_script("MÅNESKIN"));
        assert!(has_non_ascii_script("藤井 風"));
        let stay_rose = PathfinderTrackCandidate {
            uri: "spotify:track:6666666666666666666666".to_string(),
            title: "Stay".to_string(),
            artists: "ROSÉ".to_string(),
        };
        assert!(score_pathfinder_track_candidate("Stay", "The Kid LAROI", &stay_rose).is_none());

        // Word-final `!` must not turn into `i` (`Help!` == `Help`, `Panic!` == `Panic`)
        assert_eq!(norm_match_tokens("Help!"), vec!["help"]);
        assert_eq!(norm_match_tokens("P!nk"), vec!["pink"]);
        let help_cand = PathfinderTrackCandidate {
            uri: "spotify:track:7777777777777777777777".to_string(),
            title: "Help".to_string(),
            artists: "The Beatles".to_string(),
        };
        assert!(score_pathfinder_track_candidate("Help!", "The Beatles", &help_cand).is_some());

        // Stop-word overlap in `expected_title` must never accept unrelated covers
        let piano_cover = PathfinderTrackCandidate {
            uri: "spotify:track:8888888888888888888888".to_string(),
            title: "The Night We Met".to_string(),
            artists: "The Piano Guys".to_string(),
        };
        assert!(
            score_pathfinder_track_candidate("The Night We Met", "Lord Huron", &piano_cover)
                .is_none()
        );

        // Empty / punctuation-only candidate title must be rejected
        let blank_cand = PathfinderTrackCandidate {
            uri: "spotify:track:9999999999999999999999".to_string(),
            title: "...".to_string(),
            artists: "Random Artist".to_string(),
        };
        assert!(score_pathfinder_track_candidate("APT.", "ROSÉ", &blank_cand).is_none());

        // Artist stop-words ("The") must not falsely match two unrelated artists
        let beatles_cover = PathfinderTrackCandidate {
            uri: "spotify:track:aaaaaaaaaaaaaaaaaaaaaa".to_string(),
            title: "Yesterday".to_string(),
            artists: "The Beatles".to_string(),
        };
        assert!(
            score_pathfinder_track_candidate("Yesterday", "The Weeknd", &beatles_cover).is_none()
        );
        // All-stop-word artist names ("The The") still match themselves, not other "The ..." bands
        let the_the = PathfinderTrackCandidate {
            uri: "spotify:track:bbbbbbbbbbbbbbbbbbbbbb".to_string(),
            title: "This Is the Day".to_string(),
            artists: "The The".to_string(),
        };
        assert!(score_pathfinder_track_candidate("This Is the Day", "The The", &the_the).is_some());
        assert!(score_pathfinder_track_candidate("Yesterday", "The The", &beatles_cover).is_none());
    }
}
