-- Ferric Cloud Recap Sync schema (PostgreSQL + Fail-Closed RLS)
-- Apply once in Supabase Dashboard -> SQL Editor (project: glycwcshkeujrfaqxzrj).

CREATE TABLE IF NOT EXISTS public.ferric_play_history (
    owner_account TEXT NOT NULL,
    event_uid TEXT NOT NULL,
    device_id TEXT NOT NULL DEFAULT '',
    track_id TEXT NOT NULL,
    title TEXT NOT NULL DEFAULT '',
    artist TEXT NOT NULL DEFAULT '',
    album TEXT NOT NULL DEFAULT '',
    duration_ms BIGINT NOT NULL DEFAULT 0 CHECK (duration_ms >= 0 AND duration_ms <= 86400000),
    source TEXT NOT NULL DEFAULT '',
    thumbnail_url TEXT NOT NULL DEFAULT '',
    played_at BIGINT NOT NULL CHECK (played_at > 0),
    listened_ms BIGINT NOT NULL CHECK (listened_ms > 0 AND listened_ms <= 86400000),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (owner_account, event_uid)
);

CREATE INDEX IF NOT EXISTS idx_ferric_play_history_owner_played
    ON public.ferric_play_history (owner_account, played_at ASC, event_uid ASC);

CREATE TABLE IF NOT EXISTS public.ferric_sync_rate_limits (
    owner_account TEXT PRIMARY KEY,
    window_start TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    req_count INTEGER NOT NULL DEFAULT 1
);

-- Idempotent batch merge preserving the maximum listened_ms and backfilling missing metadata.
-- Returns the number of newly inserted or meaningfully updated rows.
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
    IF p_owner_account IS NULL OR length(trim(p_owner_account)) = 0 THEN
        RAISE EXCEPTION 'owner_account is required';
    END IF;
    IF p_events IS NULL OR jsonb_typeof(p_events) <> 'array' THEN
        RETURN 0;
    END IF;

    SELECT COUNT(*) INTO v_existing_count
    FROM public.ferric_play_history
    WHERE owner_account = p_owner_account;

    WITH parsed AS (
        SELECT
            left(trim(e->>'event_uid'), 128) AS event_uid,
            left(trim(COALESCE(e->>'device_id', '')), 96) AS device_id,
            left(trim(e->>'track_id'), 256) AS track_id,
            left(trim(COALESCE(e->>'title', '')), 256) AS title,
            left(trim(COALESCE(e->>'artist', '')), 256) AS artist,
            left(trim(COALESCE(e->>'album', '')), 256) AS album,
            GREATEST(0, LEAST(COALESCE((e->>'duration_ms')::BIGINT, 0), 86400000)) AS duration_ms,
            left(trim(COALESCE(e->>'source', '')), 32) AS source,
            CASE
                WHEN COALESCE(e->>'thumbnail_url', '') LIKE 'https://%'
                THEN left(trim(e->>'thumbnail_url'), 512)
                ELSE ''
            END AS thumbnail_url,
            COALESCE((e->>'played_at')::BIGINT, 0) AS played_at,
            GREATEST(0, LEAST(COALESCE((e->>'listened_ms')::BIGINT, 0), 86400000)) AS listened_ms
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
        RETURNING 1
    )
    SELECT COUNT(*) INTO v_changed FROM upserted;

    RETURN v_changed;
END;
$$;

-- Fixed-window per-account rate limit check (max 240 sync calls per hour per account).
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

    RETURN v_count <= p_max_per_hour;
END;
$$;

-- Parameterized keyset pull using (owner_account, played_at, event_uid) index with zero same-second skips.
CREATE OR REPLACE FUNCTION public.ferric_pull_play_history(
    p_owner_account TEXT,
    p_since_played_at BIGINT DEFAULT 0,
    p_since_uid TEXT DEFAULT '',
    p_limit INTEGER DEFAULT 300
)
RETURNS TABLE (
    event_uid TEXT,
    device_id TEXT,
    track_id TEXT,
    title TEXT,
    artist TEXT,
    album TEXT,
    duration_ms BIGINT,
    source TEXT,
    thumbnail_url TEXT,
    played_at BIGINT,
    listened_ms BIGINT
)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
    SELECT
        h.event_uid,
        h.device_id,
        h.track_id,
        h.title,
        h.artist,
        h.album,
        h.duration_ms,
        h.source,
        h.thumbnail_url,
        h.played_at,
        h.listened_ms
    FROM public.ferric_play_history h
    WHERE h.owner_account = p_owner_account
      AND (
          h.played_at > GREATEST(0, COALESCE(p_since_played_at, 0))
          OR (
              h.played_at = GREATEST(0, COALESCE(p_since_played_at, 0))
              AND h.event_uid > COALESCE(p_since_uid, '')
          )
      )
    ORDER BY h.played_at ASC, h.event_uid ASC
    LIMIT GREATEST(1, LEAST(COALESCE(p_limit, 300), 501));
