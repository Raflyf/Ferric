-- Ferric Social v2.1: Discover Presence Index & Atomic Guest Social Retirement RPC
-- Strictly additive / idempotent migration (zero breaking changes to older clients).

CREATE INDEX IF NOT EXISTS idx_ferric_presence_updated_at
    ON public.ferric_presence (updated_at DESC);

-- Atomically migrate all guest-authored social state into a verified Spotify/YTM account
-- and retire the obsolete guest profile inside a single PostgreSQL transaction (full rollback on error).
CREATE OR REPLACE FUNCTION public.ferric_retire_guest_social_account(
    p_guest_owner TEXT,
    p_target_owner TEXT
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_guest_bio TEXT;
    v_target_bio TEXT;
BEGIN
    IF p_guest_owner IS NULL OR p_guest_owner NOT LIKE 'guest:%' THEN
        RETURN FALSE;
    END IF;
    IF p_target_owner IS NULL
       OR (p_target_owner NOT LIKE 'spotify:%' AND p_target_owner NOT LIKE 'ytm:%')
       OR p_guest_owner = p_target_owner THEN
        RAISE EXCEPTION 'target owner must be a signed-in spotify or ytm account';
    END IF;

    SELECT COALESCE(bio, '') INTO v_guest_bio
    FROM public.ferric_profiles
    WHERE owner_account = p_guest_owner
    FOR UPDATE;

    IF NOT FOUND THEN
        DELETE FROM public.ferric_presence WHERE owner_account = p_guest_owner;
        RETURN FALSE;
    END IF;

    SELECT COALESCE(bio, '') INTO v_target_bio
    FROM public.ferric_profiles
    WHERE owner_account = p_target_owner
    FOR UPDATE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'target profile must exist before retiring guest social account';
    END IF;

    IF length(trim(v_guest_bio)) > 0 AND length(trim(v_target_bio)) = 0 THEN
        UPDATE public.ferric_profiles
        SET bio = trim(v_guest_bio),
            updated_at = NOW()
        WHERE owner_account = p_target_owner;
    END IF;

    -- 1. Published shared playlists
    UPDATE public.ferric_shared_playlists
    SET owner_account = p_target_owner,
        updated_at = NOW()
    WHERE owner_account = p_guest_owner;

    -- 2. Follow graph (outgoing & incoming, avoiding self-follows and duplicates)
    INSERT INTO public.ferric_follows (follower_account, followee_account, created_at)
    SELECT p_target_owner, followee_account, created_at
    FROM public.ferric_follows
    WHERE follower_account = p_guest_owner
      AND followee_account NOT IN (p_target_owner, p_guest_owner)
    ON CONFLICT (follower_account, followee_account) DO NOTHING;

    INSERT INTO public.ferric_follows (follower_account, followee_account, created_at)
    SELECT follower_account, p_target_owner, created_at
    FROM public.ferric_follows
    WHERE followee_account = p_guest_owner
      AND follower_account NOT IN (p_target_owner, p_guest_owner)
    ON CONFLICT (follower_account, followee_account) DO NOTHING;

    -- 3. Direct messages (remove guest<->target self-messages first so CHECK sender <> recipient holds)
    DELETE FROM public.ferric_messages
    WHERE (sender_account = p_guest_owner AND recipient_account = p_target_owner)
       OR (sender_account = p_target_owner AND recipient_account = p_guest_owner);

    UPDATE public.ferric_messages
    SET sender_account = p_target_owner
    WHERE sender_account = p_guest_owner;

    UPDATE public.ferric_messages
    SET recipient_account = p_target_owner
    WHERE recipient_account = p_guest_owner;

    -- 4. DM thread metadata (owner & peer sides)
    INSERT INTO public.ferric_dm_threads (owner_account, peer_account, status, last_read_at, updated_at)
    SELECT p_target_owner, peer_account, status, last_read_at, updated_at
    FROM public.ferric_dm_threads
    WHERE owner_account = p_guest_owner
      AND peer_account NOT IN (p_target_owner, p_guest_owner)
    ON CONFLICT (owner_account, peer_account) DO NOTHING;

    INSERT INTO public.ferric_dm_threads (owner_account, peer_account, status, last_read_at, updated_at)
    SELECT owner_account, p_target_owner, status, last_read_at, updated_at
    FROM public.ferric_dm_threads
    WHERE peer_account = p_guest_owner
      AND owner_account NOT IN (p_target_owner, p_guest_owner)
    ON CONFLICT (owner_account, peer_account) DO NOTHING;

    -- 5. Group chats, memberships, and group messages
    UPDATE public.ferric_chat_groups
    SET creator_account = p_target_owner,
        updated_at = NOW()
    WHERE creator_account = p_guest_owner;

    INSERT INTO public.ferric_chat_group_members (group_id, member_account, last_read_at, joined_at)
    SELECT group_id, p_target_owner, last_read_at, joined_at
    FROM public.ferric_chat_group_members
    WHERE member_account = p_guest_owner
    ON CONFLICT (group_id, member_account) DO NOTHING;

    UPDATE public.ferric_group_messages
    SET sender_account = p_target_owner
    WHERE sender_account = p_guest_owner;

    -- 6. Jam rooms & memberships
    UPDATE public.ferric_jam_rooms
    SET host_account = p_target_owner,
        updated_at = NOW()
    WHERE host_account = p_guest_owner;

    INSERT INTO public.ferric_jam_members (room_code, member_account, joined_at, last_seen_at)
    SELECT room_code, p_target_owner, joined_at, last_seen_at
    FROM public.ferric_jam_members
    WHERE member_account = p_guest_owner
    ON CONFLICT (room_code, member_account) DO NOTHING;

    -- 7. Deduplicated saved playlists
    INSERT INTO public.ferric_playlist_saves (playlist_id, saver_account, saved_at)
    SELECT playlist_id, p_target_owner, saved_at
    FROM public.ferric_playlist_saves
    WHERE saver_account = p_guest_owner
    ON CONFLICT (playlist_id, saver_account) DO NOTHING;

    -- 8. All guest data safely transferred -> retire obsolete guest presence & profile
    DELETE FROM public.ferric_presence WHERE owner_account = p_guest_owner;
    DELETE FROM public.ferric_profiles WHERE owner_account = p_guest_owner;

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.ferric_retire_guest_social_account(TEXT, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_retire_guest_social_account(TEXT, TEXT) TO service_role;
