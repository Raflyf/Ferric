# Ferric Cloud Recap Sync (Supabase)

Ferric persists `play_history` (annual **Year in Sound / Wrapped** recap data) to Supabase PostgreSQL for **all users** — **Spotify**, **YouTube Music**, and **anonymous Guest users** — so listening history survives phone factory resets, OS reinstalls, and stays synchronized across Windows Desktop and Android.

## Architecture & Security Model

1. **Zero Secret Keys in Client Binaries (`.exe` / `.apk`):**
   - Client binaries ship **only** the public project URL (`https://glycwcshkeujrfaqxzrj.supabase.co`) and the public publishable key (`sb_publishable_...`), with optional `FERRIC_SUPABASE_URL` / `FERRIC_SUPABASE_PUBLISHABLE_KEY` overrides.
   - `service_role` / `sb_secret_...` keys NEVER leave Supabase's server-side Edge Function environment (`Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")`).
2. **Fail-Closed PostgreSQL Row Level Security:**
   - [20261227000100_ferric_play_history.sql](../supabase/migrations/20261227000100_ferric_play_history.sql) through [20261227000500_ferric_social_v2_security_hardening.sql](../supabase/migrations/20261227000500_ferric_social_v2_security_hardening.sql) enable RLS and run `REVOKE ALL` from `PUBLIC`, `anon`, and `authenticated` on all tables and RPC functions.
   - Direct PostgREST table access using `sb_publishable_...` returns `401`/`403` (zero data exposure).
   - Only the verified Edge Function (`ferric-recap-sync`) executing under `service_role` can read or write history rows.
3. **Cryptographic Account & Guest Verification (`ferric-recap-sync`):**
   - **Spotify (`spotify:<user_id>`):** Edge Function verifies the live Bearer token directly against `https://api.spotify.com/v1/me` (with Spotify Pathfinder `profileAttributes` fallback) and derives the canonical `spotify:<id>` owner key.
   - **YouTube Music (`ytm:<account_id>`):** Edge Function verifies `SAPISIDHASH` + cookies directly against `https://music.youtube.com/youtubei/v1/account/account_menu` (same canonical `email -> channelHandle -> UC...` key as Rust `find_youtube_account_id`).
   - **Anonymous Guest (`guest:<sha256[0..32]>`):** Each Guest install generates a 256-bit CSPRNG secret (`get_or_create_guest_sync_secret`), encrypted at rest with Windows DPAPI / Android Keystore. The Edge Function derives `guest:<sha256("ferric-guest-vault-v1:" + secret)[0..32]>` server-side so Guest vaults cannot be enumerated or guessed.
   - After verification, the Edge Function mints a scoped 7-day **HMAC-SHA256** token (`v1.<b64url(payload)>.<b64url(sig)>`) bound strictly to `owner_account`.
   - User Spotify tokens and YouTube cookies are used solely in-memory over TLS during `"auth"` and are **never logged or persisted** in Supabase.
4. **Seamless Guest-to-Account Migration:**
   - Whenever a Guest later signs into Spotify or YouTube Music, Ferric automatically:
     1. Claims all local `''` / `'guest'` / `'guest:%'` rows in SQLite into `spotify:<id>` or `ytm:<id>` (`claim_guest_play_history`), rewinding the push cursor so historical plays upload immediately.
     2. Calls `action: "claim_guest"` (`ferric_claim_guest_history` RPC) on Supabase to atomically merge the device's cloud `guest:<hash>` vault into `spotify:<id>` or `ytm:<id>` and delete only the successfully migrated guest rows.
     3. Pulls all prior cloud plays for that Spotify/YTM account from other devices or past installs.
5. **Idempotent Incremental Sync & Guardrails:**
   - Primary key `(owner_account, event_uid)` deduplicates plays across devices, Connect P2P, `.ferric-history.json` imports, and Supabase pushes (`GREATEST(listened_ms)` + blank metadata backfill).
   - Hard server limits: 512 KB max request body, 120 events/push batch, 50,000 rows/account cap (updates to existing `event_uid`s remain allowed), and 1,200 authenticated requests/hour/account rate limiting via `ferric_check_sync_rate_limit` (plus `auth` caps of 240/hour/account and 120/hour/IP for Spotify/YTM or 40/hour/IP for Guest).
   - Offline / unreachable / paused Supabase never blocks playback or Spotify/YTM login.