$$;

-- Migrate a verified guest vault (`guest:<hash>`) into a newly signed-in Spotify/YTM account
-- idempotently, preserving max listened_ms and cleaning up migrated guest rows.
CREATE OR REPLACE FUNCTION public.ferric_claim_guest_history(
    p_guest_owner TEXT,
    p_target_owner TEXT
)
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_existing_count INTEGER;
    v_migrated INTEGER := 0;
BEGIN
    IF p_guest_owner IS NULL OR p_guest_owner NOT LIKE 'guest:%' THEN
        RETURN 0;
    END IF;
    IF p_target_owner IS NULL OR (p_target_owner NOT LIKE 'spotify:%' AND p_target_owner NOT LIKE 'ytm:%') THEN
        RAISE EXCEPTION 'target owner must be a signed-in spotify or ytm account';
    END IF;

    SELECT COUNT(*) INTO v_existing_count
    FROM public.ferric_play_history
    WHERE owner_account = p_target_owner;

    WITH to_move AS (
        SELECT
            event_uid, device_id, track_id, title, artist, album,
            duration_ms, source, thumbnail_url, played_at, listened_ms
        FROM public.ferric_play_history
        WHERE owner_account = p_guest_owner
        ORDER BY played_at ASC, event_uid ASC
        LIMIT GREATEST(0, 50000 - v_existing_count)
    ),
    moved AS (
        INSERT INTO public.ferric_play_history (
            owner_account, event_uid, device_id, track_id, title, artist, album,
            duration_ms, source, thumbnail_url, played_at, listened_ms, updated_at
        )
        SELECT
            p_target_owner, event_uid, device_id, track_id, title, artist, album,
            duration_ms, source, thumbnail_url, played_at, listened_ms, NOW()
        FROM to_move
        ON CONFLICT (owner_account, event_uid) DO UPDATE SET
            listened_ms = GREATEST(public.ferric_play_history.listened_ms, EXCLUDED.listened_ms),
            title = CASE WHEN public.ferric_play_history.title = '' THEN EXCLUDED.title ELSE public.ferric_play_history.title END,
            artist = CASE WHEN public.ferric_play_history.artist = '' THEN EXCLUDED.artist ELSE public.ferric_play_history.artist END,
            album = CASE WHEN public.ferric_play_history.album = '' THEN EXCLUDED.album ELSE public.ferric_play_history.album END,
            thumbnail_url = CASE WHEN public.ferric_play_history.thumbnail_url = '' THEN EXCLUDED.thumbnail_url ELSE public.ferric_play_history.thumbnail_url END,
            updated_at = NOW()
        RETURNING event_uid
    ),
    cleaned AS (
        DELETE FROM public.ferric_play_history
        WHERE owner_account = p_guest_owner
          AND event_uid IN (SELECT event_uid FROM moved)
        RETURNING 1
    )
    SELECT COUNT(*) INTO v_migrated FROM moved;

    RETURN v_migrated;
END;
$$;

-- Strict fail-closed Row Level Security: zero direct PostgREST access via publishable/anon keys.
-- Only the verified Edge Function running under service_role may read or write listening history.
ALTER TABLE public.ferric_play_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ferric_sync_rate_limits ENABLE ROW LEVEL SECURITY;

REVOKE ALL ON TABLE public.ferric_play_history FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE public.ferric_sync_rate_limits FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.ferric_upsert_play_history(TEXT, JSONB) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.ferric_check_sync_rate_limit(TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.ferric_pull_play_history(TEXT, BIGINT, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.ferric_claim_guest_history(TEXT, TEXT) FROM PUBLIC, anon, authenticated;

GRANT ALL ON TABLE public.ferric_play_history TO service_role;
GRANT ALL ON TABLE public.ferric_sync_rate_limits TO service_role;
GRANT EXECUTE ON FUNCTION public.ferric_upsert_play_history(TEXT, JSONB) TO service_role;
GRANT EXECUTE ON FUNCTION public.ferric_check_sync_rate_limit(TEXT, INTEGER) TO service_role;
GRANT EXECUTE ON FUNCTION public.ferric_pull_play_history(TEXT, BIGINT, TEXT, INTEGER) TO service_role;
GRANT EXECUTE ON FUNCTION public.ferric_claim_guest_history(TEXT, TEXT) TO service_role;
