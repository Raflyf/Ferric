-- Ferric Social v2 Security, Index & Concurrency Hardening Migration (Additive / Idempotent)
-- 1. Adds missing indexes for blocked-peer scans and ON DELETE CASCADE foreign keys; drops redundant handle index.
-- 2. Adds deduplicated `ferric_playlist_saves` table + atomic `ferric_record_playlist_save` RPC.
-- 3. Adds atomic JSONB mutation RPCs (`ferric_toggle_message_reaction`, `ferric_jam_queue_mutate`).
-- 4. Adds bounded expired-row pruning inside `ferric_check_sync_rate_limit`.

DROP INDEX IF EXISTS public.idx_ferric_profiles_handle;

CREATE INDEX IF NOT EXISTS idx_ferric_dm_threads_blocked_owner
    ON public.ferric_dm_threads (owner_account)
    WHERE status = 'blocked';

CREATE INDEX IF NOT EXISTS idx_ferric_dm_threads_peer
    ON public.ferric_dm_threads (peer_account, status);

CREATE INDEX IF NOT EXISTS idx_ferric_jam_rooms_host
    ON public.ferric_jam_rooms (host_account, updated_at DESC);

CREATE INDEX IF NOT EXISTS idx_ferric_jam_members_account
    ON public.ferric_jam_members (member_account);

CREATE INDEX IF NOT EXISTS idx_ferric_chat_groups_creator
    ON public.ferric_chat_groups (creator_account);

CREATE INDEX IF NOT EXISTS idx_ferric_group_messages_sender
    ON public.ferric_group_messages (sender_account);

-- Per-user deduplicated playlist saves (prevents unbounded saves_count inflation)
CREATE TABLE IF NOT EXISTS public.ferric_playlist_saves (
    playlist_id TEXT NOT NULL REFERENCES public.ferric_shared_playlists(playlist_id) ON DELETE CASCADE,
    saver_account TEXT NOT NULL REFERENCES public.ferric_profiles(owner_account) ON DELETE CASCADE,
    saved_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (playlist_id, saver_account)
);

CREATE INDEX IF NOT EXISTS idx_ferric_playlist_saves_saver
    ON public.ferric_playlist_saves (saver_account);

ALTER TABLE public.ferric_playlist_saves ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.ferric_playlist_saves FROM PUBLIC, anon, authenticated;
GRANT ALL ON TABLE public.ferric_playlist_saves TO service_role;

-- Atomic deduplicated playlist save counter RPC
CREATE OR REPLACE FUNCTION public.ferric_record_playlist_save(
    p_playlist_id TEXT,
    p_saver_account TEXT
)
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_inserted BOOLEAN := FALSE;
    v_count BIGINT := 0;
BEGIN
    IF p_playlist_id IS NULL OR length(trim(p_playlist_id)) = 0
       OR p_saver_account IS NULL OR length(trim(p_saver_account)) < 4 THEN
        RETURN -1;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM public.ferric_shared_playlists WHERE playlist_id = p_playlist_id
    ) THEN
        RETURN -1;
    END IF;

    INSERT INTO public.ferric_playlist_saves (playlist_id, saver_account)
    VALUES (p_playlist_id, p_saver_account)
    ON CONFLICT (playlist_id, saver_account) DO NOTHING
    RETURNING TRUE INTO v_inserted;

    IF COALESCE(v_inserted, FALSE) THEN
        UPDATE public.ferric_shared_playlists
        SET saves_count = saves_count + 1
        WHERE playlist_id = p_playlist_id
        RETURNING saves_count INTO v_count;
    ELSE
        SELECT saves_count INTO v_count
        FROM public.ferric_shared_playlists
        WHERE playlist_id = p_playlist_id;
    END IF;

    RETURN COALESCE(v_count, -1);
END;
$$;