## One-Time Activation Checklist (Supabase Dashboard)

Project: `glycwcshkeujrfaqxzrj` (`https://supabase.com/dashboard/project/glycwcshkeujrfaqxzrj`)

### Step 1 — Rotate Any Exposed Secret Key (Security First)
If a `sb_secret_...` key was ever pasted into chat, logs, or notes:
1. Open **Project Settings -> API Keys** in the Supabase Dashboard.
2. Delete/rotate that exposed secret key immediately. Ferric clients only use `sb_publishable_...` and the Edge Function reads Supabase's built-in `SUPABASE_SERVICE_ROLE_KEY` automatically.

### Step 2 — Run the SQL Migrations
1. Open **SQL Editor -> New query** in the Supabase Dashboard.
2. Run each migration in order (all idempotent):
   1. [supabase/migrations/20261227000100_ferric_play_history.sql](../supabase/migrations/20261227000100_ferric_play_history.sql)
   2. [supabase/migrations/20261227000200_ferric_social.sql](../supabase/migrations/20261227000200_ferric_social.sql)
   3. [supabase/migrations/20261227000300_ferric_social_chat_v2.sql](../supabase/migrations/20261227000300_ferric_social_chat_v2.sql)
   4. [supabase/migrations/20261227000400_ferric_social_perf_hardening.sql](../supabase/migrations/20261227000400_ferric_social_perf_hardening.sql)
   5. [supabase/migrations/20261227000500_ferric_social_v2_security_hardening.sql](../supabase/migrations/20261227000500_ferric_social_v2_security_hardening.sql)

### Step 3 — Deploy the `ferric-recap-sync` Edge Function
Either via **Supabase Dashboard -> Edge Functions**:
1. Click **Deploy a new function -> Via Editor**, name it **`ferric-recap-sync`**.
2. Paste the entire contents of [supabase/functions/ferric-recap-sync/index.ts](../supabase/functions/ferric-recap-sync/index.ts).
3. In the function's **Details / Settings**, disable **Verify JWT with legacy secret** (`verify_jwt = false`) because Ferric uses its own HMAC-SHA256 verified token in `Authorization: Bearer ...` and `apikey: sb_publishable_...`.
4. Click **Deploy**.

Or via CLI (`npx supabase`):
```powershell
npx supabase login
npx supabase link --project-ref glycwcshkeujrfaqxzrj
npx supabase db push
npx supabase functions deploy ferric-recap-sync --project-ref glycwcshkeujrfaqxzrj --no-verify-jwt
```

Optional: you may set a dedicated `FERRIC_SYNC_HMAC_SECRET` in **Edge Functions -> Secrets** (if omitted, the function derives its HMAC key deterministically from `SUPABASE_SERVICE_ROLE_KEY`).

## Notes on Free Tier & Guest Factory Reset

- **Supabase Free Tier:** Includes 500 MB database storage (holds hundreds of thousands of `play_history` rows). Free-tier projects pause automatically after **7 consecutive days of zero activity**; regular weekly listening keeps the project awake automatically, and paused projects can be resumed with one click in the Dashboard without losing data.
- **Spotify / YouTube Music users after factory reset / OS reinstall:** Simply sign back into Spotify or YouTube Music in Ferric — your entire cloud listening history restores automatically.
- **Guest-only users before a factory reset:** Guest listening history syncs automatically to Supabase and migrates seamlessly whenever you sign in to Spotify or YouTube Music. If you intend to wipe a device **without** ever linking Spotify or YouTube Music, export a portable `.ferric-history.json` backup via **Recap -> Export / Backup** first so you can restore it onto the wiped device (which will also re-sync into your new cloud vault).
