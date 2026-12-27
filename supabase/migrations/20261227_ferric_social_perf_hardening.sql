-- Ferric Social & Play History Performance & Hardening Migration (Additive / Idempotent)
-- Adds missing composite indexes for Inbox, DM threads, Spotify ID auto-match, and public discovery,
-- and hardens `ferric_upsert_play_history` numeric casts + album/thumbnail backfill.

CREATE INDEX IF NOT EXISTS idx_ferric_messages_sender_created
    ON public.ferric_messages (sender_account, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_ferric_messages_sender_recipient_created
    ON public.ferric_messages (sender_account, recipient_account, created_at DESC);

CREATE INDEX IF NOT EXISTS idx_ferric_profiles_public_updated
    ON public.ferric_profiles (is_public, updated_at DESC)
    WHERE is_public = true;

CREATE INDEX IF NOT EXISTS idx_ferric_profiles_spotify_uid
    ON public.ferric_profiles (spotify_user_id)
    WHERE spotify_user_id <> '';

CREATE OR REPLACE FUNCTION public.ferric_upsert_play_history(
    p_owner_account TEXT,
    p_events JSONB
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_existing_count INTEGER;
    v_changed INTEGER := 0;
BEGIN
    IF p_owner_account IS NULL OR length(trim(p_owner_account)) < 4 THEN
        RAISE EXCEPTION 'Invalid owner_account';
    END IF;
    IF p_events IS NULL OR jsonb_typeof(p_events) <> 'array' THEN
        RETURN 0;
    END IF;

    SELECT COUNT(*) INTO v_existing_count
    FROM public.ferric_play_history
    WHERE owner_account = p_owner_account;

    WITH parsed AS (
        SELECT
            left(trim(COALESCE(e->>'event_uid', '')), 128) AS event_uid,
            left(trim(COALESCE(e->>'device_id', '')), 96) AS device_id,
            left(trim(COALESCE(e->>'track_id', '')), 256) AS track_id,
            left(trim(COALESCE(e->>'title', '')), 256) AS title,
            left(trim(COALESCE(e->>'artist', '')), 256) AS artist,
            left(trim(COALESCE(e->>'album', '')), 256) AS album,
            GREATEST(0, LEAST(
                CASE WHEN COALESCE(e->>'duration_ms', '') ~ '^[0-9]{1,12}$' THEN (e->>'duration_ms')::BIGINT ELSE 0 END,
                86400000
            )) AS duration_ms,
            left(trim(COALESCE(e->>'source', '')), 32) AS source,
            CASE
                WHEN COALESCE(e->>'thumbnail_url', '') LIKE 'https://%'
                THEN left(trim(e->>'thumbnail_url'), 512)
                ELSE ''
            END AS thumbnail_url,
            CASE WHEN COALESCE(e->>'played_at', '') ~ '^[0-9]{1,15}$' THEN (e->>'played_at')::BIGINT ELSE 0 END AS played_at,
            GREATEST(0, LEAST(
                CASE WHEN COALESCE(e->>'listened_ms', '') ~ '^[0-9]{1,12}$' THEN (e->>'listened_ms')::BIGINT ELSE 0 END,
                86400000
            )) AS listened_ms
        FROM jsonb_array_elements(p_events) AS e
        LIMIT 120
    ),
    valid AS (
        SELECT DISTINCT ON (event_uid) *
        FROM parsed
        WHERE event_uid <> ''
          AND track_id <> ''
          AND played_at > 0
          AND played_at <= (EXTRACT(EPOCH FROM NOW())::BIGINT + 86400)
          AND listened_ms > 0
        ORDER BY event_uid, listened_ms DESC
    ),
    existing_updates AS (
        SELECT v.*
        FROM valid v
        WHERE EXISTS (
            SELECT 1 FROM public.ferric_play_history h
            WHERE h.owner_account = p_owner_account AND h.event_uid = v.event_uid
        )
    ),
    new_inserts AS (
        SELECT v.*
        FROM valid v
        WHERE NOT EXISTS (
            SELECT 1 FROM public.ferric_play_history h
            WHERE h.owner_account = p_owner_account AND h.event_uid = v.event_uid
        )
        ORDER BY v.played_at ASC, v.event_uid ASC
        LIMIT GREATEST(0, 50000 - v_existing_count)
    ),
    to_upsert AS (
        SELECT * FROM existing_updates
        UNION ALL
        SELECT * FROM new_inserts
    ),
    upserted AS (
        INSERT INTO public.ferric_play_history (
            owner_account, event_uid, device_id, track_id, title, artist, album,
            duration_ms, source, thumbnail_url, played_at, listened_ms, updated_at
        )
        SELECT
            p_owner_account, event_uid, device_id, track_id, title, artist, album,
            duration_ms, source, thumbnail_url, played_at, listened_ms, NOW()
        FROM to_upsert
        ON CONFLICT (owner_account, event_uid) DO UPDATE SET
            listened_ms = GREATEST(public.ferric_play_history.listened_ms, EXCLUDED.listened_ms),
            title = CASE WHEN public.ferric_play_history.title = '' THEN EXCLUDED.title ELSE public.ferric_play_history.title END,
            artist = CASE WHEN public.ferric_play_history.artist = '' THEN EXCLUDED.artist ELSE public.ferric_play_history.artist END,
            album = CASE WHEN public.ferric_play_history.album = '' THEN EXCLUDED.album ELSE public.ferric_play_history.album END,
            thumbnail_url = CASE WHEN public.ferric_play_history.thumbnail_url = '' THEN EXCLUDED.thumbnail_url ELSE public.ferric_play_history.thumbnail_url END,
            updated_at = NOW()
        WHERE EXCLUDED.listened_ms > public.ferric_play_history.listened_ms
           OR (public.ferric_play_history.title = '' AND EXCLUDED.title <> '')
           OR (public.ferric_play_history.artist = '' AND EXCLUDED.artist <> '')
           OR (public.ferric_play_history.album = '' AND EXCLUDED.album <> '')
           OR (public.ferric_play_history.thumbnail_url = '' AND EXCLUDED.thumbnail_url <> '')
        RETURNING 1
    )
    SELECT COUNT(*) INTO v_changed FROM upserted;

    RETURN v_changed;
END;
$$;

REVOKE ALL ON FUNCTION public.ferric_upsert_play_history(TEXT, JSONB) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_upsert_play_history(TEXT, JSONB) TO service_role;

CREATE OR REPLACE FUNCTION public.ferric_follow_counts(
    p_accounts TEXT[]
)
RETURNS TABLE (
    account_key TEXT,
    followers_count BIGINT,
    following_count BIGINT
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    WITH targets AS (
        SELECT DISTINCT a AS account_key
        FROM unnest(COALESCE(p_accounts, ARRAY[]::TEXT[])) AS a
        WHERE a IS NOT NULL AND a <> ''
    ),
    in_counts AS (
        SELECT followee_account AS account_key, COUNT(*)::BIGINT AS cnt
        FROM public.ferric_follows
        WHERE followee_account IN (SELECT account_key FROM targets)
        GROUP BY followee_account
    ),
    out_counts AS (
        SELECT follower_account AS account_key, COUNT(*)::BIGINT AS cnt
        FROM public.ferric_follows
        WHERE follower_account IN (SELECT account_key FROM targets)
        GROUP BY follower_account
    )
    SELECT
        t.account_key,
        COALESCE(i.cnt, 0)::BIGINT AS followers_count,
        COALESCE(o.cnt, 0)::BIGINT AS following_count
    FROM targets t
    LEFT JOIN in_counts i ON i.account_key = t.account_key
    LEFT JOIN out_counts o ON o.account_key = t.account_key;
$$;

REVOKE ALL ON FUNCTION public.ferric_follow_counts(TEXT[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.ferric_follow_counts(TEXT[]) TO service_role;
