//! UniFFI record types for Ferric Social Native (Supabase) and Spotify-Native Social APIs.

use ferric_controller::social::{
    SocialBlendBundle, SocialDmThreadSummary, SocialFeedItem, SocialFollowOutcome,
    SocialGroupSummary, SocialInboxBundle, SocialJamRoom, SocialMeBundle, SocialMessageItem,
    SocialProfileDetail, SocialProfileSummary, SocialReactionCount, SocialSendMessageRequest,
    SocialSharedPlaylistSummary, SocialSharedTrack, SocialThreadBundle, SocialUpdateProfileRequest,
    SpotifyFollowUser, SpotifyFollowsResult, SpotifyPublicPlaylistSummary, SpotifyPublicProfile,
};

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialProfileSummary {
    pub owner_account: String,
    pub handle: String,
    pub display_name: String,
    pub bio: String,
    pub avatar_url: Option<String>,
    pub spotify_user_id: Option<String>,
    pub auth_provider: String,
    pub is_public: bool,
    pub share_activity: bool,
    pub private_session_active: bool,
    pub followers_count: u64,
    pub following_count: u64,
    pub is_following: bool,
    pub follows_you: bool,
    pub is_friend: bool,
    pub is_self: bool,
    pub is_online: bool,
    pub now_playing_title: Option<String>,
    pub now_playing_artist: Option<String>,
    pub now_playing_track_id: Option<String>,
    pub now_playing_thumbnail_url: Option<String>,
    pub now_playing_active: bool,
    pub presence_updated_at: i64,
}

