-- Ferric Social Ecosystem schema (PostgreSQL + Fail-Closed RLS)
-- Apply after 20261227_ferric_play_history.sql in Supabase Dashboard -> SQL Editor.
-- All client access goes strictly through the verified `ferric-recap-sync` Edge Function.

CREATE TABLE IF NOT EXISTS public.ferric_profiles (
    owner_account TEXT PRIMARY KEY,
    handle TEXT NOT NULL UNIQUE CHECK (handle ~ '^[a-z0-9_]{3,24}$'),
    display_name TEXT NOT NULL DEFAULT '' CHECK (length(display_name) <= 64),
    bio TEXT NOT NULL DEFAULT '' CHECK (length(bio) <= 240),
    avatar_url TEXT NOT NULL DEFAULT '' CHECK (avatar_url = '' OR avatar_url LIKE 'https://%'),
    spotify_user_id TEXT NOT NULL DEFAULT '' CHECK (length(spotify_user_id) <= 64),
    is_public BOOLEAN NOT NULL DEFAULT true,
    share_activity BOOLEAN NOT NULL DEFAULT true,
    private_session_until TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ferric_profiles_handle
    ON public.ferric_profiles (handle);
CREATE INDEX IF NOT EXISTS idx_ferric_profiles_display_lower
    ON public.ferric_profiles (lower(display_name));

CREATE TABLE IF NOT EXISTS public.ferric_follows (
    follower_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    followee_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (follower_account, followee_account),
    CHECK (follower_account <> followee_account)
);

CREATE INDEX IF NOT EXISTS idx_ferric_follows_followee
    ON public.ferric_follows (followee_account);

CREATE TABLE IF NOT EXISTS public.ferric_presence (
    owner_account TEXT PRIMARY KEY REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    track_id TEXT NOT NULL DEFAULT '' CHECK (length(track_id) <= 256),
    title TEXT NOT NULL DEFAULT '' CHECK (length(title) <= 256),
    artist TEXT NOT NULL DEFAULT '' CHECK (length(artist) <= 256),
    album TEXT NOT NULL DEFAULT '' CHECK (length(album) <= 256),
    thumbnail_url TEXT NOT NULL DEFAULT '' CHECK (thumbnail_url = '' OR thumbnail_url LIKE 'https://%'),
    is_playing BOOLEAN NOT NULL DEFAULT false,
    position_ms BIGINT NOT NULL DEFAULT 0 CHECK (position_ms >= 0 AND position_ms <= 86400000),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS public.ferric_shared_playlists (
    playlist_id TEXT PRIMARY KEY CHECK (length(playlist_id) BETWEEN 4 AND 96),
    owner_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    title TEXT NOT NULL CHECK (length(trim(title)) BETWEEN 1 AND 120),
    description TEXT NOT NULL DEFAULT '' CHECK (length(description) <= 320),
    cover_url TEXT NOT NULL DEFAULT '' CHECK (cover_url = '' OR cover_url LIKE 'https://%'),
    tracks_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    track_count INTEGER NOT NULL DEFAULT 0 CHECK (track_count >= 0 AND track_count <= 250),
    saves_count INTEGER NOT NULL DEFAULT 0 CHECK (saves_count >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ferric_shared_playlists_owner
    ON public.ferric_shared_playlists (owner_account, updated_at DESC);

CREATE TABLE IF NOT EXISTS public.ferric_jam_rooms (
    room_code TEXT PRIMARY KEY CHECK (room_code ~ '^[A-Z0-9]{6}$'),
    host_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    room_name TEXT NOT NULL DEFAULT 'Ferric Jam' CHECK (length(room_name) <= 80),
    track_id TEXT NOT NULL DEFAULT '' CHECK (length(track_id) <= 256),
    title TEXT NOT NULL DEFAULT '' CHECK (length(title) <= 256),
    artist TEXT NOT NULL DEFAULT '' CHECK (length(artist) <= 256),
    album TEXT NOT NULL DEFAULT '' CHECK (length(album) <= 256),
    thumbnail_url TEXT NOT NULL DEFAULT '' CHECK (thumbnail_url = '' OR thumbnail_url LIKE 'https://%'),
    is_playing BOOLEAN NOT NULL DEFAULT false,
    position_ms BIGINT NOT NULL DEFAULT 0 CHECK (position_ms >= 0 AND position_ms <= 86400000),
    position_updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    allow_guest_control BOOLEAN NOT NULL DEFAULT false,
    queue_json JSONB NOT NULL DEFAULT '[]'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS public.ferric_jam_members (
    room_code TEXT NOT NULL REFERENCES public.ferric_jam_rooms(room_code) ON DELETE CASCADE,
    member_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    last_seen_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (room_code, member_account)
);

-- Additive idempotent column guards for previously applied schemas
ALTER TABLE public.ferric_profiles
    ADD COLUMN IF NOT EXISTS private_session_until TIMESTAMPTZ;
ALTER TABLE public.ferric_jam_rooms
    ADD COLUMN IF NOT EXISTS allow_guest_control BOOLEAN NOT NULL DEFAULT false;

-- Music-first direct song drops, Jam invites & chat messages between connected users
CREATE TABLE IF NOT EXISTS public.ferric_messages (
    id BIGSERIAL PRIMARY KEY,
    sender_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    recipient_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    body TEXT NOT NULL DEFAULT '' CHECK (length(body) <= 400),
    track_id TEXT NOT NULL DEFAULT '' CHECK (length(track_id) <= 256),
    track_title TEXT NOT NULL DEFAULT '' CHECK (length(track_title) <= 256),
    track_artist TEXT NOT NULL DEFAULT '' CHECK (length(track_artist) <= 256),
    track_thumbnail_url TEXT NOT NULL DEFAULT '' CHECK (track_thumbnail_url = '' OR track_thumbnail_url LIKE 'https://%'),
    jam_room_code TEXT NOT NULL DEFAULT '' CHECK (jam_room_code = '' OR jam_room_code ~ '^[A-Z0-9]{6}$'),
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CHECK (sender_account <> recipient_account)
);

CREATE INDEX IF NOT EXISTS idx_ferric_messages_pair
    ON public.ferric_messages (LEAST(sender_account, recipient_account), GREATEST(sender_account, recipient_account), created_at DESC);
CREATE INDEX IF NOT EXISTS idx_ferric_messages_recipient
    ON public.ferric_messages (recipient_account, created_at DESC);

-- Fail-closed RLS: block all direct PostgREST access via publishable/anon/authenticated keys.
ALTER TABLE public.ferric_profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_follows ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_presence ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_shared_playlists ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_jam_rooms ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_jam_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_messages ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE public.ferric_profiles FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_follows FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_presence FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_shared_playlists FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_jam_rooms FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_jam_members FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_messages FROM PUBLIC, anon, authenticated;
REVOKE ALL ON SEQUENCE public.ferric_messages_id_seq FROM PUBLIC, anon, authenticated;

GRANT ALL ON TABLE public.ferric_profiles TO service_role;
GRANT ALL ON TABLE public.ferric_follows TO service_role;
GRANT ALL ON TABLE public.ferric_presence TO service_role;
GRANT ALL ON TABLE public.ferric_shared_playlists TO service_role;
GRANT ALL ON TABLE public.ferric_jam_rooms TO service_role;
GRANT ALL ON TABLE public.ferric_jam_members TO service_role;
GRANT ALL ON TABLE public.ferric_messages TO service_role;
GRANT USAGE, SELECT ON SEQUENCE public.ferric_messages_id_seq TO service_role;
