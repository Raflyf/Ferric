-- Ferric Social v2: Full Spotify-grade Messages (Inbox, Requests, Reactions, Group Chats,
-- Playlist/Blend Cards) + Mutual Friends support.
-- Idempotent additive migration; apply after 20261227_ferric_social.sql.

ALTER TABLE public.ferric_messages
    ADD COLUMN IF NOT EXISTS playlist_id TEXT NOT NULL DEFAULT '' CHECK (length(playlist_id) <= 96);
ALTER TABLE public.ferric_messages
    ADD COLUMN IF NOT EXISTS playlist_title TEXT NOT NULL DEFAULT '' CHECK (length(playlist_title) <= 120);
ALTER TABLE public.ferric_messages
    ADD COLUMN IF NOT EXISTS playlist_cover_url TEXT NOT NULL DEFAULT '' CHECK (playlist_cover_url = '' OR playlist_cover_url LIKE 'https://%');
ALTER TABLE public.ferric_messages
    ADD COLUMN IF NOT EXISTS blend_friend_handle TEXT NOT NULL DEFAULT '' CHECK (length(blend_friend_handle) <= 32);
ALTER TABLE public.ferric_messages
    ADD COLUMN IF NOT EXISTS blend_score INTEGER NOT NULL DEFAULT 0 CHECK (blend_score >= 0 AND blend_score <= 100);
ALTER TABLE public.ferric_messages
    ADD COLUMN IF NOT EXISTS reactions_json JSONB NOT NULL DEFAULT '{}'::jsonb;

-- Per-user DM thread state: Message Requests (accepted/pending/declined/blocked) & unread tracking
CREATE TABLE IF NOT EXISTS public.ferric_dm_threads (
    owner_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    peer_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    status TEXT NOT NULL DEFAULT 'accepted' CHECK (status IN ('accepted', 'pending', 'declined', 'blocked')),
    last_read_at TIMESTAMPTZ NOT NULL DEFAULT '1970-01-01T00:00:00Z'::timestamptz,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (owner_account, peer_account),
    CHECK (owner_account <> peer_account)
);

CREATE INDEX IF NOT EXISTS idx_ferric_dm_threads_owner
    ON public.ferric_dm_threads (owner_account, updated_at DESC);

-- Group Chats (up to 12 friends per group, matching Spotify Messages group chats)
CREATE TABLE IF NOT EXISTS public.ferric_chat_groups (
    group_id TEXT PRIMARY KEY CHECK (length(group_id) BETWEEN 4 AND 64),
    name TEXT NOT NULL CHECK (length(trim(name)) BETWEEN 1 AND 80),
    creator_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS public.ferric_chat_group_members (
    group_id TEXT NOT NULL REFERENCES public.ferric_chat_groups(group_id) ON DELETE CASCADE,
    member_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    last_read_at TIMESTAMPTZ NOT NULL DEFAULT '1970-01-01T00:00:00Z'::timestamptz,
    joined_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (group_id, member_account)
);

CREATE INDEX IF NOT EXISTS idx_ferric_chat_group_members_member
    ON public.ferric_chat_group_members (member_account, group_id);

CREATE TABLE IF NOT EXISTS public.ferric_group_messages (
    id BIGSERIAL PRIMARY KEY,
    group_id TEXT NOT NULL REFERENCES public.ferric_chat_groups(group_id) ON DELETE CASCADE,
    sender_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    body TEXT NOT NULL DEFAULT '' CHECK (length(body) <= 400),
    track_id TEXT NOT NULL DEFAULT '' CHECK (length(track_id) <= 256),
    track_title TEXT NOT NULL DEFAULT '' CHECK (length(track_title) <= 256),
    track_artist TEXT NOT NULL DEFAULT '' CHECK (length(track_artist) <= 256),
    track_thumbnail_url TEXT NOT NULL DEFAULT '' CHECK (track_thumbnail_url = '' OR track_thumbnail_url LIKE 'https://%'),
    jam_room_code TEXT NOT NULL DEFAULT '' CHECK (jam_room_code = '' OR jam_room_code ~ '^[A-Z0-9]{6}$'),
    playlist_id TEXT NOT NULL DEFAULT '' CHECK (length(playlist_id) <= 96),
    playlist_title TEXT NOT NULL DEFAULT '' CHECK (length(playlist_title) <= 120),
    playlist_cover_url TEXT NOT NULL DEFAULT '' CHECK (playlist_cover_url = '' OR playlist_cover_url LIKE 'https://%'),
    blend_friend_handle TEXT NOT NULL DEFAULT '' CHECK (length(blend_friend_handle) <= 32),
    blend_score INTEGER NOT NULL DEFAULT 0 CHECK (blend_score >= 0 AND blend_score <= 100),
    reactions_json JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_ferric_group_messages_group_time
    ON public.ferric_group_messages (group_id, created_at DESC);

-- Fail-closed RLS: zero direct PostgREST access via publishable/anon/authenticated keys.
ALTER TABLE public.ferric_dm_threads ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_chat_groups ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_chat_group_members ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_group_messages ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE public.ferric_dm_threads FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_chat_groups FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_chat_group_members FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_group_messages FROM PUBLIC, anon, authenticated;
REVOKE ALL ON SEQUENCE public.ferric_group_messages_id_seq FROM PUBLIC, anon, authenticated;

GRANT ALL ON TABLE public.ferric_dm_threads TO service_role;
GRANT ALL ON TABLE public.ferric_chat_groups TO service_role;
GRANT ALL ON TABLE public.ferric_chat_group_members TO service_role;
GRANT ALL ON TABLE public.ferric_group_messages TO service_role;
GRANT USAGE, SELECT ON SEQUENCE public.ferric_group_messages_id_seq TO service_role;