REVOKE ALL ON FUNCTION public.ferric_record_playlist_save(TEXT, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_record_playlist_save(TEXT, TEXT) TO service_role;

-- Atomic JSONB reaction toggle RPC (eliminates concurrent read-modify-write lost updates)
CREATE OR REPLACE FUNCTION public.ferric_toggle_message_reaction(
    p_is_group BOOLEAN,
    p_message_id BIGINT,
    p_reaction_key TEXT,
    p_actor_account TEXT,
    p_actor_handle TEXT DEFAULT ''
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_cur JSONB;
    v_arr JSONB;
    v_next_arr JSONB;
    v_next JSONB;
    v_exists BOOLEAN := FALSE;
BEGIN
    IF p_message_id IS NULL OR p_message_id <= 0
       OR p_reaction_key IS NULL
       OR p_reaction_key NOT IN ('love', 'fire', 'vibe', 'wow', 'cry', 'replay')
       OR p_actor_account IS NULL OR length(trim(p_actor_account)) < 4 THEN
        RAISE EXCEPTION 'Invalid reaction parameters';
    END IF;

    IF p_is_group THEN
        SELECT COALESCE(reactions_json, '{}'::jsonb) INTO v_cur
        FROM public.ferric_group_messages
        WHERE id = p_message_id
        FOR UPDATE;
    ELSE
        SELECT COALESCE(reactions_json, '{}'::jsonb) INTO v_cur
        FROM public.ferric_messages
        WHERE id = p_message_id
        FOR UPDATE;
    END IF;

    IF NOT FOUND THEN
        RETURN NULL;
    END IF;

    IF jsonb_typeof(v_cur) <> 'object' THEN
        v_cur := '{}'::jsonb;
    END IF;

    v_arr := COALESCE(v_cur->p_reaction_key, '[]'::jsonb);
    IF jsonb_typeof(v_arr) <> 'array' THEN
        v_arr := '[]'::jsonb;
    END IF;

    SELECT EXISTS (
        SELECT 1
        FROM jsonb_array_elements_text(v_arr) AS elem
        WHERE elem = p_actor_account
           OR (COALESCE(p_actor_handle, '') <> '' AND elem = p_actor_handle)
    ) INTO v_exists;

    IF v_exists THEN
        SELECT COALESCE(jsonb_agg(to_jsonb(elem)), '[]'::jsonb) INTO v_next_arr
        FROM jsonb_array_elements_text(v_arr) AS elem
        WHERE elem <> p_actor_account
          AND (COALESCE(p_actor_handle, '') = '' OR elem <> p_actor_handle);
    ELSE
        SELECT COALESCE(jsonb_agg(to_jsonb(x.elem)), '[]'::jsonb) INTO v_next_arr
        FROM (
            SELECT elem FROM (
                SELECT elem, ord
                FROM jsonb_array_elements_text(v_arr) WITH ORDINALITY AS t(elem, ord)
                ORDER BY ord DESC
                LIMIT 30
            ) s
            ORDER BY s.ord ASC
        ) x;
        v_next_arr := v_next_arr || jsonb_build_array(p_actor_account);
    END IF;

    IF jsonb_array_length(v_next_arr) = 0 THEN
        v_next := v_cur - p_reaction_key;
    ELSE
        v_next := jsonb_set(v_cur, ARRAY[p_reaction_key], v_next_arr, TRUE);
    END IF;

    IF p_is_group THEN
        UPDATE public.ferric_group_messages
        SET reactions_json = v_next
        WHERE id = p_message_id;
    ELSE
        UPDATE public.ferric_messages
        SET reactions_json = v_next
        WHERE id = p_message_id;
    END IF;

    RETURN v_next;
END;
$$;

REVOKE ALL ON FUNCTION public.ferric_toggle_message_reaction(BOOLEAN, BIGINT, TEXT, TEXT, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_toggle_message_reaction(BOOLEAN, BIGINT, TEXT, TEXT, TEXT) TO service_role;

-- Atomic JSONB Jam queue add/remove RPC (prevents lost concurrent queue updates)
CREATE OR REPLACE FUNCTION public.ferric_jam_queue_mutate(
    p_room_code TEXT,
    p_op TEXT,
    p_item JSONB DEFAULT NULL,
    p_remove_index INTEGER DEFAULT -1
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_q JSONB;
    v_next JSONB;
    v_len INTEGER;
BEGIN
    SELECT COALESCE(queue_json, '[]'::jsonb) INTO v_q
    FROM public.ferric_jam_rooms
    WHERE room_code = p_room_code
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN -1;
    END IF;

    IF jsonb_typeof(v_q) <> 'array' THEN
        v_q := '[]'::jsonb;
    END IF;

    IF p_op = 'add' THEN
        IF p_item IS NULL OR jsonb_typeof(p_item) <> 'object' THEN
            RETURN -2;
        END IF;
        v_next := v_q || jsonb_build_array(p_item);
        v_len := jsonb_array_length(v_next);
        IF v_len > 40 THEN
            SELECT COALESCE(jsonb_agg(val ORDER BY ord), '[]'::jsonb) INTO v_next
            FROM (
                SELECT val, ord
                FROM jsonb_array_elements(v_next) WITH ORDINALITY AS t(val, ord)
                WHERE ord > (v_len - 40)
            ) trimmed;
        END IF;
    ELSIF p_op = 'remove' THEN
        v_len := jsonb_array_length(v_q);
        IF p_remove_index IS NULL OR p_remove_index < 0 OR p_remove_index >= v_len THEN
            RETURN -2;
        END IF;
        SELECT COALESCE(jsonb_agg(val ORDER BY ord), '[]'::jsonb) INTO v_next
        FROM jsonb_array_elements(v_q) WITH ORDINALITY AS t(val, ord)
        WHERE (ord - 1) <> p_remove_index;
    ELSE
        RETURN -2;
    END IF;

    UPDATE public.ferric_jam_rooms
    SET queue_json = v_next,
        updated_at = NOW()
    WHERE room_code = p_room_code;

    RETURN jsonb_array_length(v_next);
END;
$$;

REVOKE ALL ON FUNCTION public.ferric_jam_queue_mutate(TEXT, TEXT, JSONB, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_jam_queue_mutate(TEXT, TEXT, JSONB, INTEGER) TO service_role;

-- Update rate limit RPC to opportunistically prune expired ip:/auth-ip: buckets (>2h old)
CREATE OR REPLACE FUNCTION public.ferric_check_sync_rate_limit(
    p_owner_account TEXT,
    p_max_per_hour INTEGER DEFAULT 240
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_count INTEGER;
BEGIN
    INSERT INTO public.ferric_sync_rate_limits (owner_account, window_start, req_count)
    VALUES (p_owner_account, NOW(), 1)
    ON CONFLICT (owner_account) DO UPDATE SET
        window_start = CASE
            WHEN public.ferric_sync_rate_limits.window_start < NOW() - INTERVAL '1 hour'
            THEN NOW()
            ELSE public.ferric_sync_rate_limits.window_start
        END,
        req_count = CASE
            WHEN public.ferric_sync_rate_limits.window_start < NOW() - INTERVAL '1 hour'
            THEN 1
            ELSE public.ferric_sync_rate_limits.req_count + 1
        END
    RETURNING req_count INTO v_count;

    -- Bounded opportunistic cleanup (~1% of checks) so expired IP buckets never accumulate unboundedly
    IF v_count = 1 AND (EXTRACT(MILLISECONDS FROM NOW())::INTEGER % 100) = 0 THEN
        DELETE FROM public.ferric_sync_rate_limits
        WHERE owner_account IN (
            SELECT owner_account
            FROM public.ferric_sync_rate_limits
            WHERE window_start < NOW() - INTERVAL '2 hours'
            LIMIT 200
        );
    END IF;

    RETURN v_count <= p_max_per_hour;
END;
$$;

REVOKE ALL ON FUNCTION public.ferric_check_sync_rate_limit(TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_check_sync_rate_limit(TEXT, INTEGER) TO service_role;
