// Ferric Cloud Recap Sync — Supabase Edge Function (Deno)
// Deploy with JWT verification disabled (custom verified Spotify/YTM auth -> signed HMAC token):
//   supabase functions deploy ferric-recap-sync --project-ref glycwcshkeujrfaqxzrj --no-verify-jwt
//
// Security invariants:
// - Never logs or persists Spotify bearer tokens or YouTube cookies/SAPISID.
// - Verifies account identity directly against Spotify or YouTube Music before minting a
//   7-day HMAC-SHA256 session token bound strictly to `owner_account`.
// - Direct PostgREST table access via sb_publishable_ is revoked by RLS migration.

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.4";

const TOKEN_TTL_SECS = 7 * 24 * 60 * 60;
const MAX_PUSH_BATCH = 120;
const MAX_PULL_LIMIT = 500;
const MAX_BODY_BYTES = 512 * 1024;
const YTM_ORIGIN = "https://music.youtube.com";

const encoder = new TextEncoder();
const decoder = new TextDecoder();

function jsonResp(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    },
  });
}

function toBase64Url(bytes: Uint8Array): string {
  let bin = "";
  for (let i = 0; i < bytes.length; i++) {
    bin += String.fromCharCode(bytes[i]);
  }
  return btoa(bin).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function fromBase64Url(str: string): Uint8Array | null {
  try {
    const padded = str.replace(/-/g, "+").replace(/_/g, "/") +
      "=".repeat((4 - (str.length % 4)) % 4);
    const bin = atob(padded);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) {
      out[i] = bin.charCodeAt(i);
    }
    return out;
  } catch {
    return null;
  }
}

function constantTimeEqual(a: Uint8Array, b: Uint8Array): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) {
    diff |= a[i] ^ b[i];
  }
  return diff === 0;
}

async function deriveHmacKey(rawSecret: string): Promise<CryptoKey> {
  const material = await crypto.subtle.digest(
    "SHA-256",
    encoder.encode(`ferric-recap-sync-hmac-v1:${rawSecret}`),
  );
  return crypto.subtle.importKey(
    "raw",
    material,
    { name: "HMAC", hash: "SHA-256" },
    false,
    ["sign", "verify"],
  );
}

async function mintSyncToken(
  ownerAccount: string,
  hmacKey: CryptoKey,
): Promise<{ token: string; expires_at: number }> {
  const now = Math.floor(Date.now() / 1000);
  const exp = now + TOKEN_TTL_SECS;
  const payload = toBase64Url(
    encoder.encode(JSON.stringify({ sub: ownerAccount, iat: now, exp })),
  );
  const sigBuf = await crypto.subtle.sign(
    "HMAC",
    hmacKey,
    encoder.encode(`v1.${payload}`),
  );
  const sig = toBase64Url(new Uint8Array(sigBuf));
  return { token: `v1.${payload}.${sig}`, expires_at: exp };
}

async function verifySyncToken(
  token: string,
  hmacKey: CryptoKey,
): Promise<string | null> {
  const parts = token.trim().split(".");
  if (parts.length !== 3 || parts[0] !== "v1") return null;
  const sigBytes = fromBase64Url(parts[2]);
  if (!sigBytes) return null;
  const expected = new Uint8Array(
    await crypto.subtle.sign(
      "HMAC",
      hmacKey,
      encoder.encode(`v1.${parts[1]}`),
    ),
  );
  if (!constantTimeEqual(sigBytes, expected)) return null;
  const payloadBytes = fromBase64Url(parts[1]);
  if (!payloadBytes) return null;
  try {
    const parsed = JSON.parse(decoder.decode(payloadBytes));
    const now = Math.floor(Date.now() / 1000);
    if (
      typeof parsed?.sub !== "string" ||
      typeof parsed?.exp !== "number" ||
      parsed.exp <= now ||
      parsed.sub.length < 4 ||
      parsed.sub.length > 256 ||
      (!parsed.sub.startsWith("spotify:") &&
        !parsed.sub.startsWith("ytm:") &&
        !parsed.sub.startsWith("guest:"))
    ) {
      return null;
    }
    return parsed.sub;
  } catch {
    return null;
  }
}

