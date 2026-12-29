//! Ferric Social Native client backed by the verified Supabase `ferric-recap-sync` Edge Function.
//!
//! Supports public profiles (`@handle`), Search Profiles, Follow/Unfollow, Followers/Following
//! lists, granular Privacy & 6h Private Session controls, live Friend Activity, Shared Public
//! Playlists, Ferric Blend (Taste Match % + `picked_by` attribution), Direct Song Drops / Jam
//! Invites, and Ferric Jam synchronized listening rooms with collaborative queues.

use crate::cloud_sync::{
    CloudAuthProof, CloudSyncSession, authenticate_cloud_sync, post_cloud_json, unix_now_secs,
};
use crate::{ProviderError, ProviderResult};
use ferric_core::models::{Track, TrackSource};
use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};

/// Deterministic public playlist ID matching `ferric-recap-sync` (`fpl_<16hex>`).
#[must_use]
pub fn social_published_playlist_id(
    owner_account: &str,
    raw_playlist_id: &str,
    title: &str,
) -> String {
    use sha2::{Digest, Sha256};
    let clean_pid: String = raw_playlist_id.trim().chars().take(64).collect();
    let clean_title: String = title.trim().chars().take(120).collect();
    let key = if clean_pid.is_empty() {
        clean_title.as_str()
    } else {
        clean_pid.as_str()
    };
    let mut hasher = Sha256::new();
    hasher.update(owner_account.as_bytes());
    hasher.update(b":");
    hasher.update(key.as_bytes());
    let digest = hasher.finalize();
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(20);
    out.push_str("fpl_");
    for &b in &digest[..8] {
        out.push(char::from(HEX[usize::from(b >> 4)]));
        out.push(char::from(HEX[usize::from(b & 0x0F)]));
    }
    out
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialProfileSummary {
    #[serde(default)]
    pub owner_account: String,
    #[serde(default)]
    pub handle: String,
    #[serde(default)]
    pub display_name: String,
    #[serde(default)]
    pub bio: String,
    #[serde(default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub spotify_user_id: Option<String>,
    #[serde(default)]
    pub auth_provider: String,
    #[serde(default = "default_true")]
    pub is_public: bool,
    #[serde(default = "default_true")]
    pub share_activity: bool,
    #[serde(default)]
    pub private_session_active: bool,
    #[serde(default)]
    pub followers_count: u64,
    #[serde(default)]
    pub following_count: u64,
    #[serde(default)]
    pub is_following: bool,
    #[serde(default)]
    pub follows_you: bool,
    #[serde(default)]
    pub is_friend: bool,
    #[serde(default)]
    pub is_self: bool,
    #[serde(default)]
    pub is_online: bool,
    #[serde(default)]
    pub now_playing_title: Option<String>,
    #[serde(default)]
    pub now_playing_artist: Option<String>,
    #[serde(default)]
    pub now_playing_track_id: Option<String>,
    #[serde(default)]
    pub now_playing_thumbnail_url: Option<String>,
    #[serde(default)]
    pub now_playing_active: bool,
    #[serde(default)]
    pub presence_updated_at: i64,
}

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialSharedPlaylistSummary {
    #[serde(default)]
    pub playlist_id: String,
    #[serde(default)]
    pub owner_account: String,
    #[serde(default)]
    pub owner_handle: String,
    #[serde(default)]
    pub owner_display_name: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub track_count: u32,
    #[serde(default)]
    pub saves_count: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialSharedTrack {
    #[serde(default)]
    pub track_id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub duration_ms: u64,
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub youtube_video_id: Option<String>,
    #[serde(default)]
    pub spotify_id: Option<String>,
    #[serde(default)]
    pub picked_by: Option<String>,
}

impl SocialSharedTrack {
    #[must_use]
    pub fn from_track(t: &Track) -> Self {
        Self {
            track_id: t.id.clone(),
            title: t.title.clone(),
            artist: t.artist.clone(),
            album: t.album.clone(),
            duration_ms: t.duration_ms,
            thumbnail_url: t
                .thumbnail_url
                .as_deref()
                .filter(|u| u.starts_with("https://"))
                .map(ToOwned::to_owned),
            youtube_video_id: t.youtube_video_id.clone(),
            spotify_id: t.spotify_id.clone(),
            picked_by: None,
        }
    }

    #[must_use]
    pub fn into_track(&self) -> Track {
        let is_spotify = self.track_id.starts_with("spotify:")
            || self.track_id.starts_with("sp:track:")
            || self.spotify_id.is_some();
        let sp_id = self.spotify_id.clone().or_else(|| {
            self.track_id
                .strip_prefix("spotify:track:")
                .or_else(|| self.track_id.strip_prefix("spotify:"))
                .or_else(|| self.track_id.strip_prefix("sp:track:"))
                .map(ToOwned::to_owned)
        });
        let yt_id = self.youtube_video_id.clone().or_else(|| {
            self.track_id
                .strip_prefix("ytm:")
                .or_else(|| self.track_id.strip_prefix("yt:video:"))
                .or_else(|| self.track_id.strip_prefix("youtube:"))
                .map(ToOwned::to_owned)
        });
        Track {
            id: self.track_id.clone(),
            title: self.title.clone(),
            artist: self.artist.clone(),
            album: self.album.clone(),
            duration_ms: self.duration_ms,
            path: None,
            source: if is_spotify {
                TrackSource::Spotify
            } else {
                TrackSource::YouTubeMusic
            },
            codec: "STREAM".to_string(),
            sample_rate: 48_000,
            bit_depth: 16,
            bitrate_kbps: 0,
            isrc: None,
            spotify_id: sp_id,
            youtube_video_id: yt_id,
            thumbnail_url: self
                .thumbnail_url
                .as_deref()
                .filter(|u| u.starts_with("https://"))
                .map(ToOwned::to_owned),
            replay_gain_db: 0,
            liked: false,
        }
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialMeBundle {
    #[serde(default)]
    pub profile: SocialProfileSummary,
    #[serde(default)]
    pub published_playlists: Vec<SocialSharedPlaylistSummary>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialProfileDetail {
    #[serde(default)]
    pub profile: SocialProfileSummary,
    #[serde(default)]
    pub top_artists: Vec<String>,
    #[serde(default)]
    pub published_playlists: Vec<SocialSharedPlaylistSummary>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialFeedItem {
    #[serde(default)]
    pub owner_account: String,
    #[serde(default)]
    pub handle: String,
    #[serde(default)]
    pub display_name: String,
    #[serde(default)]
    pub avatar_url: Option<String>,
    #[serde(default)]
    pub track_id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub is_playing: bool,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub source: String,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialSharedPlaylistBundle {
    #[serde(default)]
    pub playlist: SocialSharedPlaylistSummary,
    #[serde(default)]
    pub tracks: Vec<SocialSharedTrack>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialBlendBundle {
    #[serde(default)]
    pub my_display_name: String,
    #[serde(default)]
    pub friend_handle: String,
    #[serde(default)]
    pub friend_display_name: String,
    #[serde(default)]
    pub taste_match_pct: u32,
    #[serde(default)]
    pub match_level: String,
    #[serde(default)]
    pub bonded_track: Option<String>,
    #[serde(default)]
    pub shared_artists: Vec<String>,
    #[serde(default)]
    pub tracks: Vec<SocialSharedTrack>,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialReactionCount {
    #[serde(default)]
    pub key: String,
    #[serde(default)]
    pub count: u32,
    #[serde(default)]
    pub reacted_by_me: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialMessageItem {
    #[serde(default)]
    pub id: i64,
    #[serde(default)]
    pub is_group: bool,
    #[serde(default)]
    pub group_id: Option<String>,
    #[serde(default)]
    pub sender_handle: String,
    #[serde(default)]
    pub sender_display_name: String,
    #[serde(default)]
    pub recipient_handle: String,
    #[serde(default)]
    pub recipient_display_name: String,
    #[serde(default)]
    pub is_mine: bool,
    #[serde(default)]
    pub body: String,
    #[serde(default)]
    pub track_id: Option<String>,
    #[serde(default)]
    pub track_title: Option<String>,
    #[serde(default)]
    pub track_artist: Option<String>,
    #[serde(default)]
    pub track_thumbnail_url: Option<String>,
    #[serde(default)]
    pub jam_room_code: Option<String>,
    #[serde(default)]
    pub playlist_id: Option<String>,
    #[serde(default)]
    pub playlist_title: Option<String>,
    #[serde(default)]
    pub playlist_cover_url: Option<String>,
    #[serde(default)]
    pub blend_friend_handle: Option<String>,
    #[serde(default)]
    pub blend_score: u32,
    #[serde(default)]
    pub reactions: Vec<SocialReactionCount>,
    #[serde(default)]
    pub created_at: i64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialDmThreadSummary {
    #[serde(default)]
    pub peer_handle: String,
    #[serde(default)]
    pub peer_display_name: String,
    #[serde(default)]
    pub peer_avatar_url: Option<String>,
    #[serde(default)]
    pub is_friend: bool,
    #[serde(default)]
    pub is_following: bool,
    #[serde(default)]
    pub follows_you: bool,
    #[serde(default)]
    pub now_playing_title: Option<String>,
    #[serde(default)]
    pub now_playing_active: bool,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub unread_count: u32,
    #[serde(default)]
    pub last_message_preview: String,
    #[serde(default)]
    pub last_message_at: i64,
    #[serde(default)]
    pub last_sender_is_mine: bool,
}

#[derive(Debug, Clone, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct SocialGroupSummary {
    #[serde(default)]
    pub group_id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub member_handles: Vec<String>,
    #[serde(default)]
    pub member_count: u32,
    #[serde(default)]
    pub unread_count: u32,
    #[serde(default)]
    pub last_message_preview: String,
    #[serde(default)]
    pub last_message_at: i64,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialInboxBundle {
    #[serde(default)]
    pub dm_threads: Vec<SocialDmThreadSummary>,
    #[serde(default)]
    pub groups: Vec<SocialGroupSummary>,
    #[serde(default)]
    pub total_unread: u32,
    #[serde(default)]
    pub pending_requests_count: u32,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialThreadBundle {
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub is_group: bool,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub is_friend: bool,
    #[serde(default)]
    pub messages: Vec<SocialMessageItem>,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
pub struct SocialJamRoom {
    #[serde(default)]
    pub room_code: String,
    #[serde(default)]
    pub room_name: String,
    #[serde(default)]
    pub host_handle: String,
    #[serde(default)]
    pub host_display_name: String,
    #[serde(default)]
    pub is_host: bool,
    #[serde(default)]
    pub allow_guest_control: bool,
    #[serde(default)]
    pub participant_count: u32,
    #[serde(default)]
    pub track_id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub album: String,
    #[serde(default)]
    pub thumbnail_url: Option<String>,
    #[serde(default)]
    pub is_playing: bool,
    #[serde(default)]
    pub position_ms: u64,
    #[serde(default)]
    pub queue: Vec<SocialSharedTrack>,
}

#[derive(Debug, Clone, Default)]
pub struct SocialUpdateProfileRequest {
    pub handle: Option<String>,
    pub display_name: Option<String>,
    pub bio: Option<String>,
    pub avatar_url: Option<String>,
    pub spotify_user_id: Option<String>,
    pub is_public: Option<bool>,
    pub share_activity: Option<bool>,
    pub private_session: Option<bool>,
}

#[derive(Debug, Clone, Default)]
pub struct SocialSendMessageRequest {
    pub recipient_handle: String,
    pub group_id: Option<String>,
    pub body: String,
    pub track_id: Option<String>,
    pub track_title: Option<String>,
    pub track_artist: Option<String>,
    pub track_thumbnail_url: Option<String>,
    pub jam_room_code: Option<String>,
    pub playlist_id: Option<String>,
    pub playlist_title: Option<String>,
    pub playlist_cover_url: Option<String>,
    pub blend_friend_handle: Option<String>,
    pub blend_score: Option<u32>,
}

#[derive(Debug, Clone, Copy, Default, Deserialize)]
pub struct SocialFollowOutcome {
    #[serde(default)]
    pub following: bool,
    #[serde(default)]
    pub followers_count: u64,
}

fn extract_error_message(status: u16, body: &str, action: &str) -> String {
    if let Ok(v) = serde_json::from_str::<Value>(body)
        && let Some(msg) = v
            .get("error")
            .or_else(|| v.get("message"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
    {
        if (status == 401 || status == 429) && !msg.contains(&format!("{status}")) {
            return format!("HTTP {status}: {msg}");
        }
        return msg.to_string();
    }
    format!("social {action} HTTP {status}")
}

fn call_social_authed<T: DeserializeOwned>(
    proof: &CloudAuthProof,
    cached_session: Option<CloudSyncSession>,
    action: &str,
    payload: &Value,
) -> ProviderResult<(CloudSyncSession, T)> {
    let now = unix_now_secs();
    let expected_prefix = proof.owner_prefix();
    let mut reused_cached = false;
    let mut session = match cached_session {
        Some(s) if s.is_fresh(now) && s.owner_account.starts_with(expected_prefix) => {
            reused_cached = true;
            s
        }
        _ => authenticate_cloud_sync(proof)?,
    };

    let (mut status, mut text) = post_cloud_json(payload, Some(&session.token))?;
    if status == 401 && reused_cached {
        session = authenticate_cloud_sync(proof)?;
        let retry = post_cloud_json(payload, Some(&session.token))?;
        status = retry.0;
        text = retry.1;
    }
    if status != 200 {
        return Err(ProviderError::Http(extract_error_message(
            status, &text, action,
        )));
    }
    let parsed: T = serde_json::from_str(&text)
        .map_err(|e| ProviderError::Metadata(format!("social {action} parse: {e}")))?;
    Ok((session, parsed))
}

pub fn social_me(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
) -> ProviderResult<(CloudSyncSession, SocialMeBundle)> {
    call_social_authed(
        proof,
        cached,
        "social_me",
        &json!({ "action": "social_me" }),
    )
}

#[derive(Deserialize)]
struct ProfileEnvelope {
    profile: SocialProfileSummary,
}

pub fn social_update_profile(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    req: &SocialUpdateProfileRequest,
) -> ProviderResult<(CloudSyncSession, SocialProfileSummary)> {
    let mut map = serde_json::Map::new();
    map.insert("action".to_string(), json!("social_update_profile"));
    if let Some(h) = &req.handle {
        map.insert("handle".to_string(), json!(h));
    }
    if let Some(d) = &req.display_name {
        map.insert("display_name".to_string(), json!(d));
    }
    if let Some(b) = &req.bio {
        map.insert("bio".to_string(), json!(b));
    }
    if let Some(a) = &req.avatar_url {
        map.insert("avatar_url".to_string(), json!(a));
    }
    if let Some(s) = &req.spotify_user_id {
        map.insert("spotify_user_id".to_string(), json!(s));
    }
    if let Some(v) = req.is_public {
        map.insert("is_public".to_string(), json!(v));
    }
    if let Some(v) = req.share_activity {
        map.insert("share_activity".to_string(), json!(v));
    }
    if let Some(v) = req.private_session {
        map.insert("private_session".to_string(), json!(v));
    }
    let (session, env): (_, ProfileEnvelope) =
        call_social_authed(proof, cached, "social_update_profile", &Value::Object(map))?;
    Ok((session, env.profile))
}

#[derive(Deserialize)]
struct ProfilesEnvelope {
    #[serde(default)]
    profiles: Vec<SocialProfileSummary>,
}

pub fn social_search_profiles(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    query: &str,
) -> ProviderResult<(CloudSyncSession, Vec<SocialProfileSummary>)> {
    let (session, env): (_, ProfilesEnvelope) = call_social_authed(
        proof,
        cached,
        "social_search_profiles",
        &json!({ "action": "social_search_profiles", "query": query.trim() }),
    )?;
    Ok((session, env.profiles))
}

/// Match up to 100 Spotify user IDs directly against public Ferric Social profiles.
pub fn social_match_spotify_users(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    spotify_user_ids: &[String],
) -> ProviderResult<(CloudSyncSession, Vec<SocialProfileSummary>)> {
    let ids: Vec<&str> = spotify_user_ids
        .iter()
        .map(String::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .take(100)
        .collect();
    let (session, env): (_, ProfilesEnvelope) = call_social_authed(
        proof,
        cached,
        "social_search_profiles",
        &json!({ "action": "social_search_profiles", "spotify_user_ids": ids }),
    )?;
    Ok((session, env.profiles))
}

pub fn social_get_profile(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    handle: &str,
) -> ProviderResult<(CloudSyncSession, SocialProfileDetail)> {
    call_social_authed(
        proof,
        cached,
        "social_get_profile",
        &json!({ "action": "social_get_profile", "handle": handle.trim() }),
    )
}

pub fn social_follow(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    handle: &str,
    follow: bool,
) -> ProviderResult<(CloudSyncSession, SocialFollowOutcome)> {
    call_social_authed(
        proof,
        cached,
        "social_follow",
        &json!({ "action": "social_follow", "handle": handle.trim(), "follow": follow }),
    )
}

pub fn social_list_relation(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    handle: Option<&str>,
    kind: &str,
) -> ProviderResult<(CloudSyncSession, Vec<SocialProfileSummary>)> {
    let payload = if let Some(h) = handle.filter(|s| !s.trim().is_empty()) {
        json!({ "action": "social_list_follows", "kind": kind, "handle": h.trim() })
    } else {
        json!({ "action": "social_list_follows", "kind": kind })
    };
    let (session, env): (_, ProfilesEnvelope) =
        call_social_authed(proof, cached, "social_list_follows", &payload)?;
    Ok((session, env.profiles))
}

pub fn social_list_follows(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    handle: Option<&str>,
    followers: bool,
) -> ProviderResult<(CloudSyncSession, Vec<SocialProfileSummary>)> {
    let kind = if followers { "followers" } else { "following" };
    social_list_relation(proof, cached, handle, kind)
}

pub fn social_list_friends(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    handle: Option<&str>,
) -> ProviderResult<(CloudSyncSession, Vec<SocialProfileSummary>)> {
    social_list_relation(proof, cached, handle, "friends")
}

pub fn social_inbox(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
) -> ProviderResult<(CloudSyncSession, SocialInboxBundle)> {
    call_social_authed(
        proof,
        cached,
        "social_inbox",
        &json!({ "action": "social_inbox" }),
    )
}

pub fn social_thread_messages(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    peer_handle: Option<&str>,
    group_id: Option<&str>,
    mark_read: bool,
) -> ProviderResult<(CloudSyncSession, SocialThreadBundle)> {
    let mut map = serde_json::Map::new();
    map.insert("action".to_string(), json!("social_thread_messages"));
    map.insert("mark_read".to_string(), json!(mark_read));
    if let Some(g) = group_id.filter(|s| !s.trim().is_empty()) {
        map.insert("group_id".to_string(), json!(g.trim()));
    } else if let Some(p) = peer_handle.filter(|s| !s.trim().is_empty()) {
        map.insert("peer_handle".to_string(), json!(p.trim()));
    }
    call_social_authed(proof, cached, "social_thread_messages", &Value::Object(map))
}

#[derive(Deserialize)]
struct ThreadActionEnvelope {
    #[serde(default)]
    status: String,
}

pub fn social_thread_action(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    peer_handle: &str,
    decision: &str,
) -> ProviderResult<(CloudSyncSession, String)> {
    let (session, env): (_, ThreadActionEnvelope) = call_social_authed(
        proof,
        cached,
        "social_thread_action",
        &json!({
            "action": "social_thread_action",
            "peer_handle": peer_handle.trim(),
            "decision": decision.trim(),
        }),
    )?;
    Ok((session, env.status))
}

#[derive(Deserialize)]
struct ReactionsEnvelope {
    #[serde(default)]
    reactions: Vec<SocialReactionCount>,
}

pub fn social_message_react(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    message_id: i64,
    is_group: bool,
    reaction_key: &str,
) -> ProviderResult<(CloudSyncSession, Vec<SocialReactionCount>)> {
    let (session, env): (_, ReactionsEnvelope) = call_social_authed(
        proof,
        cached,
        "social_message_react",
        &json!({
            "action": "social_message_react",
            "message_id": message_id,
            "is_group": is_group,
            "reaction_key": reaction_key.trim(),
        }),
    )?;
    Ok((session, env.reactions))
}

#[derive(Deserialize)]
struct GroupEnvelope {
    group: SocialGroupSummary,
}

pub fn social_group_create(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    name: &str,
    member_handles: &[String],
) -> ProviderResult<(CloudSyncSession, SocialGroupSummary)> {
    let (session, env): (_, GroupEnvelope) = call_social_authed(
        proof,
        cached,
        "social_group_create",
        &json!({
            "action": "social_group_create",
            "name": name.trim(),
            "member_handles": member_handles,
        }),
    )?;
    Ok((session, env.group))
}

pub fn social_group_add_member(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    group_id: &str,
    member_handle: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_group_add_member",
        &json!({
            "action": "social_group_add_member",
            "group_id": group_id.trim(),
            "member_handle": member_handle.trim(),
        }),
    )
}

pub fn social_group_leave(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    group_id: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_group_leave",
        &json!({
            "action": "social_group_leave",
            "group_id": group_id.trim(),
        }),
    )
}

pub fn social_group_rename(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    group_id: &str,
    name: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_group_rename",
        &json!({
            "action": "social_group_rename",
            "group_id": group_id.trim(),
            "name": name.trim(),
        }),
    )
}

pub fn social_group_remove_member(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    group_id: &str,
    member_handle: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_group_remove_member",
        &json!({
            "action": "social_group_remove_member",
            "group_id": group_id.trim(),
            "member_handle": member_handle.trim(),
        }),
    )
}

pub fn social_group_delete(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    group_id: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_group_delete",
        &json!({
            "action": "social_group_delete",
            "group_id": group_id.trim(),
        }),
    )
}

pub fn social_message_edit(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    message_id: i64,
    is_group: bool,
    body: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_message_edit",
        &json!({
            "action": "social_message_edit",
            "message_id": message_id,
            "is_group": is_group,
            "body": body.trim(),
        }),
    )
}

pub fn social_message_delete(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    message_id: i64,
    is_group: bool,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_message_delete",
        &json!({
            "action": "social_message_delete",
            "message_id": message_id,
            "is_group": is_group,
        }),
    )
}

pub fn social_unpublish_playlist(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    playlist_id: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_unpublish_playlist",
        &json!({
            "action": "social_unpublish_playlist",
            "playlist_id": playlist_id.trim(),
        }),
    )
}

pub fn social_remove_follower(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    follower_handle: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_remove_follower",
        &json!({
            "action": "social_remove_follower",
            "follower_handle": follower_handle.trim(),
        }),
    )
}

pub fn social_jam_queue_remove(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_code: &str,
    index: usize,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_jam_queue_remove",
        &json!({
            "action": "social_jam_queue_remove",
            "room_code": room_code.trim(),
            "index": index,
        }),
    )
}

#[derive(Deserialize)]
struct OkEnvelope {
    #[serde(default)]
    ok: bool,
}

fn call_social_ok(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    action: &str,
    payload: &Value,
) -> ProviderResult<CloudSyncSession> {
    let (session, env): (_, OkEnvelope) = call_social_authed(proof, cached, action, payload)?;
    if !env.ok {
        return Err(ProviderError::Metadata(format!(
            "{action} was rejected by Ferric Social"
        )));
    }
    Ok(session)
}

#[allow(clippy::too_many_arguments)]
pub fn social_update_presence(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    track_id: &str,
    title: &str,
    artist: &str,
    album: &str,
    thumbnail_url: Option<&str>,
    is_playing: bool,
    position_ms: u64,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_update_presence",
        &json!({
            "action": "social_update_presence",
            "online": true,
            "track_id": track_id,
            "title": title,
            "artist": artist,
            "album": album,
            "thumbnail_url": thumbnail_url.unwrap_or(""),
            "is_playing": is_playing,
            "position_ms": position_ms,
        }),
    )
}

pub fn social_update_idle_presence(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    online: bool,
) -> ProviderResult<CloudSyncSession> {
    social_update_idle_presence_ex(proof, cached, online, false)
}

pub fn social_update_idle_presence_ex(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    online: bool,
    explicit_pause: bool,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_update_presence",
        &json!({
            "action": "social_update_presence",
            "online": online,
            "explicit_pause": explicit_pause,
            "track_id": "",
            "title": "",
            "artist": "",
            "album": "",
            "thumbnail_url": "",
            "is_playing": false,
            "position_ms": 0,
        }),
    )
}

#[derive(Deserialize)]
struct FeedEnvelope {
    #[serde(default)]
    items: Vec<SocialFeedItem>,
}

pub fn social_feed(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
) -> ProviderResult<(CloudSyncSession, Vec<SocialFeedItem>)> {
    let (session, env): (_, FeedEnvelope) = call_social_authed(
        proof,
        cached,
        "social_feed",
        &json!({ "action": "social_feed" }),
    )?;
    Ok((session, env.items))
}

#[derive(Deserialize)]
struct PublishedPlaylistEnvelope {
    playlist: SocialSharedPlaylistSummary,
}

pub fn social_publish_playlist(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    playlist_id: &str,
    title: &str,
    description: &str,
    cover_url: Option<&str>,
    tracks: &[SocialSharedTrack],
) -> ProviderResult<(CloudSyncSession, SocialSharedPlaylistSummary)> {
    let (session, env): (_, PublishedPlaylistEnvelope) = call_social_authed(
        proof,
        cached,
        "social_publish_playlist",
        &json!({
            "action": "social_publish_playlist",
            "playlist_id": playlist_id,
            "title": title,
            "description": description,
            "cover_url": cover_url.unwrap_or(""),
            "tracks": tracks,
        }),
    )?;
    Ok((session, env.playlist))
}

pub fn social_get_playlist(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    playlist_id: &str,
    increment_save: bool,
) -> ProviderResult<(CloudSyncSession, SocialSharedPlaylistBundle)> {
    call_social_authed(
        proof,
        cached,
        "social_get_playlist",
        &json!({
            "action": "social_get_playlist",
            "playlist_id": playlist_id.trim(),
            "increment_save": increment_save,
        }),
    )
}

pub fn social_blend(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    friend_handle: &str,
) -> ProviderResult<(CloudSyncSession, SocialBlendBundle)> {
    call_social_authed(
        proof,
        cached,
        "social_blend",
        &json!({
            "action": "social_blend",
            "handle": friend_handle.trim(),
        }),
    )
}

#[derive(Deserialize)]
struct MessagesEnvelope {
    #[serde(default)]
    messages: Vec<SocialMessageItem>,
}

pub fn social_messages_list(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    peer_handle: Option<&str>,
) -> ProviderResult<(CloudSyncSession, Vec<SocialMessageItem>)> {
    let payload = if let Some(h) = peer_handle.filter(|s| !s.trim().is_empty()) {
        json!({ "action": "social_messages_list", "peer_handle": h.trim() })
    } else {
        json!({ "action": "social_messages_list" })
    };
    let (session, env): (_, MessagesEnvelope) =
        call_social_authed(proof, cached, "social_messages_list", &payload)?;
    Ok((session, env.messages))
}

pub fn social_message_send(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    req: &SocialSendMessageRequest,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_message_send",
        &json!({
            "action": "social_message_send",
            "recipient_handle": req.recipient_handle.trim(),
            "group_id": req.group_id.as_deref().unwrap_or(""),
            "body": req.body.trim(),
            "track_id": req.track_id.as_deref().unwrap_or(""),
            "track_title": req.track_title.as_deref().unwrap_or(""),
            "track_artist": req.track_artist.as_deref().unwrap_or(""),
            "track_thumbnail_url": req.track_thumbnail_url.as_deref().unwrap_or(""),
            "jam_room_code": req.jam_room_code.as_deref().unwrap_or(""),
            "playlist_id": req.playlist_id.as_deref().unwrap_or(""),
            "playlist_title": req.playlist_title.as_deref().unwrap_or(""),
            "playlist_cover_url": req.playlist_cover_url.as_deref().unwrap_or(""),
            "blend_friend_handle": req.blend_friend_handle.as_deref().unwrap_or(""),
            "blend_score": req.blend_score.unwrap_or(0),
        }),
    )
}

#[allow(clippy::too_many_arguments)]
pub fn social_jam_create(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_name: &str,
    track: Option<&SocialSharedTrack>,
    is_playing: bool,
    position_ms: u64,
    allow_guest_control: bool,
) -> ProviderResult<(CloudSyncSession, SocialJamRoom)> {
    call_social_authed(
        proof,
        cached,
        "social_jam_create",
        &json!({
            "action": "social_jam_create",
            "room_name": room_name.trim(),
            "track_id": track.map(|t| t.track_id.as_str()).unwrap_or(""),
            "title": track.map(|t| t.title.as_str()).unwrap_or(""),
            "artist": track.map(|t| t.artist.as_str()).unwrap_or(""),
            "album": track.map(|t| t.album.as_str()).unwrap_or(""),
            "thumbnail_url": track.and_then(|t| t.thumbnail_url.as_deref()).unwrap_or(""),
            "is_playing": is_playing,
            "position_ms": position_ms,
            "allow_guest_control": allow_guest_control,
        }),
    )
}

pub fn social_jam_join(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_code: &str,
) -> ProviderResult<(CloudSyncSession, SocialJamRoom)> {
    call_social_authed(
        proof,
        cached,
        "social_jam_join",
        &json!({ "action": "social_jam_join", "room_code": room_code.trim() }),
    )
}

pub fn social_jam_state(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_code: &str,
) -> ProviderResult<(CloudSyncSession, SocialJamRoom)> {
    call_social_authed(
        proof,
        cached,
        "social_jam_state",
        &json!({ "action": "social_jam_state", "room_code": room_code.trim() }),
    )
}

#[allow(clippy::too_many_arguments)]
pub fn social_jam_sync(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_code: &str,
    track: Option<&SocialSharedTrack>,
    is_playing: bool,
    position_ms: u64,
    allow_guest_control: Option<bool>,
) -> ProviderResult<CloudSyncSession> {
    let mut map = serde_json::Map::new();
    map.insert("action".to_string(), json!("social_jam_sync"));
    map.insert("room_code".to_string(), json!(room_code.trim()));
    map.insert(
        "track_id".to_string(),
        json!(track.map(|t| t.track_id.as_str()).unwrap_or("")),
    );
    map.insert(
        "title".to_string(),
        json!(track.map(|t| t.title.as_str()).unwrap_or("")),
    );
    map.insert(
        "artist".to_string(),
        json!(track.map(|t| t.artist.as_str()).unwrap_or("")),
    );
    map.insert(
        "album".to_string(),
        json!(track.map(|t| t.album.as_str()).unwrap_or("")),
    );
    map.insert(
        "thumbnail_url".to_string(),
        json!(track.and_then(|t| t.thumbnail_url.as_deref()).unwrap_or("")),
    );
    map.insert("is_playing".to_string(), json!(is_playing));
    map.insert("position_ms".to_string(), json!(position_ms));
    if let Some(ctrl) = allow_guest_control {
        map.insert("allow_guest_control".to_string(), json!(ctrl));
    }
    call_social_ok(proof, cached, "social_jam_sync", &Value::Object(map))
}

pub fn social_jam_queue_add(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_code: &str,
    track: &SocialSharedTrack,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_jam_queue_add",
        &json!({
            "action": "social_jam_queue_add",
            "room_code": room_code.trim(),
            "track_id": track.track_id,
            "title": track.title,
            "artist": track.artist,
            "album": track.album,
            "duration_ms": track.duration_ms,
            "thumbnail_url": track.thumbnail_url.as_deref().unwrap_or(""),
        }),
    )
}

pub fn social_jam_leave(
    proof: &CloudAuthProof,
    cached: Option<CloudSyncSession>,
    room_code: &str,
) -> ProviderResult<CloudSyncSession> {
    call_social_ok(
        proof,
        cached,
        "social_jam_leave",
        &json!({ "action": "social_jam_leave", "room_code": room_code.trim() }),
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn shared_track_roundtrips_spotify_and_youtube_sources() {
        let sp = SocialSharedTrack {
            track_id: "spotify:7HDdZDjTsBdBCGiM7yZWeI".to_string(),
            title: "24K Magic".to_string(),
            artist: "Bruno Mars".to_string(),
            album: "24K Magic".to_string(),
            duration_ms: 226_000,
            thumbnail_url: Some("https://i.scdn.co/image/abc".to_string()),
            youtube_video_id: None,
            spotify_id: None,
            picked_by: Some("Both".to_string()),
        };
        let track = sp.into_track();
        assert_eq!(track.source, TrackSource::Spotify);
        assert_eq!(track.spotify_id.as_deref(), Some("7HDdZDjTsBdBCGiM7yZWeI"));
        let back = SocialSharedTrack::from_track(&track);
        assert_eq!(back.title, "24K Magic");

        let yt = SocialSharedTrack {
            track_id: "ytm:dQw4w9WgXcQ".to_string(),
            title: "Song".to_string(),
            artist: "Artist".to_string(),
            album: "".to_string(),
            duration_ms: 180_000,
            thumbnail_url: Some("http://insecure.example/x.jpg".to_string()),
            youtube_video_id: None,
            spotify_id: None,
            picked_by: None,
        };
        let yt_track = yt.into_track();
        assert_eq!(yt_track.source, TrackSource::YouTubeMusic);
        assert_eq!(yt_track.youtube_video_id.as_deref(), Some("dQw4w9WgXcQ"));
        assert!(yt_track.thumbnail_url.is_none());
    }

    #[test]
    fn deserializes_blend_and_jam_payloads() {
        let blend_raw = r#"{
            "my_display_name":"Rafly",
            "friend_handle":"budi",
            "friend_display_name":"Budi",
            "taste_match_pct":89,
            "match_level":"Sonic Soulmates",
            "bonded_track":"24K Magic — Bruno Mars",
            "shared_artists":["Bruno Mars","Daft Punk"],
            "tracks":[{"track_id":"spotify:123","title":"24K Magic","artist":"Bruno Mars","picked_by":"Both"}]
        }"#;
        let blend: SocialBlendBundle = serde_json::from_str(blend_raw).unwrap();
        assert_eq!(blend.taste_match_pct, 89);
        assert_eq!(blend.match_level, "Sonic Soulmates");
        assert_eq!(blend.tracks[0].picked_by.as_deref(), Some("Both"));

        let jam_raw = r#"{
            "room_code":"AB23CD",
            "room_name":"Late Night Jam",
            "host_handle":"rafly",
            "host_display_name":"Rafly",
            "is_host":true,
            "allow_guest_control":true,
            "participant_count":3,
            "track_id":"spotify:123",
            "title":"24K Magic",
            "artist":"Bruno Mars",
            "is_playing":true,
            "position_ms":45000,
            "queue":[{"track_id":"ytm:xyz","title":"Next","artist":"A","picked_by":"@budi"}]
        }"#;
        let jam: SocialJamRoom = serde_json::from_str(jam_raw).unwrap();
        assert_eq!(jam.room_code, "AB23CD");
        assert!(jam.allow_guest_control);
        assert_eq!(jam.queue[0].picked_by.as_deref(), Some("@budi"));

        let inbox_raw = r#"{
            "dm_threads":[{"peer_handle":"budi","peer_display_name":"Budi","is_friend":true,"status":"accepted","unread_count":2,"last_message_preview":"Song: 24K Magic","last_message_at":1735000000}],
            "groups":[{"group_id":"grp_abc","name":"Night Squad","member_handles":["rafly","budi"],"member_count":2,"unread_count":1,"last_message_preview":"Join Jam","last_message_at":1735000100}],
            "total_unread":3,
            "pending_requests_count":0
        }"#;
        let inbox: SocialInboxBundle = serde_json::from_str(inbox_raw).unwrap();
        assert_eq!(inbox.total_unread, 3);
        assert!(inbox.dm_threads[0].is_friend);
        assert_eq!(inbox.groups[0].group_id, "grp_abc");

        let thread_raw = r#"{
            "status":"accepted",
            "is_group":true,
            "title":"Night Squad",
            "subtitle":"@rafly, @budi",
            "is_friend":true,
            "messages":[{"id":7,"is_group":true,"group_id":"grp_abc","sender_handle":"budi","body":"Listen!","playlist_id":"fpl_123","playlist_title":"Late Night","blend_friend_handle":"rafly","blend_score":91,"reactions":[{"key":"fire","count":2,"reacted_by_me":true}],"created_at":1735000100}]
        }"#;
        let thread: SocialThreadBundle = serde_json::from_str(thread_raw).unwrap();
        assert_eq!(thread.messages[0].reactions[0].key, "fire");
        assert_eq!(thread.messages[0].blend_score, 91);
    }
}