impl From<SocialProfileSummary> for FfiSocialProfileSummary {
    fn from(p: SocialProfileSummary) -> Self {
        Self {
            owner_account: p.owner_account,
            handle: p.handle,
            display_name: p.display_name,
            bio: p.bio,
            avatar_url: p.avatar_url,
            spotify_user_id: p.spotify_user_id,
            auth_provider: p.auth_provider,
            is_public: p.is_public,
            share_activity: p.share_activity,
            private_session_active: p.private_session_active,
            followers_count: p.followers_count,
            following_count: p.following_count,
            is_following: p.is_following,
            follows_you: p.follows_you,
            is_friend: p.is_friend,
            is_self: p.is_self,
            is_online: p.is_online,
            now_playing_title: p.now_playing_title,
            now_playing_artist: p.now_playing_artist,
            now_playing_track_id: p.now_playing_track_id,
            now_playing_thumbnail_url: p.now_playing_thumbnail_url,
            now_playing_active: p.now_playing_active,
            presence_updated_at: p.presence_updated_at,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialSharedPlaylistSummary {
    pub playlist_id: String,
    pub owner_account: String,
    pub owner_handle: String,
    pub owner_display_name: String,
    pub title: String,
    pub description: String,
    pub cover_url: Option<String>,
    pub track_count: u32,
    pub saves_count: u64,
}

impl From<SocialSharedPlaylistSummary> for FfiSocialSharedPlaylistSummary {
    fn from(p: SocialSharedPlaylistSummary) -> Self {
        Self {
            playlist_id: p.playlist_id,
            owner_account: p.owner_account,
            owner_handle: p.owner_handle,
            owner_display_name: p.owner_display_name,
            title: p.title,
            description: p.description,
            cover_url: p.cover_url,
            track_count: p.track_count,
            saves_count: p.saves_count,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialSharedTrack {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub duration_ms: u64,
    pub thumbnail_url: Option<String>,
    pub youtube_video_id: Option<String>,
    pub spotify_id: Option<String>,
    pub picked_by: Option<String>,
}

impl From<SocialSharedTrack> for FfiSocialSharedTrack {
    fn from(t: SocialSharedTrack) -> Self {
        Self {
            track_id: t.track_id,
            title: t.title,
            artist: t.artist,
            album: t.album,
            duration_ms: t.duration_ms,
            thumbnail_url: t.thumbnail_url,
            youtube_video_id: t.youtube_video_id,
            spotify_id: t.spotify_id,
            picked_by: t.picked_by,
        }
    }
}

impl From<FfiSocialSharedTrack> for SocialSharedTrack {
    fn from(t: FfiSocialSharedTrack) -> Self {
        Self {
            track_id: t.track_id,
            title: t.title,
            artist: t.artist,
            album: t.album,
            duration_ms: t.duration_ms,
            thumbnail_url: t.thumbnail_url,
            youtube_video_id: t.youtube_video_id,
            spotify_id: t.spotify_id,
            picked_by: t.picked_by,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialMeBundle {
    pub profile: FfiSocialProfileSummary,
    pub published_playlists: Vec<FfiSocialSharedPlaylistSummary>,
}

impl From<SocialMeBundle> for FfiSocialMeBundle {
    fn from(b: SocialMeBundle) -> Self {
        Self {
            profile: b.profile.into(),
            published_playlists: b.published_playlists.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialProfileDetail {
    pub profile: FfiSocialProfileSummary,
    pub top_artists: Vec<String>,
    pub published_playlists: Vec<FfiSocialSharedPlaylistSummary>,
}

impl From<SocialProfileDetail> for FfiSocialProfileDetail {
    fn from(d: SocialProfileDetail) -> Self {
        Self {
            profile: d.profile.into(),
            top_artists: d.top_artists,
            published_playlists: d.published_playlists.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialFeedItem {
    pub owner_account: String,
    pub handle: String,
    pub display_name: String,
    pub avatar_url: Option<String>,
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub thumbnail_url: Option<String>,
    pub is_playing: bool,
    pub updated_at: i64,
    pub source: String,
}

impl From<SocialFeedItem> for FfiSocialFeedItem {
    fn from(i: SocialFeedItem) -> Self {
        Self {
            owner_account: i.owner_account,
            handle: i.handle,
            display_name: i.display_name,
            avatar_url: i.avatar_url,
            track_id: i.track_id,
            title: i.title,
            artist: i.artist,
            album: i.album,
            thumbnail_url: i.thumbnail_url,
            is_playing: i.is_playing,
            updated_at: i.updated_at,
            source: i.source,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialBlendBundle {
    pub my_display_name: String,
    pub friend_handle: String,
    pub friend_display_name: String,
    pub taste_match_pct: u32,
    pub match_level: String,
    pub bonded_track: Option<String>,
    pub shared_artists: Vec<String>,
    pub tracks: Vec<FfiSocialSharedTrack>,
}

impl From<SocialBlendBundle> for FfiSocialBlendBundle {
    fn from(b: SocialBlendBundle) -> Self {
        Self {
            my_display_name: b.my_display_name,
            friend_handle: b.friend_handle,
            friend_display_name: b.friend_display_name,
            taste_match_pct: b.taste_match_pct,
            match_level: b.match_level,
            bonded_track: b.bonded_track,
            shared_artists: b.shared_artists,
            tracks: b.tracks.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<FfiSocialBlendBundle> for SocialBlendBundle {
    fn from(b: FfiSocialBlendBundle) -> Self {
        Self {
            my_display_name: b.my_display_name,
            friend_handle: b.friend_handle,
            friend_display_name: b.friend_display_name,
            taste_match_pct: b.taste_match_pct,
            match_level: b.match_level,
            bonded_track: b.bonded_track,
            shared_artists: b.shared_artists,
            tracks: b.tracks.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialReactionCount {
    pub key: String,
    pub count: u32,
    pub reacted_by_me: bool,
}

impl From<SocialReactionCount> for FfiSocialReactionCount {
    fn from(r: SocialReactionCount) -> Self {
        Self {
            key: r.key,
            count: r.count,
            reacted_by_me: r.reacted_by_me,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialMessageItem {
    pub id: i64,
    pub is_group: bool,
    pub group_id: Option<String>,
    pub sender_handle: String,
    pub sender_display_name: String,
    pub recipient_handle: String,
    pub recipient_display_name: String,
    pub is_mine: bool,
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
    pub blend_score: u32,
    pub reactions: Vec<FfiSocialReactionCount>,
    pub created_at: i64,
}

impl From<SocialMessageItem> for FfiSocialMessageItem {
    fn from(m: SocialMessageItem) -> Self {
        Self {
            id: m.id,
            is_group: m.is_group,
            group_id: m.group_id,
            sender_handle: m.sender_handle,
            sender_display_name: m.sender_display_name,
            recipient_handle: m.recipient_handle,
            recipient_display_name: m.recipient_display_name,
            is_mine: m.is_mine,
            body: m.body,
            track_id: m.track_id,
            track_title: m.track_title,
            track_artist: m.track_artist,
            track_thumbnail_url: m.track_thumbnail_url,
            jam_room_code: m.jam_room_code,
            playlist_id: m.playlist_id,
            playlist_title: m.playlist_title,
            playlist_cover_url: m.playlist_cover_url,
            blend_friend_handle: m.blend_friend_handle,
            blend_score: m.blend_score,
            reactions: m.reactions.into_iter().map(Into::into).collect(),
            created_at: m.created_at,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialDmThreadSummary {
    pub peer_handle: String,
    pub peer_display_name: String,
    pub peer_avatar_url: Option<String>,
    pub is_friend: bool,
    pub is_following: bool,
    pub follows_you: bool,
    pub now_playing_title: Option<String>,
    pub now_playing_active: bool,
    pub status: String,
    pub unread_count: u32,
    pub last_message_preview: String,
    pub last_message_at: i64,
    pub last_sender_is_mine: bool,
}

impl From<SocialDmThreadSummary> for FfiSocialDmThreadSummary {
    fn from(t: SocialDmThreadSummary) -> Self {
        Self {
            peer_handle: t.peer_handle,
            peer_display_name: t.peer_display_name,
            peer_avatar_url: t.peer_avatar_url,
            is_friend: t.is_friend,
            is_following: t.is_following,
            follows_you: t.follows_you,
            now_playing_title: t.now_playing_title,
            now_playing_active: t.now_playing_active,
            status: t.status,
            unread_count: t.unread_count,
            last_message_preview: t.last_message_preview,
            last_message_at: t.last_message_at,
            last_sender_is_mine: t.last_sender_is_mine,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialGroupSummary {
    pub group_id: String,
    pub name: String,
    pub member_handles: Vec<String>,
    pub member_count: u32,
    pub unread_count: u32,
    pub last_message_preview: String,
    pub last_message_at: i64,
}

impl From<SocialGroupSummary> for FfiSocialGroupSummary {
    fn from(g: SocialGroupSummary) -> Self {
        Self {
            group_id: g.group_id,
            name: g.name,
            member_handles: g.member_handles,
            member_count: g.member_count,
            unread_count: g.unread_count,
            last_message_preview: g.last_message_preview,
            last_message_at: g.last_message_at,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialInboxBundle {
    pub dm_threads: Vec<FfiSocialDmThreadSummary>,
    pub groups: Vec<FfiSocialGroupSummary>,
    pub total_unread: u32,
    pub pending_requests_count: u32,
}

impl From<SocialInboxBundle> for FfiSocialInboxBundle {
    fn from(b: SocialInboxBundle) -> Self {
        Self {
            dm_threads: b.dm_threads.into_iter().map(Into::into).collect(),
            groups: b.groups.into_iter().map(Into::into).collect(),
            total_unread: b.total_unread,
            pending_requests_count: b.pending_requests_count,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialThreadBundle {
    pub status: String,
    pub is_group: bool,
    pub title: String,
    pub subtitle: String,
    pub is_friend: bool,
    pub messages: Vec<FfiSocialMessageItem>,
}

impl From<SocialThreadBundle> for FfiSocialThreadBundle {
    fn from(b: SocialThreadBundle) -> Self {
        Self {
            status: b.status,
            is_group: b.is_group,
            title: b.title,
            subtitle: b.subtitle,
            is_friend: b.is_friend,
            messages: b.messages.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialJamRoom {
    pub room_code: String,
    pub room_name: String,
    pub host_handle: String,
    pub host_display_name: String,
    pub is_host: bool,
    pub allow_guest_control: bool,
    pub participant_count: u32,
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub album: String,
    pub thumbnail_url: Option<String>,
    pub is_playing: bool,
    pub position_ms: u64,
    pub queue: Vec<FfiSocialSharedTrack>,
}

impl From<SocialJamRoom> for FfiSocialJamRoom {
    fn from(r: SocialJamRoom) -> Self {
        Self {
            room_code: r.room_code,
            room_name: r.room_name,
            host_handle: r.host_handle,
            host_display_name: r.host_display_name,
            is_host: r.is_host,
            allow_guest_control: r.allow_guest_control,
            participant_count: r.participant_count,
            track_id: r.track_id,
            title: r.title,
            artist: r.artist,
            album: r.album,
            thumbnail_url: r.thumbnail_url,
            is_playing: r.is_playing,
            position_ms: r.position_ms,
            queue: r.queue.into_iter().map(Into::into).collect(),
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialFollowOutcome {
    pub following: bool,
    pub followers_count: u64,
}

impl From<SocialFollowOutcome> for FfiSocialFollowOutcome {
    fn from(o: SocialFollowOutcome) -> Self {
        Self {
            following: o.following,
            followers_count: o.followers_count,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialUpdateProfileRequest {
    pub handle: Option<String>,
    pub display_name: Option<String>,
    pub bio: Option<String>,
    pub avatar_url: Option<String>,
    pub spotify_user_id: Option<String>,
    pub is_public: Option<bool>,
    pub share_activity: Option<bool>,
    pub private_session: Option<bool>,
}

impl From<FfiSocialUpdateProfileRequest> for SocialUpdateProfileRequest {
    fn from(r: FfiSocialUpdateProfileRequest) -> Self {
        Self {
            handle: r.handle,
            display_name: r.display_name,
            bio: r.bio,
            avatar_url: r.avatar_url,
            spotify_user_id: r.spotify_user_id,
            is_public: r.is_public,
            share_activity: r.share_activity,
            private_session: r.private_session,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSocialSendMessageRequest {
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

impl From<FfiSocialSendMessageRequest> for SocialSendMessageRequest {
    fn from(r: FfiSocialSendMessageRequest) -> Self {
        Self {
            recipient_handle: r.recipient_handle,
            group_id: r.group_id,
            body: r.body,
            track_id: r.track_id,
            track_title: r.track_title,
            track_artist: r.track_artist,
            track_thumbnail_url: r.track_thumbnail_url,
            jam_room_code: r.jam_room_code,
            playlist_id: r.playlist_id,
            playlist_title: r.playlist_title,
            playlist_cover_url: r.playlist_cover_url,
            blend_friend_handle: r.blend_friend_handle,
            blend_score: r.blend_score,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSpotifyPublicPlaylistSummary {
    pub id: String,
    pub title: String,
    pub description: String,
    pub cover_url: Option<String>,
    pub track_count: u32,
    pub owner_name: String,
    pub external_url: String,
}

impl From<SpotifyPublicPlaylistSummary> for FfiSpotifyPublicPlaylistSummary {
    fn from(p: SpotifyPublicPlaylistSummary) -> Self {
        Self {
            id: p.id,
            title: p.title,
            description: p.description,
            cover_url: p.cover_url,
            track_count: p.track_count,
            owner_name: p.owner_name,
            external_url: p.external_url,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSpotifyPublicProfile {
    pub user_id: String,
    pub display_name: String,
    pub avatar_url: Option<String>,
    pub followers_count: u64,
    pub profile_url: String,
    pub is_following: bool,
    pub playlists: Vec<FfiSpotifyPublicPlaylistSummary>,
    pub matched_ferric_handle: Option<String>,
    pub matched_ferric_display_name: Option<String>,
}

impl From<SpotifyPublicProfile> for FfiSpotifyPublicProfile {
    fn from(p: SpotifyPublicProfile) -> Self {
        Self {
            user_id: p.user_id,
            display_name: p.display_name,
            avatar_url: p.avatar_url,
            followers_count: p.followers_count,
            profile_url: p.profile_url,
            is_following: p.is_following,
            playlists: p.playlists.into_iter().map(Into::into).collect(),
            matched_ferric_handle: p.matched_ferric_handle,
            matched_ferric_display_name: p.matched_ferric_display_name,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSpotifyFollowUser {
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

impl From<SpotifyFollowUser> for FfiSpotifyFollowUser {
    fn from(u: SpotifyFollowUser) -> Self {
        Self {
            user_id: u.user_id,
            display_name: u.display_name,
            avatar_url: u.avatar_url,
            followers_count: u.followers_count,
            profile_url: u.profile_url,
            matched_ferric_handle: u.matched_ferric_handle,
            matched_ferric_display_name: u.matched_ferric_display_name,
            matched_ferric_is_following: u.matched_ferric_is_following,
            matched_ferric_is_friend: u.matched_ferric_is_friend,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSpotifyFollowsResult {
    pub profiles: Vec<FfiSpotifyFollowUser>,
    pub note: Option<String>,
}

impl From<SpotifyFollowsResult> for FfiSpotifyFollowsResult {
    fn from(r: SpotifyFollowsResult) -> Self {
        Self {
            profiles: r.profiles.into_iter().map(Into::into).collect(),
            note: r.note,
        }
    }
}