async function sha256Hex(input: string): Promise<string> {
  const buf = await crypto.subtle.digest("SHA-256", encoder.encode(input));
  return Array.from(new Uint8Array(buf))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function deriveGuestOwnerAccount(guestSecret: string): Promise<string | null> {
  const clean = guestSecret.trim().toLowerCase();
  if (clean.length < 32 || clean.length > 128 || !/^[0-9a-f]+$/.test(clean)) {
    return null;
  }
  const digest = await sha256Hex(`ferric-guest-vault-v1:${clean}`);
  return `guest:${digest.slice(0, 32)}`;
}

async function sha1Hex(input: string): Promise<string> {
  const buf = await crypto.subtle.digest("SHA-1", encoder.encode(input));
  return Array.from(new Uint8Array(buf))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

function extractRunsText(node: unknown): string | null {
  if (!node || typeof node !== "object") return null;
  const obj = node as Record<string, unknown>;
  if (typeof obj.simpleText === "string" && obj.simpleText.trim()) {
    return obj.simpleText.trim();
  }
  if (Array.isArray(obj.runs)) {
    const joined = obj.runs
      .map((r) => (r && typeof r === "object" ? (r as Record<string, unknown>).text : ""))
      .filter((t): t is string => typeof t === "string")
      .join("")
      .trim();
    if (joined) return joined;
  }
  return null;
}

function findHeaderFieldText(val: unknown, field: string): string | null {
  if (!val || typeof val !== "object") return null;
  if (Array.isArray(val)) {
    for (const child of val) {
      const found = findHeaderFieldText(child, field);
      if (found) return found;
    }
    return null;
  }
  const map = val as Record<string, unknown>;
  if (map.activeAccountHeaderRenderer && typeof map.activeAccountHeaderRenderer === "object") {
    const hdr = map.activeAccountHeaderRenderer as Record<string, unknown>;
    const txt = extractRunsText(hdr[field]);
    if (txt) return txt.toLowerCase();
  }
  for (const child of Object.values(map)) {
    const found = findHeaderFieldText(child, field);
    if (found) return found;
  }
  return null;
}

function findUcChannelBrowseId(val: unknown): string | null {
  if (!val || typeof val !== "object") return null;
  if (Array.isArray(val)) {
    for (const child of val) {
      const found = findUcChannelBrowseId(child);
      if (found) return found;
    }
    return null;
  }
  const map = val as Record<string, unknown>;
  if (map.browseEndpoint && typeof map.browseEndpoint === "object") {
    const bid = (map.browseEndpoint as Record<string, unknown>).browseId;
    if (typeof bid === "string" && bid.trim().startsWith("UC") && bid.trim().length >= 10) {
      return bid.trim().toLowerCase();
    }
  }
  for (const child of Object.values(map)) {
    const found = findUcChannelBrowseId(child);
    if (found) return found;
  }
  return null;
}

async function verifySpotifyIdentity(accessToken: string): Promise<string | null> {
  const clean = accessToken.trim();
  if (clean.length < 16 || clean.length > 4096) return null;

  // Primary: Spotify Web API /v1/me
  try {
    const resp = await fetch("https://api.spotify.com/v1/me", {
      headers: {
        Authorization: `Bearer ${clean}`,
        Accept: "application/json",
      },
      signal: AbortSignal.timeout(8000),
    });
    if (resp.ok) {
      const data = await resp.json();
      const id = typeof data?.id === "string" ? data.id.trim().toLowerCase() : "";
      if (id) return `spotify:${id}`;
    }
  } catch {
    // Fall through to Pathfinder check for web-session tokens.
  }

  // Fallback: Spotify Pathfinder profileAttributes (same endpoint used by Ferric Web Session)
  try {
    const resp = await fetch("https://api-partner.spotify.com/pathfinder/v2/query", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${clean}`,
        "Content-Type": "application/json",
        Accept: "application/json",
        "app-platform": "WebPlayer",
      },
      body: JSON.stringify({
        operationName: "profileAttributes",
        variables: {},
        extensions: {
          persistedQuery: {
            version: 1,
            sha256Hash:
              "53bcb064f6cd18c23f752bc324a791194d20df612d8e1239c735144ab0399ced",
          },
        },
      }),
      signal: AbortSignal.timeout(8000),
    });
    if (resp.ok) {
      const data = await resp.json();
      const username = data?.data?.me?.profile?.username;
      if (typeof username === "string" && username.trim()) {
        return `spotify:${username.trim().toLowerCase()}`;
      }
      const uri = data?.data?.me?.profile?.uri;
      if (typeof uri === "string" && uri.trim().startsWith("spotify:user:")) {
        const uid = uri.trim().slice("spotify:user:".length).trim().toLowerCase();
        if (uid) return `spotify:${uid}`;
      }
    }
  } catch {
    return null;
  }
  return null;
}

async function verifyYtmIdentity(cookie: string, sapisid: string): Promise<string | null> {
  const cleanCookie = cookie.trim();
  const cleanSap = sapisid.trim();
  if (cleanCookie.length < 16 || cleanCookie.length > 16384 || cleanSap.length < 8 || cleanSap.length > 512) {
    return null;
  }
  const ts = Math.floor(Date.now() / 1000);
  const digest = await sha1Hex(`${ts} ${cleanSap} ${YTM_ORIGIN}`);
  try {
    const resp = await fetch(`${YTM_ORIGIN}/youtubei/v1/account/account_menu?prettyPrint=false`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Origin: YTM_ORIGIN,
        "X-Origin": YTM_ORIGIN,
        Referer: `${YTM_ORIGIN}/`,
        Cookie: cleanCookie,
        Authorization: `SAPISIDHASH ${ts}_${digest}`,
        "User-Agent":
          "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
      },
      body: JSON.stringify({
        context: {
          client: {
            clientName: "WEB_REMIX",
            clientVersion: "1.20250115.01.00",
            hl: "en",
          },
        },
      }),
      signal: AbortSignal.timeout(10000),
    });
    if (!resp.ok) return null;
    const root = await resp.json();
    const id =
      findHeaderFieldText(root, "email") ??
      findHeaderFieldText(root, "channelHandle") ??
      findUcChannelBrowseId(root);
    return id ? `ytm:${id}` : null;
  } catch {
    return null;
  }
}

Deno.serve(async (req: Request) => {
  if (req.method !== "POST") {
    return jsonResp({ error: "Method not allowed" }, 405);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const serviceKey =
    Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ??
    Deno.env.get("SUPABASE_SECRET_KEY") ??
    "";
  if (!supabaseUrl || !serviceKey) {
    return jsonResp({ error: "Cloud sync service not configured" }, 503);
  }

  const contentLength = Number(req.headers.get("content-length") ?? "0");
  if (Number.isFinite(contentLength) && contentLength > MAX_BODY_BYTES) {
    return jsonResp({ error: "Payload too large" }, 413);
  }

  const rawText = await req.text();
  if (encoder.encode(rawText).byteLength > MAX_BODY_BYTES) {
    return jsonResp({ error: "Payload too large" }, 413);
  }

  let body: Record<string, unknown>;
  try {
    body = JSON.parse(rawText);
  } catch {
    return jsonResp({ error: "Invalid JSON body" }, 400);
  }

  const action = typeof body.action === "string" ? body.action.trim() : "";
  const hmacSecret = Deno.env.get("FERRIC_SYNC_HMAC_SECRET") || serviceKey;
  const hmacKey = await deriveHmacKey(hmacSecret);
  const admin = createClient(supabaseUrl, serviceKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  if (action === "auth") {
    const provider = typeof body.provider === "string" ? body.provider.trim() : "";
    let ownerAccount: string | null = null;
    if (provider === "spotify") {
      const accessToken = typeof body.access_token === "string" ? body.access_token : "";
      ownerAccount = await verifySpotifyIdentity(accessToken);
    } else if (provider === "ytm") {
      const cookie = typeof body.cookie === "string" ? body.cookie : "";
      const sapisid = typeof body.sapisid === "string" ? body.sapisid : "";
      ownerAccount = await verifyYtmIdentity(cookie, sapisid);
    } else if (provider === "guest") {
      const guestSecret = typeof body.guest_secret === "string" ? body.guest_secret : "";
      ownerAccount = await deriveGuestOwnerAccount(guestSecret);
    } else {
      return jsonResp({ error: "Unsupported provider" }, 400);
    }

    if (!ownerAccount) {
      return jsonResp({ error: "Account verification failed" }, 401);
    }

    const { data: allowed, error: rlErr } = await admin.rpc("ferric_check_sync_rate_limit", {
      p_owner_account: ownerAccount,
      p_max_per_hour: 240,
    });
    if (rlErr) {
      return jsonResp({ error: "Database rate-limit check failed" }, 503);
    }
    if (allowed !== true) {
      return jsonResp({ error: "Rate limit exceeded" }, 429);
    }

    const session = await mintSyncToken(ownerAccount, hmacKey);
    return jsonResp({
      owner_account: ownerAccount,
      token: session.token,
      expires_at: session.expires_at,
    });
  }

  // Authenticated sync actions require a valid signed Ferric Sync token.
  const authHeader = req.headers.get("authorization") ?? "";
  const bearer = authHeader.toLowerCase().startsWith("bearer ")
    ? authHeader.slice(7).trim()
    : "";
  const ownerAccount = await verifySyncToken(bearer, hmacKey);
  if (!ownerAccount) {
    return jsonResp({ error: "Unauthorized" }, 401);
  }

  const { data: allowed, error: rlErr } = await admin.rpc("ferric_check_sync_rate_limit", {
    p_owner_account: ownerAccount,
    p_max_per_hour: 240,
  });
  if (rlErr) {
    return jsonResp({ error: "Database rate-limit check failed" }, 503);
  }
  if (allowed !== true) {
    return jsonResp({ error: "Rate limit exceeded" }, 429);
  }

  if (action === "claim_guest") {
    if (!ownerAccount.startsWith("spotify:") && !ownerAccount.startsWith("ytm:")) {
      return jsonResp({ error: "Only signed-in accounts can claim guest history" }, 403);
    }
    const guestSecret = typeof body.guest_secret === "string" ? body.guest_secret : "";
    const guestOwner = await deriveGuestOwnerAccount(guestSecret);
    if (!guestOwner) {
      return jsonResp({ error: "Invalid guest_secret" }, 400);
    }
    const { data: migrated, error } = await admin.rpc("ferric_claim_guest_history", {
      p_guest_owner: guestOwner,
      p_target_owner: ownerAccount,
    });
    if (error) {
      return jsonResp({ error: "Guest history migration failed" }, 502);
    }
    return jsonResp({ migrated: Number(migrated ?? 0) });
  }

  if (action === "push") {
    const events = Array.isArray(body.events) ? body.events.slice(0, MAX_PUSH_BATCH) : null;
    if (!events) {
      return jsonResp({ error: "events array required" }, 400);
    }
    if (events.length === 0) {
      return jsonResp({ upserted: 0 });
    }
    const { data: upserted, error } = await admin.rpc("ferric_upsert_play_history", {
      p_owner_account: ownerAccount,
      p_events: events,
    });
    if (error) {
      return jsonResp({ error: "Database write failed" }, 502);
    }
    return jsonResp({ upserted: Number(upserted ?? 0) });
  }

  if (action === "pull") {
    const sincePlayedAt = Math.max(0, Math.floor(Number(body.since_played_at ?? 0) || 0));
    const sinceUid = typeof body.since_uid === "string" ? body.since_uid.trim().slice(0, 128) : "";
    const reqLimit = Math.floor(Number(body.limit ?? 300) || 300);
    const limit = Math.max(1, Math.min(reqLimit, MAX_PULL_LIMIT));

    const { data, error } = await admin.rpc("ferric_pull_play_history", {
      p_owner_account: ownerAccount,
      p_since_played_at: sincePlayedAt,
      p_since_uid: sinceUid,
      p_limit: limit + 1,
    });
    if (error) {
      return jsonResp({ error: "Database read failed" }, 502);
    }

    const rows = Array.isArray(data) ? data : [];
    const hasMore = rows.length > limit;
    const page = hasMore ? rows.slice(0, limit) : rows;
    const last = page.length > 0 ? page[page.length - 1] : null;
    const events = page.map((r) => ({
      event_uid: String(r.event_uid ?? ""),
      device_id: String(r.device_id ?? ""),
      track_id: String(r.track_id ?? ""),
      title: String(r.title ?? ""),
      artist: String(r.artist ?? ""),
      album: String(r.album ?? ""),
      duration_ms: Number(r.duration_ms ?? 0),
      source: String(r.source ?? ""),
      thumbnail_url: r.thumbnail_url ? String(r.thumbnail_url) : null,
      played_at: Number(r.played_at ?? 0),
      listened_ms: Number(r.listened_ms ?? 0),
    }));

    return jsonResp({
      events,
      has_more: hasMore,
      next_played_at: last ? Number(last.played_at ?? sincePlayedAt) : sincePlayedAt,
      next_uid: last ? String(last.event_uid ?? sinceUid) : sinceUid,
    });
  }

  return jsonResp({ error: "Unknown action" }, 400);
});
